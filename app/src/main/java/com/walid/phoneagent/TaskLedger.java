package com.walid.phoneagent;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * v3.37 structured in-task ledger (Walid 2026-12-22: agent forgot what
 * it already did mid-task and repeated completed work, e.g. re-entering
 * YouTube Accessibility player after turning it ON).
 *
 * Pure logic, no Android dependencies, so it is unit-testable on a
 * desktop JVM. The ledger splits a task into subgoals, tracks each
 * subgoal's state + completion evidence, renders a compact prompt block
 * every step, and provides the deterministic repeat guard: a completed
 * subgoal's target must not be executed again unless live evidence
 * contradicts completion (toggle actually OFF) or the user said No on
 * the completion-approval popup.
 */
public final class TaskLedger {

    public enum State { PENDING, ACTIVE, COMPLETED, FAILED }

    public static final class Subgoal {
        public final String text;
        public State state = State.PENDING;
        public String evidence = "";
        public final List<String> keywords;
        public final boolean toggleOn;   // wants a switch ON
        public final boolean toggleOff;  // wants a switch OFF
        Subgoal(String text) {
            this.text = text;
            this.keywords = keywordsOf(text);
            String t = text.toLowerCase(Locale.US);
            this.toggleOn = hasWord(t, "on", "enable", "chalu", "চালু")
                && !hasWord(t, "off", "disable", "bondho", "বন্ধ");
            this.toggleOff = hasWord(t, "off", "disable", "bondho", "বন্ধ");
        }
        public boolean isToggle() { return toggleOn || toggleOff; }
    }

    private final List<Subgoal> subgoals = new ArrayList<>();
    private int userOverrideUntilStep = -1;

    private TaskLedger() {}

    // ---------------- construction / parsing ----------------

    public static TaskLedger fromTask(String task) {
        TaskLedger l = new TaskLedger();
        for (String part : splitTask(task)) l.subgoals.add(new Subgoal(part));
        if (l.subgoals.isEmpty())
            l.subgoals.add(new Subgoal(task == null ? "" : task.trim()));
        l.refreshActive();
        return l;
    }

    /** Split "A koro, tarpor B koro" / numbered steps into subgoals. */
    static List<String> splitTask(String task) {
        List<String> out = new ArrayList<>();
        if (task == null) return out;
        String t = task.trim();
        // Numbered lines win (Walid's Settings task format).
        List<String> numbered = new ArrayList<>();
        for (String line : t.split("\n")) {
            String ln = line.trim();
            if (ln.matches("^\\d+[.)]\\s+.+"))
                numbered.add(ln.replaceFirst("^\\d+[.)]\\s+", "").trim());
        }
        if (numbered.size() >= 2) return numbered;
        // Sequential connectors, Roman Bangla + English + Bengali script.
        String norm = t.replaceAll("(?i)\\b(korar pore|korar por|hoye gele|hoyar pore)\\b",
                " koro ; ");
        String[] parts = norm.split(
            "(?i)\\s*(?:;|\\btarpor\\b|\\btar pore\\b|\\band then\\b|\\bthen\\b"
            + "|\\bafter that\\b|\\berpor\\b|এরপর|তারপর)\\s*");
        for (String p : parts) {
            String s = p.trim().replaceAll("[.।]+$", "").trim();
            if (s.length() >= 4) out.add(s);
        }
        if (out.isEmpty() && !t.isEmpty()) out.add(t);
        // Cap: a runaway split is worse than one subgoal.
        if (out.size() > 8) return new ArrayList<>(out.subList(0, 8));
        return out;
    }

    private static final Set<String> STOP = new HashSet<>(Arrays.asList(
        "koro", "kore", "kor", "dao", "de", "the", "and", "then", "tarpor",
        "erpor", "please", "ekta", "ekti", "jeta", "seta", "eta", "oita",
        "bhitore", "bhitor", "modhye", "theke", "giro", "giye", "jao",
        "jeye", "open", "khulo", "khule", "start", "chalao", "play",
        "with", "from", "into", "your", "phone", "app", "screen",
        "korbe", "hobe", "ache", "thakbe", "diye", "niye", "bolchi"));

    static List<String> keywordsOf(String text) {
        List<String> out = new ArrayList<>();
        if (text == null) return out;
        for (String w : text.toLowerCase(Locale.US).split("[^a-z0-9\\u0980-\\u09FF]+")) {
            if (w.length() >= 3 && !STOP.contains(w) && !out.contains(w))
                out.add(w);
        }
        return out;
    }

    private static boolean hasWord(String t, String... words) {
        for (String w : words) {
            // v3.38 audit: ASCII words must match on word boundaries —
            // the old contains() fallback made "song"/"phone" count as
            // the toggle word "on", so "ekta song play koro" became a
            // fake toggle subgoal. Bengali-script words keep contains
            // (Java \b does not segment Bengali reliably).
            boolean ascii = w.chars().allMatch(c -> c < 128);
            if (ascii) {
                if (t.matches("(?s).*\\b" + java.util.regex.Pattern.quote(w)
                        + "\\b.*")) return true;
            } else if (t.contains(w)) return true;
        }
        return false;
    }

    // ---------------- state ----------------

    public List<Subgoal> subgoals() { return subgoals; }
    public int size() { return subgoals.size(); }

    public Subgoal active() {
        for (Subgoal s : subgoals) if (s.state == State.ACTIVE) return s;
        return null;
    }

    public boolean allCompleted() {
        for (Subgoal s : subgoals)
            if (s.state != State.COMPLETED) return false;
        return !subgoals.isEmpty();
    }

    /** A toggle subgoal not yet verified complete. Deterministic /
     *  judge auto-complete must not skip it (v3.38: a playing song
     *  must not finish the task while the Accessibility-player toggle
     *  subgoal is still pending). */
    public boolean hasPendingToggle() {
        for (Subgoal s : subgoals)
            if (s.isToggle() && s.state != State.COMPLETED
                    && s.state != State.FAILED) return true;
        return false;
    }

    public int completedCount() {
        int n = 0;
        for (Subgoal s : subgoals) if (s.state == State.COMPLETED) n++;
        return n;
    }

    private void refreshActive() {
        boolean seen = false;
        for (Subgoal s : subgoals) {
            if (s.state == State.COMPLETED || s.state == State.FAILED) continue;
            s.state = seen ? State.PENDING : State.ACTIVE;
            seen = true;
        }
    }

    public void markCompleted(Subgoal s, String evidence) {
        if (s == null) return;
        s.state = State.COMPLETED;
        s.evidence = evidence == null ? "" : evidence;
        refreshActive();
    }

    public void markFailed(Subgoal s, String why) {
        if (s == null) return;
        s.state = State.FAILED;
        s.evidence = why == null ? "" : why;
        refreshActive();
    }

    /** Evidence contradicts completion (toggle seen OFF again): reopen. */
    public void reopen(Subgoal s, String why) {
        if (s == null) return;
        s.state = State.PENDING;
        s.evidence = why == null ? "" : why;
        refreshActive();
    }

    /** User tapped No on completion approval: repeats of NON-toggle
     *  subgoals allowed briefly. A completed toggle is never
     *  repeatable on a No (v3.39 audit: No means "the rest of the
     *  task is not done", e.g. the song still remains — it must not
     *  re-open the Accessibility-player switch and toggle it OFF.
     *  Live contradiction evidence still reopens a toggle below). */
    public void userSaidNo(int currentStep) {
        userOverrideUntilStep = currentStep + 8;
    }

    // ---------------- matching ----------------

    /**
     * Does an on-screen element label match this subgoal's target?
     * Needs at least 2 keyword hits (or all keywords when only 1-2),
     * so "Accessibility" alone does not match "Accessibility player"
     * unless the player word is also there... single-keyword subgoals
     * match on that keyword.
     */
    public static boolean labelMatches(Subgoal s, String label) {
        if (s == null || label == null || label.trim().isEmpty()) return false;
        String low = label.toLowerCase(Locale.US);
        int hits = 0;
        for (String k : s.keywords) if (low.contains(k)) hits++;
        if (s.keywords.size() <= 1) return hits >= 1;
        return hits >= 2 && hits >= s.keywords.size() - 1;
    }

    /** First not-completed toggle subgoal whose target label matches. */
    public Subgoal pendingToggleFor(String label) {
        for (Subgoal s : subgoals) {
            if (s.state == State.COMPLETED || s.state == State.FAILED) continue;
            if (s.isToggle() && labelMatches(s, label)) return s;
        }
        return null;
    }

    /**
     * Deterministic repeat guard. Returns the completed subgoal that
     * this click would repeat, or null if the click is allowed.
     * checkedState: Boolean.TRUE/FALSE for a checkable element, null
     * when the element is not checkable / state unknown.
     * Evidence contradiction (toggle subgoal wants ON but element is
     * OFF, or wants OFF but element is ON) reopens the subgoal and
     * allows the click.
     */
    // App/context words that stay legitimate navigation targets for
    // later subgoals (clicking "YouTube" home/search for the song step
    // must never be blocked as a repeat of the toggle subgoal).
    private static final Set<String> APP_WORDS = new HashSet<>(Arrays.asList(
        "youtube", "facebook", "whatsapp", "instagram", "tiktok",
        "telegram", "messenger", "chrome", "settings", "setting",
        "play", "store", "google", "home", "search"));

    public Subgoal repeatBlock(String targetLabel, Boolean checkedState,
                               int currentStep) {
        if (targetLabel == null || targetLabel.trim().isEmpty()) return null;
        for (Subgoal s : subgoals) {
            if (s.state != State.COMPLETED) continue;
            // v3.39: user-No override never applies to toggles.
            if (!s.isToggle() && currentStep <= userOverrideUntilStep)
                continue;
            if (!labelMatches(s, targetLabel)) {
                // v3.38 re-entry guard: the nav row leading back into a
                // completed toggle's screen ("Accessibility" on the
                // YouTube Settings list, one keyword of the completed
                // "Accessibility player" subgoal) does not pass
                // labelMatches, so the agent could re-enter and only
                // get blocked one screen later. Block a click whose
                // label words are ALL keywords of the completed toggle
                // subgoal, with at least one distinctive (non-app)
                // word, unless the ACTIVE subgoal also needs that word
                // (a later subgoal in the same settings area).
                if (!s.isToggle()) continue;
                List<String> labelWords = keywordsOf(targetLabel);
                if (labelWords.isEmpty()
                        || !s.keywords.containsAll(labelWords)) continue;
                boolean distinctive = false;
                for (String w : labelWords)
                    if (w.length() >= 5 && !APP_WORDS.contains(w))
                        distinctive = true;
                if (!distinctive) continue;
                Subgoal act = active();
                boolean activeNeeds = false;
                if (act != null)
                    for (String w : labelWords)
                        if (act.keywords.contains(w)) activeNeeds = true;
                if (activeNeeds) continue;
                // Live evidence contradiction still reopens (below
                // path handles the full-label case; a nav row is not
                // checkable, so checkedState is normally null here).
                if (checkedState != null
                        && ((s.toggleOn && !checkedState)
                            || (s.toggleOff && checkedState))) {
                    reopen(s, "live screen shows the switch "
                        + (checkedState ? "ON" : "OFF")
                        + " — earlier completion evidence contradicted");
                    return null;
                }
                return s;
            }
            if (s.isToggle() && checkedState != null) {
                boolean contradicts = (s.toggleOn && !checkedState)
                    || (s.toggleOff && checkedState);
                if (contradicts) {
                    reopen(s, "live screen shows the switch "
                        + (checkedState ? "ON" : "OFF")
                        + " — earlier completion evidence contradicted");
                    return null;
                }
            }
            return s;
        }
        return null;
    }

    // ---------------- prompt rendering ----------------

    /** Compact ledger block for every LLM prompt. */
    public String promptBlock() {
        StringBuilder sb = new StringBuilder();
        sb.append("TASK LEDGER (").append(completedCount()).append('/')
          .append(subgoals.size()).append(" done — COMPLETED subgoals are "
          + "FINISHED: never repeat them, never re-enter their screens; "
          + "work only on the ACTIVE subgoal):\n");
        for (int i = 0; i < subgoals.size(); i++) {
            Subgoal s = subgoals.get(i);
            String mark = s.state == State.COMPLETED ? "[✓ done]"
                : s.state == State.ACTIVE ? "[> active]"
                : s.state == State.FAILED ? "[✗ failed]" : "[ ] pending";
            sb.append(i + 1).append(". ").append(mark).append(' ')
              .append(clip(s.text, 110));
            if (s.state == State.COMPLETED && !s.evidence.isEmpty())
                sb.append(" — evidence: ").append(clip(s.evidence, 90));
            sb.append('\n');
        }
        Subgoal a = active();
        if (a != null)
            sb.append("CURRENT SUBGOAL: ").append(clip(a.text, 140)).append('\n');
        else if (allCompleted())
            sb.append("ALL SUBGOALS COMPLETED — verify end state and finish.\n");
        return sb.toString();
    }

    /** One-line status for overlay/log, plain language. */
    public String statusLine() {
        Subgoal a = active();
        return "Ledger " + completedCount() + "/" + subgoals.size() + " done"
            + (a == null ? "" : " · now: " + clip(a.text, 60));
    }

    private static String clip(String v, int max) {
        if (v == null) return "";
        v = v.replace('\n', ' ').trim();
        return v.length() > max ? v.substring(0, max) + "…" : v;
    }
}
