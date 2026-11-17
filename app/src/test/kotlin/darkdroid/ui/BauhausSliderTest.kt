// SPDX-License-Identifier: GPL-3.0-or-later
package darkdroid.ui

import darkdroid.storage.ModuleLayouts
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BauhausSliderTest {

    @Test
    fun fractionAndValueAtAreInverseAndClamped() {
        val r = -4f..4f
        assertEquals(0.5f, BauhausSliderGeometry.fraction(0f, r), 1e-6f)
        assertEquals(0.75f, BauhausSliderGeometry.fraction(2f, r), 1e-6f)
        assertEquals(1f, BauhausSliderGeometry.fraction(9f, r), 0f)
        assertEquals(0f, BauhausSliderGeometry.fraction(-9f, r), 0f)
        assertEquals(2f, BauhausSliderGeometry.valueAt(150f, 200f, r), 1e-5f)
        assertEquals(-4f, BauhausSliderGeometry.valueAt(-20f, 200f, r), 0f)
        assertEquals(4f, BauhausSliderGeometry.valueAt(500f, 200f, r), 0f)
        assertEquals(-4f, BauhausSliderGeometry.valueAt(10f, 0f, r), 0f) // no width yet
        assertEquals(0f, BauhausSliderGeometry.fraction(1f, 1f..1f), 0f) // empty range
        // a NaN value must not reach ProgressBarRangeInfo (it throws "current must not be NaN")
        assertEquals(0f, BauhausSliderGeometry.fraction(Float.NaN, r), 0f)
        androidx.compose.ui.semantics.ProgressBarRangeInfo(BauhausSliderGeometry.fraction(Float.NaN, r), 0f..1f)
    }

    @Test
    fun theFillStartsAtZeroClampedIntoTheSlider() {
        assertEquals(0.5f, BauhausSliderGeometry.originFraction(-2f..2f), 1e-6f)
        assertEquals(0f, BauhausSliderGeometry.originFraction(1f..20f), 0f)
        assertEquals(1f, BauhausSliderGeometry.originFraction(-20f..-1f), 0f)
    }

    @Test
    fun theRangeIsTheSoftRangeWidenedToTheValueInsideTheHardRange() {
        assertEquals(-4f..4f, BauhausSliderGeometry.range(1f, -4f, 4f, -16f, 16f))
        assertEquals(-4f..6f, BauhausSliderGeometry.range(6f, -4f, 4f, -16f, 16f))
        assertEquals(-16f..4f, BauhausSliderGeometry.range(-30f, -4f, 4f, -16f, 16f))
    }

    @Test
    fun textIsSignedWhenTheHardRangeSpansZero() {
        val before = java.util.Locale.getDefault()
        try {
            java.util.Locale.setDefault(java.util.Locale.US)
            assertEquals("+0.50 EV", BauhausSliderGeometry.format(0.5f, 2, " EV", -16f, 16f))
            assertEquals("-1.25 EV", BauhausSliderGeometry.format(-1.25f, 2, " EV", -16f, 16f))
            assertEquals("+0.00", BauhausSliderGeometry.format(0f, 2, "", -2.33f, 1.67f))
            assertEquals("5.0%", BauhausSliderGeometry.format(5f, 1, "%", 0f, 100f))
        } finally {
            java.util.Locale.setDefault(before)
        }
    }

    @Test
    fun formatAlwaysUsesADotDecimalSeparator() {
        val before = java.util.Locale.getDefault()
        try {
            java.util.Locale.setDefault(java.util.Locale.GERMANY) // decimal comma
            assertEquals("+1.50 EV", BauhausSliderGeometry.format(1.5f, 2, " EV", -16f, 16f))
            assertEquals("5.0%", BauhausSliderGeometry.format(5f, 1, "%", 0f, 100f))
        } finally {
            java.util.Locale.setDefault(before)
        }
    }

    @Test
    fun bleedWidensByBothSidesUnlessUnbounded() {
        assertEquals(1024, bleedWidth(1000, 12))
        assertEquals(androidx.compose.ui.unit.Constraints.Infinity, bleedWidth(androidx.compose.ui.unit.Constraints.Infinity, 12))
    }

    @Test
    fun theCompensationSlidersUseDesktopsSoftRanges() {
        assertEquals(-4f, ModuleLayouts.TE_EXPOSURE_BOOST.softMin, 0f)
        assertEquals(4f, ModuleLayouts.TE_EXPOSURE_BOOST.softMax, 0f)
        assertEquals(-2f, ModuleLayouts.TE_CONTRAST_BOOST.softMin, 0f)
        assertEquals(2f, ModuleLayouts.TE_CONTRAST_BOOST.softMax, 0f)
        assertEquals(2, ModuleLayouts.TE_EXPOSURE_BOOST.decimals)
    }

    @Test
    fun onlyTapsOnTheValueTextOpenNumericEntry() {
        // value text starts at x = 200, the text line ends at y = 20, 24 px slop
        assertTrue(BauhausSliderGeometry.isValueTap(250f, 10f, 200f, 20f, 24f))
        assertTrue(BauhausSliderGeometry.isValueTap(180f, 10f, 200f, 20f, 24f)) // inside the slop
        assertFalse(BauhausSliderGeometry.isValueTap(170f, 10f, 200f, 20f, 24f)) // on the label
        assertFalse(BauhausSliderGeometry.isValueTap(250f, 25f, 200f, 20f, 24f)) // on the baseline
        assertFalse(BauhausSliderGeometry.isValueTap(250f, 10f, -1f, 20f, 24f)) // nothing drawn yet / disabled
    }
}
