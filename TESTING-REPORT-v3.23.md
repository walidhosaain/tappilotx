# TapPilotX v3.23 — Shizuku repair testing report

## Root cause (audit evidence)
1. No binder-received listener and no permission-result listener were
   registered; permission was polled for 60s and binder arrival after
   process start could be missed, so state could stay wrong while
   Shizuku had already granted permission.
2. The toggle turned green from "permission granted" alone. Shell
   execution and Accessibility binding were never verified, so tasks
   could fail while the UI claimed success.
3. UserService disconnect/null-binding did not release the bind wait
   promptly, and failures were swallowed (quiet exec, generic toast),
   hiding the exact failing step.
4. AIDL itself was correct: `exec = 1` => transaction
   FIRST_CALL_TRANSACTION+1, matching the checked-in Stub.

## Changes
- `ShizukuClient.java`: centralized 14-state machine
  (NOT_INSTALLED … CONNECTED … RECOVERING/ERROR), official API
  13.1.5 binder-received (sticky) / binder-dead / permission-result
  listeners registered once in Application init, bounded recovery
  (3 attempts, backoff), duplicate-connect guard, UserService bind
  with disconnect/binding-died/null handling, shell verification
  `id; echo SHIZUKU_CONNECTION_OK` requiring marker + `[exit 0]` +
  parsed uid, meaningful errors with recovery action, diagnostic
  log ring (40 lines), last success/error/uid snapshot.
- `MainActivity.java`: Connection card shows state, binder,
  permission, UserService, shell, uid, last success, last error,
  HyperOS tip and log; toggle green only when CONNECTED verified;
  setup runs the full verified sequence once (no duplicate request).
- Manifest versionCode 34 / 3.23. Name TapPilotX, Modify 4 logo,
  package and signer unchanged; installs over v3.22 keeping
  API keys/data. All other features preserved.

## Tests actually performed
- Full manual pipeline build: aapt2, javac, d8, zipalign,
  apksigner v1+v2+v3 verify — PASS.
- Badging: label TapPilotX, launcher MainActivity — PASS.
- Dex contains ShizukuClient(+State/Listener), ShellUserService,
  IShellService Stub/Proxy, rikka ShizukuProvider — PASS.
- Signer cert SHA-256 identical to v3.22
  (499e310a…c132) — PASS, update install preserves data.
- Official API signatures verified with javap against
  shizuku-api-13.1.5.jar — PASS.

## Test plan A–M (physical device, NOT performed here)
A not installed, B server stopped, C binder unavailable,
D permission not granted, E denied, F granted, G UserService
binding, H shell uid output, I binder death recovery, J reboot,
K HyperOS background restriction, L Accessibility fallback,
M repeated attempts — all require Walid's Redmi 12; none claimed
passed. No emulator with Shizuku was available in the VM.

## Walid phone test
Install over v3.22 → Settings → Accessibility and Shizuku →
toggle on → Allow → expect state CONNECTED, Shell verified
uid=2000 (shell) → screenshot the diagnostics card → YouTube
task + "start". If it fails, the card's Last error + Log lines
name the exact step.
