# Phone Agent v3.19 — Testing Report

## What changed
Shizuku can now be started from inside Phone Agent, like the Shizuku app:
- **Wireless debugging pairing (6-digit code):** Phone Agent runs its own
  ADB client (libadb-android 3.1.1, Apache-2.0 option; Conscrypt TLS +
  SPAKE2 pairing, BouncyCastle key/cert). Settings → Accessibility and
  Shizuku → "Pair with 6-digit code" watches mDNS
  (`_adb-tls-pairing._tcp`) and posts a notification with an
  "Enter pairing code" reply — the code is typed without leaving the
  Wireless debugging pairing dialog (leaving it invalidates the code).
  Manual IP:port + code entry is also available.
- **Start Shizuku (wireless, already paired):** mDNS
  `_adb-tls-connect._tcp` auto-connect, then shell runs the Shizuku
  start script (`start.sh`, fallback `lib/arm64/libshizuku.so`) and
  enables accessibility/overlay/battery/assistant directly via ADB —
  so the agent works even if the Shizuku binder is slow.
- **USB debugging (computer):** instructions + copyable command
  (`adb shell sh /sdcard/Android/data/moe.shizuku.privileged.api/start.sh`,
  plus the newer libshizuku.so variant for Shizuku 13.6+).
- Existing Shizuku toggle and manual Accessibility second option kept.
  Data/API key preserved (same signer, installs over v3.18).

## Research basis
- Shizuku official manual: wireless debugging start (Android 11+,
  pairing once, restart after reboot), USB command.
  https://shizuku.rikka.app/guide/setup/
- AOSP ADB Wi-Fi architecture: pairing server, SPAKE2 + TLS, mDNS
  service types `_adb-tls-pairing._tcp` / `_adb-tls-connect._tcp`.
  https://android.googlesource.com/platform/packages/modules/adb.git/+/refs/heads/main/docs/dev/adb_wifi.md
- libadb-android (MuntashirAkon) is the open-source in-app ADB client
  used by App Manager/LADB-style flows for exactly this.

## Verified (actually done)
- Full build pipeline pass (aapt2 → javac → d8 build-tools 35 →
  zipalign → apksigner v1+v2+v3). Note: build-tools 34 d8 crashes on
  libadb/spake2 enum classes; build.sh now prefers build-tools 35.
- Badging: com.walid.phoneagent versionCode 30 / 3.19, minSdk 26.
- Signer cert identical to v3.18 (`499e310a…c132`) — installs over,
  key/data preserved.
- Dex contains AdbWireless, AbsAdbConnectionManager; native
  libconscrypt_jni.so + libspake2.so for arm64-v8a and armeabi-v7a.
- APK 4,093,251 bytes (libraries added), SHA-256
  `18915ad696f789818273eb71f7e83481abbaeaa099e77a44b72298d55e772acf`.

## Honest limits — NOT phone-tested
- Pairing/connect/start on Walid's Redmi 12 (HyperOS) unverified.
  Needs: Developer options, Wireless debugging ON, same Wi-Fi,
  notifications allowed for Phone Agent (pairing code reply).
- Pairing codes expire fast; keep the pairing dialog open and type
  the code in the notification, not by switching apps.
- After every reboot Shizuku must be started again (system limit);
  pairing itself is one-time unless unpaired.
- USB path needs a computer with adb; the app only provides the
  instructions/command (a phone cannot USB-debug itself).
- If Shizuku app is not installed, the wireless shell still enables
  Accessibility directly, so tasks can run without Shizuku.

## Walid test steps
1. Install over v3.18 (display name ends with .apk).
2. Allow Phone Agent notifications.
3. Settings → Accessibility and Shizuku → "Pair with 6-digit code"
   (opens Developer options).
4. Wireless debugging ON → tap "Pair device with pairing code",
   keep dialog open, pull down notifications, enter code in the
   Phone Agent notification.
5. Log should show "Pairing successful", "ADB connected",
   "Shizuku is running" (or Accessibility enabled directly).
6. Turn Shizuku toggle on → green; give a YouTube task + "start".

## Shizuku chain audit fixes (v3.18 audit, same v3.19)
Independent audit of v3.18 (5215968) found real bugs; minimal fixes
applied to ShizukuClient/ShellUserService/MainActivity in the working
tree. **The APK/hash above (built 16:07 UTC) predates these fixes —
dex still contains "asked <60s" and "Phone Agent v3.14" — rebuild
required; hash/size above will change.**
1. UserServiceArgs.version(1) unchanged v3.16→v3.18 while IShellService
   exec code (+1→+0) and ShellUserService changed: official doc says
   same tag+version reuses the running UserService, mismatch recreates
   + destroy()s old. Stale v3.16 process = shell silently dead.
   Fix: version = app versionCode.
2. setupScript re-ran accessibilityScript after enabling (strip+rewrite
   unbound just-bound service, raced bind wait); toast claimed
   "everything enabled" even bound=false. Fix: extras-only script,
   8s bind wait, honest bound/enabled toasts; enableAccessibility
   returns FAIL when enabled-but-unbound after 9s.
3. ShellUserService 20s timeout unreachable (stdout read to EOF before
   waitFor). Fix: side-thread drainers, waitFor, destroyForcibly.
4. Toggle opposite-tap during setup + failure left toggle On/green.
   Fix: setup-running guard, failure rebuild+toast, one 3s delayed
   auto-setup re-check for late binder.
5. 60s permission throttle → retry after Deny waited silently, no
   dialog. Fix: 8s. No re-ask path when granted.
6. accessibilityScript now appops ACCESS_RESTRICTED_SETTINGS allow
   first (Android 13+ sideload/HyperOS), with App info > Allow
   restricted settings guidance only if bind still fails.
7. About "v3.14" hard-code → PackageInfo versionName.
Checked clean: v3.16/17/18 same APK size = padding (dex hashes differ,
v3.18 markers present, same signer); provider authority/permission/
constructors/destroy code correct vs official API 13.1.5.
Verified: full javac compile of combined tree; shell scripts sh -n +
fake settings/appops simulation (null/other/ours-short/ours-full;
extras no longer touches enabled_accessibility_services).
Phone test still NOT done: toggle On → Log "SHELL_OK uid=2000" +
"bound=true" → YouTube task + "start".
