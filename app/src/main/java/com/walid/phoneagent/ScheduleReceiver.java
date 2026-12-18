package com.walid.phoneagent;

import android.app.AlarmManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import org.json.JSONArray;
import org.json.JSONObject;
import java.text.SimpleDateFormat;
import java.util.Calendar;
import java.util.Date;
import java.util.Locale;

/** v3.0 scheduled tasks: AlarmManager exact alarm -> notification with
 *  Approve/Decline. The task NEVER starts by itself — only after the user
 *  taps Approve (notification) or confirms in-app. Repeat daily/weekly
 *  reschedules after approve/decline; boot reschedules everything. */
public class ScheduleReceiver extends BroadcastReceiver {
    public static final String ACTION_FIRE = "com.walid.phoneagent.SCHEDULE_FIRE";
    public static final String ACTION_APPROVE = "com.walid.phoneagent.SCHEDULE_APPROVE";
    public static final String ACTION_DECLINE = "com.walid.phoneagent.SCHEDULE_DECLINE";
    private static final String CHANNEL = "scheduled_tasks";

    @Override public void onReceive(Context c, Intent i) {
        String act = i == null ? "" : i.getAction();
        if (Intent.ACTION_BOOT_COMPLETED.equals(act)) { rescheduleAll(c); return; }
        long id = i.getLongExtra("id", -1);
        Prefs prefs = new Prefs(c);
        JSONObject sch = find(prefs, id);
        if (sch == null) return;
        String task = sch.optString("task", "");
        if (ACTION_FIRE.equals(act)) {
            notifyApprove(c, id, task);
            broadcastLog(c, "⏰ It is time for a scheduled task: " + task
                + " — tap Approve in the notification to start it.");
        } else if (ACTION_APPROVE.equals(act)) {
            cancelNotification(c, id);
            advanceRepeat(c, prefs, sch);
            broadcastLog(c, "✅ Scheduled task approved, starting: " + task);
            AgentService.start(c, task);
        } else if (ACTION_DECLINE.equals(act)) {
            cancelNotification(c, id);
            advanceRepeat(c, prefs, sch);
            broadcastLog(c, "🚫 Scheduled task declined: " + task);
        }
    }

    private void broadcastLog(Context c, String msg) {
        Intent i = new Intent(AgentService.BROADCAST_LOG);
        i.setPackage(c.getPackageName());
        i.putExtra("msg", msg);
        c.sendBroadcast(i);
    }

    public static JSONObject find(Prefs prefs, long id) {
        JSONArray a = prefs.schedules();
        for (int i = 0; i < a.length(); i++) {
            JSONObject o = a.optJSONObject(i);
            if (o != null && o.optLong("id") == id) return o;
        }
        return null;
    }

    /** After fire: daily/weekly move to next occurrence + re-arm; one-shot disables. */
    private void advanceRepeat(Context c, Prefs prefs, JSONObject sch) {
        String repeat = sch.optString("repeat", "none");
        try {
            if ("daily".equals(repeat) || "weekly".equals(repeat)) {
                long next = sch.optLong("time");
                long step = "daily".equals(repeat) ? 86400000L : 604800000L;
                while (next <= System.currentTimeMillis()) next += step;
                sch.put("time", next);
                sch.put("enabled", true);
            } else {
                sch.put("enabled", false);
            }
        } catch (Exception ignored) {}
        saveOne(prefs, sch);
        if (sch.optBoolean("enabled", false)) arm(c, sch);
    }

    public static void saveOne(Prefs prefs, JSONObject sch) {
        JSONArray a = prefs.schedules();
        JSONArray out = new JSONArray();
        boolean replaced = false;
        for (int i = 0; i < a.length(); i++) {
            JSONObject o = a.optJSONObject(i);
            if (o == null) continue;
            if (o.optLong("id") == sch.optLong("id")) { out.put(sch); replaced = true; }
            else out.put(o);
        }
        if (!replaced) out.put(sch);
        prefs.saveSchedules(out);
    }

    public static void arm(Context c, JSONObject sch) {
        long id = sch.optLong("id");
        long time = sch.optLong("time");
        if (!sch.optBoolean("enabled", true) || time <= 0) { cancel(c, id); return; }
        AlarmManager am = (AlarmManager) c.getSystemService(Context.ALARM_SERVICE);
        if (am == null) return;
        PendingIntent pi = pending(c, ACTION_FIRE, id);
        try {
            if (Build.VERSION.SDK_INT >= 31 && !am.canScheduleExactAlarms())
                throw new SecurityException("exact alarm not allowed");
            am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, time, pi);
        } catch (Exception e) {
            // Fallback: inexact but still wakes the device near the time.
            try { am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, time, pi); }
            catch (Exception ignored) {}
        }
    }

    public static void cancel(Context c, long id) {
        AlarmManager am = (AlarmManager) c.getSystemService(Context.ALARM_SERVICE);
        if (am != null) am.cancel(pending(c, ACTION_FIRE, id));
        cancelNotification(c, id);
    }

    public static void rescheduleAll(Context c) {
        Prefs prefs = new Prefs(c);
        JSONArray a = prefs.schedules();
        for (int i = 0; i < a.length(); i++) {
            JSONObject o = a.optJSONObject(i);
            if (o != null && o.optBoolean("enabled", false)) arm(c, o);
        }
    }

    private static PendingIntent pending(Context c, String action, long id) {
        Intent i = new Intent(c, ScheduleReceiver.class);
        i.setAction(action);
        i.putExtra("id", id);
        int flags = PendingIntent.FLAG_UPDATE_CURRENT
            | (Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0);
        return PendingIntent.getBroadcast(c, (int) (id & 0x7fffffff)
            + action.hashCode() % 1000, i, flags);
    }

    private void notifyApprove(Context c, long id, String task) {
        NotificationManager nm = (NotificationManager)
            c.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null) return;
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationChannel ch = new NotificationChannel(CHANNEL,
                "Scheduled tasks", NotificationManager.IMPORTANCE_HIGH);
            ch.setDescription("Scheduled task approval");
            nm.createNotificationChannel(ch);
        }
        Intent open = new Intent(c, MainActivity.class);
        open.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        int flags = PendingIntent.FLAG_UPDATE_CURRENT
            | (Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0);
        PendingIntent openPi = PendingIntent.getActivity(c, (int) id, open, flags);
        Notification.Builder b = Build.VERSION.SDK_INT >= 26
            ? new Notification.Builder(c, CHANNEL) : new Notification.Builder(c);
        b.setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle("⏰ Scheduled task — start it?")
            .setContentText(task)
            .setStyle(new Notification.BigTextStyle().bigText(
                task + "\n\nTap Approve and the agent will start right away. "
                + "Tap Decline if you do not want it — nothing will run."))
            .setContentIntent(openPi)
            .setAutoCancel(false)
            .setOngoing(true)
            .addAction(android.R.drawable.ic_media_play, "Approve",
                pending(c, ACTION_APPROVE, id))
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Decline",
                pending(c, ACTION_DECLINE, id));
        try { nm.notify((int) (id & 0x7fffffff), b.build()); }
        catch (Exception ignored) {}
    }

    private static void cancelNotification(Context c, long id) {
        NotificationManager nm = (NotificationManager)
            c.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm != null) nm.cancel((int) (id & 0x7fffffff));
    }

    public static String describe(JSONObject sch) {
        long time = sch.optLong("time");
        String when = new SimpleDateFormat("EEE d MMM, h:mm a", Locale.ENGLISH)
            .format(new Date(time));
        String repeat = sch.optString("repeat", "none");
        String rep = "daily".equals(repeat) ? " · daily"
            : "weekly".equals(repeat) ? " · weekly" : " · once";
        return when + rep + (sch.optBoolean("enabled", true) ? "" : " · off");
    }

    /** Next occurrence helper for UI/chat creation. */
    public static long nextOccurrence(int hour, int minute, boolean tomorrowIfPast) {
        Calendar cal = Calendar.getInstance();
        cal.set(Calendar.HOUR_OF_DAY, hour);
        cal.set(Calendar.MINUTE, minute);
        cal.set(Calendar.SECOND, 0);
        cal.set(Calendar.MILLISECOND, 0);
        if (tomorrowIfPast && cal.getTimeInMillis() <= System.currentTimeMillis())
            cal.add(Calendar.DAY_OF_YEAR, 1);
        return cal.getTimeInMillis();
    }
}
