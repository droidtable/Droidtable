// SPDX-License-Identifier: GPL-3.0-or-later
package com.michaeljakubec.darkdroid.engine

import android.app.Service
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.os.IBinder
import android.os.ParcelFileDescriptor
import android.os.Process
import android.system.Os
import android.system.OsConstants
import android.util.Log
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
            executor.execute { serve(received, callback) }
        }
    }

    private fun serve(request: RenderRequest?, callback: IEngineCallback) {
        val id = request?.requestId ?: ""
        val result = try {
            handle(request)
        } catch (t: Throwable) {
            Log.e(TAG, "Request $id failed unexpectedly", t)
            WorkResult(id, EngineOutcome.IO_ERROR, message = "Unexpected engine error: $t")
        } finally {
            listOf(request?.raw, request?.sidecar, request?.output).forEach { closeQuietly(it) }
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

    private fun handle(request: RenderRequest?): WorkResult {
        val id = request?.requestId ?: ""
        if (request == null || request.raw == null || request.sidecar == null || request.output == null) {
            return WorkResult(id, EngineOutcome.INVALID_REQUEST, message = "Request, raw, sidecar and output are required")
        }
        val engine = try {
            worker ?: createWorker().also { worker = it }
        } catch (t: Throwable) {
            return WorkResult(
                id, EngineOutcome.STARTUP_ERROR,
                message = "The native engine library cannot be loaded: $t. Reinstall the app built with the engine package.",
            )
        }
        return engine.handle(
            WorkRequest(
                protocolVersion = request.protocolVersion,
                requestId = request.requestId ?: "",
                rawExtension = request.rawExtension ?: "",
                raw = ParcelFileDescriptor.AutoCloseInputStream(request.raw),
                sidecar = ParcelFileDescriptor.AutoCloseInputStream(request.sidecar),
                output = ParcelFileDescriptor.AutoCloseOutputStream(request.output),
                maxDimension = request.maxDimension,
                outputWritable = { isWritable(request.output) },
            ),
        )
    }

    /** A read-only descriptor can never receive the image, so say so before rendering for 20 seconds. */
    private fun isWritable(descriptor: ParcelFileDescriptor): Boolean = try {
        Os.fcntlInt(descriptor.fileDescriptor, OsConstants.F_GETFL, 0) and OsConstants.O_ACCMODE != OsConstants.O_RDONLY
    } catch (_: Exception) {
        true
    }

    private fun createWorker(): EngineWorker {
        val root = File(noBackupFilesDir, "darkdroid")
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
        const val TAG = "DarkdroidEngine"
    }
}
