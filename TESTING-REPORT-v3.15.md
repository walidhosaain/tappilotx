# Phone Agent v3.15 — Testing Report

versionCode 26 / 3.15, same signer as v3.14 (cert SHA-256 499e310a…c132), installs over, data/API key preserved.
APK 259,113 bytes, SHA-256 9d7d103a12a48fafb39b68d73a3b247deda258e08a0ab941a69f473b6823ee0e

## Fixes
1. **Settings icons**: folder emoji removed everywhere. Each category has a matching monochrome (black & white, no colour) vector icon drawn in IconView: General=person, Customisation=sliders, AI Provider=chip, Safety=lock, Voice & Wake Word=mic, Shizuku Connect=Shizuku-like droplet mark, Log=list, Cache=box, Data=database, Queue/Memory/Diagnostics=gauge, Test Scoreboard=tasks, About=info.
2. **Category isolation**: root cause — section titles are UPPERCASED for display, but the filter matched mixed-case titles, so it never fired and every category showed all settings. Now the original title is stored in the view tag, matched exactly, and non-matching sections are removed from the view tree (not just hidden). Voice shows only voice settings, Shizuku only Shizuku, etc. Back returns to the category list.
3. **Shizuku shell failure**: root cause — v3.14 shifted transaction codes the wrong way. AIDL explicit ids are offsets: transaction = FIRST_CALL_TRANSACTION(1) + id. Correct codes restored: attachApplication 18, newProcess 8, requestPermission 15, checkSelfPermission 16, getVersion 3, getUid 4 (verified against official IShizukuService.aidl). Also checkSelfPermission returns boolean (true=1); v3.14 read it as PERMISSION_GRANTED=0, so it reported "Permission granted" when it was not, then newProcess (sent to a non-existent code 7) failed with "could not start a shell process". Now permission state is read correctly, already-granted is detected without re-asking, and shell exec uses the real newProcess code.

## Verified in VM
- Full build pipeline pass (aapt2/javac/d8/zipalign/apksigner), badging v26/3.15.
- Signer cert identical to v3.14.
- No folder emoji remains in source (grep clean).
- All 14 settings sections map to a category (audited).

## Not verified
- Not phone-tested. Walid test: install over v3.14 → Settings icons B/W kina → Voice/Shizuku category te shudhu oi setting → Shizuku Connect status sothik kina → Enable everything → log e STEP/VERIFY lines, accessibility bound.
