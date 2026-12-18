# Phone Agent — improvement roadmap (Muse's own, 2026-12-09)

Not Claude's advice: the Claude consultation Walid asked for on 2026-12-09 is
blocked on Anthropic identity verification he must complete himself; the brief
was never sent. This roadmap is grounded in today's real failures and the
current code (accessibility-tree-only screen reading in AgentService /
PhoneAccessService, one JSON action per LLM loop, loop detection at 5 repeats).

## Priority order

1. **Screenshot vision grounding (only when stuck)** — today the agent could
   not see the keyboard search button and looped "click korchi" on a Chrome
   download button. When the accessibility tree is empty/ambiguous or an
   action fails twice, take one screenshot (AccessibilityService.takeScreenshot,
   Android 11+), downscale it, and let Gemini point at exact coordinates.
   Not every step: keeps quota, speed and privacy sane.
2. **Plan-first + verify-done** — before acting, show a short plan in the
   taskbar checklist; after the last step, verify the end state (e.g. the
   Alfaaz song is actually playing, the APK actually downloaded) instead of
   trusting that taps landed. Re-plan on mismatch.
3. **App-wise memory / recipes** — remember successful sequences per app
   (YouTube search+enter, Chrome Download anyway/Keep, WhatsApp send) and
   replay the deterministic parts without an LLM call each step: faster,
   cheaper, fewer loops.
4. **Fast paths** — open-app, search intents and deep links done directly in
   code; send only screen diffs to the model instead of the full tree.
5. **Stuck-recovery ladder** — click → gesture tap → coordinate tap → scroll/
   back → screenshot vision → ask Walid with the screenshot attached, instead
   of repeating a failed action.
6. **Test scoreboard** — 10 standard tasks (Calculator, YouTube play, Chrome
   APK download, WhatsApp message, Settings toggle, etc.) with pass/fail
   logged per version, so "perfectly kaj kore" is measured, not guessed.
7. **Wake-word battery** — "Hey CCC" recognizer cycling costs battery and can
   false-wake; add duty-cycling / sensitivity tuning after the above.

## Boundaries already set by Walid (keep)
- Approval only for password / sign-in / payment — not APK install or
  WhatsApp messages he asked for.
- Listen-only voice, no live talkback; Banglish dictation to text.
- Unlimited steps, but ask when looping in one place.
- Manual permission options stay; Shizuku Connect is a small extra.

## Suggested v2.6 scope (needs Walid's go-ahead)
Items 1 + 2 + the test scoreboard (6). Recipes/fast paths after v2.6 proves
itself on his phone.
