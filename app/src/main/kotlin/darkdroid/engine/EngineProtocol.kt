// SPDX-License-Identifier: GPL-3.0-or-later
package darkdroid.engine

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
     * Client and engine ship in one APK, so no negotiation is needed.
     */
    const val VERSION = 7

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
    val PICK_TARGETS = setOf(PICK_EXPOSURE, PICK_CB_WHITE_FULCRUM, PICK_CB_GRAY_FULCRUM) + PICK_CH_HUE
    const val MAX_DIMENSION = 32768

    /**
     * Edits per request: one per edited module instance (white balance, highlight reconstruction, exposure, color calibration, local contrast,
     * color balance rgb, rotate and perspective, orientation, crop, sharpen, lens correction, vignette, tone equalizer of the darkroom), each appending one history item. The native writer and [SidecarValidator] are proven
     * for distinct instances in one save; two edits of the same instance are not allowed (darktable would merge them
     * into one item).
     */
    const val MAX_EDITS = 26
    const val MAX_PARAMS_BYTES = 4096
    val EDITABLE_OPERATIONS =
        setOf("exposure", "bilat", "sharpen", "temperature", "channelmixerrgb", "colorbalancergb", "flip", "crop",
            "highlights", "ashift", "lens", "vignette", "toneequal", "sigmoid", "primaries", "colorequal", "nlmeans",
            "hazeremoval", "hotpixels", "cacorrect", "cacorrectrgb", "grain", "censorize", "blurs", "enlargecanvas",
            "colorharmonizer")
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

    /** darktable format module names the engine exports to; the host allowlists their settings (darkdroid_host.c). */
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
    /** Client side only: the engine service could not be bound. */
    const val UNAVAILABLE = "unavailable"
}
