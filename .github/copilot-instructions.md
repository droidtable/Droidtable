# Copilot instructions for Darkdroid

Darkdroid is an Android app built on darktable's native engine. It reuses
darktable's processing modules and XMP sidecars, and has a Kotlin UI under the
package root `darkdroid`. The plan and its current state are in `ROADMAP.md`.
Technical findings are in `docs/`. In a new session read, in this order:
`ROADMAP.md` (status and next step), `docs/development.md` (workspace, commands,
pitfalls of this machine), `docs/darktable-fork.md` (how darktable changes are
tracked), then `docs/native-engine.md` and `docs/test-coverage.md` as needed.

## Working mode: proceed autonomously

The owner wants few interruptions. Do not ask for confirmation in these cases;
do the work and report it afterwards.

- **Roadmap steps:** continue from one step or sub-step to the next without
  asking "shall I start?".
- **Files:** create, edit, move, or delete files anywhere under
  `D:\privat\Programming`, including the `darkdroid-build` worktrees and the
  darktable branch `darkdroid/5.6.2-engine`.
- **Tools:** download and install tools, SDK/NDK packages, and libraries into
  `D:\privat\Programming\darkdroid-build`.
- **Technical decisions:** choose library versions, build options, file layout,
  test design, and workarounds. Record each decision and its reason in
  `ROADMAP.md` or `docs/`.
- **Git:** all git operations, including commits, branches, rebases, and
  `git push` to existing remotes. Commit after each verified unit of work.
- **Device:** run builds, tests, and adb commands against the connected test
  phone (Fairphone 6).
- **Own state:** You are allowed to read your own session state in
  `Get-ChildItem C:\Users\A538578\.copilot\session-state` without asking. 
  You may also read the owner's session state in `C:\Users\A538578\.copilot\session-state`.

## Still ask first

- Changes outside `D:\privat\Programming` or `C:\Users\A538578\.copilot\session-state`, other than reading,
  and except for the existing Android SDK's platform-tools (adb) and user-level caches that
  tools create automatically.
- Creating GitHub repositories, forks, issues or pull requests, changing a
  repository's visibility, or publishing anything new.
- Changes to product scope or user-facing behavior, such as features, the UI
  design, supported Android versions, or the package name.
- Licensing questions, or redistributing third-party or private files (the RAW
  fixtures are private).
- Anything that needs the owner's hands: the device, new test images, or
  account logins.

## Standing rules

- Keep darktable's processing behavior unchanged. Engine-only changes must be
  guards, opaque types, or exact headless equivalents, never fake GTK APIs.
  Verify them with pixel comparisons.
- Use the darktable 5.6.2 pin and the engine branch; keep the pristine
  `darkdroid-build\source` checkout unmodified.
- Do not commit private fixtures (`docs/*.CR2`, `docs/*.cr2`, their XMPs, and
  `compatibility/local/`).
- Keep `ROADMAP.md`, `docs/native-engine.md`, and `docs/test-coverage.md`
  current when results change.
- Every piece of Kotlin app code needs a unit test, written in the same change
  (JUnit 4 under `app/src/test`; run with `.\gradlew.bat testDebugUnitTest`). Keep
  logic testable on the JVM (interfaces/fakes instead of Android classes where
  possible). Code that cannot run as a JVM test (Compose UI, Binder, SAF) must keep
  its logic in a testable class and state in the change why the rest is untested.
  Do not call Kotlin work done while its tests are missing or failing.
- Keep the existing line endings of each file.
