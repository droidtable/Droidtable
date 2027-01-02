// SPDX-License-Identifier: GPL-3.0-or-later
package droidtable.ui

import droidtable.settings.BrushPressure
import droidtable.settings.BrushSmoothing
import droidtable.storage.BlendParams
import droidtable.storage.BrushPoint
import droidtable.storage.MaskPointState
import droidtable.storage.MaskStateBits
import droidtable.storage.MaskType
import droidtable.storage.ModuleLayouts
import droidtable.storage.PathPoint
import droidtable.storage.XmpCanonical
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Roadmap_mask.md M3b: corner-by-corner path drawing, path/brush point editing (corners, Bézier handles, per-corner
 * feather, segments, long-press delete/insert), freehand brush strokes and the editor's undo/redo — all in the pure
 * [MaskEditor]; the curve math itself is golden-tested in [MaskCurvesTest].
 */
class MaskEditorPathBrushTest {

    private fun editor() = MaskEditor(
        "exposure", 0,
        BlendParams.parse(XmpCanonical.decodeBlob(ModuleLayouts.DEFAULT_BLEND_HEX)).toByteArray(), emptyList(),
    )

    private fun MaskEditor.path(id: Int) = forms().single { it.formid == id }.points.filterIsInstance<PathPoint>()
    private fun MaskEditor.brush(id: Int) = forms().single { it.formid == id }.points.filterIsInstance<BrushPoint>()
    private fun MaskEditor.childState(id: Int) = children.single { it.first.formId == id }.first.state

    private val square = listOf(0.3f to 0.3f, 0.7f to 0.3f, 0.7f to 0.7f, 0.3f to 0.7f)

    private fun drawSquare(e: MaskEditor, sharp: Set<Int> = emptySet()): Int {
        e.startDraft()
        square.forEachIndexed { i, (x, y) -> e.addDraftCorner(x, y, i in sharp) }
        return e.finishDraft()
    }

    // ---- drawing a path -----------------------------------------------------------

    @Test
    fun aPathIsDrawnCornerByCornerAndClosedWithThreeOrMore() {
        val e = editor()
        e.startDraft()
        e.addDraftCorner(0.2f, 0.2f, sharp = false)
        e.addDraftCorner(0.6f, 0.2f, sharp = false)
        assertEquals(2, e.draftForm()!!.nb)
        assertEquals(-1, e.finishDraft()) // desktop needs 3 corners
        assertFalse(e.draftClosesAt(0.2f, 0.2f, 0.01f))
        // the corner under the finger follows it until lifted
        e.addDraftCorner(0.5f, 0.5f, sharp = true)
        e.moveDraftCorner(0.5f, 0.7f)
        assertEquals(0.7f, e.draft!!.last().cornerY, 0f)
        assertTrue(e.draftClosesAt(0.205f, 0.2f, 0.01f))
        val id = e.finishDraft()
        assertTrue(id > 0)
        assertNull(e.draft)
        val pts = e.path(id)
        assertEquals(3, pts.size)
        assertEquals(MaskPointState.USER, pts[2].state)
        assertTrue(e.isSharp(pts[2]))
        assertEquals(MaskCurves.DEFAULT_PATH_BORDER, pts[0].borderX, 0f)
        // smooth corners carry darktable's catmull-rom controls
        assertEquals(MaskCurves.initPathControls(pts), pts)
        assertEquals(MaskStateBits.USE or MaskStateBits.SHOW, e.childState(id))
        assertEquals(id, e.selectedId)
    }

    @Test
    fun undoingADraftCornerAndCancelling() {
        val e = editor()
        e.startDraft()
        e.addDraftCorner(0.2f, 0.2f, false)
        e.addDraftCorner(0.4f, 0.2f, false)
        e.removeLastDraftCorner()
        assertEquals(1, e.draft!!.size)
        e.cancelDraft()
        assertNull(e.draft)
        assertTrue(e.forms().isEmpty())
    }

    @Test
    fun laterShapesCombineLikeDesktop() {
        val e = editor()
        val first = drawSquare(e)
        val second = drawSquare(e)
        e.beginStroke(0.1f, 0.1f, 1f)
        e.addStrokeSample(0.2f, 0.15f, 1f)
        val stroke = e.finishStroke(BrushPressure.OFF, BrushSmoothing.MEDIUM)
        assertEquals(MaskStateBits.USE or MaskStateBits.SHOW, e.childState(first))
        assertEquals(MaskStateBits.USE or MaskStateBits.SHOW or MaskStateBits.UNION, e.childState(second))
        assertEquals(MaskStateBits.USE or MaskStateBits.SHOW or MaskStateBits.SUM, e.childState(stroke))
    }

    // ---- editing a path -------------------------------------------------------------

    @Test
    fun touchesGrabCornersHandlesFeatherAndSegments() {
        val e = editor()
        drawSquare(e)
        val tol = 0.01f
        assertEquals(MaskEditor.PointHit(MaskEditor.PointPart.CORNER, 1), e.pointHitAt(0.702f, 0.3f, tol))
        // the smooth square bulges: its top segment passes y = 0.25 at x = 0.5
        assertEquals(MaskEditor.PointHit(MaskEditor.PointPart.SEGMENT, 0), e.pointHitAt(0.5f, 0.25f, tol))
        assertNull(e.pointHitAt(0.5f, 0.5f, tol))
        // handles and the feather dot only show on the selected corner
        e.selectPoint(1)
        val p = e.path(e.selectedId!!)[1]
        assertEquals(MaskEditor.PointHit(MaskEditor.PointPart.CTRL1, 1), e.pointHitAt(p.ctrl1X, p.ctrl1Y, tol))
        assertEquals(MaskEditor.PointHit(MaskEditor.PointPart.CTRL2, 1), e.pointHitAt(p.ctrl2X, p.ctrl2Y, tol))
        val (fx, fy) = e.cornerFeather(1)!!
        assertEquals(MaskCurves.DEFAULT_PATH_BORDER, e.space.distance(0.7f, 0.3f, fx, fy), 1e-5f)
        assertEquals(MaskEditor.PointHit(MaskEditor.PointPart.FEATHER, 1), e.pointHitAt(fx, fy, tol))
        // the feather dot is outside the square
        assertTrue(fx > 0.7f || fy < 0.3f)
    }

    @Test
    fun aSharpCornerHasNoHandlesToGrab() {
        val e = editor()
        drawSquare(e, sharp = setOf(1))
        e.selectPoint(1)
        assertEquals(MaskEditor.PointHit(MaskEditor.PointPart.CORNER, 1), e.pointHitAt(0.7f, 0.3f, 0.01f))
    }

    @Test
    fun draggingACornerMovesItsControlsAndReinitialisesTheCurve() {
        val e = editor()
        val id = drawSquare(e)
        val before = e.path(id)
        e.moveCorner(1, 0.75f, 0.25f)
        val moved = before.toMutableList()
        val m = moved[1]
        moved[1] = m.copy(cornerX = 0.75f, cornerY = 0.25f, ctrl1X = m.ctrl1X + 0.05f, ctrl1Y = m.ctrl1Y - 0.05f, ctrl2X = m.ctrl2X + 0.05f, ctrl2Y = m.ctrl2Y - 0.05f)
        val expected = MaskCurves.initPathControls(moved)
        e.path(id).zip(expected).forEach { (a, b) ->
            assertEquals(b.cornerX, a.cornerX, 1e-6f); assertEquals(b.ctrl1X, a.ctrl1X, 1e-6f); assertEquals(b.ctrl2Y, a.ctrl2Y, 1e-6f)
        }
    }

    @Test
    fun draggingAHandleMakesTheCornerUserDefinedAndKeepsTheOppositeAngle() {
        val e = editor()
        val id = drawSquare(e)
        e.selectPoint(1)
        e.beginHandleDrag(1)
        val before = e.path(id)[1]
        e.moveHandle(1, 1, 0.6f, 0.2f, MaskCurves.HandleMode.LINKED)
        val after = e.path(id)[1]
        assertEquals(MaskPointState.USER, after.state)
        assertEquals(0.6f, after.ctrl1X, 1e-6f)
        val aspect = e.space.width / e.space.height
        assertEquals(MaskCurves.ctrlAngle(before, aspect), MaskCurves.ctrlAngle(after, aspect), 1e-4f)
        assertEquals(MaskCurves.ctrlScale(before, aspect), MaskCurves.ctrlScale(after, aspect), 1e-4f)
        // reset curve: automatic controls again
        e.resetCurve(1)
        assertEquals(MaskPointState.NORMAL, e.path(id)[1].state)
        assertEquals(before.ctrl1X, e.path(id)[1].ctrl1X, 1e-6f)
    }

    @Test
    fun toggleSharpSwitchesBetweenSmoothAndSharp() {
        val e = editor()
        val id = drawSquare(e)
        e.toggleSharp(2)
        assertTrue(e.isSharp(e.path(id)[2]))
        assertEquals(MaskPointState.USER, e.path(id)[2].state)
        e.toggleSharp(2)
        assertFalse(e.isSharp(e.path(id)[2]))
        assertEquals(MaskPointState.NORMAL, e.path(id)[2].state)
    }

    @Test
    fun cornerFeatherSegmentMove() {
        val e = editor()
        val id = drawSquare(e)
        e.setCornerFeather(0, 0.3f, 0.2f)
        assertEquals(0.1f, e.path(id)[0].borderX, 1e-6f)
        assertEquals(0.1f, e.path(id)[0].borderY, 1e-6f)
        assertEquals(MaskCurves.DEFAULT_PATH_BORDER, e.path(id)[1].borderX, 0f)
        e.moveSegment(3, 0f, 0.1f) // corners 3 and 0
        assertEquals(0.8f, e.path(id)[3].cornerY, 1e-6f)
        assertEquals(0.4f, e.path(id)[0].cornerY, 1e-6f)
        assertEquals(0.3f, e.path(id)[1].cornerY, 1e-6f)
    }

    @Test
    fun longPressDeleteKeepsThreeCornersAndTwoBrushNodes() {
        val e = editor()
        val id = drawSquare(e)
        assertTrue(e.canDeletePoint(0))
        assertTrue(e.deletePoint(0))
        assertEquals(3, e.path(id).size)
        assertEquals(3, e.forms().single { it.formid == id }.nb)
        assertEquals(0.7f, e.path(id)[0].cornerX, 0f)
        assertFalse(e.canDeletePoint(0))
        assertFalse(e.deletePoint(0)) // the caller asks whether to delete the whole form
        assertEquals(3, e.path(id).size)

        e.beginStroke(0.1f, 0.1f, 1f)
        e.addStrokeSample(0.2f, 0.4f, 1f)
        e.addStrokeSample(0.3f, 0.1f, 1f)
        val b = e.finishStroke(BrushPressure.OFF, BrushSmoothing.MEDIUM)
        assertEquals(3, e.brush(b).size)
        assertTrue(e.deletePoint(1))
        assertEquals(2, e.brush(b).size)
        assertEquals(MaskCurves.initBrushControls(e.brush(b).map { it.copy(ctrl1X = -1f, ctrl1Y = -1f, ctrl2X = -1f, ctrl2Y = -1f) }), e.brush(b))
        assertFalse(e.canDeletePoint(0))
    }

    @Test
    fun longPressOnASegmentInsertsASelectedCorner() {
        val e = editor()
        val id = drawSquare(e)
        e.setCornerFeather(0, 0.3f, 0.2f) // border 0.1, corner 1 keeps 0.05
        val index = e.insertCorner(0, 0.5f, 0.28f)
        assertEquals(1, index)
        assertEquals(1, e.selectedPoint)
        val pts = e.path(id)
        assertEquals(5, pts.size)
        assertEquals(0.5f, pts[1].cornerX, 0f)
        assertEquals(0.075f, pts[1].borderX, 1e-6f)
        assertEquals(MaskPointState.NORMAL, pts[1].state)
        assertNotEquals(-1f, pts[1].ctrl1X)
    }

    @Test
    fun longPressOnABrushSegmentInsertsAnInterpolatedNode() {
        val e = editor()
        val nodes = MaskCurves.initBrushControls(listOf(
            BrushPoint(0.2f, 0.5f, -1f, -1f, -1f, -1f, 0.02f, 0.02f, 1f, 0.2f, MaskPointState.NORMAL),
            BrushPoint(0.6f, 0.5f, -1f, -1f, -1f, -1f, 0.06f, 0.06f, 1f, 1.0f, MaskPointState.NORMAL),
        ))
        val id = e.addShape(MaskType.BRUSH, nodes)
        val tol = 0.01f
        // on the stroke: a segment (the long-press target), whose drag still moves the whole stroke
        assertEquals(MaskEditor.PointHit(MaskEditor.PointPart.SEGMENT, 0), e.pointHitAt(0.5f, 0.5f, tol))
        assertTrue(e.segmentDragMovesShape)
        // the feather outline keeps its grab
        assertEquals(MaskEditor.Hit.FEATHER, e.hitAt(0.3f, 0.52f, tol))
        assertNull(e.pointHitAt(0.3f, 0.52f, tol))
        // no segment after the last node
        assertEquals(-1, e.insertCorner(1, 0.7f, 0.5f))
        // brush.c: t on the Bézier through the corners of nodes 0,1,1,1 — 0.2 + 0.4 * (1 - (1 - t)^3) = 0.5 -> t 0.37
        assertEquals(1, e.insertCorner(0, 0.5f, 0.5f))
        assertEquals(1, e.selectedPoint)
        val pts = e.brush(id)
        assertEquals(3, pts.size)
        assertEquals(0.5f, pts[1].cornerX, 0f)
        assertEquals(0.02f * 0.63f + 0.06f * 0.37f, pts[1].borderX, 1e-6f)
        assertEquals(0.2f * 0.63f + 1.0f * 0.37f, pts[1].hardness, 1e-6f)
        assertEquals(1f, pts[1].density, 1e-6f)
        assertEquals(MaskCurves.initBrushControls(pts), pts)
    }

    @Test
    fun aFinishedStrokeIsSelectedAndOnlyTheMaskEditorKeepsPainting() {
        val e = editor()
        e.beginStroke(0.1f, 0.1f, 1f)
        e.addStrokeSample(0.3f, 0.2f, 1f)
        val id = e.finishStroke(BrushPressure.OFF, BrushSmoothing.MEDIUM)
        assertTrue(id > 0)
        assertEquals(id, e.selectedId)
        // retouch: edit the new stroke; mask editor: keep the brush
        assertNull(MaskEditor.toolAfterStroke(id, continuousBrush = false))
        assertEquals(MaskType.BRUSH, MaskEditor.toolAfterStroke(id, continuousBrush = true))
        // no stroke added (a cancelled or too short one): the brush stays on
        assertEquals(MaskType.BRUSH, MaskEditor.toolAfterStroke(-1, continuousBrush = false))
    }

    @Test
    fun aSecondTapOnTheSamePointCompletesADoubleTap() {
        val corner = MaskEditor.PointHit(MaskEditor.PointPart.CORNER, 2)
        val d = PointDoubleTap(timeoutMs = 300, slopPx = 50f)
        assertFalse(d.tap(corner, 1000, 100f, 100f))
        assertTrue(d.tap(corner, 1200, 110f, 105f))
        // it starts over after a double tap
        assertFalse(d.tap(corner, 1300, 110f, 105f))
        // too late, too far, another corner: each counts as a new first tap
        assertFalse(d.tap(corner, 1700, 110f, 105f))
        assertFalse(d.tap(corner, 1800, 200f, 105f))
        assertFalse(d.tap(MaskEditor.PointHit(MaskEditor.PointPart.CORNER, 3), 1900, 200f, 105f))
        // a segment's second tap may land on the neighbouring segment's index near a corner
        assertFalse(d.tap(MaskEditor.PointHit(MaskEditor.PointPart.SEGMENT, 0), 3000, 10f, 10f))
        assertTrue(d.tap(MaskEditor.PointHit(MaskEditor.PointPart.SEGMENT, 1), 3100, 12f, 10f))
        // a corner tap followed by a segment tap is no double tap; a drag in between resets
        assertFalse(d.tap(corner, 4000, 10f, 10f))
        assertFalse(d.tap(MaskEditor.PointHit(MaskEditor.PointPart.SEGMENT, 2), 4100, 10f, 10f))
        assertFalse(d.tap(corner, 5000, 10f, 10f))
        d.reset()
        assertFalse(d.tap(corner, 5100, 10f, 10f))
    }

    @Test
    fun pathSegmentDragsMoveTheSegment() {
        val e = editor()
        drawSquare(e)
        assertFalse(e.segmentDragMovesShape)
    }

    // ---- brush ----------------------------------------------------------------------

    @Test
    fun aBrushStrokeIsSimplifiedAndUsesTheBrushSettings() {
        val e = editor()
        e.brushSize = 0.03f
        e.brushHardness = 0.4f
        e.brushOpacity = 0.7f
        e.beginStroke(0.1f, 0.5f, 1f)
        for (i in 1..40) e.addStrokeSample(0.1f + i * 0.01f, 0.5f, 1f)
        assertEquals(41, e.stroke.size)
        val id = e.finishStroke(BrushPressure.OFF, BrushSmoothing.MEDIUM)
        assertTrue(e.stroke.isEmpty())
        val pts = e.brush(id)
        assertEquals(2, pts.size) // a straight line keeps its two ends
        assertEquals(0.03f, pts[0].borderX, 0f)
        assertEquals(0.4f, pts[0].hardness, 0f)
        assertEquals(1f, pts[0].density, 0f)
        assertEquals(0.7f, e.children.single().first.opacity, 0f)
        e.setHardness(id, 0.9f)
        assertTrue(e.brush(id).all { it.hardness == 0.9f })
        // a cancelled stroke (a pinch) adds nothing
        e.beginStroke(0.2f, 0.2f, 1f)
        e.cancelStroke()
        assertEquals(-1, e.finishStroke(BrushPressure.OFF, BrushSmoothing.MEDIUM))
    }

    @Test
    fun stylusPressureScalesTheStrokeLikeDesktop() {
        val e = editor()
        e.beginStroke(0.1f, 0.5f, 0.5f)
        e.addStrokeSample(0.5f, 0.5f, 0.5f)
        val id = e.finishStroke(BrushPressure.BRUSHSIZE_REL, BrushSmoothing.MEDIUM)
        assertEquals(MaskCurves.DEFAULT_BRUSH_BORDER * 0.5f, e.brush(id)[0].borderX, 1e-7f)
    }

    @Test
    fun aTapPaintsADot() {
        val e = editor()
        e.beginStroke(0.4f, 0.4f, 1f)
        val id = e.finishStroke(BrushPressure.OFF, BrushSmoothing.MEDIUM)
        assertEquals(2, e.brush(id).size)
    }

    // ---- undo / redo ---------------------------------------------------------------------

    @Test
    fun undoAndRedoRestoreFormsGroupAndBlend() {
        val e = editor()
        assertFalse(e.canUndo)
        val id = e.change { drawSquare(e) }
        assertTrue(e.canUndo)
        val maskId = e.blend.maskId
        assertTrue(maskId > 0)
        e.change { e.moveCorner(0, 0.2f, 0.2f) }
        // an action that changes nothing is no undo step
        e.change { e.select(id) }
        assertTrue(e.undo())
        assertEquals(0.3f, e.path(id)[0].cornerX, 0f)
        assertTrue(e.undo())
        assertTrue(e.forms().isEmpty())
        assertEquals(0, e.blend.maskId)
        assertFalse(e.canUndo)
        assertTrue(e.canRedo)
        assertTrue(e.redo())
        assertEquals(maskId, e.blend.maskId)
        assertEquals(4, e.path(id).size)
        assertTrue(e.redo())
        assertEquals(0.2f, e.path(id)[0].cornerX, 0f)
        assertFalse(e.redo())
        // a new change after an undo drops the redo steps
        e.undo()
        e.change { e.moveCorner(1, 0.8f, 0.3f) }
        assertFalse(e.canRedo)
    }
}
