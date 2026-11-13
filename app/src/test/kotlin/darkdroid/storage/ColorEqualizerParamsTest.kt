// SPDX-License-Identifier: GPL-3.0-or-later
package darkdroid.storage

import darkdroid.engine.EngineProtocol
import darkdroid.ui.ColorEqualizerLayout
import darkdroid.ui.DarkroomModel
import darkdroid.ui.SliderModel
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ColorEqualizerParamsTest {
    @Test
    fun layoutMatchesTheV4Struct() {
        // darktable 5.6.2 colorequal.c dt_iop_colorequal_params_t (v4, 128 bytes)
        val fields = ModuleLayouts.COLOR_EQUALIZER
        assertEquals(32, fields.size)
        assertEquals((0 until 32).map { it * 4 }, fields.map { it.offset }.sorted())
        assertTrue(fields.all { it.operation == "colorequal" && it.modversion == 4 && it.size == 128 })
        assertEquals(listOf(28, 32, 56), listOf(0, 1, 7).map { ModuleLayouts.CE_SATURATION[it].offset })
        assertEquals(60, ModuleLayouts.CE_HUE[0].offset)
        assertEquals(92, ModuleLayouts.CE_BRIGHTNESS[0].offset)
        assertEquals(124, ModuleLayouts.CE_HUE_SHIFT.offset)
        assertTrue(ModuleLayouts.CE_USE_FILTER.toggle)
        assertEquals(listOf("Red", "Orange", "Yellow", "Green", "Cyan", "Blue", "Lavender", "Magenta"), ModuleLayouts.CE_HUE.map { it.label })
        val original = ByteArray(128) { 0x33 }
        fields.forEach { f ->
            val changed = ModuleLayouts.write(f, original, if (f.toggle) 1f else 0.75f)
            assertEquals(if (f.toggle) 1f else 0.75f, ModuleLayouts.read(f, changed), 0f)
            assertTrue(changed.withIndex().all { (i, b) -> b == original[i] || (i >= f.offset && i < f.offset + 4) })
        }
    }

    @Test
    fun defaultsAreDarktables() {
        val d = ModuleLayouts.defaultParams("colorequal")!!
        assertEquals(128, d.size)
        val b = ByteBuffer.wrap(d).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(0.1f, b.getFloat(0), 0f)
        assertEquals(1f, b.getFloat(4), 0f)
        assertEquals(0f, b.getFloat(8), 0f)
        assertEquals(1f, b.getFloat(12), 0f)
        assertEquals(1.5f, b.getFloat(16), 0f)
        assertEquals(1f, b.getFloat(20), 0f)
        assertEquals(1, b.getInt(24))
        ModuleLayouts.CE_SATURATION.forEach { assertEquals(1f, b.getFloat(it.offset), 0f) }
        ModuleLayouts.CE_HUE.forEach { assertEquals(0f, b.getFloat(it.offset), 0f) }
        ModuleLayouts.CE_BRIGHTNESS.forEach { assertEquals(1f, b.getFloat(it.offset), 0f) }
        assertEquals(0f, b.getFloat(124), 0f)
        // each field's neutral is its default
        ModuleLayouts.COLOR_EQUALIZER.forEach { assertEquals(it.id, it.neutral, ModuleLayouts.read(it, d), 0f) }
        assertTrue(ModuleLayouts.canAddAbsent("colorequal"))
        assertTrue("colorequal" in EngineProtocol.EDITABLE_OPERATIONS)
        assertEquals(16, EngineProtocol.MAX_EDITS)
        assertTrue("colorequal" in ModuleLayouts.RGB_BLEND_OPERATIONS)
        assertEquals(4, ByteBuffer.wrap(XmpCanonical.decodeBlob(ModuleLayouts.defaultBlendHex("colorequal")))
            .order(ByteOrder.LITTLE_ENDIAN).getInt(4))
    }

    @Test
    fun displayUnitsFollowBauhaus() {
        // saturation/brightness: "%" format with offset -100, so 1.0 shows +0 % and 2.0 shows +100 %
        val sat = SliderModel(ModuleLayouts.CE_SATURATION[0], 1.25f, enabled = true)
        assertEquals("25.00", sat.valueText)
        assertEquals(1.5f, sat.parseValue("50")!!, 1e-6f)
        assertEquals(0f, sat.parseValue("-100")!!, 0f)
        assertEquals(null, sat.parseValue("101"))
        val threshold = SliderModel(ModuleLayouts.CE_THRESHOLD, 0.1f, enabled = true)
        assertEquals("10.0", threshold.valueText)
        assertEquals(-2f, ModuleLayouts.CE_WHITE_LEVEL.softMin, 0f)
        assertEquals(2f, ModuleLayouts.CE_WHITE_LEVEL.softMax, 0f)
        assertEquals(ModuleLayouts.CE_HUE, ModuleLayouts.ceNodes("hue"))
        assertEquals(emptyList<ModuleLayouts.Field>(), ModuleLayouts.ceNodes("options"))
    }

    @Test
    fun theCardKeepsDesktopsTabsAndSliderToggle() {
        val m = DarkroomModel(EditSession(openedOf(TestXmp.build(items = listOf(TestXmp.exposureItem(0f))))))
        val panel = { m.panels().first { it.operation == "colorequal" } }
        assertEquals("Color equalizer", panel().title)
        assertTrue(panel().available)
        assertFalse(panel().on)
        assertEquals("hue", panel().page)
        assertFalse(m.colorEqualizerSliders)
        // without the node sliders there is no options tab
        m.selectPage(DarkroomModel.COLOR_EQUALIZER, "options")
        assertEquals("hue", panel().page)
        m.selectPage(DarkroomModel.COLOR_EQUALIZER, "brightness")
        assertEquals("brightness", m.colorEqualizerChannel)
        m.toggleColorEqualizerSliders()
        assertTrue(m.colorEqualizerSliders)
        m.selectPage(DarkroomModel.COLOR_EQUALIZER, "options")
        assertEquals("options", panel().page)
        assertEquals("brightness", m.colorEqualizerChannel) // the options tab keeps the channel
        // hiding the sliders on the options tab returns to the channel's tab
        m.toggleColorEqualizerSliders()
        assertEquals("brightness", panel().page)
        assertTrue(m.isSectionCollapsed(DarkroomModel.COLOR_EQUALIZER, DarkroomModel.CE_OPTIONS_SECTION))
        assertEquals(ColorEqualizerLayout.CHANNELS, ModuleLayouts.CE_PAGES.take(3))
        // the first edit switches the module on
        assertEquals(EditOutcome.APPLIED, m.set(ModuleLayouts.CE_SATURATION[2].id, 1.4f))
        assertTrue(panel().on)
        assertTrue(panel().edited)
        assertEquals(1.4f, panel().sliders.first { it.field == ModuleLayouts.CE_SATURATION[2] }.value, 0f)
    }
}
