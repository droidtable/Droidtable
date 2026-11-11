// SPDX-License-Identifier: GPL-3.0-or-later
package darkdroid.ui

import darkdroid.storage.ModuleLayouts
import org.junit.Assert.*
import org.junit.Test

class ToneEqualGeometryTest {

    @Test
    fun srgbToLinearFollowsTheEOTF() {
        assertEquals(0f, ToneEqualGeometry.srgbToLinear(0), 1e-6f)
        assertEquals(1f, ToneEqualGeometry.srgbToLinear(255), 1e-6f)
        assertEquals(0.5f, ToneEqualGeometry.srgbToLinear(188), 0.01f) // ~0.5 linear at 188/255
        assertTrue(ToneEqualGeometry.srgbToLinear(10) < 10 / 255f / 12.92f + 1e-6f)
    }

    @Test
    fun luminanceFollowsTheThreeNorms() {
        // linear grey 0.5,0.5,0.5
        assertEquals(1.5f, ToneEqualGeometry.luminance(0.5f, 0.5f, 0.5f, 0), 1e-6f) // L1 sum
        assertEquals(0.8660254f, ToneEqualGeometry.luminance(0.5f, 0.5f, 0.5f, 1), 1e-5f) // L2
        assertEquals(0.5f, ToneEqualGeometry.luminance(0.5f, 0.5f, 0.5f, 2), 1e-6f) // power norm sum(c^3)/sum(c^2)
        assertEquals(0f, ToneEqualGeometry.luminance(0f, 0f, 0f, 2), 0f)
    }

    @Test
    fun logEvHistogramBinsByEv() {
        // one white pixel (linear 1 -> 0 EV for L2 of (1,1,1) = sqrt3 -> +0.79 EV) and one mid grey
        val white = 0xFFFFFFFF.toInt()
        val grey = 0xFF808080.toInt() // ~0.216 linear -> L2 ~0.374 -> log2 ~ -1.42 EV
        val hist = ToneEqualGeometry.logEvHistograms(intArrayOf(white, grey))[1]
        assertEquals(256, hist.size)
        assertEquals(2, hist.sum())
        assertEquals(1, hist[ToneEqualGeometry.evToBin(kotlin.math.log2(kotlin.math.sqrt(3f)))])
        assertEquals(1, hist[ToneEqualGeometry.evToBin(-1.42f)])
        // black pixels clamp below EV_MIN into bin 0, for every method
        val black = ToneEqualGeometry.logEvHistograms(IntArray(4))
        assertEquals(12, black.sumOf { it.sum() }) // 4 pixels x 3 methods
        assertEquals(4, black[0][0])
    }

    @Test
    fun exposureCompensationShiftsTheHistogramInEv() {
        val hist = IntArray(ToneEqualGeometry.BINS)
        hist[ToneEqualGeometry.evToBin(-4f)] = 10
        val shifted = ToneEqualGeometry.applyCompensation(hist, exposureBoostEv = 2f, contrastBoostEv = 0f)
        assertEquals(10, shifted.sum())
        assertEquals(10, shifted[ToneEqualGeometry.evToBin(-2f)]) // -4 EV + 2 EV boost
    }

    @Test
    fun contrastCompensationStretchesAroundTheFulcrum() {
        val hist = IntArray(ToneEqualGeometry.BINS)
        hist[ToneEqualGeometry.evToBin(-6f)] = 5
        hist[ToneEqualGeometry.evToBin(-4f)] = 7 // the fulcrum must not move
        // contrast 0.5 (cb = -1 EV): mask = (2^-6 - 2^-4) * 0.5 + 2^-4 = 0.0390625 -> log2 ~ -4.678 EV
        val out = ToneEqualGeometry.applyCompensation(hist, exposureBoostEv = 0f, contrastBoostEv = -1f)
        assertEquals(12, out.sum())
        assertEquals(7, out[ToneEqualGeometry.evToBin(-4f)]) // fulcrum fixed
        assertEquals(5, out[ToneEqualGeometry.evToBin(kotlin.math.log2(0.0390625f))])
        // strong positive contrast crushes below the fulcrum to the clamp, like desktop's MAX(.., MIN_FLOAT)
        val crushed = ToneEqualGeometry.applyCompensation(hist, exposureBoostEv = 0f, contrastBoostEv = 1f)
        assertEquals(12, crushed.sum())
        assertEquals(7, crushed[ToneEqualGeometry.evToBin(-4f)])
        assertEquals(5, crushed[0])
    }

    @Test
    fun evXMappingRoundTrips() {
        for (ev in listOf(-10f, -8f, -4f, 0f, 6f)) {
            assertEquals(ev, ToneEqualGeometry.xToEv(ToneEqualGeometry.evToX(ev, 500f), 500f), 0.001f)
        }
        assertEquals(0f, ToneEqualGeometry.evToX(-10f, 500f), 0.001f)
        assertEquals(500f, ToneEqualGeometry.evToX(6f, 500f), 0.001f)
    }

    @Test
    fun bandValueAndYRoundTripAndClamp() {
        val top = 10f; val height = 160f
        for (v in listOf(-2f, -0.5f, 0f, 1.5f, 2f)) {
            assertEquals(v, ToneEqualGeometry.bandValueFromY(ToneEqualGeometry.yFromBandValue(v, top, height), top, height), 0.001f)
        }
        assertEquals(2f, ToneEqualGeometry.bandValueFromY(top - 50f, top, height), 0.001f) // above the track clamps
        assertEquals(-2f, ToneEqualGeometry.bandValueFromY(top + height + 50f, top, height), 0.001f)
        assertEquals(9, ToneEqualGeometry.BAND_CENTERS.size)
        assertEquals(listOf(-8f, -7f, -6f, -5f, -4f, -3f, -2f, -1f, 0f), ToneEqualGeometry.BAND_CENTERS)
    }

    @Test
    fun toneEqualFieldsAreSplitIntoTheDesktopTabs() {
        assertEquals(listOf("simple", "advanced", "masking"), ModuleLayouts.TE_PAGES)
        val byPage = ModuleLayouts.TONE_EQUAL.groupBy { it.page }
        assertEquals(9, byPage["simple"]!!.size)
        assertEquals(listOf("teSmoothing", "teExposureBoost", "teContrastBoost"), byPage["advanced"]!!.map { it.id })
        assertEquals(
            listOf("teMethod", "teDetails", "teIterations", "teBlending", "teFeathering", "teQuantization"),
            byPage["masking"]!!.map { it.id },
        )
        assertTrue(ModuleLayouts.TONE_EQUAL.all { it.page != null })
    }
}
