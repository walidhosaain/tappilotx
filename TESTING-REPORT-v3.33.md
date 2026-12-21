# TapPilotX v3.33 — Large-task hang fix + accessibility maximum

VersionCode 44 / 3.33, same signer as v3.32 (installs over, key/data kept).
**Not phone-tested yet.**

## Root causes found
1. Large multi-step task hung in "Thinking" with no reply:
   - `looksLikePhoneTask` only matched Banglish verbs, so the English
     numbered Settings task fell into the LLM chat call.
   - Chat had NO timeout (model fallback x retries could run many
     minutes) and history sent 30 unclipped messages.
   - Any task >220 chars was routed to the heavy gemini-3.8-flash.
2. Screenshot still preferred: vision triggered on ANY single failure,
   sparse threshold was loose (<12 elements / <4 clickable), and the
   periodic judge took a screenshot every 4 steps on every screen.

## What changed
- Deterministic task intake: clear phone tasks (English/Bangla/Banglish,
  numbered steps) answered locally instantly with plan, held pending
  for "start" — never enters LLM chat, cannot hang in Thinking.
- Chat hard timeout 45s (deep research 120s) with honest reply;
  history capped to 12 clipped messages.
- Model routing: heavy model only for deep/research; phone tasks
  always fast lite regardless of length.
- Accessibility maximum: screenshot ONLY sparse/canvas tree
  (<6 elements or nothing clickable — game/image-only web UI),
  2+ straight failures, or deep loop escape. Scroll-streak,
  low-confidence and failed-repeat now re-read elements first.
- Judge from accessibility elements on rich trees; screenshot judge
  only sparse or genuinely visual (game/video/song) tasks.
- Accessibility-only tasks ("do NOT use screenshots… exclusively
  Accessibility") enforced in code: never screenshot, coordinate
  tap converted to element [index] click.
- Deterministic plan from the task's own numbered steps / Settings
  plan — no LLM plan call for those.
- Step timeout 60s (vision 75s) with one retry on fast lite model
  instead of dying silently.

## Preserved
Plan-first, extra-command interrupt, copy loop guard, Play Store
verify-before-scroll, YouTube ad-type + node-first Skip/Install,
mouse, double-tap voice, Porter/Shizuku/Accessibility, multi-AI,
quota auto-switch, judge verification. No Kotlin rewrite.
The three unapproved 2026-12-13 fixes were NOT built.

## Audit (VM)
- apksigner v1+v2+v3 true; signer cert SHA-256 identical to v3.32
  (499e310a…c132); zipalign OK; resources.arsc STORED.
- Badging: com.walid.phoneagent 44/3.33, label TapPilotX,
  launchable MainActivity.
- Dex contains MainActivity/AgentService/PhoneAccessService/
  PhoneAgentApp; META-INF/services coroutines present.
- APK 1,582,390 bytes, SHA-256 74ea3489…9c09.
- Source zip excludes build/signer (no keystore/password).

## Phone test
1. Paste the big Settings task (dark mode + font size) — instant
   local reply + plan, NO Thinking hang; write "start".
2. Log should show element clicks, judge "from accessibility
   elements (no screenshot)"; screenshot only if tree sparse.
3. YouTube Settings → Accessibility player on: node clicks, no
   screenshot log on rich screens.
