package com.walid.phoneagent;

import android.app.Notification;
import android.app.RemoteInput;
import android.content.Intent;
import android.os.Bundle;
import android.service.notification.NotificationListenerService;
import android.service.notification.StatusBarNotification;
import org.json.JSONArray;
import org.json.JSONObject;

/** v3.8 Smart Notification Agent: stores notification summaries and
 *  sends a reply suggestion only after approval (never on its own).
 *  The user must turn on Notification Access in Settings. */
public class NotifyAgentService extends NotificationListenerService {
    public static volatile NotifyAgentService instance;

    @Override public void onListenerConnected() { instance = this; }
    @Override public void onListenerDisconnected() {
        if (instance == this) instance = null;
    }

    @Override public void onNotificationPosted(StatusBarNotification sbn) {
        try {
            if (sbn == null || getPackageName().equals(sbn.getPackageName())) return;
            Notification n = sbn.getNotification();
            Bundle ex = n.extras;
            String title = str(ex.getCharSequence(Notification.EXTRA_TITLE));
            String text = str(ex.getCharSequence(Notification.EXTRA_TEXT));
            if (title.isEmpty() && text.isEmpty()) return;
            boolean canReply = replyAction(n) != null;
            Prefs p = new Prefs(this);
            JSONArray a = inbox(p);
            JSONObject o = new JSONObject();
            o.put("key", sbn.getKey());
            o.put("pkg", sbn.getPackageName());
            o.put("title", clip(title, 120));
            o.put("text", clip(text, 300));
            o.put("time", System.currentTimeMillis());
            o.put("canReply", canReply);
            // dedupe same key
            JSONArray out = new JSONArray();
            for (int i = 0; i < a.length(); i++) {
                JSONObject old = a.optJSONObject(i);
                if (old != null && !sbn.getKey().equals(old.optString("key")))
                    out.put(old);
            }
            out.put(o);
            while (out.length() > 30) out.remove(0);
            p.putRaw("notif_inbox", out.toString());
        } catch (Exception ignored) {}
    }

    public static JSONArray inbox(Prefs p) {
        try { return new JSONArray(p.raw("notif_inbox", "[]")); }
        catch (Exception e) { return new JSONArray(); }
    }
    public static void clearInbox(Prefs p) { p.putRaw("notif_inbox", "[]"); }

    public static String summary(Prefs p) {
        JSONArray a = inbox(p);
        if (a.length() == 0)
            return "No notifications / Notification Access is not on. "
                + "Turn it on in Settings and summaries will appear here.";
        StringBuilder sb = new StringBuilder();
        for (int i = a.length() - 1; i >= 0; i--) {
            JSONObject o = a.optJSONObject(i); if (o == null) continue;
            sb.append("• ").append(o.optString("title"));
            String text = o.optString("text");
            if (!text.isEmpty()) sb.append(" — ").append(text);
            sb.append("  (").append(o.optString("pkg")).append(")")
              .append(o.optBoolean("canReply") ? " [can reply]" : "")
              .append('\n');
        }
        return sb.toString().trim();
    }

    /** Simple safe reply suggestion (never sent without user approval). */
    public static String suggestReply(String title, String text) {
        String t = (title + " " + text).toLowerCase(java.util.Locale.US);
        if (t.contains("?")) return "Yes, that's fine. I'll let you know in a bit.";
        if (t.contains("otp") || t.contains("code"))
            return ""; // no suggestion involving secrets
        return "Got it, thanks!";
    }

    /** Send reply via the notification's RemoteInput action.
     *  Called from MainActivity only after user approval. */
    public boolean replyTo(String key, String reply) {
        try {
            for (StatusBarNotification sbn : getActiveNotifications()) {
                if (!key.equals(sbn.getKey())) continue;
                Notification.Action act = replyAction(sbn.getNotification());
                if (act == null || act.actionIntent == null) return false;
                Intent fill = new Intent();
                Bundle results = new Bundle();
                for (RemoteInput ri : act.getRemoteInputs())
                    results.putCharSequence(ri.getResultKey(), reply);
                RemoteInput.addResultsToIntent(act.getRemoteInputs(), fill, results);
                act.actionIntent.send(this, 0, fill);
                return true;
            }
        } catch (Exception ignored) {}
        return false;
    }

    private static Notification.Action replyAction(Notification n) {
        if (n.actions == null) return null;
        for (Notification.Action a : n.actions)
            if (a.getRemoteInputs() != null && a.getRemoteInputs().length > 0)
                return a;
        return null;
    }
    private static String str(CharSequence c) {
        return c == null ? "" : c.toString().trim();
    }
    private static String clip(String s, int n) {
        return s.length() > n ? s.substring(0, n) + "…" : s;
    }
}
