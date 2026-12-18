# Phone Agent v3.21 — Testing Report

Date: 2026-12-18
versionCode 32 / versionName 3.21, package com.walid.phoneagent
APK: phone-agent.apk, 279,593 bytes
SHA-256: d628ca6c71070a8ce04321e8de9ff00f379365a4842ff84a61b7bc0ffea6fe9d
Signer cert SHA-256: 499e310a…c132 (identical to v3.20 — installs over it,
API key/settings/data preserved)

## What changed (Walid: simplify, no hassle)

Removed completely:
- 6-digit wireless pairing code UI + AdbWireless ADB client
- USB debugging instructions / copy-command UI
- libadb / Conscrypt / SPAKE2 / BouncyCastle libraries and native .so files
  (APK back from ~4.1 MB to ~280 KB)
- Shell diagnostics: SHELL_OK echo, STEP/VERIFY lines, setup result logs,
  "Shizuku setup failed — see Log" toasts
- Wi-Fi permissions and the pairing-code receiver from the manifest

New simple connection (Settings → Accessibility and Shizuku):
- Mode selector at the top: **Shizuku | Accessibility** — choose which
  one runs the app. Choice is saved.
- Shizuku mode: status line + one **Shizuku permission toggle** +
  "Open Shizuku app". Toggle on → Allow in the Shizuku dialog (or enable
  Phone Agent inside the Shizuku app) → done, toggle green "On".
  Already allowed = never asked again.
- Accessibility mode: manual permission list with on/off state —
  Accessibility, Display over other apps, Battery unrestricted,
  Notifications, Microphone — each with its settings button when off.

Internal note (honest): task execution still uses the Accessibility
service. In Shizuku mode, after permission is granted, one quiet
command through the official Shizuku UserService switches Accessibility
on in the background so tasks can run. Nothing is shown, no diagnostics,
no repeated permission asks. If that silent enable ever fails, switching
the mode to Accessibility and turning it on manually always works.

## Verified in this build

- Full manual pipeline: aapt2 → javac → d8 (build-tools 35) → zipalign →
  apksigner sign + verify (v1+v2+v3) — pass
- aapt2 badging: versionCode 32 / 3.21, minSdk 26, targetSdk 34
- Signer cert identical to v3.20 (499e310a…c132)
- APK contents: single classes.dex, no native libs, no AdbWireless class
  in dex (grep count 0)
- Source grep clean: no "Pair with", "6-digit", "USB debugging",
  "SHELL_OK", STEP/VERIFY diagnostics in UI code

## Not verified (honest)

- Not phone-tested. Walid test: install over v3.20 → Settings →
  Accessibility and Shizuku → Shizuku mode → toggle on → Allow →
  green "On" + "Shizuku permission granted ✓" → give a YouTube task,
  reply "start". Also try Accessibility mode list states.
- Shizuku must be running (started in the Shizuku app) for the toggle
  to grant; after a phone restart Shizuku needs starting again there.
