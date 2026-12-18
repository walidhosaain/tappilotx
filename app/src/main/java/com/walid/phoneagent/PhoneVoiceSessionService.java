package com.walid.phoneagent;

import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.service.voice.VoiceInteractionSession;
import android.service.voice.VoiceInteractionSessionService;

/**
 * Assist session (v2.3): immediately hands over to MainActivity with the
 * "listen" extra, which opens the orb dictation UI and auto-starts
 * recording into the task box for review. No spoken reply (listen-only).
 */
public class PhoneVoiceSessionService extends VoiceInteractionSessionService {
    @Override public VoiceInteractionSession onNewSession(Bundle args) {
        return new Session(this);
    }

    static class Session extends VoiceInteractionSession {
        Session(Context context) { super(context); }

        @Override public void onShow(Bundle args, int showFlags) {
            super.onShow(args, showFlags);
            openListen();
        }

        @Override public void onHandleAssist(Bundle data,
                android.app.assist.AssistStructure structure,
                android.app.assist.AssistContent content) {
            openListen();
        }

        private void openListen() {
            try {
                Intent i = new Intent(getContext(), MainActivity.class)
                    .putExtra("listen", true)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                        | Intent.FLAG_ACTIVITY_CLEAR_TOP
                        | Intent.FLAG_ACTIVITY_SINGLE_TOP);
                startAssistantActivity(i);
            } catch (Exception e) {
                try {
                    Intent i = new Intent(getContext(), MainActivity.class)
                        .putExtra("listen", true)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    getContext().startActivity(i);
                } catch (Exception ignored) {}
            }
            finish();
        }
    }
}
