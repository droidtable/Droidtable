// SPDX-License-Identifier: GPL-3.0-or-later
package droidtable.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class EditorZoomTest {
    @Test
    fun turningIsClockwiseOnScreenLikeComposesRotate() {
        val (x, y) = EditorZoom.turn(110f, 100f, 100f, 100f, 90f)
        assertEquals(100f, x, 1e-4f)
        assertEquals(110f, y, 1e-4f)
        val (bx, by) = EditorZoom.turn(x, y, 100f, 100f, -90f)
        assertEquals(110f, bx, 1e-4f)
        assertEquals(100f, by, 1e-4f)
    }

    @Test
    fun anUnturnedPhotoRequestsTheVisibleRectangleAtTheScreensResolution() {
        // a 1024 px wide photo drawn 4096 px wide from -1024, -500 in a 1000 x 800 canvas: 4 screen px per photo px
        val r = EditorZoom.rotatedRequest(1000f, 800f, -1024f, -500f, 4096f, 2730f, 0f, 1024, Float.POSITIVE_INFINITY)!!
        assertEquals(0.25f, r.x0, 1e-4f)
        assertEquals((1000f + 1024f) / 4096f, r.x1, 1e-4f)
        assertEquals(500f / 2730f, r.y0, 1e-4f)
        assertEquals(1000, r.width)
        // capped at the photo's 1:1 width of 2048: half the screen's
        assertEquals(500, EditorZoom.rotatedRequest(1000f, 800f, -1024f, -500f, 4096f, 2730f, 0f, 1024, 2048f)!!.width)
        // not magnified enough: none
        assertNull(EditorZoom.rotatedRequest(1000f, 800f, 0f, 0f, 1000f, 667f, 0f, 1024, Float.POSITIVE_INFINITY))
    }

    @Test
    fun aTurnedPhotoRequestsTheBoundingBoxOfWhatTheViewShows() {
        // a photo 4000 x 4000 drawn about the canvas center (500, 500), turned 45 degrees: the view's corners lie
        // 707 px from the center, inside the photo; their box is wider than the unturned rectangle
        val plain = EditorZoom.rotatedRequest(1000f, 1000f, -1500f, -1500f, 4000f, 4000f, 0f, 1000, Float.POSITIVE_INFINITY)!!
        val turned = EditorZoom.rotatedRequest(1000f, 1000f, -1500f, -1500f, 4000f, 4000f, 45f, 1000, Float.POSITIVE_INFINITY)!!
        assertEquals(0.375f, plain.x0, 1e-4f)
        assertEquals(0.625f, plain.x1, 1e-4f)
        assertEquals(0.5f - 707.1f / 4000f, turned.x0, 2e-3f)
        assertEquals(0.5f + 707.1f / 4000f, turned.x1, 2e-3f)
        assertEquals(turned.x0, turned.y0, 2e-3f)
    }

    @Test
    fun aQuadsMagnificationIsTheSquareRootOfTheAreaRatio() {
        // a 100 x 50 photo shown as a 300 x 150 rectangle: 3 screen px per photo px
        assertEquals(3f, EditorZoom.quadMagnification(floatArrayOf(0f, 0f, 300f, 0f, 300f, 150f, 0f, 150f), 100, 50), 1e-4f)
        assertEquals(0f, EditorZoom.quadMagnification(FloatArray(6), 100, 50), 0f)
        val fit = EditorZoom.photoFit(3f, 100, 50)
        assertEquals(300f, fit.width, 0f)
        assertEquals(150f, fit.height, 0f)
        // its 1:1 of a 6000 px image is scale 20, the limit 1600 % of it
        assertEquals(20f, ViewTransform.oneToOneScale(6000f, fit)!!, 1e-4f)
        assertNotNull(ViewTransform.percent(1f, 6000f, fit))
    }
}
