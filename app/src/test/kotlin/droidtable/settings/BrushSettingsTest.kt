// SPDX-License-Identifier: GPL-3.0-or-later
package droidtable.settings

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** darktable's brush mask preferences (Roadmap_mask.md M3b): values, defaults and the store. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class BrushSettingsTest {
    private val preferences = ApplicationProvider.getApplicationContext<Context>()
        .getSharedPreferences("brush-test", Context.MODE_PRIVATE)
    private val store = PreferencesAppSettingsStore(preferences)

    @Test
    fun theDefaultsAreDarktables() {
        assertEquals(BrushPressure.OFF, store.brushPressure)
        assertEquals(BrushSmoothing.MEDIUM, store.brushSmoothing)
    }

    @Test
    fun theChoicesAreRemembered() {
        store.brushPressure = BrushPressure.HARDNESS_REL
        store.brushSmoothing = BrushSmoothing.HIGH
        val reopened = PreferencesAppSettingsStore(preferences)
        assertEquals(BrushPressure.HARDNESS_REL, reopened.brushPressure)
        assertEquals(BrushSmoothing.HIGH, reopened.brushSmoothing)
    }

    @Test
    fun aDamagedValueFallsBackToTheDefault() {
        preferences.edit().putString("brushPressure", "nonsense").putString("brushSmoothing", "").commit()
        assertEquals(BrushPressure.DEFAULT, store.brushPressure)
        assertEquals(BrushSmoothing.DEFAULT, store.brushSmoothing)
        preferences.edit().putInt("brushPressure", 3).commit() // wrong type
        assertEquals(BrushPressure.DEFAULT, store.brushPressure)
    }

    @Test
    fun valuesAndFactorsMatchDarktable() {
        // darktableconfig.xml's option strings and brush.c's smoothing factors
        assertEquals(
            listOf("off", "hardness (relative)", "hardness (absolute)", "opacity (relative)", "opacity (absolute)", "brush size (relative)"),
            BrushPressure.entries.map { it.value },
        )
        assertEquals(listOf(0.0025f, 0.01f, 0.04f), BrushSmoothing.entries.map { it.factor })
        for (p in BrushPressure.entries) assertEquals(p, BrushPressure.ofValue(p.value))
        for (s in BrushSmoothing.entries) assertEquals(s, BrushSmoothing.ofValue(s.value))
    }
}
