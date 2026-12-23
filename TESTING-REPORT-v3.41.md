# TapPilotX v3.41 — Testing Report

Date: 2026-12-22
Status: built + audited, **not published**, **not phone-tested**.
Same signer/package as v3.40 — installs over it, key/data preserved.
Groq live key diye test hoyni (key ekhono banano hoyni); docs-verified only.

## Ki fix holo (audit-found Groq defects)

1. **Empty/truncated JSON reply**: Groq default `max_completion_tokens`
   matro 1024 ar gpt-oss model default-e medium reasoning kore —
   reasoning-ei budget sesh hoye reply faka ba ordhek ashte parto.
   Ekhon Groq request-e `max_completion_tokens: 4096` ar
   `reasoning_effort: "low"` jay (gpt-oss-20b/120b + qwen3.8-27b,
   Groq official docs diye verify kora). Ei parameter shudhu Groq
   path-ei jay, onno provider-e na. Reply faka hole ba
   `finish_reason: "length"` hole onno model-e fallback, tarpor
   plain Bangla error — loop na.
2. **Minute-limit vs daily quota**: free limit 8K tokens/min/model,
   TapPilotX prompt boro bole porpor step-e minute-limit (429 TPM)
   hit kore app bhul kore "dine quota sesh" bolte parto. Ekhon:
   - Agent step gulo default gpt-oss-20b / gpt-oss-120b ghure ghure
     (round-robin) chole, minute-limit dui model-e choriye jay.
   - 429 ele `retry-after` + `x-ratelimit-*` header pore minute-limit
     ar daily limit alada kora hoy. Minute-limit hole age onno model,
     sob model atke thakle short wait (bounded, max 2 bar) kore nijei
     retry. "Daily free quota sesh" message shudhu ashol daily limit
     (dine 100 request/model) sesh holei ashe.
3. Prompt compact-i ache (v3.37 ledger/history trim preserve kora,
   noshto kora hoyni).

Preserve: Groq preset/default model/key link/Test Key, vision routing
qwen/qwen3.8-27b, task ledger/completed-step guard, speed trims +
timing log, accessibility-maximum node click, completion Yes/No +
100% auto-stop, Downloads .apk end-state, extra command interrupt,
verify-before-scroll, Porter/Shizuku/Accessibility, onno sob provider
unchanged, mouse, double-tap voice. No Kotlin rewrite.
2026-12-13-er unapproved fix banano hoyni.

## Verification

- Compile pipeline (aapt2 → javac → d8 → zipalign → apksigner) pass.
- 429 classification desktop logic test 12/12 pass (TPM minute vs
  RPD daily, body-only signals, retry-after wait, Go-duration parse).
- Groq parameter grep: `reasoning_effort` / `max_completion_tokens`
  shudhu Groq branch-e; dex-e string ache.
- APK audit: apksigner v1+v2+v3, signer v3.40-er same, zipalign OK,
  `resources.arsc` STORED, badging versionCode 52 / versionName 3.41,
  label TapPilotX, launchable MainActivity, dex-e
  MainActivity/AgentService/PhoneAccessService/TaskLedger,
  coroutines META-INF/services ache.
- Source zip-e keystore/password/API key nai (grep verified).

## Phone test (Walid)

1. `TapPilotX v3.41.apk` v3.40-er upore install koro.
2. Groq free key banao: https://console.groq.com/keys
   (Google diye sign in, Create API Key, naam TapPilotX).
3. App → Settings → AI Provider → Groq chip → key paste → Save →
   **Test Key** (expect: `Groq model openai/gpt-oss-20b — reply: OK`).
4. Task dao: "YouTube e giye Accessibility player ta on koro, tarpor
   ekta gaan play koro" → `start`.
5. Check: log-e `Ledger 1/2 done`, Back-er por abar Accessibility-te
   dhukbe na, soja gaan; timing log-e Groq reply speed; porpor
   step-e minute-limit ele "wait kore abar try korchi" log asha
   uchit, bhul "daily quota sesh" na.

Honest limit: Groq free quota chhoto (100 request/day/model,
8K tokens/min/model) — lomba task-e sesh hote pare, tokhon Gemini
select korte hobe. Phone test pass na hole GitHub publish na.
