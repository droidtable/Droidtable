# Darkdroid

An Android photo editor inspired by darktable.

## License

Darkdroid project-owned source code is licensed under **GPL-3.0-or-later**,
unless otherwise indicated. See [LICENSE](LICENSE) and the full GPLv3 text in
[COPYING](COPYING). Third-party components retain their own licenses and notices.
The former Apache-2.0 text is preserved in
[LICENSES/Apache-2.0.txt](LICENSES/Apache-2.0.txt); previously granted permissions
are not revoked.

Distributing an application linked with darktable requires GPL compliance,
including the applicable corresponding source and build/install information.
Changing the project license alone does not satisfy all distribution obligations.

## Roadmap

See [ROADMAP.md](ROADMAP.md) for the implementation plan, current milestone, and
next action. Step 1 setup is documented in
[the compatibility baseline](docs/compatibility.md), with the pinned desktop
target and planned fixture inventory in `compatibility/`.
The native-port milestones and completed Step 2a source audit are documented in
[the native engine feasibility notes](docs/native-engine.md).
Step 2b's user-local Windows setup is described in the
[desktop source-build runbook](docs/desktop-source-build.md).
The separate MSYS2/UCRT64 host toolchain is installed under
`D:\privat\Programming\darkdroid-build\msys64`, without administrator access or
system-wide PATH changes. The runbook includes its launch command and installed
versions. The pinned darktable source and recursive submodules are checked out in
`D:\privat\Programming\darkdroid-build\source`. Step 2b is complete: the source-built
desktop installation is in the sibling `install` directory, and its preview and
full-resolution Canon fixture renders match the installed references exactly.
Step 2c has a [first in-process Windows host adapter](native/host/README.md),
built with `tools\Build-HostAdapter.ps1` and exercised with
`tools\Test-HostAdapter.ps1`. It reuses native processing behind a small C ABI;
broader compatibility/error diagnostics and safe-embedding audits remain pending.
Android NDK setup and GTK separation have not started.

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

The current Java app does not require an emulator, NDK, or CMake. Emulator
acceleration and device USB drivers may need administrator assistance even though
the SDK itself does not. Install native tools when the engine-port step needs them.
