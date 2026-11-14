// SPDX-License-Identifier: GPL-3.0-or-later
package darkdroid.ui

import darkdroid.storage.ColorHarmonizerMath
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ColorHarmonizerGeometryTest {

    @Test
    fun theGossettTableMapsRgbHuesToTheRybWheel() {
        // color_ryb.h control points: 1/6 (green) maps to 1/3 (RYB cyan-green), etc.
        assertEquals(0f, ColorHarmonizerMath.rgbHueToRyb(0f), 1e-6f)
        assertEquals(1f / 3f, ColorHarmonizerMath.rgbHueToRyb(1f / 6f), 1e-6f)
        assertEquals(0.472217f, ColorHarmonizerMath.rgbHueToRyb(2f / 6f), 1e-6f)
        assertEquals(5f / 6f, ColorHarmonizerMath.rgbHueToRyb(5f / 6f), 1e-6f)
        assertEquals(0f, ColorHarmonizerMath.rgbHueToRyb(1f), 1e-6f) // wraps
    }

    @Test
    fun theUcsRybLutsRoundTrip() {
        // linear sRGB red maps to RYB 0 on the wheel (UCS fraction 0 is not red: the module stores (h+pi)/2pi)
        assertTrue(ColorHarmonizerMath.ucsToRyb(ColorHarmonizerMath.linearRgbToUcsHue(1f, 0f, 0f)) < 0.02f)
        // the 720-entry tables invert each other to within one LUT step
        var i = 0
        while (i < 720) {
            val ucs = i / 720f
            val back = ColorHarmonizerMath.rybToUcs(ColorHarmonizerMath.ucsToRyb(ucs))
            val d = kotlin.math.abs(back - ucs)
            assertTrue("ucs=$ucs back=$back", minOf(d, 1f - d) < 2f / 720f)
            i += 7
        }
    }

    @Test
    fun theSectorTableGivesEachRuleItsNodeCount() {
        // color_harmony.h: monochromatic 1, analogous 3, analogous complementary 4, complementary 2,
        // split complementary 3, dyad 2, triad 3, tetrad 4, square 4; custom is handled separately
        assertEquals(listOf(1, 3, 4, 2, 3, 2, 3, 4, 4), (0..8).map { ColorHarmonizerMath.nodeCount(it) })
        assertEquals(0, ColorHarmonizerMath.nodeCount(ColorHarmonizerMath.RULE_CUSTOM))
        // complementary with no rotation: the anchor and its opposite
        val angles = ColorHarmonizerMath.sectorAngles(4, 0)
        assertEquals(2, angles.size)
        assertEquals(0f, angles[0], 1e-6f)
        assertEquals(0.5f, angles[1], 1e-6f)
        // rotation shifts all nodes and wraps into [0,1)
        val rotated = ColorHarmonizerMath.sectorAngles(4, 90)
        assertEquals(0.25f, rotated[0], 1e-6f)
        assertTrue(rotated.all { it in 0f..<1f })
    }

    @Test
    fun harmonyNodesFollowTheRuleAroundTheAnchor() {
        // complementary rule (3) with anchor at RYB 0: nodes are the anchor and its opposite, in UCS
        val nodes = ColorHarmonizerMath.harmonyNodes(3, ColorHarmonizerMath.rybToUcs(0f))
        assertEquals(2, nodes.size)
        assertEquals(ColorHarmonizerMath.rybToUcs(0f), nodes[0], 1e-4f)
        assertEquals(ColorHarmonizerMath.rybToUcs(0.5f), nodes[1], 1e-4f)
        // custom rule takes the first n custom hues
        val custom = ColorHarmonizerMath.harmonyNodes(ColorHarmonizerMath.RULE_CUSTOM, 0f, floatArrayOf(0.1f, 0.2f, 0.3f, 0.4f), 3)
        assertEquals(floatArrayOf(0.1f, 0.2f, 0.3f).toList(), custom.toList())
    }

    @Test
    fun hueAndSaturationTracksAreGradientsInsideTheVisibleRange() {
        val visible = 0f..360f
        val hue = ColorHarmonizerGeometry.hueStops(0f, 360f, visible)
        assertEquals(ColorHarmonizerGeometry.STOPS, hue.size)
        assertTrue(hue.all { it.first in 0f..1f && it.second.all { c -> c in 0f..1f } })
        // a hue slider's track is the RYB rainbow: red at the left end
        val red = ColorHarmonizerMath.hueToSrgb(ColorHarmonizerMath.rybToUcs(0f))
        hue.first().second.forEachIndexed { c, v -> assertEquals(red[c], v, 0.02f) }
        // saturation track: gray at the left end, vivid node color at the middle (value 1.0 = 50 %)
        val sat = ColorHarmonizerGeometry.satStops(0.3f, 0f, 2f, 0f..2f)
        assertEquals(ColorHarmonizerGeometry.STOPS, sat.size)
        val gray = sat.first().second
        assertTrue("left end is gray", gray[0] in 0.5f..0.7f && kotlin.math.abs(gray[0] - gray[1]) < 0.05f && kotlin.math.abs(gray[1] - gray[2]) < 0.05f)
        val mid = sat[ColorHarmonizerGeometry.STOPS / 2].second
        assertTrue("middle is colorful", kotlin.math.abs(mid[0] - mid[1]) + kotlin.math.abs(mid[1] - mid[2]) > 0.1f)
    }

    @Test
    fun guideAnglesAreRybDegreesOnTheWheel() {
        val angles = ColorHarmonizerGeometry.guideAngles(6, 0f, emptyList(), 4) // triad, anchor at RYB 0
        assertEquals(3, angles.size)
        assertEquals(0f, angles[0], 1f)
        assertEquals(120f, angles[1], 2f)
        assertEquals(240f, angles[2], 2f)
        val custom = ColorHarmonizerGeometry.guideAngles(ColorHarmonizerMath.RULE_CUSTOM, 0f, listOf(10f, 200f, 300f, 0f), 3)
        assertEquals(3, custom.size)
        listOf(10f, 200f, 300f).forEachIndexed { i, deg -> assertEquals(deg, custom[i], 1f) }
    }

    @Test
    fun linearColorsGiveTheirUcsHueAndChroma() {
        val white = ColorHarmonizerMath.linearRgbToUcsHueChroma(1f, 1f, 1f)
        assertTrue("white has no chroma", white.second < 0.01f)
        val red = ColorHarmonizerMath.linearRgbToUcsHueChroma(1f, 0f, 0f)
        assertTrue(red.first in 0f..<1f)
        assertTrue("red is chromatic", red.second > 0.05f)
        assertEquals(0f, ColorHarmonizerMath.linearRgbToUcsHueChroma(0f, 0f, 0f).first)
    }
}
