# TapPilotX v3.36 — Downloads/APK completion + unnamed-tap loop fix

VersionCode 47 / 3.36, same signer as v3.35 (installs over, key/data kept).
**Not phone-tested yet. NOT published to GitHub.**

## Problem (Walid screenshot, 2026-12-21)
Downloads already showed `Click_me_to_install_SnapTube_....apk` (27.51 MB,
"Just now"), but the task did not stop and no Yes/No approval appeared.
Overlay repeatedly showed "Tapping android.view.Vi...".

## Root causes
- Deterministic completion only knew YouTube playback and Play Store
  installing; a finished browser/Downloads APK was not end-state evidence.
- Unnamed accessibility elements fell back to their raw class name
  (`android.view.View`) as the label, which leaked into the overlay.
- Repeat guards keyed on element index + screen hash; Downloads rows
  shift indices/hash between snapshots, resetting the guard.

## Fix
- Downloads evidence check every step: matching `.apk` in Downloads =
  download-only task auto-completes; install/open/ambiguous filename =
  Yes/No completion approval popup instead of repeated row taps.
- Unnamed tap guard keyed by package + class + coarse bounds: 3rd
  no-progress unnamed tap never executes; judge/Downloads evidence,
  then Yes/No approval, timeout stops without verified-complete mark.
- Raw Android class names sanitized from overlay/action summary
  ("Tapping item…" / "Tapping…", never `android.view.View`).

## Audit (VM)
- apksigner v1+v2+v3 true; signer cert SHA-256 identical to v3.35
  (499e310a…c132); zipalign OK; resources.arsc STORED.
- Badging com.walid.phoneagent 47/3.36, label TapPilotX, launchable
  MainActivity; dex contains downloads evidence + approval text;
  META-INF/services coroutines present.
- APK 1,594,678 bytes, SHA-256 366944f0…b3f7c4.
- Source zip excludes build/signer (no keystore/password/secrets).

## Phone test
Install over v3.35, repeat the SnapTube download task. Expected: when
the .apk appears in Downloads it stops itself (download-only) or asks
"Kaj ta ki shesh korbo?" Yes/No (install task); no repeated
"Tapping android.view..." overlay.
