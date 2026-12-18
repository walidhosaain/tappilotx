package com.walid.phoneagent;

import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.speech.RecognitionListener;
import android.speech.RecognizerIntent;
import android.speech.SpeechRecognizer;
import android.speech.tts.TextToSpeech;
import org.json.JSONObject;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Voice commands (v2.3) — LISTEN-ONLY. The agent does not talk back:
 * no greeting, no spoken step updates, no spoken chat replies, no TTS
 * loop. Replies/status go to the app log + on-screen status text.
 * The single exception is an OPTIONAL spoken confirmation prompt
 * (Settings toggle, default OFF) via {@link #speakConfirm(String)}.
 *
 * Listening = phone SpeechRecognizer (bn-BD + English, continuous with
 * partial results), mainly for mid-task commands (pause/resume/stop/
 * status/new task, spoken yes/no for confirmations). Dictation into the
 * input boxes is separate (Gemini audio transcription, MainActivity),
 * and "Hey CCC" wake listening is WakeWordService.
 * Owned by AgentService so the microphone FGS type lives in one place.
 */
public class VoiceController {
    public static final int STATE_OFF = 0, STATE_LISTENING = 1,
        STATE_THINKING = 2, STATE_SPEAKING = 3; // SPEAKING kept for compat, unused

    public interface Host {
        boolean isTaskRunning();
        boolean isTaskPaused();
        String statusText();
        void onVoiceTask(String task);
        void pauseTask(boolean pause);
        void stopTask();
        void onVoiceFatal(String message);
        void log(String msg);
    }

    public interface Listener {
        void onVoiceState(int state, boolean on);
        void onPartial(String text);
        void onLevel(float rms);
    }
    private static volatile Listener uiListener;
    public static void setUiListener(Listener l) { uiListener = l; }

    private final Context ctx;
    private final Prefs prefs;
    private final Host host;
    private final Handler main = new Handler(Looper.getMainLooper());

    private volatile boolean on = false;
    private volatile int state = STATE_OFF;
    private SpeechRecognizer recognizer;
    private boolean listening = false;
    private int errorStreak = 0;
    private boolean awaitingNewTask = false;
    private final List<String> chatHistory = new ArrayList<>();

    // Optional spoken-confirm TTS (default OFF, lazily created).
    private TextToSpeech tts;
    private volatile boolean ttsReady = false;
    private String lastSpoken = "";
    private long lastSpokenAt = 0;

    public static final int PENDING_CONFIRM = 1, PENDING_QUESTION = 2;
    private volatile int pendingKind = 0;
    private volatile java.util.function.Consumer<String> pendingAnswer;

    private static final Pattern SECRET_WORD = Pattern.compile(
        "(?i)\\b(password|passcode|otp|pin code|one[- ]time code|verification code)\\b");
    private static final Pattern LONG_DIGITS = Pattern.compile("\\d[\\d\\s\\-]{3,}\\d");

    public VoiceController(Context ctx, Prefs prefs, Host host) {
        this.ctx = ctx.getApplicationContext();
        this.prefs = prefs;
        this.host = host;
    }

    public boolean isOn() { return on; }
    public int state() { return state; }

    // ---------- lifecycle ----------

    public void start() {
        main.post(() -> {
            if (on) return;
            if (!SpeechRecognizer.isRecognitionAvailable(ctx)) {
                host.log("🎙❌ This phone has no speech recognition — voice commands will not work. "
                    + "Check that the Google app / speech service is on.");
                host.onVoiceFatal("This phone has no voice recognition.");
                return;
            }
            on = true;
            createRecognizer();
            setState(STATE_LISTENING);
            host.log("🎙 Voice commands ON (listen-only — the agent will not speak). "
                + "Say: pause / resume / stop / status / new task, or give a task.");
            scheduleListen(250);
        });
    }

    public void stop() {
        main.post(() -> {
            if (!on && recognizer == null && tts == null) { setState(STATE_OFF); return; }
            on = false;
            clearPending();
            main.removeCallbacksAndMessages(null);
            try { if (recognizer != null) { recognizer.cancel(); recognizer.destroy(); } }
            catch (Exception ignored) {}
            recognizer = null; listening = false;
            try { if (tts != null) { tts.stop(); tts.shutdown(); } } catch (Exception ignored) {}
            tts = null; ttsReady = false;
            setState(STATE_OFF);
            host.log("🎙 Voice commands OFF.");
        });
    }

    private void setState(int s) {
        state = s;
        AgentService.voiceState = s;
        Listener l = uiListener;
        if (l != null) main.post(() -> l.onVoiceState(s, on));
    }
    private void emitPartial(String t) {
        Listener l = uiListener;
        if (l != null) main.post(() -> l.onPartial(t));
    }
    /** Show text on screen + log. Never spoken (v2.3). */
    private void show(String text) {
        host.log("💬 " + text);
        emitPartial(text.length() > 140 ? text.substring(0, 140) + "…" : text);
    }

    // ---------- no-talkback API (kept so AgentService calls stay simple) ----------

    /** v2.3: never speaks. Logged only. */
    public void speak(String text, boolean urgent) {
        if (text != null && !text.trim().isEmpty()) host.log("💬 " + shorten(text, 220));
    }
    /** v2.3: step updates are on-screen/log only, never spoken. */
    public void speakStatus(String text) { /* silent by design */ }
    /** v2.3: important status is logged/shown, never spoken. */
    public void speakImportant(String text) {
        if (text != null && !text.trim().isEmpty()) show(shorten(text, 220));
    }

    /**
     * The ONLY spoken output left, and only when the user turned on
     * Settings → "Spoken confirmation prompt" (default OFF): reads a
     * confirmation question aloud once so yes/no can be answered hands-free.
     */
    public void speakConfirm(String text) {
        if (!prefs.spokenConfirm() || text == null || text.trim().isEmpty()) return;
        String clean = sanitizeForSpeech(text);
        if (clean.isEmpty()) return;
        main.post(() -> {
            lastSpoken = clean;
            lastSpokenAt = System.currentTimeMillis();
            if (tts == null) {
                try {
                    tts = new TextToSpeech(ctx, status -> {
                        ttsReady = status == TextToSpeech.SUCCESS;
                        if (ttsReady) {
                            try { tts.setLanguage(new Locale("bn", "BD")); }
                            catch (Exception ignored) {}
                            speakConfirmNow(clean);
                        }
                    });
                } catch (Exception ignored) {}
            } else if (ttsReady) {
                speakConfirmNow(clean);
            }
        });
    }
    private void speakConfirmNow(String clean) {
        try {
            Bundle params = new Bundle();
            params.putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, 1.0f);
            tts.speak(clean, TextToSpeech.QUEUE_FLUSH, params,
                "pa-confirm-" + System.currentTimeMillis());
        } catch (Exception ignored) {}
    }
    public void stopSpeaking() {
        main.post(() -> { try { if (tts != null) tts.stop(); } catch (Exception ignored) {} });
    }

    static String sanitizeForSpeech(String text) {
        String t = text.replaceAll("[#*_`>]+", " ")
            .replaceAll("[\\p{So}\\p{Sk}️]", " ")
            .replaceAll("\\s+", " ").trim();
        if (SECRET_WORD.matcher(t).find())
            return "A password or OTP is needed. For safety, type it yourself, "
                 + "then tap Continue or say yes.";
        return LONG_DIGITS.matcher(t).replaceAll("number");
    }
    private static String shorten(String t, int max) {
        if (t == null) return "";
        t = t.replace('\n', ' ').trim();
        return t.length() > max ? t.substring(0, max) + "…" : t;
    }

    // ---------- pending confirmation / question ----------

    public void setPending(int kind, java.util.function.Consumer<String> answer) {
        pendingKind = kind;
        pendingAnswer = answer;
    }
    public void clearPending() { pendingKind = 0; pendingAnswer = null; }
    public boolean hasPending() { return pendingKind != 0 && pendingAnswer != null; }

    // ---------- recognizer (continuous, bn-BD + en) ----------

    private void createRecognizer() {
        try { if (recognizer != null) recognizer.destroy(); } catch (Exception ignored) {}
        recognizer = SpeechRecognizer.createSpeechRecognizer(ctx);
        recognizer.setRecognitionListener(new RecognitionListener() {
            @Override public void onReadyForSpeech(Bundle p) { listening = true; }
            @Override public void onBeginningOfSpeech() {}
            @Override public void onRmsChanged(float rms) {
                Listener l = uiListener;
                if (l != null) l.onLevel(rms);
            }
            @Override public void onBufferReceived(byte[] b) {}
            @Override public void onEndOfSpeech() { listening = false; }
            @Override public void onError(int error) {
                listening = false;
                if (!on) return;
                errorStreak++;
                long delay;
                switch (error) {
                    case SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS:
                        host.log("🎙❌ No microphone permission — voice commands are off.");
                        host.onVoiceFatal("No microphone permission.");
                        return;
                    case SpeechRecognizer.ERROR_NO_MATCH:
                    case SpeechRecognizer.ERROR_SPEECH_TIMEOUT:
                        delay = 300; break;
                    case SpeechRecognizer.ERROR_RECOGNIZER_BUSY:
                        delay = 900; break;
                    case SpeechRecognizer.ERROR_NETWORK:
                    case SpeechRecognizer.ERROR_NETWORK_TIMEOUT:
                        delay = 2500;
                        if (errorStreak == 3)
                            host.log("🎙⚠️ Voice recognition is having network problems — check your connection.");
                        break;
                    case SpeechRecognizer.ERROR_AUDIO:
                    case SpeechRecognizer.ERROR_CLIENT:
                        delay = 1000;
                        if (errorStreak >= 3) { createRecognizer(); errorStreak = 0; }
                        break;
                    default:
                        delay = 1200; break;
                }
                scheduleListen(delay);
            }
            @Override public void onResults(Bundle results) {
                listening = false;
                errorStreak = 0;
                ArrayList<String> heard = results == null ? null
                    : results.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
                if (heard != null && !heard.isEmpty()) handleUtterance(heard.get(0));
                scheduleListen(300);
            }
            @Override public void onPartialResults(Bundle partial) {
                ArrayList<String> heard = partial == null ? null
                    : partial.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
                if (heard != null && !heard.isEmpty()) emitPartial(heard.get(0));
            }
            @Override public void onEvent(int type, Bundle p) {}
        });
    }

    private void scheduleListen(long delayMs) {
        if (!on) return;
        main.postDelayed(() -> {
            if (!on || listening || recognizer == null) return;
            // Mic belongs to dictation / wake-command recording right now.
            if (AudioRecorder.active) { scheduleListen(700); return; }
            try {
                Intent i = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
                i.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL,
                    RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
                i.putExtra(RecognizerIntent.EXTRA_LANGUAGE, "bn-BD");
                i.putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, "bn-BD");
                ArrayList<String> extra = new ArrayList<>();
                extra.add("en-US"); extra.add("bn-BD");
                i.putExtra("android.speech.extra.ADDITIONAL_LANGUAGES", extra);
                i.putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true);
                i.putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3);
                i.putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 1400);
                i.putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 900);
                i.putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS, 400);
                recognizer.startListening(i);
                listening = true;
                if (state != STATE_THINKING) setState(STATE_LISTENING);
            } catch (Exception e) {
                listening = false;
                scheduleListen(1500);
            }
        }, delayMs);
    }

    // ---------- utterance routing ----------

    private void handleUtterance(String raw) {
        if (raw == null) return;
        String heard = raw.trim();
        emitPartial("");
        if (heard.length() < 2) return;
        if (isEcho(heard)) return; // optional confirm TTS picked up by mic
        host.log("🎙 You: " + heard);
        String n = normalize(heard);

        if (matches(n, "voice off", "voice mode off", "voice bondho", "ভয়েস অফ", "ভয়েস বন্ধ")) {
            main.postDelayed(() -> host.onVoiceFatal(null), 300);
            return;
        }

        if (hasPending()) {
            if (isStop(n)) { resolvePending("no"); host.stopTask(); return; }
            if (isYes(n)) { resolvePending("yes"); return; }
            if (isNo(n)) { resolvePending("no"); return; }
            if (pendingKind == PENDING_QUESTION) { resolvePending(heard); return; }
            show("To confirm, just say yes or no (or tap the button on screen).");
            return;
        }

        if (!host.isTaskRunning() && AgentService.chatVoiceHandler != null
                && AgentService.chatVoiceHandler.onUtterance(heard)) {
            return;
        }

        if (awaitingNewTask) {
            awaitingNewTask = false;
            startTask(heard);
            return;
        }

        String newTask = stripNewTaskPrefix(heard, n);
        if (newTask != null) {
            if (newTask.isEmpty()) {
                awaitingNewTask = true;
                show("Say the new task…");
            } else startTask(newTask);
            return;
        }
        if (host.isTaskRunning()) {
            if (isStop(n)) { host.stopTask(); show("Stopping the task."); return; }
            if (isPause(n)) { host.pauseTask(true); show("Paused. Say resume to continue."); return; }
            if (isResume(n)) { host.pauseTask(false); show("Resuming."); return; }
            if (isStatus(n)) { show(host.statusText()); return; }
            show("A task is running. Commands: pause / stop / status / new task.");
            return;
        }
        if (isStatus(n)) { show(host.statusText()); return; }

        chatOrTask(heard);
    }

    private void resolvePending(String answer) {
        java.util.function.Consumer<String> cb = pendingAnswer;
        clearPending();
        if (cb != null) cb.accept(answer);
    }

    private void startTask(String task) {
        host.log("🎙 Task started: " + shorten(task, 120));
        host.onVoiceTask(task);
    }

    private void chatOrTask(String heard) {
        if (!prefs.hasKey()) {
            show("Add a Gemini API key in Settings first, then you can give tasks.");
            return;
        }
        setState(STATE_THINKING);
        new Thread(() -> {
            String type = "chat", reply = "", task = heard;
            try {
                LlmClient llm = new LlmClient(prefs);
                llm.setLogger(host::log);
                String system =
                    "You are TapPilotX on Walid's Android phone. The user spoke one "
                    + "utterance (Bangla and/or English). Decide:\n"
                    + "- type=task: it asks to operate the phone (open/search in an app, "
                    + "send a message, set alarm/reminder, change a setting, play "
                    + "something, type, scroll...). Put a clear task instruction in "
                    + "\"task\" (keep names/text exactly as spoken).\n"
                    + "- type=chat: a question, greeting or conversation that needs no "
                    + "phone action. Put a short written answer (1-3 sentences, no "
                    + "markdown) in \"reply\", in Roman Bangla if the user spoke Bangla, "
                    + "English if English.\n"
                    + "Never ask for or repeat passwords, OTPs or PINs. "
                    + "Reply with ONE JSON object only: "
                    + "{\"type\":\"task|chat\",\"task\":\"\",\"reply\":\"\"}";
                StringBuilder user = new StringBuilder();
                synchronized (chatHistory) {
                    for (String h : chatHistory) user.append(h).append('\n');
                }
                user.append("User: ").append(heard);
                JSONObject j = LlmClient.parseAction(llm.complete(system, user.toString()));
                type = j.optString("type", "chat").trim().toLowerCase(Locale.US);
                reply = j.optString("reply", "").trim();
                String t = j.optString("task", "").trim();
                if (!t.isEmpty()) task = t;
            } catch (Exception e) {
                host.log("🎙⚠️ Voice brain error: " + e.getMessage());
                if (looksLikeTask(heard)) type = "task";
                else reply = "Sorry, I can't answer right now. Check your connection and API key, then say it again.";
            }
            final String fType = type, fReply = reply, fTask = task;
            main.post(() -> {
                if (!on) return;
                setState(STATE_LISTENING);
                synchronized (chatHistory) {
                    chatHistory.add("User: " + heard);
                    if (!fReply.isEmpty()) chatHistory.add("Agent: " + fReply);
                    while (chatHistory.size() > 12) chatHistory.remove(0);
                }
                if ("task".equals(fType)) startTask(fTask);
                else show(fReply.isEmpty() ? "Hmm, could you say that again?" : fReply);
            });
        }, "tappilot-voice-chat").start();
    }

    private boolean looksLikeTask(String heard) {
        String n = normalize(heard);
        String[] kw = {"kholo", "khule", "open", "search", "pathao", "set koro", "chalao",
            "play", "bondho koro", "খোলো", "খুলে", "পাঠাও", "চালাও", "সার্চ"};
        for (String k : kw) if (n.contains(k)) return true;
        return false;
    }

    // ---------- command matching (Bangla script + Roman + English) ----------

    static String normalize(String s) {
        return s.toLowerCase(Locale.US)
            .replaceAll("[.,!?।;:'\"()\\[\\]]", " ")
            .replaceAll("\\s+", " ").trim();
    }
    private boolean matches(String n, String... phrases) {
        for (String p : phrases) if (n.equals(p) || n.startsWith(p + " ")) return true;
        return false;
    }
    private boolean containsWord(String n, String... words) {
        Set<String> set = new HashSet<>();
        for (String w : n.split(" ")) set.add(w);
        for (String w : words) if (set.contains(w)) return true;
        return false;
    }
    private boolean isYes(String n) {
        return matches(n, "ha", "hya", "hae", "han", "yes", "ok", "okay", "approve",
                "approved", "allow", "continue", "koro", "thik ache", "হ্যাঁ", "হ্যা", "হাঁ",
                "ঠিক আছে", "করো", "চালিয়ে যাও", "অ্যালাউ", "কন্টিনিউ")
            || containsWord(n, "yes", "approve", "allow");
    }
    private boolean isNo(String n) {
        return matches(n, "na", "no", "cancel", "reject", "korona", "koro na",
                "না", "করো না", "বাতিল", "ক্যানসেল", "রিজেক্ট")
            || containsWord(n, "cancel", "reject");
    }
    private boolean isStop(String n) {
        return matches(n, "stop", "stop all", "all stop", "sob bondho",
                "shob bondho", "sob bondho koro", "bondho", "bondho koro",
                "thamiye dao", "sob thamiye dao", "বন্ধ", "সব বন্ধ",
                "সব বন্ধ করো", "বন্ধ করো", "থামিয়ে দাও", "স্টপ")
            || containsWord(n, "stop");
    }
    private boolean isPause(String n) {
        return matches(n, "pause", "thamo", "thamao", "wait", "opekkha koro",
                "পজ", "থামো", "থামাও", "অপেক্ষা করো")
            || containsWord(n, "pause");
    }
    private boolean isResume(String n) {
        return matches(n, "resume", "chalao", "abar chalao", "continue", "রিজিউম",
                "চালাও", "আবার চালাও", "কন্টিনিউ")
            || containsWord(n, "resume");
    }
    private boolean isStatus(String n) {
        return matches(n, "status", "ki korcho", "ki korchho", "kotodur", "progress",
                "স্ট্যাটাস", "কী করছো", "কি করছো", "কতদূর")
            || containsWord(n, "status");
    }
    private String stripNewTaskPrefix(String heard, String n) {
        String[] prefixes = {"new task", "notun task", "notun kaj", "নতুন টাস্ক",
            "নতুন কাজ", "নিউ টাস্ক"};
        for (String p : prefixes) {
            if (n.equals(p)) return "";
            if (n.startsWith(p + " ")) {
                int words = p.split(" ").length;
                String[] parts = heard.trim().split("\\s+", words + 1);
                return parts.length > words ? parts[words].trim() : "";
            }
        }
        return null;
    }

    /** True if the mic mostly heard the optional spoken-confirm prompt. */
    private boolean isEcho(String heard) {
        if (lastSpoken.isEmpty()
                || System.currentTimeMillis() - lastSpokenAt > 12000) return false;
        Set<String> spoken = new HashSet<>();
        for (String w : normalize(lastSpoken).split(" ")) if (w.length() > 1) spoken.add(w);
        if (spoken.isEmpty()) return false;
        String[] words = normalize(heard).split(" ");
        int hit = 0, total = 0;
        for (String w : words) {
            if (w.length() <= 1) continue;
            total++;
            if (spoken.contains(w)) hit++;
        }
        return total >= 2 && hit >= Math.max(2, (int) Math.ceil(total * 0.6));
    }
}
