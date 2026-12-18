# TapPilotX v3.26 — Testing Report (audit fix of v3.25, before phone test)

Version: 3.26 (versionCode 37), package com.walid.phoneagent, label TapPilotX.
Signer certificate identical to v3.25 (499e310a…c132) — installs over
v3.25 preserving Porter/Shizuku/Accessibility mode, API keys and data.
File: `TapPilotX v3.26.apk`. Bug-fix audit only, no new features.

## Real bugs found in v3.25 (code audit) and fixed

1. **Wrong-song auto-complete (YouTube).** `deterministicComplete` only
   checked a pause/seek-bar label + time; it never checked the requested
   title. A previously playing video, a miniplayer over search results,
   or a wrongly tapped video would say "Complete". Also a seek bar
   exists while paused, and an empty time label counted as proof.
   Fix: requested title words must match a non-sponsored title element
   in the player area, no editable search box on screen, and proof is
   time actually advancing or a visible pause icon with no frozen time.
   Otherwise the screenshot judge decides.
2. **Play Store false-complete.** Exact title anywhere + any
   "Open"/"Cancel"/"%" anywhere on the page (e.g. another installed
   app in search results) counted as installed before Install was tapped.
   Fix: Installing/Pending/Downloading/%/Open must sit near the exact
   title, not in a sponsored row, with no Install button still beside it.
3. **Extra requirements cut short.** "download/repeat/loop/1 minute por
   bondho/full screen/share/next…" play tasks auto-completed at play.
   Fix: expanded the extra-requirements word list.
4. **Wrong-app local plan.** "Facebook/WhatsApp/TikTok e video chalao"
   got the YouTube instant plan. Fix: other-app tasks skip the YouTube plan.
5. **Snap to fullscreen surface centre.** A canvas/game coordinate tap
   inside a near-fullscreen clickable element snapped to its centre.
   Fix: huge elements (>85% width and >50% height) are never snap targets.
6. **Prompt/badge desync.** Deterministic/judge snapshots replaced the
   element list while the prompt text stayed step-start, so indices and
   badges could disagree after a judge call. Fix: refresh snapshot +
   foreground together before building the prompt.
7. **Missing META-INF/services in APK.** d8 dropped library service
   files; coroutines `MainDispatcherFactory` (needed by Porter's
   Dispatchers.Main) was absent in v3.24/v3.25. Fix: build merges
   `META-INF/services/*` from library jars; verified present in v3.26.

## Checked, no bug found
- About links: github.com/walidhosaain, instagram.com/phobifez,
  tiktok.com/@oi.walid (drawer + About); big-logo cells weighted, no
  fixed-width overflow; version shown from package info.
- Tip-press animation: cursor window is FLAG_NOT_TOUCHABLE, ring is
  3→9dp/220ms at the tip, big blink code removed.
- Judge: confidence >= 0.8 required, password screens text-only,
  periodic judge every 4 steps + on done-claim, "missing" adapts plan.
- Same-label re-find >1/3-screen rejection; adaptive-vision triggers.

## Tests actually performed
- Full manual build (aapt2, javac, d8, zipalign, apksigner): pass.
- apksigner v1+v2+v3 verify true, 1 signer, cert SHA-256 identical to v3.25.
- aapt2 badging: versionCode 37 / 3.26, label TapPilotX,
  launcher com.walid.phoneagent.MainActivity.
- Dex contains MainActivity, PhoneAgentApp, AgentService,
  PhoneAccessService, PorterApiProvider, ShizukuProvider.
- APK contains META-INF/services coroutines factory files.

## Honest limits — NOT phone-tested
- All v3.25 behaviour (tip press look, snap accuracy, judge verdicts,
  speed, About layout, Porter connect) still needs Walid's phone test.
- Title matching is word-based: a Banglish-transliterated title that
  does not match the English video title will fall through to the
  screenshot judge instead of instant deterministic complete (safe,
  slightly slower).

## Walid test steps
1. Install `TapPilotX v3.26.apk` over v3.25 (key/Porter/data stay).
2. First play a DIFFERENT song in YouTube, leave it playing, then give
   a task for another named song + "start": it must NOT say Complete
   on the old song; it should search, tap the right video, and say
   Complete only once that song is playing. Watch the small tip press.
3. Play Store install task: must not say Complete on search results;
   only after Installing/Open for the exact app.
4. A download or game task: judge stops it only when really done.
5. Settings → About: big GitHub/Instagram/TikTok logos open the right
   profiles; More apps list below.
