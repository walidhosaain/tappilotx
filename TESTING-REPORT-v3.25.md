# TapPilotX v3.25 — Testing Report

Version: 3.25 (versionCode 36), package com.walid.phoneagent, label TapPilotX.
Signer certificate identical to v3.24 (499e310a…c132) — installs over
v3.24 preserving Porter/Shizuku/Accessibility mode, API keys and data.

## Changes (Walid's requests, 2026-12-18 night)

### Mouse accuracy + click animation
- Big button blink/highlight removed completely. Click feedback is only
  a small, light press dip at the mouse tip (tiny 3→9dp ring, 220ms,
  arrow scales down slightly). Cursor stays visible during the tap
  (it is non-touchable), so the press is actually seen.
- Coordinate (vision) taps snap to the exact centre of the clickable
  element containing the point (smallest containing element wins), or
  the nearest clickable within 56dp — near-miss coordinates land on the
  real button.
- Same-label re-find after a fresh snapshot now rejects far-away
  duplicates (>1/3 screen) instead of clicking a different element.

### Completion verification for ANY task
- Deterministic check first (no AI call): YouTube pause icon + playback
  time advancing over ~1.2s; Play Store exact app Installing/Open.
  Simple play tasks auto-complete and stop; tasks with extra
  requirements (volume/skip/like/...) are not cut short.
- Separate AI JUDGE call with a fresh screenshot for everything else:
  download finished, entered the game, firing in game, message sent,
  install done, etc. Strict evidence rules per task type, confidence
  must be >= 0.8, ambiguous/loading/partial = not complete.
- Judge runs when the agent claims done AND periodically every 4 steps,
  so a finished task stops and says "Complete" instead of continuing.
  Judge "missing" feedback adapts the plan for the next steps.
- Password screens are never screenshotted (text judge only).

### Plan first, adapt, speed
- Instant local plan for common tasks (YouTube play, Play Store
  install, short single tasks) — no LLM planning latency. LLM plan only
  for complex/multi-step tasks. Plan adapts on judge/verify failure.
- Adaptive vision: screenshot only when the UI tree is sparse/canvas,
  after a failure/loop, on app change, or every 4th step. Rich trees
  act from exact element bounds (faster and more accurate).
- Screenshot 1024px JPEG q72 (was 1280 q80), grid overlay removed
  (numbered badges remain).
- No duplicate snapshot per step; app list cached; execute-verify polls
  every 250ms instead of fixed 1s sleep; shorter glide/hover/settle/
  deterministic sleeps; element list capped 110 with compact bounds.

### About / creator credit
- Expanded About: Walid Hossain details, what TapPilotX does, safety,
  big tappable GitHub / Instagram / TikTok logos opening
  github.com/walidhosaain, instagram.com/phobifez,
  tiktok.com/@oi.walid. TikTok also in the drawer profile.
- "More apps by Walid": LiquidDrive, HTML to APK Builder, Lumama,
  SphereShot 360, FPSCam, Metadata Cleaner, WA Archive, URL Player,
  SmoothCam, Free Fire Giveaway — with details and links where known.

## Tests actually performed
- Full manual build pipeline (aapt2, javac, d8, zipalign, apksigner):
  pass. apksigner v1+v2+v3 verify true, 1 signer, cert matches v3.24.
- aapt2 badging: versionCode 36 / 3.25, label TapPilotX,
  launcher com.walid.phoneagent.MainActivity.
- Source grep: TikTok @oi.walid present (drawer + About), big-blink
  code removed, judge + deterministic-complete code present.

## Honest limits — NOT phone-tested
- Mouse press animation look, snap accuracy on real screens, judge
  verdicts (song/download/game/firing), speed improvement feel, and
  About layout all need Walid's phone test.
- Judge calls add one AI request on done-claim and every 4 steps;
  quota auto-switch still applies.
- Deterministic YouTube check needs a visible pause icon/time label;
  otherwise the screenshot judge decides.

## Walid test steps
1. Install over v3.24 (key/Porter/data stay).
2. YouTube song task + "start": watch mouse glide, small tip press,
   correct video tap, and "Complete" once playing.
3. A download or game task: confirm it stops and says complete only
   when really done.
4. Settings → About: big GitHub/Instagram/TikTok logos + More apps.
