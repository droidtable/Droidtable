// SPDX-License-Identifier: GPL-3.0-or-later
package droidtable.ui

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * [RetouchScales] against darktable 5.6.2: the dwt.c rules golden-tested — _get_max_scale and _first_scale_visible
 * copied verbatim from droidtable-build\source\src\common\dwt.c, compiled with the msys64 gcc (-O0 -ffp-contract=off)
 * and their outputs hard-coded here — and the decompose bar's rules from retouch.c (rt_*_update, rt_wdbar_draw,
 * rt_wdbar_motion_notify).
 */
class RetouchScalesTest {
    // (width to height, preview scale, _get_max_scale)
    private val maxGolden = listOf(
            Triple(6000 to 4000, 1f, 11),
            Triple(6000 to 4000, 0.5f, 11),
            Triple(6000 to 4000, 0.25f, 11),
            Triple(6000 to 4000, 0.100000001f, 11),
            Triple(6000 to 4000, 0.0625f, 11),
            Triple(6000 to 4000, 0.0299999993f, 11),
            Triple(6000 to 4000, 0.00999999978f, 11),
            Triple(6000 to 4000, 2f, 10),
            Triple(4000 to 6000, 1f, 11),
            Triple(4000 to 6000, 0.5f, 11),
            Triple(4000 to 6000, 0.25f, 11),
            Triple(4000 to 6000, 0.100000001f, 11),
            Triple(4000 to 6000, 0.0625f, 11),
            Triple(4000 to 6000, 0.0299999993f, 11),
            Triple(4000 to 6000, 0.00999999978f, 11),
            Triple(4000 to 6000, 2f, 10),
            Triple(1024 to 683, 1f, 9),
            Triple(1024 to 683, 0.5f, 9),
            Triple(1024 to 683, 0.25f, 9),
            Triple(1024 to 683, 0.100000001f, 9),
            Triple(1024 to 683, 0.0625f, 9),
            Triple(1024 to 683, 0.0299999993f, 9),
            Triple(1024 to 683, 0.00999999978f, 9),
            Triple(1024 to 683, 2f, 8),
            Triple(512 to 512, 1f, 8),
            Triple(512 to 512, 0.5f, 9),
            Triple(512 to 512, 0.25f, 9),
            Triple(512 to 512, 0.100000001f, 9),
            Triple(512 to 512, 0.0625f, 9),
            Triple(512 to 512, 0.0299999993f, 9),
            Triple(512 to 512, 0.00999999978f, 9),
            Triple(512 to 512, 2f, 7),
            Triple(100 to 80, 1f, 6),
            Triple(100 to 80, 0.5f, 6),
            Triple(100 to 80, 0.25f, 6),
            Triple(100 to 80, 0.100000001f, 6),
            Triple(100 to 80, 0.0625f, 6),
            Triple(100 to 80, 0.0299999993f, 6),
            Triple(100 to 80, 0.00999999978f, 6),
            Triple(100 to 80, 2f, 5),
            Triple(3 to 2, 1f, 0),
            Triple(3 to 2, 0.5f, 1),
            Triple(3 to 2, 0.25f, 1),
            Triple(3 to 2, 0.100000001f, 1),
            Triple(3 to 2, 0.0625f, 1),
            Triple(3 to 2, 0.0299999993f, 1),
            Triple(3 to 2, 0.00999999978f, 1),
            Triple(3 to 2, 2f, 0),
            Triple(1 to 1, 1f, 0),
            Triple(1 to 1, 0.5f, 0),
            Triple(1 to 1, 0.25f, 0),
            Triple(1 to 1, 0.100000001f, 0),
            Triple(1 to 1, 0.0625f, 0),
            Triple(1 to 1, 0.0299999993f, 0),
            Triple(1 to 1, 0.00999999978f, 0),
            Triple(1 to 1, 2f, 0),
            Triple(65535 to 32768, 1f, 14),
            Triple(65535 to 32768, 0.5f, 15),
            Triple(65535 to 32768, 0.25f, 15),
            Triple(65535 to 32768, 0.100000001f, 15),
            Triple(65535 to 32768, 0.0625f, 15),
            Triple(65535 to 32768, 0.0299999993f, 15),
            Triple(65535 to 32768, 0.00999999978f, 15),
            Triple(65535 to 32768, 2f, 13),
    )

    // (num scales, preview scale, _first_scale_visible)
    private val firstGolden = listOf(
            Triple(0, 1f, 0),
            Triple(0, 0.5f, 0),
            Triple(0, 0.25f, 0),
            Triple(0, 0.100000001f, 0),
            Triple(0, 0.0625f, 0),
            Triple(0, 0.0299999993f, 0),
            Triple(0, 0.00999999978f, 0),
            Triple(0, 2f, 0),
            Triple(1, 1f, 1),
            Triple(1, 0.5f, 0),
            Triple(1, 0.25f, 0),
            Triple(1, 0.100000001f, 0),
            Triple(1, 0.0625f, 0),
            Triple(1, 0.0299999993f, 0),
            Triple(1, 0.00999999978f, 0),
            Triple(1, 2f, 1),
            Triple(2, 1f, 1),
            Triple(2, 0.5f, 2),
            Triple(2, 0.25f, 0),
            Triple(2, 0.100000001f, 0),
            Triple(2, 0.0625f, 0),
            Triple(2, 0.0299999993f, 0),
            Triple(2, 0.00999999978f, 0),
            Triple(2, 2f, 1),
            Triple(3, 1f, 1),
            Triple(3, 0.5f, 2),
            Triple(3, 0.25f, 3),
            Triple(3, 0.100000001f, 0),
            Triple(3, 0.0625f, 0),
            Triple(3, 0.0299999993f, 0),
            Triple(3, 0.00999999978f, 0),
            Triple(3, 2f, 1),
            Triple(4, 1f, 1),
            Triple(4, 0.5f, 2),
            Triple(4, 0.25f, 3),
            Triple(4, 0.100000001f, 0),
            Triple(4, 0.0625f, 0),
            Triple(4, 0.0299999993f, 0),
            Triple(4, 0.00999999978f, 0),
            Triple(4, 2f, 1),
            Triple(5, 1f, 1),
            Triple(5, 0.5f, 2),
            Triple(5, 0.25f, 3),
            Triple(5, 0.100000001f, 5),
            Triple(5, 0.0625f, 5),
            Triple(5, 0.0299999993f, 0),
            Triple(5, 0.00999999978f, 0),
            Triple(5, 2f, 1),
            Triple(6, 1f, 1),
            Triple(6, 0.5f, 2),
            Triple(6, 0.25f, 3),
            Triple(6, 0.100000001f, 5),
            Triple(6, 0.0625f, 5),
            Triple(6, 0.0299999993f, 0),
            Triple(6, 0.00999999978f, 0),
            Triple(6, 2f, 1),
            Triple(7, 1f, 1),
            Triple(7, 0.5f, 2),
            Triple(7, 0.25f, 3),
            Triple(7, 0.100000001f, 5),
            Triple(7, 0.0625f, 5),
            Triple(7, 0.0299999993f, 7),
            Triple(7, 0.00999999978f, 0),
            Triple(7, 2f, 1),
            Triple(8, 1f, 1),
            Triple(8, 0.5f, 2),
            Triple(8, 0.25f, 3),
            Triple(8, 0.100000001f, 5),
            Triple(8, 0.0625f, 5),
            Triple(8, 0.0299999993f, 7),
            Triple(8, 0.00999999978f, 8),
            Triple(8, 2f, 1),
            Triple(9, 1f, 1),
            Triple(9, 0.5f, 2),
            Triple(9, 0.25f, 3),
            Triple(9, 0.100000001f, 5),
            Triple(9, 0.0625f, 5),
            Triple(9, 0.0299999993f, 7),
            Triple(9, 0.00999999978f, 8),
            Triple(9, 2f, 1),
            Triple(10, 1f, 1),
            Triple(10, 0.5f, 2),
            Triple(10, 0.25f, 3),
            Triple(10, 0.100000001f, 5),
            Triple(10, 0.0625f, 5),
            Triple(10, 0.0299999993f, 7),
            Triple(10, 0.00999999978f, 8),
            Triple(10, 2f, 1),
            Triple(11, 1f, 1),
            Triple(11, 0.5f, 2),
            Triple(11, 0.25f, 3),
            Triple(11, 0.100000001f, 5),
            Triple(11, 0.0625f, 5),
            Triple(11, 0.0299999993f, 7),
            Triple(11, 0.00999999978f, 8),
            Triple(11, 2f, 1),
            Triple(12, 1f, 1),
            Triple(12, 0.5f, 2),
            Triple(12, 0.25f, 3),
            Triple(12, 0.100000001f, 5),
            Triple(12, 0.0625f, 5),
            Triple(12, 0.0299999993f, 7),
            Triple(12, 0.00999999978f, 8),
            Triple(12, 2f, 1),
            Triple(13, 1f, 1),
            Triple(13, 0.5f, 2),
            Triple(13, 0.25f, 3),
            Triple(13, 0.100000001f, 5),
            Triple(13, 0.0625f, 5),
            Triple(13, 0.0299999993f, 7),
            Triple(13, 0.00999999978f, 8),
            Triple(13, 2f, 1),
            Triple(14, 1f, 1),
            Triple(14, 0.5f, 2),
            Triple(14, 0.25f, 3),
            Triple(14, 0.100000001f, 5),
            Triple(14, 0.0625f, 5),
            Triple(14, 0.0299999993f, 7),
            Triple(14, 0.00999999978f, 8),
            Triple(14, 2f, 1),
            Triple(15, 1f, 1),
            Triple(15, 0.5f, 2),
            Triple(15, 0.25f, 3),
            Triple(15, 0.100000001f, 5),
            Triple(15, 0.0625f, 5),
            Triple(15, 0.0299999993f, 7),
            Triple(15, 0.00999999978f, 8),
            Triple(15, 2f, 1),
    )

    @Test
    fun maxScaleMatchesDwtC() {
        maxGolden.forEach { (size, scale, expected) ->
            assertEquals("$size @ $scale", expected, RetouchScales.maxScale(size.first, size.second, scale))
        }
    }

    @Test
    fun firstScaleVisibleMatchesDwtC() {
        firstGolden.forEach { (num, scale, expected) ->
            assertEquals("$num @ $scale", expected, RetouchScales.firstScaleVisible(num, scale))
        }
    }

    @Test
    fun theLimitsFollowTheRetouchUpdates() {
        assertEquals(0, RetouchScales.clampNumScales(-2))
        assertEquals(15, RetouchScales.clampNumScales(16))
        assertEquals(16, RetouchScales.clampCurrScale(20))
        assertEquals(0, RetouchScales.clampCurrScale(-1))
        assertEquals(4, RetouchScales.clampMergeFrom(9, 4))
        assertEquals(0, RetouchScales.clampMergeFrom(-1, 4))
    }

    @Test
    fun theBoxesAreColouredLikeRtWdbarDraw() {
        val kinds = (0 until RetouchScales.BOXES).map { RetouchScales.box(it, numScales = 5, mergeFrom = 3) }
        assertEquals(RetouchScales.Box.ORIGINAL, kinds[0])
        assertEquals(listOf(RetouchScales.Box.ACTIVE, RetouchScales.Box.ACTIVE), kinds.subList(1, 3))
        assertEquals(List(3) { RetouchScales.Box.MERGED }, kinds.subList(3, 6))
        assertEquals(RetouchScales.Box.RESIDUAL, kinds[6])
        assertEquals(List(10) { RetouchScales.Box.INACTIVE }, kinds.subList(7, 17))
        // merge from 0 merges nothing
        assertEquals(RetouchScales.Box.ACTIVE, RetouchScales.box(3, 5, 0))
        assertEquals(RetouchScales.Box.ACTIVE.grey, RetouchScales.dotGrey(4, 5, 3), 0f)
        assertEquals(RetouchScales.Box.MERGED.grey, RetouchScales.dotGrey(2, 5, 3), 0f)
        assertEquals(RetouchScales.Box.MERGED.grey, RetouchScales.dotGrey(2, 5, 0), 0f)
        // the zoom line: from the first visible scale up to the number of scales; none known means from 15
        assertEquals(listOf(3, 4, 5), (0..16).filter { RetouchScales.visibleAtZoom(it, 5, 3) })
        assertEquals(emptyList<Int>(), (0..16).filter { RetouchScales.visibleAtZoom(it, 5, 0) })
    }

    @Test
    fun aTouchTargetsTheBandAndTheBoxLikeTheMotionHandler() {
        // a 360 x 50 px bar, lw 2: inset round(0.2 * 50) = 10, bands up to 3 * 2 + 10 = 16 px, boxes (360 - 20) / 17 = 20 px
        val w = 360f
        val h = 50f
        assertEquals(RetouchScales.Target.MergeFrom(0), RetouchScales.target(5f, 10f, w, h, 2f))
        assertEquals(RetouchScales.Target.MergeFrom(3), RetouchScales.target(10f + 3 * 20f + 1f, 16f, w, h, 2f))
        assertEquals(RetouchScales.Target.NumScales(5), RetouchScales.target(10f + 5 * 20f + 5f, 34f, w, h, 2f))
        assertEquals(RetouchScales.Target.Scale(7), RetouchScales.target(10f + 7 * 20f + 19f, 25f, w, h, 2f))
        // beyond the right inset: the last box
        assertEquals(RetouchScales.Target.Scale(16), RetouchScales.target(359f, 25f, w, h, 2f))
        assertEquals("original", RetouchScales.scaleName(0, 4))
        assertEquals("scale 2", RetouchScales.scaleName(2, 4))
        assertEquals("residual", RetouchScales.scaleName(5, 4))
    }

    // retouch.c rt_clamp_minmax(old, new) on the first six floats, the result compiled from the C source
    private val clampGolden = listOf(
            floatArrayOf(-3f,0f,3f, -3f,0f,3f) to floatArrayOf(-3f, 0f, 3f),
            floatArrayOf(-3f,0f,3f, -1f,0f,3f) to floatArrayOf(-1f, 1f, 3f),
            floatArrayOf(-3f,0f,3f, 0f,0f,0f) to floatArrayOf(-1.5f, 0f, 1.5f),
            floatArrayOf(-1f,0.5f,2f, -1f,0.5f,2.05f) to floatArrayOf(-1f, 0.524999976f, 2.04999995f),
            floatArrayOf(-0.2f,0.1f,0.9f, -0.2f,0.1f,0.9f) to floatArrayOf(-0.200000003f, 0.100000009f, 0.899999976f),
            floatArrayOf(-3f,0f,3f, -4f,0f,5f) to floatArrayOf(-3f, 0f, 3f),
            floatArrayOf(-1f,-0.5f,1f, -1f,-0.99f,1f) to floatArrayOf(-1f, -0.949999988f, 1f),
            floatArrayOf(0.5f,1f,1.5f, 0.5f,1f,0.52f) to floatArrayOf(0.5f, 0.550000012f, 0.600000024f),
            floatArrayOf(-2f,0f,2f, -2.5f,0f,2f) to floatArrayOf(-2.5f, -0.25f, 2f),
            floatArrayOf(1f,2f,3f, 1f,2.98f,3f) to floatArrayOf(1f, 2.95000005f, 3f),
    )

    // gradientslider.c _slider_move (PROPORTIONAL_MARKERS, min_spacing 0.05): start positions, marker to target, result
    private val moveGolden = listOf(
            Triple(doubleArrayOf(0.0, 0.5, 1.0), 0 to -0.2, doubleArrayOf(0.0, 0.5, 1.0)),
            Triple(doubleArrayOf(0.0, 0.5, 1.0), 0 to 0.0, doubleArrayOf(0.0, 0.5, 1.0)),
            Triple(doubleArrayOf(0.0, 0.5, 1.0), 0 to 0.15, doubleArrayOf(0.15, 0.575, 1.0)),
            Triple(doubleArrayOf(0.0, 0.5, 1.0), 0 to 0.4, doubleArrayOf(0.4, 0.7, 1.0)),
            Triple(doubleArrayOf(0.0, 0.5, 1.0), 0 to 0.5, doubleArrayOf(0.5, 0.75, 1.0)),
            Triple(doubleArrayOf(0.0, 0.5, 1.0), 0 to 0.85, doubleArrayOf(0.85, 0.925, 1.0)),
            Triple(doubleArrayOf(0.0, 0.5, 1.0), 0 to 0.95, doubleArrayOf(0.9, 0.95, 1.0)),
            Triple(doubleArrayOf(0.0, 0.5, 1.0), 0 to 1.2, doubleArrayOf(0.9, 0.95, 1.0)),
            Triple(doubleArrayOf(0.0, 0.5, 1.0), 1 to -0.2, doubleArrayOf(0.0, 0.05, 1.0)),
            Triple(doubleArrayOf(0.0, 0.5, 1.0), 1 to 0.0, doubleArrayOf(0.0, 0.05, 1.0)),
            Triple(doubleArrayOf(0.0, 0.5, 1.0), 1 to 0.15, doubleArrayOf(0.0, 0.15, 1.0)),
            Triple(doubleArrayOf(0.0, 0.5, 1.0), 1 to 0.4, doubleArrayOf(0.0, 0.4, 1.0)),
            Triple(doubleArrayOf(0.0, 0.5, 1.0), 1 to 0.5, doubleArrayOf(0.0, 0.5, 1.0)),
            Triple(doubleArrayOf(0.0, 0.5, 1.0), 1 to 0.85, doubleArrayOf(0.0, 0.85, 1.0)),
            Triple(doubleArrayOf(0.0, 0.5, 1.0), 1 to 0.95, doubleArrayOf(0.0, 0.95, 1.0)),
            Triple(doubleArrayOf(0.0, 0.5, 1.0), 1 to 1.2, doubleArrayOf(0.0, 0.95, 1.0)),
            Triple(doubleArrayOf(0.0, 0.5, 1.0), 2 to -0.2, doubleArrayOf(0.0, 0.05, 0.1)),
            Triple(doubleArrayOf(0.0, 0.5, 1.0), 2 to 0.0, doubleArrayOf(0.0, 0.05, 0.1)),
            Triple(doubleArrayOf(0.0, 0.5, 1.0), 2 to 0.15, doubleArrayOf(0.0, 0.075, 0.15)),
            Triple(doubleArrayOf(0.0, 0.5, 1.0), 2 to 0.4, doubleArrayOf(0.0, 0.2, 0.4)),
            Triple(doubleArrayOf(0.0, 0.5, 1.0), 2 to 0.5, doubleArrayOf(0.0, 0.25, 0.5)),
            Triple(doubleArrayOf(0.0, 0.5, 1.0), 2 to 0.85, doubleArrayOf(0.0, 0.425, 0.85)),
            Triple(doubleArrayOf(0.0, 0.5, 1.0), 2 to 0.95, doubleArrayOf(0.0, 0.475, 0.95)),
            Triple(doubleArrayOf(0.0, 0.5, 1.0), 2 to 1.2, doubleArrayOf(0.0, 0.5, 1.0)),
            Triple(doubleArrayOf(0.2, 0.3, 0.9), 0 to -0.2, doubleArrayOf(0.0, 0.128571429, 0.9)),
            Triple(doubleArrayOf(0.2, 0.3, 0.9), 0 to 0.0, doubleArrayOf(0.0, 0.128571429, 0.9)),
            Triple(doubleArrayOf(0.2, 0.3, 0.9), 0 to 0.15, doubleArrayOf(0.15, 0.257142857, 0.9)),
            Triple(doubleArrayOf(0.2, 0.3, 0.9), 0 to 0.4, doubleArrayOf(0.4, 0.471428571, 0.9)),
            Triple(doubleArrayOf(0.2, 0.3, 0.9), 0 to 0.5, doubleArrayOf(0.5, 0.557142857, 0.9)),
            Triple(doubleArrayOf(0.2, 0.3, 0.9), 0 to 0.85, doubleArrayOf(0.8, 0.814285714, 0.9)),
            Triple(doubleArrayOf(0.2, 0.3, 0.9), 0 to 0.95, doubleArrayOf(0.8, 0.814285714, 0.9)),
            Triple(doubleArrayOf(0.2, 0.3, 0.9), 0 to 1.2, doubleArrayOf(0.8, 0.814285714, 0.9)),
            Triple(doubleArrayOf(0.2, 0.3, 0.9), 1 to -0.2, doubleArrayOf(0.2, 0.25, 0.9)),
            Triple(doubleArrayOf(0.2, 0.3, 0.9), 1 to 0.0, doubleArrayOf(0.2, 0.25, 0.9)),
            Triple(doubleArrayOf(0.2, 0.3, 0.9), 1 to 0.15, doubleArrayOf(0.2, 0.25, 0.9)),
            Triple(doubleArrayOf(0.2, 0.3, 0.9), 1 to 0.4, doubleArrayOf(0.2, 0.4, 0.9)),
            Triple(doubleArrayOf(0.2, 0.3, 0.9), 1 to 0.5, doubleArrayOf(0.2, 0.5, 0.9)),
            Triple(doubleArrayOf(0.2, 0.3, 0.9), 1 to 0.85, doubleArrayOf(0.2, 0.85, 0.9)),
            Triple(doubleArrayOf(0.2, 0.3, 0.9), 1 to 0.95, doubleArrayOf(0.2, 0.85, 0.9)),
            Triple(doubleArrayOf(0.2, 0.3, 0.9), 1 to 1.2, doubleArrayOf(0.2, 0.85, 0.9)),
            Triple(doubleArrayOf(0.2, 0.3, 0.9), 2 to -0.2, doubleArrayOf(0.2, 0.214285714, 0.3)),
            Triple(doubleArrayOf(0.2, 0.3, 0.9), 2 to 0.0, doubleArrayOf(0.2, 0.214285714, 0.3)),
            Triple(doubleArrayOf(0.2, 0.3, 0.9), 2 to 0.15, doubleArrayOf(0.2, 0.214285714, 0.3)),
            Triple(doubleArrayOf(0.2, 0.3, 0.9), 2 to 0.4, doubleArrayOf(0.2, 0.228571429, 0.4)),
            Triple(doubleArrayOf(0.2, 0.3, 0.9), 2 to 0.5, doubleArrayOf(0.2, 0.242857143, 0.5)),
            Triple(doubleArrayOf(0.2, 0.3, 0.9), 2 to 0.85, doubleArrayOf(0.2, 0.292857143, 0.85)),
            Triple(doubleArrayOf(0.2, 0.3, 0.9), 2 to 0.95, doubleArrayOf(0.2, 0.307142857, 0.95)),
            Triple(doubleArrayOf(0.2, 0.3, 0.9), 2 to 1.2, doubleArrayOf(0.2, 0.314285714, 1.0)),
            Triple(doubleArrayOf(0.1, 0.7, 0.8), 0 to -0.2, doubleArrayOf(0.0, 0.685714286, 0.8)),
            Triple(doubleArrayOf(0.1, 0.7, 0.8), 0 to 0.0, doubleArrayOf(0.0, 0.685714286, 0.8)),
            Triple(doubleArrayOf(0.1, 0.7, 0.8), 0 to 0.15, doubleArrayOf(0.15, 0.707142857, 0.8)),
            Triple(doubleArrayOf(0.1, 0.7, 0.8), 0 to 0.4, doubleArrayOf(0.4, 0.742857143, 0.8)),
            Triple(doubleArrayOf(0.1, 0.7, 0.8), 0 to 0.5, doubleArrayOf(0.5, 0.757142857, 0.8)),
            Triple(doubleArrayOf(0.1, 0.7, 0.8), 0 to 0.85, doubleArrayOf(0.7, 0.785714286, 0.8)),
            Triple(doubleArrayOf(0.1, 0.7, 0.8), 0 to 0.95, doubleArrayOf(0.7, 0.785714286, 0.8)),
            Triple(doubleArrayOf(0.1, 0.7, 0.8), 0 to 1.2, doubleArrayOf(0.7, 0.785714286, 0.8)),
            Triple(doubleArrayOf(0.1, 0.7, 0.8), 1 to -0.2, doubleArrayOf(0.1, 0.15, 0.8)),
            Triple(doubleArrayOf(0.1, 0.7, 0.8), 1 to 0.0, doubleArrayOf(0.1, 0.15, 0.8)),
            Triple(doubleArrayOf(0.1, 0.7, 0.8), 1 to 0.15, doubleArrayOf(0.1, 0.15, 0.8)),
            Triple(doubleArrayOf(0.1, 0.7, 0.8), 1 to 0.4, doubleArrayOf(0.1, 0.4, 0.8)),
            Triple(doubleArrayOf(0.1, 0.7, 0.8), 1 to 0.5, doubleArrayOf(0.1, 0.5, 0.8)),
            Triple(doubleArrayOf(0.1, 0.7, 0.8), 1 to 0.85, doubleArrayOf(0.1, 0.75, 0.8)),
            Triple(doubleArrayOf(0.1, 0.7, 0.8), 1 to 0.95, doubleArrayOf(0.1, 0.75, 0.8)),
            Triple(doubleArrayOf(0.1, 0.7, 0.8), 1 to 1.2, doubleArrayOf(0.1, 0.75, 0.8)),
            Triple(doubleArrayOf(0.1, 0.7, 0.8), 2 to -0.2, doubleArrayOf(0.1, 0.185714286, 0.2)),
            Triple(doubleArrayOf(0.1, 0.7, 0.8), 2 to 0.0, doubleArrayOf(0.1, 0.185714286, 0.2)),
            Triple(doubleArrayOf(0.1, 0.7, 0.8), 2 to 0.15, doubleArrayOf(0.1, 0.185714286, 0.2)),
            Triple(doubleArrayOf(0.1, 0.7, 0.8), 2 to 0.4, doubleArrayOf(0.1, 0.357142857, 0.4)),
            Triple(doubleArrayOf(0.1, 0.7, 0.8), 2 to 0.5, doubleArrayOf(0.1, 0.442857143, 0.5)),
            Triple(doubleArrayOf(0.1, 0.7, 0.8), 2 to 0.85, doubleArrayOf(0.1, 0.742857143, 0.85)),
            Triple(doubleArrayOf(0.1, 0.7, 0.8), 2 to 0.95, doubleArrayOf(0.1, 0.828571429, 0.95)),
            Triple(doubleArrayOf(0.1, 0.7, 0.8), 2 to 1.2, doubleArrayOf(0.1, 0.871428571, 1.0)),
    )

    @Test
    fun theLevelsClampLikeRtClampMinmax() {
        clampGolden.forEach { (input, expected) ->
            val new = input.copyOfRange(3, 6)
            RetouchScales.clampMinMax(input.copyOfRange(0, 3), new)
            org.junit.Assert.assertArrayEquals(input.joinToString(), expected, new, 0f)
        }
    }

    @Test
    fun theLevelsMarkersMoveLikeTheProportionalGradientSlider() {
        moveGolden.forEach { (start, move, expected) ->
            val got = RetouchScales.moveMarker(start, move.first, move.second)
            org.junit.Assert.assertArrayEquals("${start.joinToString()} $move", expected, got, 1e-9)
        }
        assertEquals(0.0, RetouchScales.levelPosition(-3f), 0.0)
        assertEquals(1.0, RetouchScales.levelPosition(3f), 0.0)
        assertEquals(0.5f, RetouchScales.positionLevel(7.0 / 12), 1e-6f)
    }

    @Test
    fun autoLevelsOnTheFirstDisplayOfADetailScaleWithDefaultLevels() {
        val defaults = floatArrayOf(-3f, 0f, 3f)
        assertEquals(true, RetouchScales.wantsAutoLevels(defaults, 2, 4))
        assertEquals(false, RetouchScales.wantsAutoLevels(defaults, 0, 4)) // the original
        assertEquals(false, RetouchScales.wantsAutoLevels(defaults, 5, 4)) // the residual
        assertEquals(false, RetouchScales.wantsAutoLevels(floatArrayOf(-1f, 0f, 3f), 2, 4))
    }
}