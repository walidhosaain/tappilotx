# TapPilotX

Android phone-operator AI agent by **Walid Hossain**

- GitHub: [@walidhosaain](https://github.com/walidhosaain)
- Instagram: [@phobifez](https://www.instagram.com/phobifez)
- TikTok: [@oi.walid](https://www.tiktok.com/@oi.walid)

Tell TapPilotX a task in chat (Bangla, English or Banglish). It plans
first, reads the live screen through Accessibility, asks your chosen AI
model for one JSON action at a time, moves a small mouse cursor to the
exact target, clicks with a real gesture tap and a small press animation
at the mouse tip, verifies the screen changed, and adapts the plan when
something goes wrong. Before it says a task is complete, it verifies the
result on screen — for example that the exact song you asked for is
playing, a download finished, or a game actually opened. Type `start`
to begin a planned task and `stop all` to stop everything immediately,
online or offline.

- Package: `com.walid.phoneagent` · versionCode 37 / versionName 3.26
- minSdk 26 · targetSdk 34 · Java, no Gradle required for the manual build

## Features

- Live screenshot vision with numbered element marks
- Small mouse cursor with glide, hover and a tiny tip-press click animation
- Any-task completion verification: on-screen checks plus a separate AI
  judge on a fresh screenshot before reporting "Complete"
- Plan-first execution that adapts when the situation changes
- Multi-AI providers, each with its own encrypted API key and model:
  Gemini, ChatGPT (OpenAI), Claude, Grok, DeepSeek, OpenRouter and any
  custom OpenAI-compatible endpoint
- Connection choice in **Settings → Porter and Accessibility**:
  Porter (default), Shizuku, or manual Accessibility
- Chat sessions, Deep Research, scheduled tasks with approval,
  multi-task queue, memory, flows, scoreboard, file/image/PDF analysis
- Voice input with Banglish transcription and "Hey CCC" wake word
- Approval only for password / sign-in / payment actions
- Black-and-white liquid-glass UI with a small blue accent, all-English
  interface, expanded About page with creator links and more apps

## Setup

1. Install the APK from the [latest release](../../releases/latest).
2. Settings → AI Provider: pick a provider, paste your own API key,
   choose a model, Save, then Test. Keys stay on the phone only,
   encrypted with Android Keystore. No key is baked into the app.
3. Settings → Porter and Accessibility:
   - **Porter (recommended):** install and start
     [Porter](https://github.com/d4rken-org/porter/releases/tag/v0.8.2-rc0),
     turn the toggle on in TapPilotX, and tap **Allow** — it connects
     immediately after permission. The in-app **Details** section has the
     full guideline and download button.
   - **Shizuku:** allow the permission in the Shizuku app instead.
   - **Accessibility:** tap **Open Accessibility** and turn TapPilotX on.
4. Give a task in chat, then reply `start`.

Note: Porter/Shizuku are not root. After a phone restart, Porter or
Shizuku usually needs to be started again (wireless debugging or a
computer) before TapPilotX can connect.

## Build

Manual pipeline (aapt2 → javac → d8 → zipalign → apksigner):

```bash
bash build/build.sh
```

Requires JDK 17 and an Android SDK (platform 34, build-tools 35 or 34).
The signing keystore is generated locally under `build/signer/` and is
git-ignored; never commit it.

## Safety

TapPilotX never enters passwords, OTPs or PINs, never screenshots a
password screen, and asks for approval before password, sign-in or
payment actions. You can stop it anytime with `stop all` or the
floating stop overlay.

## License

MIT — see [LICENSE](LICENSE). Shizuku API libraries in `app/libs/` are
by RikkaApps under their own licenses; Porter SDK libraries are by
d4rken-org under their own licenses.
