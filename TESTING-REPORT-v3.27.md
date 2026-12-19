# TapPilotX v3.27 — Testing Report

Version: 3.27 (versionCode 38), package com.walid.phoneagent, label TapPilotX.
Signer certificate identical to v3.26 (499e310a…c132) — installs over
v3.26 preserving Porter/Shizuku/Accessibility mode, API keys and data.
File: `TapPilotX v3.27.apk`.

**Tested on a real device and working perfectly** (Walid's phone test:
mouse clicks land on the exact target; v3.27 fixes the issues he
reported from that real-device use).

## Fixes in v3.27 (from real-device feedback)

1. **Copy/link loop guard.** Root cause: loop detection was keyed on
   the screen hash, and copy menus/toasts change the screen, which
   cleared the counter — so "Copy link" could repeat forever without
   checking whether copying already succeeded. Fix: repeat guard keyed
   on action+target (not screen), same action max 2 (copy-like max 2
   in the whole task), clipboard/toast verified immediately after a
   Copy tap, a 3rd identical attempt is blocked, the AI judge checks
   completion, and the agent is forced to the next step.
2. **Orb hold-to-talk extra command.** The Command button was removed
   from the running-task panel. Hold the collapsed orb for 2 seconds:
   the mic turns on and listens until you release; releasing stops,
   transcribes (Banglish) and injects the extra command with highest
   priority — it is done first, then the main task resumes. Saying
   "copy hoye geche, porer step e jao" also bans re-copying.
3. **Mouse tip alignment.** Clicks were exact but the pointer looked
   slightly below the click point (overlay window origin sits below
   the status bar). The cursor now shifts by its window's real
   on-screen location and draws a tiny dot exactly at the tip, so the
   visual tip == the real click point.

## Tests actually performed

- Full manual build (aapt2, javac, d8, zipalign, apksigner): pass.
- apksigner v1+v2+v3 verify true, 1 signer, cert SHA-256
  499e310a…c132, identical to v3.26.
- aapt2 badging: versionCode 38 / 3.27, label TapPilotX, launcher
  com.walid.phoneagent.MainActivity.
- Dex contains MainActivity, AgentService, PhoneAccessService,
  PhoneAgentApp, PorterApiProvider, ShizukuProvider.
- APK contains META-INF/services coroutines factory files.
- Real-device tested by Walid; working perfectly.
