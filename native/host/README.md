# Windows host engine and worker

This GPL-3.0-or-later prototype links to the pinned darktable core in-process.
It does not launch `darktable-cli` to render, reimplement image operations,
expose upstream structs through its public API, or change the Android app.
GTK is still linked. It is not an Android library or a production-safe SDK.

## Step 4b.1: native history and sidecar ABI

The host ABI now declares a history report, an exposure/local-contrast
parameter mutation, and native XMP serialization to a new staging path.
`dd_history_report` contains scalar counts and capability flags only. The
parameter setter accepts opaque, current-version module bytes and rejects
other operations, sizes, inactive instances, and histories with redo entries
that darktable's native append operation would discard. Blend and mask
parameters are retained from the active native instance. The setter writes the
updated history only to the isolated in-memory darktable library; it does not
write the input sidecar.

`dd_host_write_sidecar` seeds an engine-private temporary candidate from the
explicitly opened sidecar snapshot and calls `dt_exif_xmp_write`. It no longer
uses `dt_exif_xmp_read_string`, which discovers a companion beside the RAW and
is not the actual sidecar writer. Before delivering the requested staging path,
the adapter validates native history and compares the candidate's semantic
model against the opened snapshot plus the exact requested parameter edits.
Namespace prefixes, property ordering, and blob compression are not edits.
Masks, blending, unrelated history, metadata, timestamps, and original basic/auto
hashes must survive. A native edit can regenerate only its current history hash.
Lossy candidates return `DD_UNSUPPORTED_HISTORY` and are removed; the requested
staging path is not created. No unvalidated output is published.

Metadata import flags are explicitly enabled in the isolated config while
`write_sidecar_files=never` stays set. The adapter restores the sidecar's
timestamp/hash provenance in its in-memory database before serialization:
the upstream v5 importer otherwise reinterprets timestamps and can introduce
missing hashes. Module parameters and masks are still serialized exclusively
by darktable, not by the host XML validator.

The host suite checks strict semantic no-op preservation, meaningful
exposure (+0.5 EV) and local-contrast (detail +0.2) edits, desktop CLI reload
pixel parity, and safe rejection of a multilingual copyright field that the
upstream metadata importer cannot preserve. `tools\prepare_host_edit_params.py`
uses the pinned module layouts for these test-only changes. Native semantic
unit tests live in `xmp_semantics_test.c`; Python remains an independent test
oracle, not an app dependency. Android integration, new-instance creation,
and provider backup/conflict/publish semantics are still later work.

## Step 4b.4: complex-history matrix

The suite explicitly selects exposure priorities 1 and 2 in IMG_7894 (custom
module order, drawn+parametric and drawn-only masks) and priorities 1 and 3 in
IMG_8136 (named drawn-mask instances). Probe metadata asserts the intended
priority, nonempty instance name, and mask mode before running the edit.
The independent semantic oracle requires all previous history, other
instances/names, mask payloads, blending, metadata, and order to remain intact.
No-op saved sidecars from all three fixtures and all six edited sidecars are
explicitly reloaded by desktop CLI, with thread-matched pixel comparisons.
Each edited output must measurably differ from its original.

The parameter helper emits `<params-file>.original` alongside the changed
payload. The smoke executable first submits the unchanged params to initialize
the native develop state: it must return `DD_NO_CHANGES`, retain the original
history/mask/order counts and capabilities, and serialize `initialized-N.xmp`
with zero semantic differences from the input. This catches hidden presets,
default history, or unrelated state changes on entering an edit session.
Repeated identical edited params must still add no further history.

Verified evidence:
`compatibility\local\host-adapter\20261025T204910034Z-ae386b000b9d40c8b2c38293b620a601`
(29 cases, 11 original render comparisons, nine saved-XMP reload comparisons,
six unchanged initialization snapshots; all pass). The new invariant also
fixed history-report order semantics: report the persisted XMP version, not
the develop context's internal list classification. The 15 Python
comparator/probe tests include wrong-instance and mask/name/order-corruption
cases. This does not establish the separate write-isolation gate or Android
save support.

## Build and exercise

First complete Step 2b using the separate user-local workspace. From repository
root in PowerShell:

```powershell
.\tools\Build-HostAdapter.ps1
.\tools\Test-HostAdapter.ps1
```

Both commands accept `-HostRoot` to select the existing workspace. The build
requires the clean pinned commit and its submodules. It reconfigures the existing
desktop build with `CMAKE_PROJECT_INCLUDE` pointing at `InjectHost.cmake`.
The hook adds adapter targets after upstream's targets exist, without editing
upstream sources. Original Step 2b configuration records remain in `evidence`;
adapter-specific records have an `adapter-` prefix.

Outputs under the workspace:

```text
build\droidtable-host\libdroidtable_host.dll
build\droidtable-host\droidtable_host_smoke.exe
build\droidtable-host\droidtable_host_worker.exe
evidence\adapter-configure.log
evidence\adapter-build.log
evidence\adapter-CMakeCache.txt
evidence\adapter-compile_commands.json
evidence\adapter-source-status.txt
```

The executables need the source-built `install\bin` and `msys64\ucrt64\bin`
directories on its process-local PATH. The scripts supply them without changing
system-wide settings. To remove the adapter hook from future baseline builds,
reconfigure with `-DCMAKE_PROJECT_INCLUDE=`; this does not remove evidence or
change the source checkout.

## API and ownership

`droidtable_host.h` is the project-owned C ABI. Its explicit status codes and
caller-owned `dd_error` avoid parsing localized native log messages as results.
Errors include a stage (`initialize`, `resource`, `input`, `sidecar`, `import`,
`decode`, `render`, or `output`) and, for decoder failures, darktable's numeric
`dt_imageio_retval_t`. Errors may be omitted by passing a null error pointer;
the status code is still returned. Do not ignore it.

1. `dd_host_initialize` creates fresh private config/cache/tmp directories and
   stages the installed default configuration. It uses an in-memory image
   database, no custom presets, no sidecar writes, and CPU-only processing.
2. `dd_host_open` validates the explicit XMP, imports the RAW through native
   functions, and reads the selected XMP with `dt_exif_xmp_read`. It then compares
   native database history rows with the validated XMP, including decoded module
   and blend bytes, enabled state, instance priority and name, versions, and
   history position. It also compares every imported drawn-mask entry and the
   imported module order with the XMP.
3. `dd_host_render` invokes `dt_imageio_export` with native PNG format parameters:
   RGB48, sRGB, relative colorimetric, high-quality scaling, no upscale, no style,
   no exported masks. Zero maximum dimension means full resolution.
   `dd_host_render_preview` is the interactive variant; see "Incremental preview" below.
4. `dd_host_close` removes the imported image from the private database/caches.
5. `dd_host_shutdown` calls `dt_cleanup` only after the image has been closed.

One process-global engine and one open image are supported. Calls are serialized
with a process-global mutex; each worker process uses one calling thread.
Numeric opaque handles are never recycled during the engine lifetime, so an old
handle cannot close a newly opened image. No concurrent render/cancellation or
independent engine instances are promised.

Inputs and resources remain caller-owned and must be stable while used.
The adapter copies initialization argument strings through shutdown because
upstream mutates `argv` and retains its program name. Output must be an absolute
`.png` path that does not already exist. The writer uses an exclusively created
temporary file beside the destination and publishes it only after export
succeeds. Failed writes remove that temporary file when possible; a cleanup
failure is reported with its path. The final no-overwrite move also rejects a
destination created concurrently.

Private directory parents must already exist, and the three private directories
must not exist. Initialization I/O failures can leave newly created directories
for inspection. A failed native initialization requires a new host process;
calling `dt_cleanup` on partially initialized upstream globals is not assumed
safe. Reinitialization after shutdown is explicitly rejected.

## Host worker protocol v1

`droidtable_host_worker.exe` accepts exactly one UTF-8 JSON request per process:

```json
{
  "protocolVersion": 1,
  "requestId": "a-unique-id",
  "configDirectory": "C:\\job\\engine\\config",
  "cacheDirectory": "C:\\job\\engine\\cache",
  "temporaryDirectory": "C:\\job\\engine\\tmp",
  "resourceDirectory": "D:\\darktable\\share\\darktable",
  "moduleDirectory": "D:\\darktable\\lib\\darktable",
  "rawPath": "C:\\photos\\image.cr2",
  "sidecarPath": "C:\\photos\\image.cr2.xmp",
  "outputPath": "C:\\job\\render.png",
  "maxDimension": 2048
}
```

The worker is invoked with `--request FILE --result FILE`. Protocol v1 bounds
the request JSON to 64 KiB, every path to fewer than 4096 UTF-8 bytes, the
request ID to 64 ASCII letters/digits/`-`/`_`, and `maxDimension` to 0–32768.
All paths must be absolute. Private config/cache/temp directories must not
already exist; output must be a new absolute PNG path. Sidecars retain the
adapter's 4 MiB bound and parameter data is bounded to native struct sizes.
Requests with an unknown version, missing/wrongly typed fields, or invalid
bounds produce an `invalid-request` result without initializing darktable.

A completed process writes a JSON result with `protocolVersion`, `requestId`,
`outcome`, numeric adapter `status` and `stage`, `nativeCode`, `message`,
`cleanupStatus`, `cleanupMessage`, and `outputPath`, then exits zero. A native
rejection (including unsupported history) is a completed protocol response with
a nonzero adapter status; it is not a worker crash. Fatal upstream exits or
crashes may prevent a response file from being written. The supervisor classifies
that as `worker-exit` and records the process exit code. It separately captures
stdout and stderr to `stdout.log` and `stderr.log`; these streams are diagnostic
only and are never parsed as stable result fields.

`tools\Invoke-HostWorker.ps1` is the Windows supervisor implementation. It
creates a unique run directory, request, private engine directories, and output
path; validates response version/request ID; and writes `supervisor.json`.
`outcome` is `success`, `native-error`, `worker-exit`, `timeout`,
`protocol-error`, or `launch-error`. A timeout forcibly terminates only that
worker process, discards its published/staged output in the supervisor-owned
run directory, and records the exit code and logs. Each process handles one
request, so recovery starts a fresh process. The supervisor does not replay a
failed or timed-out edit automatically; the caller decides whether to submit a
new request. This is a host contract, not Android Binder/JNI IPC.

Example:

```powershell
.\tools\Invoke-HostWorker.ps1 `
  -RunDirectory .\compatibility\local\host-worker\my-run `
  -RawPath C:\photos\image.cr2 `
  -SidecarPath C:\photos\image.cr2.xmp `
  -MaxDimension 2048 `
  -TimeoutSeconds 300
```

## Deliberately narrow history support

The validator accepts XMP serialization v5 with a known pipeline order (0-5);
a custom order (0) must include its order list. History numbers must be
sequential. Every history item's operation and instance must appear in the order
list (without a list only instance 0 is valid). Every history entry
must have a loaded native module at its **current** parameter version, the
current blend version, and correctly sized decoded parameter blobs.
Checks include disabled and undone history entries rather than silently
discarding them.

Drawn and parametric masks, retouch shapes, multiple named instances, and custom
order are supported. Mask modes may contain only the defined mask flags. Each
masks_history entry needs number, id, type, version, point count, name, points,
and source; after import, all of them must equal the native masks_history rows.
When darktable stores an order list, it must equal the sidecar's list.

Unknown operations, old/future module versions, old/future blend versions,
malformed parameters, undeclared instances, custom orders without a list,
incomplete mask entries, and unknown mask flags are rejected explicitly. Legacy
migrations are deferred, not treated as successful fallbacks. XML with a DTD is rejected; sidecars are limited to 4 MiB, and
parameter decompression is bounded to the expected native struct size.

This is a structural/version validator, **not yet the complete compatibility
report** proposed in `docs\native-engine.md`. In particular:

- Initialization preflights the shipped config, white-balance presets, noise
  profiles, RawSpeed camera database, and module directories, then verifies that
  the PNG writer loaded. This detects missing files/directories, not malformed
  resource contents or every operation-specific camera/profile/lens dependency.
- Decoder failure and allocation status are reported when darktable exposes
  them through `dt_image_t.load_status`. Otherwise, `dt_imageio_export` returns
  only a boolean: pixel-pipeline failures and PNG-writer failures remain one
  `DD_EXPORT_FAILED` result. Native `dt_print` diagnostics still go to the host
  process's standard output/error; the adapter does not intercept them or treat
  localized log text as a stable API.
- The pinned source audit found reachable process-global/fatal behavior:
  `dt_init` calls `dt_set_signal_handlers` (`src/common/darktable.c:1016`),
  which installs a SIGSEGV handler or a Windows unhandled-exception filter
  (`src/common/system_signal_handling.c:183-248`). The Windows handler can show
  a blocking message box. Upstream also calls `exit(1)` on mipmap allocation
  failure (`src/common/mipmap_cache.c:500`), invalid white-balance preset data
  (`src/common/wb_presets.c:302`), and fatal LSD conditions in the `ashift`
  processing module (`src/iop/ashift_lsd.c:189-192`, included by
  `src/iop/ashift.c`). Headless database error paths can exit
  (`src/common/database.c:4124-4346`). Fresh private directories and a memory
  library avoid several database conditions, but cannot eliminate runtime
  allocation failure or all fatal paths. The GUI-only directory-error exit at
  `src/common/darktable.c:1682` is guarded by `init_gui` and is not reached by
  this adapter's `FALSE` argument.
- The regression harness provides a host-side process-containment proof:
  it launches each engine lifecycle as a child process, gives one child a
  copied resource tree with structurally invalid WB preset JSON, observes the
  upstream exit code 1, and starts fresh worker processes afterward. The
  versioned supervisor captures stdout/stderr, distinguishes the fatal exit
  from a structured unsupported-history rejection, forcibly cancels a timed-out
  worker, discards its output artifacts, and verifies fresh workers afterward.
  Truncated RAW and unwritable-output probes also exercise recoverable errors.
  Engine initialization is deliberately once per worker; repeated
  `dt_init`/`dt_cleanup` inside one process remains unsupported.
- Therefore this adapter is **not safe to embed in the Android UI process**.
  The worker/supervisor is a Windows proof of the required process boundary.
  The Android counterpart (Step 2h) is the `:engine` service in the app
  (`EngineService`, AIDL protocol v1, `libdroidtable_jni.so` from `droidtable_jni.c`),
  which loads this library only in its own restartable process; see
  `docs/native-engine.md`, "Engine service and JNI boundary". Two host behaviours
  were added for it: `dd_host_initialize` restores the signal dispositions it
  found before `dt_init`, and `dd_host_close` evicts the full RAW and float
  preview buffers from darktable's cache.
- Migrations and same-process engine reinitialization remain open.

Use this prototype with trusted local fixtures, not as an untrusted-XMP service
or an Android-facing API.

## Evidence

The test runner keeps private output under `compatibility\local\host-adapter`.
It performs two open/render/close cycles each at preview and full resolution,
checks missing-resource preflight and output-directory failures, stale handles,
duplicate opens, a truncated-RAW decoder failure with its native load code,
output overwrite rejection, and lifecycle misuse, and compares each successful
output with the source-built CLI baseline. It also corrupts a private copy of
the WB preset file to exercise an upstream fatal exit; the supervisor detects
the absent response and exit code, then verifies a clean worker restart. A
one-second timeout exercises forced cancellation, staging cleanup, and a
subsequent fresh worker. An unsupported-history request returns a structured
adapter rejection with a normal process exit, distinct from a fatal child exit.
The supervised preview is also compared pixel-for-pixel with the CLI baseline.

A second explicit sidecar changes `history_end` and is rendered through both
the adapter and the reference CLI. This checks that the selected XMP overrides
the RAW's automatically discovered companion and produces a genuinely different
image. The reference CLI is used only by the test harness to establish expected
pixels; the adapter does not spawn it.

Negative cases cover unknown modules, future/legacy module versions, future
blend versions, invalid parameters/sequences, undeclared instances, custom orders
without a list, incomplete mask entries, malformed XML, and missing sidecars.
Two user-supplied mask fixtures (brush/ellipse/circle masks, retouch, multiple
named instances, custom order, lens, denoiseprofile) render in two cycles each.
They are compared with darktable-cli. IMG_8136 runs single-threaded on both sides
because darktable's denoiseprofile output depends on the thread count. Rejections must leave no PNG and must leave the
engine able to reject another open before shutdown. Input hashes are checked
before and after. Logs, command arguments, exit codes, peak working sets,
binary hashes, comparison metrics, and the aggregate `result.json` are retained.

The completed 2026-10-20 run is:
`compatibility\local\host-adapter\20261020T074015795Z-21d0f32f8d534094ac89d3b545cabb07`.
It records 18 adapter child-process cases, five supervised-worker outcomes, and
seven adapter/worker-to-CLI comparisons, all with zero changed samples and zero
maximum/RMSE error. The malformed-resource worker exited with code 1 and no
response; a fresh worker then rendered successfully. Unsupported history
returned status 6 with worker exit 0. A one-second cancellation terminated the
worker (reported process exit -1), discarded output artifacts, and was followed
by another successful fresh worker. A truncated RAW returned native decoder
status 7, missing-resource preflight and unavailable-output-path failures were
reported, and no failed operation left a PNG/staging artifact. Original preview
dimensions are 2048 x 1370, and full dimensions are 8726 x 5840. Changing
`history_end` to 10 changes 8,414,444 RGB channel samples relative to the
original preview, while matching its own CLI baseline exactly. Original and
staged inputs are unchanged, and the upstream checkout is clean.

## Step 4b.5: write isolation (2026-10-26)

Step 4b.5 (2026-10-26) adds a write-isolation gate to `tools\Test-HostAdapter.ps1`:
before/after SHA-256, size and mtime snapshots of `compatibility\local\inputs`
and the desktop darktable state (`%LOCALAPPDATA%\darktable`, `%APPDATA%\darktable`,
`~\.config\darktable`) must be identical after the whole suite, including
rejection and failure cases; work directories must hold no `.db`/lock files and
no leaked `tmp`/`cache` files. A self-test proves the guard detects a rewritten
file and a new sibling file. `result.json` records `writeIsolation`. The gate
can false-fail if desktop darktable runs concurrently; close it first.
Evidence: `compatibility\local\host-adapter\20261026T100210276Z-88bed905a0544266b426eb5962865881`
(16 protected files, 0 changes).

## Step 4d: JNI exposure (2026-10-26)

`droidtable_jni.c` registers two more natives for the Android `:engine` process:
`setModuleParams(long, String, int, byte[], boolean)` -> `dd_host_set_module_state` (the boolean is the enabled state after the edit; `dd_host_set_module_params` keeps it). An edit whose params equal the last history item of the same instance changes that item in place, like darktable's darkroom, and appends none; the sidecar checks model this. Proof: `tools\Test-HostModuleSwitch.ps1`. Earlier text: `setModuleParams(long, String, int, byte[])` -> `dd_host_set_module_params` and
`writeSidecar(long, String)` -> `dd_host_write_sidecar`. They only convert arguments; all checks stay
in the C ABI (documented above and exercised by the Windows host suite). The Windows host build does
not compile the JNI file; the Android build (`tools\Build-AndroidEngine.ps1`) does.

## Step 4d: DerivedFrom (2026-10-26)

`dd_host_write_sidecar` aligns the expected model's `xmpMM:DerivedFrom` with the base name of the opened RAW
before comparing (`align_derived_from`): darktable writes the property from the RAW's file name. The property is
never added; on a mismatch only the offset and sizes of the first model difference are logged.

## Step 5 precondition: open without sidecar (2026-10-28)

`dd_host_open(raw, NULL, ...)` opens a RAW that has no sidecar. The engine creates the default history of a fresh import
(`generate_default_sidecar`), serializes it to a private file in the engine temp directory and uses that file as the
opened sidecar for the history report, the semantic comparison and the provenance restore; it is removed on close.
`host_default_probe.c` (`droidtable_host_default_probe`) drives open(NULL) -> optional edit -> write -> render;
`tools\Test-HostNoSidecar.ps1` proves the result against desktop darktable for the three fixture RAWs.

## Incremental preview (2026-10-30)

`dd_host_render_preview(handle, png, max_dimension, error)` renders from a pixelpipe that stays alive with the open
image, like darktable's darkroom. The first call loads the full mipmap and builds a develop context and an
export-type pipe with an on-demand cache (`dt_dev_pixelpipe_init_cached` with size 0, 64 entries, at most 1/8 of the
available memory). `dd_host_set_module_state` mirrors every verified edit into that develop context
(`mirror_preview_edit`: same params, enabled state and history item as the image's own history). The next render
then only reprocesses from the first changed module; the cache serves everything before it. If a mirror cannot match
the image's history, or a render fails, the preview pipe is freed and the next call rebuilds it.

The processing is that of darktable's export without high-quality scaling (`--hq false`): downscale after demosaic,
`finalscale` disabled, `dt_dev_pixelpipe_process_no_gamma`, 16-bit sRGB PNG. `dd_host_render` (full export) is unchanged.
JNI: `renderPreview(long, String, int)`.

Proof: `tools\Test-HostIncrementalPreview.ps1` (probe mode `DD_PROBE_PREVIEW=1`) renders before and after each edit
(exposure, white balance, local contrast, exposure off, exposure on) and requires every preview to change and to be
pixel-identical to `darktable-cli --hq false` of the sidecar at that point; a repeat render must be unchanged and
faster. All three fixtures pass. Timings at 1024 px (ms, first / exposure edit / white balance edit / repeat):
sample1 2093 / 298 / 2278 / 309, IMG_7894 2937 / 591 / 2780 / 292, IMG_8136 3046 / 811 / 4152 / 254. The repeat
cost is mostly PNG encoding. An edit of an early module (white balance) reprocesses almost the whole pipe.
Known limit: with a details mask in use the cache is invalidated on every render; the result stays correct.

## Image export (2026-10-30)

`dd_host_export(handle, output, options, name, name_size, error)` exports the open image like darktable's export
module with the disk storage: format (`jpeg`, `png`, `tiff`, `pdf`, `ppm`, `pfm`; fork `dd.6` builds these format
modules), max width/height or scale factor (capped at 100), upscale, high quality, ICC profile and intent (-1 and 4
mean "image settings"), default export metadata, no style. Format settings are darktablerc keys under
`plugins/imageio/format/<format>/` from a per-format allowlist (at most 16, values at most 128 printable bytes); they
are set for the duration of the export and restored afterwards. TIFF has no pixel format option because Imath is not
built for Android. The file goes to `output` (staged and published like `dd_host_render`); `name` receives the name
the disk storage would have used, expanded from the pattern relative to the RAW's folder plus the format extension. A
pattern that leaves that folder is rejected. Conflict handling is done by the app (`ConflictResolver`, mirroring
darktable's `disk.c`). JNI: `export(long, String, String, String[], String[], int, int, boolean, double, boolean,
boolean, int, int, String)` returning the name as the sixth `NativeResult` field.

Proof: `tools\Test-HostExport.ps1` (probe `droidtable_host_export_probe`) compares names and pixels with
`darktable-cli` for 11 cases on two fixtures; all pass.

## Workflow preference (2026-10-30)

`dd_host_set_workflow(workflow, error)` sets darktable's `plugins/darkroom/workflow` ("scene-referred (sigmoid)",
"scene-referred (filmic)", "scene-referred (AgX)", "display-referred (legacy)" or "none") while no image is open. It
then does what darktable's `_iop_preferences_changed` does when the preference changes: delete the write-protected
presets of modules with `pref_based_presets` and run their `init_presets` again. darktable reads the preference when an
image is loaded (default module order v5.0 or legacy, auto-applied modules, module defaults), so the next
`dd_host_open` behaves like darktable with that preference. The value is set with `dt_conf_set_string` because
darktablerc values pinned by `--conf` cannot be changed later. JNI: `setWorkflow(String)`.

Proof: `tools\Test-HostWorkflow.ps1` (probe mode `DD_PROBE_WORKFLOW`) opens two fixture RAWs without a sidecar under
each workflow; the default sidecar equals `darktable-cli --conf plugins/darkroom/workflow=...` semantically and the
renders are pixel-identical (10/10, `compatibility\local\host-workflow\20261030T135812604Z`).

## Orientation edits (dd.9, 2026-10-31)

`dd_host_set_module_params` / `dd_host_set_module_state` accept `flip` (capability bit 6, `DD_EDIT_CAPABILITY_ORIENTATION`);
the history append, blend preservation and incremental preview path are unchanged. The tag `droidtable-5.6.2-dd.9`
points at the same fork commit (`47407f5804`) as dd.8: only the adapter changed. A flip edit changes the image size;
the preview synchronizes the pipeline and recomputes its dimensions on every render, so the width/height swap needs no
extra handling. `tools\Test-HostOrientation.ps1` applies orientation 6, 5, 3, 2, 1, 0 and -1 cumulatively in one native
session on three fixtures, checks each candidate with the XMP oracle, and compares every preview and the HQ render
pixel-for-pixel (and by size) with desktop darktable reloading the sidecar. Only an existing flip instance is edited.

## Crop edits (dd.10, 2026-11-03)

`dd_host_set_module_params` / `dd_host_set_module_state` accept `crop` (capability bit 7, `DD_EDIT_CAPABILITY_CROP`).
The tag `droidtable-5.6.2-dd.10` points at the same fork commit (`47407f5804`): only the adapter changed. Crop is absent
from a default history, so the app adds it with `dd_host_set_module_state(..., enabled)` and then edits its v3 params
(24 bytes: left, top, right, bottom as fractions of the uncropped image, then the ratio numerator and denominator;
the ratio only drives the GUI, the pipeline uses the box). `tools\Test-HostCrop.ps1` enables crop with a freehand box,
edits it to 3:2 and to portrait 2:3, rotates 90° counter-clockwise with flip and then moves the crop like desktop
(`_crop_handle_flip`), in one native session; every candidate passes the XMP
oracle (a new instance with darktable's default blend), every preview changes and is pixel-identical (and equal in
size) to desktop darktable reloading the sidecar, and so is the final HQ render. Runs: the JPEG without sidecar and
IMG_7894.CR2 with its sidecar, each in the sigmoid and legacy workflows (`compatibility\local\host-crop\`).

## Highlight reconstruction edits (dd.11, 2026-11-03)

`dd_host_set_module_params` / `dd_host_set_module_state` accept `highlights` (capability bit 8,
`DD_EDIT_CAPABILITY_HIGHLIGHTS`). The tag `droidtable-5.6.2-dd.11` points at the same fork commit (`47407f5804`): only
the adapter changed. Params are v4 (48 bytes: mode, two unused floats, strength, clip, noise level, iterations,
scales, candidating, combine, recovery, solid color). A RAW edits its default instance; a non-raw image gets a new
clip-mode instance with darktable's default blend in the RAW colorspace. `tools\Test-HostHighlights.ps1` steps a RAW
through clip, LCh, color, segmentation (recovery, strength), guided laplacians and opposed in one native session, and
enables the module on a JPEG; every candidate passes the XMP oracle, every preview changes and is pixel-identical to
desktop darktable reloading the sidecar, and so is the final HQ render (`compatibility\local\host-highlights\`).

## Rotate and perspective edits (dd.12, 2026-11-05; perspective in the app 2026-11-22)

`dd_host_set_module_params` / `dd_host_set_module_state` accept `ashift` (capability bit 9,
`DD_EDIT_CAPABILITY_ASHIFT`). The tag `droidtable-5.6.2-dd.12` points at the same fork commit (`47407f5804`): only the
adapter changed. Params are v5 (892 bytes; the app edits rotation, the lens shifts, shear, the lens model and the
automatic cropping mode, and writes the crop margins it fits like desktop's GUI; the perspective fit and structure
detection run in the app, so the adapter needed no change for them). Every image gets a new instance without
blending. `tools\Test-HostAshift.ps1` enables the module and steps it through largest area, original format, a
negative angle, cropping off, lens shifts with shear, and the specific lens model in one native session; every
candidate passes the XMP oracle, every preview changes and is pixel-identical to desktop darktable reloading the
sidecar, and so is the final HQ render (`compatibility\local\host-ashift\`).

## Lens correction edits (dd.13, 2026-11-12)

`dd_host_set_module_params` / `dd_host_set_module_state` accept `lens` (capability bit 10,
`DD_EDIT_CAPABILITY_LENS`). Like dd.12 the tag points at the same fork commit (`47407f5804`): only the adapter
changed. Params are opaque v10 bytes (356 bytes; the app edits the method, corrections, mode, scale, focal length,
aperture, distance, target geometry, TCA override and red/blue, the embedded-metadata fine-tunes and image scale, and
the manual vignette trio; the camera/lens strings stay as the sidecar holds them). Lens has no blending support, so a
new instance gets blend colorspace "none" like crop. A RAW whose history lacks lens stays locked (its defaults are
camera-dependent); a non-raw image gets a new instance with neutral Lensfun-method defaults.
`tools\Test-HostLens.ps1` edits the existing lens instance of IMG_8136.CR2 with its sidecar through scale, TCA
override, manual vignette and the only-vignette method in one native session; every candidate passes the XMP oracle,
every preview changes and is pixel-identical to desktop darktable reloading the sidecar, and so is the final HQ
render (`compatibility\local\host-lens\`).

## Lens correction defaults (dd.14, 2026-11-09)

`dd_host_lens_defaults(image, out, error)` returns what desktop darktable's lens module computes in its
`reload_defaults` for the open image: it loads the full image record (EXIF) into the develop, runs
`dt_iop_reload_defaults` on the lens module — which reads the EXIF camera/lens/focal/aperture/distance/crop
and searches the Lensfun database (`share/lensfun/version_1`, found relative to the resource directory) —
and reports the resulting `default_params` (v10, 356 bytes) plus `found`: 1 when a correction source exists
(embedded metadata method, or a Lensfun database match for the camera+lens pair, queried by the C++ shim
`droidtable_lens_db.cc`), 0 when nothing was found. Proof: `evidence/dd14-lens-defaults-probe.*` — on
IMG_7894.CR2 (with sidecar) and IMG_8136.CR2 (default history) it reports found=1, modversion=10, camera
"Canon EOS M5", lens "Canon EF 50mm f/1.8 STM" / "Canon EF-M 15-45mm f/3.5-6.3 IS STM", and writing the
returned params as a new enabled instance produces a sidecar whose lens item is byte-identical to the one
desktop autodetected.

## Exposure auto from a picked region (dd.15, 2026-11-09)

`dd_host_exposure_auto(image, box, target_l, ev_out, error)` reproduces what desktop darktable's exposure
module does when its spot picker is in CORRECT mode over a dragged region: the box (normalized to the
displayed preview, x0 y0 x1 y1) is mapped through the distort transforms to the exposure module's pipe input
coordinates, the pipe runs once with the exposure module and everything after it disabled so its output is
exactly the exposure input, the box's mean RGB there is converted to XYZ with the pipe input profile, and
`EV = log2(Y_target / Y_picked)` (target L, 50 = middle grey), including the camera-exposure and
highlight-preservation bias compensations when they are on. The GUI picker itself cannot be used headless
(`darktable.lib` is NULL in engine-only builds), hence the direct sampling. Proof:
`evidence/dd15-exposure-auto-proof/` and `evidence/dd15-exposure-auto-probe.log` — IMG_8136.CR2, box
0.4,0.4,0.6,0.6 gives ev=-0.459722; applying it as an exposure edit passes the XMP oracle, changes the preview,
and is pixel-identical to desktop darktable reloading the candidate.

## Color balance rgb fulcrum auto from a picked region (dd.16, 2026-11-10)

`dd_host_color_balance_auto(image, box, fulcrum, value_out, error)` samples a picked region at the
colorbalancergb module's pipe input exactly like `dd_host_exposure_auto` does for the exposure module
(shared helper: box mapped through the distort transforms to the module's input, one pipe run with the module
and everything after it disabled, mean RGB over the box, XYZ via the pipe input profile). `fulcrum` is
`DD_CB_FULCRUM_WHITE` or `DD_CB_FULCRUM_GRAY`: the white fulcrum comes out in EV as `log2(Y)` (the picked
region becomes the white point 2^EV), the contrast gray fulcrum as `Y / 2^white_fulcrum` with the module's
current white fulcrum (a 0..1 fraction). Proof: `evidence/dd16-color-balance-auto-probe.log` — IMG_8136.CR2,
box 0.4,0.4,0.6,0.6 gives white fulcrum -1.981039 EV and gray fulcrum 0.253307, while the refactored
`dd_host_exposure_auto` still returns ev=-0.459722 (the dd.15 proof value); invalid fulcrum or box is
rejected with DD_INVALID_ARGUMENT.

## Color balance rgb edits (2026-10-31)

`dd_host_set_module_params` / `dd_host_set_module_state` accept `colorbalancergb`; the capability report adds
`DD_EDIT_CAPABILITY_COLOR_BALANCE_RGB` (bit 5). The native current-version parameter-size check, history append,
blend preservation and incremental preview path are unchanged. The processing module is already in the engine
and needs no fork change. Droidtable edits only the v5 layout, 132 bytes (32 floats and the saturation formula enum).

`tools\Test-HostColorBalanceRgb.ps1` exercises every parameter across the three tabs and both saturation formulas,
adding the module to each fixture and then editing it repeatedly in the same preview session. The independent XMP
oracle checks the exact requested history, including defaults for the first new instance and preservation of the
fixtures' masks and custom order. Each incremental preview and the final HQ render are compared pixel-for-pixel
with desktop darktable reloading the corresponding sidecar; an unchanged repeat and the input hashes are checked.

## Vignette edits (dd.17, 2026-11-10)

`dd_host_set_module_params` / `dd_host_set_module_state` accept `vignette` (v4, 44 bytes); the capability report adds
`DD_EDIT_CAPABILITY_VIGNETTE` (bit 11). The processing module is already in the engine and needs no fork change
(tag `droidtable-5.6.2-dd.17` points at the same fork commit `47407f5804`). Droidtable edits the ten desktop controls
(scale, fall-off radius, brightness, saturation, center x/y, automatic ratio, width/height ratio, shape, dithering);
`unbound` has no desktop widget and stays at its default. A new base instance gets the introspected defaults
(80/50 % fall-off, -0.5 brightness/saturation, centered, shape 1, no dithering, unbound) and, because vignette
works in RGB, the workflow-dependent default blend (display/scene RGB).

`tools\Test-HostVignette.ps1` edits all parameter groups step by step in one native session per fixture: every
candidate passes the XMP oracle (`compare_xmp_semantics.py`), each incremental preview changes pixels and is
pixel-identical to desktop darktable reloading the candidate, the final HQ render matches, an unchanged repeat is
identical and the inputs are untouched. The probe reports `editable=4095` (all 12 capability bits).

## Tone equalizer edits (dd.18, 2026-11-11)

`dd_host_set_module_params` / `dd_host_set_module_state` accept `toneequal` (v2, 72 bytes); the capability report
adds `DD_EDIT_CAPABILITY_TONEEQUAL` (bit 12). The processing module is already in the engine and needs no fork
change (tag `droidtable-5.6.2-dd.18` points at the same fork commit `47407f5804`). Droidtable edits all 18
parameters; a new base instance gets the introspected defaults (bands 0, blending 5, smoothing sqrt(2),
feathering 1, quantization 0, contrast/exposure boost 0, details EIGF, method RGB euclidean norm, iterations 1)
and the workflow-dependent RGB default blend. `tools\Test-HostToneEqual.ps1` edits the bands, the compensation
and smoothing, and the masking fields per fixture: XMP oracle plus pixel-identical desktop reloads of every
incremental preview and the HQ render; the probe reports bit 12 set.

## Sigmoid edits (dd.19, 2026-11-12)

`dd_host_set_module_params` / `dd_host_set_module_state` accept `sigmoid` (v3, 56 bytes); the capability report
adds `DD_EDIT_CAPABILITY_SIGMOID` (bit 13). The processing module is already in the engine and needs no fork
change (tag `droidtable-5.6.2-dd.19` points at the same fork commit `47407f5804`). Droidtable edits all 14
parameters; a new base instance gets the introspected defaults (contrast 1.5, white target 100, black 0.0152,
hue 100, per-channel, working profile) and the workflow-dependent RGB default blend. `tools\Test-HostSigmoid.ps1`
edits the core tone controls, the color processing, and the channel insets/primaries per fixture: XMP oracle
plus pixel-identical desktop reloads of every incremental preview and the HQ render; the probe reports bit 13
set.

## Multiple module instances (dd.20, 2026-11-12)

When a `set_module_state`/`set_module_params` request names an `(operation, priority)` pair that does not exist
but the module does, the host duplicates the lowest-priority instance with `dt_dev_module_duplicate`, moves the
copy to the requested priority (`dt_iop_update_multi_priority`), commits its blend params from the base instance,
and reports `new_instance=TRUE`; the sidecar writer then adds `iop_order_list` with the new `operation,priority`
entry, which `expect_module_edit` mirrors from the database into the staged file. No new capability bit: the
operation's own bit gates it, and the engine itself needed no fork change (tag `droidtable-5.6.2-dd.20` points at
the same fork commit `47407f5804`). `tools\Test-HostInstances.ps1` edits the base exposure instance and adds a
duplicated one per fixture (including the custom-order IMG_7894.CR2 with pre-existing extra instances): XMP
oracle plus pixel-identical desktop reloads of every incremental preview and the HQ render, all PASS.

## Instance labels / rename (dd.21, 2026-11-13)

`dd_host_set_module_params` / `dd_host_set_module_state` take an additional `const char *label` argument
(NULL keeps the instance's multi_name): it is copied into `module->multi_name` (with `multi_name_hand_edited`
set when non-empty) before the history item is appended, so a params-equal rename folds into the last item in
place, like darktable's rename action; a duplicated instance starts with the given label. `expect_module_edit`
mirrors `multi_name`/`multi_name_hand_edited` into the expected staged sidecar. The probe's priority argument
accepts an optional `:label` suffix (`0:off:darken hair`). No new capability bit; tag `droidtable-5.6.2-dd.21`
points at the same fork commit `47407f5804`. `tools\Test-HostLabel.ps1`: base edit + merged rename + labeled
duplicate per fixture, XMP oracle plus pixel-identical desktop reloads (the label-only edit changes no pixels),
all PASS.

## RGB primaries edits (dd.22, 2026-11-13)

`dd_host_set_module_params` / `dd_host_set_module_state` accept `primaries` (v1, 32 bytes); the capability report
adds `DD_EDIT_CAPABILITY_PRIMARIES` (bit 14). The processing module is already in the engine and needs no fork
change (tag `droidtable-5.6.2-dd.22` points at the same fork commit `47407f5804`). Droidtable edits all 8
parameters; a new base instance gets the introspected defaults (neutral tint and hues, unit purities) and the
workflow-dependent RGB default blend. `tools\Test-HostPrimaries.ps1` edits the tint, then red, then green+blue
per fixture: XMP oracle plus pixel-identical desktop reloads of every incremental preview and the HQ render; the
probe reports bit 14 set.

## Color equalizer edits (dd.23, 2026-11-13)

`dd_host_set_module_params` / `dd_host_set_module_state` accept `colorequal` (v4, 128 bytes); the capability report
adds `DD_EDIT_CAPABILITY_COLOREQUAL` (bit 15). The processing module is already in the engine and needs no fork
change (tag `droidtable-5.6.2-dd.23` points at the same fork commit `47407f5804`). Droidtable edits all 32
parameters; a new base instance gets the introspected defaults and the workflow-dependent RGB default blend.
`tools\Test-HostColorEqualizer.ps1` edits the saturation nodes, the hue nodes with the hue curve, the brightness nodes
with the node placement, the guided filter options, then switches the guided filter off, per fixture: XMP oracle plus
pixel-identical desktop reloads of every incremental preview and the HQ render; the probe reports bit 15 set.
## Astrophoto denoise (nlmeans) edits (dd.24, 2026-11-13)

`dd_host_set_module_params` / `dd_host_set_module_state` accept `nlmeans` (v2, 16 bytes); the capability report
adds `DD_EDIT_CAPABILITY_NLMEANS` (bit 15). The module is already in the engine and needs no fork change (tag
`droidtable-5.6.2-dd.24` points at the same fork commit `47407f5804`). Droidtable edits all 4 parameters; a new base
instance gets the introspected defaults (patch size 2, strength 50, luma 0.5, chroma 1) and the default Lab blend
(the module works in Lab). `tools\Test-HostNlmeans.ps1` edits patch size + strength, luma, then chroma per fixture:
XMP oracle plus pixel-identical desktop reloads of every incremental preview and the HQ render; the probe reports
bit 15 set.

## Haze removal (hazeremoval) edits (dd.25, 2026-11-13)

`dd_host_set_module_params` / `dd_host_set_module_state` accept `hazeremoval` (v3, 16 bytes); the capability report
adds `DD_EDIT_CAPABILITY_HAZEREMOVAL` (bit 16). The module is already in the engine and needs no fork change (tag
`droidtable-5.6.2-dd.25` points at the same fork commit `47407f5804`). Droidtable edits all 4 parameters; a new base
instance gets the introspected defaults (strength 0.2, distance 0.2, compatibility off, adaptive on) and the
workflow-dependent RGB default blend. `tools\Test-HostHazeremoval.ps1` edits strength, distance, then the toggles
per fixture: XMP oracle plus pixel-identical desktop reloads of every incremental preview and the HQ render; the
probe reports bit 16 set.

## Hot pixels (hotpixels) edits (dd.26, 2026-11-13)

`dd_host_set_module_params` / `dd_host_set_module_state` accept `hotpixels` (v1, 16 bytes); the capability report
adds `DD_EDIT_CAPABILITY_HOTPIXELS` (bit 17). The module is already in the engine and needs no fork change (tag
`droidtable-5.6.2-dd.26` points at the same fork commit `47407f5804`). Droidtable edits all 4 parameters; a new base
instance gets the introspected defaults (strength 0.25, threshold 0.05, mark-fixed and permissive off) and the raw
default blend (`default_colorspace` is raw, like highlights). `tools\Test-HostHotpixels.ps1` edits threshold,
strength, then the toggles per fixture: XMP oracle plus pixel-identical desktop reloads of every incremental
preview and the HQ render; the probe reports bit 17 set.

## Raw chromatic aberrations (cacorrect) edits (dd.27, 2026-11-13)

`dd_host_set_module_params` / `dd_host_set_module_state` accept `cacorrect` (v2, 8 bytes) — "raw chromatic
aberrations", not `cacorrectrgb`; the capability report adds `DD_EDIT_CAPABILITY_CACORRECT` (bit 18). The module
is already in the engine and needs no fork change (tag `droidtable-5.6.2-dd.27` points at the same fork commit
`47407f5804`). Droidtable edits both parameters; a new base instance gets the introspected defaults (avoidshift
off, iterations twice) and the "no blending" default blend (no `IOP_FLAGS_SUPPORTS_BLENDING`). Bayer raw only at
runtime (`commit_params` disables the piece otherwise).
`tools\Test-HostCacorrect.ps1` edits iterations (five), then avoidshift, per fixture: XMP oracle plus
pixel-identical desktop reloads of every incremental preview and the HQ render; the probe reports bit 18 set.

## Chromatic aberrations (cacorrectrgb) edits (dd.28, 2026-11-13)

`dd_host_set_module_params` / `dd_host_set_module_state` accept `cacorrectrgb` (v1, 20 bytes) — "chromatic
aberrations" (RGB after demosaic), not `cacorrect`; the capability report adds `DD_EDIT_CAPABILITY_CACORRECT_RGB`
(bit 19). The module is already in the engine and needs no fork change (tag `droidtable-5.6.2-dd.28` points at the
same fork commit `47407f5804`). Droidtable edits all 5 parameters; a new base instance gets the introspected defaults
(guide green, radius 5, strength 0.5, standard mode, refine off) and the workflow-dependent RGB default blend.
`tools\Test-HostCacorrectRgb.ps1` edits radius (50), strength (3), then mode (brighten only) + refine, per
fixture: XMP oracle plus pixel-identical desktop reloads of every incremental preview and the HQ render; the
probe reports bit 19 set.

## Grain (grain) edits (dd.29, 2026-11-14)

`dd_host_set_module_params` / `dd_host_set_module_state` accept `grain` (v2, 16 bytes); the capability report
adds `DD_EDIT_CAPABILITY_GRAIN` (bit 20). The module is already in the engine and needs no fork change (tag
`droidtable-5.6.2-dd.32` points at the same fork commit `47407f5804`). Droidtable edits all 4 parameters; a new base
instance gets the introspected defaults (channel lightness, coarseness 1600/213.2 = ISO 1600, strength 25,
mid-tones bias 100) and the Lab default blend (`default_colorspace` is Lab, like bilat).
`tools\Test-HostGrain.ps1` edits strength, coarseness, channel, mid-tones per fixture: XMP oracle plus
pixel-identical desktop reloads of every incremental preview and the HQ render; the probe reports bit 20 set.

## Censorize (censorize) edits (dd.30, 2026-11-14)

`dd_host_set_module_params` / `dd_host_set_module_state` accept `censorize` (v1, 16 bytes); the capability
report adds `DD_EDIT_CAPABILITY_CENSORIZE` (bit 21). The module is already in the engine and needs no fork change
(tag `droidtable-5.6.2-dd.32` points at the same fork commit `47407f5804`). Droidtable edits all 4 parameters; a new
base instance gets the introspected defaults (all four sliders 0) and the workflow-dependent RGB default blend.
`tools\Test-HostCensorize.ps1` edits pixelization, input blur, output blur, noise per fixture: XMP oracle plus
pixel-identical desktop reloads of every incremental preview and the HQ render; the probe reports bit 21 set.

## Blurs (blurs) edits (dd.31, 2026-11-14)

`dd_host_set_module_params` / `dd_host_set_module_state` accept `blurs` (v1, 36 bytes); the capability report
adds `DD_EDIT_CAPABILITY_BLURS` (bit 22). The module is already in the engine and needs no fork change (tag
`droidtable-5.6.2-dd.32` points at the same fork commit `47407f5804`). Droidtable edits all 9 parameters (the
per-type sliders too); a new base instance gets the introspected defaults (lens, radius 8 px, 5 blades,
concavity 1, linearity 1, the rest 0) and the workflow-dependent RGB default blend. `tools\Test-HostBlurs.ps1`
edits radius, the lens sliders, then the motion type with its sliders, then gaussian, per fixture: XMP oracle plus
pixel-identical desktop reloads of every incremental preview and the HQ render; the probe reports bit 22 set.

## Enlarge canvas (enlargecanvas) edits (dd.32, 2026-11-14)

`dd_host_set_module_params` / `dd_host_set_module_state` accept `enlargecanvas` (v1, 20 bytes); the capability
report adds `DD_EDIT_CAPABILITY_ENLARGE_CANVAS` (bit 23). The module is already in the engine and needs no fork
change (tag `droidtable-5.6.2-dd.32` points at the same fork commit `47407f5804`). Droidtable edits all 5
parameters; a new base instance gets the introspected defaults (no enlargement, green border) and the
"no blending" default blend (no `IOP_FLAGS_SUPPORTS_BLENDING`). `tools\Test-HostEnlargeCanvas.ps1` edits right,
top + border color, left, bottom + border color per fixture: XMP oracle plus pixel-identical desktop reloads of
every incremental preview and the HQ render; the probe reports bit 23 set.

## Framing (borders) edits (dd.38, 2026-11-17)

`dd_host_set_module_params` / `dd_host_set_module_state` accept `borders` (v4, 120 bytes; darktable's "framing"
module); the capability report adds `DD_EDIT_CAPABILITY_BORDERS` (bit 26). The module is already in the engine and
needs no fork change (tag `droidtable-5.6.2-dd.38` points at the same fork commit `dddf6ace04`). Droidtable edits all
parameters the desktop's gui_init exposes (basis, size, aspect presets + custom slider, orientation, position,
border color, frame line size/offset/color); `max_border_size` is legacy-only in v4. A new base instance gets the
introspected defaults (white border, constant border, 10 % size, centered, no frame line) and the "no blending"
default blend (no `IOP_FLAGS_SUPPORTS_BLENDING`). `tools\Test-HostFraming.ps1` edits size, aspect 16:9, position,
then the frame line with a red frame color and width basis per fixture: XMP oracle plus pixel-identical desktop
reloads of every incremental preview and the HQ render; the probe reports bit 26 set.

## Retouch edits (dd.39, 2026-11-17)

`dd_host_set_module_params` / `dd_host_set_module_state` / `dd_host_set_module_mask` accept `retouch` (v3, 13260
bytes — above the old 4 KiB params cap, which the app raised to 16384); the capability report adds
`DD_EDIT_CAPABILITY_RETOUCH` (bit 27) and `dd_host_blending_operations` lists retouch (it has
`IOP_FLAGS_SUPPORTS_BLENDING`; the `NO_MASKS` flag only means the desktop hides its generic mask UI — the forms are
ordinary blend-group forms, so the generic mask edit path applies unchanged). The module is already in the engine
and needs no fork change (tag `droidtable-5.6.2-dd.39` points at the same fork commit `dddf6ace04`). A new base
instance gets the introspected defaults (no forms, algorithm heal, no wavelet scales, gaussian blur radius 10, fill
erase black, max_heal_iter 2000) and the workflow-dependent RGB default blend. `tools\Test-HostRetouch.ps1` with
`tools\prepare_retouch_edit.py` switches the module on per fixture (pixels unchanged when the history had no
retouch), then applies clone, heal-on-a-wavelet-scale and blur+fill mask edits: XMP oracle with blend + masks_tlv
plus pixel-identical desktop reloads of every incremental preview and the HQ render; the probe reports bit 27 set.

## Color harmonizer (colorharmonizer) edits (dd.33, 2026-11-14)

`dd_host_set_module_params` / `dd_host_set_module_state` accept `colorharmonizer` (v1, 60 bytes); the capability
report adds `DD_EDIT_CAPABILITY_COLOR_HARMONIZER` (bit 24). The module is already in the engine and needs no fork
change (tag `droidtable-5.6.2-dd.33` points at the same fork commit `47407f5804`). Droidtable edits all parameters; a
new base instance gets the introspected defaults (complementary rule, anchor 0.1, protection 0.5, width 1,
4 nodes, node saturation 1) and the workflow-dependent RGB default blend. `dd_host_hue_auto(image, box, &hue,
error)` returns the mean UCS hue fraction of a normalized pick box (mean linear RGB -> XYZ D65 -> xyY -> UCS UV* ->
`(atan2 + pi) / 2pi`, the same convention the module's own color picker stores), for the anchor and custom-node
pipettes. `tools\Test-HostColorHarmonizer.ps1` edits rule, pull, anchor, width + protection, custom nodes, node
saturation + smoothing per fixture: XMP oracle plus pixel-identical desktop reloads of every incremental preview and
the HQ render; the probe reports bit 24 set and prints the hue auto value (in [0,1), deterministic across two runs
per fixture).

### Drawn-mask geometry (dd.35, 2026-11-15)

`dd_host_mask_geometry(image, grid, out, out_count, error)` (grid 2..129, `out_count` =
`DD_MASK_GEOMETRY_COUNT(grid)` = 4 + 4 grid²) answers where darktable's mask GUI draws stored form points on the
interactive preview. Forms are stored as fractions of the pipe input (`pipe->iwidth` x `iheight`, before rawprepare's
sensor crop); the call synchs the preview pipe with the current history and computes its full-scale dimensions (no
render), then maps a grid x grid lattice through `dt_dev_distort_transform_plus(DIR_ALL)` (stored -> preview fractions)
and a preview lattice through `dt_dev_distort_backtransform_plus(DIR_ALL)` (preview -> stored). `out` = input w, h,
preview w, h, the forward pairs, the backward pairs (row-major, y outer). The probe dumps it with
`DD_PROBE_MASK_GEOMETRY=GRID` (`mask-geometry.txt`, after all edits); `tools\Test-HostMaskGeometry.ps1` checks the
round trip, an analytic rawprepare + orientation (+ crop) golden and the rendered position of a circle mask.

### Module-frame geometry (dd.43, 2026-11-20)

`dd_host_module_geometry(image, operation, priority, grid, out, out_count, error)` returns the same layout for one
module instance's own frame: out[0..1] are the instance's buffer size (`piece->buf_out` after
`dt_dev_pixelpipe_get_dimensions`) and the lattices map through the distorting modules after it only
(`dt_dev_distort_transform_plus` / `_backtransform_plus` with `DT_DEV_TRANSFORM_DIR_FORW_EXCL` at its `iop_order`) —
the frame graduatednd's rotation/offset line lives in (desktop's `_set_grad_from_points`). Both calls share one
implementation. JNI: `NativeLibrary.moduleGeometry(handle, operation, priority, grid)`. The probe dumps it with
`DD_PROBE_MODULE_GEOMETRY=GRID:OPERATION:PRIORITY` (`module-geometry.txt`); `tools\Test-HostGraduatedndGeometry.ps1`
checks the round trip, the identity map and the rendered side of a hard graduated line on every fixture, also with a
crop and an orientation change.

### Module in focus (dd.47, protocol 18, 2026-12-04)

Desktop skips, while a module has the GUI focus, every later module whose `operation_tags()` meets the focused module's
`operation_tags_filter()` (`dt_iop_module_is_skipped`, screen pipes only): retouch, ashift and liquify hide crop,
clipping, enlarge canvas, framing, vignette and watermark, so the whole image can be edited, and crop draws its frame
over it. Headless there is no GUI focus and the preview is an export-type pipe, so
`dd_host_set_focus(image, operation, priority, error)` names the module in focus (NULL clears; a missing instance fails
with `DD_UNSUPPORTED_EDIT`), and `apply_focus_skip` disables those pieces after every `dt_dev_pixelpipe_synch_all` of
the preview pipe (`process_preview`, `geometry_grid`): previews, mask renders and the mask/module geometry then follow
the focused pipe. A focus change invalidates the cache lines from the focus module on (a disabled piece whose module is
enabled still counts in the cache hash). `dd_host_render` and exports are never affected; `dd_host_close` clears the
focus. `dd_host_focus_frame(image, out, DD_FOCUS_FRAME_COUNT, error)` returns the normal preview's border inside the
focused one (16 points per edge, clockwise from the top left, fractions of the focused preview): the output border
backtransformed through the plain pipe, then forward through the focused one. JNI: `NativeLibrary.setFocus` /
`focusFrame`. The probe sets it with `DD_PROBE_FOCUS=OPERATION:PRIORITY` (writes `focus-frame.txt`; with
`DD_PROBE_PREVIEW=1` it clears the focus at the end and renders `preview-unfocused.png`); `tools\Test-HostFocus.ps1`
checks it on a cropped and an uncropped fixture.

## Denoise (profiled) edits (dd.40, 2026-11-18; wavelet curve editor added app-side 2026-11-19)

`dd_host_set_module_params` / `dd_host_set_module_state` accept `denoiseprofile` (v12, 416 bytes; the layout was
verified against the decoded denoiseprofile item of `docs/IMG_8136.CR2.xmp`: radius/nbhood/strength/shadows/bias/
scattering/central_pixel_weight/overshooting floats at 0..28, the noise profile a[3]/b[3] at 32..55 with a[0] = -1
autodetect, mode at 56, the wavelet curve arrays x[6][7]/y[6][7] at 60..395, then the toggles wb_adaptive_anscombe,
fix_anscombe_and_nlmeans_norm, use_new_vst, wavelet_color_mode and compensate_hilite_pres at 396..412); the capability
report adds `DD_EDIT_CAPABILITY_DENOISEPROFILE` (bit 28). The module is already in the engine and needs no fork
change (tag `droidtable-5.6.2-dd.40` points at the same fork commit `dddf6ace04`). A new base instance gets the
introspected defaults (radius 1, nbhood 7, strength 1, mode wavelets, wavelet color mode Y0U0V0, x[c][b] = b/6,
y = 0.5, all four toggles on) and the workflow-dependent RGB default blend (colorspace 4 scene / 3 display, as
desktop writes). The app edits every control desktop's gui_init exposes, including the wavelet curve arrays x/y through the
full-screen "Edit denoise" editor (the curve edit rides the same whole-params edit, so no adapter change is needed
beyond dd.40). `tools\Test-HostDenoiseprofile.ps1`
starts from the defaults and edits strength, non-local-means mode with patch size/search radius/scattering,
shadows/bias and the toggles per fixture, single-threaded (denoiseprofile output depends on the thread count): XMP
oracle plus pixel-identical desktop reloads of every incremental preview and the HQ render; the probe reports
bit 28 set.

## External raster masks (rasterfile edits, 2026-11-19)

`dd_host_set_module_params` / `dd_host_set_module_state` accept `rasterfile` (v1, 4100 bytes: `mode` int at 0 —
the `dt_iop_rasterfile_mode_t` bitmask, default 7 "all RGB channels" — then `path[2048]` at 4 and `file[2048]` at
2052, zero-terminated; `commit_params` joins them with `g_build_filename`). The capability report adds
`DD_EDIT_CAPABILITY_RASTERFILE` (bit 29). The module carries only `IOP_FLAGS_WRITE_RASTER`, so it never gets a blend
editor of its own (blend colorspace none); a new base instance gets blend colorspace none as desktop writes. Raster
masks are consumed through the existing mask-edit path: a blend blob with `mask_mode = DEVELOP_MASK_ENABLED |
DEVELOP_MASK_RASTER` (9) and `raster_mask_source` (char[20] at 388), `raster_mask_instance` (int at 408),
`raster_mask_id` (BLEND_RASTER_ID = 0 at 412; INVALID_MASKID = -1 when the source is cleared) and
`raster_mask_invert` (at 416) — exactly what desktop's raster combo writes (`blend_gui.c`). The module is a
passthrough that stores its PFM/PNG raster when a pipe piece requests it. `tools\Test-HostRasterfile.ps1` per fixture
applies a rasterfile edit (pointing at a generated PFM via `tools\write_raster_pfm.py`) plus a raster-mask blend edit
on an exposure instance (+1 EV so the mask is visible): the rasterfile edit appends its history row without changing
pixels, the blend edit changes exactly the masked region; each candidate passes the XMP oracle and is pixel-identical
to desktop darktable-cli reloading it (preview and HQ), the repeat is unchanged, and the probe reports bit 29 set.
Rejection probes fail closed (short params blob, short blend blob, mask edit on non-blending `flip`).

## Graduated density (graduatednd edits, 2026-11-19)

`dd_host_set_module_params` / `dd_host_set_module_state` accept `graduatednd` (v1, 24 bytes: density/hardness/
rotation/offset/hue/saturation floats at 0/4/8/12/16/20; the introspection ranges are in the generated
`introspection_graduatednd.c`). The capability report adds `DD_EDIT_CAPABILITY_GRADUATEDND` (bit 30). The module
supports blending with default colorspace RGB (scene 4 / display 3), so a new base instance gets the workflow's
RGB default blend like the other RGB modules. The graduated line is carried in the params (rotation/offset), which
the app sets from its "Edit graduated density" view in the module's own frame (`dd_host_module_geometry`, dd.43). `tools\Test-HostGraduatednd.ps1` per fixture applies a
new-instance edit (ND8-soft tinted line) and a line move: XMP oracle plus pixel-identical desktop reloads of every
incremental preview and the HQ render, the probe reports bit 30 set; a short params blob is rejected.

## AgX (agx edits, pickers and "read exposure", 2026-11-23)

`dd_host_set_module_params` / `dd_host_set_module_state` accept `agx` (v7, 144 bytes: 36 four-byte fields, the
`auto_gamma`, `disable_primaries_adjustments` and `completely_reverse_primaries` toggles and the `base_primaries` enum
as ints; layout in `agx.c` `dt_iop_agx_params_t`). The capability report adds `DD_EDIT_CAPABILITY_AGX` (bit 31; a macro,
since `1u << 31` does not fit a C enum constant). AgX is an RGB blending module (scene/display RGB default blend).

Two calls back AgX's GUI tools (app protocol 14):

- `dd_host_agx_pick(image, box, priority, stat, &value)`: the box is sampled at the input of the agx instance
  `priority` (the shared pick-box path, now with an instance priority) with desktop's area picker statistics,
  `dt_color_picker_helper` with `DT_COLOR_PICKER_DENOISE` (B-spline denoised, RGB in RGB). `DD_AGX_PICK_MIN` returns
  min3 of the box minimum (black point picker), `DD_AGX_PICK_MAX` max3 of the box maximum (white point picker),
  `DD_AGX_PICK_LUMINANCE` the box mean's luminance with the pipe work profile (the pivot pickers,
  `_luminance_from_profile`). The app applies them like `color_picker_apply` (`AgxMath`).
- `dd_host_effective_exposure(image, &ev)`: what "read exposure" uses (`dt_dev_exposure_get_effective_exposure`): the
  enabled exposure instance desktop prefers (`_find_preferred_instance`: unmasked first, then first in the pipe), its
  effective EV as `commit_params` leaves it in the piece data (user exposure, minus the camera bias, plus the highlight
  preservation when compensated); 0 when no exposure instance is enabled. The preview dev's modules keep their
  defaults, so it reads the synched pipe pieces.

`tools\Test-HostAgx.ps1` per fixture applies a curve/look/range edit and a primaries edit (new instance on sample1,
the auto-applied instance on the AgX fixtures): XMP oracle plus pixel-identical desktop reloads of every incremental
preview and the HQ render; the probe reports bit 31 set, the picker statistics (`DD_PROBE_AGX_BOX`) and the effective
exposure; a short params blob is rejected.

## Filmic rgb (filmicrgb edits, module defaults, pick statistics, highlight mask, 2026-11-24)

`dd_host_set_module_params` / `dd_host_set_module_state` accept `filmicrgb` (v6, 116 bytes: 18 floats, then the
preserve-chrominance/color-science enums, two toggles, the reconstruction iterations, the noise/curve enums, the ICC black
toggle, the spline version and the reconstruction toggle). The 32 capability bits of `editable_modules` are used up, so
the history report gains `editable_modules_ext`; filmic rgb is `DD_EDIT_CAPABILITY_EXT_FILMICRGB` (bit 0). RGB blending.

Three new calls (app protocol 15):

- `dd_host_module_defaults(image, op, priority, ...)`: any editable module's default params for the open image — its
  `reload_defaults` with the image's EXIF and the current workflow, like `dd_host_lens_defaults` but generic. Filmic rgb's
  defaults depend on the camera's exposure bias and the workflow (black/white moved by the exposure, hardness computed),
  so the app asks for them when the module is switched on for a RAW that lacks it. Since dd.53 (protocol 21) `priority`
  selects the instance: 0 the first instance's defaults; a higher one those desktop's "new instance" computes — a
  temporary module of the same `.so` with that `multi_priority`, placed right after the base in `dev->iop` like
  `dt_dev_module_duplicate` + `dt_ioppr_move_iop_after`, `dt_iop_reload_defaults`, then removed and freed. Exposure's
  +0.7 EV, black offset and both compensations belong to the first instance only (exposure.c `reload_defaults`), so a new
  exposure instance gets 0 EV. Probe: `DD_PROBE_DEFAULTS_PRIORITY`; proof `tools/Test-HostInstanceDefaults.ps1`.
- `dd_host_pick_stats(image, op, priority, box, out[30])`: desktop's area picker (denoised) at the input of any module
  instance: mean, min and max RGB and the mean's work-profile luminance (0..9; filmic's four pickers use them); since
  protocol 24 (dd.57) also the luminance of the min and max vectors (10, 11) and, without denoising, the box's per-pixel
  channel minimum/maximum over the values >= 0 (12..14, 15..17) and the per-pixel minimum/maximum of every RGB norm
  (`dt_rgb_norm` luminance .. basic power with the work profile, 18 + 2 * (norm - 1) and the next), FLT_MAX / -FLT_MAX
  when no pixel qualifies (rgb curve's "create curve" and rgb levels' "auto" use them).
- `dd_host_render_filmic_mask(image, priority, output, max)`: "display highlight reconstruction mask". Desktop's display
  is GUI-only (`gui_attached`, `g->show_mask`), so the adapter runs the preview pipe up to filmic (it and the
  non-distorting modules after it disabled, so the geometry stays the preview's) and writes filmicrgb.c's
  `mask_clipped_pixels` weight from the instance's committed `normalize`/`reconstruct_feather` (read from the synched pipe
  piece's `dt_iop_filmicrgb_data_t`, as `process` does; dd.51 — before, the module's `params` were read, which in the
  headless preview dev keep the defaults when filmic comes from the sidecar history, so a reopened session ignored the
  threshold) as sRGB-encoded gray — desktop's
  `display_mask` through the output profile, minus the pixel modules after filmic. (Desktop leaves the buffer
  uninitialized when the reconstruction is off; the adapter always computes the mask.)

`tools\Test-HostFilmic.ps1` per fixture: a new-instance scene/look/display edit and a reconstruction/options edit (XMP
oracle, pixel-identical desktop reloads, HQ render, unchanged repeat), `editable_ext` bit 0, ordered picker statistics, a
gray non-uniform highlight mask that follows the threshold (-5 EV marks more than +3 EV) and is pixel-identical when the
same state is loaded as sidecar history instead of edits, a fail-closed short blob, and `dd_host_module_defaults` under the filmic workflow
byte-identical to the filmic rgb params darktable-cli auto-applies to a fresh import of the same RAW.

## Contrast equalizer (atrous edits, dd.48, 2026-12-06)

`dd_host_set_module_params` / `dd_host_set_module_state` accept `atrous` (v2, 248 bytes: `int32 octaves` at 0 —
`commit_params` recomputes it from the image size, only presets change it — `float x[5][6]` at 4 and `float y[5][6]`
at 124 for the channels L, c, s, Lt, ct by 6 bands coarse to fine, `float mix` at 244). The capability report adds
`DD_EDIT_CAPABILITY_EXT_ATROUS` (`editable_modules_ext` bit 1). The module is already in the engine (no fork change).
A new base instance gets the introspected/init defaults (octaves 3, x = k/5, y = 0.5 with the two thresholds 0, mix 1)
and Lab blending (default_colorspace). The app edits the curves with its own port of desktop's graph (AtrousEditor),
each finished gesture as one whole set of field edits. `tools\Test-HostAtrous.ps1` per fixture applies desktop's
"clarity" preset (new instance), a luma brush stroke, a luma threshold ramp, mix 1.5 and an inner x knot moved on luma
and its threshold: XMP oracle plus pixel-identical desktop reloads of every incremental preview and the HQ render, an
unchanged repeat, and `editable_ext` bit 1 set.

## Diffuse or sharpen (diffuse edits, dd.49, 2026-12-09)

`dd_host_set_module_params` / `dd_host_set_module_state` accept `diffuse` (v2, 60 bytes: `int iterations` at 0,
`sharpness` 4, `int radius` 8, `regularization` 12, `variance_threshold` 16, the anisotropies 20..32, `threshold` 36,
the speeds `first`..`fourth` 40..52, `int radius_center` 56). The capability report adds `DD_EDIT_CAPABILITY_EXT_DIFFUSE`
(`editable_modules_ext` bit 2). The module is already in the engine (no fork change). A new base instance gets the
introspected defaults (1 iteration, radius span 8, the rest 0) and the workflow's RGB default blend.
`tools\Test-HostDiffuse.ps1` per fixture applies desktop's "sharpness | normal" preset (new instance), a speed, a
direction, the edge management, the luminance masking threshold and the radii: XMP oracle plus pixel-identical desktop
reloads of every incremental preview and the HQ render, an unchanged repeat, and `editable_ext` bit 2 set.

## RGB curve and RGB levels (rgbcurve / rgblevels edits, dd.57, protocol 24, 2026-12-29)

`dd_host_set_module_params` / `dd_host_set_module_state` accept `rgbcurve` (v1, 516 bytes: `curve_nodes[3][20]` x/y
float pairs at 0, `int curve_num_nodes[3]` at 480, `int curve_type[3]` at 492, `curve_autoscale` 504,
`compensate_middle_grey` 508, `preserve_colors` 512) and `rgblevels` (v1, 44 bytes: `autoscale` 0, `preserve_colors` 4,
`float levels[3][3]` at 8). The capability report adds `DD_EDIT_CAPABILITY_EXT_RGBCURVE` and
`DD_EDIT_CAPABILITY_EXT_RGBLEVELS` (`editable_modules_ext` bits 7 and 8). Both modules are already in the engine (no fork
change); a new base instance gets the init defaults and the workflow's RGB default blend. `dd_host_pick_stats` grows to
30 values for their pickers (see above). `tools\Test-HostRgbCurveLevels.ps1` per fixture and module: the picker
statistics at the module's input on the opened sidecar (consistency of the new values: max RGB's maximum equals the
largest channel maximum, sum = 3 x average, ordered luminances), then app-like steps — rgb curve: linked S curve,
"create curve" (positive) from the picked box, cubic spline, independent channels (R copied to G/B, then edited),
centripetal spline with middle-gray compensation, linked with "norm RGB" and "none"; rgb levels: "auto" from the whole
image, a gray drag, independent channels, the gray picker with "max RGB", "none" — each step with the XMP oracle,
changed pixels and a pixel-identical darktable-cli reload, plus the HQ render, an unchanged repeat and the capability bit.
## Zoomed view (dd_host_render_region, dd.50, protocol 19, 2026-12-09)

Desktop darktable shows the darkroom through two pipes: a small preview pipe of the whole image and a full pipe that
processes only the visible area at the zoom scale (`develop.c` `dt_dev_process_image_job` calls
`dt_dev_pixelpipe_process(pipe, dev, x, y, wd, ht, scale)`). The adapter now has the same pair:

- `dd_host_render_region(image, output, preview_max_dimension, rect, target_width, out)`: renders only `rect` (x0, y0,
  x1, y1 as fractions of the preview of `preview_max_dimension`) at the scale that makes it `target_width` pixels wide,
  never above 1:1, each side at most `DD_REGION_MAX_SIDE` (4096). `out` (`DD_REGION_RESULT_COUNT` = 6) receives the
  rectangle actually rendered (whole output pixels) and the preview width and height those fractions refer to.
- A second persistent, cached export-type pipe (`detail`) on the preview's develop and full-resolution input renders it,
  so the preview pipe's cache lines stay and both recompute only from a changed module on. It is created on first use,
  freed with the preview, and every invalidation the preview gets (mask edits, focus changes) reaches it too
  (`invalidate_preview_pipes`). The module focus applies like for the preview.
- The output only goes on screen, so it is an 8-bit PNG with compression level 1 (darktable's PNG module reads both from
  its configuration, set just for this write); the pipe still runs at the preview's 16-bit levels. On the phone this cut
  an unchanged 1.1 MP zoomed render from 1082 ms to 219 ms.

A cut-out is not always the same crop of a whole-image render, exactly as on desktop's full pipe, which renders the
visible area with the same `dt_dev_pixelpipe_process` call: modules without a `modify_roi_in` (contrast equalizer,
diffuse or sharpen, local contrast, ...) see no input beyond the rectangle, so its edges differ (on sample1 with those
two modules on, from about 400 px inward the mean 16-bit error is 0.1), and modules that derive values from their whole
input (IMG_8136's history: tone equalizer, AgX, local contrast, retouch, ...) give the whole cut-out slightly other
values (mean about 800 of 65535 there even without added edits).

`tools\Test-HostRegion.ps1` per fixture (probe options `DD_PROBE_REGION`, `DD_PROBE_REGION_FULL`): the contrast
equalizer's "clarity" and diffuse's "sharpness | normal" presets, each followed by a preview and a 1:1 zoomed render;
the rectangle holds the asked one and reports the preview size, the zoomed render changes with each edit and not on a
repeat, the previews are pixel-identical to a run without zoomed renders, the zoomed render after the incremental
edits is pixel-identical to one rendered from an empty pipe after all edits (`DD_PROBE_REGION_LAST`, the second pipe's
cache invalidation), and the part the app shows after a zoom (the inner 1/1.2) lies exactly on the same crop of a
full-resolution render (a 1-pixel shift compares clearly worse); the remaining value differences are recorded. The
phone check is
`tools\Test-AndroidRegion.ps1` (EngineDebugActivity option `region=X0:Y0:X1:Y1:WIDTH`).

## Retouch display wavelet scale (dd_host_render_retouch_scale, dd.52, protocol 20, 2026-12-15)

`dd_host_render_retouch_scale(image, priority, auto_levels, output, max, levels_out[3])`: desktop retouch's "display
wavelet scale". It sets the instance's `request_mask_display` to PASSTHRU (plus OUTPUT for auto levels), which the
retouch.c engine guard of dd.52 turns into the GUI's display: `dt_dwt_init` returns the current scale, the preview
levels (or desktop's auto levels) are applied, and the modules after retouch run without blending
(`pipe->mask_display` PASSTHRU). The display state is not in the cache hash, so the cache lines from retouch on are
invalidated before and the preview freed after (like the filmic highlight mask). `levels_out` is read from the
piece params (`preview_levels`, offset 13216). JNI `renderRetouchScale` -> `NativeFloatsResult`; probe option
`DD_PROBE_RETOUCH_SCALE=priority[:auto]` (renders `retouch-scale-*.png`, prints `retouch-levels`, then a normal
preview that must equal the first one).

## Preview full size (dd_host_preview_full_size, dd.52, protocol 20, 2026-12-15)

`dd_host_preview_full_size(image, out[2])`: the processed image's full-resolution width and height as of the last
preview render (the export-style preview pipe's `processed_width`/`processed_height` at its full-resolution input,
so a crop or a lens/perspective correction changes it). The app measures its zoom limit (desktop's 1600 %) and
double-tap's 100 % against it. The worker asks after every normal preview (not for mask previews) and returns it as
`EngineResult.fullSize`; a failure only drops the value. JNI `previewFullSize` -> `NativeFloatsResult`. It reads
state only, so the Windows host needs no proof beyond the build; checked on the phone (double-tap shows 100 %).

## Embedded preview (dd_host_embedded_preview, dd.55, protocol 22, 2026-12-27)

`dd_host_embedded_preview(raw, output, orientation_out)`: the image file's own preview as darktable's lighttable
shows it for an unaltered image (issue #5). It is darktable's call (`dt_exif_get_thumbnail`, the largest preview of
exiv2's `PreviewManager`, as `mipmap_cache.c` `_init_8` uses it), so it also reads CR3 and other non-TIFF containers
the app's own parser cannot (the engine's exiv2 0.28.9 is built with BMFF). The JPEG is written as it is; a non-JPEG
preview or none at all is `DD_DECODE_FAILED`. The orientation comes from `droidtable_preview.cc` (C++, exiv2), which
reads the tags in the order `_exif_decode_exif_data` does (`Exif.Image.Orientation`, else
`Exif.PanasonicRaw.Orientation`, and `Exif.Thumbnail.Orientation` for a raw-data thumbnail IFD) under darktable's
exiv2 lock: 1..8, an out-of-range value as 1, 0 without a tag. No image is opened and an open one is untouched, so the
worker serves it without closing the Darkroom's preview session. JNI `embeddedPreview` -> `NativeValueResult` (the
orientation); `RenderRequest.embeddedPreview`. Windows proof: `tools\Test-HostEmbeddedPreview.ps1` (probe
`droidtable_host_preview_probe`): for the two CC0 Canon EOS R6 CR3 samples (RAW and C-RAW, raw.pixls.us), the CC0
portrait Canon EOS R10 CR3 (raw.pixls.us file 5907, orientation 8) and two CR2 fixtures the preview is byte-identical
to the largest preview the `exiv2` tool extracts and the orientation equals `Exif.Image.Orientation` (1, 1, 8, 8, 1).
Phone check 2026-12-27: the portrait CR3's tile and stored thumbnail (213x320, `source:engine:8`) are upright, the
Darkroom preview is 682x1024, and the rotate/flip buttons are enabled while the orientation is Auto.

## Image options of the always-on RAW modules (dd_host_image_options, dd.56, protocol 23, 2026-12-28)

`dd_host_image_options(image, out, out_size)` answers what the GUIs of rawprepare, demosaic and colorin show for the
open image, as `key=value` lines: `raw` and `demosaic` (the modules' `default_enabled`, i.e. their "raw" or "non_raw"
page), `sensor` (`bayer`, `xtrans`, `bayer4`, `mono`, decided like demosaic.c `gui_changed`), `monochrome` and `sraw`
(rawprepare.c `gui_update`'s flags), `gainmaps` (rawprepare's default flat field is "embedded GainMap"), `input`
(colorin.c `update_profile_list`'s image-specific profile types, in its order) and `labout` (`allow_lab_output`). It
loads the full raw once (like `_dt_dev_load_raw`, so the sensor filters are known), copies the image record into the
edit develop and runs the three modules' `reload_defaults`, as `dd_host_module_defaults` does; colorin's camera matrix
tables come from `#include "common/colormatrices.c"`, the same file colorin.c includes. The four modules are also in
the edit allowlist (`editable_modules_ext` bits 3 to 6). JNI `imageOptions` -> `String`, null on failure;
`InfoRequest.imageOptions`. The probe writes `image-options.txt` with `DD_PROBE_IMAGE_OPTIONS=1`.

Windows proof `tools\Test-HostDefaultModules.ps1` (2026-12-28, all PASS on sample1, IMG_7894 and IMG_8136): the options
report a Bayer RAW with the standard color matrix; then, from each fixture's own params, black levels +64 and white
point -1500, demosaic PPG with edge threshold 0.3, capture sharpen on (radius 0), working profile linear ProPhoto with
gamut clipping sRGB, input profile sRGB, export profile Adobe RGB, step by step in one session. Every candidate equals
the opened sidecar plus exactly those edits (XMP oracle, no blending), every preview except the export-only colorout
step changes pixels and is pixel-identical to darktable-cli reloading the candidate, desktop's export with the
candidate's own profile differs from the same export forced to sRGB, the repeat is unchanged and the HQ render matches.

## Rotate and perspective's structure space (dd_host_ashift_points / dd_host_ashift_input, dd.58, protocol 25, 2027-01-01)

ashift.c keeps its structure lines and its line-detection buffer in the darkroom's PREVIEW pipe: the F mipmap
(1440 x 900 box unless `highres_preview_mip`) processed whole at scale 1. The engine's own preview runs on the full-size
mipmap, so both calls build desktop's preview pipe for the current history instead (`desktop_preview_pipe`: the F
mipmap with its iscale, `dt_dev_pixelpipe_init_preview`, nodes on the preview develop, which mirrors the pending edits,
synched and dimensioned), and free it afterwards; the engine's preview and its cache are untouched.

- `dd_host_ashift_points(image, priority, direction, points, count, dims)`: `DD_ASHIFT_TO_PARAMS` maps (x, y) fractions
  of the instance's input buffer (`piece->buf_in`; `piece->iwidth` is the pipe input) to the "original image" reference
  of `last_drawn_lines`/`last_quad_lines` with `dt_dev_distort_backtransform_plus(..., DT_DEV_TRANSFORM_DIR_BACK_EXCL)`
  at the instance's iop_order, exactly `_draw_save_lines_to_params`; `DD_ASHIFT_FROM_PARAMS` is
  `_draw_retrieve_lines_from_params` (`dt_dev_distort_transform_plus`, same direction), back to fractions. At most
  `DD_ASHIFT_POINTS_MAX` (100) points.
- `dd_host_ashift_input(image, priority, output, info)`: the pipe runs with the instance and everything after it
  disabled, so its output is ashift's input (linear camera RGB before colorin), what `process()` copies into `g->buf`.
  A screen pipe's `backbuf` is an 8-bit copy, so the float buffer is taken from the cache line of the last piece that
  ran (its hash at its position and `processed_roi_out`). The file is "DDAI" (magic), version 1, width, height as u32,
  then width * height RGBA floats; `info` is width, height, x/y offset (0) and scale (1), desktop's `buf_*`.

Probe: `DD_PROBE_ASHIFT=priority:x,y,...` writes `ashift-points.txt`, `ashift-input.bin`/`.txt` and, with previews, a
preview after the calls. Proof `tools/Test-HostAshiftStructure.ps1` (sample1, 8136 with lens): input inside the F box,
TO/FROM round trip below 0.002 px, for rawprepare-only histories a pure crop shift, a valid input file of the input's
size, and the next preview byte-identical.
