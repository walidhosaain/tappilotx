# Phone Agent v3.18 — Shizuku/task-chain deep audit

## Root causes found (evidence from source + Walid screenshots)
1. Toggle state mismatch: v3.17 tap handler animated thumb right but never
   updated label/track (static views). Screenshot thumb-right + grey + "Off"
   is exactly that state. Setup result only refreshed status text.
2. Shell exec had NO timeout: setupScript (accessibility+overlay+battery+
   assistant role) ran as one script; any hanging command blocked the
   setup thread forever, silently (v3.17 removed fail toast). Accessibility
   never enabled -> AgentService.begin() auto-enable fails -> task never runs.
   That is why tasks did nothing.
3. Permission re-ask: requestPermission had no granted-recheck/throttle;
   binder race could re-ask though granted in Shizuku app. Listeners were
   registered in MainActivity only, not Application (official sample).
4. Accessibility bind wait in begin() was only 3s then silent give-up.

## Fixes
- renderShizukuToggle(on): label+track+thumb from one state; settings
  rebuilt on resume and after setup; failure toast visible again.
- Shell: echo/id proof first, accessibility script alone, extras separate
  best-effort; 20s process timeout in UserService, 30s client timeout.
- PhoneAgentApp Application registers Shizuku listeners at process start.
- requestPermission: 4x granted recheck, never re-ask when granted,
  60s throttle.
- Bind wait 15s.

## Tests actually performed
- Full build pipeline pass, apksigner verify, badging v29/3.18.
- Dexdump: PhoneAgentApp, ShizukuProvider, ShellUserService, MainActivity present.
- Signer cert identical to v3.17 (installs over, key/data preserved).
- Emulator: NOT available in VM (no emulator/system-images in SDK) — not run.
- Phone test: NOT done. Walid: install, toggle on, expect green+On,
  log "Shizuku shell: SHELL_OK uid=2000", then YouTube task + start.
