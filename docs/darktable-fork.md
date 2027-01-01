# darktable fork and engine change process

Droidtable reuses darktable's own processing core, modules and XMP handling.
The changes needed for that (GTK-free engine target, Android build fixes) live
in a fork of darktable. This document defines how those changes are tracked,
how the engine is packaged for the app, and how new darktable releases are
adopted. It is the reference for Step 2g in `ROADMAP.md` and for all later
engine work.

## Repositories

| Repository | Role |
| --- | --- |
| `darktable-org/darktable` (remote `upstream`) | Upstream source. Read-only for us. |
| `droidtable/darktable` (remote `origin`) | GitHub fork. Holds Droidtable engine branches and tags. Public, as every fork of a public repository; this also provides the GPL corresponding source for distributed APKs. |
| `droidtable/Droidtable` | App, host adapter, build/test tools, docs. Pins one exact fork commit. |

The local checkout is `D:\privat\Programming\droidtable-build\source-darktable-2d`,
with remotes `origin` (the fork) and `upstream` (pushing disabled). The patch queue branch was called
`droidtable/5.6.2-engine` before Step 2g; older log entries use that name.
Submodules (rawspeed, LibRaw, ...) are used unmodified at upstream's pinned
revisions. If one ever needs a change, fork that submodule the same way and
record it here; do not vendor patched copies.

## Branches and tags in the fork

- `master` and upstream release tags (`release-X.Y.Z`): mirrors of upstream.
  Never commit to them.
- `droidtable/X.Y.Z`: the **patch queue**. It is the upstream tag
  `release-X.Y.Z` plus Droidtable commits on top, e.g. `droidtable/5.6.2`. One
  branch per adopted upstream release. Once the app has shipped or pinned a
  commit from a branch, that branch is never rebased or force-pushed.
- `droidtable/X.Y.Z-wip/<topic>`: optional short-lived topic branches. They are
  rebased onto `droidtable/X.Y.Z` and fast-forwarded into it.
- `droidtable-X.Y.Z-dd.N`: annotated tag for every engine revision the app
  pins or packages, e.g. `droidtable-5.6.2-dd.1`. `N` increases with each engine
  change on the same upstream base.

A linear patch queue (rebase, never merge upstream into our branch) keeps
every Droidtable change visible as a reviewable commit, makes conflicts local to
one commit, and keeps commits upstreamable.

## Commit rules for engine changes

- Prefix by kind, so the queue can be sorted and reviewed:
  - `build:` CMake options and targets (`DARKTABLE_ENGINE_ONLY`);
  - `engine:` separation of GUI code from core code;
  - `android:` platform fixes (bionic, NDK clang);
  - `droidtable:` Droidtable-only behavior that upstream would not take.
- Every commit builds the desktop target unchanged and, from the commit that
  introduces it, the engine target.
- Minimise conflict surface: wrap code in `#ifndef DARKTABLE_ENGINE_ONLY`
  instead of moving it; add new files instead of restructuring existing ones;
  never reformat untouched code; keep guards at function granularity so an
  upstream change inside a function rarely touches our lines.
- Upstream fixes that we need before the next release are cherry-picked with
  `git cherry-pick -x` and the prefix `backport:`. They disappear on the next
  rebase.
- Desktop processing output must stay identical: an engine change that alters
  pixels is a bug unless it is an explicitly documented Android tolerance case.

## Pinning the engine from Droidtable

`compatibility/darktable-target.json` has an `engineSource` object with the
fork URL, branch, tag, exact commit, and upstream base tag/commit. It is the
single source of truth: build scripts check the local checkout against it and
refuse to package a different or dirty commit. A Droidtable commit that needs an
engine change updates the pin in the same commit, after the fork commit is
pushed.

A git submodule was rejected: darktable plus its recursive submodules is about
1 GB, and the Windows build needs short paths outside the app repository. The
pin file gives the same exactness without cloning darktable with the app. A
fresh machine gets the pinned engine source with:

    git clone --branch droidtable-5.6.2-dd.8 --recurse-submodules https://github.com/droidtable/darktable.git D:\privat\Programming\droidtable-build\source-darktable-2d
    git -C D:\privat\Programming\droidtable-build\source-darktable-2d remote add upstream https://github.com/darktable-org/darktable.git
    git -C D:\privat\Programming\droidtable-build\source-darktable-2d remote set-url --push upstream DISABLED

## Packages

The Android build produces one versioned, self-contained engine package:

`droidtable-engine-<upstream>-dd.<N>-arm64-v8a.zip`, built by
`tools\New-EnginePackage.ps1`, containing:

- `lib/`: `libdarktable.so`, `libdroidtable_host.so`, `libdroidtable_jni.so` (Android
  JNI shim; its Java class names must match the app package, `droidtable.engine`, so a package
  made before the Step 3 rename, including the first published `dd.2` asset, does not work with
  the current app), all target dependency libraries except the 13 listed in
  `compatibility/engine-excluded-libraries.json`, `libc++_shared.so`, and `libomp.so`.
  All ELF files are stripped of debug information (`-NoStrip` keeps it; the unstripped
  libraries stay in the build tree);
- `lib/darktable/plugins/`: the 93 IOP modules and the PNG format plugin;
- `bin/droidtable_host_smoke`: the device test tool (not part of the APK);
- `share/darktable` and `share/lensfun`: platform-independent data resources;
- `manifest.json`: engine tag and commit, upstream base, Droidtable commit,
  vcpkg commit, NDK version, API level, build flags, ELF check results, and
  the SHA-256 of every file;
- `licenses/`: darktable and Droidtable license texts, the vcpkg copyright file
  of every dependency that ships a library, the NDK toolchain notice (libc++,
  libomp), and the Lensfun database license (CC BY-SA 3.0);
- `SOURCES.md`: where the corresponding source of every part is: the fork tag,
  the public Droidtable repository (github.com/droidtable/Droidtable) at the packaged
  commit, the vcpkg commit, the NDK version, and
  `<package>-droidtable-source.zip`. That archive is a `git archive` of the
  Droidtable parts used for the build (host adapter, vcpkg manifest, triplet and
  overlay ports, build scripts) and is still published next to the package as a
  pinned snapshot of the build inputs.

The script refuses to package unless the checkout is the pinned, tagged,
clean commit and the build embeds that commit's version. Every ELF file must be
AArch64 with 16 KB-aligned segments, and every needed library must be in the
package or the system libraries of the minimum API level (34 since dd.54, 35 before). `tools\Test-AndroidEngine.ps1
-Package <zip>` renders the fixtures on the device from a package.

The app build (Step 2h) consumes this package: `app/build.gradle` unpacks the zip named by
`droidtable.enginePackage` and ships the plugins flat in `jniLibs` (the APK installer
extracts only flat `lib/<abi>/*.so`; see `docs/native-engine.md`, "Android module and
resource layout"). It does not build darktable
itself, so app development does not need the native toolchain. Packages are
build artifacts and are not committed.

**Publishing (decided in Step 2g).** Every pinned engine package is published
as a pre-release on the fork, attached to the engine tag it was built from:
`tools\Publish-EnginePackage.ps1` uploads the zip, its `.sha256`, the
Droidtable source archive and the manifest. It refuses packages built from a
dirty or unpushed Droidtable commit or an unpublished pin. Reasons:
the binary sits next to the exact source tag (GPL corresponding source), app
builds can download a known engine instead of building it, and the
pre-release label marks it as a development artifact, not a darktable release.
Before an APK is distributed to other people, mirror the dependency source
archives as well (vcpkg keeps them in `vcpkg\downloads`), because upstream
download URLs can disappear.

**Dependency binary cache.** `tools\Build-AndroidDeps.ps1` uses a vcpkg
file cache in `droidtable-build\vcpkg-binary-cache` (option `-BinaryCache`).
Each package is stored under its ABI hash, which covers the port, triplet,
vcpkg commit and compiler. A rebuilt or fresh install restores from the cache
instead of compiling. Copy the directory to another machine with the same
vcpkg commit, NDK and MSYS2 toolchain to get the same effect there.

## Adopting a new darktable release

darktable publishes feature releases roughly twice a year (X.Y) and patch
releases (X.Y.Z) in between. A desktop release can raise module parameter
versions; the engine rejects XMPs written with newer module versions. So the
app lags behind desktop users until it adopts the release.

### Policy

- Track releases, not `master`. Droidtable ships only engines based on a
  release tag.
- Patch releases: adopt promptly; they rarely conflict.
- Feature releases: adopt as a planned work item. The previous engine stays in
  use until the new one passes every gate below.
- Keep the minimum supported desktop version (`minimumDesktopVersion`) at
  5.6.1 unless the user decides otherwise. Older XMPs keep working because
  darktable migrates legacy parameters.
- Optional early warning, once CI exists: rebase the queue onto upstream
  `master` on a schedule as a dry run, and report conflicts without publishing.

### Procedure

1. `git fetch upstream --tags` and read the release notes for new or changed
   modules, new dependencies, and changes to `CMakeLists.txt`, `src/common`,
   `src/develop` and `src/control`.
2. Create `droidtable/<new>` from `release-<new>` and replay the queue:
   `git rebase --onto release-<new> release-<old> droidtable/<new>`, starting
   from a copy of `droidtable/<old>`. Drop `backport:` commits that upstream
   already contains.
3. Resolve conflicts commit by commit. For new or changed modules, rebuild the
   engine target and use the guard helpers in `tools/engine-port` with the
   compiler log to guard new GUI-only code. Review everything they flag for
   manual handling.
4. Update the dependency manifest (`native/android/vcpkg.json`) if upstream
   requires new or newer libraries, and rebuild the Android dependencies.
5. Run the validation gate below. Build the desktop target and desktop
   references from the new release tag.
6. Tag `droidtable-<new>-dd.1` and push the branch and tag to the fork.
7. In Droidtable, update `engineSource`, `version`, `tag` and `commit` in
   `darktable-target.json`, plus the compatibility docs and
   `docs/test-coverage.md`. Then build and record the new engine package.

### Validation gate

An engine revision may be pinned only when all of these pass:

| Check | Tool | Requirement |
| --- | --- | --- |
| Desktop build from the fork branch | `docs/desktop-source-build.md` | identical output to the official release CLI (bit-exact) |
| Module ABI | `tools\Compare-ModuleSignatures.ps1` | every module and introspected field matches desktop |
| Host engine vs desktop | `tools\Test-EngineHostAdapter.ps1`, `tools\Test-HostAdapter.ps1` | all fixtures bit-exact, negative cases rejected |
| Android build | `tools\Build-AndroidEngine.ps1` | all binaries 16 KB aligned, dependency closure satisfied |
| Device render | `tools\Test-AndroidEngine.ps1` | all fixtures within `comparison-policy.json` at preview and full size |
| App path on the device | `tools\Test-AndroidApp.ps1`, `tools\Test-AndroidResilience.ps1`, `tools\Test-AndroidDeath.ps1` | same tolerance through the `:engine` service; bad inputs rejected, memory flat over repeated renders, death and timeout survived |
| Sidecar compatibility | fixtures from the previous release | still load; new module versions documented |

Failures that come from upstream behavior changes (new defaults, changed
algorithms) are recorded and the references regenerated from the new desktop
release. Failures from our patches are fixed in the queue.

## Contributing upstream

The `build:`, `engine:` and `android:` commits are written so that they could
be proposed to darktable: an upstream GTK-free engine target would remove most
of our maintenance cost.

**Decision (Step 2g): not yet; propose in stages once the engine is proven in
the app.** Reasons:

- The queue (158 files) was only proven for headless rendering through the
  smoke tool when this decision was made; Step 2h/2i have since proven it in an app
  service (one further `android:` commit, `dd.2`). The embedding API will still change in
  Step 4 (XMP writing). A proposal now would describe a
  moving target.
- An engine-only build mode is an architecture change for darktable. Its
  maintainers should see it working in a real app, with the same output as
  desktop, before being asked to carry `#ifndef DARKTABLE_ENGINE_ONLY` guards
  in their GUI code.
- Carrying the queue through one upstream release first shows how much
  conflict work it really causes, which is the strongest argument either way.

**Trigger and order.** Step 2i has passed; the trigger is now that the queue has been adopted onto
one newer darktable release:

1. Open a discussion issue at darktable-org/darktable describing the engine
   target, its evidence (bit-exact desktop comparison, Android device results)
   and the guard approach, and ask whether a series of PRs is welcome.
2. If welcome, send small independent PRs first: the `android:` fixes (bionic
   pthread cancellation, unused helpers) and optional curl, which help any
   embedded build. Then the CMake option, then the header split, then the
   per-area GUI guards.
3. Each merged change drops out of our queue at the next rebase.

Opening the issue and PRs happens under the owner's GitHub account; the agent
may do it once the trigger is met, and reports it afterwards.

## Engine revisions that change only the Droidtable adapter (2026-10-26)

`droidtable-5.6.2-dd.3` points at the same fork commit as `dd.2` (`904efd61f2`): the darktable patch queue
did not change, but the engine package ships the Droidtable host adapter (`native/host`) and its JNI shim, and
that changed for Step 4d (edit and sidecar-write calls). The tag is the package identity, so `N` also increases
when only the adapter changes; the Droidtable commit that built the package is recorded in its manifest and
source archive.
## Export formats (dd.6, 2026-11)

`droidtable-5.6.2-dd.6` (fork commit `47407f5804`) adds one `engine:` commit on top of `904efd61f2`: the
JPEG, TIFF and PDF format modules build without GTK (gui_init, widget callbacks and GUI-only helpers guarded;
the REQUIRED gui_cleanup/gui_reset/set_params stay with every `dt_conf_set_*` call). PPM and PFM have no GTK
code and build unchanged. The engine package ships all six formats so that the lighttable export matches
darktable-cli for the same format settings.

## Workflow preference (dd.7, 2026-10-30)

`droidtable-5.6.2-dd.7` points at the same fork commit as `dd.6` (`47407f5804`). Only the host adapter changed
(`dd_host_set_workflow` in `native/host`); darktable already exposes the calls it needs, so the fork is unchanged.

## Color balance rgb controls (dd.8, 2026-10-31)

`droidtable-5.6.2-dd.8` also points at `47407f5804`. The existing processing module is unchanged; the adapter adds
`colorbalancergb` to its edit allowlist and capability report. The app exposes its v5 parameters and desktop tabs,
and the save validator recognizes darktable's workflow-dependent RGB blend defaults for a new instance.

## Orientation edits (dd.9, 2026-10-31)

`droidtable-5.6.2-dd.9` also points at `47407f5804`. The adapter adds `flip` to its edit allowlist and capability
report (bit 6); the processing module is unchanged.

## Crop edits (dd.10, 2026-11-03)

`droidtable-5.6.2-dd.10` also points at `47407f5804`. The adapter adds `crop` to its edit allowlist and capability
report (bit 7); the processing module is unchanged.

## Highlight reconstruction edits (dd.11, 2026-11-03)

`droidtable-5.6.2-dd.11` also points at `47407f5804`. The adapter adds `highlights` to its edit allowlist and
capability report (bit 8); the processing module is unchanged.

## Rotate and perspective edits (dd.12, 2026-11-05) — app side NOT finished (rotation only)

`droidtable-5.6.2-dd.12` also points at `47407f5804`. The adapter adds `ashift` to its edit allowlist and capability
report (bit 9); the processing module is unchanged. The app's GUI edits only rotation, the automatic cropping mode
and the fitted crop margins — the perspective part (lens shift, shear, structure detection) is not implemented yet,
so the rotate-and-perspective module is tracked as not finished.

## Color harmonizer (dd.33, 2026-11-14)

`droidtable-5.6.2-dd.33` also points at `47407f5804`: `src/iop/colorharmonizer.c` is already built engine-only
(`DARKTABLE_ENGINE_ONLY` guards), so the fork is unchanged. Only the Droidtable adapter changed: `colorharmonizer`
in the edit allowlist with capability bit 24 (`DD_EDIT_CAPABILITY_COLOR_HARMONIZER`) and the new
`dd_host_hue_auto` pick call for the anchor/custom-hue pipettes. The tag exists locally only; push it to the fork
(remote `origin`) to publish, then set `engineSource.status` back to `published` in `compatibility/darktable-target.json`.

## Denoise (profiled) edits (dd.40, 2026-11-18; wavelet curve editor added app-side 2026-11-19)

`droidtable-5.6.2-dd.40` also points at `dddf6ace04`: `src/iop/denoiseprofile.c` is already in the engine, so the
fork is unchanged. Only the Droidtable adapter changed: `denoiseprofile` in the edit allowlist with capability bit 28
(`DD_EDIT_CAPABILITY_DENOISEPROFILE`). The app's GUI edits every control desktop exposes, including the wavelet curve
arrays (x/y per band and channel) through the full-screen "Edit denoise" editor (`DenoiseEditor`/`DenoiseScreens.kt`);
the curve edit rides the same whole-params edit path, so no further engine change is needed. Push the tag to the fork
(remote `origin`) to publish, then set `engineSource.status` back to `published`
in `compatibility/darktable-target.json`.

## External raster masks (rasterfile edits, 2026-11-19)

Adapter-only change, like dd.40: `src/iop/rasterfile.c` is already in the engine (WRITE_RASTER passthrough), so the
fork is unchanged. Only the Droidtable adapter changed: `rasterfile` in the edit allowlist with capability bit 29
(`DD_EDIT_CAPABILITY_RASTERFILE`); the raster-mask blend fields ride the existing 420-byte mask-edit path. The app
side adds the `rasterfile` card (v1, 4100 bytes) and the mask panel's raster box (source dropdown over WRITE_RASTER
modules, invert, PFM/PNG picker into `filesDir/raster-masks/`). Proof:
`compatibility/local/host-rasterfile/20261119T161213108Z` (`tools/Test-HostRasterfile.ps1`, all PASS on all fixtures);
JVM `RasterfileTest`. Package as a new local dd.NN engine package (adapter change ships inside the package); do not
publish the tag until the phone check passes.

## Graduated density (graduatednd edits, 2026-11-19)

Adapter-only change, like dd.40/dd.41: `src/iop/graduatednd.c` is already in the engine, so the fork is unchanged.
Only the Droidtable adapter changed: `graduatednd` in the edit allowlist with capability bit 30
(`DD_EDIT_CAPABILITY_GRADUATEDND`). The app side adds the "Graduated density" card (v1, 24 bytes) and positions the
line through the reused mask views (line mode of the mask editor, converted to the rotation/offset params on
accept). Proof: `compatibility/local/host-graduatednd/20261119T203859244Z` (`tools/Test-HostGraduatednd.ps1`, all
PASS on all fixtures); JVM `GraduatedndTest`. Package as a new local dd.NN engine package; do not publish the tag
until the phone check passes.

## Graduated density module frame (dd.43, 2026-11-20)

Adapter-only change again: the fork is unchanged (local tag `droidtable-5.6.2-dd.43` on the same commit
`dddf6ace04`). The adapter adds `dd_host_module_geometry` (the grid map in one module instance's own buffer, through
the distorting modules after it: `DT_DEV_TRANSFORM_DIR_FORW_EXCL`, the frame of desktop's `_set_grad_from_points`)
and its JNI binding for app protocol 12; the "Edit graduated density" view positions the line with it. Proof:
`compatibility/local/host-graduatednd-geometry/20261120T090549524Z` (`tools/Test-HostGraduatedndGeometry.ps1`, all
PASS on all fixtures). Package as local dd.43; do not publish the tag until the phone check passes.

## AgX (dd.44, 2026-11-23)

Adapter-only change: `src/iop/agx.c` is already in the engine, so the fork is unchanged (local tag
`droidtable-5.6.2-dd.44` on the same commit `dddf6ace04`). The adapter adds `agx` to the edit allowlist with capability
bit 31 (`DD_EDIT_CAPABILITY_AGX`), `dd_host_agx_pick` (AgX's picker statistics at the instance's input, desktop's
denoised area picker) and `dd_host_effective_exposure` ("read exposure"), with their JNI bindings for app protocol 14.
Proof: `tools/Test-HostAgx.ps1`. The owner's phone check passed (2026-11-23); the tag is pushed to the fork and pinned in
`compatibility/darktable-target.json`.

## Filmic rgb (dd.45, 2026-11-24)

Adapter-only change (local tag `droidtable-5.6.2-dd.45` on `dddf6ace04`; the fork is unchanged): `filmicrgb` editable
(`editable_modules_ext` bit 0), `dd_host_module_defaults`, `dd_host_pick_stats` and `dd_host_render_filmic_mask` with
their JNI bindings for app protocol 15. The highlight reconstruction mask is computed in the adapter (filmic's own
display needs the GUI), so no engine guard was needed. Proof: `tools/Test-HostFilmic.ps1`. Push the tag and pin it after
the owner's phone check.

## Mask preview performance (dd.46, 2026-12-04)

Adapter-only change (local tag `droidtable-5.6.2-dd.46` on `dddf6ace04`; the fork is unchanged): the plain "show mask"
render is one pass with targeted cache invalidation and returns the mask as gray, and mask edits are mirrored into
the preview develop instead of dropping it (app protocol 17; details in `docs/native-engine.md`, "Mask preview: one
pass, warm cache, app-side tint"). Proof: `tools/Test-HostMaskPreview.ps1`, `Test-HostMasks.ps1`,
`Test-HostRetouch.ps1`; phone `Test-AndroidMasks.ps1`. Not pushed: superseded by dd.47 (same fork commit, the adapter changes ship in its package).

## Retouch on the whole image (dd.47, 2026-12-04)

Adapter-only change (local tag `droidtable-5.6.2-dd.47` on `dddf6ace04`; the fork is unchanged): `dd_host_set_focus` and
`dd_host_focus_frame` emulate desktop's GUI focus (`dt_iop_module_is_skipped` with the focused module's
`operation_tags_filter()`) on the preview pipe, with their JNI bindings for app protocol 18; the retouch editor uses
it to see and map the whole image without crop/framing. Details in `native/host/README.md` ("Module in focus"). Proof:
`tools/Test-HostFocus.ps1`; phone `tools/Test-AndroidFocus.ps1`. The owner's phone check passed (2026-12-04); the tag (annotated, like dd.44) is pushed to the fork and pinned in `compatibility/darktable-target.json`. It also carries the unpublished local dd.45 (filmic rgb) and dd.46 (mask preview) adapter changes.

## Contrast equalizer (dd.48, 2026-12-06)

Adapter-only change (local tag `droidtable-5.6.2-dd.48` on `dddf6ace04`; the fork is unchanged): `atrous` editable
(`editable_modules_ext` bit 1, `DD_EDIT_CAPABILITY_EXT_ATROUS`); the module was already built into the engine. No new
calls, so the app protocol stays 18. Proof: `tools/Test-HostAtrous.ps1`; phone smoke test `tools/Test-AndroidEdit.ps1`.
The owner's phone check passed (2026-12-09); the tag (annotated) is pushed to the fork and pinned in
`compatibility/darktable-target.json`.

## Diffuse or sharpen (dd.49, 2026-12-09)

Adapter-only change (local tag `droidtable-5.6.2-dd.49` on `dddf6ace04`; the fork is unchanged): `diffuse` editable
(`editable_modules_ext` bit 2, `DD_EDIT_CAPABILITY_EXT_DIFFUSE`); the module was already built into the engine. No new
calls, so the app protocol stays 18. Proof: `tools/Test-HostDiffuse.ps1`; phone smoke test `tools/Test-AndroidEdit.ps1`. The owner's phone check
passed (2026-12-09); the tag (annotated) is pushed to the fork and pinned in `compatibility/darktable-target.json`.

## Zoomed view (dd.50, 2026-12-09)

Adapter-only change (local tag `droidtable-5.6.2-dd.50` on `dddf6ace04`; the fork is unchanged): `dd_host_render_region`
renders only the visible rectangle at the zoom scale on a second cached pipe, like desktop's full pipe, with its JNI
binding `renderRegion` for app protocol 19. Details in `native/host/README.md` ("Zoomed view"). Proof:
`tools/Test-HostRegion.ps1`; phone `tools/Test-AndroidRegion.ps1`. The owner's phone check passed (2026-12-10); the tag (annotated) is pushed to the
fork (2026-12-11), superseded as the pin by dd.51.

## Filmic highlight mask from the pipe piece (dd.51, 2026-12-11)

Adapter-only change (local tag `droidtable-5.6.2-dd.51` on `dddf6ace04`; the fork is unchanged):
`dd_host_render_filmic_mask` takes filmic's `normalize`/`reconstruct_feather` from the synched pipe piece instead of
the preview dev module's params, which keep the defaults when filmic comes from the sidecar history (the app's reopened
session), so the threshold slider had no effect on the mask. No new calls, app protocol stays 19. Proof:
`tools/Test-HostFilmic.ps1` (new: mask follows the threshold, mask from history equals mask from edits); phone check
by hand on the Fairphone 6. The owner's phone check passed (2026-12-11); the tag (annotated) is pushed to the fork and pinned
in `compatibility/darktable-target.json`.

## Instance-aware module defaults (dd.53, 2026-12-15)

Adapter-only change (tag `droidtable-5.6.2-dd.53` on `1ffa33afc4`, pushed and pinned 2026-12-15; the fork is unchanged): `dd_host_module_defaults`
takes the instance's priority (protocol 21), so a new instance gets desktop's new-instance defaults (exposure 0 EV
instead of the first instance's +0.7). Host proof `tools/Test-HostInstanceDefaults.ps1` ALL PASS (sample1, 8136: the
first instance +0.7 EV / black -0.000244 / both compensations, a new instance 0 / 0 / none, filmic rgb identical for
both); the owner's phone check passed (2026-12-15); the tag (annotated) is pushed to the fork and pinned.

## Retouch display wavelet scale (dd.52, 2026-12-15)

Fork commit `1ffa33afc4` on `droidtable/5.6.2` (tag `droidtable-5.6.2-dd.52`, pushed and pinned 2026-12-15): an engine guard in
`src/iop/retouch.c`, like dd.37's in blend.c. Desktop's `display_wavelet_scale` comes from the GUI (gui_data, module
focus, full pipe) and can never be set headless; engine builds take it from `request_mask_display` PASSTHRU
(darktable's "show module's output") and compute desktop's auto levels (`rt_process_stats` + `rt_clamp_minmax`) on
the additional OUTPUT bit, leaving them in the piece params for the host. Desktop is unchanged (`#else`); `process_cl`
is not guarded (no OpenCL in the engine). Host call `dd_host_render_retouch_scale`, app protocol 20. The Windows host
links pristine desktop darktable, so it can only check the call path (levels returned, the next preview
pixel-identical); the display itself is checked on the phone with the dd.52 package. The owner's phone check passed
(2026-12-15); the tag (annotated) is pushed to the fork and pinned in `compatibility/darktable-target.json`. The dd.52 package also carries the adapter's `dd_host_preview_full_size` (zoom limit,
protocol 20; adapter only, no fork change).


## Android 14 build (dd.54, 2026-12-25)

Build-only revision: tag `droidtable-5.6.2-dd.54` points at the same fork commit as dd.53 (`1ffa33afc4`); neither the
patch queue nor the host adapter changed. The vcpkg triplet (`VCPKG_CMAKE_SYSTEM_VERSION`) and the engine's
`ANDROID_PLATFORM` went from 35 to 34 so the app can lower `minSdk` to 34 (owner request, app 0.1.1), and the
package checks the NEEDED closure against the API 34 system libraries. Rebuilding is required for honest
corresponding source (the build scripts at the packaged commit must produce the shipped binaries), although a check
of the dd.53 package found no imported symbol that API 34's system libraries lack. The 48 dependency port versions
are identical to the API 35 install, so `sources-0.1.0` in `droidtable-dependency-sources` still applies.

## Embedded preview (dd.55, 2026-12-27)

Adapter-only revision: tag `droidtable-5.6.2-dd.55` points at the same fork commit as dd.53/dd.54 (`1ffa33afc4`). The
host adds `dd_host_embedded_preview` (protocol 22, issue #5): darktable's own `dt_exif_get_thumbnail` plus the EXIF
orientation read like `_exif_decode_exif_data`, so the Lighttable gets CR3 and other non-TIFF previews the way desktop
does. The host links exiv2 directly (pkg-config `exiv2`) for the orientation lookup in `droidtable_preview.cc`. Built
for API 34 like dd.54; proof `tools\Test-HostEmbeddedPreview.ps1` on the Windows host.

## Always-on RAW modules (dd.56, 2026-12-28)

Adapter-only revision: tag `droidtable-5.6.2-dd.56` points at the same fork commit as dd.53 to dd.55 (`1ffa33afc4`).
rawprepare, demosaic, colorin and colorout become editable (`editable_modules_ext` bits 3 to 6), and the host adds
`dd_host_image_options` (protocol 23): what those modules' GUIs show for the open image (sensor type for demosaic's
method list, monochrome/sRaw/gain maps for rawprepare, colorin's image-specific input profiles). It runs the modules'
own `reload_defaults` and includes `common/colormatrices.c` exactly as colorin.c does, so the enhanced, vendor and
alternate color matrix entries are darktable's. Proof `tools\Test-HostDefaultModules.ps1` on the Windows host.

## Rotate and perspective's structure space (dd.58, 2027-01-01)

Adapter-only revision: tag `droidtable-5.6.2-dd.58` points at the same fork commit as dd.53 to dd.57 (`1ffa33afc4`),
created locally and not pushed (pin status "unpublished"). The host adds `dd_host_ashift_points` and
`dd_host_ashift_input` (protocol 25), which build desktop's preview pipe (F mipmap, PREVIEW type) to map rotate and
perspective's saved lines and to deliver its line-detection buffer (`native/host/README.md`). Proof
`tools\Test-HostAshiftStructure.ps1` on the Windows host. Push the tag and pin it as published after the owner's phone check.
