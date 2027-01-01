// SPDX-License-Identifier: GPL-3.0-or-later
package droidtable.engine

import android.app.Service
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.os.IBinder
import android.os.Parcelable
import android.os.ParcelFileDescriptor
import android.os.Process
import android.system.Os
import android.system.OsConstants
import android.util.Log
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.Executors

/**
 * The darktable engine, in its own process (`:engine`, see the manifest). All native code and all
 * native handles live here. A native fatal exit ends only this process; the client sees the binder
 * death and fails the active request.
 */
class EngineService : Service() {
    private val executor = Executors.newSingleThreadExecutor()
    private var worker: EngineWorker? = null
    private var restartRequested = false

    override fun onBind(intent: Intent?): IBinder = binder

    override fun onDestroy() {
        executor.shutdown()
        super.onDestroy()
    }

    private val binder = object : IEngineService.Stub() {
        override fun getProtocolVersion(): Int = EngineProtocol.VERSION

        override fun getProcessId(): Int = Process.myPid()

        override fun render(request: RenderRequest?, callback: IEngineCallback?) {
            if (callback == null) return
            val received = request
            executor.execute {
                serve(received?.requestId, listOf(received?.raw, received?.sidecar, received?.output), callback) {
                    handle(received, writesSidecar = false)
                }
            }
        }

        override fun writeSidecar(request: SidecarRequest?, callback: IEngineCallback?) {
            if (callback == null) return
            val received = request
            executor.execute {
                serve(received?.requestId, listOf(received?.raw, received?.sidecar, received?.output), callback) {
                    handle(received, writesSidecar = true)
                }
            }
        }

        override fun exportImage(request: ExportRequest?, callback: IEngineCallback?) {
            if (callback == null) return
            val received = request
            executor.execute {
                serve(received?.requestId, listOf(received?.raw, received?.sidecar, received?.output), callback) {
                    handle(received, writesSidecar = false)
                }
            }
        }

        override fun sessionInfo(request: InfoRequest?, callback: IEngineCallback?) {
            if (callback == null) return
            val received = request
            executor.execute {
                serve(received?.requestId, listOf(received?.raw, received?.sidecar), callback) {
                    handleInfo(received)
                }
            }
        }
    }

    private fun serve(
        incomingId: String?,
        descriptors: List<ParcelFileDescriptor?>,
        callback: IEngineCallback,
        work: () -> WorkResult,
    ) {
        val id = incomingId ?: ""
        val result = try {
            work()
        } catch (t: Throwable) {
            Log.e(TAG, "Request $id failed unexpectedly", t)
            WorkResult(id, EngineOutcome.IO_ERROR, message = "Unexpected engine error: $t")
        } finally {
            descriptors.forEach { closeQuietly(it) }
        }
        Log.i(TAG, "Request $id: ${result.outcome} status=${result.status} stage=${result.stage} ${result.message} [${processStats()}]")
        try {
            callback.onResult(
                EngineResult().apply {
                    protocolVersion = EngineProtocol.VERSION
                    requestId = result.requestId
                    outcome = result.outcome
                    status = result.status
                    stage = result.stage
                    nativeCode = result.nativeCode
                    message = result.message
                    outputName = result.outputName
                    lensFound = result.lensFound
                    lensParams = result.lensParams
                    autoValue = result.autoValue
                    maskGeometry = result.maskGeometry
                    blendingOperations = result.blendingOps
                    moduleDefaults = result.moduleDefaults
                    pickStats = result.pickStats
                    focusFrame = result.focusFrame
                    regionRect = result.regionRect
                    retouchLevels = result.retouchLevels
                    fullSize = result.fullSize
                    imageOptions = result.imageOptions
                    ashiftInput = result.ashiftInput
                    ashiftPoints = result.ashiftPoints
                },
            )
        } catch (e: Exception) {
            Log.w(TAG, "The client of request $id is gone", e)
        }
        if (restartRequested) {
            // darktable is unusable in this process; a fresh one initializes cleanly. A oneway
            // callback has no acknowledgement, so give Binder a moment to deliver the result.
            Thread.sleep(300)
            Process.killProcess(Process.myPid())
        }
    }

    /** All request kinds carry the same inputs; the edits' use, the export options and the output's content differ. */
    private fun handle(request: Parcelable?, writesSidecar: Boolean): WorkResult {
        val fields = when (request) {
            is RenderRequest -> RequestFields(
                request.protocolVersion, request.requestId, request.rawExtension, request.raw, request.sidecar,
                request.output, request.maxDimension, request.edits, request.rawName, request.sessionKey, request.workflow,
            )
            is SidecarRequest -> RequestFields(
                request.protocolVersion, request.requestId, request.rawExtension, request.raw, request.sidecar,
                request.output, 0, request.edits, request.rawName, null, request.workflow,
            )
            is ExportRequest -> RequestFields(
                request.protocolVersion, request.requestId, request.rawExtension, request.raw, request.sidecar,
                request.output, 0, null, request.rawName, null, request.workflow, exportOptions(request),
            )
            else -> null
        }
        val id = fields?.requestId ?: ""
        if (fields == null || fields.raw == null || fields.output == null) {
            return WorkResult(id, EngineOutcome.INVALID_REQUEST, message = "Request, raw and output are required")
        }
        if (request is ExportRequest && fields.export == null) {
            return WorkResult(id, EngineOutcome.INVALID_REQUEST, message = "Export format, settings and pattern are required")
        }
        val engine = try {
            worker ?: createWorker().also { worker = it }
        } catch (t: Throwable) {
            return WorkResult(
                id, EngineOutcome.STARTUP_ERROR,
                message = "The native engine library cannot be loaded: $t. Reinstall the app built with the engine package.",
            )
        }
        val work = WorkRequest(
            protocolVersion = fields.protocolVersion,
            requestId = fields.requestId ?: "",
            rawExtension = fields.rawExtension ?: "",
            raw = ParcelFileDescriptor.AutoCloseInputStream(fields.raw),
            sidecar = fields.sidecar?.let { ParcelFileDescriptor.AutoCloseInputStream(it) },
            output = ParcelFileDescriptor.AutoCloseOutputStream(fields.output),
            maxDimension = fields.maxDimension,
            outputWritable = { isWritable(fields.output) },
            rawName = fields.rawName ?: "",
            sessionKey = fields.sessionKey ?: "",
            edits = fields.edits?.map {
                WorkEdit(it.operation ?: "", it.priority, it.params ?: ByteArray(0), it.enabled, it.name, it.blend, it.masks)
            }.orEmpty(),
            export = fields.export,
            workflow = fields.workflow ?: "",
            maskOperation = (request as? RenderRequest)?.maskOperation?.takeUnless { it.isEmpty() },
            maskPriority = (request as? RenderRequest)?.maskPriority ?: 0,
            highlightMask = (request as? RenderRequest)?.highlightMask ?: false,
            maskDisplay = (request as? RenderRequest)?.maskDisplay ?: 0,
            focusOperation = (request as? RenderRequest)?.focusOperation?.takeUnless { it.isEmpty() },
            focusPriority = (request as? RenderRequest)?.focusPriority ?: 0,
            regionRect = (request as? RenderRequest)?.regionRect,
            regionWidth = (request as? RenderRequest)?.regionWidth ?: 0,
            retouchScale = (request as? RenderRequest)?.retouchScale ?: 0,
            embeddedPreview = (request as? RenderRequest)?.embeddedPreview ?: false,
            ashiftInput = (request as? RenderRequest)?.ashiftInput ?: false,
            ashiftPriority = (request as? RenderRequest)?.ashiftPriority ?: 0,
        )
        return when {
            request is ExportRequest -> engine.handleExport(work)
            writesSidecar -> engine.handleSidecar(work)
            else -> engine.handle(work)
        }
    }

    /** A session info request has no output file; it is answered from the open preview session. */
    private fun handleInfo(request: InfoRequest?): WorkResult {
        val id = request?.requestId ?: ""
        if (request == null || request.raw == null) {
            return WorkResult(id, EngineOutcome.INVALID_REQUEST, message = "Request and raw are required")
        }
        val engine = try {
            worker ?: createWorker().also { worker = it }
        } catch (t: Throwable) {
            return WorkResult(
                id, EngineOutcome.STARTUP_ERROR,
                message = "The native engine library cannot be loaded: $t. Reinstall the app built with the engine package.",
            )
        }
        val work = WorkRequest(
            protocolVersion = request.protocolVersion,
            requestId = id,
            rawExtension = request.rawExtension ?: "",
            raw = ParcelFileDescriptor.AutoCloseInputStream(request.raw),
            sidecar = request.sidecar?.let { ParcelFileDescriptor.AutoCloseInputStream(it) },
            output = ByteArrayOutputStream(),
            maxDimension = 0,
            outputWritable = { true },
            rawName = request.rawName ?: "",
            sessionKey = request.sessionKey ?: "",
            workflow = request.workflow ?: "",
            pickBox = request.pickBox,
            pickTarget = request.pickTarget,
            targetLightness = request.targetLightness,
            maskGeometryGrid = request.maskGeometryGrid,
            geometryOperation = request.geometryOperation?.takeUnless { it.isEmpty() },
            geometryPriority = request.geometryPriority,
            pickPriority = request.pickPriority,
            pickOperation = request.pickOperation?.takeUnless { it.isEmpty() },
            defaultsOperation = request.defaultsOperation?.takeUnless { it.isEmpty() },
            defaultsPriority = request.defaultsPriority,
            focusOperation = request.focusOperation?.takeUnless { it.isEmpty() },
            focusPriority = request.focusPriority,
            imageOptions = request.imageOptions,
            ashiftPoints = request.ashiftPoints,
            ashiftDirection = request.ashiftDirection,
            ashiftPriority = request.ashiftPriority,
            edits = request.edits?.map {
                WorkEdit(it.operation ?: "", it.priority, it.params ?: ByteArray(0), it.enabled, it.name, it.blend, it.masks)
            }.orEmpty(),
        )
        return engine.handleSessionInfo(work)
    }

    /** `null` when a required field is missing or the setting keys and values do not pair up. */
    private fun exportOptions(request: ExportRequest): ExportOptions? {
        val keys = request.settingKeys ?: emptyArray()
        val values = request.settingValues ?: emptyArray()
        if (request.format == null || request.pattern == null || keys.size != values.size ||
            keys.any { it == null } || values.any { it == null }
        ) return null
        return ExportOptions(
            request.format, keys.zip(values), request.maxWidth, request.maxHeight, request.isScaling,
            request.scaleFactor, request.upscale, request.highQuality, request.iccType, request.iccIntent, request.pattern,
        )
    }

    private class RequestFields(
        val protocolVersion: Int,
        val requestId: String?,
        val rawExtension: String?,
        val raw: ParcelFileDescriptor?,
        val sidecar: ParcelFileDescriptor?,
        val output: ParcelFileDescriptor?,
        val maxDimension: Int,
        val edits: Array<EngineEdit>?,
        val rawName: String?,
        val sessionKey: String?,
        val workflow: String?,
        val export: ExportOptions? = null,
    )

    /** A read-only descriptor can never receive the image, so say so before rendering for 20 seconds. */
    private fun isWritable(descriptor: ParcelFileDescriptor): Boolean = try {
        Os.fcntlInt(descriptor.fileDescriptor, OsConstants.F_GETFL, 0) and OsConstants.O_ACCMODE != OsConstants.O_RDONLY
    } catch (_: Exception) {
        true
    }

    private fun createWorker(): EngineWorker {
        val root = File(noBackupFilesDir, "droidtable")
        val debuggable = applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0
        return EngineWorker(
            resources = EngineResources.forContext(this),
            bridge = NativeEngine,
            stagingRoot = File(root, "requests"),
            onUnusable = { restartRequested = true },
            faults = if (debuggable) FileFaultInjector(File(root, "fault.txt")) else FaultInjector.None,
        )
    }

    /** Memory, descriptors and threads of this process, to spot leaks across requests. */
    private fun processStats(): String {
        val status = try {
            File("/proc/self/status").readLines()
        } catch (_: Exception) {
            emptyList()
        }
        fun value(key: String) = status.firstOrNull { it.startsWith("$key:") }?.substringAfter(':')?.trim()
            ?.substringBefore(' ') ?: "?"
        val descriptors = File("/proc/self/fd").list()?.size ?: -1
        return "pid=${Process.myPid()} rssKiB=${value("VmRSS")} peakKiB=${value("VmHWM")} " +
            "threads=${value("Threads")} fds=$descriptors"
    }

    private fun closeQuietly(descriptor: ParcelFileDescriptor?) {
        try {
            descriptor?.close()
        } catch (_: Exception) {
        }
    }

    private companion object {
        const val TAG = "DroidtableEngine"
    }
}
