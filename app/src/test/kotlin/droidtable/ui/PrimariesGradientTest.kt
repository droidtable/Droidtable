// SPDX-License-Identifier: GPL-3.0-or-later
package droidtable.ui

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PrimariesGradientTest {
    private val pi = Math.PI.toFloat()
    private val twenty = Math.toRadians(20.0).toFloat()

    /** The hard-range stops, unzoomed. */
    private fun hard(primary: Int) = PrimariesGradient.hueStops(primary, -pi, pi, -pi..pi)

    /**
     * Reference stops from darktable's primaries.c math on lcms-built linear Rec2020 / sRGB profiles (a C port run
     * against lcms2 2.x, sRGB-encoded): stop index -> r, g, b.
     */
    @Test
    fun hueStopsMatchDarktable() {
        val tol = 2e-3f
        val red = hard(0)
        assertEquals(20, red.size)
        assertArrayEquals(floatArrayOf(0.4088f, 1.0000f, 0.9771f), red[0].second, tol)
        assertArrayEquals(floatArrayOf(1.0000f, 0.2732f, 0.5001f), red[9].second, tol)
        assertArrayEquals(floatArrayOf(1.0000f, 0.4095f, 0.3285f), red[10].second, tol)
        assertArrayEquals(floatArrayOf(1.0000f, 0.9913f, 0.5338f), red[13].second, tol)
        assertArrayEquals(floatArrayOf(0.9381f, 1.0000f, 0.5292f), hard(1)[7].second, tol)
        assertArrayEquals(floatArrayOf(0.1586f, 0.3772f, 1.0000f), hard(1)[16].second, tol)
        assertArrayEquals(floatArrayOf(1.0000f, 0.3907f, 0.3239f), hard(2)[16].second, tol)
        assertArrayEquals(floatArrayOf(0.5341f, 0.1972f, 1.0000f), hard(2)[10].second, tol)
    }

    @Test
    fun purityStopsMatchDarktable() {
        // green rotated by 0.3 rad at full purity
        val stops = PrimariesGradient.purityStops(1, 0.3f, 1f, 0.01f, 5f, 0.01f..5f)
        assertArrayEquals(floatArrayOf(0f, 1f, 0.7377f), stops.last().second, 2e-3f)
    }

    @Test
    fun softRangeShowsTheHardStopsZoomedLikeBauhaus() {
        // ±20° shows the stops at ±9.47° and ±28.4° interpolated: magenta-pink to orange for red
        val red = PrimariesGradient.hueStops(0, -pi, pi, -twenty..twenty)
        assertEquals(4, red.size) // both ends + the two stops at ±9.47°
        assertEquals(0f, red.first().first, 0f)
        assertEquals(1f, red.last().first, 0f)
        val h = hard(0)
        assertArrayEquals(h[9].second, red[1].second, 0f)
        assertArrayEquals(h[10].second, red[2].second, 0f)
        assertEquals((-pi + 9 / 19f * 2 * pi + twenty) / (2 * twenty), red[1].first, 1e-5f)
        // the ends lie between their neighboring hard stops
        val t = ((-twenty + pi) / (2 * pi) - 8 / 19f) * 19f
        for (c in 0..2) assertEquals(h[8].second[c] + t * (h[9].second[c] - h[8].second[c]), red[0].second[c], 1e-5f)
        // "shift red towards yellow or magenta": positive angles add green, negative ones blue
        assertTrue(red.last().second[1] > red.last().second[2])
        assertTrue(red.first().second[2] > red.first().second[1])
    }

    @Test
    fun zeroWidthRangeGivesAFlatTrack() {
        val flat = PrimariesGradient.hueStops(0, -pi, pi, 0f..0f)
        assertEquals(2, flat.size)
        assertArrayEquals(flat.first().second, flat.last().second, 0f)
    }

    @Test
    fun rotatedPrimaryIsNormalizedAndDesaturated() {
        for (p in 0..2) {
            val full = PrimariesGradient.rotatedPrimary(p, 0.0, 0.0)
            assertEquals(1.0, full.max(), 1e-9)
            assertEquals(0.0, full.min(), 1e-9) // brought to the sRGB hull: Rec2020 primaries are outside it
            assertTrue(PrimariesGradient.rotatedPrimary(p, 0.0, 0.4).min() > 0.0) // the 0.4 offset lifts every channel
        }
    }

    @Test
    fun purityGoesFromWhiteToThePrimaryAndStaysThere() {
        val stops = PrimariesGradient.purityStops(0, 0f, 1f, 0.01f, 5f, 0.01f..5f)
        assertArrayEquals(floatArrayOf(0.99f, 0.99f, 0.99f), stops.first().second, 0.01f)
        val red = stops.last().second
        assertEquals(1f, red[0], 1e-6f)
        assertEquals(0f, red[1], 1e-6f)
        // above 100 % purity the track stays at the primary
        PrimariesGradient.purityStops(0, 0f, 1f, 0.01f, 5f, 1.5f..5f).forEach { assertArrayEquals(red, it.second, 1e-6f) }
    }

    @Test
    fun tintPurityReachesFullColorAtTwentyPercent() {
        val full = PrimariesGradient.purityStops(0, 0f, 1f, 0.01f, 5f, 0.01f..5f).last().second
        val tint = PrimariesGradient.purityStops(0, 0f, 5f, 0f, 0.99f, 0f..0.99f)
        assertArrayEquals(floatArrayOf(1f, 1f, 1f), tint.first().second, 1e-6f)
        // the stop at 5/19 of the range (purity 0.26) is past 20 %: full color
        assertArrayEquals(full, tint[5].second, 1e-6f)
    }
}
