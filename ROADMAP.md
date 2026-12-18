# Droidtable roadmap

## Goal and architecture

Build a touch-friendly Android version of darktable that reuses actual darktable
processing code and interoperates with desktop sidecars. Do not build a separate
Kotlin implementation of darktable's processing mathematics or XMP parameters.

The intended architecture is:

```text
Kotlin UI (main app process)
        |
Android IPC (bound engine service in :engine process)
        |
JNI + Droidtable-owned native worker
        |
Pinned darktable core and processing modules
```

Do not load darktable into the UI process: the host audit found upstream fatal
exits and process-global signal changes. First prove a host worker boundary in
Step 2c; only integrate an Android service after a GTK-free ARM64 engine exists.

Darktable is primarily C with C++ components. Its CLI can render without a display,
but the upstream build still depends on desktop infrastructure, including GTK.
An Android engine port is a feasibility project, not an existing embeddable SDK.

Use `droidtable` as the root Kotlin package and Android namespace, with subpackages
such as `droidtable.ui`, `droidtable.engine`, `droidtable.storage`, and
`droidtable.library`. The application ID is `droidtable.app` (a single segment is invalid); changing it
changes the installed app's identity. Do not retain `com.michaeljakubec` in the
eventual app package.

## Status and next action

This file is the entry point for resuming work in a later chat.

**Current step: 5** (in progress, updated 2026-11-02; Steps 1a-1c, 2, 3 and 4 are complete, 1d is partly open).
In a new session also
read `docs/development.md` (workspace, commands, machine pitfalls).

| Step | State | Where the details are |
| --- | --- | --- |
| 1a-1c Desktop target, contract, references | Complete for darktable 5.6.2 | `docs/compatibility.md` |
| 1d Baseline expansion | Partly: masks, instances, custom order and ARM tolerances done; X-Trans/LibRaw, legacy migration, 5.6.1 and a broad corpus open | `docs/compatibility.md`, `docs/test-coverage.md` |
| 2a Source audit | Complete | `docs/native-engine.md` |
| 2b Pristine desktop source build | Complete, bit-exact with the official 5.6.2 | `docs/desktop-source-build.md` |
| 2c Host adapter and worker (Windows) | Complete | `native/host/README.md` |
| 2d GTK-free engine, all 93 modules | Complete, bit-exact with desktop | `docs/native-engine.md` |
| 2e Android NDK toolchain | Complete | `docs/native-engine.md` |
| 2f Engine on Android | Complete; renders all fixtures on the Fairphone 6 within tolerance | `docs/native-engine.md`, `docs/test-coverage.md` |
| 2g darktable fork and engine packages | Complete; fork `droidtable/darktable`, tag `droidtable-5.6.2-dd.1`, package published | `docs/darktable-fork.md` |
| 2h Engine in the APK, `:engine` process, Binder contract | Complete (2026-10-24); engine `5.6.2-dd.2` pushed and published as a pre-release on the fork (13.7 MB zip, stripped; `dd.1` stays as history) | `docs/native-engine.md` |
| 2i On-device validation | Complete (2026-10-24): renders, resilience, lifecycles, death and timeout | `docs/native-engine.md` |
| 3 Kotlin Android shell | Shell, SAF picking, native preview, cancel verified on the phone (2026-10-24); exit gate met | this file |
| 4 Sidecar round-tripping | Complete (2026-10-26): host proof, safe save, Binder/SAF wiring, phone-verified edit, save, reload and failure injection; engine `5.6.2-dd.3` published as a pre-release | this file |
| 5 Small editor | In progress (2026-11-02): Lighttable, Darkroom, histogram/waveform/vectorscope, incremental preview, export, settings (workflow), and controls for exposure, local contrast, sharpen, white balance, color calibration, color balance rgb, orientation, highlight reconstruction, rotate and perspective (rotation and, since 2026-11-22, the perspective part: manual perspective sliders, structure lines/rectangle/automatic line detection, the fit buttons and a full-screen perspective editor; the owner's phone check passed 2026-12-10), crop, lens correction and vignette are done (vignette dd.17, 2026-11-10); tone equalizer (dd.18) and sigmoid (dd.19) are done; RGB primaries with color-gradient slider tracks (dd.22, 2026-11-13; desktop's degree/percent units since 2026-12-10) is done (the owner's phone check passed 2026-12-10); color equalizer with the desktop-style curve graph, hue/saturation/brightness/options tabs and draggable nodes (dd.23, 2026-11-13; graph drags edit on release and the double-tap reset is one batched edit since 2026-12-10) is done (the owner's phone check passed 2026-12-10); astrophoto denoise (nlmeans, dd.24, 2026-11-13) is done (the owner's phone check passed 2026-12-10); haze removal (hazeremoval, dd.25, 2026-11-13) is done (the owner's phone check passed 2026-12-04); hot pixels (dd.26, 2026-11-13), raw chromatic aberrations (cacorrect, dd.27, 2026-11-13) and chromatic aberrations (cacorrectrgb, dd.28, 2026-11-13) are done (the owner's phone check passed 2026-12-04); grain (dd.29, 2026-11-14), censorize (dd.30, 2026-11-14), blurs (dd.31, 2026-11-14) and enlarge canvas (dd.32, 2026-11-14) are done (the owner's phone check passed 2026-12-11); color harmonizer with darktable's harmony rules, custom nodes and the RYB harmony guide drawn on (and draggable in) the vectorscope (dd.33, 2026-11-14) is done (the owner's phone check passed 2026-12-11); denoise (profiled) (denoiseprofile, dd.40, 2026-11-18, wavelet curve editor phase 2 done 2026-11-19) is done (the "Edit denoise" view's 2026-12-11 phone-check failures — image zoom, double-tap reset, edit-following preview — fixed 2026-12-18; the owner's phone check passed 2026-12-18); external raster masks (rasterfile card plus raster-mask source/invert in the mask panel, host capability bit 29, 2026-11-19, `RasterfileTest` + `tools\Test-HostRasterfile.ps1`) is done (phone check run by the agent on the Fairphone 6 2026-12-11 with a synthetic half-white PNG: exposure +3 EV through the raster mask brightened only the white half (176 vs 96 on 0..255, unmasked both 175), invert polarity swapped the halves, the editor reopened with the source kept; the XMP save was not run so the photo's own sidecar stayed untouched. It found that "External raster masks" was never offered as a source: `PipelineOrder`'s built-in tables lacked rasterfile, graduatednd and vignette; fixed with darktable's full sequences, including v3.0 JPG's agx-before-sigmoid, golden-tested in `PipelineOrderTest`; the owner's phone check passed 2026-12-11); graduated density (graduatednd card; host capability bit 30, 2026-11-19, `GraduatedndTest` + `tools\Test-HostGraduatednd.ps1`; reworked 2026-11-20 to desktop's look: desktop's sliders with hue/saturation tracks and no offset slider, an "Edit graduated density" view that draws the line as a straight gradient with draggable ramp edges for the hardness and a preview toggle in the menu bar (the mask preview's icon) that renders the drawn line without applying it, in the module's own frame via protocol 12 `dd_host_module_geometry`, engine dd.43, `tools\Test-HostGraduatedndGeometry.ps1`; the mask button is a normal mask editor again, and the gradient mask's compression is dragged on its dashed ramp edges) is done (the owner's phone check passed 2026-12-04), including the "Edit graduated density" view; AgX (agx card laid out like desktop's notebook: settings tab with the input exposure range — white/black pickers, dynamic range scaling, "auto tune levels" and the camera "read exposure" button —, the basic curve with the pivot pickers and the toe/shoulder "S shape" warnings, the collapsible "show curve" graph, advanced curve parameters and look; primaries tab with base primaries, "disable adjustments", the "reset primaries" menu, the colored before/after tone mapping sliders, "reverse all" and "set from above"; desktop's GUI cascades — the pivot keeps its EV, dynamic range scaling, auto gamma — in `AgxMath` golden-tested against agx.c; host capability bit 31 plus `dd_host_agx_pick` / `dd_host_effective_exposure`, protocol 14, engine dd.44, `tools\Test-HostAgx.ps1`, 2026-11-23; the owner's phone check passed 2026-11-23, engine tag dd.44 published and pinned) is done; filmic rgb (filmicrgb card like desktop's: the graph above the notebook with its four views — look only, look + mapping lin/log, dynamic range mapping — and the labels toggle, then the scene, reconstruct, look, display and options tabs with desktop's sliders, units, the gray/white/black and "auto tune levels" pickers, the "display highlight reconstruction mask" toggle (the preview shows filmic's mask), dependent visibility/sensitivity and the saturation label per color science; desktop's cascades — dynamic range scaling, middle-gray shift, auto hardness, reconstruction enabling — and the spline/graph math in `FilmicMath`, golden-tested against filmicrgb.c; a RAW without filmic gets its exposure-dependent defaults from the engine (`dd_host_module_defaults`, byte-identical to desktop); engine protocol 15, dd.45, `tools\Test-HostFilmic.ps1`, 2026-11-24; 2026-12-11: the highlight reconstruction mask ignored the threshold when filmic came from the sidecar history — fixed in dd.51 by reading filmic's committed piece data, and the mask toggle uses the power button's style) is done (the owner's phone check passed 2026-12-11); contrast equalizer (atrous card like desktop's: luma/chroma/edges tabs, the filled wavelet graph with threshold curves, the gaussian brush drag, x knots moved in the strip under the graph, double-tap reset, pinch for the brush size, mix slider and desktop's 16 presets in a dropdown; `AtrousEditor` golden-tested bit for bit against atrous.c; `editable_modules_ext` bit 1, engine dd.48 (adapter only), `tools\Test-HostAtrous.ps1` all PASS, 2026-12-06; the owner's phone check passed 2026-12-09, engine tag dd.48 published and pinned) is done; diffuse or sharpen (diffuse card with desktop's sliders, sections and soft ranges, and desktop's 21 presets in a dropdown through the new generic `ModulePresets`; `editable_modules_ext` bit 2, engine dd.49 (adapter only), `tools\Test-HostDiffuse.ps1` all PASS, 2026-12-09; the owner's phone check passed 2026-12-09, engine tag dd.49 published and pinned) is done; tapping any slider's value (module sliders, tone equalizer's advanced sliders, crop margins) opens numeric entry over the full hard range (2026-11-13, `ValueEntryTest`; numeric keyboard and number characters only since 2026-12-10) is done (the owner's phone check passed 2026-12-10); multi-instance modules — a plus button per card duplicating the module, with per-instance editing and per-card labels shown and editable via a pencil button (dd.20/dd.21, 2026-11-12/13) — are done (the owner's phone check passed 2026-12-10; 2026-12-11: a new instance has the mask button right away and is masked before any save, starting from the default blend with the image's other forms kept; the "+" button is now darktable's multi-instance menu: "New instance" starts from the engine's defaults for the photo (dd_host_module_defaults, like dt_iop_reload_defaults) and the default blend, "Duplicate instance" copies the card's params and blend — a drawn mask shared through a new group over the same shapes, like dt_masks_iop_use_same_as — and "Delete instance" (greyed out with a single instance) removes an instance added in this session or, for a saved one, its history items and masks snapshots from the baseline (`SidecarModules.removeInstance`, renumbered like dt_dev_module_remove; deleting the base makes the next instance priority 0), published by Save XMP and undone by Reset; `EditSessionInstancesTest`, `SidecarHistoryTest`, `DarkroomModelTest` — the owner's phone check passed 2026-12-15: duplicate and delete; new instances with desktop's new-instance defaults, dd.53); highlight reconstruction and rotation are done (the owner's phone check passed 2026-12-10); crop is done (the owner's phone check passed 2026-12-04); the history panel with undo/redo of the pending edits is done (2026-11-09; the owner's phone check passed 2026-12-10); the history panel's compress-history button (darktable desktop's "compress history stack": per module instance only the last active item is kept, `mask_manager` entries are removed and the masks re-owned to a slot-0 manager, the stack renumbered with `history_end` on top; a pure-Kotlin XMP transform `SidecarModules.compressHistory` like the rewind's `truncateHistory`, pending until Save XMP; Binder protocol 13 allows a sidecar write with no edits so a baseline-only save (rewind or compression) can publish; 868 JVM tests green, 2026-11-20; phone check `tools\Test-AndroidCompressHistory.ps1` ALL PASS on the Fairphone 6 for canon-cr2-masks-7894 (21->16 steps) and canon-cr2-masks-8136 (31->22, existing mask_manager cloned to slot 0): save PUBLISHED and verified, second compress NO_CHANGES, compress+edit save accepted by the oracle as compressed + one exposure edit, the Python probe `tools\check_compress_history.py` accepts the saved XMP as exactly darktable's compression, the reload render equals the plain render, desktop darktable renders the original and the phone-compressed XMP alike, RAW and fixtures unchanged; evidence `compatibility\local\android-compress\20261120T125422411Z` and `...\20261120T130332562Z`, 2026-11-20; the owner's manual test of the panel button in the app on the phone also passed 2026-11-20) is done; in the scene-referred workflows the module groups list darktable's modules the app cannot edit yet as red name-only headers below the cards (a development aid, `ModuleGroups.missing`, 2026-11-13); before/after is done (2026-11-24: snapshots — menu-bar menu next to the histogram with take/toggle rows and a download-style rollback arrow, split comparison with a screen-fixed divider whose tap cycles left/top/right/bottom and whose drag moves it, both sides sharing one zoom/pan transform; plan and decided behavior in `docs/snapshot-comparison.md`; 961 JVM tests green, owner's check passed 2026-11-24), more modules, masks (M0-M3 done 2026-11-14, M4+ planned in `Roadmap_mask.md`), tablet checks are open | this file |
| 6 Optimize and maintain | Mostly open (incremental preview done; zoomed view done 2026-12-09, the owner's phone check passed 2026-12-10 (follow-up done 2026-12-11: while the sharp zoomed render of a zoom or pan is pending or running, the status line below the photo says "Updating..." like for a preview render — `DarkroomViewModel.zoomUpdating`, `PreviewStatus`; the owner's phone check passed 2026-12-11): while magnified the engine renders only the visible rectangle at screen resolution on a second cached pipe, like desktop's full pipe — dd.50, protocol 19, `docs/native-engine.md` "Zoomed view") | this file |

### Open points (overview, 2026-11-02)

Product (Step 5):

- Phone check of the orientation rotate/flip sequences and a save with an explicit orientation (Auto and the choice
  dropdowns were confirmed by the owner on 2026-11-02).
- ~~Before/after view of the histogram/preview.~~ Done 2026-11-24 as snapshots — menu-bar menu, rollback and split comparison — in `docs/snapshot-comparison.md` (behavior decided 2026-11-24, owner's check passed). (Undo/redo of the pending edits done 2026-11-09, see Step 5.)
- Appear in Android's "Open with" chooser when a RAW/DNG is opened, so the app can be set as the default image
  opener (`ACTION_VIEW` intent-filter on `MainActivity` plus intent handling; design in Step 5, 2026-11-14).
- Crop, and the remaining modules ("every module can be added and switched on"): custom module orders for modules
  without an `iop_order_list` entry, a module list with search/groups, and a generic parameter UI driven by the
  engine's parameter description (every module so far has hand-written Kotlin layouts).
- Masking (drawn/parametric blending) and the module's tone/color pickers (color balance rgb luminance graph,
  mask preview) are not implemented; the two mask fulcrums' region-pick auto is done (dd.16, like the exposure auto).
  The masking plan — darktable 5.6.2 mask internals, the generic-vs-per-module design, and the independently
  shippable steps M0-M6 — is in `Roadmap_mask.md` (M0-M3 done 2026-11-14: read model, validator/oracle, native mask-apply path with host proof, and the generic drawn-mask UI — mask button per blending-capable card, full-screen editor with preview↔module coordinate mapping, one-mask-edit-per-save session rule, 750 JVM tests green, phone check `tools\Test-AndroidMasks.ps1` ALL PASS on the Fairphone 6 with the dd.34 engine package (2026-11-14); 2026-11-15: stored masks were drawn in the wrong place — the editor now uses darktable's own distort chain via `dd_host_mask_geometry` (protocol 9, engine dd.35, proof `tools\Test-HostMaskGeometry.ps1`), see Roadmap_mask.md M3; 2026-11-15: mask editor zoom/pan, icon-only shape buttons, draggable dashed feather outline, highlighted mask button on active modules, and a "show mask" overlay using darktable's exact `dd_host_render_mask` (protocol 10, engine dd.37, host proof `tools\Test-HostMaskPreview.ps1`); 2026-11-16: the mask button now follows the engine's real `IOP_FLAGS_SUPPORTS_BLENDING` set via `dd_host_blending_operations` (protocol 11, `EngineResult.blendingOperations`) and also appears on the red missing-module headers, so every module darktable can mask gets the button (772 JVM tests green, host proof still 44/44); 2026-11-25: M3b usable path and brush tools — paths drawn corner by corner and edited per corner (drag, Bézier handles, per-corner feather, smooth/sharp, long-press to remove a corner or insert one on the line), freehand brush strokes with darktable's simplification and pressure modes, a loupe, editor undo/redo, golden-tested ports of path.c/brush.c and a host proof of the rendered path/brush, the owner's phone check passed 2026-12-11; M4 parametric mask done 2026-12-02: parametric section in the mask panel (channel per blend_cst, in/out ramp + boost sliders, blend sliders, combine), 1052 JVM tests green, host proof `Test-HostMasks.ps1` ALL PASS, phone `Test-AndroidMasks.ps1 -Shape parametric` ALL 20 PASS, see Roadmap_mask.md M4).
- Denoise (profiled) "Edit denoise" view — fixed 2026-12-18 (the owner's phone check had failed 2026-12-11):
  1. The image zooms and pans like the other full-screen editors (`DenoisePhotoCanvas` in `DenoiseScreens.kt`: the
     same `ViewTransform` pinch/drag/double-tap with the 1600 % limit and the sharp zoomed renders through
     `editorZoomView`/`editorZoomed`).
  2. Double-tap resets the curve: the double-tap is detected in the graph's drag handler (the atrous graph's
     pattern); the separate `detectTapGestures` block that never fired is gone.
  3. The photo follows the curve being edited: after each change (finger up, debounced) it re-renders with the
     curve as drawn now (`DarkroomViewModel.refreshDenoisePreview` over `DarkroomModel.denoisePreviewEdits` and the
     whole-params `EditSession.paramsPreviewEdit` overload); nothing is applied until ✓.
  1161 JVM tests green, 2026-12-18; the owner's phone check passed 2026-12-18.
- Release preparation: the About screen is done 2026-12-11 (Settings > "About Droidtable and licenses": app and engine
  versions, the GPL notice, the engine package's SOURCES.md as "Corresponding source", and every component with its
  license text — Droidtable, darktable, the Lensfun database, the 32 engine dependencies, the NDK runtime, AndroidX/
  Compose/Kotlin (Apache-2.0) and the icons (CC0-1.0); with the app icon and a droidtable.org link; `AboutLoader`/`AboutTest`; the owner's phone check passed 2026-12-11).
  Fixed with it: `New-EnginePackage.ps1` collected no dependency copyright files since the vcpkg triplet rename (it
  looked for `*_arm64-android-droidtable.list`, the install has `-darkdroid`); it now matches any arm64-android list,
  fails when there is none, and the package carries all 36 license files again. Still open: a release build type and
  signing, and mirroring the dependency source archives before distributing an APK. The repeatable release-compliance
  checklist (tag, build from the tag, license-payload verification, release assets with corresponding source) is
  `docs/release.md` (added 2026-12-18).
- Retouch wavelet scales like desktop (retouch.c "wavelet decompose", decided 2026-12-15: the decompose bar lives in the
  "Edit retouch" view, the card shows a one-line summary). Phase 1 done 2026-12-15 (app only): the bar — 17 boxes, bottom
  band = number of scales, top band = merge from, tap = current scale, desktop's colours, the visible-at-zoom top line and
  the has-shapes bottom line —, labels, desktop's "max scale is N for this image size", only the current scale's shapes
  drawn and editable, cut/paste of a scale's shapes; `RetouchScales` (dwt.c `_get_max_scale`/`_first_scale_visible`
  golden-tested) and `RetouchEditor`, `RetouchScalesTest`/`RetouchTest`. Phase 2 done 2026-12-15: "display wavelet scale" with the "preview single scale" levels slider and auto levels (automatic on the first display of a detail scale with default levels, like desktop) through `dd_host_render_retouch_scale` and a retouch.c engine guard — fork dd.52 (pushed and pinned 2026-12-15), protocol 20, `docs/native-engine.md` "Retouch wavelet scales"; owner's phone check of both phases passed 2026-12-15.
- New instances get desktop's new-instance defaults (2026-12-15, owner's report: exposure +0.7 EV instead of 0): the engine
  computes the defaults for the new instance's multi_priority (`dd_host_module_defaults` priority, protocol 21, dd.53 pushed
  and pinned, adapter-only); `tools/Test-HostInstanceDefaults.ps1` ALL PASS; `EngineWorkerTest`. Also fixed: a new or duplicated
  instance without a mask showed its mask button as active (its explicit default blend counted as a mask edit).
  Agent phone check passed (Exposure 2: 0 EV, mask button not highlighted); owner's phone check passed 2026-12-15.
- Fixed 2026-12-11 (owner's report): in portrait a zoomed photo in the retouch editor painted over the menu bar; the canvas
  of the retouch, mask, graduated density, perspective and rotate editors is clipped to its bounds (`clipToBounds`).
  The owner's phone check passed 2026-12-15.
- Zoom limit like desktop (decided with the owner 2026-12-15): 1600 % of the image's pixels instead of 8x the fit, double-tap
  to 100 % and back, the zoom shown in percent; the 1:1 width comes with each preview (`dd_host_preview_full_size`, in the
  dd.52 package, protocol 20). `ViewTransformTest`, `PreviewStatusTest`, `EngineWorkerTest`; agent phone check passed
  (double-tap shows a sharp 100 %); owner's phone check passed 2026-12-15. `docs/native-engine.md` "Zoom limit and double-tap".
  The full-screen editors (masks, retouch, graduated density, rotate, perspective) got the same limits, the percent
  label and sharp zoomed renders of their photo with the same edits and focus (`EditorZoom`, `editorZoomChanged`);
  their "1:1" fit button is now "Fit". `EditorZoomTest`, `ZoomDetailTest`, `PreviewStatusTest`; agent phone check
  passed (retouch, rotate, perspective sharp at 100 %); owner's phone check passed 2026-12-15.
- Tablet/large-screen layout and a real-folder run on a tablet; unsaved Darkroom edits are not part of an export.
- Rotate and perspective: the open differences to desktop (EXIF lens defaults, saved drawn lines, structure on the
  linear buffer, rotation sign/units, log sliders, original-format crop drag, ...) are listed under the module's
  Step 5 entry ("Open differences to desktop darktable 5.6.2", 2026-11-22).
- CR3 and other non-TIFF containers: no thumbnails and no EXIF orientation (rotate/flip disabled while Auto).
- Fixed 2026-11-21 (owner's Signal JPEG `signal-2026-11-21-12-07-56-681.jpg`, no EXIF at all, flip=auto): a non-RAW
  image without a readable EXIF orientation now resolves "auto" to ORIENTATION_NONE, exactly what the engine does
  (exif.cc leaves `img->orientation` at zero when no tag is found) — before, `imageOrientation` stayed null and the
  rotate-and-perspective controls stayed locked with "rotation can be changed once the preview is shown" forever;
  `ImageOrientation.fromExifTag` maps tag-absent + non-RAW to NONE and keeps an unparseable RAW container unknown;
  870 JVM tests green, phone render+edit of the file succeeds through the debug harness.
- Fixed 2026-11-21 (folder picker showed "Dieser Ordner kann nicht verwendet werden" for every folder on the
  Fairphone 6): DocumentsUI refuses to grant a tree that overlaps an already-persisted grant — the remembered
  folder, its parent and its children all got the disabled "DIESEN ORDNER VERWENDEN" button. The app now releases
  the old persisted grant in `DarkroomViewModel.prepareFolderPick()` before launching the picker
  (`DarkroomScreens.kt` calls it from both `onChooseFolder` lambdas); the stored tree is cleared so a cancelled
  pick simply re-asks next time. Robolectric test `DarkroomViewModelFolderPickTest` (grant released + re-pick of
  the same tree works), 872 JVM tests green; phone-verified end to end: with the grant held, tapping
  "Folder: Documents/Droidtable" empties the prefs, the picker opens, Documents/Droidtable is selectable again,
  "ZULASSEN" re-grants and the Lighttable lists the photos. (Separately observed on the phone: a stale
  `com.android.externalstorage` process whose `/storage/emulated` view was broken made the provider hide every
  document — `isRestrictedPath` treats the resulting NoSuchFileException as restricted — so the picker listed
  "Keine Elemente" everywhere; force-stopping the provider restored the listing. Environmental, not app-side.)
- Sharpen and local contrast verified against desktop on the device; design questions listed in 5.0.

Compatibility (Step 1d): Bayer/X-Trans/LibRaw coverage, legacy parameter migration, validating 5.6.1, a broad corpus.

Optimization and release (Step 6): latency and memory measurements, the app-path latency gap, preview scaling and memory
limits, install size, lifecycle stress, GPU (only after CPU correctness), automated round-trip tests, the compatibility
suite for every darktable upgrade, and GPL distribution compliance.

Standing facts:

- Desktop scope is darktable 5.6.1 or later; the engine is pinned to 5.6.2.
  5.6.1 compatibility is assumed at the user's request, not tested.
- The three fixtures are private (local testing only); see
  `compatibility/fixtures.json`.
- Project-owned source is GPL-3.0-or-later (`COPYING`); the former Apache-2.0
  text is in `LICENSES`.
- The Kotlin package and namespace are `droidtable`; the application ID is `droidtable.app`
  (Android requires at least two segments, so a bare `droidtable` is impossible; chosen
  with the owner on 2026-10-24).

- **Kotlin testing rule:** every piece of Kotlin app code needs a unit test in the same
  change (`.\gradlew.bat testDebugUnitTest`); see `docs/development.md`. This applies to
  all steps from Step 4 on, including the 4c `SidecarStore` and the 4d client code.

Treat checklist items as complete only when their stated evidence exists.

## Step 1: Establish a desktop compatibility baseline

### 1a. Pin the target

- [x] Set the minimum desktop version to 5.6.1, with later releases in scope.
- [x] Select an exact engine baseline within that scope.
- [x] Resolve its release tag to an exact source commit.
- [x] Record the target in `compatibility/darktable-target.json`.

The desktop compatibility scope is darktable 5.6.1 or later. The initial native
engine baseline remains pinned to 5.6.2 for reproducibility, not as the minimum
desktop requirement. Later releases require explicit compatibility validation;
the version range is not a promise that unknown future histories will work.
Engine baseline changes require explicit review and baseline regeneration.

### 1b. Define the contract and fixtures

- [x] Document supported behavior, failure behavior, and round-trip expectations.
- [x] Define a fixture inventory in `compatibility/fixtures.json`.
- [x] Keep local photographs and generated artifacts out of Git by default.
- [x] Obtain the first local RAW/XMP pair and record its supplied provenance.
- [x] Populate the inventory with actual asset paths and SHA-256 hashes.
- [x] Confirm the producing desktop version and usage permission: the supplied
  sidecar was last saved by 5.6.2; local testing is authorized, publication is not.

### 1c. Generate desktop references

- [x] Verify a desktop `darktable-cli` installation is 5.6.1 or later and record
  its exact release. Keep reference outputs separated by desktop version.
- [x] Create a repeatable reference-render command or runner using that release's
  supported options.
- [x] Use isolated config/cache/library state, CPU-only processing, and no
  user-specific presets or styles.
- [x] Fix output format, bit depth, dimensions, output profile, and rendering intent.
- [x] Record effective settings, executable/build identity, asset hashes, logs,
  output hashes, and operating environment.
- [x] Verify repeated preview exports agree and original assets remain unchanged.
- [x] Generate full-resolution references and verify their repeatability.

### 1d. Expand the baseline

- [ ] Cover Bayer and X-Trans RAWs, plus a format handled through LibRaw.
- [x] Exercise the available baseline on 5.6.2; record 5.6.1 as an explicit,
  unverified assumption at user request. Do not block this spike on obtaining 5.6.1.
- [ ] Validate 5.6.1 separately when available; add later releases as tested.
- [x] Cover multiple module instances, custom order, and masks. Two
  user-supplied Canon fixtures (`canon-cr2-masks-7894`, `canon-cr2-masks-8136`)
  cover brush/ellipse/circle drawn masks, drawn+parametric blending, retouch,
  multiple named instances, a custom order, crop, lens, toneequal, and
  denoiseprofile. Desktop references match the engine bit-for-bit. Two
  caveats: a parametric-only mask is not yet exercised, and IMG_8136 needs the
  Lensfun database in `install\share\lensfun` (copied from MSYS2).
- [ ] Cover legacy migration (older module parameter versions).
- Per-module and per-feature coverage, with the RAW file used for each, is
  tracked in `docs/test-coverage.md`.
- [x] Add unknown-module/future-version probes and missing-companion guard cases.
  Native 5.6.2 still exports the unsupported histories; explicit rejection is an
  Android-adapter requirement, not an upstream guarantee.
- [x] Generate and render 20 synthetic history fixtures from the Canon source.
  All final paired exports match exactly, but one initial pair differed by one
  16-bit sample code value; preserve that observation.
- [ ] Obtain a representative multi-source corpus before claiming broad
  compatibility; 20 variants of one photo do not satisfy that coverage goal.
- [x] Define numerical comparison tolerances using measured desktop/ARM results;
  do not assume bitwise equality across architectures. Measured input: on
  IMG_8136, desktop darktable's denoiseprofile output depends on the thread count
  (1 thread vs all threads: 15% of samples differ, max 22/65535). Repeated
  multithreaded desktop renders also differ by up to 1/65535 on 0.5% of samples.
  Phones with other core counts will therefore not match a desktop reference
  bit-for-bit, even on the same architecture.
  The policy is defined in `compatibility/comparison-policy.json`: mean and
  RMSE at most 64, at most 0.01% of samples off by more than one 8-bit level,
  and at most 0.001% off by more than four levels. Max error is reported but
  not enforced, because gamut-clipping discontinuities make it unbounded.
  Measured on the Fairphone 6 for all three fixtures at preview and full
  resolution.

**Exit gate:** a reproducible desktop reference corpus with explicit expected
behavior. Initial Android work may use the first pair, but broad compatibility
claims require the expanded corpus.

The recorded 1d subset is complete, not the full coverage gate. Same-camera native
mask, instance, and ordering fixtures are unfinished work, not source-asset blockers.
See `docs/compatibility.md` for local evidence, commands, and deferred items.

## Step 2: Prove native engine reuse

Execute these milestones in order. Each has its own evidence gate; a host build or
JNI smoke test alone does not establish an Android darktable port.

### 2a. Audit the pinned source and define the engine boundary

- [x] Trace CLI initialization, native import/XMP load, export, and cleanup.
- [x] Identify GTK/build coupling, module discovery/ABI, and generated code.
- [x] Classify dependencies and define a proposed read-only adapter contract.
- [x] Record source evidence, risks, and next implementation gates in
  `docs/native-engine.md`.

**Exit gate:** a source-backed implementation map, not a speculative SDK API.
Complete as a source audit; it does not claim runtime separation has been built.

### 2b. Acquire pinned source and build the desktop baseline

- [x] Prepare source-reviewed Windows setup/build/comparison instructions in
  `docs/desktop-source-build.md`; host setup is now executed.
- [x] Obtain the exact source commit with pinned recursive submodule revisions;
  verify the detached checkout is clean and retain acquisition evidence.
- [x] Establish a user-writable host toolchain and required development dependencies;
  record versions and verify C/C++ compilation, linking, and execution.
- [x] Build upstream CLI, core, plugins, and resources with desktop dependencies intact.
- [x] Record source/compiler/dependency/configuration identities and build logs.
- [x] Render preview/full resolution and compare with installed 5.6.2 references:
  both pairs repeat exactly and both cross-build comparisons have zero pixel error.

**Exit gate:** a repeatable source-built CLI render with measured differences.

### 2c. Implement a read-only host engine and fault-contained worker (host only)

- [x] Establish the user-approved GPL-3.0-or-later project license before linking
  the adapter, preserving prior license text and third-party notices.
- [x] Implement explicit initialize, open RAW/XMP, render-to-file, close, and shutdown.
- [x] Use native processing/history; do not expose upstream structs as an app API.
- [x] Serialize engine calls and document ownership, handles, and lifecycle limits.
- [x] Reject unknown modules/future versions explicitly, including Step 1d negative
  cases. The first validator rejects legacy versions, masks, custom order, and
  multiple instances rather than promising unsupported compatibility.
- [x] Compare with the source-built CLI and exercise repeated image lifecycles:
  two original preview/full cycles and two changed-sidecar preview cycles agree.
- [x] Preflight required bundled resources and module directories, verify PNG
  module discovery, expose status/stage and darktable decoder status, and stage
  PNG writes before publication. Later pixel-pipeline and writer failures remain
  indistinguishable because upstream export returns only a boolean.
- [x] Audit pinned upstream fatal/global paths and record the embedding limit:
  `dt_init` changes process signal/exception handlers, and reachable allocation,
  invalid-resource, `ashift` processing, and headless database paths call
  `exit`. A truncated-RAW probe confirms decoder-stage/native error reporting.
- [x] Demonstrate host-side containment: invalid WB preset data terminates a
  child with code 1 while the test supervisor survives and launches two fresh
  workers; verify missing-resource, truncated-RAW, and output-path failures.
- [x] Classify failures wherever the pinned API supports it: invalid inputs and
  sidecars, missing resources/modules, decoder/load status, memory/load status,
  and output-file errors. Report later native-export failures generically and
  retain logs because upstream exposes only a boolean at that stage.
- [x] Turn the smoke harness into a documented, versioned host-worker request/
  response contract with a structured result, bounded inputs, captured native
  logs, exit/crash detection, and a clear restart policy. Do not load the engine
  in the supervising process. Android transport is not part of this task.
- [x] Exercise worker-level timeout/cancellation policy and restart after a
  fatal child exit; distinguish an unsupported history rejection from worker
  failure. Same-process engine reinitialization remains unsupported.

**Exit gate:** a host supervisor can send a bounded render request to a separate
native worker, receive a versioned structured success/error result, detect a
fatal exit, and successfully restart the worker. Pixel output still matches the
source-built CLI. GTK linkage is permitted at this stage. Android service/IPC
is intentionally excluded and is wired in Step 2h. The C ABI, host-worker
protocol, supervisor, and process-level regression tests are documented in
`native\host\README.md`.

### 2d. Separate desktop UI and prove a GTK-free host target

- [x] Build a dependency/call map for the adapter's exercised import, history,
  and export paths; identify GTK references in shared headers and mixed modules.
- [x] Separate only the required UI and processing surfaces, preserving native
  processing, module state, order, and existing history validation behavior.
  - [x] Core `lib_darktable` builds and links without GTK (engine-only branch
    `droidtable/5.6.2`).
  - [x] Engine-mode plugin build for the fixture's 11 operations (`rawprepare`,
    `demosaic`, `colorin`, `colorout`, `gamma`, `temperature`, `highlights`,
    `channelmixerrgb`, `exposure`, `flip`, `sigmoid`) plus the export
    format/storage plugins. Guard `gui_*` callbacks; they are `OPTIONAL`, so the
    loader stores NULL and the module ABI (version 25) is unchanged. Audit the
    processing paths for `gui_data`/picker/histogram reads, such as the
    `exposure` deflicker cache, and keep the headless fallbacks identical.
  - [x] Remaining IOP modules in engine mode (separate step), so that module
    list, default order, and history validation match desktop. All 93 IOP
    plugins build without GTK; none imports a GTK DLL.
  - [x] The normal GTK desktop build from the same branch compiles (894 build
    steps, 0 failures). Its darktable-cli renders the fixture bit-identically
    to the pristine build. This only holds with the same compiler flags:
    `BINARY_PACKAGE_BUILD=OFF` (`-march=native`) changed 6.5% of samples.
  - [x] Compare module list/versions/order and history validation results
    between the engine and desktop builds, after all modules build.
    `tools\Compare-ModuleSignatures.ps1` finds all 93 modules identical: module
    and ABI versions, params sizes, all 948 introspected fields (types,
    offsets, min/max/defaults, enum values), and `sizeof(dt_iop_module_t)`. The
    engine regression suite still passes with all 93 modules loaded.
  - [x] Fixture render check: the engine smoke build, loading only the 13
    engine plugins, renders preview and full resolution (2 cycles)
    bit-identically to darktable-cli, with no GTK DLL loaded at runtime.
- [x] Build the host worker against the separated target without linking GTK or
  creating fake GTK stubs; retain the required desktop resources/modules.
- [x] Repeat preview/full and changed-sidecar comparisons, then inspect the
  worker's dynamic dependency closure and startup logs.
  `tools\Test-EngineHostAdapter.ps1` runs the full adapter/worker suite on the
  engine build: 7/7 renders are bit-identical, all 9 rejection cases and the
  worker fatal-exit/timeout/restart cases behave as on desktop, and no GTK DLL
  is loaded.

**Exit gate:** the supervised host worker renders the fixture with no GTK
dependency and matches the source-built desktop reference. This gate tests
whether a portable engine boundary is practical; reassess scope if separation
requires broad upstream rewrites or changes processing results.

The first isolated CMake split experiment compiled the selected core objects
but failed to link: GTK/UI references remain in mixed core files, and module
sources are still GUI-coupled. Its configure/build logs and source evidence are
recorded in `docs/native-engine.md`. Keep the experiment in its separate pinned
worktree; do not treat this partial target as GTK-free or production-ready.
The follow-up fixture-scoped probe found UI code in 10 of the fixture's 11
operation sources and substantial unresolved UI references in shared core
files. The next 2d experiment must establish the shared-header/core boundary
and build an engine-only plugin variant with GUI implementations excluded
before a module-only split can be meaningful. The module loader currently
resolves optional GUI callbacks alongside processing callbacks, and the
existing module ABI is version 25. The first no-GTK-include build attempt now
fails compilation in 76 core source objects due to GTK-dependent shared
headers and GUI code still mixed into core sources; no GTK-free target has been
built. A small cleanup of three unused GTK includes did not materially reduce
the failure set, confirming that core/UI header and source boundaries must be
designed rather than handled as include substitutions. Details and measured
counts are in `docs/native-engine.md`.

**Progress:** the engine-only `lib_darktable` now compiles and links without
GTK. Failures went from 76 objects to 0, and no GTK/GDK/ATK DLL appears in the
import closure. This was done with GUI guards, opaque types, and a small set of
behavior-exact headless inlines. The next units are:

- engine-mode IOP plugins (guarding their `gui_*` code)
- the GTK-free host worker
- the pixel comparisons

### 2e. Establish the Android native toolchain

- [x] Select/install a user-local Android NDK compatible with the project AGP,
  record NDK/CMake/API-level versions, and avoid system-wide changes.
  NDK r29 (29.0.14206865) and CMake 3.31.6 live in
  `D:\privat\Programming\droidtable-build\android-sdk`. The ABI is `arm64-v8a`
  and the minimum API is 35 (Android 15), by user decision; `app` `minSdk`
  is 35. The test device is a Fairphone 6.
- [x] Cross-compile a minimal C/C++ `arm64-v8a` shared library and load/run it
  on an available emulator or physical device. `tools\Test-AndroidToolchain.ps1`
  builds `native\toolchain-check` (libc++_shared, exceptions, threads,
  OpenMP), pushes it with adb, and runs it on the Fairphone 6 (SM7635, Android
  16 / API 36). The run passes: 8 hardware threads, 8 OpenMP threads, and the
  C++ runtime works across the library boundary.
- [x] Verify ABI/API-level, C++ runtime, linker, and packaging requirements.
  All binaries are AArch64 with 16 KB LOAD alignment (required on Android 15+
  devices), including `libc++_shared.so` and `libomp.so`; the test phone itself
  uses 4 KB pages. Every needed library either ships with the app or is an
  Android system library. Decisions: link against the shared C++ runtime
  (`c++_shared`), and ship one shared `libomp.so` for the core and all plugins
  rather than linking OpenMP statically into each library.

**Exit gate:** a verified Android toolchain and executable ARM64 native test;
this does not yet build or render darktable.

### 2f. Cross-build the engine, dependencies, and modules

- [x] Derive a transitive dependency/build-generator matrix from the successful
  host build; separate build-host tools from Android target libraries.
  `native/android/vcpkg.json` lists the target libraries. The host tools are
  MSYS2 MinGW-UCRT (vcpkg host triplet `x64-mingw-dynamic`) plus perl,
  xsltproc, intltool, and msgfmt for darktable's own build. curl was dropped:
  its only users are not part of the engine.
- [x] Cross-build required image codecs, GLib-family libraries, color/profile
  dependencies, RawSpeed/LibRaw paths, and the GTK-free core for ARM64.
  `tools\Build-AndroidDeps.ps1` builds 50 shared libraries with vcpkg, all
  16 KB aligned with unversioned sonames. It uses overlay ports for potrace
  (missing from vcpkg), lensfun (arm restriction), and meson/glib
  (Windows-host cross fixes).
- [x] Build core/modules from one pinned darktable revision with a compatible
  module ABI and an explicit CPU-only feature set. `tools\Build-AndroidEngine.ps1`
  builds `libdarktable.so`, all 93 IOP plugins, the PNG format, and the smoke
  tool from `droidtable/5.6.2` (OpenCL and optional formats off).
- [x] Resolve Android platform differences with minimal, documented patches;
  preserve upstream history and run link/symbol/size checks. Patches:
  - pthread cancellation is absent in bionic;
  - clang flags additional unused helpers;
  - curl is optional in engine builds;
  - a `stat` macro collision in the host adapter.

  All 97 binaries are AArch64 and 16 KB aligned, and every needed library is
  shipped or part of the system.
- [x] **On-device render** (`tools\Test-AndroidEngine.ps1`, Fairphone 6):

  | Fixture | Preview | Full resolution | Peak RAM |
  | --- | --- | --- | --- |
  | sample1 | 8 s | 27 s | 2.2 GB |
  | IMG_7894 | 36 s | 44 s | 1.4 GB |
  | IMG_8136 | 14 s | 20 s | 2.3 GB |

  All renders pass the measured tolerance policy in
  `compatibility/comparison-policy.json`. ARM vs x86 differences come from libm
  (1-ulp `powf`/`expf`/`logf` differences, amplified by sigmoid; FMA was ruled
  out) and from gamut-clipping discontinuities.
- [x] Strip the build-machine RUNPATH (`D:/...`) that meson writes into 21
  dependency libraries; bionic warned "unable to normalize" and ignored it.
  `tools\android\strip_elf_runpath.py` removes RUNPATH/RPATH entries in place;
  `Build-AndroidDeps.ps1` runs it after every vcpkg install, and
  `New-EnginePackage.ps1` rejects any remaining entry. The package renders all
  fixtures at preview and full resolution with unchanged metrics and no linker
  warnings.

**Exit gate:** a linked ARM64 worker and required modules/resources with an
audited target dependency closure; no Android UI or sidecar write path yet.

### 2g. Fork darktable, track engine changes, and package engine builds

The darktable changes from 2d and 2f exist only in a local branch. The process
is defined in `docs/darktable-fork.md`.

- [x] Define the fork, branch, tag and commit rules, the Droidtable pin, the
  engine package format, and the upstream release adoption procedure with its
  validation gate (`docs/darktable-fork.md`).
- [x] Prepare the local checkout: remote `upstream` for darktable-org, patch
  queue branch renamed to `droidtable/5.6.2`.
- [x] Move the reusable GTK-guard helpers from the chat session into
  `tools/engine-port`, so future upstream updates can use them.
- [x] Add `engineSource` to `compatibility/darktable-target.json` and build a
  verified engine package with `tools\New-EnginePackage.ps1`.
- [x] Create the GitHub fork `droidtable/darktable` (public, master only;
  created through the GitHub API with the user's git credential at the user's
  request). Upstream workflows stay disabled, as GitHub does for forks.
- [x] Push `droidtable/5.6.2`, tag `droidtable-5.6.2-dd.1` and the base tag
  `release-5.6.2` to the fork; the pin's status is `published`.
  `New-EnginePackage.ps1` checks that the fork serves the tag at the pinned
  commit and refuses unpublished pins unless `-AllowUnpublished` is given.
- [x] Cache the Android dependency builds: `Build-AndroidDeps.ps1` uses a
  vcpkg file binary cache (`droidtable-build\vcpkg-binary-cache`, 51 packages,
  87 MB). Measured: cold build 252 min, restore into an empty install 1.5 min
  with byte-identical libraries. The rebuilt dependencies render all fixtures
  on the device with unchanged metrics.
- [x] Decide package publishing and upstream proposal (the user delegated both
  decisions). Packages are published as pre-releases on the fork tag with
  license texts, `SOURCES.md` and a Droidtable source archive (the Droidtable
  repository is public — github.com/droidtable/Droidtable, verified 2026-12-18 —
  so the repo at the packaged commit is the corresponding source; the archive is
  kept as a pinned snapshot) (`tools\Publish-EnginePackage.ps1`). The
  engine target is proposed upstream in stages after Step 2i and one upstream
  release adoption. Rationale in `docs/darktable-fork.md`.

**Exit gate:** every darktable change is in the public fork, the app pins one
tagged fork commit, and an engine package can be rebuilt from that pin.

### 2h. Package native modules/resources and add Android worker IPC

- [x] Define Android-safe module registration/loading and private resource paths,
  not desktop directory assumptions (done: `EngineResources`, verified on the
  Fairphone 6; see `docs/native-engine.md`, "Android module and resource layout").
- [x] Package required camera, color, lens, noise-profile, and other resources;
  validate them at worker startup with actionable diagnostics (done:
  `EngineResources` diagnostics reach the UI as `startup-error`; native preflight in
  `dd_host_initialize` unchanged).
- [x] Drop dependency libraries the engine provably never loads (13 libraries,
  about 75 MB uncompressed; list in `compatibility/engine-excluded-libraries.json`).
- [x] Keep the APK small (done 2026-10-24): `arm64-v8a` only, libraries stripped at
  packaging (`New-EnginePackage.ps1`, `-NoStrip` to keep symbols), 13 unused libraries
  dropped. Debug APK 17.4 MB (was 255 MB of libraries), 45 MB installed in `/data/app`
  plus 15.6 MB of extracted share data. Not done, deliberately: compressing the
  extracted share data (10 MB, small); an App Bundle (Step 6).
- [x] Add a minimal Kotlin engine service in a dedicated `:engine` process.
  Load JNI/native code only in that process; expose a versioned Binder/IPC
  request/result contract to the UI process (done: AIDL protocol v1,
  `EngineService`, `EngineWorker`, `libdroidtable_jni.so`).
- [x] Keep native handles and parameters inside the engine process; stage
  Storage Access Framework inputs/outputs safely and preserve URI permissions
  (done: descriptors only cross the boundary, `SafRequests`; the UI process calls
  `takePersistableUriPermission` when the user picks a file, in Step 3).
- [x] Detect service death, fail the active request explicitly, restart cleanly,
  and verify the UI remains alive after a native worker fatal exit (done, with
  a real darktable `exit(1)` on the Fairphone 6).

**Exit gate (met 2026-10-24):** Android initializes the real ARM64 engine in the isolated service,
opens the supplied RAW/XMP, and the UI process survives/reports worker death.
This pulls forward only the minimal Kotlin service/JNI boundary from Step 3.
Evidence and decisions: `docs/native-engine.md`, "Engine service and JNI boundary".

### 2i. Render and compare on a physical Android device

- [x] Render the existing preview and full-resolution references on-device
  (done through the app path, 2026-10-24: `tools\Test-AndroidApp.ps1`, all 3
  fixtures at 2048 px and full size within tolerance; see `docs/native-engine.md`).
- [x] Measure pixel errors, memory, latency, failures, and repeated image lifecycles
  (done: `tools\Test-AndroidResilience.ps1`; the app-path latency gap is tracked in Step 6,
  "Investigate the app-path latency gap").
- [x] Probe the output descriptor before rendering (done: a read-only output now
  fails in 7 ms with `io-error`, nothing is rendered).
- [x] Calibrate preview/full-resolution ARM tolerances deferred from Step 1d (done in 2f; `compatibility/comparison-policy.json`).
- [x] Verify original assets remain unchanged and unsupported history fails explicitly
  (device-side SHA-256 of RAW and XMP checked after every render; unsupported history
  and seven other bad inputs are part of `tools\Test-AndroidResilience.ps1`).
- [x] Exercise service process death/restart during initialization, decode, and
  export; confirm errors/logs reach the UI without terminating it
  (done: `tools\Test-AndroidDeath.ps1`; reasons such as "killed by signal 9" or
  "exited by itself with status 1" reach the UI; a hung engine is ended after the
  request timeout, default 5 minutes).

**Exit gate (met 2026-10-24):** actual darktable modules render a desktop edit on Android without
a display server or GTK initialization, and the app survives worker failure.
Engine separation was not too invasive. Evidence: `docs/native-engine.md`.

**Step 2 is complete.** Carried forward, tracked in Step 6: the app-path latency gap,
memory budget, per-device performance; not done in Step 2: the Windows-only suites for
5.6.1/X-Trans/legacy migration (Step 1d items stay open).

## Step 3: Establish the Kotlin Android shell

- [x] Replace the Java starter with Kotlin and Jetpack Compose (done: `MainActivity`,
  `droidtable.ui.PreviewScreen`; Compose BOM 2025.04.01, Material 3, dark theme).
- [x] Migrate package declarations, Android namespace, application ID, manifest,
  resources, tests, and any JNI naming consistently to `droidtable` (done: namespace
  `droidtable`, application ID `droidtable.app`, JNI class names in `droidtable_jni.c`; the
  engine package was rebuilt for it and the three fixtures re-verified on the Fairphone 6).
- [x] Keep Groovy Gradle scripts unless a separate DSL migration is justified (done: `build.gradle`,
  `app/build.gradle` and `settings.gradle` stay Groovy; the Compose plugin was added in Groovy).
- [x] Connect the Compose UI to the Android engine service from Step 2h using
  IPC; keep JNI/native handles out of the UI process (done: `PreviewViewModel` uses `EngineClient`).
- [x] Keep native pointers and binary parameter layouts out of UI code (the UI sees only
  `RenderRequest`/`EngineResult`).
- [x] Run rendering off the UI thread; define ownership, cleanup, and cancellation (done:
  `Dispatchers.IO`; the view model owns client, descriptors and preview file; `EngineClient.cancel`
  completes the request with `cancelled` and ends the engine process, since a native render cannot
  be interrupted).
- [x] Support user-selected files through Android's Storage Access Framework (done:
  `OpenDocument`, persistable read grants, descriptors passed to the engine; no local staging is
  needed because the engine reads descriptors).
- [x] Verify the Compose flow on the phone (done 2026-10-24, Fairphone 6: picked IMG_7894 and
  its XMP in the system picker, cancel gives `cancelled` and the UI stays alive, rotating during a
  render keeps the state, the preview 1366 x 2048 px appeared after 49.6 s).
  A **Render full** button (full-size render, 2009 x 3011 px in 58 s on IMG_7894) was added afterwards.

**Exit gate (met 2026-10-24):** the Kotlin app selects a RAW/XMP pair and displays a native preview.
A minimal shell can accompany Step 2, but a full editor should wait for its gate.

## Step 4: Prove sidecar round-tripping

Starting point: the engine is read-only (`dt_exif_xmp_read`, `write_sidecar_files=never`,
read-only descriptors). Step 4 adds a native write path, a narrow mutation API and a safe
save protocol. Editing controls stay in Step 5. Order: 4a -> 4b -> 4c (pure logic can run
in parallel with 4b) -> 4d -> 4e.

### 4a. Contract and test oracle (no engine code)

- [x] Specify the XMP semantic model that must survive: history and `history_end`; per item
  `operation`, `modversion`, `multi_priority`, `multi_name`, `enabled`, params,
  `blendop_params` and version; masks and `masks_history`; `iop_order_version` and list;
  in-scope metadata (defined in `docs/compatibility.md`, Step 4a.1).
- [x] Add a semantic XMP comparator (parse and compare the model, not bytes) and its policy
  in `compatibility/comparison-policy.json` (`tools/compare_xmp_semantics.py`).
- [x] Decide no-op behavior, supported edits, and unsupported-history rejection policy
  (specified in `docs/compatibility.md`, Step 4a.3; owner decisions recorded).

### 4b. Desktop-host proof (Windows, existing host)

- [x] Extend the C ABI (`native/host/droidtable_host.h`) without exposing upstream layouts:
  `dd_host_write_sidecar` (native `dt_exif_xmp_write` / `dt_image_write_sidecar_file`),
  a history/compatibility report, and a narrow mutation such as `dd_host_set_module_params`
  for exposure and local contrast through native `dt_dev_add_history_item`.
- [x] Reject unsupported or lossy histories before creating caller-visible staging output.
  Serialization may use an engine-private candidate, which is deleted on rejection.
- [x] Tests: desktop XMP -> host no-op write -> semantic diff is empty; render matches the
  desktop reference within tolerance; exposure and local-contrast changes -> write ->
  `darktable-cli` reload -> render matches the host render.
- [x] Cover all three fixtures plus the masks, instances and custom-order cases (likeliest
  to lose data). Prove no hidden state is added on open (auto-applied presets/history).
- [x] Prove writes stay in the isolated in-memory library and never touch the user's sidecar.

**4b.3 resolution (2026-10-25):** empty import flags with automatic XMP writing
disabled caused creator/copyright loss. Mask-point differences were compression
only, with identical decoded bytes. The old preflight used the wrong native
serialization path and compared intentional edits against unchanged originals.
It is replaced by semantic validation of the actual `dt_exif_xmp_write`
candidate seeded from the selected sidecar snapshot. Expected state permits
only explicitly requested module params/history and a native current-hash
update; timestamps and other hashes, metadata, order, masks, and blending stay
unchanged. Automatic sidecar writes remain disabled. No engine-fork or pristine
source changes were needed.

`Test-HostAdapter.ps1` passed 25 host cases, 11 original pixel comparisons,
and three bit-exact desktop reload comparisons (no-op sample1, exposure +0.5 EV,
and local-contrast detail +0.2). Both edits measurably changed the image and
append one history item; repeating identical params adds none. No-op semantic
comparisons pass for all three fixtures, including masks/custom order. A
synthetic multilingual rights field is safely rejected with status 9 and no
caller-visible output; original RAW/XMP hashes are unchanged. Reload comparisons
use identical thread counts, not a relaxed pixel tolerance.
Evidence: `compatibility\local\host-adapter\20261025T180419223Z-a21eda65f8f64074b2d2680aea4649cf`.
Native semantic unit tests, 13 Python comparator/probe tests, and targeted GTK-free
host exposure/local-contrast save checks also pass. Android saves, new-instance
creation, and the remaining coverage/isolation checks are not implied by this
host proof. Historical failing reports remain under
`compatibility\local\host-adapter\20261025T134922226Z-3cf2e84e37d64be4865edd42cf8751f0`.

**4b.4 completion (2026-10-25):** the expanded suite passed 29 host cases,
11 original render comparisons and nine exact saved-XMP desktop reload
comparisons: no-op for all three fixtures, exposure/local-contrast from 4b.3,
and masked named exposure priorities 1/2 in IMG_7894 and 1/3 in IMG_8136.
The four new edits exercise custom order, drawn+parametric and drawn-only masks
and all measurably change pixels. Independent semantic checks preserve all other
instances/names, full mask histories, blend params, metadata and module order.
Before each of the six edits, submitting original params initializes native
edit state with `DD_NO_CHANGES`; history/mask/order reports and six serialized
initialization snapshots remain unchanged. This rules out hidden default or
preset history on opening edit state for the current fixtures.

The new invariant exposed a host-reporting bug: a loaded develop context's
internal order classification was reported as version 0 instead of persisted
version 4. The report now uses the same persisted order lookup as the native
XMP writer; no darktable processing behavior was changed.
Evidence: `compatibility\local\host-adapter\20261025T204910034Z-ae386b000b9d40c8b2c38293b620a601`.
All original fixture hashes are unchanged and no private XMP candidates leaked.
Fifteen Python comparator/probe tests pass; targeted GTK-free masked edits also
preserve initialization and edited semantics. New-instance creation, broader
fixtures and Android saves remain open.

**4b.5 completion (2026-10-26):** before/after SHA-256, size and mtime snapshots of `compatibility\local\inputs`
and the desktop darktable state (`%LOCALAPPDATA%\darktable`, `%APPDATA%\darktable`,
`~\.config\darktable`) must be identical after the whole suite, including
rejection and failure cases; work directories must hold no `.db`/lock files and
no leaked `tmp`/`cache` files. A self-test proves the guard detects a rewritten
file and a new sibling file. `result.json` records `writeIsolation`. The gate
can false-fail if desktop darktable runs concurrently; close it first.
Evidence: `compatibility\local\host-adapter\20261026T100210276Z-88bed905a0544266b426eb5962865881`
(16 protected files, 0 changes).

Step 4b is complete on the host.

### 4c. Safe save semantics

- [x] Write to a staging file, validate (re-parse, semantic compare with the in-memory
  history, reopen), and only then publish. Never modify the RAW; treat the original XMP as
  read-only until the staged file validates.
- [x] Add an **in-app save validator** before publish: compare the staged sidecar against
  the opened semantic snapshot and the explicit edit list, reject any unapproved change,
  and surface a recoverable save error. The Python comparator from 4a.2 is a test oracle
  only; it is not shipped or invoked by the app. Keep the validation logic testable on the
  JVM and cover it with unit tests, including no-op, allowed-edit, lossy-change, and malformed
  staged-sidecar cases.
- [x] Document providers (no atomic-replace assumption): backup beside the sidecar
  (`<name>.xmp.droidtable-bak-<timestamp>`) with app-private fallback; conflict detection
  via size, `lastModified` and content hash recorded at open and rechecked before publish;
  publish with a truncating descriptor and keep the backup until read-back verifies.
- [x] Implement as a testable `SidecarStore` in `droidtable.storage` with JVM unit tests and
  a fault-injecting fake provider.
- [x] Decide whether companion files are needed for the 5.6 target (likely none beyond
  `.xmp`) and record it in `docs/compatibility.md`.

**4c completion (2026-10-26):** `droidtable.storage` (pure JVM, no Android classes) holds
`SidecarValidator` (Kotlin port of the 4a.2 oracle: canonical RDF/XMP model, blobs compared by
decoded bytes, DTD/size/blob limits, exactly one approved appended `exposure`/`bilat` history item
with a native 16-byte hash, paths-only rejection reports) and `SidecarStore` (open records size,
`lastModified` and SHA-256; save = validate -> conflict recheck -> backup beside the sidecar
`<name>.xmp.droidtable-bak-<UTC timestamp>` or app-private fallback -> truncating overwrite ->
read-back hash verify -> drop backup; on write or verify failure the original is written back
and verified, and the backup is kept; no edit returns `NoChanges` without writing). The
provider is the `SidecarLocation` interface; a SAF implementation is part of 4d because it needs
`ContentResolver` and cannot be a JVM test. 41 JVM tests pass, including a fault-injecting fake
(truncate-then-fail, corrupt write, failed restore, refused siblings, unreadable read-back,
conflicts by time/size/content) and a parity test that feeds the validator the six real
native-saved sidecars and no-op snapshots from the latest 4b host run (skipped without the
private fixtures). Decision: no companion files are needed beyond the `.xmp` for the 5.6.2 target
(see `docs/compatibility.md`). Not covered: first-sidecar creation when no XMP exists
(`OpenResult.Missing`) and a conflict override; both are product decisions for Step 5.

### 4d. Android integration

- [x] Extend the Binder contract (`EngineProtocol`, `EngineWorker`, `NativeEngine`) with
  `ApplyEdit` and `WriteSidecar` (the engine writes to a staging descriptor; the UI process
  publishes). Done as protocol version 2 (`RenderRequest.edits`, `writeSidecar`).
- [x] Decide edit-session durability: engine death loses in-process history, so keep a
  replayable edit list in the UI process (recommended).
- [x] Rebuild the engine package as `5.6.2-dd.3` (2026-10-26): annotated tag `droidtable-5.6.2-dd.3`
  on the same fork commit as `dd.2` (the darktable queue is unchanged, the Droidtable host adapter
  changed; pushed to the fork), pin updated, package built and used by the APK. Published on
  2026-10-26 as a pre-release (zip, checksum, source archive, manifest):
  https://github.com/droidtable/darktable/releases/tag/droidtable-5.6.2-dd.3
- [x] Add a minimal debug action in `PreviewScreen` ("Exposure +/-, Save XMP").

**4d completion without the phone (2026-10-26):** everything that can be proven on the PC is done;
the package and the phone checks remain.

- **Protocol version 2.** `EngineEdit` (operation, priority, complete native params) is added to
  `RenderRequest.edits`; the new `SidecarRequest` and `IEngineService.writeSidecar` apply one edit
  and deliver the candidate sidecar into a UI-process staging file. New outcome `no-changes`;
  fault stages `edit` and `write`. `EngineProtocol.MAX_EDITS = 1`: one edit per request is what 4b
  proved; raising it needs a host proof of multi-instance history and a generalized validator.
  `EngineWorker.handleSidecar`, `NativeBridge.setModuleParams/writeSidecar` and the JNI entry
  points (`droidtable_jni.c`) are in; the Android cross-build compiles and the library exports them.
- **Durability decision (replayable edit list in the UI process).** The engine keeps no history
  between requests. `EditSession` (UI process) holds the opened `OpenedSidecar` and the pending
  edit; every preview and save replays it on the opened bytes, so an engine that dies mid-edit loses
  nothing. Edits come from the sidecar itself (`SidecarModules`, `ModuleLayouts`: exposure v7 and
  bilat v3 at the pinned layouts) and coalesce per instance; the session is rebased onto the
  published bytes only after a verified save.
- **Save path.** `SidecarSaveFlow` = engine stages candidate (`EngineSidecarStager`,
  `AndroidSidecarEngine` copies the opened bytes to a private file so a concurrent change cannot leak
  in) -> `SidecarStore` validates, rechecks, backs up, publishes, verifies. `SafSidecarLocation`
  implements the provider side; siblings need a granted folder, otherwise the backup falls back to
  `FilePrivateBackups`. `OpenEditableDocument` asks for a persistable write grant on the XMP.
- **Debug action.** `PreviewScreen` shows the exposure of instance 0 with Exposure -0.5 / +0.5,
  Reset and Save XMP; Render uses the pending edit.
- **Tests.** 141 JVM tests (9 skipped on this machine, 132 run) incl. Robolectric tests of the SAF location,
  request builders and the view model's edit state against a fake document provider, and
  parity tests that reproduce the native probes of all six 4b edit cases from the real sidecars.
  Details and gaps: `docs/test-coverage.md` ("Unit-test audit").
- **On the Fairphone 6 (2026-10-26, `tools\Test-AndroidEdit.ps1`).**
  - With the old `dd.2` libraries the edit call failed as designed: `UnsatisfiedLinkError` became a
    `FAILED_UNTOUCHED` report, the XMP stayed intact, the engine survived and later renders worked.
  - With `dd.3`, three fixtures pass 13 checks each (sample1, IMG_7894, IMG_8136; exposure +0.5 EV on
    instance 0): the edit changes the preview; Save XMP publishes a verified sidecar that the
    independent Python oracle accepts as original + one exposure edit; no backup remains; the RAW and
    the fixtures are unchanged; saving again writes nothing (`NO_CHANGES`); rendering the saved XMP is
    pixel-identical to the edit preview. Sample1: save took 0.7 s, previews 25-30 s.
  - **Bug found and fixed by this run:** the engine staged the RAW as `image.<ext>`, darktable wrote
    `xmpMM:DerivedFrom` from that name, and the native semantic check refused the candidate
    (fail-closed; the sidecar was untouched). The engine now stages the RAW under its real display name
    (`RenderRequest.rawName`, `SidecarRequest.rawName`, sanitized; fallback `image.<ext>`), and
    `DerivedFrom` is the one value expected to follow the RAW's name, in the native check
    (`align_derived_from`) and in the Kotlin validator (`rawName`). Windows runs never saw it because
    the staged name equalled the fixture name.
  - Evidence: `compatibility\local\android-edit\20261026T171205760Z` (sample1),
    `...T172154205Z` (IMG_7894), `...T172632607Z` (IMG_8136).

### 4e. Verification and exit gate

- [x] Host matrix from 4b passes on all fixtures.
- [x] Phone: desktop XMP -> Android no-op -> pulled -> desktop render equals the reference.
- [x] Phone: exposure change -> saved XMP -> desktop reload -> render matches the Android
  preview within tolerance.
- [x] Failure injection: external change (conflict), provider write failure, engine killed
  mid-save, unsupported history. The original XMP stays intact and a recoverable backup
  exists in each case.
- [x] Update `docs/native-engine.md`, `docs/test-coverage.md`, `docs/compatibility.md` and
  the status table with the evidence.

**4e completion (2026-10-26, Fairphone 6, engine `5.6.2-dd.3`):**

- Host matrix: passed after the last native change (`host-adapter\20261026T171632070Z-a2d2d41f9dea4e4eb5c4f9fa10d7335d`).
- Android no-op: a save of an untouched desktop XMP reports `NO_CHANGES`; the pulled file is byte-identical
  to the desktop original, so its desktop render equals the reference by construction.
- Edit round trip (`tools\Test-AndroidEdit.ps1`, exposure +0.5 EV): desktop darktable reloads the XMP saved
  on the phone and renders it within the Android tolerance policy of the phone's edit preview: sample1 mean
  error 36.7 / 65535 (85 samples above 256, max 340), IMG_7894 0.096, IMG_8136 0.70 (12 samples above 256);
  none above 1024. All other checks passed for the three fixtures (sample1 re-run clean; the other two
  fixtures' only failed check was a backup file left by the failure test in the shared device folder, an
  artifact fixed in the script).
- Failure injection (`tools\Test-AndroidEditFailures.ps1`, 13 checks): engine killed at the write stage (UI
  survives, report `worker-died`, XMP untouched, retry publishes an oracle-accepted XMP); external change after
  open (`CONFLICT`, the external edit stays byte for byte); provider failure half way through the publish
  (original restored and verified, backup kept and equal to the original); unsupported history
  (future module version: native refusal, XMP untouched). A backup exists whenever a write was attempted; the
  failures before any write (kill, conflict, unsupported) leave the original untouched and need none.
- Not covered, for Step 5: the Compose buttons and the system document picker with a real provider (the
  harness uses file paths), a granted-folder backup beside the sidecar, low-memory kills during a save, edits of
  other modules or more than one instance, first-sidecar creation.
- Fixed on the way: a locked phone makes Android destroy the test activity (`am start` on a secure keyguard); the
  scripts need an unlocked device.

**Step 4 exit gate met:** a desktop edit survives the Android round trip untouched, and a supported Android edit
reloads on desktop with a matching render.

Main risks: lossy native write or reordering (the 4a comparator catches this early),
process-global DB/cache writes, and hidden state added on open.

**Exit gate:** a desktop edit survives Android round-trip, and a supported Android
edit reloads correctly on desktop. Byte-identical XML is not required.

## Step 5: Ship a deliberately small editor

### 5.0 App structure and look and feel (owner decision 2026-10-26, details open)

Decided: like darktable, the app has separate **views** for separate jobs:

- **Lighttable:** organize and browse photos (folders, thumbnails, selection, later ratings and labels).
- **Darkroom:** develop one image (preview, zoom/pan, histogram, before/after, controls, undo/redo, save, export).

Decided: **smartphone first**, with a **tablet/large-screen mode** designed in from the start: the UI is
built on window size classes (Compose adaptive layouts), not on device checks. On a phone the Lighttable and
Darkroom are separate full-screen views; on a large screen they can show more at once (for example a filmstrip or
grid beside the image and a persistent control panel). Rotation, foldables and split-screen follow from the same
mechanism. Phone portrait and landscape are both supported; the tablet layout is not postponed to a later step.

Decided: **the sidecar is never picked by hand.** Opening a RAW opens its XMP automatically when one with the
darktable name exists in the same folder (`<raw file name>.xmp`, for example `IMG_0001.CR2.xmp`). The Step 3/4 "Choose
XMP" button goes away.

Consequences:

- The app needs access to the **folder**, not just the file: a single file from the system picker gives no way to find
  its neighbors. So the app asks the user once for a photo folder (Storage Access Framework tree access with a
  persisted grant). That is the same access Lighttable needs for browsing, and it also provides the parent folder for
  backups beside the sidecar (`SafSidecarLocation` already supports it) and for creating a sidecar.
- When no sidecar exists (owner decision 2026-10-26): the RAW opens with darktable's defaults, like desktop darktable,
  and the **first sidecar is created on the first save**. This is not proven yet (Step 4 only covered existing
  sidecars; `OpenResult.Missing` is reported today), so it needs the proof item below before the UI relies on it.
- Duplicate versions (`<name>_01.<ext>.xmp`) are out of scope until versions are designed; the first version only
  opens the plain `<raw>.xmp`.
- Reading the XMP must keep the Step 4 safety rules (opened snapshot, conflict check, backup, verified publish).

Decided (owner, 2026-10-29): **every darktable module can be added and switched on, like on the desktop.** Today only exposure, local contrast and sharpen are editable, and a module that is not in the history can only be added to the standard module orders. Needed for this:

- Adding a module to a sidecar with a **custom module order** (`iop_order_version` 0, the order list in the XMP is authoritative): insert it where darktable's own order puts it, and write the updated list.
- Module defaults, version and blend state come from the engine instead of hand-written layouts, so no module needs its own Kotlin constants for adding it.
- A module list in the Darkroom (search, groups, on/off) and a generic way to show and edit a module's parameters from the engine's parameter description.
- The validator and the Python oracle learn the same rules; each step is proven against desktop darktable like the existing edits.

Consequences to plan (not decided yet):

- Lighttable needs a thumbnail source. A full engine render takes 25 to 80 s, so thumbnails need the embedded
  RAW preview or a small cached render, never one full render per image.
- darktable keeps its library in a database; Droidtable has none (the engine runs on an in-memory library per
  request), so the folder listing and any cache live in the app. Ratings, labels and tags would be read from
  and written to the XMP sidecar, which also keeps them desktop-compatible.
- Open design questions for the owner: control panel style in the
  darkroom (side panel, bottom sheet or tool strip), progress and low-quality preview while a render runs, dark
  only or also light, how an unsupported edit is shown, and what lighttable operations ship first.

- [x] **Prove RAW without sidecar (precondition for the UI).** On the Windows host first, then on the phone: open a
  RAW with no XMP (default history from darktable's auto-applied presets and workflow), preview, apply one edit, write
  the first sidecar through the safe path, and check that desktop darktable reloads it and renders like the phone.
  Needs: engine open without a sidecar, the semantic validator and `SidecarStore` for "no opened sidecar" (create only
  if still absent, no backup to make, a conflict if one appeared meanwhile), comparison against a desktop-created
  sidecar for the same RAW, and the fixtures' desktop defaults (auto-applied modules differ per darktable version).
  - [x] **Windows host (2026-10-28):** `dd_host_open(raw, NULL)` opens with the default history of a fresh import.
    For all three fixture RAWs, copied alone into a folder: the engine's default sidecar equals the one desktop
    darktable-cli creates (only `import_timestamp` differs), the default render is pixel-identical to the desktop's, a
    first exposure edit writes a sidecar that the independent oracle accepts as default + one edit, desktop darktable
    renders that first sidecar pixel-identically to the engine, and nothing is written beside the RAW
    (`tools\Test-HostNoSidecar.ps1`; evidence `host-no-sidecar\20261028T175525553Z`, `...T175711563Z`).
  - [x] JNI/worker/Binder: pass a missing sidecar (`NativeBridge.open(raw, null)`, `WorkRequest.sidecar` optional,
    `SidecarRequest` without opened sidecar).
  - [x] `SidecarStore` / `SidecarValidator` for "no opened sidecar": the engine's default sidecar is the baseline,
    publish only if the sidecar is still absent (a conflict if one appeared), no backup to make, first-sidecar creation
    through the provider (create the document next to the RAW in the granted folder).
  - [x] **Phone (2026-10-29, Fairphone 6, through the Compose UI):** `nosidecar.cr2` opens with the default history ("No XMP next to this photo yet"), exposure edit, "Create XMP" creates `nosidecar.cr2.xmp` in the granted folder; the sidecar equals desktop's default plus one exposure edit except two floats of `channelmixerrgb` that differ by 1 to 2 ulp (libm, ARM vs x86), and desktop darktable renders it within the Android tolerance of the phone preview (mean 39.4, max 367, none above 1024). Details in `docs/test-coverage.md`.
- [x] Folder browsing, RAW opening, and existing-edit preview (prototype).
- [x] Remember the photo folder across restarts (2026-10-29): `FolderMemory`/`PrefsFolderStore` keep the tree URI and restore it while the system still holds the grant; checked on the phone with a force-stop and restart.
- [x] Zoom/pan of the preview (2026-10-29): pinch, drag, double-tap (`ViewTransform`, JVM-tested; checked on the phone with double-tap and drag). The preview is still the 1024 px render, so zoomed views are soft; sharp zoom needs a render of the visible region, which belongs with the preview-speed work in Step 6.
- [x] Histogram (2026-10-30): RGB histogram, waveform and CIELUV vectorscope (tap the panel to cycle) of the displayed preview; the histogram is log scaled like darktable's default (`Histogram`, JVM-tested), shown at the bottom of the Darkroom when switched on in the new top menubar (Histogram left, Modules right; the module panel is also hidden until switched on). The menubar uses icons (histogram, save, modules); Save moved there from the module panel (2026-10-30). [x] Before/after (2026-11-24): snapshots — menu-bar button next to the histogram opens the snapshot menu (Take snapshot, toggle rows, download-style rollback arrow per row); the split comparison shows snapshot/current with a screen-fixed divider (drag moves it, tap cycles left/top/right/bottom, both sides share one zoom/pan); back gesture or menu deselect exits. Plan and decided behavior in `docs/snapshot-comparison.md`; 961 JVM tests green; owner's check passed 2026-11-24.
- [x] Exposure controls (all desktop parameters).
- [x] Local contrast controls (all desktop parameters: mode, detail, highlights/shadows/midtone range, contrast/coarseness; 2026-10-30).
- [x] White balance and color calibration (2026-10-30): only one sets the white balance; while the CAT is active the white balance coefficients are read-only, adaptation "none" unlocks them; all color calibration tabs; host proof `tools\Test-HostWhiteBalanceCalibration.ps1`, details in `docs/test-coverage.md`.
- [x] Color balance rgb (2026-10-31): all 33 parameters of darktable's v5 module, grouped into the desktop's
  **master**, **4 ways**, and **masks** tabs and sections. Percentage controls retain native float units; tapping a
  slider value permits precise numeric entry over the full hard range. Existing histories retain their params and
  blending; an absent module starts from darktable's neutral defaults and switches on with its first edit.
  JVM coverage: `ColorBalanceRgbTest`, `DarkroomModelTest`, `EngineWorkerTest`; native proof:
  `tools\Test-HostColorBalanceRgb.ps1`: exact sidecars and pixel-identical incremental/HQ desktop reloads for all
  three fixtures, plus display-referred blending on sample1. Engine package dd.8; protocol 4, up to six edited
  modules per request. [x] Phone UI: all three tabs and sections; numeric hue shift and a white-fulcrum value
  beyond the soft range update the preview automatically, save through SAF, and produce exactly the requested
  sidecar. The test used a disposable photo copy; the original was not changed.
- [x] Choice controls (2026-10-31): enum parameters (color calibration adaptation, illuminant, saturation formula, local
  contrast mode, ...) are dropdown menus instead of rows of chips. [x] Owner check on the phone (2026-11-02): the
  dropdowns work as expected.
- [x] Orientation (flip, 2026-10-31): the `Transform` parameter is a row of five action buttons (no toggles): rotate 90°
  counter-clockwise, rotate 90° clockwise, flip horizontally, flip vertically, and Auto (follow the photo's own
  orientation); the current state's name is shown below. Each button is applied to the *current* state exactly like
  darktable's flip module (`do_rotate`, `_flip_h`, `_flip_v`; `ImageOrientation`), so 180°, "no rotation" and the
  transposed states are reached by combining them (every state is reachable; JVM-tested). While the value is Auto, the
  photo's own orientation is read from the RAW's EXIF tag (TIFF-based RAWs; `EmbeddedPreview.rawOrientation`) and
  mapped to darktable's flags; if it cannot be read (e.g. RAF, CR3) rotate/flip are disabled with a note until Auto is
  left (Auto itself still works). Only an existing flip item is edited (darktable's default history always has one).
  Engine package dd.9 (adapter only; fork commit unchanged), protocol 4, up to seven edited modules per request. JVM
  coverage: `OrientationTest`, `ImageOrientationTest`, `EmbeddedPreviewTest`; native proof:
  `tools\Test-HostOrientation.ps1`: exact sidecars and pixel-identical incremental/HQ desktop reloads for the
  orientation values 6, 5, 3, 2, 1, 0, -1 on three fixtures, including the width/height swap in the same preview
  session; for IMG_7894 (EXIF 8) the mapped value 6 renders pixel-identical to Auto. [x] Phone (first version, icon
  toggles): automatic preview of a clockwise rotation and a safe save with exactly `flip` = 5. [x] Owner check on the
  phone (2026-11-02): the Auto state of the action-button version works; the rotate/flip sequences and a save with an
  explicit orientation are not yet checked on the phone.
- [x] Collapsible modules (2026-11-02): every module card starts collapsed (also for each newly opened photo); tapping
  the module name expands or collapses its controls. Purely visual (`ExpandedModules`, JVM-tested): the on/off switch
  and Reset stay in the header, visible while collapsed, and edits/on-off state are unaffected. [x] Owner check on the phone (2026-11-02): works as expected.
- [x] Crop (2026-11-03; desktop behavior read from `src/iop/crop.c` 5.6.2). Implemented as planned below: model and
  JVM tests (`f54b510`), card controls and full-screen editor (`2b2d367`), engine package dd.10 (adapter allow-list
  only), native proof `tools\Test-HostCrop.ps1` passed for a JPEG and a RAW in both workflows (see
  `docs/test-coverage.md`). Note: old proof runs under `compatibility\local` had filled drive D: (copied inputs,
  ~33 GB, deleted; results kept); `Test-HostCrop.ps1` removes its copies. [x] Owner check on the phone (passed 2026-12-04). Owner decisions (2026-11-03):
  switching crop on selects "original image" every time (desktop instead starts freehand and remembers the last
  choice); desktop's full list of 22 aspect presets, no custom entry; a portrait/landscape toggle next to the
  dropdown and in the editor; no straightening (that is `ashift`, later); editor shows a rule-of-thirds grid and a
  darkened outside, no zoom; the editor opens only through "Edit crop", which also switches the module on; a
  sidecar with the deprecated `clipping` module enabled gets a note and `clipping` is left untouched.
  - darktable model: `crop` v3 params `cx, cy, cw, ch` (left, top, **right**, **bottom** as 0..1 fractions of
    crop's input) and `ratio_d, ratio_n` (aspect d:n; 0:0 freehand, 1:0 original image, negative d = portrait/
    toggled; -1/-1 = "take the last GUI choice", a fresh desktop config gives freehand). Defaults are the image's
    `usercrop` (0,0,1,1 except DNGs with a default user crop); the module is off and absent from a default history,
    so it is appended like the JPEG base modules. Order: after `flip` (and lens/ashift), so crop coordinates refer
    to the rotated image. While the module has focus desktop renders the full uncropped image (`commit_params`) and
    applies the box on leaving. Rotating/flipping in `flip` transforms an existing crop (`_crop_handle_flip`).
  - 1. Desktop dump: default params and default blend of `crop` for a RAW and a JPEG in both workflows (the
    `dump_defaults` probe), so `defaultParams`/`defaultBlendHex`/the validator/the Python oracle can add it.
  - 2. Model (JVM): `ModuleLayouts` fields for the four margins (shown like desktop: left, right as 100 % - cw, top,
    bottom as 100 % - ch) and an aspect choice field with desktop's preset list plus a portrait/landscape toggle;
    a pure `CropGeometry` class with desktop's rules: minimum size, clamping, applying an aspect to the box
    (`_aspect_apply`), dragging a corner/edge handle or the whole box, and the rotate/flip transform. The
    orientation buttons call that transform like desktop.
  - 3. UI: the crop card has the aspect dropdown, the margin sliders and an "Edit crop" button. The button opens a
    full-screen crop editor: the uncropped preview (rendered with crop switched off for that render only), a
    rectangle with handles (corners and edge midpoints), darkened outside area, X (cancel: restore the previous
    crop) and check (accept: one crop edit) at the top. Dragging only moves the overlay; no render until accepted.
  - 4. Proof: `tools\Test-HostCrop.ps1` (freehand box, fixed aspect, portrait toggle, crop then rotate): exact
    sidecar via the oracle, pixels change, desktop reload pixel-identical, both workflows, RAW and JPEG; plus JUnit
    tests for every Kotlin class; then a phone check.
- [x] Highlight reconstruction (2026-11-03; desktop behavior read from `src/iop/highlights.c` 5.6.2). All desktop
  methods and controls: method, clipping threshold, and per method the controls desktop shows (segmentation:
  combine, candidating, rebuild/recovery with strength and noise; guided laplacians: noise, iterations, inpaint a
  flat color, diameter of reconstruction). JVM tests (`HighlightsTest`), engine package dd.11 (adapter allow-list
  only), native proof `tools\Test-HostHighlights.ps1` passed (see `docs/test-coverage.md`). [ ] Owner check on the
  phone. Decisions (2026-11-03):
  - RAWs edit their existing instance (desktop enables it by default with inpaint opposed; the RAW defaults depend on
    the sensor, so a RAW whose history lacks it cannot add it). Non-raw images get a new instance in clip mode with
    darktable's dumped non-raw defaults; only "clip highlights" is offered there because darktable's
    `commit_params` forces clip for every non-raw image, and a note says so.
  - The method list hides guided laplacians for X-Trans like desktop. The app knows the sensor only from the file
    name, so `.raf` counts as X-Trans (a Bayer RAF then just misses that method). Monochrome/sRAW/linear RAWs, which
    desktop restricts further, show all methods; darktable then processes them its own way (e.g. opposed for linear).
  - A new instance uses darktable's default blend with the RAW blend colorspace (`highlights` runs on raw data), the
    same in both workflows. `MAX_EDITS` is 9 so one save can carry every darkroom module.
- [x] Module groups (2026-11-04; desktop behavior read from `src/libs/modulegroups.c`, `src/dtgtk/paint.c` and
  `src/common/iop_order.c` 5.6.2). The darkroom shows desktop's group buttons above the module cards: "active
  modules" (the modules switched on) and the named groups of desktop's built-in presets, with desktop's icons drawn
  from its cairo code. JVM tests (`ModuleGroupsTest`, `PipelineOrderTest`, `WorkflowTest`, `DarkroomModelTest`).
  Owner check on the phone passed (2026-11-05). Decisions (2026-11-04):
  - The preset follows the app's workflow: display-referred uses "workflow: display-referred", every other workflow
    "workflow: scene-referred" with its own tone mapper in "base" (desktop does not switch presets by itself). The
    app's modules land in the same groups in both: base (white balance, highlights, exposure, local contrast,
    orientation, crop), color (color calibration, color balance rgb), correct (sharpen). Groups without an app module
    (effect) are hidden.
  - Inside a group the cards are in the photo's pipeline order with the last module on top, like desktop's right
    panel. The order comes from the sidecar's `iop_order_version`/`iop_order_list`; a missing one uses desktop's
    default (legacy for display-referred, v5.0 otherwise).
  - Like desktop, tapping the selected group shows the active modules. The selection is remembered (desktop's
    `plugins/darkroom/groups`); the first default is "color", desktop's default. A remembered group that is not shown
    falls back to the active modules. Out of scope: desktop's quick access panel and module search.
- [x] Rotate and perspective (rotation 2026-11-05, perspective 2026-11-22; desktop behavior read from `src/iop/ashift.c` 5.6.2). The
  card shows the rotation slider (+-10 degrees soft range, +-180 typed), desktop's "automatic cropping" dropdown (off,
  largest area, original format) and an "Edit rotation" button. The button opens a full-screen editor like crop's:
  the user draws a line with two end dots along something that should be horizontal or vertical (desktop's right
  drag), the top bar has X, a Line/Preview toggle (the preview shows the rotated, cropped result) and the check mark,
  which applies the rotation. The line can also be drawn and dragged in the preview (2026-11-05, owner request): it
  turns with the image, the turn stays frozen while a finger is down, and on release the image turns until the line
  is level, like desktop's right drag on an already rotated image. JVM tests (`AshiftGeometryTest`, `AshiftModelTest`, `RotateEditorTest`, shifted
  `DarkroomModelTest`/`EditSessionTest`/`ColorBalanceRgbTest`), engine package dd.12 (adapter allow-list only),
  native proof `tools\Test-HostAshift.ps1` passed (see `docs/test-coverage.md`). [ ] Owner check on the phone,
  including that the slider stays smooth (every change reruns the crop fit). Decisions (2026-11-05):
  - darktable stores the automatic-crop margins in the params (`cl`/`cr`/`ct`/`cb`), computed by the GUI, not by
    processing. The app ports desktop's `_homography`, `crop_fitness` and the simplex fit to Kotlin
    (`AshiftGeometry`) and checks them against golden values from desktop's C code compiled verbatim. Like desktop it
    reruns the fit on every change; if the fit fails it keeps the full image, sets cropping to off and says so.
  - The fit needs the module's input size. The app learns the aspect from rendered previews (by the inverse of the
    current ashift mapping when ashift is active) and fits in a frame with a 1000 px long edge; the margins are
    relative, so they match desktop's to float precision.
  - Every image gets a new instance (darktable never enables ashift by default), with no blending like crop. The
    lens model is "specific" with ashift's own defaults 28 mm / crop factor 1, where desktop reads the EXIF focal
    length and crop factor; rotation only does not use them, so the pixels are the same (a sidecar then differs from
    desktop's only in those two floats).
  - `MAX_EDITS` is 11 so one save can carry every darkroom module.
  - [x] Perspective part (2026-11-22). The card now follows desktop's `gui_init` layout: rotation, automatic
    cropping, the collapsible "Manual perspective" section (lens shift vertical/horizontal ±1 soft/±2 hard, shear
    ±0.2/±0.5, the lens model generic/specific; in specific mode focal length 10–1000 mm soft, crop factor 1–2 soft,
    aspect adjust 0.5–2; "lens dependence" stays hidden as on desktop), then a "Perspective" block with desktop's
    "structure" row (draw lines, perspective rectangle, automatic line analysis) and "fit" row (vertical,
    horizontal, both) using icons traced from darktable's `dtgtk/paint.c`. Desktop's ctrl/shift-click variants are
    long presses (fit: only rotation / only lens shift / rotation+lens shift without shear; auto: edge and/or detail
    enhancement). On a photo shown turned by 90° the lens shift labels swap like desktop's `reload_defaults`. Every
    slider change reruns automatic cropping like rotation does. Decisions:
    - A structure button opens a full-screen perspective editor rendered once from ashift's input (ashift neutral,
      crop off). It shows the image corrected by the current parameters through an exact projective warp
      (`Matrix.setPolyToPoly` on the four corners of the homography) — desktop shows the module's output while it
      has focus — with the structure lines on it in desktop's colours (`_update_colors`), the automatic cropping area
      shaded outside, zoom mode, and the structure and fit buttons; a fit updates the image at once. Lines: drag to
      draw, drag a dot or a line to move it, long press removes (desktop's right click). Rectangle: starts at
      20 %/80 % of the displayed image like `_do_get_structure_quad`, corners and sides drag their neighbours.
      Auto: tap or sweep selects/deselects (the first line touched decides), long press deselects. Check applies
      rotation, lens shifts and shear as one edit and switches the module on; X/back cancels.
    - The fit (`nmsfit` + `model_fitness`, `AshiftFit`) is ported with the same arithmetic and checked against
      golden values from desktop's C compiled verbatim (`AshiftFitTest`, harness in the session files). The
      automatic structure is a Kotlin port of `ashift_lsd.c` (LSD) with `line_detect`, the edge/detail enhancement,
      RANSAC and `_remove_outliers` (`AshiftLineDetector`, golden-tested the same way). It runs on the editor's
      display-referred image instead of desktop's linear preview buffer, so detected lines can differ slightly
      from desktop's; the fit on a given set of lines is desktop's.
    - The structure is kept per photo while the darkroom is open (desktop keeps `g->lines` while the module has
      focus) so the card's fit buttons work after closing the editor; a module reset drops it like `gui_reset`. It is
      not written to the sidecar: desktop's `last_drawn_lines`/`last_quad_lines` are absolute coordinates in its own
      preview pipe, so the app leaves those bytes unchanged.
    - The lens model defaults stay ashift's 28 mm / crop factor 1 (the app has no EXIF focal length yet); desktop
      fills them from EXIF. They only matter in specific mode, where the user sets them (desktop also says manual
      setting is often required).
    - No engine change: the host already takes the whole ashift params. `tools\Test-HostAshift.ps1` gained a
      perspective step (lens shifts + shear) and a specific-lens-model step.
    - [ ] Owner check on the phone (card layout, editor gestures, auto detection speed on large previews).
    - [ ] Open differences to desktop darktable 5.6.2 (found 2026-11-22; fix them, then strike them here):
      - [ ] Lens model defaults: desktop's `reload_defaults` sets `f_length`/`crop_factor` from the EXIF focal length
        and crop factor; the app writes 28 mm / 1. Needs the EXIF focal length and crop factor (own TIFF/EXIF
        reader or an engine query), then use them for the defaults of a new instance and the sliders' defaults.
      - [ ] Drawn lines are not saved: desktop writes `last_drawn_lines`/`last_quad_lines` (back-transformed into its
        preview pipe's input) and restores them when the lines/rectangle button is pressed again; the app leaves
        those bytes untouched and forgets its structure when the photo is closed. Needs the exact coordinate space
        desktop uses (preview-pipe scale) before the app can write values desktop reads back correctly.
      - [ ] Automatic structure runs on the editor's display-referred sRGB render (`is_raw` off) instead of desktop's
        buffer, ashift's linear input in the preview pipe (with LSD gamma on raws); detected lines can differ.
        Needs an engine call that returns ashift's input buffer (like `dd_host_module_geometry` returns geometry).
      - [ ] LSD port details (`AshiftLineDetector`): where desktop's LSD calls `exit()` the port carries on; values
        desktop reads uninitialised are 0; the bilateral grid of the detail enhancement runs single-threaded
        (desktop sums per-thread partials, so float rounding can differ); RANSAC uses `java.util.Random` instead of
        `rand()`; desktop's `-ffast-math` release build can find slightly different lines than the strict-IEEE
        build the goldens come from.
      - [ ] Rotation slider sign: desktop shows rotation with `dt_bauhaus_slider_set_factor(-1)`, so a param of 3.5
        reads "-3.50°"; the app shows the raw param (3.50). Units are also missing (°, " mm", "%").
      - [ ] Slider curves: desktop's focal length slider is logarithmic (`set_log_curve`) and aspect adjust uses a
        log2 curve; the app's sliders are linear.
      - [ ] "Original format" crop adjustment: with cropping mode "original format" desktop lets the user drag the
        crop area around on the canvas (`crop_adjust`, `adjust_crop`); the app has no way to move it.
      - [ ] Interaction model: desktop edits on the main darkroom canvas while the module has focus (lines,
        rectangle, straightening right-drag and crop box all at once); the app uses separate full-screen editors
        (straightening vs. perspective) and shows the crop area only in the perspective editor.
      - [ ] Detected-line selection: desktop has left-click/sweep to select, right-click/sweep to deselect and
        shift+drag rectangle select/deselect; the app has tap/sweep toggling (first line decides), long press to
        deselect, and no rectangle selection. Desktop's ctrl/shift-click variants are long-press menus.
      - [ ] Small drawing differences: the app drops zero-length lines (a tap) and clamps newly drawn end points to
        the image, desktop keeps them and clamps only when a line is moved; desktop warns at more than 50 lines
        (`MAX_SAVED_LINES`), the app does not.
      - [ ] Fit while the module is off: desktop enables the module and queues the fit/structure job until the next
        preview (`jobcode`); the app's editor renders ashift's input itself and its card fit buttons need a
        structure from the editor first.
- [x] Denoise (profiled) (dd.40, 2026-11-18; desktop behavior read from `src/iop/denoiseprofile.c` 5.6.2, params v12, 416 bytes, layout verified against `docs/IMG_8136.CR2.xmp`) — finished 2026-11-19: all controls are done (mode combobox with darktable's five modes, strength, the mode-dependent sliders per desktop's `gui_update`, the wavelet color mode combobox, the four toggles; the noise profile autodetects from the EXIF so there is no profile combobox), plus the wavelet curve editor over the x/y arrays (offsets 60..395). The card is a "Denoise (profiled)" card in the correct group after hot pixels. JVM tests (`DenoiseprofileTest`, `DenoiseEditorTest`, `EngineWorkerTest.acceptsDenoiseprofileForPreviewAndSidecarWriting`), engine package dd.40 (host allowlist + capability bit 28, validator accepts the native RGB blend), native proof `tools\Test-HostDenoiseprofile.ps1` passed (see `docs/test-coverage.md`). [ ] Owner check on the phone.
  - [x] Wavelet curve editor (phase 2, 2026-11-19): an "Edit denoise" full-screen editor over the x[6][7]/y[6][7] curve arrays with the channel selector (all/R/G/B in RGB mode, Y0/U0V0 in Y0U0V0, like desktop's two channel notebooks), reusing the tone-equalizer/color-equalizer graph style. Dragging paints the y knots with desktop's gaussian brush (`dt_iop_denoiseprofile_get_params`, radius = the "Brush" slider, desktop's scroll wheel, clamped [0.2/7, 1], default 1/14); the x knots stay as loaded (desktop 5.6.2 never moves them); double-tap resets the channel to the defaults. The curves are drawn through desktop's Catmull-Rom spline (`catmull_rom_set`/`catmull_rom_val` + the two boundary anchors, 64 samples, clamped [0,1]). The button shows only in the wavelet modes (desktop hides `box_wavelets` otherwise). The edit lands as one whole-params edit (`EditSession.setParams`, like retouch's `rt_forms`), so no engine change is needed. Logic in `DenoiseEditor` (JVM-tested in `DenoiseEditorTest`), UI in `DenoiseScreens.kt`; accept through `DarkroomModel.acceptDenoiseEditor`, validator-accepted like the scalar edits. [x] Owner check on the phone (passed 2026-12-18).
- [x] Lens correction (2026-11-12; desktop behavior read from `src/iop/lens.cc` 5.6.2). The card shows the correction
  method dropdown (embedded metadata / Lensfun database / only manual vignette), the corrections dropdown, and —
  per method like desktop's `gui_changed` — the Lensfun controls (correct/distort mode, scale, focal length,
  aperture, distance, target geometry, TCA override with red/blue), the embedded-metadata fine-tunes and image
  scale, plus the always-on manual vignette trio. The camera and lens strings of the existing instance are shown
  read-only (the desktop picks them from the Lensfun database, which the app cannot list). The first edit sets
  `has_been_set`, so desktop keeps the params instead of re-running its autodetection. A RAW without a lens instance
  stays locked (its defaults are camera-dependent); a JPEG gets one with neutral Lensfun-method defaults, no
  blending. The module sits in the "correct" group (already mapped). JVM tests (`LensPanelTest`, lens layout,
  defaults, string fields, blend and validator parity in `SidecarModulesTest`/`SidecarValidatorTest`, 11-module
  saves, pipeline position in `PipelineOrderTest`), engine package dd.13 (adapter allow-list only), native proof
  `tools\Test-HostLens.ps1` passed in both workflows; dd.13 pre-release published and pinned. [ ] Owner check on the phone.
- [x] Lens correction on a RAW without a lens instance (2026-11-09): switching the module on now asks the engine
  for the photo's lens defaults (`dd_host_lens_defaults`: the lens module's `reload_defaults`, i.e. EXIF plus the
  Lensfun database search, `share/lensfun`), adds the module with those params, and leaves it disabled when
  nothing is found. Protocol version 5 (`sessionInfo` request; `EngineResult.lensFound`/`lensParams`); adapter dd.14,
  host proof in `droidtable-build/evidence/dd14-lens-defaults-probe.log` (found=1, correct camera/lens/focal for
  IMG_7894.CR2 and IMG_8136.CR2, candidate lens item byte-identical to desktop's). [ ] Owner check on the phone.
- [x] Exposure auto from a picked region (2026-11-09): "Auto exposure" on the exposure card opens a region
  editor over the preview (drag a rectangle, like desktop's spot picker); OK asks the engine
  (`dd_host_exposure_auto`, protocol v5 `sessionInfo` with `pickBox`) for the EV of the region at the exposure
  module's pipe input — desktop's spot-CORRECT math, `EV = log2(Y_target / Y_picked)` plus the bias
  compensations — and applies it through the normal edit path. Host proof on IMG_8136.CR2 (box 0.4,0.4,0.6,0.6 →
  ev=-0.4597; oracle-exact sidecar, desktop reload pixel-identical), 519 JVM tests, engine package dd.15.
  [ ] Owner check on the phone.
- [x] Vignette overlay drag correction (2026-11-10): both rings now invert the drawing's manual aspect-ratio
  factors, preventing scale/fall-off jumps in portrait and landscape images. Collapsed axes at manual ratio 0/2
  leave the parameters unchanged; the non-collapsed axis remains usable. Regression coverage in
  `VignetteGeometryTest`; no native processing change.
- [x] History panel and undo/redo (2026-11-09): a menubar button (history icon) replaces the module panel with the step list, read from the sidecar's history stack plus the pending edits — one row per active sidecar history item (`SidecarModules.history`), then one per edited module instance in the order first changed. Tapping any row only moves the cursor and marks it current — nothing is removed: a saved row selects that sidecar step (`EditSession.selectSavedStep`; the effective baseline is truncated in memory, items and masks with `num >= end` dropped, like darktable's history truncate), a pending row replays the edits up to it (later steps undone, later rows redo them). The revoked steps are removed only by the next real edit (`onNewBranch` adopts the truncated baseline and drops the undone pending steps) or by a save publishing the selected state. The tapped row is marked current; the preview re-renders after every selection (renders always use the session's opened bytes, so the engine session notices a rewind). A rewound history saves even without pending edits (`SidecarSaveFlow`/`SidecarStore` `baselineChanged`, validator adopts the native current-hash for the rewound baseline). JVM tests `EditSessionHistoryTest`, `SidecarHistoryTest`, `HistoryPanelTest`, panels exclusivity in `HistogramTest`, rewind save in `SidecarSaveFlowTest`/`SidecarValidatorTest`; 499 tests pass. [ ] Owner check on the phone.
- [x] Lighttable filters (2026-11-03): Filter opens a live dialog with "Show non-Raw images" (off by default) and
  all / without / with XMP sidecars. Status means only the presence of `<image file name>.xmp`, not an analysis of
  its history. Filters combine, remain across photos/folders during this app session, and leave an open Darkroom
  session unchanged. The full listing is retained; saves and exports refresh it. Non-RAW thumbnails use Android's
  sampled decoder, with a format placeholder when unavailable. JVM/Robolectric coverage and UI gaps are in
  `docs/test-coverage.md`; no native processing changes.
- [x] Base modules on non-RAW images (2026-11-04): a JPEG's history lacks exposure, white balance and color
  calibration, and the app had no defaults to add them, so their switches were locked. Desktop darktable 5.6.2 leaves
  all three off on a JPEG; enabling one starts from neutral defaults that do not depend on the camera (exposure 0 EV;
  white balance 1/1/1 "as shot"; color calibration CAT16, illuminant D 5003 K). These defaults were dumped from
  darktable for a JPEG in both workflows. The app now uses them for non-RAW images only (`ModuleLayouts.defaultParams(op,
  raw = false)`) with darktable's default blend: scene/display RGB, or none for white balance. RAW keeps its rule:
  camera-dependent modules missing from the history stay locked. As on desktop, a JPEG shows no "white balance
  missing" warning; "applied twice" appears only when white balance coefficients differ from 1. Desktop instead
  compares them with the D65 coefficients from its preset database, which are 1/1/1 unless a matching camera
  preset exists. Proof: `tools\Test-HostJpegModules.ps1` passes in both workflows. Each edit's sidecar is accepted by
  the oracle and changes the pixels, and desktop reload is pixel-identical. The RAW host proofs pass unchanged.
  [x] Owner check on the phone (2026-11-03): works as expected.
- [x] Sidecar saving (on the phone through the UI, verified).
- [x] Image export (2026-10-30): long-press a photo in the lighttable -> "Export…" -> a dialog with darktable's export
  options (disk storage pattern `$(FILE_FOLDER)/darktable_exported/$(FILE_NAME)`, conflict handling unique /
  overwrite / overwrite if changed / skip, formats JPEG, PNG, TIFF, PDF, PPM, PFM with their settings, max size or
  scale, upscale, high quality, profile, intent); settings are remembered. Engine `dd_host_export` (fork `dd.6`,
  protocol 3) is proven against `darktable-cli` by `tools\Test-HostExport.ps1`; all six formats export on the phone
  through the engine service (`EngineDebugActivity` job option `export=FORMAT`). Exports use the saved sidecar, so
  unsaved Darkroom edits are not included. [x] UI run on the phone (2026-10-30): long-press > Export... > JPEG writes `darktable_exported/sample1.jpg`; a second export keeps the settings and writes `sample1_01.jpg`.
- [x] Lighttable menubar and settings (2026-10-30): a top menubar like the Darkroom's with a Settings (gear) button.
  The Settings dialog chooses darktable's "auto-apply pixel workflow defaults" (`plugins/darkroom/workflow`: sigmoid,
  filmic, AgX, display-referred, none), which decides the default module order (v5.0 or legacy) and the auto-applied
  modules of a photo opened without a sidecar. Decision: use darktable's own preference instead of a separate module
  order choice, because the two are coupled in darktable and a separate order would make histories darktable cannot
  reproduce. The choice is remembered; an open photo keeps the workflow it was opened with; exports use the current
  one. Engine `dd_host_set_workflow` (package `dd.7`, protocol 4) is proven against `darktable-cli --conf` by
  `tools\Test-HostWorkflow.ps1`, and on the phone (all five workflows equal desktop darktable apart from two ARM libm
  floats). [x] UI run on the phone (2026-10-30): menubar and gear shown, the dialog lists the five workflows, a choice survives an app restart.

  Decided (owner, 2026-12-06): **Droidtable supports the scene-referred workflows only.** No touch panels
  will be added for the modules that exist only in darktable’s display-referred module groups
  (`basecurve`, `rgbcurve`, `rgblevels`, `shadhi`, `colorcorrection`, `colorzones`, `monochrome`, `velvia`,
  `colorize`, `splittoning`), and new module work targets the scene-referred presets. Engine-side rendering
  of existing desktop sidecars is unaffected — a display-referred history still renders, it just cannot be
  extended with those modules in the app. Implementing this means removing "display-referred (legacy)"
  from the Settings dialog’s workflow list (`EngineProtocol.WORKFLOWS`) and from the project page.
- [x] "Check display backlight" (2026-11-22): a button in the Settings dialog opens a full-screen view
  (`ui/BacklightScreens.kt`) with a black-point test strip on black and a slider that live-sets the app window's
  backlight (`WindowManager.LayoutParams.screenBrightness`; an app window can only dim below the system level, never
  exceed it). "Use for editing" persists the level in the settings store (`settings/DisplayBacklight.kt`,
  `AppSettingsStore.displayBacklight`, JVM-tested by `DisplayBacklightTest`), and `DroidtableApp` applies it to the
  window while editing; "System default" clears it. [x] Phone check `tools\Test-AndroidBacklight.ps1` ALL PASS on the
  Fairphone 6 (2026-11-22): settings button shown, view opens with the test strip, a slider tap at fraction 0.29 shows
  "27 %", "Use for editing" writes `displayBacklight=0.3110615` to `shared_prefs/settings.xml`, reopening starts the
  slider at the saved level and shows "Editing uses 31 % of the backlight.", "System default" clears it to NaN, no
  FATAL EXCEPTION in logcat; evidence `compatibility\local\android-backlight\20261122T154544773Z`.
- [x] Display-color-shift warning on the Lighttable (2026-11-22/23): while any display-level color shift is
  active, the Lighttable shows an amber warning row under the menu bar — "A display color shift is active on this
  phone (blue light filter / Night Light, color correction or inversion); the screen colors may not be accurate
  for editing." Detected switches (`settings/DisplayFilter.kt`): AOSP Night Light (`Settings.Secure`
  `night_display_activated`), accessibility color correction (`accessibility_display_daltonizer_enabled`) and
  color inversion (`accessibility_display_inversion_enabled`), curated OEM keys (Samsung `blue_light_filter` /
  `eye_comfort_shield`, Xiaomi `reading_mode`, ...), plus a scan of both settings tables for other
  `*_enabled`/`*_activated` keys with a known name fragment, so unknown OEM keys are caught too. The dark theme
  (night mode) is not checked: it re-themes app UIs but does not change the display's colors (decided 2026-11-22
  after the phone check showed the warning permanently lit on a phone with dark theme forced on). The applied
  color matrix itself is not visible to a normal app (needs root or a MediaProjection capture). The state is
  re-read when the Lighttable is composed and on app resume (`DarkroomViewModel.refreshDisplayFilter`); the
  decision is JVM-tested with Robolectric (`DisplayFilterTest`). [x] Phone check
  `tools\Test-AndroidDisplayFilter.ps1` ALL PASS on the Fairphone 6 (2026-11-23): all switches off -> no warning
  (night mode on), each of Night Light / daltonizer / inversion on -> warning, all off again -> gone; previous
  values restored; no FATAL EXCEPTION; evidence
  `compatibility\local\android-display-filter\20261123T101639131Z`.
- [x] Duplicate manager on the Lighttable (2026-11-23): long-press a photo -> "Duplicate image" / "Duplicate
  original" (separator above "Export…"; both disabled while the app is busy). A duplicate is a new sidecar
  `<name>_NN.<ext>.xmp` — next free index, `_01`, `_02`, …, darktable's naming, the RAW file is never copied —
  that appears as its own tile (`IMG_8136_01.CR2`) and is edited and saved independently. "Duplicate image"
  copies the current sidecar's content (or the engine default when none exists yet); "Duplicate original"
  writes the engine's default sidecar (first-open content, edits not carried over). Pairing (`PhotoFolder.items`)
  consumes the exact `<image>.xmp` first, then `_NN` duplicates; tiles and engine sessions key on the sidecar
  (`PhotoItem.key`), so the same RAW can be open as different duplicates. Works for RAW and non-RAW images.
  JVM-tested (`DuplicatesTest`, `PhotoFolderTest`, `SafPhotoFolderTest`); phone check
  `tools\Test-AndroidDuplicate.ps1`. Per-duplicate thumbnails done 2026-12-11: the store key is `PhotoItem.thumbnailKey` —
  the image file for the primary version (existing thumbnails stay valid), the duplicate's own sidecar for a duplicate —
  while the embedded preview still comes from the shared RAW; "Duplicate image" copies the source's stored thumbnail, and
  a duplicate without a stored one is rendered once with its own sidecar in the background (also repairs versions saved
  while all shared one thumbnail). JVM-tested in `PhotoFolderTest` and `ThumbnailLoaderTest`; the owner's phone check passed 2026-12-11.
- [x] "Open with" for RAW files (design, 2026-11-14; done 2026-11-25): add an `ACTION_VIEW` intent-filter to `MainActivity` in
  `app/src/main/AndroidManifest.xml` — `android:exported="true"` (already), `launchMode="singleTask"`, categories
  `DEFAULT` + `BROWSABLE`, schemes `content` and `file`, `host="*"`, `mimeType` `image/*` and
  `application/octet-stream`, and one `pathPattern` per extension of `PhotoFolder.RAW_EXTENSIONS` in both letter
  cases (e.g. `.*\\.[cC][rR]2`): RAW extensions are not in Android's `MimeTypeMap`, so file managers send them as
  `application/octet-stream`, and path matching is case-sensitive while camera files are usually uppercase
  (`IMG_1234.CR2`). A filter with both `mimeType` and `pathPattern` requires both to match, so JPEGs
  (`image/jpeg`, `.jpg`) do not match and Droidtable stays out of the chooser for ordinary photos. With the
  filter in place the app appears in the system "Open with" chooser for a RAW; the user then picks Droidtable →
  "Always" (stored per mime type/extension) or via Settings → Apps → Droidtable → Open by default — no extra code
  for that. Handling: `MainActivity.onCreate`/`onNewIntent` pass `intent.data` of an `ACTION_VIEW` intent to a new
  `DarkroomViewModel.openExternal(uri)`, which reads the display name (`OpenableColumns.DISPLAY_NAME`), derives
  the parent SAF tree for ExternalStorage document URIs (document id `primary:DCIM/IMG_1234.CR2` → tree
  `primary:DCIM`) and reuses `chooseFolder` + `open` — the `VIEW` grant is temporary, so
  `takePersistableUriPermission` throws `SecurityException` (already caught in `chooseFolder`) and access lasts
  for the session; when no tree can be derived, fall back to opening the single file read-only (the save flow then
  reports that no sidecar can be written). Verify the registration with
  `adb shell cmd package query-activities -a android.intent.action.VIEW -t application/octet-stream`.
  Implemented 2026-11-25 with one deviation from the design: `pathPattern` is a simple glob
  (`PatternMatcher.PATTERN_SIMPLE_GLOB`), so character classes like `[cC][rR]2` never match — the filter carries
  two patterns per extension instead (lower- and uppercase, e.g. `.*\\.nef` / `.*\\.NEF`). Owner decision
  2026-11-25: the filter covers every editable format, RAW **and** non-RAW image extensions (JPEG/PNG/…), so
  Droidtable now also appears in "Open with" for ordinary photos; non-images (`.txt`) still do not match.
  Handling: `MainActivity.onCreate`/`onNewIntent` forward `ACTION_VIEW` data to
  `DarkroomViewModel.openExternal(uri)` (helpers in `storage/ExternalOpen.kt`, read-only fallback location
  `storage/ReadOnlySidecarLocation.kt`). The sidecar next to an "Open with" image is used whenever the parent is
  accessible: the ExternalStorage parent tree is listed and `<image>.xmp` paired like in the Lighttable; in the
  read-only fallback the sibling XMP document is probed directly (`hasReadableSidecar`) and read when the
  provider allows. Platform limit: a file-only VIEW grant on ExternalStorageProvider denies the sibling document
  (exact-match URI grants), so there the sidecar cannot be seen — the phone then opens with the engine default and
  the first save reports read-only. Evidence: 1027 JVM tests green (`ExternalOpenTest`,
  `DarkroomViewModelOpenExternalTest`: tree derivation, listing, sidecar pairing, missing-sidecar not fabricated,
  read-only fallback, non-image rejection; `OpenWithManifestTest` queries the merged manifest through the real
  PackageManager: every `PhotoFolder.RAW_EXTENSIONS`/`NON_RAW_EXTENSIONS` extension matches in both letter cases,
  `.txt` and non-image mime types do not); on the Fairphone 6, after `adb install` of the debug APK,
  `cmd package query-activities -a VIEW` lists `droidtable.MainActivity` (singleTask) for `.NEF`/octet-stream,
  `.jpg`/image/jpeg and `.PNG`/image/png, and no Droidtable activity for `notes.txt`; `am start
  --grant-read-uri-permission` with a MediaStore image uri opens the Darkroom through the read-only fallback
  (preview rendered, "Create XMP" offered); with an ungranted ExternalStorage document uri the logcat shows the
  sibling `…NEF.xmp` probe (SecurityException without a grant) before the read-only fallback. When the parent tree
  is not granted at all, "Open with" now offers the system folder picker once, pre-seeded at the photo's parent
  tree (`EXTRA_INITIAL_URI`, `DarkroomViewModel.pendingTreeGrant`/`onTreeGrantResult` + a second
  `OpenDocumentTree` launcher in `DroidtableApp`): granting reopens the file through the tree with the sidecar
  paired, cancelling falls back to the read-only single file. Phone check 2026-11-25: with `Documents/Droidtable`
  already granted, `am start` VIEW of `primary:Documents/Droidtable/Z52_6429.NEF` opens the Darkroom with the
  sidecar used ("Save XMP", preview rendered); with an ungranted tree (app-private dir; DocumentsUI hides
  `Android/data`, so the picker opens at the default root) the picker appears. 2026-11-25: `am start` VIEW with a
  cxinventor-style FileProvider uri (`content://com.cxinventor.file.explorer.fileprovider/storage/emulated/0/
  Documents/Droidtable/Z52_6429.NEF`) opens the Darkroom with the sidecar read ("Save XMP", preview rendered) —
  the embedded storage path maps to the `primary:Documents/Droidtable` tree. 1031 JVM tests green.
  Phone check 2026-11-25 (evening), grant flow end-to-end: `am start` VIEW with a DownloadsProvider `raw:` uri
  (`content://com.android.providers.downloads.documents/document/raw%3A%2Fstorage%2Femulated%2F0%2FDroidtableTest%2FTEST_1.CR2`)
  → logcat shows the tree derivation `tree/primary%3ADroidtableTest/.../children` (SecurityException, ungranted)
  and the sibling XMP probe denied → the pre-seeded `OpenDocumentTree` picker opens → "DIESEN ORDNER VERWENDEN"
  + system "ZULASSEN" → `onTreeGrantResult` reopens through the tree: logcat `[xmp_import] creating tag:
  darktable|changed` + `DroidtableEngine … success`, Darkroom shows "Save XMP" and the rendered preview — the
  sidecar next to an "Open with" file is applied after one folder confirmation. Cancelling the picker falls
  back to the read-only single file. Device limit found 2026-11-25: on the Fairphone 6 (Android 15)
  DocumentsUI refuses to grant the **Download** folder and the storage root ("Dieser Ordner kann nicht verwendet
  werden", button disabled — also without `EXTRA_INITIAL_URI`), while ordinary folders (Documents, a custom
  root folder) are grantable; a file-only VIEW grant never covers the sibling XMP. So for photos sitting in
  Downloads the sidecar stays unreachable on this OS — open them from (or move them to) a grantable folder.
  `adb start` caveat: without `--grant-read-uri-permission` the shell itself is denied the downloads uri, so the
  read-only fallback cannot read the image in that synthetic test; a real file-manager "Open with" grants the
  file and renders it (observed 2026-11-25 18:50: preview rendered, edits missing — the sidecar was the only gap,
  now closed for grantable folders). 1032 JVM tests green.
  2026-11-25 (19:20 report, fixed same evening): cxinventor's "Open with" hands over a **MediaStore** uri
  (`content://media/... typ=image/x-canon-cr2`), which carried no derivable tree → read-only fallback, sidecar
  ignored. Fix: `openExternal` now resolves MediaStore uris by querying the VIEW-granted row itself for
  `_data` / `volume_name` / `relative_path` / `_display_name` (`ExternalOpen.mediaStoreStorageRelativePath`,
  `DarkroomViewModel.mediaStoreStoragePath`) and maps them to the `primary:` id like FileProvider/`raw:` paths.
  Second finding from the same test: a persisted grant on tree X covers only tree X's own document uris, NOT the
  deeper tree uri `tree/X/sub` (SecurityException on `tree/primary%3ADocuments%2Ftest/.../children` despite a
  `primary:Documents` grant) — so when an ancestor folder is already granted, the file is now opened directly as
  a document under that granted tree (`openThroughGrantedTree`, `ExternalOpen.isCoveredBy` picks the deepest
  covering grant). Phone check 2026-11-25 19:45 with `primary:Documents` granted: cxinventor "Öffnen mit" on
  `Documents/test/IMG_7894.CR2` (content://media uri) opens the Darkroom straight away — no picker — logcat
  `[xmp_import] creating tag: darktable|changed` + `DroidtableEngine … success`, UI shows "Save XMP" and the
  rendered preview: the sidecar is applied. 1039 JVM tests green (`mediaStoreStorageRelativePath`,
  `isCoveredBy`, `FakeMediaProvider`-backed ViewModel tests: media uri → `primary%3ADocuments%2Ftest` tree
  prompt, `_data` variant, internal volume → read-only, granted ancestor → direct open with sidecar paired).
- [ ] Then add crop/rotate, filmic/sigmoid, tone/color controls, and masking.

Limit the control surface before limiting rendering support. A module without
Android controls must still render correctly or trigger an explicit unsupported
edit warning. Never silently omit it.

**Exit gate:** one RAW + desktop XMP -> Android preview -> exposure adjustment ->
saved XMP -> correct desktop reload, followed by the broader compatibility suite.

## Step 6: Optimize and maintain

- [ ] Measure preview/export latency, peak native memory, and thermal behavior on
  named physical devices before setting product performance budgets.
- [ ] **Investigate the app-path latency gap (found in 2i, 2026-10-24).** Renders in
  the `:engine` service take 1.5 to 4 times as long as the same engine run from
  `adb shell` (full-size sample1: 104 s vs 27 s; preview 28 s vs 8 s; the gap is
  smaller for the masked fixtures). Pixels are identical, so this is only speed.
  Suspects to test one at a time: scheduling priority and CPU placement of a
  background/service process (try a foreground service, `Process.setThreadPriority`,
  a bound-by-visible-activity state); OpenMP thread count under app limits
  (log `omp_get_max_threads`, set `OMP_NUM_THREADS` explicitly); cgroup/CPU
  limits for app processes; file I/O through the staging copy (the RAW is copied
  once before decoding, measure it); first-run effects (page cache, JIT).
  Measure each stage (stage copy, decode, pipeline, PNG write) inside the engine.
  Evidence: `docs/native-engine.md`, "Step 2i: app-path renders".
- [x] Incremental preview (2026-10-30): the engine keeps the open photo and a persistent pixelpipe with a cache
  (`dd_host_render_preview`), mirrors each edit into it and reprocesses only from the first changed module, like
  darktable's darkroom. Previews use darktable's non-HQ export path (`--hq false`); full exports stay HQ. The app
  sends a session key (the RAW URI) so the engine applies only changed edits, renders automatically after each change
  (`PreviewScheduler`: coalesced, never cancels a running render, since that ends the engine), and the Update preview
  button is gone. Proof `tools\Test-HostIncrementalPreview.ps1`; timings in `native/host/README.md` (exposure edit
  0.3 to 0.8 s versus 2 to 3 s for the first render on the PC). An edit of an early module (white balance) still
  reprocesses almost everything; a details mask invalidates the cache on every render.
- [ ] Add preview scaling, caching, render scheduling, and memory limits. Peak engine
  memory is 1.5 to 2.4 GiB per render (50 MP RAWs, measured in 2i) and is reached
  at decode, independent of the output size; budget it against low-memory devices.
  Windows peaks are within 4 to 13 percent of the Android ones (IMG_8136: Android
  0.7 GiB higher, cause unknown; check this when profiling memory).
- [ ] Reduce download and install size further: audit unused plugins and data
  (lensfun, themes, watermarks and other desktop-only resources), consider
  an App Bundle with asset packs if publishing on Google Play (200 MB base limit),
  and keep the exclusion list current when dependencies change.
- [ ] Exercise repeated open/render/close cycles and lifecycle interruptions.
- [ ] Investigate GPU acceleration only after CPU correctness is established.
  OpenCL availability and Vulkan reuse must not be assumed.
  Probe on 2026-11-13 (Fairphone 6, SM7635, Android 16): `/vendor/lib64/libOpenCL.so`
  is listed in `/vendor/etc/public.libraries.txt`, so apps may load it (declare
  `<uses-native-library android:name="libOpenCL.so" android:required="false"/>`).
  The driver reports OpenCL 3.0 on an Adreno 810: image support yes, 16384x16384
  images, max single allocation 1024 MB, unified memory, cl_khr_fp16. Not yet checked:
  whether darktable's `data/kernels` compile on the Adreno compiler, the CPU/GPU pixel
  tolerance, and speed against CPU+OpenMP.
- [ ] Automate reference comparisons and desktop/Android round-trip tests.
- [ ] **Rework the automated device test suites (started 2026-12-02).** Done so far: fail-fast crash detection in all `Test-Android*` polling loops (`tools/PhoneE2E.ps1` `Test-AppCrash` breaks on a droidtable FATAL in seconds instead of waiting out `-TimeoutMinutes`, commit a1b740f) and every suite's default render dimension lowered to 512 px (smoke level; full size stays available via `-MaxDimension 0` / `Test-AndroidApp -Modes full`). Measured: a healthy full pass of the 16 phone suites is ~50-55 min on the Fairphone 6 (build+install+JVM add ~5 min; host suites ~30 min when native code changes) - details in `docs/test-coverage.md`, "Device test runtime". Open: split smoke (512 px) from full-size runs so quick checks take minutes; run suites in parallel across two devices or an emulator; per-suite time budgets with warnings; make the `Test-AndroidNoSidecar` oracle check tolerate the known 1-ulp engine-vs-desktop default difference (channelmixerrgb) instead of a byte-strict comparison.
- [ ] Require the compatibility suite for every pinned darktable upgrade.
- [ ] Establish GPL-compatible distribution, notices, corresponding source, and
  dependency license compliance before shipping a linked native application.

On 2026-10-19 the user approved changing the project-owned source license to
GPL-3.0-or-later before Step 2c implementation. `LICENSE` states the grant and
`COPYING` contains the full GPLv3 text. The former Apache-2.0 license text is
retained in `LICENSES/Apache-2.0.txt`; existing permissions and third-party
licenses are not revoked or replaced. No upstream source has been imported into
the app. Before distributing a linked application, review corresponding-source,
build/install information, notices, and dependency-specific obligations.

## Upstream references

- Pinned release: https://github.com/darktable-org/darktable/releases/tag/release-5.6.2
- Pinned source: https://github.com/darktable-org/darktable/tree/20891f6c6fa7be995e5bf9dff9d1ee5062051773
- CLI source: https://github.com/darktable-org/darktable/blob/20891f6c6fa7be995e5bf9dff9d1ee5062051773/src/cli/main.c
- Build dependencies: https://github.com/darktable-org/darktable/blob/20891f6c6fa7be995e5bf9dff9d1ee5062051773/src/CMakeLists.txt
- XMP implementation: https://github.com/darktable-org/darktable/blob/20891f6c6fa7be995e5bf9dff9d1ee5062051773/src/common/exif.cc
- Exposure module: https://github.com/darktable-org/darktable/blob/20891f6c6fa7be995e5bf9dff9d1ee5062051773/src/iop/exposure.c
- CLI manual (development; verify options against the pinned release):
  https://docs.darktable.org/usermanual/development/en/special-topics/program-invocation/darktable-cli/
- Sidecar manual (development; features may differ from the pinned release):
  https://docs.darktable.org/usermanual/development/en/overview/sidecar-files/sidecar/

- [ ] **Darkroom prototype (2026-10-29).** Lighttable (folder pick via SAF, RAW/sidecar pairing) and Darkroom with Exposure, Local contrast (bilat) and Sharpen; phone single pane, two panes from 840 dp. Engine package `5.6.2-dd.5` (local, not published) adds sharpen, up to 5 edits per save (since 2026-10-30, with white balance and color calibration) and new module instances. Host proof passes on sample1; 195 JVM tests pass; app starts on the phone. Modules can be switched on and off (a disabled module in the sidecar, like local contrast in `IMG_7894`, is no longer locked): `dd_host_set_module_state`, `EngineEdit.enabled`, proven on all three fixtures by `tools\Test-HostModuleSwitch.ps1` (oracle, pixels, desktop reload); when the last history item is the same instance with equal params darktable changes it in place, and the engine, oracle and validator model that. Lighttable thumbnails come from the RAW itself (`EmbeddedPreview`: the preview JPEG found through the TIFF IFDs, or the RAF header; `ThumbnailLoader` decodes it reduced and rotated, with an in-memory cache); TIFF-based RAWs and RAF are covered, CR3 and others show a placeholder until their container is read. A module can be added to a custom module order when the sidecar's `iop_order_list` already holds its entry (darktable lists every module there); proven on `IMG_7894` (sharpen). Open: modules without an entry in a custom list, phone and tablet runs with a real folder, sharpen/local contrast verified against desktop on the device.
