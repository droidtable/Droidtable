// SPDX-License-Identifier: GPL-3.0-or-later
package darkdroid.export

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ExportSettingsStoreTest {
    private val preferences = ApplicationProvider.getApplicationContext<Context>()
        .getSharedPreferences("export-test", Context.MODE_PRIVATE)
    private val store = PreferencesExportSettingsStore(preferences)

    @Test
    fun anEmptyStoreLoadsDarktablesDefaults() {
        assertEquals(ExportSettings(), store.load())
    }

    @Test
    fun savedSettingsLoadBack() {
        val settings = ExportSettings(
            format = ExportFormat.TIFF,
            sizeMode = SizeMode.SCALE,
            maxWidth = 1920,
            maxHeight = 1080,
            scale = "1/2",
            upscale = true,
            highQuality = true,
            profile = ExportProfile.ADOBE_RGB,
            intent = ExportIntent.RELATIVE,
            pattern = "\$(FILE_FOLDER)/out/\$(FILE_NAME)_web",
            conflict = ConflictMode.OVERWRITE_IF_CHANGED,
        ).withValue("bpp", "16").copy(format = ExportFormat.PDF).withValue("title", "Holiday")
            .copy(format = ExportFormat.TIFF)
        store.save(settings)
        assertEquals(settings, PreferencesExportSettingsStore(preferences).load())
    }

    @Test
    fun damagedValuesFallBackToTheDefaults() {
        preferences.edit()
            .putString("format", "webp")
            .putString("size_mode", "HUGE")
            .putInt("max_width", -5)
            .putString("profile", "CMYK")
            .putString("pattern", "  ")
            .putString("conflict", "ASK")
            .putString("format.jpeg.quality", "500")
            .putString("format.png.bpp", "16")
            .apply()
        val loaded = store.load()
        assertEquals(ExportSettings(formatValues = mapOf(ExportFormat.PNG to mapOf("bpp" to "16"))), loaded)
    }
}
