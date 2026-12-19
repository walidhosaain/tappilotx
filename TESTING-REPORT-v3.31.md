# TapPilotX v3.31 — Testing Report

Version: 3.31 (versionCode 42), package `com.walid.phoneagent`
APK: `TapPilotX v3.31.apk` (1,578,294 bytes)
SHA-256: `84539dd3b01421a582fb9f221bb493c24d0816b6f4fa1d68d85c62f4ad8a2a0e`
Signer cert SHA-256: `499e310a…c132` — same as v3.30, installs over it preserving key/data.
Not published to GitHub. Not phone-tested yet.

## Bugs fixed (confirmed audit of v3.30, all in AgentService.java)

1. **extraInterrupt leak** — `startOrbCommand()` set `extraInterrupt=true;
   paused=true`, but four exit paths never cleared it, hanging the task in
   `waitWhilePaused` / the discard loop and leaking into the next task.
   Now `extraInterrupt=false; paused=false;` in: recorder `onError`
   (failed voice capture resumes the main task normally), `stopAllNow()`,
   `removeOverlay()` (recorder `cancel()` fires no callback), and
   `begin()` (new task never inherits it).
2. **Play Store fast-path infinite loop** — after 3 Install taps the fast
   path slept and `continue`d forever; LLM/judge/deterministicComplete
   were never reached and history grew. Now a `psInstallExhaustedKey`
   (keyed like `psInstallKey`: exact label + Install centre, local to the
   task) makes it fall through to deterministicComplete / judge / LLM on
   the same card. A new task/app/card gets a fresh fast path.
3. **Wrong-app false positives** — title matching allowed the requested
   words plus up to 3 extra tokens, so "WhatsApp" matched WhatsApp
   Business, "PUBG Mobile" matched PUBG NEW STATE, "GitHub mobile"
   matched GitHub Copilot. Now `titleMatchesRequested()` requires exact
   token-set equality after dropping optional descriptors
   (mobile/android/official) from both sides. Only exceptions: a known
   publisher prefix ("Garena Free Fire" for "Free Fire", "Microsoft
   Teams" for "Teams"), the official "WhatsApp Messenger" title for
   "WhatsApp", and a colon subtitle is ignored ("Spotify: Music and
   Podcasts"). Variant rejection expanded: business, copilot, state,
   new, x, go, kids, premium, vip, royal, alpha, fake, simulator, sim,
   guide, tips, wallpaper(s), diamond (unless the user asked for them).
   Trade-off: an app whose official title has extra descriptive words
   (e.g. "imo video calls and chat") no longer fast-paths — say the
   fuller name; the LLM path still handles it, and the Install guard
   stays strict against wrong apps.
4. **Extra command didn't abort the Play Store Install tap** — the retry
   tap now also requires `!extraInterrupt && extraCommands.isEmpty()`,
   and the first fast-path tap is re-checked after the cursor glide: if
   an extra command arrived mid-glide, Install is not tapped (attempt
   not counted) and the extra command runs first.
5. **scroll_left/scroll_right not converted** while the exact app was
   visible — both added to the Play Store intercept condition and to
   `convertPs`, so they convert to the Install/exact-app click like
   scroll_down/up.
6. **App-page Install rejected by the developer line** — "GitHub, Inc."
   between the title and Install counted as an intervening title.
   Developer/category lines (Inc./LLC/Ltd/… endings, Technologies/Labs/
   Studio/International endings, "Tools • Contains ads", known category
   names) are now excluded from the intervening check. Another app's
   real title between exact title and Install still blocks it.

## Matching check (script replicating titleMatchesRequested + variant gate)

16/16 passed, including all required cases:
- "github mobile" → "GitHub" ✓, → "GitHub Copilot" ✗
- "whatsapp" → "WhatsApp Business" ✗, → "WhatsApp Messenger" ✓
- "pubg mobile" → "PUBG NEW STATE" ✗, → "PUBG MOBILE" ✓, → "PUBG MOBILE LITE" ✗
- "free fire" → "Free Fire MAX" ✗, → "Garena Free Fire" ✓
- "free fire max" → "Garena Free Fire MAX" ✓
- "messenger" → "WhatsApp Messenger" ✗
- "spotify" → "Spotify: Music and Podcasts" ✓
- "teams" → "Microsoft Teams" ✓
- "x" → "X" ✓

## Audit (static)
- Build: aapt2 → javac → d8 → zipalign → apksigner (`build/build.sh`), exit 0.
- aapt2 badging: `com.walid.phoneagent` versionCode 42, versionName 3.31.
- apksigner verify (min-sdk 21): v1+v2+v3 true; cert SHA-256
  `499e310ae11fb79889f4bcd10e58bfb65da22e067d4ea9f8d3e7c4445bc7c132`,
  identical to v3.30 — installs over v3.30 preserving key/data.
- Dex contains MainActivity, AgentService, PhoneAccessService,
  PhoneAgentApp under `com.walid.phoneagent` (dex differs from v3.30;
  new v3.31 strings present).
- META-INF/services (coroutines) present in APK.
- `tappilotx-source.zip` updated; contains no keystore/signer/password
  (verified by listing).

## Phone test needed (not phone-tested)
1. "Play Store theke GitHub mobile install koro" — must tap Install on
   the visible GitHub card without scrolling past it (even with a
   sponsored card above), then verify Installing/Open. If already
   installed, it must not tap GitHub Copilot or any other app.
2. Wrong-app guard: "Play Store theke WhatsApp install koro" with
   WhatsApp Business visible — must NOT install/open WhatsApp Business;
   only "WhatsApp Messenger"/"WhatsApp" counts. (Same idea: "PUBG
   Mobile" must not touch PUBG NEW STATE.)
3. During a running task, double-tap orb/panel and say a small extra
   command — task must pause, do just that first, then resume the plan.
4. Double-tap then cancel/stay silent (or double-tap again quickly /
   stop-all while listening) — the task must NOT hang paused forever;
   it should resume (or stop cleanly on stop-all), and the next task
   must start normally.
