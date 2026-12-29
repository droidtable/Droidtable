// SPDX-License-Identifier: GPL-3.0-or-later
package droidtable.ui

import droidtable.storage.ModuleLayouts
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ScrollerTest {

    @Test
    fun theWindowShowsAThirdOfTheRangeAcrossTheWidth() {
        // exposure: hard range -3..4 EV, so the window spans 7/3 EV
        assertEquals(7f / 3f, ScrollerGeometry.windowSpan(-3f, 4f), 1e-6f)
        assertEquals(300f / (7f / 3f), ScrollerGeometry.pxPerUnit(300f, -3f, 4f), 1e-4f)
        assertEquals(0f, ScrollerGeometry.pxPerUnit(0f, -3f, 4f), 0f) // no width yet
        assertEquals(0f, ScrollerGeometry.pxPerUnit(300f, 1f, 1f), 0f) // empty range
    }

    @Test
    fun aDragScrollsTheScaleUnderTheCenterMarkerAndStopsAtTheEnds() {
        val w = 300f
        val ppu = ScrollerGeometry.pxPerUnit(w, -3f, 4f)
        // dragging left (dx < 0) raises the value: the scale follows the finger
        assertEquals(1f, ScrollerGeometry.dragValue(0f, -ppu, w, -3f, 4f), 1e-5f)
        // dragging right lowers it
        assertEquals(-1f, ScrollerGeometry.dragValue(0f, ppu, w, -3f, 4f), 1e-5f)
        // clamped at the hard range's ends, no wrapping
        assertEquals(4f, ScrollerGeometry.dragValue(3.9f, -1000f, w, -3f, 4f), 0f)
        assertEquals(-3f, ScrollerGeometry.dragValue(-2.9f, 1000f, w, -3f, 4f), 0f)
        // no width yet: the value stays
        assertEquals(1f, ScrollerGeometry.dragValue(1f, -50f, 0f, -3f, 4f), 0f)
    }

    @Test
    fun aGestureAccumulatesFromTheDragStartValueNotFromTheLastDraft() {
        // the composable captures the value at the drag start and feeds it to dragValue on every event; the
        // values must grow linearly with the finger, not run away (regression: using the last draft as the
        // base made the scale run through the whole range on one drag)
        val w = 300f
        val ppu = ScrollerGeometry.pxPerUnit(w, -3f, 4f)
        val start = 0f
        val events = listOf(-50f, -100f, -150f, -200f)
        val values = events.map { ScrollerGeometry.dragValue(start, it, w, -3f, 4f) }
        assertEquals(events.map { -it / ppu }, values)
        // and each event moves the value by exactly the finger's delta (dragging left raises the value)
        for (i in 1 until events.size) {
            assertEquals(-(events[i] - events[i - 1]) / ppu, values[i] - values[i - 1], 1e-5f)
        }
    }

    @Test
    fun niceStepUpPicksTheSmallestOneTwoFiveValue() {
        assertEquals(0.05f, ScrollerGeometry.niceStepUp(0.0486f), 1e-7f)
        assertEquals(0.5f, ScrollerGeometry.niceStepUp(0.389f), 1e-6f)
        assertEquals(0.001f, ScrollerGeometry.niceStepUp(0.001f), 0f)
        assertEquals(1f, ScrollerGeometry.niceStepUp(0.999f), 0f)
        assertEquals(2f, ScrollerGeometry.niceStepUp(1.2f), 0f)
        assertEquals(5f, ScrollerGeometry.niceStepUp(4.2f), 0f)
        assertEquals(10f, ScrollerGeometry.niceStepUp(9.9f), 0f)
        assertEquals(0.02f, ScrollerGeometry.niceStepUp(0.0139f), 1e-7f)
        assertEquals(0f, ScrollerGeometry.niceStepUp(0f), 0f)
    }

    @Test
    fun theSnapStepIsTheDisplayPrecisionOrFortyEighthOfTheWindowRoundedNicely() {
        val exposure = ModuleLayouts.EXPOSURE
        // 10^-3 = 0.001 EV display precision, window 7/3 EV over 48 steps = 0.0486 -> nice 0.05
        assertEquals(0.05f, ScrollerGeometry.step(exposure.min, exposure.max, exposure.decimals, exposure.displayScale), 1e-7f)
        // black level -0.1..0.1: window 0.0667/48 = 0.00139 -> nice 0.002 (above the 0.001 precision)
        val black = ModuleLayouts.EXPOSURE_BLACK
        assertEquals(0.002f, ScrollerGeometry.step(black.min, black.max, black.decimals, black.displayScale), 1e-7f)
        // a narrow range: the window over 48 steps (6.9e-5) is finer than the 0.001 display precision, which is kept
        assertEquals(0.001f, ScrollerGeometry.step(0f, 0.01f, 3, 1f), 1e-9f)
    }

    @Test
    fun snappingAlignsToZeroWhenTheRangeSpansItAndClamps() {
        val step = 0.05f
        assertEquals(0.05f, ScrollerGeometry.snap(0.026f, step, -3f, 4f), 1e-6f)
        assertEquals(0f, ScrollerGeometry.snap(0.024f, step, -3f, 4f), 1e-6f)
        assertEquals(-0.05f, ScrollerGeometry.snap(-0.04f, step, -3f, 4f), 1e-6f)
        assertEquals(4f, ScrollerGeometry.snap(3.99f, step, -3f, 4f), 0f) // rounds to 4, stays inside
        assertEquals(-3f, ScrollerGeometry.snap(-3.2f, step, -3f, 4f), 0f)
        // a range not spanning 0 anchors at its min
        assertEquals(0.4f, ScrollerGeometry.snap(0.39f, 0.2f, 0.2f, 0.9f), 1e-6f)
        assertEquals(0.2f, ScrollerGeometry.snap(0.21f, 0.2f, 0.2f, 0.9f), 1e-6f)
        // no step: just clamped
        assertEquals(0.7f, ScrollerGeometry.snap(0.7f, 0f, 0.2f, 0.9f), 0f)
    }

    @Test
    fun theTickIntervalIsANiceValueWithAboutSixMajorTicksPerWindow() {
        // exposure window 7/3 EV over 6 = 0.389 -> 0.5 EV
        assertEquals(0.5f, ScrollerGeometry.tickInterval(-3f, 4f, 1f), 1e-6f)
        // black level window 0.0667 over 6 = 0.0111 -> 0.02
        assertEquals(0.02f, ScrollerGeometry.tickInterval(-0.1f, 0.1f, 1f), 1e-6f)
        // a degree slider (primaries hue, radians with displayScale 57.3): the ticks are whole 5 deg over the
        // +-20 deg soft range (display range 40 deg, window 13.3 deg over 6 = 2.2 -> 5 deg)
        val deg = 57.2957795f
        val hueSoft = Math.toRadians(20.0).toFloat()
        assertEquals(5f, ScrollerGeometry.tickInterval(-hueSoft, hueSoft, deg) * deg, 1e-2f)
    }

    @Test
    fun ticksAreZeroAlignedMajorsWithMinorsInTheVisibleWindowOnly() {
        val w = 300f
        val interval = 0.5f
        val half = ScrollerGeometry.windowSpan(-3f, 4f) / 2f // 7/6
        val ticks = ScrollerGeometry.ticks(w, -3f, 4f, -half, half, interval)
        val majors = ticks.filter { it.second }.map { it.first }
        // the window around 0 spans -1.1667..1.1667: majors at -1, -0.5, 0, 0.5, 1
        assertEquals(listOf(-1f, -0.5f, 0f, 0.5f, 1f), majors)
        // minors at 0.1: 5 per major interval, all inside the window (float compare with tolerance)
        val minors = ticks.filter { !it.second }.map { it.first }
        fun near(v: Float) = minors.any { kotlin.math.abs(it - v) < 1e-5f }
        assertTrue(near(-0.9f) && near(0.1f) && near(1.1f))
        assertFalse(near(1.2f)) // outside the window
        // a window away from 0 keeps the same zero alignment: value 3.5, window 3.5 +- 7/6
        val shifted = ScrollerGeometry.ticks(w, -3f, 4f, 3.5f - half, 3.5f + half, interval).filter { it.second }.map { it.first }
        assertEquals(listOf(2.5f, 3f, 3.5f, 4f), shifted) // 4 clamped by the window's to = min(4.67, 4)
        // no room for minors (narrow width): only majors
        val dense = ScrollerGeometry.ticks(30f, -3f, 4f, -half, half, interval)
        assertTrue(dense.all { it.second })
    }

    @Test
    fun theCylinderFadesTicksTowardTheEdges() {
        assertEquals(1f, ScrollerGeometry.cylinderFactor(0f, 150f), 0f)
        assertEquals(0.6f, ScrollerGeometry.cylinderFactor(150f, 150f), 1e-6f)
        assertEquals(0.6f, ScrollerGeometry.cylinderFactor(500f, 150f), 1e-6f) // clamped
        assertEquals(0.9f, ScrollerGeometry.cylinderFactor(75f, 150f), 1e-6f)
        assertEquals(1f, ScrollerGeometry.cylinderFactor(10f, 0f), 0f)
    }

    @Test
    fun theValueTextAndTickLabelsAreBauhausFormatted() {
        val e = ModuleLayouts.EXPOSURE
        assertEquals("+1.250", ScrollerGeometry.format(1.25f, e.decimals, e.displayScale, e.displayOffset, e.min, e.max))
        assertEquals("-0.500", ScrollerGeometry.format(-0.5f, e.decimals, e.displayScale, e.displayOffset, e.min, e.max))
        assertEquals("+0.000", ScrollerGeometry.format(0f, e.decimals, e.displayScale, e.displayOffset, e.min, e.max))
        // tick labels use the interval's decimals: 0.5 EV -> one decimal
        assertEquals("+0.5", ScrollerGeometry.tickLabel(0.5f, 0.5f, e.displayScale, e.displayOffset, e.min, e.max))
        assertEquals("-1.0", ScrollerGeometry.tickLabel(-1f, 0.5f, e.displayScale, e.displayOffset, e.min, e.max))
        assertEquals("2", ScrollerGeometry.tickLabel(2f, 2f, 1f, 0f, 0f, 10f)) // no sign when the range starts at 0 (min*max not < 0)
    }

    @Test
    fun allSlidersOfTheExposureVignetteAndNlmeansModulesOptIntoTheScroller() {
        // the exposure module's float sliders: the EV slider and the black level correction (the two
        // "compensate" fields are toggles and stay switches)
        assertTrue(ModuleLayouts.EXPOSURE.id in SCROLLER_FIELD_IDS)
        assertTrue(ModuleLayouts.EXPOSURE_BLACK.id in SCROLLER_FIELD_IDS)
        assertFalse(ModuleLayouts.EXPOSURE_COMPENSATE_BIAS.id in SCROLLER_FIELD_IDS)
        assertFalse(ModuleLayouts.EXPOSURE_COMPENSATE_HILITE.id in SCROLLER_FIELD_IDS)
        // every vignette slider field (all VIGNETTE fields except the autoratio toggle and the dithering combobox)
        val vigSliders = ModuleLayouts.VIGNETTE.filter { !it.toggle && it.choices == null }.map { it.id }
        assertEquals(8, vigSliders.size)
        assertTrue(vigSliders.all { it in SCROLLER_FIELD_IDS })
        assertFalse(ModuleLayouts.VIGNETTE_AUTORATIO.id in SCROLLER_FIELD_IDS)
        assertFalse(ModuleLayouts.VIGNETTE_DITHERING.id in SCROLLER_FIELD_IDS)
        // all four astrophoto denoise sliders (the module has no toggles or comboboxes)
        assertEquals(4, ModuleLayouts.NLMEANS.size)
        assertTrue(ModuleLayouts.NLMEANS.all { it.id in SCROLLER_FIELD_IDS })
        // the scroller scrolls the whole hard range, so the default 0 EV sits mid-range and snaps to a step
        val e = ModuleLayouts.EXPOSURE
        assertEquals(e.neutral, ScrollerGeometry.snap(e.neutral, ScrollerGeometry.step(e.min, e.max, e.decimals, e.displayScale), e.min, e.max), 0f)
        assertTrue(e.min < e.neutral && e.neutral < e.max)
        // vignette's percent sliders snap to a nice step over their window (0..200 %: window 66.7, /48 = 1.39 -> 2 %)
        val s = ModuleLayouts.VIGNETTE_SCALE
        assertEquals(2f, ScrollerGeometry.step(s.min, s.max, s.decimals, s.displayScale), 1e-6f)
        // and the -1..1 sliders to 0.02 (window 0.667, /48 = 0.0139 -> 0.02)
        val b = ModuleLayouts.VIGNETTE_BRIGHTNESS
        assertEquals(0.02f, ScrollerGeometry.step(b.min, b.max, b.decimals, b.displayScale), 1e-6f)
        // the scroller spans the slider's soft range, not the hard one: nlmeans strength 0..100 (soft max) with
        // 0 decimals snaps to 1, although its hard range goes to 100000
        val nl = ModuleLayouts.NL_STRENGTH
        assertEquals(100f, nl.softMax)
        assertEquals(1f, ScrollerGeometry.step(0f, nl.softMax, nl.decimals, nl.displayScale), 0f)
        // and the percent luma/chroma (0..1 native, x100 display) to 0.01 native = 1 % display
        val luma = ModuleLayouts.NL_LUMA
        assertEquals(0.01f, ScrollerGeometry.step(luma.min, luma.max, luma.decimals, luma.displayScale), 1e-7f)
        // a primaries hue slider snaps to a clean 0.5 deg over its +-20 deg soft range (display window 40 deg
        // over 48 = 0.83 -> nice 1 ... no: 40/3/48 = 0.28 -> 0.5 deg), not to odd radian values
        val hue = ModuleLayouts.PRIM_RED_HUE
        val deg = 57.2957795f
        val hueSoft = Math.toRadians(20.0).toFloat()
        assertEquals(0.5f, ScrollerGeometry.step(-hueSoft, hueSoft, hue.decimals, deg) * deg, 1e-3f)
    }

    @Test
    fun allSlidersOfThePrimariesModuleOptInAndTheirGradientPositionsMapToValues() {
        // all 8 primaries sliders (tint/red/green/blue hue and purity); the module has no toggles or comboboxes
        assertEquals(8, ModuleLayouts.PRIMARIES.size)
        assertTrue(ModuleLayouts.PRIMARIES.all { it.id in SCROLLER_FIELD_IDS })
        // a gradient stop at position p is the value p over the scroller's range
        val r = -1f..1f
        assertEquals(-1f, ScrollerGeometry.positionToValue(0f, r), 0f)
        assertEquals(0f, ScrollerGeometry.positionToValue(0.5f, r), 0f)
        assertEquals(1f, ScrollerGeometry.positionToValue(1f, r), 0f)
        assertEquals(0.5f, ScrollerGeometry.positionToValue(0.75f, r), 1e-6f)
        assertEquals(-1f, ScrollerGeometry.positionToValue(-0.5f, r), 0f) // clamped
        assertEquals(1f, ScrollerGeometry.positionToValue(2f, r), 0f)
    }
}
