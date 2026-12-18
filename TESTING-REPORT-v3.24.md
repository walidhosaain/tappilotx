# TapPilotX v3.24 — Testing Report

## What changed
- **Porter support (Shizuku alternative)**: official Porter SDK 0.9.1
  (`sdk` + `sdk-extras` + `protocol` from JitPack, pinned) integrated
  directly — `PorterClient.java` bridges the Kotlin-coroutines SDK from
  Java via `Continuation`, so tapping **Allow** in Porter's permission
  dialog resumes the request instantly: state flips to granted, shell
  verification (`id; echo PORTER_CONNECTION_OK`, exit 0) runs, then
  Accessibility is enabled — no polling anywhere in the permission path.
- Mode selector is now **Porter | Shizuku | Accessibility**; Porter is
  the default (existing Shizuku mode migrates to Porter once).
- Setting renamed **"Porter and Accessibility"** everywhere.
- Porter section: **Details ▸** expandable — guidelines hidden until
  tapped; inside: full setup guideline, plain download link and a
  Download Porter button
  (https://github.com/d4rken-org/porter/releases/tag/v0.8.2-rc0).
- Accessibility mode: **"Open Accessibility"** button always visible
  (on or off), opens system Accessibility settings.
- Manifest: `eu.darken.porter.permission.API`, queries `eu.darken.porter`,
  `PorterApiProvider` at `com.walid.phoneagent.porter.api`.
- All features, API key and data preserved; same signer, installs over
  v3.23.

## Research basis
- Porter is a maintained Shizuku fork; direct support via its SDK:
  https://porter.darken.eu/developers — connection StateFlow,
  `checkPermission`/`requestPermission`, `sdk-extras` shell `exec`.
- SDK is Kotlin coroutines (Java use not officially supported); the
  Continuation bridge is our own and verified only by compilation.

## Tests actually performed
- Full build pipeline pass (aapt2/javac/d8/zipalign/apksigner).
- apksigner v1+v2+v3 verify true; signer cert SHA-256 identical to
  v3.23 (`499e310a…c132`) — installs over, key/data preserved.
- Badging: versionCode 35 / 3.24, label TapPilotX.
- Dex contains PorterClient, `eu.darken.porter.sdk.Porter`,
  `PorterApiProvider`, `extras.PorterShell`.
- d8 emitted Kotlin-metadata warnings (stdlib 2.2.20 vs older d8);
  warnings only, build succeeded.

## Honest limits — NOT phone-tested
- Porter install/start, permission Allow instant connect, shell verify
  uid, Accessibility auto-enable, and task run on Redmi 12/HyperOS are
  unverified. Porter must be installed and started first (wireless
  debugging/computer once; restart after reboot).
- Java↔coroutines bridge is unofficial; if Porter dialog Allow does not
  flip the toggle green instantly, send the diagnostics log screenshot.

## Walid test steps
1. Install Porter: https://github.com/d4rken-org/porter/releases/tag/v0.8.2-rc0
   and start it there.
2. Install TapPilotX v3.24 over v3.23.
3. Settings → Porter and Accessibility → Porter toggle on → Allow.
4. Toggle should turn green instantly, status CONNECTED (uid 2000).
5. YouTube task + "start"; screenshot/video of result + diagnostics.
