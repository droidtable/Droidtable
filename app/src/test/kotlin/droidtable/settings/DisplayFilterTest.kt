// SPDX-License-Identifier: GPL-3.0-or-later
package droidtable.settings

import android.content.Context
import android.provider.Settings
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class DisplayFilterTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val resolver = context.contentResolver

    @Test
    fun theAospNightLightKeyIsPickedUpFromTheSecureTable() {
        Settings.Secure.putInt(resolver, DisplayFilter.NIGHT_DISPLAY_ACTIVATED, 1)
        assertTrue(DisplayFilter.activeColorShift(resolver))
        Settings.Secure.putInt(resolver, DisplayFilter.NIGHT_DISPLAY_ACTIVATED, 0)
        assertFalse(DisplayFilter.activeColorShift(resolver))
    }

    @Test
    fun absentKeysReadAsOff() {
        // Robolectric resets the sandbox per test, so no activation key was ever set
        assertNull(Settings.Secure.getString(resolver, DisplayFilter.NIGHT_DISPLAY_ACTIVATED))
        assertFalse(DisplayFilter.activeColorShift(resolver))
    }

    @Test
    fun curatedKeysAndOemFragmentsAreDetected() {
        for (key in listOf(
            "night_display_activated", "night_light_enabled", "blue_light_filter", "blue_light_filter_enabled",
            "eye_comfort_shield", "reading_mode", "accessibility_display_daltonizer_enabled",
            "accessibility_display_inversion_enabled", "some_oem_eye_comfort_enabled",
        )) {
            assertTrue(key, DisplayFilter.anyColorShiftActive(mapOf(key to "1")))
            assertTrue(key, DisplayFilter.anyColorShiftActive(mapOf(key to "true")))
            assertFalse(key, DisplayFilter.anyColorShiftActive(mapOf(key to "0")))
        }
    }

    @Test
    fun siblingKeysOfAConfiguredFilterDoNotFalsePositive() {
        // set whenever Night Light is merely configured, not while it is active
        val configuredButOff = mapOf(
            "night_display_auto_mode" to "1",
            "night_display_color_temperature" to "2596",
            "night_display_custom_start_time" to "81000000",
        )
        assertFalse(DisplayFilter.anyColorShiftActive(configuredButOff))
        assertFalse(DisplayFilter.anyColorShiftActive(emptyMap()))
        assertFalse(DisplayFilter.anyColorShiftActive(mapOf("screen_brightness" to "200", "font_scale" to "1")))
    }

    @Test
    fun truthyValuesAreOneOrTrue() {
        assertTrue(DisplayFilter.isTruthy("1"))
        assertTrue(DisplayFilter.isTruthy("true"))
        assertTrue(DisplayFilter.isTruthy("TRUE"))
        assertFalse(DisplayFilter.isTruthy("0"))
        assertFalse(DisplayFilter.isTruthy("2596"))
        assertFalse(DisplayFilter.isTruthy(null))
    }

    @Test
    fun theWarningAppearsOnlyWhileAColorShiftIsActive() {
        assertNull(DisplayFilter.warning(false))
        val text = DisplayFilter.warning(true)
        assertNotNull(text)
        assertTrue(text!!.contains("blue light"))
        assertTrue(text.contains("editing"))
    }
}
