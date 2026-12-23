# TapPilotX v3.37 — Testing Report

**Not phone-tested yet. Not published to GitHub** (publish only after
Walid's phone test passes). Same signer/package as v3.36 — installs over
it, API key and data preserved.

Walid's phone-test feedback (2026-12-22) that this fixes:
1. Speed: "reading screen" took too long every step; suspected
   screenshots were still being taken on rich accessibility screens.
2. Memory: mid-task the agent forgot what it already did — after turning
   YouTube Accessibility player ON, going back made it re-enter and try
   to turn it on again instead of moving to the song step. Loop.

## Root causes (code audit, not guesses)

### Speed — where each step's time actually went
- **Huge prompt every step:** ~14 KB system prompt + plan + role prompt
  + learned memory + up to 30 verbose history entries + up to 110
  serialized elements (~100 chars each). LLM latency scales with this.
- **Multiple full tree traversals per step:** step-start snapshot,
  judge snapshot, a second "refresh" snapshot before the prompt,
  pre-click fresh snapshot, and verify polling snapshots — each one
  walks + serializes the whole accessibility tree.
- **Judge LLM call every 4 steps** blocking the step, even while
  subgoals were still pending and progress was being made.
- **YouTube completion check slept a fixed 1.2 s** on every step where
  playback looked plausible.
- **Verify polling** waited in 250 ms slices up to 1 s; the gesture
  fallback then slept a fixed 1.2 s before checking.
- **Cursor glide** up to 300 ms + 50 ms hover + 40 ms ripple + 150 ms
  end-of-step sleep on every action.
- Screenshot audit (grep `takeScreenshotJpeg`, 2 call sites): rich
  trees already did NOT screenshot — only sparse/canvas (<6 elements
  or nothing clickable), 2+ straight failures, loop escape, or sparse
  judge. Walid's perceived delay was prompt size + repeated snapshots
  + judge calls, not screenshots. This stays enforced.

### Memory — why completed work repeated
- **No subgoal state existed.** The plan was static text and history
  was prose; the model had to infer what was done from the current
  screen. Seeing "Accessibility player" again after Back, it treated
  it as unfinished.
- **Generic YouTube plan erased the subgoal:** a combined task
  ("Accessibility player ON koro, tarpor gaan play koro") matched the
  generic YouTube play plan, which never mentions the player toggle.
- History compression dropped early steps after 30 entries.
- Repeat guards were keyed on screen+target, so after navigating back
  the same click was allowed again. No deterministic guard, no
  recorded toggle evidence.

## Fixes

### A) Structured task ledger (`TaskLedger.java`, new)
- Task split into subgoals (numbered steps, or tarpor/then/korar pore/
  এরপর connectors). Each subgoal: pending/active/completed/failed +
  completion evidence.
- Compact ledger block in **every** LLM prompt: `[✓ done]` with
  evidence, `[> active]`, `[ ] pending`, current subgoal named.
- **Deterministic repeat guard in code:** a click repeating a completed
  subgoal is blocked and redirected to the next subgoal — unless live
  evidence contradicts completion (switch actually OFF → subgoal
  reopens) or the user tapped No on completion approval (8-step
  override).
- **Toggle evidence:** after a verified action, a switch seen in the
  wanted state in the accessibility tree completes its subgoal with
  evidence ("switch ON verified in accessibility tree").
- **Already-ON fast path, no LLM call:** a pending toggle subgoal
  whose exact switch is visible already in the wanted state is marked
  completed instantly; the agent moves on without re-entering.
- Extra-command interrupt/resume keeps the ledger untouched.

### B) Speed
- Prompt trimmed: plan/role/memory/resource hints only on step 1;
  history = last 12 entries clipped to 170 chars (ledger carries
  done-state); element text clipped 90→60 chars, bounds size dropped,
  duplicate label+bounds lines deduped, element cap 110→90.
- One snapshot per step (step-start reused; re-snapshot only if the
  judge replaced the element list). Judge reuses the step snapshot.
- Judge cadence 4→6 steps, skipped while subgoals are pending with
  recent progress (still runs at step %12, on failures, when all
  subgoals complete, and on done-claims via verifyDone).
- YouTube playback-advance wait 1.2 s → 0.8 s (0.25 s if no time label).
- Verify polling 250→120 ms slices, normal deadline 1 s→0.7 s;
  gesture-fallback fixed 1.2 s sleep replaced with polling.
- Cursor glide cap 300→180 ms, hover 50→25 ms, end-of-step sleep
  150→60 ms.
- **Timing log every step:** `⏱ Step N timing: screen read Xms ·
  prompt Y chars · AI reply Zms · action+verify Wms · Ledger a/b done`
  so any remaining delay is visible in the log, plain language.

### Preserved
Accessibility-maximum node click, completion approval Yes/No + 100%
auto-stop, Downloads .apk end-state, extra-command interrupt/resume,
verify-before-scroll, Play Store/YouTube fast paths, Porter/Shizuku/
Accessibility modes, multi-AI, quota auto-switch, mouse, double-tap
voice. No Kotlin rewrite. The unapproved 2026-12-13 fixes were not
built.

## Verification done here (VM, not phone)
- Ledger desktop unit test: 13/13 pass — subgoal split (tarpor,
  numbered, "korar pore"), toggle detection, completed-repeat block
  (checked + nav row), evidence-contradiction reopen, user-No
  override + expiry, prompt done-mark.
- Screenshot-trigger audit: 2 call sites, both gated sparse/failure/
  loop only; rich YouTube/Settings trees never screenshot.
- Compile: manual pipeline aapt2 → javac → d8 → zipalign → apksigner.
- APK audit: apksigner v1+v2+v3 true; zipalign OK; `resources.arsc`
  STORED; badging versionCode 48 / versionName 3.37, label TapPilotX,
  launchable MainActivity; dex contains MainActivity, AgentService,
  PhoneAccessService, TaskLedger; coroutines `META-INF/services`
  present; signer cert SHA-256 `499e310a…c132` — **identical to
  v3.36**, installs over it keeping key/data.
- Source zip contains no keystore, password, or API key.

## Honest timing expectation
Not phone-tested. The AI reply itself (network + model) is still the
largest per-step cost and cannot be removed; what v3.37 removes is
the local overhead around it (extra snapshots, judge calls, fixed
sleeps, oversized prompts). The timing log will show the real split
on Walid's phone.

## Exact retest for Walid
1. Install v3.37 over v3.36 (key/data stay).
2. Give the combined task: **"YouTube e giye Accessibility player ta
   on koro, tarpor ekta gaan play koro"** → write `start`.
3. Check: player ON verified → log shows `🧾 Ledger: subgoal done`
   and `Ledger 1/2 done`; after Back it must NOT re-enter
   Accessibility player; it goes straight to song search/play.
4. Check log timing lines: screen-read ms, prompt chars, AI ms per
   step; no `👁 Vision fallback` on YouTube screens.
5. Mid-task double-tap extra command once — ledger must survive and
   the main task resume at the right subgoal.
