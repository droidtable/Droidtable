// SPDX-License-Identifier: GPL-3.0-or-later
package droidtable.ui

import droidtable.storage.ModuleLayouts
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ValueEntryTest {
    @Test
    fun parsesDisplayUnitsIntoTheHardRange() {
        assertEquals(0.25f, ValueEntry.parse("25", 0f, 1f, 100f)!!, 1e-6f) // percent
        assertEquals(0.125f, ValueEntry.parse(" 12,5 ", 0f, 1f, 100f)!!, 1e-6f) // decimal comma, spaces
        assertEquals(-3f, ValueEntry.parse("-3", -3f, 4f)!!, 0f) // range ends are allowed
        assertEquals(4f, ValueEntry.parse("4", -3f, 4f)!!, 0f)
        listOf("", "abc", "NaN", "Infinity", "-3.1", "4.1").forEach { assertNull(it, ValueEntry.parse(it, -3f, 4f)) }
    }

    @Test
    fun onlyNumberCharactersCanBeTyped() {
        listOf("", "1", "-3", "12,5", "0.25", "-", ".").forEach { assertTrue(it, ValueEntry.typeable(it)) }
        listOf("abc", "1a", "1e3", " 5", "+2", "NaN").forEach { assertFalse(it, ValueEntry.typeable(it)) }
    }

    @Test
    fun rangeTextIsInDisplayUnits() {
        assertEquals("Range: 0.0 to 100.0", ValueEntry.rangeText(0f, 1f, 100f))
        assertEquals("Range: -3.0 to 4.0", ValueEntry.rangeText(-3f, 4f))
        // bauhaus' slider offset: native 0..2 shows -100..+100 %
        assertEquals("Range: -100.0 to 100.0", ValueEntry.rangeText(0f, 2f, 100f, -100f))
        assertEquals(1.25f, ValueEntry.parse("25", 0f, 2f, 100f, -100f)!!, 1e-6f)
    }

    @Test
    fun everyModuleSliderReachesItsHardRangeBeyondTheSoftRange() {
        // numeric entry is available for all sliders; it goes through SliderModel.parseValue
        val hue = SliderModel(ModuleLayouts.PRIM_RED_HUE, 0f, enabled = true)
        assertEquals(Math.toRadians(90.0).toFloat(), hue.parseValue("90")!!, 1e-6f) // degrees, beyond the ±20° soft range
        assertNull(hue.parseValue("181"))
        val exposure = SliderModel(ModuleLayouts.EXPOSURE, 0f, enabled = true)
        assertEquals(-3f, exposure.parseValue("-3")!!, 0f)
    }
}
