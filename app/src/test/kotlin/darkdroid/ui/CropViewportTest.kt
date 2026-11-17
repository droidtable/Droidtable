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

    @Test
    fun zoomScalesAboutTheCanvasCentreAndPans() {
        val fit = CropViewport(1080f, 2000f, 1500, 1000, 40f)
        val z = CropViewport(1080f, 2000f, 1500, 1000, 40f, scale = 2f, offsetX = 10f, offsetY = -20f)
        assertEquals(fit.width * 2f, z.width, 1e-3f)
        assertEquals(fit.height * 2f, z.height, 1e-3f)
        // same image fraction maps to the same point scaled about the canvas centre, plus the offset
        assertEquals(fit.pixelX(0.25f) * 2f - 1080f / 2 + 10f, z.pixelX(0.25f), 1e-3f)
        assertEquals(fit.pixelY(0.75f) * 2f - 2000f / 2 - 20f, z.pixelY(0.75f), 1e-3f)
        // and back
        assertEquals(0.25f, z.fractionX(z.pixelX(0.25f)), 1e-6f)
        assertTrue(z.usable)
    }

    @Test
    fun zoomedToleranceShrinksWithTheOnScreenSize() {
        val fit = CropViewport(1080f, 2000f, 1500, 1000, 40f)
        val z = CropViewport(1080f, 2000f, 1500, 1000, 40f, scale = 4f)
        assertEquals(50f / z.width, z.toleranceX(50f), 1e-6f)
        assertTrue(z.toleranceX(50f) < fit.toleranceX(50f))
    }

    @Test
    fun defaultZoomIsThePlainFit() {
        val a = CropViewport(1080f, 2000f, 1500, 1000, 40f)
        val b = CropViewport(1080f, 2000f, 1500, 1000, 40f, scale = 1f, offsetX = 0f, offsetY = 0f)
        assertEquals(a.width, b.width, 0f)
        assertEquals(a.height, b.height, 0f)
        assertEquals(a.left, b.left, 0f)
        assertEquals(a.top, b.top, 0f)
    }
}
