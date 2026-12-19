# TapPilotX v3.29 — Testing Report

Version: 3.29 (versionCode 40), package com.walid.phoneagent, label TapPilotX.
File: `TapPilotX v3.29.apk`
SHA-256: 650bb6449543860ae088926b2c936006c3de71bb47a6a3733b953c2c771d57e1

**v3.29 is NOT phone-tested.** GitHub publish intentionally not done yet.

## Change
- Removed tap-hold / 2-second hold voice command from collapsed orb.
- Double-tap collapsed orb starts voice extra command.
- Single tap still opens panel after a short double-tap detection delay.
- Recording auto-stops after speech ends (1.8s silence), max 60s, no-voice stop 8s.
- Double-tap again while recording manually stops/transcribes.
- Extra command remains highest priority before main task.
- UI hints/README updated to double-tap wording.

## Audit
- Build succeeded: aapt2 -> javac -> d8 -> zipalign -> apksigner.
- Badging: versionCode 40 / 3.29, launcher MainActivity, minSdk 26, targetSdk 34.
- Same signer as v3.28: cert SHA-256 499e310a…c132; v1+v2+v3 verify true.
- Installs over v3.28 preserving key/data.
- Dex contains AgentService/MainActivity; META-INF/services present.
- Dex strings contain double-tap wording and no hold-orb instruction.

## Phone test owed
1. Start task, collapse panel to orb.
2. Single-tap orb: panel opens.
3. Double-tap orb: mic/listening starts without holding.
4. Speak extra command, pause: transcription injects and agent does it first.
5. Drag orb: moves, does not trigger voice.
