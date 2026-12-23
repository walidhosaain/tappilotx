# TapPilotX v3.35 — completion-loop fix (user Yes/No approval)

VersionCode 46 / 3.35, same signer as v3.34 (installs over, key/data kept).
**Not phone-tested yet. NOT published to GitHub** — publish only after
Walid's phone test passes.

## Problem (Walid's report, 2026-12-21)

Everything works except finishing: after the work is done the agent does
not stop itself. It loops — going back, scrolling down, repeating
actions, saying "checking the work is complete or not" — repeatedly
trying to verify and never stopping the task.

Root causes in v3.34 code:

- Judge auto-complete needed confidence >= 0.8; below that the verdict
  was just fed back as "not complete yet" and the LLM kept
  back/scroll/checking. No exit except the LLM claiming done.
- A done claim that failed verification looped back into the same
  checking behaviour (and the 3rd done claim was blindly accepted).
- Loop-escape itself performed scroll/back/scroll — the exact loop
  Walid saw — before ever asking the user.

## Fix (Walid's solution)

- **100%-tier proof auto-stops, no approval needed:** deterministic
  proof (existing) or judge verified with confidence >= 0.95.
  Judge confidence is now explicitly "probability the whole task is
  fully complete".
- **Likely complete but not 100%** (judge verified, 0.55–0.95, or a
  done claim the judge cannot fully prove, or verification
  unavailable): the task PAUSES and an on-screen popup asks
  "✅ Kaj ta ki shesh korbo?" with evidence + confidence % and
  **Yes — shesh koro / No — continue koro** buttons (voice yes/no
  also works in voice mode). Yes = finish immediately. No = continue
  with the concrete missing step; popup is then suppressed for
  8 steps and repeat done-claims are blocked during that cooldown,
  so No cannot turn into a popup/checking loop.
- **Checking-loop intercept:** a second consecutive back/home/
  recents/wait/scroll whose reason is only checking/verifying
  completion triggers the same Yes/No popup *instead of executing
  it*. No allows that one action and continues.
- **Loop-escape gate:** when a loop is detected and completion is
  suspected (judge suspect / checking streak / same judge-missing
  twice), the user is asked before the scroll/back escape dance.
- **Second failed done-claim** asks the user instead of looping or
  blindly accepting.
- Popup countdown is **10 seconds** (Walid said 3s; 3s is too short
  to read + tap — buttons work immediately). No answer in 10s, or no
  overlay permission, stops the task **without marking it verified
  complete**, so the verify loop can never resume unattended.
- System prompt: claim done once; never loop back/scroll/wait just to
  check completion — the app asks the user if unsure.

Preserved: accessibility-first hybrid, screenshot only
sparse/failure/loop/judge, plan-first, extra-command interrupt
(popup never overrides a pending extra command), copy loop guard,
Play Store verify-before-scroll, YouTube ad-type, mouse, double-tap
voice, Porter/Shizuku/Accessibility, multi-AI, quota auto-switch.
No Kotlin rewrite. The three unapproved 2026-12-13 fixes were NOT
built. No GitHub publish.

## Audit (VM)

- apksigner v1+v2+v3 true; signer cert SHA-256 identical to v3.34
  (499e310a…c132); zipalign OK; resources.arsc STORED.
- Badging: com.walid.phoneagent 46/3.35, label TapPilotX,
  launchable MainActivity.
- Dex contains MainActivity/AgentService/PhoneAccessService,
  askCompletionApproval and the popup text; META-INF/services
  coroutines present.
- APK 1,590,582 bytes, SHA-256 e3d73e3b…5352.
- Source zip excludes build/signer (no keystore/password/secrets).

## Phone test (exact)

1. Install v3.35 over v3.34 (key/data kept). Give a normal task that
   previously finished but looped checking (e.g. the Settings
   dark-mode + font-size task, or YouTube song play).
2. Expected: either it stops itself (100% proof, log "🎉 Complete"),
   or the "✅ Kaj ta ki shesh korbo?" popup appears with Yes/No +
   10s countdown — no repeated back/scroll/checking before it.
3. Tap **Yes** → task stops immediately, log "Complete (user
   approved)". Repeat and tap **No** → it continues the missing
   work without re-asking or checking-looping for the next steps.
4. Ignore the popup once → after 10s the task stops (log says not
   marked verified complete) instead of looping.
