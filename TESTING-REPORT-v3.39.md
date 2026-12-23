# TapPilotX v3.39 — Testing Report (pre-phone-test audit fix of v3.38)

**Not phone-tested yet. Not published to GitHub** (publish only after
Walid's phone test passes). Same signer/package as v3.38/v3.37 —
installs over them, API key and data preserved. Test v3.39, not v3.38.

## Why v3.39 exists

v3.38 was audited again before Walid's retest
("YouTube e giye Accessibility player ta on koro, tarpor ekta gaan
play koro" → `start`), tracing that exact path end to end: intake,
Banglish split, toggle evidence (incl. already-ON), repeat-block
after Back, redirect to the song subgoal, song completion,
screenshot triggers, per-step delays, overlay labels, and the
unnamed-tap guard. Real bugs were found that would break/slow that
exact test or re-create the loop. Only those were fixed; no features
added, no Kotlin rewrite, the unapproved 2026-12-13 fixes not built.

## Bugs found in v3.38 (code + desktop simulation)

1. **Pre-tap check blocked the unnamed switch itself.** The system
   prompt tells the model `target` = "exact visible label"
   ("Accessibility player"), but the pre-tap mismatch check compared
   it against the element's raw class
   (`androidx.appcompat.widget.SwitchCompat`). Neither contains the
   other, so clicking the switch was PRE-TAP BLOCKED, burned
   consecutive fails, and after 2 fails triggered screenshot vision
   on a rich YouTube screen — the slowness Walid reported.
2. **Unnamed-tap guard pre-empted the ledger guard.** It ran first
   and counted the legit ON tap (1) plus ledger-blocked repeats
   (2, 3); the 3rd proposal popped judge/Yes-No instead of the
   ledger redirect. A "No" then disabled the ledger repeat guard
   for 8 steps (`userSaidNo`), so the switch could be tapped back
   OFF — the exact loop, recreated by the guards interacting.
3. **User-No disabled toggle protection generally.** Any completion
   popup answered No (e.g. song not done yet) allowed re-entering
   Accessibility and re-toggling for 8 steps. Desktop test:
   `repeatBlock("Accessibility player", TRUE)` returned null after
   `userSaidNo`.
4. **Coordinate taps bypassed the repeat guard** (`el0 == null` for
   index=-1 taps — the fallback the prompt/history push after a
   failed click), so a coordinate tap could toggle the completed
   switch OFF or re-enter the nav row unchecked.
5. **Checking-loop false positive on legit Backs.** Broad reason
   words (`verif`, `complete`, `finish`) counted "player verified
   ON, going back" + "toggle complete, back for the song" as a
   checking loop → Yes/No popup mid-task; the 10 s timeout then
   stopped the task before the song.
6. **Nav-row joined label could slip the re-entry guard** when the
   row has a summary ("Accessibility <summary words>" fails the
   subset test; its title alone is the re-entry). And the
   `rowBounds` fallback band kept the switch's own x-range, so the
   left-side row title was never inside it and `ledgerLabel` fell
   back to "item" when no ancestor row qualified.
7. Raw class names still leaked into mouse/snap/failure log lines
   for unnamed elements (overlay pill was already clean).

Checked and OK in v3.38: intake (`on koro` + YouTube → pending,
`start` runs it), exact Banglish split (2 subgoals, toggle detected,
song subgoal non-toggle), already-ON fast path + post-action
evidence, Search/YouTube/Settings/song-title clicks allowed,
contradiction reopen, deterministic song completion (active-subgoal
title words; generic "gaan" matches any playing song, gated while
toggle pending), judge ledger-gating, screenshot triggers (2 call
sites, sparse/2+ fails/loop only — rich YouTube never screenshots
unless fails accumulate, which bug 1 caused), prompt trimming
(plan/role/memory step 1 only, history last 12, ledger every step),
per-click local delays (stable-screen ≥150 ms, cursor ≤180 ms,
verify poll 120 ms, end sleep 60 ms — AI reply remains the main
cost, timing log shows the split), APK validity/signer/version.

## Fixes in v3.39 (minimal)

- Pre-tap mismatch compares `target` against the row label and each
  named row candidate, not just the raw class. Wrong targets still
  block (tested).
- Unnamed-tap guard exempts ledger toggle targets; the ledger
  repeat guard owns switch repeats.
- `userSaidNo` override applies only to non-toggle subgoals. A
  completed toggle stays blocked unless live evidence contradicts
  it (switch really OFF → reopen, preserved).
- Coordinate taps resolve the element at/snapped-to from the point
  (mirroring `snapToElement`, checkable preferred) and go through
  the same repeat guard.
- Repeat guard also checks each named row label on its own (nav
  title blocks even with a summary). `rowBounds` fallback band now
  spans full width.
- Checking-loop reason phrases narrowed to actually asking whether
  it is done ("checking", "verify whether", "shesh hoyeche kina"…);
  "verified ON, going back" / "toggle complete" no longer count.
- Mouse/snap/failure logs use the friendly label, never raw class.

Preserved: accessibility-maximum node clicks, completion Yes/No +
100% auto-stop, Downloads .apk end-state, extra-command
interrupt/resume, verify-before-scroll, Porter/Shizuku/
Accessibility modes, multi-AI, timing log.

## Verification done here (VM, not phone)

- Desktop ledger/guard simulation: v3.38 bug cases reproduced first
  (16/16 checks incl. bugs A/B/D), then v3.39 regression **18/18
  pass** — split/toggle, row+summary label match, wrong-target
  still blocked, repeat switch/nav blocked, Search/YouTube/
  Settings/song allowed, user-No no longer allows toggle repeat or
  nav re-entry, non-toggle No-override preserved, contradiction
  reopen, legit Backs not checking, real checking still detected,
  song/phone non-toggle.
- Compile: manual pipeline aapt2 → javac → d8 → zipalign → apksigner.
- APK audit: apksigner v1+v2+v3 true; zipalign OK; `resources.arsc`
  STORED; badging versionCode 50 / versionName 3.39, label
  TapPilotX, launchable MainActivity; dex contains MainActivity,
  AgentService, PhoneAccessService, TaskLedger; coroutines
  `META-INF/services` present; signer cert SHA-256 `499e310a…c132`
  — **identical to v3.38/v3.37**, installs over them keeping
  key/data. File named exactly `TapPilotX v3.39.apk`.
- Source zip contains no keystore, password, or API key.

## Exact retest for Walid

1. Install **TapPilotX v3.39.apk** over v3.38 (key/data stay).
2. Task: **"YouTube e giye Accessibility player ta on koro, tarpor
   ekta gaan play koro"** → write `start`.
3. Check: player ON verified → log `🧾 Ledger: subgoal done` +
   `Ledger 1/2 done`; after Back it must NOT re-enter Accessibility
   / Accessibility player, and no Yes/No popup before the song;
   straight to song search/play. If the player is already ON when
   it arrives, it should mark done with no click and move on.
4. Check timing lines per step; no `👁 Vision fallback` and no
   `PRE-TAP BLOCKED` on the switch on rich YouTube screens.
5. Song playing → auto-stop, or `Kaj ta ki shesh korbo?` Yes/No.
6. Mid-task double-tap extra command once — ledger survives, main
   task resumes at the right subgoal.
