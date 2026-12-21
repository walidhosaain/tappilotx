# TapPilotX v3.32 — Hybrid Accessibility-First (testing report)

VersionCode 43 / 3.32, same signer as v3.31 (installs over, key/data kept).
**Not phone-tested yet. Not published to GitHub.**

## What changed
- **Accessibility node click FIRST** (ACTION_CLICK on the exact element,
  re-found fresh by resource-id/text/desc near its bounds). Previously
  clicks were forced gesture taps at bounds centre. If the node click is
  accepted but the screen does not change (Chrome/web no-op), the existing
  verified-execution path gesture-taps the exact centre and re-verifies.
- Deterministic fast paths (YouTube Skip ad, Play Store exact app +
  Install) also node-first now; Install keeps its installing-verify +
  tap retry, Skip forces a gesture after 2 no-op node clicks (no loop).
- **Screenshot vision ONLY as fallback/verify**: sparse/canvas tree
  (<12 elements or <4 clickable — game/video/image UI), after a failure,
  or loop escape. Removed app-change and every-4th-step screenshots.
  Final completion still uses the screenshot judge (periodic + done-claim).
- Element list now shows resource `id=`; stale-target re-find prefers
  resource-id match (distance-capped) over label match.
- System prompt updated: normally no screenshot attached, act by [index].

## Preserved
Plan-first, extra-command interrupt, copy loop guard, Play Store
exact-app verify-before-scroll, YouTube ad-type handling, mouse cursor,
double-tap voice, Porter/Shizuku/Accessibility modes, multi-AI providers,
quota model auto-switch, judge verification. No Kotlin rewrite.
The three unapproved 2026-12-13 fixes were NOT built.

## Audit (VM)
- apksigner v1+v2+v3 verify true; signer cert SHA-256 identical to v3.31
  (499e310a…c132); zipalign OK; resources.arsc STORED.
- Badging: com.walid.phoneagent 43/3.32, label TapPilotX, launchable
  MainActivity, accessibility + notification-listener components.
- Dex contains MainActivity/AgentService/PhoneAccessService/PhoneAgentApp;
  META-INF/services coroutines entries present.
- APK 1,578,294 bytes, SHA-256 bae3b1f4…6725.
- Source zip excludes build/signer (no keystore/password).

## Phone test
Install over v3.31 → task in a normal app (Settings/YouTube search):
log should show clicks "via node" and NO screenshot log on rich screens;
screenshot only on sparse/failure/loop or judge verify. Then the v3.31
hard test (Play Store GitHub install, repo version, YouTube song,
mid-task double-tap extra command).
