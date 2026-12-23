# TapPilotX v3.42 — Testing Report

Date: 2026-12-23
Status: built + audited, **not published**, **not phone-tested**.
Same signer/package as v3.41 — installs over it, key/data preserved.
Groq live key diye test hoyni; logic test + docs-based headers only.
Walid approved this fix 2026-12-23 ("Ok").

## Ki fix holo

1. **Groq minute-limit wait lomba + duita model retry**: v3.41 wait
   cap chilo ~20s, kintu 8K TPM reset-e 25–40s lagle step theme jeto.
   Ekhon `retry-after` / `x-ratelimit-reset-tokens` header onujayi
   wait step-er baki somoy onujayi scale hoy, sorbochcho ~45s, retry
   call-er jonno ~12s rekhe. Wait-er por shudhu last model na,
   **duita model-ei** (gpt-oss-20b + gpt-oss-120b) abar try hoy,
   sorbochcho 2 bar wait. Daily-limit detection unchanged — "daily
   quota sesh" shudhu ashol daily limit-ei ashe.
2. **Oversized request**: ekta request-i model-er per-minute token
   limit-er cheye boro hole (HTTP 413 / "Request too large") wait ba
   model switch-e kaj hobe na — ekhon plain Bangla message ashe
   ("request ta beshi boro… chhoto task dao, ba Gemini select koro"),
   loop na.
3. **Clean Test Key reply**: lomba raw reply na, shudhu
   `✅ Groq OK — openai/gpt-oss-20b` format (sob provider-ei).

Preserve: task ledger/completed-step memory, accessibility-maximum
(screenshot shudhu fallback), speed/timing log, completion Yes/No +
100% auto-stop, Downloads .apk end-state, extra-command
interrupt/resume, verify-before-scroll, Porter|Shizuku|Accessibility,
mouse, double-tap voice, Groq preset + qwen vision fallback,
`max_completion_tokens 4096` + `reasoning_effort low` (Groq path),
round-robin models. No Kotlin rewrite. 2026-12-13-er unapproved fix
banano hoyni.

## Verification

- Desktop logic test **15/15 pass**: 40s retry-after → 40.5s wait,
  25s → 25.5s (v3.41 give up korto), 90s → 45s cap, remaining-time
  scaling, reset-tokens fallback, oversized 413/body detection,
  normal TPM/daily oversized na, clean Test Key reply.
- Compile pipeline (aapt2 → javac → d8 → zipalign → apksigner) pass.
- APK audit: package `com.walid.phoneagent`, versionCode **53** /
  versionName **3.42**, label TapPilotX, launchable
  `.MainActivity`, Application `.PhoneAgentApp`, dex-e
  MainActivity/PhoneAgentApp/AgentService/PhoneAccessService/
  TaskLedger ache, coroutines `META-INF/services` merged,
  `resources.arsc` STORED, zipalign OK.
- Signer v3.41-er **same** (cert SHA-256
  `499e310a…c132`, v1+v2+v3 verified) — install-over-e key/data thakbe.
- APK: `TapPilotX v3.42.apk`, 1,606,966 bytes, SHA-256
  `3c5adb38d42790870ee09c289a724f7fde7ba0cf14f8f62c6573aedfa2107249`.

## Phone test (Walid)

1. `TapPilotX v3.42.apk` v3.41-er upore install koro.
2. Groq key na thakle banao: https://console.groq.com/keys
   (Google sign in → Create API Key → naam TapPilotX). Key app-ei
   paste koro, **chat-e kokhono na**.
3. App → Settings → AI Provider → Groq → key paste → Save →
   **Test Key** (expect: `✅ Groq OK — openai/gpt-oss-20b`).
4. Task dao: "YouTube e giye Accessibility player ta on koro, tarpor
   ekta gaan play koro" → `start`.
5. Check: log-e `Ledger 1/2 done`, Back-er por abar Accessibility-te
   dhukbe na, soja gaan. Porpor step-e minute-limit ele log-e
   "⏳ Groq minute-limit — Ns wait kore duita model-ei nijei abar
   try korchi…" asha uchit ar task nijei egiye jabe, majhpothe
   theme "daily quota sesh" bolbe na.

Honest limit: Groq free quota chhoto (100 request/day/model,
8K tokens/min/model) — lomba task-e sesh hote pare, tokhon Gemini
select korte hobe. Phone test pass na hole GitHub publish na.
