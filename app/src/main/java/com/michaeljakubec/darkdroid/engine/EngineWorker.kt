// SPDX-License-Identifier: GPL-3.0-or-later
package com.michaeljakubec.darkdroid.engine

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
    val sidecar: InputStream,
    val output: OutputStream,
    val maxDimension: Int,
    /** Says whether [output] can be written; checked before any work is done. */
    val outputWritable: () -> Boolean = { true },
)

class WorkResult(
    val requestId: String,
    val outcome: String,
    val status: Int = 0,
    val stage: Int = 0,
    val nativeCode: Int = 0,
    val message: String = "",
)

/**
 * Test hook (debug builds only): lets a test end or stall the engine process at a named stage
 * (`initialize`, `stage`, `open`, `render`, `deliver`) to exercise death and timeout handling.
 */
fun interface FaultInjector {
    fun at(stage: String)

    companion object {
        val None = FaultInjector { }
    }
}

/**
 * Runs in the `:engine` process. Initializes darktable once, then serves one request at a time:
 * stage the inputs privately, open, render, close, deliver the PNG. The originals are only read.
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

    @Synchronized
    fun handle(request: WorkRequest): WorkResult {
        val id = request.requestId
        validate(request)?.let { return WorkResult(id, EngineOutcome.INVALID_REQUEST, message = it) }
        if (!request.outputWritable()) {
            return WorkResult(id, EngineOutcome.IO_ERROR, message = "The output is not writable; nothing was rendered")
        }
        if (unusable) {
            return WorkResult(id, EngineOutcome.ENGINE_UNUSABLE, message = "The engine is restarting; retry.")
        }
        if (!initialized) initialize(id)?.let { return it }

        val directory = File(stagingRoot, id)
        try {
            if (!directory.mkdirs()) {
                return WorkResult(id, EngineOutcome.IO_ERROR, message = "Cannot create staging directory $directory")
            }
            val raw = File(directory, "image.${request.rawExtension}")
            val sidecar = File(directory, "image.${request.rawExtension}.xmp")
            val png = File(directory, "render.png")
            faults.at("stage")
            try {
                copy(request.raw, raw)
                copy(request.sidecar, sidecar)
            } catch (e: IOException) {
                return WorkResult(id, EngineOutcome.IO_ERROR, message = "Cannot stage the inputs: ${e.message}")
            }
            return renderStaged(request, raw, sidecar, png)
        } finally {
            directory.deleteRecursively()
        }
    }

    private fun renderStaged(request: WorkRequest, raw: File, sidecar: File, png: File): WorkResult {
        val id = request.requestId
        faults.at("open")
        val opened = bridge.open(raw.path, sidecar.path)
        if (!opened.ok) return nativeError(id, opened)
        try {
            faults.at("render")
            val rendered = bridge.render(opened.handle, png.path, request.maxDimension)
            if (!rendered.ok) return nativeError(id, rendered)
        } finally {
            bridge.close(opened.handle)
        }
        faults.at("deliver")
        return try {
            png.inputStream().use { it.copyTo(request.output) }
            request.output.flush()
            WorkResult(id, EngineOutcome.SUCCESS)
        } catch (e: IOException) {
            WorkResult(id, EngineOutcome.IO_ERROR, message = "Cannot deliver the rendered image: ${e.message}")
        }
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

    private fun validate(request: WorkRequest): String? = when {
        request.protocolVersion != EngineProtocol.VERSION ->
            "Protocol version ${request.protocolVersion} is not supported; this engine speaks ${EngineProtocol.VERSION}"
        !EngineProtocol.REQUEST_ID.matches(request.requestId) -> "Invalid request id"
        !EngineProtocol.EXTENSION.matches(request.rawExtension) -> "Invalid RAW file extension"
        request.maxDimension !in 0..EngineProtocol.MAX_DIMENSION -> "maxDimension must be 0 to ${EngineProtocol.MAX_DIMENSION}"
        else -> null
    }

    private fun copy(source: InputStream, destination: File) {
        source.use { input -> destination.outputStream().use { input.copyTo(it) } }
    }
}
