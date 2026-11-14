// SPDX-License-Identifier: GPL-3.0-or-later
package darkdroid.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ScopesTest {
    private fun rgb(r: Int, g: Int, b: Int) = (0xff shl 24) or (r shl 16) or (g shl 8) or b
    private fun red(p: Int) = (p shr 16) and 0xff
    private fun green(p: Int) = (p shr 8) and 0xff
    private fun blue(p: Int) = p and 0xff

    @Test
    fun scopeModesCycleThroughAllFour() {
        assertEquals(ScopeMode.WAVEFORM, ScopeMode.HISTOGRAM.next())
        assertEquals(ScopeMode.VECTORSCOPE, ScopeMode.WAVEFORM.next())
        assertEquals(ScopeMode.VECTORSCOPE_RYB, ScopeMode.VECTORSCOPE.next())
        assertEquals(ScopeMode.HISTOGRAM, ScopeMode.VECTORSCOPE_RYB.next())
    }

    @Test
    fun panelsStartOnTheHistogramAndCycleTheScope() {
        val panels = DarkroomPanels()
        assertEquals(ScopeMode.HISTOGRAM, panels.scope)
        val next = panels.nextScope()
        assertEquals(ScopeMode.WAVEFORM, next.scope)
        assertEquals(panels.histogram, next.histogram)
        assertEquals(panels.modules, next.modules)
    }

    @Test
    fun scopePanelIsTallerOnAPhoneThanSideBySide() {
        // darktable's desktop default graphheight is 180 (range 100..300); the app uses 150 dp on phones, 120 dp
        // in the side-by-side darkroom of large screens
        assertEquals(150, scopePanelHeightDp(sideBySide = false))
        assertEquals(120, scopePanelHeightDp(sideBySide = true))
    }

    @Test
    fun waveformPutsEachColumnsValuesAtTheirLevel() {
        // 2 x 2: left column black and white, right column pure red twice
        val w = Waveform.of(intArrayOf(rgb(0, 0, 0), rgb(255, 0, 0), rgb(255, 255, 255), rgb(255, 0, 0)), 2, 2)
        assertEquals(2, w.width)
        assertEquals(Waveform.LEVELS, w.height)
        // value 255 is the top row, value 0 the bottom row; one pixel against a peak of 2 is log(2)/log(3) of 255
        val one = Math.round(255 * Math.log(2.0) / Math.log(3.0)).toInt()
        assertEquals(rgb(one, one, one), w[0, 0])
        assertEquals(rgb(one, one, one), w[0, 255])
        assertEquals(rgb(255, 0, 0), w[1, 0]) // two red pixels: the peak
        assertEquals(rgb(0, 255, 255), w[1, 255]) // their green and blue are 0
        assertEquals(rgb(0, 0, 0), w[0, 128])
    }

    @Test
    fun waveformGroupsWideImagesIntoAtMost512Columns() {
        val width = 1024
        val pixels = IntArray(width) { if (it < width / 2) rgb(0, 0, 0) else rgb(255, 255, 255) }
        val w = Waveform.of(pixels, width, 1)
        assertEquals(Waveform.MAX_COLUMNS, w.width)
        assertEquals(255, red(w[255, 255]))
        assertEquals(0, red(w[255, 0]))
        assertEquals(255, red(w[256, 0]))
    }

    @Test
    fun vectorscopeMatchesCieluvForSrgbPrimaries() {
        // reference values: CIELUV of sRGB primaries under D65
        val (ur, vr) = Vectorscope.uv(255, 0, 0)
        assertEquals(175.0f, ur, 0.5f)
        assertEquals(37.8f, vr, 0.5f)
        val (ug, vg) = Vectorscope.uv(0, 255, 0)
        assertEquals(-83.1f, ug, 0.5f)
        assertEquals(107.4f, vg, 0.5f)
        val (un, vn) = Vectorscope.uv(128, 128, 128)
        assertEquals(0f, un, 0.05f)
        assertEquals(0f, vn, 0.05f)
        assertEquals(0f to 0f, Vectorscope.uv(0, 0, 0))
    }

    @Test
    fun neutralPixelsLandInTheCentreWithTheMinimumRange() {
        val result = Vectorscope.of(IntArray(10) { rgb(90, 90, 90) })
        assertEquals(Vectorscope.MIN_RANGE, result.range, 0f)
        val p = result.image.argb[Vectorscope.bin(0f, 0f, result.range)]
        assertEquals(255, red(p))
        assertEquals(255, green(p))
        assertEquals(255, blue(p))
    }

    @Test
    fun saturatedRedSitsRightAndSetsTheRange() {
        val result = Vectorscope.of(intArrayOf(rgb(255, 0, 0), rgb(128, 128, 128)))
        val (u, _) = Vectorscope.uv(255, 0, 0)
        assertEquals(u, result.range, 1e-3f)
        // red is at the right edge, slightly above the centre line, coloured red
        val bin = Vectorscope.bin(u, Vectorscope.uv(255, 0, 0).second, result.range)
        assertEquals(Vectorscope.SIZE - 1, bin % Vectorscope.SIZE)
        assertTrue(bin / Vectorscope.SIZE < Vectorscope.SIZE / 2)
        val p = result.image.argb[bin]
        assertEquals(255, red(p))
        assertEquals(0, green(p))
        assertEquals(0, blue(p))
    }

    @Test
    fun emptyImagesGiveBlackScopes() {
        val scopes = Scopes.of(IntArray(0), 0, 0)
        assertTrue(scopes.waveform.argb.all { it == rgb(0, 0, 0) })
        assertTrue(scopes.vectorscope.argb.all { it == rgb(0, 0, 0) })
        assertEquals(0, scopes.histogram.peak)
    }

    @Test
    fun theRybVectorscopePaintsTheWheelAndLightsThePixelsBins() {
        val empty = Scopes.of(IntArray(0), 0, 0).vectorscopeRyb
        assertEquals(VectorscopeRyb.SIZE, empty.width)
        // outside the wheel the corners stay black
        assertEquals(0xff000000.toInt(), empty[VectorscopeRyb.SIZE - 1, VectorscopeRyb.SIZE - 1])
        // a pure red image lights its bin at RYB red (angle ~0, the right edge) at full brightness
        val red = IntArray(16) { rgb(255, 0, 0) }
        val scope = Scopes.of(red, 4, 4).vectorscopeRyb
        val half = (VectorscopeRyb.SIZE - 1) / 2.0
        var best = 0
        var bestDeg = 0.0
        for (row in 0 until VectorscopeRyb.SIZE) for (col in 0 until VectorscopeRyb.SIZE) {
            val p = scope[col, row]
            if (red(p) > best) {
                best = red(p)
                bestDeg = kotlin.math.abs(kotlin.math.atan2(half - row, col - half)) * 180.0 / kotlin.math.PI
            }
        }
        assertTrue("red bin is bright, got $best", best > 100)
        assertTrue("red bin is at angle 0 (RYB red), got $bestDeg deg", bestDeg < 10.0)
        // the wheel background is painted even where there are no pixels (a dim hue, not black)
        val somewhere = scope[VectorscopeRyb.SIZE / 2, VectorscopeRyb.SIZE / 2 + 40]
        assertTrue("wheel background is painted", red(somewhere) + green(somewhere) + blue(somewhere) > 10)
    }
}
