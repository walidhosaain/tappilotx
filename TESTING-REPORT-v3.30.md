# TapPilotX v3.30 — Testing Report

Version: 3.30 (versionCode 41), package `com.walid.phoneagent`
APK: `TapPilotX v3.30.apk` (1,578,294 bytes)
SHA-256: `92815068ce575325cd9a2082c5f6f61a87b894c88a36811ea09bcd935c5fad29`
Signer cert SHA-256: `499e310a…c132` — same as v3.29, installs over it preserving key/data.
Not published to GitHub. Not phone-tested yet.

## Bug (Walid's screenshots, 2026-12-19 11:05)
Task: install GitHub from Play Store. Search "github mobile" worked, exact
GitHub card + Install button were visible below a sponsored Affro card, but
the agent auto-scrolled down past it instead of tapping Install. Extra
command (double-tap voice) also was not accepted during the task.

## Root causes
1. Title matching required ALL task name words in the title: "github
   mobile" never matches the official title "GitHub", so the deterministic
   exact-app fast path never fired and the LLM scrolled.
2. Sponsored guard window was too small: "Sponsored" is a card header
   ~5–7% of screen height above the sponsored title/Install; the old −4%
   window missed it, so sponsored cards were not reliably excluded.
3. Extra command only took effect at step boundaries, double-tap only
   worked on the collapsed orb within 380 ms, and Play Store deterministic
   actions / install-wait did not check for a pending extra command.

## Fixes
- Walid rule, every step/screen BEFORE any LLM call or scroll: verify the
  exact app ANYWHERE on the visible screen. Found → tap its same-row/card
  Install (or open it) directly, never scroll past. Not found → scroll
  down/up/right/left as needed, then re-verify the whole next screen
  before scrolling again. LLM scroll/swipe/wait proposals while the exact
  app is visible are converted to Install/exact-app click.
- Optional descriptors (mobile/android/official) need not appear in the
  title ("GitHub mobile" → "GitHub"); distinctive and variant words
  (Lite/Flash/MAX…) still must match, variant/clone titles still rejected.
- Sponsored guard: header owns the next card only (20% window, intervening
  title/Install clears it — GitHub below sponsored Affro stays clean,
  Affro itself is excluded).
- Install must be same row/card as exact title (or app-page below with no
  intervening title), enabled, on-screen, non-sponsored; same-row wins.
- After Install tap: poll up to 6 s for Installing/Pending/Downloading/%/
  Open on the exact card only; retry exact-centre tap, max 3 attempts,
  never scroll away. Deterministic complete uses the same exact-card check.
- Extra command: double-tap panel OR orb (650 ms window) interrupts
  immediately — task pauses while listening/transcribing, in-flight LLM
  proposals and Play Store fast-path/wait abort, command is drained first.
  Definition in prompt: small info/task to help when stuck; do just that,
  then resume the existing plan (main task/plan not replaced).

## Audit (static)
- Build: aapt2 → javac → d8 → zipalign → apksigner, exit 0.
- apksigner verify: v1+v2+v3 true; cert SHA-256 matches v3.29.
- Dex contains MainActivity, AgentService, PhoneAccessService,
  PhoneAgentApp under `com.walid.phoneagent`.
- META-INF/services (coroutines) present in APK.
- Source zip contains no keystore/signer/password.

## Phone test needed
1. "Play Store theke GitHub mobile install koro" — must tap Install on the
   visible GitHub card without scrolling, then verify Installing/Open.
2. Exact app not on first screen — scroll, re-verify each screen, stop at
   exact card.
3. During task, double-tap orb/panel, say a small extra command (e.g.
   "install button ta dan dike ache, ota click koro") — must pause, do
   just that, then resume plan.
