# TapPilotX v3.38 — Testing Report (pre-phone-test audit fix of v3.37)

**Not phone-tested yet. Not published to GitHub** (publish only after
Walid's phone test passes). Same signer/package as v3.37/v3.36 —
installs over them, API key and data preserved. Test v3.38, not v3.37.

## Why v3.38 exists

v3.37 was audited before Walid's retest
("YouTube e giye Accessibility player ta on koro, tarpor ekta gaan
play koro" → `start`). Real bugs were found that would break that
exact test. Only those were fixed; no features added, no Kotlin
rewrite.

## Bugs found in v3.37 (code + desktop test, not guesses)

1. **The real YouTube switch is unnamed.** A settings switch widget
   normally carries no text/content-description — "Accessibility
   player" is a separate TextView in the same row — so
   `displayLabel()` returned `"item"` and the ledger's already-ON
   fast path, post-action toggle evidence and repeat guard never
   matched the actual switch. Desktop test:
   `pendingToggleFor("item") = null`. The exact re-entry loop v3.37
   was built to stop could still happen, and clicking the unnamed
   switch itself was not repeat-blocked (could toggle it back OFF).
2. **Generic YouTube plan + context hint still erased the toggle.**
   `localPlan` returned the generic search-and-play plan for the
   combined task, and the per-step YouTube hint said "tap the video,
   task ends when playing" even on the Accessibility settings page —
   pushing the agent to the song before the toggle subgoal.
3. **Judge/deterministic completion were ledger-blind.** The judge
   prompt had no ledger, its done-check was song-only, and
   deterministic YouTube completion matched title words from the
   whole combined task (accessibility/player/tarpor never appear in
   a song title), so it could never fire for this task — completion
   fell to a judge that could auto-stop on the song alone while the
   toggle subgoal was still pending, or demand re-verification.
4. **"song"/"phone" counted as the toggle word "on"**
   (`hasWord` used `contains`), so "ekta song play koro" became a
   fake toggle subgoal.
5. **Re-entry nav row not blocked.** After Back, clicking
   "Accessibility" (one keyword of the completed subgoal) on the
   Settings list passed the repeat guard; blocking only happened
   one screen later at the player row.
6. **Evidence contradiction via row text never reopened.** Clicking
   the row text (non-checkable, `checkedState=null`) was blocked
   even if the row's switch was actually OFF again.

Checked and OK in v3.37: exact Banglish split (2 subgoals, toggle
detected), player-row repeat block, Search/song-title clicks not
blocked, prompt trimming (plan/role/memory step 1 only, history
last 12, ledger every step), snapshot reuse, judge cadence 6/12,
screenshot triggers (2 call sites, sparse/failure/loop only),
extra-command ledger preservation, timing-log null safety, APK
validity/signer/version/.apk filename.

## Fixes in v3.38 (minimal)

- `ledgerLabel()`: an unnamed element takes the named labels inside
  its row (smallest wider ancestor ≤4x height; band fallback).
  Used by the already-ON fast path, post-action evidence and the
  repeat guard. `rowSwitchChecked()`: a row-text click carries the
  row switch's live checked state, so a real OFF contradiction
  reopens the subgoal instead of blocking forever.
- Multi-subgoal tasks get a ledger-ordered plan (subgoals in order,
  verify each, never repeat completed) instead of the generic
  YouTube plan. YouTube context hint is ledger-aware: while a
  toggle subgoal is active it says finish the switch first, do not
  search/play yet, do not re-click an already-correct switch.
- Judge prompt includes the ledger (completed subgoals are proven
  by evidence, judge only the remainder); judge VERIFIED and
  deterministic auto-complete are both gated on no pending toggle
  subgoal. Deterministic title matching uses the active subgoal's
  words.
- `hasWord`: ASCII words match on word boundaries only (Bengali
  script keeps contains). "song"/"phone" are no longer toggles.
- Repeat guard also blocks the re-entry nav row (label words all
  keywords of the completed toggle, ≥1 distinctive non-app word),
  unless the active subgoal also needs that word. "YouTube",
  "Search", "Settings" and song titles stay allowed (tested).

Preserved: accessibility-maximum node clicks, completion Yes/No +
100% auto-stop, Downloads .apk end-state, extra-command
interrupt/resume, verify-before-scroll, Porter/Shizuku/
Accessibility modes, multi-AI, timing log. The unapproved
2026-12-13 fixes were not built.

## Verification done here (VM, not phone)

- Ledger desktop unit test: **22/22 pass** — exact-task split/toggle,
  row-label pending match, song/phone non-toggle, off-toggle,
  repeat matrix (player row + Accessibility nav blocked; Search /
  YouTube / Settings / song title allowed), contradiction reopen,
  active-subgoal-same-area allowance, user-No override + expiry.
- Compile: manual pipeline aapt2 → javac → d8 → zipalign → apksigner.
- APK audit: apksigner v1+v2+v3 true; zipalign OK; `resources.arsc`
  STORED; badging versionCode 49 / versionName 3.38, label
  TapPilotX, launchable MainActivity; dex contains MainActivity,
  AgentService, PhoneAccessService, TaskLedger; coroutines
  `META-INF/services` present; signer cert SHA-256 `499e310a…c132`
  — **identical to v3.37/v3.36**, installs over them keeping
  key/data.
- Source zip contains no keystore, password, or API key.

## Exact retest for Walid

1. Install **TapPilotX v3.38.apk** over v3.37/v3.36 (key/data stay).
2. Task: **"YouTube e giye Accessibility player ta on koro, tarpor
   ekta gaan play koro"** → write `start`.
3. Check: player ON verified → log `🧾 Ledger: subgoal done` +
   `Ledger 1/2 done`; after Back it must NOT re-enter Accessibility
   / Accessibility player; straight to song search/play. If the
   player is already ON when it arrives, it should mark done with
   no click and move on.
4. Check timing lines per step; no `👁 Vision fallback` on rich
   YouTube screens.
5. Song playing → auto-stop, or `Kaj ta ki shesh korbo?` Yes/No.
6. Mid-task double-tap extra command once — ledger survives, main
   task resumes at the right subgoal.
