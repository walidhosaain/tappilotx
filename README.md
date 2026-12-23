<div align="center">

<img src="icon-master-1024.png" width="128" alt="TapPilotX logo" />

# TapPilotX

**An Android phone-operator AI agent — tell it a task in chat, and it
operates your phone for you: opens apps, taps, types, scrolls, verifies
the result on screen, and only then says "Complete".**

[![Release](https://img.shields.io/github/v/release/walidhosaain/tappilotx)](../../releases/latest)
[![License: MIT](https://img.shields.io/badge/License-MIT-blue.svg)](LICENSE)
![Platform](https://img.shields.io/badge/platform-Android%208.0%2B-green)

[Download APK](../../releases/latest) · [Report an issue](../../issues)

✅ **Tested on a real device and working perfectly.**

</div>

---

## Table of contents

- [What is TapPilotX?](#what-is-tappilotx)
- [Screenshots](#screenshots)
- [Features](#features)
- [How it works (architecture)](#how-it-works-architecture)
- [How to use](#how-to-use)
  - [1. Install](#1-install)
  - [2. Add an AI provider API key](#2-add-an-ai-provider-api-key)
  - [3. Connect Porter / Shizuku / Accessibility](#3-connect-porter--shizuku--accessibility)
  - [4. Give a task](#4-give-a-task)
- [Voice: "Hey CCC"](#voice-hey-ccc)
- [Scheduled tasks](#scheduled-tasks)
- [Deep Research](#deep-research)
- [Safety](#safety)
- [Limitations](#limitations)
- [Build from source](#build-from-source)
- [Project structure](#project-structure)
- [Credits](#credits)
- [License](#license)

## What is TapPilotX?

TapPilotX is a phone-controlling AI agent for Android, created by
**Walid Hossain**. Instead of only chatting, it can actually operate the
phone: you describe a task in Bangla, English or Banglish — for example
"play this song on YouTube", "install this app from the Play Store",
"download this file", or "open the game and get into a match" — and
TapPilotX plans the steps, looks at the live screen, moves a small
visible mouse cursor to the exact target, clicks with a real gesture
tap, checks that the screen changed, and repeats until the task is
truly done.

Crucially, it does **not** declare success blindly. Before reporting
"Complete", it verifies the result on screen: the exact song you asked
for is playing (not a different one that was already playing), the
download actually finished, the game really opened (not stuck on a
loading screen). For tasks without a simple on-screen signal, a
separate AI judge call examines a fresh screenshot and must confirm
completion with visible evidence.

| | |
|---|---|
| Package | `com.walid.phoneagent` |
| Version | 3.42 (versionCode 53) |
| Min / target SDK | 26 (Android 8.0) / 34 (Android 14) |
| Language | Java (no Kotlin rewrite), manual build — no Gradle needed |
| UI | Black-and-white liquid glass with a small blue accent, all-English |

## Screenshots

<div align="center">

<img src="docs/screenshots/drawer.jpg" width="300" alt="TapPilotX drawer with chat sessions, Deep Research, Scheduled, Flows and creator links" />
<img src="docs/screenshots/ai-provider-settings.jpg" width="300" alt="AI Provider settings with Gemini, ChatGPT, Claude, Grok, Groq, DeepSeek, OpenRouter and Custom options" />

<br />
<sub>Drawer — sessions, Deep Research, Scheduled, Flows, Memory &nbsp;·&nbsp; AI Provider settings — bring your own key for any provider</sub>

</div>

## Features

### Agent core
- **Plan-first execution** — common tasks get an instant local plan;
  complex tasks get an AI-written plan. If something goes wrong
  mid-task, the agent re-reads the situation and adapts the plan
  instead of looping.
- **Live screen vision** — screenshots with numbered set-of-marks
  badges over tappable elements, so the model points at a numbered
  element instead of guessing raw coordinates.
- **Accurate mouse** — a small visible cursor glides to the target,
  snaps to the exact centre of the clickable element, and clicks with
  a real gesture tap plus a tiny press animation at the mouse tip.
  Duplicate same-label targets far from the intended one are rejected.
- **Any-task completion verification** — deterministic on-screen checks
  (e.g. YouTube pause icon + advancing time + matching title, Play
  Store "Installing"/"Open") plus a separate **AI judge** on a fresh
  screenshot for downloads, games, messages and anything else. It
  needs strong confidence and visible evidence before saying
  "Complete"; otherwise it keeps working or explains what is missing.
- **Loop guard (v3.27, audit-fixed v3.28)** — copy/link taps run at
  most twice in a task and verify the clipboard actually changed (or
  the "copied" toast) right after tapping; a third copy attempt is
  blocked and replaced by a judge check + the next step. Other actions
  are only loop-blocked when repeated on the same target on the same
  screen, so scrolling and legitimate repeats still work. No copy loops.
- **Orb double-tap voice (v3.29)** — while a task runs, double-tap the
  collapsed orb and speak; pause to send. The spoken extra
  command has highest priority and is done before the main task
  resumes (say "copy hoye geche, porer step e jao" and it moves on).
- **Verify-before-scroll Play Store install (v3.30)** — every screen is
  checked first for the exact app anywhere visible; if it is there, its
  own Install button is tapped immediately with no scrolling past it
  (sponsored cards excluded, "GitHub mobile" matches "GitHub"). Only
  when the app is not visible does it scroll, re-verifying each screen.
  Extra commands interrupt mid-task at once, do the small help first,
  then resume the existing plan.
- **Audit fixes (v3.31)** — double-tap voice cancel/error no longer
  hangs the task, a failed Install tap falls through to the judge/LLM
  instead of looping, and exact-title matching rejects lookalikes
  (WhatsApp Business, PUBG NEW STATE, GitHub Copilot).
- **Accessibility-maximum hybrid (v3.32–v3.34)** — real accessibility
  element/node clicks are the main path; screenshots are taken only
  when accessibility cannot see the screen (sparse/canvas/game), after
  repeated failure, or for loop escape. Accessibility-only mode is
  enforced end to end, sliders adjust exactly one level, and the
  completion judge no longer screenshots rich screens.
- **Task ledger / completed-step memory (v3.37–v3.39)** — multi-step
  tasks are split into subgoals with done/active/pending state and
  completion evidence, so finished steps are skipped instead of
  repeated (no re-entering a settings page to re-toggle a switch that
  is already ON).
- **Faster steps (v3.37)** — slimmer prompts, one screen snapshot per
  step, less frequent judge calls, and a per-step timing log.
- **Completion without checking loops (v3.35–v3.36)** — 100%-confirmed
  completion auto-stops; if it only looks complete, a brief on-screen
  "Kaj ta ki shesh korbo?" Yes/No popup asks you instead of looping
  back/scroll to re-check. A finished `.apk` in Downloads is recognised
  as an end state, and raw Android class names are never shown.
- **Autonomous recovery** — loop detection, failed-action feedback to
  the model, scroll-direction semantics, ad classification (a feed ad
  is scrolled past; only a real in-video pre-roll is skipped/waited
  out), and Play Store guards against sponsored/wrong-app installs.
- **Multi-task queue** with pause/resume checkpoints and a live task
  timeline.

### AI providers (bring your own key)
Each provider keeps its own API key and model choice, encrypted on the
phone with Android Keystore. **No key is baked into the app.**

| Provider | Notes |
|---|---|
| Google Gemini | Default. Free-tier friendly; on HTTP 429 quota errors it auto-switches to the next Gemini model (quota is per-model) |
| ChatGPT (OpenAI) | e.g. `gpt-4o-mini` |
| Claude (Anthropic) | e.g. `claude-sonnet-4-5` |
| Grok (xAI) | e.g. `grok-4` |
| Groq | Free preset (v3.40+): `openai/gpt-oss-20b` default, `gpt-oss-120b`, multimodal `qwen/qwen3.8-27b` for screenshot fallback; round-robin models, minute-limit wait-and-retry, clean Test Key reply |
| DeepSeek | e.g. `deepseek-chat` |
| OpenRouter | Any model id on OpenRouter |
| Custom | Any OpenAI-compatible endpoint (base URL usually ending in `/v1`) |

### Connection modes
**Settings → Porter and Accessibility** — pick one:

- **Porter (default, recommended)** — [Porter](https://github.com/d4rken-org/porter)
  is a maintained Shizuku alternative. Turn the toggle on, tap
  **Allow** in Porter's dialog, and TapPilotX connects immediately
  (official Porter SDK 0.9.1 permission callback, no polling). It then
  verifies shell access (`id`, expecting uid 2000) before turning the
  toggle green, and enables Accessibility for you.
- **Shizuku** — official Shizuku API 13.1.5 with a full connection
  state machine (binder → permission → UserService → shell verify).
  The toggle only turns green after shell verification succeeds.
- **Accessibility (manual)** — no extra app needed. An always-visible
  **Open Accessibility** button takes you to the system Accessibility
  settings to turn TapPilotX on or off.

### Chat, voice and more
- **Unified chat + task** — talk to it like a normal AI chat (it
  replies in your language, Banglish by default); when it proposes a
  phone task, reply **`start`** and it begins. **`stop all`** stops
  everything instantly — task, queue, overlays, mouse — online or
  offline.
- **Chat sessions** — multiple persistent conversations in a drawer,
  with task history and memory.
- **Voice input** — tap the mic and speak; speech is transcribed
  accurately to Banglish for review before sending. Wake word:
  **"Hey CCC"**. Mid-task, double-tap the floating orb to give
  a priority extra command by voice.
- **Deep Research** — a research mode that searches, cross-checks
  sources for credibility, and produces a report you can export.
- **Scheduled tasks** — plan a task for later; you get an approval
  notification before it runs.
- **File / image / PDF analysis**, smart notifications (never
  auto-sends), offline basic commands, automation flows, a task
  scoreboard, and diagnostics/memory managers in Settings.
- **About page** — creator details with big tappable GitHub /
  Instagram / TikTok logos and a "More apps by Walid" section.

## How it works (architecture)

```
You (chat / voice)
      │
      ▼
MainActivity ── chat sessions, settings, About, task confirmation
      │
      ▼
AgentService ── plan → act → verify loop
      │            │
      │            ├─ LlmClient ── Gemini / OpenAI / Claude / Grok /
      │            │               DeepSeek / OpenRouter / custom
      │            │               (one JSON action per step)
      │            │
      │            └─ AI judge ── fresh screenshot, strict
      │                            completion verification
      ▼
PhoneAccessService (Accessibility)
      ├─ reads the UI tree (elements, bounds, labels)
      ├─ screenshot vision with numbered marks
      ├─ mouse cursor overlay + real gesture taps / typing / scrolling
      └─ verifies the screen actually changed after each action

PorterClient / ShizukuClient (optional, for system-level help)
      └─ permission → UserService → shell verify (uid 2000)
         → enables Accessibility, app/system operations
```

Step by step:

1. **Plan.** TapPilotX writes a short plan first (instant local plan
   for common tasks, AI plan for complex ones).
2. **See.** It captures the live screen: the Accessibility UI tree
   plus, when needed, a screenshot with numbered badges on tappable
   elements.
3. **Decide.** Your chosen AI model receives the task, plan, screen
   and history, and returns exactly one JSON action (tap element N,
   type text, scroll, open app, …).
4. **Act.** The mouse glides to the element's exact centre and clicks
   with a real gesture; typing, scrolling, back/home/recents and app
   launching work the same way.
5. **Verify the step.** The screen is re-read; if nothing changed or
   the wrong thing happened, that failure is fed back to the model and
   the plan adapts.
6. **Verify completion.** Deterministic checks and/or the AI judge
   confirm the *requested* result is really on screen. Only then does
   the task stop and report **"Complete"**.

Key source files (all Java, `app/src/main/java/com/walid/phoneagent/`):

| File | Role |
|---|---|
| `MainActivity.java` | UI: chat, drawer sessions, settings folders, About |
| `AgentService.java` | Task loop: plan, act, verify, judge, recovery |
| `PhoneAccessService.java` | Accessibility: UI tree, gestures, mouse overlay |
| `LlmClient.java` | Multi-provider AI client (chat, vision, judge, research) |
| `PorterClient.java` | Porter SDK integration, instant permission callback |
| `ShizukuClient.java` / `ShellUserService.java` | Shizuku state machine + UserService shell |
| `SecureKeys.java` | API keys encrypted with Android Keystore |
| `VoiceController.java` / `WakeWordService.java` | Mic input, Banglish transcription, "Hey CCC" |
| `ScheduleReceiver.java` | Scheduled tasks with approval notification |
| `OfflineEngine.java` | Basic commands that work without network |

## How to use

### 1. Install

Download **`TapPilotX v3.42.apk`** from the
[latest release](../../releases/latest) and install it. Updating over
an older TapPilotX/Phone Agent build keeps your API key and data
(same package and signer).

### 2. Add an AI provider API key

1. Open TapPilotX → **Settings → AI Provider**.
2. Pick a provider (Gemini is the easiest free start — get a key from
   [Google AI Studio](https://aistudio.google.com/apikey)).
3. Paste **your own** API key, choose a model, tap **Save**, then
   **Test**.

Keys never leave the phone except to call that provider's API, and are
stored encrypted with Android Keystore. Never share your API key with
anyone — including in chat or screenshots.

### 3. Connect Porter / Shizuku / Accessibility

Open **Settings → Porter and Accessibility** and choose a mode:

**Porter (recommended)**
1. Install Porter:
   https://github.com/d4rken-org/porter/releases/tag/v0.8.2-rc0
2. Start Porter once (wireless debugging on the phone, or via a
   computer — Porter guides you). This is a one-time setup per boot;
   Porter/Shizuku are not root and usually must be started again after
   a phone restart.
3. In TapPilotX, select **Porter**, turn the toggle **on**, and tap
   **Allow** in Porter's permission dialog — it connects immediately,
   verifies shell access, and turns green.
4. The **Details** section inside the Porter settings has the full
   in-app guideline and a download button.

**Shizuku**
1. Install and start [Shizuku](https://shizuku.rikka.app/).
2. Select **Shizuku**, turn the toggle on, allow the permission.
   The diagnostics card shows binder / permission / UserService /
   shell status and the execution uid.

**Accessibility (manual, no extra app)**
1. Select **Accessibility**.
2. Tap **Open Accessibility** and turn TapPilotX on in the system
   settings. For reliability also allow unrestricted battery usage
   for TapPilotX (some phones, e.g. Xiaomi HyperOS, kill background
   services aggressively).

### 4. Give a task

1. Type or speak your task in chat, e.g.
   *"YouTube e [song name] gaan ta play koro"*.
2. TapPilotX replies with its plan — reply **`start`** to begin
   (`shuru`, `go`, `ok`, `ha` also work).
3. Watch the mouse work. Say or type **`stop all`** anytime to stop
   everything immediately.
4. When the result is verified on screen, it stops and says
   **Complete**.

Tips: name the exact song/app/file you want — completion verification
matches against that name. Approval is only requested for password,
sign-in or payment actions; everything else runs without nagging.

## Voice: "Hey CCC"

- Tap the mic in chat to dictate; speech is transcribed to Banglish
  and inserted for your review (it does not send by itself).
- Enable the wake word in **Settings → Voice & Wake Word** and say
  **"Hey CCC"** to start listening hands-free. TapPilotX listens and
  acts; it does not talk back over your task.

## Scheduled tasks

Create a task with a time in the Scheduled section. When the time
comes you get a notification and approve before it runs — nothing
executes silently behind your back.

## Deep Research

Switch to Deep Research from the drawer for questions that need real
research: it gathers sources, weighs credibility, and returns a
structured report you can export, instead of a one-line guess.

## Safety

- Never enters passwords, OTPs or PINs, and never screenshots a
  password screen.
- Asks for approval only before password, sign-in or payment actions.
- `stop all` and the floating stop overlay halt everything instantly,
  even offline.
- API keys stay on-device, Keystore-encrypted; no key is baked into
  the APK or this repository.
- Porter/Shizuku access is used only after you tap Allow, and shell
  access is verified (uid 2000) before the app claims "connected".

## Limitations

- **Accuracy is high, not 100%.** Vision + element snapping + step
  verification make taps reliable, but no phone agent can guarantee
  every tap on every app. Watch the first run of a new kind of task.
- **AI quota/cost is yours.** Every step is an AI call and screenshot
  vision uses more quota; free tiers (e.g. Gemini's per-model daily
  limit) can run out — the app auto-switches Gemini models on quota
  errors, but a busy day may still need a paid key or a wait.
- **Porter/Shizuku restart after reboot.** Without root, they must be
  started again after each phone restart (wireless debugging/computer).
- **Background restrictions.** Aggressive battery managers (notably
  Xiaomi HyperOS) can kill the service; allow unrestricted battery
  and autostart for TapPilotX and Porter/Shizuku.
- Games and canvas-heavy apps expose little UI tree, so the agent
  relies more on screenshot vision there — slower and less certain.
- Not every provider/model supports vision equally; if taps look
  blind, switch to a vision-capable model.

## Build from source

No Gradle required — a manual Android pipeline
(aapt2 → javac → d8 → zipalign → apksigner):

```bash
git clone https://github.com/walidhosaain/tappilotx.git
cd tappilotx
bash build/build.sh
```

Requirements:

- JDK 17
- Android SDK with platform 34 and build-tools 35 (or 34)
- The signing keystore is generated locally under `build/signer/`
  (git-ignored). **Never commit it** — anyone with your keystore can
  sign updates as you.

Third-party jars live in `app/libs/` (Shizuku API 13.1.5, Porter SDK
0.9.1, Kotlin stdlib/coroutines for the Porter SDK bridge).

## Project structure

```
tappilotx/
├── app/
│   ├── libs/                  # Shizuku / Porter / Kotlin jars
│   └── src/main/
│       ├── AndroidManifest.xml
│       ├── aidl/              # IShellService.aidl (Shizuku UserService)
│       ├── java/com/walid/phoneagent/   # all app code (Java)
│       └── res/               # icons, strings, accessibility config
├── build/build.sh             # manual build pipeline
├── docs/screenshots/          # README screenshots
├── icon-master-1024.png       # app icon master
├── TESTING-REPORT-v*.md       # per-version test reports
├── SHIZUKU-TROUBLESHOOTING.md
└── LICENSE
```

## Credits

Created by **Walid Hossain**

- GitHub: [@walidhosaain](https://github.com/walidhosaain)
- Instagram: [@phobifez](https://www.instagram.com/phobifez)
- TikTok: [@oi.walid](https://www.tiktok.com/@oi.walid)

More apps by Walid (also listed in TapPilotX → About): LiquidDrive,
HTML to APK Builder, Lumama, SphereShot 360, FPSCam, Metadata
Cleaner, WA Archive, URL Player, SmoothCam and the Free Fire
Giveaway app.

Built with the [Shizuku API](https://github.com/RikkaApps/Shizuku-API)
by RikkaApps and the [Porter SDK](https://github.com/d4rken-org/porter)
by d4rken-org, under their own licenses.

## License

MIT — see [LICENSE](LICENSE). Third-party libraries in `app/libs/`
remain under their respective licenses.
