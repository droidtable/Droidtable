// SPDX-License-Identifier: GPL-3.0-or-later
package droidtable.settings

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Settings > "Slider style": the stored choice, its default and damaged values. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SliderStyleTest {
    private val preferences = ApplicationProvider.getApplicationContext<Context>()
        .getSharedPreferences("slider-style-test", Context.MODE_PRIVATE)
    private val store = PreferencesAppSettingsStore(preferences)

    @Test
    fun theScrollerIsTheDefaultAndTheChoiceIsRemembered() {
        assertEquals(SliderStyle.SCROLLER, SliderStyle.DEFAULT)
        assertEquals(SliderStyle.SCROLLER, store.sliderStyle)
        store.sliderStyle = SliderStyle.SLIDER
        assertEquals(SliderStyle.SLIDER, PreferencesAppSettingsStore(preferences).sliderStyle)
        store.sliderStyle = SliderStyle.SCROLLER
        assertEquals(SliderStyle.SCROLLER, store.sliderStyle)
    }

    @Test
    fun aDamagedValueFallsBackToTheDefault() {
        preferences.edit().putString("sliderStyle", "nonsense").commit()
        assertEquals(SliderStyle.DEFAULT, store.sliderStyle)
        preferences.edit().putInt("sliderStyle", 1).commit()
        assertEquals(SliderStyle.DEFAULT, store.sliderStyle)
    }

    @Test
    fun ofValueRoundTripsTheStoredValues() {
        assertEquals(SliderStyle.SLIDER, SliderStyle.ofValue("slider"))
        assertEquals(SliderStyle.SCROLLER, SliderStyle.ofValue("scroller"))
        assertNull(SliderStyle.ofValue(null))
        assertNull(SliderStyle.ofValue("wheel"))
        // the labels shown in the settings dialog
        assertEquals("Slider", SliderStyle.SLIDER.label)
        assertEquals("Scroller", SliderStyle.SCROLLER.label)
    }
}
