# TapPilotX v3.28 — Testing Report

Version: 3.28 (versionCode 39), package com.walid.phoneagent, label TapPilotX.
Signer certificate identical to v3.27/v3.26 (499e310a…c132) — installs over
v3.27 preserving Porter/Shizuku/Accessibility mode, API keys and data.
File: `TapPilotX v3.28.apk`
SHA-256: f443f0f72368feff8528c06c3c4b6e067a155c80afd80fabe66b218797222d96

**v3.28 is NOT phone-tested.** It is a proactive audit fix of v3.27, built
and verified statically only (below). Walid still needs to test it on his
phone. The v3.27 fixes themselves came from his real-device feedback
(mouse clicks landing exact but the pointer looking slightly below the
click point, the copy-link loop, and removing the Command option) — that
feedback was about the build he tested before v3.27, not proof that
v3.27/v3.28 already work perfectly on device.

## Why v3.28 exists — real bugs found auditing v3.27

1. **Repeat guard was over-broad and would break normal tasks.** The
   v3.27 guard key was action+target-label+text only — no element index,
   no coordinates, no screen. So a 3rd `scroll_down`, a 3rd coordinate
   tap at three different places (empty label), a 3rd Enter, or a 3rd
   tap on different same-label elements (e.g. "Download") within 8 steps
   was blocked, banned for the whole task, and sent to the AI judge
   (repeatedly, on every re-proposal). Fix: copy-like actions stay
   screen-independent with max 2 executed taps per task; other actions
   are keyed on action+target+index/coordinate-bucket+screen, so repeats
   on a changed screen or at a different place are legitimate progress,
   not loops. Scroll/swipe/ime/key repeats keep their existing streak
   and same-screen loop-escape guards. The judge is no longer re-asked
   for an already-banned action.
2. **Copy verification trusted stale clipboard content.** Any non-empty
   clipboard after a Copy tap counted as "verified", even if it was old
   content and the tap had missed — then re-copy was banned for the
   whole task. Fix: the clipboard is captured before the first copy tap
   and copy is verified only if the clipboard *changed* (or a "copied"
   toast shows); unchanged clipboard tells the agent to verify content
   with `action=clipboard` before any repeat. The 2-copy budget now
   counts only copy taps that actually executed, so proposals blocked
   by confirm/pre-tap checks no longer burn it.
3. **Extra command could arrive too late to stop an in-flight step.**
   It was only drained when building the next prompt, so a Copy tap
   already proposed by the LLM would still execute once after Walid
   said "copy hoye geche, porer step e jao". Fix: the proposed action
   is not executed if an extra command is pending — checked both right
   after the LLM reply and again just before execution — and a pending
   extra command also skips that step's deterministic fast paths
   (YouTube skip, Play Store install, deterministic-complete, periodic
   judge) so it is drained and done first, then the main task resumes.
   "Copy hoye geche…" (done-words) bans re-copy; "copy kore porer step
   e jao" (do copy, then next) no longer falsely bans it; an explicit
   "abar copy koro / copy again" lifts the ban (highest priority).

## v3.27 parts audited and found correct (unchanged)

- Command button removed from the running-task panel; only Pause/Stop
  remain, and `refreshOverlayMic()` null-checks the removed button.
- Collapsed orb: hold 2s arms the mic (drag >8dp or early release
  cancels), listening continues until release (60s recorder cap),
  release stops and transcribes Banglish, injected as highest-priority
  extra command. Small fix only: orb voice state no longer stays stuck
  on "listening" if mic permission/recording/transcription fails, and a
  stale "tap overlay Command" toast now says hold the orb.
- Mouse tip: arrow tip and the new blue dot are drawn exactly at the
  click point, shifted by the cursor window's real on-screen location
  (`getLocationOnScreen`), which is mathematically the right correction
  whether the overlay origin sits below the status bar or at 0,0.

## Tests actually performed

- Full manual build (aapt2, javac, d8, zipalign, apksigner): pass.
- apksigner v1+v2+v3 verify true, 1 signer, cert SHA-256
  499e310a…c132, identical to v3.27 and v3.26.
- aapt2 badging: versionCode 39 / 3.28, label TapPilotX, launcher
  com.walid.phoneagent.MainActivity; manifest components present
  (PhoneAgentApp, MainActivity, PhoneAccessService, AgentService,
  PorterApiProvider, ShizukuProvider).
- Dex contains MainActivity, AgentService, PhoneAccessService,
  PhoneAgentApp, PorterApiProvider, ShizukuProvider.
- APK contains both META-INF/services coroutines factory files;
  zipalign check passes.
- Code audit of the v3.27 diff (AgentService.java + manifest) against
  Walid's 2026-12-19 spec, including AudioRecorder parameters and the
  overlay touch/update paths. No emulator or real-device run.

## Known residual risks (honest)

- One verified copy per task is still the default: a second *different*
  copy in the same task needs Walid to say "abar copy koro" (or a new
  task), otherwise the re-copy ban holds.
- Orb hold-to-talk records at most 60 seconds; a second hold during
  transcription of the first command is ignored.
- Non-copy loop detection still depends on the screen snapshot
  changing; volatile on-screen text can make a repeat look like
  progress (same as pre-v3.27 behaviour; copy is screen-independent).
- Not published to GitHub; local build only.
