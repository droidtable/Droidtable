// SPDX-License-Identifier: GPL-3.0-or-later
package droidtable.engine

import droidtable.storage.BlendParams
import droidtable.storage.CirclePoint
import droidtable.storage.MaskForm
import droidtable.storage.MaskPoints
import droidtable.storage.MaskType
import droidtable.storage.Masks
import droidtable.storage.SidecarVersions
import droidtable.storage.SidecarVersionsTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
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
        var openMessage: String? = null
        var renderStatus = 0
        var setParamsStatus = 0
        val enabledStates = mutableListOf<Boolean>()
        var writeStatus = 0
        val calls = mutableListOf<String>()
        var stagedRaw: String? = null
        var stagedSidecar: String? = null
        var stagedName: String? = null

        private fun result(status: Int, stage: Int = 0, handle: Long = 0) =
            NativeResult(status, stage, 0, if (status == 0) "" else "native failure $status", handle)

        override fun initialize(config: String, cache: String, temporary: String, resources: String, modules: String): NativeResult {
            calls += "initialize"
            return result(initializeStatus, 1)
        }

        var openedWithoutSidecar = false

        override fun open(raw: String, sidecar: String?): NativeResult {
            calls += "open"
            stagedRaw = File(raw).readText()
            stagedSidecar = sidecar?.let { File(it).readText() }
            openedWithoutSidecar = sidecar == null
            stagedName = File(raw).name
            if (sidecar != null) assertEquals(File(raw).name + ".xmp", File(sidecar).name)
            val r = result(openStatus, 6, handle = 7)
            return openMessage?.let { NativeResult(r.status, r.stage, r.nativeCode, it, r.handle) } ?: r
        }

        override fun render(handle: Long, output: String, maxDimension: Int): NativeResult {
            calls += "render:$handle:$maxDimension"
            if (renderStatus == 0) File(output).writeText("PNG-DATA")
            return result(renderStatus, 7)
        }

        override fun renderPreview(handle: Long, output: String, maxDimension: Int): NativeResult {
            calls += "preview:$handle:$maxDimension"
            if (renderStatus == 0) File(output).writeText("PREVIEW-DATA")
            return result(renderStatus, 7)
        }

        override fun renderMask(handle: Long, operation: String, priority: Int, output: String, maxDimension: Int, maskDisplay: Int): NativeResult {
            calls += "mask:$handle:$operation:$priority:$maxDimension:$maskDisplay"
            if (renderStatus == 0) File(output).writeText("MASK-DATA")
            return result(renderStatus, 7)
        }

        var lensDefaultsFound = false
        var lensDefaultsParams = ByteArray(0)

        override fun lensDefaults(handle: Long): NativeLensResult {
            calls += "lensDefaults"
            return NativeLensResult(0, 0, 0, "", lensDefaultsFound, lensDefaultsParams)
        }

        var exposureAutoEv = 1.25

        override fun exposureAuto(handle: Long, box: DoubleArray, targetL: Double): NativeValueResult {
            calls += "exposureAuto:${box.joinToString(",")}:$targetL"
            return NativeValueResult(0, 0, 0, "", exposureAutoEv)
        }

        var colorBalanceValue = 0.5
        var hueValue = 0.25

        override fun colorBalanceAuto(handle: Long, box: DoubleArray, fulcrum: Int): NativeValueResult {
            calls += "colorBalanceAuto:${box.joinToString(",")}:$fulcrum"
            return NativeValueResult(0, 0, 0, "", colorBalanceValue)
        }

        override fun hueAuto(handle: Long, box: DoubleArray): NativeValueResult {
            calls += "hueAuto:${box.joinToString(",")}"
            return NativeValueResult(0, 0, 0, "", hueValue)
        }

        var agxPickStatus = 0

        override fun agxPick(handle: Long, box: DoubleArray, priority: Int, stat: Int): NativeValueResult {
            calls += "agxPick:${box.joinToString(",")}:$priority:$stat"
            if (agxPickStatus != 0) return NativeValueResult(agxPickStatus, 7, 0, "pick failure", 0.0)
            return NativeValueResult(0, 0, 0, "", 0.1 * (stat + 1))
        }

        var effectiveExposureEv = 0.7

        override fun moduleDefaults(handle: Long, operation: String, priority: Int): NativeLensResult {
            calls += if (priority == 0) "moduleDefaults:$operation" else "moduleDefaults:$operation:$priority"
            return NativeLensResult(0, 0, 0, "", true, ByteArray(116) { 7 })
        }

        override fun pickStats(handle: Long, operation: String, priority: Int, box: DoubleArray): NativeFloatsResult {
            calls += "pickStats:$operation:$priority:${box.joinToString(",")}"
            return NativeFloatsResult(0, 0, 0, "", FloatArray(EngineProtocol.PICK_STATS_COUNT) { it * 0.1f })
        }

        var retouchScaleStatus = 0

        override fun renderRetouchScale(handle: Long, priority: Int, autoLevels: Boolean, output: String, maxDimension: Int): NativeFloatsResult {
            calls += "retouchScale:$priority:$autoLevels:$maxDimension"
            if (retouchScaleStatus != 0) return NativeFloatsResult(retouchScaleStatus, 7, 0, "scale failure", FloatArray(0))
            File(output).writeText("SCALE-DATA")
            return NativeFloatsResult(0, 0, 0, "", if (autoLevels) floatArrayOf(-0.5f, 0.1f, 0.9f) else floatArrayOf(-3f, 0f, 3f))
        }

        var fullSizeStatus = 0
        // counted, not in [calls]: it follows every normal preview and would clutter the call sequences
        var fullSizeQueries = 0

        override fun previewFullSize(handle: Long): NativeFloatsResult {
            fullSizeQueries++
            if (fullSizeStatus != 0) return NativeFloatsResult(fullSizeStatus, 7, 0, "no size", FloatArray(0))
            return NativeFloatsResult(0, 0, 0, "", floatArrayOf(6000f, 4000f))
        }

        override fun renderFilmicMask(handle: Long, priority: Int, output: String, maxDimension: Int): NativeResult {
            calls += "renderFilmicMask:$priority:$maxDimension"
            File(output).writeText("FILMIC-MASK-DATA")
            return NativeResult(0, 0, 0, "", 0L)
        }

        override fun effectiveExposure(handle: Long): NativeValueResult {
            calls += "effectiveExposure:$handle"
            return NativeValueResult(0, 0, 0, "", effectiveExposureEv)
        }

        var geometryStatus = 0

        override fun maskGeometry(handle: Long, grid: Int): NativeFloatsResult {
            calls += "maskGeometry:$handle:$grid"
            if (geometryStatus != 0) return NativeFloatsResult(geometryStatus, 7, 0, "geometry failure", FloatArray(0))
            return NativeFloatsResult(0, 0, 0, "", FloatArray(4 + 4 * grid * grid) { it.toFloat() })
        }

        override fun moduleGeometry(handle: Long, operation: String, priority: Int, grid: Int): NativeFloatsResult {
            calls += "moduleGeometry:$handle:$operation:$priority:$grid"
            if (geometryStatus != 0) return NativeFloatsResult(geometryStatus, 7, 0, "geometry failure", FloatArray(0))
            return NativeFloatsResult(0, 0, 0, "", FloatArray(4 + 4 * grid * grid) { -it.toFloat() })
        }

        var focusStatus = 0

        override fun setFocus(handle: Long, operation: String?, priority: Int): NativeResult {
            calls += "focus:$handle:$operation:$priority"
            return result(focusStatus, 5)
        }

        override fun focusFrame(handle: Long): NativeFloatsResult {
            calls += "focusFrame:$handle"
            return NativeFloatsResult(0, 0, 0, "", FloatArray(128) { 0.25f })
        }

        var regionStatus = 0

        override fun renderRegion(handle: Long, output: String, previewMaxDimension: Int, rect: FloatArray, width: Int): NativeFloatsResult {
            calls += "region:$handle:$previewMaxDimension:${rect.joinToString(",")}:$width"
            if (regionStatus != 0) return NativeFloatsResult(regionStatus, 7, 0, "region failure", FloatArray(0))
            File(output).writeText("REGION-DATA")
            // whole output pixels: the rendered rectangle is slightly larger than the asked one
            return NativeFloatsResult(0, 0, 0, "", floatArrayOf(rect[0] - 0.001f, rect[1] - 0.001f, rect[2] + 0.001f, rect[3] + 0.001f, 1024f, 683f))
        }

        var blendingOpsValue: String? = "exposure,denoise,sharpen"
        /** Recorded apart from [calls] so the exact call-list assertions stay comparable. */
        val blendingOpsCalls = mutableListOf<String>()

        override fun blendingOps(handle: Long): String? {
            blendingOpsCalls += "blendingOps:$handle"
            return blendingOpsValue
        }

        var imageOptionsValue: String? = "raw=1\ndemosaic=1\nsensor=xtrans\nmonochrome=0\nsraw=0\ngainmaps=0\ninput=11,12\nlabout=0\n"

        override fun imageOptions(handle: Long): String? {
            calls += "imageOptions:$handle"
            return imageOptionsValue
        }

        override fun setModuleParams(handle: Long, operation: String, priority: Int, params: ByteArray, enabled: Boolean, name: String?): NativeResult {
            calls += "edit:$handle:$operation:$priority:${params.size}" + (name?.let { ":$it" } ?: "")
            enabledStates += enabled
            return result(setParamsStatus, 5)
        }

        override fun setModuleMask(handle: Long, operation: String, priority: Int, params: ByteArray, enabled: Boolean, name: String?, blend: ByteArray?, masks: ByteArray?): NativeResult {
            calls += "maskedit:$handle:$operation:$priority:${params.size}:${blend?.size}:${masks?.size}" + (name?.let { ":$it" } ?: "")
            enabledStates += enabled
            return result(setParamsStatus, 5)
        }

        override fun writeSidecar(handle: Long, stagingPath: String): NativeResult {
            calls += "write:$handle"
            assertFalse(File(stagingPath).exists())
            if (writeStatus == 0) File(stagingPath).writeText("CANDIDATE-XMP")
            return result(writeStatus, 8)
        }

        var exportStatus = 0
        var exported: ExportOptions? = null

        override fun export(handle: Long, output: String, options: ExportOptions): NativeResult {
            calls += "export:$handle:${options.format}"
            exported = options
            if (exportStatus != 0) return result(exportStatus, 9)
            File(output).writeText("EXPORTED")
            return NativeResult(0, 9, 0, "", 0, "darktable_exported/${stagedName!!.substringBeforeLast('.')}.jpg")
        }

        override fun close(handle: Long): NativeResult {
            calls += "close:$handle"
            return result(0)
        }

        var workflowStatus = 0

        /** Each set workflow with the number of [calls] made before it (kept apart so call lists stay comparable). */
        val workflows = mutableListOf<Pair<String, Int>>()

        override fun setWorkflow(workflow: String): NativeResult {
            workflows += workflow to calls.size
            return result(workflowStatus, 1)
        }

        var embeddedStatus = 0
        var embeddedOrientation = 6

        override fun embeddedPreview(raw: String, output: String): NativeValueResult {
            calls += "embedded:${File(raw).name}:${File(raw).readText()}"
            if (embeddedStatus != 0) return NativeValueResult(embeddedStatus, 6, 0, "no embedded preview", 0.0)
            File(output).writeText("JPEG-DATA")
            return NativeValueResult(0, 0, 0, "", embeddedOrientation.toDouble())
        }

        override fun shutdown() = result(0)

        var ashiftStatus = 0

        override fun ashiftPoints(handle: Long, priority: Int, direction: Int, points: FloatArray): NativeFloatsResult {
            calls += "ashiftPoints:$priority:$direction:${points.joinToString(",")}"
            if (ashiftStatus != 0) return NativeFloatsResult(ashiftStatus, 6, 0, "no ashift", FloatArray(0))
            // a fake map: fractions times a 1000 x 500 input, and back
            val mapped = FloatArray(points.size) { i ->
                val scale = if (i % 2 == 0) 1000f else 500f
                if (direction == EngineProtocol.ASHIFT_TO_PARAMS) points[i] * scale else points[i] / scale
            }
            return NativeFloatsResult(0, 0, 0, "", floatArrayOf(1000f, 500f) + mapped)
        }

        override fun ashiftInput(handle: Long, priority: Int, output: String): NativeFloatsResult {
            calls += "ashiftInput:$priority"
            if (ashiftStatus != 0) return NativeFloatsResult(ashiftStatus, 7, 0, "no ashift", FloatArray(0))
            File(output).writeText("DDAI-DATA")
            return NativeFloatsResult(0, 0, 0, "", floatArrayOf(1000f, 500f, 0f, 0f, 1f))
        }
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
        edits: List<WorkEdit> = emptyList(),
        rawName: String = "",
        withSidecar: Boolean = true,
        session: String = "",
        sidecar: String = "XMP",
        export: ExportOptions? = null,
        workflow: String = EngineProtocol.DEFAULT_WORKFLOW,
        pickBox: DoubleArray? = null,
        pickTarget: String? = null,
        targetL: Double = 50.0,
        maskGeometryGrid: Int = 0,
        maskOperation: String? = null,
        maskPriority: Int = 0,
        geometryOperation: String? = null,
        geometryPriority: Int = 0,
        pickPriority: Int = 0,
        pickOperation: String? = null,
        defaultsOperation: String? = null,
        defaultsPriority: Int = 0,
        highlightMask: Boolean = false,
        focusOperation: String? = null,
        focusPriority: Int = 0,
        regionRect: FloatArray? = null,
        regionWidth: Int = 0,
        retouchScale: Int = 0,
        embeddedPreview: Boolean = false,
        imageOptions: Boolean = false,
        ashiftInput: Boolean = false,
        ashiftPoints: FloatArray? = null,
        ashiftDirection: Int = 0,
        ashiftPriority: Int = 0,
    ) = WorkRequest(
        version, id, extension, ByteArrayInputStream("RAW".toByteArray()),
        if (withSidecar) ByteArrayInputStream(sidecar.toByteArray()) else null, output, max, edits = edits, rawName = rawName,
        sessionKey = session, export = export, workflow = workflow, pickBox = pickBox, pickTarget = pickTarget,
        targetLightness = targetL, maskGeometryGrid = maskGeometryGrid, maskOperation = maskOperation, maskPriority = maskPriority,
        geometryOperation = geometryOperation, geometryPriority = geometryPriority, pickPriority = pickPriority,
        pickOperation = pickOperation, defaultsOperation = defaultsOperation, defaultsPriority = defaultsPriority, highlightMask = highlightMask,
        focusOperation = focusOperation, focusPriority = focusPriority, regionRect = regionRect, regionWidth = regionWidth,
        retouchScale = retouchScale, embeddedPreview = embeddedPreview, imageOptions = imageOptions,
        ashiftInput = ashiftInput, ashiftPoints = ashiftPoints, ashiftDirection = ashiftDirection, ashiftPriority = ashiftPriority,
    )

    private fun valued(operation: String, value: Byte, enabled: Boolean = true) =
        WorkEdit(operation, 0, ByteArray(8) { value }, enabled)

    private fun exportOptions(format: String = "jpeg", scaling: Boolean = false, factor: Double = 1.0) = ExportOptions(
        format, listOf("quality" to "95"), 0, 0, scaling, factor, upscale = false, highQuality = false,
        iccType = -1, iccIntent = 4, pattern = "\$(FILE_FOLDER)/darktable_exported/\$(FILE_NAME)",
    )

    private fun exportRequest(
        id: String = "exp-1",
        output: ByteArrayOutputStream = ByteArrayOutputStream(),
        options: ExportOptions? = exportOptions(),
        rawName: String = "IMG_1234.CR2",
        edits: List<WorkEdit> = emptyList(),
        session: String = "",
        workflow: String = EngineProtocol.DEFAULT_WORKFLOW,
    ) = request(id, output = output, rawName = rawName, edits = edits, session = session, export = options, workflow = workflow)

    @Test
    fun anExportDeliversTheFileAndTheExpandedName() {
        val output = ByteArrayOutputStream()
        val result = worker.handleExport(exportRequest(output = output))
        assertEquals(EngineOutcome.SUCCESS, result.outcome)
        assertEquals("darktable_exported/IMG_1234.jpg", result.outputName)
        assertEquals("EXPORTED", output.toString())
        assertEquals("IMG_1234.CR2", bridge.stagedName)
        assertEquals(listOf("initialize", "open", "export:7:jpeg", "close:7"), bridge.calls)
        assertEquals(listOf("quality" to "95"), bridge.exported!!.settings)
        assertTrue(staging.list()!!.isEmpty())
    }

    @Test
    fun anExportFailureDeliversNothing() {
        bridge.exportStatus = 12
        val output = ByteArrayOutputStream()
        val result = worker.handleExport(exportRequest(output = output))
        assertEquals(EngineOutcome.NATIVE_ERROR, result.outcome)
        assertEquals("", result.outputName)
        assertEquals(0, output.size())
        assertEquals("close:7", bridge.calls.last())
    }

    @Test
    fun invalidExportsAreRejectedBeforeTheEngineRuns() {
        val invalid = listOf(
            exportRequest(options = null),
            exportRequest(edits = listOf(edit())),
            exportRequest(session = "img"),
            exportRequest(options = exportOptions(format = "webp")),
            exportRequest(options = exportOptions(scaling = true, factor = 0.0)),
            exportRequest(options = exportOptions().copy(pattern = " ")),
            exportRequest(options = exportOptions().copy(maxWidth = -1)),
            exportRequest(options = exportOptions().copy(settings = List(17) { "k" to "v" })),
            exportRequest(options = exportOptions().copy(settings = listOf("" to "v"))),
        )
        for (request in invalid) {
            assertEquals(EngineOutcome.INVALID_REQUEST, worker.handleExport(request).outcome)
        }
        assertEquals(EngineOutcome.INVALID_REQUEST, worker.handle(request(export = exportOptions())).outcome)
        assertTrue(bridge.calls.isEmpty())
    }

    @Test
    fun anExportClosesAnOpenPreviewSession() {
        worker.handle(request("a", session = "img"))
        worker.handleExport(exportRequest())
        assertEquals(listOf("close:7", "open", "export:7:jpeg", "close:7"), bridge.calls.takeLast(4))
    }

    @Test
    fun aPreviewSessionKeepsTheImageOpenAndAppliesOnlyChangedEdits() {
        val output = ByteArrayOutputStream()
        assertEquals(EngineOutcome.SUCCESS, worker.handle(request("a", session = "img", output = output, edits = listOf(valued("exposure", 1)))).outcome)
        assertEquals("PREVIEW-DATA", output.toString())
        worker.handle(request("b", session = "img", edits = listOf(valued("exposure", 1), valued("bilat", 2))))
        worker.handle(request("c", session = "img", edits = listOf(valued("exposure", 3), valued("bilat", 2))))
        worker.handle(request("d", session = "img", edits = listOf(valued("exposure", 3), valued("bilat", 2, enabled = false))))
        worker.handle(request("e", session = "img", edits = listOf(valued("exposure", 3), valued("bilat", 2, enabled = false))))
        assertEquals(
            listOf(
                "initialize", "open", "edit:7:exposure:0:8", "preview:7:2048",
                "edit:7:bilat:0:8", "preview:7:2048",
                "edit:7:exposure:0:8", "preview:7:2048",
                "edit:7:bilat:0:8", "preview:7:2048",
                "preview:7:2048",
            ),
            bridge.calls,
        )
        assertEquals(listOf(".session"), staging.list()!!.toList())
        assertEquals(listOf("image.CR2", "image.CR2.xmp"), File(staging, ".session").list()!!.sorted())
    }

    @Test
    fun aRemovedEditOrADifferentImageOrSidecarReopens() {
        worker.handle(request("a", session = "img", edits = listOf(valued("exposure", 1), valued("bilat", 2))))
        worker.handle(request("b", session = "img", edits = listOf(valued("bilat", 2))))
        assertEquals(listOf("close:7", "open", "edit:7:bilat:0:8", "preview:7:2048"), bridge.calls.takeLast(4))
        worker.handle(request("c", session = "other", edits = listOf(valued("bilat", 2))))
        assertEquals(listOf("close:7", "open", "edit:7:bilat:0:8", "preview:7:2048"), bridge.calls.takeLast(4))
        worker.handle(request("d", session = "other", sidecar = "XMP2", edits = listOf(valued("bilat", 2))))
        assertEquals(listOf("close:7", "open", "edit:7:bilat:0:8", "preview:7:2048"), bridge.calls.takeLast(4))
        assertEquals("XMP2", bridge.stagedSidecar)
        worker.handle(request("e", session = "other", withSidecar = false, edits = listOf(valued("bilat", 2))))
        assertTrue(bridge.openedWithoutSidecar)
        assertEquals(4, bridge.calls.count { it == "close:7" })
    }

    @Test
    fun otherRequestsAndFailuresCloseTheSession() {
        worker.handle(request("a", session = "img"))
        worker.handle(request("b"))
        assertEquals(listOf("close:7", "open", "render:7:2048", "close:7"), bridge.calls.takeLast(4))
        assertTrue(staging.list()!!.isEmpty())

        worker.handle(request("c", session = "img"))
        worker.handleSidecar(request("d", edits = listOf(edit())))
        assertEquals("close:7", bridge.calls[bridge.calls.lastIndexOf("preview:7:2048") + 1])

        bridge.calls.clear()
        worker.handle(request("e", session = "img"))
        bridge.renderStatus = 11
        assertEquals(EngineOutcome.NATIVE_ERROR, worker.handle(request("f", session = "img")).outcome)
        assertEquals(listOf("open", "preview:7:2048", "preview:7:2048", "close:7"), bridge.calls)
        assertTrue(staging.list()!!.isEmpty())

        bridge.renderStatus = 0
        bridge.setParamsStatus = 4
        bridge.calls.clear()
        assertEquals(EngineOutcome.NATIVE_ERROR, worker.handle(request("g", session = "img", edits = listOf(edit()))).outcome)
        assertEquals(listOf("open", "edit:7:exposure:0:28", "close:7"), bridge.calls)
        bridge.setParamsStatus = 0
        worker.handle(request("h", session = "img", edits = listOf(edit())))
        assertEquals(listOf("open", "edit:7:exposure:0:28", "preview:7:2048"), bridge.calls.takeLast(3))
    }

    @Test
    fun anEditEqualToTheOpenedParamsCountsAsAppliedInASession() {
        bridge.setParamsStatus = NativeStatus.NO_CHANGES
        worker.handle(request("a", session = "img", edits = listOf(edit())))
        bridge.setParamsStatus = 0
        worker.handle(request("b", session = "img", edits = listOf(edit())))
        assertEquals(1, bridge.calls.count { it.startsWith("edit") })
        assertEquals(1, bridge.calls.count { it == "open" })
    }

    @Test
    fun rejectsAnOverlongSessionKey() {
        assertEquals(EngineOutcome.INVALID_REQUEST, worker.handle(request(session = "k".repeat(5000))).outcome)
    }

    private fun edit(operation: String = "exposure", priority: Int = 0, size: Int = 28) =
        WorkEdit(operation, priority, ByteArray(size) { 1 })

    @Test
    fun forwardsTheRequestedEnabledStateOfEachEdit() {
        val result = worker.handle(
            request(edits = listOf(edit("exposure"), WorkEdit("bilat", 0, ByteArray(20) { 1 }, enabled = false))),
        )
        assertEquals(EngineOutcome.SUCCESS, result.outcome)
        assertEquals(listOf(true, false), bridge.enabledStates)
    }

    @Test
    fun forwardsTheInstanceLabelOfAnEdit() {
        val result = worker.handle(
            request(edits = listOf(WorkEdit("exposure", 0, ByteArray(28) { 1 }, true, "renamed base"))),
        )
        assertEquals(EngineOutcome.SUCCESS, result.outcome)
        assertTrue(bridge.calls.any { it == "edit:7:exposure:0:28:renamed base" })
    }

    @Test
    fun rejectsAnOverlongInstanceLabel() {
        val result = worker.handle(request(edits = listOf(WorkEdit("exposure", 0, ByteArray(28) { 1 }, true, "x".repeat(200)))))
        assertEquals(EngineOutcome.INVALID_REQUEST, result.outcome)
    }

    private fun maskEdit(blend: ByteArray? = ByteArray(BlendParams.SIZE) { 7 }, masks: ByteArray? = Masks.encodeForms(
        listOf(MaskForm(0, 101, MaskType.CIRCLE, "circle", MaskForm.VERSION, floatArrayOf(0f, 0f),
            MaskPoints.encode(listOf(CirclePoint(0.5f, 0.5f, 0.2f, 0.01f))), 1)),
    )) = WorkEdit("exposure", 0, ByteArray(28) { 1 }, true, null, blend, masks)

    @Test
    fun routesAMaskEditThroughSetModuleMask() {
        val result = worker.handle(request(edits = listOf(maskEdit())))
        assertEquals(EngineOutcome.SUCCESS, result.outcome)
        val tlv = Masks.encodeForms(listOf(MaskForm(0, 101, MaskType.CIRCLE, "circle", MaskForm.VERSION,
            floatArrayOf(0f, 0f), MaskPoints.encode(listOf(CirclePoint(0.5f, 0.5f, 0.2f, 0.01f))), 1)))
        assertTrue(bridge.calls.any { it == "maskedit:7:exposure:0:28:420:${tlv.size}" })
        assertFalse(bridge.calls.any { it.startsWith("edit:") })
    }

    @Test
    fun aParametricOnlyMaskEditIsJustABlendEdit() {
        val result = worker.handle(request(edits = listOf(maskEdit(masks = null))))
        assertEquals(EngineOutcome.SUCCESS, result.outcome)
        assertTrue(bridge.calls.any { it == "maskedit:7:exposure:0:28:420:null" })
    }

    @Test
    fun rejectsMaskFormsWithoutBlendParams() {
        val result = worker.handle(request(edits = listOf(maskEdit(blend = null))))
        assertEquals(EngineOutcome.INVALID_REQUEST, result.outcome)
        assertTrue(bridge.calls.none { it.startsWith("maskedit") || it.startsWith("edit:") })
    }

    @Test
    fun rejectsAWrongSizedBlendBlob() {
        val result = worker.handle(request(edits = listOf(maskEdit(blend = ByteArray(100)))))
        assertEquals(EngineOutcome.INVALID_REQUEST, result.outcome)
    }

    @Test
    fun rejectsOversizedMaskForms() {
        val result = worker.handle(request(edits = listOf(maskEdit(masks = ByteArray(EngineProtocol.MAX_MASK_BYTES + 1)))))
        assertEquals(EngineOutcome.INVALID_REQUEST, result.outcome)
    }

    @Test
    fun aSessionReappliesAnEditWhoseMaskChanged() {
        val first = maskEdit()
        worker.handle(request(id = "a", session = "img", edits = listOf(first)))
        assertTrue(bridge.calls.any { it.startsWith("maskedit") })
        assertEquals(1, bridge.calls.count { it == "open" })
        bridge.calls.clear()
        val changedMask = maskEdit(masks = Masks.encodeForms(emptyList()))
        worker.handle(request(id = "b", session = "img", edits = listOf(changedMask)))
        assertTrue("the changed mask must be re-applied", bridge.calls.any { it.startsWith("maskedit") })
        bridge.calls.clear()
        worker.handle(request(id = "c", session = "img", edits = listOf(changedMask)))
        assertFalse("an unchanged mask edit must not be re-applied", bridge.calls.any { it.startsWith("maskedit") })
        assertEquals("the session stays open", 0, bridge.calls.count { it == "open" })
    }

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
    fun stagesTheRawUnderItsRealNameSoDerivedFromIsReal() {
        worker.handle(request(rawName = "IMG_0001.CR2"))
        assertEquals("IMG_0001.CR2", bridge.stagedName)
    }

    @Test
    fun unsafeOrInconsistentNamesFallBackToAGenericName() {
        val unsafe = listOf("../x.CR2", "a/b.CR2", "a\\b.CR2", "..", ".", "a\u0000.CR2", "name.NEF", "noextension", "x".repeat(300) + ".CR2", "")
        for (name in unsafe) {
            bridge.stagedName = null
            worker.handle(request(rawName = name))
            assertEquals(name, "image.CR2", bridge.stagedName)
        }
        worker.handle(request(rawName = "Photo (1) \u00e9.cr2", extension = "cr2"))
        assertEquals("Photo (1) \u00e9.cr2", bridge.stagedName)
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
            request(version = 1), request(max = -1), request(max = 40000),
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
    fun aSidecarFromANewerDarktableGetsTheUserExplanation() {
        bridge.openStatus = SidecarVersions.STATUS_BLEND_VERSION
        bridge.openMessage = "History 0 (rawprepare): unsupported blend version"
        val xmp = SidecarVersionsTest.xmp(blend = 15)
        // a one-shot request and a session open both explain it; outcome and status stay for the logs
        listOf(request(sidecar = xmp), request("s", session = "img", sidecar = xmp)).forEach { r ->
            val result = worker.handle(r)
            assertEquals(EngineOutcome.NATIVE_ERROR, result.outcome)
            assertEquals(SidecarVersions.STATUS_BLEND_VERSION, result.status)
            assertEquals(SidecarVersions.NEWER_MESSAGE, result.message)
        }
        // another failure keeps the engine's message
        bridge.openMessage = null
        bridge.openStatus = 9
        assertEquals("native failure 9", worker.handle(request("x", sidecar = xmp)).message)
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

    @Test
    fun appliesTheEditBeforeRendering() {
        val output = ByteArrayOutputStream()
        val result = worker.handle(request(output = output, edits = listOf(edit())))
        assertEquals(EngineOutcome.SUCCESS, result.outcome)
        assertEquals(listOf("initialize", "open", "edit:7:exposure:0:28", "render:7:2048", "close:7"), bridge.calls)
        assertEquals("PNG-DATA", output.toString())
    }

    @Test
    fun acceptsColorBalanceRgbForPreviewAndSidecarWriting() {
        assertEquals(EngineOutcome.SUCCESS, worker.handle(request(edits = listOf(edit("colorbalancergb", 0, 132)))).outcome)
        assertTrue(bridge.calls.contains("edit:7:colorbalancergb:0:132"))
        bridge.calls.clear()
        assertEquals(EngineOutcome.SUCCESS, worker.handleSidecar(request(edits = listOf(edit("colorbalancergb", 0, 132)))).outcome)
        assertEquals(listOf("open", "edit:7:colorbalancergb:0:132", "write:7", "close:7"), bridge.calls)
    }

    @Test
    fun acceptsVignetteForPreviewAndSidecarWriting() {
        assertEquals(EngineOutcome.SUCCESS, worker.handle(request(edits = listOf(edit("vignette", 0, 44)))).outcome)
        assertTrue(bridge.calls.contains("edit:7:vignette:0:44"))
        bridge.calls.clear()
        assertEquals(EngineOutcome.SUCCESS, worker.handleSidecar(request(edits = listOf(edit("vignette", 0, 44)))).outcome)
        assertEquals(listOf("open", "edit:7:vignette:0:44", "write:7", "close:7"), bridge.calls)
    }

    @Test
    fun acceptsToneEqualForPreviewAndSidecarWriting() {
        assertEquals(EngineOutcome.SUCCESS, worker.handle(request(edits = listOf(edit("toneequal", 0, 72)))).outcome)
        assertTrue(bridge.calls.contains("edit:7:toneequal:0:72"))
        bridge.calls.clear()
        assertEquals(EngineOutcome.SUCCESS, worker.handleSidecar(request(edits = listOf(edit("toneequal", 0, 72)))).outcome)
        assertEquals(listOf("open", "edit:7:toneequal:0:72", "write:7", "close:7"), bridge.calls)
    }

    @Test
    fun acceptsSigmoidForPreviewAndSidecarWriting() {
        assertEquals(EngineOutcome.SUCCESS, worker.handle(request(edits = listOf(edit("sigmoid", 0, 56)))).outcome)
        assertTrue(bridge.calls.contains("edit:7:sigmoid:0:56"))
        bridge.calls.clear()
        assertEquals(EngineOutcome.SUCCESS, worker.handleSidecar(request(edits = listOf(edit("sigmoid", 0, 56)))).outcome)
        assertEquals(listOf("open", "edit:7:sigmoid:0:56", "write:7", "close:7"), bridge.calls)
    }

    @Test
    fun acceptsPrimariesForPreviewAndSidecarWriting() {
        assertEquals(EngineOutcome.SUCCESS, worker.handle(request(edits = listOf(edit("primaries", 0, 32)))).outcome)
        assertTrue(bridge.calls.contains("edit:7:primaries:0:32"))
        bridge.calls.clear()
        assertEquals(EngineOutcome.SUCCESS, worker.handleSidecar(request(edits = listOf(edit("primaries", 0, 32)))).outcome)
        assertEquals(listOf("open", "edit:7:primaries:0:32", "write:7", "close:7"), bridge.calls)
    }

    @Test
    fun acceptsNlmeansForPreviewAndSidecarWriting() {
        assertEquals(EngineOutcome.SUCCESS, worker.handle(request(edits = listOf(edit("nlmeans", 0, 16)))).outcome)
        assertTrue(bridge.calls.contains("edit:7:nlmeans:0:16"))
        bridge.calls.clear()
        assertEquals(EngineOutcome.SUCCESS, worker.handleSidecar(request(edits = listOf(edit("nlmeans", 0, 16)))).outcome)
        assertEquals(listOf("open", "edit:7:nlmeans:0:16", "write:7", "close:7"), bridge.calls)
    }

    @Test
    fun acceptsHazeremovalForPreviewAndSidecarWriting() {
        assertEquals(EngineOutcome.SUCCESS, worker.handle(request(edits = listOf(edit("hazeremoval", 0, 16)))).outcome)
        assertTrue(bridge.calls.contains("edit:7:hazeremoval:0:16"))
        bridge.calls.clear()
        assertEquals(EngineOutcome.SUCCESS, worker.handleSidecar(request(edits = listOf(edit("hazeremoval", 0, 16)))).outcome)
        assertEquals(listOf("open", "edit:7:hazeremoval:0:16", "write:7", "close:7"), bridge.calls)
    }

    @Test
    fun acceptsDenoiseprofileForPreviewAndSidecarWriting() {
        assertEquals(EngineOutcome.SUCCESS, worker.handle(request(edits = listOf(edit("denoiseprofile", 0, 416)))).outcome)
        assertTrue(bridge.calls.contains("edit:7:denoiseprofile:0:416"))
        bridge.calls.clear()
        assertEquals(EngineOutcome.SUCCESS, worker.handleSidecar(request(edits = listOf(edit("denoiseprofile", 0, 416)))).outcome)
        assertEquals(listOf("open", "edit:7:denoiseprofile:0:416", "write:7", "close:7"), bridge.calls)
    }

    @Test
    fun acceptsHotpixelsForPreviewAndSidecarWriting() {
        assertEquals(EngineOutcome.SUCCESS, worker.handle(request(edits = listOf(edit("hotpixels", 0, 16)))).outcome)
        assertTrue(bridge.calls.contains("edit:7:hotpixels:0:16"))
        bridge.calls.clear()
        assertEquals(EngineOutcome.SUCCESS, worker.handleSidecar(request(edits = listOf(edit("hotpixels", 0, 16)))).outcome)
        assertEquals(listOf("open", "edit:7:hotpixels:0:16", "write:7", "close:7"), bridge.calls)
    }

    @Test
    fun acceptsCacorrectForPreviewAndSidecarWriting() {
        assertEquals(EngineOutcome.SUCCESS, worker.handle(request(edits = listOf(edit("cacorrect", 0, 8)))).outcome)
        assertTrue(bridge.calls.contains("edit:7:cacorrect:0:8"))
        bridge.calls.clear()
        assertEquals(EngineOutcome.SUCCESS, worker.handleSidecar(request(edits = listOf(edit("cacorrect", 0, 8)))).outcome)
        assertEquals(listOf("open", "edit:7:cacorrect:0:8", "write:7", "close:7"), bridge.calls)
    }

    @Test
    fun acceptsCacorrectRgbForPreviewAndSidecarWriting() {
        assertEquals(EngineOutcome.SUCCESS, worker.handle(request(edits = listOf(edit("cacorrectrgb", 0, 20)))).outcome)
        assertTrue(bridge.calls.contains("edit:7:cacorrectrgb:0:20"))
        bridge.calls.clear()
        assertEquals(EngineOutcome.SUCCESS, worker.handleSidecar(request(edits = listOf(edit("cacorrectrgb", 0, 20)))).outcome)
        assertEquals(listOf("open", "edit:7:cacorrectrgb:0:20", "write:7", "close:7"), bridge.calls)
    }

    @Test
    fun acceptsGrainForPreviewAndSidecarWriting() {
        assertEquals(EngineOutcome.SUCCESS, worker.handle(request(edits = listOf(edit("grain", 0, 16)))).outcome)
        assertTrue(bridge.calls.contains("edit:7:grain:0:16"))
        bridge.calls.clear()
        assertEquals(EngineOutcome.SUCCESS, worker.handleSidecar(request(edits = listOf(edit("grain", 0, 16)))).outcome)
        assertEquals(listOf("open", "edit:7:grain:0:16", "write:7", "close:7"), bridge.calls)
    }

    @Test
    fun acceptsCensorizeForPreviewAndSidecarWriting() {
        assertEquals(EngineOutcome.SUCCESS, worker.handle(request(edits = listOf(edit("censorize", 0, 16)))).outcome)
        assertTrue(bridge.calls.contains("edit:7:censorize:0:16"))
        bridge.calls.clear()
        assertEquals(EngineOutcome.SUCCESS, worker.handleSidecar(request(edits = listOf(edit("censorize", 0, 16)))).outcome)
        assertEquals(listOf("open", "edit:7:censorize:0:16", "write:7", "close:7"), bridge.calls)
    }

    @Test
    fun acceptsBlursForPreviewAndSidecarWriting() {
        assertEquals(EngineOutcome.SUCCESS, worker.handle(request(edits = listOf(edit("blurs", 0, 36)))).outcome)
        assertTrue(bridge.calls.contains("edit:7:blurs:0:36"))
        bridge.calls.clear()
        assertEquals(EngineOutcome.SUCCESS, worker.handleSidecar(request(edits = listOf(edit("blurs", 0, 36)))).outcome)
        assertEquals(listOf("open", "edit:7:blurs:0:36", "write:7", "close:7"), bridge.calls)
    }

    @Test
    fun acceptsEnlargeCanvasForPreviewAndSidecarWriting() {
        assertEquals(EngineOutcome.SUCCESS, worker.handle(request(edits = listOf(edit("enlargecanvas", 0, 20)))).outcome)
        assertTrue(bridge.calls.contains("edit:7:enlargecanvas:0:20"))
        bridge.calls.clear()
        assertEquals(EngineOutcome.SUCCESS, worker.handleSidecar(request(edits = listOf(edit("enlargecanvas", 0, 20)))).outcome)
        assertEquals(listOf("open", "edit:7:enlargecanvas:0:20", "write:7", "close:7"), bridge.calls)
    }

    @Test
    fun acceptsColorHarmonizerForPreviewAndSidecarWriting() {
        assertEquals(EngineOutcome.SUCCESS, worker.handle(request(edits = listOf(edit("colorharmonizer", 0, 60)))).outcome)
        assertTrue(bridge.calls.contains("edit:7:colorharmonizer:0:60"))
        bridge.calls.clear()
        assertEquals(EngineOutcome.SUCCESS, worker.handleSidecar(request(edits = listOf(edit("colorharmonizer", 0, 60)))).outcome)
        assertEquals(listOf("open", "edit:7:colorharmonizer:0:60", "write:7", "close:7"), bridge.calls)
    }

    @Test
    fun acceptsBordersForPreviewAndSidecarWriting() {
        assertEquals(EngineOutcome.SUCCESS, worker.handle(request(edits = listOf(edit("borders", 0, 120)))).outcome)
        assertTrue(bridge.calls.contains("edit:7:borders:0:120"))
        bridge.calls.clear()
        assertEquals(EngineOutcome.SUCCESS, worker.handleSidecar(request(edits = listOf(edit("borders", 0, 120)))).outcome)
        assertEquals(listOf("open", "edit:7:borders:0:120", "write:7", "close:7"), bridge.calls)
    }

    @Test
    fun acceptsRetouchForPreviewAndSidecarWriting() {
        // retouch v3 params are 13260 bytes (rt_forms[300] x 44 + scalars), above the old 4 KiB cap
        assertEquals(EngineOutcome.SUCCESS, worker.handle(request(edits = listOf(edit("retouch", 0, 13260)))).outcome)
        assertTrue(bridge.calls.contains("edit:7:retouch:0:13260"))
        bridge.calls.clear()
        assertEquals(EngineOutcome.SUCCESS, worker.handleSidecar(request(edits = listOf(edit("retouch", 0, 13260)))).outcome)
        assertEquals(listOf("open", "edit:7:retouch:0:13260", "write:7", "close:7"), bridge.calls)
    }

    @Test
    fun acceptsColorEqualizerForPreviewAndSidecarWriting() {
        assertEquals(EngineOutcome.SUCCESS, worker.handle(request(edits = listOf(edit("colorequal", 0, 128)))).outcome)
        assertTrue(bridge.calls.contains("edit:7:colorequal:0:128"))
        bridge.calls.clear()
        assertEquals(EngineOutcome.SUCCESS, worker.handleSidecar(request(edits = listOf(edit("colorequal", 0, 128)))).outcome)
        assertEquals(listOf("open", "edit:7:colorequal:0:128", "write:7", "close:7"), bridge.calls)
    }

    @Test
    fun anUnchangedEditStillRendersTheOpenedHistory() {
        bridge.setParamsStatus = NativeStatus.NO_CHANGES
        val result = worker.handle(request(edits = listOf(edit())))
        assertEquals(EngineOutcome.SUCCESS, result.outcome)
        assertTrue(bridge.calls.contains("render:7:2048"))
    }

    @Test
    fun anUnsupportedEditIsANativeErrorAndNeverRenders() {
        bridge.setParamsStatus = NativeStatus.UNSUPPORTED_EDIT
        val result = worker.handle(request(edits = listOf(edit())))
        assertEquals(EngineOutcome.NATIVE_ERROR, result.outcome)
        assertEquals(NativeStatus.UNSUPPORTED_EDIT, result.status)
        assertFalse(bridge.calls.any { it.startsWith("render") })
        assertTrue(bridge.calls.contains("close:7"))
    }

    @Test
    fun deliversTheCandidateSidecarAndCleansUp() {
        val output = ByteArrayOutputStream()
        val result = worker.handleSidecar(request(output = output, edits = listOf(edit("bilat", 0, 20))))
        assertEquals(EngineOutcome.SUCCESS, result.outcome)
        assertEquals("CANDIDATE-XMP", output.toString())
        assertEquals(listOf("initialize", "open", "edit:7:bilat:0:20", "write:7", "close:7"), bridge.calls)
        assertTrue(staging.listFiles()!!.isEmpty())
    }

    @Test
    fun aSidecarWriteOfAnUnchangedEditReportsNoChangesAndDeliversNothing() {
        bridge.setParamsStatus = NativeStatus.NO_CHANGES
        val output = ByteArrayOutputStream()
        val result = worker.handleSidecar(request(output = output, edits = listOf(edit())))
        assertEquals(EngineOutcome.NO_CHANGES, result.outcome)
        assertEquals(0, output.size())
        assertFalse(bridge.calls.any { it.startsWith("write") })
        assertTrue(bridge.calls.contains("close:7"))
    }

    @Test
    fun aFailedSidecarWriteDeliversNothing() {
        bridge.writeStatus = 15
        val output = ByteArrayOutputStream()
        val result = worker.handleSidecar(request(output = output, edits = listOf(edit())))
        assertEquals(EngineOutcome.NATIVE_ERROR, result.outcome)
        assertEquals(15, result.status)
        assertEquals(0, output.size())
        assertTrue(bridge.calls.contains("close:7"))
    }

    @Test
    fun sessionInfoAnswersWithTheLensDefaultsOfTheOpenSession() {
        bridge.lensDefaultsFound = true
        bridge.lensDefaultsParams = ByteArray(356) { 7 }
        val first = worker.handleSessionInfo(request(id = "info-1", session = "s1"))
        assertEquals(EngineOutcome.SUCCESS, first.outcome)
        assertTrue(first.lensFound)
        assertArrayEquals(ByteArray(356) { 7 }, first.lensParams)
        // the same session is reused, not reopened
        val opens = bridge.calls.count { it == "open" }
        val second = worker.handleSessionInfo(request(id = "info-2", session = "s1"))
        assertEquals(EngineOutcome.SUCCESS, second.outcome)
        assertEquals(opens, bridge.calls.count { it == "open" })
        // no session key: rejected before any staging
        val invalid = worker.handleSessionInfo(request(id = "info-3", session = ""))
        assertEquals(EngineOutcome.INVALID_REQUEST, invalid.outcome)
        assertEquals(opens, bridge.calls.count { it == "open" })
        // nothing found propagates as found=false with empty params
        bridge.lensDefaultsFound = false
        bridge.lensDefaultsParams = ByteArray(0)
        val third = worker.handleSessionInfo(request(id = "info-4", session = "s1"))
        assertEquals(EngineOutcome.SUCCESS, third.outcome)
        assertFalse(third.lensFound)
        assertEquals(0, third.lensParams!!.size)
    }

    @Test
    fun maskGeometryAppliesThePendingEditsToTheSessionFirst() {
        // the preview rendered with a crop edit; the geometry request carries the same edits
        val crop = valued("crop", 3)
        worker.handle(request(id = "prev-1", session = "s1", edits = listOf(crop)))
        val opens = bridge.calls.count { it == "open" }
        val same = worker.handleSessionInfo(request(id = "geo-1", session = "s1", edits = listOf(crop), maskGeometryGrid = 5))
        assertEquals(EngineOutcome.SUCCESS, same.outcome)
        assertEquals(4 + 4 * 25, same.maskGeometry!!.size)
        assertEquals(1, bridge.calls.count { it.startsWith("edit:7:crop") }) // already applied: not again
        assertEquals(opens, bridge.calls.count { it == "open" })
        // a changed edit is applied before the geometry is sampled, and the next preview does not apply it again
        val flip = valued("flip", 1)
        val changed = worker.handleSessionInfo(request(id = "geo-2", session = "s1", edits = listOf(crop, flip), maskGeometryGrid = 5))
        assertEquals(EngineOutcome.SUCCESS, changed.outcome)
        val flipAt = bridge.calls.indexOfFirst { it.startsWith("edit:7:flip") }
        assertTrue(flipAt in 0 until bridge.calls.lastIndexOf("maskGeometry:7:5"))
        worker.handle(request(id = "prev-2", session = "s1", edits = listOf(crop, flip)))
        assertEquals(1, bridge.calls.count { it.startsWith("edit:7:flip") })
        assertEquals(opens, bridge.calls.count { it == "open" })
    }

    @Test
    fun maskGeometryRejectsBadGridsAndReportsNativeFailures() {
        val tooSmall = worker.handleSessionInfo(request(id = "geo-1", session = "s1", maskGeometryGrid = 1))
        assertEquals(EngineOutcome.INVALID_REQUEST, tooSmall.outcome)
        val tooLarge = worker.handleSessionInfo(request(id = "geo-2", session = "s1", maskGeometryGrid = 130))
        assertEquals(EngineOutcome.INVALID_REQUEST, tooLarge.outcome)
        val badEdit = worker.handleSessionInfo(
            request(id = "geo-3", session = "s1", edits = listOf(WorkEdit("nosuchop", 0, ByteArray(4))), maskGeometryGrid = 5),
        )
        assertEquals(EngineOutcome.INVALID_REQUEST, badEdit.outcome)
        assertFalse(bridge.calls.any { it.startsWith("maskGeometry") })
        bridge.geometryStatus = 11
        val failed = worker.handleSessionInfo(request(id = "geo-4", session = "s1", maskGeometryGrid = 5))
        assertEquals(EngineOutcome.NATIVE_ERROR, failed.outcome)
        assertEquals(11, failed.status)
        assertNull(failed.maskGeometry)
        // without a grid the request stays a lens-defaults request
        val lens = worker.handleSessionInfo(request(id = "geo-5", session = "s1"))
        assertEquals(EngineOutcome.SUCCESS, lens.outcome)
        assertNull(lens.maskGeometry)
    }

    @Test
    fun moduleGeometryAsksForTheInstanceFrameAfterTheEdits() {
        val nd = valued("graduatednd", 2)
        val result = worker.handleSessionInfo(
            request(id = "mod-1", session = "s1", edits = listOf(nd), maskGeometryGrid = 5,
                geometryOperation = "graduatednd", geometryPriority = 1),
        )
        assertEquals(EngineOutcome.SUCCESS, result.outcome)
        assertEquals(-1f, result.maskGeometry!![1])
        val editAt = bridge.calls.indexOfFirst { it.startsWith("edit:7:graduatednd") }
        assertTrue(editAt in 0 until bridge.calls.indexOf("moduleGeometry:7:graduatednd:1:5"))
        assertFalse(bridge.calls.any { it.startsWith("maskGeometry") })
    }

    @Test
    fun moduleGeometryNeedsAGridAndAValidInstance() {
        val noGrid = worker.handleSessionInfo(request(id = "mod-1", session = "s1", geometryOperation = "graduatednd"))
        assertEquals(EngineOutcome.INVALID_REQUEST, noGrid.outcome)
        val empty = worker.handleSessionInfo(request(id = "mod-2", session = "s1", maskGeometryGrid = 5, geometryOperation = ""))
        assertEquals(EngineOutcome.INVALID_REQUEST, empty.outcome)
        val negative = worker.handleSessionInfo(
            request(id = "mod-3", session = "s1", maskGeometryGrid = 5, geometryOperation = "graduatednd", geometryPriority = -1),
        )
        assertEquals(EngineOutcome.INVALID_REQUEST, negative.outcome)
        assertFalse(bridge.calls.any { it.startsWith("moduleGeometry") })
        bridge.geometryStatus = 11
        val failed = worker.handleSessionInfo(
            request(id = "mod-4", session = "s1", maskGeometryGrid = 5, geometryOperation = "graduatednd"),
        )
        assertEquals(EngineOutcome.NATIVE_ERROR, failed.outcome)
        assertNull(failed.maskGeometry)
    }

    @Test
    fun blendingOpsAreQueriedOnOpenAndCarriedBySessionResults() {
        val preview = worker.handle(request(id = "r-1", session = "s1"))
        assertEquals(EngineOutcome.SUCCESS, preview.outcome)
        assertEquals("exposure,denoise,sharpen", preview.blendingOps)
        assertEquals(listOf("blendingOps:7"), bridge.blendingOpsCalls)

        // session info reuses the open session's ops without re-querying
        val info = worker.handleSessionInfo(request(id = "i-1", session = "s1"))
        assertEquals(EngineOutcome.SUCCESS, info.outcome)
        assertEquals("exposure,denoise,sharpen", info.blendingOps)
        assertEquals(1, bridge.blendingOpsCalls.size)

        // a failed query degrades to empty, not an error
        bridge.blendingOpsValue = null
        val reopened = worker.handle(request(id = "r-2", session = "other"))
        assertEquals(EngineOutcome.SUCCESS, reopened.outcome)
        assertEquals("", reopened.blendingOps)
    }

    @Test
    fun focusIsSetAfterTheEditsOnlyWhenItChangesAndClearedByANormalPreview() {
        val rt = valued("retouch", 4)
        val out = ByteArrayOutputStream()
        val focused = worker.handle(request(id = "f-1", session = "s1", edits = listOf(rt), focusOperation = "retouch", output = out))
        assertEquals(EngineOutcome.SUCCESS, focused.outcome)
        assertEquals("PREVIEW-DATA", out.toString())
        // the edits first (a retouch turned on this session must exist), then the focus, then the render
        val editAt = bridge.calls.indexOfFirst { it.startsWith("edit:7:retouch") }
        val focusAt = bridge.calls.indexOf("focus:7:retouch:0")
        assertTrue(editAt in 0 until focusAt)
        assertTrue(focusAt < bridge.calls.indexOfFirst { it.startsWith("preview:") })
        // the same focus again: no engine call
        worker.handle(request(id = "f-2", session = "s1", edits = listOf(rt), focusOperation = "retouch"))
        assertEquals(1, bridge.calls.count { it.startsWith("focus:") })
        // a normal preview clears it before rendering
        worker.handle(request(id = "f-3", session = "s1", edits = listOf(rt)))
        assertEquals("focus:7:null:0", bridge.calls.last { it.startsWith("focus:") })
        assertTrue(bridge.calls.lastIndexOf("focus:7:null:0") < bridge.calls.lastIndexOf("preview:7:2048"))
        // and further normal previews leave it alone
        worker.handle(request(id = "f-4", session = "s1", edits = listOf(rt)))
        assertEquals(2, bridge.calls.count { it.startsWith("focus:") })
    }

    @Test
    fun focusedGeometryCarriesTheFocusFrameAndOtherInfoClearsTheFocus() {
        val geometry = worker.handleSessionInfo(
            request(id = "g-1", session = "s1", maskGeometryGrid = 5, focusOperation = "retouch", focusPriority = 1),
        )
        assertEquals(EngineOutcome.SUCCESS, geometry.outcome)
        assertEquals(128, geometry.focusFrame!!.size)
        val focusAt = bridge.calls.indexOf("focus:7:retouch:1")
        assertTrue(focusAt in 0 until bridge.calls.indexOf("maskGeometry:7:5"))
        assertTrue(bridge.calls.indexOf("maskGeometry:7:5") < bridge.calls.indexOf("focusFrame:7"))
        // an unfocused geometry has no frame and clears the focus
        val plain = worker.handleSessionInfo(request(id = "g-2", session = "s1", maskGeometryGrid = 5))
        assertNull(plain.focusFrame)
        assertEquals("focus:7:null:0", bridge.calls.last { it.startsWith("focus:") })
        assertEquals(1, bridge.calls.count { it == "focusFrame:7" })
    }

    @Test
    fun focusValidationAndNativeFailure() {
        assertEquals(EngineOutcome.INVALID_REQUEST, worker.handle(request(id = "v-1", focusOperation = "retouch")).outcome)
        assertEquals(EngineOutcome.INVALID_REQUEST, worker.handle(request(id = "v-2", session = "s1", focusOperation = "")).outcome)
        assertEquals(
            EngineOutcome.INVALID_REQUEST,
            worker.handle(request(id = "v-3", session = "s1", focusOperation = "retouch", focusPriority = -1)).outcome,
        )
        // session info: only with a mask geometry
        assertEquals(
            EngineOutcome.INVALID_REQUEST,
            worker.handleSessionInfo(request(id = "v-4", session = "s1", focusOperation = "retouch")).outcome,
        )
        // not for sidecar writes
        assertEquals(EngineOutcome.INVALID_REQUEST, worker.handleSidecar(request(id = "v-5", focusOperation = "retouch")).outcome)
        assertFalse(bridge.calls.any { it.startsWith("focus:") })
        // the engine refuses (no such instance): a native error, and the next request tries again
        bridge.focusStatus = 13
        val failed = worker.handle(request(id = "v-6", session = "s1", focusOperation = "retouch", focusPriority = 3))
        assertEquals(EngineOutcome.NATIVE_ERROR, failed.outcome)
        assertEquals(13, failed.status)
        assertFalse(bridge.calls.any { it.startsWith("preview:") })
        bridge.focusStatus = 0
        val retried = worker.handle(request(id = "v-7", session = "s1", focusOperation = "retouch", focusPriority = 3))
        assertEquals(EngineOutcome.SUCCESS, retried.outcome)
        assertEquals(2, bridge.calls.count { it == "focus:7:retouch:3" })
    }

    @Test
    fun aZoomedViewRendersTheRectangleInTheSameSession() {
        val ex = valued("exposure", 2)
        worker.handle(request(id = "z-0", session = "s1", edits = listOf(ex), max = 1024))
        val out = ByteArrayOutputStream()
        val rect = floatArrayOf(0.25f, 0.5f, 0.5f, 0.75f)
        val zoomed = worker.handle(request(
            id = "z-1", session = "s1", edits = listOf(ex), max = 1024, output = out, regionRect = rect, regionWidth = 1080,
        ))
        assertEquals(EngineOutcome.SUCCESS, zoomed.outcome)
        assertEquals("REGION-DATA", out.toString())
        assertEquals(listOf(0.249f, 0.499f, 0.501f, 0.751f, 1024f, 683f), zoomed.regionRect!!.map { Math.round(it * 1000) / 1000f })
        assertEquals("region:7:1024:0.25,0.5,0.5,0.75:1080", bridge.calls.last())
        // the same session and edits: no reopen, no second edit, no whole-image preview for the zoomed request
        assertEquals(1, bridge.calls.count { it == "open" })
        assertEquals(1, bridge.calls.count { it.startsWith("edit:7:exposure") })
        assertEquals(1, bridge.calls.count { it.startsWith("preview:") })
        // a changed edit is applied before the zoomed render, like before a preview
        worker.handle(request(
            id = "z-2", session = "s1", edits = listOf(valued("exposure", 3)), max = 1024, regionRect = rect, regionWidth = 1080,
        ))
        assertTrue(bridge.calls.indexOfLast { it.startsWith("edit:7:exposure") } < bridge.calls.lastIndexOf(bridge.calls.last()))
        assertEquals(2, bridge.calls.count { it.startsWith("edit:7:exposure") })
        assertTrue(bridge.calls.last().startsWith("region:"))
        // a normal preview carries no rectangle
        assertNull(worker.handle(request(id = "z-3", session = "s1", edits = listOf(valued("exposure", 3)), max = 1024)).regionRect)
    }

    @Test
    fun zoomedViewValidationAndNativeFailure() {
        val rect = floatArrayOf(0.1f, 0.1f, 0.4f, 0.3f)
        val invalid = listOf(
            request(id = "zv-1", max = 1024, regionRect = rect, regionWidth = 800), // no session
            request(id = "zv-2", session = "s1", max = 0, regionRect = rect, regionWidth = 800), // unknown preview size
            request(id = "zv-3", session = "s1", max = 1024, regionRect = floatArrayOf(0.4f, 0.1f, 0.1f, 0.3f), regionWidth = 800),
            request(id = "zv-4", session = "s1", max = 1024, regionRect = floatArrayOf(-0.1f, 0.1f, 0.4f, 0.3f), regionWidth = 800),
            request(id = "zv-5", session = "s1", max = 1024, regionRect = floatArrayOf(0.1f, 0.1f, 0.4f, 1.2f), regionWidth = 800),
            request(id = "zv-6", session = "s1", max = 1024, regionRect = floatArrayOf(0.1f, 0.1f, 0.4f), regionWidth = 800),
            request(id = "zv-7", session = "s1", max = 1024, regionRect = floatArrayOf(0.1f, Float.NaN, 0.4f, 0.3f), regionWidth = 800),
            request(id = "zv-8", session = "s1", max = 1024, regionRect = rect, regionWidth = 0),
            request(id = "zv-9", session = "s1", max = 1024, regionRect = rect, regionWidth = EngineProtocol.MAX_REGION_SIDE + 1),
            request(id = "zv-10", session = "s1", max = 1024, regionWidth = 800), // a width without a rectangle
            request(id = "zv-11", session = "s1", max = 1024, regionRect = rect, regionWidth = 800, maskOperation = "exposure"),
        )
        invalid.forEach { assertEquals(it.requestId, EngineOutcome.INVALID_REQUEST, worker.handle(it).outcome) }
        assertEquals(
            EngineOutcome.INVALID_REQUEST,
            worker.handleSidecar(request(id = "zv-12", session = "s1", max = 1024, regionRect = rect, regionWidth = 800)).outcome,
        )
        assertFalse(bridge.calls.any { it.startsWith("region:") })
        // the engine fails: a native error that closes the session, like a failed preview
        bridge.regionStatus = 9
        val failed = worker.handle(request(id = "zv-13", session = "s1", max = 1024, regionRect = rect, regionWidth = 800))
        assertEquals(EngineOutcome.NATIVE_ERROR, failed.outcome)
        assertEquals(9, failed.status)
        assertEquals("close:7", bridge.calls.last())
    }

    @Test
    fun maskPreviewRendersTheInstanceMaskThroughTheSession() {
        val crop = valued("crop", 3)
        worker.handle(request(id = "prev-1", session = "s1", edits = listOf(crop)))
        val out = ByteArrayOutputStream()
        val mask = worker.handle(request(
            id = "mask-1", session = "s1", edits = listOf(crop), maskOperation = "exposure", maskPriority = 1, output = out,
        ))
        assertEquals(EngineOutcome.SUCCESS, mask.outcome)
        assertEquals("MASK-DATA", out.toString())
        assertTrue(bridge.calls.any { it == "mask:7:exposure:1:2048:0" })
        // the edits were already applied: not again, and no extra preview render
        assertEquals(1, bridge.calls.count { it.startsWith("edit:7:crop") })
        assertEquals(1, bridge.calls.count { it.startsWith("preview:") })
        // the next normal preview renders the image again
        worker.handle(request(id = "prev-2", session = "s1", edits = listOf(crop)))
        assertEquals(2, bridge.calls.count { it.startsWith("preview:") })
    }

    @Test
    fun maskPreviewValidationAndNativeFailure() {
        val noSession = worker.handle(request(id = "m-1", maskOperation = "exposure"))
        assertEquals(EngineOutcome.INVALID_REQUEST, noSession.outcome)
        val badOp = worker.handle(request(id = "m-2", session = "s1", maskOperation = ""))
        assertEquals(EngineOutcome.INVALID_REQUEST, badOp.outcome)
        val badPriority = worker.handle(request(id = "m-3", session = "s1", maskOperation = "exposure", maskPriority = -1))
        assertEquals(EngineOutcome.INVALID_REQUEST, badPriority.outcome)
        assertFalse(bridge.calls.any { it.startsWith("mask:") })
        // an unknown op is not rejected client-side anymore (the mask button appears for every blending-capable
        // module the engine reports): it reaches the engine, and dd_host_render_mask fails closed for it
        bridge.renderStatus = 12
        val unknownOp = worker.handle(request(id = "m-2b", session = "s1", maskOperation = "nosuchop"))
        assertEquals(EngineOutcome.NATIVE_ERROR, unknownOp.outcome)
        assertEquals(12, unknownOp.status)
        assertTrue(bridge.calls.any { it == "mask:7:nosuchop:0:2048:0" })
        bridge.renderStatus = 11
        val failed = worker.handle(request(id = "m-4", session = "s1", maskOperation = "exposure"))
        assertEquals(EngineOutcome.NATIVE_ERROR, failed.outcome)
        assertEquals(11, failed.status)
        bridge.renderStatus = 0
    }

    @Test
    fun sessionInfoWithAPickBoxAnswersWithTheAutoExposure() {
        bridge.exposureAutoEv = -0.75
        val ok = worker.handleSessionInfo(
            request(id = "auto-1", session = "s1", pickBox = doubleArrayOf(0.2, 0.3, 0.6, 0.7),
                pickTarget = EngineProtocol.PICK_EXPOSURE, targetL = 50.0),
        )
        assertEquals(EngineOutcome.SUCCESS, ok.outcome)
        assertEquals(-0.75, ok.autoValue, 0.0)
        assertTrue(bridge.calls.any { it.startsWith("exposureAuto:0.2,0.3,0.6,0.7:50.0") })
        // an invalid box is rejected without touching the engine
        val bad = worker.handleSessionInfo(
            request(id = "auto-2", session = "s1", pickBox = doubleArrayOf(0.9, 0.9, 0.1, 0.1),
                pickTarget = EngineProtocol.PICK_EXPOSURE),
        )
        assertEquals(EngineOutcome.INVALID_REQUEST, bad.outcome)
        // a pick box without a target (or with an unknown one) is rejected without touching the engine
        val noTarget = worker.handleSessionInfo(request(id = "auto-3", session = "s1", pickBox = doubleArrayOf(0.2, 0.3, 0.6, 0.7)))
        assertEquals(EngineOutcome.INVALID_REQUEST, noTarget.outcome)
        val unknownTarget = worker.handleSessionInfo(
            request(id = "auto-4", session = "s1", pickBox = doubleArrayOf(0.2, 0.3, 0.6, 0.7), pickTarget = "cbBogus"),
        )
        assertEquals(EngineOutcome.INVALID_REQUEST, unknownTarget.outcome)
        assertEquals(1, bridge.calls.count { it.startsWith("exposureAuto") })
    }

    @Test
    fun sessionInfoWithAPickBoxAnswersWithTheColorBalanceFulcrums() {
        bridge.colorBalanceValue = 3.5
        val box = doubleArrayOf(0.1, 0.1, 0.4, 0.4)
        val white = worker.handleSessionInfo(
            request(id = "cb-1", session = "s1", pickBox = box, pickTarget = EngineProtocol.PICK_CB_WHITE_FULCRUM),
        )
        assertEquals(EngineOutcome.SUCCESS, white.outcome)
        assertEquals(3.5, white.autoValue, 0.0)
        assertTrue(bridge.calls.contains("colorBalanceAuto:0.1,0.1,0.4,0.4:$CB_FULCRUM_WHITE"))
        val gray = worker.handleSessionInfo(
            request(id = "cb-2", session = "s1", pickBox = box, pickTarget = EngineProtocol.PICK_CB_GRAY_FULCRUM),
        )
        assertEquals(EngineOutcome.SUCCESS, gray.outcome)
        assertEquals(3.5, gray.autoValue, 0.0)
        assertTrue(bridge.calls.contains("colorBalanceAuto:0.1,0.1,0.4,0.4:$CB_FULCRUM_GRAY"))
        // a target without a pick box is rejected without touching the engine
        val noBox = worker.handleSessionInfo(request(id = "cb-3", session = "s1", pickTarget = EngineProtocol.PICK_CB_WHITE_FULCRUM))
        assertEquals(EngineOutcome.INVALID_REQUEST, noBox.outcome)
        assertEquals(2, bridge.calls.count { it.startsWith("colorBalanceAuto") })
    }

    @Test
    fun protocol23AnswersTheImageOptionsOfTheSession() {
        val answer = worker.handleSessionInfo(request(id = "io-1", session = "s1", imageOptions = true))
        assertEquals(EngineOutcome.SUCCESS, answer.outcome)
        assertEquals(bridge.imageOptionsValue, answer.imageOptions)
        assertEquals(1, bridge.calls.count { it.startsWith("imageOptions") })
        // the session stays open: a second question reuses it
        worker.handleSessionInfo(request(id = "io-2", session = "s1", imageOptions = true))
        assertEquals(1, bridge.calls.count { it.startsWith("open") })
        // no mix with defaults or picks
        assertEquals(EngineOutcome.INVALID_REQUEST,
            worker.handleSessionInfo(request(id = "io-3", session = "s1", imageOptions = true, defaultsOperation = "exposure")).outcome)
        bridge.imageOptionsValue = null
        assertEquals(EngineOutcome.NATIVE_ERROR, worker.handleSessionInfo(request(id = "io-4", session = "s1", imageOptions = true)).outcome)
    }

    @Test
    fun protocol15AnswersModuleDefaultsPickStatsAndTheHighlightMask() {
        val defaults = worker.handleSessionInfo(request(id = "fd-1", session = "s1", defaultsOperation = "filmicrgb"))
        assertEquals(EngineOutcome.SUCCESS, defaults.outcome)
        assertEquals(116, defaults.moduleDefaults!!.size)
        assertTrue(bridge.calls.contains("moduleDefaults:filmicrgb"))
        // only editable modules, and no mix with a pick
        assertEquals(EngineOutcome.INVALID_REQUEST, worker.handleSessionInfo(request(id = "fd-2", session = "s1", defaultsOperation = "liquify")).outcome)
        // protocol 21: a new instance's defaults pass its multi_priority; a negative one is invalid
        assertEquals(EngineOutcome.SUCCESS, worker.handleSessionInfo(request(id = "fd-3", session = "s1", defaultsOperation = "exposure", defaultsPriority = 2)).outcome)
        assertTrue(bridge.calls.contains("moduleDefaults:exposure:2"))
        assertEquals(EngineOutcome.INVALID_REQUEST, worker.handleSessionInfo(request(id = "fd-4", session = "s1", defaultsOperation = "exposure", defaultsPriority = -1)).outcome)
        val box = doubleArrayOf(0.1, 0.2, 0.3, 0.4)
        val stats = worker.handleSessionInfo(
            request(id = "ps-1", session = "s1", pickBox = box, pickTarget = EngineProtocol.PICK_STATS, pickOperation = "filmicrgb", pickPriority = 1),
        )
        assertEquals(EngineOutcome.SUCCESS, stats.outcome)
        assertEquals(EngineProtocol.PICK_STATS_COUNT, stats.pickStats!!.size)
        assertTrue(bridge.calls.contains("pickStats:filmicrgb:1:0.1,0.2,0.3,0.4"))
        listOf(
            request(id = "ps-2", session = "s1", pickTarget = EngineProtocol.PICK_STATS, pickOperation = "filmicrgb"),
            request(id = "ps-3", session = "s1", pickBox = box, pickTarget = EngineProtocol.PICK_STATS),
            request(id = "ps-4", session = "s1", pickBox = box, pickTarget = EngineProtocol.PICK_STATS, pickOperation = "filmicrgb", pickPriority = -1),
        ).forEach { assertEquals(EngineOutcome.INVALID_REQUEST, worker.handleSessionInfo(it).outcome) }
        assertEquals(1, bridge.calls.count { it.startsWith("pickStats") })
        // the highlight mask preview renders through dd_host_render_filmic_mask
        val out = ByteArrayOutputStream()
        val mask = worker.handle(request(id = "hm-1", session = "s1", output = out, maskOperation = "filmicrgb", maskPriority = 0, highlightMask = true))
        assertEquals(EngineOutcome.SUCCESS, mask.outcome)
        assertEquals("FILMIC-MASK-DATA", out.toString())
        assertEquals(EngineOutcome.INVALID_REQUEST, worker.handle(request(id = "hm-2", session = "s1", maskOperation = "exposure", highlightMask = true)).outcome)
        assertEquals(EngineOutcome.INVALID_REQUEST, worker.handle(request(id = "hm-3", session = "s1", highlightMask = true)).outcome)
    }

    @Test
    fun aNormalPreviewReturnsTheFullSizeButMaskPreviewsDoNot() {
        val preview = worker.handle(request(id = "fs-1", session = "s1"))
        assertEquals(EngineOutcome.SUCCESS, preview.outcome)
        assertEquals(listOf(6000f, 4000f), preview.fullSize!!.toList())
        assertEquals(1, bridge.fullSizeQueries)
        val mask = worker.handle(request(id = "fs-2", session = "s1", maskOperation = "filmicrgb", highlightMask = true))
        assertNull(mask.fullSize)
        assertEquals(1, bridge.fullSizeQueries)
        // a failed size query keeps the preview: the app falls back to its 8x limit
        bridge.fullSizeStatus = 3
        val noSize = worker.handle(request(id = "fs-3", session = "s1"))
        assertEquals(EngineOutcome.SUCCESS, noSize.outcome)
        assertNull(noSize.fullSize)
    }

    @Test
    fun protocol25DeliversTheAshiftInputAndMapsItsStructurePoints() {
        val out = ByteArrayOutputStream()
        val input = worker.handle(request(id = "as-1", session = "s1", output = out, ashiftInput = true, ashiftPriority = 1))
        assertEquals(EngineOutcome.SUCCESS, input.outcome)
        assertEquals("DDAI-DATA", out.toString())
        assertEquals(listOf(1000f, 500f, 0f, 0f, 1f), input.ashiftInput!!.toList())
        assertTrue(bridge.calls.contains("ashiftInput:1"))
        val toParams = worker.handleSessionInfo(request(id = "as-2", session = "s1", ashiftPoints = floatArrayOf(0.5f, 0.5f),
            ashiftDirection = EngineProtocol.ASHIFT_TO_PARAMS))
        assertEquals(EngineOutcome.SUCCESS, toParams.outcome)
        assertEquals(listOf(1000f, 500f, 500f, 250f), toParams.ashiftPoints!!.toList())
        assertTrue(bridge.calls.contains("ashiftPoints:0:0:0.5,0.5"))
        // the session stays open for both
        assertEquals(1, bridge.calls.count { it.startsWith("open") })
        listOf(
            request(id = "av-1", ashiftInput = true), // no session
            request(id = "av-2", session = "s1", ashiftInput = true, ashiftPriority = -1),
            request(id = "av-3", session = "s1", ashiftInput = true, maskOperation = "retouch"),
        ).forEach { assertEquals(it.requestId, EngineOutcome.INVALID_REQUEST, worker.handle(it).outcome) }
        listOf(
            request(id = "ap-1", session = "s1", ashiftPoints = floatArrayOf(0.5f)), // odd count
            request(id = "ap-2", session = "s1", ashiftPoints = FloatArray(202)),
            request(id = "ap-3", session = "s1", ashiftPoints = floatArrayOf(0f, 0f), ashiftDirection = 2),
            request(id = "ap-4", session = "s1", ashiftPoints = floatArrayOf(Float.NaN, 0f)),
            request(id = "ap-5", session = "s1", ashiftPoints = floatArrayOf(0f, 0f), defaultsOperation = "ashift"),
        ).forEach { assertEquals(it.requestId, EngineOutcome.INVALID_REQUEST, worker.handleSessionInfo(it).outcome) }
        bridge.ashiftStatus = 7
        assertEquals(EngineOutcome.NATIVE_ERROR,
            worker.handleSessionInfo(request(id = "ap-6", session = "s1", ashiftPoints = floatArrayOf(0f, 0f))).outcome)
        assertEquals(EngineOutcome.NATIVE_ERROR, worker.handle(request(id = "as-3", session = "s1", ashiftInput = true)).outcome)
    }

    @Test
    fun retouchsWaveletScaleDisplayRendersThroughItsOwnCallAndReturnsTheLevels() {
        val out = ByteArrayOutputStream()
        val shown = worker.handle(request(id = "ws-1", session = "s1", output = out, max = 1024, maskOperation = "retouch", maskPriority = 1, retouchScale = 1))
        assertEquals(EngineOutcome.SUCCESS, shown.outcome)
        assertEquals("SCALE-DATA", out.toString())
        assertEquals(listOf(-3f, 0f, 3f), shown.retouchLevels!!.toList())
        assertTrue(bridge.calls.contains("retouchScale:1:false:1024"))
        val auto = worker.handle(request(id = "ws-2", session = "s1", maskOperation = "retouch", retouchScale = 2))
        assertEquals(listOf(-0.5f, 0.1f, 0.9f), auto.retouchLevels!!.toList())
        assertTrue(bridge.calls.any { it.startsWith("retouchScale:0:true") })
        // a normal preview has no levels
        assertNull(worker.handle(request(id = "ws-3", session = "s1")).retouchLevels)
        listOf(
            request(id = "wv-1", session = "s1", retouchScale = 1), // no retouch instance
            request(id = "wv-2", session = "s1", maskOperation = "exposure", retouchScale = 1),
            request(id = "wv-3", session = "s1", maskOperation = "retouch", retouchScale = 3),
            request(id = "wv-4", session = "s1", maskOperation = "retouch", retouchScale = 1, highlightMask = true),
            request(id = "wv-5", session = "s1", max = 1024, maskOperation = "retouch", retouchScale = 1,
                regionRect = floatArrayOf(0.1f, 0.1f, 0.4f, 0.3f), regionWidth = 800),
        ).forEach { assertEquals(it.requestId, EngineOutcome.INVALID_REQUEST, worker.handle(it).outcome) }
        // a native failure closes the session like the other renders
        bridge.retouchScaleStatus = 5
        assertEquals(EngineOutcome.NATIVE_ERROR, worker.handle(request(id = "ws-4", session = "s1", maskOperation = "retouch", retouchScale = 1)).outcome)
    }

    @Test
    fun sessionInfoAnswersTheAgxPickerStatisticsAndTheEffectiveExposure() {        val box = doubleArrayOf(0.1, 0.1, 0.4, 0.4)
        val stats = listOf(EngineProtocol.PICK_AGX_MIN, EngineProtocol.PICK_AGX_MAX, EngineProtocol.PICK_AGX_LUMINANCE)
        stats.forEachIndexed { stat, target ->
            val result = worker.handleSessionInfo(
                request(id = "agx-$stat", session = "s1", pickBox = box, pickTarget = target, pickPriority = 2),
            )
            assertEquals(EngineOutcome.SUCCESS, result.outcome)
            assertEquals(0.1 * (stat + 1), result.autoValue, 1e-12)
            assertTrue(bridge.calls.contains("agxPick:0.1,0.1,0.4,0.4:2:$stat"))
        }
        assertEquals(listOf(AGX_PICK_MIN, AGX_PICK_MAX, AGX_PICK_LUMINANCE), listOf(0, 1, 2))
        // read exposure needs no box, and rejects one
        val exposure = worker.handleSessionInfo(request(id = "agx-ev", session = "s1", pickTarget = EngineProtocol.PICK_EFFECTIVE_EXPOSURE))
        assertEquals(EngineOutcome.SUCCESS, exposure.outcome)
        assertEquals(0.7, exposure.autoValue, 0.0)
        val withBox = worker.handleSessionInfo(
            request(id = "agx-ev2", session = "s1", pickBox = box, pickTarget = EngineProtocol.PICK_EFFECTIVE_EXPOSURE),
        )
        assertEquals(EngineOutcome.INVALID_REQUEST, withBox.outcome)
        // a negative instance and a statistic without a box are rejected before the engine
        val negative = worker.handleSessionInfo(
            request(id = "agx-n", session = "s1", pickBox = box, pickTarget = EngineProtocol.PICK_AGX_MAX, pickPriority = -1),
        )
        assertEquals(EngineOutcome.INVALID_REQUEST, negative.outcome)
        val noBox = worker.handleSessionInfo(request(id = "agx-nb", session = "s1", pickTarget = EngineProtocol.PICK_AGX_MAX))
        assertEquals(EngineOutcome.INVALID_REQUEST, noBox.outcome)
        assertEquals(3, bridge.calls.count { it.startsWith("agxPick") })
        assertEquals(1, bridge.calls.count { it.startsWith("effectiveExposure") })
        // a native failure is reported, not turned into a value
        bridge.agxPickStatus = 5
        val failed = worker.handleSessionInfo(
            request(id = "agx-f", session = "s1", pickBox = box, pickTarget = EngineProtocol.PICK_AGX_MIN),
        )
        assertEquals(EngineOutcome.NATIVE_ERROR, failed.outcome)
        assertTrue(failed.autoValue.isNaN())
    }

    @Test
    fun sessionInfoWithAPickBoxAnswersWithTheColorHarmonizerHue() {        bridge.hueValue = 0.31
        val box = doubleArrayOf(0.1, 0.1, 0.4, 0.4)
        val result = worker.handleSessionInfo(
            request(id = "ch-1", session = "s1", pickBox = box, pickTarget = "chAnchor"),
        )
        assertEquals(EngineOutcome.SUCCESS, result.outcome)
        assertEquals(0.31, result.autoValue, 0.0)
        assertTrue(bridge.calls.contains("hueAuto:0.1,0.1,0.4,0.4"))
        // every custom node hue field is a pick target too
        val node = worker.handleSessionInfo(
            request(id = "ch-2", session = "s1", pickBox = box, pickTarget = "chCustomHue2"),
        )
        assertEquals(EngineOutcome.SUCCESS, node.outcome)
        assertEquals(2, bridge.calls.count { it.startsWith("hueAuto") })
    }

    @Test
    fun rejectsInvalidEditsWithoutTouchingTheEngine() {
        val invalid = listOf(
            worker.handleSidecar(request(withSidecar = false, edits = listOf(edit()))), // edits need the sidecar
            worker.handleSidecar(request(edits = listOf(edit(), edit(), edit(priority = 1)))), // the same instance twice
            worker.handle(request(edits = List(EngineProtocol.MAX_EDITS + 1) { edit(priority = it) })),
            worker.handle(request(edits = listOf(edit("liquify")))),
            worker.handle(request(edits = listOf(edit(priority = -1)))),
            worker.handle(request(edits = listOf(edit(size = 0)))),
            worker.handle(request(edits = listOf(edit(size = EngineProtocol.MAX_PARAMS_BYTES + 1)))),
        )
        invalid.forEach { assertEquals(EngineOutcome.INVALID_REQUEST, it.outcome) }
        assertTrue(bridge.calls.isEmpty())
    }

    @Test
    fun aSidecarWriteWithoutEditsReserializesThePassedSidecar() {
        // protocol 13: a baseline-only save (rewound or compressed history) carries no edits; the engine
        // re-serializes the passed sidecar and the Kotlin validator adopts the fresh native hash
        bridge.calls.clear()
        val result = worker.handleSidecar(request(id = "rewind", sidecar = "TRUNCATED-XMP"))
        assertEquals(EngineOutcome.SUCCESS, result.outcome)
        assertEquals("TRUNCATED-XMP", bridge.stagedSidecar)
        assertTrue(bridge.calls.contains("write:7"))
        assertFalse(bridge.calls.any { it.startsWith("edit") })
    }

    @Test
    fun reportsEditAndWriteStagesToTheFaultHook() {
        val stages = mutableListOf<String>()
        val hooked = EngineWorker(files, bridge, staging, faults = { stages += it }) { unusable = true }
        hooked.handleSidecar(request(edits = listOf(edit())))
        assertEquals(listOf("initialize", "stage", "open", "edit", "write", "deliver"), stages)
    }

    @Test
    fun setsTheWorkflowBeforeTheFirstOpenAndOnlyWhenItChanges() {
        val filmic = "scene-referred (filmic)"
        worker.handleSidecar(request("a", withSidecar = false, workflow = filmic))
        assertEquals(listOf(filmic to bridge.calls.indexOf("open")), bridge.workflows)
        worker.handle(request("b", workflow = filmic))
        assertEquals(1, bridge.workflows.size)
        worker.handleExport(exportRequest(workflow = "none"))
        assertEquals(listOf(filmic, "none"), bridge.workflows.map { it.first })
        assertEquals("open", bridge.calls[bridge.workflows.last().second])
    }

    @Test
    fun aDifferentWorkflowReopensThePreviewSession() {
        worker.handle(request("a", session = "img"))
        worker.handle(request("b", session = "img"))
        assertEquals(1, bridge.calls.count { it == "open" })
        worker.handle(request("c", session = "img", workflow = "display-referred (legacy)"))
        assertEquals(listOf("close:7", "open", "preview:7:2048"), bridge.calls.takeLast(3))
        assertEquals(
            listOf(EngineProtocol.DEFAULT_WORKFLOW, "display-referred (legacy)"),
            bridge.workflows.map { it.first },
        )
    }

    @Test
    fun rejectsAnUnknownWorkflow() {
        val result = worker.handle(request(workflow = "scene-referred (unknown)"))
        assertEquals(EngineOutcome.INVALID_REQUEST, result.outcome)
        assertTrue(bridge.calls.isEmpty())
        assertTrue(bridge.workflows.isEmpty())
    }

    @Test
    fun aFailedWorkflowOpensNothingAndIsSetAgainNextTime() {
        bridge.workflowStatus = 3
        val output = ByteArrayOutputStream()
        assertEquals(EngineOutcome.NATIVE_ERROR, worker.handle(request("a", output = output)).outcome)
        assertEquals(EngineOutcome.NATIVE_ERROR, worker.handle(request("b", session = "img")).outcome)
        assertFalse("open" in bridge.calls)
        assertEquals(0, output.size())
        assertTrue(staging.listFiles().orEmpty().isEmpty())
        bridge.workflowStatus = 0
        assertEquals(EngineOutcome.SUCCESS, worker.handle(request("c")).outcome)
        assertEquals(3, bridge.workflows.size)
    }

    @Test
    fun createsTheDefaultSidecarOfARawWithoutOne() {
        val output = ByteArrayOutputStream()
        val result = worker.handleSidecar(request(output = output, withSidecar = false))
        assertEquals(EngineOutcome.SUCCESS, result.outcome)
        assertTrue(bridge.openedWithoutSidecar)
        assertEquals("CANDIDATE-XMP", output.toString())
        assertEquals(listOf("initialize", "open", "write:7", "close:7"), bridge.calls)
        assertTrue(staging.listFiles()!!.isEmpty())
    }

    @Test
    fun editsNeedTheOpenedSidecar() {
        // edits on a RAW without sidecar: create the default first and pass it back
        assertEquals(EngineOutcome.INVALID_REQUEST, worker.handleSidecar(request(edits = listOf(edit()), withSidecar = false)).outcome)
        assertTrue(bridge.calls.isEmpty())
    }

    @Test
    fun aRenderWithoutSidecarOpensWithDefaults() {
        val output = ByteArrayOutputStream()
        assertEquals(EngineOutcome.SUCCESS, worker.handle(request(output = output, withSidecar = false)).outcome)
        assertTrue(bridge.openedWithoutSidecar)
        assertEquals("PNG-DATA", output.toString())
    }

    @Test
    fun aDefaultSidecarFailureDeliversNothing() {
        bridge.openStatus = 10
        val output = ByteArrayOutputStream()
        val result = worker.handleSidecar(request(output = output, withSidecar = false))
        assertEquals(EngineOutcome.NATIVE_ERROR, result.outcome)
        assertEquals(0, output.size())
    }

    @Test
    fun appliesSeveralEditsInOrderAndWritesOnce() {
        val output = ByteArrayOutputStream()
        val result = worker.handleSidecar(
            request(output = output, edits = listOf(edit("exposure"), edit("bilat", 0, 20), edit("sharpen", 0, 12))),
        )
        assertEquals(EngineOutcome.SUCCESS, result.outcome)
        assertEquals(
            listOf("initialize", "open", "edit:7:exposure:0:28", "edit:7:bilat:0:20", "edit:7:sharpen:0:12", "write:7", "close:7"),
            bridge.calls,
        )
    }

    @Test
    fun anEditEqualToTheOpenedParamsIsSkippedButTheOthersStillCount() {
        // the fake reports NO_CHANGES for every edit: nothing to write
        bridge.setParamsStatus = NativeStatus.NO_CHANGES
        val output = ByteArrayOutputStream()
        val result = worker.handleSidecar(request(output = output, edits = listOf(edit("exposure"), edit("sharpen", 0, 12))))
        assertEquals(EngineOutcome.NO_CHANGES, result.outcome)
        assertEquals(0, output.size())
        assertFalse(bridge.calls.any { it.startsWith("write") })
    }

    @Test
    fun anEmbeddedPreviewDeliversTheJpegAndItsOrientationWithoutOpeningTheImage() {
        val output = ByteArrayOutputStream()
        val result = worker.handle(request(output = output, rawName = "IMG_1.CR3", extension = "CR3", withSidecar = false, max = 0, embeddedPreview = true))
        assertEquals(EngineOutcome.SUCCESS, result.outcome)
        assertEquals(6.0, result.autoValue, 0.0)
        assertEquals("JPEG-DATA", output.toString())
        assertEquals(listOf("initialize", "embedded:IMG_1.CR3:RAW"), bridge.calls)
        assertTrue(staging.list()!!.isEmpty())
    }

    @Test
    fun anEmbeddedPreviewKeepsTheOpenPreviewSession() {
        assertEquals(EngineOutcome.SUCCESS, worker.handle(request(session = "photo-1")).outcome)
        assertEquals(EngineOutcome.SUCCESS, worker.handle(request(id = "req-2", withSidecar = false, max = 0, embeddedPreview = true)).outcome)
        assertFalse(bridge.calls.any { it.startsWith("close") }) // the Darkroom's session is still open
        assertEquals(EngineOutcome.SUCCESS, worker.handle(request(id = "req-3", session = "photo-1")).outcome)
        assertEquals(1, bridge.calls.count { it == "open" }) // and reused without reopening
    }

    @Test
    fun anEmbeddedPreviewFailureDeliversNothing() {
        bridge.embeddedStatus = 13
        val output = ByteArrayOutputStream()
        val result = worker.handle(request(output = output, withSidecar = false, max = 0, embeddedPreview = true))
        assertEquals(EngineOutcome.NATIVE_ERROR, result.outcome)
        assertEquals(13, result.status)
        assertEquals(0, output.size())
    }

    @Test
    fun anEmbeddedPreviewTakesNoSidecarEditsOrRenderFields() {
        val withSidecar = worker.handle(request(embeddedPreview = true))
        assertEquals(EngineOutcome.INVALID_REQUEST, withSidecar.outcome)
        val withEdits = worker.handle(request(withSidecar = false, edits = listOf(valued("exposure", 1)), embeddedPreview = true))
        assertEquals(EngineOutcome.INVALID_REQUEST, withEdits.outcome)
        val inSession = worker.handle(request(withSidecar = false, session = "photo-1", embeddedPreview = true))
        assertEquals(EngineOutcome.INVALID_REQUEST, inSession.outcome)
        assertTrue(bridge.calls.isEmpty())
    }
}