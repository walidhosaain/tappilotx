# Phone Agent v3.14 — Testing Report

## Changes
- Drawer: "Customize" removed; single "Settings" entry near the bottom (after API key).
- Settings is now folder-based: General, Customisation, AI Provider, Safety,
  Voice & Wake Word, Shizuku Connect, Log, Cache, Data,
  Queue/Memory/Diagnostics, Test Scoreboard, About. Tapping a folder shows
  only that topic's settings; Back returns to the folder list.
- Shizuku connect fix (root cause): raw IShizukuService transaction codes were
  off by one (attach 18→17, newProcess 8→7, requestPermission 15→14,
  checkSelfPermission 16→15) and the granted check was inverted
  (PERMISSION_GRANTED = 0). That is why permission granted inside the Shizuku
  app was never recognised and the app kept asking. Also added the official
  `moe.shizuku.manager.permission.API_V23` uses-permission so the server
  delivers the binder. Now: binder alive + already granted = works immediately,
  no re-request, no error. The guide only appears when Shizuku is not
  running / not granted.
- App UI/instructions in English (Settings, Shizuku guide, drawer, scoreboard,
  toasts/logs in those flows). Banglish remains only where it is functional:
  command parsing (start/stop all/ha/na), wake phrases, and the agent's reply
  language. Agent replies in the user's language — Banglish by default, any
  other language on request/use.

## Verified in VM
- Full manual build pipeline (aapt2 → javac → d8 → zipalign → apksigner) pass.
- aapt2 badging: com.walid.phoneagent, versionCode 25 / 3.14.
- Signer certificate SHA-256 identical to v3.13
  (499e310a…c132) — installs over v3.13, data/API key preserved.
- APK 259,113 bytes, SHA-256
  7e683e4a6bd3d75cb4b76523bd45a7ec3e6cce6b86b70ea40e9cc4740d5485ba.
- Source ZIP secret-scanned by construction (app/ + docs only, no signer).

## Not phone-tested (honest)
- Shizuku already-granted connect on Walid's phone (the key test).
- Settings folder navigation visuals.
- Some deep agent log lines during tasks may still contain Banglish; main UI
  and instructions are English.

## Walid test
1. Install over v3.13. Drawer → Settings (near bottom) → folders appear.
2. Open Shizuku Connect folder → status should read "Permission granted"
   (if already allowed in Shizuku) with no repeated permission ask.
3. Tap "Enable everything with Shizuku" → setup completes, then run a task.
