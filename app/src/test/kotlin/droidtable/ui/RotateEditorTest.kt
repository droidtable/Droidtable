// SPDX-License-Identifier: GPL-3.0-or-later
package droidtable.ui

import droidtable.storage.ImageOrientation
import droidtable.ui.RotateEditor.Point
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RotateEditorTest {
    // atan(50 / 800) in degrees: a line 800 px long that drops 50 px
    private val tilt = 3.5763344f

    private fun line(editor: RotateEditor, a: Point, b: Point, w: Float, h: Float) {
        editor.press(a, w, h, 24f)
        editor.drag(b)
        editor.release()
    }

    @Test
    fun aPressStartsALineAndTheDragMovesItsEnd() {
        val e = RotateEditor(0f, 0)
        assertNull(e.start)
        line(e, Point(0.1f, 0.4f), Point(0.9f, 0.5f), 1000f, 500f)
        assertEquals(Point(0.1f, 0.4f), e.start)
        assertEquals(Point(0.9f, 0.5f), e.end)
        // a press near an end dot grabs that end
        e.press(Point(0.101f, 0.401f), 1000f, 500f, 24f)
        e.drag(Point(0.2f, 0.3f))
        e.release()
        assertEquals(Point(0.2f, 0.3f), e.start)
        assertEquals(Point(0.9f, 0.5f), e.end)
        e.press(Point(0.89f, 0.5f), 1000f, 500f, 24f)
        e.drag(Point(0.8f, 0.6f))
        e.release()
        assertEquals(Point(0.8f, 0.6f), e.end)
        // a press away from both ends starts a new line
        line(e, Point(0.5f, 0.5f), Point(0.6f, 0.5f), 1000f, 500f)
        assertEquals(Point(0.5f, 0.5f), e.start)
        assertEquals(Point(0.6f, 0.5f), e.end)
    }

    @Test
    fun pointsStayInsideTheImage() {
        val e = RotateEditor(0f, 0)
        line(e, Point(-0.5f, 0.2f), Point(1.5f, 2f), 1000f, 500f)
        assertEquals(Point(0f, 0.2f), e.start)
        assertEquals(Point(1f, 1f), e.end)
    }

    @Test
    fun aShortLineOrNoLineGivesNoRotation() {
        val e = RotateEditor(2f, 0)
        assertNull(e.result(1000f, 500f))
        assertEquals(0f, e.lengthPx(1000f, 500f), 0f)
        line(e, Point(0.5f, 0.5f), Point(0.52f, 0.5f), 1000f, 500f) // 20 px
        assertEquals(20f, e.lengthPx(1000f, 500f), 1e-3f)
        assertNull(e.result(1000f, 500f))
        assertEquals(30f, e.lengthPx(1500f, 500f), 1e-3f)
        assertTrue(e.result(1500f, 500f) != null)
    }

    @Test
    fun aLineDroppingToTheRightTurnsTheImageCounterClockwise() {
        val e = RotateEditor(7f, 0) // the editor's image is level, so the old rotation does not count
        line(e, Point(0.1f, 0.4f), Point(0.9f, 0.5f), 1000f, 500f)
        assertEquals(tilt, e.result(1000f, 500f)!!, 1e-4f)
        // drawn the other way round it is the same line
        val back = RotateEditor(7f, 0)
        line(back, Point(0.9f, 0.5f), Point(0.1f, 0.4f), 1000f, 500f)
        assertEquals(tilt, back.result(1000f, 500f)!!, 1e-4f)
        // on screen the preview turns counter-clockwise, which Compose's rotate calls negative
        assertEquals(-tilt, e.previewRotation(1000f, 500f), 1e-4f)
    }

    @Test
    fun aNearlyVerticalLineIsMadeVertical() {
        val e = RotateEditor(0f, 0)
        line(e, Point(0.5f, 0.1f), Point(0.55f, 0.9f), 1000f, 1000f) // 50 px right over 800 px down
        assertEquals(-tilt, e.result(1000f, 1000f)!!, 1e-4f)
    }

    @Test
    fun aQuarterTurnKeepsTheDirection() {
        val e = RotateEditor(0f, ImageOrientation.SWAP_XY or ImageOrientation.FLIP_X)
        line(e, Point(0.1f, 0.4f), Point(0.9f, 0.5f), 1000f, 500f)
        assertEquals(tilt, e.result(1000f, 500f)!!, 1e-4f)
        assertEquals(-tilt, e.previewRotation(1000f, 500f), 1e-4f)
    }

    @Test
    fun aMirrorReversesTheDirection() {
        val e = RotateEditor(0f, ImageOrientation.FLIP_X)
        line(e, Point(0.1f, 0.4f), Point(0.9f, 0.5f), 1000f, 500f)
        assertEquals(-tilt, e.result(1000f, 500f)!!, 1e-4f)
        // the screen still turns counter-clockwise to level the drawn line
        assertEquals(-tilt, e.previewRotation(1000f, 500f), 1e-4f)
    }

    @Test
    fun thePreviewWithoutALineShowsTheCurrentRotation() {
        val e = RotateEditor(2f, 0)
        assertFalse(e.rotatedPreview)
        e.togglePreview()
        assertTrue(e.rotatedPreview)
        assertEquals(-2f, e.previewRotation(1000f, 500f), 0f)
        e.togglePreview()
        assertFalse(e.rotatedPreview)
    }

    @Test
    fun aLevelLineDrawnInThePreviewKeepsTheRotation() {
        val e = RotateEditor(2f, 0)
        e.togglePreview()
        line(e, Point(0.2f, 0.5f), Point(0.8f, 0.5f), 1000f, 1000f)
        // the display was turned by the old rotation, so a level line on it is already straight
        assertEquals(2f, e.result(1000f, 1000f)!!, 1e-4f)
        assertEquals(-2f, e.displayTurn(1000f, 1000f), 1e-4f)
    }

    @Test
    fun thePreviewTurnStaysFrozenWhileTheFingerIsDown() {
        val e = RotateEditor(2f, 0)
        e.togglePreview()
        e.press(Point(0.1f, 0.4f), 1000f, 1000f, 24f)
        e.drag(Point(0.9f, 0.6f))
        assertEquals(-2f, e.displayTurn(1000f, 1000f), 0f)
        // the dragged end is shown under the finger
        val shown = e.shown(e.end!!, 1000f, 1000f)
        assertEquals(0.9f, shown.x, 1e-5f)
        assertEquals(0.6f, shown.y, 1e-5f)
        e.release()
        // released, the image turns until the line is level
        val r = e.result(1000f, 1000f)!!
        assertEquals(-r, e.displayTurn(1000f, 1000f), 1e-5f)
        val a = e.shown(e.start!!, 1000f, 1000f)
        val b = e.shown(e.end!!, 1000f, 1000f)
        assertEquals(a.y, b.y, 1e-5f)
    }

    @Test
    fun aDotShownInThePreviewCanBeDragged() {
        val e = RotateEditor(0f, 0)
        line(e, Point(0.1f, 0.45f), Point(0.9f, 0.5f), 1000f, 1000f)
        val start = e.start
        e.togglePreview()
        val a = e.shown(e.start!!, 1000f, 1000f)
        val b = e.shown(e.end!!, 1000f, 1000f)
        assertEquals(a.y, b.y, 1e-5f) // the preview shows the line level
        e.press(b, 1000f, 1000f, 24f)
        e.drag(Point(b.x, b.y + 0.05f)) // 50 px down on screen
        e.release()
        assertEquals(start, e.start)
        val length = (b.x - a.x) * 1000f
        val expected = tilt + Math.toDegrees(kotlin.math.atan2(50.0, length.toDouble())).toFloat()
        assertEquals(expected, e.result(1000f, 1000f)!!, 1e-3f)
    }

    @Test
    fun viewAShowsTheLineWhereItWasDrawn() {
        val e = RotateEditor(5f, 0)
        line(e, Point(0.1f, 0.4f), Point(0.9f, 0.5f), 1000f, 500f)
        assertEquals(0f, e.displayTurn(1000f, 500f), 0f)
        assertEquals(Point(0.9f, 0.5f), e.shown(e.end!!, 1000f, 500f))
    }

    @Test
    fun zoomingTheDisplayKeepsTheRotationAndOnlyGrowsTheLine() {
        val e = RotateEditor(3f, 0)
        line(e, Point(0.1f, 0.4f), Point(0.9f, 0.5f), 1000f, 500f)
        val fit = e.result(1000f, 500f)!!
        // the same line on a 2x zoomed display: the angle is scale-invariant, only the on-screen length doubles
        assertEquals(2f * e.lengthPx(1000f, 500f), e.lengthPx(2000f, 1000f), 1e-3f)
        assertEquals(fit, e.result(2000f, 1000f)!!, 1e-4f)
        assertEquals(e.previewRotation(1000f, 500f), e.previewRotation(2000f, 1000f), 1e-4f)
        // and a mirrored orientation stays scale-invariant too
        val m = RotateEditor(3f, ImageOrientation.FLIP_X)
        line(m, Point(0.1f, 0.4f), Point(0.9f, 0.5f), 1000f, 500f)
        assertEquals(m.result(1000f, 500f)!!, m.result(2000f, 1000f)!!, 1e-4f)
    }
}