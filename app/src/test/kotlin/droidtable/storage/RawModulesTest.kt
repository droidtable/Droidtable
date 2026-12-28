// SPDX-License-Identifier: GPL-3.0-or-later
package droidtable.storage

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The always-on RAW modules (rawprepare, demosaic, colorin, colorout): layouts, image options and desktop's GUI rules. */
class RawModulesTest {
    private fun hex(s: String) = ByteArray(s.length / 2) { s.substring(2 * it, 2 * it + 2).toInt(16).toByte() }

    // darktable 5.6.2's params of a Canon EOS R6 import (raw.pixls.us CC0 sample), decoded from its sidecar
    private val rawprepare = hex("480000002600000000000000000000000002000200020002b836000000000000")
    private val demosaic = hex("0000000000000000000000000500000001000000cdcc4c3e00000000713d8a3e00000000080000000000000000000000")

    private val bayer = ImageOptions(true, true, ImageOptions.Sensor.BAYER, false, false, false, setOf(11), false)

    @Test
    fun theLayoutsReadDarktablesParams() {
        assertEquals(listOf(512f, 512f, 512f, 512f), ModuleLayouts.RP_BLACK.map { ModuleLayouts.read(it, rawprepare) })
        assertEquals(14008f, ModuleLayouts.read(ModuleLayouts.RP_WHITE, rawprepare))
        assertEquals(0f, ModuleLayouts.read(ModuleLayouts.RP_FLAT_FIELD, rawprepare))
        assertEquals(ModuleLayouts.DM_RCD.toFloat(), ModuleLayouts.read(ModuleLayouts.DM_METHOD, demosaic))
        assertEquals(1f, ModuleLayouts.read(ModuleLayouts.DM_LMMSE_REFINE, demosaic))
        assertEquals(0.2f, ModuleLayouts.read(ModuleLayouts.DM_DUAL_THRESHOLD, demosaic))
        assertEquals(8f, ModuleLayouts.read(ModuleLayouts.DM_CS_ITERATIONS, demosaic))
        assertEquals(0f, ModuleLayouts.read(ModuleLayouts.DM_CS_ENABLED, demosaic))
    }

    @Test
    fun sixteenBitLevelsAreUnsignedAndClamped() {
        val high = ModuleLayouts.write(ModuleLayouts.RP_WHITE, rawprepare, 65535f)
        assertEquals(65535f, ModuleLayouts.read(ModuleLayouts.RP_WHITE, high))
        assertEquals(65535f, ModuleLayouts.read(ModuleLayouts.RP_WHITE, ModuleLayouts.write(ModuleLayouts.RP_WHITE, rawprepare, 70000f)))
        // the neighbours stay untouched
        val black = ModuleLayouts.write(ModuleLayouts.RP_BLACK[1], rawprepare, 600.4f)
        assertEquals(600f, ModuleLayouts.read(ModuleLayouts.RP_BLACK[1], black))
        assertEquals(512f, ModuleLayouts.read(ModuleLayouts.RP_BLACK[2], black))
        assertEquals(14008f, ModuleLayouts.read(ModuleLayouts.RP_WHITE, black))
    }

    @Test
    fun theProfileMenusFollowDarktablesRegistry() {
        assertEquals(21, ColorProfiles.INPUT.size)
        assertEquals("sRGB", ColorProfiles.INPUT[6].second)
        assertEquals("sRGB (web-safe)", ColorProfiles.WORK.first().second)
        assertEquals(listOf(1, 2, 3, 20, 4, 22, 23, 24, 25, 26, 21), ColorProfiles.WORK.map { it.first })
        assertEquals(ColorProfiles.WORK.map { it.first } + listOf(5, 6, 15), ColorProfiles.OUTPUT.map { it.first })
        assertEquals(ModuleLayouts.CI_SIZE, ModuleLayouts.CI_WORK.size)
        assertEquals(528, ModuleLayouts.CI_WORK.offset)
    }

    @Test
    fun parsesTheEngineOptions() {
        val text = "raw=1\ndemosaic=1\nsensor=xtrans\nmonochrome=0\nsraw=1\ngainmaps=1\ninput=10,11,12,99\nlabout=1\n"
        assertEquals(
            ImageOptions(true, true, ImageOptions.Sensor.XTRANS, false, true, true, setOf(10, 11, 12), true),
            ImageOptions.parse(text),
        )
        assertEquals(setOf<Int>(), ImageOptions.parse(text.replace("input=10,11,12,99", "input="))!!.inputProfiles)
        assertNull(ImageOptions.parse(null))
        assertNull(ImageOptions.parse(text.replace("sensor=xtrans", "sensor=foveon")))
        assertNull(ImageOptions.parse(text.replace("labout=1\n", "")))
        assertNull(ImageOptions.parse(text.replace("input=10", "input=x")))
    }

    private fun reader(vararg values: Pair<ModuleLayouts.Field, Float>): (ModuleLayouts.Field) -> Float =
        { f -> values.firstOrNull { it.first == f }?.second ?: f.neutral }

    private fun shown(options: ImageOptions?, vararg values: Pair<ModuleLayouts.Field, Float>) =
        ModuleLayouts.DEMOSAIC.filter { RawModules.visible(it, reader(*values), options) }

    @Test
    fun demosaicShowsDesktopsControlsPerMethodAndSensor() {
        // RCD on Bayer: color smoothing, match greens, capture sharpen toggle
        assertEquals(
            listOf(ModuleLayouts.DM_METHOD, ModuleLayouts.DM_COLOR_SMOOTHING, ModuleLayouts.DM_GREEN_EQ, ModuleLayouts.DM_CS_ENABLED),
            shown(bayer),
        )
        // PPG adds the edge threshold, LMMSE its refine steps, a dual method the threshold but no smoothing
        assertTrue(ModuleLayouts.DM_MEDIAN_THRESHOLD in shown(bayer, ModuleLayouts.DM_METHOD to 0f))
        assertTrue(ModuleLayouts.DM_LMMSE_REFINE in shown(bayer, ModuleLayouts.DM_METHOD to 6f))
        val dual = shown(bayer, ModuleLayouts.DM_METHOD to 2053f)
        assertTrue(ModuleLayouts.DM_DUAL_THRESHOLD in dual)
        assertFalse(ModuleLayouts.DM_COLOR_SMOOTHING in dual)
        // capture sharpen opens its controls; the sharp center only with a corner boost
        val capture = shown(bayer, ModuleLayouts.DM_CS_ENABLED to 1f)
        assertTrue(capture.containsAll(listOf(ModuleLayouts.DM_CS_ITERATIONS, ModuleLayouts.DM_CS_RADIUS, ModuleLayouts.DM_CS_THRESHOLD, ModuleLayouts.DM_CS_BOOST)))
        assertFalse(ModuleLayouts.DM_CS_CENTER in capture)
        assertTrue(ModuleLayouts.DM_CS_CENTER in shown(bayer, ModuleLayouts.DM_CS_ENABLED to 1f, ModuleLayouts.DM_CS_BOOST to 0.5f))
        // passthrough: nothing but the method
        assertEquals(listOf(ModuleLayouts.DM_METHOD), shown(bayer, ModuleLayouts.DM_METHOD to 4f, ModuleLayouts.DM_CS_ENABLED to 1f))
        // X-Trans: no match greens; a Bayer method counts as Markesteijn there
        val xtrans = bayer.copy(sensor = ImageOptions.Sensor.XTRANS)
        assertFalse(ModuleLayouts.DM_GREEN_EQ in shown(xtrans))
        assertEquals(ModuleLayouts.DM_MARKESTEIJN, RawModules.effectiveMethod(ModuleLayouts.DM_RCD, xtrans))
        assertEquals(ModuleLayouts.DM_RCD, RawModules.effectiveMethod(ModuleLayouts.DM_MARKESTEIJN, bayer))
        // 4-color Bayer: VNG4 and no capture sharpen
        val bayer4 = bayer.copy(sensor = ImageOptions.Sensor.BAYER4)
        assertEquals(listOf(ModuleLayouts.DM_METHOD), shown(bayer4))
        // a non-raw image shows nothing (desktop's "not applicable" page)
        assertEquals(emptyList<ModuleLayouts.Field>(), shown(bayer.copy(demosaic = false)))
    }

    @Test
    fun theMethodMenuListsTheSensorsMethods() {
        fun offered(options: ImageOptions?) = ModuleLayouts.DM_METHOD.values!!.filter { it !in RawModules.hiddenChoices(ModuleLayouts.DM_METHOD, 5, options) }
        assertEquals(listOf(0, 1, 2, 5, 6, 2053, 2049, 3, 4), offered(bayer))
        assertEquals(offered(bayer), offered(null))
        assertEquals(listOf(1024, 1025, 1026, 1028, 3074, 1027, 1029), offered(bayer.copy(sensor = ImageOptions.Sensor.XTRANS)))
        assertEquals(listOf(2, 3, 4), offered(bayer.copy(sensor = ImageOptions.Sensor.BAYER4)))
        assertEquals(listOf(ModuleLayouts.DM_MONO), offered(bayer.copy(sensor = ImageOptions.Sensor.MONO)))
        // shown but not selectable: desktop then re-flags the image monochrome
        assertTrue(ModuleLayouts.DM_PASSTHROUGH_MONOCHROME in ModuleLayouts.DM_METHOD.unselectable)
    }

    @Test
    fun theProfileMenusOfferTheImagesProfiles() {
        val input = RawModules.hiddenChoices(ModuleLayouts.CI_PROFILE, 11, bayer.copy(inputProfiles = setOf(11, 12)))
        assertEquals(setOf(9, 10, 13, 14), input)
        // not reported yet: only the chosen image profile
        assertEquals(setOf(9, 10, 12, 13, 14), RawModules.hiddenChoices(ModuleLayouts.CI_PROFILE, 11, null))
        assertEquals(emptySet<Int>(), RawModules.hiddenChoices(ModuleLayouts.CI_WORK, 4, bayer))
        assertEquals(setOf(5, 6), RawModules.hiddenChoices(ModuleLayouts.CO_PROFILE, 1, bayer))
        assertEquals(emptySet<Int>(), RawModules.hiddenChoices(ModuleLayouts.CO_PROFILE, 1, bayer.copy(labOutput = true)))
        // a profile already chosen stays shown
        assertEquals(setOf(6), RawModules.hiddenChoices(ModuleLayouts.CO_PROFILE, 5, bayer))
        assertEquals(ModuleLayouts.CI_FILENAME, RawModules.fileNameOf(ModuleLayouts.CI_PROFILE))
        assertEquals(ModuleLayouts.CO_FILENAME, RawModules.fileNameOf(ModuleLayouts.CO_PROFILE))
        assertNull(RawModules.fileNameOf(ModuleLayouts.CI_NORMALIZE))
    }

    @Test
    fun rawprepareFollowsTheSensorsBlackLevels() {
        val black = ModuleLayouts.RP_BLACK
        fun visible(options: ImageOptions) = ModuleLayouts.RAWPREPARE.filter { RawModules.visible(it, reader(), options) }
        assertEquals(black + ModuleLayouts.RP_WHITE, visible(bayer))
        assertEquals(listOf(black[0], ModuleLayouts.RP_WHITE), visible(bayer.copy(monochrome = true)))
        assertEquals(black.take(3) + ModuleLayouts.RP_WHITE, visible(bayer.copy(sRaw = true)))
        assertTrue(ModuleLayouts.RP_FLAT_FIELD in visible(bayer.copy(gainMaps = true)))
        assertEquals(emptyList<ModuleLayouts.Field>(), visible(bayer.copy(raw = false)))

        val read = reader(black[0] to 500f, black[1] to 510f, black[2] to 520f, black[3] to 512f)
        assertEquals(listOf(black[0] to 600f), RawModules.rawprepareWrites(black[0], 600f, read, bayer))
        // monochrome: the first sets all four
        assertEquals(black.map { it to 600f }, RawModules.rawprepareWrites(black[0], 600f, read, bayer.copy(monochrome = true)))
        // sRaw: the fourth is the rounded mean of the first three
        assertEquals(listOf(black[1] to 530f, black[3] to 517f), RawModules.rawprepareWrites(black[1], 530f, read, bayer.copy(sRaw = true)))
    }
}
