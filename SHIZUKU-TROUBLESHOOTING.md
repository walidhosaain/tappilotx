# Shizuku troubleshooting (TapPilotX)

Connected means all of: Shizuku server running → Binder alive →
permission granted → UserService connected → shell verified
(uid shown). The toggle is green only then.

- NOT_INSTALLED: install Shizuku (shizuku.rikka.app), start it.
- SERVICE_NOT_RUNNING / WAITING_FOR_BINDER: open Shizuku and
  start it. After every reboot, non-root Shizuku must be started
  again. On HyperOS set Shizuku and TapPilotX battery to
  Unrestricted and allow autostart.
- PERMISSION_REQUIRED / DENIED: turn the toggle on and tap Allow,
  or allow TapPilotX in Shizuku → Application management.
- USER_SERVICE_BINDING stuck / binding failed: restart Shizuku,
  then toggle again.
- Shell verification failed / timed out: restart Shizuku; send
  the diagnostics card screenshot (Last error + Log).
- Accessibility did not bind: battery Unrestricted + autostart,
  retry, or enable Accessibility manually (second mode).
- Manual Accessibility mode works independently without Shizuku.
