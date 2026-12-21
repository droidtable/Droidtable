# Development environment and working notes

Practical knowledge for continuing the work in a new session: where everything
lives, how to rebuild and test, and pitfalls of this machine. The plan is in
`ROADMAP.md`; the darktable fork process is in `docs/darktable-fork.md`.

## Build workspace

Everything outside this repository lives in `D:\privat\Programming\droidtable-build`
(no administrator rights, no system-wide PATH changes).

| Directory | Contents | Created by |
| --- | --- | --- |
| `msys64` | MSYS2 with the UCRT64 compilers, CMake, Ninja, Python and darktable's desktop dependencies | `docs/desktop-source-build.md` |
| `source` | Pristine darktable `release-5.6.2` checkout with submodules. Never modify. | `docs/desktop-source-build.md` §3 |
| `build`, `install` | Pristine desktop build and install; the reference darktable-cli | `docs/desktop-source-build.md` §4 |
| `source-darktable-2d` | Fork checkout, branch `droidtable/5.6.2`; remotes `origin` (fork) and `upstream` (push disabled) | `docs/darktable-fork.md` |
| `build-2d-desktop`, `install-2d-desktop` | Desktop build from the fork branch (validation gate) | `docs/desktop-source-build.md` §6 |
| `build-2d` | x86 GTK-free engine build with the host adapter | see below |
| `android-sdk` | NDK 29.0.14206865 and CMake 3.31.6 | `docs/native-engine.md` Step 2e |
| `vcpkg`, `android-deps`, `vcpkg-binary-cache` | Android dependency build, install and cache | `tools\Build-AndroidDeps.ps1` |
| `build-android` | Android arm64 engine build | `tools\Build-AndroidEngine.ps1` |
| `build-android-check` | NDK toolchain smoke build | `tools\Test-AndroidToolchain.ps1` |
| `packages` | Engine packages (zip, sha256, source archive) | `tools\New-EnginePackage.ps1` |
| `android-stage` | Last tree pushed to the phone | `tools\Test-AndroidEngine.ps1` |
| `evidence` | Build logs and records | most scripts |
| `engine-stage` | Scratch; can be deleted | — |

The adb used is the user's SDK: `%LOCALAPPDATA%\Android\Sdk\platform-tools\adb.exe`.
The test phone is a Fairphone 6 (Android 16, API 36; app minimum API 35).

### Configuring the x86 engine build (`build-2d`)

Same options as the desktop build (`docs/desktop-source-build.md` §4) plus the
engine switch and the host adapter hook, in UCRT64:

```bash
cd "$(cygpath -u "$DROIDTABLE_HOST_ROOT")"
cmake -G Ninja -S source-darktable-2d -B build-2d \
  -DCMAKE_BUILD_TYPE=Release -DBINARY_PACKAGE_BUILD=ON -DBUILD_MSYS2_INSTALL=ON \
  -DDARKTABLE_ENGINE_ONLY=ON \
  "-DCMAKE_PROJECT_INCLUDE=D:/privat/Programming/droidtable/Droidtable/native/host/InjectHost.cmake" \
  -DUSE_OPENCL=OFF -DUSE_LUA=OFF -DUSE_MAP=OFF -DUSE_CAMERA_SUPPORT=OFF \
  -DUSE_COLORD=OFF -DBUILD_PRINT=OFF -DUSE_KWALLET=OFF -DUSE_LIBSECRET=OFF \
  -DUSE_PORTMIDI=OFF -DUSE_AI=OFF -DUSE_SDL2=OFF -DUSE_GMIC=OFF -DUSE_LIBRAW=ON
```

Build with `tools\engine-port\Invoke-EngineBuildLog.ps1` (it summarises
failures), or `ninja -C build-2d` from UCRT64.

## Everyday commands

Run from the repository root in Windows PowerShell.

| Purpose | Command |
| --- | --- |
| Engine package into the APK (`droidtable.enginePackage` in `local.properties`) | `.\gradlew.bat assembleDebug` |
| Build the newest debug APK, install it on the Fairphone and start it (`-SkipBuild`, `-NoLaunch`) | `.\tools\Install-AppOnPhone.ps1` |
| Debug vs release: debug is `droidtable.app.debug` ("Droidtable (debug)", purple icon, version `0.1.0-debug`) and installs next to the release app `droidtable.app` (green icon, signed with the release key); the `tools\Test-Android*.ps1` scripts target the debug package | `.\gradlew.bat assembleDebug` / `assembleRelease` |
| Kotlin unit tests (required for all new Kotlin code, see below) | `.\gradlew.bat testDebugUnitTest` |
| Engine vs desktop, x86, all fixtures | `.\tools\Test-EngineHostAdapter.ps1` |
| Host adapter suite on the desktop build | `.\tools\Test-HostAdapter.ps1` |
| Module parameter layouts vs desktop | `.\tools\Compare-ModuleSignatures.ps1` |
| Android dependencies (cached: ~2 min) | `.\tools\Build-AndroidDeps.ps1` |
| Android engine | `.\tools\Build-AndroidEngine.ps1` |
| Engine package from the pinned commit | `.\tools\New-EnginePackage.ps1` |
| Render on the phone (preview; `-MaxDimension 0` for full size) | `.\tools\Test-AndroidEngine.ps1 -Package <zip>` |
| Publish the package on the fork | `.\tools\Publish-EnginePackage.ps1` |
| Desktop reference render | `.\tools\Render-DesktopReference.ps1 -DarktableCli <cli> -FixtureId <id>` |

**Kotlin testing rule:** all Kotlin code in the app needs a unit test in the same
change (JUnit 4, `app/src/test`; `org.json` is available). Put logic behind
interfaces so it runs on the JVM with fakes. UI, Binder and SAF glue stays thin, with
its logic in testable classes. Failing or missing tests mean the work is not done.
Test libraries: JUnit 4, `kotlin-test-junit` (assertions such as `assertFailsWith`) and
`kotlinx-coroutines-test` (`runTest`, test dispatchers). Robolectric 4.14.1 (`@RunWith(RobolectricTestRunner::class)`,
`@Config(sdk = [35])`) is used since Step 4d with the fake document provider
`app/src/test/kotlin/droidtable/storage/FakeDocumentProvider.kt` for SAF and view model tests; the first run
downloads Robolectric's Android jar. Compose UI tests come in Step 5. `EngineResourcesTest` is skipped
where symbolic links are not permitted (this Windows machine without Developer Mode).

The fixtures (`sample1.cr2`, `IMG_7894.CR2`, `IMG_8136.CR2` and their XMPs)
are private: they live in `docs\` and `compatibility\local\` and are git-ignored.
IMG_7894 and IMG_8136 must be compared single-threaded (`OMP_NUM_THREADS=1`).

## Pitfalls on this machine

- **Windows PowerShell 5.1.** No `&&`/`||`. With `$ErrorActionPreference='Stop'`,
  anything a native tool (cmake, ninja, adb, git) writes to stderr aborts the
  script: set `'Continue'` around native calls and check `$LASTEXITCODE`.
  Variable names are case-insensitive (`$r` and `$R` are the same variable).
- **Encodings.** `Get-Content`/`Set-Content` without `-Encoding` read UTF-8 as
  ANSI and corrupt characters such as `→`, `±`, `≤`; `Set-Content -Encoding UTF8`
  adds a BOM. Use `[IO.File]::ReadAllText/WriteAllText` with
  `New-Object Text.UTF8Encoding $false`. Logs written with `*>` are UTF-16.
- **Line endings.** Keep each file's existing endings: `compatibility.md`,
  `darktable-fork.md`, `desktop-source-build.md` and `native-engine.md` use
  CRLF; most other files use LF.
- **Git refs in PowerShell.** Quote `'tag^{commit}'`, otherwise PowerShell
  mangles the braces.
- **GitHub.** There is no `gh` CLI. The GitHub REST API works with the token
  from `git credential fill` (host github.com); `tools\Publish-EnginePackage.ps1`
  shows the pattern. Never print the token.
- **Long jobs.** A cold dependency build takes about 4 hours; full-size device
  tests about 10 minutes. Run them in the background and say so up front.
- **Workspace location.** In this checkout the build workspace is
  `D:\privat\Programming\droidtable\droidtable-build`. The CMake build trees and the
  fork worktree contain absolute paths to the documented
  `D:\privat\Programming\droidtable-build`, which is therefore a directory junction
  to it (`New-Item -ItemType Junction`). Do not delete it, and do not let a tool
  create a real directory there (remove it and recreate the junction if that happens).
- **Python** for helper scripts: `msys64\ucrt64\bin\python.exe`.
- **Gradle/AGP (2026-10-30).** Gradle 9.3.1, AGP 9.1.1, Kotlin 2.2.10 (owner's upgrade). The
  `gradle.properties` flags written by the AGP upgrade assistant keep the AGP 8 behaviour (`android.builtInKotlin=false`,
  `android.newDsl=false` and others); remove them one at a time only with a build check. AGP 9 rejects `Provider`
  values in `sourceSets.*.srcDir`, so `app/build.gradle` passes resolved directories; `preBuild` depends on
  `prepareEngine`/`generateEngineLayout` explicitly. AGP 9.1 needs SDK Build-Tools 36.0.0.

## Planned product changes

- Done in Step 3 (2026-10-24): the Kotlin package and namespace are `droidtable`; the
  application ID is `droidtable.app` (a single-segment ID is invalid on Android). The
  installed app is a different app than the former `com.michaeljakubec.droidtable`.
- The engine package must be rebuilt when JNI class names change (`droidtable_jni.c`);
  the local build is `tools\New-EnginePackage.ps1 -OutputDirectory <dir>`, set in `local.properties`.
- UI and product-scope decisions from Step 3 on are made with the owner.

## Pointing the APK at an engine package

`local.properties` (git-ignored) holds `droidtable.enginePackage=<zip>`; use the package `tools\New-EnginePackage.ps1`
built (currently `droidtable-build\packages\droidtable-engine-5.6.2-dd.3-arm64-v8a.zip`). After changing host adapter
code run `New-EnginePackage.ps1`, then `.\gradlew.bat assembleDebug`, then `tools\Test-AndroidEdit.ps1 -Install`
(edit and save on the phone) or `tools\Test-AndroidApp.ps1 -Install` (renders).

## Tablet emulator (Step 5.0, 2026-10-26)

For checking the large-screen layout there is an Android 35 "Google APIs Tablet" x86_64 emulator (Pixel Tablet,
2560x1600, 4 GB RAM) under `droidtable-build`: `android-sdk\emulator`, `android-sdk\system-images`,
`android-sdk\platform-tools` (a copy of the user SDK's adb) and the AVD in `avd\Droidtable_Tablet`.
`avdmanager` only sees the user SDK, so the AVD files were written by hand; recreate them from the existing
`config.ini` if they are lost.

- Start it and install the debug APK: `.\tools\Start-TabletEmulator.ps1 -Install`. The first boot takes several
  minutes and the System UI may report "not responding" once; tap Wait. It uses software rendering
  (`swiftshader_indirect`) because `-gpu auto` hung the emulator on this machine (WHPX works; this is an i7-8665U
  laptop, so the emulator is slow).
- The image runs arm64 apps through translation (`ro.product.cpu.abilist=x86_64,arm64-v8a`), so the UI and even the
  engine start, but performance numbers from the emulator mean nothing. Measure on the Fairphone.
- With the phone and the emulator both attached, the device test scripts (`Test-Android*.ps1`) stop with "Expected
  exactly one authorized adb device"; close the emulator first or unplug the phone.
- Screenshots: `adb -s emulator-5554 exec-out screencap -p` into a file (not through the PowerShell `>` operator).
