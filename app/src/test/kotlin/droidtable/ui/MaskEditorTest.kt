// SPDX-License-Identifier: GPL-3.0-or-later
package droidtable.ui

import droidtable.storage.BlendColorspace
import droidtable.storage.BlendModes
import droidtable.storage.BlendParams
import droidtable.storage.Blendif
import droidtable.storage.CirclePoint
import droidtable.storage.EditOutcome
import droidtable.storage.EditSession
import droidtable.storage.EllipsePoint
import droidtable.storage.GradientPoint
import droidtable.storage.MaskCombine
import droidtable.storage.MaskForm
import droidtable.storage.MaskMode
import droidtable.storage.MaskPoints
import droidtable.storage.MaskStateBits
import droidtable.storage.MaskType
import droidtable.storage.Masks
import droidtable.storage.ModuleLayouts
import droidtable.storage.PathPoint
import droidtable.storage.TestXmp
import droidtable.storage.XmpCanonical
import droidtable.storage.openedOf
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * M3 (Roadmap_mask.md): the [MaskEditor] working state — adding shapes by drag creates the group and
 * sets mask_id/mask_mode/blend_cst, move/resize/rotate/feather edits land in the form's points, delete
 * of the last shape clears the group, and the result passes [EditSession.setMask] plus the
 * [Masks.encodeForms]/[decodeForms] wire round-trip.
 */
class MaskEditorTest {

    private fun blendBytes(block: BlendParams.() -> Unit = {}): ByteArray {
        val b = BlendParams.parse(XmpCanonical.decodeBlob(ModuleLayouts.DEFAULT_BLEND_HEX))
        b.apply(block)
        return b.toByteArray()
    }

    private fun editor(blend: ByteArray = blendBytes(), forms: List<MaskForm> = emptyList()) =
        MaskEditor("exposure", 0, blend, forms)

    private fun circleForm(id: Int, cx: Float, cy: Float, r: Float) = MaskForm(
        0, id, MaskType.CIRCLE, "circle #$id", MaskForm.VERSION, floatArrayOf(0f, 0f),
        MaskPoints.encode(listOf(CirclePoint(cx, cy, r, 0.02f))), 1,
    )

    // ---- adding shapes ----------------------------------------------------------

    @Test
    fun firstDragCreatesTheGroupAndSetsTheBlendFlags() {
        val e = editor()
        assertNull(e.group)
        val id = e.addShapeFromDrag(MaskType.CIRCLE, 0.3f, 0.3f, 0.5f, 0.3f)
        assertTrue(id > 0)
        val g = e.group
        assertNotNull(g)
        assertEquals(g!!.formid, e.blend.maskId)
        assertTrue(e.blend.maskMode and MaskMode.ENABLED != 0)
        assertTrue(e.blend.maskMode and MaskMode.MASK != 0)
        // the default blob's LAB colorspace is kept; only NONE would be upgraded to RGB_SCENE
        assertTrue(e.blend.blendCst != BlendColorspace.NONE)
        assertEquals(1, e.children.size)
        assertEquals(id, e.children[0].first.formId)
        assertEquals(id, e.selectedId)
        val c = e.children[0].second!!.points.single() as CirclePoint
        assertEquals(0.3f, c.centerX, 1e-6f)
        assertEquals(0.2f, c.radius, 1e-6f)
    }

    @Test
    fun secondShapeJoinsTheSameGroup() {
        val e = editor()
        val a = e.addShapeFromDrag(MaskType.CIRCLE, 0.2f, 0.2f, 0.3f, 0.2f)
        val b = e.addShapeFromDrag(MaskType.ELLIPSE, 0.6f, 0.6f, 0.8f, 0.7f)
        assertEquals(2, e.children.size)
        assertEquals(e.group!!.formid, e.blend.maskId)
        assertTrue(e.forms().any { it.formid == a } && e.forms().any { it.formid == b })
    }

    // ---- shape edits ------------------------------------------------------------

    @Test
    fun moveResizeRotateAndBorderEditTheSelectedShape() {
        val e = editor()
        val id = e.addShapeFromDrag(MaskType.ELLIPSE, 0.4f, 0.4f, 0.6f, 0.4f)
        e.moveSelected(0.1f, -0.05f)
        var p = e.forms().single { it.formid == id }.points.single() as EllipsePoint
        assertEquals(0.6f, p.centerX, 1e-6f)
        assertEquals(0.35f, p.centerY, 1e-6f)
        e.resizeSelected(2f)
        p = e.forms().single { it.formid == id }.points.single() as EllipsePoint
        assertEquals(0.2f, p.radiusX, 1e-5f) // 0.1 * 2
        // a resize drag from 0.1 to 0.15 units off the center scales by 1.5
        e.resizeSelectedBetween(0.7f, 0.35f, 0.75f, 0.35f)
        p = e.forms().single { it.formid == id }.points.single() as EllipsePoint
        assertEquals(0.3f, p.radiusX, 1e-5f)
        // the rotation handle dragged to 30° below the horizontal
        e.rotateSelectedToward(0.6f + 0.1f * kotlin.math.cos(Math.toRadians(30.0)).toFloat(), 0.35f + 0.1f * kotlin.math.sin(Math.toRadians(30.0)).toFloat())
        p = e.forms().single { it.formid == id }.points.single() as EllipsePoint
        assertEquals(30f, p.rotation, 1e-3f)
        e.setBorder(id, 0.1f)
        p = e.forms().single { it.formid == id }.points.single() as EllipsePoint
        assertEquals(0.1f, p.border, 1e-6f)
    }

    @Test
    fun rotatingAGradientPointsItsRisingSideAtTheTouch() {
        val e = editor()
        e.space = MaskSpace(300f, 200f)
        val id = e.addShapeFromDrag(MaskType.GRADIENT, 0.5f, 0.8f, 0.5f, 0.4f)
        var g = e.forms().single { it.formid == id }.points.single() as GradientPoint
        assertEquals(0f, g.rotation, 1e-3f) // dragged upwards: rises upwards
        e.rotateSelectedToward(0.2f, 0.8f) // the handle to the left of the anchor
        g = e.forms().single { it.formid == id }.points.single() as GradientPoint
        assertEquals(90f, g.rotation, 1e-3f)
        val (hx, hy) = MaskOutlines.gradientHandle(g, e.space, MaskEditor.GRADIENT_HANDLE)
        assertEquals(MaskEditor.Hit.ROTATE, e.hitAt(hx, hy, 0.01f))
        assertEquals(MaskEditor.Hit.MOVE, e.hitAt(0.5f, 0.8f, 0.01f))
    }

    @Test
    fun gradientCompressionAndCurvatureHandlesHitDragAndSet() {
        val e = editor()
        e.space = MaskSpace.SQUARE
        val id = e.addShapeFromDrag(MaskType.GRADIENT, 0.5f, 0.5f, 0.5f, 0.3f) // rises upwards: rotation 0
        fun g() = e.forms().single { it.formid == id }.points.single() as GradientPoint
        assertEquals(0.5f, g().compression, 1e-6f)
        assertEquals(0f, g().curvature, 1e-6f)
        val diag = kotlin.math.hypot(1.0, 1.0) // square space: one diagonal in stored units
        // the compression handle sits at the ramp width on the rising side (-y at rotation 0)
        val (kx, ky) = MaskOutlines.gradientCompressionHandle(g(), e.space)
        assertEquals(0.5f, kx, 1e-6f)
        assertEquals((0.5f - 0.5f * diag).toFloat(), ky, 1e-5f)
        assertEquals(MaskEditor.Hit.COMPRESSION, e.hitAt(kx, ky, 0.01f))
        // the curvature handle sits on the (straight) line at half a diagonal along it
        val (ux, uy) = MaskOutlines.gradientCurvatureHandle(g(), e.space)
        assertEquals((0.5f + 0.5f * diag).toFloat(), ux, 1e-5f)
        assertEquals(0.5f, uy, 1e-6f)
        assertEquals(MaskEditor.Hit.CURVATURE, e.hitAt(ux, uy, 0.01f))
        // dragging the compression handle to 0.3 diagonal units on the rising side
        e.compressionSelectedTo(0.5f, (0.5f - 0.3f * diag).toFloat())
        assertEquals(0.3f, g().compression, 1e-4f)
        // the handle followed the drag
        val (kx2, ky2) = MaskOutlines.gradientCompressionHandle(g(), e.space)
        assertEquals(0.5f, kx2, 1e-6f)
        assertEquals((0.5f - 0.3f * diag).toFloat(), ky2, 1e-4f)
        // dragging the curvature handle to line-frame (0.5, 0.125) bends the line: curvature = y/x^2 = 0.5
        e.curvatureSelectedTo((0.5f + 0.5f * diag).toFloat(), (0.5f - 0.125f * diag).toFloat())
        assertEquals(0.5f, g().curvature, 1e-4f)
        // the handle now rides on the bent line
        val (ux2, uy2) = MaskOutlines.gradientCurvatureHandle(g(), e.space)
        assertEquals((0.5f + 0.5f * diag).toFloat(), ux2, 1e-4f)
        assertEquals((0.5f - 0.125f * diag).toFloat(), uy2, 1e-4f)
        // the sliders' setters clamp to darktable's ranges
        e.setCompression(id, 5f)
        assertEquals(1f, g().compression, 1e-6f)
        e.setCurvature(id, -9f)
        assertEquals(-2f, g().curvature, 1e-6f)
    }

    @Test
    fun gradientRampEdgesAreDashedBordersOnBothSidesAndSetTheCompression() {
        val e = editor()
        e.space = MaskSpace(300f, 200f)
        val id = e.addShapeFromDrag(MaskType.GRADIENT, 0.5f, 0.5f, 0.5f, 0.3f) // rises upwards: rotation 0
        fun g() = e.forms().single { it.formid == id }.points.single() as GradientPoint
        e.setCompression(id, 0.2f)
        val form = e.forms().single { it.formid == id }
        // gradient.c _gradient_get_pts_border: the line moved compression * diagonal to either side (pixels)
        val borders = MaskOutlines.border(form, e.space)
        assertEquals(2, borders.size)
        val shift = 0.2f * kotlin.math.hypot(300f, 200f) / 200f // in fractions of the height at rotation 0
        assertTrue(borders[0].points.all { abs(it.second - (0.5f + shift)) < 1e-4f }) // falling side (down)
        assertTrue(borders[1].points.all { abs(it.second - (0.5f - shift)) < 1e-4f }) // rising side (up)
        // either edge grabs the compression, the line itself moves, the space between is free
        assertEquals(MaskEditor.Hit.COMPRESSION, e.hitAt(0.2f, 0.5f + shift, 0.01f))
        assertEquals(MaskEditor.Hit.COMPRESSION, e.hitAt(0.8f, 0.5f - shift, 0.01f))
        assertEquals(MaskEditor.Hit.MOVE, e.hitAt(0.8f, 0.5f, 0.01f))
        assertEquals(MaskEditor.Hit.NONE, e.hitAt(0.8f, 0.5f - shift / 2f, 0.01f))
        // dragging an edge to half the distance halves the compression, on either side
        e.compressionSelectedTo(0.3f, 0.5f + shift / 2f)
        assertEquals(0.1f, g().compression, 1e-4f)
        e.compressionSelectedTo(0.7f, 0.5f - shift)
        assertEquals(0.2f, g().compression, 1e-4f)
    }

    @Test
    fun hitTestingUsesDarktablesUnitsOnAWideImage() {
        val e = editor()
        // 3:2 input: a circle of radius 0.2 units reaches 0.2 * 200 / 300 stored fractions to the right
        e.space = MaskSpace(300f, 200f)
        val id = e.addShapeFromDrag(MaskType.CIRCLE, 0.5f, 0.5f, 0.5f, 0.7f)
        assertEquals(0.2f, (e.forms().single { it.formid == id }.points.single() as CirclePoint).radius, 1e-5f)
        assertEquals(MaskEditor.Hit.RESIZE, e.hitAt(0.5f + 0.2f * 200f / 300f, 0.5f, 0.005f))
        assertEquals(MaskEditor.Hit.NONE, e.hitAt(0.71f, 0.5f, 0.005f)) // the pre-fix radius along x
        assertEquals(MaskEditor.Hit.MOVE, e.hitAt(0.55f, 0.5f, 0.005f))
    }

    @Test
    fun featherIsHitOnTheDashedOutlineAndDraggedToANewWidth() {
        val e = editor()
        val id = e.addShapeFromDrag(MaskType.CIRCLE, 0.5f, 0.5f, 0.6f, 0.5f) // radius 0.1, border 0.02
        assertEquals(MaskEditor.Hit.FEATHER, e.hitAt(0.5f + 0.12f, 0.5f, 0.005f)) // radius + border
        assertEquals(MaskEditor.Hit.RESIZE, e.hitAt(0.5f + 0.1f, 0.5f, 0.005f))
        assertEquals(MaskEditor.Hit.MOVE, e.hitAt(0.5f + 0.05f, 0.5f, 0.005f))
        e.featherSelectedTo(0.5f + 0.2f, 0.5f)
        val c = e.forms().single { it.formid == id }.points.single() as CirclePoint
        assertEquals(0.1f, c.border, 1e-5f) // the touch 0.2 from the center: border 0.2 - radius 0.1
        assertEquals(0.1f, c.radius, 1e-6f) // the shape itself is unchanged
        assertEquals(MaskEditor.Hit.FEATHER, e.hitAt(0.5f + 0.2f, 0.5f, 0.005f))
    }

    @Test
    fun proportionalEllipseFeatherScalesWithTheBorder() {
        val e = editor()
        val id = e.addShape(MaskType.ELLIPSE, listOf(EllipsePoint(0.5f, 0.5f, 0.2f, 0.1f, 0f, 0.25f, 1)))
        e.select(id)
        // the feather outline is at 0.25 / 0.125 (radii * 1.25): its major-axis end grabs FEATHER, the outline RESIZE
        assertEquals(MaskEditor.Hit.FEATHER, e.hitAt(0.75f, 0.5f, 0.005f))
        assertEquals(MaskEditor.Hit.RESIZE, e.hitAt(0.5f, 0.6f, 0.005f)) // minor-axis end (the major end is the rotate handle)
        e.featherSelectedTo(0.8f, 0.5f) // scale factor k = 0.3 / 0.2 = 1.5 -> border 0.5
        val p = e.forms().single { it.formid == id }.points.single() as EllipsePoint
        assertEquals(0.5f, p.border, 1e-5f)
        assertEquals(0.2f, p.radiusX, 1e-6f) // the shape itself is unchanged
    }

    @Test
    fun pathFeatherDragSetsBothBordersToTheDistanceToTheStroke() {
        val e = editor()
        val id = e.addShape(MaskType.PATH, listOf(
            PathPoint(0.2f, 0.2f, 0.1f, 0.2f, 0.3f, 0.0f, 0.02f, 0.02f, 1),
            PathPoint(0.8f, 0.2f, 0.7f, 0.0f, 0.9f, 0.3f, 0.02f, 0.02f, 1),
            PathPoint(0.5f, 0.8f, 0.6f, 0.9f, 0.4f, 0.9f, 0.02f, 0.02f, 1),
        ))
        e.select(id)
        // the first segment bulges up to y = 0.05 at its middle; the feather lies outside (path.c: clockwise side)
        assertEquals(MaskEditor.Hit.MOVE, e.hitAt(0.5f, 0.05f, 0.005f))
        assertEquals(MaskEditor.Hit.FEATHER, e.hitAt(0.5f, 0.03f, 0.005f)) // 0.02 above the curve = the border
        e.featherSelectedTo(0.5f, 0.01f)
        val p = e.forms().single { it.formid == id }.points.first() as PathPoint
        assertEquals(0.04f, p.borderX, 2e-3f)
        assertEquals(0.04f, p.borderY, 2e-3f)
    }

    @Test
    fun pathHitTestFollowsTheBezierCurve() {
        val e = editor()
        val id = e.addShape(MaskType.PATH, listOf(
            PathPoint(0.2f, 0.2f, 0.1f, 0.2f, 0.3f, 0.0f, 0.02f, 0.02f, 1),
            PathPoint(0.8f, 0.2f, 0.7f, 0.0f, 0.9f, 0.3f, 0.02f, 0.02f, 1),
            PathPoint(0.5f, 0.8f, 0.6f, 0.9f, 0.4f, 0.9f, 0.02f, 0.02f, 1),
        ))
        e.select(id)
        // the first segment bulges up to y = 0.05 at its middle, far from the straight chord at y = 0.2; inside the
        // path a touch moves the form (path.c form_dragging), outside it hits nothing
        assertEquals(MaskEditor.Hit.MOVE, e.hitAt(0.5f, 0.05f, 0.01f))
        assertEquals(MaskEditor.Hit.MOVE, e.hitAt(0.5f, 0.2f, 0.01f))
        assertEquals(MaskEditor.Hit.NONE, e.hitAt(0.95f, 0.9f, 0.01f))
        assertEquals(MaskEditor.Hit.NONE, e.hitAt(0.5f, -0.1f, 0.01f))
    }

    @Test
    fun deleteOfTheLastShapeRemovesTheGroupAndClearsMaskId() {
        val e = editor()
        val id = e.addShapeFromDrag(MaskType.CIRCLE, 0.3f, 0.3f, 0.5f, 0.3f)
        e.deleteForm(id)
        assertNull(e.group)
        assertEquals(0, e.blend.maskId)
        assertTrue(e.forms().isEmpty())
        assertNull(e.selectedId)
    }

    @Test
    fun duplicateRenameChildStateOpacityAndInvert() {
        val e = editor()
        val id = e.addShapeFromDrag(MaskType.CIRCLE, 0.3f, 0.3f, 0.5f, 0.3f)
        val copy = e.duplicateForm(id)
        assertTrue(copy != id && copy > 0)
        assertEquals(2, e.children.size)
        e.renameForm(id, "my circle")
        assertEquals("my circle", e.forms().single { it.formid == id }.name)
        e.setChildState(id, MaskStateBits.USE or MaskStateBits.SHOW or MaskStateBits.INTERSECTION)
        assertEquals(MaskStateBits.USE or MaskStateBits.SHOW or MaskStateBits.INTERSECTION, e.children.single { it.first.formId == id }.first.state)
        e.setChildOpacity(id, 0.4f)
        assertEquals(0.4f, e.children.single { it.first.formId == id }.first.opacity, 1e-6f)
        e.setInvert(true)
        assertTrue(e.blend.maskCombine and 0x01 != 0)
        e.setInvert(false)
        assertEquals(0, e.blend.maskCombine and 0x01)
    }

    // ---- hit testing ------------------------------------------------------------

    @Test
    fun hitAtFindsMoveResizeAndRotate() {
        val e = editor()
        val id = e.addShapeFromDrag(MaskType.ELLIPSE, 0.4f, 0.4f, 0.6f, 0.4f) // center .5/.4 rx .1 ry .06 rot 0
        assertEquals(MaskEditor.Hit.MOVE, e.hitAt(0.5f, 0.4f, 0.01f))
        // on the outline but off the rotation handle: (cx + rx·cos45°, cy + ry·sin45°)
        assertEquals(MaskEditor.Hit.RESIZE, e.hitAt(0.5707f, 0.4424f, 0.01f))
        assertEquals(MaskEditor.Hit.ROTATE, e.hitAt(0.6f, 0.4f, 0.01f)) // the handle itself wins
        assertEquals(MaskEditor.Hit.NONE, e.hitAt(0.9f, 0.9f, 0.01f))
        e.select(null)
        assertEquals(MaskEditor.Hit.NONE, e.hitAt(0.5f, 0.4f, 0.01f))
    }

    // ---- wire round-trip and session acceptance ----------------------------------

    @Test
    fun formsSurviveTheTlvWireFormat() {
        val e = editor()
        e.addShapeFromDrag(MaskType.CIRCLE, 0.3f, 0.3f, 0.5f, 0.3f)
        e.addShapeFromDrag(MaskType.GRADIENT, 0.1f, 0.9f, 0.4f, 0.9f)
        val decoded = Masks.decodeForms(Masks.encodeForms(e.forms()))
        assertTrue(Masks.formsEqual(e.forms(), decoded))
    }

    @Test
    fun acceptedByTheEditSessionAsOneMaskEdit() {
        val opened = TestXmp.build(items = listOf(
            TestXmp.Item("exposure", 0, TestXmp.exposureParams, blend = ModuleLayouts.DEFAULT_BLEND_HEX, modversion = 7),
        ))
        val session = EditSession(openedOf(opened))
        val e = editor()
        e.addShapeFromDrag(MaskType.CIRCLE, 0.3f, 0.3f, 0.5f, 0.3f)
        assertEquals(EditOutcome.APPLIED, session.setMask("exposure", 0, e.blendBytes(), e.forms()))
        val edit = session.edit
        assertNotNull(edit)
        assertNotNull(edit!!.masks)
        assertNotNull(edit.blend)
        assertTrue(Masks.formsEqual(edit.masks, e.forms()))
    }

    // ---- M4 (Roadmap_mask.md): parametric mask (blendif) -------------------------

    @Test
    fun parametricModeSetsAndClearsTheConditionalBit() {
        val e = editor()
        assertFalse(e.blend.parametric)
        e.change { e.setParametric(true) }
        assertTrue(e.blend.parametric)
        assertTrue(e.blend.maskMode and MaskMode.ENABLED != 0)
        // no channel was active: the colorspace's default mask is set (the default blob is LAB)
        assertEquals(Blendif.LAB_MASK, e.blend.blendif)
        e.change { e.setParametric(false) }
        assertFalse(e.blend.parametric)
        assertEquals(0, e.blend.maskMode and MaskMode.CONDITIONAL)
    }

    @Test
    fun parametricKeepsTheDrawnMaskBit() {
        val e = editor()
        e.addShapeFromDrag(MaskType.CIRCLE, 0.3f, 0.3f, 0.5f, 0.3f) // sets ENABLED|MASK and creates the group
        e.change { e.setParametric(true) }
        assertEquals(MaskMode.ENABLED or MaskMode.MASK or MaskMode.CONDITIONAL, e.blend.maskMode)
        assertNotNull(e.group)
        e.change { e.setParametric(false) }
        assertEquals(MaskMode.ENABLED or MaskMode.MASK, e.blend.maskMode)
        assertNotNull(e.group)
    }

    @Test
    fun channelRampAndBoostEditsLandInTheBlendBlob() {
        val e = editor(blendBytes { blendCst = BlendColorspace.RGB_SCENE })
        e.change { e.setParametric(true) }
        assertEquals(Blendif.RGB_MASK, e.blend.blendif)
        val jz = e.channels().first { it.label == "Jz" }
        e.change { e.setChannelActive(jz.inChannel, false) }
        assertFalse(e.channelActive(jz.inChannel))
        assertTrue(e.channelActive(jz.outChannel))
        e.change { e.setBlendifParam(jz.inChannel, 2, 0.7f) }
        assertEquals(0.7f, e.blend.blendifParam(jz.inChannel, 2), 1e-6f)
        assertEquals(0.7f, e.blendifParam(jz.inChannel, 2), 1e-6f)
        // boost: the GUI's EV value 0..18 plus the channel's offset is stored (blend_gui.c:1244/1305)
        e.change { e.setBoostFactor(jz, 0, 2f) }
        assertEquals(2f + Blendif.JZ_CZ_BOOST_OFFSET, e.blend.boostFactor(jz.inChannel), 1e-5f)
        assertEquals(2f, e.boostFactorOf(jz, 0), 1e-5f)
        e.change { e.setBoostFactor(jz, 0, 99f) } // coerced to the hard max 18
        assertEquals(18f, e.boostFactorOf(jz, 0), 1e-5f)
    }

    @Test
    fun blendSlidersCoerceToDesktopRangesAndCombineKeepsMasksPos() {
        val e = editor()
        e.change {
            e.setOpacity(140f); e.setFeatheringRadius(-5f); e.setBlurRadius(1000f)
            e.setContrast(2f); e.setBrightness(-3f); e.setDetails(0.5f)
        }
        assertEquals(100f, e.blend.opacity, 0f)
        assertEquals(0f, e.blend.featheringRadius, 0f)
        assertEquals(100f, e.blend.blurRadius, 0f)
        assertEquals(1f, e.blend.contrast, 0f)
        assertEquals(-1f, e.blend.brightness, 0f)
        assertEquals(0.5f, e.blend.details, 0f)
        e.change { e.setMaskCombine(MaskCombine.INV_INCL) }
        assertEquals(MaskCombine.INV_INCL, e.blend.maskCombine and 0x03)
        e.blend.maskCombine = MaskCombine.MASKS_POS or MaskCombine.NORM_EXCL
        e.change { e.setMaskCombine(MaskCombine.NORM_INCL) }
        assertEquals(MaskCombine.MASKS_POS or MaskCombine.NORM_INCL, e.blend.maskCombine)
    }

    @Test
    fun parametricEditsAreUndoableWithTheBlend() {
        val e = editor()
        e.change { e.setParametric(true) }
        assertTrue(e.canUndo)
        e.undo()
        assertFalse(e.blend.parametric)
        assertEquals(0, e.blend.blendif)
        e.redo()
        assertTrue(e.blend.parametric)
        assertEquals(Blendif.LAB_MASK, e.blend.blendif)
    }

    @Test
    fun parametricOnlyEditPassesTheSessionAsABlendOnlyEdit() {
        val opened = TestXmp.build(items = listOf(
            TestXmp.Item("exposure", 0, TestXmp.exposureParams, blend = ModuleLayouts.DEFAULT_BLEND_HEX, modversion = 7),
        ))
        val session = EditSession(openedOf(opened))
        val e = editor()
        e.change { e.setParametric(true); e.setBlendifParam(0, 2, 0.5f) }
        assertEquals(EditOutcome.APPLIED, session.setMask("exposure", 0, e.blendBytes(), null))
        val edit = session.edit
        assertNotNull(edit)
        assertNull(edit!!.masks) // no drawn forms: a parametric-only edit
        assertNotNull(edit.blend)
        assertTrue(BlendParams.parse(edit.blend!!).parametric)
        assertEquals(0.5f, BlendParams.parse(edit.blend!!).blendifParam(0, 2), 1e-6f)
    }

    @Test
    fun blendModeOnAnUnmaskedInstanceTurnsOnUniformBlending() {
        val e = editor(blendBytes { maskMode = MaskMode.DISABLED; blendCst = BlendColorspace.RGB_SCENE })
        assertEquals(BlendModes.NORMAL2, e.blendMode)
        e.change { e.setBlendMode(BlendModes.MULTIPLY) }
        assertEquals(BlendModes.MULTIPLY, e.blend.blendMode)
        // desktop's "uniformly": blending without a mask
        assertEquals(MaskMode.ENABLED, e.blend.maskMode)
        assertTrue(e.fulcrumEnabled)
        // an existing mask mode is kept
        val masked = editor(blendBytes { maskMode = MaskMode.ENABLED or MaskMode.CONDITIONAL })
        masked.change { masked.setBlendMode(BlendModes.SCREEN) }
        assertEquals(MaskMode.ENABLED or MaskMode.CONDITIONAL, masked.blend.maskMode)
    }

    @Test
    fun blendModeKeepsTheReverseFlagAndResetsAnUnusedFulcrum() {
        val e = editor(blendBytes { blendCst = BlendColorspace.RGB_SCENE })
        e.change { e.setBlendMode(BlendModes.MULTIPLY); e.setBlendReversed(true); e.setBlendParameter(1.5f) }
        assertTrue(e.blendReversed)
        assertEquals(BlendModes.MULTIPLY or BlendModes.REVERSE, e.blend.blendMode)
        assertEquals(1.5f, e.blend.blendParameter, 0f)
        e.change { e.setBlendMode(BlendModes.DIVIDE) } // a fulcrum mode: the fulcrum stays
        assertEquals(1.5f, e.blend.blendParameter, 0f)
        e.change { e.setBlendMode(BlendModes.LIGHTNESS) } // no fulcrum: reset to 0 like _blendop_blend_mode_callback
        assertEquals(0f, e.blend.blendParameter, 0f)
        assertEquals(BlendModes.LIGHTNESS or BlendModes.REVERSE, e.blend.blendMode)
        e.change { e.setBlendReversed(false) }
        assertEquals(BlendModes.LIGHTNESS, e.blend.blendMode)
        e.change { e.setBlendParameter(40f) }
        assertEquals(BlendModes.FULCRUM_MAX, e.blend.blendParameter, 0f)
    }

    @Test
    fun colorspaceChangeResetsTheBlendModeAndBlendEditsAreUndoable() {
        val e = editor(blendBytes { blendCst = BlendColorspace.LAB })
        e.change { e.setBlendMode(BlendModes.OVERLAY) }
        assertEquals(BlendModes.OVERLAY, e.blendMode)
        assertEquals("contrast enhancing", e.blendModeSections().first { BlendModes.OVERLAY in it.modes }.title)
        e.change { e.setBlendCst(BlendColorspace.RGB_SCENE) }
        assertEquals(BlendModes.NORMAL2, e.blend.blendMode)
        assertEquals(0f, e.blend.blendParameter, 0f)
        e.undo()
        assertEquals(BlendColorspace.LAB, e.blend.blendCst)
        assertEquals(BlendModes.OVERLAY, e.blendMode)
        e.undo()
        assertEquals(BlendModes.NORMAL2, e.blendMode)
        // same colorspace again: nothing reset
        e.change { e.setBlendMode(BlendModes.SCREEN); e.setBlendCst(BlendColorspace.LAB) }
        assertEquals(BlendModes.SCREEN, e.blendMode)
    }

    @Test
    fun blendModeOnlyEditPassesTheSessionAsABlendOnlyEdit() {
        val opened = TestXmp.build(items = listOf(
            TestXmp.Item("exposure", 0, TestXmp.exposureParams, blend = ModuleLayouts.DEFAULT_BLEND_HEX, modversion = 7),
        ))
        val session = EditSession(openedOf(opened))
        val e = editor()
        e.change { e.setBlendMode(BlendModes.MULTIPLY); e.setOpacity(60f) }
        assertEquals(EditOutcome.APPLIED, session.setMask("exposure", 0, e.blendBytes(), null))
        val edit = session.edit!!
        assertNull(edit.masks)
        val saved = BlendParams.parse(edit.blend!!)
        assertEquals(BlendModes.MULTIPLY, saved.blendMode)
        assertEquals(60f, saved.opacity, 0f)
        assertTrue(saved.maskMode != MaskMode.DISABLED)
    }

    @Test
    fun theModeButtonsSetDarktablesExactMaskModeAndTheSelectedOneSwitchesOff() {
        val e = editor(blendBytes { maskMode = MaskMode.DISABLED; blendCst = BlendColorspace.RGB_SCENE })
        assertEquals(MaskEditor.Mode.OFF, e.mode)
        assertEquals(MaskEditor.Mode.entries, e.modes())
        e.setMode(MaskEditor.Mode.RASTER)
        assertEquals(MaskMode.ENABLED or MaskMode.RASTER, e.blend.maskMode)
        // drawn & parametric replaces raster: never two of them at once (blend.c would use the raster only)
        e.setMode(MaskEditor.Mode.BOTH)
        assertEquals(MaskMode.ENABLED or MaskMode.MASK or MaskMode.CONDITIONAL, e.blend.maskMode)
        assertTrue(e.blend.blendif and 0xFFFF != 0) // a parametric mode starts from the default channel ranges
        // the selected button again: masking off
        e.setMode(MaskEditor.Mode.BOTH)
        assertEquals(MaskEditor.Mode.OFF, e.mode)
        assertEquals(MaskMode.DISABLED, e.blend.maskMode)
        e.setMode(MaskEditor.Mode.OFF)
        assertEquals(MaskEditor.Mode.OFF, e.mode)
        e.setMode(MaskEditor.Mode.UNIFORM)
        assertEquals(MaskMode.ENABLED, e.blend.maskMode)
    }

    @Test
    fun theModeOfAStoredBlendFollowsBlendCsProcessingOrder() {
        fun modeOf(bits: Int) = editor(blendBytes { maskMode = bits }).mode
        assertEquals(MaskEditor.Mode.RASTER, modeOf(MaskMode.ENABLED or MaskMode.RASTER or MaskMode.MASK))
        assertEquals(MaskEditor.Mode.DRAWN, modeOf(MaskMode.ENABLED or MaskMode.MASK))
        assertEquals(MaskEditor.Mode.PARAMETRIC, modeOf(MaskMode.ENABLED or MaskMode.CONDITIONAL))
        assertEquals(MaskEditor.Mode.OFF, modeOf(MaskMode.MASK)) // not enabled
    }

    @Test
    fun drawnShapesSurviveAModeChangeAndComeBackWithTheirMode() {
        val e = editor(blendBytes { blendCst = BlendColorspace.RGB_SCENE })
        e.setMode(MaskEditor.Mode.DRAWN)
        e.addShapeFromDrag(MaskType.CIRCLE, 0.3f, 0.3f, 0.5f, 0.3f)
        val group = e.blend.maskId
        e.setMode(MaskEditor.Mode.RASTER)
        assertEquals(group, e.blend.maskId)
        assertNotNull(e.group)
        e.setMode(MaskEditor.Mode.DRAWN)
        assertEquals(1, e.children.size)
    }

    @Test
    fun aRawBlendColorspaceOffersNoParametricModes() {
        val e = editor(blendBytes { blendCst = BlendColorspace.RAW })
        assertEquals(
            listOf(MaskEditor.Mode.OFF, MaskEditor.Mode.UNIFORM, MaskEditor.Mode.DRAWN, MaskEditor.Mode.RASTER),
            e.modes(),
        )
    }}
