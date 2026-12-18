package com.walid.phoneagent;

import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.net.ConnectivityManager;
import android.net.NetworkInfo;
import android.os.BatteryManager;
import android.os.StatFs;
import org.json.JSONArray;
import org.json.JSONObject;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** v3.7 handbook layer (incremental, no UI/architecture rewrite):
 *  persistent multi-task queue with priority/dependency/condition,
 *  episodic/semantic/procedural/preference memory, feedback learning,
 *  mistake-pattern detection, context compression, diagnostics,
 *  resource/network awareness, cost estimate, predictive suggestion.
 *  Stored as JSON in existing Prefs (Room migration needs permission). */
public final class Handbook {
    private Handbook() {}

    // ---------- task queue ----------
    public static JSONArray queue(Prefs p) {
        try { return new JSONArray(p.raw("task_queue", "[]")); }
        catch (Exception e) { return new JSONArray(); }
    }
    public static void saveQueue(Prefs p, JSONArray a) { p.putRaw("task_queue", a.toString()); }

    public static long enqueue(Prefs p, String instruction, int priority,
                               long dependsOn, String condition) {
        if (instruction == null || instruction.trim().isEmpty()) return -1;
        JSONArray a = queue(p);
        long id = System.currentTimeMillis() + a.length();
        try {
            JSONObject o = new JSONObject();
            o.put("id", id); o.put("instruction", instruction.trim());
            o.put("status", "QUEUED"); o.put("priority", priority);
            o.put("dependsOn", dependsOn);
            o.put("condition", condition == null ? "" : condition);
            o.put("created", System.currentTimeMillis());
            o.put("attempts", 0); o.put("checkpoint", ""); o.put("result", "");
            a.put(o);
            while (a.length() > 100) a.remove(0);
        } catch (Exception ignored) {}
        saveQueue(p, a);
        return id;
    }

    public static void updateQueue(Prefs p, long id, String status, String result) {
        if (id <= 0) return;
        JSONArray a = queue(p);
        try {
            for (int i = 0; i < a.length(); i++) {
                JSONObject o = a.optJSONObject(i);
                if (o != null && o.optLong("id") == id) {
                    if (status != null) o.put("status", status);
                    if (result != null) o.put("result", result);
                    o.put("updated", System.currentTimeMillis());
                    break;
                }
            }
        } catch (Exception ignored) {}
        saveQueue(p, a);
    }

    private static JSONObject byId(JSONArray a, long id) {
        for (int i = 0; i < a.length(); i++) {
            JSONObject o = a.optJSONObject(i);
            if (o != null && o.optLong("id") == id) return o;
        }
        return null;
    }

    /** Next runnable queued task: priority desc, then oldest first.
     *  Dependency must be COMPLETED; failed dependency -> BLOCKED.
     *  Condition (if set) must appear in the last result, else SKIPPED. */
    public static JSONObject nextRunnable(Prefs p, String lastResult) {
        return nextRunnable(null, p, lastResult);
    }
    public static JSONObject nextRunnable(Context ctx, Prefs p, String lastResult) {
        JSONArray a = queue(p);
        List<JSONObject> cand = new ArrayList<>();
        for (int i = 0; i < a.length(); i++) {
            JSONObject o = a.optJSONObject(i);
            if (o != null && "QUEUED".equals(o.optString("status"))) cand.add(o);
        }
        Collections.sort(cand, (x, y) -> {
            int d = Integer.compare(y.optInt("priority"), x.optInt("priority"));
            return d != 0 ? d : Long.compare(x.optLong("created"), y.optLong("created"));
        });
        boolean changed = false;
        for (JSONObject o : cand) {
            long dep = o.optLong("dependsOn", 0);
            if (dep > 0) {
                JSONObject d = byId(a, dep);
                String ds = d == null ? "MISSING" : d.optString("status");
                if ("QUEUED".equals(ds) || "RUNNING".equals(ds)) continue;
                if (!"COMPLETED".equals(ds)) {
                    try { o.put("status", "BLOCKED"); o.put("result",
                        "Dependency " + ds + " — so it did not run"); } catch (Exception ignored) {}
                    changed = true; continue;
                }
            }
            String cond = o.optString("condition", "").trim();
            if (!cond.isEmpty() && ctx != null
                    && !conditionMet(ctx, cond, lastResult)
                    && (cond.equals("wifi") || cond.equals("charging")
                        || cond.startsWith("battery>") || cond.startsWith("time>"))) {
                continue; // condition not met yet — stay queued, do not skip
            }
            if (!cond.isEmpty() && (ctx == null
                    ? (lastResult == null || !lastResult.toLowerCase(Locale.US)
                        .contains(cond.toLowerCase(Locale.US)))
                    : !conditionMet(ctx, cond, lastResult))) {
                try { o.put("status", "SKIPPED"); o.put("result",
                    "Condition not met: " + cond); } catch (Exception ignored) {}
                changed = true; continue;
            }
            if (changed) saveQueue(p, a);
            return o;
        }
        if (changed) saveQueue(p, a);
        return null;
    }

    public static int queuedCount(Prefs p) {
        JSONArray a = queue(p); int n = 0;
        for (int i = 0; i < a.length(); i++) {
            JSONObject o = a.optJSONObject(i);
            if (o != null && "QUEUED".equals(o.optString("status"))) n++;
        }
        return n;
    }
    public static void clearQueue(Prefs p) { p.putRaw("task_queue", "[]"); }

    public static String queueSummary(Prefs p) {
        JSONArray a = queue(p);
        if (a.length() == 0) return "The queue is empty.";
        StringBuilder sb = new StringBuilder();
        int from = Math.max(0, a.length() - 12);
        for (int i = from; i < a.length(); i++) {
            JSONObject o = a.optJSONObject(i); if (o == null) continue;
            sb.append("• [").append(o.optString("status")).append("] ")
              .append(o.optString("instruction")).append('\n');
        }
        return sb.toString().trim();
    }

    // ---------- memory / feedback learning ----------
    public static JSONArray memory(Prefs p) {
        try { return new JSONArray(p.raw("agent_memory", "[]")); }
        catch (Exception e) { return new JSONArray(); }
    }
    public static void addMemory(Prefs p, String type, String content, String source) {
        if (content == null || content.trim().isEmpty()) return;
        String c = content.trim();
        if (c.length() > 500) c = c.substring(0, 500);
        // Never store secrets in memory (handbook 7.2).
        String low = c.toLowerCase(Locale.US);
        if (low.contains("password") || low.contains("otp") || low.contains("pin code"))
            return;
        JSONArray a = memory(p);
        try {
            for (int i = 0; i < a.length(); i++) {
                JSONObject o = a.optJSONObject(i);
                if (o != null && type.equals(o.optString("type"))
                        && c.equalsIgnoreCase(o.optString("content"))) {
                    o.put("time", System.currentTimeMillis());
                    o.put("count", o.optInt("count", 1) + 1);
                    p.putRaw("agent_memory", a.toString());
                    return;
                }
            }
            JSONObject o = new JSONObject();
            o.put("id", System.currentTimeMillis() + a.length());
            o.put("type", type); o.put("content", c);
            o.put("source", source == null ? "" : source);
            o.put("confidence", 0.8); o.put("count", 1);
            o.put("time", System.currentTimeMillis());
            a.put(o);
            while (a.length() > 200) a.remove(0);
        } catch (Exception ignored) {}
        p.putRaw("agent_memory", a.toString());
    }
    public static void clearMemory(Prefs p) { p.putRaw("agent_memory", "[]"); }
    // v3.8 memory manager: view/edit/delete one by one
    public static void deleteMemory(Prefs p, long id) {
        JSONArray a = memory(p); JSONArray out = new JSONArray();
        for (int i = 0; i < a.length(); i++) {
            JSONObject o = a.optJSONObject(i);
            if (o != null && o.optLong("id") != id) out.put(o);
        }
        p.putRaw("agent_memory", out.toString());
    }
    public static void editMemory(Prefs p, long id, String content) {
        if (content == null || content.trim().isEmpty()) { deleteMemory(p, id); return; }
        JSONArray a = memory(p);
        try {
            for (int i = 0; i < a.length(); i++) {
                JSONObject o = a.optJSONObject(i);
                if (o != null && o.optLong("id") == id) {
                    o.put("content", content.trim());
                    o.put("time", System.currentTimeMillis());
                }
            }
        } catch (Exception ignored) {}
        p.putRaw("agent_memory", a.toString());
    }
    /** v3.8 checkpoint: keep the task state in the queue on pause/background. */
    public static void checkpoint(Prefs p, long id, String state) {
        if (id <= 0) return;
        JSONArray a = queue(p);
        try {
            for (int i = 0; i < a.length(); i++) {
                JSONObject o = a.optJSONObject(i);
                if (o != null && o.optLong("id") == id) {
                    o.put("checkpoint", state == null ? "" : state);
                    o.put("updated", System.currentTimeMillis());
                }
            }
        } catch (Exception ignored) {}
        saveQueue(p, a);
    }
    /** v3.8 conditional automation: wifi / charging / battery>N / time>HH:mm,
     *  otherwise a last-result substring match, as before. */
    public static boolean conditionMet(Context ctx, String cond, String lastResult) {
        if (cond == null || cond.trim().isEmpty()) return true;
        String c = cond.trim().toLowerCase(Locale.US);
        try {
            if (c.equals("wifi") || c.equals("wi-fi") || c.equals("online")) {
                ConnectivityManager cm = (ConnectivityManager)
                    ctx.getSystemService(Context.CONNECTIVITY_SERVICE);
                NetworkInfo ni = cm == null ? null : cm.getActiveNetworkInfo();
                return ni != null && ni.isConnected()
                    && (!c.startsWith("wi") || ni.getType() == ConnectivityManager.TYPE_WIFI);
            }
            Intent bi = ctx.registerReceiver(null,
                new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
            if (c.equals("charging") && bi != null) {
                int st = bi.getIntExtra(BatteryManager.EXTRA_STATUS, -1);
                return st == BatteryManager.BATTERY_STATUS_CHARGING
                    || st == BatteryManager.BATTERY_STATUS_FULL;
            }
            if (c.startsWith("battery>") && bi != null) {
                int want = Integer.parseInt(c.substring(8).trim());
                int level = bi.getIntExtra(BatteryManager.EXTRA_LEVEL, -1);
                int scale = bi.getIntExtra(BatteryManager.EXTRA_SCALE, 100);
                return level >= 0 && level * 100 / Math.max(1, scale) > want;
            }
            if (c.startsWith("time>")) {
                String[] hm = c.substring(5).trim().split(":");
                java.util.Calendar now = java.util.Calendar.getInstance();
                int cur = now.get(java.util.Calendar.HOUR_OF_DAY) * 60
                    + now.get(java.util.Calendar.MINUTE);
                int want = Integer.parseInt(hm[0]) * 60 + Integer.parseInt(hm[1]);
                return cur >= want;
            }
        } catch (Exception ignored) {}
        return lastResult != null
            && lastResult.toLowerCase(Locale.US).contains(c);
    }

    /** Explicit correction/preference in chat -> learned memory.
     *  Returns true if something was learned. */
    public static boolean captureFeedback(Prefs p, String text) {
        if (text == null) return false;
        String low = text.toLowerCase(Locale.US);
        boolean pref = low.contains("mone rekho") || low.contains("mone rakho")
            || low.contains("remember") || low.contains("always")
            || low.contains("sob somoy") || low.contains("kokhono na")
            || low.contains("never") || low.contains("pochondo")
            || low.contains("prefer");
        boolean correction = low.contains("bhul") || low.contains("vul ")
            || low.contains("eta na") || low.contains("oita na")
            || low.contains("wrong") || low.contains("correction");
        if (!pref && !correction) return false;
        addMemory(p, pref ? "preference" : "correction", text.trim(), "chat-feedback");
        return true;
    }

    /** Relevant memory for a task: preferences/corrections always,
     *  episodic/procedural/mistake by keyword overlap. */
    public static String contextFor(Prefs p, String task) {
        JSONArray a = memory(p);
        if (a.length() == 0) return "";
        String low = task == null ? "" : task.toLowerCase(Locale.US);
        StringBuilder sb = new StringBuilder();
        int added = 0;
        for (int i = a.length() - 1; i >= 0 && added < 8; i--) {
            JSONObject o = a.optJSONObject(i); if (o == null) continue;
            String type = o.optString("type"), c = o.optString("content");
            boolean always = type.equals("preference") || type.equals("correction");
            boolean relevant = always;
            if (!relevant) {
                for (String w : low.split("[^a-z0-9]+")) {
                    if (w.length() >= 4 && c.toLowerCase(Locale.US).contains(w)) {
                        relevant = true; break;
                    }
                }
            }
            if (!relevant) continue;
            sb.append("- [").append(type).append("] ").append(c).append('\n');
            added++;
        }
        if (added == 0) return "";
        return "LEARNED MEMORY (user preferences/corrections/past experience — "
            + "follow these; if they conflict with the latest instruction, the latest wins):\n"
            + sb;
    }

    public static void recordOutcome(Prefs p, String task, String status,
                                     String plan, List<String> history) {
        addMemory(p, "episodic", "Task: " + task + " -> " + status, "task-outcome");
        if ("done".equals(status) && plan != null && !plan.trim().isEmpty())
            addMemory(p, "procedural",
                "Successful procedure for \"" + task + "\": "
                    + plan.replace('\n', ';'), "task-outcome");
        if (history != null) {
            Map<String, Integer> fails = new HashMap<>();
            for (String h : history) {
                if (h.contains("FAILED") || h.contains("LOOP")
                        || h.contains("BLOCKED")) {
                    String key = h.length() > 140 ? h.substring(0, 140) : h;
                    fails.merge(key, 1, Integer::sum);
                }
            }
            for (Map.Entry<String, Integer> e : fails.entrySet())
                if (e.getValue() >= 2)
                    addMemory(p, "mistake",
                        "Failed repeatedly (" + e.getValue() + "x): " + e.getKey()
                            + " — do not repeat the same mistake; change strategy",
                        "mistake-pattern");
        }
    }

    // ---------- context compression / estimate / prediction ----------
    public static List<String> compressHistory(List<String> history) {
        if (history == null || history.size() <= 30) return history;
        List<String> out = new ArrayList<>();
        int cut = history.size() - 24;
        int fails = 0;
        for (int i = 0; i < cut; i++)
            if (history.get(i).contains("FAILED")) fails++;
        out.add("(previous " + cut + " steps compressed: " + fails
            + " failed; the plan and latest instruction are above)");
        out.addAll(history.subList(cut, history.size()));
        return out;
    }

    public static String estimate(String task) {
        String low = task == null ? "" : task.toLowerCase(Locale.US);
        int score = 1;
        String[] hard = {"download", "install", "search", "play", "message",
            "pathao", "order", "setting", "youtube", "play store"};
        for (String h : hard) if (low.contains(h)) score++;
        int steps = Math.min(30, 4 + score * 3);
        return "About " + steps + " steps, ~" + Math.max(1, steps / 6)
            + "-" + Math.max(2, steps / 3) + " min, quota ~" + (steps + 2)
            + " model calls (an estimate, not exact)";
    }

    public static String predictiveSuggestion(Prefs p) {
        Map<String, Integer> counts = new HashMap<>();
        JSONArray r = p.records();
        for (int i = 0; i < r.length(); i++) {
            JSONObject o = r.optJSONObject(i); if (o == null) continue;
            String t = o.optString("task", "").trim();
            if (!t.isEmpty()) counts.merge(t, 1, Integer::sum);
        }
        String best = null; int bestN = 2;
        for (Map.Entry<String, Integer> e : counts.entrySet())
            if (e.getValue() > bestN) { bestN = e.getValue(); best = e.getKey(); }
        return best == null ? ""
            : "Predictive suggestion: you have done \"" + best + "\" " + bestN
                + " times — I can turn it into an automation flow if you like "
                + "(I will not run it on my own).";
    }

    // ---------- diagnostics / resources ----------
    public static String diagnostics(Context ctx, Prefs p) {
        StringBuilder sb = new StringBuilder();
        sb.append("Accessibility: ")
          .append(PhoneAccessService.instance != null ? "connected ✅" : "off ❌")
          .append("\nShizuku: ")
          .append(ShizukuClient.pingBinder() ? "running ✅" : "not running ❌")
          .append(" · permission ")
          .append(ShizukuClient.checkSelfPermission() ? "granted ✅" : "not granted ❌")
          .append("\nAPI key: ").append(p.hasKey() ? "set ✅" : "not set ❌")
          .append(" · model ").append(p.geminiModel());
        try {
            ConnectivityManager cm = (ConnectivityManager)
                ctx.getSystemService(Context.CONNECTIVITY_SERVICE);
            NetworkInfo ni = cm == null ? null : cm.getActiveNetworkInfo();
            sb.append("\nNetwork: ").append(ni != null && ni.isConnected()
                ? ni.getTypeName() + " ✅" : "offline ❌ (the cloud model will not work)");
        } catch (Exception ignored) {}
        try {
            Intent bi = ctx.registerReceiver(null,
                new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
            if (bi != null) {
                int level = bi.getIntExtra(BatteryManager.EXTRA_LEVEL, -1);
                int scale = bi.getIntExtra(BatteryManager.EXTRA_SCALE, 100);
                if (level >= 0) sb.append("\nBattery: ")
                    .append(level * 100 / Math.max(1, scale)).append("%");
            }
        } catch (Exception ignored) {}
        try {
            StatFs fs = new StatFs(ctx.getFilesDir().getPath());
            sb.append("\nStorage free: ")
              .append(fs.getAvailableBytes() / (1024 * 1024)).append(" MB");
        } catch (Exception ignored) {}
        sb.append("\nQueue: ").append(queuedCount(p)).append(" queued")
          .append(" · Memory: ").append(memory(p).length()).append(" record");
        String pred = predictiveSuggestion(p);
        if (!pred.isEmpty()) sb.append("\n").append(pred);
        return sb.toString();
    }

    public static String resourceHint(Context ctx) {
        try {
            ConnectivityManager cm = (ConnectivityManager)
                ctx.getSystemService(Context.CONNECTIVITY_SERVICE);
            NetworkInfo ni = cm == null ? null : cm.getActiveNetworkInfo();
            if (ni == null || !ni.isConnected())
                return "RESOURCE: network offline — cloud calls may fail; "
                    + "keep waiting/retries bounded.";
            Intent bi = ctx.registerReceiver(null,
                new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
            if (bi != null) {
                int level = bi.getIntExtra(BatteryManager.EXTRA_LEVEL, -1);
                int scale = bi.getIntExtra(BatteryManager.EXTRA_SCALE, 100);
                int pct = level < 0 ? 100 : level * 100 / Math.max(1, scale);
                if (pct <= 15)
                    return "RESOURCE: battery " + pct + "% — finish in as few steps as "
                        + "possible and avoid unnecessary vision calls.";
            }
        } catch (Exception ignored) {}
        return "";
    }
}
