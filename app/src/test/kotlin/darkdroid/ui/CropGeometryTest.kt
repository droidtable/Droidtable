// SPDX-License-Identifier: GPL-3.0-or-later
package darkdroid.ui

import darkdroid.storage.OrientationAction
import darkdroid.ui.CropGeometry.Edge
import darkdroid.ui.CropGeometry.GRAB_ALL
import darkdroid.ui.CropGeometry.GRAB_BOTTOM
import darkdroid.ui.CropGeometry.GRAB_LEFT
import darkdroid.ui.CropGeometry.GRAB_NONE
import darkdroid.ui.CropGeometry.GRAB_RIGHT
import darkdroid.ui.CropGeometry.GRAB_TOP
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CropGeometryTest {
    private val eps = 1e-5f

    private fun assertBox(expected: CropBox, actual: CropBox) {
        assertEquals("x", expected.x, actual.x, eps)
        assertEquals("y", expected.y, actual.y, eps)
        assertEquals("w", expected.w, actual.w, eps)
        assertEquals("h", expected.h, actual.h, eps)
    }

    private fun pixelAspect(box: CropBox, frame: Double) = box.w * frame / box.h

    @Test
    fun aspectMatchesCropRatioGet() {
        assertEquals(-1.0, CropGeometry.aspect(0, 0, 1.5), 1e-9)
        assertEquals(1.5, CropGeometry.aspect(3, 2, 1.5), 1e-9)
        assertEquals(1.5, CropGeometry.aspect(2, 3, 1.5), 1e-9)
        assertEquals(2.0 / 3, CropGeometry.aspect(-3, 2, 1.5), 1e-9)
        assertEquals(1.5, CropGeometry.aspect(1, 0, 1.5), 1e-9)
        assertEquals(1 / 1.5, CropGeometry.aspect(-1, 0, 1.5), 1e-9)
        // a portrait frame: the regular original ratio is its inverse, applyAspect turns it back
        assertEquals(1 / 0.75, CropGeometry.aspect(1, 0, 0.75), 1e-9)
        assertEquals(0.75, CropGeometry.aspect(-1, 0, 0.75), 1e-9)
    }

    @Test
    fun presetListLabelsAndIndex() {
        assertEquals(22, CropGeometry.ASPECTS.size)
        assertEquals("freehand", CropGeometry.ASPECTS[CropGeometry.FREEHAND].label)
        assertEquals("original image", CropGeometry.ASPECTS[CropGeometry.ORIGINAL].label)
        assertEquals("3:2, 4x6, 35mm  1.50", CropGeometry.ASPECTS[11].label)
        assertEquals(11, CropGeometry.aspectIndex(3, 2))
        assertEquals(11, CropGeometry.aspectIndex(2, 3))
        assertEquals(11, CropGeometry.aspectIndex(-3, 2))
        assertEquals(CropGeometry.ORIGINAL, CropGeometry.aspectIndex(-1, -1))
        assertEquals(CropGeometry.ORIGINAL, CropGeometry.aspectIndex(-1, 0))
        assertEquals(CropGeometry.FREEHAND, CropGeometry.aspectIndex(0, 0))
        assertEquals(-1, CropGeometry.aspectIndex(7, 13))
    }

    @Test
    fun horizontalGrabFitsSquareIntoLandscapeFrame() {
        val box = CropGeometry.applyAspect(CropBox.FULL, GRAB_LEFT or GRAB_RIGHT, 1, 1, 1.5)
        // crop.c's clamp moves a GRAB_LEFT box right by the width it lost, so the square ends at the right border
        assertBox(CropBox(1f / 3, 0f, 2f / 3, 1f), box)
        assertEquals(1.0, pixelAspect(box, 1.5), 1e-5)
    }

    @Test
    fun cornerGrabAveragesTargetsAndKeepsRatio() {
        val box = CropGeometry.applyAspect(CropBox(0f, 0f, 0.5f, 0.5f), GRAB_BOTTOM or GRAB_RIGHT, 1, 1, 1.5)
        assertBox(CropBox(0f, 0f, 0.41666667f, 0.625f), box)
        assertEquals(1.0, pixelAspect(box, 1.5), 1e-5)
        val topLeft = CropGeometry.applyAspect(CropBox(0.4f, 0.4f, 0.5f, 0.5f), GRAB_TOP or GRAB_LEFT, 1, 1, 1.5)
        assertEquals(0.9f, topLeft.right, eps)
        assertEquals(0.9f, topLeft.bottom, eps)
        assertEquals(1.0, pixelAspect(topLeft, 1.5), 1e-5)
    }

    @Test
    fun portraitToggleAndPortraitFrame() {
        val portrait = CropGeometry.applyAspect(CropBox.FULL, GRAB_TOP or GRAB_BOTTOM, -3, 2, 1.5)
        assertEquals(2.0 / 3, pixelAspect(portrait, 1.5), 1e-5)
        assertEquals(1f, portrait.h, eps)
        // a 3:2 ratio on a portrait 2:3 frame keeps the long side vertical: the full frame already fits
        assertBox(CropBox.FULL, CropGeometry.applyAspect(CropBox.FULL, GRAB_LEFT or GRAB_RIGHT, 3, 2, 2.0 / 3))
    }

    @Test
    fun freehandLeavesTheBoxAlone() {
        val box = CropBox(0.1f, 0.2f, 0.3f, 0.4f)
        assertBox(box, CropGeometry.applyAspect(box, GRAB_RIGHT, 0, 0, 1.5))
    }

    @Test
    fun grabRegions() {
        val box = CropBox(0.2f, 0.2f, 0.6f, 0.6f)
        assertEquals(GRAB_ALL, CropGeometry.grabAt(box, 0.5f, 0.5f, 0.05f, 0.05f))
        assertEquals(GRAB_LEFT, CropGeometry.grabAt(box, 0.21f, 0.5f, 0.05f, 0.05f))
        assertEquals(GRAB_LEFT or GRAB_TOP, CropGeometry.grabAt(box, 0.17f, 0.17f, 0.05f, 0.05f))
        assertEquals(GRAB_RIGHT or GRAB_BOTTOM, CropGeometry.grabAt(box, 0.82f, 0.82f, 0.05f, 0.05f))
        assertEquals(GRAB_NONE, CropGeometry.grabAt(box, 0.9f, 0.5f, 0.05f, 0.05f))
        // a tiny box still leaves its middle for moving
        val tiny = CropBox(0.5f, 0.5f, 0.03f, 0.03f)
        assertEquals(GRAB_ALL, CropGeometry.grabAt(tiny, 0.515f, 0.515f, 0.05f, 0.05f))
    }

    @Test
    fun draggingMovesAndResizesWithinLimits() {
        val box = CropBox(0.2f, 0.2f, 0.6f, 0.6f)
        val move = CropGeometry.startDrag(box, GRAB_ALL, 0.5f, 0.5f)
        assertBox(CropBox(0.4f, 0.2f, 0.6f, 0.6f), CropGeometry.dragTo(box, move, 0.5f, 0.5f, 0.9f, 0.5f, 0, 0, 1.5))
        val left = CropGeometry.startDrag(box, GRAB_LEFT, 0.2f, 0.5f)
        assertBox(CropBox(0.79f, 0.2f, 0.01f, 0.6f), CropGeometry.dragTo(box, left, 0.2f, 0.5f, 0.95f, 0.5f, 0, 0, 1.5))
        val right = CropGeometry.startDrag(box, GRAB_RIGHT, 0.8f, 0.5f)
        assertBox(CropBox(0.2f, 0.2f, 0.3f, 0.6f), CropGeometry.dragTo(box, right, 0.8f, 0.5f, 0.5f, 0.5f, 0, 0, 1.5))
        assertBox(CropBox(0.2f, 0.2f, 0.8f, 0.6f), CropGeometry.dragTo(box, right, 0.8f, 0.5f, 1.3f, 0.5f, 0, 0, 1.5))
        val fixed = CropGeometry.dragTo(box, right, 0.8f, 0.5f, 0.6f, 0.5f, 1, 1, 1.5)
        assertEquals(1.0, pixelAspect(fixed, 1.5), 1e-5)
    }

    @Test
    fun marginsAndSliders() {
        val box = CropBox(0.1f, 0.2f, 0.6f, 0.7f)
        assertEquals(0.1f, CropGeometry.margin(box, Edge.LEFT), eps)
        assertEquals(0.2f, CropGeometry.margin(box, Edge.TOP), eps)
        assertEquals(0.3f, CropGeometry.margin(box, Edge.RIGHT), eps)
        assertEquals(0.1f, CropGeometry.margin(box, Edge.BOTTOM), eps)
        assertBox(CropBox(0f, 0f, 0.75f, 1f), CropGeometry.setMargin(CropBox.FULL, Edge.RIGHT, 0.25f, 0, 0, 1.5))
        assertBox(CropBox(0.99f, 0f, 0.01f, 1f), CropGeometry.setMargin(CropBox.FULL, Edge.LEFT, 0.995f, 0, 0, 1.5))
        val square = CropGeometry.setMargin(CropBox.FULL, Edge.BOTTOM, 0.2f, 1, 1, 1.5)
        assertEquals(1.0, pixelAspect(square, 1.5), 1e-5)
    }

    @Test
    fun paramsAreClampedLikeCommitBox() {
        assertArrayEquals(floatArrayOf(0f, 0.99f, 1f, 0.996f),
            CropGeometry.toParams(CropBox(-0.1f, 0.995f, 1.2f, 0.001f)), eps)
        val box = CropBox.fromParams(0.1f, 0.2f, 0.7f, 0.9f)
        assertBox(CropBox(0.1f, 0.2f, 0.6f, 0.7f), box)
        assertArrayEquals(floatArrayOf(0.1f, 0.2f, 0.7f, 0.9f), CropGeometry.toParams(box), eps)
    }

    @Test
    fun orientationTransformsFollowCropHandleFlip() {
        val p = floatArrayOf(0.1f, 0.2f, 0.7f, 0.9f)
        assertArrayEquals(floatArrayOf(0.3f, 0.2f, 0.9f, 0.9f), CropGeometry.transform(p, OrientationAction.FLIP_HORIZONTALLY), eps)
        assertArrayEquals(floatArrayOf(0.1f, 0.1f, 0.7f, 0.8f), CropGeometry.transform(p, OrientationAction.FLIP_VERTICALLY), eps)
        val cw = CropGeometry.transform(p, OrientationAction.ROTATE_CW)!!
        assertArrayEquals(floatArrayOf(0.1f, 0.1f, 0.8f, 0.7f), cw, eps)
        assertArrayEquals(p, CropGeometry.transform(cw, OrientationAction.ROTATE_CCW), eps)
        assertNull(CropGeometry.transform(floatArrayOf(0f, 0f, 1f, 1f), OrientationAction.ROTATE_CW))
    }

    @Test
    fun frameAspectFromACroppedRender() {
        assertEquals(4.0, CropGeometry.frameAspect(1000, 500, CropBox(0f, 0f, 0.5f, 1f))!!, 1e-9)
        assertEquals(1.5, CropGeometry.frameAspect(1500, 1000, CropBox.FULL)!!, 1e-9)
        assertNull(CropGeometry.frameAspect(0, 10, CropBox.FULL))
    }
}
