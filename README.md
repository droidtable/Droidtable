# Droidtable

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="branding/droidtable-logo-dark.svg">
  <img src="branding/droidtable-logo-light.svg" alt="Droidtable" width="440">
</picture>

An Android photo editor built on darktable's own processing engine. It reuses
darktable's original processing modules and reads and writes the same XMP
sidecar files as desktop darktable, so edits move between desktop and phone.
The UI is written in Kotlin under the package root `droidtable` (application ID `droidtable.app`).

## Architecture

```
┌─────────────── Android app (package droidtable) ───────────────┐
│ UI process: Kotlin + Jetpack Compose                          │
│   file browser, preview, editing controls, undo/redo          │
│        │  Binder IPC (versioned requests and results)         │
│        ▼                                                      │
│ :engine process (separate; a crash here doesn't kill the UI)  │
│   Kotlin service → JNI → libdroidtable_host.so (our bridge)    │
│        ▼                                                      │
│   libdarktable.so: darktable engine, no GTK                   │
│   + 93 original processing modules                            │
│   + dependency libraries                                      │
│   + darktable data files and the Lensfun lens database        │
└───────────────────────────────────────────────────────────────┘
      reads/writes   photo.CR2  +  photo.CR2.xmp  (desktop-compatible sidecar)
```

| Part | Status |
|---|---|
| Engine, modules and dependencies on Android | Done (Step 2f) |
| darktable fork and engine packages | Done (Step 2g) |
| Engine inside the APK, separate engine process, IPC | Done (Steps 2h, 2i) |
| Kotlin UI shell: pick RAW and XMP, render preview or full size, cancel | Done (Step 3) |
| Writing XMPs back in the desktop format | Step 4: host proof, safe save logic, Binder/SAF wiring and a phone-verified edit and save of three fixtures done (Step 4 complete, engine `5.6.2-dd.3` published) |
| Small editor | Step 5 |

The plan, current step and next action are in [ROADMAP.md](ROADMAP.md).

## Where changes are stored

| Location | Contents |
|---|---|
| Fork [`droidtable/darktable`](https://github.com/droidtable/darktable) (public), branch `droidtable/5.6.2` | Every darktable change, one commit per change, labelled `build:`, `engine:` or `android:` |
| Tags `droidtable-X.Y.Z-dd.N` and [releases](https://github.com/droidtable/darktable/releases) on the fork | Each engine version, with its prebuilt package, licenses and corresponding source |
| This repository | App, the bridge between app and darktable (`native/host`), build and test scripts (`tools/`), dependency recipes (`native/android`), docs, and the pinned engine commit (`compatibility/darktable-target.json`) |
| [docs/darktable-fork.md](docs/darktable-fork.md), [docs/native-engine.md](docs/native-engine.md) | The process, and every technical decision and measurement |

### What the darktable changes are

- **Hiding the GUI code.** Code that only draws darktable's desktop interface
  (sliders, mouse handling, GTK) is wrapped in `#ifndef DARKTABLE_ENGINE_ONLY`.
  Processing code stays untouched.
- **A build option.** `DARKTABLE_ENGINE_ONLY` builds darktable without GTK.
- **Header splits.** Shared header files are separated into core and GUI parts.
- **Android fixes.** Small differences in Android's C library and compiler,
  plus making curl optional.

Image processing itself is never changed: the same algorithms must give the
same result as desktop darktable. For darktable 5.6.2 the changes are 10
commits touching 158 files (+3,816 / −59 lines).

## Adopting a new darktable release

Droidtable follows darktable releases only, never their daily development code.
The full procedure is in [docs/darktable-fork.md](docs/darktable-fork.md).

1. **Fetch** the new release and read its release notes: new modules, new
   libraries, changes to the core.
2. **Create a branch** `droidtable/<new version>` starting at the new release.
3. **Move our changes onto it** one by one. Git applies most automatically and
   stops where darktable changed the same lines.
4. **Fix those conflicts**, and guard new GUI code with the helper scripts in
   [tools/engine-port](tools/engine-port/README.md).
5. **Update the dependency list** if darktable needs new or newer libraries,
   then rebuild them (cached builds take minutes; a cold build about 4 hours).
6. **Run all compatibility checks** below. If anything fails, fix our changes;
   the app keeps using the old engine meanwhile.
7. **Tag** `droidtable-<new version>-dd.1`, push it to the fork, and publish the
   engine package (`tools\New-EnginePackage.ps1`, `tools\Publish-EnginePackage.ps1`).
8. **Update the pinned version** in `compatibility/darktable-target.json` and
   the docs.

Expected effort: a bug-fix release (5.6.x) usually needs no or few conflict
fixes, mainly running the checks. A feature release (5.8, 6.0) needs guarding
of new modules and changed GUI code and possibly new dependencies; the estimate
is one to a few days, to be measured on the first update.

### Compatibility checks

An engine version is only used when all of these pass:

| Check | Tool | Requirement |
|---|---|---|
| Desktop build from our branch | [desktop source-build runbook](docs/desktop-source-build.md) | Output identical to the official darktable release |
| Module parameters | `tools\Compare-ModuleSignatures.ps1` | All modules and parameters match desktop exactly |
| Engine on the PC vs desktop darktable | `tools\Test-EngineHostAdapter.ps1`, `tools\Test-HostAdapter.ps1` | All test RAWs identical; bad sidecars rejected |
| Android build | `tools\Build-AndroidEngine.ps1`, `tools\New-EnginePackage.ps1` | All libraries correct for the phone and complete |
| Render on the phone | `tools\Test-AndroidEngine.ps1` | Within the measured tolerance limits, at preview and full size |
| Sidecars from the previous release | fixtures in `compatibility/` | Still open correctly |

Sidecars written by a newer desktop darktable than the app's engine are
refused rather than misread; older sidecars are upgraded by darktable's own
code. Test coverage per module and feature is tracked in
[docs/test-coverage.md](docs/test-coverage.md).

## License

Droidtable project-owned source code is licensed under **GPL-3.0-or-later**,
unless otherwise indicated. See [LICENSE](LICENSE) and the full GPLv3 text in
[COPYING](COPYING). Third-party components retain their own licenses and notices.
The former Apache-2.0 text is preserved in
[LICENSES/Apache-2.0.txt](LICENSES/Apache-2.0.txt); previously granted permissions
are not revoked.
The logo and launcher icon are dedicated to the public domain under CC0-1.0; see
[branding/README.md](branding/README.md).

Distributing an application linked with darktable requires GPL compliance,
including the applicable corresponding source and build/install information.
Changing the project license alone does not satisfy all distribution obligations.

## Documentation

- [ROADMAP.md](ROADMAP.md): plan, current step and next action.
- [docs/development.md](docs/development.md): build workspace layout, everyday
  commands, and pitfalls of the development machine.
- [docs/compatibility.md](docs/compatibility.md): compatibility contract;
  pinned target and fixtures in `compatibility/`.
- [docs/native-engine.md](docs/native-engine.md): engine port log, findings
  and measurements.
- [docs/desktop-source-build.md](docs/desktop-source-build.md): Windows host
  toolchain (MSYS2/UCRT64 under `D:\privat\Programming\droidtable-build\msys64`,
  no administrator rights) and desktop source build.
- [native/host/README.md](native/host/README.md): the C ABI bridge and worker.
- [docs/darktable-fork.md](docs/darktable-fork.md): fork, packaging and
  release-adoption process.

## Build

Open this project in Android Studio, or run `./gradlew assembleDebug` with a
configured Android SDK.

### Windows: user-only Android SDK

Administrator rights are not normally needed to build the app. Install the
official Android SDK command-line tools into
`%LOCALAPPDATA%\Android\Sdk\cmdline-tools\latest`, keeping the archive's `bin`
and `lib` directories directly inside `latest`.

With Java 17 available, run the following in PowerShell. Review and accept the
SDK licenses when prompted:

```powershell
$sdk = Join-Path $env:LOCALAPPDATA 'Android\Sdk'
$manager = Join-Path $sdk 'cmdline-tools\latest\bin\sdkmanager.bat'
& $manager "--sdk_root=$sdk" --licenses
& $manager "--sdk_root=$sdk" 'platform-tools' 'platforms;android-35' 'build-tools;35.0.0'
```

Set `sdk.dir` in the ignored repository-root `local.properties` file to the SDK's
absolute path, escaping backslashes as `\\`. No system-wide environment-variable
changes are required. In IntelliJ, use Java 17 as the Gradle JVM, then reload the
Gradle project. Build from PowerShell with `.\gradlew.bat assembleDebug`.

Building the app does not require the NDK or CMake: it packages a prebuilt engine
package. Emulator acceleration and device USB drivers may need administrator
assistance even though the SDK itself does not. The native engine build uses a
separate user-local NDK and toolchain under
`D:\privat\Programming\droidtable-build`; see
[docs/native-engine.md](docs/native-engine.md).

### Rebuild and install a modified release

Everything in a release can be rebuilt and modified. The app builds against an
engine package; set `droidtable.enginePackage` in `local.properties` (or with
`-P`) to the zip of an [engine release](https://github.com/droidtable/darktable/releases)
(for `v0.1.0`: `droidtable-5.6.2-dd.53`, the package named in its `SOURCES.md`),
or to a zip you built from source with `tools\New-EnginePackage.ps1`. Then run
`.\gradlew.bat assembleRelease` with your own signing key in a properties file
(`storeFile`, `storePassword`, `keyAlias`, `keyPassword`) passed as
`-Pdroidtable.keystoreProperties=<path>`; without it the release APK stays
unsigned. The official release key is private, so a rebuilt APK has a different
signature: uninstall the official app before installing yours. The corresponding
source of every component is listed in the engine package's `SOURCES.md` and in
[docs/release.md](docs/release.md).
