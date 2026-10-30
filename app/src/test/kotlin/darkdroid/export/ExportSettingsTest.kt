// SPDX-License-Identifier: GPL-3.0-or-later
package darkdroid.export

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ExportSettingsTest {
    @Test
    fun defaultsAreDarktables() {
        val options = ExportSettings().toOptions()
        assertEquals("jpeg", options.format)
        assertEquals(listOf("quality" to "95", "subsample" to "0"), options.settings)
        assertEquals(0, options.maxWidth)
        assertEquals(0, options.maxHeight)
        assertFalse(options.isScaling)
        assertEquals(1.0, options.scaleFactor, 0.0)
        assertFalse(options.upscale)
        assertFalse(options.highQuality)
        assertEquals(-1, options.iccType)
        assertEquals(4, options.iccIntent)
        assertEquals("\$(FILE_FOLDER)/darktable_exported/\$(FILE_NAME)", options.pattern)
    }

    @Test
    fun formatValuesAreKeptPerFormatAndCompletedWithDefaults() {
        val settings = ExportSettings(format = ExportFormat.TIFF).withValue("bpp", "16")
            .copy(format = ExportFormat.PNG).withValue("compression", "9")
        assertEquals(mapOf("bpp" to "16"), settings.values(ExportFormat.TIFF))
        assertEquals(listOf("bpp" to "8", "compression" to "9"), settings.toOptions().settings)
        assertEquals(
            listOf("bpp" to "16", "compress" to "2", "compresslevel" to "6", "shortfile" to "FALSE"),
            settings.copy(format = ExportFormat.TIFF).toOptions().settings,
        )
    }

    @Test
    fun valuesTheModuleWouldRejectFallBackToTheDefault() {
        val settings = ExportSettings().withValue("quality", "101").withValue("subsample", "9")
        assertEquals(listOf("quality" to "95", "subsample" to "0"), ExportFormat.JPEG.resolve(settings.values()))
        assertEquals(listOf("quality" to "5", "subsample" to "4"),
            ExportSettings().withValue("quality", "5").withValue("subsample", "4").toOptions().settings)
    }

    @Test
    fun invalidFormatValuesBlockTheExport() {
        assertEquals("Quality must be 5 to 100", ExportSettings().withValue("quality", "101").problem())
        assertEquals("Quality must be 5 to 100", ExportSettings().withValue("quality", "").problem())
        assertEquals("Chroma subsampling is not valid", ExportSettings().withValue("subsample", "9").problem())
        // Only the chosen format's values count.
        assertNull(ExportSettings().withValue("quality", "101").copy(format = ExportFormat.PNG).problem())
    }

    @Test
    fun upscaleWithOneBoundLiftsTheOtherToAHundredTimes() {
        val width = ExportSettings(maxWidth = 2000, upscale = true).toOptions()
        assertEquals(2000, width.maxWidth)
        assertEquals(200000, width.maxHeight)
        val height = ExportSettings(maxHeight = 1500, upscale = true).toOptions()
        assertEquals(150000, height.maxWidth)
        assertEquals(1500, height.maxHeight)
        val both = ExportSettings(maxWidth = 10, maxHeight = 20, upscale = true).toOptions()
        assertEquals(10, both.maxWidth)
        assertEquals(20, both.maxHeight)
        assertEquals(0, ExportSettings(maxHeight = 1500).toOptions().maxWidth)
    }

    @Test
    fun upscaleIsOffWithoutABoundUnlessScaling() {
        assertFalse(ExportSettings(upscale = true).toOptions().upscale)
        assertTrue(ExportSettings(upscale = true, maxWidth = 5).toOptions().upscale)
        assertTrue(ExportSettings(upscale = true, sizeMode = SizeMode.SCALE).toOptions().upscale)
    }

    @Test
    fun scalingPassesTheParsedFactorCappedAtAHundred() {
        val half = ExportSettings(sizeMode = SizeMode.SCALE, scale = "1/2", maxWidth = 800).toOptions()
        assertTrue(half.isScaling)
        assertEquals(0.5, half.scaleFactor, 0.0)
        assertEquals(800, half.maxWidth)
        assertEquals(100.0, ExportSettings(sizeMode = SizeMode.SCALE, scale = "250").toOptions().scaleFactor, 0.0)
        assertEquals(1.0, ExportSettings(scale = "1/2").toOptions().scaleFactor, 0.0)
    }

    @Test
    fun problemsAreReportedAndBlockTheOptions() {
        assertNull(ExportSettings().problem())
        assertNotNull(ExportSettings(maxWidth = -1).problem())
        assertNotNull(ExportSettings(maxHeight = ExportSettings.MAX_DIMENSION + 1).problem())
        assertNotNull(ExportSettings(sizeMode = SizeMode.SCALE, scale = "-2").problem())
        assertNull(ExportSettings(scale = "-2").problem())
        assertNotNull(ExportSettings(pattern = " ").problem())
        assertNotNull(ExportSettings(pattern = "a\nb").problem())
        assertNotNull(ExportSettings(pattern = "a".repeat(1025)).problem())
        assertTrue(runCatching { ExportSettings(pattern = "").toOptions() }.isFailure)
    }

    @Test
    fun theScaleParsesLikeDarktable() {
        assertEquals(0.5, ScaleFactor.parse("0.5"), 0.0)
        assertEquals(2.5, ScaleFactor.parse("2,5"), 0.0)
        assertEquals(0.5, ScaleFactor.parse("1/2"), 0.0)
        assertEquals(1.0 / 3, ScaleFactor.parse("/3"), 1e-12)
        assertEquals(0.75, ScaleFactor.parse("1.5/2"), 0.0)
        assertEquals(1.0, ScaleFactor.parse(""), 0.0)
        assertEquals(1.0, ScaleFactor.parse("abc"), 0.0)
        assertEquals(3.0, ScaleFactor.parse(" 3x"), 0.0)
        assertEquals(2.0, ScaleFactor.parse("2/0"), 0.0)
        assertEquals(-2.0, ScaleFactor.parse("-2"), 0.0)
        assertEquals(1000.0, ScaleFactor.parse("1e3"), 0.0)
    }

    @Test
    fun formatsMatchTheEngineAllowlist() {
        assertEquals(setOf("jpeg", "png", "tiff", "pdf", "ppm", "pfm"), ExportFormat.entries.map { it.module }.toSet())
        assertEquals(ExportFormat.PDF, ExportFormat.ofModule("pdf"))
        assertNull(ExportFormat.ofModule("webp"))
        for (format in ExportFormat.entries) {
            for (setting in format.settings) assertTrue("${format.module}.${setting.key}", setting.accepts(setting.default))
        }
    }

    @Test
    fun settingsAcceptOnlyWhatTheModuleStores() {
        val toggle = ExportFormat.TIFF.settings.first { it.key == "shortfile" }
        assertTrue(toggle.accepts("TRUE"))
        assertFalse(toggle.accepts("yes"))
        val title = ExportFormat.PDF.settings.first { it.key == "title" }
        assertTrue(title.accepts("My album"))
        assertFalse(title.accepts("a\u0000b"))
        assertFalse(title.accepts("x".repeat(129)))
        val dpi = ExportFormat.PDF.settings.first { it.key == "dpi" }
        assertFalse(dpi.accepts("0"))
        assertFalse(dpi.accepts("3.5"))
    }

    @Test
    fun tiffHidesTheCompressionLevelWhenUncompressed() {
        val level = ExportFormat.TIFF.settings.first { it.key == "compresslevel" }
        assertTrue(ExportFormat.TIFF.isVisible(level, emptyMap()))
        assertFalse(ExportFormat.TIFF.isVisible(level, mapOf("compress" to "0")))
        assertTrue(ExportFormat.JPEG.isVisible(ExportFormat.JPEG.settings[0], emptyMap()))
    }
}
