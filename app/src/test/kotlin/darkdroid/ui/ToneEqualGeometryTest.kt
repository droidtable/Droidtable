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
        assertEquals(ToneEqualGeometry.BINS, hist.size)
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
    fun evXMappingRoundTripsOverTheGraphRange() {
        for (ev in listOf(-8f, -6.5f, -4f, -1f, 0f)) {
            assertEquals(ev, ToneEqualGeometry.xToEv(ToneEqualGeometry.evToX(ev, 500f), 500f), 0.001f)
        }
        assertEquals(0f, ToneEqualGeometry.evToX(-8f, 500f), 0.001f)
        assertEquals(250f, ToneEqualGeometry.evToX(-4f, 500f), 0.001f)
        assertEquals(500f, ToneEqualGeometry.evToX(0f, 500f), 0.001f)
    }

    @Test
    fun graphHistogramRemapsTheExtendedOneOntoMinus8To0Ev() {
        val ext = IntArray(ToneEqualGeometry.BINS)
        ext[ToneEqualGeometry.evToBin(-9.5f)] = 3 // below the graph: clamps into the first bin
        ext[ToneEqualGeometry.evToBin(-4f)] = 5
        ext[ToneEqualGeometry.evToBin(3f)] = 2 // above the graph: clamps into the last bin
        val g = ToneEqualGeometry.graphHistogram(ext)
        assertEquals(ToneEqualGeometry.UI_SAMPLES, g.size)
        assertEquals(10, g.sum())
        assertEquals(3, g[0])
        assertEquals(2, g[ToneEqualGeometry.UI_SAMPLES - 1])
        assertEquals(5, g[ToneEqualGeometry.UI_SAMPLES / 2])
    }

    @Test
    fun decilesFindThe5And95PercentPositions() {
        val ext = IntArray(ToneEqualGeometry.BINS)
        ext[ToneEqualGeometry.evToBin(-9f)] = 10
        ext[ToneEqualGeometry.evToBin(-4f)] = 80
        ext[ToneEqualGeometry.evToBin(1f)] = 10
        val (first, last) = ToneEqualGeometry.deciles(ext)
        assertEquals(-9f, first, 0.05f)
        assertEquals(1f, last, 0.05f)
        assertTrue(first < -7.9f && last > -0.1f) // both overflow warnings would show
        val mid = IntArray(ToneEqualGeometry.BINS).also { it[ToneEqualGeometry.evToBin(-4f)] = 100 }
        val (f2, l2) = ToneEqualGeometry.deciles(mid)
        assertEquals(-4f, f2, 0.05f)
        assertEquals(-4f, l2, 0.05f)
    }

    @Test
    fun neutralBandsGiveAFlatCurveOnTheGroundLevel() {
        val factors = ToneEqualGeometry.solveFactors(List(9) { 0f }, ToneEqualGeometry.DEFAULT_SMOOTHING)!!
        val lut = ToneEqualGeometry.curveLut(factors, ToneEqualGeometry.DEFAULT_SMOOTHING)
        assertEquals(ToneEqualGeometry.UI_SAMPLES, lut.size)
        lut.forEach { assertEquals(0.5f, it, 0.01f) }
    }

    @Test
    fun theCurveFollowsTheNodes() {
        val bands = listOf(0f, 0f, 0.5f, 1f, 1f, 0.5f, 0f, -0.5f, -1f)
        val sigma = ToneEqualGeometry.DEFAULT_SMOOTHING
        val factors = ToneEqualGeometry.solveFactors(bands, sigma)!!
        // least squares through 9 nodes with 8 gaussians: close to every node, not exact
        ToneEqualGeometry.BAND_CENTERS.forEachIndexed { i, ev ->
            assertEquals(bands[i], kotlin.math.log2(ToneEqualGeometry.pixelCorrection(ev, factors, sigma)), 0.15f)
        }
        val lut = ToneEqualGeometry.curveLut(factors, sigma)
        assertTrue(lut[ToneEqualGeometry.UI_SAMPLES * 4 / 8] < 0.4f) // +1 EV at -4 EV is above the ground level
        assertTrue(lut.last() > 0.6f) // -1 EV at 0 EV is below it
        // the correction is clamped to [-2, +2] EV, so the curve stays inside the graph
        val extreme = ToneEqualGeometry.solveFactors(listOf(2f, -2f, 2f, -2f, 2f, -2f, 2f, -2f, 2f), 3f)
        extreme?.let { f -> ToneEqualGeometry.curveLut(f, 3f).forEach { assertTrue(it in 0f..1f) } }
    }

    @Test
    fun smoothingSliderShowsDesktopsLogScale() {
        assertEquals(0f, ToneEqualGeometry.smoothingToSlider(ToneEqualGeometry.DEFAULT_SMOOTHING), 1e-5f)
        assertEquals(1f, ToneEqualGeometry.smoothingToSlider(2f), 1e-5f) // sqrt2^2
        assertEquals(-1f, ToneEqualGeometry.smoothingToSlider(1f), 1e-5f)
        for (v in listOf(-2.33f, -1f, 0f, 0.5f, 1.67f)) {
            assertEquals(v, ToneEqualGeometry.smoothingToSlider(ToneEqualGeometry.sliderToSmoothing(v)), 1e-4f)
        }
    }

    @Test
    fun graphFrameLeavesRoomForLegendsAndGradients() {
        val f = ToneEqualGeometry.graphFrame(400f, 230f, line = 10f, pad = 4f, signWidth = 3f, yLabelWidth = 14f)
        assertEquals(18f, f.left, 1e-4f) // line + 2 pad
        assertEquals(22f, f.top, 1e-4f) // line + 3 pad
        assertEquals(400f - 18f - (3f + 12f + 7f + 4f), f.width, 1e-4f)
        assertEquals(230f - 22f - 22f, f.height, 1e-4f) // 2 pad + line + pad below
        assertEquals(1f, ToneEqualGeometry.graphFrame(10f, 10f, 10f, 4f, 3f, 14f).width, 0f) // never collapses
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
    fun autoExposureBoostCentersTheDecilesOnTheFulcrum() {
        // half the population at -6 EV, half at -2 EV -> deciles (-6, -2)
        val hist = IntArray(ToneEqualGeometry.BINS)
        hist[ToneEqualGeometry.evToBin(-6f)] = 50
        hist[ToneEqualGeometry.evToBin(-2f)] = 50
        val eb = ToneEqualGeometry.autoExposureBoost(hist, 0f, 0f)
        assertTrue(eb in -16f..16f)
        // the compensated histogram shifts by exactly the boost
        val (fd, ld) = ToneEqualGeometry.deciles(ToneEqualGeometry.applyCompensation(hist, eb, 0f))
        assertEquals(-6f + eb, fd, 0.05f)
        assertEquals(-2f + eb, ld, 0.05f)
        // and its linear-domain mix now sits on the fulcrum: fd'*s2 + ld'*s1 = f*(s1+s2)
        val f = ToneEqualGeometry.exp2(ToneEqualGeometry.FULCRUM_EV)
        val s1 = f - ToneEqualGeometry.exp2(-7f)
        val s2 = ToneEqualGeometry.exp2(-1f) - f
        val mix = ToneEqualGeometry.exp2(fd) * s2 + ToneEqualGeometry.exp2(ld) * s1
        assertEquals(f * (s1 + s2), mix, 0.02f * f * (s1 + s2))
        // degenerate histogram: no change
        assertEquals(0.0, ToneEqualGeometry.autoExposureBoost(IntArray(ToneEqualGeometry.BINS), 0f, 0f).toDouble(), 0.0)
    }

    @Test
    fun autoContrastBoostMatchesThePortedFormulaAndSpreadsTheHistogram() {
        val hist = IntArray(ToneEqualGeometry.BINS)
        hist[ToneEqualGeometry.evToBin(-6f)] = 50
        hist[ToneEqualGeometry.evToBin(-2f)] = 50
        // with no current compensation the formula reduces to log2(mix / (f*span)) over the raw deciles
        val f = ToneEqualGeometry.exp2(ToneEqualGeometry.FULCRUM_EV)
        val s1 = f - ToneEqualGeometry.exp2(-7f)
        val s2 = ToneEqualGeometry.exp2(-1f) - f
        val (fdEv, ldEv) = ToneEqualGeometry.deciles(hist)
        val fdOld = ToneEqualGeometry.exp2(fdEv)
        val ldOld = ToneEqualGeometry.exp2(ldEv)
        val mix = fdOld * s2 + ldOld * s1
        val expected = kotlin.math.log2(mix / (f * (ldOld - fdOld)))
        val cb = ToneEqualGeometry.autoContrastBoost(hist, 0f, 0f, details = 0, feathering = 1f)
        assertEquals(expected, cb, 1e-4f)
        assertTrue(cb in -16f..16f)
        // applying the new contrast spreads the compensated deciles apart
        val (fd0, ld0) = ToneEqualGeometry.deciles(ToneEqualGeometry.applyCompensation(hist, 0f, 0f))
        val (fd1, ld1) = ToneEqualGeometry.deciles(ToneEqualGeometry.applyCompensation(hist, 0f, cb))
        assertTrue((ld1 - fd1) > (ld0 - fd0))
        // the EIGF heuristic reduces positive contrast for small feathering (details=4, feathering=1)
        val cbEigf = ToneEqualGeometry.autoContrastBoost(hist, 0f, 0f, details = 4, feathering = 1f)
        assertTrue(cbEigf < cb)
        // guided mode scales positive contrast up (details=2)
        val cbGuided = ToneEqualGeometry.autoContrastBoost(hist, 0f, 0f, details = 2, feathering = 1f)
        assertTrue(cbGuided > cb)
        // degenerate histogram: no change
        assertEquals(0.0, ToneEqualGeometry.autoContrastBoost(IntArray(ToneEqualGeometry.BINS), 0f, 0f, 0, 1f).toDouble(), 0.0)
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
