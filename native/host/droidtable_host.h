// SPDX-License-Identifier: GPL-3.0-or-later
#ifndef DROIDTABLE_HOST_H
#define DROIDTABLE_HOST_H

#include <stdint.h>

#ifdef _WIN32
#ifdef DROIDTABLE_HOST_BUILD
#define DD_API __declspec(dllexport)
#else
#define DD_API __declspec(dllimport)
#endif
#else
#define DD_API __attribute__((visibility("default")))
#endif

#ifdef __cplusplus
extern "C" {
#endif

typedef enum dd_status
{
  DD_OK = 0,
  DD_INVALID_ARGUMENT,
  DD_INVALID_STATE,
  DD_IO_ERROR,
  DD_INITIALIZATION_FAILED,
  DD_INVALID_SIDECAR,
  DD_MISSING_MODULE,
  DD_UNSUPPORTED_MODULE_VERSION,
  DD_UNSUPPORTED_BLEND_VERSION,
  DD_UNSUPPORTED_HISTORY,
  DD_IMPORT_FAILED,
  DD_EXPORT_FAILED,
  DD_MISSING_RESOURCE,
  DD_DECODE_FAILED,
  DD_MEMORY_FAILED,
  DD_OUTPUT_FAILED,
  DD_UNSUPPORTED_EDIT,
  DD_NO_CHANGES
} dd_status;

typedef enum dd_stage
{
  DD_STAGE_NONE = 0,
  DD_STAGE_INITIALIZE,
  DD_STAGE_RESOURCE,
  DD_STAGE_INPUT,
  DD_STAGE_SIDECAR,
  DD_STAGE_IMPORT,
  DD_STAGE_DECODE,
  DD_STAGE_RENDER,
  DD_STAGE_OUTPUT,
  DD_STAGE_SHUTDOWN
} dd_stage;

typedef struct dd_error
{
  dd_status code;
  dd_stage stage;
  int native_code;
  char message[512];
} dd_error;

typedef struct dd_host_options
{
  const char *config_directory;
  const char *cache_directory;
  const char *temporary_directory;
  const char *resource_directory;
  const char *module_directory;
} dd_host_options;

typedef uint64_t dd_image_handle;

typedef enum dd_edit_capability
{
  DD_EDIT_CAPABILITY_EXPOSURE = 1u << 0,
  DD_EDIT_CAPABILITY_LOCAL_CONTRAST = 1u << 1,
  DD_EDIT_CAPABILITY_SHARPEN = 1u << 2,
  DD_EDIT_CAPABILITY_WHITE_BALANCE = 1u << 3,
  DD_EDIT_CAPABILITY_COLOR_CALIBRATION = 1u << 4,
  DD_EDIT_CAPABILITY_COLOR_BALANCE_RGB = 1u << 5,
  DD_EDIT_CAPABILITY_ORIENTATION = 1u << 6,
  DD_EDIT_CAPABILITY_CROP = 1u << 7,
  DD_EDIT_CAPABILITY_HIGHLIGHTS = 1u << 8,
  DD_EDIT_CAPABILITY_ASHIFT = 1u << 9,
  DD_EDIT_CAPABILITY_LENS = 1u << 10,
  DD_EDIT_CAPABILITY_VIGNETTE = 1u << 11,
  DD_EDIT_CAPABILITY_TONEEQUAL = 1u << 12,
  DD_EDIT_CAPABILITY_SIGMOID = 1u << 13,
  DD_EDIT_CAPABILITY_PRIMARIES = 1u << 14,
  DD_EDIT_CAPABILITY_NLMEANS = 1u << 15,
  DD_EDIT_CAPABILITY_HAZEREMOVAL = 1u << 16,
  DD_EDIT_CAPABILITY_HOTPIXELS = 1u << 17,
  DD_EDIT_CAPABILITY_CACORRECT = 1u << 18,
  DD_EDIT_CAPABILITY_CACORRECT_RGB = 1u << 19,
  DD_EDIT_CAPABILITY_GRAIN = 1u << 20,
  DD_EDIT_CAPABILITY_CENSORIZE = 1u << 21,
  DD_EDIT_CAPABILITY_BLURS = 1u << 22,
  DD_EDIT_CAPABILITY_ENLARGE_CANVAS = 1u << 23,
  DD_EDIT_CAPABILITY_COLOR_HARMONIZER = 1u << 24,
  DD_EDIT_CAPABILITY_COLOREQUAL = 1u << 15,
  DD_EDIT_CAPABILITY_MASKS = 1u << 25,
  DD_EDIT_CAPABILITY_BORDERS = 1u << 26,
  DD_EDIT_CAPABILITY_RETOUCH = 1u << 27,
  DD_EDIT_CAPABILITY_DENOISEPROFILE = 1u << 28,
  DD_EDIT_CAPABILITY_RASTERFILE = 1u << 29,
  DD_EDIT_CAPABILITY_GRADUATEDND = 1u << 30
} dd_edit_capability;
/* Bit 31 does not fit a C enum constant (int), so it is a macro: AgX (agx v7) edits. */
#define DD_EDIT_CAPABILITY_AGX 0x80000000u
/* The first word is full; later modules report in dd_history_report.editable_modules_ext. */
#define DD_EDIT_CAPABILITY_EXT_FILMICRGB (1u << 0)
#define DD_EDIT_CAPABILITY_EXT_ATROUS (1u << 1)
#define DD_EDIT_CAPABILITY_EXT_DIFFUSE (1u << 2)
/* the always-on modules of every RAW import (raw black/white point, demosaic, input and output color profile) */
#define DD_EDIT_CAPABILITY_EXT_RAWPREPARE (1u << 3)
#define DD_EDIT_CAPABILITY_EXT_DEMOSAIC (1u << 4)
#define DD_EDIT_CAPABILITY_EXT_COLORIN (1u << 5)
#define DD_EDIT_CAPABILITY_EXT_COLOROUT (1u << 6)
#define DD_EDIT_CAPABILITY_EXT_RGBCURVE (1u << 7)
#define DD_EDIT_CAPABILITY_EXT_RGBLEVELS (1u << 8)
#define DD_EDIT_CAPABILITY_EXT_BLOOM (1u << 9)

typedef struct dd_history_report
{
  uint32_t struct_size;
  uint32_t xmp_version;
  uint32_t history_count;
  uint32_t history_end;
  uint32_t mask_history_count;
  uint32_t iop_order_version;
  uint32_t editable_modules;
  /* DD_EDIT_CAPABILITY_EXT_* bits (filmic rgb, ...); struct_size tells whether the field exists */
  uint32_t editable_modules_ext;
} dd_history_report;

/* Lens correction defaults of the open image: what desktop darktable's lens module computes in its
 * reload_defaults — EXIF camera/lens/focal/aperture/distance/crop, the Lensfun database search for the
 * camera+lens pair, and the embedded-metadata method when the camera provides correction data.
 * found is 1 when a correction source exists (embedded metadata, or a Lensfun database match), 0 when
 * nothing was found. params holds the module's default_params at [modversion]. */
typedef struct dd_lens_defaults
{
  uint32_t struct_size;
  uint32_t found;
  uint32_t modversion;
  uint32_t params_size;
  uint8_t params[512];
} dd_lens_defaults;

/* Implemented in C++ (droidtable_lens_db.cc; Lensfun is a C++ API): 1 when the Lensfun database in
 * [db_directory] (the share/lensfun/version_1 directory) has a lens for [camera]+[lens_name] (the same
 * search lens.cc reload_defaults runs), 0 when not, -1 on error. */
int dd_lensfun_db_match(const char *db_directory, const char *camera, const char *lens_name);

/* UTF-8 absolute paths; options are copied. One initialization per process.
 * Private directories must not exist. Calls are serialized internally.
 * An initialization failure requires a new process; reinitialization is unproven. */
DD_API dd_status dd_host_initialize(const dd_host_options *options, dd_error *error);
/* darktable's "auto-apply pixel workflow defaults" preference (plugins/darkroom/workflow): one of
 * "scene-referred (sigmoid)" (darktable's default), "scene-referred (filmic)", "scene-referred (AgX)",
 * "display-referred (legacy)" or "none". It selects the default module order and the modules and presets a fresh
 * import gets, and the defaults of some modules, as changing it in darktable's preferences does. Only with no open
 * image. */
DD_API dd_status dd_host_set_workflow(const char *workflow, dd_error *error);
/* The image file's own preview, as darktable's lighttable takes it for an unaltered image (protocol 22, issue #5):
 * dt_exif_get_thumbnail's largest embedded preview (exiv2, so also CR3 and other non-TIFF containers), written to
 * [output] as the JPEG it is, and [orientation_out] the EXIF orientation (1..8) darktable reads for the image
 * (_exif_decode_exif_data's tags and order; an out-of-range value counts as 1, 0 means no tag). No image needs to be
 * open and an open one is not touched. DD_DECODE_FAILED when the file has no JPEG preview. */
DD_API dd_status dd_host_embedded_preview(const char *raw, const char *output, int32_t *orientation_out,
                                          dd_error *error);
/* One image at a time. The selected RAW and sidecar are imported into the isolated in-memory library.
 * `sidecar` may be NULL: the RAW then opens with the default history darktable creates for a fresh import
 * (default modules and auto-applied presets). That history is serialized to an engine-private file that plays the
 * role of the opened sidecar for every later check, and is removed on close. */
DD_API dd_status dd_host_open(const char *raw, const char *sidecar,
                              dd_image_handle *image, dd_error *error);
/* Report parsed history counts and the narrow edit capabilities supported by this engine build. */
DD_API dd_status dd_host_get_history_report(dd_image_handle image,
                                            dd_history_report *report,
                                            dd_error *error);

/**
 * Fills [out] (NUL-terminated, comma-separated) with the operation names of the open image's modules that
 * support blending (IOP_FLAGS_SUPPORTS_BLENDING) -- exactly the modules darktable shows a mask button for.
 * [out_size] must be at least 2048. Requires an open image.
 */
DD_API dd_status dd_host_blending_operations(dd_image_handle image, char *out, size_t out_size, dd_error *error);
/**
 * Protocol 23: what desktop darktable's GUIs of the always-on RAW modules show for the open image, as
 * "key=value" lines (NUL-terminated). Each value is computed like the module's own gui_update/gui_changed or
 * profile list does it:
 *   raw=0|1          rawprepare applies (its "raw" page; otherwise the "only works for the sensors that need it" text)
 *   demosaic=0|1     demosaic applies (otherwise "not applicable")
 *   sensor=bayer|xtrans|bayer4|mono   which demosaic method list the image gets (demosaic.c gui_changed)
 *   monochrome=0|1   rawprepare shows one black level (DT_IMAGE_MONOCHROME or DT_IMAGE_MONOCHROME_BAYER)
 *   sraw=0|1         rawprepare hides the fourth black level (DT_IMAGE_S_RAW)
 *   gainmaps=0|1     rawprepare shows "flat field correction" (embedded DNG gain maps apply to the image)
 *   input=9,10,...   colorin's image-specific input profiles (dt_colorspaces_color_profile_type_t, in its order:
 *                    embedded ICC, embedded matrix, standard, enhanced, vendor, alternate color matrix)
 *   labout=0|1       darktable's allow_lab_output: colorout also lists linear XYZ and Lab
 * [out_size] must be at least 256. Requires an open image.
 */
DD_API dd_status dd_host_image_options(dd_image_handle image, char *out, size_t out_size, dd_error *error);
/* The lens correction defaults of the open image (see dd_lens_defaults): runs the module's
 * reload_defaults, so the EXIF data and the Lensfun database search happen exactly like on the desktop.
 * For a photo without any correction source, found is 0. */
DD_API dd_status dd_host_lens_defaults(dd_image_handle image, dd_lens_defaults *out, dd_error *error);
/* The exposure (EV) that desktop darktable's exposure module computes in spot CORRECT mode for a picked
 * region: [box] is the rectangle in normalized coordinates of the displayed preview (x0, y0, x1, y1 in
 * 0..1), [target_l] the target lightness L (50 is middle grey). The region is sampled at the exposure
 * module's pipe input exactly like the desktop color picker (mean RGB over the box, converted to XYZ with
 * the pipe input profile; EV = log2(Y_target / Y_picked)), including the camera-exposure and
 * highlight-preservation bias compensations when they are switched on. */
DD_API dd_status dd_host_exposure_auto(dd_image_handle image, const double box[4], double target_l,
                                       double *ev_out, dd_error *error);
/* Fulcrum selectors for dd_host_color_balance_auto. */
#define DD_CB_FULCRUM_WHITE 0
#define DD_CB_FULCRUM_GRAY 1
/* The color balance rgb mask fulcrums of a picked region, sampled at the colorbalancergb module's pipe
 * input exactly like dd_host_exposure_auto samples for the exposure module: [box] is the rectangle in
 * normalized coordinates of the displayed preview (x0, y0, x1, y1 in 0..1). [fulcrum] selects the
 * parameter: DD_CB_FULCRUM_WHITE gives the white fulcrum in EV (log2 of the region's luminance Y at the
 * module's input, so the picked region becomes the white point 2^EV), DD_CB_FULCRUM_GRAY the contrast
 * gray fulcrum (the region's Y relative to the module's current white fulcrum, a 0..1 fraction). */
DD_API dd_status dd_host_color_balance_auto(dd_image_handle image, const double box[4], int32_t fulcrum,
                                             double *value_out, dd_error *error);
/* The color harmonizer's hue of a picked region (what its color picker would set): [box] is the rectangle in
 * normalized coordinates of the displayed preview (x0, y0, x1, y1 in 0..1), sampled at the colorharmonizer
 * module's pipe input exactly like dd_host_exposure_auto samples for the exposure module. [hue_out] receives the
 * mean region color's darktable UCS hue fraction [0,1); the app shows it as RYB wheel degrees. */
DD_API dd_status dd_host_hue_auto(dd_image_handle image, const double box[4], double *hue_out, dd_error *error);
/* Statistic selectors for dd_host_agx_pick. */
#define DD_AGX_PICK_MIN 0
#define DD_AGX_PICK_MAX 1
#define DD_AGX_PICK_LUMINANCE 2
/* What AgX's color pickers read (agx.c color_picker_apply): [box] is the rectangle in normalized coordinates of the
 * displayed preview (x0, y0, x1, y1 in 0..1), sampled at the pipe input of the agx instance [priority]
 * (multi_priority) with desktop's picker statistics (dt_color_picker_helper with DT_COLOR_PICKER_DENOISE).
 * [stat] selects the value: DD_AGX_PICK_MIN the smallest channel of the box minimum (min3(picked_color_min), the
 * black point picker), DD_AGX_PICK_MAX the largest channel of the box maximum (max3(picked_color_max), the white
 * point picker), DD_AGX_PICK_LUMINANCE the box mean's luminance with the pipe's work profile (the pivot pickers,
 * _luminance_from_profile). The app turns the value into params exactly like agx.c does. */
DD_API dd_status dd_host_agx_pick(dd_image_handle image, const double box[4], int32_t priority, int32_t stat,
                                  double *value_out, dd_error *error);
/* The exposure AgX's "read exposure" button uses (dt_dev_exposure_get_effective_exposure): the effective exposure
 * (EV, with the camera-exposure and highlight-preservation bias compensations, as exposure.c commit_params computes
 * it) of the enabled exposure instance desktop prefers (unmasked first, then the first in the pipe); 0 when no
 * exposure instance is enabled. */
DD_API dd_status dd_host_effective_exposure(dd_image_handle image, double *ev_out, dd_error *error);
/* The default params desktop gives [operation] for the open image: the module's reload_defaults with the image's
 * EXIF and the current workflow (e.g. filmic rgb's exposure-dependent scene-referred black/white and hardness), at the
 * engine's module version. [out] receives at most [out_size] bytes; [size_out] the params size, [modversion_out] the
 * module version. [priority] 0 gives the first instance's defaults; a higher one those desktop gives a new instance
 * with that multi_priority (protocol 21; e.g. exposure's +0.7 EV and compensations only belong to the first). */
DD_API dd_status dd_host_module_defaults(dd_image_handle image, const char *operation, int32_t priority, uint8_t *out,
                                         uint32_t out_size, uint32_t *size_out, uint32_t *modversion_out,
                                         dd_error *error);
/* Number of floats dd_host_pick_stats writes, and of the undenoised per-pixel extremes among them (from index 12). */
#define DD_PICK_STATS_COUNT 30
#define DD_PICK_EXTREMES_COUNT 18
/* Desktop's area color picker on the input of the module instance [operation]/[priority] (dt_color_picker_helper with
 * DT_COLOR_PICKER_DENOISE): [box] in normalized coordinates of the displayed preview (x0, y0, x1, y1 in 0..1). [out]
 * receives mean R, G, B, min R, G, B, max R, G, B (picked_color, picked_color_min, picked_color_max), the luminance
 * with the pipe work profile (dt_ioppr_get_rgb_matrix_luminance) of the mean (9), the min (10) and the max (11)
 * vectors (rgbcurve.c's "create curve" picker), then what rgblevels.c _auto_levels reads, without denoising: the box's
 * per-pixel channel minimum (12..14) and maximum (15..17) over the values >= 0, and the per-pixel minimum/maximum of every
 * RGB norm DT_RGB_NORM_LUMINANCE..DT_RGB_NORM_POWER (dt_rgb_norm with the work profile; 18 + 2 * (norm - 1) and the
 * next) over the values >= 0. Extremes without a qualifying pixel are FLT_MAX (min) and -FLT_MAX (max). */
DD_API dd_status dd_host_pick_stats(dd_image_handle image, const char *operation, int32_t priority, const double box[4],
                                    float out[DD_PICK_STATS_COUNT], dd_error *error);
/* Filmic rgb's "display highlight reconstruction mask" as a preview PNG: the pipe runs up to the filmicrgb instance
 * [priority] (it and the non-distorting modules after it disabled, so the geometry stays the preview's), and every
 * pixel shows filmic's clipped-highlights weight (filmicrgb.c mask_clipped_pixels with the instance's committed
 * threshold and feathering) as sRGB-encoded gray, like desktop's display_mask through the output profile. */
DD_API dd_status dd_host_render_filmic_mask(dd_image_handle image, int32_t priority, const char *output,
                                            uint32_t max_dimension, dd_error *error);
/* The processed image's full-resolution width and height (protocol 20) as of the last preview render: its 1:1 size,
 * which the app's zoom limit (desktop's 1600 %) and double-tap 100 % are measured against. */
DD_API dd_status dd_host_preview_full_size(dd_image_handle image, float out[2], dd_error *error);
/* Retouch's "display wavelet scale" as a preview PNG (protocol 20): the retouch instance [priority] returns its current
 * wavelet scale with its preview levels — on [auto_levels] desktop's auto levels — and the modules after it run without
 * blending, like the desktop's full pipe (retouch.c engine guard). [levels_out] receives the three levels used. */
DD_API dd_status dd_host_render_retouch_scale(dd_image_handle image, int32_t priority, int32_t auto_levels,
                                              const char *output, uint32_t max_dimension, float levels_out[3],
                                              dd_error *error);/* Grid sizes and output length of dd_host_mask_geometry. */
#define DD_MASK_GRID_MIN 2
#define DD_MASK_GRID_MAX 129
#define DD_MASK_GEOMETRY_COUNT(grid) (4u + 4u * (uint32_t)(grid) * (uint32_t)(grid))
/* The coordinate geometry of drawn masks for the open image's interactive preview (Roadmap_mask.md M3).
 * darktable stores drawn form points normalized by the pixelpipe INPUT (pipe->iwidth x iheight: the full
 * sensor before rawprepare's border crop) and draws them through every distorting module (rawprepare,
 * lens, ashift, flip, enlarge canvas, crop, ...; dt_dev_distort_transform), so this samples that map with
 * darktable's own distort_transform/distort_backtransform on the preview pipe, with the current history.
 * [out] receives DD_MASK_GEOMETRY_COUNT(grid) floats: out[0..3] = pipe input width, input height, preview
 * (processed) width, preview height in pixels; then grid*grid (x, y) pairs FORWARD: input fractions
 * (i/(grid-1), j/(grid-1)), row-major with j (y) outer, mapped to preview fractions; then grid*grid pairs
 * BACKWARD: preview fractions on the same lattice mapped to input fractions. Fractions may lie outside 0..1
 * (a point the crop removes, or the sensor border). */
DD_API dd_status dd_host_mask_geometry(dd_image_handle image, uint32_t grid, float *out, uint32_t out_count,
                                       dd_error *error);
/* The same grid map as dd_host_mask_geometry, but in the own frame of one module instance ([operation],
 * multi_priority [priority]) instead of the pipe input: out[0..1] = the instance's buffer size (piece->buf_out),
 * and the lattice is mapped through the distorting modules AFTER the instance only (distort_transform /
 * distort_backtransform DT_DEV_TRANSFORM_DIR_FORW_EXCL at its iop_order). This is the frame of modules that
 * position a shape in their own params, e.g. graduatednd's rotation/offset line (_set_grad_from_points). */
DD_API dd_status dd_host_module_geometry(dd_image_handle image, const char *operation, int32_t priority,
                                         uint32_t grid, float *out, uint32_t out_count, dd_error *error);
/* Rotate and perspective's structure on desktop (protocol 24). ashift.c keeps its lines and its line-detection buffer
 * in the PREVIEW pipe: the F mipmap (1440x900 box unless highres_preview_mip) processed whole at scale 1. These two
 * calls build that pipe for the current history (pending edits included) instead of the engine's full-size preview. */
#define DD_ASHIFT_POINTS_MAX 100
#define DD_ASHIFT_TO_PARAMS 0
#define DD_ASHIFT_FROM_PARAMS 1
/* Maps [count] (x, y) [points] in place. DD_ASHIFT_TO_PARAMS: fractions of the ashift instance's input to the
 * "original image" reference of its params' last_drawn_lines/last_quad_lines (_draw_save_lines_to_params: input
 * pixels, distort_backtransform DT_DEV_TRANSFORM_DIR_BACK_EXCL at the instance's iop_order). DD_ASHIFT_FROM_PARAMS:
 * the reverse (_draw_retrieve_lines_from_params). [dims_out] receives the instance's input buffer width and height in
 * that pipe (piece->buf_in, the pixels of ashift.c's g->lines). */
DD_API dd_status dd_host_ashift_points(dd_image_handle image, int32_t priority, int32_t direction, float *points,
                                       uint32_t count, float dims_out[2], dd_error *error);
/* Header of dd_host_ashift_input's file: "DDAI" (little-endian), version, width, height, then width*height RGBA
 * 32-bit floats, row-major. */
#define DD_ASHIFT_INPUT_MAGIC 0x49414444u
#define DD_ASHIFT_INPUT_VERSION 1u
/* Writes the ashift instance's input in that pipe to [output] — what ashift.c process() copies into g->buf for
 * "get structure" (linear camera RGB, before colorin). [info_out] receives width, height, x offset, y offset and scale
 * (desktop's buf_width, buf_height, buf_x_off, buf_y_off, buf_scale). */
DD_API dd_status dd_host_ashift_input(dd_image_handle image, int32_t priority, const char *output, float info_out[5],
                                      dd_error *error);
/* The module in focus for the interactive preview (protocol 18), desktop's dev->gui_module: while [operation]
 * (multi_priority [priority]) has the focus, the preview pipe skips the later modules whose operation_tags() meet
 * its operation_tags_filter() (imageop.c dt_iop_module_is_skipped) — e.g. retouch, ashift and liquify hide crop,
 * clipping, enlarge canvas, framing, vignette and watermark, so the whole image can be edited. This applies to
 * dd_host_render_preview, dd_host_render_mask and dd_host_mask_geometry/dd_host_module_geometry until changed;
 * exports and dd_host_render are never affected. NULL or "" clears the focus; an instance missing from the preview
 * pipe fails with DD_UNSUPPORTED_EDIT and leaves no focus. */
DD_API dd_status dd_host_set_focus(dd_image_handle image, const char *operation, int32_t priority, dd_error *error);
/* Samples per edge and output length of dd_host_focus_frame. */
#define DD_FOCUS_FRAME_EDGE 16
#define DD_FOCUS_FRAME_COUNT (2u * 4u * DD_FOCUS_FRAME_EDGE)
/* The border of the normal (unfocused) preview inside the focused preview: DD_FOCUS_FRAME_EDGE points per edge,
 * clockwise from the top left (top, right, bottom, left edge), as (x, y) fractions of the focused preview — the crop
 * frame desktop draws over the whole image while e.g. retouch has the focus (crop.c gui_post_expose, "external").
 * Without a focus that skips anything it is the unit square. */
DD_API dd_status dd_host_focus_frame(dd_image_handle image, float *out, uint32_t out_count, dd_error *error);
/* Largest side, in pixels, of a dd_host_render_region output. */
#define DD_REGION_MAX_SIDE 4096
/* Values dd_host_render_region writes: the rendered rectangle (x0, y0, x1, y1), the preview width and height. */
#define DD_REGION_RESULT_COUNT 6
/* The zoomed view (protocol 19), desktop's full pipe beside its preview pipe: renders only the rectangle [rect]
 * (x0, y0, x1, y1 as fractions of the preview dd_host_render_preview makes with [preview_max_dimension]) of the open
 * image, at the scale that makes it [target_width] pixels wide but never above 1:1, as an 8-bit RGB PNG with fast
 * compression (it only goes on screen; the preview stays RGB48).
 * A second cached pipe on the preview's develop and input renders it, so the preview's cache lines stay and both
 * recompute only from a changed module on; the module focus applies like for the preview. [out_rect] receives the
 * rectangle actually rendered (whole output pixels) in the same fractions, then the width and height of the preview
 * those fractions refer to (an edit such as crop changes it). Each output side is at most DD_REGION_MAX_SIDE. */
DD_API dd_status dd_host_render_region(dd_image_handle image, const char *output, uint32_t preview_max_dimension,
                                       const float rect[4], uint32_t target_width, float out_rect[DD_REGION_RESULT_COUNT],
                                       dd_error *error);
/* Set current native module params and append an undoable native history item.
 * Only exposure, local contrast, sharpen, white balance (temperature) and color calibration
 * (channelmixerrgb), color balance rgb (colorbalancergb), orientation (flip), crop, highlight reconstruction (highlights), rotate and perspective (ashift), lens correction (lens), vignette (vignette), tone equalizer (toneequal) and sigmoid (sigmoid) are accepted; params are opaque native bytes
 * at the current module version, and blend/mask state is preserved. A module that is not in the
 * history yet (base instance, standard module order) is switched on by its first edit with default
 * blend state. Several calls for different instances add one history item each. `primaries` (rgb primaries)
  * and `colorequal` (color equalizer) are accepted as well. */
DD_API dd_status dd_host_set_module_params(dd_image_handle image,
                                           const char *operation,
                                           int32_t instance_priority,
                                           const uint8_t *params,
                                           uint32_t params_size,
                                           const char *label,
                                           dd_error *error);
/* Like dd_host_set_module_params, and also switches the instance on (non-zero) or off (0) with the same history
 * item. Switching on a module that is disabled in the history is supported; a module that is not in the
 * history can only be switched on. [label] (may be NULL) sets the instance's multi_name like darktable's rename
 * action; an empty label clears it. Hot pixels (hotpixels), raw chromatic aberrations (cacorrect), chromatic
 * aberrations (cacorrectrgb), grain (grain), censorize (censorize), blurs (blurs), enlarge canvas
 * (enlargecanvas) and color harmonizer (colorharmonizer) are accepted as well. */
DD_API dd_status dd_host_set_module_state(dd_image_handle image,
                                          const char *operation,
                                          int32_t instance_priority,
                                          const uint8_t *params,
                                          uint32_t params_size,
                                          int32_t enabled,
                                          const char *label,
                                          dd_error *error);
/* Like dd_host_set_module_state, and additionally applies a mask edit (Roadmap_mask.md M2):
 * `blend` (may be NULL) is the instance's complete new dt_develop_blend_params_t (420 bytes,
 * DEVELOP_BLEND_VERSION 14), copied into the module before the history item is appended, so the
 * item carries it; the module must support blending. `forms_tlv` (may be NULL) is the complete
 * resulting form list in the M1 wire format (u32 version=1, u32 count, per form: i32 formid,
 * i32 type, char[128] name, i32 version, f32 source[2], i32 nb, u8 points[nb*point_struct_size]);
 * it replaces the image's current form set and is snapshotted into masks_history with the new
 * history item's num, exactly like the desktop's mask manager. forms_tlv requires blend; when
 * blend's mask_id is non-zero, the forms must contain that group form; an empty form list requires
 * mask_id 0. With forms_tlv NULL, only the blend params change and no masks_history rows are added
 * (a parametric-only edit). The module params, enabled state and label follow dd_host_set_module_state. */
DD_API dd_status dd_host_set_module_mask(dd_image_handle image,
                                         const char *operation,
                                         int32_t instance_priority,
                                         const uint8_t *params,
                                         uint32_t params_size,
                                         int32_t enabled,
                                         const char *label,
                                         const uint8_t *blend,
                                         uint32_t blend_size,
                                         const uint8_t *forms_tlv,
                                         uint32_t forms_size,
                                         dd_error *error);
/* Serialize an engine-private candidate seeded from the opened XMP snapshot.
 * Verify native history and all semantic state against the snapshot plus explicit
 * edits before delivering to a new staging path. Lossy candidates are deleted.
 * The RAW and imported sidecar paths are never valid outputs.
 * The caller still owns backups, conflict detection, and publishing to originals. */
DD_API dd_status dd_host_write_sidecar(dd_image_handle image,
                                       const char *staging_path,
                                       dd_error *error);
/* RGB48 PNG, sRGB, relative colorimetric, HQ, no upscale; 0 means full size.
 * Output must not already exist. Failed writes are staged and removed when possible.
 * Inputs must remain unchanged while open. */
DD_API dd_status dd_host_render(dd_image_handle image, const char *output,
                                uint32_t max_dimension, dd_error *error);
/* Interactive preview: the same image as darktable's non-HQ export (downscaled right after
 * demosaic; RGB48 PNG, sRGB, no upscale) from a pipe that stays alive while the image is
 * open. Its develop mirrors each accepted edit, so a render after an edit reuses the cached
 * output of the modules before the edited one. Output rules match dd_host_render. */
DD_API dd_status dd_host_render_preview(dd_image_handle image, const char *output,
                                        uint32_t max_dimension, dd_error *error);
/* Mask preview: renders the mask of the module instance (operation, multi_priority) instead of the image —
 * module->request_mask_display = DT_DEV_PIXELPIPE_DISPLAY_MASK, exactly darktable's "show mask" display, so
 * drawn forms, the parametric blendif, combine modes, opacity and mask blur/feathering are all included.
 * The mask comes out in preview (processed) pixel space as an RGB48 PNG like dd_host_render_preview; the
 * preview pipe cache is dropped afterwards. Output rules match dd_host_render_preview.
 * With [maskdisplay] != 0 the module's request_mask_display is set to those dt_dev_pixelpipe_display_mask_t
 * bits instead of DT_DEV_PIXELPIPE_DISPLAY_MASK — e.g. DISPLAY_CHANNEL|channel (blend_gui.c's 'c' over a
 * blendif slider) renders the channel in false color via gamma.c, with DISPLAY_OUTPUT for the out slider. */
DD_API dd_status dd_host_render_mask(dd_image_handle image, const char *operation, int32_t priority,
                                     const char *output, uint32_t max_dimension, uint32_t maskdisplay,
                                     dd_error *error);

typedef struct dd_export_setting
{
  const char *key;   /* relative to plugins/imageio/format/<format>/, from the per-format allowlist */
  const char *value; /* darktablerc text, printable, at most 128 bytes */
} dd_export_setting;

typedef struct dd_export_options
{
  uint32_t struct_size;
  const char *format; /* jpeg, png, tiff, pdf, ppm or pfm */
  const dd_export_setting *settings;
  uint32_t setting_count; /* at most 16 */
  uint32_t max_width, max_height; /* 0 = unlimited, as darktable's export module passes them */
  int32_t is_scaling;
  double scale_factor; /* used when is_scaling, (0, 100] */
  int32_t upscale, high_quality;
  int32_t icc_type;   /* dt_colorspaces_color_profile_type_t; -1 (NONE) = image settings */
  int32_t icc_intent; /* dt_iop_color_intent_t; 4 (LAST) = image settings */
  const char *pattern; /* darktable variable pattern, e.g. $(FILE_FOLDER)/darktable_exported/$(FILE_NAME) */
} dd_export_options;

/* Export the open image the way darktable's export module does with the disk storage: the format's settings and
 * size limit, the given size, quality and color options, default export metadata, no style. The image is written to
 * `output` (absolute, must not exist; staged and published like dd_host_render). `name` receives the file name the
 * disk storage would have written, expanded from the pattern plus the format extension, relative to the RAW's folder
 * with '/' separators; a pattern that leaves that folder is rejected. Conflict handling is the caller's. */
DD_API dd_status dd_host_export(dd_image_handle image, const char *output, const dd_export_options *options,
                                char *name, uint32_t name_size, dd_error *error);
DD_API dd_status dd_host_close(dd_image_handle image, dd_error *error);
DD_API dd_status dd_host_shutdown(dd_error *error);

#ifdef __cplusplus
}
#endif
#endif
