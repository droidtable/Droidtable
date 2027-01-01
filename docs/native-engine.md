# Native engine port log

## Step 4b: sidecar serialization correction (2026-10-25)

The Windows host adapter now validates the actual native writer output, not
`dt_exif_xmp_read_string`. The latter discovers the RAW-adjacent companion and
was the wrong oracle for a separately selected XMP. The writer instead receives
an engine-private candidate seeded from the opened sidecar snapshot. After
native-history validation, a bounded semantic model checks all preserved state
and the exact expected parameter edits before delivering the caller's staging
path. Unsupported/lossy candidates are deleted and return status 9.

The previous loss of creator/copyright fields was caused by empty metadata
import flags with `write_sidecar_files=never`; all non-internal metadata fields
now explicitly enable import in the isolated configuration. Automatic
sidecar writes stay disabled. All four source timestamps and the presence/value
of basic/auto/current history hashes are restored in the in-memory library
before serialization; only the native current hash changes after an edit.
This avoids the v5 importer's timestamp reinterpretation and synthetic hashes.
No upstream processing code or pristine source checkout was changed.

All previously reported mask-point differences decoded to identical bytes.
Both native validation and the independent Python comparator now normalize
module, blend, mask, and hash blobs by decoded bytes with a 16 MiB limit.
The expected model retains the original history and appends only the explicitly
requested exposure/local-contrast parameters; native module state is first
restored from history, including existing blend/mask settings.

The harness now uses meaningful exposure (+0.5 EV) and local-contrast
(detail +0.2) edits, checks idempotent repeated parameter calls, and reloads
saved sidecars explicitly through desktop CLI with matching thread settings.
The native semantic unit executable is `droidtable_xmp_test`; Python tests cover
mask normalization, edit-aware comparison, and unrelated-state corruption.
This is host-only; the Android package and Binder/JNI save integration are not
updated by this work.

Evidence: `compatibility\local\host-adapter\20261025T180419223Z-a21eda65f8f64074b2d2680aea4649cf`.
The suite passes 25 cases, 11 original pixel comparisons, three saved-XMP
desktop reload comparisons with zero changed samples, and semantic checks on
all three fixtures. The exposure edit changes 8,405,295 channel samples; local
contrast changes 6,966,433. The multilingual-rights rejection leaves no staging
XMP. Original RAW/XMP hashes stay unchanged. Both desktop and GTK-free native
semantic tests pass, as do 13 Python comparator/probe tests. GTK-free exposure and
local-contrast saves were also exercised at 64 px and passed the independent
edit oracle; full Android round-trip validation remains Step 4e.

## Step 4b.4: complex histories and edit-session invariance (2026-10-25)

The host matrix now explicitly targets named exposure priorities 1 and 2 in
IMG_7894 (custom order, drawn+parametric and drawn-only masks) and priorities
1 and 3 in IMG_8136 (drawn masks). Tests assert nonempty names, requested
priorities, and the expected mask mode before editing; the semantic oracle
then checks all other instances, names, masks, blending, and module order.
Saved no-op sidecars from both complex fixtures now also get explicit desktop
reload comparisons, rather than relying only on semantic equality.

Every edit probe first submits the original native params, before changing
anything. This initializes the native develop context but must return
`DD_NO_CHANGES`, leave the history/mask/order report identical, and serialize
an `initialized-N.xmp` snapshot semantically equal to the input. It then changes
one module and verifies exactly one appended history item and a real pixel
effect. This distinguishes loading edit state from an explicit user edit.

The new report invariant caught a host reporting bug: after initializing the
develop context, `dd_history_report` used `dev->iop_order_version`, an internal
order-list classification that was 0 even for the fixture's persisted version
4. The report now queries `dt_ioppr_get_iop_order_version(active_id)`, as the
native sidecar writer does. The explicit order list and serialized version
still undergo strict semantic validation; no processing or fork code changed.

The final run
`compatibility\local\host-adapter\20261025T204910034Z-ae386b000b9d40c8b2c38293b620a601`
passes 29 cases, 11 original render comparisons and nine saved-sidecar
desktop reload comparisons, all exact. Three are no-op reloads, six are edits.
The four new masked edits change 332,563 / 180,676 channel samples in IMG_7894
(priorities 1/2) and 6,970,635 / 1,998,616 in IMG_8136 (priorities 1/3).
All six initialization snapshots have zero semantic differences, all original
fixture hashes remain unchanged, and no private candidate files remain.
Fifteen Python comparator/probe tests pass. Targeted GTK-free checks cover
IMG_7894 priority 2 and IMG_8136 priority 3, preserving both initialized and
edited semantics. This is current-fixture coverage, not proof for missing mask
types, new-instance creation, redo branches, or Android saves.

## Status and scope

**Current state (2026-10-24).** The GTK-free darktable 5.6.2 engine with all
93 modules builds for Windows and Android arm64. It renders every fixture
bit-identically to desktop darktable on x86, and within the measured tolerance
policy on a Fairphone 6. The darktable changes are published in the fork
`droidtable/darktable` (see `docs/darktable-fork.md`). Step 2 is complete: the
engine also runs inside the app in a separate `:engine` process behind a Binder
contract, and the app-path renders, failure, lifecycle, death and timeout tests
pass on the Fairphone 6 (see the Step 2h and 2i sections near the end). Step 3 (Kotlin shell)
is complete, see the last section. This file is a chronological
log: later sections supersede statements in earlier ones, which are kept as
the record of what was known at the time. The sections are: Step 2a audit
(below), Step 2d GTK separation, masks, Step 2c/2b gates, then Steps 2e-2i.

**Step 2a (original scope).** Completed a source-level audit of darktable 5.6.2, pinned to
`20891f6c6fa7be995e5bf9dff9d1ee5062051773`. This is an implementation map and
proposed adapter contract. The audit itself is not proof that GTK can be removed.
Step 2b subsequently established a separate unmodified Windows source build and
exact fixture comparisons; see [the source-build runbook](desktop-source-build.md).
That host result does not prove an embeddable or GTK-free engine.
Step 2c now has a compiled first host adapter in `native\host`; see its
[implementation notes](../native/host/README.md) for API, commands, evidence,
restricted history support, and the remaining safety/diagnostic gaps.

The first target is a single-image, CPU-only native render on the desktop,
followed by a GTK-free host build, then Android arm64. Do not start by rewriting
modules, building the full editor, or assuming `lib_darktable` is a public SDK.

Only public pinned source was inspected. Audit downloads remain under ignored
`compatibility\local\source-audit`; upstream code has not been incorporated into
the app or relicensed. On 2026-10-19 the user approved GPL-3.0-or-later as the
project-owned source license before implementing Step 2c. The former Apache-2.0
text is retained under `LICENSES`; third-party code retains its own terms.
GPL distribution obligations still require review before shipping linked code.

## Verified initialization and render path

| Stage | Actual upstream entry point | What the adapter must retain |
| --- | --- | --- |
| Startup | CLI `main` calls `gtk_parse_args`, then `dt_init(argc, argv, FALSE, custom_presets, NULL)` | Replace CLI/GTK argument parsing with project-owned options; headless `dt_init` still needs database, configuration, paths, caches, signals, and modules. |
| Import | `dt_film_new`, then `dt_image_import` | Native image identity and database-backed state; a filename alone is not a develop context. |
| XMP load | `dt_image_cache_get`, `dt_exif_xmp_read`, `dt_image_cache_write_release(..., DT_IMAGE_CACHE_RELAXED)` | Native XMP decoding; no writes to the user's sidecar. |
| Export setup | `dt_imageio_get_storage_by_name("disk")`, `dt_imageio_get_format_by_name`, module parameter callbacks | Explicit output settings, format resources, and parameter ownership. |
| Export | Disk storage's `store` calls `dt_imageio_export`; `dt_imageio_export_with_flags` constructs the export pipeline | Native history, full-resolution RAW decoding, color conversion, scaling, and the actual processing modules. |
| Cleanup | Storage finalize/free callbacks, format free callbacks, `dt_cleanup` | Explicit ownership and cleanup; do not reproduce CLI error paths that terminate the process. |

The CLI passes `--library :memory:` by default and sets
`write_sidecar_files=never`. With custom presets disabled, it calls `dt_init` with
both `init_gui` and `load_data` false. This does not eliminate database schema
initialization or every reference to desktop facilities.

In `src/common/darktable.c`, headless startup still calls `dt_control_init`,
initializes preset schema for the in-memory database, imports default styles,
initializes image formats, and loads image-operation modules. It also creates the
global develop context via `dt_dev_init(..., TRUE)` outside the GUI branch.
Do not assume the `init_gui` flag is a complete compile-time engine boundary.

`dt_imageio_export_with_flags` creates its own develop context with
`dt_dev_init(..., FALSE)`, loads the image, obtains the full-resolution mipmap,
initializes an export pixelpipe, applies ICC settings, builds/synchronizes nodes,
and processes the pipeline. Reusing this path is safer than invoking individual
module `process` callbacks without pipeline state.

## Verified coupling and build blockers

| Surface | Source evidence | Consequence |
| --- | --- | --- |
| CLI linkage | `src/cli/CMakeLists.txt` links `darktable-cli` to `lib_darktable` and `whereami`. | Building only the CLI does not build a separate engine. |
| GTK requirement | `src/CMakeLists.txt:309-330` requires GLib, GTK3, libxml2, and Potrace; GUI sources are included in the core source list. | Runtime headless operation is not GTK-free compilation. |
| Module interface | `src/develop/imageop.h` directly includes GTK and `dtgtk/togglebutton.h`. | Removing desktop targets alone will not remove desktop header dependencies. |
| Mixed module implementation | `src/iop/exposure.c` includes Bauhaus/GUI helpers alongside `process`, `commit_params`, and `legacy_params`. | Preserve processing/migration functions while separating UI portions; do not replace the module with a Kotlin approximation. |
| Generated module code | `src/iop/CMakeLists.txt` runs the Perl introspection generator, builds each operation as a `MODULE`, and links it to `lib_darktable`. | Source acquisition must include build helpers; copying a few C files is insufficient. |
| Dynamic discovery | `dt_module_load_modules` scans the installed plugin directory with GLib and constructs shared-library paths. | Android APK libraries need an explicit packaging/loading solution, not assumed desktop paths. |
| Module ABI | `src/common/module_api.h` opens libraries with GModule and compares `dt_module_dt_version()` to `dt_version()`. | Compile core and modules from the same pinned revision and configuration. |
| Global lifecycle | `extern darktable_t darktable`, `dt_init`, `dt_cleanup` in `common/darktable.h`. | Start with one engine per process and serialize requests. Concurrent independent contexts and repeated initialization are unproven. |

The audited `DefineOptions.cmake` exposes feature flags such as `USE_OPENCL`,
`USE_LUA`, and `USE_MAP`, but no engine-only or GTK-free build switch. Adding such
a build boundary is planned port work, not an option we can already enable.

## Step 2d: GTK-free host dependency and call map (completed 2026-10-22)

*The first subsections record the starting analysis; the result is in "All 93
modules in engine mode" below.*

The dependency map confirms that Step 2d requires changes to darktable's source
and build definitions. The pinned source and original build remain untouched;
an isolated detached worktree at
`D:\privat\Programming\droidtable-build\source-darktable-2d` is reserved for the
experiment.

| Path | Pinned-source evidence | GTK consequence |
| --- | --- | --- |
| Configure/build `lib_darktable` | `src/CMakeLists.txt:317,320-321` makes GTK 3.24.15 required, adds its include paths, and appends its libraries to `LIBS`. `src/CMakeLists.txt:1020,1057` builds the shared core from `${SOURCES}` and links `${LIBS}` publicly. | The main core library is built with GTK headers and libraries even when invoked with `init_gui=FALSE`. |
| Core source inventory | The `${SOURCES}` list in `src/CMakeLists.txt` directly includes `bauhaus/bauhaus.c`, `develop/blend_gui.c`, `develop/imageop_gui.c`, the `dtgtk/*` implementation files, `gui/*`, and `views/view.c` in the same shared library as processing sources. | Removing the GTK link flag alone cannot work: the core itself contains desktop UI translation units and non-GUI units that reference UI symbols. |
| Adapter/worker runtime | The host adapter links `lib_darktable`; Windows PE import inspection of the baseline `install\bin\libdarktable.dll` confirms direct imports of GTK, GDK, Cairo, and Pango DLLs. The installed `libexposure.dll` also directly imports GTK and Cairo. | Runtime headless flags do not remove GTK from the worker's binary dependency closure. |
| Startup | `src/common/darktable.c:1805` passes `init_gui` to control initialization; its `gtk_init`/GUI setup is conditional, but `src/common/darktable.c:2022` calls `dt_iop_load_modules_so()` unconditionally. | Initialization avoids bringing up the GTK UI, but still loads the operation-module set. |
| Shared operation ABI | `src/develop/imageop.h` includes `<gtk/gtk.h>` and `dtgtk/togglebutton.h`; `dt_iop_module_t` contains widget fields and GUI entry points. `src/iop/iop_api.h` also includes GTK under `FULL_API_H`. | Processing modules compile against a GUI-bearing API; removing only GTK from top-level core linkage is insufficient. |
| Dynamic operation modules | `src/iop/CMakeLists.txt:17-40` generates and builds each operation as a `MODULE` linked to `lib_darktable`; `src/develop/imageop.c:1780` discovers the module directory and `dt_module_load_modules` opens modules dynamically. A source scan of the 94 `add_iop` entries finds GTK/dtgtk/Bauhaus references in 90 module source files; PE inspection confirms direct GTK/Cairo imports in `libexposure.dll`. | Plugins inherit the GTK-bearing core linkage and at least the tested module directly imports GTK; the host must keep their parameter ABI and processing callbacks while separating GUI code. |
| Render path | The adapter's open/import/XMP-history path enters the develop pipeline. `src/imageio/imageio.c:1068` initializes a non-GUI develop context and lines 1346-1379 process the export pixelpipe. The fixture exercises `exposure` and `sigmoid`; both module sources contain GUI callbacks alongside `process`/`commit_params`. | The render functions are usable headlessly, but the current module interface/build combines them with UI implementation. |

The practical boundary is therefore not “compile with the GUI turned off.”
The experiment must separate (1) a processing/module API that does not expose
GTK widget types, (2) engine initialization/history/export sources, and (3)
desktop GUI implementations. It must also ensure the worker loads only compatible
processing module builds. Do not replace GTK with dummy declarations or link
stubs: that would conceal unresolved imports and cannot establish a GTK-free
runtime closure.

Next, prototype that split only in the isolated worktree. Keep the desktop CLI
build as the reference, keep module parameter layouts/order/version callbacks
unchanged, and prove with PE imports that GTK/GDK/Cairo/Pango are absent from the
worker and every module it loads. The baseline `lib_darktable` and plugin PE
imports prove this requires upstream source/build changes; the size and safety
of the required separation remain unproven.

### First isolated split experiment

An isolated experiment is present in the detached worktree at
`D:\privat\Programming\droidtable-build\source-darktable-2d` (pinned commit
unchanged). It adds `DARKTABLE_ENGINE_ONLY`, removes selected UI translation
units, omits GTK3 discovery/include/link settings, and begins replacing GTK
header dependencies with opaque pointer declarations where the API only needs
pointers. Cairo and GDK-Pixbuf headers remain explicit non-GTK dependencies.
The original source checkout, baseline build, and install remain untouched.
This is an incomplete diagnostic prototype, not a usable engine target.

The first GTK-linked prototype compiled selected core objects but failed to
link because UI symbols remained in mixed sources, including
`develop/imageop.c`, `libs/lib.c`, `control/crawler.c`, `control/control.c`,
`common/act_on.c`, and `common/darktable.c`. The current follow-up removes GTK
include paths as well as link libraries, proving the code is not yet
independently compilable: the `lib_darktable` build fails across 76 source
objects, primarily because shared headers such as `control/control.h`,
`common/history.h`, `dtgtk/paint.h`, and `gui/gtk.h` still pull GTK into
processing sources. `control/conf.c` also directly uses a GTK file-chooser
macro. The complete current diagnostics are in
`D:\privat\Programming\droidtable-build\evidence\engine-only-core-build.log`.
No GTK-free library, plugin set, or worker has been built.

As a small header-boundary probe, removed unused GTK includes from
`common/colorlabels.h` and `common/ratings.h`, and replaced the history
copy-dialog header's GTK include with a forward declaration for its
`GtkTreeView *` member. This is sufficient for those declarations alone but
does not materially unblock the engine target: the current full core attempt
still fails across 76 source objects because the remaining transitive
dependencies are much deeper. For example, `control/control.h` reaches the
desktop view/job/lib interfaces, while `common/history.c` directly includes
the GUI history dialog and database/core files pull in `dtgtk` headers. The
next useful implementation unit is therefore a deliberate core/UI header and
source split, not a broad batch of include substitutions.

### GTK-free `lib_darktable` milestone

The core/UI split has since been carried through. In the isolated worktree,
`ninja lib_darktable` with `DARKTABLE_ENGINE_ONLY=ON` now compiles and links
`libdarktable.dll` with no GTK include paths or libraries. Failing objects went
76 → 32 → 21 → 13 → 7 → 0, followed by link fixes. The worktree diff touches
about 60 files (~850 inserted lines, almost all `#ifndef DARKTABLE_ENGINE_ONLY`
guards). The log is
`D:\privat\Programming\droidtable-build\evidence\engine-only-core-build.log`, and
the direct PE imports are recorded in `engine-only-libdarktable-imports.txt`.
A recursive walk over the 137-DLL import closure finds no `libgtk-3`,
`libgdk-3`, ATK, or epoxy. Pango, HarfBuzz, FriBidi, and GDK-Pixbuf remain,
pulled in by librsvg/PangoCairo; these are not GTK and can be built for Android.

The split followed these rules:

- **Opaque types only.** GTK types are opaque in shared headers
  (`common/gtk_types.h`). There are no fake GTK functions, constants, or linker
  stubs.
- **Headless inlines.** These are only allowed in an engine-only header branch,
  and only where they exactly match darktable's own no-GUI or cancel behavior:
  - splash no-ops
  - `dt_gui_process_events`, with the identical GLib loop
  - `dt_control_queue_redraw_widget`, since no widgets exist
  - color-picker queries that report "no active picker"
  - `dt_iop_gui_update_header`, matching the no-header early return
  - `dt_masks_iop_update`
  - `dt_act_on_get_images`, which returns an empty list. The engine has no
    hover/selection context, so callers must pass explicit image ids.
- **Guards over deletions.** GUI fragments in mixed sources are guarded rather
  than rewritten. Covered: `darktable.c` (`dt_init`/`dt_cleanup` reject
  `init_gui`), `control.c`, `crawler.c`, `imageop.c`, `develop.c`, the mask
  shapes and `masks.c`, `imageio_module.c`, and `styles.c`.
- **Excluded sources.** UI translation units are dropped from the engine
  target, including `common/act_on.c` and `libs/lib.c`.
- **`gui/presets.c` stays in.** Upstream documents `dt_gui_presets_init` as
  also used by non-GUI clients, and IOPs register built-in presets through
  `dt_gui_presets_add_generic`/`update_*`. Its menu and dialog code is guarded.
- **Explicit libraries.** The engine links cairo, gobject, gdk-pixbuf, and
  libintl directly, which GTK3 previously supplied transitively.

The changes are committed as five logical commits on the local branch
`droidtable/5.6.2-engine` in the worktree. The branch starts at pinned darktable
commit `20891f6c6f`, and only the tip commit is expected to build. Rebase this
branch onto each new darktable release, and keep it in a darktable fork once
one exists.

### Fixture modules in engine mode

The fixture's 11 operations now build as engine-mode plugins. So do
`finalscale`, which every export pipe runs, and the `png` format used by the
host worker. All 13 link against the GTK-free `libdarktable`, and none imports
a GTK, GDK, ATK, or epoxy DLL. The build log is
`D:\privat\Programming\droidtable-build\evidence\engine-only-modules-build.log`.

The module rules:

- **GUI callbacks are guarded out.** This covers `gui_*`, mouse and draw
  handlers, `color_picker_apply`, and their GUI-only helpers. These callbacks
  are `OPTIONAL` in the module API, so the loader stores NULL and the module
  ABI (version 25) is unchanged. Helper removal was driven by `-Werror` unused
  diagnostics, so each guarded helper is provably unreachable from engine code.
- **Widget updates in `reload_defaults`** are guarded only where they sit
  behind `self->widget` or `gui_data` checks. Both are always NULL in the
  engine, as they are in darktable-cli.
- **Processing branches on `gui_data` are left untouched**, so the headless
  path stays exactly as darktable-cli runs it:
  - `exposure` computes the deflicker histogram itself instead of using the
    GUI cache.
  - `channelmixerrgb` color-checker profiling and validation only run with a
    GUI.
  - `channelmixerrgb`'s `_declare_cat_on_pipe` returns early without a GUI.
- **`png` keeps its required symbols.** Its format API marks `gui_cleanup`,
  `gui_reset`, and `set_params` as `REQUIRED`, so those functions remain and
  only their widget calls are guarded. The `dt_conf` writes in `set_params` are
  preserved.

**Fixture render check (2026-10-21).** The host adapter, smoke executable,
and worker were built against the engine target. This needed one fix in
`native/host/CMakeLists.txt`: the adapter now also inherits `src/`'s
directory-scoped definitions and options, including `DARKTABLE_ENGINE_ONLY`.

The smoke test ran with a module folder containing only the 13 engine
plugins and with the desktop 5.6.2 resource data. Its PATH excluded the desktop
install. Results against fresh source-built darktable-cli references:

- **Preview (2048 px):** bit-identical; 8,417,280 samples, 0 changed.
- **Full resolution, two open/render/close cycles:** both bit-identical;
  152,879,520 samples each, 0 changed.

Sampling the process during the run showed `libdarktable` and the plugins
were loaded from the engine build. No GTK, GDK, ATK, or epoxy DLL was loaded;
`libgdk_pixbuf`, an image loader and not GTK, was the only one in that family.
The desktop adapter still builds and still matches its preview reference
exactly after the CMake change.

Evidence:

- `D:\privat\Programming\droidtable-build\evidence\engine-fixture-comparison.json`
- `engine-fixture-loaded-modules.txt`

Not yet covered: the changed-sidecar comparison, the supervised worker
protocol run, and the rejection cases.

**Full regression suite on the engine (2026-10-21).**
`tools\Test-HostAdapter.ps1` and `tools\Invoke-HostWorker.ps1` now accept
optional `-BuildDirectory`, `-ModuleDirectory`, and `-RuntimeBinDirectory`
parameters. Without them they behave as before, against the desktop build. The
new `tools\Test-EngineHostAdapter.ps1`:

1. Stages every plugin built in engine mode.
2. Runs the full adapter/worker suite against `build-2d`.
3. Fails if a GTK, GDK, ATK, or epoxy DLL is loaded at runtime.

Results on the engine build:

- **Renders:** 7/7 are bit-identical to darktable-cli (preview, two full
  cycles, the supervised worker, and the changed-sidecar variant).
- **Rejections:** all 9 cases return the same status codes as on desktop.
- **Worker supervision:** fatal exit, timeout, and restart behave the same.

These supersede the "not yet covered" items above.

**Desktop build from the engine branch.** `build-2d-desktop`
(`DARKTABLE_ENGINE_ONLY=OFF`) compiles the full GTK desktop application from
`droidtable/5.6.2-engine`, including the uncommitted first-pass guards for the
remaining 81 modules: 894 build steps, 0 failures. Its darktable-cli renders the
preview fixture bit-identically to the pristine build, so the guards do not
change desktop behavior.

One finding matters for later ports. The first attempt used the default
`BINARY_PACKAGE_BUILD=OFF`, which compiles with `-march=native`; it changed
6.5% of samples, with a maximum error of 51/65535. Bit-exact comparisons
therefore require identical compiler flags. Android/ARM output cannot be
expected to match an x86 reference bit-for-bit and will need a tolerance
policy.

### All 93 modules in engine mode (2026-10-22)

All 93 IOP plugins now build with `DARKTABLE_ENGINE_ONLY`, and none imports a
GTK, GDK, ATK, or epoxy DLL. The work followed the same rules as for the
fixture modules and was largely automated by a session helper (`autoguard`).

**What was guarded automatically:**

- Non-API helpers and callbacks that contain GUI calls.
- Helpers the compiler reports as unused once their callers are guarded, and
  forward declarations of guarded functions.

**What always went to manual review:** module API functions such as `process`,
`commit_params`, and `reload_defaults`, plus file-scope code. A guarded helper
that processing still needs cannot change behavior silently; it surfaces as a
compile error.

**Notable manual decisions:**

- **`bauhaus.h` has an engine branch.** The engine includes only its core
  headers and declares no widget API. Modules can therefore include it
  unchanged, and any remaining widget call still fails to compile. This
  replaced per-module include guards and fixed include-order breakage in
  modules that relied on it transitively.
- **New opaque pointer types and guarded fields.** `gtk_types.h` gains opaque
  pointer types (`GtkStack`, `GtkSpinButton`, `GtkRadioButton`, and the dtgtk
  reset-label and gradient-slider types). By-value GTK and Pango members in
  `gui_data` structs (`GtkAllocation`, `GtkStateFlags`, `GdkModifierType`,
  `PangoRectangle`, an icon function pointer) are guarded; `gui_data` is never
  allocated in the engine.
- **Shortcut tables are guarded as whole blocks** (atrous, colorequal,
  colorzones, rgblevels): action element tables and definitions.
- **`reload_defaults` widget updates are guarded as whole
  `if(g)`/`if(self->widget)` blocks** (ashift, cacorrectrgb, colorequal,
  denoiseprofile, invert, lens, rawdenoise).
- **Processing paths kept intact:**
  - **overlay:** the cairo render path stays. Only tooltip and redraw calls
    behind `if(g)` are guarded. `dt_view_create_surface` (pure cairo, in the
    excluded `views/view.c`) gets an identical-body inline in `view.h`'s engine
    branch.
  - **watermark:** the SVG builder stays. The engine includes Pango directly;
    Pango is not GTK and is now an explicit engine dependency. The colour string
    previously produced by GDK's `gdk_rgba_to_string` is formatted directly.
    A test against the real GDK function found 0 mismatches over 1,091,713
    values.
  - **colorharmonizer** `_update_histogram` and **retouch**
    `masks_selection_changed` already return early without `gui_data`; only the
    code after that return is guarded.

**Module signature comparison.** `tools\Compare-ModuleSignatures.ps1` loads
every plugin of both builds and reads its exported module and ABI versions and
its introspected params layout. The engine and desktop plugin sets are
identical:

- 93 of 93 modules present in both, with the same module and ABI versions.
- The same params sizes and all 948 fields: names, types, sizes, offsets,
  min/max/defaults, and enum values.
- The same `sizeof(dt_iop_module_t)`.

Since module order comes from shared core code and history validation depends
on these values, the engine validates sidecars exactly as desktop does. The
full regression suite (`tools\Test-EngineHostAdapter.ps1`) also passes with all
93 modules loaded: 7/7 renders are bit-identical, and the rejection, worker,
and no-GTK checks pass.

### Masks, instances, and custom order (2026-10-22)

The host adapter now accepts drawn and parametric masks, retouch shapes,
multiple named instances, and custom module order. Each relaxed rejection was
replaced by a byte-level check that darktable's native import equals the
sidecar:

- **Masks:** every `masks_history` entry must match the imported row: number,
  form id, type, name, version, point count, the decoded points blob, and the
  source.
- **Instances:** instance priority and name must match the imported history.
- **Order:** the imported order list must equal the sidecar's list. Every
  history item's (operation, instance) must be declared in that list.
- **Strict rejections:** custom orders without a list, incomplete mask entries,
  and unknown mask flags are rejected.

**Results.** Both user-supplied fixtures render bit-identically to the
source-built darktable-cli through the GTK-free engine with all 93 modules,
at preview and full resolution (two cycles each):

- `canon-cr2-masks-7894`: brush masks, drawn+parametric blending, retouch,
  3 exposure instances, and a custom order.
- `canon-cr2-masks-8136`: brush, ellipse, and circle masks, retouch, 4 named
  exposure instances, crop, sharpen, toneequal, lens, and denoiseprofile.

They are now permanent cases in `tools\Test-HostAdapter.ps1`, which passes on
both the desktop and engine builds with 11/11 bit-identical comparisons.

Two findings matter for Android:

1. **Thread-count dependence.** darktable's denoiseprofile output depends on
   the thread count. Isolated by cutting the history short: identical up to
   lens, then 15% of samples differ (max 22/65535) between 1 thread and all
   threads. Repeated multithreaded runs differ by up to 1/65535. Bit-exact
   comparisons of IMG_8136 therefore run single-threaded
   (`OMP_NUM_THREADS=1`). In multithreaded mode the engine stays within the
   same ±1 band as desktop vs itself. Android devices with other core counts
   need a tolerance-based policy. Update in Step 2g: desktop multithreaded
   renders of IMG_7894 are occasionally not repeatable either (84 of 8.4 M
   samples, mean 0.0004), so the device test runs both mask fixtures
   single-threaded.
2. **The Lensfun database is a required resource.** The source-built desktop
   install had no `share\lensfun`, so lens correction was silently skipped:
   both sides matched, but neither was correct. After copying MSYS2's
   `share\lensfun\version_1` into the install, lens correction changes almost
   every pixel, and the engine still matches bit-for-bit. Android packaging
   must ship the Lensfun database. Missing-database warnings should be treated
   as errors in tests.

Step 2d status: complete on the Windows host. The core library, all 93 IOP
plugins, the PNG format, and the host worker build without GTK and match the
desktop build. The only engine-only change to processing output formatting
is watermark's colour string, which is verified identical to GDK's. Not yet
built in engine mode: the remaining image formats, the storage plugins, and
darktable-cli. The host worker does not use them.

### Fixture-scoped module boundary probe

The next probe narrowed the module scope to the 11 operations recorded in the
private fixture history. All 11 operation sources contain both processing
callbacks and UI-related code; a text scan found GTK/widget or dtgtk/Bauhaus
references in 10 of 11 (the exception is `gamma`). The counts below are
occurrences of those identifiers/calls, not unique symbols or a measure of
runtime reachability. They establish that selecting only fixture operations
does not itself produce a GTK-free module set; it still requires separating
optional GUI callbacks from the processing callbacks without changing module
parameter layouts or processing behavior.

| Fixture operation | UI-reference occurrences |
| --- | ---: |
| `rawprepare` | 41 |
| `demosaic` | 120 |
| `colorin` | 26 |
| `colorout` | 18 |
| `gamma` | 0 |
| `temperature` | 240 |
| `highlights` | 76 |
| `channelmixerrgb` | 280 |
| `exposure` | 106 |
| `flip` | 6 |
| `sigmoid` | 48 |

The failed core link also gives a more concrete core-side priority list:
`develop/imageop.c` (368 unresolved UI references), `libs/lib.c` (150),
`control/crawler.c` (134), `common/darktable.h` (57), `control/control.c` (54),
`control/jobs/control_jobs.c` (42), and `common/database.c` (30). Counts are
from the existing failed-link log and are diagnostic, not a complete call
graph. In particular, `common/darktable.h` is not an ordinary removable GUI
translation unit: it embeds GTK widget fields and inline GDK modifier helpers
in a broadly included core header. A viable next experiment must first define
the processing/UI API boundary for shared headers and mixed core functions,
then test a processing-only build of the fixture's modules; merely filtering
module names or omitting GUI-only source files is insufficient.

### Module callback boundary

The pinned module API confirms that processing and GUI callbacks are separate
optional/required entries in the same generated API list: `process` and
`commit_params` are processing callbacks, while `gui_init`, `gui_update`,
`gui_changed`, `gui_cleanup`, and drawing/event handlers are optional GUI
callbacks. `src/common/module_api.h` expands each list entry into a function
pointer in the host module structs, resolves optional symbols with
`g_module_symbol`, and stores `NULL` when absent. The module loader resolves
these entries when opening a plugin, before the GUI-specific `dt_iop_gui_init`
path is reached. Consequently, headless initialization alone does not remove
GTK from the module binaries or their dependency closure.

The first viable module split therefore appears to preserve a single,
consistent processing-module struct layout while compiling GUI implementations
out of engine plugin variants; opaque forward declarations can retain pointer
types without substituting fake GTK APIs. The desktop build must retain the
existing GUI implementation and ABI unchanged. The pinned ABI version is
`DT_MODULE_VERSION 25`, so any new engine-only module ABI or changed struct
layout must be versioned and handled explicitly by its loader; it cannot be
silently mixed with current desktop plugins. This is a source-level design
finding only: no processing-only module variant has been built yet.

Callback separation also cannot assume that a module's GUI-owned state is
irrelevant to rendering. In `exposure.c`, `_process_common_setup` reads cached
deflicker histogram data from `self->gui_data` when available, computes it on
the headless path otherwise, and only dispatches the UI update when a GUI is
attached. A port must preserve that headless fallback and move any processing
state out of UI-only structures where necessary; simply removing
`gui_init`/`gui_cleanup` implementations would risk changing XMP render
behavior. The 2d proof should include this edge case, not just compile a module
whose UI is unused by its processing path.

Configure log: `D:\privat\Programming\droidtable-build\evidence\engine-only-configure.log`.
No worker binary was produced, so no GTK-free runtime or pixel-equivalence claim
is made. The remaining source split needs explicit compile-time boundaries
through shared UI-heavy headers, mixed core implementations, and operation
modules, followed by a separately declared non-UI dependency set. Keep this
prototype isolated; it is not a distributable darktable patch.

## Dependency triage

This is a first classification, not a complete transitive dependency lockfile.
Step 2b's actual host configure/build evidence is recorded in the source-build
runbook and its local evidence directory.

| Group | Components observed in the pinned build | Initial treatment |
| --- | --- | --- |
| Processing and state | GLib/GIO/GThread/GModule, SQLite, Exiv2, libxml2, pugixml, LCMS2, Lensfun, RawSpeed, LibRaw, PNG/JPEG/TIFF, JSON-GLib | Preserve the native paths; establish exact versions and cross-build requirements before pruning. |
| Desktop/UI entanglement | GTK/GDK, Cairo/Pango, librsvg, Potrace, Bauhaus and dtgtk | Keep initially for a host build; determine actual processing/resource uses before separating or dropping anything. |
| Other required build dependencies | curl and build-time code generators | Audit their actual uses and host-versus-target requirements; disabling optional features does not necessarily remove them. **2f:** curl is optional in engine builds and not shipped. |
| Optional features | Lua, map, camera tethering, colord, printing, password backends, MIDI, AI, SDL2, G'MIC, extra image formats | Candidate exclusions for the spike, subject to successful builds and fixture checks. |
| Acceleration | OpenCL and OpenMP | Disable OpenCL initially. Decide OpenMP after host baseline and Android toolchain measurement; CPU-only does not imply single-threaded. **Decided in 2e/2f:** OpenMP on, one shared `libomp.so`; OpenCL off. |

Candidate host-spike switches, all present in the pinned options file:
`USE_OPENCL=OFF`, `USE_LUA=OFF`, `USE_MAP=OFF`, `USE_CAMERA_SUPPORT=OFF`,
`USE_COLORD=OFF`, `BUILD_PRINT=OFF`, `USE_KWALLET=OFF`, `USE_LIBSECRET=OFF`,
`USE_PORTMIDI=OFF`, `USE_AI=OFF`, `USE_SDL2=OFF`, and `USE_GMIC=OFF`.
Keep `USE_LIBRAW=ON`. Step 2b successfully configured and built these switches
with OpenMP retained, and its Canon preview/full-resolution renders matched the
installed baseline exactly. These switches do not remove GTK or guarantee an
identical dependency closure across platforms.

## Proposed Droidtable-owned boundary

This is a project-owned contract, implemented in Step 2c (`native/host`), not an upstream API.
Expose a small C ABI usable by a host test executable and, later, JNI:

| Operation | Required behavior |
| --- | --- |
| Initialize | Explicit private config/cache/temp/resource/plugin paths, CPU-only settings, isolated database, no user library or automatic sidecar writes. Return structured failure; never call `exit`. |
| Open image and sidecar | Import through the native path, load history, and return an opaque image handle plus a compatibility report. Never expose upstream struct layouts to Kotlin. |
| Render to file | Explicit bounds, bit depth, profile/intent, and output location. First implement 16-bit PNG matching the reference runner; direct Android bitmap output comes later. |
| Close image | Release owned image/session resources. Clearly distinguish image lifetime from the process-global engine lifetime. |
| Shutdown | Release global engine resources in a defined order; verify repeated image operations before claiming repeated engine init/shutdown is safe. |

The initial adapter reports status and stage separately. It preflights required
bundled resources (`darktablerc`, white-balance presets, noise profiles, the
RawSpeed camera database, and module directories), verifies PNG module discovery,
and reports decoder status when `dt_image_t.load_status` exposes one. PNG writes
are staged beside the destination and published only after the native exporter
returns success. These checks do not validate every resource's contents or every
operation-specific dependency.

The pinned `dt_imageio_export_with_flags` API returns a boolean and has no
structured error output. A missing full-resolution mipmap can be distinguished
through `load_status`; later pixel-pipeline allocation/processing and PNG writer
failures collapse to the same return value. `dt_print` output is still emitted
by darktable to the process standard streams. Keep capturing those streams for
diagnosis, but do not parse localized messages into a compatibility contract.
The current adapter therefore cannot yet distinguish every required report
category, including module runtime failure from output-writer failure.
A truncated-RAW probe confirmed a decode-stage error, the native
`DT_IMAGEIO_IOERROR` status, and no published PNG.

The audit also found that in-process embedding cannot be called failure-safe:

| Pinned source path | Evidence | Host impact |
| --- | --- | --- |
| `src/common/darktable.c:1016` → `src/common/system_signal_handling.c:183-248` | `dt_init` installs process-wide signal/exception handlers. The Windows handler may show a blocking `MessageBoxW`; POSIX installs a SIGSEGV handler and chains to the prior handler. The handler remains installed after cleanup; upstream exposes no scoped restore operation. | Changes process-global crash handling; no adapter callback or scoped handler lifetime is available. |
| `src/common/mipmap_cache.c:498-500` | A mipmap allocation failure calls `exit(1)`. | Runtime memory pressure can terminate the entire embedding process. |
| `src/common/wb_presets.c:300-302` | Invalid preset resource data calls `exit(1)` during startup. | File-existence preflight does not guarantee valid resource contents or prevent every startup exit. |
| `src/common/database.c:4124-4346` | Headless too-new/out-of-date database and read-only database paths call `exit(1)`. | A fresh private in-memory library and writable private config reduce exposure but do not turn upstream exits into return values. |
| `src/iop/ashift_lsd.c:189-192`, included from `src/iop/ashift.c` | The line-segment detector calls `exit(EXIT_FAILURE)` for allocation and invariant failures while processing. | An accepted history containing `ashift` can terminate the host during rendering. |
| `src/common/darktable.c:1682` | User-directory creation failure calls `exit(EXIT_FAILURE)` inside `if(init_gui)`. | Not reachable through this adapter's `dt_init(..., FALSE, FALSE, NULL)` call, but remains part of the desktop path. |

PDF-specific exits, CLI exits, and build/test tool exits are outside this
adapter's PNG path. The audit also found the `ashift` module's included LSD
helper, which is directly reachable through a supported native history. Other
process-wide changes in headless initialization include locale, program name,
OpenMP settings, and potentially `XDG_DATA_DIRS`. These details make restoring
the host process's prior state an explicit porting task, not a wrapper promise.

The host regression harness now exercises this process boundary: a child loads
a copied resource tree with structurally invalid WB preset JSON and exits with
upstream's status 1; the supervising PowerShell process remains alive and starts
two fresh children that initialize, render, and shut down. A truncated-RAW
fault also returns a structured decoder status. This demonstrates restart and
crash containment on the Windows host, not Android IPC, lifecycle management,
or same-process `dt_init`/`dt_cleanup` reinitialization.

For Android, keep native rendering outside the UI process until a restartable
worker service and its IPC contract are integrated. The host adapter must never
be loaded into the Android UI process as a shared library.

The Step 1d probes show why this is necessary: unknown operations and future
parameter versions can still produce PNGs with CLI exit code 0. An image handle
must not become editable/exportable as a faithful render if required history is
silently omitted. Sidecar writing is outside the first read-only adapter milestone.

Keep caller-owned input/output path strings valid for the documented call
duration; copy them if retained. Define buffer ownership and structured error
lifetimes before JNI. Engine calls run on a dedicated worker, serialized initially.
Cancellation and multi-image concurrency must not be advertised before verified.

## Acceptance gates for the next milestones

### Step 2b: pinned source and host build

The [Windows source-build runbook](desktop-source-build.md) was executed on
2026-10-19 after the user authorized setup and the build. Step 2b is complete for
the supplied Canon fixture: clean pinned source/submodules, unmodified desktop
build/install, and repeatable preview/full-resolution renders with zero pixel
differences from the installed references. Its checklist and evidence paths
record the results. The original acceptance procedure remains below.

1. Acquire a clean source tree at the exact pinned commit and record recursive
   submodule revisions (including decoder sources); do not use the installed DLLs
   as proof that the source was rebuilt.
2. Identify a user-writable Windows host build/toolchain and dependency setup.
   The existing Java/Android SDK does not provide GTK/GLib host development packages.
   Do not require machine-wide changes or admin rights by default.
3. Build the upstream desktop CLI before changing the engine boundary, retaining
   required desktop libraries for this initial baseline.
4. Record compiler, dependency identities, configure flags, source status, build
   logs, and runtime resource/module paths.
5. Render the supplied preview and full-resolution fixture and compare against
   the installed 5.6.2 references with numeric error reporting. Preserve observed
   compiler/build differences; do not silently loosen the comparison policy.

### Step 2c: host engine and worker boundary

The user-approved GPL-3.0-or-later licensing prerequisite, C-ABI adapter, and
host worker are implemented. `tools\Build-HostAdapter.ps1` builds the shared
library, smoke executable, and JSON-GLib worker using an injected CMake hook,
leaving upstream sources unchanged. `tools\Invoke-HostWorker.ps1` supervises
one worker request per process; `tools\Test-HostAdapter.ps1` records private
evidence.

The first slice calls `dt_init`, native image import and `dt_exif_xmp_read`,
then `dt_imageio_export` directly with the native PNG format module. This avoids
the CLI disk-storage callback's private parameter-layout cast. It checks decoded
XMP bytes against imported native database rows before returning an image handle.
Two open/render/close cycles each at preview and full resolution match the
source-built CLI exactly. Two changed explicit-sidecar preview cycles also match
their corresponding CLI reference and differ from the original fixture.
Unknown modules and future versions now return explicit adapter errors.

The source audit and host process-recovery proof are complete. Protocol v1
validates bounded JSON, absolute paths, request IDs, and render dimensions. It
returns structured adapter status/stage/native-code results; the supervisor
captures both native output streams, detects a fatal exit without a response,
and validates request correlation. Timeout cancellation terminates the isolated
worker, discards its staged/published output, and does not automatically replay
the request. The regression harness distinguishes unsupported-history rejection
from a fatal worker exit and verifies a fresh worker after fatal exit and timeout.
The supervised output must also match the source-built CLI exactly. Android
worker service and IPC integration are deferred to Step 2h, after the GTK-free
ARM64 engine is built. Decoder/resource/output failures are classified where
upstream exposes reliable status; later pipeline and PNG-writer failures remain
a generic export error because upstream returns only a boolean.
Masks/instances/custom order and legacy migrations remain explicitly rejected.
Native Lensfun database search warnings appear in captured process logs; the
current fixture does not use lens correction. Same-process reinitialization is
unsupported by design. See `native\host\README.md` for protocol and scope limits.
*Update 2026-10-22:* masks, multiple instances and custom order are now
accepted and verified (see "Masks, instances, and custom order"); legacy
migrations are still rejected. The Lensfun database is now installed and used
by IMG_8136.

Run the same fixture through the in-process adapter, without spawning the CLI.
Demonstrate image open/render/close cycles, explicit failures for the two unsupported
histories, unchanged inputs, and comparison with the source-built CLI.
GTK may still be a linked host dependency at this stage; that is not an Android
port or proof of a GTK-free engine.

### Step 2e: Android native toolchain (2026-10-22)

**Toolchain.** NDK r29 (29.0.14206865) and CMake 3.31.6 are installed in a
user-local SDK root, `D:\privat\Programming\droidtable-build\android-sdk`.
Your existing SDK is untouched, and only its license acceptances were reused.
Target: `arm64-v8a`, minimum API 35 (Android 15), by user decision. The app's
`minSdk` is now 35 and `assembleDebug` still builds.

**Device check.** `tools\Test-AndroidToolchain.ps1` cross-compiles
`native\toolchain-check`: a C++ shared library plus a test executable using
`c++_shared`, exceptions, `std::thread`, and OpenMP. The script:

1. Verifies with `llvm-readelf` that every binary is AArch64 with 16 KB-aligned
   LOAD segments (mandatory for Android 15+ devices with 16 KB pages).
2. Verifies that every needed library ships or is a system library.
3. Runs the program on the device over adb.

On the Fairphone 6 (SM7635, Android 16 / API 36, 4 KB pages, 8 cores) it
passes in three consecutive runs. Evidence is in
`evidence\android-toolchain-check.json`.

**Decision: one shared OpenMP runtime.** darktable's core and ~95 plugins all
use OpenMP. Linking `libomp` statically into each would create several
OpenMP runtimes and thread pools in one process. The engine will instead ship
the NDK's single `libomp.so`, alongside `libc++_shared.so`.
### Step 2f: engine on Android (2026-10-23)

**Dependencies.** vcpkg builds the engine's 50 third-party shared libraries for
`arm64-android-droidtable` (API 35, shared linkage; API 34 since dd.54, see "Minimum Android 14") from
`native/android/vcpkg.json`. The command is `tools\Build-AndroidDeps.ps1`;
it takes about an hour on the first run and is cached afterwards. Host tools
are built with the MSYS2 MinGW-UCRT compiler, so Visual Studio is not needed.

Shared linkage is deliberate: the core and all plugins must share one GLib and
GObject type system. Every library is 16 KB aligned and has an unversioned
soname, so APK packaging needs no renaming.

Overlay ports in `native/android/ports`:

- **potrace:** library only; vcpkg has no port.
- **lensfun:** upstream excludes every ARM target, although its portfile
  already disables SSE.
- **meson:** accept build-host absolute prefixes when cross-compiling from
  Windows. Meson 1.12 rejects `D:/...` under POSIX target rules.
- **glib:** skip gdb auto-load scripts on a Windows build machine.

**Engine.** `tools\Build-AndroidEngine.ps1` configures the engine branch with
the NDK and vcpkg toolchains. It runs CPU-only, with OpenMP through one shared
`libomp.so`, and with optional formats, Lua, AI, and printing off. It builds
`libdarktable.so`, all 93 IOP plugins, the PNG format, and the smoke tool.

Android-specific darktable patches (engine branch):

- curl is optional in engine builds; its only users are AI downloads, Piwigo,
  and the location panel.
- `pthread_setcancelstate` is skipped on bionic, which has no thread
  cancellation.
- Mask helpers that clang reports as unused once GUI code is guarded are
  guarded too.

The host adapter renamed a variable that collided with the `g_stat`/`stat`
macro. All 97 binaries are AArch64 and 16 KB aligned, and their dependency
closure is fully shipped or provided by the system.

**On the Fairphone 6** (SM7635, 8 cores, Android 16).
`tools\Test-AndroidEngine.ps1` pushes a self-contained tree (libraries,
plugins, desktop 5.6.2 resources plus the Lensfun database, fixtures) to
`/data/local/tmp/droidtable`. It renders through the smoke tool, then compares
the result against the x86 desktop darktable-cli:

| Fixture | Preview time / RAM | Full time / RAM | Preview mean / >1 level | Full mean / >1 level |
| --- | --- | --- | --- | --- |
| sample1 (50 MP) | 7.9 s / 1.8 GB | 26.7 s / 2.2 GB | 30.2 / 44 samples | 30.1 / 4 samples |
| IMG_7894 | 35.7 s / 1.4 GB | 43.8 s / 1.4 GB | 0.06 / 0 | 0.05 / 0 |
| IMG_8136 (1 thread) | 14.0 s / 2.3 GB | 19.8 s / 2.3 GB | 1.0 / 33 | 2.2 / 178 |

Errors are in 16-bit steps, where 256 equals one 8-bit output level. Device
results are deterministic across runs.

**Why ARM differs from x86.** The cause was established by cutting sample1's
history short at several points. Up to exposure, the difference stays at
rounding level (5-7% of samples, mean ≤0.07). Adding **sigmoid** raises it to
99% of samples with a mean of 30.

A libm comparison over 2 million inputs shows that bionic and Windows UCRT
differ by 1 ulp for 0.07-0.4% of `powf`/`expf`/`logf` calls. Sigmoid
derives its curve constants from nearly cancelling `powf` differences, which
amplify that ulp. A full `-ffp-contract=off` build produced byte-identical
metrics, so FMA contraction is not a cause.

The largest single-sample errors (IMG_8136 full resolution, up to 13487) are 14
samples in 13 pixels. They sit at gamut-clipping discontinuities, where one
platform clips a channel to 0 and the other does not.

**Tolerance policy.** The acceptance limits in
`compatibility/comparison-policy.json`, enforced by the device test:

- mean and RMSE at most 64;
- at most 0.01% of samples off by more than one 8-bit level;
- at most 0.001% off by more than four levels;
- max error reported only.

**RUNPATH (closed 2026-10-23).** meson records the vcpkg library directory
(`D:/privat/.../android-deps/arm64-android-droidtable/lib`) as RUNPATH in 21
libraries (GLib, cairo, pango, harfbuzz, fontconfig, gdk-pixbuf, librsvg,
json-glib); vcpkg only fixes RUNPATHs on Linux hosts, and MSYS2 has no
patchelf. `tools\android\strip_elf_runpath.py` drops DT_RUNPATH/DT_RPATH from
the dynamic array in place, compacting it and padding with DT_NULL, so no
offsets change; the unreferenced string stays in `.dynstr`. `readelf -d`
differs only by the removed entry. `Build-AndroidDeps.ps1` applies it after
each install and the package check rejects any RUNPATH. Device renders from
the stripped package match the earlier metrics exactly and bionic no longer
logs `unable to normalize "D"`.

**Open for 2h (done 2026-10-24, see "Android module and resource layout" and
"Engine service and JNI boundary").** Package the libraries, plugins, and resources into the APK,
and run the engine in a dedicated `:engine` process.

### Step 2g: darktable fork and engine package (2026-10-23)

The darktable changes are a patch queue of 9 commits on `release-5.6.2`
(157 files, +3796/-57; submodules and `data/` unchanged). The fork, branch,
tag, pinning, packaging and upstream-update process is in
`docs/darktable-fork.md`.

- Local checkout: remote `origin` renamed to `upstream` with pushing disabled;
  branch renamed to `droidtable/5.6.2`; annotated tag `droidtable-5.6.2-dd.1` on
  `9584ac62db`.
- `compatibility/darktable-target.json` has the `engineSource` pin. The fork
  `droidtable/darktable` was created through the GitHub REST API (public,
  master only) and now serves `droidtable/5.6.2`, `droidtable-5.6.2-dd.1` and
  `release-5.6.2`; the pin's status is `published`.
- The guard helpers from Step 2d are in `tools/engine-port`.
- `tools\New-EnginePackage.ps1` checks the checkout against the pin (commit,
  tag, upstream base, clean tree), rebuilds incrementally, and requires the
  embedded version to match: the previous build still said
  `5.6.2+8~gfaba90c9ca-dirty`, the package says `5.6.2+9~g9584ac62db`. It then
  stages the runtime, checks every ELF file (AArch64, 16 KB LOAD alignment,
  NEEDED closure against the package and the API 35 system libraries), and
  writes `manifest.json` with SHA-256 hashes. Result:
  `droidtable-engine-5.6.2-dd.1-arm64-v8a.zip`, 924 files, 72 MB, 149 ELF
  files, none with a RUNPATH.
- `tools\Test-AndroidEngine.ps1 -Package` renders from the package; all three
  fixtures pass the tolerance policy on the Fairphone 6.
- **Binary cache.** A cold dependency build with the vcpkg file cache took
  252 minutes, dominated by the host gettext tools under MSYS autotools. A
  rebuild into an empty install restored all 51 packages in 29 s (1.5 minutes
  in total, including the RUNPATH strip), byte-identical to the cold build.
  Compared with the Step 2f build, only libjpeg, libturbojpeg and libexiv2
  differ (same sizes, embedded build strings); device renders are unchanged.
- **Licenses and source.** The package carries `licenses/` (36 files; 2026-12-11: packages built after the vcpkg triplet rename lacked the 32 dependency copyright files until `New-EnginePackage.ps1` matched the install's `arm64-android-darkdroid` lists again — it now fails when it finds none) and
  `SOURCES.md`. The Droidtable repository is public (github.com/droidtable/Droidtable,
  verified 2026-12-18), so the repo at the packaged commit is the corresponding source;
  a `git archive` of the Droidtable build inputs (`native/`, the build and package
  scripts, `COPYING`) is additionally published next to each package as a pinned
  snapshot. Before distributing an APK, also mirror the dependency source archives.

### Unused dependency libraries removed (2026-10-24)

13 libraries from the vcpkg install are not in the NEEDED closure of
`libdarktable.so`, `libdroidtable_host.so`, the host tools or any of the 94
plugins, and none of their names occurs as a string in a shipped binary (so none
is `dlopen`ed): brotlienc, cairo-gobject, cairo-script-interpreter,
girepository, harfbuzz-gpu/-raster/-subset/-vector, pcre2-16/-32/-posix, spng
and turbojpeg (about 75 MB uncompressed, 49 MB of it `libharfbuzz-subset`). They
are listed in `compatibility/engine-excluded-libraries.json` and skipped by
`New-EnginePackage.ps1` and `Test-AndroidEngine.ps1`. The package check
(136 ELF files, all dependencies resolved) passes, the zip shrinks from 72 MB to
54 MB, and all three fixtures still pass the Fairphone 6 tolerance at preview
size. The published `dd.1` package still contains them; `dd.2` (published 2026-10-24,
https://github.com/droidtable/darktable/releases/tag/droidtable-5.6.2-dd.2) does not; the next package build
drops them.

### Android module and resource layout (2026-10-24, Step 2h)

Decisions and their reasons:

- **Flat libraries, symlinked module tree.** The APK installer extracts only
  `lib/<abi>/*.so` (no subdirectories), and executable code may be loaded only
  from the native library directory, not from app data. darktable finds modules
  by file name (`lib<name>.so` in `plugins/` and `plugins/imageio/format/`).
  So all 94 plugins ship flat in `jniLibs/arm64-v8a`, and `EngineResources`
  builds `modules/plugins/...` as symbolic links to them at run time. The
  native `--moduledir` option is unchanged. The PNG format plugin is renamed
  `libdd_format_png.so` in the APK because `libpng.so` is also the libpng
  dependency; its link keeps the name `libpng.so`.
- **Data files** (`share/darktable`, `share/lensfun`, about 10 MB) are APK assets,
  extracted once per engine package to `noBackupFilesDir/droidtable/engine-<version>-<sha12>/`
  (staged, then moved atomically, `.ready` marker). Older versions and half-finished
  extractions are removed. The directory is derived from the package hash, so a new
  engine package re-extracts, an unchanged one is reused.
- **Private directories** (config, cache, tmp) are created per initialization as
  not-yet-existing paths under `droidtable/runs/<runId>/`, as `dd_host_initialize`
  requires; `cleanupRuns()` removes the leftovers of crashed runs at engine start.
- **Build.** `app/build.gradle` unpacks the engine package given by
  `droidtable.enginePackage` (`local.properties` or `-P`) with `prepareEngine`, and
  `generateEngineLayout` writes `assets/droidtable-engine/layout.json` (module
  list, engine version, package hash). `useLegacyPackaging` keeps the libraries
  extracted on disk. ABI is limited to `arm64-v8a`.
- **Diagnostics.** `EngineStartupException` carries stable codes (`layout-missing`,
  `layout-version`, `abi`, `library-missing`, `resource-missing`,
  `module-link-broken`, `extract-failed`, `run-directory`), each with the action to take.

Verification on the Fairphone 6 (debug probe `EngineSmokeActivity`, process
`:engine`): extraction 381 ms; `System.load` of `libdroidtable_host.so` (pulls in
`libdarktable.so` and its dependencies from the app namespace) and of
`libexposure.so` and the PNG format library through the symlinks in app data both
succeed, so the linker accepts symlinks whose real path is the native library
directory. The 8 JVM unit tests in `EngineResourcesTest` need symbolic links and
are skipped on this Windows machine (no Developer Mode); they run where links
are allowed. The APK with the pruned engine package is 62 MB. Not yet done:
initializing darktable through these directories (next subtasks: JNI shim and
service), stripping native libraries (AGP finds no NDK to strip with).

### Engine service and JNI boundary (2026-10-24, Step 2h)

Contract (`app/src/main/aidl`, protocol version 1 here; version 2 since Step 4d, see the end of this file): `IEngineService.render(RenderRequest,
IEngineCallback)` is oneway; every request gets exactly one `EngineResult`
(`outcome`: success, native-error, startup-error, invalid-request, io-error,
engine-unusable; the client adds worker-died and unavailable). Requests carry
file descriptors (RAW and XMP read-only, PNG output writable) opened by the UI
process, so the engine process needs no URI permissions and never writes the
originals. The worker stages copies privately, opens, renders, always closes and
deletes the staging directory, then streams the PNG to the output descriptor.

Decisions and findings:

- **JNI shim** `native/host/droidtable_jni.c` knows only the C ABI; natives are
  registered in `JNI_OnLoad` (class names are two macros; renamed to `droidtable/engine/...` in Step 3). Only `NativeLibrary` loads it, only in `:engine`. It also forwards
  stdout/stderr to logcat (tag `DroidtableNative`) and logs a backtrace when `exit()`
  is called, which is how the two failures below were found.
- **Signal handlers.** `dt_init` replaces ART's SIGSEGV handler and re-installs
  "preserved" handlers with `signal()`, which drops `SA_SIGINFO|SA_ONSTACK`.
  `dd_host_initialize` now snapshots all `sigaction`s before `dt_init` and restores
  them exactly afterwards (POSIX only).
- **Directories relative to the executable.** The host executable is Android's
  `/system/bin/app_process`; darktable derived `share` and `locale` from it and
  `g_realpath()` called `exit(1)`. Fork commit `904efd61f2` ("android: derive share
  and locale directories from an explicit data directory in the engine build") takes
  them next to `--datadir`; engine tag `droidtable-5.6.2-dd.2`, pin status `local`
  (committed and tagged locally, not yet pushed or published).
- **Stale module links.** Android assigns a new native library directory on every
  install or update. The links are now rebuilt when that directory changes
  (marker `.module-links`); found by `adb install -r` in the test below.
- **One initialization per process.** After a failed `dd_host_initialize` the worker
  answers `native-error`, then ends the process (after 300 ms for the oneway
  callback); the next request starts a fresh one.

Verification on the Fairphone 6 (debug harness `EngineDebugActivity`, files from the
app's external files directory through `SafRequests` with `file://` URIs):
`sample1.cr2` at 2048 px, two consecutive renders in one engine process, output
identical in size and within 6 of 8.4 M samples (1 LSB) of the earlier on-device
render; original hash unchanged; 25 to 29 s per render in the app process versus 8 s
with the shell tool (to be investigated in Step 2i: process priority, thread
count). An unsupported history (`nosuchmodule`) returns `native-error`
status 6 and the engine continues. A corrupted white-balance preset file (valid JSON,
wrong structure: darktable `exit(1)`) returns `worker-died` to the UI, whose process
keeps running; the restarted engine process fails the same way while the data is
damaged, and renders again after the extraction is deleted. JVM tests: `EngineWorkerTest`
(7), `SafRequestsTest` (2) run; `EngineResourcesTest` (9) needs symbolic links and is
skipped on this Windows machine.

Sidecars from another darktable (2027-01-01): when the open is refused with status 6
(unknown module), 7 (module version) or 8 (blend version), `EngineWorker` replaces the
technical message with a user explanation (`storage/SidecarVersions`): "edited with a
newer darktable" when the refused item's version is above the engine's (an unknown module
counts as newer, darktable never drops modules), "older darktable, cannot convert yet" when
below. The outcome stays `native-error` and status/stage are unchanged; the UI shows the
explanation without the outcome prefix (`EngineOutcome.text`). Found on a sidecar written by
a darktable newer than 5.6.2 (blend version 15, demosaic v8, spektrafilm in the order list).
Open for later steps: a request timeout for a hung (not dead) engine, memory
limits, and full-resolution renders. The x86 engine regression for the fork change
is **not confirmed**: `Test-EngineHostAdapter.ps1` failed twice for reasons that look
unrelated (once in the pristine desktop CLI's own repeatability check; once, with
`OMP_NUM_THREADS=1` forced, comparing the supervised worker against a baseline
rendered with default threads). The change only touches directory setup under
`DARKTABLE_ENGINE_ONLY`, and the Android renders stay within 1 LSB of the earlier
ones, but the x86 suite must pass before the pin is pushed and published.

### Step 2i: app-path renders on the device (2026-10-24)

`tools\Test-AndroidApp.ps1` pushes the fixtures with adb into the app's external
files directory and renders through `EngineDebugActivity` -> `EngineClient` -> Binder ->
`:engine` (fresh engine process per render), then compares with desktop darktable-cli
under `comparison-policy.json`. Fairphone 6, run `compatibility\local\android-app\20261024T151102896Z`
(sample1 in an earlier run of the same script). Engine process only; fork `5.6.2-dd.2`:

| Fixture | Size | Time | Peak engine RSS | Mean / max error (16 bit) | Samples above 256 | Result |
| --- | --- | --- | --- | --- | --- | --- |
| sample1 | 2048 px | 27.8 s | 1845 MiB | 30.15 / 358 | 44 | pass |
| sample1 | full | 104.4 s | 2294 MiB | 30.11 / 460 | 4 | pass |
| IMG_7894 | 2048 px | 59.0 s | 1460 MiB | 0.059 / 69 | 0 | pass |
| IMG_7894 | full | 87.3 s | 1462 MiB | 0.051 / 182 | 0 | pass |
| IMG_8136 | 2048 px | 58.5 s | 2358 MiB | 1.00 / 993 | 33 | pass |
| IMG_8136 | full | 67.4 s | 2360 MiB | 2.16 / 13487 | 178 | pass |

The errors equal the 2f shell-tool measurements, so the service path and the
fork change do not alter pixels. The originals' device-side SHA-256 values were unchanged
after every render. Latency is 1.5 to 4 times that of the shell tool
(27 s for sample1 full, 8 s preview): the cause is not yet known (candidates: process
priority and CPU placement of a service process, OpenMP thread count under the app's
limits, first-run page-cache effects). To be investigated before any performance budget.

**Resolved 2026-12-19 (dd.53):** the gap came from the test conditions. The harness ran with the phone locked, which
puts the app and its `:engine` process in the background cgroup (`cpuset:/background`, about one busy core instead of
eight). With the screen on the app path matches the shell tool: sample1 full 25.1 s (shell 26.0 s), IMG_8136 full
18.1 s, IMG_7894 full 42.1 s (shell 43.3 s, 1 thread), sample1 preview 7.1 s (shell 8.6 s). Locked phone: sample1 full
166 s. The times in the table above are therefore screen-off numbers. Run device suites on an unlocked, awake phone.

### Step 2i: peak memory, Windows vs Android (2026-10-24)

Peak memory, Windows vs Android (same engine, same fixtures, one render per process;
Windows: x86 engine build, `droidtable_host_smoke.exe`, 8 logical CPUs, 31.7 GiB RAM,
peak working set polled every 100 ms, measured 2026-10-24 after the harness's recorded
`PeakWorkingSet64` values turned out to be 0, because they were read after exit;
Android: Fairphone 6 app path, `VmHWM` of the `:engine` process):

| Fixture | Size | Windows peak | Android peak | Windows time | Android time (app) |
| --- | --- | --- | --- | --- | --- |
| sample1 | 2048 px | 1772 MiB | 1845 MiB | 17.7 s | 27.8 s |
| sample1 | full | 2036 MiB | 2294 MiB | 27.5 s | 104.4 s |
| IMG_7894 | 2048 px | 1393 MiB | 1460 MiB | 22.6 s | 59.0 s |
| IMG_7894 | full | 1392 MiB | 1462 MiB | 31.9 s | 87.3 s |
| IMG_8136 | 2048 px | 1669 MiB | 2358 MiB | 15.4 s | 58.5 s |
| IMG_8136 | full | 1551 MiB | 2360 MiB | 23.5 s | 67.4 s |

Android peaks are 4 to 13 percent above Windows, except IMG_8136 (about 0.7 to 0.8 GiB
more; not yet explained, possibly allocator behaviour or the thread count in the lens and
denoise modules). Memory is dominated by decode and the pipeline, not by output size,
on both platforms. The time columns include process start; the Android latency gap is tracked in Step 6.

Memory guard (B1, 2026-12-22): `EngineClient` refuses a request with outcome `low-memory` when
`availMem - threshold + engine VmRSS` is below 2.7 GB (the 2.36 GiB maximum above plus about 6 percent).
Since 2026-12-28 the user can switch it to a soft limit (Settings > "Memory limit": run and warn once per low-memory
episode), and requests without the pixel pipeline skip it: the embedded preview and sidecar writes. A sidecar write
only imports the RAW and writes XMP; creating the default sidecar of IMG_8136 peaked at 299,404 kB VmHWM (0.29 GiB) in
a fresh engine process on the Fairphone 6.

### Step 2i: failures and repeated lifecycles (2026-10-24)

`tools\Test-AndroidResilience.ps1` (Fairphone 6, app path, preview 1024 px, last run
`compatibility\local\android-resilience\20261024T163217018Z`). Each part runs in one
engine process, which logs RSS, peak, descriptors and threads after every request.

- **Failure cases.** Ten jobs in one process; every one gives the expected explicit
  result and the engine survives: missing module in the history (status 6), future
  module version (7), truncated / garbage / empty XMP (5), truncated and garbage
  RAW (13, stage decode, darktable load status 3), unwritable output (`io-error`).
  The render before and after the failures is bit-identical, descriptors stay at 105,
  threads at 18, no staging directory is left, the originals are unchanged. Rejections
  after XMP validation cost about 0.5 s, decoder rejections about 0.1 s.
- **Ten repeated cycles.** Latency 22 to 23 s per cycle (first 26 to 31 s), resident memory 160 MiB,
  peak 1.83 GiB, 105 descriptors, 18 threads: all flat. First and last output identical.
- **Different images alternating** (sample1, IMG_7894, IMG_8136, twice): each image
  renders identically the second time (IMG_8136 within 1 LSB on about 5,000
  samples: its known thread dependence); outputs differ per image.

Bug found and fixed (host, not the fork): the first cycle test grew resident memory by
a constant 100 MiB per render (RSS 361 to 1165 MiB, peak 1.9 to 2.7 GiB over 10 cycles).
`dt_image_remove` clears only the thumbnail mip levels; the full RAW buffer
(`DT_MIPMAP_FULL`) and the float preview buffer (`DT_MIPMAP_F`) stay in darktable's
cache, which is bounded only by entry count (tens of entries, so gigabytes on a phone),
and cached ids could be reused by a later image. `dd_host_close` now evicts both with
`dt_mipmap_cache_evict_at_size`. Without it a long editing session would be killed by
Android's low-memory killer.

Testing note: after a large adb push or an install, `logcat -c` can take effect late and
swallow the first job's lines; the script therefore reads logcat from a device timestamp.

### Step 2i: process death, timeout, size (2026-10-24)

`tools\Test-AndroidDeath.ps1` (run `compatibility\local\android-death\20261024T173750778Z`).
A debug-only `FileFaultInjector` ends the engine process at a named stage (initialize, stage,
open, render, deliver) by SIGKILL, `exit(1)` or a hang; each case is followed by a normal
render. All 8 scenarios plus a real darktable `exit(1)` during native initialization (broken
white-balance presets) pass: the request fails at once with `worker-died` and the reason from
`getHistoricalProcessExitReasons` ("killed by signal 9", "exited by itself with status 1"),
the UI process keeps its pid, the next request runs in a new engine process, no staging
directory is left. A hung engine gives `timeout` after the per-request limit (default 5
minutes, client-side) and the client kills that engine process. The fault hook is only
active when the app is debuggable.

Output probe: a read-only output descriptor is rejected in 7 ms.

Size: native libraries are stripped at packaging (167 MB to 26 MB; debug symbols stay in the
build tree): engine zip 14 MB, debug APK 17.4 MB, 45 MB in `/data/app`, 15.6 MB extracted share
data. The stripped build renders as before (sample1 preview 28.6 s, full 82.6 s, same errors).
Fork commit `904efd61f2` and tag `droidtable-5.6.2-dd.2` were pushed to the fork after
`Test-EngineHostAdapter.ps1` passed bit-exact on the final host code (x86 engine vs desktop,
after rebuilding the host targets, which the earlier failed runs had not covered).

### Step 3: Kotlin Android shell (2026-10-24)

The Java starter is replaced by Kotlin and Jetpack Compose (BOM 2025.04.01, Material 3, dark
theme, Kotlin Compose compiler plugin 2.1.20; Gradle scripts stay Groovy).

- **Identity.** Kotlin package and namespace `droidtable`, application ID `droidtable.app`
  (a single-segment ID is invalid on Android; chosen with the owner). The sources moved from
  `com/michaeljakubec/droidtable` to `droidtable`; the JNI class macros in `droidtable_jni.c`
  and the `tools\Test-Android*.ps1` scripts (package, `droidtable.engine.EngineDebugActivity`)
  follow. The JNI shim is part of the engine package, so the package was rebuilt locally
  (`tools\New-EnginePackage.ps1 -OutputDirectory ...engine-stage\jni-rename`); the zip published
  for `dd.2` still carries the old class names and must be re-uploaded before the app can be
  built from it. The fork commit and tag are unchanged.
- **UI.** `MainActivity` hosts `droidtable.ui.PreviewScreen`, driven by `PreviewViewModel`:
  system pickers (`OpenDocument`) for RAW and XMP, persistable read grants, **Render preview**
  (2048 px), **Render full** (`maxDimension` 0 = full size) and **Cancel**. The picture is
  decoded for display with `inSampleSize` up to 4096 px; the engine output file keeps every
  pixel. The preview file is `cacheDir/preview.png`, replaced per render and deleted with the
  view model.
- **Process model unchanged.** The UI process loads no native code and sees only
  `RenderRequest`/`EngineResult`. `SafRequests` opens descriptors in the UI process; no staging
  copy is needed. Rendering runs on `Dispatchers.IO`.
- **Cancellation.** `EngineClient.cancel(requestId)` completes the request with the new outcome
  `cancelled` and ends the engine process (a native render cannot be interrupted); the next request
  starts a new engine. Cancelling the coroutine does the same.
- **Verification (Fairphone 6).** `Test-AndroidApp.ps1 -Modes preview` after the rename: all 3 fixtures
  pass (sample1 30 s, mean 30.2; IMG_7894 63 s, mean 0.06; IMG_8136 51 s, mean 1.0; originals
  unchanged). By hand through the UI: picker, preview, cancel (UI process survives), rotation during a
  render (state kept, preview 1366 x 2048 px after 50 s), full render of IMG_7894 (2009 x 3011 px, 58 s).
  Not automated: there are no Compose UI tests yet.

`EngineDebugActivity` and `FileFaultInjector` are test tools and stay out of release builds.
Open performance and memory items are in `ROADMAP.md`, Step 6. Next is Step 4 (sidecar round-tripping).

## Pinned source references

All links below use the exact audited revision, not a moving branch:

- [CLI initialization/import/export/cleanup](https://github.com/darktable-org/darktable/blob/20891f6c6fa7be995e5bf9dff9d1ee5062051773/src/cli/main.c)
- [CLI build target](https://github.com/darktable-org/darktable/blob/20891f6c6fa7be995e5bf9dff9d1ee5062051773/src/cli/CMakeLists.txt)
- [Core initialization and cleanup](https://github.com/darktable-org/darktable/blob/20891f6c6fa7be995e5bf9dff9d1ee5062051773/src/common/darktable.c#L997)
- [Global context and lifecycle declarations](https://github.com/darktable-org/darktable/blob/20891f6c6fa7be995e5bf9dff9d1ee5062051773/src/common/darktable.h#L509)
- [Core dependencies and target](https://github.com/darktable-org/darktable/blob/20891f6c6fa7be995e5bf9dff9d1ee5062051773/src/CMakeLists.txt#L309)
- [Feature options](https://github.com/darktable-org/darktable/blob/20891f6c6fa7be995e5bf9dff9d1ee5062051773/DefineOptions.cmake)
- [Disk storage export](https://github.com/darktable-org/darktable/blob/20891f6c6fa7be995e5bf9dff9d1ee5062051773/src/imageio/storage/disk.c#L529)
- [Native export pipeline](https://github.com/darktable-org/darktable/blob/20891f6c6fa7be995e5bf9dff9d1ee5062051773/src/imageio/imageio.c#L1043)
- [Module build and introspection](https://github.com/darktable-org/darktable/blob/20891f6c6fa7be995e5bf9dff9d1ee5062051773/src/iop/CMakeLists.txt)
- [Module discovery](https://github.com/darktable-org/darktable/blob/20891f6c6fa7be995e5bf9dff9d1ee5062051773/src/common/module.c)
- [Module ABI validation](https://github.com/darktable-org/darktable/blob/20891f6c6fa7be995e5bf9dff9d1ee5062051773/src/common/module_api.h#L39)
- [Processing-module GTK header dependency](https://github.com/darktable-org/darktable/blob/20891f6c6fa7be995e5bf9dff9d1ee5062051773/src/develop/imageop.h)
- [Module loading and parameter migrations](https://github.com/darktable-org/darktable/blob/20891f6c6fa7be995e5bf9dff9d1ee5062051773/src/develop/imageop.c#L305)
- [Exposure processing and GUI implementation](https://github.com/darktable-org/darktable/blob/20891f6c6fa7be995e5bf9dff9d1ee5062051773/src/iop/exposure.c)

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

## Step 4d: edits and sidecar writes over Binder (2026-10-26)

Protocol version 2 (client and engine ship in one APK, no negotiation):

- `EngineEdit { operation, priority, params }` is the complete native parameter blob of one existing
  module instance (`exposure` v7 or `bilat` v3). `RenderRequest.edits` applies it before rendering.
- `SidecarRequest` + `IEngineService.writeSidecar` (oneway, same callback and death semantics as
  `render`): the engine stages the RAW and the opened sidecar privately, calls
  `dd_host_set_module_params` and `dd_host_write_sidecar`, and streams the candidate into the output
  descriptor, a private staging file of the UI process. The original sidecar is never opened for
  writing by the engine. Outcome `no-changes` = the edit equals the opened params
  (`DD_NO_CHANGES`); a render with an unchanged edit simply renders the opened history.
- `EngineProtocol.MAX_EDITS = 1`, `MAX_PARAMS_BYTES = 4096`, operations `exposure` and `bilat`; the worker
  rejects anything else as `invalid-request` before touching the engine.
- JNI additions in `droidtable_jni.c`: `setModuleParams(handle, operation, priority, byte[])` and
  `writeSidecar(handle, path)`. `tools\Build-AndroidEngine.ps1` compiles them (ninja exit 0) and the
  rebuilt `libdroidtable_jni.so` contains the registered names and signatures. Verified on the device (see below).

Why the engine keeps no edit state: `dd_host_open` imports into an in-memory library and every request
re-opens, so each request is `open -> edit -> render|write -> close`. The UI process owns the
replayable edit list (`EditSession`), which makes engine death, timeout and cancellation harmless:
nothing is lost, nothing half-written exists in the user's folder.

The package: the darktable queue is unchanged by Step 4d, but the Droidtable host adapter in the package
changed, so it is engine revision `5.6.2-dd.3`: annotated tag `droidtable-5.6.2-dd.3` on the same fork
commit as `dd.2` (`904efd61f2`), pushed to the fork; `compatibility/darktable-target.json` pins it;
`tools\New-EnginePackage.ps1` built `droidtable-engine-5.6.2-dd.3-arm64-v8a.zip` (949 files, 14 MB, 137 ELF
files checked); `local.properties` points the APK build at it. The GitHub pre-release
(`Publish-EnginePackage.ps1`) was published on 2026-10-26 after a clean rebuild from the final commit. The published `dd.2`
asset cannot be used with the current app anyway (it predates the Step 3 class rename).

### Device verification of edit and save (2026-10-26)

`tools\Test-AndroidEdit.ps1` drives `EngineDebugActivity` jobs (`exposure=DELTA`, `save`) through the real
Binder path on the Fairphone 6: plain render, edit preview, save, repeated no-op save, reload of the saved
XMP, in one engine process on a private copy of the fixture XMP. 13 checks per fixture passed for
sample1, IMG_7894 (masks) and IMG_8136 (110 masks, 1 thread): edit changes pixels; save publishes; the
Python oracle (`compare_xmp_semantics.py --edit-operation exposure`) accepts the pulled XMP as the original
plus one edit; no backup file remains; RAW and fixtures unchanged; no-op save writes nothing; the saved
XMP renders pixel-identically to the edit preview (0 changed samples on sample1).

Finding: the first on-device save was refused with "Native candidate changes unapproved XMP state".
Locating the difference (the native check now logs the offset and sizes) showed `xmpMM:DerivedFrom` =
`image.cr2` instead of `sample1.cr2`: the worker had staged the RAW as `image.<ext>`. Fix: the worker stages
under the real name (`rawName`; unsafe or inconsistent names fall back to `image.<ext>`), and
`DerivedFrom` is the single value that follows the RAW's name in the expected model (desktop darktable
rewrites it the same way after a rename). The fail-closed behavior worked as designed: the sidecar was never
touched. Before the fix, with the old libraries, the same run also showed that a missing JNI method is
reported as `FAILED_UNTOUCHED` without harming the engine process.

### Step 4e: verification (2026-10-26)

Phone results are in `ROADMAP.md` (4e completion) and `docs/test-coverage.md`. In short: no-op saves write nothing,
the desktop reload of a phone-saved XMP matches the phone preview within the Android tolerance on all three
fixtures, and the four failure injections (engine killed mid-save, conflict, provider write failure, unsupported
history) leave the original intact with a backup whenever a write was attempted. Operational note: the device must
be unlocked; a secure keyguard makes Android destroy the harness activity, which the client reports as `unavailable`.

## Darkroom edit allowlist: white balance and color calibration (2026-10-30)

The host adapter's edit allowlist (`droidtable_host.c`) and `EngineProtocol.EDITABLE_OPERATIONS` now hold
`exposure`, `bilat`, `sharpen`, `temperature` (v4, 20 bytes) and `channelmixerrgb` (v3, 160 bytes); capability bits
`1<<3` (white balance) and `1<<4` (color calibration). `EngineProtocol.MAX_EDITS` is 5, so one save can carry an edit to
every Darkroom module. The engine applies complete params blobs only; no darktable code changed. Both modules have
image-dependent defaults, so they are edited only when the history already contains them (`defaultParams` is null).
The dependency rule (only one module sets the white balance) lives in the UI (`ColorCalibration`, `DarkroomModel`):
the engine accepts a white balance edit with the CAT active, the Darkroom does not offer one. Proof:
`tools\Test-HostWhiteBalanceCalibration.ps1` (oracle, pixel change, desktop reload pixel-identical on all three
fixtures); see `docs/test-coverage.md`. The local package stays `5.6.2-dd.5` (not published).

## Incremental preview (2026-10-30)

`dd_host_render_preview` keeps a persistent pixelpipe per open image with an on-demand cache, so an edit reprocesses only from the first changed module (darktable's own cache invalidation by piece hash). Previews follow the non-HQ export path and match `darktable-cli --hq false` pixel for pixel; `dd_host_render` stays HQ. Design, proof and timings: `native/host/README.md` (section "Incremental preview").

## Image export, protocol 3 (2026-10-30)

`IEngineService.exportImage(ExportRequest)` (protocol 3; `EngineResult.outputName` added) exports the RAW with its
saved sidecar through `dd_host_export` into a file in the app's cache; the app then copies it into the photo folder
through SAF (`SafExportWriter`: creates the subfolders of the expanded name and applies the conflict mode). Request limits (`EngineProtocol`): formats `jpeg png tiff pdf ppm pfm`, at most 16 format settings of at
most 128 bytes, pattern at most 1024 bytes, sizes up to 32768 x 100. "Overwrite if changed" compares the existing
file's mtime with the sidecar's mtime (else the RAW's), an approximation of darktable's change timestamp in its library.
The export reflects the saved sidecar only; unsaved Darkroom edits are not exported. Host API and proof:
`native/host/README.md` (section "Image export").

## Workflow preference, protocol 4 (2026-10-30)

Every request (`RenderRequest`, `SidecarRequest`, `ExportRequest`) carries `workflow`, one of the five values of
darktable's `plugins/darkroom/workflow` (`EngineProtocol.WORKFLOWS`). It matters for photos without a sidecar (default
history and module order) and for the defaults of modules missing from a history, so it is sent every time. The worker
calls `dd_host_set_workflow` before an open only when the value differs from the last one set (the engine's darktablerc
is private per run, so the first open always sets it); a different workflow reopens the preview session, and a failed
set opens nothing. The app's setting (`droidtable.settings.Workflow`, Lighttable > Settings) defaults to darktable's
default, sigmoid. Engine package `dd.7`; host API and proof: `native/host/README.md` (section "Workflow preference").

## Color balance rgb controls (2026-10-31)

The existing opaque-parameter edit path also accepts `colorbalancergb` v5 (132 bytes: 32 float32 values followed by
the int32 saturation formula). The module's processing code is unchanged. `EngineProtocol.MAX_EDITS` is now 6, so
all six controlled modules can be edited together; no wire-layout change or protocol bump is needed.
Package revision dd.8 changes the adapter's edit allowlist/capability report only and retains fork commit
`47407f5804`. The safe-save validator recognizes the two exact native defaults for a new RGB module: display RGB
(colorspace 3), or scene RGB (colorspace 4, Jz/Cz boost factors -6.64385619). It still rejects any other blend/mask
change. Existing module blending is copied unchanged from its last history item.
`droidtable-engine-5.6.2-dd.8-arm64-v8a.zip` was built from Droidtable commit `8382353` (954 files, 142 ELF files;
SHA-256 `4f7c0a1ba280e58370ca7e158db6e96e95eb5ad70720759e9ddc590c1a0d69c7`), installed in the APK and
verified through the phone's automatic preview and safe-save UI. The archive remains local; the source tag is
on the existing fork remote.

`ModuleLayouts.COLOR_BALANCE_RGB` follows darktable 5.6.2's `colorbalancergb.c` struct and `gui_init`: **master**
contains hue shift, vibrance, contrast, chroma, saturation and brilliance grading; **4 ways** contains global offset,
shadows lift, highlights gain and midtone power (luminance/hue/chroma); **masks** contains the saturation formula,
luminance fall-offs, mask middle-gray fulcrum, white fulcrum and contrast gray fulcrum. Percent display is a factor
of 100, not a change to the stored values. Sliders use desktop soft ranges; tapping a value opens validated numeric
entry over its full hard range. Tabs are presentation state and do not cause edits or preview requests.

Absent base instances use the introspected neutral defaults (fall-offs 1, gray fulcrums 0.1845, UCS formula) with the
existing first-edit enable path. Existing v5 instances, including disabled ones, retain all parameters and native
blend state; other versions/sizes remain explicitly unavailable. The masks tab configures the module's internal
luminance weighting, not drawn/parametric blending masks. The two fulcrums' region-pick auto is implemented
(dd.16, below); the luminance graph and checkerboard mask-preview controls are not implemented; they need
separate preview/picker support and are not image-processing parameters.

## Orientation controls (dd.9, 2026-10-31)

`flip` v2 is 4 bytes: darktable's `dt_image_orientation_t` (-1 autodetect, 0 none, bit 1 flip vertically, bit 2 flip
horizontally, bit 4 transpose; -1 follows the photo). The darkroom shows five action buttons (rotate CCW/CW, flip
horizontally/vertically, Auto; drawables `ic_orient_*`) that apply darktable's own rotate/flip arithmetic
(`ImageOrientation`, copied from flip.c) to the current state, so 180° and "no rotation" need no button of their own.
A state that is still Auto is first resolved from the RAW's EXIF orientation tag (`ImageOrientation.fromExif`, the
table of `dt_image_orientation_to_flip_bits`; read by `EmbeddedPreview.rawOrientation` for TIFF-based RAWs): EXIF 1 -> 0
and EXIF 8 -> 6 render pixel-identical to Auto on the Canon CR2 fixtures. If the tag cannot be read, rotate/flip stay
disabled while Auto is set. The module edits only an existing flip item (no default params:
`ModuleLayouts.defaultParams("flip")` is `null`) and saves like any module. Engine package dd.9
(`droidtable-engine-5.6.2-dd.9-arm64-v8a.zip`, sha256 `bc933ed0f21bfcf396732ab86c4dc69d9af345dbfc83391c54d25d9548b6e019`);
protocol 4, `MAX_EDITS` 7. Enum parameters of the other modules are dropdown menus.

## Crop (dd.10, 2026-11-03)

`crop` v3 is 24 bytes: left, top, right, bottom as 0..1 fractions of crop's (already rotated) input, then
`ratio_n`, `ratio_d` (0/0 freehand, 1/0 original image, negative `ratio_d` = portrait). The ratio only drives the
GUI; the pipeline uses the box, so the app computes boxes that honor the ratio (`CropGeometry`, desktop's
`_aspect_apply`, minimum size and clamping). Crop is absent from a default history and is appended with darktable's
default params and blend (`0,0,1,1,-1,-1`; same for RAW and JPEG, both workflows). The card has the aspect dropdown,
a portrait/landscape toggle, four margin sliders and "Edit crop"; the full-screen editor shows the uncropped image
(the current preview when uncropped, otherwise one extra render with crop left out), a darkened outside, a
rule-of-thirds grid and eight handles; ✓ commits one crop edit and switches crop on, ✕ / Back changes nothing. A
rotate/flip moves an existing crop like `_crop_handle_flip`. Crop is editable once the uncropped frame's aspect is
known from a rendered preview. Engine package dd.10 (`droidtable-engine-5.6.2-dd.10-arm64-v8a.zip`, sha256
`3dcd1fdaa2ddb882194ea7e86b5280e6f1505ad8993fd784a2cba9c3ca1a5362`; adapter capability bit 7, fork unchanged).

## Highlight reconstruction (dd.11, 2026-11-03)

`highlights` v4 is 48 bytes: `mode` (int), `blendL`/`blendC` (unused, 1 and 0), `strength`, `clip`, `noise_level`,
`iterations` (int), `scales` (int), `candidating`, `combine`, `recovery` (int), `solid_color`. Desktop defaults
(dumped): RAW `mode` 5 (inpaint opposed), on by default; non-raw `mode` 0 (clip), off; all other values are equal
(clip 1, iterations 30, scales 6, candidating 0.4, combine 2). The default blend is darktable's default with the RAW
blend colorspace, in both workflows. The card shows the method dropdown and the clipping threshold, plus the
controls desktop's `gui_changed` shows per method (segmentation: combine, candidating, rebuild; strength and noise
once rebuild is on; guided laplacians: noise, iterations, flat color, diameter). Non-raw images offer only clip,
because `commit_params` forces clip for them, and get a new instance; RAWs edit their existing instance; `.raf`
files hide guided laplacians (X-Trans). `MAX_EDITS` is 9. Engine package dd.11
(`droidtable-engine-5.6.2-dd.11-arm64-v8a.zip`, sha256
`ca6a1529a86837026d921efb661efb751e3f4a2b8d5ebd3855b58690f8001ce9`; adapter capability bit 8, fork unchanged).

## Rotate and perspective (dd.12, rotation 2026-11-05, perspective 2026-11-22)

The app implements the whole desktop GUI: rotation, automatic cropping, the "manual perspective" sliders
(`lensshift_v`/`lensshift_h`, `shear`, the lens model with focal length, crop factor and aspect adjust), the
structure tools (drawn lines, perspective rectangle, automatic LSD line detection) and the fit buttons. Fits and
structure live in the app (`AshiftFit`, `AshiftLineDetector`, `PerspectiveEditor`); the engine only renders the params.

`ashift` v5 is 892 bytes: `rotation`, `lensshift_v`, `lensshift_h`, `shear`, `f_length`, `crop_factor`,
`orthocorr`, `aspect` (floats), `mode` and `cropmode` (ints), the crop margins `cl`, `cr`, `ct`, `cb`, then line and
structure data the app leaves zero. Defaults: everything 0 except f_length 28, crop factor 1, orthocorr 100, aspect 1,
cropmode 1 (largest area), cl/ct 0 and cr/cb 1; desktop never enables the module by default, so every image gets a new
instance, with no blending (like crop). The margins are not computed by processing: desktop's GUI fits them
(`do_crop`) and stores them in the params. The app ports that fit (`AshiftGeometry`: `_homography`, `crop_fitness`,
the simplex) and checks it against golden values from desktop's C code; the input aspect is learned from rendered
previews. The full-screen editor draws a straightening line like desktop's right drag. The perspective fit
(`nmsfit`/`model_fitness` with the same simplex) is golden-tested against desktop's C; the automatic structure is a
Kotlin LSD port run on the editor's display-referred image (desktop uses its linear preview buffer), so detected lines
may differ slightly while the fit on given lines is desktop's. Drawn lines are not saved to `last_drawn_lines` /
`last_quad_lines` (desktop stores absolute preview-pipe coordinates there); the app leaves those bytes unchanged.
Engine package dd.12
(`droidtable-engine-5.6.2-dd.12-arm64-v8a.zip`, sha256
`924ea7798eafab032dd2b9ff6b7c7a5ada6eb58672ce087a9bff85d6c4e50fb8`; adapter capability bit 9, fork unchanged).

## Lens correction (dd.13, 2026-11-12)

`lens` v10 is 356 bytes (introspected from `src/iop/lens.cc` `dt_iop_lens_params_t`, little-endian): the int enums
`method` (0 embedded metadata, 1 Lensfun, 2 only manual vignette), `modify_flags` (a corrections bitmask: TCA 1,
vignetting 2, distortion 4), `inverse`, `target_geom`, `md_version`; the floats `scale`, `crop`, `focal`, `aperture`,
`distance`, `tca_r`, `tca_b`, the embedded-metadata fine-tunes `cor_dist_ft`/`cor_vig_ft`/`cor_ca_r_ft`/`cor_ca_b_ft`,
`scale_md_v1`, `scale_md`, and the vignette trio `v_strength`/`v_radius`/`v_steepness`; the gboolean `tca_override`,
`has_been_set`; and the fixed 128-byte strings `camera`@36 and `lens`@164. The layout was verified against the
decoded lens item of `docs/IMG_8136.CR2.xmp` (Lensfun method, Canon EOS M5, EF-M 15-45mm). The app edits the
desktop's GUI controls (per-method visibility follows `gui_changed`: Lensfun controls in Lensfun mode, the
fine-tunes in embedded-metadata mode, the TCA sliders only with the override on, the corrections dropdown never in
only-vignette mode, the manual vignette always) and shows camera/lens read-only; the first edit sets `has_been_set`
so desktop's `gui_update` keeps the params instead of re-running the EXIF/Lensfun autodetection. Lens has no blending
support (`IOP_FLAGS_SUPPORTS_BLENDING` is not set), so its default blend colorspace is none (0), as the fixture's
blendop shows. On a RAW without a lens instance the module stays locked (the defaults are camera-dependent); a
non-raw image gets a new instance with neutral Lensfun-method defaults. The adapter allow-list and capability bit
10 were added without a fork change. Engine package dd.13
(`droidtable-engine-5.6.2-dd.13-arm64-v8a.zip`, sha256
`df941aeb8dfe205949e96ebf6dc04c49d926fb022706d7e98ba23f41bd3bea93`; tag `droidtable-5.6.2-dd.13` at the same fork
commit `47407f5804`, pre-release
https://github.com/droidtable/darktable/releases/tag/droidtable-5.6.2-dd.13). Host proof
`tools\Test-HostLens.ps1` passed on IMG_8136.CR2 with its sidecar in sigmoid and legacy
(`compatibility\local\host-lens\20261109T113216377Z`, `...20261109T123736962Z-legacy`): the script edits the
existing lens instance through scale, TCA override, manual vignette and the only-vignette method; every candidate
passes the XMP oracle, every preview changes and is pixel-identical to desktop reloading the candidate, and so is
the HQ render.

## Lens correction defaults from the engine (dd.14, 2026-11-09)

A RAW whose sidecar has no lens instance can now get one with the photo's real defaults instead of staying
locked: the new adapter call `dd_host_lens_defaults` runs the lens module's `reload_defaults` for the open
image — EXIF values plus the Lensfun database search — and returns the v10 `default_params` (356 bytes) and a
`found` flag (embedded metadata, or a database match for the camera+lens pair; the match itself is a small C++
shim `droidtable_lens_db.cc`, because Lensfun is a C++ API). The engine side exposes it as the `sessionInfo`
binder request (protocol version 5) with `EngineResult.lensFound`/`lensParams`; the app asks once when the
lens module is switched on and the history lacks it, uses the returned params as the new instance's baseline,
and leaves the module disabled when nothing is found. Engine package dd.14
(`droidtable-engine-5.6.2-dd.14-arm64-v8a.zip`, sha256
`78910676cd0bec160da074bf319a3fc62fe65cf5756ec6b7fb32c151f3511354`; tag `droidtable-5.6.2-dd.14` at the same fork
commit `47407f5804`, pre-release
https://github.com/droidtable/darktable/releases/tag/droidtable-5.6.2-dd.14). Host proof:
`droidtable-build/evidence/dd14-lens-defaults-probe.log` (found=1 with the right camera/lens/focal for
IMG_7894.CR2 and IMG_8136.CR2; the candidate sidecar's lens item is byte-identical to desktop's autodetected
one). JVM: `EngineWorkerTest.sessionInfoAnswersWithTheLensDefaultsOfTheOpenSession`,
`LensPanelTest.engineLensDefaultsLetARawWithoutAnInstanceAddTheModule` (513 tests pass).

## Exposure auto from a picked region (dd.15, 2026-11-09)

The exposure card's "Auto exposure" opens a region editor over the preview (like the crop editor; the
view-to-image mapping is `ExposureAutoGeometry`, JVM-tested). OK sends the box through the `sessionInfo`
request (protocol version 5, `InfoRequest.pickBox`/`targetLightness`) to `dd_host_exposure_auto`, which
reproduces desktop's spot-CORRECT math: box mapped through the distort transforms to the exposure module's
pipe input, one pipe run with the exposure module and later modules disabled (so the output is exactly the
exposure input), mean RGB over the box, XYZ via the pipe input profile, `EV = log2(Y_target / Y_picked)` plus
the bias compensations; the EV is applied through the normal edit path (`DarkroomModel.set("exposure", …)`).
The GUI picker cannot be used headless (`darktable.lib` is NULL in engine-only builds), hence the direct
sampling. Engine package dd.15 (`droidtable-engine-5.6.2-dd.15-arm64-v8a.zip`, sha256
`b3808132efa7c15e288d65a98b4f814703860c91bd5a852b99cfcc53dada7953`; tag `droidtable-5.6.2-dd.15` at the same fork
commit `47407f5804`, pre-release
https://github.com/droidtable/darktable/releases/tag/droidtable-5.6.2-dd.15). Proof: `droidtable-build/evidence/dd15-exposure-auto-proof/` — IMG_8136.CR2 box
0.4,0.4,0.6,0.6 → ev=-0.459722; the resulting edit passes the XMP oracle, changes the preview (1.7M samples),
and the desktop reload of the candidate is pixel-identical to the engine preview. JVM: 519 tests pass
(`ExposureAutoGeometryTest`, `EngineWorkerTest.sessionInfoWithAPickBoxAnswersWithTheAutoExposure`).

## Color balance rgb fulcrum auto from a picked region (dd.16, 2026-11-10)

The color balance rgb card's mask section gets the same pipette "auto" button as the exposure card on **White
fulcrum (EV)** and **Contrast gray fulcrum (%)** — same icon (`ic_pipette`), same position next to the value —
and it opens the same region editor (now `AutoPickEditorScreen`, over `DarkroomViewModel.autoPick`). OK sends
the box with a pick target (protocol version 6: `InfoRequest.pickBox`/`pickTarget`, result
`EngineResult.autoValue` instead of `autoExposure`) to the new `dd_host_color_balance_auto`, which samples the
region at the colorbalancergb module's pipe input with the pick-box code shared with `dd_host_exposure_auto`
(box mapped through the distort transforms, one pipe run with the module and later modules disabled, mean RGB
over the box, XYZ via the pipe input profile) and returns `log2(Y)` for the white fulcrum (the picked region
becomes the white point 2^EV) or `Y / 2^white_fulcrum` (the module's current white fulcrum, a 0..1 fraction) for
the contrast gray fulcrum. The value applies through the normal edit path
(`DarkroomModel.set(fieldId, …)`, so range clamping is unchanged). Engine package dd.16
(`droidtable-engine-5.6.2-dd.16-arm64-v8a.zip`, sha256
`d653408d31f17b9f0d950018310f11fe21314b49f2a0b8ca7ec5506391ee8dca`; tag `droidtable-5.6.2-dd.16` at the same fork
commit `47407f5804`, pre-release
https://github.com/droidtable/darktable/releases/tag/droidtable-5.6.2-dd.16). Proof:
`droidtable-build/evidence/dd16-color-balance-auto-probe.log` — IMG_8136.CR2 box 0.4,0.4,0.6,0.6 → exposure auto
still ev=-0.459722 (refactor regression check), white fulcrum -1.981039 EV, gray fulcrum 0.253307
(= 2^-1.981039 at white fulcrum 0), invalid fulcrum/box rejected; on device with the dd.16 package:
`evidence/dd16-android-engine-test3.log` (smoke tool) and `evidence/dd16-android-app-test.log` (real app path),
all three fixtures tolerance=PASS. JVM: 520 tests, 0 failures
(`EngineWorkerTest.sessionInfoWithAPickBoxAnswersWithTheColorBalanceFulcrums`).

## Vignette module (dd.17, 2026-11-10)

The darkroom gets darktable's vignette module (`vignette` v4, 44 bytes) in the effect group, with the ten desktop
controls: fall-off start/radius (%), brightness, saturation, center x/y, automatic ratio, width/height ratio,
shape and the dithering dropdown. `unbound` has no desktop widget and stays at its default. A first edit switches
the module on with the introspected defaults; `EngineProtocol.EDITABLE_OPERATIONS` gains `vignette` (MAX_EDITS 12)
and the host adapter reports capability bit 11 (`DD_EDIT_CAPABILITY_VIGNETTE`). Since vignette works in RGB
(`default_colorspace` is `IOP_CS_RGB`), the safe-save validator accepts exactly the two native default blends
(display RGB 3 / scene RGB 4 with the Jz/Cz boost), like exposure and color calibration. Engine package dd.17
(`droidtable-engine-5.6.2-dd.17-arm64-v8a.zip`, sha256
`434ad2edda8c49fa9d7394df0e9ba539f16b21d3b37f21986d9d20af543c2046`; tag `droidtable-5.6.2-dd.17` at the same fork
commit `47407f5804`, pre-release
https://github.com/droidtable/darktable/releases/tag/droidtable-5.6.2-dd.17). Proof:
`compatibility/local/host-vignette/20261110T125016672Z` (`tools/Test-HostVignette.ps1`: XMP oracle plus
pixel-identical desktop reloads of every incremental preview and the HQ render on all three fixtures) and on
device `evidence/dd17-android-engine-test.log` + `evidence/dd17-android-app-test.log` (dd.17 package and APK,
all fixtures tolerance=PASS). JVM: 526 tests, 0 failures (`VignetteTest`,
`EngineWorkerTest.acceptsVignetteForPreviewAndSidecarWriting`).

The vignette card also has an "Edit vignette" overlay editor (app-only, no engine change): the preview is shown
fitted with the fall-off start and end ellipses drawn like desktop's vignette overlay (area outside shaded);
dragging the crosshair sets the center, an inner-ring handle the fall-off start, an outer-ring handle the
fall-off radius. All view/image mapping and the desktop whratio aspect factors are in `VignetteGeometry`
(JVM-tested, `VignetteGeometryTest`); OK commits the four fields as one vignette edit through the normal path.
The ring drag inverse uses the same aspect-adjusted axes as the drawing (2026-11-10 fix): with automatic ratio
off, touching a ring no longer changes its parameter just because the image or manual ratio is non-square.
At manual ratio 0/2 the collapsed axis cannot change the radii; the other axis remains usable. Native processing
and the drawn ellipses are unchanged.

### Tone equalizer "advanced" tab UI prototype (2026-11-11)

App-only, no engine change (the engine does not accept `toneequal` edits yet). The advanced tab is drawn like
desktop's `toneequal.c` (`area_draw`/`_init_drawing`) and bauhaus sliders, with darktable.css colors: a [-8, 0] EV
graph with EV legends, black-to-white gradients on both axes, an 8x8 grid, the ground level, the compensated mask
histogram (desktop's 512-bin [-10, +6] EV histogram remapped onto 256 graph bins, with the orange 5 %/95 % overflow
warnings), the radial-basis curve (least squares of 8 gaussians through the 9 nodes, orange when the Cholesky solve
fails) and the nodes with fill bars. Below: "curve smoothing" shown on desktop's log scale
(`log_sqrt2(smoothing) - 1`, -2.33..1.67, soft -1..1) and the mask exposure/contrast compensation sliders with
desktop's soft ranges (±4/±2 EV) and wand buttons. Deviation: desktop hides the histogram while the module is off;
the prototype always shows it, because switching the module on currently fails the preview. Math is in
`ToneEqualGeometry`/`BauhausSliderGeometry` (`ToneEqualGeometryTest`, `BauhausSliderTest`). The same change
replaces the tone equalizer cards' negative padding, which Compose rejects (crash on expanding the module), with a
`bleedHorizontally` layout modifier.

## Tone equalizer (dd.18, 2026-11-11)

The darkroom gets darktable's tone equalizer (`toneequal` v2, 72 bytes) in the base group, split into desktop's
three tabs: **simple** has the nine 1-EV band sliders (-8 EV .. +0 EV); **advanced** has the desktop-style graph
(EV legends, axis gradients, grid, the compensated mask histogram remapped onto [-8, 0] EV, the radial-basis
curve and nine draggable nodes with fill bars) plus curve smoothing and the two mask compensation sliders, each
with a magic-wand auto-adjust button; **masking** has the luminance estimator, preserve details, filter
diffusion, smoothing diameter, edges refinement and mask quantization. The graph math (sRGB linearization,
the three luminance norms, the exposure/contrast compensation remap around the -4 EV fulcrum, deciles, the RBF
curve solve) is in the pure, JVM-tested `ToneEqualGeometry`; the wand buttons port desktop's
`auto_adjust_exposure_boost`/`auto_adjust_contrast_boost` (including the EIGF/guided heuristics) and apply
through the normal edit path. Engine side: `EDITABLE_OPERATIONS` gains `toneequal` (MAX_EDITS 13), the host
allowlists it with capability bit 12, and the validator accepts the two native RGB default blends (toneequal
works in RGB). Engine package dd.18 (`droidtable-engine-5.6.2-dd.18-arm64-v8a.zip`, sha256
`8f17685bae29b16bbc9b6c8d6c2601fdab343c7728545c0eb91d977c95161861`; tag `droidtable-5.6.2-dd.18` at the same fork
commit `47407f5804`, pre-release
https://github.com/droidtable/darktable/releases/tag/droidtable-5.6.2-dd.18). Proof:
`compatibility/local/host-tone-equal/20261111T122340137Z` (`tools/Test-HostToneEqual.ps1`: XMP oracle plus
pixel-identical desktop reloads of every incremental preview and the HQ render on all three fixtures; the
probe reports the toneequal capability bit) and on device `evidence/dd18-android-engine-test.log` +
`evidence/dd18-android-app-test.log` (dd.18 package and APK, all fixtures tolerance=PASS). JVM: 566 tests,
0 failures (`ToneEqualGeometryTest`, `ToneEqualTest`, `EngineWorkerTest.acceptsToneEqualForPreviewAndSidecarWriting`).

## Sigmoid tone mapper (dd.19, 2026-11-12)

The darkroom gets darktable's sigmoid module (`sigmoid` v3, 56 bytes, 14 controls: contrast, skew, target
white/black, color processing, preserve hue, the per-channel inset/rotation triplets, purity, base primaries) as
a "Sigmoid" card in the base group, positioned by the pixelpipe like darktable (v5.0 order: after
colorbalancergb, before bilat; legacy: after bilat, before sharpen). In the scene-referred (sigmoid) workflow
it is the auto-applied tone mapper, so photos like sample1.cr2 already have an instance; elsewhere a first edit
switches it on with the introspected defaults. Engine side: `EDITABLE_OPERATIONS` gains `sigmoid` (MAX_EDITS
14), the host allowlists it with capability bit 13, and the validator accepts the two native RGB default blends
(sigmoid works in RGB). Engine package dd.19 (`droidtable-engine-5.6.2-dd.19-arm64-v8a.zip`, sha256
`29f021ef3d875acdb0fd64d3f739c6072d1928aca3edd835bc244b8022b8f34e`; tag `droidtable-5.6.2-dd.19` at the same fork
commit `47407f5804`, pre-release
https://github.com/droidtable/darktable/releases/tag/droidtable-5.6.2-dd.19). Proof:
`compatibility/local/host-sigmoid/20261112T124222003Z` (`tools/Test-HostSigmoid.ps1`: XMP oracle plus
pixel-identical desktop reloads of every incremental preview and the HQ render on all three fixtures; the
probe reports bit 13 set) and on device `evidence/dd19-android-engine-test.log` +
`evidence/dd19-android-app-test.log` (dd.19 package and APK, all fixtures tolerance=PASS). JVM: 570 tests,
0 failures (`SigmoidTest`, `EngineWorkerTest.acceptsSigmoidForPreviewAndSidecarWriting`).

## Multi-instance modules (dd.20, 2026-11-12)

Like darktable's "multiple instances", a plus button next to a module card's on/off switch duplicates the module
into another instance at the next free priority (`EditSession.addInstance`, starting as an enabled copy of the
active instance). Each instance gets its own module card in the darkroom (id `module#priority`), right after the
module's other cards; its sliders, on/off switch, reset and auto buttons edit that instance independently. A
labeled instance (the sidecar's `multi_name`, e.g. "darken hair" or "Heads" in the mask fixtures) is titled with
its label ("Exposure (darken hair)"); unlabeled extra instances get the numbered fallback ("Exposure 2"), and
darktable's internal `_builtin_...` names are not shown. Engine side: when a requested `(operation, priority)` pair does
not exist but the module does, the host adapter duplicates the lowest-priority instance with
`dt_dev_module_duplicate`, moves it to the requested priority, and reports `new_instance`; the writer's
`iop_order_list` (added once the pipe has multiple instances) is mirrored into the staged sidecar. The Kotlin
validator accepts such an edit only when the staged `iop_order_list` carries the new `operation,priority` entry
(and rejects switching a new instance off); the XMP oracle got the same `instance` edit kind. Engine package
dd.20 (`droidtable-engine-5.6.2-dd.20-arm64-v8a.zip`, sha256
`f2f322979627c89ecfcc41aea6c6dcc40a54c18daaec7fe962515e6e80553d35`; tag `droidtable-5.6.2-dd.20` at the same fork
commit `47407f5804`, pre-release
https://github.com/droidtable/darktable/releases/tag/droidtable-5.6.2-dd.20). Proof:
`compatibility/local/host-instances/20261112T185117341Z` (`tools/Test-HostInstances.ps1`: base exposure edit plus
a duplicated instance per fixture — including the custom-order IMG_7894.CR2 with its pre-existing extra exposure
instances — XMP oracle plus pixel-identical desktop reloads of the incremental previews and the HQ render, all
PASS) and on device `evidence/dd20-android-engine-test.log` + `evidence/dd20-android-app-test.log` (dd.20 package
and APK, all fixtures tolerance=PASS). JVM: 581 tests, 0 failures (`EditSessionTest` addInstance/independent
per-priority edits, `SidecarValidatorTest` new-instance accepted / wrong order list rejected / cannot be off,
`DarkroomModelTest` per-instance cards).

## Instance labels / rename (dd.21, 2026-11-13)

A pencil button on each module card opens a label dialog; the label is darktable's `multi_name`
(`multi_name_hand_edited` set when non-empty), exactly what the mask fixtures carry ("darken hair", "Heads",
"Eyes"). The label rides with the instance's edit through the protocol (`EngineEdit.name` / `SidecarEdit.name`,
protocol version 7) into `dd_host_set_module_state`, which takes a `label` argument (NULL = unchanged) and sets
`multi_name` on the module before the history item is appended — so a params-equal rename folds into the last
history item in place, like darktable. The validator applies the same attributes to the expected staged XMP, and
the XMP oracle accepts a `name` key per edit. Engine package dd.21
(`droidtable-engine-5.6.2-dd.21-arm64-v8a.zip`, sha256
`be095a550d38ff8e016cbd2a5753089fa9a28fe981fec2a58f23231958fcc028`; tag `droidtable-5.6.2-dd.21` at the same fork
commit `47407f5804`, pre-release
https://github.com/droidtable/darktable/releases/tag/droidtable-5.6.2-dd.21). Proof:
`compatibility/local/host-label/20261113T091653795Z` (`tools/Test-HostLabel.ps1`: per fixture a base-instance
edit, a params-equal rename (merged, changes no pixels) and a labeled duplicate instance — XMP oracle plus
pixel-identical desktop reloads, all PASS) and on device `evidence/dd21-android-engine-test.log` +
`evidence/dd21-android-app-test.log` (dd.21 package and APK, all fixtures tolerance=PASS). JVM: 594 tests,
0 failures (`EditSessionTest` label edits, `SidecarValidatorTest` label accept/reject, `DarkroomModelTest`
rename updates the card title, `EngineWorkerTest` forwards the label).

## RGB primaries (dd.22, 2026-11-13)

The darkroom gets darktable's `primaries` module (v1, 32 bytes, 8 controls: tint hue/purity, red/green/blue
hue/purity) as an "RGB primaries" card between color calibration and color balance rgb — its pixelpipe position in
darktable's orders (right after channelmixerrgb). Engine side: `EDITABLE_OPERATIONS` gains `primaries` (MAX_EDITS
15), the host allowlists it with capability bit 14, and the validator accepts the native RGB default blend. The
slider tracks are darktable's (`PrimariesGradient`, a port of primaries.c `_paint_hue_slider` /
`_paint_purity_slider`): a hue track shows the work profile's primary rotated around the white point in xy — 20
stops over the hard ±180° range, lightened by a 0.4 offset in sRGB and normalized, zoomed to the visible range and
interpolated as bauhaus does — and a purity track runs from white to the primary at the current hue (the tint track
reaches full color at 20 %). The tint sliders use the red primary. Like desktop, the per-channel sliders have soft
ranges of ±20° hue and 50..150 % purity; tapping the value (as on every slider) enters numbers beyond them. A drag
on a primaries slider only moves the slider and its value text; the edit and the preview render happen once on
release (`SliderModel.COMMIT_ON_RELEASE`). Assumptions: linear Rec2020
work profile (darktable's default) and an sRGB display; the colors use lcms' D50-adapted (Bradford) colorants and
match a C reference run against lcms2 within 2e-3 (`PrimariesGradientTest`). The app draws the track opaque, while
bauhaus blends it at 40 % alpha. Engine package dd.22
(`droidtable-engine-5.6.2-dd.22-arm64-v8a.zip`, sha256
`4872c8702c6705d2a75d3221bfc35e216656ad6d0e4cb02529bd16921678f967`; tag `droidtable-5.6.2-dd.22` at the same fork
commit `47407f5804`, pre-release
https://github.com/droidtable/darktable/releases/tag/droidtable-5.6.2-dd.22). Proof:
`compatibility/local/host-primaries/20261113T122325440Z` (`tools/Test-HostPrimaries.ps1`: all 8 params edited step
by step per fixture, XMP oracle plus pixel-identical desktop reloads of every incremental preview and the HQ
render, capability bit 14 set) and on device `evidence/dd22-android-engine-test.log` +
`evidence/dd22-android-app-test.log` (dd.22 package and APK, all fixtures tolerance=PASS). JVM: 598 tests,
0 failures (`PrimariesTest`, `EngineWorkerTest.acceptsPrimariesForPreviewAndSidecarWriting`).

## Color equalizer (dd.23, 2026-11-13)

The darkroom gets darktable's `colorequal` module (v4, 128 bytes: the guided-filter options, 8 saturation, 8 hue and
8 brightness nodes, node placement) as a "Color equalizer" card after RGB primaries, its pixelpipe position in
darktable's orders (before colorbalancergb). Engine side: `EDITABLE_OPERATIONS` gains `colorequal` (MAX_EDITS 16),
the host allowlists it with capability bit 15, and new instances get the introspected defaults with the
workflow-dependent RGB default blend. Engine package dd.23 (`droidtable-engine-5.6.2-dd.23-arm64-v8a.zip`, sha256
`f49cfe0caa68421111af27ab02c1e311f25dc30061041d21ccedcd01e803426c`; tag `droidtable-5.6.2-dd.23` at the same fork
commit `47407f5804`, pre-release https://github.com/droidtable/darktable/releases/tag/droidtable-5.6.2-dd.23). Proof: `compatibility/local/host-colorequal/20261113T141626857Z`
(`tools\Test-HostColorEqualizer.ps1`, all fixtures PASS) and on device
`evidence/dd23-android-engine-test.log` + `evidence/dd23-android-app-test.log` (dd.23 package and APK, all fixtures
tolerance=PASS). Phone check (Fairphone 6): the hue tab draws the graph, legend, node placement and collapsed options;
a long press shows the gradient node sliders and the options tab; dragging a saturation node re-renders the preview.

The card follows colorequal.c's GUI. The hue, saturation and brightness tabs show the curve graph (200 dp, desktop's
default height): the channel's hue-colored background (`_init_graph_backgrounds`, including desktop's red/blue byte
swap of the cairo RGB24 surface; computed off the main thread at up to 512 px wide and scaled), the 8x8 grid, the
ground level, the RBF curve (`_periodic_RBF_interpolate` with the choleski `pseudo_solve`) through the 8 nodes with
their fill bars, and the hue legend; then the node placement slider. Below it are either the options in a collapsible
section (white level, hue curve on the hue tab only, use guided filter, and the guided filter's radius, threshold,
contrast and effect radius only while it is on) or, after desktop's middle-click on the graph, the channel's 8 node
sliders with desktop's gradients and fill origin, and options become a fourth tab. Touch mapping: a long press off a
node replaces the middle-click; dragging a node vertically sets its slider through `_area_set_value` (so the hue top
is +174.5° like desktop); a double tap resets the node under the finger, or all nodes when not on one; the hit tolerance
is 20 dp instead of 10 px. The display is assumed to be sRGB (CAT16-adapted lcms matrices, as `D65_adapt_iccprofile`);
`ColorEqualizerTest` checks gamut LUT, maximum saturation, colors, curves and backgrounds against darktable's functions
run in C. `BauhausSlider` draws bauhaus' gradient baseline (40 % alpha) with the fill screened over it from the display
zero. Saturation and brightness show like bauhaus' "%" format with offset -100 (`Field.displayOffset`). Not ported:
the color pickers next to node placement and white level, and the two mask-visualization buttons (they need engine
picker and mask display support).

## Astrophoto denoise (dd.24, 2026-11-13)

The darkroom gets darktable's `nlmeans` module ("astrophoto denoise", v2, 16 bytes: patch size, strength,
luminance, chroma) as an "Astrophoto denoise" card after RGB primaries — its pixelpipe position in darktable's
v3.0/v5.0 orders (after primaries; in the legacy order after colorbalancergb). The module works in Lab, so a new
instance gets the default Lab blend, not the RGB one. Engine side: `EDITABLE_OPERATIONS` gains `nlmeans`
(MAX_EDITS 17), the host allowlists it with capability bit 15. Engine package dd.24
(`droidtable-engine-5.6.2-dd.24-arm64-v8a.zip`, sha256
`0624b5e30033f215fb2f49e776a0eaacb5ae26f99b248faedf1c3093d553e4c0`; tag `droidtable-5.6.2-dd.24` at the same fork
commit `47407f5804`, pre-release
https://github.com/droidtable/darktable/releases/tag/droidtable-5.6.2-dd.24). Proof:
`compatibility/local/host-nlmeans/20261113T162356944Z` (`tools/Test-HostNlmeans.ps1`: all 4 params edited step by
step per fixture, XMP oracle plus pixel-identical desktop reloads of every incremental preview and the HQ render,
capability bit 15 set) and on device `evidence/dd24-android-engine-test.log` + `evidence/dd24-android-app-test.log`
(dd.24 package and APK, all fixtures tolerance=PASS). JVM: 629 tests, 0 failures (`NlmeansTest`,
`EngineWorkerTest.acceptsNlmeansForPreviewAndSidecarWriting`).

## Haze removal (dd.25, 2026-11-13)

The darkroom gets darktable's `hazeremoval` module ("haze removal", v3, 16 bytes: strength, distance, plus the
compatibility-mode and adaptive toggles) as a "Haze removal" card. Its pixelpipe position in darktable's orders is
after `crop` (legacy) resp. after `lens` (v3.0/v5.0), which is where the group view lists it. Engine side:
`EDITABLE_OPERATIONS` gains `hazeremoval` (MAX_EDITS 18), the host allowlists it with capability bit 16, and the
validator accepts the native RGB default blend. Engine package dd.25
(`droidtable-engine-5.6.2-dd.25-arm64-v8a.zip`, sha256
`c2a58c04fccb9d7ad191232b44401fbf53f45477c0720530d28e64eb563f6fda`; tag `droidtable-5.6.2-dd.25` at the same fork
commit `47407f5804`, pre-release
https://github.com/droidtable/darktable/releases/tag/droidtable-5.6.2-dd.25). Proof:
`compatibility/local/host-hazeremoval/20261113T175541689Z` (`tools/Test-HostHazeremoval.ps1`: strength, distance
and the toggles edited step by step per fixture, XMP oracle plus pixel-identical desktop reloads of every
incremental preview and the HQ render, capability bit 16 set) and on device `evidence/dd25-android-engine-test.log`
+ `evidence/dd25-android-app-test.log` (dd.25 package and APK, all fixtures tolerance=PASS). JVM: 632 tests,
0 failures (`HazeremovalTest`, `EngineWorkerTest.acceptsHazeremovalForPreviewAndSidecarWriting`).

## Hot pixels (dd.26, 2026-11-13)

The darkroom gets darktable's `hotpixels` module ("hot pixels", v1, 16 bytes: strength, threshold, plus the
mark-fixed and detect-by-3-neighbors toggles) as a "Hot pixels" card in the correct group. Its pixelpipe position
in darktable's orders is 6.0, right after `highlights` (legacy: before `exposure`; v3.0/v5.0: before `lens`), which
is where the group view lists it. Engine side: `EDITABLE_OPERATIONS` gains `hotpixels` (MAX_EDITS 19), the host
allowlists it with capability bit 17, and the validator accepts the native raw default blend (the module's
`default_colorspace` is raw, like highlights). Engine package dd.26 (tag `droidtable-5.6.2-dd.26` at the same fork
commit `47407f5804`; package build and device check pending the owner's run). Proof:
`compatibility/local/host-hotpixels/20261113T192001820Z` (`tools/Test-HostHotpixels.ps1`: aggressive detection
strength 1.0 / threshold 0.01 / permissive on, then threshold 0.9, then mark-fixed, edited step by step per fixture
so every edit changes pixels, XMP oracle plus pixel-identical desktop reloads of every incremental preview and the
HQ render, capability bit 17 set). JVM: 635 tests, 0 failures (`HotpixelsTest`,
`EngineWorkerTest.acceptsHotpixelsForPreviewAndSidecarWriting`).

## Raw chromatic aberrations (dd.27, 2026-11-13)

The darkroom gets darktable's `cacorrect` module ("raw chromatic aberrations", v2, 8 bytes: the avoid-colorshift
toggle and the iterations enum once..five times, default twice) as a "Raw chromatic aberrations" card in the
correct group — not to be confused with `cacorrectrgb` ("chromatic aberrations", RGB after demosaic), which stays
unimplemented. Its pixelpipe position in darktable's orders is 5.0, right after `highlights` and before
`hotpixels`, which is where the group view lists it. Engine side: `EDITABLE_OPERATIONS` gains `cacorrect`
(MAX_EDITS 20), the host allowlists it with capability bit 18, and the validator accepts the native "no blending"
default blend (the module has no `IOP_FLAGS_SUPPORTS_BLENDING`). Engine package dd.27 (tag
`droidtable-5.6.2-dd.27` at the same fork commit `47407f5804`; package build and device check pending the owner's
run). Proof: `compatibility/local/host-cacorrect/20261113T205943582Z` (`tools/Test-HostCacorrect.ps1`: iterations
five, then avoid-colorshift on, edited step by step per fixture, XMP oracle plus pixel-identical desktop reloads of
every incremental preview and the HQ render, capability bit 18 set). JVM: 638 tests, 0 failures (`CacorrectTest`,
`EngineWorkerTest.acceptsCacorrectForPreviewAndSidecarWriting`).

## Chromatic aberrations (dd.28, 2026-11-13)

The darkroom gets darktable's `cacorrectrgb` module ("chromatic aberrations", v1, 20 bytes: guide-channel enum
red/green/blue, radius, strength, correction-mode enum standard/darken-only/brighten-only, refine toggle) as a
"Chromatic aberrations" card in the correct group — the RGB module after demosaic, not `cacorrect` ("raw
chromatic aberrations", dd.27). Its pixelpipe position in darktable's orders is after `lens` (15.5 legacy, 13.5
v3.0/v5.0), which is where the group view lists it. Engine side: `EDITABLE_OPERATIONS` gains `cacorrectrgb`
(MAX_EDITS 21), the host allowlists it with capability bit 19, and the validator accepts the native
workflow-dependent RGB default blend (the module works in RGB and supports blending). Engine package dd.28 (tag
`droidtable-5.6.2-dd.28` at the same fork commit `47407f5804`; local package built, publishing and the device check
pending the owner's run). Proof: `compatibility/local/host-cacorrectrgb/20261113T212424998Z`
(`tools/Test-HostCacorrectRgb.ps1`: radius 50, strength 3, then mode brighten-only + refine, edited step by step
per fixture, XMP oracle plus pixel-identical desktop reloads of every incremental preview and the HQ render,
capability bit 19 set). JVM: 641 tests, 0 failures (`CacorrectRgbTest`,
`EngineWorkerTest.acceptsCacorrectRgbForPreviewAndSidecarWriting`).

## Grain (dd.29, 2026-11-14)

The darkroom gets darktable's `grain` module ("grain", v2, 16 bytes: channel enum hue/saturation/lightness/RGB,
coarseness scale shown as film ISO x 213.2, strength, mid-tones bias) as a "Grain" card in the effect group. Its
pixelpipe position in darktable's orders is 56.0 legacy / 65.0 v3.0/v5.0, after `sharpen` (53.0) resp. `bilat`
(54.0), which is where the group view lists it. Engine side: `EDITABLE_OPERATIONS` gains `grain` (MAX_EDITS 22),
the host allowlists it with capability bit 20, and the validator accepts the native Lab default blend (the module
works in Lab and supports blending, like bilat). Engine package dd.32 (tag `droidtable-5.6.2-dd.32` at the same
fork commit `47407f5804`; local package built, publishing pending the owner's run; on device
`compatibility/local/android/20261114T104539102Z` (dd.32 package and APK, all fixtures tolerance=PASS)). Proof:
`compatibility/local/host-grain/20261114T102943714Z` (`tools/Test-HostGrain.ps1`: strength 100, coarseness ISO 3200,
channel RGB, mid-tones 0, edited step by step per fixture, XMP oracle plus pixel-identical desktop reloads of
every incremental preview and the HQ render, capability bit 20 set). JVM: `GrainTest`,
`EngineWorkerTest.acceptsGrainForPreviewAndSidecarWriting`.

## Censorize (dd.30, 2026-11-14)

The darkroom gets darktable's `censorize` module ("censorize", v1, 16 bytes: input blur radius, pixelization
radius, output blur radius, noise level) as a "Censorize" card in the effect group. Its pixelpipe position is
27.5 in both of darktable's orders, after `channelmixerrgb` and before `primaries`, which is where the group view
lists it. Engine side: `EDITABLE_OPERATIONS` gains `censorize` (MAX_EDITS 23), the host allowlists it with
capability bit 21, and the validator accepts the native workflow-dependent RGB default blend (the module works in
RGB and supports blending). Engine package dd.32 (tag `droidtable-5.6.2-dd.32` at the same fork commit
`47407f5804`). Proof: `compatibility/local/host-censorize/20261114T104117480Z` (`tools/Test-HostCensorize.ps1`:
pixelization 100, input blur 20, output blur 30, noise 0.8, edited step by step per fixture, XMP oracle plus
pixel-identical desktop reloads of every incremental preview and the HQ render, capability bit 21 set). JVM:
`CensorizeTest`, `EngineWorkerTest.acceptsCensorizeForPreviewAndSidecarWriting`.

## Blurs (dd.31, 2026-11-14)

The darkroom gets darktable's `blurs` module ("blurs", v1, 36 bytes: blur-type enum lens/motion/gaussian, radius
(soft max 64 px), and the per-type sliders — lens: blades, concavity, linearity, rotation; motion: direction,
curvature, offset) as a "Blurs" card in the effect group; only the selected type's sliders are shown, like
desktop's `gui_changed`. Its pixelpipe position is 27.5 in both of darktable's orders, next to `censorize`, which
is where the group view lists it. Engine side: `EDITABLE_OPERATIONS` gains `blurs` (MAX_EDITS 24), the host
allowlists it with capability bit 22, and the validator accepts the native workflow-dependent RGB default blend.
Engine package dd.32 (tag `droidtable-5.6.2-dd.32` at the same fork commit `47407f5804`). Proof:
`compatibility/local/host-blurs/20261114T105956918Z` (`tools/Test-HostBlurs.ps1`: radius 32, lens blades/concavity/
rotation, then motion type with direction/curvature/offset, then gaussian radius 64, edited step by step per
fixture, XMP oracle plus pixel-identical desktop reloads of every incremental preview and the HQ render,
capability bit 22 set). JVM: `BlursTest`, `EngineWorkerTest.acceptsBlursForPreviewAndSidecarWriting`.

## Enlarge canvas (dd.32, 2026-11-14)

The darkroom gets darktable's `enlargecanvas` module ("enlarge canvas", v1, 20 bytes: percent left/right/top/
bottom and the border color enum green/red/blue/black/white) as an "Enlarge canvas" card in the effect group. Its
pixelpipe position is 20.5 legacy (after `flip`) resp. 16.5 v3.0/v5.0, which is where the group view lists it.
Engine side: `EDITABLE_OPERATIONS` gains `enlargecanvas` (MAX_EDITS 25), the host allowlists it with capability
bit 23, and the validator accepts the native "no blending" default blend (the module's flags() sets no
`IOP_FLAGS_SUPPORTS_BLENDING`). Engine package dd.32 (tag `droidtable-5.6.2-dd.32` at the same fork commit
`47407f5804`; local package built, publishing and the device check pending the owner's run). Proof:
`compatibility/local/host-enlargecanvas/20261114T110954485Z` (`tools/Test-HostEnlargeCanvas.ps1`: right 25 %, then
top 20 % with white border, left 30 %, bottom 40 % with black border, edited step by step per fixture, XMP oracle
plus pixel-identical desktop reloads of every incremental preview and the HQ render, capability bit 23 set).
JVM: `EnlargeCanvasTest`, `EngineWorkerTest.acceptsEnlargeCanvasForPreviewAndSidecarWriting`.

## Color harmonizer (dd.33, 2026-11-14)

The darkroom gets darktable's `colorharmonizer` module ("color harmonizer", v1, 60 bytes: rule enum, anchor hue,
pull strength, neutral protection, pull width, 4 custom node hues, node count, 4 node saturations, smoothing) as a
"Color harmonizer" card in the color group. Its pixelpipe position is 32.5 legacy / 40.5 v3.0/v5.0 (after
`primaries`, before `colorequal`). Engine side: `EDITABLE_OPERATIONS` gains `colorharmonizer` (MAX_EDITS 26), the
host allowlists it with capability bit 24, and the validator accepts the workflow-dependent RGB default blend
(`IOP_FLAGS_SUPPORTS_BLENDING`). The hue fields are edited in RYB wheel degrees like the desktop but stored as UCS
hue fractions: `ModuleLayouts` converts through the same 720-entry UCS<->RYB lookup tables the module builds at load
(`ColorHarmonizerMath`, ported from the Gossett table in `color_ryb.h` and `_build_hue_luts`), and the anchor/custom
hue pipette auto-pick uses the new host call `dd_host_hue_auto` (mean linear RGB of the picked box -> XYZ -> xyY ->
UCS UV*, stored as `(h + pi) / 2pi` exactly like the module's own picker). The card shows the rule dropdown, the
anchor slider with the RYB rainbow track and picker quad, read-only node swatches for named rules or the node-count
plus per-node hue rows for the custom rule (switching to custom seeds the nodes from the previous rule), the
pull/width/protection/smoothing sliders and the collapsible saturation section; all sliders commit on release like
the RGB primaries ones. The new RYB vectorscope scope mode draws the harmony guide (node lines and dots) over the
wheel, and a drag on the wheel sets the nearest custom node hue (custom rule) or the anchor (named rules). Engine
package dd.33 (tag `droidtable-5.6.2-dd.33` at the same fork commit `47407f5804`; local package built, the tag is not
pushed yet, publishing and the device check pending the owner's run). Proof:
`compatibility/local/host-colorharmonizer/20261114T134826453Z` (`tools/Test-HostColorHarmonizer.ps1`: rule triad,
pull 0.8, anchor 0.825, width + protection, custom with 3 nodes, node saturation + smoothing, edited step by step per
fixture, XMP oracle plus pixel-identical desktop reloads of every incremental preview and the HQ render, capability
bit 24 set; plus two `dd_host_hue_auto` runs per fixture reporting the picked mean hue in [0,1), deterministic).
JVM: `ColorHarmonizerTest`, `ColorHarmonizerGeometryTest`, the RYB vectorscope test in `ScopesTest`,
`DarkroomModelTest.switchingTheHarmonyRuleToCustomSeedsTheNodesFromThePreviousRule` (675 tests, 0 failures).

## Framing (dd.38, 2026-11-17)

The darkroom gets darktable's `borders` module (display name "framing", v4, 120 bytes: border color[3], aspect —
float presets 0 = image, -1 = constant border, else w/h — orientation, size, position h/v, frame line
size/offset, frame line color[3], legacy-only max_border_size, basis) as a "Framing" card in the effect group. Its
pixelpipe position is 68 legacy / 76 v3.0/v5.0, after `vignette`, which is where the group view lists it. The aspect
combobox is float-valued, so `ModuleLayouts.Field` gained a `floatChoices` kind (read/write as floats, dropdown
matching within 0.01 like the desktop's `fabsf < 0.01f`) plus a custom-ratio slider on the same offset, hidden for
image/constant border. Engine side: `EDITABLE_OPERATIONS` gains `borders` (MAX_EDITS 27), the host allowlists it with
capability bit 26 (`DD_EDIT_CAPABILITY_BORDERS`), and the validator accepts the native "no blending" default blend
(no `IOP_FLAGS_SUPPORTS_BLENDING`, so no mask button). Engine package dd.38 (tag `droidtable-5.6.2-dd.38` at the same
fork commit `dddf6ace04`; local package built, publishing pending the owner's run). Proof:
`compatibility/local/host-framing/<timestamp>` (`tools/Test-HostFraming.ps1`: size 25 %, aspect 16:9, position
1/4 + 3/4, then frame line 50 % at offset 20 % in red with width basis, edited step by step per fixture, XMP oracle
plus pixel-identical desktop reloads of every incremental preview and the HQ render, capability bit 26 set).
JVM: `FramingTest`, `EngineWorkerTest.acceptsBordersForPreviewAndSidecarWriting` (787 tests, 0 failures).

## Retouch (dd.39, 2026-11-17)

The darkroom gets darktable's `retouch` module (v3, 13260 bytes: `rt_forms[300]` x 44 bytes at offset 0 — formid,
scale, algorithm, blur_type, blur_radius, fill_mode, fill_color[3], fill_brightness, distort_mode — then the scalars
at 13200+: algorithm (the default for newly drawn forms, heal per darktableconfig's default_algo), the wavelet bar
num_scales/curr_scale/merge_from_scale (0 = original image, 1..15 = à trous detail scales, num_scales+1 = residual),
blur_type/blur_radius, fill_mode/fill_color/fill_brightness, max_heal_iter) as a "Retouch" card in the effect group,
with a dedicated full-screen "Edit retouch" editor instead of the generic mask button (the module has
`IOP_FLAGS_NO_MASKS`; targets are ordinary drawn forms in the blend group, the clone/heal source point is the form's
`mask_src`, and each form's per-form scale/algorithm/blur/fill lives in `rt_forms`). `MAX_PARAMS_BYTES` rose
4096 -> 16384 because 13260 exceeds the old cap; `MAX_EDITS` 27 -> 28. Engine side: `EDITABLE_OPERATIONS` gains
`retouch`, the host allowlists it with capability bit 27 (`DD_EDIT_CAPABILITY_RETOUCH`), and the blend path is the
generic one (`IOP_FLAGS_SUPPORTS_BLENDING`, RGB colorspace 3/4 by workflow). Engine package dd.39 (tag
`droidtable-5.6.2-dd.39` at the same fork commit `dddf6ace04`; local package built, publishing pending the owner's
run). Proof: `compatibility/local/host-retouch/<timestamp>` (`tools/Test-HostRetouch.ps1` with
`tools/prepare_retouch_edit.py`: enable with no forms (pixels unchanged when the history had no retouch), then
clone, heal on wavelet scale 1 of 2, and blur + fill steps per fixture, XMP oracle with blend + masks_tlv plus
pixel-identical desktop reloads of every preview and the HQ render, capability bit 27 set, retouch in
`dd_host_blending_operations`). JVM: `RetouchTest` (layout, defaults, rt_forms round-trip, sync, EditSession
setParams, RetouchEditor params sync),
`EngineWorkerTest.acceptsRetouchForPreviewAndSidecarWriting` (795 tests, 0 failures).

### Retouch on the whole image (protocol 18, dd.47, 2026-12-04)

Desktop's retouch sets `operation_tags_filter() = IOP_TAG_DECORATION | IOP_TAG_CROPPING` (retouch.c: "switch off
cropping and decoration, we want to see the full image"): while it has the GUI focus, every later module with one of
those tags — crop, clipping, enlarge canvas, framing, vignette, watermark — is skipped on the screen pipes
(`dt_iop_module_is_skipped`, pixelpipe_hb.c `_skip_piece_on_tags`, develop.c distort transforms), and crop draws its
frame over the whole image as a thin light outline (crop.c `gui_post_expose` with `external`, no dimming). The export
keeps the crop. The app now does the same: the "Edit retouch" editor opens with retouch in focus (protocol 18,
`RenderRequest/InfoRequest.focusOperation` + `focusPriority`, host `dd_host_set_focus`): its mask geometry, its photo (a
preview render with the focus, instead of the darkroom's cropped preview) and its preview toggle all use the uncropped
pipe, so forms and clone sources can be placed anywhere in the image; the crop frame comes from `dd_host_focus_frame`
(`EngineResult.focusFrame`, `FocusFrame`) and is drawn as a 1.5 dp white outline at 60 %. The worker sets the focus
only when it changes and every request without a focus clears it, so the darkroom preview, picks and the mask editor
stay on the normal pipe; the stored form coordinates are pipe-input fractions either way, so nothing changes in the
saved XMP. Proof: `tools/Test-HostFocus.ps1` ALL PASS (8136: focused 4018x6022 vs cropped 3433x5145, the plain grid
equals the focused grid through the frame to 6e-7, the preview after clearing the focus is pixel-identical to the plain
one, the HQ render is unchanged, a missing instance is refused; 7894 without crop: nothing changes) and on the phone
`tools/Test-AndroidFocus.ps1` (same checks through Binder + JNI) all PASS; JVM `FocusFrameTest`, `EngineWorkerTest`
focus cases.

## Drawn-mask coordinate geometry (dd.35, 2026-11-15)

Stored drawn masks showed in the wrong place in the mask editor. darktable stores form points as fractions of the
pixelpipe input (`pipe->iwidth` x `iheight`, the full sensor before rawprepare's border crop; radii and borders as
fractions of `MIN(iwidth, iheight)`) and its GUI draws them through every distorting module
(`dt_dev_distort_transform`). The first Kotlin mapping modelled only crop, orientation and rotate-and-perspective, so
it missed rawprepare's crop (266 px left / 38 px top on the EOS M5 fixtures), lens, enlarge canvas and custom pipe
orders, and its overlay scaled radii per axis. New host call `dd_host_mask_geometry(image, grid, out, count)`: on the
preview pipe, after `dt_dev_pixelpipe_synch_all` + `get_dimensions` (no render), it samples
`dt_dev_distort_transform_plus` / `..._backtransform_plus(DIR_ALL)` on a grid x grid lattice both ways and returns the
input size, the preview size and both grids (layout in `droidtable_host.h`; JNI `maskGeometry` -> `NativeFloatsResult`,
session info protocol 9 with `InfoRequest.maskGeometryGrid` and the pending edits). The app interpolates the 65 x 65
grids (`MaskMapping`), so the editor is exact for every geometric module darktable has. Engine package dd.35 (tag
`droidtable-5.6.2-dd.35` at the same fork commit `47407f5804`, local, not pushed). Proof:
`tools/Test-HostMaskGeometry.ps1` with `tools/check_mask_geometry.py`, three fixtures (IMG_7894 plain and with a crop
edit, IMG_8136 with lens + crop, sample1 with ashift + lens): round trip < 5e-6, the forward grid equals an
independent rawprepare + EXIF orientation (+ crop) formula to 4e-8 (5.6e-4 with crop), and a hard +2 EV circle mask
drawn through `dd_host_set_module_mask` changes only pixels inside the outline the grid predicts (>= 99.8 %).
Since 2026-11-25 (Roadmap_mask.md M3b, no engine change) the same proof also draws the app's 6-corner path (one sharp
corner, per-corner borders) and an L-shaped brush stroke — the Kotlin `MaskCurves` ports of path.c/brush.c — and
checks them against path.c's outer feather outline and brush.c's stroke ribbon: IMG_7894 path 100 %, brush 100 %,
IMG_8136 (lens + crop) path 97.7 % of the changed pixels within the predicted outline
(`compatibility\local\host-mask-geometry\20261125T113515437Z`).

## Mask preview render (dd.37, 2026-11-15)

The mask editor's "show mask" toggle must show exactly what desktop darktable shows (yellow overlay), including
parametric (blendif) masks, combine modes and the blend's mask blur/feathering — a Kotlin rasterizer cannot
reproduce all of that. New host call `dd_host_render_mask(image, operation, priority, output, max_dimension,
error)`: it finds the module instance in `preview.dev.iop` by op + multi_priority (requires
`IOP_FLAGS_SUPPORTS_BLENDING`, else fails closed), sets `module->request_mask_display =
DT_DEV_PIXELPIPE_DISPLAY_MASK` — darktable's own "show mask" path on the preview pipe, shared with
`dd_host_render_preview` via a common `render_preview_png(..., mask_module, ...)` — runs `process_preview`,
writes an RGB48 PNG, then resets the flag and calls `free_preview()`. The adapter additionally disables every
non-distorting pipe piece after the target module (after `synch_all`, which would re-enable from history) —
distort modules like crop/lens still run, matching the GUI mask-display bypass, so the mask render has exactly
the preview's geometry — and flushes the
pipe cache (`cache_obsolete`, mask_display is not in the piece hash), so the pipe output IS the target's
buffer and its alpha channel carries the mask (the blend row functions always write `out[BCH] = mask`); the
adapter then composites exactly like gamma.c `_mask_display` (srgb(mix*(m-lum)+lum)*(1-m) + yellow*m, mix =
`darkroom/ui/develop_mask_mix`), so the RGB48 PNG is the yellow mask view darktable itself shows, at full
strength. JNI `renderMask` -> `NativeBytesResult`;
session info protocol 10 (`InfoRequest`/`WorkRequest` carry `maskOperation` + `maskPriority`; the app gates the
toggle on `EngineProtocol.MASK_PREVIEW_SUPPORTED`). The in-progress editor state rides along non-mutating via
`EditSession.maskPreviewEdit`. Engine package dd.37 (tag `droidtable-5.6.2-dd.37` at fork commit `dddf6ace04`, local, not pushed; the fork
adds an engine-only guard in blend.c so `request_mask_display` is honored headless — desktop is unchanged). Proof: `tools/Test-HostMaskPreview.ps1` with `tools/check_mask_preview.py` —
drawn masks non-trivial, parametric-only (sample1 exposure:1) yields the expected ramp (~99 % mid grey), a repeat
is pixel-identical, and rejections ("No such module instance", module without blending) fail closed without
touching RAW/XMP. All 44 checks PASS (each mask render must differ from the plain render and have the same size as it — the dd.36 bug rendered the photo uncropped): latest `compatibility/local/host-mask-preview/20261116T075059732Z`.

## Mask preview: one pass, warm cache, app-side tint (protocol 17, dd.46, 2026-12-04)

The two-pass "show mask" render (dd.45: a mask pass up to the target, then a full-pipe pass for the image RGB, both
after a full cache flush, plus `free_preview()` after every mask render and on every mask edit) made the overlay
slow (IMG_20261117_162403461.dng, bilat:0, Windows probe: 9.0 s per mask render) and let the photo under the
overlay change: the second pass applied the in-progress mask, and its display-encoded output was run through the
sRGB curve a second time (washed out). Now, like desktop's mask-display toggle (`dt_iop_refresh_center`
-> `dt_dev_pixelpipe_cache_invalidate_later(pipe, module->iop_order)`):
- A plain mask render is one pass up to the target (later non-distorting pieces disabled, as before); only the cache
  lines from the target's `iop_order` on are invalidated, before the pass and after it (the bypassed lines hold
  mask-display data under normal hashes). The preview pipe and its upstream cache lines stay; the mask entry points
  create the preview with the PNG levels (`ensure_preview`), like a normal preview. The channel view and filmic's
  highlight mask keep the full flush + `free_preview()`.
- The PNG is the mask itself as gray (R = G = B = alpha of the target's output). The app tints it into a yellow
  overlay whose alpha is the mask (`MaskOverlay.tint`) and draws it over the editor's preview, so the result is
  still preview*(1-m) + yellow*m, but the photo never changes while the mask is edited.
- Mask edits (`dd_host_set_module_mask`) are mirrored into the preview develop instead of dropping it
  (`mirror_preview_edit`: blend via `dt_iop_commit_blend_params`, the form set copied from the edit develop, a
  masks history item). The piece hash covers drawn forms only through `darktable.develop`, which is not the preview
  develop headless, so the mirror invalidates from the first module using the edited mask or forms (blend
  `mask_id`, retouch/spots). A params-only mirror now takes the instance's blend from its last history item: the
  preview develop's modules keep their default blend (`dt_dev_load_image` does not pop the history).
Result on the DNG (Windows probe): mask render 0.29 s, a second one 0.35 s, the normal preview after it is
pixel-identical to the one before. Proof: `tools/Test-HostMaskPreview.ps1` ALL PASS (the mask statistics now check
the real area/ramp again, plus "identical on the warm cache" and "normal preview after the mask render is
unchanged"), `Test-HostMasks.ps1`, `Test-HostRetouch.ps1` all PASS (the preview after each mask edit equals a
desktop render); phone: `Test-AndroidMasks.ps1` (default and `-Shape parametric`) all PASS with dd.46.
The design decisions behind this (and the rejected alternatives) are recorded in `Roadmap_mask.md`,
"M5 — Mask preview design decisions".
## Blending-capable operations (protocol 11, 2026-11-16)

The mask button used to be gated on the hardcoded `Masks.BLENDING_OPERATIONS`, and modules the app cannot edit
yet render as red name-only headers with no buttons at all — so many modules that darktable can mask showed no
button here. New host call `dd_host_blending_operations(image, out, out_size, error)`: loads the edit develop's
iop list (like every other query — right after the open `active_develop.iop` is empty) and returns the
comma-separated `module->op` of every module with `IOP_FLAGS_SUPPORTS_BLENDING`, i.e. exactly the set darktable
shows a mask button for (70 ops on the 8136 fixture; `flip`, `crop`, `temperature`, ... genuinely have no
mask in darktable and stay button-less). JNI `blendingOps` -> jstring. Wire: protocol 11 carries it in every
result as `EngineResult.blendingOperations` (the worker queries it once per open and reuses it for the session;
`WorkResult.blendingOps`), and the app adopts it into `EditSession.maskableOperations` /
`DarkroomModel.blendingOps` — the mask button on module cards AND on missing-module headers, plus the
`setMask`/`maskPreviewEdit` gates, all follow the engine's set; until reported, the hardcoded set stands in.
Probe hook `DD_PROBE_BLENDING_OPS=1` writes `blending-ops.txt`; verified against the 8136 fixture
(70 ops, `exposure` present, `flip`/`crop` absent). Proof: `EngineWorkerTest.blendingOpsAreQueriedOnOpenAndCarriedBySessionResults`,
`DarkroomModelTest.maskGatesFollowTheEngineReportedBlendingOps`; full JVM run 772 tests, 0 failures;
`tools/Test-HostMaskPreview.ps1` still 44/44.

## Lighttable image filters (2026-11-03)

The Lighttable retains a full image/sidecar listing and applies session-only Kotlin filters (RAW-only by default,
optionally non-RAW images; all / without / with the exact companion XMP). Saving a first sidecar and completing
an export refresh the full listing before the current filter is reapplied. An open Darkroom session is independent
of visibility in the filtered grid. Non-RAW inputs use the existing native import, sidecar, preview and export paths;
this change does not modify darktable, the engine package or processing behavior. Android's sampled ImageDecoder
supplies non-RAW thumbnails where supported; other formats show a placeholder. See `docs/test-coverage.md` for
the JVM/Robolectric evidence and the remaining device/UI checks.

### Base modules on non-RAW images (2026-11-04)

The auto-applied history of a JPEG has no exposure, temperature or channelmixerrgb entry. The modules still have
order slots. A probe that loaded the image in darktable 5.6.2 and dumped `default_params` and the default blend
found the same values in the scene-referred (sigmoid) and display-referred (legacy) workflows:

- exposure v7: `00000000000000000000000000004842000080c00000000001000000`. This is manual mode, black 0, 0 EV,
  deflicker 50 % / -4 EV, camera bias compensation off, highlight preservation on.
- temperature v4: `0000803f0000803f0000803f0000803f00000000`. The coefficients are 1/1/1/1 and the preset is
  0 "as shot". `reload_defaults` forces as-shot for non-raw images.
- channelmixerrgb v3: identity matrices, CAT16, illuminant D, x/y 0.3330/0.3330, 5003 K, gamut 1, clip on,
  version 2.

The defaults do not depend on the camera; the RAW defaults do. Default blend: colorspace 0 for temperature.
Exposure and channelmixerrgb get colorspace 3 in display-referred and 4 in scene-referred, which adds the Jz
boosts of -6.64385619. All three modules are off by default. The "white balance missing" warning requires
`temperature->default_enabled`, which is false for non-raw images. The "applied twice" check compares white
balance with the D65 coefficients from the camera preset database, which are 1/1/1 for a JPEG unless a matching
make/model preset exists.

The app copies these bytes for non-raw sessions only (`SidecarModules.kt`). The sidecar validator accepts these
appends with that blend, and RAW behavior is unchanged.

## Denoise (profiled) (dd.40, 2026-11-18; wavelet curve editor phase 2 done app-side 2026-11-19)

The darkroom gets darktable's `denoiseprofile` module ("denoise (profiled)", v12, 416 bytes; the layout was verified
against the decoded denoiseprofile item of `docs/IMG_8136.CR2.xmp`) as a "Denoise (profiled)" card in the correct
group, at its pixelpipe position after `hotpixels` (legacy 10.0, v5.0 9.0). The card mirrors desktop's GUI: the mode
combobox lists darktable's enum in declaration order (non-local means, non-local means auto, wavelets, wavelets
auto, compute variance) and the widgets follow `gui_update` — strength always, overshooting ("adjust autoset
parameters") in the auto modes, shadows ("preserve shadows") and bias ("bias correction") in the manual modes, patch
size/search radius/scattering in manual non-local means, central pixel weight in both nlmeans modes, the wavelet
color mode combobox (RGB/Y0U0V0) in both wavelet modes, and the four toggles (whitebalance-adaptive transform, fix
various bugs in algorithm, upgrade profiled transform, compensate highlight preservation). The noise profile
autodetects from the EXIF (`a[0] = -1`), so there is no profile combobox (the 300+ camera database is not queryable,
like Lensfun). The wavelet curve editor over the x/y arrays (offsets 60..395) landed app-side 2026-11-19: the
"Edit denoise" full-screen editor (`DenoiseEditor`/`DenoiseScreens.kt`, wavelet modes only like desktop's
`box_wavelets`) edits the x[6][7]/y[6][7] curves per channel (all/R/G/B or Y0/U0V0 tabs, gaussian brush drag,
double-tap reset, Catmull-Rom curve like `catmull_rom_*`/`CurveDataSample`) and lands as one whole-params edit
(`EditSession.setParams`), so the engine side is unchanged. Engine side: `EDITABLE_OPERATIONS` gains `denoiseprofile` (MAX_EDITS 28 -> 29),
the host allowlists it with capability bit 28 (`DD_EDIT_CAPABILITY_DENOISEPROFILE`), and the validator accepts the
native RGB default blend (colorspace 4 scene / 3 display, as desktop-written sidecars carry). Engine package dd.40
(tag `droidtable-5.6.2-dd.40` at the same fork commit `dddf6ace04`), published as
https://github.com/droidtable/darktable/releases/tag/droidtable-5.6.2-dd.40 —
`droidtable-engine-5.6.2-dd.40-arm64-v8a.zip` sha256
`50c3c4f80114e86194df356bc8e44e4bb3b4a41a9dc873386b9f7b79a1a16b5e`. Proof:
`compatibility/local/host-denoiseprofile/20261118T185002421Z` (`tools/Test-HostDenoiseprofile.ps1`: defaults, then strength,
non-local-means mode with patch size/search radius/scattering, shadows/bias and the toggles, edited step by step per
fixture, single-threaded because denoiseprofile output depends on the thread count; XMP oracle plus pixel-identical
desktop reloads of every incremental preview and the HQ render, capability bit 28 set). JVM: `DenoiseprofileTest`
(layout/defaults/mode-dependent visibility/blend/validator), `EngineWorkerTest.acceptsDenoiseprofileForPreviewAndSidecarWriting`
(827 tests, 0 failures).

## External raster masks (rasterfile, 2026-11-19)

The darkroom gets darktable's `rasterfile` module ("external raster masks", v1, 4100 bytes: `mode` int at 0 — the
`dt_iop_rasterfile_mode_t` bitmask, default 7 "all RGB channels" — then `path[2048]` at 4 and `file[2048]` at 2052,
zero-terminated; the engine joins them with `g_build_filename`) as an "External raster masks" card, and the mask
panel gains a raster box: a "Raster mask" switch (blend `mask_mode` ENABLED|RASTER = 9), a source dropdown listing the
pipe's WRITE_RASTER modules (`rasterfile`, `highlights`) with their instance priorities plus "no mask used"
(source empty, id INVALID_MASKID = -1), an invert-polarity switch, and "Pick raster file…" which copies the picked
PFM/PNG into `app.filesDir/raster-masks/` and stores dir+basename in the params. A raster-only mask edit is
blend-only (no form rows), exactly like desktop. Engine side: `EDITABLE_OPERATIONS` gains `rasterfile`
(MAX_EDITS 29 -> 30, protocol version unchanged), `rasterfile` joins the no-blend set (blend colorspace none, like
desktop writes for a module without `IOP_FLAGS_SUPPORTS_BLENDING`), the host allowlists it with capability bit 29
(`DD_EDIT_CAPABILITY_RASTERFILE`), and the raster fields of the 420-byte blend blob
(`raster_mask_source` char[20] at 388, `raster_mask_instance` at 408, `raster_mask_id` at 412,
`raster_mask_invert` at 416) flow through the existing mask-edit path unchanged. Proof:
`compatibility/local/host-rasterfile/20261119T161213108Z` (`tools/Test-HostRasterfile.ps1`: per fixture a rasterfile
edit pointing at a generated PFM (`tools/write_raster_pfm.py`) plus a raster-mask blend on an exposure instance with
+1 EV; the rasterfile edit appends its row without changing pixels — the module is a passthrough — the blend edit
changes exactly the masked region; XMP oracle, pixel-identical desktop reloads of preview and HQ render, unchanged
repeat, capability bit 29 set, and fail-closed rejections for a short params blob, a short blend blob and a mask edit
on non-blending `flip`; all PASS on all three fixtures). JVM: `RasterfileTest` (layout/defaults, card edit +
validator, mask-editor raster semantics, source ordering, blend-only raster edit).

## Graduated density (graduatednd, 2026-11-19)

The darkroom gets darktable's `graduatednd` module ("graduated density", v1, 24 bytes: density/hardness/rotation/
offset/hue/saturation floats at 0/4/8/12/16/20; introspection ranges density [-8, 8] EV, hardness [0, 100] %,
rotation [-180, 180] deg shown negated, offset default 50 %, hue [0, 1] shown as 0..360 degrees, saturation
[0, 1] as %) as a "Graduated density" card in the effect group. The card's mask button opens the mask views in
line mode: the graduated line is one gradient form over the image (draw by dragging, move/rotate with the
gradient handles), and the check button converts it to the module's `rotation`/`offset` params
(`GraduatedndGeometry.lineToParams`, the same line math as desktop's `_set_grad_from_points`, in pipe-input
fractions) — the module's own gradient is its mask, so no blend mask is stored. Engine side:
`EDITABLE_OPERATIONS` gains `graduatednd` (MAX_EDITS 30 -> 31, protocol version unchanged), the module is an RGB
blending module (default blend colorspace scene/display RGB), the host allowlists it with capability bit 30
(`DD_EDIT_CAPABILITY_GRADUATEDND`). Proof:
`compatibility/local/host-graduatednd/20261119T203859244Z` (`tools/Test-HostGraduatednd.ps1`: per fixture a
new-instance edit with an ND8-soft tinted line, then the line moved; XMP oracle, pixel-changing incremental
previews pixel-identical to desktop reloads, HQ render, unchanged repeat, capability bit 30, fail-closed short
params blob; all PASS on all three fixtures). JVM: `GraduatedndTest` (5 tests; full suite 846, 0 failures).

## Graduated density editor and module-frame geometry (protocol 12, 2026-11-20)

Rework of the graduated density UI to desktop's look and feel (owner's decisions, 2026-11-20). The card shows
desktop's sliders — density, hardness, rotation, hue (rainbow track, graduatednd.c gui_init stops) and saturation
(grey 0.2 to `hsl2rgb(hue, 1, 0.5)`, `GraduatedndTracks`) — and no offset slider (desktop has none; the line sets it).
An "Edit graduated density" button (every instance) opens a dedicated full-screen view: the line drawn on the current
preview as a straight gradient form (the mask canvas reused, single-line mode of `MaskEditor`): drag the anchor or the
line to move it, the arrow handle to rotate it (it points to the dense side), a dashed ramp edge to set the hardness,
"New line" draws a new one; the check button applies rotation, offset and hardness as ordinary field edits (only the
changed ones). The card's mask button is a normal mask editor again, so graduated density can carry drawn,
parametric and raster masks like on desktop (the 2026-11-19 line mode of the mask editor is removed). Overlay only:
the effect renders after the check button, like the vignette editor — or with the view's preview toggle (added
2026-11-20 at the owner's request; in the menu bar with the mask preview's icon): while on, a normal preview render of
the pending edits plus the instance's line as drawn (`EditSession.paramsPreviewEdit`, nothing applied) is shown under
the line and re-rendered after each change (debounced 400 ms, like the mask overlay); the check button still applies
the line.

Hardness is part of the line: in process() the density ramps over L * fh in [-0.5, 0.5] with fh =
(1/R) / (1 - (0.5 + 0.45 h)) * 0.5, R = hypot(W, H) / H, so the ramp edges are the lines L = -+R (0.5 - 0.45 h),
drawn as the gradient form's border lines (its compression = the ramp half-width in input diagonals; the width of
one hardness depends on the rotation on a non-square frame, so moves and rotations keep the hardness and re-derive the
width, a dragged edge sets the hardness, clamped to 0..100 %). `GraduatedndGeometry` is JVM-tested against that
formula on square, landscape and portrait frames.

Bug fixed on the way: the 2026-11-19 line math worked in pipe-input fractions (the drawn-mask frame), but graduatednd
positions its line in its OWN buffer — it runs right after crop (iop_order.c), and desktop maps the line with
`dt_dev_distort_backtransform_plus(..., iop_order, DT_DEV_TRANSFORM_DIR_FORW_EXCL, ...)` then `/ piece->buf_out`
(`_set_grad_from_points`). With rawprepare's border, orientation, crop or lens the old line landed in the wrong place.
Protocol 12 adds `InfoRequest.geometryOperation` / `geometryPriority`: with `maskGeometryGrid` the engine answers
`dd_host_module_geometry` instead of `dd_host_mask_geometry` — the same grid layout, but out[0..1] are the instance's
buffer size and the lattice maps only through the distorting modules after the instance (DIR_FORW_EXCL); the view uses
it as its `MaskMapping`. Host adapter change only (no fork change); engine package dd.43.

Proof: `compatibility/local/host-graduatednd-geometry/20261120T090549524Z` (`tools/Test-HostGraduatedndGeometry.ps1` +
`tools/check_graduatednd_geometry.py`: per fixture and case — none, a crop, a crop plus a 90 degree orientation — the
instance at density 0 then 3 (hardness 100, rotation 30, offset 40); the module grid's round trip, the identity map
where nothing distorts after graduatednd, and the darkened pixels against the side of the line the grid predicts with
process()'s formula: 99.99-100 % of the sampled pixels agree in all 9 cases (PASS); the pipe-input frame, for the
record, agrees on only 36.7-99.3 %). `tools/Test-HostMaskGeometry.ps1` re-run for the shared code path:
`compatibility/local/host-mask-geometry/20261120T093627639Z`, all PASS. On the phone (engine dd.43):
`tools/Test-AndroidMasks.ps1 -Install` gains job 7, graduatednd's module geometry through Binder + JNI (debug harness
option `geomop=graduatednd:0`): round trip and identity map at the preview size, PASS together with all earlier
device mask checks (`compatibility/local/android-masks/20261120T095944867Z`). JVM:
`GraduatedndTest` (7), `MaskEditorTest`/`MaskGeometryTest` (ramp edges), `EngineWorkerTest` (module geometry request);
full suite 851, 0 failures.

## AgX (agx, protocol 14, dd.44, 2026-11-23)

The darkroom gets an "AgX" card (agx v7, 144 bytes, `ModuleLayouts.AGX`: 36 four-byte fields in struct order, desktop's
ranges, soft ranges, 2-digit sliders and display factors) laid out like desktop's `gui_init` (`AgxPanel`, the pure parts
in `AgxPanelLayout`): the card's tabs are desktop's notebook pages. **settings**: "input exposure range" (white and black
relative exposure in EV, each with a picker; dynamic range scaling; "auto tune levels" picker and the camera button
"read exposure"), "basic curve parameters" (pivot relative exposure shown in EV — desktop's slider factor = range and
offset = black — and pivot target output, both with pickers; contrast; shoulder and toe power with desktop's warning
when the curve lost its S shape, tap the warning for the explanation), then the collapsible "show curve" (the
`_agx_draw_curve` graph: EV and linear-output guides, the curve, the yellow fallback toe/shoulder and the toe, shoulder
and pivot points), "advanced curve parameters" (shoulder/toe start, target white/black, "keep the pivot on the
diagonal", curve y gamma hidden while auto gamma is on) and "look" (slope, lift, brightness, saturation, preserve hue),
all three closed by default like desktop's conf. **primaries**: base primaries, "disable adjustments" (hides the rest),
"reset primaries" (blender-like / smooth / unmodified menu), "before tone mapping" attenuation/rotation sliders and
"after tone mapping" "reverse all" (hides the controls below) with "set from above", master purity boost / rotation
reversal and the per-channel purity boost / reverse rotation sliders; the purity and hue sliders carry desktop's
colored tracks (`_paint_slider_gradient`). Desktop's optional "curve" tab (conf `enable_curve_tab`, off by default) is
not offered.

Desktop's `gui_changed` cascades are in `AgxMath` and run on every card edit (all writes coalesce into the instance's
one edit): changing black or white keeps the pivot's EV (`_update_pivot_x`), dynamic range scaling scales black and
white by the same ratio, auto gamma writes the computed gamma rounded to the slider's 2 digits (the slider set in
`gui_changed` is not inside a GUI update). The pickers follow `color_picker_apply` (black: log2(min3(min)/0.18) scaled,
white: max3(max), auto tune both, pivot x: the luminance's EV, pivot x+y: also the current curve's output there
linearized; the gamma slider update there is inside a GUI update, so the stored gamma stays), "read exposure"
`_adjust_relative_exposure_from_exposure_params`. The tone curve math (`_calculate_tone_mapping_params`,
`_apply_curve`) is golden-tested against agx.c compiled verbatim (`AgxMathTest`, 5 parameter sets including auto gamma,
toe/shoulder start and both fallback curves). Defaults follow `reload_defaults`: the scene-referred default
(byte-identical to desktop's auto-applied preset) when the photo's workflow is scene-referred, else the introspection
defaults.

Engine side (adapter only, fork unchanged, local tag dd.44): `agx` in the edit allowlist with capability bit 31,
`dd_host_agx_pick` (the picker statistics at the agx instance's input with desktop's denoised area picker,
`dt_color_picker_helper`) and `dd_host_effective_exposure` (the preferred enabled exposure instance's effective EV from
the synched pipe piece). Protocol 14 adds the pick targets `agxPickMin` / `agxPickMax` / `agxPickLuminance` (with
`InfoRequest.pickPriority`, the instance) and `effectiveExposure` (no box), all answered as `EngineResult.autoValue`;
`MAX_EDITS` 31 -> 32. Proof: `compatibility/local/host-agx/20261123T131403970Z` (`tools/Test-HostAgx.ps1`: per fixture a
curve/look/range edit then a primaries edit with auto gamma, new instance on sample1; XMP oracle, pixel-changing
previews pixel-identical to desktop reloads, HQ render, unchanged repeat, bit 31, picker statistics ordered, effective
exposure 0.7 EV = desktop's value on both AgX fixtures, fail-closed short params blob; all PASS). On the phone (engine
dd.44, debug harness option `agxpick=`): the picker statistics through Binder + JNI agree with the x86 host to ~1e-5
relative and the effective exposure is 0.7 EV; an agx params edit renders (harness `op=agx,params=`). JVM: `AgxTest`
(8), `AgxMathTest` (7), `EngineWorkerTest` (AgX picks); full suite 942 tests, 0 failures. The owner's phone check of
the card passed (2026-11-23); dd.44 is published on the fork and pinned. Bit 31 made the history report's `editable` exceed Int32, so the earlier `tools\Test-Host*.ps1` proofs
parse it as UInt32 now; `Test-HostColorHarmonizer.ps1` re-run as the regression of the shared pick-box path (all PASS).

## Filmic rgb (filmicrgb, protocol 15, dd.45, 2026-11-24)

The darkroom gets a "Filmic rgb" card (filmicrgb v6, 116 bytes, `ModuleLayouts.FILMIC`: 29 four-byte fields in struct
order, desktop's ranges, soft ranges, digits and units) laid out like desktop's `gui_init` (`FilmicPanel`, pure parts in
`FilmicPanelLayout`). Above the tabs, like desktop's vbox(graph, notebook), the `dt_iop_tonecurve_draw` graph in all
four views — look only, look + mapping (lin), look + mapping (log), dynamic range mapping — with the orange gray node,
the latitude nodes (red at the display bounds, half circles when the v3 contrast is clamped), the orange overshoot, the
gray desaturation curve for color science v3..v5 and the axis labels; desktop's two hover buttons are always shown (tap
cycles the view, long-press cycles back, double-tap returns to look only; the labels button toggles the labels, off by
default as on desktop). The tabs: **scene** (middle gray luminance with custom gray, white and black relative exposure,
each with a picker, dynamic range scaling, "auto tune levels"), **reconstruct** (enable, threshold, transition, "display
highlight reconstruction mask", the three balance sliders, insensitive like desktop), **look** (contrast, hardness hidden
with auto hardness, linear region, balance, the saturation slider renamed per color science), **display** (targets,
middle gray only with custom gray), **options** (color science, preserve chrominance — hidden in v7, legacy euclidean
norm not offered —, highlight/shadow contrast, custom gray, auto hardness, reconstruction iterations, noise level and
type). `ICC black compensation` and `spline handling` have no desktop widget and are carried unchanged.

`FilmicMath` ports `dt_iop_filmic_rgb_compute_spline`, `filmic_spline`, the desaturation curves, the log/exp mapping and
the graph geometry (golden-tested against filmicrgb.c compiled verbatim, 7 parameter sets covering hard/soft/safe curves,
balance, custom gray, the clamped v3 contrast and spline versions v1/v2), `gui_changed`'s cascades (dynamic range scaling
scales black and white, a new middle gray shifts them, auto hardness recomputes the exact hardness, threshold/transition
switch the reconstruction on) and `color_picker_apply` (gray from the preserve-chrominance norm of the mean, black from
max3 of the minimum, white from max3 of the maximum, auto tune; all set the hardness). Defaults: on a non-raw image the
introspection defaults; on a RAW they depend on the camera's exposure bias and the workflow, so switching filmic on for a
RAW that lacks it asks the engine (`dd_host_module_defaults`, the module's `reload_defaults`) — byte-identical to the
params darktable-cli auto-applies in the filmic workflow on all three fixtures. The highlight mask toggle makes the
preview render `dd_host_render_filmic_mask` (desktop's mask display needs its GUI; the adapter computes
`mask_clipped_pixels` at filmic's input and shows it as gray); leaving the reconstruct tab, switching the module off,
saving or opening another photo hides it, like desktop's gui_focus, and the mask never becomes a thumbnail or snapshot.

Engine side (adapter only, fork unchanged, local tag dd.45): `filmicrgb` in the edit allowlist, the history report's new
`editable_modules_ext` word (bit 0; the 32 bits of `editable_modules` are used up), `dd_host_module_defaults`,
`dd_host_pick_stats`, `dd_host_render_filmic_mask`. Protocol 15: `InfoRequest.defaultsOperation` ->
`EngineResult.moduleDefaults`, pick target `pickStats` with `InfoRequest.pickOperation`/`pickPriority` ->
`EngineResult.pickStats`, `RenderRequest.highlightMask`; `MAX_EDITS` 32 -> 33. Proof:
`compatibility/local/host-filmicrgb/20261124T133845348Z` (`tools/Test-HostFilmic.ps1` + `tools/check_filmic_host.py`):
per fixture the new-instance scene/look/display and reconstruction/options edits pass the XMP oracle, change pixels and
are pixel-identical to desktop reloads (preview and HQ), the repeat is unchanged, the capability bit is set, the picker
statistics are ordered, the highlight mask is a gray non-uniform image, the module defaults equal desktop's, and a short
blob is rejected; all PASS. JVM: `FilmicTest` (7), `FilmicMathTest` (6), `EngineWorkerTest` (protocol 15); full suite 973
tests, 0 failures. On the phone (engine dd.45, debug harness option `filmic=`): the module defaults equal the host's, the picker statistics
through Binder + JNI equal the x86 host's (after the pick-box fix below), the highlight mask renders gray. The owner's
phone check of the card is open.
## Fix: region pickers sampled one corner pixel (2026-11-24)

Found by the filmic device check (picker statistics with min = mean = max): the shared pick-box path
(`pick_box_sample`, used by exposure auto, the color balance rgb fulcrums, the color harmonizer hue, AgX and filmic
rgb) mapped the box into the module input's full-resolution coordinates but sampled the scaled-down preview buffer
(e.g. box 1607..2411 x 2409..3613 on a 683x1024 buffer), so every box was clamped to the buffer's bottom-right pixel.
The box is now scaled by buffer / full size before sampling. The AgX and filmic proofs now require min < max per channel
for a 20 % box (they accepted equality before), and `Test-HostColorHarmonizer.ps1` was re-run; on the phone (dd.45) the
statistics equal the x86 host's to ~1e-6. Values measured before this fix (AgX 2026-11-23 runs) were corner pixels.

## Contrast equalizer (atrous, dd.48, 2026-12-06)

The darkroom gets a "Contrast equalizer" card (atrous v2, 248 bytes, `ModuleLayouts.ATROUS`: `octaves` int at 0,
`x[5][6]` at 4, `y[5][6]` at 124 — channels L, c, s, Lt, ct by 6 bands, coarse to fine — and `mix` at 244). It sits in
the scene-referred "effect" group and in the pipe after astrophoto denoise (before sharpen in v3.0/v5.0, before local
contrast in legacy). Defaults are atrous.c `init` (x = k/5, y = 0.5, thresholds 0, octaves 3, mix 1); it blends in Lab.

The card follows desktop's gui_init/area_draw (`AtrousEditor` logic, `AtrousScreens.kt` drawing):

- The luma/chroma/edges tabs with desktop's tooltips, the graph (graph_overlay background, 8x8 grid, the three filled
  curves in desktop's colors with the selected tab drawn last; luma and chroma fill down to their threshold curve), and
  the "mix" slider (-2..2). Mix is applied to the drawing (`_apply_mix`) except while a finger is on the graph
  (desktop's `in_curve`).
- A finger is the mouse. Touching picks the curve nearest the finger (main or threshold, desktop's channel2 rule) and
  drags it with the gaussian brush (`get_params`), recomputed from the press-time snapshot with the x position frozen at
  the press, as desktop does. The 24 dp strip under the graph moves the nearest inner x knot (k = 1..4, kept 0.001 inside
  its neighbours, on the tab's curve and its threshold). A double-tap resets the curve under the finger. A two-finger
  pinch sizes the brush (desktop's scroll wheel: radius 1/6 by default, 0.25/6..1). While touching, desktop's hover
  decorations show: knot dots, the brush band, the brush circle and the coarse/fine and contrasty/smooth (smooth/noisy,
  bold/dull) labels.
- Desktop's 16 built-in presets (coarse, denoise & sharpen, sharpen, denoise chroma, denoise, bloom, clarity and the 9
  deblur presets) are in a "presets" dropdown on the card, since the app has no module preset menu. They set the params
  only; desktop's presets also store display-RGB blending, which the app does not change.
- Each finished gesture or preset is one batch of field edits (`DarkroomModel.setAtrous`), so the preview renders once
  per change. While the finger moves only the graph redraws; the edit and the render follow on release (like the
  sliders' commit on drag end), because rendering on every move made dragging slow. A tap that changes nothing adds
  no edit.

The curve math (`catmull_rom_set/val`, `CurveDataSample`, `dt_draw_curve_calc_value`), `_apply_mix`, `get_params` and
all 16 presets are golden-tested bit for bit against the C code compiled verbatim (`AtrousEditorTest`). Not ported:
desktop's frequency stripes behind the curves, which come from its zoomed full pipe that the app does not have.

Engine side (adapter only, fork unchanged, local tag dd.48): `atrous` in the edit allowlist and the capability bit
`DD_EDIT_CAPABILITY_EXT_ATROUS` (`editable_modules_ext` bit 1). `tools/Test-HostAtrous.ps1` is the host proof.

## Diffuse or sharpen (diffuse, dd.49, 2026-12-09)

The darkroom gets a "Diffuse or sharpen" card (diffuse v2, 60 bytes, `ModuleLayouts.DIFFUSE`) in the scene-referred
"effect" group, in the pipe right after color calibration (before censorize) in every order. It uses the generic card:
desktop's 15 sliders in its gui_init order and sections (properties; speed (sharpen ↔ diffuse); direction; edge
management; diffusion spatiality), its soft ranges (iterations 1..128, radii up to 512 px, sharpness ±25 %), and
bauhaus' "%" display (a hard max ≤ 10 is shown times 100 with two digits fewer). Defaults are the introspection's
(1 iteration, radius span 8, the rest 0); it blends in RGB like desktop.

Desktop's 21 built-in presets (lens deblur, dehaze, denoise, surface blur, bloom, sharpen demosaicing, watercolor, line
drawing, local contrast, inpaint highlights, sharpness) are in a "presets" dropdown on the card. This is a new generic
mechanism (`ModulePresets` + `DarkroomModel.applyPreset`): a preset sets every field that differs in one batch, so the
preview renders once. Desktop's presets store scene-RGB blending, which equals the app's default. The preset bytes are
checked against diffuse.c's `init_presets` compiled verbatim (`DiffuseTest`). The desktop tooltips are not shown (the
generic card has no tooltips).

Engine side (adapter only, fork unchanged, local tag dd.49): `diffuse` in the edit allowlist and
`DD_EDIT_CAPABILITY_EXT_DIFFUSE` (`editable_modules_ext` bit 2). `tools/Test-HostDiffuse.ps1` is the host proof.

## Always-on RAW modules (rawprepare, demosaic, colorin, colorout; dd.56, protocol 23, 2026-12-28)

A RAW import's default history (any workflow) holds rawprepare, demosaic, colorin, colorout and gamma besides the
workflow's modules (temperature, highlights, color calibration, exposure, flip and the tone mapper, which already had
cards). gamma is `IOP_FLAGS_HIDDEN` in darktable and has no GUI. The other four get cards like darktable 5.6.2's GUIs,
with its labels, ranges, digits and widget order:

- **Raw black/white point** (rawprepare v2, 32 bytes): black levels 0-3 and white point (uint16, soft max 16384), flat
  field correction. A monochrome sensor shows one black level, which sets all four; an sRaw hides the fourth, which
  follows the mean of the other three; the flat field combobox shows only when embedded DNG gain maps apply (all as in
  `gui_update`/`gui_changed`). The crop sliders need the hidden `allow_editing_crop` preference and are not offered.
- **Demosaic** (v6, 48 bytes): the method list of the image's sensor (Bayer, X-Trans, 4-color Bayer, monochrome — the
  four comboboxes of `gui_init`), edge threshold (PPG), LMMSE refine, dual threshold (dual methods), color smoothing,
  match greens and capture sharpen with its collapsed "capture sharpen controls" (iterations, radius, contrast
  sensitivity, corner boost, sharp center), visible exactly when `gui_changed` shows them. "passthrough (monochrome)"
  is listed but not selectable: desktop then flags the image monochrome and reloads it, which the engine does not.
  A capture radius of 0 is computed from the raw data on every run (desktop writes the computed value back from its
  GUI pipe; the pixels are the same). The mask-visualization and "calculate radius" buttons are not offered.
- **Input color profile** (colorin v7, 1044 bytes): input profile, working profile, gamut clipping. The menus list
  darktable's built-in profiles in its registry order; the image-specific entries (embedded ICC/matrix, standard,
  enhanced, vendor, alternate color matrix) come from the engine. Picking a profile also clears its file name, like
  `_profile_changed`. ICC files (desktop's color/in and color/out folders) cannot be picked on the phone; a sidecar
  that uses one shows a note.
- **Output color profile** (colorout v5, 520 bytes): export profile (XYZ and Lab only with `allow_lab_output`). The
  rendering intent shows on the desktop only with the `force_lcms2` preference and is not offered. As on the desktop,
  the darkroom shows the display profile; the export profile applies to exports.

The cards have no on/off, instance or rename buttons (`hide_enable_button`, `IOP_FLAGS_ONE_INSTANCE`) and no
blending, and they appear under "active modules" only, like in darktable's scene-referred module group preset.
`PipelineOrder` now carries these operations too (v5.0 JPG and v3.0 JPG run colorin right after demosaic).

Engine side (adapter only, fork unchanged, tag dd.56): the four operations in the edit allowlist
(`DD_EDIT_CAPABILITY_EXT_RAWPREPARE` .. `_COLOROUT`, `editable_modules_ext` bits 3 to 6) and `dd_host_image_options`
(see `native/host/README.md`), asked once per photo after its first preview (`InfoRequest.imageOptions`,
`EngineResult.imageOptions`). Until it answers, the cards assume a Bayer RAW and offer only the input profile already
chosen. `tools/Test-HostDefaultModules.ps1` is the host proof.

## RGB curve and RGB levels (rgbcurve, rgblevels; protocol 24, dd.57, 2026-12-29)

Two cards like desktop darktable 5.6.2's GUIs (rgbcurve.c, rgblevels.c), placed in the pipe at darktable's positions
(v5.0: after color balance rgb, curve then levels; legacy: after filmic rgb, levels then curve). Both blend in RGB.
In darktable's group presets they are in the display-referred "base" group, so the app's display-referred preset
lists their cards there. In the default scene-referred preset ("workflow: scene-referred") they are in NO group:
rgbcurve.c/rgblevels.c declare only IOP_GROUP_TONE | IOP_GROUP_GRADING and that preset has no tone or grading group
(they appear in the non-default "modules: all" preset's tone group and "workflow: beginner"'s grading group), so in
scene-referred workflows darktable shows them only under "active modules" once switched on — and the app does the
same. Phone check passed 2026-12-30 (`tools/Test-AndroidScroller.ps1`, Fairphone 6): in the scene-referred
workflow the "base" group lists neither card; in the display-referred workflow it lists both and their graphs
draw (the edits themselves need engine dd.57, the pinned dd.56 refuses them).

- **RGB curve** (rgbcurve v1, 516 bytes, `ModuleLayouts.RGB_CURVE`): "mode" (RGB linked / independent channels), the
  R/G/B tabs (shown for independent channels only), the "show color" and "create curve" pickers, the curve graph,
  "interpolation method" (cubic spline, centripetal spline, monotonic spline — one combobox for all three curves, like
  `interpolator_callback`), "compensate middle gray" and "preserve colors" (linked mode only). `gui_changed` runs as on
  the desktop: switching to independent channels copies an edited R curve to untouched G and B, and "compensate middle
  gray" moves every used node into (or out of) Lab L. The graph draws the curve with darktable's own interpolation
  (`DtDrawCurve`: curve_tools.c's three splines, `CurveDataSample` at 256 points and the exponential extrapolation past
  the last node, golden-tested against the compiled C), the nodes, the selected node's "x / y (+d)" readout and the
  "show color" band. Desktop's ten built-in presets are in the card's "presets" dropdown (params only; desktop stores
  them with display-referred RGB blending, the app keeps the workflow's default blend).
- **RGB levels** (rgblevels v1, 44 bytes, `ModuleLayouts.RGB_LEVELS`): "mode", the R/G/B tabs (independent channels
  only), the levels graph with the black, gray and white handles, the black/gray/white pickers, "auto" and "auto
  region", "preserve colors" (linked mode only). Dragging black or white keeps gray's relative position and 0.05 of room
  between the points (`_rgblevels_move_handle`, golden-tested).

Touch mapping (the same as the contrast equalizer and color equalizer graphs): the finger is desktop's pointer. Touching
a node (finger radius 20 dp, at least desktop's 0.04 of the graph) and dragging moves it; a move that would pass a
neighbour or come within 0.0025 of it is refused as a whole (`_sanity_check`). Dragging from empty space inserts a node
at the finger on the first motion, like desktop's click-drag. A double-tap on a node is desktop's right-click (an inner
node is deleted, the first/last node returns to (0,0)/(1,1)); a double-tap elsewhere is desktop's double-click (the
tab's curve back to the defaults). A long press away from the nodes is desktop's ctrl+click (a node on the curve at that
x, which the finger then drags); on a node it starts a slow drag. On the levels graph, touching picks the nearest handle
(desktop's hover) and a drag moves it; a double-tap resets the tab's levels. The graph redraws while the finger moves;
one batched edit (one preview render) follows when the finger lifts, like every graph of the app. Both graphs are
square like desktop's drawing areas, at most 240 dp high.

Pickers: all use protocol 15's `dd_host_pick_stats` at the module's input through the app's region editor (a dragged
rectangle; desktop's point pickers become region pickers, as everywhere in the app). Protocol 24 extends the answer to
30 values: besides the denoised mean/min/max and the mean's luminance, the work-profile luminance of the min and max
vectors (what "create curve" uses in the linked mode) and, without denoising, the box's per-pixel channel extremes and
the per-pixel extremes of every RGB norm (what `_auto_levels` reads). "create curve" offers desktop's drag / ctrl+drag /
shift+drag as "flat / positive / negative" menu entries. The levels pickers read the box mean of the R channel, as
desktop's `*self->picked_color` does whatever the tab. "auto" measures the whole displayed image (desktop: the whole
preview pipe input) and switches the module on, like `_auto_levels_callback`.

Deviations from desktop: no histogram behind the graphs (desktop draws the module's input histogram, which the engine
does not report); the "show color" picker shows the picked range and mean but not desktop's output value ("in → out");
no graph zoom/pan, scroll-wheel or arrow-key nudging (a drag covers them); "auto" levels run on the app's preview
(at most 1024 px) instead of desktop's preview pipe, so extremes of tiny details can differ slightly; the middle-gray
compensation is computed for a matrix working profile whose white is D50 (all of darktable's working profiles), equal
to desktop's matrix arithmetic up to float rounding.

darktable's own reload behaviour, reproduced unchanged: rgbcurve.c's `commit_params` switches a curve's spline only when
the newest committed params changed the type (`curve_changed`), and `dt_dev_pixelpipe_synch_all` (opening a photo,
darktable-cli) commits the defaults and every history item before processing. So when the interpolation method was
changed in an earlier history item than the newest rgb curve item, a reload renders with the init type (monotonic) while
the params say otherwise; during editing (one commit and render per change, desktop's darkroom and the app's session
alike) the chosen spline is used. The app's preview therefore changes once such a photo is reopened, exactly as on the
desktop. The host proof records this case and checks that the reopened state is pixel-identical to darktable-cli.

Engine side (adapter only, fork unchanged, tag dd.57): `rgbcurve` and `rgblevels` in the edit allowlist
(`DD_EDIT_CAPABILITY_EXT_RGBCURVE`, `_RGBLEVELS`: `editable_modules_ext` bits 7 and 8) and `DD_PICK_STATS_COUNT` 30.
`tools/Test-HostRgbCurveLevels.ps1` is the host proof.
## Zoomed view (protocol 19, dd.50, 2026-12-09)

Before, zooming only scaled the 1024 px preview bitmap (`ViewTransform`, up to 8x), so a magnified photo was soft. Now the
darkroom works like desktop's two pipes: the whole-image preview stays as it is (fast, cached, shown at once and scaled),
and while magnified the engine renders just the visible rectangle at screen resolution on a second cached pipe
(`dd_host_render_region`, see `native/host/README.md`), which the app draws over the scaled preview.

Decisions:

- **When:** only when the preview is magnified at least 1.25 screen pixels per preview pixel (`ZoomDetail.MIN_MAGNIFICATION`)
  and the image can be rendered sharper than the preview. The resolution is the screen's, capped at the image's 1:1;
  once a render came back capped, the app remembers the image's 1:1 (`zoomMaxResolution`) and asks for no more. Above
  1:1 the zoomed render is scaled like the preview.
- **After a zoom or pan:** the app waits 200 ms after the last gesture (`ZOOM_SETTLE_MILLIS`), and only while no preview
  render is queued or running, then renders 1.2x the visible area around it, like desktop's `darkroom/ui/anticipate_move`
  (default 1.2). Small pans then need no new render, and the cut-out's edges stay off screen: modules without a
  `modify_roi_in` (contrast equalizer, diffuse, local contrast) lack input context there, as on desktop. A render that
  still covers the view at 95 % of the wanted resolution is kept (`ZoomDetail.covers`).
- **After an edit while magnified:** the visible rectangle is rendered first (what the user looks at), exactly the visible
  area like desktop after an edit, then the whole-image preview (histogram, zooming out). While nothing is magnified,
  edits render only the preview as before, so editing speed is unchanged there.
- **What is shown:** a zoomed render is drawn only while it shows the preview's or the session's current edits on the
  current baseline, and only over a preview of the size its fractions refer to (the engine returns that size; an edit
  such as crop changes it). Not used for the snapshot comparison, the filmic highlight mask or the full-screen editors.
- **Output:** an 8-bit PNG with fast compression; the preview stays 16-bit.
- **Values:** like desktop's full pipe, the zoomed render is the pipe run on the visible rectangle, not a crop of a
  whole-image render: modules that derive values from their whole input (tone equalizer, AgX, local contrast, retouch,
  ...) can show slightly other values magnified than in the fitted preview or an export, as on desktop. The host proof
  records the difference (mean about 800 of 65535 on IMG_8136, which carries several such modules; 0.1 on sample1 away
  from the edges).

Measured on the Fairphone 6 (`tools/Test-AndroidRegion.ps1`, IMG_8136, a portrait 683 x 1024 preview; the zoomed view a
quarter of the preview each way, 859 x 1287 at 1:1): first zoomed render 1251 ms, an unchanged one 219 ms, an edit while
magnified (contrast equalizer, zoomed render first) 1035 ms against 766 ms for the whole-image preview of the same edit,
the zoomed render after that preview 788 ms; a 1:1 render of a tenth of the preview each way 574 ms.

### Zoom limit and double-tap (protocol 20, dd.52, 2026-12-15)

With real 1:1 renders the old limit of 8x the fitted preview made no sense: on a 6000 px photo in a 1000 px view 8x is
only 133 %. Decided with the owner: **like desktop**, the limit is 1600 % of the image's pixels (`_zoom_constraint_bounds`,
`tscaletop` 16; `ViewTransform.maxScale`, `MAX_PIXEL_ZOOM`), and **double-tap goes to 100 %** (one image pixel per
screen pixel, `ViewTransform.doubleTapScale`) and back to the fit. The status line shows the zoom in percent of the
image's pixels like desktop's zoom label. The 1:1 width comes with every normal preview render
(`dd_host_preview_full_size`, `EngineResult.fullSize`: the export-style preview pipe's `processed_width` at full input,
so a crop changes it) and sets `zoomMaxResolution`; until it is known (an older engine, a failed query) the old 8x and
2.5x stay as the fallback, and an image not larger than the view at 1:1 keeps the 2.5x double-tap. Above 100 % the
zoomed render stays at 1:1 and is scaled, as on desktop. The snapshot comparison uses the same limits on its frame.

**Full-screen editors** (masks, retouch, graduated density, rotate, perspective; decided with the owner 2026-12-15:
the same as the darkroom, including sharp renders): the same 1600 % limit, double-tap 100 %, the zoom in percent in
the menu bar (the former "1:1" button, which returns to the fit, is now labelled "Fit"), and a zoomed view of the
editor's photo. The view model remembers for each photo an editor can show the render behind it (`EditorRender`:
edits, baseline, module focus, 1:1 width; weakly by bitmap identity), so the zoomed view renders exactly that pipe
for the visible rectangle (`editorZoomChanged`, `dd_host_render_region` with the same protocol 18 focus; the region
pipe applies the focus skip like the preview). The canvases report the visible part of the photo: the fitted
rectangle for masks, retouch and graduated density; for rotate the box of the view turned back by the display turn;
for perspective the view mapped through the inverse warp on a 16 x 16 grid, keeping only points inside the photo
(`EditorZoom`, `ZoomDetail.requestFor`/`visibleThrough`). The sharp render is drawn inside the same turn or warp.
Perspective's limits are measured against the warped photo's mean scale (square root of the area ratio). Not
sharpened: the mask overlay (preview-sized), retouch's wavelet scale display (a whole-preview render of its own; its
zoom keeps the photo's 1:1 limits). Crop, vignette and the pickers do not zoom.

The geometry (`ZoomDetail`: visible rectangle, anticipate_move, cover test, 1:1 cap, placement) is JVM-tested in
`ZoomDetailTest`, the protocol in `EngineWorkerTest`. The scheduling lives in `DarkroomViewModel` (`zoomChanged`,
`renderZoom`, the zoomed-first order in `renderLatest`) and the drawing in `ZoomableImage`; they need the engine
service and Compose, so they are checked on the phone.

## Retouch wavelet scales (dd.52, protocol 20, 2026-12-15)

Desktop's retouch "wavelet decompose" section in the app. Phase 1 (app only): the decompose bar in "Edit retouch"
(`RetouchScales`, `RetouchEditor`; dwt.c `_get_max_scale`/`_first_scale_visible` golden-tested), only the current
scale's shapes shown and editable, cut/paste. Phase 2: "display wavelet scale" with the "preview single scale" levels
slider (gradientslider.c proportional markers and retouch.c `rt_clamp_minmax`, golden-tested) and auto levels — the
first display of a detail scale with default levels computes them automatically, like desktop. The engine renders
the scale through `dd_host_render_retouch_scale` and a retouch.c engine guard (fork dd.52, see
`docs/darktable-fork.md`); `RenderRequest.retouchScale` 1/2 and `EngineResult.retouchLevels`. The app's retouch
default params now carry desktop's `init()` preview levels -3, 0, 3. Phone check by the agent on the Fairphone 6
(2026-12-15): scale 2 of 5 displayed as its detail layer, the white marker re-renders it, switching off restores the
photo exactly; pending the owner's phone check.

## Minimum Android 14 (dd.54, 2026-12-25)

Owner request for app 0.1.1: `minSdk` 35 -> 34. The vcpkg triplet (`VCPKG_CMAKE_SYSTEM_VERSION`), the engine build
(`ANDROID_PLATFORM=android-34`) and the package's NEEDED check now target API 34; the toolchain check defaults to 34.
Engine package `dd.54` (same fork commit as dd.53, build-only; see `docs/darktable-fork.md`).

- **Dependencies:** cold rebuild of the 51 target packages in 1.2 h (host tools came from the binary cache). The 48
  installed port versions are identical to the API 35 install (kept as `droidtable-build\android-deps-api35`).
- **Symbols:** `llvm-nm -D` over all 142 ELF files of dd.54 finds 3272 imported symbols, all defined in the package or
  the NDK's API 34 system stubs. The old dd.53 (API 35) package also had none missing, so the rebuild is for honest
  corresponding source, not a known load failure.
- **Fairphone 6 (Android 16):** `Test-AndroidEngine.ps1 -Package` passes all three fixtures with dd.54, and the
  decoded device renders are byte-identical to dd.53's (only PNG metadata differs).
- **App:** lint reports no `NewApi` issue at `minSdk` 34; `testDebugUnitTest` 1182 tests green.
- **Android 14 emulator** (`droidtable-build\avd\Droidtable_API34`, Google APIs x86_64 image with ARM translation):
  the APK installs, starts, grants a folder and lists photos. Opening a RAW kills the engine process with
  `OMP: Error #13: Assertion failure at kmp_affinity.cpp(5010)` inside `libndk_translation`. The same APK on the API 35
  x86_64 emulator fails identically, so this is the ARM translator (libomp's affinity probe), not the API level;
  x86_64 emulators cannot run the engine at all. The engine on Android 14 is therefore verified only statically
  (symbols, NEEDED closure, API 34 build); a real Android 14 arm64 device is still open (ROADMAP C2/C4).
