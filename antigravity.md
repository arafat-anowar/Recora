# Agent rules for Recora

Read `features.md` and `fix.md` before every task.

## Workflow
1. Do one feature at a time, in order.
2. Write a short plan, then code.
3. Run `./gradlew assembleDebug lintDebug`. Fix all errors.
4. Give me manual test steps for the phone and wait for my "ok".
5. After "ok": update the checklist, commit, push.
6. Never say something works unless you ran it or I confirmed it.

## Code
- Kotlin, Jetpack Compose (Material 3), latest stable AGP and libraries.
- Packages: `tile/`, `service/`, `capture/`, `overlay/`, `storage/`, `ui/`.
- No ads, analytics or internet permission.
- UI: dark, glass style, close to One UI.

## Git
- Branch `main`. Message: `feat(F03): quick settings tile`, bugs: `fix(F06): ...`
- Never commit keystores, passwords, `local.properties` or APKs.
- Never force-push or rewrite history.

## Progress
- [x] F01 - [x] F02 - [x] F03 - [x] F04 - [ ] F05 - [ ] F06
- [ ] F07 - [ ] F08 - [ ] F09 - [ ] F10 - [ ] F11 - [ ] F12
