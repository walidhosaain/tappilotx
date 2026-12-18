package com.walid.phoneagent;

import android.content.ComponentName;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.speech.RecognitionListener;
import android.speech.RecognitionService;
import android.speech.SpeechRecognizer;
import java.util.ArrayList;
import java.util.List;

/**
 * Recognition service required for the default-assistant role (v2.3).
 * Real delegating implementation: forwards listening to another installed
 * recognition service (e.g. Google's), never to itself, and relays the
 * callbacks. If no other recognizer exists it reports an error instead of
 * looping. TapPilotX's own dictation does not use this service — it
 * records audio and transcribes with Gemini (fallback: recognizer).
 */
public class PhoneRecognitionService extends RecognitionService {
    private final Handler main = new Handler(Looper.getMainLooper());
    private SpeechRecognizer delegate;

    @Override protected void onStartListening(Intent recognizerIntent, Callback callback) {
        main.post(() -> {
            ComponentName other = findOtherRecognizer();
            if (other == null) {
                safeError(callback, SpeechRecognizer.ERROR_CLIENT);
                return;
            }
            try {
                destroyDelegate();
                delegate = SpeechRecognizer.createSpeechRecognizer(this, other);
                delegate.setRecognitionListener(new RecognitionListener() {
                    @Override public void onReadyForSpeech(Bundle p) {
                        try { callback.readyForSpeech(p); } catch (Exception ignored) {}
                    }
                    @Override public void onBeginningOfSpeech() {
                        try { callback.beginningOfSpeech(); } catch (Exception ignored) {}
                    }
                    @Override public void onRmsChanged(float rms) {
                        try { callback.rmsChanged(rms); } catch (Exception ignored) {}
                    }
                    @Override public void onBufferReceived(byte[] b) {
                        try { callback.bufferReceived(b); } catch (Exception ignored) {}
                    }
                    @Override public void onEndOfSpeech() {
                        try { callback.endOfSpeech(); } catch (Exception ignored) {}
                    }
                    @Override public void onError(int error) { safeError(callback, error); }
                    @Override public void onResults(Bundle results) {
                        try { callback.results(results); } catch (Exception ignored) {}
                    }
                    @Override public void onPartialResults(Bundle partial) {
                        try { callback.partialResults(partial); } catch (Exception ignored) {}
                    }
                    @Override public void onEvent(int type, Bundle p) {}
                });
                Intent i = new Intent(recognizerIntent);
                if (!i.hasExtra(android.speech.RecognizerIntent.EXTRA_LANGUAGE)) {
                    i.putExtra(android.speech.RecognizerIntent.EXTRA_LANGUAGE, "bn-BD");
                    ArrayList<String> extra = new ArrayList<>();
                    extra.add("en-US"); extra.add("bn-BD");
                    i.putExtra("android.speech.extra.ADDITIONAL_LANGUAGES", extra);
                }
                delegate.startListening(i);
            } catch (Exception e) {
                safeError(callback, SpeechRecognizer.ERROR_CLIENT);
            }
        });
    }

    @Override protected void onCancel(Callback callback) {
        main.post(() -> { try { if (delegate != null) delegate.cancel(); }
            catch (Exception ignored) {} });
    }

    @Override protected void onStopListening(Callback callback) {
        main.post(() -> { try { if (delegate != null) delegate.stopListening(); }
            catch (Exception ignored) {} });
    }

    @Override public void onDestroy() {
        destroyDelegate();
        super.onDestroy();
    }

    private void destroyDelegate() {
        try { if (delegate != null) delegate.destroy(); } catch (Exception ignored) {}
        delegate = null;
    }

    private void safeError(Callback callback, int error) {
        try { callback.error(error); } catch (Exception ignored) {}
    }

    private ComponentName findOtherRecognizer() {
        try {
            Intent query = new Intent(RecognitionService.SERVICE_INTERFACE);
            List<ResolveInfo> list = getPackageManager()
                .queryIntentServices(query, PackageManager.GET_META_DATA);
            ComponentName fallback = null;
            for (ResolveInfo ri : list) {
                if (ri.serviceInfo == null) continue;
                if (getPackageName().equals(ri.serviceInfo.packageName)) continue;
                ComponentName cn = new ComponentName(
                    ri.serviceInfo.packageName, ri.serviceInfo.name);
                // Prefer Google's recognizer when present.
                if (ri.serviceInfo.packageName.contains("google")) return cn;
                if (fallback == null) fallback = cn;
            }
            return fallback;
        } catch (Exception e) {
            return null;
        }
    }
}
