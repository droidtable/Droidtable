# Test coverage: modules and features

This file tracks which darktable modules and editing features have been
verified with a real RAW file and its sidecar. It covers the darktable 5.6.2
engine, both GTK-free and desktop builds.

**What "tested" means.** The final edit state of a fixture sidecar uses the
module or feature (history entries undone by `history_end` do not count). The
fixture renders **bit-identically** to the source-built darktable-cli through
both the host adapter and the GTK-free engine with all 93 modules. Each render
runs twice at preview size (2048 px) in `tools\Test-HostAdapter.ps1` and
`tools\Test-EngineHostAdapter.ps1`. sample1.cr2 also renders at full resolution in
the suite. The mask fixtures were verified at full resolution (two cycles) on
2026-10-22, outside the suite.
Untested modules still build without GTK, and their params layout matches
desktop (`tools\Compare-ModuleSignatures.ps1`). Their pixel output has not
been checked against a reference.

**Updating this file.** After adding a fixture to
`compatibility/fixtures.json`, regenerate the module table with:

```
msys64\ucrt64\bin\python.exe tools\fixture-coverage\fixture_coverage.py <darktable>\src <Droidtable> --json coverage.json
```

Fill the feature table from the JSON summary. The script decodes each sidecar's
final state: active modules and instances, mask shapes, mask modes, blend
modes, and retouch algorithms.

## Test RAW files

All fixtures are private and live in `compatibility/local/inputs` (not
committed).

| RAW file | Fixture id | Camera | Lens | Sensor / decoder | Highlights of the edit |
| --- | --- | --- | --- | --- | --- |
| sample1.cr2 | `canon-cr2-sample1` | Canon EOS 5DS | EF24-105mm f/4L IS USM | Bayer, rawspeed | scene-referred default with sigmoid; standard order v4 |
| IMG_7894.CR2 | `canon-cr2-masks-7894` | Canon EOS M5 | EF50mm f/1.8 STM | Bayer, rawspeed | AgX, retouch (heal), 3 exposure instances, brush masks, drawn+parametric mask, **custom module order** |
| IMG_8136.CR2 | `canon-cr2-masks-8136` | Canon EOS M5 | EF-M15-45mm f/3.5-6.3 IS STM | Bayer, rawspeed | AgX, retouch (heal), 4 exposure instances, circle/ellipse/gradient masks, crop, sharpen, tone equalizer, lens correction (Lensfun), denoise (profiled) |

## Modules

Legend:

- ✅ tested: active in a fixture's final edit.
- ◐ disabled only: the module appears in a history but is switched off, so
  only loading and validation are exercised.
- — not tested: no fixture uses the module.

Instance counts appear in parentheses.

| Module | Operation | Status | RAW files (active instances) | Notes |
| --- | --- | --- | --- | --- |
| AgX | `agx` | ✅ tested | IMG_7894.CR2, IMG_8136.CR2; all fixtures via the agx host proof | editable since 2026-11-23: a curve/look/range edit and a primaries edit (new instance on sample1) — XMP oracle + pixel-identical desktop reloads (`host-agx` run); picker statistics and the effective exposure (0.7 EV, desktop's value) through the probe; `AgxMathTest` golden against agx.c; owner phone check passed 2026-11-23 |
| rotate and perspective | `ashift` | ✅ | IMG_7894.CR2, jpeg7894.jpg | rotation with every automatic cropping mode + the straightening editor; perspective (2026-11-22): lens shifts, shear, lens model, drawn lines/rectangle/automatic structure and the fit buttons; owner phone check passed 2026-12-10 |
| contrast equalizer | `atrous` | ✅ tested | all fixtures via the atrous host proof | editable since 2026-12-06 (dd.48): the "clarity" preset as a new instance, a luma brush stroke, a luma threshold ramp, mix and an inner x knot — XMP oracle + pixel-identical desktop reloads and HQ render (`host-atrous` run 20261209T123320489Z); curve math, brush, mix and all 16 presets golden against atrous.c/curve_tools.c (`AtrousEditorTest`), layout/defaults/card in `AtrousParamsTest`; owner phone check passed 2026-12-09 |
| base curve | `basecurve` | — not tested | — |  |
| basic adjustments | `basicadj` | — not tested | — | deprecated in darktable |
| local contrast | `bilat` | ✅ tested | IMG_8136.CR2 | also disabled in IMG_7894.CR2 |
| surface blur | `bilateral` | — not tested | — |  |
| bloom | `bloom` | ✅ tested | all fixtures via the host proof | all 3 params edited step by step (size/threshold/strength); XMP oracle + pixel-identical desktop reloads and HQ render (`host-bloom` run 20261230T220432556Z); `BloomTest` pins layout/defaults/blend/pipeline position; phone edits need the next engine package (dd.57+) |
| blurs | `blurs` | ✅ tested | all fixtures via the dd.31 host proof | all 9 params edited (lens, motion, gaussian steps); XMP oracle + pixel-identical desktop reloads (`host-blurs` run), on-device dd.32 PASS |
| framing | `borders` | — not tested | — |  |
| raw chromatic aberrations | `cacorrect` | ✅ tested | all fixtures via the dd.27 host proof | both params edited; XMP oracle + pixel-identical desktop reloads (`host-cacorrect` run), on-device dd.27 pending |
| chromatic aberrations | `cacorrectrgb` | ✅ tested | all fixtures via the dd.28 host proof | all 5 params edited; XMP oracle + pixel-identical desktop reloads (`host-cacorrectrgb` run), on-device dd.28 pending |
| censorize | `censorize` | ✅ tested | all fixtures via the dd.30 host proof | all 4 params edited; XMP oracle + pixel-identical desktop reloads (`host-censorize` run), on-device dd.32 PASS |
| channel mixer | `channelmixer` | — not tested | — | deprecated in darktable |
| color calibration | `channelmixerrgb` | ✅ tested | sample1.cr2, IMG_7894.CR2, IMG_8136.CR2 |  |
| old local contrast | `clahe` | — not tested | — | deprecated in darktable |
| crop and rotate | `clipping` | — not tested | — | deprecated in darktable |
| contrast brightness saturation | `colisa` | — not tested | — | deprecated in darktable |
| color balance | `colorbalance` | — not tested | — |  |
| color balance rgb | `colorbalancergb` | — not tested | — |  |
| color look up table | `colorchecker` | — not tested | — |  |
| color contrast | `colorcontrast` | — not tested | — |  |
| color correction | `colorcorrection` | — not tested | — |  |
| color equalizer | `colorequal` | ✅ tested | all fixtures via the dd.23 host proof | all 32 params edited in five steps; XMP oracle + pixel-identical desktop reloads (`host-colorequal` run); GUI math ported and checked against a C reference (`ColorEqualizerTest`), params/tabs in `ColorEqualizerParamsTest` |
| color harmonizer | `colorharmonizer` | ✅ tested | all fixtures via the dd.33 host proof | all fields edited in six steps; XMP oracle + pixel-identical desktop reloads (`host-colorharmonizer` run 20261114T134826453Z), hue auto-pick in [0,1) and deterministic; RYB/UCS math and guide geometry in `ColorHarmonizerTest`/`ColorHarmonizerGeometryTest`, RYB vectorscope in `ScopesTest`; on-device pending |
| input color profile | `colorin` | ✅ tested | sample1.cr2, IMG_7894.CR2, IMG_8136.CR2 |  |
| colorize | `colorize` | — not tested | — |  |
| color mapping | `colormapping` | — not tested | — |  |
| output color profile | `colorout` | ✅ tested | sample1.cr2, IMG_7894.CR2, IMG_8136.CR2 |  |
| color reconstruction | `colorreconstruct` | — not tested | — |  |
| color transfer | `colortransfer` | — not tested | — | deprecated in darktable |
| color zones | `colorzones` | — not tested | — |  |
| crop | `crop` | ✅ tested | IMG_8136.CR2 |  |
| defringe | `defringe` | — not tested | — | deprecated in darktable |
| demosaic | `demosaic` | ✅ tested | sample1.cr2, IMG_7894.CR2, IMG_8136.CR2 |  |
| denoise (profiled) | `denoiseprofile` | ✅ tested | IMG_8136.CR2 |  |
| diffuse or sharpen | `diffuse` | ✅ tested | all fixtures via the diffuse host proof | editable since 2026-12-09 (dd.49): the "sharpness | normal" preset as a new instance, then speed, direction, edge management, luminance threshold and radii — XMP oracle + pixel-identical desktop reloads and HQ render (`host-diffuse` run 20261209T145823254Z); layout, defaults and the 21 presets byte-identical to diffuse.c in `DiffuseTest`; owner phone check passed 2026-12-09 |
| dither or posterize | `dither` | — not tested | — |  |
| enlarge canvas | `enlargecanvas` | ✅ tested | all fixtures via the dd.32 host proof | all 5 params edited; XMP oracle + pixel-identical desktop reloads (`host-enlargecanvas` run), on-device dd.32 PASS |
| legacy equalizer | `equalizer` | — not tested | — | deprecated in darktable |
| exposure | `exposure` | ✅ tested | sample1.cr2, IMG_7894.CR2 (3), IMG_8136.CR2 (4) |  |
| filmic | `filmic` | — not tested | — | deprecated in darktable |
| filmic rgb | `filmicrgb` | ✅ tested | all fixtures via the filmicrgb host proof | editable since 2026-11-24: a scene/look/display edit and a reconstruction/options edit as a new instance — XMP oracle + pixel-identical desktop reloads (`host-filmicrgb` run); module defaults byte-identical to desktop's auto-applied filmic (filmic workflow); picker statistics and the highlight mask through the probe; `FilmicMathTest` golden against filmicrgb.c; owner phone check open |
| scale into final size | `finalscale` | ✅ tested (implicit) | every RAW file | never stored in history; darktable runs it in every export |
| orientation | `flip` | ✅ tested | sample1.cr2, IMG_7894.CR2, IMG_8136.CR2 |  |
| display encoding | `gamma` | ✅ tested | sample1.cr2, IMG_7894.CR2, IMG_8136.CR2 |  |
| global tonemap | `globaltonemap` | — not tested | — | deprecated in darktable |
| graduated density | `graduatednd` | ✅ tested | all fixtures via the graduatednd host proofs | all 6 params edited step by step (ND8-soft tinted line, then the line moved); XMP oracle + pixel-identical desktop reloads (`host-graduatednd` run); the line's module frame (`host-graduatednd-geometry` run: plain, crop, crop + orientation); app side in `GraduatedndTest` incl. the line/hardness-to-params conversion against process()'s formula |
| grain | `grain` | ✅ tested | all fixtures via the dd.29 host proof | all 4 params edited; XMP oracle + pixel-identical desktop reloads (`host-grain` run), on-device dd.32 PASS |
| haze removal | `hazeremoval` | ✅ tested | all fixtures via the dd.25 host proof | all 4 params edited; XMP oracle + pixel-identical desktop reloads (`host-hazeremoval` run), on-device dd.25 PASS |
| highlight reconstruction | `highlights` | ✅ tested | sample1.cr2, IMG_7894.CR2, IMG_8136.CR2 | edits proven: all methods (RAW), clip (JPEG) |
| highpass | `highpass` | — not tested | — |  |
| hot pixels | `hotpixels` | ✅ tested | all fixtures via the dd.26 host proof | all 4 params edited; XMP oracle + pixel-identical desktop reloads (`host-hotpixels` run), on-device dd.26 pending |
| invert | `invert` | — not tested | — | deprecated in darktable |
| lens correction | `lens` | ✅ tested | IMG_8136.CR2 | edits proven: scale, TCA override, manual vignette, method switch |
| levels | `levels` | — not tested | — | deprecated in darktable |
| liquify | `liquify` | — not tested | — |  |
| lowlight vision | `lowlight` | — not tested | — |  |
| lowpass | `lowpass` | — not tested | — |  |
| LUT 3D | `lut3d` | — not tested | — |  |
| mask manager | `mask_manager` | ◐ disabled only | — | present but disabled in IMG_8136.CR2 |
| monochrome | `monochrome` | — not tested | — |  |
| negadoctor | `negadoctor` | — not tested | — |  |
| astrophoto denoise | `nlmeans` | ✅ tested | all fixtures via the dd.24 host proof | all 4 params edited; XMP oracle + pixel-identical desktop reloads (`host-nlmeans` run), on-device dd.24 PASS; Lab blend for new instances |
| denoise (profiled) | `denoiseprofile` | ✅ tested | all fixtures via the dd.40 host proof | app edits all controls including the wavelet curve arrays x/y (phase 2 done 2026-11-19, `DenoiseEditorTest`); single-threaded proofs (output depends on thread count); RGB scene/display blend for new instances |
| overexposed | `overexposed` | — not tested | — |  |
| composite | `overlay` | — not tested | — |  |
| rgb primaries | `primaries` | ✅ tested | all fixtures via the dd.22 host proof | all 8 params edited; XMP oracle + pixel-identical desktop reloads (`host-primaries` run), on-device dd.22 PASS; hue/purity slider gradient tracks ported from darktable's painting code (`PrimariesGradientTest`, lcms reference values); drags commit on release (`PrimariesTest`) |
| unbreak input profile | `profile_gamma` | — not tested | — |  |
| external raster masks | `rasterfile` | ✅ tested | all fixtures via the rasterfile host proof | v1 params (mode/path/file, 4100 bytes) edited; a raster-mask blend on an exposure instance (mask_mode ENABLED|RASTER, source "rasterfile", id BLEND_RASTER_ID) proven by XMP oracle + pixel-identical desktop reloads (`host-rasterfile` run); app side in `RasterfileTest` |
| raw denoise | `rawdenoise` | — not tested | — |  |
| raw overexposed | `rawoverexposed` | — not tested | — |  |
| raw black/white point | `rawprepare` | ✅ tested | sample1.cr2, IMG_7894.CR2, IMG_8136.CR2 |  |
| fill light | `relight` | — not tested | — | deprecated in darktable |
| retouch | `retouch` | ✅ tested | IMG_7894.CR2, IMG_8136.CR2 |  |
| rgb curve | `rgbcurve` | ✅ tested | all fixtures via the rgb curve/levels host proof | editable since 2026-12-29 (dd.57, protocol 24): linked S curve, "create curve" from a picked box, independent channels, middle-gray compensation, norm/none preservation, cubic and centripetal splines — XMP oracle + pixel-identical desktop reloads, HQ render and reopened state (`host-rgbcurve-levels` run RUNID); curve math golden-tested against the compiled C (`DtDrawCurveTest`), editor/cascades/pickers/presets in `RgbCurveEditorTest`; phone check pending |
| rgb levels | `rgblevels` | ✅ tested | all fixtures via the rgb curve/levels host proof | editable since 2026-12-29 (dd.57, protocol 24): "auto" from the whole image, gray drag, independent channels, gray picker with "max RGB", "none" — XMP oracle + pixel-identical desktop reloads, HQ render and reopened state (`host-rgbcurve-levels` run RUNID); handle limits golden-tested, pickers and auto levels in `RgbLevelsEditorTest`; phone check pending |
| rotate pixels | `rotatepixels` | — not tested | — |  |
| scale pixels | `scalepixels` | — not tested | — |  |
| shadows and highlights | `shadhi` | — not tested | — |  |
| sharpen | `sharpen` | ✅ tested | IMG_8136.CR2 |  |
| sigmoid | `sigmoid` | ✅ tested | all fixtures via the dd.19 host proof | all 14 params edited; XMP oracle + pixel-identical desktop reloads (`host-sigmoid` run), on-device dd.19 PASS |
| soften | `soften` | — not tested | — |  |
| split-toning | `splittoning` | — not tested | — |  |
| spot removal | `spots` | — not tested | — | deprecated in darktable |
| white balance | `temperature` | ✅ tested | sample1.cr2, IMG_7894.CR2, IMG_8136.CR2 |  |
| tone curve | `tonecurve` | — not tested | — |  |
| tone equalizer | `toneequal` | ✅ tested | all fixtures via the dd.18 host proof | all 18 params edited across the three tabs; XMP oracle + pixel-identical desktop reloads (`host-tone-equal` run), on-device dd.18 PASS; graph/wand math in `ToneEqualGeometryTest` |
| tone mapping | `tonemap` | — not tested | — | deprecated in darktable |
| velvia | `velvia` | — not tested | — |  |
| vibrance | `vibrance` | — not tested | — | deprecated in darktable |
| vignetting | `vignette` | ✅ tested | all fixtures via the dd.17 host proof | all ten controls edited; XMP oracle + pixel-identical desktop reloads (`host-vignette` run), on-device dd.17 PASS; overlay math in `VignetteGeometryTest` (13), including both rings' drag/draw round trips and pointer tracking across portrait/landscape/square, automatic/manual ratios, zero scale and collapsed axes |
| watermark | `watermark` | — not tested | — |  |
| zone system | `zonesystem` | — not tested | — | deprecated in darktable |

**Summary:** 20 of 93 modules tested (19 from fixture histories plus
`finalscale`), 1 disabled only, 72 not tested. 17 of the untested modules are
deprecated in darktable; they cannot be added to new edits but still render
old sidecars.

## Features

| Area | Feature | Status | RAW files | Notes |
| --- | --- | --- | --- | --- |
| Drawn masks | brush | ✅ | IMG_7894.CR2 | exposure "darken hair" |
| Drawn masks | circle | ✅ | IMG_8136.CR2 | exposure instances |
| Drawn masks | ellipse | ✅ | IMG_8136.CR2 | exposure instances |
| Drawn masks | gradient | ✅ | IMG_8136.CR2 | exposure instances |
| Drawn masks | path | ✅ | host proof (IMG_7894, IMG_8136) | app-drawn 6-corner path, `host-mask-geometry` run 20261125T113515437Z (M3b) |
| Drawn masks | object (AI segmentation) | — | — | AI is disabled in the engine build (`USE_AI=OFF`) |
| Drawn masks | groups of several shapes | ✅ | IMG_7894.CR2, IMG_8136.CR2 | shapes combined in one mask group |
| Drawn masks | shape combination modes (union/intersection/difference/exclusion) | — | — | not decoded or verified per shape |
| Mask modes | drawn mask only | ✅ | IMG_7894.CR2, IMG_8136.CR2 | mask mode 3 |
| Mask modes | drawn + parametric | ✅ | IMG_7894.CR2 | mask mode 7 |
| Mask modes | parametric only | — | — | not exercised yet |
| Mask modes | external raster mask file (`rasterfile`) | ✅ | all fixtures | mask mode 9 (ENABLED|RASTER) with raster_mask_source/instance/id in the blend, `host-rasterfile` run |
| Mask modes | raster mask (reused from another module) | — | — | not exercised yet |
| Mask options | inverted mask / mask combine "include" | — | — | all masks use combine mode 0 (exclusive, not inverted) |
| Mask options | feathering, blurring, contrast/brightness refinement | ? | — | blend params not decoded for these fields yet |
| Blending | blend mode normal | ✅ | IMG_7894.CR2, IMG_8136.CR2 | all masked instances |
| Blending | other blend modes (multiply, screen, overlay, …) | — | — | not exercised yet |
| Blending | opacity below 100% | — | — | all masked instances use 100% |
| Retouch | heal | ✅ | IMG_7894.CR2, IMG_8136.CR2 | brush shapes |
| Retouch | clone | — | — | not exercised yet |
| Retouch | blur | — | — | not exercised yet |
| Retouch | fill | — | — | not exercised yet |
| Retouch | wavelet scales | ✅ (app) | `RetouchScalesTest`, `RetouchTest` | 2026-12-15: desktop's decompose bar in "Edit retouch" — number of scales, current, merge from, shapes shown per scale, cut/paste; dwt.c rules golden-tested; display wavelet scale with levels and auto levels via `dd_host_render_retouch_scale` (dd.52), worker-tested in `EngineWorkerTest`, checked on the phone; owner phone check of both phases passed 2026-12-15 |
| Instances | multiple instances of one module | ✅ | IMG_7894.CR2 (3), IMG_8136.CR2 (4) | exposure |
| Instances | adding another instance from the darkroom UI (dd.20) | ✅ | all fixtures via the dd.20 host proof | plus button duplicates the module at the next free priority; XMP oracle + pixel-identical desktop reloads (`host-instances` run), on-device dd.20 PASS; per-instance editing in `EditSessionTest`/`DarkroomModelTest` |
| Instances | renaming an instance label (multi_name) from the darkroom UI (dd.21) | ✅ | all fixtures via the dd.21 host proof | pencil button per card; label rides with the edit (protocol v7), merged rename folds in place and changes no pixels; XMP oracle + desktop reloads (`host-label` run), on-device dd.21 PASS; label shown as the card title |
| Instances | user-named instances | ✅ | IMG_7894.CR2, IMG_8136.CR2 | "darken hair", "Heads", "Eyes" |
| Module order | standard order v5.0 (v4 in XMP) | ✅ | sample1.cr2, IMG_8136.CR2 | IMG_8136 also stores an explicit list |
| Module order | custom order (moved modules) | ✅ | IMG_7894.CR2 | `iop_order_version=0` with list |
| Module order | legacy / v3.0 orders, JPEG orders | — | — | not exercised yet |
| History | undone entries after `history_end` | — | — | all fixtures use the full history |
| History | disabled module in final state | ✅ | IMG_7894.CR2, IMG_8136.CR2 | bilat, mask_manager |
| History | legacy parameter migration (older module versions) | — | — | adapter rejects older versions on purpose (status 7) |
| History | XMP v5 | ✅ | all | other XMP versions are rejected |
| Geometry | crop | ✅ | IMG_8136.CR2 | |
| Geometry | orientation (flip, auto) | ✅ | all | |
| Geometry | lens correction via Lensfun database | ✅ | IMG_8136.CR2 | needs `share\lensfun`; edits proven (see "Lens correction" below) |
| Geometry | lens correction via embedded metadata | — | — | Canon CR2 has none; needs e.g. DNG/Sony/Fuji |
| Geometry | lens correction added on a RAW without an instance | ✅ | IMG_7894.CR2, IMG_8136.CR2 | engine `dd_host_lens_defaults` (EXIF + Lensfun DB search), found flag; not-found leaves the card disabled |
| Exposure | auto exposure from a picked region | ✅ | IMG_8136.CR2 | engine `dd_host_exposure_auto` (spot-CORRECT math at the exposure input), oracle + desktop-reload pixel-identical |
| Color | color balance rgb mask fulcrum auto from a picked region (white fulcrum EV, contrast gray fulcrum) | ✅ | IMG_8136.CR2 | engine `dd_host_color_balance_auto` (region sampled at the module's pipe input; `log2(Y)` / `Y/2^white_fulcrum`), dd.16 probe `evidence/dd16-color-balance-auto-probe.log`; on-device dd.16 package and app preview PASS |
| Geometry | rotate and perspective: rotation, perspective and automatic cropping | ✅ | IMG_7894.CR2, jpeg7894.jpg | fits golden-tested against desktop; automatic line detection runs on the display-referred editor image |
| Geometry | liquify | — | — | not exercised yet |
| Input | Canon CR2 (Bayer, rawspeed) | ✅ | all | 2 camera models |
| Input | other Bayer brands, X-Trans, LibRaw-decoded formats (e.g. CR3), DNG | — | — | planned in fixtures.json |
| Input | JPEG/TIFF/HEIF input | — | — | not exercised yet |
| Output | 16-bit PNG, sRGB, preview and full resolution | ✅ | all | the only format the worker writes |
| Output | zoomed view: only the visible rectangle at screen resolution (at most 1:1) on a second cached pipe, 8-bit PNG (dd.50, protocol 19) | ✅ | all fixtures via the host proof; IMG_8136.CR2 on the phone | `tools/Test-HostRegion.ps1`: changes with each edit, unchanged repeat, previews pixel-identical to a run without it, the shown inner part equals the same crop of a full-resolution render; `tools/Test-AndroidRegion.ps1` all PASS with timings; `ZoomDetailTest`, `EngineWorkerTest`; owner phone check passed 2026-12-10 |
| Masks | darktable's mask mode buttons (off, uniformly, drawn, parametric, drawn & parametric, raster; desktop icons) | ✅ (app) | phone | `MaskEditorTest` (`Mode`/`setMode`); owner phone check passed 2026-12-15 |
| Edit | multi-instance "+" menu: new instance (engine defaults, default blend), duplicate (params, blend, shared drawn mask via a new group), delete (session or saved instance, renumbered) | ✅ (app) | phone IMG_20261102_144610399.dng | `EditSessionInstancesTest`, `SidecarHistoryTest` (`removeInstance`), `DarkroomModelTest`; owner phone check passed 2026-12-15 (duplicate, delete, new instance defaults) |
| Edit | rotate and perspective like desktop: EXIF focal length/crop factor defaults for an absent module; drawn lines and quad saved in `last_drawn_lines`/`last_quad_lines` and restored; automatic structure on ashift's linear preview-pipe input (dd.58, protocol 25) | ✅ | canon-cr2-sample1, canon-cr2-masks-8136 (lens) | `tools/Test-HostAshiftStructure.ps1` ALL PASS (F-box input, TO/FROM round trip < 0.002 px, crop shift for rawprepare-only, DDAI file, preview unchanged); `AshiftSavedLinesTest` (params layout, desktop's save/retrieve selection and rebuild, DDAI parser, editor restore/edited state), `AshiftModelTest` (saved lines join the accept), `DarkroomModelTest` (EXIF defaults adopted only when absent), `EngineWorkerTest` (protocol 25 routing and validation); the engine requests and Compose flow are view-model glue; owner phone check passed 2027-01-02 |
| Edit | new instance defaults: desktop's new-instance `reload_defaults` (exposure 0 EV, not the first instance's +0.7; dd.53, protocol 21) | ✅ | canon-cr2-sample1, canon-cr2-masks-8136; phone IMG_20261102_144610399.dng | `tools/Test-HostInstanceDefaults.ps1` ALL PASS; `EngineWorkerTest` (priority passed, negative rejected); `DarkroomModelTest` (a new instance's default blend is no active mask); agent phone check 2026-12-15; owner phone check passed 2026-12-15 |
| Output | zoom limit 1600 % of the image's pixels and double-tap 100 % like desktop (`dd_host_preview_full_size`, dd.52 package, protocol 20) | ✅ (app) | phone, IMG_20261102_144610399.dng | `ViewTransformTest` (limit, fallback, 1:1 double-tap, no jump above the limit), `PreviewStatusTest` (percent), `EngineWorkerTest` (full size with normal previews only, failure drops it); agent phone check: double-tap shows "100 %" and a sharp 1:1 render, 2026-12-15; owner phone check passed 2026-12-15 |
| Output | the full-screen editors' zoom: same limits and percent, sharp zoomed renders of the editor photo with its edits and focus (masks, retouch, graduated density, rotate, perspective) | ✅ (app) | phone, IMG_20261102_144610399.dng | `EditorZoomTest` (turned and warped visible part, magnification, photo fit), `ZoomDetailTest` (`requestFor`, `visibleThrough`), `PreviewStatusTest` (`zoomLabel`); the scheduling (`editorZoomChanged`) and drawing need the engine service and Compose: agent phone check 2026-12-15 (retouch, rotate, perspective sharp at 100 %, a pan shows the new part sharp after the render); owner phone check passed 2026-12-15 |
| Output | other export formats (JPEG, TIFF, …) | — | — | not built in engine mode yet |
| Processing | CPU, multithreaded | ✅ | all | IMG_8136 matches within ±1/65535 (denoiseprofile depends on the thread count); two IMG_7894 desktop repeats once differed in 84 samples (max 695/65535), so both are compared single-threaded |
| Processing | CPU, single-threaded (bit-exact mode) | ✅ | IMG_7894.CR2, IMG_8136.CR2 | used for exact comparison; desktop multithreaded renders of both are not always repeatable |
| Processing | OpenCL / GPU | — | — | engine is CPU-only |
| Processing | **Android arm64 (Fairphone 6)**, preview and full resolution | ✅ | all | within the tolerance policy; see *Android device* below |
| Processing | Android arm64 through the app path (`:engine` service, Binder) | ✅ | all | same pixel errors as the shell tool; see *Android app path* below |
| Robustness | rejection of unknown/future/legacy modules, future blend versions, invalid params/sequence, undeclared instances, custom order without list, incomplete masks, missing/malformed sidecars | ✅ | sample1.cr2, IMG_7894.CR2 | negative cases in the regression suite |
| Robustness | missing resources, truncated RAW, worker crash/timeout/restart | ✅ | sample1.cr2 | |
| Robustness | the same bad inputs and unwritable output on Android, engine stays usable | ✅ | sample1.cr2 | `Test-AndroidResilience.ps1` |
| Robustness | engine process killed, exited or hung at every request stage, UI survives | ✅ | sample1.cr2 | `Test-AndroidDeath.ps1` |
| Lifecycle | repeated render cycles (10) and alternating images in one engine process | ✅ | sample1.cr2, IMG_7894.CR2, IMG_8136.CR2 | memory, descriptors and threads flat |

## Sidecar validation (Step 4b)

Host save validation now compares a native private candidate against the
opened snapshot plus explicitly requested edits. No-op writes preserve all
history, metadata, timestamps, hashes, order, and masks. Native and Python
semantic tests normalize compressed mask blobs and reject real payload,
metadata, language, blend, or unrelated-history changes. A synthetic
multilingual copyright case exercises a native import limitation: it must be
rejected with status 9 before creating caller-visible staging output.

The host edit probes use exposure +0.5 EV and local-contrast detail +0.2 on
existing instances, check one appended native history item and no extra history
for repeated identical params, then explicitly reload the saved XMP through
desktop CLI. New-instance creation, redo-branch editing, broader metadata
representations, and Android sidecar saves are not established by these probes.

Verified on 2026-10-25 in
`compatibility\local\host-adapter\20261025T180419223Z-a21eda65f8f64074b2d2680aea4649cf`:
25 host cases, 11 original render comparisons, strict semantic no-op equality
for all three fixtures, and three saved-sidecar desktop reload comparisons
(sample1 no-op, sample1 exposure, IMG_8136 local contrast), all pixel-exact.
Both edits change millions of channel samples relative to their original
renders. The lossy-language case returns status 9 with no output; originals
remain unchanged. Native semantic unit tests and 13 Python comparator/probe tests
pass. The GTK-free host also compiles and saves both edits with independent
semantic equality checks; this is not an on-device save result.

Step 4b.4 expanded this on 2026-10-25:
`compatibility\local\host-adapter\20261025T204910034Z-ae386b000b9d40c8b2c38293b620a601`.
All 29 host cases, 11 original render comparisons, and nine exact saved-XMP
reload comparisons pass. No-op reloads now cover all three fixtures. Edits
add named exposure priorities 1/2 of IMG_7894 (custom order, drawn+parametric
and drawn masks) and 1/3 of IMG_8136 (drawn masks) to the original exposure
and local-contrast cases. All six edits change pixels, append exactly one
history item, and preserve unrelated history, names, mask data, blending,
metadata, and processing order.

Every edit case first submits unchanged native params and verifies
`DD_NO_CHANGES`, identical history/mask/order reports, and a serialized
initialization snapshot with zero semantic differences. All six initialization
checks pass; no defaults/presets are silently inserted on opening edit state
for these fixtures. The suite also rechecks all three original RAW/XMP hashes
at the end. Fifteen Python comparator/probe tests cover wrong-instance
selection and corruption of names, masks, blending and custom order.
The dedicated write-isolation gate is still Step 4b.5.

## Android device

All fixtures render on a Fairphone 6 (SM7635, Android 16) through the cross-built
GTK-free engine with all 93 modules, using `tools\Test-AndroidEngine.ps1`. ARM
output is not bit-identical to x86 desktop, because libm implementations differ
by 1 ulp. The results are checked against the measured tolerance policy in
`compatibility/comparison-policy.json`. Since Step 2g the same results are
reproduced from the published engine package (`Test-AndroidEngine.ps1 -Package`).

| RAW file | Preview | Full resolution | Mean error (16-bit) | Samples off by more than one 8-bit level |
| --- | --- | --- | --- | --- |
| sample1.cr2 | ✅ 7.9 s | ✅ 26.7 s | 30 | 44 preview / 4 full |
| IMG_7894.CR2 | ✅ 35.2 s (1 thread) | ✅ 43.3 s (1 thread) | 0.05-0.06 | 0 |
| IMG_8136.CR2 | ✅ 14.0 s (1 thread) | ✅ 19.8 s (1 thread) | 1-2 | 33 preview / 178 full |

## Android app path (Step 2h/2i)

The same fixtures rendered through the app: debug harness, `EngineClient`, Binder,
`:engine` process (`tools\Test-AndroidApp.ps1`, 2026-10-24). Inputs are pushed with
adb, SHA-256 of the originals is checked on the device after every render, and the
tolerance policy is the one above. Seconds are for the whole request including engine
start; the app path is slower than the shell tool (tracked in `ROADMAP.md`, Step 6).

| RAW file | Preview 2048 px | Full resolution | Peak engine memory | Mean error (16-bit) |
| --- | --- | --- | --- | --- |
| sample1.cr2 | ✅ 28 s | ✅ 83-104 s | 1.8 / 2.3 GiB | 30 |
| IMG_7894.CR2 | ✅ 59 s | ✅ 87 s | 1.5 GiB | 0.05-0.06 |
| IMG_8136.CR2 | ✅ 59 s | ✅ 67 s | 2.4 GiB | 1-2 |

Further Android suites (sample1.cr2 unless noted, preview 1024 px):

| Suite | What it covers | Result |
| --- | --- | --- |
| `Test-AndroidResilience.ps1 -Part Failures` | missing module, future module version, truncated/garbage/empty XMP, truncated/garbage RAW, read-only output, between two good renders | all explicit errors, engine survives, renders before and after identical |
| `-Part Cycles` | 10 renders in one engine process | 22-23 s each, RSS 160 MiB, peak 1.83 GiB, 105 descriptors, 18 threads, flat |
| `-Part Mixed` | sample1, IMG_7894, IMG_8136 alternating twice | second render equals the first (IMG_8136 within 1 LSB on about 5,000 samples) |
| `Test-AndroidDeath.ps1` | kill, exit or hang at initialize, stage, open, render, deliver; real darktable `exit(1)` in initialization | UI process keeps its pid, reason reported, next request works |

Not covered on the device yet: low-memory kills under real memory pressure, a hung
engine that still answers Binder calls, devices other than the Fairphone 6, Storage
Access Framework pickers in automated tests (the harness uses `file://` URIs through the same
`ContentResolver` path; the real picker, cancel, rotation and a full render were checked by hand,
see "Step 3" in `docs/native-engine.md`; there are no Compose UI tests), and renders while the app
is in the background.

## Wanted fixtures

Ordered by value for the Android port:

1. A **parametric-only mask** and a **raster mask reused from another module**
   (the external `rasterfile` mask is covered by the `host-rasterfile` proof).
2. **Retouch** with clone, blur, and fill, plus a **path** mask.
3. **Other blend modes** and **opacity below 100%**.
4. A sidecar saved by an **older darktable** version (legacy migration).
5. **X-Trans** (Fujifilm), another Bayer brand (Nikon/Sony), and a
   **LibRaw**-decoded format (Canon CR3).
6. Frequently used modules not yet covered: color balance rgb, filmic rgb,
   diffuse or sharpen, rgb curve, rgb levels, color equalizer, haze removal,
   rotate and perspective, vignetting, watermark/framing.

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

## Step 4c: sidecar validator and store (2026-10-26)

`app/src/test/kotlin/droidtable/storage` (JUnit 4, `.\gradlew.bat testDebugUnitTest`):
- `SidecarValidatorTest` (19): no-op equality across reserialization/attribute order/hex vs gz
  blob encoding, allowed edits (`exposure`, `bilat`), wrong or doubled edits, metadata and history
  loss, missing/short/undecodable native hash, malformed staged files (empty, non-XML, truncated,
  DOCTYPE, wrong version, bad hex/base64/gz, oversize), paths-only reporting.
- `SidecarStoreTest` (19): open results, no-op writes nothing, publish + backup removal, backup
  naming, backup fallback and total backup failure, conflicts (mtime, size, same-size content,
  removed, unreadable), write failure with and without successful restore, corrupt and unreadable
  read-back, chained saves.
- `SidecarValidatorFixtureParityTest` (3): native-saved sidecars of the six 4b edit cases are accepted
  with their edit, rejected without it or with a wrong one, and no-op snapshots are accepted;
  skipped when `compatibility/local` is absent.
Untested by design: a SAF `SidecarLocation` (needs `ContentResolver`), deferred to 4d/4e.

## Step 4d and unit-test audit (2026-10-26)

Run with `.\gradlew.bat testDebugUnitTest` (JUnit 4 and Robolectric 4.14.1): **141 tests, 0 failures, 9 skipped**
(`EngineResourcesTest` needs symbolic links, unavailable on this Windows machine; they run on Linux/CI or
with Developer Mode). Python: 15 tests (`python -B -m unittest discover -s tools -p "test_*.py"`).
Native: `droidtable_xmp_test`, the host smoke and `tools\Test-HostAdapter.ps1` (29 cases).

| Area | Evidence | Gap |
| --- | --- | --- |
| XMP semantics: Kotlin validator, native model, Python oracle | `SidecarValidatorTest` (19), `SidecarValidatorFixtureParityTest` (3, real native-saved sidecars), `droidtable_xmp_test`, 15 Python tests, host matrix | Third-party-writer sidecars and other modules are not in the corpus |
| Safe save: `SidecarStore`, `SidecarSaveFlow`, `FilePrivateBackups` | `SidecarStoreTest` (19), `SidecarSaveFlowTest` (11), `FilePrivateBackupsTest` (4) with a fault-injecting fake | Real provider quirks (renames, delayed `lastModified`) are only checked on the phone (4e) |
| SAF provider: `SafSidecarLocation`, `SafRequests` | `SafSidecarLocationTest` (9), `SafRequestsProviderTest` (3), `SafRequestsTest` (3) on a fake `ContentProvider` | The system picker and real providers (4e) |
| Edits: `SidecarModules`, `ModuleLayouts`, `EditSession` | `SidecarModulesTest` (9), `EditSessionTest` (14), `EditSessionFixtureParityTest` (1: six native probes) | Only exposure and local contrast |
| Engine worker and protocol | `EngineWorkerTest` (17: render, edit, sidecar write, no-changes, invalid edits, fault stages, init failure) | Real native calls only on device |
| Engine resources and layout | `EngineResourcesTest` (9) | Skipped here (symlinks) |
| View model edit state | `PreviewViewModelEditTest` (6) | Render, cancel and save paths of the view model need the engine process |
| Not unit-testable by design | `EngineClient`, `EngineService`, `AndroidSidecarEngine`, `AndroidEngineResources`, `FileFaultInjector`, `NativeEngine`/JNI (Binder, process and native code), Compose `PreviewScreen`, `MainActivity` | Covered by device scripts (`Test-AndroidApp.ps1`, `-Resilience`, `-Death`) for render paths; the new edit/save Binder path and UI are verified in Step 4e. Compose UI tests: Step 5 |

Sufficiency per step: Steps 1-2 are covered by the reference/engine/host suites above (no JVM code);
Step 3 by `EngineWorkerTest`, `SafRequests*` and the device scripts; Step 4a-4c by the validator, store and
parity tests plus the Windows host matrix; Step 4d by the rows above. Open before the exit gate: the on-device
edit, save, conflict and failure-injection runs (4e), and a green run of `EngineResourcesTest` on a machine that allows symlinks.

### Android device: edit and save (2026-10-26, Step 4d)

`tools\Test-AndroidEdit.ps1` (Fairphone 6, engine `5.6.2-dd.3`): 13 checks for each of sample1, IMG_7894
and IMG_8136 passed (edit preview differs from the plain render, save publishes a verified XMP accepted by the
independent Python oracle, no backup left, no-op save writes nothing, RAW and fixtures unchanged, saved XMP
renders pixel-identically to the edit preview). Still open for 4e: desktop reload of the pulled XMP compared with
the phone preview, conflict and provider-failure injection on the device, engine killed mid-save, and the real
Storage Access Framework picker path (the harness uses `file://` URIs and `FileSidecarLocation`).
The Windows host matrix passed unchanged after the `DerivedFrom` and logging changes (29 cases, `compatibility\local\host-adapter\20261026T171632070Z-a2d2d41f9dea4e4eb5c4f9fa10d7335d`).

### Step 4e: desktop reload and failure injection on the device (2026-10-26)

`Test-AndroidEdit.ps1` now also checks the no-op save (pulled XMP byte-identical) and the desktop reload:
darktable-cli on the XMP saved by the phone vs the phone's edit preview, within the Android tolerance:
sample1 mean 36.7 (max 340), IMG_7894 0.096 (max 37), IMG_8136 0.70 (max 579), none above 1024.
`Test-AndroidEditFailures.ps1` (13 checks, sample1, debug build): engine killed mid-save then retry, external
change (conflict), provider write failure with restore and kept backup, unsupported history. Gaps for Step 5: Compose
UI and the real picker/provider path, granted-folder backups, low-memory kills during a save, other modules.

## Darkroom exit gate on the phone, through the UI (2026-10-29)

Fairphone 6, debug build `96e7d05`+, photo folder `Documents/Droidtable` granted through the system picker, driven with
adb taps (evidence under `compatibility\local\phone-exit-gate`, private):

- **RAW with desktop XMP (sample1.cr2):** open from the Lighttable, preview in 6 s, exposure moved to +1.492 EV, Update
  preview, Save XMP ("Sidecar saved and verified"). The saved XMP equals the original plus exactly one exposure
  history item (`compare_xmp_semantics.py --edit-operation exposure`, exit 0). darktable-cli on RAW + saved XMP at 1024 px
  vs the phone preview: mean 39.4, max 367 of 65535, none above 1024 (the Android tolerance; Step 4e had 36.7 / 340).
- **RAW without XMP (nosidecar.cr2 = sample1 under another name):** opens with the default history (0.7 EV exposure),
  edit to +1.492 EV, "Create XMP" creates `nosidecar.cr2.xmp` next to the RAW. Against the XMP desktop darktable creates for
  the same RAW plus one exposure edit, the only differences are two floats in `channelmixerrgb` (relative 1.6e-7 and 3.0e-7,
  libm on ARM) and the `history_auto_hash` derived from them. Desktop reload vs the phone preview: mean 39.4, max 367.
- Not covered: IMG_7894 / IMG_8136 through the UI, local contrast and sharpen on the device, the tablet layout, the
  thumbnail load time with many photos, and a low-memory kill during the UI save.

## Lighttable filters (2026-11-03)

`LighttableFilterTest` covers all six combinations of RAW-only/include non-RAW and all/without/with sidecars,
the unchanged source list, reversing filters, empty lists, and a new sidecar moving an image between filters.
`PhotoFolderTest` covers non-RAW extension recognition, excluding directories/unrelated documents, sorting and
exact-name sidecar pairing for JPEG/PNG as well as RAW. `DarkroomViewModelFilterTest` (Robolectric) covers using the
full cached listing when changing filters and retaining filters while a provider refresh discovers a new sidecar.
`ThumbnailLoaderTest` covers sampled JPEG decoding, PNG colors, caching and unreadable non-RAW placeholders.

**Lighttable thumbnails follow darktable (issue #5, 2026-12-27).** `EditStateTest` covers darktable's
`dt_image_altered` rule: current hash against basic and auto-applied hashes, a missing current hash, the
hash-less fallback (enabled non-default modules below `history_end`, basecurve only in display-referred), an
unreadable sidecar, and the version as a content fingerprint. `EditStateCacheTest` covers reusing a state while the
listing's size and modification time are unchanged, re-reading after a change, providers without modification
times, the workflow as part of the state, and the uncached `fresh` read. `ThumbnailStoreTest` covers stored versions
(current only for the version rendered from, no version = never current, delete drops it). `ThumbnailLoaderTest`
covers an altered photo's current render, a stale render showing the source image and asking for a render, an
unaltered photo showing its embedded preview despite a stored render, an edited JPEG asking for a render, per-version
duplicate renders and byte-identical copies, and the CFA demosaic stored under its own key without overwriting a
render. `SafPhotoFolderTest` checks the listing's modification time. The view-model wiring (engine render queue,
pause while the Darkroom is open, refresh on resume) is Compose/engine glue and is checked on the phone.
CR3 and other files the app's own parser cannot read (protocol 22, engine dd.55): `ThumbnailLoaderTest` covers the
engine preview rotated, stored and reused with its orientation by a new loader without asking the engine again, the
orientation reaching `rawOrientation`, a placeholder plus render request without an engine preview, and a TIFF RAW
never asking the engine. `EngineWorkerTest` covers the embedded-preview request (JPEG and orientation delivered, no
image opened, the Darkroom's session kept, a native failure delivering nothing, sidecar/edits/session rejected).
`tools\Test-HostEmbeddedPreview.ps1` proves the native call on the Windows host against the `exiv2` tool.

**Ratings and color labels (issue #6, 2026-12-28).** `PhotoLabelsTest` covers reading darktable's `xmp:Rating`
(absent = initial rating 1, -1 reject, darktable's `& 7` handling of other values) and `darktable:colorlabels`, a
foreign `xmp:Label` winning on read and being dropped only by a color change, byte-exact rating edits, adding the
rating and xmp namespace, sorted color sequences removed without traces, CRLF files, the DOM fallback for element
forms, the label-free fingerprint, darktable's tap rules (one star on one star clears, reject toggles), and
`SidecarStore.saveLabels` (publish and verify, rejection of any other change or wrong labels, first sidecar creation,
conflict). `EditStateTest`/`EditStateCacheTest` cover labels not changing the thumbnail version and the cached camera
rating for photos without XMP; `EmbeddedPreviewTest`/`ThumbnailLoaderTest` cover EXIF Rating/RatingPercent in TIFF and
JPEG files. `LighttableFilterTest` covers darktable's rating ranges, the color rule SQL of `collection.c` (and/or,
include/exclude), chip cycling, counts and the remembered encoding. `DarkroomViewModelFilterTest` covers the
remembered filter, labels read with the listing and a star/color tap written into an existing sidecar.
`DesktopLabelsInteropTest` (owner's machine only: local darktable build and private fixture) has darktable-cli
5.6.2 read the written sidecars through `$(STARS)_$(LABELS)`. `tools\Test-HostColorLabels.ps1` proves an engine edit
save keeps rating and color labels and changes nothing else. Not JVM-tested: the Compose menu row, tile badges and
dialog sections (thin glue), and creating a first sidecar for a photo without XMP (needs the native engine); both
passed the phone check on 2026-12-28 (see `ROADMAP.md`).

**Always-on RAW modules (dd.56, protocol 23, 2026-12-28).** `RawModulesTest` reads darktable's own rawprepare and
demosaic params of a Canon EOS R6 import through the layouts, covers the unsigned 16-bit levels, the profile menus in
darktable's registry order, the engine's options parser (missing or malformed keys), demosaic's visible controls per
method and sensor (PPG, LMMSE, dual, passthrough, capture sharpen and sharp center, X-Trans, 4-color Bayer, non-raw),
the sensors' method lists, the image-specific and Lab/XYZ profile entries, rawprepare's monochrome/sRaw black levels and
flat field. `RawModulePanelsTest` covers the cards on a model: no on/off, instance or rename actions, the engine's
options changing the shown controls and choices, hidden and unselectable methods refused, a monochrome's linked black
levels as one edit, picking a profile clearing an ICC file name in one edit (and its note), the Lab-less export menu
and the capture radius note. `EngineWorkerTest` covers the image options request (session reused, no mix with
defaults, native failure). `PipelineOrderTest` checks the new operations in every built-in order. The Windows proof
`tools\Test-HostDefaultModules.ps1` checks the engine side against darktable-cli (`native/host/README.md`). Not
JVM-tested: the Compose cards (generic card code) and the view model's options request; a phone check is pending.

**RGB curve and RGB levels (dd.57, protocol 24, 2026-12-29).** `DtDrawCurveTest` compares darktable's curve
interpolation (`DtDrawCurve`: cubic, centripetal and monotonic splines, `CurveDataSample` at 256 points, the clamped
`dt_draw_curve_calc_value` with extrapolation, the exponential fit past the last node) with golden values of
curve_tools.c, draw.h and imageop_math.h compiled verbatim with gcc, including knots that are not increasing.
`RgbCurveEditorTest` covers the v1 layout and init defaults, the pipe order, the ten presets (SHA-256 of rgbcurve.c's
`init_presets` output), the touch mapping (drag of a node with `_sanity_check` refusing a move onto a neighbour, a node
inserted on the first motion away from the nodes, a tap adding nothing, the finger radius, double-tap delete/endpoint
reset/curve reset with desktop's partial node copy, long press adding a node on the curve that the finger then drags,
linked mode editing R only), the drawn polyline with its extrapolation, the middle-gray compensation against the
compiled Lab conversion, gui_changed's cascades through `DarkroomModel.set` (R copied to untouched G/B, nodes into and
out of Lab L, one interpolation method for all curves), one batched edit per gesture, the "create curve" picker
(flat/positive/negative, linked luminance, compensation, the fifth node) and the "show color" scaling, plus the duplicate
node desktop makes from a box with black pixels (and the app's notice). `RgbLevelsEditorTest` covers the v1 layout,
`_rgblevels_move_handle` against the compiled C, nearest-handle drags, double-tap reset, the black/gray/white pickers
(FLT_EPSILON rules, gray outside the range ignored), `_auto_levels` from the new pick statistics in every mode and norm
(including no qualifying pixel) and the card's batched edits ("auto" switching the module on). `EngineWorkerTest`
covers the 30-value pick statistics. `tools\Test-HostRgbCurveLevels.ps1` is the Windows proof (see
`native/host/README.md`); it also records darktable's own reload behaviour for an interpolation change in an earlier
history item (`docs/native-engine.md`). Not JVM-tested: the Compose cards and graph gestures (`RgbCurveScreens.kt`, thin
glue over the tested editors) and the view model's picker requests (the filmic pattern); a phone check is pending.

**Memory limit (B1, changed 2026-12-28).** `MemoryGuardTest` covers the headroom rule (threshold not usable, the
engine's own memory counted, zero for negative headroom), the hard limit's refusal text, the soft limit warning once
per low-memory episode and again after memory recovered, the limit read for every request, and which request kinds
skip the guard (embedded preview, sidecar writes). `MemoryLimitSettingTest` covers the stored choice, the hard default
and damaged values. Not JVM-tested: the settings radio group and the toast (thin Compose/Android glue; the setting was
switched and kept across a restart on the phone). A real low-memory warning or kill on a device is not tested.

The Compose Filter button/dialog, checkbox/radio binding and empty-list message are thin UI glue, not JVM-tested
(Compose UI tests are not set up). Device checks of the dialog, first-save movement, and JPEG Darkroom
render/save/export are still open. Formats listed: existing RAW extensions plus JPG/JPEG/JPE, PNG, TIF/TIFF,
PPM/PFM, EXR, HDR/RGBE, AVIF, HEIC/HEIF and JP2/J2K. Listing a format does not add a native decoder:
rendering still uses the packaged darktable engine, and unsupported inputs retain its explicit failure path.
Filters are session-only and initially show all RAWs; no image/sidecar is modified by filtering.

## Base modules on non-RAW images (2026-11-04)

JVM tests:

| Test class | Test | What it covers |
| --- | --- | --- |
| `SidecarModulesTest` | `nonRawDefaultsAreTheBytesDesktopDarktableUsesForAJpeg` | The non-RAW defaults are the bytes desktop darktable uses for a JPEG. RAW defaults stay null. |
| `SidecarModulesTest` | `defaultBlendFollowsTheModuleBlendColorspace` | The default blend uses each module's blend colorspace. |
| `EditSessionTest` | `aJpegStartsExposureWhiteBalanceAndCalibrationFromDesktopDefaults` | A JPEG enables and edits the absent modules. The validator accepts the result in both workflows and rejects a Lab blend. |
| `EditSessionTest` | `aRawLacksTheCameraDependentDefaultsSoAbsentBaseModulesStayLocked` | On a RAW, these modules stay locked when absent. |
| `EditSessionTest` | `switchingOffAModuleAJpegHistoryLacksLeavesNoEdit` | Switching off a module absent from the history leaves no edit. |
| `SessionOpenerTest` | `theImageKindReachesBothSessionsSoAJpegCanAddItsBaseModules` | The image kind reaches both sessions. |
| `ColorCalibrationTest` | `aNonRawWarnsOnlyAboutCoefficientsThatDifferFromItsNeutralD65` | Non-RAW warnings. |
| `DarkroomModelTest` | `aJpegOffersItsAbsentBaseModulesAndWarnsLikeTheDesktop` | Panels, the white balance lock, and the warnings. |

Windows host: `tools\Test-HostJpegModules.ps1` uses a private JPEG exported from IMG_7894 and runs in the
scene-referred and display-referred workflows. The modules start absent. The script switches each one on with
defaults, then edits exposure +1 EV, the WB red and blue coefficients, and the color calibration temperature to
6500 K. Each sidecar matches the oracle (`compare_xmp_semantics.py`, now with RGB/none default blends), each edit
changes the pixels, and each preview is pixel-identical to desktop darktable-cli reloading the sidecar. The HQ
render matches desktop, and the image stays unchanged. All checks pass in both workflows.

RAW regression after the change: `Test-HostWhiteBalanceCalibration`, `Test-HostColorBalanceRgb` and
`Test-HostModuleSwitch` pass. Still open: a device check of the JPEG Darkroom.

## Darkroom menubar and histogram (2026-10-30)

`HistogramTest` (5, JVM): per-channel 256-bin counts from packed ARGB pixels (alpha ignored), logarithmic heights
against the shared peak, an empty image, and the `DarkroomPanels` toggles (both panels start hidden, toggle
independently). The histogram counts the 8-bit pixels of the displayed preview; it is a display aid and does not read
or change darktable's pipeline. Phone (Fairphone 6, IMG_7894.CR2, portrait): the menubar shows Histogram on the left and
Modules on the right; with both off only the preview is shown, Histogram adds the RGB histogram anchored at the bottom,
Modules adds the module panel between preview and histogram. Not unit-tested: the Compose menubar and `Canvas` drawing
(no Compose UI tests yet), checked by screenshot. Not checked: the landscape and tablet layouts on a device.

Scopes (2026-10-30): tapping the bottom panel cycles Histogram -> Waveform -> Vectorscope. `ScopesTest` (8, JVM): mode
cycling, `DarkroomPanels.nextScope`, waveform levels per column (255 at the top) and column grouping, CIELUV u*v*
positions of the primaries, neutral grey in the exact centre bin, auto range putting red at the right edge, and an empty
image. The vectorscope uses CIELUV u*v* (D65) with an automatic range (at least 20). Phone: the three taps on IMG_7894
show the labelled waveform (red fabric spikes), the vectorscope (warm skin and red fabric towards red/orange), then the
histogram again. The waveform/vectorscope bitmaps and overlays are Compose drawing, checked by screenshot.

## Local contrast parameters (2026-10-30)

All ilat v3 parameters are editable, like darktable's desktop module: mode (bilateral grid / local laplacian filter,
an int choice shown as chips), detail (-1..4), and per mode highlights/shadows/midtone range (local laplacian, sigma_r
and sigma_s 0..2) or contrast/coarseness (bilateral, sigma_r 1..100 and sigma_s 3..100). Only the current mode's sliders
are shown. A mode switch sets sigma_r/sigma_s to the new mode's defaults (0.5/0.5 or 20/50), as the desktop's fresh
widgets do, and keeps detail and midtone. Tests (JVM): SidecarModulesTest.choiceFieldsAreLittleEndianIntsKeptInsideTheChoices;
DarkroomModelTest (4 new) for the laplacian params blob bytes, switching to bilateral and back, same-mode and clamped
mode values, and a bilateral history showing the bilateral sliders. Phone (landscape, IMG_7894): the Local contrast card
shows the mode chips with Detail/Highlights/Shadows/Midtone; Bilateral grid shows Detail 0.25, Contrast 20, Coarseness 50.
Not unit-tested: the Compose chips (no Compose UI tests yet), checked through the UI dump. Not checked: a bilateral
render compared with the desktop.

## White balance and color calibration (2026-10-30)

Both modules are in the Darkroom (pipeline order: White balance, Exposure, Color calibration, Local contrast, Sharpen)
when the history already contains them. They depend on each other: darktable's modern chromatic adaptation keeps white
balance at "camera reference" and lets color calibration's CAT adapt the illuminant. So only one of them may set the
white balance. While the CAT is active (adaptation not "none"), the white balance coefficients are read-only with a note;
choosing adaptation "none (bypass)" unlocks them and hides the CAT controls. The desktop's warnings are shown: white
balance applied twice (CAT active and white balance not at a reference preset) and CAT on without white balance.
White balance shows red/green/blue coefficients and the preset (read-only); a coefficient edit sets the preset to "user
defined". Color calibration offers all desktop tabs (CAT, R, G, B, colorfulness, brightness, gray) with the desktop's
ranges and dependent controls: illuminant (D/BB temperature, F and LED sources, custom hue/chroma), gamut compression,
clip, the mixer rows with normalize, and the saturation version. Illuminant math (daylight and Planckian loci, F/LED
tables, closest temperature, hue/chroma) is ported from darktable's `illuminants.h`/`channelmixerrgb.c` GUI.

Tests (JVM): `IlluminantsTest` (5), `ColorCalibrationTest` (9), `SidecarModulesTest` (3 new: params read/write, choice
coercion, derived fields refuse writes), `EditSessionTest` (5 edits per save; white balance and color calibration edits
pass the validator), `DarkroomModelTest` (7 new: lock, unlock via adaptation none, warnings, tabs and dependent
visibility, daylight temperature -> x/y with the remembered last temperature and reset, "as shot in camera" not
selectable, range widening for out-of-range values). Python oracle tests pass (15).

Windows host: `tools\Test-HostWhiteBalanceCalibration.ps1` on the fixture sidecars of all three fixtures (params from
`tools\prepare_wb_cc_params.py`): color calibration illuminant D at 5000 K; adaptation "none" plus a white balance
coefficient edit in one save; a white balance edit while the CAT stays active. Each sidecar is the fixture's plus exactly
those edits (independent oracle; a mismatched spec is rejected), the render differs from the baseline, and desktop
darktable reloads it pixel-identically. 30/30 checks pass (`compatibility\local\host-wb-cc\20261030T095013618Z`).
Phone (Fairphone 6, sample1, portrait): White balance shows "as shot to reference" with the lock note; Color calibration
shows the tab chips and adaptation/illuminant choices; selecting "none (bypass)" removes the lock note and enables the
coefficient sliders. `Test-AndroidEdit.ps1` still passes with the rebuilt engine.

Approximations (documented in `ColorCalibration`): the "applied twice" check uses the preset (not "camera reference" or
"as shot to reference") instead of the desktop's D65-chroma test of the coefficients; "as shot in camera" is shown but
cannot be selected because it needs the camera's raw coefficients; the remembered last daylight/blackbody temperatures
start from the opened temperature. Not unit-tested: the Compose chips, notes and tab row, checked through the UI dump.
Not checked: a color calibration render on the phone compared with the desktop, and the landscape layout.
## Incremental preview (2026-10-30)

Windows host: `tools\Test-HostIncrementalPreview.ps1` (probe `DD_PROBE_PREVIEW=1`) keeps one image open and renders
`dd_host_render_preview` before and after each edit: exposure +0.5 EV, a white balance coefficient edit, local contrast
(when the fixture has it active), exposure off, exposure on. Every preview must differ from the previous one and be
pixel-identical to `darktable-cli --hq false` of the sidecar written at that point; a repeat render without edits must
be unchanged and faster than the first. All checks pass on all three fixtures (`compatibility\local\host-preview\`).
Timings in `native/host/README.md`. The existing host proofs (`Test-HostAdapter`, `Test-HostNoSidecar`,
`Test-HostModuleSwitch`, `Test-HostWhiteBalanceCalibration`) were rerun after the change.

Tests (JVM): `EngineWorkerTest` (5 new: a session keeps the image open and applies only changed edits, including the
enabled state; a removed edit, another session key or different sidecar bytes reopen; other requests, sidecar writes and
failures close the session; an edit equal to the opened params counts as applied; overlong keys are rejected),
`PreviewSchedulerTest` (3: a burst of changes renders once after the delay; changes during a render cause exactly one
more render and never interrupt it; stop drops pending work). Not unit-tested: the Compose menubar icons and the
`DarkroomViewModel` wiring (Android-only); checked on the phone.

Phone (Fairphone 6, engine package dd.5 rebuilt 2026-10-30): `tools\Test-AndroidEdit.ps1 -Install` passes all checks.
Manual: opening sample1 renders automatically (1024 x 685, 2 s); moving the exposure slider re-renders automatically in
under 1 s (caption "0 s") with the old image kept visible; menubar shows histogram, save and modules icons.

## Image export (2026-10-30)

Windows host: `tools\Test-HostExport.ps1` compares `dd_host_export` with `darktable-cli` (names and pixels) for 11
cases on two fixtures (formats, size limits, scale, upscale, profile, intent, pattern); all pass.

Tests (JVM): `ExportSettingsTest` (12: darktable's upscale and scale derivation, scale capped at 100, defaults, invalid
values block the export), `ConflictResolverTest` (4: unique / overwrite / overwrite if changed / skip like `disk.c`),
`ExportSettingsStoreTest` (3), `PhotoExporterTest` (5), `SafExportWriterTest` (10, with `FakeDocumentProvider`),
`EngineWorkerTest` (export request validation and results). Not unit-tested: the Compose long-press menu,
`ExportDialog` and the `DarkroomViewModel` wiring (Android-only); their logic lives in the tested classes above.

Phone (Fairphone 6, engine package dd.6): `tools\Test-AndroidEdit.ps1 -Install` passes all checks. The debug harness
(`EngineDebugActivity`, job option `export=FORMAT`) exports sample1 with its sidecar through the engine service in all
six formats: every job succeeds (2 to 3 s at 1024 px), names `darktable_exported/sample1.{jpg,png,tif,pdf,ppm,pfm}`,
correct magic bytes, JPEG 1024 x 685, RAW unchanged. UI run on the phone (2026-10-30): long-press sample1 > Export... >
Export (JPEG, quality 95, full size) writes `darktable_exported/sample1.jpg` and reports it; a second export shows the same
settings and, with "create unique filename", writes `sample1_01.jpg`.

## Workflow setting for new photos (2026-10-30)

Windows host: `tools\Test-HostWorkflow.ps1` (2 RAWs x 5 workflows) proves `dd_host_set_workflow` against
`darktable-cli --conf plugins/darkroom/workflow=...`: equal default sidecars and pixel-identical renders, 10/10.

Tests (JVM): `WorkflowTest` (5, Robolectric: the values equal `EngineProtocol.WORKFLOWS`, lookups, default sigmoid,
persistence, a damaged stored value falls back to the default), `EngineWorkerTest` (4 new: the workflow is set before
the first open and only when it changes, a different workflow reopens the preview session, an unknown workflow is
rejected, a failed set opens nothing and is retried). Not unit-tested: the Compose Lighttable menubar,
`SettingsDialog` and the `DarkroomViewModel` wiring (Android-only); their logic lives in the tested classes above.

Phone (Fairphone 6, engine package dd.7): `tools\Test-AndroidEdit.ps1 -Install` passes all checks. The debug harness
(`EngineDebugActivity`, job options `defaults,workflow=NAME`) creates the default sidecar of sample1 under each
workflow: histories and module order versions (4, legacy 1 for display-referred) equal desktop darktable's; the only
differences are the two `channelmixerrgb` floats already seen for the RAW without sidecar (relative 1.6e-7 and 3.0e-7,
ARM libm). UI run on the phone (2026-10-30): the Lighttable menubar shows the title and the gear; the Settings dialog lists
the five workflows with sigmoid selected; choosing display-referred survives a force-stop and restart.

## Color balance rgb (2026-10-31)

`ColorBalanceRgbTest` covers all 33 pinned struct offsets and scalar types, untouched bytes, neutral defaults,
the three tabs and desktop control ordering, section headings, native/display units and soft/hard ranges,
validated numeric entry, cross-tab edit coalescing, enable/disable/reset, disabled existing histories,
unsupported versions/sizes, absent custom-order slots, new/existing sidecar validation with blend preservation,
the two exact workflow-dependent RGB blend defaults with tampering rejection, and a combined edit of all six
controlled modules. `DarkroomModelTest` includes the new panel;
`EngineWorkerTest` proves acceptance for both preview and sidecar write, and the edit-limit test now checks six.

Numeric entry (2026-11-13) is available on every slider: tapping the value of a module slider, a tone equalizer
advanced-tab slider (bauhaus style: only taps on the value text, `BauhausSliderTest`) or a crop margin opens a dialog
that accepts display units with a decimal comma inside the hard range (`ValueEntryTest`). The dialogs themselves are
Compose UI and are checked on the phone.

Wheel scroller (2026-12-29, the style for every module-card slider except `SCROLLER_EXCLUDED_FIELD_IDS` — the primaries sliders draw their color tracks as a band on the scroller's edge, shown while
Settings > "Slider style" is "Scroller" — `SliderStyle` in `SliderStyleTest`): a Saulala-style
"scroller" instead of a slider — a wheel lying on its side, only its round edge with a tick scale visible, the selected
value pinned at the center caret. The visible strip shows one third of the hard range across the width and dragging
scrolls the scale past the center (clamped at the ends, no wrapping), so the full range stays reachable. The value
snaps to the field's step (display precision, but at least 48 steps per window, rounded to a 1/2/5 value: 0.05 EV for
exposure). Like every slider and graph, a drag only shows its value; the edit and preview render follow once on release;
a double-tap resets to the default. `ScrollerTest` covers the window math, drag mapping and clamping, nice steps, snapping,
tick generation (zero-aligned majors with minors), the cylindrical tick fade and the bauhaus value formatting; the
composable itself is Compose glue and is checked on the phone. Known limit: astrophoto denoise's patch size
(`nlRadius`, hard 0..10 with soft max 4, 0 decimals) is too coarse for the scroller's third-of-range window — it snaps
whole units and dragging jumps; it needs a different control (plain slider or stepper), tracked in ROADMAP open work.

## Color equalizer (dd.23, 2026-11-13)

`ColorEqualizerParamsTest` covers the colorequal v4 struct (32 fields, 128 bytes, untouched neighbors), darktable's
defaults, the RGB blend and editable-operation lists, the bauhaus display units (saturation/brightness "%" with offset
-100, threshold percent, white level soft range) with numeric entry, and the card's tab state (no options tab while the
node sliders are hidden, the channel kept on the options tab, hiding the sliders returns to the channel).
`ColorEqualizerTest` checks the ported GUI math against darktable 5.6.2's own functions copied into a C program
(lcms2 sRGB display profile): the display gamut LUT and the maximum saturation, UCS HSB colors, the RBF curves of all
three channels (with smoothing and node placement), and graph background pixels including desktop's red/blue swap;
plus the curve through the nodes, node placement, the drag value mapping (desktop's hue factor reaches ±174.5°), the
node hit test, the slider gradients and the tab/visibility rules. `EngineWorkerTest` accepts colorequal for preview
and sidecar writing; the 16-module save checks the new edit limit.

Native proof: `tools\Test-HostColorEqualizer.ps1`, three RAW/XMP fixtures, five edits in one native session
(saturation nodes, hue nodes with hue curve, brightness nodes with node placement, the guided filter options, guided
filter off): exact XMP edits, changed pixels for every step, pixel-identical desktop preview reloads, an unchanged
repeat, a pixel-identical HQ reload, capability bit 15 and untouched inputs. All PASS:
`compatibility\local\host-colorequal\20261113T141626857Z`. The graph, gestures and tabs are Compose UI, checked on the
phone.

Native proof: `tools\Test-HostColorBalanceRgb.ps1`, three RAW/XMP fixtures, four edits in one native session
(master, 4 ways, masks with JzAzBz, masks with UCS). It checks exact XMP edits, changed pixels for every step,
pixel-identical desktop preview reloads, an unchanged cached repeat, a pixel-identical HQ reload and input hashes.
All 16 checks per fixture pass for the three fixtures, plus all 16 on sample1 with display-referred workflow.
Evidence: `compatibility\local\host-color-balance-rgb\20261031T081609776Z` (scene RGB; the exact XMP comparisons
were rerun after correcting the oracle's Lab-only default blend expectation, recorded in `oracle-recheck.log`)
and `20261031T082541489Z` (display RGB).

Phone (Fairphone 6, package dd.8): the three tabs show the desktop grouping and both saturation formulas. On a
disposable copy of sample1, numeric entry of hue shift 12 degrees immediately enables the module and refreshes the
preview; the masks tab accepts white fulcrum 3 EV beyond its +/-2 EV soft slider range. Save reports "Sidecar saved
and verified". The pulled XMP equals the opened sidecar plus exactly one v5 color balance item containing those
two values, with all other parameters at their documented defaults and native scene RGB blending (independent
Python oracle; the copied RAW name is accounted for in DerivedFrom). The original photo/XMP were never edited;
the disposable files were removed. Screenshots and pulled XMPs are private session artifacts.

Not JVM-tested: Compose rendering of the tabs, section headings and `ModuleValueDialog`; the page selection,
parameter values and numeric validation are in the tested model. The mask fulcrums' region-pick auto is
implemented (dd.16, same pipette flow as the exposure auto); the luminance graph and checkerboard mask
previews are not implemented.

## Orientation and choice controls (2026-10-31)

`OrientationTest` covers the flip v2 layout (4 bytes, -1 round trip, coercion), the action buttons applied to the
current state (auto resolved from the photo's orientation, rotations followed by a flip, return to the opened value
with no pending edit), the disabled state for an unknown photo orientation, existing transposed values, an absent flip
item (not available, edits refused), v1 items, and validator acceptance of an appended flip item.
`ImageOrientationTest` covers the EXIF-to-flags table, the presets reached from "no rotation", four rotations / two
flips returning to the start from every state, a flip after a rotation, and that all eight states are reachable.
`EmbeddedPreviewTest` covers reading the RAW's own orientation (little/big endian, non-TIFF, missing tag). The
all-modules save test now carries seven edits including orientation, and `EditSessionTest`/`DarkroomModelTest` were
extended for the seventh module. Dropdown rendering of the enum controls and the action buttons is Compose UI and not
JVM-tested; the logic is in the tested model.

Native proof: `tools\Test-HostOrientation.ps1`, orientation values 6, 5, 3, 2, 1, 0, -1 applied cumulatively in one
native session on the three fixtures: every candidate equals the opened sidecar plus exactly the flip edits (oracle),
every incremental preview and the HQ export are pixel-identical (and the same size) to desktop darktable reloading the
sidecar, the unchanged repeat is identical and the inputs are unchanged. Preview sizes follow the rotation (for
example 1024x685 -> 685x1024 -> 1024x685). Evidence: `compatibility\local\host-orientation\20261031T092303890Z`
(sample1) and `20261031T092540454Z` (IMG_7894, IMG_8136).

Auto equivalence: on IMG_7894 (EXIF orientation 8) the explicit value 6, the mapping of `ImageOrientation.fromExif`,
rendered pixel-identical (0 changed samples) to the Auto preview (`host-orientation\20261031T120654210Z`); sample1
(EXIF 1) is the unrotated state 0.

Phone (Fairphone 6, package dd.9), first version with icon toggle buttons: on a disposable copy of sample1, "rotate 90°
clockwise" immediately re-rendered the preview at 685x1024 with the sky on the right (clockwise), and Save reported
"Sidecar saved and verified"; the pulled XMP had one more history item (14 -> 15) with `flip` params `05000000`. The
disposable files were removed; the original was not changed. The action-button version (five buttons, relative to the
current state) is installed but not yet checked on the phone: it was locked when the check started.

## Crop (2026-11-03)

JVM: `CropGeometryTest` (12, desktop's crop geometry incl. the rotate/flip transform), `CropModelTest` (12, the
darkroom model's crop controls, editor and preview-size handling), `CropViewportTest` (5, fitting and pixel/fraction
mapping), plus `SidecarModulesTest`/`SidecarValidatorTest` for the crop layout, defaults and blend. The Compose
card controls and the full-screen editor (`CropScreens.kt`) are not JVM-tested; their logic is in the tested
`CropEditor`, `CropGeometry`, `CropViewport` and `DarkroomModel`.

Native proof: `tools\Test-HostCrop.ps1` enables crop with a freehand box, edits it to 3:2 and portrait 2:3, rotates
90° counter-clockwise and moves the crop like desktop, in one native session. Each candidate passes the XMP oracle,
each preview changes and is pixel-identical (and equal in size) to desktop darktable reloading the sidecar, the HQ
render too, and the rotated crop keeps the portrait crop's area turned sideways. Passed for the JPEG without sidecar
and IMG_7894.CR2 with its sidecar, in sigmoid and legacy (`compatibility\local\host-crop\20261103T140232560Z`,
`...140337388Z`, `...140706646Z`, `...141415604Z`). Regression with the dd.10 adapter:
`Test-HostOrientation.ps1` (three RAWs) and `Test-HostJpegModules.ps1` pass. Phone: dd.10 APK installed; owner check open.

## Highlight reconstruction (2026-11-03)

JVM: `HighlightsTest` (6: the dumped non-raw defaults and v4 layout, the RAW blend colorspace in both workflows,
desktop's per-method control visibility, the X-Trans method list, a JPEG's clip-only new instance accepted by the save
validator, and a RAW lacking the module staying locked), plus the shifted `DarkroomModelTest` panel checks and
nine-module saves in `EditSessionTest`/`ColorBalanceRgbTest`. The dropdown's hidden entries are Compose UI (not
JVM-tested); which entries are hidden is decided by the tested `DarkroomModel`. The Python oracle test
`test_new_highlights_instance_blends_in_raw` covers the new-instance blend.

Native proof (dd.11 adapter): `tools\Test-HostHighlights.ps1` steps a RAW's default instance through clip, LCh,
color, segmentation (recovery, strength), guided laplacians (noise, iterations, scales, flat color) and opposed,
lowering the clipping threshold each step (IMG_7894 has few clipped pixels: with clip 1 the opposed, segmentation and
laplacian renders equal the opened image, on desktop as well); on a JPEG it enables a new clip-mode instance. Each
candidate passes the XMP oracle, each preview changes and is pixel-identical to desktop darktable reloading the
sidecar, and the HQ render too. Passed: IMG_7894.CR2 with its sidecar in sigmoid and legacy, sample1.cr2 without
sidecar, and the JPEG in both workflows (`compatibility\local\host-highlights\20261103T150153187Z`, `...150531685Z`,
`...150955656Z`, `...151358787Z`, `...151446323Z`). Regression with the dd.11 adapter: `Test-HostCrop.ps1`,
`Test-HostJpegModules.ps1` and `Test-HostOrientation.ps1` pass. Phone: dd.11 APK installed; owner check open.

## Module groups (2026-11-04)

JVM: `ModuleGroupsTest` (6: desktop's two presets word for word with the workflow's tone mapper, the app's modules in
the same groups in both, hidden empty groups, the default "color" and the fallback to "active modules", tapping the
selected group, and the pipeline sorting with the last module on top), `PipelineOrderTest` (4: desktop's built-in
orders reduced to the app's modules, the default per workflow, custom lists, reading the sidecar), `WorkflowTest`
(the remembered group) and `DarkroomModelTest` (each panel's operation, the cached order). Not JVM-tested: the
Compose icon row and the icons drawn on a Canvas from desktop's cairo coordinates (Compose UI); their state comes from
the tested classes. No engine change. Phone: owner check passed (2026-11-05).

## Rotate and perspective (rotation 2026-11-05, perspective 2026-11-22)

Rotation (slider, automatic cropping, straightening editor) and the perspective part (manual perspective sliders,
structure lines/rectangle/automatic detection, fit buttons, perspective editor) are implemented.

Perspective JVM tests (2026-11-22): `AshiftFitTest` (6: every fit button variant, the turned-display direction swap,
a non-zero start, the specific lens model and weighted detected lines against golden values from desktop's `nmsfit`/
`model_fitness` compiled verbatim; too few lines), `AshiftLineDetectorTest` (14: LSD `line_detect` with no/edge/detail
enhancement, raw gamma and offset/scale against desktop's C goldens on synthetic images; RANSAC outlier removal by
structure with a seeded random), `PerspectiveEditorTest` (12: the display mapping through homography and orientation,
the warp corners, drawing/moving/removing lines, the rectangle, selecting detected lines, fits, colours, the bitmap
to input mapping, structure reuse and the crop area) and `AshiftModelTest` (18: the new controls and their
visibility, recropping on every slider, the specific lens model, lens shift labels on a turned photo, the editor's
input render, accept, the card's fit buttons with desktop's golden values, a fit without enough lines). The card's
buttons and the editor canvas are Compose UI (not JVM-tested); their logic is in the tested classes. 913 JVM tests
green. Native proof: `tools\Test-HostAshift.ps1` now also steps through lens shifts with shear and the specific lens
model; all checks PASS on IMG_7894.CR2 in sigmoid (`compatibility\local\host-ashift\20261122T141826491Z`). Phone:
owner check open.

Rotation (2026-11-05):
JVM: `AshiftGeometryTest` (homography, fit frame, crop fitness and the automatic crop against golden values from
desktop darktable 5.6.2's C code compiled verbatim, including portrait, 170 degrees and a lens-shifted case),
`AshiftModelTest` (10: golden margins from the slider, mode locking, the orientation swap, the failing fit falling back
to full margins and cropping off, input learning by inverse mapping, editor edits and accept, RAW and JPEG defaults)
and `RotateEditorTest` (12: drawing, clamping to the image, short lines, horizontal/vertical straightening, quarter turns,
mirroring, the preview without a line, and editing in the preview: a level line keeps the rotation, the turn stays
frozen during a gesture, a shown dot can be dragged), plus ten-module saves in `EditSessionTest`/`ColorBalanceRgbTest`. The editor canvas and its gestures are
Compose UI (not JVM-tested); their logic is in the tested `RotateEditor`. The Python oracle test
`test_new_ashift_instance_has_no_blending` covers the new instance's blend.

Native proof (dd.12 adapter): `tools\Test-HostAshift.ps1` enables a new instance (rotation 3.5, largest area), then
original format, -7 degrees and cropping off, with desktop's fitted margins. Each candidate passes the XMP oracle, each
preview changes and is pixel-identical to desktop darktable reloading the sidecar, and the HQ render too. Passed:
IMG_7894.CR2 without sidecar in sigmoid and legacy, and the JPEG in both workflows
(`compatibility\local\host-ashift\20261105T105745632Z`, `...110253053Z`, `...110117333Z`, `...110209744Z`).
Regression with the dd.12 adapter: `Test-HostCrop.ps1`, `Test-HostHighlights.ps1`, `Test-HostJpegModules.ps1` and
`Test-HostOrientation.ps1` pass. Phone: dd.12 APK installed; owner check open.

## Lens correction (2026-11-12)

JVM: `LensPanelTest` (8: the card with camera/lens notes, per-method control visibility like desktop's
`gui_changed`, the TCA sliders with the override, the method switch, `has_been_set` on the first edit, RAW locked
without an instance vs. JPEG adding it with the neutral defaults, `lens` in `EDITABLE_OPERATIONS`), plus the v10
layout, string fields, defaults and blend in `SidecarModulesTest`, a validator parity case in `SidecarValidatorTest`,
the 11-module save in `EditSessionTest`/`ColorBalanceRgbTest` and the pipeline position in `PipelineOrderTest`. The
Compose card is not JVM-tested; its logic is in the tested `DarkroomModel`.

Native proof (dd.13 adapter): `tools\Test-HostLens.ps1` edits the existing lens instance of IMG_8136.CR2 (with its
sidecar) through autoscale, TCA override with red/blue shifts, a manual vignette and the only-vignette method. Each
candidate passes the XMP oracle, each preview changes and is pixel-identical to desktop darktable reloading the
sidecar, and the HQ render too. Passed in sigmoid and legacy (`compatibility\local\host-lens\20261109T113216377Z`,
`...20261109T123736962Z-legacy`); engine package dd.13 published as a pre-release (sha256
`df941aeb8dfe205949e96ebf6dc04c49d926fb022706d7e98ba23f41bd3bea93`) and pinned. Phone: owner check open.

## RAW without sidecar, Windows host (2026-10-28)

`tools\Test-HostNoSidecar.ps1` (each fixture RAW copied alone into a folder): the engine's default sidecar equals the
desktop-created one except `import_timestamp`; default render pixel-identical to darktable-cli; a first exposure edit
gives default + one edit (independent oracle) and a desktop-reloaded render pixel-identical to the engine's; nothing is
written beside the RAW. All three fixtures pass (`compatibility\local\host-no-sidecar\20261028T175525553Z` for sample1,
`...T175711563Z` for IMG_7894 and IMG_8136). Not yet: JNI/Binder/store paths and the phone.
The existing Windows host matrix passed unchanged after the open-without-sidecar change (`host-adapter\20261028T183003448Z-ca233a08998c4740b72d031e4ef8a4a5`). It timed out once while the tablet emulator was running on the same CPU; close the emulator before running it.

## Color harmonizer (dd.33, 2026-11-14)

`ColorHarmonizerTest` covers the v1 struct layout (offsets, 60 bytes, rule choices, defaults, workflow-dependent RGB
blend colorspaces, UCS<->RYB hue field conversion on read/write). `ColorHarmonizerGeometryTest` checks the ported
math: the Gossett RYB table, the 720-entry UCS<->RYB LUTs (round trip within one LUT step, sRGB red lands at RYB 0),
the harmony sector table and per-rule node counts, node rotation around the anchor, the hue/saturation slider
gradient stops, the vectorscope guide angles in RYB degrees, and linear-RGB -> UCS hue/chroma. `ScopesTest` paints a
pure red image into the RYB vectorscope and checks the lit bin sits at angle 0 at full brightness over the dim wheel.
`DarkroomModelTest` proves switching the rule to custom seeds the custom node hues from the previous rule, and
`EngineWorkerTest` accepts colorharmonizer and answers a pick-box hue request. Full JVM run
(`.\gradlew.bat testDebugUnitTest`): **675 tests, 0 failures, 9 skipped**.

Native proof: `tools\Test-HostColorHarmonizer.ps1`, three RAW/XMP fixtures, six edits in one native session (rule
triad, pull 0.8, anchor 0.825, width + protection, custom with 3 nodes, node saturation + smoothing): exact XMP edits,
changed pixels for every step, pixel-identical desktop preview reloads, an unchanged repeat, a pixel-identical HQ
reload, capability bit 24, untouched inputs, and two `dd_host_hue_auto` runs per fixture (hue in [0,1), deterministic
across runs). All PASS: `compatibility\local\host-colorharmonizer\20261114T134826453Z`. The module card, the RYB
vectorscope overlay and the wheel drag are Compose UI, checked on the phone.

## Drawn-mask coordinate geometry (dd.35, 2026-11-15)

`MaskGeometryTest` covers parsing and repairing the engine's grids, bilinear interpolation (exact for affine maps,
linear extrapolation outside), the IMG_7894 golden (sensor crop 266/38 px + EXIF 8: stored (0.5, 0.5) shows at
(0.4953, 0.5221)), `MaskSpace`'s `MIN(w, h)` units, darktable's outlines (circle radius, ellipse major axis and
rotation, gradient line at `-rotation` with the handle on the rising side, Bézier paths and brushes) and the drag
shapes. `MaskEditorTest` adds hit testing in mask units on a 3:2 input, Bézier-path hits, resize between two points and
rotating ellipses/gradients toward a touch. `EngineWorkerTest` proves the geometry request applies only changed pending
edits before sampling (and the next preview does not apply them again), rejects bad grids and edits, and reports native
failures. Full JVM run: **756 tests, 0 failures, 9 skipped**.

Native proof: `tools\Test-HostMaskGeometry.ps1` (see `docs/native-engine.md`): grid round trip, the analytic
rawprepare/orientation/crop golden and the rendered position of a circle mask, IMG_7894 plain + crop, IMG_8136
(lens + crop), sample1 (ashift + lens). All PASS: `compatibility\local\host-mask-geometry\20261115T072648049Z`. On the
Fairphone 6, `tools\Test-AndroidMasks.ps1` (dd.35) adds job 6: the geometry through Binder + JNI passes the same round
trip and golden checks (`compatibility\local\android-masks\20261115T073640612Z`, all 16 checks PASS). Drawing and touch
wiring are Compose UI, checked on the phone.

## Multi-point paths and painted brush strokes (Roadmap_mask.md M3b, 2026-11-25)

`MaskCurvesTest` golden-tests the Kotlin ports against darktable 5.6.2's C, extracted verbatim from
`droidtable-build\source` (`path.c` `_path_init_ctrl_points`, `_path_is_clockwise`, `_get_ctrl_angle`/`_scale`,
`_update_bezier_ctrl_points` in its three modes; `brush.c` `_brush_ramer_douglas_peucker` at the three smoothing
factors, `_brush_init_ctrl_points`) and compiled with the msys64 ucrt64 gcc + glib; plus the pressure modes and the
tap-dot. `MaskEditorPathBrushTest` covers corner-by-corner drawing (follow-the-finger corner, sharp corners, closing on
the first corner, 3-corner minimum, undo corner, cancel), desktop's combine defaults (first child plain, later ones
UNION, brushes SUM), touch priority (selected corner's handles, corners, feather dot, segments; sharp corners have no
handles), corner drag/handle drag (LINKED keeps angle and length ratio)/per-corner feather/segment drag, smooth↔sharp
and reset curve, double-tap delete (paths keep 3 corners, brushes 2 nodes; the caller asks about the whole form),
double-tap insert (`PointDoubleTap`; border = neighbours' mean; on a brush segment a node interpolated like brush.c, the stroke's drag
still moving the form), brush strokes (simplification, size/hardness/opacity, pressure, dot,
cancel) and the editor's undo/redo (one step per change, blend restored, redo cleared). `MaskGeometryTest` checks
path.c's per-corner feather outline (outer side only, smoothstep between corners, none below 3 corners) and brush.c's
stroke ribbon; `BrushSettingsTest` the pressure/smoothing preferences. Full JVM run: **1013 tests**, 0 failures besides
the timing-flaky `DarkroomViewModelDeleteEditTest.deleteEditOfAnotherPhotoKeepsTheOpenOne` (passes alone).

Native proof: `tools\Test-HostMaskGeometry.ps1` now also draws the app's 6-corner path (one sharp corner, borders
0.003/0.006) and an L-shaped brush stroke (MaskCurves output) and checks the rendered pixels against the predicted
outline (the path's outer feather outline for precision, the curve for coverage; the brush ribbon): IMG_7894 path
100.0 % within / 86.1 % covered, brush 100.0 % / 91.1 %, IMG_8136 (lens + crop) path 97.7 % / 84.4 % (local
modules downstream of the masked exposure spill a little across the edge), the circles unchanged; all PASS
(`compatibility\local\host-mask-geometry\20261125T113515437Z`). The canvas gestures, bars and loupe are Compose UI;
their decisions live in `MaskEditor`/`MaskCurves`. On the Fairphone 6, `tools\Test-AndroidMasks.ps1 -Shape path` and
`-Shape brush` (new parameter; the same path/stroke through Binder + JNI, saved, reloaded, and reloaded by desktop
darktable) pass all 18 checks each (`compatibility\local\android-masks\20261125T115602664Z`, `...\20261125T120043900Z`).
The owner's hands-on check of the touch UI is open.

## Mask preview overlay (dd.37, 2026-11-15)

The mask editor's "show mask" toggle uses darktable's exact mask render, not a Kotlin rasterizer: native
`dd_host_render_mask` sets `request_mask_display = DT_DEV_PIXELPIPE_DISPLAY_MASK` on the preview pipe (drawn
shapes + parametric blendif + combine modes + blend mask blur/feathering), rendered through the shared
`render_preview_png` and returned as an RGB48 PNG; the PNG is already the yellow-composited mask view (gamma.c `_mask_display` formula, full-strength yellow) and
the app draws it as-is (`DarkroomViewModel.renderMaskOverlay`, debounced 400 ms while dragging, `EditSession.maskPreviewEdit` feeds the
in-progress editor state non-mutating). Wire level: protocol 10 carries `maskOperation`/`maskPriority` through
`RenderRequest`/`WorkRequest`/`SafRequests`; the toggle is gated on `EngineProtocol.MASK_PREVIEW_SUPPORTED`.
JVM: `EngineWorkerTest.maskPreviewRendersTheInstanceMaskThroughTheSession`,
`maskPreviewValidationAndNativeFailure`, `EditSessionMaskTest.maskPreviewEditBuildsTheWireEditWithoutApplyingIt`;
full JVM run: **770 tests, 0 failures, 9 skipped**. Native proof: `tools/Test-HostMaskPreview.ps1` +
`tools/check_mask_preview.py` — drawn masks non-trivial, parametric-only ramp ~99 % mid, repeat pixel-identical,
fail-closed rejections, inputs untouched; 32 checks PASS (`compatibility\local\host-mask-preview\20261115T100045567Z`).
Engine package `droidtable-engine-5.6.2-dd.37` (tag `droidtable-5.6.2-dd.37` at fork commit `dddf6ace04`, local; engine-only blend.c guard). The overlay drawing in the
zoomable canvas is Compose UI, checked on the phone.

Update (protocol 17, dd.46, 2026-12-04): a plain mask render is now the mask as gray, rendered in one pass on the
warm preview cache; the app tints it (`MaskOverlay.tint`, JVM `MaskOverlayTest`: mask becomes the alpha of a
yellow overlay, alpha from the red channel only) and draws it over the editor's preview. `Test-HostMaskPreview.ps1`
checks the real mask area and ramp again, plus "mask render identical on the warm cache" and "normal preview after
the mask render is unchanged" (probe: with `DD_PROBE_PREVIEW=1` the mask is rendered twice, then a normal preview).
Mask edits are mirrored into the preview develop; `Test-HostMasks.ps1` and `Test-HostRetouch.ps1` (previews after
mask edits equal desktop renders) cover that path. The bitmap glue in `renderMaskOverlay` is Android-only and
checked on the phone (`Test-AndroidMasks.ps1`).

## Retouch on the whole image (module focus, protocol 18, dd.47, 2026-12-04)

JVM: `FocusFrameTest` (the engine polygon, the unit square = nothing hidden, wrong-sized/non-finite input rejected) and
`EngineWorkerTest` (`focusIsSetAfterTheEditsOnlyWhenItChangesAndClearedByANormalPreview`,
`focusedGeometryCarriesTheFocusFrameAndOtherInfoClearsTheFocus`, `focusValidationAndNativeFailure`). Host:
`tools/Test-HostFocus.ps1` (`tools/check_focus.py`; probe `DD_PROBE_FOCUS`): cropped 8136 — larger focused pipe, frame
inside it, plain grid = focused grid through the frame, preview after clearing the focus pixel-identical, HQ render
unchanged, missing instance refused; uncropped 7894 — identical geometry and a unit-square frame. Phone:
`tools/Test-AndroidFocus.ps1` (EngineDebugActivity options `focus=` and `session`). Untested on the JVM: the editor's
bitmap/frame wiring in `DarkroomViewModel.openRetouchEditor` and the outline drawing in `RetouchScreens` (Android
Bitmap/Compose glue over the tested worker and `FocusFrame`), checked on the phone.

## Blend modes (blending box, 2026-12-04)

JVM: `BlendModesTest` (blend.h values, blend_gui.c's combo sections per colorspace — Lab, RGB display, raw, scene RGB
— the "deprecated" section for a mode the colorspace does not offer, labels, the fulcrum rule) and `MaskEditorTest`
(`blendModeOnAnUnmaskedInstanceTurnsOnUniformBlending`, `blendModeKeepsTheReverseFlagAndResetsAnUnusedFulcrum`,
`colorspaceChangeResetsTheBlendModeAndBlendEditsAreUndoable`, `blendModeOnlyEditPassesTheSessionAsABlendOnlyEdit`).
Host: `tools/Test-HostMasks.ps1` (`prepare_mask_edit.py` action `blend`): multiply, reversed subtract with a 1 EV
fulcrum and a "uniformly" multiply on an unmasked exposure (7894), lightness on a masked exposure and overlay on
unmasked Lab local contrast (8136); each save is accepted by the oracle and matches desktop's reload. Phone:
`tools/Test-AndroidMasks.ps1 -Shape blend`. The Compose blending box (dropdown sections, reverse chip, fulcrum
visibility) is UI glue over the tested `MaskEditor`/`BlendModes` logic, checked on the phone.

## Engine-driven mask-button visibility (protocol 11, 2026-11-16)

The mask button was gated on the hardcoded `Masks.BLENDING_OPERATIONS` and missing-module headers had no buttons
at all; now `dd_host_blending_operations` reports the engine's real `IOP_FLAGS_SUPPORTS_BLENDING` set per open
image, protocol 11 carries it as `EngineResult.blendingOperations` in every result, and cards plus
missing-module headers show the button exactly for that set (active instance + blend blob still required).
JVM: `EngineWorkerTest.blendingOpsAreQueriedOnOpenAndCarriedBySessionResults` (queried once per open, reused by
session info, null degrades to empty),
`DarkroomModelTest.maskGatesFollowTheEngineReportedBlendingOps` (the reported set replaces the fallback for
`maskSummary`, `openMaskEditor`, `openMaskEditorForOperation`); full JVM run: **772 tests, 0 failures, 9
skipped**. Native: probe hook `DD_PROBE_BLENDING_OPS=1` on `host_default_probe.c` wrote `blending-ops.txt` with 70
ops for the 8136 fixture (`exposure` in, `flip`/`crop`/`temperature` out — they have no mask in darktable);
`tools/Test-HostMaskPreview.ps1` rerun after the native change: 44/44 PASS
(`compatibility\local\host-mask-preview61116T075059732Z`). APK check: `libdroidtable_host.so` /
`libdroidtable_jni.so` in `app-debug.apk` export `dd_host_blending_operations`.

## Denoise (profiled), all controls including the wavelet curves (dd.40, 2026-11-18; phase 2 done 2026-11-19)

JVM: `DenoiseprofileTest` (6: editable operation, v12/416-byte layout verified against the decoded
`docs/IMG_8136.CR2.xmp` item, desktop defaults, the mode combobox in darktable's enum declaration order, the
mode-dependent widget visibility of `gui_update`, the RGB scene/display default blend as desktop writes it, and a
validator-accepted new-instance save), `DenoiseEditorTest` (7: x[6][7]/y[6][7] offsets 60/228, channel tabs per color
mode, the gaussian brush of `dt_iop_denoiseprofile_get_params`, double-tap reset, the Catmull-Rom lut of
`catmull_rom_*`/`CurveDataSample` including the [0,1] clamp, wavelet-mode-only editor opening and panel flag, and a
validator-accepted whole-params curve edit) and
`EngineWorkerTest.acceptsDenoiseprofileForPreviewAndSidecarWriting`; 827 tests, 0 failures at dd.40 (the phase-2
tests add 7 more). The card mirrors desktop darktable 5.6.2's `denoiseprofile` GUI (mode combobox with all five
modes, strength, overshooting in the auto modes, shadows/bias in the manual modes, patch size/search
radius/scattering in manual non-local means, central pixel weight in both nlmeans modes, wavelet color mode in both
wavelet modes, the four toggles); the noise profile autodetects from the EXIF (a[0] = -1), so no profile combobox.
The "Edit denoise" full-screen editor (`DenoiseScreens.kt`, logic in `DenoiseEditor`) covers the wavelet curve arrays
x/y (offsets 60..395) in the wavelet modes, like desktop's graph: all six channel curves overlaid (selected opaque),
channel tabs all/R/G/B or Y0/U0V0, gaussian brush drag with adjustable radius, double-tap reset, Catmull-Rom curve.
The edit lands as one whole-params edit (`EditSession.setParams`), so the engine needs no change beyond dd.40.

Native proof (dd.40 adapter): `tools\Test-HostDenoiseprofile.ps1` starts from the introspected defaults and edits
strength, non-local-means mode with patch size/search radius/scattering, shadows/bias and the toggles step by step
per fixture, single-threaded (denoiseprofile output depends on the thread count — see the comparison-policy note on
IMG_8136); each candidate passes the XMP oracle, each incremental preview changes and is pixel-identical to desktop
darktable-cli reloading the sidecar, and the HQ render too; the probe reports capability bit 28. Run:
`compatibility\local\host-denoiseprofile\20261118T185002421Z`. Engine package dd.40 (`droidtable-engine-5.6.2-dd.40-arm64-v8a.zip`),
tag `droidtable-5.6.2-dd.40` at the same fork commit `dddf6ace04`, release
https://github.com/droidtable/darktable/releases/tag/droidtable-5.6.2-dd.40 (zip sha256
`50c3c4f80114e86194df356bc8e44e4bb3b4a41a9dc873386b9f7b79a1a16b5e`). Phone check: PASS — `droidtable.app`
(renamed package) installed on the Fairphone 6 (22034854) at 2026-11-18 20:36 UTC; app-path render of
canon-cr2-sample1 preview via `EngineDebugActivity` within tolerance
(`compatibility/local/android-app/20261118T193723651Z`).

## External raster masks (rasterfile + raster-mask blend, 2026-11-19)

JVM: `RasterfileTest` (4: v1/4100-byte layout with mode@0, path[2048]@4, file[2052]@2052 and default mode 7; the
"External raster masks" card edit accepted by the validator; mask-editor raster semantics — mask_mode 9, source
char[20]@388/instance@408/id@412/invert@416, BLEND_RASTER_ID 0 vs INVALID_MASKID -1, blend-only raster edits with no
drawn forms; `rasterSources` ordering by pipe position over WRITE_RASTER modules). Native proof (host adapter,
capability bit 29): `tools\Test-HostRasterfile.ps1` per fixture applies a rasterfile edit (generated PFM via
`tools/write_raster_pfm.py`, mode 7, path+file pointing at it) and a raster-mask blend edit on an exposure instance
(mask_mode ENABLED|RASTER, source "rasterfile", instance 0, id 0, +1 EV): the rasterfile row appends without
changing pixels (passthrough), the blend edit changes exactly the masked region, each candidate passes the XMP
oracle, previews and the HQ render are pixel-identical to desktop darktable-cli reloads, the repeat is unchanged,
the RAW and opened sidecar stay untouched, and the rejections fail closed (short params blob, short blend blob, mask
edit on non-blending `flip`). Run: `compatibility\local\host-rasterfile\20261119T161213108Z` — all checks PASS on
canon-cr2-sample1, canon-cr2-masks-7894 and canon-cr2-masks-8136.

## Graduated density (graduatednd, 2026-11-19)

JVM: `GraduatedndTest` (5: v1/24-byte layout with the six floats at 0/4/8/12/16/20 and the introspection ranges,
defaults density 1 / offset 50, the RGB default blend, the card's six sliders and a validator-accepted
new-instance save; the line conversion `GraduatedndGeometry` — paramsToLine/lineToParams round-trips on square and
4000x3000 inputs, desktop's `_set_grad_from_points` cross-checks, offset clamping; line-mode mask editor: the line
seeded from params as one gradient form, a new drag replaces it, accept converts it to the rotation/offset params
with no blend mask, validator-accepted). The line is positioned in the reused mask views: the card's mask button
opens the full-screen mask editor in line mode, where the line is one gradient form (draw/move/rotate); the check
button stores its position as the module's `rotation`/`offset` params. Native proof (host adapter, capability bit
30): `tools\Test-HostGraduatednd.ps1` per fixture edits the params step by step (ND8-soft tinted line, then the
line moved); each candidate passes the XMP oracle, each incremental preview changes and is pixel-identical to
desktop darktable-cli reloading it, the HQ render too, the repeat is unchanged, the RAW/sidecar stay untouched, and
a short params blob is rejected. Run: `compatibility\local\host-graduatednd\20261119T203859244Z` — all checks PASS
on canon-cr2-sample1, canon-cr2-masks-7894 and canon-cr2-masks-8136.

## Graduated density editor and module frame (protocol 12, dd.43, 2026-11-20)

The line mode of the mask editor above is replaced by the "Edit graduated density" view (single-line `MaskEditor` in
the module's own frame); the card's mask button is a normal mask editor again. JVM: `GraduatedndTest` (7: layout and
defaults; the card shows desktop's five sliders, offset hidden but editable; hue/saturation tracks against
graduatednd.c's stops and darktable's `hsl2rgb`; `GraduatedndGeometry` against process()'s formula on 1:1, 4:3 and
2:3 frames — the anchor on L = 0, the dashed ramp edges on L * fh = -+0.5, the rising side dense, params round trip,
the nearest-point anchor off the image, hardness/offset clamping; `GraduatedndEditor`: seed without change, no
curvature handle, rotation keeps the hardness, an edge drag sets it and clamps at 0 %, a new line replaces the old
one straight, accept writes rotation/offset/hardness without a blend mask and validates; an unchanged line adds no
edit; the mask button's editor saves a real drawn mask; the preview toggle's edits carry the drawn line and the
pending density while the session stays byte-identical, and an absent module is switched on only in the preview). `MaskEditorTest` and `MaskGeometryTest`: the gradient mask's
ramp edges are the two dashed border lines (gradient.c `_gradient_get_pts_border`), either edge grabs and sets the
compression, the line itself moves the form. `EngineWorkerTest`: the module-frame geometry request applies the edits
first and calls `moduleGeometry`, and invalid requests (no grid, empty operation, negative priority) and native
failures are rejected. Native proof: `tools\Test-HostGraduatedndGeometry.ps1` — run
`compatibility\local\host-graduatednd-geometry\20261120T090549524Z`, all PASS on the three fixtures, each plain, with a
crop and with a crop plus a 90 degree orientation (see native-engine.md); on the phone `tools\Test-AndroidMasks.ps1`
job 7 checks the module geometry through Binder + JNI (`compatibility\local\android-masks\20261120T095944867Z`, all
PASS). The view's Compose drawing and gestures are UI glue (no JVM test); they are checked on the phone.

## Lighttable copy/paste edit, one photo to one photo (issue #7, 2026-12-30)

`PasteHistoryTest` (7 JVM cases): `SidecarModules.pasteHistory` OVERWRITE replaces the destination history with the
source's (renumbered from 0, `masks_history` remapped, `iop_order_list` follows the source when it has a custom
order, `history_current_hash` recomputed); APPEND keeps destination-only instances, the source's last instance per
module wins, and appends source-only ones; the validator accepts a recomputed paste and rejects a tampered one
(`UNAPPROVED_CHANGE`); empty source yields null. Full JVM run: **1308 tests, 0 failures, 9 skipped**.

Host proof `tools/Test-HostPasteHistory.ps1` (fixture canon-cr2-sample1, runs in `compatibility\local\host-paste-history\<ts>`):
the transform runs on the JVM via the `:app:runPasteHistoryHost` Gradle task; OVERWRITE onto an edited sidecar and
onto the engine's default sidecar is semantically equal to the source history (XMP oracle after normalizing
timestamps and cache hashes) and desktop darktable-cli renders both **pixel-identical** to the source sidecar on
the same RAW; APPEND keeps every source item byte-equal, merges the dest-only bilat instance in, and renders
differently from both the source-only and dest-only renders (darktable loads the app-written XMP).

Phone `tools/Test-AndroidPaste.ps1` (Fairphone 6, all 9 checks PASS in `compatibility\local\android-paste\20261230T174235421Z`):
long-press menu "Copy edit" (message "Edit copied from …", "Paste edit" disabled before the copy) / "Paste edit" with
the Overwrite/Append dialog; both modes verified on the pulled sidecar with the XMP oracle (append merges the source
history in, overwrite equals it); "Edit pasted onto …" shown; no FATAL EXCEPTION; both sidecars restored afterwards.
Known limit: copying a photo open in the Darkroom is refused ("close first"); multi-image paste remains open issue #7
scope.

## Bloom (2026-12-30)

`BloomTest` pins the bloom v1 layout against darktable 5.6.2's `bloom.c` (12 bytes: size/threshold/strength, floats
0..100, modversion 1), the defaults 20/90/25, the Lab blend colorspace (2, both workflows — bloom is not an RGB
blend module), `EDITABLE_OPERATIONS`/`BLENDING_OPERATIONS` membership, and its pipeline position (legacy: between
colorbalancergb and nlmeans; v3.0/v5.0: between bilat and grain, per `iop_order.c`).

Host proof `tools/Test-HostBloom.ps1` (all three fixtures, `compatibility\local\host-bloom\20261230T220432556Z`, all
13 checks PASS each): the three sliders edited step by step in one native session; each candidate sidecar equals the
opened one plus exactly the requested bloom edits (XMP oracle, first edit switches the module on as "new",
modversion 1); every incremental preview changes pixels and is pixel-identical to desktop darktable-cli reloading
the candidate; the unchanged repeat and the final HQ render check out; the RAW and the fixture XMP are untouched.
The probe reports the bloom capability bit (`DD_EDIT_CAPABILITY_EXT_BLOOM`, 1<<9). Note: the pinned phone engine dd.56
predates the allowlist entry, so on-device bloom edits are refused until the next engine package is built — same
transitional state as rgb curve/levels on dd.56.

## Device test runtime, findings and limitations (2026-12-02)

Measured on the Fairphone 6 with the 2026-12-01/02 build (free pan + M4 parametric UI
included), all 16 `tools/Test-Android*.ps1` suites sequentially, plus the host suites:

| Part | Time |
| --- | --- |
| build + install + `testDebugUnitTest` (1052 tests) | ~5 min |
| 16 phone suites, healthy full pass | ~50-55 min (app 14.8, engine 6.3, masks 4 x ~4-5, compress-history 5.7, duplicate/resilience/death 2.4-3.4 each, edit/edit-failures/backlight/display-filter/toolchain <= 1.4 each, no-sidecar ~5-6) |
| host suites when native code changes (`Test-HostMasks` ~25 min, `Test-HostNoSidecar` ~5 min) | ~30 min |

Findings:

- The cost is structural, not one slow test: every suite pays a fresh engine process
  (JNI load, 93 modules, RAW decode) and every job renders real RAWs on the phone CPU;
  several suites additionally render the same file with desktop darktable-cli for the
  pixel cross-check. Suites share one phone and one engine process, so they cannot run
  in parallel on a single device.
- Failures used to cost the whole `-TimeoutMinutes` because the polling loops only
  watched the E2E done marker. Since commit a1b740f the loops also dump `AndroidRuntime:E`
  and break on a droidtable FATAL via `tools/PhoneE2E.ps1` `Test-AppCrash`; a deliberately
  crashing job is detected in ~3 s (verified 2026-12-02). `Test-AndroidDeath` is
  unaffected (kill -9 logs no FATAL).
- All suite render dimensions now default to 512 px (smoke); full-size verification
  remains available (`-MaxDimension 0`, `Test-AndroidApp -Modes full`).
- The phone occasionally drops to `unauthorized` after long runs (re-accept the USB
  debugging prompt); battery/thermal were not a factor (84 %, 35.6 C during a timeout).

Limitations:

- `Test-AndroidNoSidecar`: all device checks pass, but the host-oracle check
  (`createdSidecarIsDesktopDefaultPlusOneEdit`) fails on a byte-strict comparison because
  the engine's default channelmixerrgb params differ from the desktop reference by 1 ulp
  (0x3ec4498e vs 0x3ec44990) - the known ARM/x86 libm class; the pixel-level
  desktop-vs-phone check passes within tolerance. The desktop reference must be the
  512 px smoke render (`Test-HostNoSidecar -Dimension 512`; the suite picks the newest
  `host-no-sidecar` run, so an older full-size run makes the size check fail with
  "Comparison requires equally sized 16-bit RGB images"). The suite also crashed on its first
  real run because its shell-made `nosc/` dir was not app-traversable (fixed in f0c968e,
  chmod 2777 so app-created sidecars are pullable too).
- No Compose UI tests; the UI suites (backlight, display-filter, duplicate) drive the
  real app via `am`/`input` and take ~1-3 min each.
- One device only (Fairphone 6); no emulator coverage in the suites.
