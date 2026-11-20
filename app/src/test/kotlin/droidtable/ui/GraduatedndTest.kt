// SPDX-License-Identifier: GPL-3.0-or-later
package droidtable.ui

import droidtable.engine.EngineProtocol
import droidtable.storage.BlendColorspace
import droidtable.storage.EditOutcome
import droidtable.storage.EditSession
import droidtable.storage.GradientPoint
import droidtable.storage.MaskType
import droidtable.storage.ModuleLayouts
import droidtable.storage.SidecarValidation
import droidtable.storage.SidecarValidator
import droidtable.storage.TestXmp
import droidtable.storage.XmpCanonical
import droidtable.storage.openedOf
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The graduated density module (graduatednd v1): its card (desktop's sliders, no offset slider, the hue/saturation
 * tracks), its params layout, and the "Edit graduated density" view — the module's line as one straight gradient
 * form in the module's own frame, whose anchor/rotation/ramp edges become rotation, offset and hardness
 * (GraduatedndGeometry against graduatednd.c's process() formula, GraduatedndEditor).
 */
class GraduatedndTest {
    private fun le(params: ByteArray) = ByteBuffer.wrap(params).order(ByteOrder.LITTLE_ENDIAN)

    private fun model(items: List<TestXmp.Item> = listOf(TestXmp.exposureItem(0.5f))) =
        DarkroomModel(EditSession(openedOf(TestXmp.build(items = items))))

    /** graduatednd.c process(): the scaled line coordinate L * filter_hardness at buffer fractions (u, w). */
    private fun ramp(u: Float, w: Float, p: GraduatedndGeometry.Params, space: MaskSpace): Float {
        val v = Math.toRadians(-p.rotation.toDouble())
        val radius = hypot(space.width, space.height) / space.height
        val fh = (1.0 / radius) / (1.0 - (0.5 + p.hardness / 100.0 * 0.9 / 2.0)) * 0.5
        val l = sin(v) * (2 * u - 1) - 2 * cos(v) * w + cos(v) - 1 + 2 * p.offset / 100.0
        return (l * fh).toFloat()
    }

    @Test
    fun layoutAndDefaultsMatchThePinnedV1Struct() {
        // darktable 5.6.2 graduatednd.c dt_iop_graduatednd_params_t: v1, 24 bytes, six floats
        val gd = ModuleLayouts.GRADUATEDND
        assertEquals(
            listOf(
                ModuleLayouts.GD_DENSITY, ModuleLayouts.GD_HARDNESS, ModuleLayouts.GD_ROTATION,
                ModuleLayouts.GD_OFFSET, ModuleLayouts.GD_HUE, ModuleLayouts.GD_SATURATION,
            ),
            gd,
        )
        assertTrue(gd.all { it.operation == "graduatednd" && it.modversion == 1 && it.size == 24 })
        assertEquals(listOf(0, 4, 8, 12, 16, 20), gd.map { it.offset })
        // introspection ranges (build's introspection_graduatednd.c) and desktop's display units
        assertEquals(-8f..8f, ModuleLayouts.GD_DENSITY.min..ModuleLayouts.GD_DENSITY.max)
        assertEquals(1f, ModuleLayouts.GD_DENSITY.neutral, 0f)
        assertEquals(0f..100f, ModuleLayouts.GD_HARDNESS.min..ModuleLayouts.GD_HARDNESS.max)
        assertEquals(-180f..180f, ModuleLayouts.GD_ROTATION.min..ModuleLayouts.GD_ROTATION.max)
        assertEquals(-1f, ModuleLayouts.GD_ROTATION.displayScale, 0f) // desktop's slider factor -1
        assertEquals(50f, ModuleLayouts.GD_OFFSET.neutral, 0f)
        assertEquals(0f..1f, ModuleLayouts.GD_HUE.min..ModuleLayouts.GD_HUE.max)
        assertEquals(360f, ModuleLayouts.GD_HUE.displayScale, 0f) // desktop's factor 360, format degrees
        assertEquals(100f, ModuleLayouts.GD_SATURATION.displayScale, 0f) // shown as percent
        assertTrue(gd.all { it in ModuleLayouts.ALL })
        val d = ModuleLayouts.defaultParams("graduatednd")!!
        assertEquals(24, d.size)
        assertEquals(1f, le(d).getFloat(0), 0f) // density 1 EV
        assertEquals(50f, le(d).getFloat(12), 0f) // offset 50 %
        assertEquals(0f, le(d).getFloat(4), 0f) // hardness 0
        assertEquals(0f, le(d).getFloat(8), 0f) // rotation 0
        assertTrue("graduatednd" in EngineProtocol.EDITABLE_OPERATIONS)
        assertTrue(ModuleLayouts.canAddAbsent("graduatednd"))
        // IOP_FLAGS_SUPPORTS_BLENDING with default_colorspace RGB: scene/display RGB default blend like the other RGB modules
        assertTrue("graduatednd" in ModuleLayouts.RGB_BLEND_OPERATIONS)
        assertTrue("graduatednd" in droidtable.storage.Masks.BLENDING_OPERATIONS)
        val blend = XmpCanonical.decodeBlob(ModuleLayouts.defaultBlendHex("graduatednd"))
        assertEquals(BlendColorspace.RGB_SCENE, le(blend).getInt(4))
    }

    @Test
    fun theCardShowsDesktopsFiveSlidersAndEditsAllSixFields() {
        val m = model()
        val panel = m.panels().single { it.id == DarkroomModel.GRADUATEDND }
        assertEquals("Graduated density", panel.title)
        assertEquals(
            listOf("gdDensity", "gdHardness", "gdRotation", "gdOffset", "gdHue", "gdSaturation"),
            panel.sliders.map { it.field.id },
        )
        // desktop's gui_init has no offset slider: the line sets it
        assertEquals(
            listOf("gdDensity", "gdHardness", "gdRotation", "gdHue", "gdSaturation"),
            panel.sliders.filter { it.visible }.map { it.field.id },
        )
        assertEquals(listOf(1f, 0f, 0f, 50f, 0f, 0f), panel.sliders.map { it.value }) // the defaults
        assertEquals(EditOutcome.APPLIED, m.set("gdDensity", 3f))
        assertEquals(EditOutcome.APPLIED, m.set("gdHardness", 75f))
        assertEquals(EditOutcome.APPLIED, m.set("gdRotation", 30f))
        assertEquals(EditOutcome.APPLIED, m.set("gdOffset", 40f))
        assertEquals(EditOutcome.APPLIED, m.set("gdHue", 0.102439f))
        assertEquals(EditOutcome.APPLIED, m.set("gdSaturation", 0.8f))
        val e = m.session.edits.single { it.operation == "graduatednd" }
        assertEquals(24, e.params.size)
        assertEquals(3f, le(e.params).getFloat(0), 1e-6f)
        assertEquals(75f, le(e.params).getFloat(4), 1e-6f)
        assertEquals(30f, le(e.params).getFloat(8), 1e-6f)
        assertEquals(40f, le(e.params).getFloat(12), 1e-6f)
        assertEquals(0.102439f, le(e.params).getFloat(16), 1e-6f)
        assertEquals(0.8f, le(e.params).getFloat(20), 1e-6f)
        // the validator accepts the new-instance save
        var items = listOf(TestXmp.exposureItem(0.5f))
        for (ed in m.session.edits) items = items + TestXmp.newInstanceItem(ed.operation, ed.params, 1)
        val staged = TestXmp.build(items = items, currentHash = TestXmp.HASH_B)
        assertEquals(
            SidecarValidation.Accepted,
            SidecarValidator.validate(TestXmp.build(items = listOf(TestXmp.exposureItem(0.5f))), staged, m.session.edits),
        )
    }

    @Test
    fun hueAndSaturationTracksMatchDesktopsStops() {
        val hue = GraduatedndTracks.HUE_STOPS
        assertEquals(listOf(0f, 0.166f, 0.322f, 0.498f, 0.664f, 0.830f, 1f), hue.map { it.first })
        assertArrayEquals(floatArrayOf(1f, 0f, 0f), hue.first().second, 0f)
        assertArrayEquals(floatArrayOf(0f, 0f, 1f), hue[4].second, 0f)
        // saturation: grey 0.2 to hsl2rgb(hue, 1, 0.5)
        val red = GraduatedndTracks.saturationStops(0f)
        assertArrayEquals(floatArrayOf(0.2f, 0.2f, 0.2f), red[0].second, 0f)
        assertArrayEquals(floatArrayOf(1f, 0f, 0f), red[1].second, 1e-6f)
        assertArrayEquals(floatArrayOf(0f, 1f, 0f), GraduatedndTracks.saturationStops(1f / 3f)[1].second, 1e-5f)
        assertArrayEquals(floatArrayOf(0f, 0.5f, 1f), GraduatedndTracks.saturationStops(7f / 12f)[1].second, 1e-5f)
        // darktable's grey for s = 0
        assertArrayEquals(floatArrayOf(0.4f, 0.4f, 0.4f), GraduatedndTracks.hsl2rgb(0.3f, 0f, 0.4f), 1e-6f)
    }

    @Test
    fun theLineFormMatchesGraduatedndsProcessFormula() {
        for (space in listOf(MaskSpace.SQUARE, MaskSpace(4000f, 3000f), MaskSpace(3000f, 4500f))) {
            for (p in listOf(
                GraduatedndGeometry.Params(0f, 50f, 0f), GraduatedndGeometry.Params(30f, 40f, 25f),
                GraduatedndGeometry.Params(-120f, 70f, 100f), GraduatedndGeometry.Params(90f, 20f, 60f),
                GraduatedndGeometry.Params(180f, 55f, 10f),
            )) {
                val line = GraduatedndGeometry.paramsToLine(p.rotation, p.offset, p.hardness, space)
                assertEquals(0f, line.curvature, 0f)
                // the anchor lies on the mid-density line (L = 0) ...
                assertEquals(0f, ramp(line.anchorX, line.anchorY, p, space), 1e-4f)
                // ... and the ramp edges (the form's dashed borders) on L * fh = -+0.5: the falling and the dense side
                val (falling, rising) = MaskOutlines.gradientBorders(line, space)
                for ((u, w) in falling.points.take(3)) assertEquals(-0.5f, ramp(u, w, p, space), 2e-3f)
                for ((u, w) in rising.points.take(3)) assertEquals(0.5f, ramp(u, w, p, space), 2e-3f)
                // the rising side of the form points to the dense side
                val (hx, hy) = MaskOutlines.gradientHandle(line, space, 0.05f)
                assertTrue(ramp(hx, hy, p, space) > 0f)
                // ... and the form converts back to the same params
                val back = GraduatedndGeometry.lineToParams(line, space)
                assertEquals(0f, GraduatedndGeometry.wrapDegrees(back.rotation - p.rotation), 1e-3f)
                assertEquals(p.offset, back.offset, 1e-2f)
                assertEquals(p.hardness, back.hardness, 1e-2f)
            }
        }
        // square space: the form's rotation is the params rotation; a horizontal line through the center
        val c = GraduatedndGeometry.paramsToLine(0f, 50f, 0f, MaskSpace.SQUARE)
        assertEquals(0.5f, c.anchorX, 1e-5f)
        assertEquals(0.5f, c.anchorY, 1e-5f)
        assertEquals(0f, c.rotation, 1e-4f)
        // desktop cross-check: the drag line from (0.1, 0.5) to (0.9, 0.5) is rotation 0, offset 50 (_set_grad_from_points)
        val d = GraduatedndGeometry.lineToParams(GradientPoint(0.1f, 0.5f, 0f, 0.2f, 0f, 0f, 1), MaskSpace.SQUARE)
        assertEquals(0f, d.rotation, 1e-4f)
        assertEquals(50f, d.offset, 1e-3f)
        // the anchor is the line point nearest to the center in pixels, even off the image
        val far = GraduatedndGeometry.paramsToLine(30f, 180f, 0f, MaskSpace(4000f, 3000f))
        assertTrue(far.anchorX > 1f || far.anchorY > 1f)
        // hardness is clamped to the module's 0..100 % (the ramp cannot get wider or narrower)
        assertEquals(0f, GraduatedndGeometry.compressionToHardness(5f, 0f, MaskSpace.SQUARE), 0f)
        assertEquals(100f, GraduatedndGeometry.compressionToHardness(0.001f, 0f, MaskSpace.SQUARE), 0f)
        // rotation wraps into (-180, 180]; offset clamps to the field's hard range
        assertEquals(-170f, GraduatedndGeometry.wrapDegrees(190f), 0f)
        assertEquals(170f, GraduatedndGeometry.wrapDegrees(-190f), 0f)
        val out = GraduatedndGeometry.lineToParams(GradientPoint(5f, 0.5f, 90f, 0.2f, 0f, 0f, 1), MaskSpace.SQUARE, -100f, 200f)
        assertEquals(200f, out.offset, 0f)
    }

    @Test
    fun theEditorKeepsHardnessOnMovesAndSetsItFromTheRampEdges() {
        val m = model()
        assertEquals(EditOutcome.APPLIED, m.set("gdDensity", 3f))
        assertEquals(EditOutcome.APPLIED, m.set("gdHardness", 40f))
        val editor = m.openGraduatedndEditor(DarkroomModel.GRADUATEDND)!!
        assertEquals(GraduatedndGeometry.Params(0f, 50f, 40f), editor.initial)
        assertTrue(editor.mask.singleLine)
        assertNull(editor.mask.linePoint()) // no frame yet (the engine's module geometry sets it)
        editor.space = MaskSpace(4000f, 3000f)
        editor.seed()
        assertFalse(editor.changed())
        assertEquals(editor.initial.offset, editor.params().offset, 1e-3f)
        assertEquals(40f, editor.params().hardness, 1e-3f)
        // single-line mode: no curvature handle to hit
        val line = editor.mask.linePoint()!!
        val (ux, uy) = MaskOutlines.gradientCurvatureHandle(line, editor.space)
        assertTrue(editor.mask.hitAt(ux, uy, 0.01f) != MaskEditor.Hit.CURVATURE)
        // rotating keeps the hardness (the ramp width follows the rotation on a non-square frame)
        editor.mask.rotateSelectedToward(0.2f, 0.3f)
        editor.normalize()
        val rotated = editor.params()
        assertEquals(40f, rotated.hardness, 1e-3f)
        assertTrue(abs(rotated.rotation) > 1f)
        // dragging a ramp edge sets the hardness; beyond the module's range it is clamped
        val p = editor.mask.linePoint()!!
        val r = Math.toRadians(p.rotation.toDouble())
        val unit = minOf(editor.space.width, editor.space.height)
        val diagUnits = hypot(editor.space.width, editor.space.height) / unit
        fun along(diagonals: Float) = editor.space.offset(p.anchorX, p.anchorY,
            (-sin(r) * diagonals * diagUnits).toFloat(), (-cos(r) * diagonals * diagUnits).toFloat())
        val (ex, ey) = along(p.compression)
        assertEquals(MaskEditor.Hit.COMPRESSION, editor.mask.hitAt(ex, ey, 0.01f))
        val half = along(p.compression / 2f)
        editor.mask.compressionSelectedTo(half.first, half.second)
        editor.normalize()
        val harder = editor.params().hardness
        assertTrue(harder > 40f && harder < 100f)
        val wide = along(5f)
        editor.mask.compressionSelectedTo(wide.first, wide.second)
        editor.normalize()
        assertEquals(0f, editor.params().hardness, 0f)
        assertEquals(GraduatedndGeometry.hardnessToCompression(0f, editor.params().rotation, editor.space),
            editor.mask.linePoint()!!.compression, 1e-6f)
        // a new line replaces the old one, straight, with the current hardness
        editor.mask.addShapeFromDrag(MaskType.GRADIENT, 0.2f, 0.8f, 0.6f, 0.4f)
        editor.normalize()
        assertEquals(1, editor.mask.forms().count { it.shape == MaskType.GRADIENT })
        assertEquals(0f, editor.mask.linePoint()!!.curvature, 0f)
        assertEquals(0f, editor.params().hardness, 0f)
        assertTrue(editor.changed())
        // accept: rotation, offset and hardness as ordinary field edits of the instance, no blend mask
        val result = editor.params()
        assertEquals(EditOutcome.APPLIED, m.acceptGraduatedndEditor(editor))
        val e = m.session.edits.single { it.operation == "graduatednd" }
        assertNull(e.masks)
        assertEquals(result.rotation, le(e.params).getFloat(8), 1e-3f)
        assertEquals(result.offset, le(e.params).getFloat(12), 1e-2f)
        assertEquals(0f, le(e.params).getFloat(4), 1e-6f)
        assertEquals(3f, le(e.params).getFloat(0), 1e-6f) // the density edit rides the same instance's edit
        // the validator accepts the save
        var items = listOf(TestXmp.exposureItem(0.5f))
        for (ed in m.session.edits) items = items + TestXmp.newInstanceItem(ed.operation, ed.params, 1)
        val staged = TestXmp.build(items = items, currentHash = TestXmp.HASH_B)
        assertEquals(
            SidecarValidation.Accepted,
            SidecarValidator.validate(TestXmp.build(items = listOf(TestXmp.exposureItem(0.5f))), staged, m.session.edits),
        )
    }

    @Test
    fun thePreviewRendersTheDrawnLineWithoutApplyingIt() {
        val m = model()
        assertEquals(EditOutcome.APPLIED, m.set("gdDensity", 3f))
        val before = m.session.edits.map { it.operation to it.params.toList() }
        val editor = m.openGraduatedndEditor(DarkroomModel.GRADUATEDND)!!
        editor.space = MaskSpace(4000f, 3000f)
        editor.seed()
        // unchanged line: the preview renders exactly the pending edits
        assertEquals(before, m.graduatedndPreviewEdits(editor).map { it.operation to it.params.toList() })
        editor.mask.rotateSelectedToward(0.2f, 0.3f)
        editor.normalize()
        val p = editor.params()
        val edits = m.graduatedndPreviewEdits(editor)
        val gd = edits.single { it.operation == "graduatednd" }
        assertTrue(gd.enabled)
        assertEquals(3f, le(gd.params).getFloat(0), 1e-6f) // the pending density edit is kept
        assertEquals(p.rotation, le(gd.params).getFloat(8), 1e-4f)
        assertEquals(p.offset, le(gd.params).getFloat(12), 1e-3f)
        assertEquals(p.hardness, le(gd.params).getFloat(4), 1e-4f)
        assertEquals(edits.size, m.session.edits.size)
        // nothing reached the session: its edits are byte-identical to before the preview
        assertEquals(before, m.session.edits.map { it.operation to it.params.toList() })
        assertFalse(editor.params() == editor.initial)
    }

    @Test
    fun thePreviewOfAnAbsentModuleSwitchesItOnOnlyInThePreview() {
        val m = model()
        val editor = m.openGraduatedndEditor(DarkroomModel.GRADUATEDND)!!
        editor.space = MaskSpace.SQUARE
        editor.seed()
        assertTrue(m.graduatedndPreviewEdits(editor).none { it.operation == "graduatednd" })
        editor.mask.addShapeFromDrag(MaskType.GRADIENT, 0.5f, 0.8f, 0.5f, 0.6f)
        editor.normalize()
        val gd = m.graduatedndPreviewEdits(editor).single { it.operation == "graduatednd" }
        assertTrue(gd.enabled)
        assertTrue(m.session.edits.none { it.operation == "graduatednd" })
    }

    @Test
    fun anUnchangedLineAddsNoEdit() {
        val m = model()
        val editor = m.openGraduatedndEditor(DarkroomModel.GRADUATEDND)!!
        editor.space = MaskSpace(6000f, 4000f)
        editor.seed()
        editor.normalize()
        assertFalse(editor.changed())
        assertEquals(EditOutcome.APPLIED, m.acceptGraduatedndEditor(editor))
        assertTrue(m.session.edits.none { it.operation == "graduatednd" })
        // only graduated density cards open the view
        assertNull(m.openGraduatedndEditor("exposure"))
    }

    @Test
    fun theMasksButtonOpensTheNormalMaskEditor() {
        val m = model()
        // an absent module is switched on explicitly before it can carry a mask (EditSession.maskable)
        assertEquals(EditOutcome.APPLIED, m.setModuleOn(DarkroomModel.GRADUATEDND, true))
        assertEquals(EditOutcome.APPLIED, m.set("gdDensity", 3f))
        val editor = m.openMaskEditor(DarkroomModel.GRADUATEDND)!!
        assertFalse(editor.singleLine)
        editor.space = MaskSpace.SQUARE
        // a drawn mask is a real blend mask of the instance, like on desktop
        editor.addShapeFromDrag(MaskType.CIRCLE, 0.5f, 0.5f, 0.6f, 0.5f)
        assertEquals(EditOutcome.APPLIED, m.acceptMaskEditor(editor))
        val e = m.session.edits.single { it.operation == "graduatednd" }
        assertTrue(e.masks != null)
        assertTrue(e.blend != null)
    }
}
