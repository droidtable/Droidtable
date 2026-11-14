// SPDX-License-Identifier: GPL-3.0-or-later
package darkdroid.engine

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
)

/** One module edit: complete native params of an existing instance (see EngineEdit.aidl). */
class WorkEdit(
    val operation: String, val priority: Int, val params: ByteArray, val enabled: Boolean = true,
    val name: String? = null,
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
    ) {
        val applied = HashMap<Pair<String, Int>, WorkEdit>()
    }

    private enum class Kind { RENDER, SIDECAR, EXPORT, INFO }

    fun handle(request: WorkRequest): WorkResult = serve(request, Kind.RENDER)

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
     */
    @Synchronized
    fun handleSessionInfo(request: WorkRequest): WorkResult {
        val id = request.requestId
        if (request.protocolVersion != EngineProtocol.VERSION || !EngineProtocol.REQUEST_ID.matches(id) ||
            !EngineProtocol.EXTENSION.matches(request.rawExtension) || request.sessionKey.isEmpty() ||
            request.sessionKey.length > MAX_SESSION_KEY_LENGTH || request.workflow !in EngineProtocol.WORKFLOWS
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
                val box = request.pickBox
                if (box != null) {
                    if (box.size != 4 || box.any { it < 0.0 || it > 1.0 } || box[2] <= box[0] || box[3] <= box[1]) {
                        return WorkResult(id, EngineOutcome.INVALID_REQUEST, message = "Invalid pick box")
                    }
                    val auto = when (request.pickTarget) {
                        EngineProtocol.PICK_EXPOSURE -> bridge.exposureAuto(current.handle, box, request.targetLightness)
                        EngineProtocol.PICK_CB_WHITE_FULCRUM -> bridge.colorBalanceAuto(current.handle, box, CB_FULCRUM_WHITE)
                        EngineProtocol.PICK_CB_GRAY_FULCRUM -> bridge.colorBalanceAuto(current.handle, box, CB_FULCRUM_GRAY)
                        in EngineProtocol.PICK_CH_HUE -> bridge.hueAuto(current.handle, box)
                        else -> return WorkResult(id, EngineOutcome.INVALID_REQUEST, message = "Unknown pick target: ${request.pickTarget}")
                    }
                    if (!auto.ok) {
                        WorkResult(id, EngineOutcome.NATIVE_ERROR, auto.status, auto.stage, auto.nativeCode, auto.message)
                    } else {
                        WorkResult(id, EngineOutcome.SUCCESS, autoValue = auto.value)
                    }
                } else if (request.pickTarget != null) {
                    return WorkResult(id, EngineOutcome.INVALID_REQUEST, message = "A pick target needs a pick box")
                } else {
                    val defaults = bridge.lensDefaults(current.handle)
                    if (!defaults.ok) {
                        WorkResult(id, EngineOutcome.NATIVE_ERROR, defaults.status, defaults.stage, defaults.nativeCode, defaults.message)
                    } else {
                        WorkResult(id, EngineOutcome.SUCCESS, lensFound = defaults.found, lensParams = defaults.params)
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
        if (!opened.ok) return nativeError(id, opened)
        try {
            if (request.edits.isNotEmpty()) faults.at("edit")
            var appliedEdits = 0
            for (edit in request.edits) {
                val applied = bridge.setModuleParams(opened.handle, edit.operation, edit.priority, edit.params, edit.enabled, edit.name)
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
        val delivered = deliver(id, product, request.output)
        return if (delivered.outcome == EngineOutcome.SUCCESS) WorkResult(id, delivered.outcome, outputName = outputName) else delivered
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

        val changed = request.edits.filter { edit ->
            val previous = current.applied[edit.operation to edit.priority]
            previous == null || previous.enabled != edit.enabled || !previous.params.contentEquals(edit.params) ||
                previous.name != edit.name
        }
        if (changed.isNotEmpty()) faults.at("edit")
        for (edit in changed) {
            val applied = bridge.setModuleParams(current.handle, edit.operation, edit.priority, edit.params, edit.enabled, edit.name)
            if (applied.status != NativeStatus.NO_CHANGES && !applied.ok) {
                closeSession()
                return nativeError(id, applied)
            }
            current.applied[edit.operation to edit.priority] = edit
        }
        faults.at("render")
        val png = File(current.directory, "render.png")
        try {
            val produced = bridge.renderPreview(current.handle, png.path, request.maxDimension)
            if (!produced.ok) {
                closeSession()
                return nativeError(id, produced)
            }
            faults.at("deliver")
            return deliver(id, png, request.output)
        } finally {
            png.delete()
        }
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
            return nativeError(id, opened)
        }
        return Session(request.sessionKey, name, sidecarBytes, request.workflow, directory, opened.handle).also { session = it }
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

    private fun deliver(id: String, product: File, output: OutputStream): WorkResult = try {
        product.inputStream().use { it.copyTo(output) }
        output.flush()
        WorkResult(id, EngineOutcome.SUCCESS)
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
        writesSidecar && request.sidecar != null && request.edits.isEmpty() -> "A sidecar write needs an edit"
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
        else -> null
    }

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
