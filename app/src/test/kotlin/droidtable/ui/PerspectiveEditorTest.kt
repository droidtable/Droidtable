// SPDX-License-Identifier: GPL-3.0-or-later
package droidtable.ui

import droidtable.storage.ImageOrientation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PerspectiveEditorTest {
    private val w = 1000
    private val h = 667
    private val neutral = AshiftGeometry.Params(0f)
    private val touch = 20f

    private fun editor(
        method: PerspectiveEditor.Method = PerspectiveEditor.Method.LINES,
        orientation: Int = 0,
        params: AshiftGeometry.Params = neutral,
        structure: PerspectiveStructure? = null,
    ) = PerspectiveEditor(orientation, w, h, params, 0, method, structure)

    private fun p(x: Float, y: Float) = PerspectiveEditor.Point(x, y)

    private fun assertPoint(ex: Float, ey: Float, actual: PerspectiveEditor.Point?, tol: Float = 1e-3f) {
        assertNotNull(actual)
        assertEquals(ex, actual!!.x, tol)
        assertEquals(ey, actual.y, tol)
    }

    @Test
    fun neutralParamsShowTheInputAsIs() {
        val e = editor()
        assertPoint(0.5f, 0.5f, e.toDisplay(500f, 333.5f))
        assertPoint(250f, 166.75f, e.toInput(p(0.25f, 0.25f)), 1e-2f)
        assertEquals(1000f / 667f, e.displayAspect, 1e-4f)
        assertFalse(e.changed)
    }

    @Test
    fun theBitmapCornersAreTheDisplayCornersForEveryOrientationWithoutCorrection() {
        for (o in 0..7) {
            val c = editor(orientation = o).bitmapCorners()
            val expected = listOf(p(0f, 0f), p(1f, 0f), p(1f, 1f), p(0f, 1f))
            for (i in 0 until 4) assertPoint(expected[i].x, expected[i].y, c[i])
        }
        assertEquals(667f / 1000f, editor(orientation = ImageOrientation.SWAP_XY).displayAspect, 1e-4f)
    }

    @Test
    fun theMappingRoundTripsThroughAPerspective() {
        val params = AshiftGeometry.Params(3f, 0.3f, -0.2f, 0.05f)
        for (o in listOf(0, ImageOrientation.SWAP_XY or ImageOrientation.FLIP_X, ImageOrientation.FLIP_Y)) {
            val e = editor(orientation = o, params = params)
            for ((x, y) in listOf(100f to 50f, 500f to 333f, 900f to 600f)) {
                val d = e.toDisplay(x, y)
                assertPoint(x, y, e.toInput(d), 0.05f)
            }
            // the displayed image spans 0..1 in both directions
            val c = e.bitmapCorners()
            assertEquals(0f, c.minOf { it.x }, 1e-4f)
            assertEquals(1f, c.maxOf { it.x }, 1e-4f)
            assertEquals(0f, c.minOf { it.y }, 1e-4f)
            assertEquals(1f, c.maxOf { it.y }, 1e-4f)
        }
    }

    @Test
    fun linesAreDrawnMovedAndRemoved() {
        val e = editor()
        // a drag on empty space draws a line
        e.press(p(0.2f, 0.2f), 1000f, 667f, touch)
        e.drag(p(0.25f, 0.8f), 1000f, 667f, touch)
        e.release()
        assertEquals(1, e.lines.size)
        val l = e.lines.single()
        assertEquals(AshiftLine.VERTICAL_SELECTED, l.type)
        assertEquals(200f, l.x1, 0.1f)
        assertEquals(133.4f, l.y1, 0.1f)
        assertEquals(250f, l.x2, 0.1f)
        assertEquals(533.6f, l.y2, 0.1f)
        // its end dot is dragged; a line turned flat becomes horizontal on release
        e.press(p(0.25f, 0.8f), 1000f, 667f, touch)
        e.drag(p(0.6f, 0.25f), 1000f, 667f, touch)
        e.release()
        assertEquals(1, e.lines.size)
        assertEquals(600f, e.lines.single().x2, 0.1f)
        assertEquals(AshiftLine.HORIZONTAL_SELECTED, e.lines.single().type)
        // the line itself is moved
        val before = e.lines.single()
        e.press(p(0.4f, 0.225f), 1000f, 667f, touch)
        e.drag(p(0.4f, 0.325f), 1000f, 667f, touch)
        e.release()
        assertEquals(before.y1 + 66.7f, e.lines.single().y1, 0.1f)
        assertEquals(before.x1, e.lines.single().x1, 0.1f)
        // a tap on empty space leaves nothing behind
        e.press(p(0.9f, 0.9f), 1000f, 667f, touch)
        e.release()
        assertEquals(1, e.lines.size)
        // a long press removes the line (desktop's right click)
        e.longPress(p(0.4f, 0.325f), 1000f, 667f, touch)
        assertTrue(e.lines.isEmpty())
        assertNull(e.structure())
    }

    @Test
    fun theRectangleStartsAt20And80PercentAndMovesItsSides() {
        val e = editor(PerspectiveEditor.Method.QUAD)
        val q = e.lines
        assertEquals(4, q.size)
        assertEquals(listOf(AshiftLine.VERTICAL_SELECTED, AshiftLine.VERTICAL_SELECTED, AshiftLine.HORIZONTAL_SELECTED, AshiftLine.HORIZONTAL_SELECTED), q.map { it.type })
        assertEquals(200f, q[0].x1, 0.1f)
        assertEquals(133.4f, q[0].y1, 0.1f)
        assertEquals(533.6f, q[0].y2, 0.1f)
        assertEquals(800f, q[1].x1, 0.1f)
        // corner 0 (the top left) moves the left side and the top side
        e.press(p(0.2f, 0.2f), 1000f, 667f, touch)
        e.drag(p(0.3f, 0.1f), 1000f, 667f, touch)
        e.release()
        assertEquals(300f, e.lines[0].x1, 0.1f)
        assertEquals(e.lines[0].x1, e.lines[2].x1, 0f)
        assertEquals(e.lines[0].y1, e.lines[2].y1, 0f)
        // dragging the bottom side moves the lower ends of both verticals
        e.press(p(0.5f, 0.8f), 1000f, 667f, touch)
        e.drag(p(0.5f, 0.9f), 1000f, 667f, touch)
        e.release()
        assertEquals(600.3f, e.lines[3].y1, 0.2f)
        assertEquals(e.lines[3].y1, e.lines[0].y2, 0f)
        assertEquals(e.lines[3].y2, e.lines[1].y2, 0f)
        // a long press does nothing to a rectangle
        e.longPress(p(0.5f, 0.9f), 1000f, 667f, touch)
        assertEquals(4, e.lines.size)
    }

    @Test
    fun detectedLinesAreSelectedAndDeselected() {
        val e = editor(PerspectiveEditor.Method.AUTO)
        assertTrue(e.lines.isEmpty())
        e.setDetected(
            listOf(
                AshiftLine(100f, 100f, 100f, 500f, AshiftLine.VERTICAL_SELECTED, 1f, 400f),
                AshiftLine(200f, 100f, 200f, 500f, AshiftLine.VERTICAL_NOT_SELECTED, 1f, 400f),
                AshiftLine(300f, 100f, 300f, 500f, AshiftLine.IRRELEVANT, 1f, 4f),
            ),
        )
        // a tap toggles the line under the finger
        e.press(p(0.1f, 0.45f), 1000f, 667f, touch)
        e.release()
        assertFalse(e.lines[0].selected)
        // a sweep starting on a deselected line selects every line it crosses
        e.press(p(0.1f, 0.45f), 1000f, 667f, touch)
        e.drag(p(0.2f, 0.45f), 1000f, 667f, touch)
        e.drag(p(0.3f, 0.45f), 1000f, 667f, touch)
        e.release()
        assertTrue(e.lines[0].selected)
        assertTrue(e.lines[1].selected)
        assertEquals(AshiftLine.IRRELEVANT, e.lines[2].type)
        // a long press deselects
        e.longPress(p(0.2f, 0.45f), 1000f, 667f, touch)
        assertFalse(e.lines[1].selected)
        assertTrue(e.lines[1].relevant)
    }

    @Test
    fun aFitChangesTheParametersAndTheDisplay() {
        val e = editor(PerspectiveEditor.Method.QUAD)
        // turn the rectangle into a keystone like a photo of a building
        e.press(p(0.2f, 0.2f), 1000f, 667f, touch)
        e.drag(p(0.25f, 0.2f), 1000f, 667f, touch)
        e.release()
        e.press(p(0.8f, 0.2f), 1000f, 667f, touch)
        e.drag(p(0.75f, 0.2f), 1000f, 667f, touch)
        e.release()
        val expected = AshiftFit.fit(neutral, e.lines, w, h, AshiftFit.VERTICALLY, false) as AshiftFit.Result.Success
        val r = e.fit(AshiftFit.VERTICALLY)
        assertEquals(expected, r)
        assertTrue(e.changed)
        assertEquals(expected.lensShiftV, e.params.lensShiftV, 0f)
        // the verticals now look vertical on screen
        val a = e.toDisplay(e.lines[0].x1, e.lines[0].y1)
        val b = e.toDisplay(e.lines[0].x2, e.lines[0].y2)
        assertEquals(a.x, b.x, 2e-3f)
        e.resetParams()
        assertFalse(e.changed)
        assertEquals(AshiftFit.Result.NotEnoughLines, editor().fit(AshiftFit.BOTH))
    }

    @Test
    fun aTurnedDisplaySwapsColoursAndFitDirections() {
        val v = AshiftLine.drawn(0f, 0f, 0f, 10f, AshiftLine.VERTICAL_SELECTED)
        val hz = AshiftLine.drawn(0f, 0f, 10f, 0f, AshiftLine.HORIZONTAL_NOT_SELECTED)
        assertEquals(PerspectiveEditor.LineColor.GREEN, editor().colorOf(v))
        assertEquals(PerspectiveEditor.LineColor.YELLOW, editor().colorOf(hz))
        val turned = editor(orientation = ImageOrientation.SWAP_XY)
        assertTrue(turned.isFlipped)
        assertEquals(PerspectiveEditor.LineColor.BLUE, turned.colorOf(v))
        assertEquals(PerspectiveEditor.LineColor.RED, turned.colorOf(hz))
        assertEquals(PerspectiveEditor.LineColor.GREY, editor().colorOf(v.copy(type = AshiftLine.IRRELEVANT)))
    }

    @Test
    fun linesFoundOnTheTurnedBitmapAreMappedToTheInput() {
        val e = editor(orientation = ImageOrientation.SWAP_XY)
        // the bitmap is 667 x 1000; a vertical line there is horizontal in ashift's input
        val l = e.bitmapLineToInput(AshiftLine(10f, 20f, 10f, 200f, AshiftLine.VERTICAL_SELECTED, 2f, 50f), 667, 1000)
        assertEquals(20f, l.x1, 1e-3f)
        assertEquals(10f, l.y1, 1e-3f)
        assertEquals(200f, l.x2, 1e-3f)
        assertEquals(AshiftLine.HORIZONTAL_SELECTED, l.type)
        assertEquals(50f, l.weight, 0f)
        val irrelevant = e.bitmapLineToInput(AshiftLine(0f, 0f, 1f, 1f, AshiftLine.IRRELEVANT), 667, 1000)
        assertEquals(AshiftLine.IRRELEVANT, irrelevant.type)
        // without a turn only flips apply
        val flipped = editor(orientation = ImageOrientation.FLIP_X)
            .bitmapLineToInput(AshiftLine(10f, 20f, 10f, 200f, AshiftLine.VERTICAL_SELECTED), 1000, 667)
        assertEquals(990f, flipped.x1, 1e-3f)
        assertEquals(AshiftLine.VERTICAL_SELECTED, flipped.type)
    }

    @Test
    fun aRememberedStructureIsReusedForItsMethodAndScaled() {
        val s = PerspectiveStructure(
            PerspectiveEditor.Method.LINES, listOf(AshiftLine.drawn(100f, 50f, 100f, 600f, AshiftLine.VERTICAL_SELECTED)), 500, 333,
        )
        val e = editor(PerspectiveEditor.Method.LINES, structure = s)
        assertEquals(200f, e.lines.single().x1, 1e-3f)
        assertEquals(50f * 667 / 333, e.lines.single().y1, 1e-2f)
        assertEquals(PerspectiveStructure(PerspectiveEditor.Method.LINES, e.lines, w, h), e.structure())
        assertTrue(editor(PerspectiveEditor.Method.AUTO, structure = s).lines.isEmpty())
        // another method drops the structure
        e.selectMethod(PerspectiveEditor.Method.QUAD)
        assertEquals(4, e.lines.size)
        e.selectMethod(PerspectiveEditor.Method.LINES)
        assertTrue(e.lines.isEmpty())
    }

    @Test
    fun theCropAreaFollowsAutomaticCropping() {
        val plain = editor().cropArea()
        assertEquals(listOf(0f, 0f, 1f, 1f), plain.toList())
        val e = PerspectiveEditor(0, w, h, AshiftGeometry.Params(3.5f), 1, PerspectiveEditor.Method.LINES)
        val m = AshiftGeometry.autoCrop(AshiftGeometry.Params(3.5f), 1, w, h)!!
        assertEquals(listOf(m.cl, m.ct, m.cr, m.cb), e.cropArea().toList())
        val turned = PerspectiveEditor(ImageOrientation.SWAP_XY, w, h, AshiftGeometry.Params(3.5f), 1, PerspectiveEditor.Method.LINES)
        assertEquals(listOf(m.ct, m.cl, m.cb, m.cr), turned.cropArea().toList())
    }

    @Test
    fun matrixInverseAndSegmentDistance() {
        val m = AshiftGeometry.homography(AshiftGeometry.Params(5f, 0.2f, -0.1f, 0.03f), w, h)
        val i = PerspectiveEditor.invert(m)
        val p = AshiftGeometry.mulv(i, AshiftGeometry.mulv(m, floatArrayOf(321f, 123f, 1f)))
        assertEquals(321f, p[0] / p[2], 1e-2f)
        assertEquals(123f, p[1] / p[2], 1e-2f)
        assertEquals(5f, PerspectiveEditor.segmentDistance(5f, 5f, 0f, 0f, 10f, 0f), 1e-6f)
        assertEquals(5f, PerspectiveEditor.segmentDistance(13f, 4f, 0f, 0f, 10f, 0f), 1e-6f)
        assertEquals(5f, PerspectiveEditor.segmentDistance(3f, 4f, 0f, 0f, 0f, 0f), 1e-6f)
    }
}
