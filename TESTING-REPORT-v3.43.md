# TapPilotX v3.43 — scroll fix (2026-12-24)

Walid's phone-test feedback on v3.42: Instagram unfollow task worked, but
scrolling drifted diagonally (up → left, down → right); YouTube scroll
direction was right but laggy; wanted small incremental scrolls, faster
only on text-only screens, all four directions controlled.

## Root causes found
1. Vertical scroll preferred the scrollable node's `ACTION_SCROLL_FORWARD`,
   which jumps a full page — list items get skipped and the amount is
   uncontrolled.
2. LLM coordinate `swipe` actions were executed exactly as given, so a
   diagonal swipe drifted sideways.
3. Delay stacked up: cursor glide (up to 180ms) + 260ms sleep before the
   scroll, 380ms gesture, then verify polling every 120ms up to 700ms.

## Changes (PhoneAccessService.java, AgentService.java, manifest 54/3.43)
- Every scroll is now a straight-line gesture centred in the largest
  scrollable element (clamped out of pull-to-refresh/edge zones):
  vertical = constant x, horizontal = constant y, zero diagonal.
- Adaptive amount from the accessibility tree: actionable elements
  (clickable/checkable/editable, enabled, on screen) > 2 →
  **small scroll, 40% of viewport, 220ms** ("scroll small (options
  visible)"); ≤ 2 actionable (text-only) → **fast scroll, 68%, 240ms**
  ("scroll fast (text only)"). Mode, % and measured duration are in the
  step result/log (`lastScrollInfo`).
- Coordinate swipes are snapped to their dominant axis
  (`straightenSwipe`) so they can never drift diagonally.
- Node `ACTION_SCROLL` is now only a fallback if the gesture is rejected.
- Latency: no cursor glide/sleep before scrolling (wheel animation posts
  instantly), gesture 380→220/240ms, scroll verify polls every 60ms with
  a 450ms deadline, no-move retry wait 1100→350ms.
- Prompt: scroll amount is automatic; after each list action (unfollow)
  re-read elements, act on next visible item, small-scroll only when no
  actionable item remains, never scroll twice without re-reading — the
  list shifting after an unfollow can't skip/duplicate via scroll amount.
- Preserved: task ledger, accessibility-maximum (screenshots fallback
  only), timing log, completion Yes/No, Downloads .apk end-state,
  extra-command interrupt, verify-before-scroll, Porter|Shizuku|
  Accessibility, mouse, double-tap voice, Groq preset + v3.42 limit
  handling. No Kotlin. Not published.

## Tests / audit
- Desktop logic tests 13/13 pass: straight x/y for all 4 directions,
  small = 40%, fast = 68% (text-only threshold ≤2 actionable), retry
  scale 1.5 = 60%, durations 220/240ms, diagonal swipe straightening
  both axes, legacy fractions straight.
- APK: com.walid.phoneagent, versionCode 54 / 3.43, launchable
  MainActivity, dex contains MainActivity/PhoneAgentApp/AgentService/
  PhoneAccessService/TaskLedger + new scroll code, META-INF/services
  merged (coroutines), resources.arsc STORED, zipalign OK, signer cert
  SHA-256 identical to v3.42 (499e310a…c132, v1+v2+v3) — installs over
  v3.42 preserving key/data. Size 1,606,966 bytes,
  SHA-256 622094cf303757a032d38d18a430b7d0943c6363bed10ca67e6fb6e3aacc3b34.
- NOT phone-tested yet. NOT published (publish after Walid's test).

## Walid's phone test
1. Install v3.43 over v3.42.
2. Instagram → Following list → task "sobai ke unfollow koro" (or a few):
   scrolls should go straight down in small steps, no left/right drift,
   no skipped accounts; log shows "scroll small (options visible…)".
3. YouTube feed scroll task: scroll should start immediately, no lag;
   timing log shows scroll duration ~220ms + measured took-time.
4. A text-only page (article/long text): log shows "scroll fast
   (text only…)" and it travels farther per scroll.
5. Horizontal: photo/tab swipe left-right stays level.
