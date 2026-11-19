// SPDX-License-Identifier: GPL-3.0-or-later
package droidtable.ui

import droidtable.engine.EngineProtocol
import droidtable.storage.BlendColorspace
import droidtable.storage.EditOutcome
import droidtable.storage.EditSession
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
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The graduated density module (graduatednd v1): its card, its params layout, and the line positioning through
 * the mask views — the mask editor's line mode shows the module's line as one gradient form and converts it to the
 * rotation/offset params on accept (GraduatedndGeometry, like desktop's _set_grad_from_points).
 */
class GraduatedndTest {
    private fun le(params: ByteArray) = ByteBuffer.wrap(params).order(ByteOrder.LITTLE_ENDIAN)

    private fun model(items: List<TestXmp.Item> = listOf(TestXmp.exposureItem(0.5f))) =
        DarkroomModel(EditSession(openedOf(TestXmp.build(items = items))))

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
    fun theCardEditsTheSixSlidersAndValidates() {
        val m = model()
        val panel = m.panels().single { it.id == DarkroomModel.GRADUATEDND }
        assertEquals("Graduated density", panel.title)
        assertEquals(
            listOf("gdDensity", "gdHardness", "gdRotation", "gdOffset", "gdHue", "gdSaturation"),
            panel.sliders.map { it.field.id },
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
    fun lineParamsConvertLikeDesktopsGradFromPoints() {
        val square = MaskSpace.SQUARE
        // a horizontal line through the center (rotation 0, offset 50): anchor at the center, gradient rotation 0
        val p = GraduatedndGeometry.paramsToLine(0f, 50f, square)
        assertEquals(0.5f, p.anchorX, 1e-5f)
        assertEquals(0.5f, p.anchorY, 1e-5f)
        assertEquals(0f, p.rotation, 1e-4f)
        // ... and back
        val (r, o) = GraduatedndGeometry.lineToParams(p.anchorX, p.anchorY, p.rotation, square)
        assertEquals(0f, r, 1e-4f)
        assertEquals(50f, o, 1e-3f)
        // a line through the center has offset 50 at any rotation
        for (deg in listOf(-170f, -90f, -45f, 45f, 90f, 170f)) {
            val q = GraduatedndGeometry.paramsToLine(deg, 50f, square)
            val (r2, o2) = GraduatedndGeometry.lineToParams(q.anchorX, q.anchorY, q.rotation, square)
            assertEquals(deg, r2, 1e-3f)
            assertEquals(50f, o2, 1e-2f)
        }
        // desktop cross-check (square space): the drag line from (0.1, 0.5) to (0.9, 0.5) is horizontal at the
        // middle -> rotation 0, offset 50 (desktop's _set_grad_from_points on those buf-normalized points)
        val (rd, od) = GraduatedndGeometry.lineToParams(0.1f, 0.5f, 0f, square)
        assertEquals(0f, rd, 1e-4f)
        assertEquals(50f, od, 1e-3f)
        // a vertical line at the middle (rotation 90, offset 50) round-trips through the gradient form
        val v = GraduatedndGeometry.paramsToLine(90f, 50f, square)
        assertEquals(0.5f, v.anchorX, 1e-5f)
        assertEquals(90f, v.rotation, 1e-3f)
        val (rv, ov) = GraduatedndGeometry.lineToParams(v.anchorX, v.anchorY, v.rotation, square)
        assertEquals(90f, rv, 1e-3f)
        assertEquals(50f, ov, 1e-2f)
        // off-center line: rotation 0, offset 25 -> the line at w = 0.25 (top quarter); the anchor is on it
        val t = GraduatedndGeometry.paramsToLine(0f, 25f, square)
        assertEquals(0.25f, t.anchorY, 1e-4f)
        val (rt, ot) = GraduatedndGeometry.lineToParams(t.anchorX, t.anchorY, t.rotation, square)
        assertEquals(0f, rt, 1e-4f)
        assertEquals(25f, ot, 1e-2f)
        // aspect ratio: on a 4000x3000 input the same params give a different gradient-form rotation (isotropic
        // pixel space) but convert back to the same params
        val wide = MaskSpace(4000f, 3000f)
        val w = GraduatedndGeometry.paramsToLine(30f, 40f, wide)
        val (rw, ow) = GraduatedndGeometry.lineToParams(w.anchorX, w.anchorY, w.rotation, wide)
        assertEquals(30f, rw, 1e-3f)
        assertEquals(40f, ow, 1e-2f)
        // square vs wide: the same params map to different form rotations (except the axis-aligned ones)
        assertTrue(abs(GraduatedndGeometry.paramsToLine(30f, 40f, square).rotation - w.rotation) > 1f)
        // rotation wraps into (-180, 180]
        assertEquals(-170f, GraduatedndGeometry.wrapDegrees(190f), 0f)
        assertEquals(170f, GraduatedndGeometry.wrapDegrees(-190f), 0f)
        // offset clamps to the slider's hard range
        val far = GraduatedndGeometry.lineToParams(2f, 0.5f, 0f, square, -100f, 200f)
        assertTrue(far.second in -100f..200f)
    }

    @Test
    fun lineModeMaskEditorPositionsTheLineAsParams() {
        val m = model()
        // turn the module on first (a pending edit gives it a default blend state, like the other absent modules)
        assertEquals(EditOutcome.APPLIED, m.set("gdDensity", 3f))
        val editor = m.openMaskEditor(DarkroomModel.GRADUATEDND)!!
        assertTrue(editor.lineMode)
        assertNull(editor.linePoint()) // no line seeded yet (no engine geometry in the JVM test)
        editor.space = MaskSpace.SQUARE
        // seed from the current params (rotation 0, offset 50): one gradient form through the center
        val (r0, o0) = m.graduatedndLineParams(DarkroomModel.GRADUATEDND)!!
        assertEquals(0f to 50f, r0 to o0)
        editor.setLineFromParams(r0, o0)
        val seeded = editor.linePoint()!!
        assertEquals(0.5f, seeded.anchorX, 1e-5f)
        assertEquals(0.5f, seeded.anchorY, 1e-5f)
        assertEquals(0f, seeded.rotation, 1e-4f)
        assertEquals(1, editor.forms().count { it.shape == MaskType.GRADIENT })
        // draw a new line by dragging (top-left to bottom-right diagonal): the single line is replaced
        editor.addShapeFromDrag(MaskType.GRADIENT, 0.2f, 0.2f, 0.8f, 0.8f)
        assertEquals(1, editor.forms().count { it.shape == MaskType.GRADIENT })
        val drawn = editor.linePoint()!!
        // accept: the line becomes the module's rotation/offset params, no blend mask is stored
        assertEquals(EditOutcome.APPLIED, m.acceptMaskEditor(editor))
        val e = m.session.edits.single { it.operation == "graduatednd" }
        assertNull(e.masks) // line mode never writes forms
        val (rr, oo) = GraduatedndGeometry.lineToParams(drawn.anchorX, drawn.anchorY, drawn.rotation, MaskSpace.SQUARE)
        assertEquals(rr, le(e.params).getFloat(8), 1e-3f)
        assertEquals(oo, le(e.params).getFloat(12), 1e-2f)
        assertEquals(3f, le(e.params).getFloat(0), 1e-6f) // the density edit rides the same instance's edit
        // the validator accepts the save
        var items = listOf(TestXmp.exposureItem(0.5f))
        for (ed in m.session.edits) items = items + TestXmp.newInstanceItem(ed.operation, ed.params, 1)
        val staged = TestXmp.build(items = items, currentHash = TestXmp.HASH_B)
        assertEquals(
            SidecarValidation.Accepted,
            SidecarValidator.validate(TestXmp.build(items = listOf(TestXmp.exposureItem(0.5f))), staged, m.session.edits),
        )
        assertNotNull(editor)
    }

    @Test
    fun genericMaskEditorStaysNonLineMode() {
        // an exposure instance with a blend blob, like the mask tests use
        val blend = XmpCanonical.hex(
            ByteBuffer.wrap(XmpCanonical.decodeBlob(ModuleLayouts.DEFAULT_BLEND_HEX))
                .order(ByteOrder.LITTLE_ENDIAN).putInt(4, BlendColorspace.RGB_SCENE).array(),
        )
        val m = model(listOf(TestXmp.Item("exposure", 0, TestXmp.exposureParams, blend = blend, modversion = 7)))
        val editor = m.openMaskEditor("exposure")!!
        assertEquals(false, editor.lineMode)
        assertNull(editor.linePoint())
    }
}
