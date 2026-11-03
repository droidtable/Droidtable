// SPDX-License-Identifier: GPL-3.0-or-later
package darkdroid.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CropViewportTest {
    @Test
    fun landscapeImageFitsTheWidthAndIsCentredVertically() {
        val v = CropViewport(1080f, 2000f, 1500, 1000, 40f)
        assertEquals(1000f, v.width, 1e-3f)
        assertEquals(1000f * 1000 / 1500, v.height, 1e-3f)
        assertEquals(40f, v.left, 1e-3f)
        assertEquals((2000f - v.height) / 2, v.top, 1e-3f)
        assertTrue(v.usable)
    }

    @Test
    fun portraitImageFitsTheHeightAndIsCentredHorizontally() {
        val v = CropViewport(2000f, 1080f, 1000, 1500, 40f)
        assertEquals(1000f, v.height, 1e-3f)
        assertEquals(40f, v.top, 1e-3f)
        assertEquals((2000f - v.width) / 2, v.left, 1e-3f)
    }

    @Test
    fun pixelsAndFractionsRoundTrip() {
        val v = CropViewport(1080f, 2000f, 1500, 1000, 40f)
        assertEquals(0f, v.fractionX(v.left), 1e-6f)
        assertEquals(1f, v.fractionY(v.top + v.height), 1e-6f)
        assertEquals(0.25f, v.fractionX(v.pixelX(0.25f)), 1e-6f)
        assertEquals(0.75f, v.fractionY(v.pixelY(0.75f)), 1e-6f)
        // touches beyond the image give fractions outside 0..1; the editor clamps them
        assertTrue(v.fractionX(0f) < 0f)
    }

    @Test
    fun toleranceIsMeasuredInImageFractions() {
        val v = CropViewport(1080f, 2000f, 1500, 1000, 40f)
        assertEquals(50f / v.width, v.toleranceX(50f), 1e-6f)
        assertEquals(50f / v.height, v.toleranceY(50f), 1e-6f)
    }

    @Test
    fun emptyCanvasOrImageIsNotUsable() {
        assertFalse(CropViewport(0f, 0f, 1500, 1000, 40f).usable)
        assertFalse(CropViewport(1080f, 2000f, 0, 1000, 40f).usable)
    }
}
