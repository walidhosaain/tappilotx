# Phone Agent v3.12 — Testing Report
Date: 2026-12-18. versionCode 23 / 3.12, com.walid.phoneagent, same signer as v3.11 (installs over, settings/key preserved).

## Changes
- Mouse arrow replaced with tiny dot pointer (Option 1): ~8dp white dot + thin ring, centre = exact tap point, smooth glide, hover ring, click ripple, scroll chevrons.
- Clicked button BLINKS: highlight ring pulse over the target element bounds (650ms) + ripple on every click/long-click (incl. YouTube Skip / Play Store Install / flow clicks via same ripple path).
- LIVE SCREEN vision EVERY step: screenshot sent to Gemini each step with red numbered set-of-marks badges (badge N = element [N]); model looks at image, clicks by badge index; coordinate tap (nx,ny 0-1000) only for unmarked canvas/game targets. Password screens never screenshotted; vision failure falls back to text elements.
- Pre-click fresh verify: after dot glides, re-snapshot; target vanished -> click blocked, re-analyse; target moved -> dot follows to new exact centre. Existing pre-tap stable/mismatch, confidence gate, node semantic click + gesture fallback at fresh bounds centre, verify-after-action, loop escape, YouTube ad-type, Play Store sponsored/variant guard all preserved.
- All other features preserved: start-word, stop-all offline/online, queue, memory, Deep Research, scheduled, Hey CCC, Shizuku-only, Keystore key.

## Tests actually done
- Compile + full manual pipeline (aapt2/javac/d8/zipalign/apksigner) PASS.
- aapt2 badging: com.walid.phoneagent v23/3.12, launcher MainActivity.
- Signer cert SHA-256 identical to v3.11 backup (verified both APKs).

## Honest limits — NOT phone-tested
- Dot size/blink look, live-vision accuracy, YouTube/Play Store tasks unverified on phone.
- Vision every step uses more Gemini quota than before (auto model-switch still on); steps may be slower.
- 100% accuracy cannot be guaranteed; badge-index grounding + fresh verify should cut wrong clicks sharply.
- Screenshot needs Android 11+ accessibility screenshot; secure/password screens fall back to text.
