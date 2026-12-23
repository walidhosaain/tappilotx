# TapPilotX v3.40 — Groq preset

**Status: built + audited, NOT published, NOT phone-tested.**
Same package/signer as v3.39 — installs over it, key/data preserved.
GitHub publish only after Walid's phone test passes.

## What was added

- **Groq provider preset** in Settings → AI Provider (chip list:
  Gemini, ChatGPT, Claude, Grok, **Groq**, DeepSeek, OpenRouter, Custom).
  - Default base URL: `https://api.groq.com/openai/v1` (editable)
  - Default model: `openai/gpt-oss-20b` (editable, model chips:
    gpt-oss-20b / gpt-oss-120b / qwen3.8-27b)
  - Key field (`gsk_…`), Test Key button, "Get a Groq API key" button
    opening https://console.groq.com/keys
  - Key stored Keystore-encrypted like every other provider
    (`groq_key_enc`); switching providers never touches other
    providers' saved key/model.
- **Fallback chain:** selected model → `openai/gpt-oss-20b` →
  `openai/gpt-oss-120b` on HTTP 429 (free quota is per model) or 404.
  Test Key reports which model actually answered.
- **Plain Bangla errors**, no raw JSON: wrong key, quota sesh
  (100 request/day/model), model pawa jachhe na.
- **Screenshot vision:** gpt-oss models are text-only, so when a
  screenshot check is needed (sparse/canvas/game screen only —
  accessibility-rich screens still take no screenshot) the image goes
  to Groq's multimodal `qwen/qwen3.8-27b` as OpenAI-style
  `image_url` base64 (verified against Groq's vision docs,
  https://console.groq.com/docs/vision). If that model's quota is
  exhausted, the message says so and suggests Gemini for screenshot
  checks; the agent falls back to text instead of looping.

## Groq free plan facts (verified 2026-12-22)

- No card needed for the free plan.
- Free chat models: `openai/gpt-oss-20b`, `openai/gpt-oss-120b`,
  `qwen/qwen3.8-27b` (preview, multimodal).
- Limits from 2026-12-14: 10 requests/min, 100 requests/day,
  8K tokens/min, 200K tokens/day per model.
- Get a key: https://console.groq.com/keys → sign in →
  Create API Key → copy the `gsk_…` key (shown once).

## Preserved from v3.39

Task ledger + completed-step guard, speed trims + per-step timing
log, accessibility-maximum node clicks, completion Yes/No +
100% auto-stop, Downloads `.apk` end-state, extra-command
interrupt/resume, verify-before-scroll, Porter/Shizuku/Accessibility
modes, all other providers, mouse, double-tap voice. No Kotlin
rewrite. The unapproved 2026-12-13 fixes were not built.

## Audit (this build)

- Compile pipeline (`build/build.sh`): pass.
- `apksigner verify --min-sdk-version 21`: v1+v2+v3 true.
- Signer cert SHA-256 `499e310a…c132` — identical to v3.39.
- `zipalign -c 4`: OK. `resources.arsc`: STORED.
- Badging: `com.walid.phoneagent`, versionCode 51, versionName 3.40,
  label TapPilotX, launchable MainActivity.
- Dex contains MainActivity, AgentService, PhoneAccessService,
  TaskLedger; coroutines `META-INF/services` present.
- Dex strings verified: `api.groq.com/openai/v1`,
  `console.groq.com/keys`, `openai/gpt-oss-20b`,
  `openai/gpt-oss-120b`, `qwen/qwen3.8-27b`.
- Source zip: no keystore/password/API key (grep verified).

## Honest limits

- **Not phone-tested.** Groq was not tested with a live key — that
  needs Walid's own free key. Documentation was verified; the live
  request path was not.
- Groq free quota is small (100/day/model): a long task can exhaust
  both text models; then the plain quota message shows. Gemini
  remains the higher-quota default.
- Voice transcription still uses the Gemini key (unchanged).

## Exact phone test

1. Install `TapPilotX v3.40.apk` over v3.39.
2. Settings → AI Provider → tap **Groq** chip.
3. "Get a Groq API key" → https://console.groq.com/keys → create
   key → copy → paste into Groq API key field → Save settings.
4. **Test selected provider key** — expect
   `Key works. Reply: Groq model openai/gpt-oss-20b — reply: OK`.
5. Task: "YouTube e giye Accessibility player ta on koro, tarpor
   ekta gaan play koro" → `start`. Expect `Ledger 1/2 done`, no
   re-entry into Accessibility, song plays, per-step timing log
   (`⏱ Step N timing: … AI reply …ms`) shows Groq reply speed.
6. Switch back to Gemini — its saved key/model must still be there.
