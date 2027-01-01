// SPDX-License-Identifier: GPL-3.0-or-later
package droidtable.engine

/**
 * Result of one JNI call. Constructed from native code; keep both constructor signatures in sync with droidtable_jni.c.
 * [outputName] is set by `export` only: the expanded file name relative to the RAW's folder.
 */
class NativeResult(
    val status: Int,
    val stage: Int,
    val nativeCode: Int,
    val message: String,
    val handle: Long,
    val outputName: String,
) {
    constructor(status: Int, stage: Int, nativeCode: Int, message: String, handle: Long) :
        this(status, stage, nativeCode, message, handle, "")

    val ok: Boolean get() = status == 0
}

/**
 * Result of a JNI call that returns one double (dd_host_exposure_auto). Constructed from native code;
 * keep the constructor signature in sync with droidtable_jni.c.
 */
class NativeValueResult(
    val status: Int,
    val stage: Int,
    val nativeCode: Int,
    val message: String,
    val value: Double,
) {
    val ok: Boolean get() = status == 0
}

/**
 * Result of the lens-defaults JNI call (dd_host_lens_defaults): the lens module's default params for the
 * open image after its EXIF + Lensfun database search, and whether any correction source was found.
 * Constructed from native code; keep the constructor signature in sync with droidtable_jni.c.
 */
class NativeLensResult(
    val status: Int,
    val stage: Int,
    val nativeCode: Int,
    val message: String,
    val found: Boolean,
    val params: ByteArray,
) {
    val ok: Boolean get() = status == 0
}

/**
 * Result of a JNI call that returns a float array (dd_host_mask_geometry); [values] is empty on failure.
 * Constructed from native code; keep the constructor signature in sync with droidtable_jni.c.
 */
class NativeFloatsResult(
    val status: Int,
    val stage: Int,
    val nativeCode: Int,
    val message: String,
    val values: FloatArray,
) {
    val ok: Boolean get() = status == 0
}

/** Fulcrum selectors for [NativeBridge.colorBalanceAuto]; keep in sync with DD_CB_FULCRUM_* in droidtable_host.h. */
const val CB_FULCRUM_WHITE = 0
const val CB_FULCRUM_GRAY = 1

/** Statistic selectors for [NativeBridge.agxPick]; keep in sync with DD_AGX_PICK_* in droidtable_host.h. */
const val AGX_PICK_MIN = 0
const val AGX_PICK_MAX = 1
const val AGX_PICK_LUMINANCE = 2

/** dd_status values the worker interprets; keep in sync with droidtable_host.h. */
object NativeStatus {
    const val UNSUPPORTED_EDIT = 16
    /** The submitted params equal the opened ones; nothing was appended. */
    const val NO_CHANGES = 17
}

/** The native engine as the worker uses it; replaceable in tests. */
interface NativeBridge {
    fun initialize(config: String, cache: String, temporary: String, resources: String, modules: String): NativeResult

    /**
     * Sets darktable's workflow preference (`plugins/darkroom/workflow`) for the next open (dd_host_set_workflow).
     * Only valid while no image is open.
     */
    fun setWorkflow(workflow: String): NativeResult

    /** [sidecar] `null` opens the RAW with the default history of a fresh import (dd_host_open with a NULL sidecar). */
    fun open(raw: String, sidecar: String?): NativeResult
    fun render(handle: Long, output: String, maxDimension: Int): NativeResult

    /** Interactive preview from the image's persistent pipe (dd_host_render_preview). */
    fun renderPreview(handle: Long, output: String, maxDimension: Int): NativeResult

    /**
     * The mask of the module instance (operation, priority) rendered as the preview PNG (dd_host_render_mask):
     * darktable's own "show mask" output, including drawn forms, parametric blendif and mask blur/feathering.
     */
    fun renderMask(handle: Long, operation: String, priority: Int, output: String, maxDimension: Int, maskDisplay: Int = 0): NativeResult

    /** Appends a native history item with the module's complete params (dd_host_set_module_params). */
    fun setModuleParams(handle: Long, operation: String, priority: Int, params: ByteArray, enabled: Boolean, name: String? = null): NativeResult

    /**
     * Appends a native history item with params and, when [blend] is non-null, the blend params and the
     * drawn mask forms ([masks]: the TLV of Masks.encodeForms, null = drawn forms unchanged) of the same
     * item (dd_host_set_module_mask).
     */
    fun setModuleMask(handle: Long, operation: String, priority: Int, params: ByteArray, enabled: Boolean, name: String? = null, blend: ByteArray? = null, masks: ByteArray? = null): NativeResult

    /** The lens module's defaults for the open image, with its EXIF + Lensfun database search (dd_host_lens_defaults). */
    fun lensDefaults(handle: Long): NativeLensResult

    /**
     * The exposure (EV) desktop's spot CORRECT computes for a picked region (dd_host_exposure_auto):
     * [box] normalized to the displayed preview (x0, y0, x1, y1), [targetL] the target lightness.
     */
    fun exposureAuto(handle: Long, box: DoubleArray, targetL: Double): NativeValueResult

    /**
     * The color balance rgb mask fulcrum a picked region implies (dd_host_color_balance_auto):
     * [box] normalized to the displayed preview (x0, y0, x1, y1), [fulcrum] [CB_FULCRUM_WHITE] for the
     * white fulcrum (EV) or [CB_FULCRUM_GRAY] for the contrast gray fulcrum (0..1).
     */
    fun colorBalanceAuto(handle: Long, box: DoubleArray, fulcrum: Int): NativeValueResult

    /**
     * The color harmonizer's hue of a picked region (dd_host_hue_auto): [box] normalized to the displayed
     * preview (x0, y0, x1, y1); the value is the mean region color's darktable UCS hue fraction [0,1).
     */
    fun hueAuto(handle: Long, box: DoubleArray): NativeValueResult

    /**
     * AgX's picker statistic of a picked region at the agx instance [priority]'s input (dd_host_agx_pick): [stat]
     * [AGX_PICK_MIN] / [AGX_PICK_MAX] / [AGX_PICK_LUMINANCE], measured like desktop's denoised area picker.
     */
    fun agxPick(handle: Long, box: DoubleArray, priority: Int, stat: Int): NativeValueResult

    /** The preferred enabled exposure instance's effective EV, AgX's "read exposure" (dd_host_effective_exposure). */
    fun effectiveExposure(handle: Long): NativeValueResult

    /** Protocol 15: [operation]'s default params for the open image (dd_host_module_defaults); found = success. */
    fun moduleDefaults(handle: Long, operation: String, priority: Int): NativeLensResult

    /** Protocol 15: desktop's area picker statistics at an instance's input (dd_host_pick_stats), 10 floats. */
    fun pickStats(handle: Long, operation: String, priority: Int, box: DoubleArray): NativeFloatsResult

    /** Protocol 15: filmic rgb's highlight reconstruction mask as the preview PNG (dd_host_render_filmic_mask). */
    fun renderFilmicMask(handle: Long, priority: Int, output: String, maxDimension: Int): NativeResult

    /**
     * The drawn-mask coordinate geometry of the open image's preview (dd_host_mask_geometry): pipe input and preview
     * sizes plus [grid] x [grid] samples of darktable's input<->preview distort map (layout in droidtable_host.h).
     */
    fun maskGeometry(handle: Long, grid: Int): NativeFloatsResult

    /**
     * Protocol 12: the same grid map in one module instance's own frame (dd_host_module_geometry): the instance's
     * buffer size instead of the pipe input, mapped only through the distorting modules after it.
     */
    fun moduleGeometry(handle: Long, operation: String, priority: Int, grid: Int): NativeFloatsResult

    /**
     * Protocol 18: the module in focus for the preview (dd_host_set_focus), desktop's dev->gui_module: the later
     * modules its operation_tags_filter() hides (retouch: crop, framing, ...) are skipped by previews and the mask
     * geometry until changed; `null` clears it.
     */
    fun setFocus(handle: Long, operation: String?, priority: Int): NativeResult

    /** Protocol 18: the normal preview's border inside the focused preview (dd_host_focus_frame), 4 x 16 (x, y) fractions. */
    fun focusFrame(handle: Long): NativeFloatsResult

    /**
     * Protocol 19: the zoomed view (dd_host_render_region): only [rect] (x0, y0, x1, y1 fractions of the preview of
     * [previewMaxDimension]) rendered [width] pixels wide, at most 1:1, as a PNG at [output]; the values are the
     * rectangle actually rendered and the preview width and height it refers to (6 values).
     */
    fun renderRegion(handle: Long, output: String, previewMaxDimension: Int, rect: FloatArray, width: Int): NativeFloatsResult

    /**
     * Protocol 20: retouch instance [priority]'s "display wavelet scale" as the preview PNG (dd_host_render_retouch_scale),
     * with desktop's auto levels on [autoLevels]; the values are the three preview levels used.
     */
    fun renderRetouchScale(handle: Long, priority: Int, autoLevels: Boolean, output: String, maxDimension: Int): NativeFloatsResult

    /** Protocol 20: the processed image's full-resolution width and height after a preview render (dd_host_preview_full_size). */
    fun previewFullSize(handle: Long): NativeFloatsResult

    /**
     * Protocol 22 (issue #5): writes the image file [raw]'s own preview JPEG to [output] (dd_host_embedded_preview, the
     * preview darktable's lighttable shows for an unaltered image); the value is its EXIF orientation (1..8, 0 = no
     * tag). Needs no open image and leaves an open one alone.
     */
    fun embeddedPreview(raw: String, output: String): NativeValueResult

    /**
     * Protocol 25: maps (x, y) [points] for ashift instance [priority] (dd_host_ashift_points): [direction]
     * [EngineProtocol.ASHIFT_TO_PARAMS] from fractions of its input to its params' saved-line space (desktop's preview
     * pipe, ashift.c _draw_save_lines_to_params), [EngineProtocol.ASHIFT_FROM_PARAMS] back. The values are the input
     * width and height in that pipe, then the mapped pairs.
     */
    fun ashiftPoints(handle: Long, priority: Int, direction: Int, points: FloatArray): NativeFloatsResult

    /**
     * Protocol 25: writes ashift instance [priority]'s input as desktop's line detection sees it to [output]
     * (dd_host_ashift_input, the "DDAI" file); the values are width, height, x/y offset and scale.
     */
    fun ashiftInput(handle: Long, priority: Int, output: String): NativeFloatsResult

    /**
     * The open image's blending-capable module operations (dd_host_blending_operations), comma-separated:
     * exactly the modules darktable shows a mask button for (IOP_FLAGS_SUPPORTS_BLENDING). Null on failure.
     */
    fun blendingOps(handle: Long): String?

    /**
     * Protocol 23: what the GUIs of the always-on RAW modules show for the open image (dd_host_image_options), as
     * `key=value` lines ([droidtable.storage.ImageOptions.parse]). Null on failure.
     */
    fun imageOptions(handle: Long): String?

    /** Serializes the verified sidecar to a new file (dd_host_write_sidecar). */
    fun writeSidecar(handle: Long, stagingPath: String): NativeResult

    /** Exports the open image to the new file [output] (dd_host_export); the result carries the expanded name. */
    fun export(handle: Long, output: String, options: ExportOptions): NativeResult
    fun close(handle: Long): NativeResult
    fun shutdown(): NativeResult
}

/**
 * The options of darktable's export module the engine takes (dd_export_options): the format module name, its
 * darktablerc settings (keys below `plugins/imageio/format/<format>/`), the size limits and the output profile.
 * The caller derives them the way the export module does (see droidtable.export.ExportSettings).
 */
data class ExportOptions(
    val format: String,
    val settings: List<Pair<String, String>>,
    val maxWidth: Int,
    val maxHeight: Int,
    val isScaling: Boolean,
    val scaleFactor: Double,
    val upscale: Boolean,
    val highQuality: Boolean,
    /** dt_colorspaces_color_profile_type_t; -1 (NONE) uses the image's output color profile settings. */
    val iccType: Int,
    /** dt_iop_color_intent_t; 4 (LAST) uses the image's settings. */
    val iccIntent: Int,
    val pattern: String,
)

/**
 * JNI entry points (droidtable_jni.c registers them in JNI_OnLoad). Load this class only in the
 * `:engine` process: a native fatal exit must never take the UI with it.
 */
object NativeLibrary {
    init {
        System.loadLibrary("droidtable_jni")
    }

    @JvmStatic external fun initialize(
        config: String, cache: String, temporary: String, resources: String, modules: String,
    ): NativeResult

    @JvmStatic external fun setWorkflow(workflow: String): NativeResult
    @JvmStatic external fun open(raw: String, sidecar: String?): NativeResult
    @JvmStatic external fun render(handle: Long, output: String, maxDimension: Int): NativeResult
    @JvmStatic external fun renderPreview(handle: Long, output: String, maxDimension: Int): NativeResult
    @JvmStatic external fun renderMask(handle: Long, operation: String, priority: Int, output: String, maxDimension: Int, maskDisplay: Int): NativeResult
    @JvmStatic external fun setModuleParams(handle: Long, operation: String, priority: Int, params: ByteArray, enabled: Boolean, name: String?): NativeResult
    @JvmStatic external fun setModuleMask(handle: Long, operation: String, priority: Int, params: ByteArray, enabled: Boolean, name: String?, blend: ByteArray?, masks: ByteArray?): NativeResult
    @JvmStatic external fun lensDefaults(handle: Long): NativeLensResult
    @JvmStatic external fun exposureAuto(handle: Long, box: DoubleArray, targetL: Double): NativeValueResult
    @JvmStatic external fun colorBalanceAuto(handle: Long, box: DoubleArray, fulcrum: Int): NativeValueResult
    @JvmStatic external fun hueAuto(handle: Long, box: DoubleArray): NativeValueResult
    @JvmStatic external fun agxPick(handle: Long, box: DoubleArray, priority: Int, stat: Int): NativeValueResult
    @JvmStatic external fun effectiveExposure(handle: Long): NativeValueResult
    @JvmStatic external fun moduleDefaults(handle: Long, operation: String, priority: Int): NativeLensResult
    @JvmStatic external fun pickStats(handle: Long, operation: String, priority: Int, box: DoubleArray): NativeFloatsResult
    @JvmStatic external fun renderFilmicMask(handle: Long, priority: Int, output: String, maxDimension: Int): NativeResult
    @JvmStatic external fun maskGeometry(handle: Long, grid: Int): NativeFloatsResult
    @JvmStatic external fun moduleGeometry(handle: Long, operation: String, priority: Int, grid: Int): NativeFloatsResult
    @JvmStatic external fun setFocus(handle: Long, operation: String?, priority: Int): NativeResult
    @JvmStatic external fun focusFrame(handle: Long): NativeFloatsResult
    @JvmStatic external fun renderRegion(
        handle: Long, output: String, previewMaxDimension: Int, x0: Float, y0: Float, x1: Float, y1: Float, width: Int,
    ): NativeFloatsResult
    @JvmStatic external fun renderRetouchScale(
        handle: Long, priority: Int, autoLevels: Boolean, output: String, maxDimension: Int,
    ): NativeFloatsResult
    @JvmStatic external fun previewFullSize(handle: Long): NativeFloatsResult
    @JvmStatic external fun embeddedPreview(raw: String, output: String): NativeValueResult
    @JvmStatic external fun ashiftPoints(handle: Long, priority: Int, direction: Int, points: FloatArray): NativeFloatsResult
    @JvmStatic external fun ashiftInput(handle: Long, priority: Int, output: String): NativeFloatsResult
    @JvmStatic external fun blendingOps(handle: Long): String?
    @JvmStatic external fun imageOptions(handle: Long): String?
    @JvmStatic external fun writeSidecar(handle: Long, stagingPath: String): NativeResult
    @JvmStatic external fun export(
        handle: Long, output: String, format: String, keys: Array<String>, values: Array<String>, maxWidth: Int,
        maxHeight: Int, isScaling: Boolean, scaleFactor: Double, upscale: Boolean, highQuality: Boolean, iccType: Int,
        iccIntent: Int, pattern: String,
    ): NativeResult
    @JvmStatic external fun close(handle: Long): NativeResult
    @JvmStatic external fun shutdown(): NativeResult
}

object NativeEngine : NativeBridge {
    override fun initialize(config: String, cache: String, temporary: String, resources: String, modules: String) =
        NativeLibrary.initialize(config, cache, temporary, resources, modules)

    override fun setWorkflow(workflow: String) = NativeLibrary.setWorkflow(workflow)
    override fun open(raw: String, sidecar: String?) = NativeLibrary.open(raw, sidecar)
    override fun render(handle: Long, output: String, maxDimension: Int) = NativeLibrary.render(handle, output, maxDimension)
    override fun renderPreview(handle: Long, output: String, maxDimension: Int) =
        NativeLibrary.renderPreview(handle, output, maxDimension)
    override fun renderMask(handle: Long, operation: String, priority: Int, output: String, maxDimension: Int, maskDisplay: Int) =
        NativeLibrary.renderMask(handle, operation, priority, output, maxDimension, maskDisplay)
    override fun setModuleParams(handle: Long, operation: String, priority: Int, params: ByteArray, enabled: Boolean, name: String?) =
        NativeLibrary.setModuleParams(handle, operation, priority, params, enabled, name)
    override fun setModuleMask(handle: Long, operation: String, priority: Int, params: ByteArray, enabled: Boolean, name: String?, blend: ByteArray?, masks: ByteArray?) =
        NativeLibrary.setModuleMask(handle, operation, priority, params, enabled, name, blend, masks)

    override fun lensDefaults(handle: Long) = NativeLibrary.lensDefaults(handle)

    override fun exposureAuto(handle: Long, box: DoubleArray, targetL: Double) =
        NativeLibrary.exposureAuto(handle, box, targetL)

    override fun colorBalanceAuto(handle: Long, box: DoubleArray, fulcrum: Int) =
        NativeLibrary.colorBalanceAuto(handle, box, fulcrum)

    override fun hueAuto(handle: Long, box: DoubleArray) = NativeLibrary.hueAuto(handle, box)

    override fun agxPick(handle: Long, box: DoubleArray, priority: Int, stat: Int) =
        NativeLibrary.agxPick(handle, box, priority, stat)

    override fun effectiveExposure(handle: Long) = NativeLibrary.effectiveExposure(handle)

    override fun moduleDefaults(handle: Long, operation: String, priority: Int) = NativeLibrary.moduleDefaults(handle, operation, priority)

    override fun pickStats(handle: Long, operation: String, priority: Int, box: DoubleArray) =
        NativeLibrary.pickStats(handle, operation, priority, box)

    override fun renderFilmicMask(handle: Long, priority: Int, output: String, maxDimension: Int) =
        NativeLibrary.renderFilmicMask(handle, priority, output, maxDimension)

    override fun maskGeometry(handle: Long, grid: Int) = NativeLibrary.maskGeometry(handle, grid)

    override fun moduleGeometry(handle: Long, operation: String, priority: Int, grid: Int) =
        NativeLibrary.moduleGeometry(handle, operation, priority, grid)
    override fun setFocus(handle: Long, operation: String?, priority: Int) = NativeLibrary.setFocus(handle, operation, priority)
    override fun focusFrame(handle: Long) = NativeLibrary.focusFrame(handle)
    override fun renderRegion(handle: Long, output: String, previewMaxDimension: Int, rect: FloatArray, width: Int) =
        NativeLibrary.renderRegion(handle, output, previewMaxDimension, rect[0], rect[1], rect[2], rect[3], width)
    override fun renderRetouchScale(handle: Long, priority: Int, autoLevels: Boolean, output: String, maxDimension: Int) =
        NativeLibrary.renderRetouchScale(handle, priority, autoLevels, output, maxDimension)
    override fun previewFullSize(handle: Long) = NativeLibrary.previewFullSize(handle)
    override fun embeddedPreview(raw: String, output: String) = NativeLibrary.embeddedPreview(raw, output)
    override fun ashiftPoints(handle: Long, priority: Int, direction: Int, points: FloatArray) =
        NativeLibrary.ashiftPoints(handle, priority, direction, points)
    override fun ashiftInput(handle: Long, priority: Int, output: String) = NativeLibrary.ashiftInput(handle, priority, output)
    override fun blendingOps(handle: Long) = NativeLibrary.blendingOps(handle)
    override fun imageOptions(handle: Long) = NativeLibrary.imageOptions(handle)

    override fun writeSidecar(handle: Long, stagingPath: String) = NativeLibrary.writeSidecar(handle, stagingPath)
    override fun export(handle: Long, output: String, options: ExportOptions) = NativeLibrary.export(
        handle, output, options.format, options.settings.map { it.first }.toTypedArray(),
        options.settings.map { it.second }.toTypedArray(), options.maxWidth, options.maxHeight, options.isScaling,
        options.scaleFactor, options.upscale, options.highQuality, options.iccType, options.iccIntent, options.pattern,
    )
    override fun close(handle: Long) = NativeLibrary.close(handle)
    override fun shutdown() = NativeLibrary.shutdown()
}
