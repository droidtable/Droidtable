// SPDX-License-Identifier: GPL-3.0-or-later
package droidtable.ui

import droidtable.engine.EngineProtocol
import droidtable.storage.EditOutcome
import droidtable.storage.EditSession
import droidtable.storage.Masks
import droidtable.storage.ModuleLayouts
import droidtable.storage.ModulePresets
import droidtable.storage.PipelineOrder
import droidtable.storage.TestXmp
import droidtable.storage.XmpCanonical
import droidtable.storage.openedOf
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RgbCurveEditorTest {
    private fun model(vararg items: TestXmp.Item) =
        DarkroomModel(EditSession(openedOf(TestXmp.build(items = listOf(TestXmp.exposureItem(0f)) + items))))

    /** Params with R = [nodes] (x, y pairs), the rest the defaults. */
    private fun params(vararg nodes: Float, mode: Int = ModuleLayouts.RC_LINKED): RgbCurveParams {
        val p = RgbCurveParams.defaults()
        p.numNodes[0] = nodes.size / 2
        for (k in 0 until nodes.size / 2) {
            p.x[0][k] = nodes[2 * k]
            p.y[0][k] = nodes[2 * k + 1]
        }
        p.autoscale = mode
        return p
    }

    @Test
    fun layoutAndDefaultsAreTheV1Struct() {
        assertEquals(516, ModuleLayouts.RC_SIZE)
        val fields = ModuleLayouts.RGB_CURVE
        assertEquals(3 * 20 * 2 + 3 + 3 + 3, fields.size)
        assertTrue(fields.all { it.operation == "rgbcurve" && it.modversion == 1 && it.size == 516 })
        assertEquals((0 until 129).map { it * 4 }, fields.map { it.offset }.sorted())
        assertEquals(484, ModuleLayouts.RC_NUM_NODES[1].offset)
        assertEquals(500, ModuleLayouts.RC_TYPE[2].offset)
        assertEquals(listOf("cubic spline", "centripetal spline", "monotonic spline"), ModuleLayouts.RC_TYPE[0].choices)
        assertEquals(listOf("RGB, linked channels", "RGB, independent channels"), ModuleLayouts.RC_AUTOSCALE.choices)
        assertEquals("basic power", ModuleLayouts.RC_PRESERVE.choices!![6])
        // rgbcurve.c init: identity (0,0)-(1,1) in every channel, monotonic, linked, luminance
        val d = ModuleLayouts.defaultParams("rgbcurve")!!
        val b = ByteBuffer.wrap(d).order(ByteOrder.LITTLE_ENDIAN)
        for (c in 0 until 3) {
            assertEquals(1f, b.getFloat((c * 20 + 1) * 8), 0f)
            assertEquals(1f, b.getFloat((c * 20 + 1) * 8 + 4), 0f)
            assertEquals(2, b.getInt(480 + 4 * c))
            assertEquals(2, b.getInt(492 + 4 * c))
        }
        assertEquals(0, b.getInt(504))
        assertEquals(0, b.getInt(508))
        assertEquals(1, b.getInt(512))
        assertEquals(RgbCurveParams.defaults(), RgbCurveParams.read { ModuleLayouts.read(it, d) })
        assertTrue(ModuleLayouts.canAddAbsent("rgbcurve"))
        assertTrue("rgbcurve" in EngineProtocol.EDITABLE_OPERATIONS)
        assertTrue("rgbcurve" in Masks.BLENDING_OPERATIONS)
        assertEquals(4, ByteBuffer.wrap(XmpCanonical.decodeBlob(ModuleLayouts.defaultBlendHex("rgbcurve")))
            .order(ByteOrder.LITTLE_ENDIAN).getInt(4))
    }

    @Test
    fun pipeOrderIsDarktables() {
        // v50: color balance rgb (41.5) < rgb curve (42) < rgb levels (43) < sigmoid; legacy: filmic < levels < curve < sharpen
        val v50 = PipelineOrder.positions(PipelineOrder.V50, null, false)
        assertEquals(v50.getValue("colorbalancergb") + 1, v50.getValue("rgbcurve"))
        assertEquals(v50.getValue("rgbcurve") + 1, v50.getValue("rgblevels"))
        assertEquals(v50.getValue("rgblevels") + 1, v50.getValue("sigmoid"))
        val legacy = PipelineOrder.positions(PipelineOrder.LEGACY, null, true)
        assertEquals(legacy.getValue("filmicrgb") + 1, legacy.getValue("rgblevels"))
        assertEquals(legacy.getValue("rgblevels") + 1, legacy.getValue("rgbcurve"))
        assertEquals(legacy.getValue("rgbcurve") + 1, legacy.getValue("sharpen"))
    }

    /** rgbcurve.c init_presets compiled verbatim (gcc, dt_gui_presets_add_generic printing the params): SHA-256. */
    @Test
    fun presetsAreDesktopsByteForByte() {
        val golden = listOf(
            "contrast | compression" to "b991bb6095110cb4ba67025e492cec12b6e625739cdd71c02336969d1f3f23e6",
            "linear (gamma 1.0)" to "cbb423b112d59e7d5428ae6b356b114ab7d2f314d0334b560a816ebf6c219365",
            "contrast | medium (linear)" to "973820e5f1a680b08c93f84058724fe70e6ce381d4e952f1fc12b6108abe5873",
            "contrast | high (linear)" to "50552a76af624a62eda0c5591d4eb5433d7eeb25d5eb937241456d826c10e0f3",
            "contrast | medium (gamma 2.2)" to "88ac8eb3acef05d10d36bbe297b80800f14f12e5842a9b8acaa2c5246926ba15",
            "contrast | high (gamma 2.2)" to "ad319cfbc7257ee332168b07075fa7b6cde681c6b7b661d2e1c2e3f89d6fef6c",
            "non-contrast curve | gamma 2.0" to "ab501b0100887bae557208ece5b34fd35028cd5e089c553d9c66b50946b1ae9a",
            "non-contrast curve | gamma 0.5" to "0b2bfa55ff1cbf319cf94ad1ed356fc73765c279a87157b11933f06f6ece5bce",
            "non-contrast curve | logarithm (base 2)" to "71ed9311f97f0b6d22e1af6be1dbe2b4223bdad585cc228d3cced7d3a523e3ff",
            "non-contrast curve | exponential (base 2)" to "f1f7eea8c4f58053b99dc20addaaa5e9cb4fe8d9da2231ffe36a7f752d6011e7",
        )
        val presets = ModulePresets.of("rgbcurve")
        assertEquals(golden.map { it.first }, presets.map { it.name })
        golden.zip(presets).forEach { (g, p) ->
            assertEquals(516, p.params.size)
            val sha = MessageDigest.getInstance("SHA-256").digest(p.params).joinToString("") { "%02x".format(it) }
            assertEquals(g.first, g.second, sha)
        }
    }

    @Test
    fun aDragMovesTheNodeUnderTheFingerAndRefusesCrossingANeighbour() {
        val e = RgbCurveEditor(params(0f, 0f, 0.5f, 0.5f, 0.7f, 0.7f, 1f, 1f))
        e.press(0.51f, 0.49f)
        assertEquals(1, e.selected)
        e.drag(0.61f, 0.69f)
        assertEquals(0.6f, e.params.x[0][1], 1e-6f)
        assertEquals(0.7f, e.params.y[0][1], 1e-6f)
        assertEquals("153.0 / 178.5 ( +25.5)", e.readout())
        // _sanity_check: reaching the next node's x (or within 0.0025 of it) refuses the whole move, y included
        e.drag(0.71f, 0.9f)
        assertEquals(0.6f, e.params.x[0][1], 1e-6f)
        assertEquals(0.7f, e.params.y[0][1], 1e-6f)
        e.release()
        assertEquals(-1, e.selected)
        assertNull(e.readout())
    }

    @Test
    fun aDragAwayFromTheNodesInsertsANodeOnTheFirstMotionOnly() {
        val e = RgbCurveEditor(RgbCurveParams.defaults())
        e.press(0.3f, 0.7f)
        assertEquals(-1, e.selected)
        assertEquals(2, e.params.numNodes[0])
        e.drag(0.32f, 0.72f)
        assertEquals(3, e.params.numNodes[0])
        assertEquals(1, e.selected)
        assertEquals(0.32f, e.params.x[0][1], 0f)
        e.drag(0.35f, 0.8f)
        assertEquals(3, e.params.numNodes[0])
        assertEquals(0.35f, e.params.x[0][1], 1e-6f)
        assertEquals(0.8f, e.params.y[0][1], 1e-6f)
        // a press without motion adds nothing (desktop's plain click)
        val tap = RgbCurveEditor(RgbCurveParams.defaults())
        tap.press(0.3f, 0.7f)
        tap.release()
        assertEquals(RgbCurveParams.defaults(), tap.params)
    }

    @Test
    fun aFingerSizedRadiusFindsTheNearestNode() {
        val e = RgbCurveEditor(params(0f, 0f, 0.5f, 0.5f, 0.56f, 0.6f, 1f, 1f))
        assertEquals(-1, e.nodeAt(0.53f, 0.45f))
        assertEquals(1, e.nodeAt(0.53f, 0.45f, 0.1f, 0.1f))
        assertEquals(2, e.nodeAt(0.55f, 0.58f, 0.1f, 0.1f))
    }

    @Test
    fun doubleTapDeletesOrResetsTheNodeUnderTheFingerAndElseResetsTheCurve() {
        val e = RgbCurveEditor(params(0.1f, 0.2f, 0.5f, 0.6f, 0.9f, 0.8f).also { it.type[0] = DtDrawCurve.CUBIC_SPLINE })
        e.doubleTap(0.5f, 0.6f)
        assertEquals(2, e.params.numNodes[0])
        assertEquals(0.9f, e.params.x[0][1], 0f)
        assertEquals(0f, e.params.x[0][2], 0f)
        e.doubleTap(0.1f, 0.2f)
        assertEquals(0f, e.params.x[0][0], 0f)
        assertEquals(0f, e.params.y[0][0], 0f)
        e.doubleTap(0.9f, 0.8f)
        assertEquals(1f, e.params.x[0][1], 0f)
        assertEquals(1f, e.params.y[0][1], 0f)
        val r = RgbCurveEditor(params(0f, 0f, 0.3f, 0.5f, 0.7f, 0.9f, 1f, 1f).also { it.type[0] = DtDrawCurve.CATMULL_ROM })
        r.doubleTap(0.5f, 0.1f)
        assertEquals(2, r.params.numNodes[0])
        assertEquals(DtDrawCurve.MONOTONE_HERMITE, r.params.type[0])
        // desktop copies only the default count of nodes: the old third slot stays
        assertEquals(0.7f, r.params.x[0][2], 0f)
    }

    @Test
    fun aLongPressAwayFromTheNodesAddsOneOnTheCurveThatTheFingerThenDrags() {
        val e = RgbCurveEditor(params(0f, 0f, 0.5f, 0.75f, 1f, 1f))
        e.press(0.25f, 0.1f)
        assertTrue(e.longPress())
        assertEquals(4, e.params.numNodes[0])
        assertEquals(1, e.selected)
        assertEquals(0.25f, e.params.x[0][1], 0f)
        val (xs, ys) = params(0f, 0f, 0.5f, 0.75f, 1f, 1f).nodes(0)
        assertEquals(DtDrawCurve.calcValue(DtDrawCurve.MONOTONE_HERMITE, xs, ys, 0.25f), e.params.y[0][1], 0f)
        e.drag(0.3f, 0.15f)
        assertEquals(0.3f, e.params.x[0][1], 1e-6f)
        // on a node a long press only starts a slow drag
        val n = RgbCurveEditor(params(0f, 0f, 0.5f, 0.75f, 1f, 1f))
        n.press(0.5f, 0.75f)
        assertFalse(n.longPress())
        assertEquals(3, n.params.numNodes[0])
    }

    @Test
    fun theLinkedModeEditsOnlyRAndAModeChangeReturnsToR() {
        val independent = params(0f, 0f, 1f, 1f, mode = ModuleLayouts.RC_INDEPENDENT)
        val e = RgbCurveEditor(independent)
        assertTrue(e.showsTabs)
        e.selectChannel(RgbCurveEditor.B)
        e.press(0.4f, 0.6f)
        e.drag(0.42f, 0.62f)
        assertEquals(3, e.params.numNodes[2])
        e.release()
        e.sync(params(0f, 0f, 1f, 1f, mode = ModuleLayouts.RC_LINKED))
        assertFalse(e.showsTabs)
        assertEquals(RgbCurveEditor.R, e.channel)
    }

    @Test
    fun thePolylineExtrapolatesPastTheLastNodeLikeDesktop() {
        val e = RgbCurveEditor(params(0f, 0f, 0.5f, 0.4f, 0.8f, 0.9f))
        val line = e.polyline()
        assertEquals(256, line.size)
        val samples = e.curve()!!
        assertEquals(samples[100], line[100].second, 0f)
        val xf = floatArrayOf(0.7f * 0.8f, 0.8f * 0.8f, 0.9f * 0.8f, 1.0f * 0.8f)
        val coeffs = DtDrawCurve.estimateExp(xf, FloatArray(4) { samples[(xf[it] * 256).toInt()] })
        assertEquals(DtDrawCurve.evalExp(coeffs, 250 / 255f), line[250].second, 0f)
        assertTrue(RgbCurveEditor(params(0f, 0f, 0.5f, 0.2f, 0.5f, 0.6f, 1f, 1f)).polyline().isEmpty())
    }

    @Test
    fun middleGrayCompensationIsLabLightnessLikeDesktop() {
        // dt_XYZ_to_Lab / dt_Lab_to_XYZ for gray, compiled from darktable 5.6.2
        val x = floatArrayOf(0f, 0.001f, 0.008856f, 0.01f, 0.1845f, 0.5f, 1f)
        val l = floatArrayOf(0f, 0.00903295539f, 0.0799959153f, 0.0899144188f, 0.500374198f, 0.760692596f, 1f)
        val i = floatArrayOf(0f, 0.000110706067f, 0.000980408164f, 0.00110705639f, 0.0261935033f, 0.184186503f, 1f)
        x.indices.forEach {
            assertEquals(l[it], RgbCurveMath.compensate(x[it]), 1e-6f)
            assertEquals(i[it], RgbCurveMath.uncompensate(x[it]), 1e-6f)
        }
    }

    @Test
    fun theModeAndCompensationRunDesktopsCascades() {
        val m = model()
        val id = DarkroomModel.RGB_CURVE
        assertEquals("RGB curve", m.panels().first { it.id == id }.title)
        // a changed R curve is copied to the untouched G and B when the channels become independent
        val p = m.rgbCurveParams(id).also { it.numNodes[0] = 3; it.x[0][2] = 1f; it.y[0][2] = 1f; it.x[0][1] = 0.4f; it.y[0][1] = 0.6f }
        assertEquals(EditOutcome.APPLIED, m.setRgbCurve(id, p))
        assertEquals(EditOutcome.APPLIED, m.set(ModuleLayouts.RC_AUTOSCALE.id, 1f))
        val q = m.rgbCurveParams(id)
        for (ch in 1..2) {
            assertEquals(3, q.numNodes[ch])
            assertArrayEquals(q.x[0], q.x[ch], 0f)
            assertArrayEquals(q.y[0], q.y[ch], 0f)
        }
        // preserve colors only exists in the linked mode
        assertFalse(m.panels().first { it.id == id }.sliders.first { it.field == ModuleLayouts.RC_PRESERVE }.visible)
        // compensate middle gray moves the used nodes into Lab L, and back
        assertEquals(EditOutcome.APPLIED, m.set(ModuleLayouts.RC_COMPENSATE.id, 1f))
        val c = m.rgbCurveParams(id)
        assertEquals(RgbCurveMath.compensate(0.4f), c.x[1][1], 0f)
        assertEquals(RgbCurveMath.compensate(0.6f), c.y[2][1], 0f)
        assertEquals(EditOutcome.APPLIED, m.set(ModuleLayouts.RC_COMPENSATE.id, 0f))
        assertEquals(0.4f, m.rgbCurveParams(id).x[1][1], 1e-5f)
        // one interpolation method for all three curves
        assertEquals(EditOutcome.APPLIED, m.set(ModuleLayouts.RC_TYPE[0].id, 1f))
        assertArrayEquals(intArrayOf(1, 1, 1), m.rgbCurveParams(id).type)
    }

    @Test
    fun aGraphGestureIsOneEditAndAnUnchangedOneNone() {
        val m = model()
        val id = DarkroomModel.RGB_CURVE
        assertEquals(EditOutcome.APPLIED, m.setRgbCurve(id, m.rgbCurveParams(id)))
        assertFalse(m.panels().first { it.id == id }.edited)
        val e = RgbCurveEditor(m.rgbCurveParams(id))
        e.press(0.25f, 0.5f)
        e.drag(0.26f, 0.55f)
        e.release()
        assertEquals(EditOutcome.APPLIED, m.setRgbCurve(id, e.params))
        val panel = m.panels().first { it.id == id }
        assertTrue(panel.edited)
        assertTrue(panel.on)
        assertEquals(e.params, m.rgbCurveParams(id))
        assertEquals(1, m.session.edits.size)
    }

    @Test
    fun theCreateCurvePickerAddsDesktopsNodes() {
        // mean, min, max RGB; luminance of mean, min, max
        val stats = FloatArray(EngineProtocol.PICK_STATS_COUNT).also {
            floatArrayOf(0.4f, 0.3f, 0.2f, 0.1f, 0.05f, 0.02f, 0.9f, 0.8f, 0.7f, 0.33f, 0.06f, 0.82f).copyInto(it)
        }
        val linked = RgbCurveParams.defaults()
        RgbCurveMath.createCurve(linked, 0, stats, RgbCurveMath.CreateCurve.FLAT)
        // 0, min, mean, max, 1 then the fifth node half way between nodes 1 and 3
        assertEquals(6, linked.numNodes[0])
        assertArrayEquals(floatArrayOf(0f, 0.06f, 0.33f, (0.06f + (0.82f - 0.06f) / 2f), 0.82f, 1f), linked.nodes(0).first, 1e-6f)
        val positive = RgbCurveParams.defaults().also { it.autoscale = ModuleLayouts.RC_INDEPENDENT }
        RgbCurveMath.createCurve(positive, 1, stats, RgbCurveMath.CreateCurve.POSITIVE)
        assertEquals(0.25f, positive.x[1][2], 1e-6f)
        assertEquals(0.35f, positive.y[1][2], 1e-6f)
        assertEquals(0.05f, positive.x[1][1], 0f)
        val compensated = RgbCurveParams.defaults().also { it.compensate = true }
        RgbCurveMath.createCurve(compensated, 0, stats, RgbCurveMath.CreateCurve.NEGATIVE)
        // the mean node (x minus the negative increment) comes after the half-way node here
        assertEquals(RgbCurveMath.compensate(0.33f) + 0.05f, compensated.x[0][3], 1e-6f)
        // the "show color" overlay: luminance in the linked mode, the channel otherwise
        assertArrayEquals(floatArrayOf(0.33f, 0.06f, 0.82f), RgbCurveMath.pickerScale(linked, 0, stats), 0f)
        assertArrayEquals(floatArrayOf(0.2f, 0.02f, 0.7f), RgbCurveMath.pickerScale(positive, 2, stats), 0f)
        // through the model: one edit on the tab the picker started from
        val m = model()
        val outcome = RgbPicks.apply(m, RgbPick(DarkroomModel.RGB_CURVE, 0, RgbPick.Action.CURVE_FLAT), stats)
        assertEquals(EditOutcome.APPLIED, outcome)
        assertEquals(linked, m.rgbCurveParams(DarkroomModel.RGB_CURVE))
        assertNull(RgbPicks.apply(m, RgbPick(DarkroomModel.RGB_CURVE, 0, RgbPick.Action.CURVE_SHOW), stats))
        assertEquals(DarkroomModel.RGB_CURVE, RgbPick(DarkroomModel.RGB_CURVE, 0, RgbPick.Action.CURVE_SHOW).operation)
    }

    @Test
    fun aBlackBoxGivesDesktopsDuplicateNodeAndANotice() {
        // the box minimum is 0: darktable inserts (0,0) next to the first node, a curve it cannot interpolate
        val stats = FloatArray(EngineProtocol.PICK_STATS_COUNT).also {
            floatArrayOf(0.2f, 0.1f, 0.1f, 0f, 0f, 0f, 0.7f, 0.6f, 0.5f, 0.12f, 0f, 0.62f).copyInto(it)
        }
        val m = model()
        val pick = RgbPick(DarkroomModel.RGB_CURVE, 0, RgbPick.Action.CURVE_FLAT)
        assertEquals(EditOutcome.APPLIED, RgbPicks.apply(m, pick, stats))
        val p = m.rgbCurveParams(DarkroomModel.RGB_CURVE)
        assertEquals(0f, p.x[0][0], 0f)
        assertEquals(0f, p.x[0][1], 0f)
        assertEquals(RgbPicks.NOTE_INVALID_CURVE, RgbPicks.notice(m, pick))
        assertTrue(RgbCurveEditor(p).polyline().isEmpty())
        assertNull(RgbPicks.notice(m, RgbPick(DarkroomModel.RGB_CURVE, 0, RgbPick.Action.CURVE_SHOW)))
        assertNull(RgbPicks.notice(model(), pick))
    }

    @Test
    fun anExistingInstanceIsReadFromItsParams() {
        val p = ModulePresets.of("rgbcurve").first { it.name == "contrast | compression" }.params
        val m = model(TestXmp.newInstanceItem("rgbcurve", p, 1))
        val read = m.rgbCurveParams(DarkroomModel.RGB_CURVE)
        assertEquals(6, read.numNodes[0])
        assertEquals(0.076613f, read.x[0][2], 0f)
        assertTrue(read.compensate)
        assertEquals(DtDrawCurve.CUBIC_SPLINE, read.type[0])
        assertTrue(m.panels().first { it.id == DarkroomModel.RGB_CURVE }.on)
    }
}
