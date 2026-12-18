# TapPilotX v3.22 — Testing Report

Date: 2026-12-18

## Build
- versionCode 33, versionName 3.22, package com.walid.phoneagent (unchanged, installs over v3.21 preserving API key/data)
- App label TapPilotX (manifest + strings), Modify 4 minimal blue-accent mouse logo icon
- APK: TapPilotX v3.22.apk, 316,457 bytes
- SHA-256: af19b3c980471aa85b4b4f5de447d08cd685b122123678d0752c5eb47b387f94
- Signer certificate SHA-256 identical to v3.21 (499e310a…c132)

## Changes in v3.22
- Rebrand Phone Agent → TapPilotX, new minimal logo
- All app UI/instructions in English (agent still replies in user's language, default Banglish)
- Multi-AI providers: Gemini, OpenAI/ChatGPT, Claude, Grok, DeepSeek, OpenRouter, custom OpenAI-compatible — per-provider API key + model, encrypted storage
- Small mouse cursor restored (smaller than before), real gesture click execution
- Shizuku transaction-code fix, simple permission toggle
- GitHub-ready README, LICENSE, .gitignore, no secrets in source

## Verified in VM
- Full build pipeline: aapt2 compile/link, javac, d8, zipalign, apksigner sign
- apksigner verify v1+v2+v3 true, 1 signer, signer match with v3.21
- aapt2 badging: versionCode 33 / 3.22, label TapPilotX, launcher MainActivity
- zipalign check successful

## Not verified (honest)
- Not phone-tested: install/open, Shizuku toggle grant, YouTube task click accuracy, multi-AI provider calls, mouse glide/blink on Redmi 12
- Walid test: install over v3.21 → name/logo check → Shizuku toggle → YouTube task + "start" → video/screenshot
