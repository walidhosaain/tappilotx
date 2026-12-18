package com.walid.phoneagent;

import android.Manifest;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import android.graphics.PixelFormat;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.provider.Settings;
import android.speech.RecognitionListener;
import android.speech.RecognizerIntent;
import android.speech.SpeechRecognizer;
import android.view.Gravity;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;
import java.io.File;
import java.util.ArrayList;
import java.util.Locale;

/**
 * "Hey CCC" wake word (v2.3). Foreground service (microphone type) that
 * keyword-spots with the phone SpeechRecognizer in a restart loop
 * (partial + final results, bn-BD/en). This is NOT a dedicated low-power
 * wake-word engine: it keeps the recognizer cycling, so it uses battery
 * and may beep on some phones — Settings says so plainly.
 *
 * On wake: vibrate, show the orb listen overlay, record the command
 * (5 s minimum, extends while speaking via amplitude silence detection,
 * 30 s cap), transcribe with Gemini (Banglish), run it as a task.
 * Listening pauses while a task runs, voice commands are on, or a
 * dictation/command recording holds the mic, and resumes afterwards.
 */
public class WakeWordService extends Service {
    public static final String ACTION_STOP = "com.walid.phoneagent.WAKE_STOP";
    public static volatile boolean running = false;
    public static volatile String status = "off";
    private static volatile WakeWordService instance;

    private final Handler main = new Handler(Looper.getMainLooper());
    private Prefs prefs;
    private SpeechRecognizer recognizer;
    private boolean listening = false;
    private boolean capturing = false; // recording/transcribing a command
    private boolean fallbackCapture = false; // recognizer capturing command text
    private int errorStreak = 0;
    private long cooldownUntil = 0;
    private AudioRecorder recorder;
    private WindowManager wm;
    private LinearLayout overlay;
    private TextView overlayText;
    private OrbView overlayOrb;

    public static void start(Context c) {
        Intent i = new Intent(c, WakeWordService.class);
        if (Build.VERSION.SDK_INT >= 26) c.startForegroundService(i);
        else c.startService(i);
    }
    public static void stop(Context c) {
        c.startService(new Intent(c, WakeWordService.class).setAction(ACTION_STOP));
    }
    /** Dictation is about to take the mic: release the recognizer now. */
    public static void pauseForMic() {
        WakeWordService s = instance;
        if (s != null) s.main.post(s::cancelRecognizer);
    }

    @Override public IBinder onBind(Intent intent) { return null; }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        prefs = new Prefs(this);
        Ui.configure(this, prefs);
        if (intent != null && ACTION_STOP.equals(intent.getAction())) {
            prefs.setWakeEnabled(false);
            shutdown();
            return START_NOT_STICKY;
        }
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO)
                != PackageManager.PERMISSION_GRANTED) {
            toast("No microphone permission — the wake word could not turn on. "
                + "Grant the permission in Settings and turn it on again.");
            prefs.setWakeEnabled(false);
            stopSelf();
            return START_NOT_STICKY;
        }
        instance = this;
        running = true;
        startForegroundCompat("Listening for “Hey CCC” — go ahead…");
        setStatus("listening");
        main.removeCallbacks(busyPoll);
        main.post(busyPoll);
        scheduleListen(300);
        return START_NOT_STICKY;
    }

    private void shutdown() {
        running = false;
        setStatus("off");
        main.removeCallbacksAndMessages(null);
        cancelRecognizer();
        try { if (recognizer != null) recognizer.destroy(); } catch (Exception ignored) {}
        recognizer = null;
        if (recorder != null) recorder.cancel();
        removeOverlay();
        if (instance == this) instance = null;
        stopForeground(true);
        stopSelf();
    }

    @Override public void onDestroy() {
        running = false;
        if (instance == this) instance = null;
        main.removeCallbacksAndMessages(null);
        cancelRecognizer();
        try { if (recognizer != null) recognizer.destroy(); } catch (Exception ignored) {}
        if (recorder != null) recorder.cancel();
        removeOverlay();
        super.onDestroy();
    }

    private void setStatus(String s) { status = s; }

    /** Pause spotting while the mic/task belongs to something else. */
    private boolean busyElsewhere() {
        return AgentService.running || AgentService.voiceOn || AudioRecorder.active;
    }
    private final Runnable busyPoll = new Runnable() {
        @Override public void run() {
            if (!running) return;
            if (!capturing) {
                if (busyElsewhere()) {
                    if (listening) cancelRecognizer();
                    setStatus("paused");
                    updateNotification("Wake word paused — a task/dictation is running");
                } else if (!listening) {
                    setStatus("listening");
                    updateNotification("Listening for “Hey CCC” — go ahead…");
                    scheduleListen(200);
                }
            }
            main.postDelayed(this, 800);
        }
    };

    // ---------- keyword spotting ----------

    private void createRecognizer() {
        try { if (recognizer != null) recognizer.destroy(); } catch (Exception ignored) {}
        recognizer = SpeechRecognizer.createSpeechRecognizer(this);
        recognizer.setRecognitionListener(new RecognitionListener() {
            @Override public void onReadyForSpeech(Bundle p) { listening = true; }
            @Override public void onBeginningOfSpeech() {}
            @Override public void onRmsChanged(float rms) {
                if (overlayOrb != null) overlayOrb.setLevel(rms);
            }
            @Override public void onBufferReceived(byte[] b) {}
            @Override public void onEndOfSpeech() { listening = false; }
            @Override public void onError(int error) {
                listening = false;
                if (!running) return;
                if (fallbackCapture) { fallbackFailed("nothing was heard"); return; }
                if (capturing) return;
                errorStreak++;
                long delay;
                switch (error) {
                    case SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS:
                        toast("No microphone permission — wake word is off.");
                        prefs.setWakeEnabled(false);
                        shutdown();
                        return;
                    case SpeechRecognizer.ERROR_NO_MATCH:
                    case SpeechRecognizer.ERROR_SPEECH_TIMEOUT:
                        delay = 250; break;
                    case SpeechRecognizer.ERROR_RECOGNIZER_BUSY:
                        delay = 900; break;
                    case SpeechRecognizer.ERROR_NETWORK:
                    case SpeechRecognizer.ERROR_NETWORK_TIMEOUT:
                        delay = 2500; break;
                    case SpeechRecognizer.ERROR_AUDIO:
                    case SpeechRecognizer.ERROR_CLIENT:
                        delay = 1000;
                        if (errorStreak >= 3) { createRecognizer(); errorStreak = 0; }
                        break;
                    default: delay = 1200; break;
                }
                scheduleListen(delay);
            }
            @Override public void onResults(Bundle results) {
                listening = false;
                errorStreak = 0;
                ArrayList<String> heard = results == null ? null
                    : results.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
                String text = heard == null || heard.isEmpty() ? "" : heard.get(0);
                if (fallbackCapture) { fallbackCapture = false; onCommandText(text); return; }
                if (!capturing && checkWake(text, true)) return;
                scheduleListen(250);
            }
            @Override public void onPartialResults(Bundle partial) {
                if (capturing || fallbackCapture) return;
                ArrayList<String> heard = partial == null ? null
                    : partial.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
                if (heard != null && !heard.isEmpty()) checkWake(heard.get(0), false);
            }
            @Override public void onEvent(int type, android.os.Bundle p) {}
        });
    }

    private void cancelRecognizer() {
        listening = false;
        try { if (recognizer != null) recognizer.cancel(); } catch (Exception ignored) {}
    }

    private void scheduleListen(long delayMs) {
        if (!running || capturing) return;
        main.postDelayed(() -> {
            if (!running || capturing || listening) return;
            if (busyElsewhere()) return; // busyPoll resumes us
            if (recognizer == null) {
                if (!SpeechRecognizer.isRecognitionAvailable(this)) {
                    toast("This phone has no speech recognition — the wake word will not work.");
                    prefs.setWakeEnabled(false);
                    shutdown();
                    return;
                }
                createRecognizer();
            }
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
                i.putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 1200);
                i.putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 800);
                i.putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS, 300);
                recognizer.startListening(i);
                listening = true;
            } catch (Exception e) {
                listening = false;
                scheduleListen(1500);
            }
        }, delayMs);
    }

    /** Returns true if wake fired. Partial results only fire when the
     *  utterance ends at the wake phrase (command not started yet). */
    private boolean checkWake(String heard, boolean isFinal) {
        if (heard == null || System.currentTimeMillis() < cooldownUntil) return false;
        String custom = prefs.wakeCustom();
        String sensitivity = prefs.wakeSensitivity();
        if (!matchesWake(heard, custom, sensitivity)) return false;
        String remainder = extractRemainder(heard, custom);
        if (!isFinal && !remainder.isEmpty()) return false; // wait for final
        onWake(remainder);
        return true;
    }

    private void onWake(String remainder) {
        capturing = true;
        setStatus("command");
        cancelRecognizer();
        vibrate();
        showOverlay("Listening… say a command");
        // "Hey CCC, open calculator" in one breath: run it directly.
        if (remainder.split(" ").length >= 2) {
            onCommandText(remainder);
            return;
        }
        if (prefs.geminiKey().trim().isEmpty()) {
            // No Gemini key: capture the command with the phone recognizer.
            setOverlayText("Listening… say a command (phone recognition)");
            startFallbackCapture();
            return;
        }
        recorder = new AudioRecorder();
        boolean ok = recorder.start(this, new AudioRecorder.Listener() {
            @Override public void onLevel(float level, long elapsedMs) {
                if (overlayOrb != null) overlayOrb.setLevel(level * 10f);
                setOverlayText("Listening… " + (elapsedMs / 1000) + "s"
                    + "  (stops on its own when you pause)");
            }
            @Override public void onStopped(File file, long elapsedMs, String reason) {
                transcribeCommand(file);
            }
            @Override public void onError(String msg) {
                setOverlayText(msg + " Say it again…");
                startFallbackCapture();
            }
        }, 5000, 1800, 30000, 5000); // 5s min, extends while speaking, 30s cap
        if (!ok) startFallbackCapture();
    }

    private void transcribeCommand(File file) {
        setStatus("transcribing");
        setOverlayText("Understanding… (Gemini transcription)");
        new Thread(() -> {
            String text = null, error = null;
            try {
                text = new LlmClient(prefs).transcribeAudio(file);
            } catch (Exception e) {
                error = e.getMessage();
            } finally {
                file.delete();
            }
            final String fText = text, fError = error;
            main.post(() -> {
                if (!running) return;
                if (fText != null && !fText.trim().isEmpty()) {
                    onCommandText(stripLeadingWake(fText));
                } else {
                    setOverlayText((fError != null ? fError : "Nothing was heard.")
                        + " Say it again…");
                    startFallbackCapture();
                }
            });
        }, "tappilot-wake-transcribe").start();
    }

    /** Phone-recognizer capture of the command (no Gemini key / failure). */
    private void startFallbackCapture() {
        if (!running) return;
        fallbackCapture = true;
        main.postDelayed(() -> {
            if (!running || !fallbackCapture) return;
            if (recognizer == null) createRecognizer();
            try {
                Intent i = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
                i.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL,
                    RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
                i.putExtra(RecognizerIntent.EXTRA_LANGUAGE, "bn-BD");
                i.putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, "bn-BD");
                i.putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true);
                i.putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 1600);
                i.putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 1000);
                recognizer.startListening(i);
                listening = true;
            } catch (Exception e) {
                fallbackFailed(e.getMessage());
            }
        }, 350);
    }
    private void fallbackFailed(String why) {
        fallbackCapture = false;
        setOverlayText("The command was not heard (" + why + "). Say “Hey CCC” again.");
        finishCapture(1600);
    }

    private void onCommandText(String raw) {
        String command = raw == null ? "" : stripLeadingWake(raw.trim());
        if (command.length() < 2) { fallbackFailed("empty command"); return; }
        setOverlayText("▶ " + command);
        AgentService.wakeTask(this, command);
        finishCapture(1400);
    }

    private void finishCapture(long overlayMs) {
        cooldownUntil = System.currentTimeMillis() + 2000;
        main.postDelayed(() -> {
            capturing = false;
            removeOverlay();
            setStatus(busyElsewhere() ? "paused" : "listening");
            scheduleListen(300);
        }, overlayMs);
    }

    private void vibrate() {
        try {
            Vibrator v = (Vibrator) getSystemService(VIBRATOR_SERVICE);
            if (v != null) v.vibrate(VibrationEffect.createOneShot(140,
                VibrationEffect.DEFAULT_AMPLITUDE));
        } catch (Exception ignored) {}
    }

    // ---------- overlay orb ----------

    private void showOverlay(String text) {
        if (!Settings.canDrawOverlays(this)) {
            toast("🎙 " + text);
            updateNotification(text);
            return;
        }
        main.post(() -> {
            try {
                removeOverlay();
                Ui.configure(this, prefs);
                wm = (WindowManager) getSystemService(WINDOW_SERVICE);
                LinearLayout panel = new LinearLayout(this);
                panel.setOrientation(LinearLayout.VERTICAL);
                panel.setGravity(Gravity.CENTER_HORIZONTAL);
                panel.setBackground(Ui.surface(this, 22));
                panel.setElevation(Ui.dp(this, 12));
                int pad = Ui.dp(this, 16);
                panel.setPadding(pad, pad, pad, pad);
                overlayOrb = new OrbView(this);
                overlayOrb.setVoiceState(1);
                panel.addView(overlayOrb, new LinearLayout.LayoutParams(
                    Ui.dp(this, 110), Ui.dp(this, 110)));
                overlayText = Ui.text(this, text, 15, Ui.TEXT, true);
                overlayText.setGravity(Gravity.CENTER);
                panel.addView(overlayText);
                Button cancel = Ui.button(this, "Cancel", false);
                cancel.setOnClickListener(v -> {
                    if (recorder != null) recorder.cancel();
                    fallbackCapture = false;
                    cancelRecognizer();
                    finishCapture(0);
                });
                panel.addView(cancel);
                overlay = panel;
                int type = Build.VERSION.SDK_INT >= 26
                    ? WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                    : WindowManager.LayoutParams.TYPE_PHONE;
                WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                    (int) (getResources().getDisplayMetrics().widthPixels * 0.86),
                    WindowManager.LayoutParams.WRAP_CONTENT, type,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE, PixelFormat.TRANSLUCENT);
                lp.gravity = Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL;
                lp.y = Ui.dp(this, 90);
                wm.addView(panel, lp);
            } catch (Exception e) {
                toast("🎙 " + text);
            }
        });
    }
    private void setOverlayText(String text) {
        main.post(() -> { if (overlayText != null) overlayText.setText(text); });
        updateNotification(text);
    }
    private void removeOverlay() {
        try { if (wm != null && overlay != null) wm.removeView(overlay); }
        catch (Exception ignored) {}
        overlay = null; overlayText = null; overlayOrb = null;
    }

    // ---------- notification / foreground ----------

    private void startForegroundCompat(String text) {
        try {
            if (Build.VERSION.SDK_INT >= 29) {
                startForeground(2, buildNotification(text),
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE);
            } else {
                startForeground(2, buildNotification(text));
            }
        } catch (Exception e) {
            try { startForeground(2, buildNotification(text)); } catch (Exception ignored) {}
        }
    }
    private Notification buildNotification(String text) {
        String channel = "phone_agent_wake";
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (Build.VERSION.SDK_INT >= 26) {
            nm.createNotificationChannel(new NotificationChannel(
                channel, "Hey CCC wake word", NotificationManager.IMPORTANCE_LOW));
        }
        Intent open = new Intent(this, MainActivity.class);
        PendingIntent openPi = PendingIntent.getActivity(this, 11, open,
            PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Intent off = new Intent(this, WakeWordService.class).setAction(ACTION_STOP);
        PendingIntent offPi = PendingIntent.getService(this, 12, off,
            PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Notification.Builder b = Build.VERSION.SDK_INT >= 26
            ? new Notification.Builder(this, channel) : new Notification.Builder(this);
        return b.setContentTitle("TapPilotX — Hey CCC")
            .setContentText(text)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentIntent(openPi)
            .addAction(android.R.drawable.ic_media_pause, "Wake off", offPi)
            .setOngoing(true)
            .build();
    }
    private void updateNotification(String text) {
        if (!running) return;
        try {
            NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
            nm.notify(2, buildNotification(text));
        } catch (Exception ignored) {}
    }
    private void toast(String s) {
        main.post(() -> Toast.makeText(this, s, Toast.LENGTH_LONG).show());
    }

    // ---------- wake phrase matching ----------
    // Default wake word: "Hey CCC". Recognizers hear it many ways, so the
    // built-in variants are: hey ccc / hey si si si / hey see see see / ccc
    // (plus c c c, sisisi and Bangla-script forms). A custom phrase from
    // Settings matches in addition to these.

    static final String[] VARIANTS = {
        "hey ccc", "hey si si si", "hey see see see", "hey c c c",
        "hey sisisi", "hey sisi si", "ccc", "si si si", "see see see",
        "c c c", "sisisi", "হেই সিসিসি", "হে সিসিসি", "সিসিসি", "হেই সি সি সি"
    };
    private static final String[] STRICT_VARIANTS = {
        "hey ccc", "hey si si si", "hey see see see", "hey c c c", "হেই সিসিসি"
    };

    static String normalize(String s) {
        if (s == null) return "";
        return s.toLowerCase(Locale.US)
            .replaceAll("[.,!?।;:'\"()\\[\\]]", " ")
            .replaceAll("\\s+", " ").trim();
    }

    static boolean matchesWake(String heard, String custom, String sensitivity) {
        String n = normalize(heard);
        if (n.isEmpty()) return false;
        String c = normalize(custom);
        if ("strict".equals(sensitivity)) {
            if (!c.isEmpty() && n.equals(c)) return true;
            for (String v : STRICT_VARIANTS) if (n.equals(v)) return true;
            return false;
        }
        if (!c.isEmpty() && containsPhrase(n, c)) return true;
        for (String v : VARIANTS) if (containsPhrase(n, v)) return true;
        if ("loose".equals(sensitivity)) {
            String[] toks = n.split(" ");
            int siLike = 0;
            for (String t : toks) {
                if (t.equals("ccc") || t.equals("cc") || t.equals("cccc")
                        || t.equals("sisisi") || t.equals("sisi") || t.equals("cici")
                        || t.equals("সিসিসি")) return true;
                if (t.equals("si") || t.equals("see") || t.equals("ci")
                        || t.equals("সি")) siLike++;
            }
            if (siLike >= 2) return true;
            // Fuzzy custom phrase: any token within edit distance 1 of a
            // long custom token.
            if (!c.isEmpty()) {
                for (String ct : c.split(" ")) {
                    if (ct.length() < 4) continue;
                    for (String t : toks) if (editDistance(t, ct) <= 1) return true;
                }
            }
        }
        return false;
    }

    private static boolean containsPhrase(String n, String phrase) {
        return n.equals(phrase) || n.startsWith(phrase + " ")
            || n.endsWith(" " + phrase) || n.contains(" " + phrase + " ");
    }

    /** Command words after the wake phrase, "" if none. */
    static String extractRemainder(String heard, String custom) {
        String n = normalize(heard);
        String best = "";
        int bestEnd = -1;
        String c = normalize(custom);
        java.util.List<String> phrases = new ArrayList<>();
        if (!c.isEmpty()) phrases.add(c);
        for (String v : VARIANTS) phrases.add(v);
        for (String p : phrases) {
            int idx = (" " + n + " ").indexOf(" " + p + " ");
            if (idx >= 0) {
                int end = idx + p.length(); // index into n of phrase end
                if (end > bestEnd) {
                    bestEnd = end;
                    best = n.substring(Math.min(end, n.length())).trim();
                }
            }
        }
        return best;
    }

    static String stripLeadingWake(String text) {
        String n = normalize(text);
        String rest = extractRemainder(text, "");
        // Only strip when the wake phrase is at the very start.
        for (String v : VARIANTS) {
            if (n.equals(v)) return "";
            if (n.startsWith(v + " ")) return rest;
        }
        return text.trim();
    }

    private static int editDistance(String a, String b) {
        int[][] d = new int[a.length() + 1][b.length() + 1];
        for (int i = 0; i <= a.length(); i++) d[i][0] = i;
        for (int j = 0; j <= b.length(); j++) d[0][j] = j;
        for (int i = 1; i <= a.length(); i++)
            for (int j = 1; j <= b.length(); j++) {
                int cost = a.charAt(i - 1) == b.charAt(j - 1) ? 0 : 1;
                d[i][j] = Math.min(Math.min(d[i - 1][j] + 1, d[i][j - 1] + 1),
                    d[i - 1][j - 1] + cost);
            }
        return d[a.length()][b.length()];
    }
}
