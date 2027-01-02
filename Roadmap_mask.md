# Droidtable masking roadmap (drawn + parametric masks)

Referenced from `ROADMAP.md` Step 5 ("Masking ... not implemented"). This file is
the detailed plan. Every step is independently shippable: each one is its own
change with its own tests, and the app keeps working (masks stay read-only or
fail closed with a clear note) until the step that activates them lands.

Source of truth for darktable behavior: the pinned checkout
`D:\privat\Programming\droidtable-build\source` (release-5.6.2, commit
`20891f6c6f`). App code: `app/src/main/kotlin/droidtable/...`; native adapter:
`native/host/droidtable_host.[ch]`.

## 1. How darktable 5.6.2 masking works (evidence)

### 1.1 The two halves of a mask

A mask on a module instance is **two things stored in the sidecar**:

1. **Blend params** on the history item itself: `darktable:blendop_params`
   (base64, possibly zlib-`gz`-prefixed, of `dt_develop_blend_params_t`, 420
   bytes at `blendop_version` 14) — `src/develop/blend.h:180-222`. Key fields:
   - `mask_mode` (u32 bitmask, `blend.h:93-101`): `DISABLED=0`, `ENABLED=1`
     (uniform), `MASK=2` (drawn), `CONDITIONAL=4` (parametric/"blendif"),
     `RASTER=8`; drawn+parametric = 6.
   - `mask_id`: formid of the module's **group** form (0/`NO_MASKID` = none).
   - `blendif` (u32 bitmask over the 16 `DEVELOP_BLENDIF_*` channels,
     `blend.h:126-171`), `blendif_parameters[4*16]` floats,
     `blendif_boost_factors[16]` floats — the parametric mask.
   - `opacity`, `mask_combine`, `feathering_radius`, `feathering_guide`,
     `blur_radius`, `contrast`, `brightness`, `details`, `blend_cst`,
     `blend_mode`, `blend_parameter`, raster-mask fields.
2. **The drawn forms** in the image-wide `darktable:masks_history` rdf:Seq
   (`src/common/exif.cc:4706-4790` writes it; `_read_masks_v3` reads it). Each
   `rdf:li` carries `mask_num` (the history item num the form belongs to),
   `mask_id`, `mask_type` (bitmask, `src/develop/masks.h:41-53`: circle=1,
   path=2, group=4, clone=8, gradient=16, ellipse=32, brush=64, plus
   `NON_CLONE=128`/`CLONE=...` — fixtures show 72 = brush|NON_CLONE,
   12 = group|NON_CLONE), `mask_name`, `mask_version` (6 =
   `DEVELOP_MASKS_VERSION`), `mask_points` (base64/gz blob of the point
   structs, layouts below), `mask_nb` (point count), `mask_src` (2 floats,
   clone source).

### 1.2 Forms and groups

- Form point structs (`masks.h:155-205`), little-endian, packed:
  - circle: `{center[2], radius, border}` = 16 B
  - ellipse: `{center[2], radius[2], rotation, border, flags}` = 28 B
  - path: per point `{corner[2], ctrl1[2], ctrl2[2], border[2], state}` = 36 B
  - brush: per point `{corner[2], ctrl1[2], ctrl2[2], border[2], density,
    hardness, state}` = 44 B
  - gradient: one anchor `{anchor[2], rotation, compression, steepness,
    curvature, state}` = 28 B
  - group: per child `{formid, parentid, state, opacity}` = 16 B; `state` bits
    (`masks.h:56-69`): `USE=1`, `SHOW=2`, `INVERSE=4`, combine ops
    `UNION=8`, `INTERSECTION=16`, `DIFFERENCE=32`, `EXCLUSION=64`, `SUM=128`.
- A module's mask is always a **group** form; `blend_params.mask_id` points at
  it. Adding a shape: create form, append to group with `UNION` (or `SUM` for
  brushes), save — `dt_masks_gui_form_save_creation`
  (`src/develop/masks/masks.c:336-417`) and `_group_create`
  (`masks.c:305-317`, sets `module->blend_params->mask_id = grp->formid`).
- Point coordinates are **normalized 0..1 over the pixelpipe INPUT**
  (`pipe->iwidth` x `iheight`: for a RAW the full sensor *before* rawprepare's
  border crop), y down, for every module regardless of its pipe position: the
  GUI backtransforms a drawn point through the whole pipe and divides by
  `iwidth`/`iheight` (`src/develop/masks/circle.c:282`, `dt_masks_get_image_size`
  in `masks.h`), and `get_mask` transforms the stored points forward through the
  modules before the masked one. Radii, borders and brush/path widths are
  fractions of `MIN(iwidth, iheight)` (`circle.c:678`, `ellipse.c:234`,
  `path.c:1403`, `brush.c:809`); an ellipse's `radius[0]` lies along `rotation`
  (degrees, measured in input pixels, y down) and `radius[1]` perpendicular to
  it (`ellipse.c:219-245` draws the larger one as the major axis, at
  `rotation - 90°` when `radius[1]` is larger); a gradient's line runs at
  `-rotation` and the mask rises along `(-sin r, -cos r)` in input pixels
  (`gradient.c:700`, `get_mask` 1216), so rotation 0 rises upwards. (Corrected
  2026-11-15: the first version of this note said "the module's input ROI" and
  "a module after crop maps 1:1", which is wrong.)
- Rasterization is headless already: each shape has a `dt_masks_functions_t`
  table with `get_mask`/`get_mask_roi` (`src/develop/masks/*.c`), used by
  `src/develop/blend.c` + `src/develop/blends/blendif_*.c` in the pixelpipe.
  The engine renders the masked fixtures bit-exact (Step 1d), so **no
  processing change is needed** — only the editing/serialization path.
- Which modules can mask: `IOP_FLAGS_SUPPORTS_BLENDING = 1<<1`
  (`src/develop/imageop.h:90`); the host adapter already checks it when
  duplicating instances (`droidtable_host.c:1650`).

### 1.3 How desktop edits masks natively

`src/libs/masks.c` (GUI) drives the same core calls we will use headless:
`dt_masks_create(type)` → set points → `_check_id` (formids start above 100,
`masks.c:282`) → append to `dev->forms` → get/create the module's group →
`dt_masks_group_add_form` → `dt_dev_add_masks_history_item(dev, module, TRUE)`
→ `_dev_add_history_item_ext(..., make_visible=TRUE)` (`develop.c:1458`),
which writes **one history item with the module's current `blend_params`
(including `mask_id`)** and all forms as `masks_history` rows with
`num` = that item's num (`develop.c:1103`, `dt_masks_write_masks_history_item`
`masks.c:1043`). The XMP writer then serializes DB → XMP (`exif.cc`).

### 1.4 What the app already does with masks today

- The engine imports/exports masks losslessly: Step 1d fixtures
  `canon-cr2-masks-7894/8136` (brush, group, ellipse/circle, drawn+parametric,
  retouch clone) render bit-exact on desktop and within ARM tolerance on the
  phone; `validate_masks` (`droidtable_host.c:268-298`) already compares imported
  `masks_history` rows against the sidecar on every open.
- `dd_host_set_module_state` (`droidtable_host.c:1597`) appends a history item
  **preserving the instance's existing blend/mask state** (the header comment
  says so; the item copies `module->blend_params`). So param edits on masked
  modules already keep their masks. What is missing is *changing* the mask.
- Kotlin: `XmpCanonical.decodeBlob` already decodes plain and `gz`-compressed
  base64 (`XmpCanonical.kt:112-175`), and `mask_points`/`mask_src` are in the
  blob attribute list, so `SidecarValidator` already compares them by decoded
  bytes. `SidecarModules` reads `masks_history` (`SidecarModules.kt:130`) for
  the history report only; there is no form-level model yet.
- Edit path (generic today): `EditSession.edits: List<SidecarEdit>` →
  `EngineEdit` (AIDL) → `EngineWorker.processStaged` → `NativeBridge
  .setModuleParams` → JNI → `dd_host_set_module_state`. Save path:
  `dd_host_write_sidecar` stages a candidate → `SidecarValidator.validate`
  (staged == opened + approved edits) → `SidecarStore` publishes safely.
  Preview: persistent session + `dd_host_render_preview` (incremental;
  `mirror_preview_edit` replays edits; a mask change can simply drop the
  preview cache — `free_preview` — desktop does the same for details masks).
- UI: `DarkroomModel.panels()` builds one `ModulePanel` per module instance;
  `ModuleCard` (`DarkroomScreens.kt:676`) renders it. Full-screen editors over
  the preview already exist as a pattern: `CropEditor`/`CropViewport`,
  `RotateEditor`. `ViewTransform` maps viewport ↔ preview pixels;
  `CropFrameKey`/`CropGeometry`/`AshiftGeometry`/`ImageOrientation` model the
  crop, rotate/perspective and orientation edits. (Correction 2026-11-15: they
  are *not* enough to map masks — they do not cover rawprepare's sensor crop,
  lens, enlarge canvas or reordered pipes; the mask editor uses the engine's
  `dd_host_mask_geometry` instead, see M3.)

## 2. Generic vs per-module — the answer

**Masks are generic; no per-module native work is needed.** One edit kind, one
native apply function, one validator rule, one editor component cover every
blending-capable module:

- Blend params ride on *every* history item; `masks_history` is image-global.
  Any module with `IOP_FLAGS_SUPPORTS_BLENDING` can carry a mask — the native
  apply is one function taking (operation, priority, blend blob, forms).
- The only per-module facts are (a) "supports blending?" (a static flag — dumped
  once like the module defaults, shown as the mask button's enabled state),
  (b) the default blend colorspace (already per-module in
  `ModuleLayouts.defaultBlendHex`). The coordinate space is **not** per module:
  every module's forms are stored in the same pixelpipe-input space (§1.2), and
  one generic engine call (`dd_host_mask_geometry`, M3) maps it to the preview
  for any module. (Corrected 2026-11-15: this item used to say the space
  depends on the module's pipe position and can be computed from
  `PipelineOrder` plus the app's flip/crop/ashift models — both wrong.)
- The UI hook is one button/section per `ModulePanel` (added in `ModuleCard` for
  all blending operations) opening one shared full-screen `MaskEditor`
  parameterized by (operation, priority).

Per-module hand-written UI stays as it is for sliders; masks do not add any.

## 3. Steps

Conventions: every Kotlin change ships with JVM tests
(`.\gradlew.bat testDebugUnitTest`, repo rule). Native changes are proven on
the Windows host first (`tools\Test-HostMasks.ps1` style), then packaged
(`tools\New-EnginePackage.ps1`, new `dd.NN` tag) and only then enabled in the
UI. Protocol bump per step that crosses the boundary. Each step lists what the
app does **before** the step lands, so steps are independent and can be done in
any order across sessions without breaking anything.

### M0 — Mask/blend data model in Kotlin (pure JVM, read-only) — no engine change

Before: app unchanged; existing masks render (engine already imports them).

**Done 2026-11-14** (`storage/Masks.kt`, `MasksTest`, `BlendParamsTest`; 695 JVM tests green,
0 failures, 9 pre-existing skips). One correction to the plan found by the fixture
tests: darktable's rule is not "latest row per formid" but "the rows of the single
highest `mask_num < history_end`", because each mask write snapshots the *whole*
form list (`develop.c:1280` `hist->forms = dt_masks_dup_forms_deep(dev->forms)`);
`Masks.effectiveForms` implements that. Also noted for M3: ellipse/gradient
rotations are stored in degrees, and `NO_MASKID` is 0 while `INVALID_MASKID` is -1.

- [x] `storage/Masks.kt`: `MaskType` (values from `masks.h:41-53`), point struct
  (de)serializers with the exact layouts in §1.2 (16/28/36/44/28/16 B,
  little-endian), `MaskForm` (num, formid, type, name, version, source[2],
  points blob, nb), group-point {formid, parentid, state, opacity}.
- [x] `BlendParams` (420 B v14) parse/serialize with named field accessors
  (offsets from `blend.h:180-222`, verified against `DEFAULT_BLEND_HEX` and the
  fixtures: mask_mode@0, blend_cst@4, blend_mode@8, blend_parameter@12,
  opacity@16 (100 = full), mask_combine@20, mask_id@24, blendif@28,
  feathering_radius@32, feathering_guide@36, blur_radius@40, contrast@44,
  brightness@48, details@52, feather_version@56, reserved@60,
  blendif_parameters@68 (64 floats), blendif_boost_factors@324 (16),
  raster_mask_source@388 (char[20]), raster_mask_instance@408,
  raster_mask_id@412, raster_mask_invert@416).
- [x] `SidecarModules.maskState(sidecar, operation, priority)` (delegate to
  `Masks.maskState`): parses `masks_history` + the active item's
  `blendop_params` → the instance's group form, its child forms with combine
  states, mask_mode, parametric blendif, resolving the current form snapshot
  like `dt_masks_read_masks_history` (`masks.c:921`).
- [x] Tests: decode every form of `docs/IMG_7894.CR2.xmp` / `IMG_8136.CR2.xmp` /
  `sample1.cr2.xmp` and assert exact struct sizes/values (brush 24x44 B,
  ellipse rotation 219.98 deg, groups, circle, gradient, path 14x36 B);
  round-trip serialize→parse byte equality for every form blob; blend params of
  every history item (blendop_version 14, 420 B). `MasksTest`, `BlendParamsTest`.

### M1 — Validator + oracle know mask edits (pure JVM) — no engine change

Before: saves with mask edits are rejected fail-closed (validator only approves
param edits), so nothing changes for the user.

**Done 2026-11-14** (705 JVM tests green, 29 Python oracle tests green). The
edit's form list is typed (`List<MaskForm>`) in `SidecarEdit`; the TLV wire
format (`Masks.encodeForms`/`decodeForms`, version 1) is what crosses to the
engine in M2. Validator rule implemented exactly as written below: one history
item (appended, or folded in place when the params equal the last one) with
`blendop_params` == edit.blend, plus one `masks_history` row per form of the
complete resulting form list with `mask_num` == that item's num; at most one
masks-carrying edit per save. The oracle (`compare_edits`) accepts per-edit
`"blend"` (420-byte file) and `"masks_tlv"` (TLV file) with the same rules.

- [x] `SidecarEdit` gains optional `blend: ByteArray?` (420 B v14) and
  `masks: List<MaskForm>?` (null = drawn forms unchanged; empty = cleared,
  requires mask_id 0); `require`s: blend size, form version 6, unique positive
  form ids, group form present when `blend.maskId` references one, TLV size cap.
- [x] `Masks.encodeForms`/`decodeForms`: TLV v1 — `u32 version, u32 count`,
  per form `i32 formid, i32 type, char[128] name, i32 version, f32 source[2],
  i32 nb, u8 points[nb*pointStructSize]`; exact-consumption and id checks.
- [x] `SidecarValidator.applyEdits`: mask edits set `blendop_version`/`blendop_params`
  on the appended (or in-place merged) item and append the expected
  `masks_history` rows (`appendMaskRows`, creating the element when absent);
  blob attributes compared by decoded bytes, so gz-compressed staged files match.
  Tests (`MaskValidatorTest`): merged + appended mask edits accepted, parametric-only
  (no rows), wrong blend/missing/extra/mis-numbered rows and changed point bytes
  rejected, two mask edits rejected, masks_history created when absent.
- [x] Python oracle `tools/compare_xmp_semantics.py` learns the same rule
  (`decode_mask_forms`/`encode_mask_forms`, `_append_mask_rows`, `blend`/`masks_tlv`
  edit fields); 5 new tests in `test_compare_xmp_semantics.py`. Parity against
  real native-saved masked sidecars comes with the M2 host run.

### M2 — Native adapter: apply a mask edit (host proof, then package) — no UI change

Before: protocol < 8 → `EngineWorker` never sends mask edits; old engine answers
`DD_UNSUPPORTED_EDIT` (handled as a recoverable error, like the dd.2/dd.3
mismatch was).

**Done 2026-11-14** (714 JVM tests green, 29 Python oracle tests green,
`tools/Test-HostMasks.ps1` all PASS on the three mask fixtures). Two engine
bugs found by the host proof and fixed: `dt_dev_add_masks_history_item_ext`
must be called with `no_image=TRUE` in the engine (no gui pipes), and a
merged history item's `num` is only set on DB read, so the in-place case is
addressed by list index. Remaining: only the dd.34 Android engine package.

- [x] `droidtable_host.h/.c`: new `dd_host_set_module_mask(image, operation,
  priority, params, params_size, enabled, label, blend_params(420B),
  forms TLV, forms_size)`. TLV per form: `{formid, type, name[128], version,
  source[2], points blob, nb}`. Implementation mirrors desktop:
  find/duplicate the module instance (reuse `set_module_state` logic), build
  each `dt_masks_form_t` with `dt_masks_create` + memcpy points (blob layout
  == point struct layout), create or reuse the module's group (`blend_params.mask_id`),
  append `dt_masks_point_group_t` with the requested state/opacity, copy the
  blend blob over `module->blend_params`, `dt_iop_commit_blend_params`, then
  `dt_dev_add_masks_history_item_ext` (drawn) or `dt_dev_add_history_item_ext`
  (parametric-only) and `dt_dev_write_history_ext` — exactly the desktop
  sequence in §1.3, with `no_image=TRUE` (the engine's develop has no gui
  pipes). A drawn edit never merges into the last item (`include_masks`
  forces a new item); a parametric-only edit merges like a plain edit.
  Fail-closed validation: forms require blend, blend must be 420 bytes,
  module must have `IOP_FLAGS_SUPPORTS_BLENDING`, `blend_cst != NONE`, empty
  form list requires `mask_id 0`, non-zero `mask_id` requires its group in the
  list; the engine DB is read back (`verify_mask_edit`) and the in-memory
  expected sidecar is extended (`expect_mask_rows`) before `write_sidecar`
  accepts. Preview pipe: `free_preview()` on mask edits (full re-render next
  time), as planned.
- [x] Capability: `DD_EDIT_CAPABILITY_MASKS = 1<<25` in `dd_edit_capability`,
  set in `fill_history_report`.
- [x] Protocol 8: `EngineEdit.blend`/`EngineEdit.masks` (nullable byte arrays),
  `EngineProtocol.VERSION = 8` with `MAX_MASK_BYTES = 262144` (Binder budget),
  `SafRequests.toEngineEdit` encodes forms via `Masks.encodeForms`,
  `EngineWorker` routes mask edits through `NativeBridge.setModuleMask` (new
  JNI entry `setModuleMask` in `droidtable_jni.c`) and re-applies them in a
  preview session when blend/masks differ; request validation rejects
  wrong-sized blend, forms without blend, oversized TLV.
- [x] Host proof `tools/Test-HostMasks.ps1` on IMG_7894.CR2 + IMG_8136.CR2 +
  sample1 (2026-11-14, all PASS, `compatibility/local/host-masks/`):
  circle/ellipse/brush/gradient/path draws on exposure/toneequal instances,
  second shape UNION into the same group, invert, parametric-only (blendif),
  clear (closes the Step 1d parametric caveat), and a 5-edit sequence in one
  session; each single edit: oracle-accepted sidecar (`compare_xmp_semantics
  --edits-json` with `blend`/`masks_tlv`), pixels measurably change,
  `darktable-cli` reload pixel-identical, HQ render identical, repeat
  unchanged, RAW/XMP untouched; rejection cases (no group in list, clear
  with mask_id, forms without blend, short blend, mask on flip) fail closed
  with the expected messages. Probe helper `tools/prepare_mask_edit.py`
  builds params/blend/TLV from the opened sidecar + a JSON action spec;
  the default probe takes `mask:PRIORITY BLEND_FILE FORMS_FILE` edit groups.
- [x] JVM tests for the protocol mapping: `EngineWorkerTest` (mask edit
  routed via `setModuleMask`, parametric-only = blend without TLV, three
  rejection cases, session re-apply on mask change) and `SafRequestsTest`
  (blend + TLV in the parcelable); full `testDebugUnitTest` green
  (714 tests, 0 failures, 2026-11-14).
- [x] Engine package `5.6.2-dd.34` (adapter-only change on the same fork
  commit, like dd.10-dd.16): built locally with `New-EnginePackage.ps1
  -AllowUnpublished` and used for the M3 phone check (see M3); the tag is not
  pushed and the package not published yet. Superseded by dd.35 (M3 mask
  geometry), also local only.

### M3 — Generic drawn-mask UI (the mask button + full-screen editor)

Before: M0 gives a read-only mask model (no display); without M2 the button is
disabled with a note (capability bit). App otherwise unchanged.

- [x] `ModulePanel` gains `mask: MaskSummary?` (null = module cannot blend, has
  no active instance, or the instance has no blend blob in the history —
  `setMask` would refuse it anyway; else mode bits + form count + "edited"
  marker). `DarkroomModel.maskSummary` fills it from M0's `maskState`; the
  blending-capable operations come from the engine (protocol 11,
  `dd_host_blending_operations` → `EngineResult.blendingOperations` →
  `EditSession.maskableOperations` / `DarkroomModel.blendingOps`), which
  reports darktable's real `IOP_FLAGS_SUPPORTS_BLENDING` set of the open image
  (previously the static `Masks.BLENDING_OPERATIONS` dump, kept as the fallback
  until the engine reports). The mask button also appears on missing-module
  headers (`MissingModuleHeader`) for blending-capable operations with an
  active instance, via `DarkroomModel.openMaskEditorForOperation`. Capability guard:
  `EngineProtocol.MASKS_SUPPORTED = VERSION >= 8` (one APK, the pin moves with
  the protocol; the C bit `DD_EDIT_CAPABILITY_MASKS` is deliberately not
  surfaced via JNI).
- [x] `ModuleCard`: one "Masks" icon button per card (`ic_mask.xml`, next to
  add-instance/rename), shown when `mask != null`, enabled when the panel is
  available; opens `DarkroomViewModel.openMaskEditor`. When the instance has an
  active mask (`MaskSummary.active`: drawn, parametric or a pending mask edit)
  the button gets a `primaryContainer` background, otherwise it stays plain.
- [x] `MaskEditor` full-screen over the preview (`MaskScreens.kt`, hosted in
  `DroidtableApp` while `maskEditing != null`): shape picker (circle, ellipse,
  path, brush, gradient — desktop's set minus clone/AI; icon chips
  `ic_shape_*.xml`, no text), drag to create (a
  plain tap is ignored), handles to move/resize/rotate, the feather drawn as a
  dashed outline one border outside the shape (`MaskOutlines.border`, draggable
  to change the width: `Hit.FEATHER` → `featherSelectedTo`; gradients have no
  border; ellipse feather follows ellipse.c's proportional flag — `r*(1+border)`
  when set, `r+border` otherwise, the fixtures' ellipses have border 7.0 with the
  flag set), per-shape feather +
  opacity sliders, combine-mode dropdown (union/intersection/difference/
  exclusion/sum) and invert per group child, form list with delete/duplicate/
  rename; X/check top bar like crop's editor. Editor state is the pure-JVM
  `MaskEditor` class (`ui/MaskEditor.kt`). Drag semantics (all lengths and
  angles in darktable's mask units, `MaskSpace`): circle = center at the press,
  radius = drag length; ellipse = center at the midpoint, `radius[0]` = half the
  drag along its angle, `radius[1]` = 0.6 x that; gradient = anchor at the
  press, the mask rises towards the release point; path/brush = a straight
  two-point stroke (controls at a third, border 0.02 on both sides). Handles:
  center/anchor moves, the outline resizes (ratio of the distances from the
  center), the ellipse's major-axis end and the gradient's handle 0.1 units on
  its rising side rotate; touch tolerance is converted to mask units at the
  touch point (`MaskMapping.unitTolerance`).
- [x] Zoom/pan in the mask editor canvas (2026-11-15): two-finger pinch zooms about the centroid and pans, a double tap zooms to 2.5x at the tap (or back to the fit), one finger pans when zoomed and no shape is hit, and a `1:1` button in the top bar resets. The same `ViewTransform` as the darkroom preview drives a zoom-aware `CropViewport` (new `scale`/`offsetX`/`offsetY` parameters; the defaults keep the crop editor unchanged), so the outlines, handles, rubber band and the touch tolerance all follow the zoom. `CropViewportTest` covers the zoomed viewport. The fit and zoom are computed against a fixed reference canvas size (the first layout; only a width change, e.g. rotation, gets a new reference via `ViewTransform.resizedTo`), so the selected form's sliders appearing — which only shrinks the canvas height — leaves the image pixel-identical (`ViewTransformTest`).
- [x] Coordinate mapping (reworked 2026-11-15, protocol 9, engine dd.35): stored
  forms showed in the wrong place. The analytic Kotlin chain (crop, flip,
  ashift) missed rawprepare's sensor-border crop (IMG_7894/8136: 266 px left,
  38 px top of a 6288 x 4056 sensor; sample1: 164 left, 72 top, 6 right,
  8 bottom of 8896 x 5920), enlarge canvas,
  lens distortion and custom pipe orders, and the overlay scaled radii by
  width/height instead of darktable's `MIN(w, h)` (circles too wide by
  width/height along the sensor's long side: 1.55x on the EOS M5 fixtures), drew ellipses/gradients with unmapped rotations (gradient angle
  sign inverted) and paths as straight corner polylines. Now the engine samples
  darktable's own distort chain: `dd_host_mask_geometry` returns the pipe input
  and preview sizes plus a 65 x 65 forward (stored → preview) and backward grid
  computed with `dt_dev_distort_transform/backtransform_plus(DIR_ALL)` on the
  preview pipe after the pending edits (the info request now carries them).
  `MaskMapping` (ui/MaskGeometry.kt) interpolates the grids; `MaskSpace` applies
  the `MIN(w, h)` units; `MaskOutlines` reproduces circle.c/ellipse.c/
  gradient.c/path.c/brush.c outlines (Bézier for paths/brushes) mapped point by
  point; `MaskShapes` and `MaskEditor` (create, hit-test, resize, rotate) use the
  same conventions, the gradient drag points to where the mask rises.
  `tools/Test-HostMaskGeometry.ps1` proves it on all three fixtures: grid round
  trip < 5e-6, the forward grid equals an independent rawprepare + EXIF
  orientation (+ crop) formula to 4e-8 (5.6e-4 with crop), and a rendered +2 EV
  circle mask lies inside the predicted outline (≥ 99.8 % of the changed
  pixels; 7894 with and without crop, 8136 with lens + crop, sample1 with
  ashift + lens); the pre-fix mapping's outline covered only 59-65 % changed
  pixels there (too large). Interpolation is exact where the map is affine
  (sensor crop, orientation, crop, canvas) and sub-pixel for lens/perspective.
  The editor asks for the geometry when it opens (one session-info request
  with the main preview's edits); the grid is not refreshed while it is open,
  which is fine because the editor changes no geometric module. Lens note and
  the old analytic chain (`lensNote`, `ImageOrientation.mapPoint/unmapPoint`,
  `AshiftGeometry.invert`) were removed.
  Proof run `compatibility/local/host-mask-geometry/20261115T072648049Z`; phone
  `tools\Test-AndroidMasks.ps1 -Install` with dd.35 (job 6: geometry through
  Binder + JNI, same golden) ALL 16 checks PASS
  (`compatibility/local/android-masks/20261115T073640612Z`). Pending: the
  owner's visual check of the editor overlay on IMG_7894/8136.
- [x] `EditSession.setMask(operation, priority, blend, forms)`: new edit kind
  on `Target` (baselineBlend/baselineForms captured in `found()`), coalescing
  per instance (latest mask state wins; equal-to-baseline removes the edit
  again), replayed with the param edits on every preview/save, so engine death
  loses nothing; undo/redo/discard work through the existing paths. Guards:
  `NOT_MASKABLE` for operations outside `BLENDING_OPERATIONS`,
  `NO_SUCH_INSTANCE` without a history instance + blend blob,
  `MASK_SAVE_LIMIT` when another instance already has drawn forms in the same
  save (the validator's one-drawn-mask-per-save rule), and `require` fail-closed
  on form versions/ids, group-required and mask_id-0-on-empty rules.
- [x] `DarkroomViewModel` routes the editor's accept (`acceptMaskEditor`) to
  one `setMask` call → one `SidecarEdit` with blend+forms →
  `PreviewScheduler` re-render; cancel leaves everything untouched.
- [x] Tests: `MaskGeometryTest` (grid parsing/repair/interpolation, the
  IMG_7894 sensor-crop + EXIF 8 golden, `MaskSpace` units, darktable outlines
  for circle/ellipse/gradient/path/brush, drag shapes), `EditSessionMaskTest`
  (coalescing, wire edit content, baseline-removal, guards), `MaskEditorTest`
  (drag-create, move/resize/rotate/feather, delete/duplicate/rename, hit
  testing in mask units incl. Bézier paths, TLV round-trip, setMask
  acceptance), `EngineWorkerTest` (mask geometry applies the pending edits
  first; bad grids/edits rejected; native failure), `DarkroomModelTest` mask
  summary/button/editor wiring — 756 tests, 0 failures (2026-11-15). Phone check
  `tools\Test-AndroidMasks.ps1` (Fairphone 6, 2026-11-14) ALL PASS on the dd.34
  engine package: a drawn circle on exposure prio 1 goes through the real
  Binder path (`EditSession.setMask` → `dd_host_set_module_mask`), changes the
  preview pixels, saves a verified XMP the Python oracle accepts as "original
  + one mask edit", reloads pixel-identical to the edit preview, and desktop
  darktable reloading the saved XMP matches the phone preview within the
  Android tolerance; a mask edit on flip is refused (`NOT_MASKABLE`, no-op
  save); no backups left, RAW and fixture XMP unchanged. The dd.34 package
  only repackages the M2 adapter (JNI `setModuleMask` was already in the
  tree); `compatibility/darktable-target.json` bumped to `5.6.2-dd.34` and a
  local (unpushed) tag `droidtable-5.6.2-dd.34` created in the fork worktree for
  `New-EnginePackage.ps1 -AllowUnpublished`.

### M3b — Usable path and brush tools (implemented 2026-11-25, the owner's phone check passed 2026-12-11)

Before: path and brush are created by one drag as a straight two-point stroke
(`MaskShapes.strokePoints`, controls at a third, border 0.02). A path cannot get
more corners, its corners and Bézier handles cannot be edited, and a brush cannot
be painted freehand. The data model, TLV, `setMask`, validator, engine apply and
outline drawing already handle any number of points (`MAX_TLV_BYTES` 1 MiB ≈
23k brush points), so this step is **UI + pure-Kotlin geometry only, no engine
or protocol change**.

Desktop reference (5.6.2): `path.c` `_path_events_button_pressed` (1933-2385):
click adds a corner (the last one follows the mouse), ctrl+click adds a sharp
corner, right-click or clicking the first point closes (≥ 3 corners);
editing: drag a corner, ctrl+click a corner toggles smooth/sharp
(`DT_MASKS_POINT_STATE_NORMAL`/`USER`), drag a Bézier handle (sets `USER`,
`DT_MASKS_BEZIER_NONE` keeps the opposite handle's angle and scale, shift =
single, ctrl = symmetric), right-click a handle resets it, ctrl+click a segment
inserts a corner, drag a segment moves its two corners, drag a per-corner
border handle changes that corner's feather, right-click a corner deletes it
(the form when < 3 remain). Smooth corners get catmull-rom controls from
`_path_init_ctrl_points` (469). `brush.c`: a stroke records the raw samples
(+ pen pressure), on release maps them through the pipe, applies
`pressure_sensitivity` (off / hardness abs|rel / opacity abs|rel / size rel),
simplifies with `_brush_ramer_douglas_peucker` (epsilon² = smoothing factor
0.0025|0.01|0.04 × border², 1858-1905) and `_brush_init_ctrl_points` (328); a
tap makes a dot (second sample +0.01/-0.01). Defaults (`darktableconfig.xml`):
path border 0.05; brush border 0.05, hardness 0.66, density 1.0; smoothing
medium; pressure off.

Design (touch adaptation; desktop modifiers become explicit toggles):

1. **Editor modes** in the pure-JVM `MaskEditor`: `Idle`, `Selected(form,
   point?)`, `PathCreating(corners)`, `BrushPainting(samples, settings)`. The
   canvas only translates touches into mode calls, so the whole state machine is
   JVM-testable. Two fingers always mean zoom/pan in every mode and cancel only
   the gesture in progress (never the placed corners).
2. **Path creation** (path chip selected): each tap adds a corner; while the
   finger is down the new corner follows it and is placed on lift (desktop's
   "last point follows the mouse"), so it can be positioned precisely. A bottom
   creation bar shows: corner count, **Sharp** toggle for the next corner
   (desktop ctrl+click), **Undo corner**, **Cancel**, **Done** (enabled at ≥ 3
   corners). Tapping within the touch tolerance of the first corner closes the
   path like desktop's `creation_closing_form`. The live preview draws the
   Bézier through the placed corners plus the dashed closing segment and the
   feather outline. New corners get border 0.05 and `NORMAL` state; controls
   come from a Kotlin port of `_path_init_ctrl_points`.
3. **Path editing** (path selected): corners drawn as handles (smooth = circle,
   sharp = square, as desktop distinguishes them); tapping a corner selects it
   and shows its two Bézier handles and a per-corner feather dot on the dashed
   outline. A point bar for the selected corner: **Smooth/Sharp**, **Reset
   curve** (back to `NORMAL`), **Delete corner** (deletes the form after a
   confirm when < 3 would remain), **Handle mode** (linked = desktop default /
   single / symmetric). Drags: corner → move it; handle → path.c's handle math
   for the chosen mode (`_set_ctrl_scale`/`_set_ctrl_angle`/
   `_set_ctrl_symmetric`, sets `USER`); feather dot → that corner's border;
   segment → moves its two corners; inside → moves the form. A double tap on a
   corner removes it from the path (desktop right-click on a corner, decided by
   the owner 2026-11-25); when fewer than 3 corners would remain, a confirm
   offers to delete the whole form, as desktop removes the form then
   (`path.c` 2275-2310). A double tap on a segment inserts a corner there
   (desktop ctrl+click), the inserted corner is selected. The same double tap on a
   brush segment inserts a node (brush.c ctrl+click: border, hardness and density
   interpolated at the segment position); a drag on a brush stroke still moves the
   whole form. Owner's decision 2027-01-02: removing and adding corners/nodes is a
   double tap (was a long press). Hit priority: selected corner's handles > corners > feather dots >
   segment > inside > other forms, with 48 dp touch targets and nearest-wins on
   overlap. The existing whole-form feather/opacity sliders stay.
4. **Precision aids** (both tools): a loupe (magnified inset in the corner
   opposite the finger, ~3x, with a crosshair) while a corner, handle or
   feather dot is dragged or a corner is being placed; handles are drawn small
   but hit with the touch tolerance. The retouch editor's source selection gets
   the same loupe while its yellow crosshair is dragged (same shared canvas).
   Each clone/heal shape is also drawn as a yellow copy shifted onto its source
   (the selected one solid, the others dimmed; the plain shape without the dashed
   feather), like desktop's source outline, so the copied area is visible
   (`RetouchEditor.sourceForm`, 2027-01-01); an arrow head on the connector points
   from the source to the target.
5. **Brush painting** (brush chip selected): one finger paints; the live stroke
   is drawn as a translucent ribbon of the current size; on lift the samples
   are mapped to module coordinates (`MaskMapping.toModule` per sample),
   pressure is applied per the setting, then RDP + `_brush_init_ctrl_points`
   ports produce the form, added to the group like desktop's brush (`SUM`). Each
   stroke is its own form. A finished stroke switches to editing it, like every
   other shape (owner's decisions 2027-01-01 for retouch, 2027-01-02 for the mask
   editor): the brush turns off and the new stroke is selected, so the next touch
   adjusts it rather than painting another. A double tap on a form never zooms. A brush bar: **Size**, **Hardness**, **Opacity**
   (density) sliders for the next stroke with a size ring drawn at the canvas
   center while a slider moves, **Undo stroke**, **Done**. A tap paints a dot.
   Stylus pressure (`PointerInputChange.pressure`, only for
   `PointerType.Stylus`) maps through darktable's pressure modes; the mode and
   brush smoothing become settings with desktop's defaults (off, medium).
6. **Brush editing** (stroke selected): the stroke's nodes are drawn as
   handles; a double tap on a node removes it from the stroke (same gesture as
   for path corners, owner 2026-11-25; desktop right-click, `brush.c` 1694),
   controls re-initialised by the `_brush_init_ctrl_points` port; when fewer
   than 2 nodes would remain, a confirm offers to delete the whole stroke, as
   desktop does. Move, delete, duplicate, and the three sliders apply to all
   its points. Dragging single nodes or their handles (desktop allows it) is
   deferred to after the owner's check.
7. **Editor undo**: an undo/redo stack of form snapshots inside the editor
   (corner adds, drags, strokes), independent of the history panel; X still
   discards everything, ✓ still produces one `setMask` edit.

Open owner decisions (product/UI scope), implemented conservatively meanwhile:
- an **erase** toggle in the brush bar that paints the next strokes with
  `DIFFERENCE` (valid darktable data, but desktop has no such button) — not
  built; the combine dropdown can set a stroke to difference;
- the loupe position and size — built as planned: 64 dp radius, 3x, in the top
  corner away from the finger, with a crosshair;
- whether path creation should also accept press-drag-release to pull out the
  new corner's handles (Illustrator-style; desktop does not do this) — not
  built; the drag places the corner, like desktop.

As implemented (differences from the design above): "Opacity" in the brush bar
is the stroke's group opacity, like desktop's ctrl+scroll (brush density stays
1.0 and only pressure modes change it, `brush.c` 1494); "Undo stroke" is the
editor's undo button (top bar / side bar) rather than a bar button; brush nodes
can also be dragged (the same corner drag as paths). The editor's undo/redo is
in the mask editor only — the retouch editor gets the path/brush tools but no
undo, because its per-form retouch settings live outside `MaskEditor`. Pressure
sensitivity and brush smoothing are Lighttable settings ("Brush masks",
`BrushPressure`/`BrushSmoothing`, darktable's option strings and defaults).
Found on the way: new group children had no combine bit, and the combine
dropdown's "Union" had none either; darktable's group then *copies* the later
shape over the earlier ones (`group.c` 438), so only the last shape counted.
New children now get desktop's defaults (`dt_masks_group_add_form`: none for
the first child, UNION after it, SUM for brushes) and "Union" carries
`DT_MASKS_STATE_UNION`.

Sub-steps (each shippable, committed separately):
- [x] M3b.1 Geometry ports, golden-tested against C extracted from
  `droidtable-build\source` (as `AshiftFitTest`): `_path_init_ctrl_points`,
  path.c handle modes, `_brush_ramer_douglas_peucker`,
  `_brush_init_ctrl_points`, pressure mapping; check `MaskOutlines.border` for
  N-corner paths (clockwise handling of `_path_is_clockwise`) against path.c.
  Done: `MaskCurves` + `MaskCurvesTest` (goldens from the verbatim C), the
  path feather outline only on the outer side with per-corner smoothstep
  borders, the brush outline as a ribbon with round caps.
- [x] M3b.2 Path creation mode + creation bar (`MaskEditor` state machine
  tests: tap sequence, sharp corner, undo corner, close on first corner, cancel,
  two-finger interruption).
- [x] M3b.3 Path editing: corner/handle/feather-dot/segment hits, point bar,
  insert corner, double-tap delete corner incl. the < 3 corners confirm
  (`MaskEditorTest`).
- [x] M3b.4 Brush painting + brush bar + settings (sample recording, dot,
  simplification, continuous strokes, pressure modes) and node display with
  double-tap delete node incl. the < 2 nodes confirm.
- [x] M3b.5 Loupe and editor undo/redo. Tests for M3b.2-5:
  `MaskEditorPathBrushTest`, `BrushSettingsTest`.
- [ ] M3b.6 Verification: host proof (new `tools\Test-HostMaskPath.ps1` or an
  extension of `Test-HostMaskPreview.ps1`) that a 6-corner path with mixed
  smooth/sharp corners and per-corner borders, and three brush strokes, render
  inside the predicted outlines and that desktop darktable renders the saved XMP
  equal to the phone (Android tolerance); phone run of
  `tools\Test-AndroidMasks.ps1` with a multi-corner path; owner's hands-on check
  on the Fairphone 6. Update `docs/test-coverage.md` and `ROADMAP.md`.
  Done so far: `tools\Test-HostMaskGeometry.ps1` draws the app's 6-corner path
  (one sharp corner, borders 0.003/0.006) and one L-shaped brush stroke (the
  `MaskCurves` output) and checks their rendered pixels against the predicted
  outlines — all PASS (`compatibility\local\host-mask-geometry\20261125T113515437Z`,
  see `docs/test-coverage.md`). Phone (2026-11-25, Fairphone 6):
  `tools\Test-AndroidMasks.ps1 -Install -Shape path` and `-Shape brush` (the same
  path and stroke, unioned / summed into exposure prio 1's group on IMG_7894)
  ALL 18 checks PASS each — preview changes, verified save the oracle accepts,
  reload equals the edit preview, and desktop darktable reloading the
  phone-saved XMP matches the phone preview within the Android tolerance
  (`compatibility\local\android-masks\20261125T115602664Z`,
  `...\20261125T120043900Z`). Open: the owner's hands-on check.

Untestable on the JVM: the Compose canvas gesture plumbing and drawing (loupe,
ribbon, bars); all decisions they make live in `MaskEditor`/geometry classes
that are unit-tested.

### M4 — Parametric mask (blendif) on the same panel

Before: drawn masks only; parametric section hidden.

- [x] The mask panel's "parametric" section (2026-12-01): channel dropdown per
  `blend_cst` (Lab L/a/b/C/h, RGB g/R/G/B + H/S/L, scene Jz/Cz/hz — the
  `DEVELOP_BLENDIF_*` tables in `blend.h:126-171` and blend_gui.c's
  `Lab_channels`/`rgb_channels`/`rgbj_channels`, in `Blendif.channelsFor`),
  in/out ramp sliders (4 points 0..1), boost-factor sliders (0..18 EV hard,
  Jz/Cz offset -6.64385619), active/invert toggles per in/out channel
  (blendif bits ch and ch+16), plus opacity/feather/blur/contrast/brightness/details
  sliders (blend_gui.c widget ranges) and the combine combo
  (`dt_develop_combine_masks_names`). Model: `BlendParams.blendifParam`/
  `setBlendifParam`/`boostFactor`/`setBoostFactor`; editor: `MaskEditor.setParametric`
  (mask_mode |= CONDITIONAL, default channel mask when none active),
  `setBlendCst`, `setChannelActive/Inverted`, `setBlendifParam`, `setBoostFactor`,
  the blend sliders and `setMaskCombine` (all undoable via the blend snapshot).
- [x] Same edit path as M3 (blend blob only, mask_mode |= CONDITIONAL);
  native apply is the same M2 function — the host validator already accepts
  CONDITIONAL (`droidtable_host.c:467-468`), no engine change needed.
  Desktop parity: ranges and channel tables ported from `blend_gui.c`.
- [x] Tests (2026-12-01): `BlendParamsTest` blendif/boost accessors + channel
  tables (4 new), `MaskEditorTest` parametric API incl. undo and the
  parametric-only session edit (6 new), `MaskValidatorTest`
  drawn+parametric accepted (1 new); 1052 JVM tests green, 0 failures.
- [x] Host proof parametric-only + drawn+parametric on the mask fixtures
  (2026-12-02, `tools\Test-HostMasks.ps1` ALL PASS, evidence
  `compatibility\local\host-masks\20261202T075930374Z`): the parametric
  steps (blend blob with CONDITIONAL + blendif bit + opacity) change pixels,
  the XMP oracle accepts the saved sidecar, repeats are unchanged and
  desktop darktable reloading it matches bit-for-bit. Phone check
  (2026-12-02, `tools\Test-AndroidMasks.ps1 -Shape parametric` ALL 20 PASS,
  evidence `compatibility\local\android-masks\20261202T083017211Z`): the
  parametric edit (CONDITIONAL + GRAY_in ramp sculpted, drawn forms
  unchanged, blend-only edit) changes the preview, saves a verified XMP the
  oracle accepts, reload equals the edit preview, desktop reload matches
  within tolerance. The `-Shape parametric` probe and the
  `set_blend_float`/`set_blend_int` spec overrides in `prepare_mask_edit.py`
  landed in commit c8dd490. Update `docs/test-coverage.md` and `ROADMAP.md`.

- [x] Gesture-nav fix for the ramp slider (2026-12-02): the slider canvas is marked
  `systemGestureExclusion()` (androidx.compose.foundation), so on phones with
  swipe-from-edge back navigation a swipe starting on the slider drags a marker
  instead of going back; markers enlarged to 13 dp, hit tolerance 0.08 of the track
  width. Verified on the Fairphone 6: `adb shell input swipe 40 <slider-y> 400
  <slider-y>` stays in the mask editor while `input swipe 2 <slider-y> 400 <slider-y>`
  still goes back; 1057 JVM tests green, `Test-AndroidMasks.ps1 -Shape parametric`
  18/18 PASS (evidence compatibility/local/android-masks/20261202T135242021Z).

- [x] Blendif channel view (2026-12-02, desktop's 'c' over a ramp slider, blend_gui.c:2311): each
  channel tab carries its `display_channel` bits (pixelpipe.h:70-90, now `Blendif.Channel.displayChannel`),
  a small `c` chip next to the In/Out row toggles the channel view of that channel (+DISPLAY_OUTPUT for
  the out slider) in the mask editor's overlay. Engine protocol 16: `RenderRequest.maskDisplay` ->
  `dd_host_render_mask`'s new maskdisplay parameter sets request_mask_display to those bits and runs the
  preview pipe WITH gamma, so gamma.c's `_channel_display_*` renders the false-color channel exactly like
  desktop (0 = the existing yellow 'show mask'). Host proof `Test-HostMaskPreview.ps1` ALL PASS incl. the
  channel run (differs from the yellow mask and the plain render; evidence
  compatibility/local/host-mask-preview/20261202T160948959Z); 1057 JVM tests green; phone suite extended
  with a `mask-channel` job (`Test-AndroidMasks.ps1 -Shape parametric`, maskdisplay=10):
  21/21 PASS incl. channelPreviewApplied/channelPreviewChangedPixels (evidence
  compatibility/local/android-masks/20261203T072351096Z).

- [x] Blend modes like desktop's blending box (2026-12-04, app only, no engine or
  protocol change: `blend_mode`/`blend_parameter` already ride the 420-byte blend
  blob). The mask panel opens with a "Blend" section: the blend colorspace combo
  (moved here from the parametric section), the blend mode combo with desktop's
  per-colorspace sections (blend_gui.c `dt_iop_gui_update_blending`: Lab / RGB
  display / raw "normal & difference, lighten, darken, contrast enhancing" plus
  Lab/RGB color channel and chromaticity & lightness; scene RGB "normal &
  arithmetic, color channel, chromaticity & lightness"; a mode the colorspace does
  not offer is listed under "deprecated"), the "reverse" toggle (the
  `DEVELOP_BLEND_REVERSE` flag), the fulcrum slider (EV, soft -3..3, hard -18..18,
  shown only for scene-RGB add/multiply/subtract/divide/RGB channel modes like
  `_blendif_blend_parameter_enabled`) and opacity (moved here from the parametric
  section). Desktop behaviors kept: a mode without fulcrum resets it to 0, a
  colorspace change resets mode and fulcrum (`dt_develop_blend_init_blendif_parameters`).
  Decision: desktop only shows the blending box after a mask mode is picked; the
  app has no mask-mode tabs, so using a blend control on an instance without any
  mask turns on desktop's "uniformly" mode (`mask_mode` DISABLED -> ENABLED),
  which blends the whole module output. Tables in `BlendModes` (Masks.kt),
  actions in `MaskEditor` (`setBlendMode`, `setBlendReversed`, `setBlendParameter`).
  JVM: `BlendModesTest` (7), `MaskEditorTest` blend cases (4). Host:
  `Test-HostMasks.ps1` steps blend-multiply, blend-reverse-subtract-fulcrum,
  blend-uniform-multiply (7894), blend-lightness, blend-lab-overlay (8136): the
  oracle accepts each save and desktop darktable reloading it matches. Phone:
  `Test-AndroidMasks.ps1 -Shape blend` all PASS (multiply on exposure prio 1,
  desktop reload matches the phone preview).
  Not yet: desktop's mask-mode tabs (off / uniformly / drawn / parametric / raster
  as one control) and the feathering guide combo.

### M5 — Mask display overlay and manager polish (optional, after M3)

Before: the full-screen editor (M3) draws the outlines of the instance's forms;
the normal darkroom preview shows only the rendered effect.

- [x] In the mask editor (2026-11-15): a "show mask" toggle (eye button
  `ic_mask_show.xml`, highlighted while on, gated on `EngineProtocol.VERSION >= 10`)
  overlays the mask in yellow using darktable's own render — native
  `dd_host_render_mask(image, operation, priority, ...)` sets
  `module->request_mask_display = DT_DEV_PIXELPIPE_DISPLAY_MASK` on the preview
  pipe (the exact "show mask" path desktop uses: drawn shapes, parametric
  blendif masks, combine modes, blur/feathering), runs `process_preview`, and
  writes an RGB48 PNG already composited in yellow (gamma.c `_mask_display` formula, full strength); the app draws it as-is
  (`DarkroomViewModel.renderMaskOverlay`, debounced 400 ms during drags, fed by
  `EditSession.maskPreviewEdit` so in-progress editor state is included without
  mutating it). Host proof: `tools/Test-HostMaskPreview.ps1` +
  `tools/check_mask_preview.py` (drawn masks non-trivial, parametric-only ramp
  ~99% mid, repeat pixel-identical, fail-closed rejections; 32 checks pass).
  Engine package: protocol 10 ships in `droidtable-engine-5.6.2-dd.37` (fork commit `dddf6ace04` adds an engine-only blend.c guard so `request_mask_display` is honored headless; the adapter renders the mask via the pipe output alpha with all modules after the target disabled).
- [ ] Draw form outlines on the normal darkroom preview too, reusing M3's
  `MaskOutlines` + `MaskMapping` (outlines must be mapped point by point,
  never drawn as analytic circles/ellipses in preview space: lens and
  perspective bend them); dashed border = feather (darktable's
  `_get_points_border` with the border in `MIN(w, h)` units).
- [ ] "Show mask" toggle on the normal darkroom preview (not just the editor):
  same native `dd_host_render_mask` call as M5's editor toggle; the overlay must
  follow the current preview's edits, so it re-renders with the preview (or the
  preview re-renders after a mask-display toggle, as desktop does).
- [ ] Manager list per instance: forms of the group with reorder (state ops),
  delete, duplicate, rename; unused-form cleanup semantics mirroring
  `dt_masks_cleanup_unused` (`masks.c:2209`) on the native side at save time.
- [ ] Tests + host/phone checks as above.
- [x] Bug fix (2026-12-03): the eye button showed no yellow overlay for a *new*
  mask (old, already-saved masks still worked) because `EditSession.maskable()`
  required the history instance to already carry a `blendop_params` row; a new
  mask has none, so `maskPreviewEdit` returned null and the engine rendered the
  saved (empty) mask. Now any in-history instance is maskable (the save appends a
  clone carrying the blendop row - validator-proven), `DarkroomModel.maskStateOf`
  starts such an instance from the module's default blend so the mask button
  shows and the editor opens, and `EngineWorker` no longer pre-rejects mask-render
  ops outside `EDITABLE_OPERATIONS` (`dd_host_render_mask` fails closed on its own:
  missing instance or no `IOP_FLAGS_SUPPORTS_BLENDING`). JVM: blob-less cases in
  `EditSessionMaskTest` + `MaskValidatorTest`, `EngineWorkerTest` updated.
- [x] Bug fix (2026-12-03, phone-verified): the eye button also failed with
  "No such module instance in the preview pipe" for modules whose card id is
  not the darktable operation (`colorBalanceRgb` vs `colorbalancergb`,
  `localContrast` vs `bilat`, ...): `DarkroomViewModel.renderMaskOverlay` sent the
  raw panel-id prefix as `maskOperation`. Now resolved through
  `DarkroomModel.operationOf` (also used by `openMaskEditor`/`openRetouchEditor`).
  Verified on the Fairphone 6: new parametric mask on Color balance rgb of
  IMG_8376 shows the yellow overlay (14.2% yellow px), saved mask on IMG_7894
  still shows; `Test-AndroidMasks.ps1 -Shape parametric` green.
- [x] Mask overlay composite (2026-12-03, phone-verified): outside the mask the
  render showed the grayscale luminance (desktop's gamma.c `_mask_display` with
  `develop_mask_mix`), which reads as white on bright photos. `process_preview`
  now composites per channel: the actual color image outside the mask, yellow
  inside, blended by the mask alpha (feathered edges show as a gradient).
  Phone: yellow circle over the color photo on IMG_8376.
- [x] Bug fix (2026-12-03, phone-verified): the mask overlay of Lab-blending
  modules (e.g. local contrast/bilat on IMG_20261117_162403461.dng) rendered as
  false colors: the single pipe pass ran only up to the target with later modules
  disabled, leaving the output in the target's colorspace (Lab), misread as RGB.
  A plain "show mask" is now two pipe passes: mask pass (pipe up to the target,
  mask into alpha) + full-pipe pass for the image RGB; composite
  srgb(image)*(1-m) + yellow*m. Phone: Local contrast on the DNG shows the color
  photo with the yellow circle; Test-HostMaskPreview.ps1 ALL PASS (49 checks).
- [x] Mask preview speed and stable photo (2026-12-04, engine dd.46, protocol 17):
  the two-pass render above flushed the whole preview cache twice and the preview
  was dropped after every mask render and every mask edit (9.0 s per overlay update
  on the DNG, Windows probe); the second pass also changed the photo under the
  overlay (in-progress mask applied, sRGB curve applied twice). Now one pass up to
  the target with desktop's targeted cache invalidation (`iop_order` of the target),
  the engine returns the mask as gray and the app tints it yellow (alpha = mask,
  `MaskOverlay`) over the editor's unchanged preview, and mask edits are mirrored
  into the preview develop (`mirror_preview_edit`) instead of reloading the image.
  DNG: 0.29 s per mask render; the normal preview afterwards is pixel-identical.
  Host: Test-HostMaskPreview / Test-HostMasks / Test-HostRetouch ALL PASS; phone:
  Test-AndroidMasks.ps1 (default and -Shape parametric) all PASS. Details in
  `docs/native-engine.md`.

### M5 — Mask preview design decisions (2026-12-04, dd.46, protocol 17)

These decisions settle how the editor's "show mask" overlay works. Keep them
unless a new decision replaces them; record that decision here.

1. **The engine returns only the mask; the app draws the yellow.** A plain mask
   render (`maskDisplay` 0) is a gray PNG (R = G = B = mask). `MaskOverlay.tint`
   turns it into yellow with alpha = mask, drawn over the editor's existing
   preview bitmap. *Why:* the photo under the overlay must not change while the
   mask is edited (owner's report 2026-12-04). An engine-side composite needs the
   image RGB, which is either in the target's blend colorspace (Lab for bilat →
   false colors, the dd.45 bug) or needs a second full pipe pass (slow, shows the
   in-progress mask's effect). *Rejected:* engine composite in one pass (wrong
   colorspace), two passes (c57f041: 9 s per update on the DNG, photo changes).
2. **The color photo outside the mask, full yellow inside** (preview*(1-m) +
   yellow*m). *Why:* the owner chose this over desktop's grayscale outside
   (gamma.c `_mask_display` with `develop_mask_mix`) on 2026-12-03 (06a9441),
   because gray reads as white on bright photos. Desktop's gray look stays a
   deliberate difference; offered again 2026-12-04, not taken.
3. **The background is the preview the editor opened with**, not a re-render
   with the in-progress mask. *Why:* stability while dragging; the module's
   effect is seen after accepting the editor, like a normal edit.
4. **The channel view ('c', `maskDisplay` != 0) and filmic's highlight mask stay
   engine-rendered opaque images**, drawn as-is: they are darktable's own
   false-color/gray displays (gamma.c / filmicrgb.c), so they keep their full
   cache flush and drop the preview afterwards (rarely used, correctness first).
5. **Cache handling follows desktop's mask-display toggle**
   (`dt_iop_refresh_center` → `dt_dev_pixelpipe_cache_invalidate_later(pipe,
   module->iop_order)`): invalidate from the target's `iop_order` before and
   after the single mask pass, keep the preview pipe and its upstream cache.
   *Rejected:* `cache_obsolete` (full flush) and `free_preview()` after every
   mask render (image reload + cold pipe each time).
6. **Downstream modules are disabled by hand for the mask pass, not left to the
   pipe's own mask-display bypass.** *Why:* the bypass needs blend.c to set
   `pipe->mask_display`, which only the engine build's guard does; the Windows
   host probe links pristine darktable, where the bypass never triggers (empty
   mask). Disabling by hand gives the same mask on both builds, so the host
   suite stays a valid proof.
7. **Mask edits are mirrored into the preview develop instead of dropping it**
   (`mirror_preview_edit`: blend via `dt_iop_commit_blend_params`, a copy of the
   edit develop's form set, a masks history item). Because headless the piece
   hash cannot see form geometry (imageop.c hashes forms through
   `darktable.develop`, not the preview develop), the mirror invalidates from
   the first module whose output uses the edited mask or forms (blend
   `mask_id`, retouch/spots). Any mismatch with the native history falls back
   to `free_preview()` (fail safe, just slower).
8. **A params-only mirror copies the instance's blend from its last history
   item** before adding the item: the preview develop's modules keep their
   default blend (`dt_dev_load_image` does not pop the history), so without it
   a params edit of a masked module dropped its mask from the preview.
9. **Protocol bump to 17** for the changed PNG meaning; client and engine ship
   in one APK, so the version is the only guard (no negotiation).
10. **The 400 ms debounce in `MaskEditorScreen` stays**; with ~0.3 s renders the
    overlay follows a drag closely enough, and the last overlay stays visible
    until the next one arrives.

Proofs that guard these decisions: `Test-HostMaskPreview.ps1` (real mask
area/ramp, mask identical on the warm cache, normal preview after the mask
render unchanged), `Test-HostMasks.ps1` / `Test-HostRetouch.ps1` (preview after
each mirrored mask edit equals a desktop render), `MaskOverlayTest`, phone
`Test-AndroidMasks.ps1`.

### M6 — Verification, docs, close-out

- [ ] `tools\Test-AndroidMasks.ps1` end-to-end on the Fairphone 6 (draw, edit,
  combine, parametric, save, conflict/failure injection like
  `Test-AndroidEditFailures.ps1`).
- [ ] Update `docs/test-coverage.md` (per-feature mask coverage; closes the
  1d "parametric-only mask not exercised" caveat), `docs/compatibility.md`,
  `ROADMAP.md` Step 5 status.
- [x] External raster masks (`rasterfile`, 2026-11-19): the blend's raster fields
  (source@388/instance@408/id@412/invert@416) are edited in the mask panel's raster
  box ("Pick raster file…" copies the PFM/PNG into `filesDir/raster-masks/`), the
  `rasterfile` card is editable (v1, 4100 bytes: mode/path/file), host capability bit
  29; native proof `tools\Test-HostRasterfile.ps1` (see `docs/test-coverage.md`),
  JVM `RasterfileTest`.
- [ ] Out of scope, recorded: raster masks reused from another module's own mask
  (only WRITE_RASTER modules like `rasterfile`/`highlights` are offered as sources
  in the app), clone/retouch source editing, AI object masks (`HAVE_AI=OFF`).
  (Lens-distortion-aware mapping is no longer out of scope: M3's engine geometry
  covers it.)

## 4. Cross-step invariants

- Never write masks without the full safe-save path (staging → validator →
  backup → verified publish); the validator rule (M1) is the gate, the native
  `validate_masks` and the Python oracle are the independent checkers.
- Fail closed everywhere: unknown formid/blob/version, mask on a
  non-blending module, engine without M2 → explicit `DD_UNSUPPORTED_EDIT` /
  UI note, original sidecar untouched.
- Protocol and engine package move together (client+engine in one APK); the
  protocol version (`EngineProtocol.MASKS_SUPPORTED`) is the runtime guard —
  the C capability bit `DD_EDIT_CAPABILITY_MASKS` exists but is not surfaced
  through JNI (M3).
- Mask coordinates: never re-derive darktable's geometry in Kotlin. Stored
  points are pipe-input fractions with `MIN(w, h)` lengths (§1.2); the preview
  mapping always comes from the engine (`dd_host_mask_geometry`) for exactly
  the edits the preview was rendered with.
- Rendering needs no change: the engine already rasterizes masks headless
  (Step 1d fixtures); mask edits only invalidate the preview cache.
- Mask preview: the engine returns the mask, the app tints it over an unchanged
  preview, and the engine keeps its preview pipe with targeted cache
  invalidation. See "M5 — Mask preview design decisions" before changing it.

### Mask mode buttons (2026-12-11)

The mask panel's raster and parametric switches are replaced by darktable's mask mode buttons (blend_gui.c
`masks_modes`): off, uniformly, drawn mask, parametric mask, drawn & parametric mask and raster mask, one exclusive
mode each with desktop's icons ported from dtgtk/paint.c (`MaskModeIcons.kt`). A button sets exactly its
`mask_mode`; tapping the selected one switches masking off. The shape tools show only in the drawn modes, the blend
controls whenever masking is on, the raster and parametric sections in their modes; the parametric modes need a Lab
or RGB blend colorspace. Drawn forms, ranges and the raster source stay stored across mode changes. So a raster mask
and drawn shapes can no longer be on together (blend.c would use the raster mask only). `MaskEditor.Mode`/`setMode`,
`MaskEditorTest`; the owner's phone check passed 2026-12-15.
