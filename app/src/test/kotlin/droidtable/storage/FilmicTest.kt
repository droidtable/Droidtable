// SPDX-License-Identifier: GPL-3.0-or-later
package droidtable.storage

import droidtable.engine.EngineProtocol
import droidtable.ui.DarkroomModel
import droidtable.ui.FilmicMath
import droidtable.ui.FilmicPanelLayout
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FilmicTest {
    private val L = ModuleLayouts

    @Test
    fun layoutCoversTheV6StructInOrder() {
        assertEquals(29, L.FILMIC.size)
        assertEquals((0 until 29).map { it * 4 }, L.FILMIC.map { it.offset }.sorted())
        assertTrue(L.FILMIC.all { it.operation == "filmicrgb" && it.modversion == 6 && it.size == 116 })
        // ints from preserve_color (18) on, the 18 floats before
        assertEquals((18 until 29).map { it * 4 }, L.FILMIC.filter { it.toggle || it.choices != null || it.integer }.map { it.offset }.sorted())
        val original = ByteArray(116) { 0x22 }
        L.FILMIC.forEach { f ->
            val value = if (f.toggle) 1f else if (f.choices != null || f.integer) 2f else 0.5f
            val changed = L.write(f, original, value)
            assertEquals(value, L.read(f, changed), 0f)
            assertArrayEquals(original.copyOfRange(0, f.offset), changed.copyOfRange(0, f.offset))
            assertArrayEquals(original.copyOfRange(f.offset + 4, 116), changed.copyOfRange(f.offset + 4, 116))
        }
    }

    @Test
    fun defaultsAreTheIntrospectionOnesOnNonRawAndEngineSuppliedOnRaw() {
        assertNull(L.defaultParams("filmicrgb", raw = true))
        val d = L.defaultParams("filmicrgb", raw = false)!!
        val b = ByteBuffer.wrap(d).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(18.45f, b.getFloat(0), 0f)
        assertEquals(-8f, b.getFloat(4), 0f)
        assertEquals(4f, b.getFloat(8), 0f)
        assertEquals(0.01517634f, b.getFloat(40), 0f)
        assertEquals(4f, b.getFloat(48), 0f)
        assertEquals(listOf(3, 4, 1, 0, 1, 1, 0, 0, 0, 2, 0), (18 until 29).map { b.getInt(it * 4) })
        assertTrue(L.canAddAbsent("filmicrgb"))
        assertTrue("filmicrgb" in EngineProtocol.EDITABLE_OPERATIONS)
        assertTrue("filmicrgb" in Masks.BLENDING_OPERATIONS)
        fun colorspace(hex: String) = ByteBuffer.wrap(XmpCanonical.decodeBlob(hex)).order(ByteOrder.LITTLE_ENDIAN).getInt(4)
        assertEquals(4, colorspace(L.defaultBlendHex("filmicrgb")))
    }

    private fun model(): DarkroomModel =
        DarkroomModel(EditSession(openedOf(TestXmp.build(items = listOf(TestXmp.exposureItem(0f)))), raw = false))

    @Test
    fun theCardHasDesktopsFivePagesAndDependentControls() {
        val m = model()
        val panel = m.panels().first { it.id == DarkroomModel.FILMIC }
        assertEquals(listOf("scene", "reconstruct", "look", "display", "options"), panel.pages)
        assertTrue(panel.available)
        fun visible(f: ModuleLayouts.Field) = m.panels().first { it.id == DarkroomModel.FILMIC }.sliders.first { it.field == f }.visible
        // the middle-gray sliders only with custom gray, the hardness only without auto hardness
        assertFalse(visible(L.FM_GREY_SOURCE))
        m.selectPage(DarkroomModel.FILMIC, "look")
        assertFalse(visible(L.FM_OUTPUT_POWER))
        assertEquals(EditOutcome.APPLIED, m.set(L.FM_AUTO_HARDNESS.id, 0f))
        assertTrue(visible(L.FM_OUTPUT_POWER))
        m.selectPage(DarkroomModel.FILMIC, "options")
        // v7 hides preserve chrominance
        assertFalse(visible(L.FM_PRESERVE_COLOR))
        m.set(L.FM_VERSION.id, 3f)
        assertTrue(visible(L.FM_PRESERVE_COLOR))
        assertFalse(visible(L.FM_SPLINE_VERSION))
        m.set(L.FM_CUSTOM_GREY.id, 1f)
        m.selectPage(DarkroomModel.FILMIC, "scene")
        assertTrue(visible(L.FM_GREY_SOURCE))
    }

    @Test
    fun cardEditsCascadeIntoOneEditOfTheInstance() {
        val m = model()
        assertEquals(EditOutcome.APPLIED, m.set(L.FM_WHITE_SOURCE.id, 6f))
        val edit = m.session.edits.single()
        assertEquals("filmicrgb", edit.operation)
        assertEquals(6f, L.read(L.FM_WHITE_SOURCE, edit.params), 0f)
        // auto hardness recomputed the hardness
        assertEquals((Math.log(0.1845) / Math.log(8.0 / 14.0)).toFloat(), L.read(L.FM_OUTPUT_POWER, edit.params), 1e-5f)
        // moving the threshold switches the reconstruction on
        m.set(L.FM_THRESHOLD.id, -1f)
        assertEquals(1f, m.session.value(L.FM_ENABLE_RECONSTRUCTION)!!, 0f)
        // an integer field rounds
        m.set(L.FM_HQ_RECONSTRUCTION.id, 3.4f)
        assertEquals(3f, m.session.value(L.FM_HQ_RECONSTRUCTION)!!, 0f)
        // a picker applies through the model
        val stats = floatArrayOf(0.2f, 0.2f, 0.2f, 0.01f, 0.01f, 0.01f, 2f, 2f, 2f, 0.2f)
        assertEquals(EditOutcome.APPLIED, m.filmicApplyPick(DarkroomModel.FILMIC, FilmicMath.Picker.BLACK, stats))
        assertEquals(1, m.session.edits.size)
        assertTrue(m.filmicParams(DarkroomModel.FILMIC) != null)
        assertNull(m.filmicParams(DarkroomModel.AGX))
        // v5.0 order: filmic after AgX, before local contrast
        val order = m.pipelineOrder(displayReferred = false)
        assertTrue(order.getValue("agx") < order.getValue("filmicrgb"))
        assertTrue(order.getValue("filmicrgb") < order.getValue("bilat"))
    }

    @Test
    fun aRawWithoutFilmicNeedsTheEngineDefaults() {
        val m = DarkroomModel(EditSession(openedOf(TestXmp.build(items = listOf(TestXmp.exposureItem(0f)))), raw = true))
        assertFalse(m.panels().first { it.id == DarkroomModel.FILMIC }.available)
        m.filmicSearchable = true
        assertTrue(m.panels().first { it.id == DarkroomModel.FILMIC }.available)
        assertEquals(EditOutcome.NO_SUCH_INSTANCE, m.setModuleOn(DarkroomModel.FILMIC, true))
        val engine = L.filmicDefaults().also { ByteBuffer.wrap(it).order(ByteOrder.LITTLE_ENDIAN).putFloat(4, -7.65f) }
        m.session.absentDefaults = mapOf("filmicrgb" to engine)
        assertEquals(EditOutcome.APPLIED, m.setModuleOn(DarkroomModel.FILMIC, true))
        assertEquals(-7.65f, m.session.value(L.FM_BLACK_SOURCE)!!, 0f)
    }

    @Test
    fun panelRowsUnitsAndChoicesFollowGuiInit() {
        val all = L.FILMIC_PAGES.flatMap { FilmicPanelLayout.rows(it) }.mapNotNull {
            when (it) {
                is FilmicPanelLayout.Row.Slider -> it.field
                is FilmicPanelLayout.Row.Toggle -> it.field
                is FilmicPanelLayout.Row.Combo -> it.field
                else -> null
            }
        }
        // every field but the two desktop has no widget for appears exactly once
        assertEquals(L.FILMIC.toSet() - setOf(L.FM_COMPENSATE_ICC_BLACK, L.FM_SPLINE_VERSION), all.toSet())
        assertEquals(all.size, all.toSet().size)
        assertTrue(FilmicPanelLayout.Row.AutoTune in FilmicPanelLayout.rows("scene"))
        assertTrue(FilmicPanelLayout.Row.HighlightMask in FilmicPanelLayout.rows("reconstruct"))
        assertEquals(FilmicMath.Picker.WHITE, (FilmicPanelLayout.rows("scene")[1] as FilmicPanelLayout.Row.Slider).picker)
        assertEquals("4.00 EV", FilmicPanelLayout.valueText(L.FM_WHITE_SOURCE, 4f))
        assertEquals("-8.00 EV", FilmicPanelLayout.valueText(L.FM_BLACK_SOURCE, -8f))
        assertEquals("18.45%", FilmicPanelLayout.valueText(L.FM_GREY_SOURCE, 18.45f))
        assertEquals("0.0152%", FilmicPanelLayout.valueText(L.FM_BLACK_TARGET, 0.01517634f))
        assertEquals("1.000", FilmicPanelLayout.valueText(L.FM_CONTRAST, 1f))
        assertEquals("3", FilmicPanelLayout.valueText(L.FM_HQ_RECONSTRUCTION, 3f))
        assertEquals(listOf(0, 1, 2, 3, 5), FilmicPanelLayout.choices(L.FM_PRESERVE_COLOR).map { it.first })
        assertEquals(3, FilmicPanelLayout.choices(L.FM_SHADOWS).size)
        FilmicMath.Picker.entries.forEach { assertTrue(FilmicPanelLayout.pickHint(it).isNotBlank()) }
        val p = droidtable.ui.FilmicParams.read { it.neutral }
        assertEquals("highlights saturation mix", FilmicPanelLayout.label(L.FM_SATURATION, p))
        assertEquals("contrast", FilmicPanelLayout.label(L.FM_CONTRAST, p))
        assertFalse(FilmicPanelLayout.enabled(L.FM_GREY_VS_COLOR, p))
    }
}
