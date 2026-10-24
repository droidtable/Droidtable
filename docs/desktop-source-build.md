# Step 2b: Windows desktop source-build runbook

## Status

**Host toolchain installed user-only on 2026-10-19.** The user subsequently
authorized installation after initially requesting instructions only. MSYS2,
UCRT64 C/C++ compilers, CMake, Ninja, and the development packages below are now
installed under `D:\privat\Programming\darkdroid-build\msys64`. No elevation,
machine-wide PATH changes, or changes to the existing darktable installation
were made.

CMake/Ninja compiled, linked, and ran separate C and C++17 smoke programs
successfully. Dependency discovery through UCRT64 `pkg-config` also succeeded.
The pinned source and all seven recursive submodules were acquired on 2026-10-19
under `D:\privat\Programming\darkdroid-build\source`. HEAD is detached at
`20891f6c6fa7be995e5bf9dff9d1ee5062051773`, with `core.autocrlf=false`.
The worktree is clean and all submodule revisions match the parent commit.
Acquisition evidence is in `evidence\source-acquisition.log`,
`evidence\source-commit.txt`, `evidence\submodules.txt`, and
`evidence\source-status-before.txt` under the separate build workspace.

**Step 2b completed on 2026-10-19 for the supplied Canon CR2/XMP fixture.**
The unmodified pinned source configured, compiled, and installed successfully
using the commands below. The installed CLI reports `darktable 5.6.2`.
Both preview and full-resolution export pairs were repeatable and matched the
installed desktop references exactly in decoded RGB48 pixels.

### Completed desktop baseline

The separate installation is `D:\privat\Programming\darkdroid-build\install`.
The build includes the core, 153 plugin DLLs, CLI, and resources with the optional
features below disabled. It is not an Android build or a standalone Windows
distribution: UCRT64 runtime DLLs must remain available on process-local PATH.

`cmake --install` does not ship the Lensfun database. darktable then
silently skips lens correction, with only a log warning. Since 2026-10-22 the
install includes the database, copied from MSYS2:
`msys64\ucrt64\share\lensfun\version_1` → `install\share\lensfun\version_1`.
Official darktable Windows packages ship it as well. Renders of fixtures
without the lens module are unaffected.

| Mode | Dimensions | Samples compared with installed reference | Changed samples | Max error / RMSE |
| --- | --- | --- | --- | --- |
| Preview | 2048 x 1370 | 8,417,280 | 0 | 0 / 0 |
| Full resolution | 8726 x 5840 | 152,879,520 | 0 | 0 / 0 |

Private render runs under `compatibility\local\runs`:

- Preview: `20261019T134244038Z-b493e1ed2be2401583537a904c51ee49`.
- Full resolution: `20261019T134334137Z-a469d280156b4b0384b2fa8da43e8eae`.

Build evidence under the sibling workspace's `evidence` directory includes
`configure.log`, `build.log`, `install.log`, `CMakeCache.txt`,
`compile_commands.json`, `install_manifest.txt`, `cli-version.txt`,
`ucrt64-runtime-dlls.json`, and `source-build-result.json`. Comparison metrics
are in `preview-vs-installed.json` and `full-vs-installed.json`; run paths are
also stored in `reference-run-directories.txt`. The runner's generic
`binaryProvenance` description says user-supplied installation; the actual local
source-build provenance is recorded in `source-build-result.json` and the build
records, not inferred from that generic field.

The source remained clean (`source-status-after.txt` is empty), and
`submodules-after.txt` matches the original inventory. Original RAW/XMP hashes
were independently rechecked and unchanged. CMake emitted upstream SQLite target
deprecation warnings, and the resource checks emitted jsonschema CLI deprecation
warnings; neither required source changes.

This completes the host baseline gate only. It does not establish GTK separation,
an in-process adapter, Android compatibility, 5.6.1 validation, or wider camera
coverage. Those followed in Steps 2c-2g (see `ROADMAP.md`).

### Installed toolchain record

- Official archive: `msys2-base-x86_64-20260927.sfx.exe`, from the
  [dated MSYS2 release](https://github.com/msys2/msys2-installer/releases/tag/2026-09-27).
- SHA-256, verified before extraction against the published release digest:
  `ad336cccfda47758b5e15cda993fbba421115cb0b126697daef1ee4dfe37209f`.
  The matching official `.sha256` file is also retained.
- GCC/G++ 16.2.0 (MSYS2 Rev6), CMake 4.4.4, Ninja 1.13.2; all resolve under
  `/ucrt64/bin`, not an MSYS compiler.
- 390 installed packages, including transitive dependencies. Full version and
  explicit-package inventories are stored locally; this is not a hermetic pin.
- The base runtime update closed its own shell as expected; updates continued
  in a fresh shell. The final full update reported nothing left to upgrade.

Local evidence is in `D:\privat\Programming\darkdroid-build\evidence`:
`bootstrap.json`, the published checksum, `extract.log`, `update-*.log`,
`packages-install.log`, `packages.txt`, `explicit-packages.txt`, tool paths and
versions, and `dependency-versions.txt`. Smoke sources are in `smoke`, with
generated build output in `smoke-build` and configure/build/test logs alongside.
Re-run them from UCRT64 with:

```bash
cd "$(cygpath -u "$DARKDROID_HOST_ROOT")"
cmake --build evidence/smoke-build --parallel 2
ctest --test-dir evidence/smoke-build --verbose --output-on-failure
```

This is the **Windows host** toolchain, not the Android NDK. The Android
toolchain was installed separately in Step 2e (`docs/native-engine.md`).

This runbook follows the pinned upstream
[Windows instructions](https://github.com/darktable-org/darktable/blob/20891f6c6fa7be995e5bf9dff9d1ee5062051773/packaging/windows/README.md).
No administrator rights or system-wide PATH changes are intended. Corporate
software/network restrictions still apply; do not bypass them or security warnings.

## 1. Choose isolated directories and install MSYS2

Use a short ASCII-only, user-writable local NTFS path with no spaces. Current:

```text
D:\privat\Programming\darkdroid-build\
    msys64\     Separate MSYS2/UCRT64 environment
    source\     Pinned darktable source, including submodules
    build\      Out-of-tree CMake build
    install\    New source-built darktable; never the existing installation
    evidence\   Setup, source, dependency, configure, and build records
```

Allow several GB of disk space and substantial download/build time. Do not
overwrite an existing directory or reuse someone else's MSYS2 installation.

Download an official x86_64 MSYS2 installer from
https://www.msys2.org/ and its matching `.sha256` checksum. Record its exact
release URL and checksum in `evidence`. Verify the checksum using PowerShell's
`Get-FileHash -Algorithm SHA256` before running it. Install only into the separate
`msys64` directory above; do not request elevation or change machine-wide PATH.
If installation requires elevation or is blocked by policy, stop and resolve that
with the machine owner rather than working around the restriction.

Official installation, archive, and checksum guidance:
https://www.msys2.org/docs/installer/

Open PowerShell and establish paths for this session:

```powershell
$ErrorActionPreference = 'Stop'
$hostRoot = 'D:\privat\Programming\darkdroid-build'
$repo = 'D:\privat\Programming\darkdroid\Darkdroid'
$env:DARKDROID_HOST_ROOT = $hostRoot
New-Item -ItemType Directory -Path "$hostRoot\evidence" -Force | Out-Null
& "$hostRoot\msys64\msys2_shell.cmd" -defterm -no-start -ucrt64
```

Subsequent Bash blocks run in that **UCRT64 terminal**, not PowerShell or Git Bash.
MSYS2 converts the Windows root using `cygpath`; do not mix MSYS and UCRT compilers.
When reopening the terminal, launch it from PowerShell with the environment
variable set as above.

## 2. Update MSYS2 and install development packages

In the UCRT64 terminal:

```bash
pacman -Syu
```

If MSYS2 requests closing the terminal after a runtime update, follow that
instruction, relaunch UCRT64, and repeat until no updates remain. Do not use a
partially updated environment.

Install upstream's base tools and UCRT64 dependency list. The optional installer
generator and camera USB drivers are not needed for this milestone:

```bash
set -euo pipefail
cd "$(cygpath -u "$DARKDROID_HOST_ROOT")"
pacman -S --needed base-devel git intltool po4a
pacman -S --needed mingw-w64-ucrt-x86_64-{cc,cmake,gcc-libs,ninja,omp}
pacman -S --needed mingw-w64-ucrt-x86_64-{libxslt,python-jsonschema,curl,drmingw,exiv2,gettext,gmic,graphicsmagick,gtk3,icu,imath,iso-codes,lcms2,lensfun,libavif,libarchive,libgphoto2,libheif,libjpeg-turbo,libjxl,libpng,libraw,librsvg,libsecret,libtiff,libwebp,libxml2,lua54,openexr,openjpeg2,osm-gps-map,portmidi,potrace,pugixml,SDL2,sqlite3,webp-pixbuf-loader,zlib}
pacman -Q > evidence/packages.txt
pacman -Qqe > evidence/explicit-packages.txt
command -v gcc g++ cmake ninja pkg-config > evidence/tool-paths.txt
gcc --version > evidence/gcc-version.txt
cmake --version > evidence/cmake-version.txt
ninja --version > evidence/ninja-version.txt
uname -a > evidence/host.txt
```

Read package manager errors and stop if any command fails. This uses a rolling
repository: package names come from the pinned upstream guide, but package
versions are resolved at execution time. Preserve `packages.txt` and MSYS2's
downloaded package cache if exact environment recovery is needed. A version
inventory alone does not guarantee that old packages remain downloadable later.
Do not claim a hermetic or bit-reproducible toolchain.

Do not update Lensfun data independently for this baseline. Record the installed
database through the render runner's resource manifests and package inventory.
Different resource versions may explain differences from the installed reference.

## 3. Acquire the exact source and recursive submodules

Continue in UCRT64. These commands fail if `source` already exists; inspect an
existing checkout rather than resetting it:

```bash
set -euo pipefail
cd "$(cygpath -u "$DARKDROID_HOST_ROOT")"
test ! -e source
git -c core.autocrlf=false clone --no-checkout https://github.com/darktable-org/darktable.git source
git -C source config core.autocrlf false
git -C source checkout --detach 20891f6c6fa7be995e5bf9dff9d1ee5062051773
test "$(git -C source rev-parse HEAD)" = 20891f6c6fa7be995e5bf9dff9d1ee5062051773
git -C source submodule update --init --recursive
git -C source rev-parse HEAD > evidence/source-commit.txt
git -C source submodule status --recursive > evidence/submodules.txt
git -C source status --porcelain=v1 --untracked-files=all > evidence/source-status-before.txt
test ! -s evidence/source-status-before.txt
if grep -E '^[+-U]' evidence/submodules.txt; then
  echo "Submodule is missing, divergent, or conflicted; stop." >&2
  exit 1
fi
```

Do not substitute a newer branch or reuse unrecorded decoder sources if acquisition
fails. Keep the source separate from the Android repository and the user-installed
`D:\privat\Programming\darktable`.

## 4. Configure, build, and install the unchanged host baseline

Build the upstream application library, modules, resources, and CLI together.
Do not build just the CLI target and assume all runtime plugins were built.
Keep GTK dependencies intact in 2b; separation belongs to 2d.

The following uses upstream's MSYS2-linked install mode to avoid making a Windows
installer or copying a second full dependency runtime. The UCRT64 runtime DLLs
must be on the process-local PATH when launching the resulting CLI.

```bash
set -euo pipefail
cd "$(cygpath -u "$DARKDROID_HOST_ROOT")"
test ! -e build
test ! -e install
cmake -G Ninja -S source -B build \
  -DCMAKE_BUILD_TYPE=Release \
  "-DCMAKE_INSTALL_PREFIX=$(cygpath -m "$DARKDROID_HOST_ROOT\\install")" \
  -DCMAKE_INSTALL_LIBDIR=lib \
  -DCMAKE_EXPORT_COMPILE_COMMANDS=ON \
  -DBINARY_PACKAGE_BUILD=ON \
  -DBUILD_MSYS2_INSTALL=ON \
  -DUSE_OPENCL=OFF \
  -DUSE_LUA=OFF \
  -DUSE_MAP=OFF \
  -DUSE_CAMERA_SUPPORT=OFF \
  -DUSE_COLORD=OFF \
  -DBUILD_PRINT=OFF \
  -DUSE_KWALLET=OFF \
  -DUSE_LIBSECRET=OFF \
  -DUSE_PORTMIDI=OFF \
  -DUSE_AI=OFF \
  -DUSE_SDL2=OFF \
  -DUSE_GMIC=OFF \
  -DUSE_LIBRAW=ON 2>&1 | tee evidence/configure.log
cmake --build build --parallel 2 2>&1 | tee evidence/build.log
cmake --install build 2>&1 | tee evidence/install.log
cp build/CMakeCache.txt evidence/CMakeCache.txt
cp build/compile_commands.json evidence/compile_commands.json
cp build/install_manifest.txt evidence/install_manifest.txt
git -C source diff --exit-code
git -C source status --porcelain=v1 --untracked-files=all > evidence/source-status-after.txt
git -C source submodule status --recursive > evidence/submodules-after.txt
```

Use two build workers initially to limit memory pressure. Capture any required
flag or source changes explicitly rather than silently editing upstream. The
commands and flags were execution-tested successfully on this machine.
If the current rolling dependencies are incompatible with 5.6.2, preserve the
failure log and resolve versions before declaring the milestone complete.

`set -o pipefail` ensures a failed configure/build cannot be hidden by `tee`.
Compare the final source/submodule records with the originals and investigate
changes. Do not delete or reset unrelated work.

## 5. Render with the new build and compare against installed references

Return to **Windows PowerShell**, in the Android repository. Temporarily prepend
only this child process's UCRT64 runtime directory; do not persist or edit system
PATH. Do not copy DLLs out of the existing darktable installation.

```powershell
$ErrorActionPreference = 'Stop'
$hostRoot = 'D:\privat\Programming\darkdroid-build'
$repo = 'D:\privat\Programming\darkdroid\Darkdroid'
Set-Location -LiteralPath $repo
$cli = "$hostRoot\install\bin\darktable-cli.exe"
if (-not (Test-Path -LiteralPath $cli)) { throw 'Source-built CLI is missing' }
$oldPath = $env:PATH
try {
    $env:PATH = "$hostRoot\msys64\ucrt64\bin;$oldPath"
    Get-ChildItem -LiteralPath "$hostRoot\msys64\ucrt64\bin" -File -Filter '*.dll' |
        Sort-Object Name | ForEach-Object {
            [ordered]@{
                name = $_.Name
                sha256 = (Get-FileHash -LiteralPath $_.FullName -Algorithm SHA256).Hash.ToLowerInvariant()
            }
        } | ConvertTo-Json -Depth 4 |
        Set-Content -LiteralPath "$hostRoot\evidence\ucrt64-runtime-dlls.json"
    $version = & $cli --version
    if ($LASTEXITCODE -ne 0) { throw 'Source-built CLI cannot start' }
    $version | Set-Content -LiteralPath "$hostRoot\evidence\cli-version.txt"
    if (($version -join "`n") -notmatch '(?m)^darktable 5\.6\.2\s*$') {
        throw 'Built version does not identify as the pinned 5.6.2 release'
    }
    $previewRun = & .\tools\Render-DesktopReference.ps1 -DarktableCli $cli -MaxDimension 2048
    $fullRun = & .\tools\Render-DesktopReference.ps1 -DarktableCli $cli -MaxDimension 0
    @($previewRun, $fullRun) |
        Set-Content -LiteralPath "$hostRoot\evidence\reference-run-directories.txt"
} finally {
    $env:PATH = $oldPath
}
```

The runner verifies original hashes, creates two isolated renders per resolution,
records configurations/core/modules/resources, and fails non-exact repeatability.
If it fails, inspect its run directory and metrics before proceeding; do not
switch to observation mode merely to obtain a successful command.

With successful run variables still in the same PowerShell session, measure
differences from the original installed-binary baselines:

```powershell
$baselineRoot = Join-Path $repo 'compatibility\local\runs'
$oldPreview = Join-Path $baselineRoot '20261019T110910229Z-64e44d3e9de142218e05e456913dc6a8\render-1\reference.png'
$oldFull = Join-Path $baselineRoot '20261019T110445867Z-f2a17e418e5148b5870e49f8609d583f\render-1\reference.png'
& .\tools\Compare-ReferencePixels.ps1 -First $oldPreview -Second (Join-Path $previewRun 'render-1\reference.png') |
    ConvertTo-Json | Set-Content -LiteralPath "$hostRoot\evidence\preview-vs-installed.json"
& .\tools\Compare-ReferencePixels.ps1 -First $oldFull -Second (Join-Path $fullRun 'render-1\reference.png') |
    ConvertTo-Json | Set-Content -LiteralPath "$hostRoot\evidence\full-vs-installed.json"
```

Both comparisons require matching dimensions and RGB48 output. Inspect changed
sample count, maximum absolute error, mean absolute error, and RMSE. Record any
nonzero result as a difference requiring review, not automatically accepted
compatibility. Different compilers, dependencies, profiles, or CPU flags can
affect output; preserve rather than conceal that evidence.

The existing runner inventories adjacent DLLs in the install tree. In this
MSYS2-linked mode many dependencies live in UCRT64 instead: retain
`evidence\packages.txt` and `evidence\ucrt64-runtime-dlls.json` captured above.
That conservative DLL inventory does not claim all those DLLs were loaded.
Do not claim the runner alone captures those external DLLs.
If exact references or private inputs are absent in a later session, regenerate
them from the authorized local fixture; do not download or publish the photograph.

## 6. Desktop build from the Darkdroid engine branch

This is the first check of the validation gate in `docs/darktable-fork.md`: the
full GTK desktop application, built from the patch-queue branch with the engine
switch off, must render exactly like the pristine build. It proves that our
guards do not change desktop behavior.

Use the fork checkout (`source-darkdroid-2d`, branch `darkdroid/X.Y.Z`) and
separate `build-2d-desktop` and `install-2d-desktop` directories. In UCRT64:

```bash
set -euo pipefail
cd "$(cygpath -u "$DARKDROID_HOST_ROOT")"
cmake -G Ninja -S source-darkdroid-2d -B build-2d-desktop \
  -DCMAKE_BUILD_TYPE=Release \
  "-DCMAKE_INSTALL_PREFIX=$(cygpath -m "$DARKDROID_HOST_ROOT\\install-2d-desktop")" \
  -DCMAKE_INSTALL_LIBDIR=lib -DBINARY_PACKAGE_BUILD=ON -DBUILD_MSYS2_INSTALL=ON \
  -DDARKTABLE_ENGINE_ONLY=OFF \
  -DUSE_OPENCL=OFF -DUSE_LUA=OFF -DUSE_MAP=OFF -DUSE_CAMERA_SUPPORT=OFF \
  -DUSE_COLORD=OFF -DBUILD_PRINT=OFF -DUSE_KWALLET=OFF -DUSE_LIBSECRET=OFF \
  -DUSE_PORTMIDI=OFF -DUSE_AI=OFF -DUSE_SDL2=OFF -DUSE_GMIC=OFF -DUSE_LIBRAW=ON
cmake --build build-2d-desktop --parallel 2
cmake --install build-2d-desktop
mkdir -p install-2d-desktop/share/lensfun
cp -r msys64/ucrt64/share/lensfun/version_1 install-2d-desktop/share/lensfun/
```

`BINARY_PACKAGE_BUILD=ON` is required: the default compiles with
`-march=native`, which changed 6.5% of samples in Step 2d. The Lensfun database
must be copied because `cmake --install` does not ship it.

Then render every fixture with `install-2d-desktop\bin\darktable-cli.exe` and
compare each result with the pristine build's reference using
`tools\Compare-ReferencePixels.ps1`; the requirement is zero changed samples.
`tools\Render-DesktopReference.ps1` refuses non-release version strings such
as `5.6.2+9~g…`, so call the CLI directly with the arguments recorded in a
reference run's `export.command.json` and `effective-darktablerc.txt` (section
5). Set `OMP_NUM_THREADS=1` for IMG_7894 and IMG_8136 on both sides, because
their multithreaded desktop renders are not always repeatable.

## Completion checklist

- [x] Separate user-local toolchain installed and identities recorded; C/C++ smoke
  compilation and execution succeeded.
- [x] Exact source commit and recursive submodule revisions verified; clean
  detached checkout recorded.
- [x] Unmodified upstream source configured, compiled, and installed successfully.
- [x] Configure/build/install logs, package list, runtime identities, and compiler
  flags retained; original darktable installation untouched.
- [x] Source-built 5.6.2 preview/full-resolution pairs rendered and compared.
- [x] Cross-build pixel differences reviewed: zero at both resolutions.
- [x] Roadmap updated with actual results and evidence paths.

Step 2b is **complete for the supplied fixture and recorded Windows host build**.
