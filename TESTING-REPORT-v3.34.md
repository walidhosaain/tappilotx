# TapPilotX v3.34 — v3.33 audit fixes (slider, judge screenshot, accessibility-only)

VersionCode 45 / 3.34, same signer as v3.33 (installs over, key/data kept).
**Not phone-tested yet. NOT published to GitHub** — Walid said publish
only after test/ready ("All test and ready howar pore github e update
koro"), so v3.34 stays local until his phone test passes.

## Real bugs found in v3.33 (code evidence)

1. **Font-size slider could not be adjusted exactly one level.**
   `PhoneAccessService.Element` carried no RangeInfo/value, and there
   was no adjust action. A click on the SeekBar walked up to a
   clickable parent or gesture-tapped the bounds centre — jumping the
   slider to its middle value, with no way to verify the level.
2. **Judge still screenshotted rich YouTube screens.** `judgeComplete`
   took a screenshot when `judgeSparse || visualTask(task)`, and
   `visualTask` is true for ANY task containing "youtube"/"video" —
   every 4th step + final verify, even with a rich element tree.
3. **Accessibility-only often never switched on, and leaked.**
   `accessibilityOnly()` missed "accessibility only",
   "accessibility-only", "no screenshot", "without screenshots",
   "no coordinate clicks". When on: a coordinate tap with no element
   under it still executed; otherwise it converted to the NEAREST
   clickable anywhere (wrong target); click/long-click/scroll/IME
   still fell back to coordinate gestures; loop-escape stage 2 told
   the LLM to coordinate-tap; swipe was unconverted.
4. **Deterministic intake swallowed questions and schedules.**
   "How to enable dark mode in settings?" and "kal sokal 9 tay
   YouTube e gaan chalao" matched action+place and became immediate
   pending tasks instead of chat/schedule.
5. **Offline screenshot negation.** "screenshot nio na, accessibility
   diye YouTube kholo" (<80 chars) matched the offline screenshot
   command and took a screenshot.
6. **Timeouts leaked workers.** Step/chat timeout abandoned the call
   but the shared `LlmClient` kept running model-fallback × retries
   in parallel with the retry, burning quota.
7. Minor: numbered-step plan lost to generic YouTube/install plan;
   pending task was lost if "start" was pressed with no API key.

## Fixes in v3.34

- Slider state exposed: elements serialize
  `slider value=X range=min..max`; new `action=adjust
  text=increase|decrease` moves exactly one level via
  ACTION_SET_PROGRESS (discrete) / node scroll increment
  (continuous), reports old→new value, refuses at min/max.
  Clicking a slider centre is blocked with a pointer to adjust.
- Judge screenshot ONLY on sparse tree (<6 / nothing clickable),
  never on a rich YouTube/Settings tree.
- `accessibilityOnly()` covers natural phrasings; enforcement is
  node-only end to end (click/long-click/scroll/IME/deterministic
  Skip/Install paths, no gesture fallbacks), tap conversion only
  inside an element's bounds else blocked, swipe → node scroll,
  loop-escape text respects the mode.
- Intake: questions/how-to ("how to", trailing "?") and schedule
  words (tomorrow/kal/protidin/every day/daily/weekly/schedule)
  go to LLM chat/schedule, not deterministic pending.
- Offline screenshot respects negation.
- Hard LLM deadline per call (fresh client per attempt; model loop,
  retries and HTTP timeouts all honour it) for step/vision/chat.
- Numbered steps outrank generic plans; pending restored if no key.

Preserved: plan-first, extra-command interrupt, copy loop guard,
Play Store verify-before-scroll, YouTube ad-type + node-first
Skip/Install, mouse, double-tap voice, Porter/Shizuku/Accessibility,
multi-AI, quota auto-switch. No Kotlin rewrite. The three
unapproved 2026-12-13 fixes were NOT built. No GitHub publish.

## Audit (VM)

- apksigner v1+v2+v3 true; signer cert SHA-256 identical to v3.33
  (499e310a…c132); zipalign OK; resources.arsc STORED.
- Badging: com.walid.phoneagent 45/3.34, label TapPilotX,
  launchable MainActivity.
- Dex contains MainActivity/AgentService/PhoneAccessService/
  PhoneAgentApp/adjustIndex; META-INF/services coroutines present.
- APK 1,586,486 bytes, SHA-256 2de30927…6862.
- Source zip excludes build/signer (no keystore/password/secrets).

## Phone test (exact)

1. Install v3.34 over v3.33 (key/data kept). Paste the big Settings
   task (dark mode + font size +1 level, accessibility-only) —
   instant local plan, no Thinking hang; write "start".
2. Log: element clicks "via node" only, judge "from accessibility
   elements (no screenshot)", font slider shows value=… and adjust
   reports old → new exactly one level; dark mode checked state
   verified; back to main Settings, both changes reported.
3. YouTube task on rich screens: node clicks, NO judge/vision
   screenshot log unless the tree is sparse or 2+ straight failures.
4. Chat checks: "How to enable dark mode in settings?" gets a chat
   answer (not a pending task); a scheduled request still schedules.
