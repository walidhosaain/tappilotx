# Phone Agent v3.17 — testing report
Root cause: IShellService TRANSACTION_exec was FIRST_CALL_TRANSACTION+1; AIDL first method is +0. Permission showed granted but every shell exec transact hit an unknown code, so setup failed.
Fix: exec code +0 (destroy stays Shizuku reserved 16777114). Toggle ON now runs full enable-everything automatically; extra Enable button removed; silent success, diagnostics only in Log; category renamed "Accessibility and Shizuku"; app open with toggle on + granted + accessibility off auto-enables silently.
Verified: build pipeline, apksigner, signer match v3.16, badging 28/3.17.
Not phone-tested: toggle on -> green, accessibility bound, task run.
