# Phone Agent v3.20 — Testing Report

## Why v3.20 (correction rebuild of v3.19)
The v3.19 APK delivered to Walid (versionCode 30, SHA-256
`18915ad696f789818273eb71f7e83481abbaeaa099e77a44b72298d55e772acf`)
was built **before** the v3.18 Shizuku-chain audit fixes landed in the
source tree. Its dex still contained the old code (`asked <60s`,
hard-coded `Phone Agent v3.14`, no `restricted_settings` /
`setup cholche`). v3.20 is the same v3.19 feature set rebuilt from the
fixed source, version bumped (versionCode 30 → 31, versionName
3.19 → 3.20) so it installs cleanly over the delivered v3.19.
Same signer — API key/data preserved, no uninstall needed.

All v3.19 features kept intact: in-app wireless-debugging pairing
(6-digit code via notification reply, libadb-android + Conscrypt +
SPAKE2), wireless Shizuku start, USB-debugging instructions/command,
Shizuku toggle, manual Accessibility second option.

## Audit root causes now actually in the APK
1. `UserServiceArgs.version(1)` never changed v3.16→v3.18 while the
   IShellService exec transaction code and ShellUserService changed —
   same tag+version reuses the running UserService, so a stale v3.16
   shell process could silently answer with unknown-code failures.
   Fix: version = app versionCode (31 in this build).
2. `setupScript` re-ran `accessibilityScript` after enabling —
   strip+rewrite unbound the just-bound service and raced the bind
   wait; toast claimed "everything enabled" even when bound=false.
   Fix: extras-only setup script, honest bound/enabled results,
   `enableAccessibility` FAILs when enabled-but-unbound after 9s.
3. ShellUserService 20s timeout was unreachable (stdout read to EOF
   before `waitFor`). Fix: stdout/stderr drained on side threads,
   `waitFor(20s)` + `destroyForcibly` actually reachable.
4. Opposite toggle tap during setup / setup failure left the toggle
   On/green. Fix: `shizukuSetupRunning` guard ("Shizuku setup
   cholche — ektu wait koro"), failure rebuild + toast.
5. 60s permission-request throttle made a retry after Deny wait
   silently with no dialog. Fix: 8s throttle.
6. Android 13+ restricted settings (sideload/HyperOS) could keep the
   accessibility service unbound. Fix: `appops set
   ACCESS_RESTRICTED_SETTINGS allow` first in the accessibility
   script, with App info guidance only if bind still fails.
7. About screen hard-coded "Phone Agent v3.14". Fix: versionName
   from PackageInfo (shows 3.20).

## Verified (actually done)
- Full build pipeline pass (aapt2 → javac → d8 build-tools 35 →
  zipalign → apksigner v1+v2+v3; build-tools 34 d8 crashes on
  libadb/spake2 enum classes, build.sh prefers 35).
- Badging: `com.walid.phoneagent` versionCode 31 / versionName 3.20,
  minSdk 26, targetSdk 34, launchable MainActivity.
- Signer cert SHA-256 `499e310a…c132` — identical to the delivered
  v3.19 APK (checked both with apksigner --print-certs), so it
  installs over v3.19 and keeps key/data.
- Dex (6,507,500 bytes) contains `AdbWireless`,
  `AbsAdbConnectionManager`, `restricted_settings`,
  `ACCESS_RESTRICTED_SETTINGS`, `setup cholche`, `asked <8s`;
  does **not** contain `asked <60s` or `Phone Agent v3.14`
  (delivered v3.19 dex had exactly the reverse).
- Native libs present: `lib/arm64-v8a/` + `lib/armeabi-v7a/`
  `libconscrypt_jni.so` and `libspake2.so`.
- APK `phone-agent.apk`, 4,093,251 bytes, SHA-256
  `7058c140ccf0c1cb4da3bd1a7a91f8d7a169f239a3dcefd4853cd0c02b525475`.
- `phone-agent-source.zip` regenerated from the v3.20 tree and
  secret-scanned: no keystore, signer password, or API keys inside
  (build/signer stays gitignored/local).

## Honest limits — NOT phone-tested
- Nothing here is verified on Walid's Redmi 12 yet: install-over,
  wireless pairing/connect, Shizuku start, toggle setup, and task
  execution all still need his phone test.
- Pairing needs Developer options + Wireless debugging ON, same
  Wi-Fi, Phone Agent notifications allowed; keep the pairing dialog
  open and type the code in the notification (leaving the dialog
  invalidates the code). Codes expire fast.
- After every reboot Shizuku must be started again (system limit);
  pairing itself is one-time unless unpaired.
- USB path needs a computer with adb; the app only gives the
  instructions/command.

## Walid test steps
1. `phone-agent.apk` (v3.20) ta ager v3.19-er upor-ei install koro —
   uninstall korba na, API key/data thakbe.
2. Settings → About-e "Phone Agent v3.20" dekhay kina check koro.
3. Settings → Accessibility and Shizuku → Shizuku toggle ON koro;
   Log-e `SHELL_OK uid=2000` + `bound=true` ashe kina dekho.
4. Shizuku off thakle: "Pair with 6-digit code" → Wireless debugging
   ON → "Pair device with pairing code" dialog khula rekhe
   notification-e code dao; Log-e "Pairing successful" / "Shizuku
   is running" dekho.
5. YouTube task diye "start" likhe pathao — dot pointer + click
   thik jaygay pore kina dekho.
