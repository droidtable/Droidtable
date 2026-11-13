// SPDX-License-Identifier: GPL-3.0-or-later
package darkdroid.ui

import darkdroid.storage.ModuleLayouts
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Reference values come from darktable 5.6.2 colorequal.c's GUI functions (and the UCS 22 / choleski helpers) copied
 * into a C program and run with lcms2 building the sRGB display profile.
 */
class ColorEqualizerTest {
    private val g = ColorEqualizerGeometry
    private fun conv(deg: Float) = g.conventionalHueToUcs(deg)

    @Test
    fun displayGamutAndMaximumSaturationMatchDarktable() {
        assertEquals(0.118027f, g.maxSaturation, 2e-5f)
        val expected = mapOf(0 to 0.000128f, 64 to 0.000138f, 128 to 0.001009f, 192 to 0.001144f, 256 to 0.000736f,
            320 to 0.000243f, 384 to 0.000158f, 448 to 0.000407f)
        expected.forEach { (k, v) -> assertEquals("gamut[$k]", v, g.displayGamut[k], v * 0.01f + 1e-6f) }
    }

    @Test
    fun hsbColorsMatchDarktable() {
        val tol = 2e-3f
        assertArrayEquals(floatArrayOf(0.61675f, 0.61667f, 0.61678f), g.hsbToRgb(conv(0f), 0f, 0.65f), tol)
        assertArrayEquals(floatArrayOf(1f, 0.13584f, 0.10902f), g.hsbToRgb(conv(0f), 0.3f, 0.65f), tol)
        assertArrayEquals(floatArrayOf(0.00658f, 0.67713f, 0.08734f), g.hsbToRgb(conv(120f), 0.3f, 0.65f), tol)
        assertArrayEquals(floatArrayOf(0f, 0.39197f, 0.65281f), g.hsbToRgb(conv(240f), 0.5f, 0.4f), tol)
        assertArrayEquals(floatArrayOf(0.76717f, 0.56133f, 0.08117f), g.hsbToRgb(conv(45f), g.maxSaturation, 0.65f), tol)
        assertArrayEquals(floatArrayOf(1f, 0.40562f, 1f), g.hsbToRgb(conv(300f), 0.2f, 0.9f), tol)
    }

    private fun assertLut(expected: String, lut: FloatArray) {
        expected.trim().split(' ').forEach {
            val (i, v) = it.split(':')
            assertEquals("lut[$i]", v.toFloat(), lut[i.toInt()], 2e-4f)
        }
    }

    @Test
    fun curvesMatchDarktable() {
        val pi = Math.PI.toFloat()
        assertLut(
            "0:1.137611 32:1.201560 64:1.146049 96:0.975367 128:0.727276 160:0.598227 192:0.730763 224:1.038309 " +
                "256:1.371704 288:1.495133 320:1.271673 352:0.972320 384:0.816342 416:0.804143 448:0.887087 480:1.014584",
            g.interpolate(floatArrayOf(1.5f, 1f, 0.8f, 1f, 1.2f, 1f, 0.6f, 1f), pi, 0f, true),
        )
        val hue = floatArrayOf(20f, 0f, -30f, 0f, 0f, 45f, 0f, -10f).map { it * pi / 180f }.toFloatArray()
        assertLut(
            "0:-0.018863 32:0.021825 64:0.454214 96:0.779712 128:0.346994 160:-0.024440 192:-0.152614 224:-0.160777 " +
                "256:0.131386 288:0.351739 320:0.186053 352:-0.023977 384:-0.318928 416:-0.517817 448:-0.212991 480:0.009406",
            g.interpolate(hue, 1f / 0.5f * pi, 0f, false),
        )
        assertLut(
            "0:0.916872 32:0.728677 64:0.741439 96:0.934954 128:1.037735 160:1.013299 192:0.994411 224:1.004500 " +
                "256:0.978829 288:0.965627 320:1.093412 352:1.277160 384:1.247598 416:1.053800 448:0.982436 480:1.017548",
            g.interpolate(floatArrayOf(1f, 1.3f, 1f, 1f, 0.7f, 1f, 1f, 1f), pi, 12f, true),
        )
    }

    @Test
    fun graphBackgroundsMatchDarktableIncludingTheRedBlueSwap() {
        // displayed bytes of a 200 x 100 graph: hue, saturation, brightness channel at (column, row)
        val expected = mapOf(
            (0 to 0) to listOf(intArrayOf(28, 161, 145), intArrayOf(224, 140, 163), intArrayOf(255, 175, 205)),
            (50 to 20) to listOf(intArrayOf(15, 154, 168), intArrayOf(176, 172, 20), intArrayOf(176, 172, 1)),
            (100 to 50) to listOf(intArrayOf(29, 161, 143), intArrayOf(100, 160, 151), intArrayOf(26, 102, 93)),
            (150 to 80) to listOf(intArrayOf(62, 167, 107), intArrayOf(148, 149, 180), intArrayOf(33, 34, 59)),
            (199 to 99) to listOf(intArrayOf(28, 161, 145), intArrayOf(157, 157, 157), intArrayOf(0, 0, 0)),
            (30 to 70) to listOf(intArrayOf(212, 128, 194), intArrayOf(182, 162, 125), intArrayOf(83, 66, 21)),
        )
        expected.forEach { (pos, channels) ->
            ColorEqualizerLayout.CHANNELS.forEachIndexed { c, channel ->
                val px = g.backgroundPixel(channel, pos.second, pos.first, 200, 100)
                for (k in 0..2) {
                    assertEquals("$channel $pos[$k]", channels[c][k].toFloat(), Math.round(px[k] * 255f).toFloat(), 1.01f)
                }
            }
        }
        val argb = g.background("saturation", 200, 100)
        assertEquals(200 * 100, argb.size)
        val p = argb[20 * 200 + 50]
        assertEquals(0xFF, p ushr 24)
        assertEquals(176f, ((p shr 16) and 0xFF).toFloat(), 1.01f)
    }

    @Test
    fun curvePassesThroughTheNodesAndFollowsNodePlacement() {
        val sat = listOf(1.5f, 1f, 0.8f, 1f, 1.2f, 1f, 0.6f, 1f)
        val curve = g.curve("saturation", sat, 1f, 0f)
        assertEquals(360, curve.points.size)
        assertEquals(9, curve.nodes.size)
        sat.forEachIndexed { k, v -> assertEquals(1f - v * 0.5f, curve.nodes[k].second, 1e-3f) }
        assertEquals(curve.nodes[0].second, curve.nodes[8].second, 1e-5f)
        assertEquals(0f, curve.nodes[0].first, 0f)
        assertEquals(1f, curve.nodes[8].first, 0f)
        // hue nodes in degrees plot as 0.5 - radians / 2π
        val hue = g.curve("hue", listOf(90f, 0f, 0f, 0f, 0f, 0f, 0f, -45f), 1f, 0f)
        assertEquals(0.25f, hue.nodes[0].second, 1e-3f)
        assertEquals(0.625f, hue.nodes[7].second, 1e-3f)
        // node placement moves everything right by shift / 360
        val shifted = g.curve("saturation", sat, 1f, 18f)
        assertEquals(0.05f, shifted.nodes[0].first, 1e-6f)
        assertEquals(curve.nodes[2].second, shifted.nodes[2].second, 0f)
        assertEquals(-18, ((shifted.points.first().first - 0.05f) * 359f).let { Math.round(it) })
    }

    @Test
    fun draggingANodeSetsTheSliderLikeDesktop() {
        assertEquals(2f, g.valueAt("saturation", 0f), 0f)
        assertEquals(1f, g.valueAt("saturation", 0.5f), 0f)
        assertEquals(0f, g.valueAt("brightness", 1f), 0f)
        assertEquals(0f, g.valueAt("brightness", 1.4f), 0f) // clamped into the graph
        // desktop's hue factor maps the top to +174.5°, not +180°
        assertEquals(174.533f, g.valueAt("hue", 0f), 1e-2f)
        assertEquals(-174.533f, g.valueAt("hue", 1f), 1e-2f)
        assertEquals(0f, g.resetValue("hue"), 0f)
        assertEquals(1f, g.resetValue("brightness"), 0f)
    }

    @Test
    fun hitTestPicksTheNearestNodeColumn() {
        // 8 nodes 100 px apart from x = 10
        assertEquals(0, g.nodeAt(10f, 10f, 110f))
        assertEquals(0, g.nodeAt(59f, 10f, 110f))
        assertEquals(1, g.nodeAt(61f, 10f, 110f))
        assertEquals(7, g.nodeAt(700f, 10f, 110f))
        assertEquals(0, g.nodeAt(800f, 10f, 110f)) // the repeated first node at the right end
        assertTrue(g.onNode(50f, 55f, 10f))
        assertFalse(g.onNode(50f, 61f, 10f))
    }

    @Test
    fun sliderGradientsSweepTheirChannel() {
        val sat = g.sliderStops("saturation", 0, 0f)
        assertEquals(20, sat.size)
        assertArrayEquals(g.hsbToRgb(conv(0f), 0f, 0.65f), sat.first().second, 0f) // grey
        assertArrayEquals(g.hsbToRgb(conv(0f), g.maxSaturation, 0.65f), sat.last().second, 0f)
        val hue = g.sliderStops("hue", 2, 10f)
        assertArrayEquals(g.hsbToRgb(g.hueNode(2, 10f) - Math.PI.toFloat(), g.maxSaturation, 0.65f), hue.first().second, 0f)
        val bright = g.sliderStops("brightness", 4, 0f)
        assertEquals(0.999f, bright.last().first, 1e-6f)
        assertArrayEquals(g.hsbToRgb(g.hueNode(4, 0f), g.maxSaturation, 1f), bright.last().second, 1e-6f)
        assertEquals(360, g.legendStops().size)
    }

    @Test
    fun tabsAndVisibilityFollowDesktop() {
        val l = ColorEqualizerLayout
        assertEquals(listOf("hue", "saturation", "brightness"), l.tabs(false))
        assertEquals(listOf("hue", "saturation", "brightness", "options"), l.tabs(true))
        // default: graph, node placement and the collapsible options; no node sliders
        val hidden = l.content("saturation", false)
        assertTrue(hidden.graph); assertNull(hidden.nodeSliders); assertTrue(hidden.options); assertTrue(hidden.optionsCollapsible)
        val shown = l.content("brightness", true)
        assertTrue(shown.graph); assertEquals("brightness", shown.nodeSliders); assertFalse(shown.options)
        val options = l.content("options", true)
        assertFalse(options.graph); assertTrue(options.options); assertFalse(options.optionsCollapsible)
        assertTrue(l.optionVisible(ModuleLayouts.CE_SMOOTHING_HUE, "hue", true))
        assertFalse(l.optionVisible(ModuleLayouts.CE_SMOOTHING_HUE, "saturation", true))
        assertFalse(l.optionVisible(ModuleLayouts.CE_THRESHOLD, "hue", false))
        assertTrue(l.optionVisible(ModuleLayouts.CE_WHITE_LEVEL, "hue", false))
        assertTrue(l.optionVisible(ModuleLayouts.CE_USE_FILTER, "hue", false))
        assertEquals("°", l.unit(ModuleLayouts.CE_HUE_SHIFT))
        assertEquals("%", l.unit(ModuleLayouts.CE_BRIGHTNESS[3]))
        assertEquals(" EV", l.unit(ModuleLayouts.CE_WHITE_LEVEL))
        assertEquals(" px", l.unit(ModuleLayouts.CE_PARAM_SIZE))
    }
}
