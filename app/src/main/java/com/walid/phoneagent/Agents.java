package com.walid.phoneagent;

import org.json.JSONArray;
import org.json.JSONObject;
import java.util.Calendar;
import java.util.Locale;

/** v3.8 multi-agent layer (logic roles, one serial executor — parallel UI
 *  control on one screen is unsafe, queue stays serial):
 *  Planner / Research / Vision / Execution / Verification roles,
 *  adaptive reasoning depth, dynamic model routing by task type,
 *  live timeline, audit log, predictive suggestions. */
public final class Agents {
    private Agents() {}

    public static String roleFor(String task, boolean deep) {
        String t = low(task);
        if (deep || has(t, "research", "compare", "tulona", "konta valo",
                "konta bhalo", "review", "price", "dam koto", "khuje ber"))
            return "Research Agent";
        if (has(t, "plan", "porikolpona", "routine", "schedule sajao"))
            return "Planner Agent";
        if (has(t, "screenshot", "screen e ki", "chobi dekho", "image"))
            return "Vision Agent";
        if (has(t, "check koro", "verify", "hoiche kina", "done kina"))
            return "Verification Agent";
        return "Execution Agent";
    }

    public static String rolePrompt(String task, boolean deep) {
        String role = roleFor(task, deep);
        StringBuilder sb = new StringBuilder();
        sb.append("\nMULTI-AGENT (v3.8): lead role = ").append(role)
          .append("; Planner makes the plan, Research verifies facts, Vision "
            + "reads the screen/image, Execution does the work on the phone, Verification "
            + "checks the final result before saying Done. One UI action at a time on one "
            + "screen (serial queue) — no parallel taps.\n");
        sb.append("ADAPTIVE REASONING: ").append(reasoningLevel(task, deep))
          .append(" — fast short answer for simple tasks, deep analysis, source "
            + "cross-checks and clear uncertainty for complex/research tasks.\n");
        return sb.toString();
    }

    public static String reasoningLevel(String task, boolean deep) {
        String t = low(task);
        if (deep || task != null && task.length() > 220
                || has(t, "compare", "tulona", "research", "keno", "why",
                    "best", "konta", "analysis", "bujhao"))
            return "DEEP";
        if (task != null && task.length() < 60
                && !has(t, "download", "install", "message", "order"))
            return "FAST";
        return "NORMAL";
    }

    /** Dynamic model routing: complex/research/vision -> stronger model,
     *  simple chat/task -> lite (saves quota). The user-saved model
     *  is not changed — only the order for this call. */
    public static String modelFor(String task, boolean deep) {
        // v3.33: length alone must NOT route a phone task to the heavy
        // model — a long multi-step instruction (Settings steps etc.)
        // hung in "Thinking" on gemini-3.8-flash. Heavy model only for
        // deep/research work; phone operation stays on fast lite.
        String t = low(task);
        boolean research = deep || has(t, "research", "compare", "tulona",
            "konta valo", "konta bhalo", "review", "analysis", "bujhao",
            "keno ", "why ");
        return research ? "gemini-3.8-flash" : "gemini-3.5-flash-lite";
    }

    // ---------- live timeline ----------
    public static void timeline(Prefs p, String event) {
        if (p == null || event == null || event.trim().isEmpty()) return;
        try {
            JSONArray a = new JSONArray(p.raw("timeline", "[]"));
            JSONObject o = new JSONObject();
            o.put("time", System.currentTimeMillis());
            o.put("event", clip(event.trim(), 220));
            a.put(o);
            while (a.length() > 120) a.remove(0);
            p.putRaw("timeline", a.toString());
        } catch (Exception ignored) {}
    }
    public static String timelineSummary(Prefs p) {
        try {
            JSONArray a = new JSONArray(p.raw("timeline", "[]"));
            if (a.length() == 0) return "Timeline is empty — live steps will appear here when a task runs.";
            StringBuilder sb = new StringBuilder();
            java.text.SimpleDateFormat f =
                new java.text.SimpleDateFormat("HH:mm:ss", Locale.US);
            for (int i = Math.max(0, a.length() - 40); i < a.length(); i++) {
                JSONObject o = a.optJSONObject(i); if (o == null) continue;
                sb.append(f.format(new java.util.Date(o.optLong("time"))))
                  .append("  ").append(o.optString("event")).append('\n');
            }
            return sb.toString().trim();
        } catch (Exception e) { return "Could not read the timeline."; }
    }
    public static void clearTimeline(Prefs p) { p.putRaw("timeline", "[]"); }

    // ---------- audit log (no secrets) ----------
    public static void audit(Prefs p, String event) {
        if (p == null || event == null) return;
        String e = event.trim();
        String l = e.toLowerCase(Locale.US);
        if (l.contains("password") || l.contains("otp") || l.contains("api key:")
                || l.contains("AIza")) return;
        try {
            JSONArray a = new JSONArray(p.raw("audit_log", "[]"));
            JSONObject o = new JSONObject();
            o.put("time", System.currentTimeMillis());
            o.put("event", clip(e, 200));
            a.put(o);
            while (a.length() > 100) a.remove(0);
            p.putRaw("audit_log", a.toString());
        } catch (Exception ignored) {}
    }
    public static String auditSummary(Prefs p) {
        try {
            JSONArray a = new JSONArray(p.raw("audit_log", "[]"));
            if (a.length() == 0) return "Audit log is empty.";
            StringBuilder sb = new StringBuilder();
            java.text.SimpleDateFormat f =
                new java.text.SimpleDateFormat("dd MMM HH:mm", Locale.US);
            for (int i = Math.max(0, a.length() - 25); i < a.length(); i++) {
                JSONObject o = a.optJSONObject(i); if (o == null) continue;
                sb.append(f.format(new java.util.Date(o.optLong("time"))))
                  .append("  ").append(o.optString("event")).append('\n');
            }
            return sb.toString().trim();
        } catch (Exception e) { return "Could not read the audit log."; }
    }

    // ---------- predictive suggestions (suggest only, never auto-run) ----------
    public static String predictive(Prefs p) {
        StringBuilder sb = new StringBuilder();
        String freq = Handbook.predictiveSuggestion(p);
        if (!freq.isEmpty()) sb.append(freq).append('\n');
        int h = Calendar.getInstance().get(Calendar.HOUR_OF_DAY);
        if (h >= 5 && h < 10)
            sb.append("It is morning — I can check today's weather/news or your alarm "
                + "if you ask (only when you say so, never on my own).");
        else if (h >= 21 || h < 2)
            sb.append("It is night — I can set tomorrow morning's alarm or Do Not "
                + "Disturb if you ask.");
        else
            sb.append("Add a task to the queue if you like, and I will finish them "
                + "one by one.");
        return sb.toString().trim();
    }

    private static boolean has(String t, String... keys) {
        for (String k : keys) if (t.contains(k)) return true;
        return false;
    }
    private static String low(String s) {
        return s == null ? "" : s.toLowerCase(Locale.US);
    }
    private static String clip(String s, int n) {
        return s.length() > n ? s.substring(0, n) + "…" : s;
    }
}
