# Phone Agent v3.16 — Testing Report

versionCode 27 / 3.16, same signer as v3.15 (cert SHA-256 499e310a…c132),
installs over, data/API key preserved.
APK 283,689 bytes, SHA-256 71b783f7e1e62ba4a4cbbbcf2a1ec3391dadb44e001af2e28683a68e3aa69e1e

## Why Shizuku kept failing
v2.3–v3.15 used hand-rolled raw binder transactions with no Shizuku API
library. Transaction codes were guessed/shifted twice (v3.14 and v3.15
disagreed), permission state was read inverted once, and shell ran via the
deprecated newProcess path. That is why permission granted in the Shizuku
app was not recognised and setup failed with "could not start a shell
process".

## v3.16 clean rebuild
- All old Shizuku code deleted (raw transact client, custom binder
  provider, BinderContainer).
- Official Shizuku API 13.1.5 vendored: dev.rikka.shizuku api/provider/
  shared/aidl jars in app/libs, compiled + dexed into the APK.
- Manifest: rikka.shizuku.ShizukuProvider, authorities
  com.walid.phoneagent.shizuku, INTERACT_ACROSS_USERS_FULL, V3_SUPPORT.
- Permission: Shizuku.checkSelfPermission / requestPermission with
  binder-received (sticky), binder-dead and permission-result listeners.
- Shell: bound UserService (ShellUserService + IShellService AIDL,
  daemon=false, process suffix "shell") running as shell uid — the
  official replacement for newProcess.
- Setup script no longer `pm grant`s runtime permissions (shell grant
  while running kills the app process on HyperOS).
- Step log diagnostics recorded for binder/permission/UserService steps.

## Connection settings
- Category renamed "Shizuku Connect" → "Connection".
- Animated Shizuku toggle: thumb slides right and track turns green
  when on (binder alive + permission granted); grey/off otherwise.
  Tapping when off starts the connect/permission flow; tapping when on
  turns the local Shizuku path off.
- Manual Accessibility is the second option only, never requested
  first. Either Shizuku OR Accessibility is enough to run tasks.
- First open after install: setup prompt for connection + API key;
  API key part skipped when a key is already saved; nothing shown when
  both are ready.

## Verified in VM
- Full build pipeline pass, badging v27/3.16.
- Dex contains rikka/shizuku/Shizuku, ShizukuProvider,
  moe/shizuku/server/IShizukuService, ShellUserService, IShellService.
- Signer cert identical to v3.15.

## Not verified
- Not phone-tested. Walid test: install over v3.15 → open (setup prompt
  only if something missing) → Settings → Connection → toggle on →
  Allow in Shizuku dialog → toggle green/right → Enable everything →
  log STEP lines → task run. If Shizuku unavailable, manual
  Accessibility second option.
