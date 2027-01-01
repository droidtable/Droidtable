// SPDX-License-Identifier: GPL-3.0-or-later
package droidtable.engine

import droidtable.storage.BlendParams
import droidtable.storage.SidecarVersions
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

/** A request with plain streams, so it can be handled and tested without Binder. */
class WorkRequest(
    val protocolVersion: Int,
    val requestId: String,
    val rawExtension: String,
    val raw: InputStream,
    /** `null`: the RAW has no sidecar and opens with the default history of a fresh import. */
    val sidecar: InputStream?,
    val output: OutputStream,
    val maxDimension: Int,
    /** Says whether [output] can be written; checked before any work is done. */
    val outputWritable: () -> Boolean = { true },
    val edits: List<WorkEdit> = emptyList(),
    /** Display name of the RAW; staged under this name when it is a safe file name (see [EngineWorker.stagedName]). */
    val rawName: String = "",
    /** Non-empty: an interactive preview of this image that may reuse the open image (see [EngineWorker]). */
    val sessionKey: String = "",
    /** Set for [EngineWorker.handleExport] only. */
    val export: ExportOptions? = null,
    /** darktable's `plugins/darkroom/workflow`, one of [EngineProtocol.WORKFLOWS]; set before the RAW is opened. */
    val workflow: String = EngineProtocol.DEFAULT_WORKFLOW,
    /** Session info only: a pick rectangle normalized to the displayed preview (x0, y0, x1, y1); `null` asks for lens defaults. */
    val pickBox: DoubleArray? = null,
    /** Session info only: the parameter the pick box is measured for (one of EngineProtocol.PICK_TARGETS); required when [pickBox] is set. */
    val pickTarget: String? = null,
    /** Session info only: the target lightness L for an exposure-auto pick. */
    val targetLightness: Double = 50.0,
    /** Session info only: > 0 asks for the drawn-mask geometry (dd_host_mask_geometry) with this grid size. */
    val maskGeometryGrid: Int = 0,
    /** Preview renders only (protocol 10): render this module instance's mask (dd_host_render_mask) as the PNG; null = normal preview. */
    val maskOperation: String? = null,
    /** Protocol 10: the instance priority of [maskOperation]. */
    val maskPriority: Int = 0,
    /** Protocol 15: with [maskOperation] filmicrgb, its highlight reconstruction mask (dd_host_render_filmic_mask). */
    val highlightMask: Boolean = false,
    /** Protocol 16: with [maskOperation], the display bits for the mask render (0 = yellow "show mask"). */
    val maskDisplay: Int = 0,
    /** Session info only (protocol 12): with [maskGeometryGrid], the geometry in this instance's own frame (dd_host_module_geometry). */
    val geometryOperation: String? = null,
    /** Protocol 12: the instance priority of [geometryOperation]. */
    val geometryPriority: Int = 0,
    /** Protocol 14: the agx instance priority the AgX pick targets sample (EngineProtocol.PICK_AGX). */
    val pickPriority: Int = 0,
    /** Protocol 15: the module [EngineProtocol.PICK_STATS] measures at (with [pickPriority]). */
    val pickOperation: String? = null,
    /** Protocol 15: asks for this module's default params for the open image (dd_host_module_defaults). */
    val defaultsOperation: String? = null,
    /** Protocol 21: the instance of [defaultsOperation]: 0 the first, higher a new instance with that multi_priority. */
    val defaultsPriority: Int = 0,
    /**
     * Protocol 18: preview renders and session info only: the module in focus (dd_host_set_focus, desktop's
     * dev->gui_module), whose operation_tags_filter() hides later modules (retouch: crop, framing, ...); null = none.
     */
    val focusOperation: String? = null,
    /** Protocol 18: the instance priority of [focusOperation]. */
    val focusPriority: Int = 0,
    /**
     * Protocol 19: preview renders only: the zoomed view's visible rectangle (x0, y0, x1, y1 fractions of the preview of
     * [maxDimension]); the PNG is then only that rectangle (dd_host_render_region). Null: the whole preview.
     */
    val regionRect: FloatArray? = null,
    /** Protocol 19: the output width of [regionRect] (1..[EngineProtocol.MAX_REGION_SIDE]); never above 1:1. */
    val regionWidth: Int = 0,
    /**
     * Protocol 20: with [maskOperation] retouch, its "display wavelet scale" (dd_host_render_retouch_scale): 1 with its
     * preview levels, 2 with desktop's auto levels; 0 = none.
     */
    val retouchScale: Int = 0,
    /**
     * Protocol 22 (issue #5): deliver the RAW's own preview JPEG (dd_host_embedded_preview) instead of a render;
     * [WorkResult.autoValue] carries its EXIF orientation. Leaves an open preview session alone.
     */
    val embeddedPreview: Boolean = false,
    /** Protocol 23: session info only: answer what the always-on RAW modules' GUIs show (dd_host_image_options). */
    val imageOptions: Boolean = false,
    /**
     * Protocol 25: session renders only: deliver the input of ashift instance [ashiftPriority] as desktop's line
     * detection sees it (dd_host_ashift_input) instead of a PNG.
     */
    val ashiftInput: Boolean = false,
    /** Protocol 25: session info only: (x, y) pairs for dd_host_ashift_points in [ashiftDirection]; null = not asked. */
    val ashiftPoints: FloatArray? = null,
    /** Protocol 25: [EngineProtocol.ASHIFT_TO_PARAMS] or [EngineProtocol.ASHIFT_FROM_PARAMS]. */
    val ashiftDirection: Int = 0,
    /** Protocol 25: the ashift instance of [ashiftInput] / [ashiftPoints]. */
    val ashiftPriority: Int = 0,
)

/** One module edit: complete native params of an existing instance, plus optional blend params and drawn mask forms (see EngineEdit.aidl). */
class WorkEdit(
    val operation: String, val priority: Int, val params: ByteArray, val enabled: Boolean = true,
    val name: String? = null,
    /** New blend params (420 bytes); null = the opened blend state is preserved. */
    val blend: ByteArray? = null,
    /** The complete drawn mask form list as a TLV blob; null = drawn forms unchanged. */
    val masks: ByteArray? = null,
)

class WorkResult(
    val requestId: String,
    val outcome: String,
    val status: Int = 0,
    val stage: Int = 0,
    val nativeCode: Int = 0,
    val message: String = "",
    /** Export only: the expanded file name relative to the RAW's folder, `/`-separated. */
    val outputName: String = "",
    /** Session info only: whether a lens correction source was found for the open image. */
    val lensFound: Boolean = false,
    /** Session info only: the lens module's default params for the open image, empty when not found. */
    val lensParams: ByteArray? = null,
    /** Session info only: the region-based auto value for the request's pick box and [WorkRequest.pickTarget]; NaN when not requested. */
    val autoValue: Double = Double.NaN,
    /** Session info only: the drawn-mask geometry for [WorkRequest.maskGeometryGrid] (layout in droidtable_host.h); null when not requested. */
    val maskGeometry: FloatArray? = null,
    /** Protocol 11: the open image's blending-capable module operations, comma-separated (dd_host_blending_operations); null when not queried. */
    val blendingOps: String? = null,
    /** Protocol 15: the default params of [WorkRequest.defaultsOperation]; null when not requested. */
    val moduleDefaults: ByteArray? = null,
    /** Protocol 15: [EngineProtocol.PICK_STATS]' values (mean, min, max RGB and the mean's luminance); null when not requested. */
    val pickStats: FloatArray? = null,
    /** Protocol 18: with [WorkRequest.focusOperation] and a mask geometry, the normal preview's border in the focused one (dd_host_focus_frame). */
    val focusFrame: FloatArray? = null,
    /** Protocol 19: with [WorkRequest.regionRect], the rectangle the delivered PNG shows (same fractions), then the preview width and height. */
    val regionRect: FloatArray? = null,
    /** Protocol 20: with [WorkRequest.retouchScale], the three preview levels the scale was shown with. */
    val retouchLevels: FloatArray? = null,
    /** Protocol 20: after a normal preview render, the processed image's 1:1 width and height (dd_host_preview_full_size). */
    val fullSize: FloatArray? = null,
    /** Protocol 23: with [WorkRequest.imageOptions], dd_host_image_options' `key=value` lines. */
    val imageOptions: String? = null,
    /** Protocol 25: with [WorkRequest.ashiftInput], the delivered buffer's width, height, x/y offset and scale. */
    val ashiftInput: FloatArray? = null,
    /** Protocol 25: with [WorkRequest.ashiftPoints], the instance's input width and height, then the mapped pairs. */
    val ashiftPoints: FloatArray? = null,
)

/**
 * Test hook (debug builds only): lets a test end or stall the engine process at a named stage
 * (`initialize`, `stage`, `open`, `edit`, `render`, `write`, `deliver`) to exercise death and timeout handling.
 */
fun interface FaultInjector {
    fun at(stage: String)

    companion object {
        val None = FaultInjector { }
    }
}

/**
 * Runs in the `:engine` process. Initializes darktable once, then serves one request at a time:
 * stage the inputs privately, open, apply the request's edits, then either render ([handle], delivers
 * the PNG) or serialize the candidate sidecar ([handleSidecar], delivers the XMP bytes) or export the
 * image ([handleExport], delivers the exported file and its pattern-expanded name), close.
 * A sidecar write without sidecar and without edits delivers the default sidecar of a RAW that has none.
 * The originals are only read. The UI process keeps the edit list and replays it, so an engine that
 * dies loses nothing.
 *
 * A render with a [WorkRequest.sessionKey] is an interactive preview: the image stays open while the
 * key, RAW name and sidecar bytes stay the same, only edits that differ from the ones already applied
 * are applied, and the preview pipe (`renderPreview`) reprocesses only from the first changed module.
 * An edit that disappeared from the list cannot be undone in place, so the image is reopened. Any
 * error, any other request kind, and a different image or workflow close the session first.
 *
 * darktable reads its workflow preference when an image is opened (default module order, auto-applied modules,
 * module defaults), so the request's [WorkRequest.workflow] is set before each open, with no image open.
 *
 * darktable cannot be initialized twice in a process and a failed initialization leaves it
 * unusable, so [onUnusable] must end the process; the client then starts a fresh one.
 */
class EngineWorker(
    private val resources: EngineFiles,
    private val bridge: NativeBridge,
    private val stagingRoot: File,
    private val faults: FaultInjector = FaultInjector.None,
    private val onUnusable: () -> Unit,
) {
    private var initialized = false
    private var unusable = false
    private var session: Session? = null
    /** The workflow last set in darktable; `null` until the first open. */
    private var workflow: String? = null

    private class Session(
        val key: String,
        val rawName: String,
        val sidecar: ByteArray?,
        val workflow: String,
        val directory: File,
        val handle: Long,
        /** Protocol 11: the open image's blending-capable operations, comma-separated; empty when the query failed. */
        val blendingOps: String,
    ) {
        val applied = HashMap<Pair<String, Int>, WorkEdit>()
        /** Protocol 18: the module in focus set in the engine (dd_host_set_focus); null = none. */
        var focus: Pair<String, Int>? = null
    }

    private enum class Kind { RENDER, SIDECAR, EXPORT, INFO }

    fun handle(request: WorkRequest): WorkResult =
        if (request.embeddedPreview) serveEmbeddedPreview(request) else serve(request, Kind.RENDER)

    /**
     * Protocol 22: stages only the RAW and delivers its own preview JPEG (dd_host_embedded_preview), with the EXIF
     * orientation in [WorkResult.autoValue]. A Lighttable request that must not cost the Darkroom its open session, so
     * the session stays as it is; edits, sidecar and render fields must be absent.
     */
    @Synchronized
    private fun serveEmbeddedPreview(request: WorkRequest): WorkResult {
        val id = request.requestId
        val invalid = when {
            request.edits.isNotEmpty() || request.sidecar != null -> "An embedded preview takes no sidecar and no edits"
            request.sessionKey.isNotEmpty() || request.maskOperation != null || request.regionRect != null ||
                request.focusOperation != null || request.retouchScale != 0 -> "An embedded preview is not a preview render"
            else -> validateCommon(request, writesSidecar = false)
        }
        if (invalid != null) return WorkResult(id, EngineOutcome.INVALID_REQUEST, message = invalid)
        if (!request.outputWritable()) {
            return WorkResult(id, EngineOutcome.IO_ERROR, message = "The output is not writable; nothing was produced")
        }
        if (unusable) return WorkResult(id, EngineOutcome.ENGINE_UNUSABLE, message = "The engine is restarting; retry.")
        if (!initialized) initialize(id)?.let { return it }
        val directory = File(stagingRoot, id)
        try {
            if (!directory.mkdirs()) {
                return WorkResult(id, EngineOutcome.IO_ERROR, message = "Cannot create staging directory $directory")
            }
            val raw = File(directory, stagedName(request))
            val jpeg = File(directory, "preview.jpg")
            faults.at("stage")
            try {
                copy(request.raw, raw)
            } catch (e: IOException) {
                return WorkResult(id, EngineOutcome.IO_ERROR, message = "Cannot stage the inputs: ${e.message}")
            }
            faults.at("render")
            val preview = bridge.embeddedPreview(raw.path, jpeg.path)
            if (!preview.ok) {
                return WorkResult(id, EngineOutcome.NATIVE_ERROR, preview.status, preview.stage, preview.nativeCode, preview.message)
            }
            faults.at("deliver")
            val delivered = deliver(id, jpeg, request.output)
            return if (delivered.outcome == EngineOutcome.SUCCESS) {
                WorkResult(id, EngineOutcome.SUCCESS, autoValue = preview.value)
            } else delivered
        } finally {
            directory.deleteRecursively()
        }
    }

    /** Applies exactly one edit and delivers the verified candidate sidecar to [WorkRequest.output]. */
    fun handleSidecar(request: WorkRequest): WorkResult = serve(request, Kind.SIDECAR)

    /**
     * Exports the RAW with its sidecar as darktable's export module would (dd_host_export) and delivers the file to
     * [WorkRequest.output]; [WorkResult.outputName] is the name darktable's file name pattern gave it. The RAW is
     * staged under its real name, because the pattern's variables (`$(FILE_NAME)`, ...) are taken from it.
     */
    fun handleExport(request: WorkRequest): WorkResult = serve(request, Kind.EXPORT)

    /**
     * Session info without an output file, answered from the open preview session. Without a pick box:
     * [WorkResult.lensFound] and [WorkResult.lensParams] carry the lens correction defaults of the open
     * image (dd_host_lens_defaults). With [WorkRequest.pickBox]: [WorkResult.autoValue] carries the
     * region-based auto value for [WorkRequest.pickTarget] (dd_host_exposure_auto / dd_host_color_balance_auto).
     * With [WorkRequest.maskGeometryGrid]: the request's edits are applied to the session first (like a preview
     * render), then [WorkResult.maskGeometry] carries dd_host_mask_geometry for exactly that state — or, with
     * [WorkRequest.geometryOperation], dd_host_module_geometry of that instance.
     */
    @Synchronized
    fun handleSessionInfo(request: WorkRequest): WorkResult {
        val id = request.requestId
        if (validateCommon(request, writesSidecar = false) != null || request.sessionKey.isEmpty() ||
            (request.maskGeometryGrid != 0 && request.maskGeometryGrid !in EngineProtocol.MASK_GEOMETRY_GRIDS) ||
            (request.geometryOperation != null &&
                (request.maskGeometryGrid == 0 || request.geometryOperation.isEmpty() || request.geometryPriority < 0)) ||
            (request.focusOperation != null && (invalidFocus(request) || request.maskGeometryGrid == 0))
        ) {
            return WorkResult(id, EngineOutcome.INVALID_REQUEST, message = "Invalid session info request")
        }
        if (unusable) {
            return WorkResult(id, EngineOutcome.ENGINE_UNUSABLE, message = "The engine is restarting; retry.")
        }
        if (!initialized) initialize(id)?.let { return it }
        val current = try {
            ensureSession(request)
        } catch (t: Throwable) {
            closeSession()
            throw t
        }
        return when (current) {
            is Session -> {
                faults.at("edit")
                if (request.maskGeometryGrid > 0) {
                    applyChanged(current, request)?.let { return it }
                    applyFocus(current, request)?.let { return it }
                    val geometry = request.geometryOperation
                        ?.let { bridge.moduleGeometry(current.handle, it, request.geometryPriority, request.maskGeometryGrid) }
                        ?: bridge.maskGeometry(current.handle, request.maskGeometryGrid)
                    if (!geometry.ok) {
                        return WorkResult(id, EngineOutcome.NATIVE_ERROR, geometry.status, geometry.stage, geometry.nativeCode, geometry.message)
                    }
                    // protocol 18: with a module in focus, where the normal preview lies in the focused one
                    val frame = if (current.focus != null) bridge.focusFrame(current.handle) else null
                    if (frame != null && !frame.ok) {
                        return WorkResult(id, EngineOutcome.NATIVE_ERROR, frame.status, frame.stage, frame.nativeCode, frame.message)
                    }
                    return WorkResult(
                        id, EngineOutcome.SUCCESS, maskGeometry = geometry.values, blendingOps = current.blendingOps,
                        focusFrame = frame?.values,
                    )
                }
                // the other answers (picks, defaults, lens) are about the normal preview
                applyFocus(current, request)?.let { return it }
                if (request.imageOptions) {
                    // protocol 23: what the always-on RAW modules' GUIs show for this image
                    if (request.defaultsOperation != null || request.pickTarget != null || request.pickBox != null) {
                        return WorkResult(id, EngineOutcome.INVALID_REQUEST, message = "Invalid image options request")
                    }
                    val options = bridge.imageOptions(current.handle)
                        ?: return WorkResult(id, EngineOutcome.NATIVE_ERROR, message = "The engine could not report the image options")
                    return WorkResult(id, EngineOutcome.SUCCESS, imageOptions = options, blendingOps = current.blendingOps)
                }
                request.ashiftPoints?.let { points ->
                    // protocol 25: rotate and perspective's structure points to or from its params' saved-line space
                    if (points.size % 2 != 0 || points.size > 2 * EngineProtocol.ASHIFT_POINTS_MAX || request.ashiftPriority < 0 ||
                        request.ashiftDirection !in setOf(EngineProtocol.ASHIFT_TO_PARAMS, EngineProtocol.ASHIFT_FROM_PARAMS) ||
                        request.defaultsOperation != null || request.pickTarget != null || request.pickBox != null ||
                        points.any { !it.isFinite() }
                    ) {
                        return WorkResult(id, EngineOutcome.INVALID_REQUEST, message = "Invalid rotate and perspective points request")
                    }
                    val mapped = bridge.ashiftPoints(current.handle, request.ashiftPriority, request.ashiftDirection, points)
                    return if (!mapped.ok || mapped.values.size != points.size + 2) {
                        WorkResult(id, EngineOutcome.NATIVE_ERROR, mapped.status, mapped.stage, mapped.nativeCode, mapped.message)
                    } else {
                        WorkResult(id, EngineOutcome.SUCCESS, ashiftPoints = mapped.values, blendingOps = current.blendingOps)
                    }
                }
                request.defaultsOperation?.let { op ->
                    // protocol 15: a module's defaults for the open image (its reload_defaults)
                    if (op !in EngineProtocol.EDITABLE_OPERATIONS || request.pickTarget != null || request.pickBox != null ||
                        request.defaultsPriority < 0
                    ) {
                        return WorkResult(id, EngineOutcome.INVALID_REQUEST, message = "Invalid module defaults request")
                    }
                    val defaults = bridge.moduleDefaults(current.handle, op, request.defaultsPriority)
                    return if (!defaults.ok) {
                        WorkResult(id, EngineOutcome.NATIVE_ERROR, defaults.status, defaults.stage, defaults.nativeCode, defaults.message)
                    } else {
                        WorkResult(id, EngineOutcome.SUCCESS, moduleDefaults = defaults.params, blendingOps = current.blendingOps)
                    }
                }
                val box = request.pickBox
                if (request.pickTarget == EngineProtocol.PICK_STATS) {
                    // protocol 15: desktop's area picker statistics at a module instance's input
                    val op = request.pickOperation
                    if (box == null || box.size != 4 || box.any { it < 0.0 || it > 1.0 } || box[2] <= box[0] || box[3] <= box[1] ||
                        op == null || op !in EngineProtocol.EDITABLE_OPERATIONS || request.pickPriority < 0
                    ) {
                        return WorkResult(id, EngineOutcome.INVALID_REQUEST, message = "Invalid pick statistics request")
                    }
                    val stats = bridge.pickStats(current.handle, op, request.pickPriority, box)
                    return if (!stats.ok || stats.values.size != EngineProtocol.PICK_STATS_COUNT) {
                        WorkResult(id, EngineOutcome.NATIVE_ERROR, stats.status, stats.stage, stats.nativeCode, stats.message)
                    } else {
                        WorkResult(id, EngineOutcome.SUCCESS, pickStats = stats.values, blendingOps = current.blendingOps)
                    }
                }
                if (request.pickTarget == EngineProtocol.PICK_EFFECTIVE_EXPOSURE) {
                    // AgX's "read exposure": no region, the preferred exposure instance's effective EV
                    if (box != null) return WorkResult(id, EngineOutcome.INVALID_REQUEST, message = "The effective exposure takes no pick box")
                    val auto = bridge.effectiveExposure(current.handle)
                    if (!auto.ok) {
                        WorkResult(id, EngineOutcome.NATIVE_ERROR, auto.status, auto.stage, auto.nativeCode, auto.message)
                    } else {
                        WorkResult(id, EngineOutcome.SUCCESS, autoValue = auto.value, blendingOps = current.blendingOps)
                    }
                } else if (box != null) {
                    if (box.size != 4 || box.any { it < 0.0 || it > 1.0 } || box[2] <= box[0] || box[3] <= box[1]) {
                        return WorkResult(id, EngineOutcome.INVALID_REQUEST, message = "Invalid pick box")
                    }
                    if (request.pickTarget in EngineProtocol.PICK_AGX && request.pickPriority < 0) {
                        return WorkResult(id, EngineOutcome.INVALID_REQUEST, message = "Invalid AgX instance")
                    }
                    val auto = when (request.pickTarget) {
                        EngineProtocol.PICK_EXPOSURE -> bridge.exposureAuto(current.handle, box, request.targetLightness)
                        EngineProtocol.PICK_CB_WHITE_FULCRUM -> bridge.colorBalanceAuto(current.handle, box, CB_FULCRUM_WHITE)
                        EngineProtocol.PICK_CB_GRAY_FULCRUM -> bridge.colorBalanceAuto(current.handle, box, CB_FULCRUM_GRAY)
                        in EngineProtocol.PICK_CH_HUE -> bridge.hueAuto(current.handle, box)
                        EngineProtocol.PICK_AGX_MIN -> bridge.agxPick(current.handle, box, request.pickPriority, AGX_PICK_MIN)
                        EngineProtocol.PICK_AGX_MAX -> bridge.agxPick(current.handle, box, request.pickPriority, AGX_PICK_MAX)
                        EngineProtocol.PICK_AGX_LUMINANCE ->
                            bridge.agxPick(current.handle, box, request.pickPriority, AGX_PICK_LUMINANCE)
                        else -> return WorkResult(id, EngineOutcome.INVALID_REQUEST, message = "Unknown pick target: ${request.pickTarget}")
                    }
                    if (!auto.ok) {
                        WorkResult(id, EngineOutcome.NATIVE_ERROR, auto.status, auto.stage, auto.nativeCode, auto.message)
                    } else {
                        WorkResult(id, EngineOutcome.SUCCESS, autoValue = auto.value, blendingOps = current.blendingOps)
                    }
                } else if (request.pickTarget != null) {
                    return WorkResult(id, EngineOutcome.INVALID_REQUEST, message = "A pick target needs a pick box")
                } else {
                    val defaults = bridge.lensDefaults(current.handle)
                    if (!defaults.ok) {
                        WorkResult(id, EngineOutcome.NATIVE_ERROR, defaults.status, defaults.stage, defaults.nativeCode, defaults.message)
                    } else {
                        WorkResult(id, EngineOutcome.SUCCESS, lensFound = defaults.found, lensParams = defaults.params, blendingOps = current.blendingOps)
                    }
                }
            }
            is WorkResult -> current
            else -> error("unreachable")
        }
    }

    @Synchronized
    private fun serve(request: WorkRequest, kind: Kind): WorkResult {
        val id = request.requestId
        validate(request, kind)?.let { return WorkResult(id, EngineOutcome.INVALID_REQUEST, message = it) }
        if (!request.outputWritable()) {
            return WorkResult(id, EngineOutcome.IO_ERROR, message = "The output is not writable; nothing was produced")
        }
        if (unusable) {
            return WorkResult(id, EngineOutcome.ENGINE_UNUSABLE, message = "The engine is restarting; retry.")
        }
        if (!initialized) initialize(id)?.let { return it }

        if (kind == Kind.RENDER && request.sessionKey.isNotEmpty()) {
            try {
                return serveSession(request)
            } catch (t: Throwable) {
                closeSession()
                throw t
            }
        }
        closeSession()
        val directory = File(stagingRoot, id)
        try {
            if (!directory.mkdirs()) {
                return WorkResult(id, EngineOutcome.IO_ERROR, message = "Cannot create staging directory $directory")
            }
            val name = stagedName(request)
            val raw = File(directory, name)
            val sidecar = if (request.sidecar != null) File(directory, "$name.xmp") else null
            val png = File(directory, "render.png")
            faults.at("stage")
            try {
                copy(request.raw, raw)
                if (request.sidecar != null && sidecar != null) copy(request.sidecar, sidecar)
            } catch (e: IOException) {
                return WorkResult(id, EngineOutcome.IO_ERROR, message = "Cannot stage the inputs: ${e.message}")
            }
            val product = when (kind) {
                Kind.SIDECAR -> File(directory, "candidate.xmp")
                Kind.EXPORT -> File(directory, "export.out")
                Kind.RENDER -> png
                Kind.INFO -> File(directory, "unused")
            }
            return processStaged(request, kind, raw, sidecar, product)
        } finally {
            directory.deleteRecursively()
        }
    }

    private fun processStaged(
        request: WorkRequest,
        kind: Kind,
        raw: File,
        sidecar: File?,
        product: File,
    ): WorkResult {
        val writesSidecar = kind == Kind.SIDECAR
        val id = request.requestId
        var outputName = ""
        applyWorkflow(request)?.let { return it }
        faults.at("open")
        val opened = bridge.open(raw.path, sidecar?.path)
        if (!opened.ok) return openError(id, opened, sidecar?.let { runCatching { it.readBytes() }.getOrNull() })
        // protocol 11: which modules of this image can carry a mask
        val ops = bridge.blendingOps(opened.handle)
        try {
            if (request.edits.isNotEmpty()) faults.at("edit")
            var appliedEdits = 0
            for (edit in request.edits) {
                val applied = applyEdit(opened.handle, edit)
                when {
                    // An edit equal to the opened params adds nothing; the others are still applied.
                    applied.status == NativeStatus.NO_CHANGES -> Unit
                    !applied.ok -> return nativeError(id, applied)
                    else -> appliedEdits++
                }
            }
            if (writesSidecar && request.edits.isNotEmpty() && appliedEdits == 0) {
                return WorkResult(id, EngineOutcome.NO_CHANGES, message = "The edits equal the opened parameters")
            }
            faults.at(if (writesSidecar) "write" else "render")
            val produced = when (kind) {
                Kind.SIDECAR -> bridge.writeSidecar(opened.handle, product.path)
                Kind.EXPORT -> bridge.export(opened.handle, product.path, request.export!!)
                Kind.RENDER -> bridge.render(opened.handle, product.path, request.maxDimension)
                Kind.INFO -> bridge.render(opened.handle, product.path, request.maxDimension)
            }
            if (!produced.ok) return nativeError(id, produced)
            outputName = produced.outputName
        } finally {
            bridge.close(opened.handle)
        }
        faults.at("deliver")
        val delivered = deliver(id, product, request.output, ops)
        return if (delivered.outcome == EngineOutcome.SUCCESS) WorkResult(id, delivered.outcome, outputName = outputName, blendingOps = ops) else delivered
    }

    /** Closes the open preview session, if any; it is reopened by the next preview. */
    @Synchronized
    fun closeSession() {
        val open = session ?: return
        session = null
        bridge.close(open.handle)
        open.directory.deleteRecursively()
    }

    /**
     * Returns the open [Session] for [request] (reopening it when the session key, staged name, workflow or
     * sidecar bytes changed, or — for renders — when edits were dropped), or the failure [WorkResult].
     */
    private fun ensureSession(request: WorkRequest): Any {
        val id = request.requestId
        val sidecarBytes = try {
            request.sidecar?.use { it.readBytes() }
        } catch (e: IOException) {
            request.raw.close()
            closeSession()
            return WorkResult(id, EngineOutcome.IO_ERROR, message = "Cannot read the sidecar: ${e.message}")
        }
        val name = stagedName(request)
        val wanted = request.edits.map { it.operation to it.priority }.toSet()
        val current = session
        if (current == null || current.key != request.sessionKey || current.rawName != name ||
            current.workflow != request.workflow || !current.sidecar.contentEquals(sidecarBytes) ||
            !wanted.containsAll(current.applied.keys)
        ) {
            closeSession()
            return openSession(request, name, sidecarBytes)
        }
        request.raw.close()
        return current
    }

    private fun serveSession(request: WorkRequest): WorkResult {
        val id = request.requestId
        val ensured = ensureSession(request)
        if (ensured !is Session) return ensured as WorkResult
        val current = ensured
        applyChanged(current, request)?.let { return it }
        applyFocus(current, request)?.let { return it }
        faults.at("render")
        val png = File(current.directory, "render.png")
        try {
            // protocol 25: the ashift instance's input as desktop's line detection sees it, delivered as the file
            if (request.ashiftInput) {
                val data = File(current.directory, "ashift-input.bin")
                try {
                    val input = bridge.ashiftInput(current.handle, request.ashiftPriority, data.path)
                    if (!input.ok) {
                        closeSession()
                        return WorkResult(id, EngineOutcome.NATIVE_ERROR, input.status, input.stage, input.nativeCode, input.message)
                    }
                    faults.at("deliver")
                    val delivered = deliver(id, data, request.output, current.blendingOps)
                    return if (delivered.outcome != EngineOutcome.SUCCESS) delivered
                    else WorkResult(id, EngineOutcome.SUCCESS, blendingOps = current.blendingOps, ashiftInput = input.values)
                } finally {
                    data.delete()
                }
            }
            // protocol 19: the zoomed view renders only the visible rectangle (dd_host_render_region)
            request.regionRect?.let { rect ->
                val region = bridge.renderRegion(current.handle, png.path, request.maxDimension, rect, request.regionWidth)
                if (!region.ok) {
                    closeSession()
                    return WorkResult(id, EngineOutcome.NATIVE_ERROR, region.status, region.stage, region.nativeCode, region.message)
                }
                faults.at("deliver")
                val delivered = deliver(id, png, request.output, current.blendingOps)
                return if (delivered.outcome != EngineOutcome.SUCCESS) delivered
                else WorkResult(id, EngineOutcome.SUCCESS, blendingOps = current.blendingOps, regionRect = region.values)
            }
            // protocol 20: retouch's "display wavelet scale" (dd_host_render_retouch_scale), the levels come back
            if (request.maskOperation != null && request.retouchScale != 0) {
                val scale = bridge.renderRetouchScale(
                    current.handle, request.maskPriority, request.retouchScale == 2, png.path, request.maxDimension,
                )
                if (!scale.ok) {
                    closeSession()
                    return WorkResult(id, EngineOutcome.NATIVE_ERROR, scale.status, scale.stage, scale.nativeCode, scale.message)
                }
                faults.at("deliver")
                val delivered = deliver(id, png, request.output, current.blendingOps)
                return if (delivered.outcome != EngineOutcome.SUCCESS) delivered
                else WorkResult(id, EngineOutcome.SUCCESS, blendingOps = current.blendingOps, retouchLevels = scale.values)
            }
            // protocol 10: a mask preview renders the module's mask (dd_host_render_mask) as the PNG
            val produced = if (request.maskOperation != null && request.highlightMask)
                bridge.renderFilmicMask(current.handle, request.maskPriority, png.path, request.maxDimension)
            else if (request.maskOperation != null)
                bridge.renderMask(current.handle, request.maskOperation, request.maskPriority, png.path,
                    request.maxDimension, request.maskDisplay)
            else
                bridge.renderPreview(current.handle, png.path, request.maxDimension)
            if (!produced.ok) {
                closeSession()
                return nativeError(id, produced)
            }
            faults.at("deliver")
            val delivered = deliver(id, png, request.output, current.blendingOps)
            if (request.maskOperation != null || delivered.outcome != EngineOutcome.SUCCESS) return delivered
            // the zoom limit and double-tap 100 % need the 1:1 size; without it the app keeps its fallback
            val full = bridge.previewFullSize(current.handle).takeIf { it.ok }?.values?.takeIf { it.size == 2 }
            return WorkResult(id, EngineOutcome.SUCCESS, blendingOps = current.blendingOps, fullSize = full)
        } finally {
            png.delete()
        }
    }

    /**
     * Applies the request's edits that differ from the ones already applied to the open session; a failure closes the
     * session and returns the error result.
     */
    private fun applyChanged(current: Session, request: WorkRequest): WorkResult? {
        val changed = request.edits.filter { edit ->
            val previous = current.applied[edit.operation to edit.priority]
            previous == null || previous.enabled != edit.enabled || !previous.params.contentEquals(edit.params) ||
                previous.name != edit.name || !sameBytes(previous.blend, edit.blend) ||
                !sameBytes(previous.masks, edit.masks)
        }
        if (changed.isNotEmpty()) faults.at("edit")
        for (edit in changed) {
            val applied = applyEdit(current.handle, edit)
            if (applied.status != NativeStatus.NO_CHANGES && !applied.ok) {
                closeSession()
                return nativeError(request.requestId, applied)
            }
            current.applied[edit.operation to edit.priority] = edit
        }
        return null
    }

    /** Returns the new [Session] or the failure [WorkResult]. */
    private fun openSession(request: WorkRequest, name: String, sidecarBytes: ByteArray?): Any {
        val id = request.requestId
        val directory = File(stagingRoot, SESSION_DIRECTORY)
        directory.deleteRecursively()
        if (!directory.mkdirs()) {
            request.raw.close()
            return WorkResult(id, EngineOutcome.IO_ERROR, message = "Cannot create staging directory $directory")
        }
        val raw = File(directory, name)
        val sidecar = sidecarBytes?.let { File(directory, "$name.xmp") }
        faults.at("stage")
        try {
            copy(request.raw, raw)
            if (sidecar != null) sidecar.writeBytes(sidecarBytes)
        } catch (e: IOException) {
            directory.deleteRecursively()
            return WorkResult(id, EngineOutcome.IO_ERROR, message = "Cannot stage the inputs: ${e.message}")
        }
        applyWorkflow(request)?.let {
            directory.deleteRecursively()
            return it
        }
        faults.at("open")
        val opened = bridge.open(raw.path, sidecar?.path)
        if (!opened.ok) {
            directory.deleteRecursively()
            return openError(id, opened, sidecarBytes)
        }
        val ops = bridge.blendingOps(opened.handle) ?: ""
        return Session(request.sessionKey, name, sidecarBytes, request.workflow, directory, opened.handle, ops).also { session = it }
    }

    /** Sets the request's workflow in darktable when it differs; no image is open here. */
    private fun applyWorkflow(request: WorkRequest): WorkResult? {
        if (workflow == request.workflow) return null
        val set = bridge.setWorkflow(request.workflow)
        if (!set.ok) {
            workflow = null
            return nativeError(request.requestId, set)
        }
        workflow = request.workflow
        return null
    }

    private fun deliver(id: String, product: File, output: OutputStream, blendingOps: String? = null): WorkResult = try {
        product.inputStream().use { it.copyTo(output) }
        output.flush()
        WorkResult(id, EngineOutcome.SUCCESS, blendingOps = blendingOps)
    } catch (e: IOException) {
        WorkResult(id, EngineOutcome.IO_ERROR, message = "Cannot deliver the result: ${e.message}")
    }

    private fun initialize(id: String): WorkResult? {
        try {
            stagingRoot.deleteRecursively()
            stagingRoot.mkdirs()
            resources.cleanupRuns()
            faults.at("initialize")
            val directories = resources.prepare()
            val private = resources.newPrivateDirectories("engine-${System.nanoTime()}")
            val result = bridge.initialize(
                private.config.path, private.cache.path, private.temporary.path,
                directories.resourceDirectory.path, directories.moduleDirectory.path,
            )
            if (!result.ok) {
                unusable = true
                onUnusable()
                return nativeError(id, result)
            }
            initialized = true
            return null
        } catch (e: EngineStartupException) {
            // Files are not usable, but the process is: the next request retries the preparation.
            return WorkResult(id, EngineOutcome.STARTUP_ERROR, message = e.message ?: "Engine files are not usable")
        }
    }

    private fun nativeError(id: String, result: NativeResult) = WorkResult(
        id, EngineOutcome.NATIVE_ERROR, result.status, result.stage, result.nativeCode, result.message,
    )

    /**
     * A refused open: a sidecar saved by a newer (or an unmigratable older) darktable gets the user-facing
     * [SidecarVersions] explanation instead of the engine's technical message; status and stage stay for the logs.
     */
    private fun openError(id: String, result: NativeResult, sidecar: ByteArray?): WorkResult {
        val explained = SidecarVersions.describe(result.status, result.message, sidecar) ?: return nativeError(id, result)
        return WorkResult(id, EngineOutcome.NATIVE_ERROR, result.status, result.stage, result.nativeCode, explained)
    }

    /**
     * Protocol 19: a zoomed view is a session preview of a known preview size, not a mask render, with an ordered
     * rectangle inside [0, 1] and an output width the engine accepts.
     */
    private fun invalidRegion(request: WorkRequest): String? {
        val r = request.regionRect ?: return if (request.regionWidth != 0) "A zoomed-view width needs its rectangle" else null
        return when {
            request.sessionKey.isEmpty() -> "A zoomed view is a preview render and needs a session key"
            request.maskOperation != null -> "A zoomed view cannot show a mask"
            request.maxDimension == 0 -> "A zoomed view needs the preview's maximum dimension"
            r.size != 4 || r.any { !it.isFinite() } -> "A zoomed-view rectangle has four finite values"
            !(r[0] >= 0f && r[1] >= 0f && r[2] <= 1f && r[3] <= 1f && r[0] < r[2] && r[1] < r[3]) ->
                "The zoomed-view rectangle must lie inside the preview"
            request.regionWidth !in 1..EngineProtocol.MAX_REGION_SIDE ->
                "The zoomed-view width must be 1 to ${EngineProtocol.MAX_REGION_SIDE}"
            else -> null
        }
    }

    /** Protocol 18: a focus needs a non-empty operation, a priority >= 0 and an interactive session. */
    private fun invalidFocus(request: WorkRequest): Boolean {
        val op = request.focusOperation ?: return false
        return op.isEmpty() || request.focusPriority < 0 || request.sessionKey.isEmpty()
    }

    /**
     * Protocol 18: makes the engine's module in focus the request's (dd_host_set_focus), only when it changed; a
     * request without one clears it, so a later normal preview, pick or geometry sees the whole pipe again.
     */
    private fun applyFocus(current: Session, request: WorkRequest): WorkResult? {
        val wanted = request.focusOperation?.let { it to request.focusPriority }
        if (wanted == current.focus) return null
        val result = bridge.setFocus(current.handle, wanted?.first, wanted?.second ?: 0)
        if (!result.ok) {
            current.focus = null // the engine leaves no focus after a failure
            return nativeError(request.requestId, result)
        }
        current.focus = wanted
        return null
    }

    private fun validate(request: WorkRequest, kind: Kind): String? {
        val writesSidecar = kind == Kind.SIDECAR
        val export = request.export
        if (kind == Kind.EXPORT) {
            when {
                export == null -> return "An export needs export options"
                request.edits.isNotEmpty() -> return "An export takes no edits; it exports the sidecar as saved"
                request.sessionKey.isNotEmpty() -> return "An export is not part of a preview session"
            }
            invalidExport(export!!)?.let { return it }
        } else if (export != null) {
            return "Export options are only valid for an export"
        }
        if (kind != Kind.RENDER && request.focusOperation != null) return "A module focus is only valid for preview renders"
        if (kind != Kind.RENDER && request.regionRect != null) return "A zoomed view is only valid for preview renders"
        if (request.ashiftInput) {
            when {
                kind != Kind.RENDER || request.sessionKey.isEmpty() -> return "The rotate and perspective input needs a preview session"
                request.ashiftPriority < 0 -> return "Negative rotate and perspective instance priority"
                request.maskOperation != null || request.regionRect != null ->
                    return "The rotate and perspective input is a request of its own"
            }
        }
        if (kind == Kind.RENDER) {
            if (invalidFocus(request)) return "A module focus needs an operation, a priority >= 0 and a preview session"
            invalidRegion(request)?.let { return it }
            val maskOp = request.maskOperation
            when {
                maskOp == null -> {
                    if (request.highlightMask) return "A highlight mask preview needs its filmicrgb instance"
                    if (request.retouchScale != 0) return "A wavelet scale display needs its retouch instance"
                }
                maskOp.isEmpty() -> return "An empty mask operation is not a mask preview"
                request.sessionKey.isEmpty() -> return "A mask preview is a preview render and needs a session key"
                // no EDITABLE_OPERATIONS check: the mask button appears for every blending-capable module the
                // engine reports (protocol 11), and dd_host_render_mask fails closed for a missing instance or
                // a module without IOP_FLAGS_SUPPORTS_BLENDING
                request.maskPriority < 0 -> return "Negative mask instance priority"
                request.highlightMask && maskOp != "filmicrgb" -> return "A highlight mask preview needs filmicrgb"
                request.retouchScale !in 0..2 -> return "Unknown wavelet scale display mode"
                request.retouchScale != 0 && maskOp != "retouch" -> return "A wavelet scale display needs retouch"
                request.retouchScale != 0 && (request.highlightMask || request.maskDisplay != 0 || request.regionRect != null) ->
                    return "A wavelet scale display is a whole-preview render of its own"
            }
        }
        return validateCommon(request, writesSidecar)
    }

    private fun invalidExport(export: ExportOptions): String? = when {
        export.format !in EngineProtocol.EXPORT_FORMATS -> "Unsupported export format: ${export.format}"
        export.settings.size > EngineProtocol.MAX_EXPORT_SETTINGS -> "Too many format settings"
        export.settings.any { (key, value) -> key.isEmpty() || value.length > EngineProtocol.MAX_EXPORT_TEXT } ->
            "Invalid format setting"
        export.maxWidth !in 0..EngineProtocol.MAX_EXPORT_DIMENSION || export.maxHeight !in 0..EngineProtocol.MAX_EXPORT_DIMENSION ->
            "Maximum export size out of range"
        export.isScaling && !(export.scaleFactor > 0.0 && export.scaleFactor <= 100.0) -> "Scale factor must be in (0, 100]"
        export.pattern.isBlank() || export.pattern.length > EngineProtocol.MAX_EXPORT_PATTERN -> "Invalid file name pattern"
        else -> null
    }

    private fun validateCommon(request: WorkRequest, writesSidecar: Boolean): String? = when {
        request.protocolVersion != EngineProtocol.VERSION ->
            "Protocol version ${request.protocolVersion} is not supported; this engine speaks ${EngineProtocol.VERSION}"
        !EngineProtocol.REQUEST_ID.matches(request.requestId) -> "Invalid request id"
        !EngineProtocol.EXTENSION.matches(request.rawExtension) -> "Invalid RAW file extension"
        request.maxDimension !in 0..EngineProtocol.MAX_DIMENSION -> "maxDimension must be 0 to ${EngineProtocol.MAX_DIMENSION}"
        request.edits.size > EngineProtocol.MAX_EDITS -> "At most ${EngineProtocol.MAX_EDITS} edits per request"
        request.sessionKey.length > MAX_SESSION_KEY_LENGTH -> "The session key is too long"
        request.workflow !in EngineProtocol.WORKFLOWS -> "Unsupported workflow: ${request.workflow}"
        request.edits.map { it.operation to it.priority }.toSet().size != request.edits.size ->
            "Two edits of the same module instance in one request"
        // A sidecar write without edits and with a sidecar is a baseline-only save (protocol 13): the passed
        // sidecar differs from the on-disk one (rewound or compressed history) and is re-serialized as-is.
        // Without a sidecar and without edits it creates the default sidecar of a RAW that has none.
        // A plain no-op save never reaches the engine (SidecarSaveFlow answers NO_CHANGES first).
        writesSidecar && request.sidecar == null && request.edits.isNotEmpty() ->
            "Edits need the opened sidecar; create the default sidecar first and pass it back"
        else -> request.edits.firstNotNullOfOrNull(::invalidEdit)
    }

    /**
     * darktable writes xmpMM:DerivedFrom from the RAW's file name, so the staged copy keeps the real name
     * when it is safe to use as a single path component; otherwise (and for old clients) `image.<ext>`.
     */
    private fun stagedName(request: WorkRequest): String {
        val name = request.rawName
        val safe = name.isNotEmpty() && name.length <= MAX_NAME_LENGTH && name != "." && name != ".." &&
            name.none { it == '/' || it == '\\' || it.isISOControl() } &&
            name.substringAfterLast('.', "").equals(request.rawExtension, ignoreCase = true)
        return if (safe) name else "image.${request.rawExtension}"
    }

    private fun invalidEdit(edit: WorkEdit): String? = when {
        edit.operation !in EngineProtocol.EDITABLE_OPERATIONS -> "Unsupported edit operation: ${edit.operation}"
        edit.priority < 0 -> "Negative instance priority"
        edit.params.isEmpty() || edit.params.size > EngineProtocol.MAX_PARAMS_BYTES -> "Invalid edit parameter size"
        edit.name != null && edit.name.length > 127 -> "Invalid instance label"
        edit.blend != null && edit.blend.size != BlendParams.SIZE -> "Invalid blend parameter size"
        edit.masks != null && edit.blend == null -> "Mask forms require blend params"
        edit.masks != null && edit.masks.size > EngineProtocol.MAX_MASK_BYTES -> "Invalid mask forms size"
        else -> null
    }

    /** A mask edit goes through dd_host_set_module_mask; a plain edit through dd_host_set_module_params. */
    private fun applyEdit(handle: Long, edit: WorkEdit): NativeResult =
        if (edit.blend != null || edit.masks != null)
            bridge.setModuleMask(handle, edit.operation, edit.priority, edit.params, edit.enabled, edit.name, edit.blend, edit.masks)
        else bridge.setModuleParams(handle, edit.operation, edit.priority, edit.params, edit.enabled, edit.name)

    private fun sameBytes(a: ByteArray?, b: ByteArray?): Boolean =
        (a == null && b == null) || (a != null && b != null && a.contentEquals(b))

    private fun copy(source: InputStream, destination: File) {
        source.use { input -> destination.outputStream().use { input.copyTo(it) } }
    }

    private companion object {
        /** Leaves room for the `.xmp` suffix within the usual 255-byte file name limit. */
        const val MAX_NAME_LENGTH = 200
        const val MAX_SESSION_KEY_LENGTH = 4096
        const val SESSION_DIRECTORY = ".session" // not a valid request id, so no clash
    }
}
