// SPDX-License-Identifier: GPL-3.0-or-later
package droidtable.settings

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class DisplayBacklightTest {
    private val preferences = ApplicationProvider.getApplicationContext<Context>()
        .getSharedPreferences("backlight-test", Context.MODE_PRIVATE)
    private val store = PreferencesAppSettingsStore(preferences)

    @Test
    fun anEmptyStoreUsesTheSystemDefault() {
        assertNull(store.displayBacklight)
    }

    @Test
    fun theChosenBacklightIsRemembered() {
        store.displayBacklight = 0.4f
        assertEquals(0.4f, PreferencesAppSettingsStore(preferences).displayBacklight)
        store.displayBacklight = DisplayBacklight.MAX
        assertEquals(DisplayBacklight.MAX, store.displayBacklight)
    }

    @Test
    fun clearingRestoresTheSystemDefault() {
        store.displayBacklight = 0.4f
        store.displayBacklight = null
        assertNull(PreferencesAppSettingsStore(preferences).displayBacklight)
    }

    @Test
    fun aDamagedValueFallsBackToTheSystemDefault() {
        preferences.edit().putFloat("displayBacklight", 0f).commit() // below the slider's minimum
        assertNull(store.displayBacklight)
        preferences.edit().putFloat("displayBacklight", 1.5f).commit() // above full backlight
        assertNull(store.displayBacklight)
        preferences.edit().putFloat("displayBacklight", Float.NaN).commit()
        assertNull(store.displayBacklight)
        preferences.edit().putInt("displayBacklight", 3).commit() // wrong type
        assertNull(store.displayBacklight)
    }

    @Test
    fun theBlackPointPatchesRunFromBlackToWhiteWithoutGaps() {
        val patches = DisplayBacklight.BLACK_POINT_PATCHES
        assertEquals(0f, patches.first())
        assertEquals(1f, patches.last())
        assertTrue(patches.all { it in 0f..1f })
        assertEquals(patches.size, patches.distinct().size)
        assertTrue(patches.zipWithNext().all { (a, b) -> a < b })
    }

    @Test
    fun theSliderMapsLinearlyBetweenMinAndMax() {
        assertEquals(DisplayBacklight.MIN, DisplayBacklight.sliderToBrightness(0f))
        assertEquals(DisplayBacklight.MAX, DisplayBacklight.sliderToBrightness(1f))
        assertEquals(0.5f, DisplayBacklight.brightnessToSlider(DisplayBacklight.sliderToBrightness(0.5f)), 1e-6f)
        for (f in listOf(0f, 0.13f, 0.5f, 0.87f, 1f)) {
            assertEquals(f, DisplayBacklight.brightnessToSlider(DisplayBacklight.sliderToBrightness(f)), 1e-6f)
        }
        // out-of-range slider positions clamp instead of leaving the window range
        assertEquals(DisplayBacklight.MIN, DisplayBacklight.sliderToBrightness(-1f))
        assertEquals(DisplayBacklight.MAX, DisplayBacklight.sliderToBrightness(2f))
    }

    @Test
    fun clampAndSanitizeAgreeOnTheValidRange() {
        assertEquals(DisplayBacklight.MIN, DisplayBacklight.clamp(-1f))
        assertEquals(DisplayBacklight.MAX, DisplayBacklight.clamp(2f))
        assertEquals(0.5f, DisplayBacklight.clamp(0.5f))
        assertNull(DisplayBacklight.sanitize(null))
        assertNull(DisplayBacklight.sanitize(Float.NaN))
        assertNull(DisplayBacklight.sanitize(DisplayBacklight.MIN - 0.01f))
        assertNull(DisplayBacklight.sanitize(DisplayBacklight.MAX + 0.01f))
        assertEquals(0.5f, DisplayBacklight.sanitize(0.5f))
    }
}
