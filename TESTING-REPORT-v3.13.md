# Phone Agent v3.13 — Testing Report
Date: 2026-12-18. versionCode 24 / 3.13, com.walid.phoneagent, same signer as v3.11/v3.12 (installs over v3.12, settings/key preserved). Small audit-fix of v3.12 only — no new features.

## Audit findings fixed
1. **Stale blink highlight (real bug):** `CursorView.highlight` was only set in `moveCursorForAction`. Deterministic clicks (YouTube Skip, Play Store Install + retry, Play Store exact-app open, saved-flow click) called `cursorClickRipple()`, which set `blinkAt` — so the PREVIOUS target's bounds would blink in the wrong place. Fix: new `cursorClickRipple(Rect bounds)` sets highlight + ripple + blink atomically in one main-thread post; all deterministic/flow call sites pass their own target bounds and also `setDotHighlight(target)` before the dot glides. Highlight is cleared at the start of every new move (`moveCursorForAction`, `cursorWheelScroll`), so a stale rect can never blink.
2. **Badge/element sync (real risk):** badges were drawn in the screenshot callback from `elements()` at callback time, while the prompt text came from the step-start snapshot — if the screen moved (or anything re-snapshotted) in between, badge numbers/positions could mismatch the `[index]` list. Fix: the agent now re-snapshots immediately before the screenshot (after the banking gate), captures that one element list, builds the prompt text + contextHint indices from it, and passes the same captured list into `takeScreenshotJpeg(promptElements)`; `drawMarks` draws only from that list. Badge N is provably prompt element [N]. Password check also reads the same captured list.
3. **Pre-click fresh verify blink:** after the fresh re-snapshot, the blink highlight now follows the fresh element bounds (moved >24px or not), instead of the pre-glide bounds.
4. **3-digit badge numbers** (index ≥ 100) now draw at a smaller text size so they fit inside the red badge circle instead of overflowing it.
5. Removed dead `treeEmpty`/`canvasLike` locals left over from the pre-v3.12 vision gating.

## Checked and left alone
- Dot overlay fullscreen `FLAG_NOT_TOUCHABLE` — intended, unchanged.
- Blink draw guard (`now - blinkAt < 650`) — safe at `blinkAt = 0`, no spurious blink.
- Badge cap (70 drawn, clickable/editable/checkable only, password skipped) — intended; prompt already tells the model to use coordinate tap for unmarked targets.
- `execute()` ripple path — highlight is set by `moveCursorForAction`/fresh-verify earlier in the same step and cleared at move start, so no stale blink there.
- All v3.12 behaviour preserved: tiny dot pointer + button blink, live screenshot vision every step with set-of-marks, pre-click fresh verify, pre-tap stable/mismatch check, confidence gate, YouTube ad-type handling, Play Store sponsored/variant guard, loop escape, start-word, stop-all, queue, Hey CCC, Shizuku-only, Keystore key.

## Tests actually done
- Compile + full manual pipeline (`build/build.sh`: aapt2/javac/d8/zipalign/apksigner) PASS.
- aapt2 badging: `com.walid.phoneagent` versionCode 24 / versionName 3.13, launcher MainActivity.
- apksigner verify (min-sdk 21): v1+v2+v3 signatures all true, 1 signer.
- Signer cert SHA-256 identical across v3.13, the v3.12 backup (`phone-agent-v3.12.apk`) and `phone-agent-v3.11.apk` — installs over, key/settings preserved.
- Source ZIP regenerated from git-tracked files only and secret-scanned: no keystore, signer password file, or API keys included.

## Honest limits — NOT phone-tested
- Blink position on deterministic clicks, badge/prompt sync on a moving screen, and live-vision accuracy are verified in code only — Walid must confirm on the phone.
- Vision every step still uses more Gemini quota than pre-v3.12; steps may be slower.
- 100% accuracy cannot be guaranteed; badge-index grounding + fresh verify should cut wrong clicks sharply.
- Screenshot needs Android 11+ accessibility screenshot; secure/password screens fall back to text.

## Test steps for Walid
1. v3.13 install koro (v3.12 er uporei bosbe, key/settings thakbe).
2. YouTube task dao (gana play): pre-roll ad ashle dot Skip button e giye **Skip button tai blink** kore kina dekho — ager jaygay blink hole video pathao.
3. Play Store install task: exact app er **Install button blink** kore kina, bhul app e click pore kina dekho.
4. Normal task e dot glide + click er somoy thik button tai blink kore kina, ar screen norle (scroll/feed) wrong jaygay click pore kina kheyal koro.
5. "stop all" diye bondho kore dekho sob clear hoy kina.
