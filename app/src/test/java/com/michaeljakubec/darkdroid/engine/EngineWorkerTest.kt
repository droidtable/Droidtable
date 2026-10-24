// SPDX-License-Identifier: GPL-3.0-or-later
package com.michaeljakubec.darkdroid.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File

class EngineWorkerTest {
    @get:Rule
    val temp = TemporaryFolder()

    private lateinit var staging: File
    private var unusable = false
    private var prepareFailures = 0

    private val files = object : EngineFiles {
        override fun prepare(): EngineDirectories {
            if (prepareFailures > 0) {
                prepareFailures--
                throw EngineStartupException(listOf(EngineDiagnostic("resource-missing", "cameras.xml is missing")))
            }
            return EngineDirectories(File("/share/darktable"), File("/modules"))
        }

        override fun newPrivateDirectories(runId: String) =
            PrivateDirectories(File("/run/config"), File("/run/cache"), File("/run/tmp"))

        override fun cleanupRuns() {}
    }

    private class FakeBridge : NativeBridge {
        var initializeStatus = 0
        var openStatus = 0
        var renderStatus = 0
        val calls = mutableListOf<String>()
        var stagedRaw: String? = null
        var stagedSidecar: String? = null

        private fun result(status: Int, stage: Int = 0, handle: Long = 0) =
            NativeResult(status, stage, 0, if (status == 0) "" else "native failure $status", handle)

        override fun initialize(config: String, cache: String, temporary: String, resources: String, modules: String): NativeResult {
            calls += "initialize"
            return result(initializeStatus, 1)
        }

        override fun open(raw: String, sidecar: String): NativeResult {
            calls += "open"
            stagedRaw = File(raw).readText()
            stagedSidecar = File(sidecar).readText()
            assertTrue(File(raw).name.startsWith("image.") && File(sidecar).name == File(raw).name + ".xmp")
            return result(openStatus, 6, handle = 7)
        }

        override fun render(handle: Long, output: String, maxDimension: Int): NativeResult {
            calls += "render:$handle:$maxDimension"
            if (renderStatus == 0) File(output).writeText("PNG-DATA")
            return result(renderStatus, 7)
        }

        override fun close(handle: Long): NativeResult {
            calls += "close:$handle"
            return result(0)
        }

        override fun shutdown() = result(0)
    }

    private val bridge = FakeBridge()
    private lateinit var worker: EngineWorker

    @Before
    fun setUp() {
        staging = File(temp.root, "requests")
        worker = EngineWorker(files, bridge, staging) { unusable = true }
    }

    private fun request(
        id: String = "req-1",
        extension: String = "CR2",
        version: Int = EngineProtocol.VERSION,
        max: Int = 2048,
        output: ByteArrayOutputStream = ByteArrayOutputStream(),
    ) = WorkRequest(
        version, id, extension, ByteArrayInputStream("RAW".toByteArray()),
        ByteArrayInputStream("XMP".toByteArray()), output, max,
    )

    @Test
    fun rendersAndDeliversTheImageThenCleansUp() {
        val output = ByteArrayOutputStream()
        val result = worker.handle(request(output = output))
        assertEquals(EngineOutcome.SUCCESS, result.outcome)
        assertEquals("PNG-DATA", output.toString())
        assertEquals("RAW", bridge.stagedRaw)
        assertEquals("XMP", bridge.stagedSidecar)
        assertEquals(listOf("initialize", "open", "render:7:2048", "close:7"), bridge.calls)
        assertTrue(staging.listFiles()!!.isEmpty())
    }

    @Test
    fun initializesTheEngineOnlyOnce() {
        worker.handle(request("a"))
        worker.handle(request("b"))
        assertEquals(1, bridge.calls.count { it == "initialize" })
    }

    @Test
    fun rejectsInvalidRequestsWithoutTouchingTheEngine() {
        val invalid = listOf(
            request(id = "../evil"), request(id = ""), request(extension = "c/r2"), request(extension = ""),
            request(version = 2), request(max = -1), request(max = 40000),
        )
        invalid.forEach { assertEquals(EngineOutcome.INVALID_REQUEST, worker.handle(it).outcome) }
        assertTrue(bridge.calls.isEmpty())
    }

    @Test
    fun anUnsupportedHistoryIsANativeErrorAndNeverRenders() {
        bridge.openStatus = 9
        val result = worker.handle(request())
        assertEquals(EngineOutcome.NATIVE_ERROR, result.outcome)
        assertEquals(9, result.status)
        assertEquals(6, result.stage)
        assertFalse(bridge.calls.any { it.startsWith("render") })
        assertTrue(staging.listFiles()!!.isEmpty())
        assertFalse(unusable)
    }

    @Test
    fun aFailedRenderStillClosesTheImage() {
        bridge.renderStatus = 11
        val output = ByteArrayOutputStream()
        val result = worker.handle(request(output = output))
        assertEquals(EngineOutcome.NATIVE_ERROR, result.outcome)
        assertTrue(bridge.calls.contains("close:7"))
        assertEquals(0, output.size())
    }

    @Test
    fun aFailedInitializationMakesTheEngineUnusable() {
        bridge.initializeStatus = 4
        assertEquals(EngineOutcome.NATIVE_ERROR, worker.handle(request("a")).outcome)
        assertTrue(unusable)
        assertEquals(EngineOutcome.ENGINE_UNUSABLE, worker.handle(request("b")).outcome)
        assertEquals(1, bridge.calls.size)
    }

    @Test
    fun anUnwritableOutputIsRejectedBeforeAnyWork() {
        val result = worker.handle(
            WorkRequest(
                EngineProtocol.VERSION, "req-1", "CR2", ByteArrayInputStream(ByteArray(1)),
                ByteArrayInputStream(ByteArray(1)), ByteArrayOutputStream(), 1024, outputWritable = { false },
            ),
        )
        assertEquals(EngineOutcome.IO_ERROR, result.outcome)
        assertTrue(bridge.calls.isEmpty())
    }

    @Test
    fun reportsEveryStageToTheFaultHook() {
        val stages = mutableListOf<String>()
        val hooked = EngineWorker(files, bridge, staging, faults = { stages += it }) { unusable = true }
        hooked.handle(request())
        assertEquals(listOf("initialize", "stage", "open", "render", "deliver"), stages)
    }

    @Test
    fun missingEngineFilesAreReportedAndRetried() {
        prepareFailures = 1
        val first = worker.handle(request("a"))
        assertEquals(EngineOutcome.STARTUP_ERROR, first.outcome)
        assertTrue(first.message.contains("cameras.xml"))
        assertFalse(unusable)
        assertEquals(EngineOutcome.SUCCESS, worker.handle(request("b")).outcome)
    }
}
