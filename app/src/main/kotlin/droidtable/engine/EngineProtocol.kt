// SPDX-License-Identifier: GPL-3.0-or-later
package droidtable.engine

object EngineProtocol {
    /**
     * 2 adds module edits to renders (RenderRequest.edits) and the sidecar write
     * (IEngineService.writeSidecar). 3 adds the image export (IEngineService.exportImage, EngineResult.outputName).
     * 4 adds darktable's workflow preference to every request (`workflow`).
     * 5 adds session info (IEngineService.sessionInfo, EngineResult.lensFound/lensParams) for the lens
     * correction defaults of the open image.
     * 6 adds the pick target to session info (InfoRequest.pickTarget) and renames the pick result
     * (EngineResult.autoValue), so a pick box can also measure the color balance rgb mask fulcrums.
     * 7 adds the instance label to module edits (EngineEdit.name / SidecarEdit.name), so the darkroom
     * can rename a module instance like darktable does.
     * 8 adds blend params and drawn mask forms to module edits (EngineEdit.blend / EngineEdit.masks,
     * SidecarEdit.blend / SidecarEdit.masks), so the darkroom can draw masks like darktable does.
     * 9 adds the drawn-mask geometry to session info (InfoRequest.maskGeometryGrid + InfoRequest.edits,
     * EngineResult.maskGeometry, dd_host_mask_geometry), so the mask editor draws stored forms where
     * darktable does (through rawprepare's sensor crop, lens, rotation, orientation, canvas and crop).
     * 10 adds the exact mask preview to preview renders (RenderRequest.maskOperation / maskPriority,
     * dd_host_render_mask): the module's mask — drawn forms, parametric blendif, combine modes, opacity and
     * mask blur/feathering — rendered by darktable itself as the preview PNG, for the mask editor's overlay.
     * 11 adds the open image's blending-capable module operations to every result (dd_host_blending_operations,
     * EngineResult.blendingOperations): the engine's real IOP_FLAGS_SUPPORTS_BLENDING set decides which module
     * rows show the mask button, so modules darktable can mask get the button here too.
     * 12 adds the module-frame geometry to session info (InfoRequest.geometryOperation / geometryPriority,
     * dd_host_module_geometry): the grid map in one instance's own buffer, for modules that position a shape in
     * their params (graduatednd's line, desktop's _set_grad_from_points frame).
     * 13 allows a sidecar write with an empty edit list: the engine re-serializes the passed sidecar as-is
     * (dd_host_write_sidecar needs no edit), which is how a baseline-only change is published — a rewound or
     * compressed history step saved without pending edits.
     * 14 adds AgX's pickers and its "read exposure" button to session info: the pick targets [PICK_AGX_MIN],
     * [PICK_AGX_MAX] and [PICK_AGX_LUMINANCE] (dd_host_agx_pick at the agx instance InfoRequest.pickPriority)
     * and [PICK_EFFECTIVE_EXPOSURE] (dd_host_effective_exposure, no pick box), all delivered as EngineResult.autoValue.
     * 15 adds filmic rgb: module defaults for the open image (InfoRequest.defaultsOperation, dd_host_module_defaults,
     * EngineResult.moduleDefaults), picker statistics at any module's input (pick target [PICK_STATS] with
     * InfoRequest.pickOperation/pickPriority, dd_host_pick_stats, EngineResult.pickStats) and the highlight
     * reconstruction mask preview (RenderRequest.highlightMask, dd_host_render_filmic_mask).
     * 16 adds the blendif channel view to mask previews (RenderRequest.maskDisplay, dd_host_render_mask's new
     * maskdisplay parameter): DISPLAY_CHANNEL|channel bits render the channel in false color through gamma.c,
     * like desktop's 'c' over a blendif slider.
     * 17 makes the plain mask preview (maskDisplay 0) the mask itself as a gray PNG instead of a composite: the app
     * tints it yellow over the preview it already shows (MaskOverlay), so the photo under the overlay never changes.
     * The engine renders it in one pass up to the module and keeps the preview pipe and its upstream cache.
     * 18 adds the module in focus to preview renders and to the mask geometry (RenderRequest/InfoRequest.focusOperation +
     * focusPriority, dd_host_set_focus) — desktop's dev->gui_module, whose operation_tags_filter() hides later
     * modules: the retouch editor sees and maps the whole image without crop/framing — and the crop frame drawn over it
     * (EngineResult.focusFrame, dd_host_focus_frame).
     * 19 adds the zoomed view (RenderRequest.regionRect + regionWidth, dd_host_render_region): a preview render of only
     * the visible rectangle at screen resolution (at most 1:1), on a second cached engine pipe beside the preview's,
     * like desktop's full pipe; EngineResult.regionRect is the rectangle the PNG shows.
     * 20 adds retouch's "display wavelet scale" (RenderRequest.retouchScale, dd_host_render_retouch_scale, engine dd.52
     * with a retouch.c engine guard): the current scale with its preview levels or desktop's auto levels;
     * EngineResult.retouchLevels returns the levels used. A normal preview render also returns the processed image's
     * 1:1 size (EngineResult.fullSize, dd_host_preview_full_size) for the zoom limit and double-tap 100 %.
     * 21 adds the instance of module defaults (InfoRequest.defaultsPriority, dd_host_module_defaults' priority): a new
     * instance gets the defaults desktop's "new instance" computes (exposure: 0 EV instead of the first instance's +0.7).
     * 22 adds the image file's own preview (RenderRequest.embeddedPreview, dd_host_embedded_preview, issue #5): exiv2's
     * largest embedded JPEG as darktable's lighttable takes it, also for CR3, with the EXIF orientation in autoValue.
     * 23 adds the always-on RAW modules (rawprepare, demosaic, colorin, colorout) as editable, and what their GUIs show
     * for the open image (InfoRequest.imageOptions, dd_host_image_options, EngineResult.imageOptions).
     * 24 adds rgb curve and rgb levels (editable) and extends the [PICK_STATS] answer to [PICK_STATS_COUNT] values: the
     * luminance of the box minimum and maximum (rgb curve's "create curve" picker) and the box's per-pixel channel and RGB
     * norm extremes without denoising (rgb levels' "auto" levels, rgblevels.c _auto_levels).
     * 25 adds rotate and perspective's desktop structure space: the instance's input as desktop's line detection sees it
     * (RenderRequest.ashiftInput, dd_host_ashift_input: the preview pipe's linear buffer written to the output,
     * EngineResult.ashiftInput its size) and the map between input fractions and the params' saved lines
     * (InfoRequest.ashiftPoints/ashiftDirection, dd_host_ashift_points, EngineResult.ashiftPoints).
     * Client and engine ship in one APK, so no negotiation is needed.
     */
    const val VERSION = 25

    /**
     * Whether the engine of this APK can apply mask edits (protocol 8, dd_host_set_module_mask, the
     * DD_EDIT_CAPABILITY_MASKS bit in its history report). Client and engine ship in one APK and the
     * pin moves with the protocol, so the version is the runtime guard; a mixed state degrades to
     * read-only masks instead of failing.
     */
    const val MASKS_SUPPORTED = VERSION >= 8

    /**
     * Whether the engine of this APK can render a module's mask as the preview PNG (protocol 10,
     * dd_host_render_mask), for the mask editor's "show mask" overlay.
     */
    const val MASK_PREVIEW_SUPPORTED = VERSION >= 10

    /**
     * Whether the engine of this APK takes a display-mode parameter in mask previews (protocol 16,
     * RenderRequest.maskDisplay, dd_host_render_mask's maskdisplay): the blendif channel view.
     */
    const val MASK_DISPLAY_SUPPORTED = VERSION >= 16

    /**
     * Whether the engine of this APK reports the blending-capable operations (protocol 11,
     * dd_host_blending_operations, EngineResult.blendingOperations), which drive the mask button
     * on module rows.
     */
    const val BLENDING_OPS_SUPPORTED = VERSION >= 11

    /**
     * Values of InfoRequest.pickTarget: the parameter a pick box is measured for. `exposure` is the
     * exposure EV (dd_host_exposure_auto, target lightness InfoRequest.targetLightness); the two
     * color balance rgb mask fulcrums are dd_host_color_balance_auto (white fulcrum EV, contrast
     * gray fulcrum 0..1). The field ids match ModuleLayouts so the value applies through the normal
     * edit path.
     */
    const val PICK_EXPOSURE = "exposure"
    const val PICK_CB_WHITE_FULCRUM = "cbWhiteFulcrum"
    const val PICK_CB_GRAY_FULCRUM = "cbGrayFulcrum"
    /** The color harmonizer's hue fields (dd_host_hue_auto): the value is a UCS hue fraction, shown as RYB degrees. */
    val PICK_CH_HUE = setOf("chAnchor", "chCustomHue0", "chCustomHue1", "chCustomHue2", "chCustomHue3")
    /**
     * AgX's picker statistics at the agx instance's input (dd_host_agx_pick, protocol 14): the smallest channel of
     * the denoised box minimum, the largest channel of its maximum, and the box mean's work-profile luminance. The
     * app turns them into params like agx.c (AgxMath); they are not field ids.
     */
    const val PICK_AGX_MIN = "agxPickMin"
    const val PICK_AGX_MAX = "agxPickMax"
    const val PICK_AGX_LUMINANCE = "agxPickLuminance"
    val PICK_AGX = setOf(PICK_AGX_MIN, PICK_AGX_MAX, PICK_AGX_LUMINANCE)
    /** AgX's "read exposure": the preferred exposure instance's effective EV (dd_host_effective_exposure); no pick box. */
    const val PICK_EFFECTIVE_EXPOSURE = "effectiveExposure"
    /** Picker statistics at InfoRequest.pickOperation's input (dd_host_pick_stats, protocol 15), as EngineResult.pickStats. */
    const val PICK_STATS = "pickStats"
    /**
     * The number of values of a [PICK_STATS] answer (DD_PICK_STATS_COUNT): mean R, G, B (0..2), min (3..5), max (6..8)
     * of the denoised box, the mean's work-profile luminance (9), the luminance of the min (10) and max (11) vectors,
     * the per-pixel channel minimum (12..14, only values >= 0; FLT_MAX when none) and maximum (15..17; -FLT_MAX when
     * none) of the box without denoising, and the per-pixel minimum/maximum of every RGB norm (dt_rgb_norm luminance,
     * max, average, sum, norm, power: 18 + 2 * (norm - 1) and the next index; only values >= 0).
     */
    const val PICK_STATS_COUNT = 30
    val PICK_TARGETS = setOf(PICK_EXPOSURE, PICK_CB_WHITE_FULCRUM, PICK_CB_GRAY_FULCRUM) + PICK_CH_HUE + PICK_AGX +
        PICK_EFFECTIVE_EXPOSURE + PICK_STATS
    const val MAX_DIMENSION = 32768
    /** The largest side of a zoomed-view render (DD_REGION_MAX_SIDE in droidtable_host.h). */
    const val MAX_REGION_SIDE = 4096

    /** Protocol 25: dd_host_ashift_points' directions and limit (droidtable_host.h). */
    const val ASHIFT_TO_PARAMS = 0
    const val ASHIFT_FROM_PARAMS = 1
    const val ASHIFT_POINTS_MAX = 100

    /** Grid sizes the engine accepts for the mask geometry (DD_MASK_GRID_MIN..MAX in droidtable_host.h). */
    val MASK_GEOMETRY_GRIDS = 2..129
    /** The grid the mask editor asks for: 65 x 65 samples each way, about 34 KB over Binder. */
    const val MASK_GEOMETRY_GRID = 65

    /**
     * Edits per request: one per edited module instance (white balance, highlight reconstruction, exposure, color calibration, local contrast,
     * color balance rgb, rotate and perspective, orientation, crop, sharpen, lens correction, vignette, tone equalizer, framing, denoise (profiled),
     * external raster masks, graduated density, AgX, filmic rgb, contrast equalizer, diffuse or sharpen, raw black/white
     * point, demosaic, input and output color profile, rgb curve, rgb levels, bloom of the darkroom), each appending one history item. The native writer and [SidecarValidator] are proven
     * for distinct instances in one save; two edits of the same instance are not allowed (darktable would merge them
     * into one item).
     */
    const val MAX_EDITS = 42
    /** Retouch v3 params are 13260 bytes (rt_forms[300] x 44 + scalars), so the wire cap is 16 KiB. */
    const val MAX_PARAMS_BYTES = 16384
    /**
     * Mask form TLV per edit (Masks.MAX_TLV_BYTES is 1 MiB, but one Binder transaction carries all edits
     * of a request, so each edit's blob gets a quarter of the ~1 MiB transaction budget).
     */
    const val MAX_MASK_BYTES = 262144
    val EDITABLE_OPERATIONS =
        setOf("exposure", "bilat", "sharpen", "temperature", "channelmixerrgb", "colorbalancergb", "flip", "crop",
            "highlights", "ashift", "lens", "vignette", "toneequal", "sigmoid", "primaries", "colorequal", "nlmeans",
            "hazeremoval", "hotpixels", "cacorrect", "cacorrectrgb", "grain", "censorize", "blurs", "enlargecanvas",
            "borders", "colorharmonizer", "retouch", "denoiseprofile", "rasterfile", "graduatednd", "agx", "filmicrgb",
            "atrous", "diffuse", "rawprepare", "demosaic", "colorin", "colorout", "rgbcurve", "rgblevels", "bloom")
    val REQUEST_ID = Regex("[A-Za-z0-9_-]{1,64}")
    val EXTENSION = Regex("[A-Za-z0-9]{1,8}")

    /**
     * Values of darktable's `plugins/darkroom/workflow` preference (darktableconfig.xml.in), which the host accepts
     * (dd_host_set_workflow). It picks the default module order and the modules auto-applied to a new image.
     */
    val WORKFLOWS = listOf(
        "scene-referred (sigmoid)", "scene-referred (filmic)", "scene-referred (AgX)", "display-referred (legacy)", "none",
    )
    /** darktable's default. */
    const val DEFAULT_WORKFLOW = "scene-referred (sigmoid)"

    /** darktable format module names the engine exports to; the host allowlists their settings (droidtable_host.c). */
    val EXPORT_FORMATS = setOf("jpeg", "png", "tiff", "pdf", "ppm", "pfm")
    const val MAX_EXPORT_SETTINGS = 16
    const val MAX_EXPORT_TEXT = 128
    const val MAX_EXPORT_PATTERN = 1024
    /** The host's limit: 32768 pixels, times 100 for darktable's upscale-with-one-free-side rule. */
    const val MAX_EXPORT_DIMENSION = 32768 * 100
}

/** Values of EngineResult.outcome. */
object EngineOutcome {
    const val SUCCESS = "success"
    /** A sidecar write was requested but the edit equals the opened params; nothing was written. */
    const val NO_CHANGES = "no-changes"
    /** The engine rejected or failed the request (unsupported history, decoder error, ...). */
    const val NATIVE_ERROR = "native-error"
    /** The engine files are missing or damaged; the message says how to fix it. */
    const val STARTUP_ERROR = "startup-error"
    const val INVALID_REQUEST = "invalid-request"
    /** Staging the inputs or delivering the output failed. */
    const val IO_ERROR = "io-error"
    /** The engine could not initialize and is restarting; retry. */
    const val ENGINE_UNUSABLE = "engine-unusable"
    /** Client side only: the request exceeded its time limit; the engine process was ended. */
    const val TIMEOUT = "timeout"
    /** Client side only: the engine process died while the request was active. */
    const val WORKER_DIED = "worker-died"
    /** Client side only: the caller cancelled the request; the engine process was ended. */
    const val CANCELLED = "cancelled"
    /** Client side only: the phone has too little free memory for a decode; nothing was sent to the engine. */
    const val LOW_MEMORY = "low-memory"
    /** Client side only: the engine service could not be bound. */
    const val UNAVAILABLE = "unavailable"

    /**
     * The failure text to show: "<outcome>: <message>", or just the message when it is already written for the user
     * (a sidecar from a newer or older darktable, [droidtable.storage.SidecarVersions]).
     */
    fun text(outcome: String?, message: String?): String =
        if (outcome == NATIVE_ERROR && droidtable.storage.SidecarVersions.isExplanation(message)) message.orEmpty()
        else "$outcome: $message"
}
