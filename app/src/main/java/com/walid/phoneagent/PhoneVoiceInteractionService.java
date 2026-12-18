package com.walid.phoneagent;

import android.content.Intent;
import android.os.Bundle;
import android.service.voice.VoiceInteractionService;
import android.service.voice.VoiceInteractionSession;

/**
 * Default-assistant entry (v2.3). When the user picks TapPilotX as the
 * default assistant / voice input app (Settings guide in the app), the
 * system binds this service; an assist gesture shows a session
 * (PhoneVoiceSessionService) which opens MainActivity in listen mode.
 * Note: Android/OEM builds differ — some only allow Google Assistant as
 * the gesture assistant; then this still works as the voice-input app.
 */
public class PhoneVoiceInteractionService extends VoiceInteractionService {
    @Override public void onReady() {
        super.onReady();
        try { setDisabledShowContext(VoiceInteractionSession.SHOW_WITH_ASSIST | VoiceInteractionSession.SHOW_WITH_SCREENSHOT); }
        catch (Exception ignored) {}
    }

    @Override public void onLaunchVoiceAssistFromKeyguard() {
        // Locked phone: open the app (it will ask to unlock as needed).
        Intent i = new Intent(this, MainActivity.class)
            .putExtra("listen", true)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        startActivity(i);
    }

    @Override public void onPrepareToShowSession(Bundle args, int flags) {
        super.onPrepareToShowSession(args, flags);
    }
}
