package com.walid.phoneagent;

import android.content.Context;
import android.media.MediaRecorder;
import android.os.Handler;
import android.os.Looper;
import java.io.File;

/**
 * Short voice recording for Gemini transcription (v2.3 dictation + wake
 * command). MediaRecorder MPEG-4/AAC (.m4a), 16 kHz mono — small files,
 * good enough for speech. Polls getMaxAmplitude() for the live level UI
 * and silence auto-stop. One recording at a time app-wide ({@link #active}
 * is what the wake-word service checks to avoid mic conflicts).
 */
public class AudioRecorder {
    public static volatile boolean active = false;

    public interface Listener {
        /** level 0..1 (smoothed), elapsed ms since start. Main thread. */
        void onLevel(float level, long elapsedMs);
        /** Recording finished (manual stop, silence, or cap). Main thread. */
        void onStopped(File file, long elapsedMs, String reason);
        void onError(String message);
    }

    private static final int SILENCE_AMP = 900; // maxAmplitude 0..32767

    private final Handler main = new Handler(Looper.getMainLooper());
    private MediaRecorder recorder;
    private File file;
    private Listener listener;
    private long startedAt, lastVoiceAt;
    private boolean heardVoice, finished;
    private long minMs, silenceMs, maxMs, noVoiceMs;
    private float smoothed;

    /**
     * @param minMs     never auto-stop before this (wake command: 5000)
     * @param silenceMs stop after this much silence once speech was heard
     * @param maxMs     hard cap (wake command: 30000, dictation: 60000)
     * @param noVoiceMs stop if nothing was heard at all by then
     */
    public boolean start(Context ctx, Listener l, long minMs, long silenceMs,
                         long maxMs, long noVoiceMs) {
        if (active) { l.onError("The microphone is busy with another task right now."); return false; }
        this.listener = l;
        this.minMs = minMs; this.silenceMs = silenceMs;
        this.maxMs = maxMs; this.noVoiceMs = noVoiceMs;
        try {
            file = new File(ctx.getCacheDir(),
                "voice-" + System.currentTimeMillis() + ".m4a");
            recorder = new MediaRecorder();
            recorder.setAudioSource(MediaRecorder.AudioSource.MIC);
            recorder.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4);
            recorder.setAudioEncoder(MediaRecorder.AudioEncoder.AAC);
            recorder.setAudioSamplingRate(16000);
            recorder.setAudioChannels(1);
            recorder.setAudioEncodingBitRate(48000);
            recorder.setOutputFile(file.getAbsolutePath());
            recorder.prepare();
            recorder.start();
        } catch (Exception e) {
            cleanup(false);
            l.onError("Recording could not start: " + e.getMessage()
                + " — check the microphone permission.");
            return false;
        }
        active = true;
        finished = false;
        heardVoice = false;
        smoothed = 0f;
        startedAt = System.currentTimeMillis();
        lastVoiceAt = startedAt;
        main.postDelayed(this::poll, 120);
        return true;
    }

    private void poll() {
        if (finished || recorder == null) return;
        long now = System.currentTimeMillis();
        long elapsed = now - startedAt;
        int amp = 0;
        try { amp = recorder.getMaxAmplitude(); } catch (Exception ignored) {}
        if (amp > SILENCE_AMP) { heardVoice = true; lastVoiceAt = now; }
        float level = Math.min(1f, amp / 12000f);
        smoothed = Math.max(level, smoothed * 0.72f);
        if (listener != null) listener.onLevel(smoothed, elapsed);
        if (elapsed >= maxMs) { stopInternal("max"); return; }
        if (heardVoice && elapsed >= minMs && now - lastVoiceAt >= silenceMs) {
            stopInternal("silence"); return;
        }
        if (!heardVoice && elapsed >= Math.max(minMs, noVoiceMs)) {
            stopInternal("no-voice"); return;
        }
        main.postDelayed(this::poll, 120);
    }

    /** Manual stop (tap Stop). Delivers onStopped. */
    public void stop() { stopInternal("manual"); }

    /** Cancel: no callback, file deleted. */
    public void cancel() {
        if (finished) return;
        finished = true;
        cleanup(true);
    }

    public boolean isRecording() { return !finished && recorder != null; }

    private void stopInternal(String reason) {
        if (finished) return;
        finished = true;
        long elapsed = System.currentTimeMillis() - startedAt;
        File f = file;
        boolean ok = true;
        try { if (recorder != null) recorder.stop(); }
        catch (Exception e) { ok = false; } // e.g. stopped too fast, no frames
        cleanup(false);
        if (listener == null) return;
        if (!ok || f == null || !f.exists() || f.length() < 800) {
            if (f != null) f.delete();
            listener.onError("Nothing was heard — speak again, closer to the mic.");
        } else {
            listener.onStopped(f, elapsed, reason);
        }
    }

    private void cleanup(boolean deleteFile) {
        main.removeCallbacksAndMessages(null);
        try { if (recorder != null) { recorder.reset(); recorder.release(); } }
        catch (Exception ignored) {}
        recorder = null;
        active = false;
        if (deleteFile && file != null) file.delete();
    }
}
