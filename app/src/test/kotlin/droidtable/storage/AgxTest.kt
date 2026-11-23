// SPDX-License-Identifier: GPL-3.0-or-later
package droidtable.storage

import droidtable.engine.EngineProtocol
import droidtable.ui.AgxMath
import droidtable.ui.AgxPanelLayout
import droidtable.ui.AgxPicks
import droidtable.ui.DarkroomModel
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AgxTest {
    private val L = ModuleLayouts

    /** The params of desktop 5.6.2's auto-applied "scene-referred default" (IMG_7894.CR2.xmp's agx item). */
    private val desktopSceneDefault = XmpCanonical.decodeBlob(
        "gz02eJxjYACBBnsYnjVTEkgrHGRguOBw9swZ21Nq0vZvAi3sGBgcHBjg4IC9sXEwUJ4HSazBngnKYrs5zY6LWdB2X2aLneOeNXuq3oraqas07oXYwcCw9MEUsLzfnjawPNsSa1uIPAMDAH/AJGU=",
    )

    private fun float(params: ByteArray, offset: Int) = ByteBuffer.wrap(params).order(ByteOrder.LITTLE_ENDIAN).getFloat(offset)

    @Test
    fun layoutCoversTheV7StructInOrder() {
        val fields = L.AGX
        assertEquals(36, fields.size)
        assertEquals((0 until 36).map { it * 4 }, fields.map { it.offset }.sorted())
        assertTrue(fields.all { it.operation == "agx" && it.modversion == 7 && it.size == 144 })
        val original = ByteArray(144) { 0x33 }
        fields.forEach { f ->
            val value = if (f.toggle) 1f else if (f.choices != null) 3f else 0.25f
            val changed = L.write(f, original, value)
            assertEquals(value, L.read(f, changed), 0f)
            assertArrayEquals(original.copyOfRange(0, f.offset), changed.copyOfRange(0, f.offset))
            assertArrayEquals(original.copyOfRange(f.offset + 4, 144), changed.copyOfRange(f.offset + 4, 144))
        }
        // the toggles and the enum are 32-bit ints at agx.c's positions
        assertEquals(listOf(64, 80, 140), fields.filter { it.toggle }.map { it.offset })
        assertEquals(76, L.AGX_BASE_PRIMARIES.offset)
        assertEquals(6, L.AGX_BASE_PRIMARIES.choices!!.size)
        assertEquals("Rec2020", L.AGX_BASE_PRIMARIES.choices!![L.AGX_REC2020])
    }

    @Test
    fun defaultsFollowTheWorkflowLikeReloadDefaults() {
        val scene = L.defaultParams("agx", raw = true, sceneReferred = true)!!
        // byte-identical to desktop's auto-applied scene default
        assertArrayEquals(desktopSceneDefault, scene)
        assertEquals(0.29462451f, float(scene, 84), 0f)
        assertEquals(0f, float(scene, 112), 0f) // Blender-like: master rotation reversal 0
        assertEquals(-0.06305724f, float(scene, 136), 0f)
        val display = L.defaultParams("agx", raw = false, sceneReferred = false)!!
        assertArrayEquals(scene.copyOfRange(0, 84), display.copyOfRange(0, 84))
        assertEquals(0f, float(display, 84), 0f)
        assertEquals(1f, float(display, 112), 0f)
        assertTrue(L.canAddAbsent("agx"))
        assertTrue("agx" in EngineProtocol.EDITABLE_OPERATIONS)
        assertTrue("agx" in Masks.BLENDING_OPERATIONS)
        fun colorspace(hex: String) = ByteBuffer.wrap(XmpCanonical.decodeBlob(hex)).order(ByteOrder.LITTLE_ENDIAN).getInt(4)
        assertEquals(4, colorspace(L.defaultBlendHex("agx")))
        assertEquals(3, colorspace(L.defaultBlendHex("agx", sceneReferred = false)))
    }

    private fun model(): DarkroomModel =
        DarkroomModel(EditSession(openedOf(TestXmp.build(items = listOf(TestXmp.exposureItem(0f))))))

    @Test
    fun theCardHasDesktopsTabsAndCollapsedSections() {
        val m = model()
        val panel = m.panels().first { it.id == DarkroomModel.AGX }
        assertEquals(listOf("settings", "primaries"), panel.pages)
        assertEquals("settings", panel.page)
        assertFalse(panel.on)
        assertTrue(panel.available)
        // only the settings page's controls are visible
        assertTrue(panel.sliders.filter { it.visible }.all { it.field.page == L.AGX_PAGE_SETTINGS })
        listOf(L.AGX_SECTION_GRAPH, L.AGX_SECTION_ADVANCED, L.AGX_SECTION_LOOK).forEach {
            assertTrue(m.isSectionCollapsed(DarkroomModel.AGX, it))
        }
        m.selectPage(DarkroomModel.AGX, "primaries")
        val primaries = m.panels().first { it.id == DarkroomModel.AGX }
        assertTrue(primaries.sliders.filter { it.visible }.all { it.field.page == L.AGX_PAGE_PRIMARIES })
        assertEquals(17, primaries.sliders.count { it.visible })
    }

    @Test
    fun dependentControlsHideLikeGuiChanged() {
        val m = model()
        fun visible(f: ModuleLayouts.Field) = m.panels().first { it.id == DarkroomModel.AGX }.sliders.first { it.field == f }.visible
        assertTrue(visible(L.AGX_GAMMA))
        assertEquals(EditOutcome.APPLIED, m.set(L.AGX_AUTO_GAMMA.id, 1f))
        assertFalse(visible(L.AGX_GAMMA))
        // auto gamma writes the computed gamma with the slider's 2 digits
        assertEquals(3.42f, m.session.value(L.AGX_GAMMA)!!, 1e-6f)
        m.selectPage(DarkroomModel.AGX, "primaries")
        assertTrue(visible(L.AGX_RED_OUTSET))
        m.set(L.AGX_REVERSE_ALL.id, 1f)
        assertFalse(visible(L.AGX_RED_OUTSET))
        assertTrue(visible(L.AGX_RED_INSET))
        m.set(L.AGX_DISABLE_PRIMARIES.id, 1f)
        assertFalse(visible(L.AGX_RED_INSET))
        assertFalse(visible(L.AGX_REVERSE_ALL))
        assertTrue(visible(L.AGX_BASE_PRIMARIES))
    }

    @Test
    fun cardEditsCascadeIntoOneEditOfTheInstance() {
        val m = model()
        assertEquals(EditOutcome.APPLIED, m.set(L.AGX_BLACK.id, -8f))
        val edit = m.session.edits.single()
        assertEquals("agx", edit.operation)
        assertEquals(-8f, L.read(L.AGX_BLACK, edit.params), 0f)
        // the pivot kept 0 EV
        assertEquals(8f / 14.5f, L.read(L.AGX_PIVOT_X, edit.params), 1e-6f)
        assertTrue(m.panels().first { it.id == DarkroomModel.AGX }.on)
        assertEquals(EditOutcome.APPLIED, m.agxResetPrimaries(DarkroomModel.AGX, AgxMath.PrimariesPreset.UNMODIFIED))
        assertEquals(1f, m.session.value(L.AGX_MASTER_UNROTATION)!!, 0f)
        assertEquals(0f, m.session.value(L.AGX_RED_INSET)!!, 0f)
        assertEquals(EditOutcome.APPLIED, m.agxReadExposure(DarkroomModel.AGX, 2f))
        assertEquals(-7f * 1.1f, m.session.value(L.AGX_BLACK)!!, 1e-5f)
        assertEquals(EditOutcome.APPLIED, m.agxSetFromAbove(DarkroomModel.AGX))
        assertEquals(1, m.session.edits.size)
        // the pipeline puts AgX after color balance rgb and before local contrast (v5.0 order)
        val order = m.pipelineOrder(displayReferred = false)
        assertTrue(order.getValue("colorbalancergb") < order.getValue("agx"))
        assertTrue(order.getValue("agx") < order.getValue("bilat"))
    }

    @Test
    fun pickersNeedTheirStatisticsAndApplyThroughTheModel() {
        assertEquals(listOf(EngineProtocol.PICK_AGX_MIN, EngineProtocol.PICK_AGX_MAX), AgxPicks.targets(AgxMath.Picker.AUTO_TUNE))
        assertEquals(listOf(EngineProtocol.PICK_AGX_LUMINANCE), AgxPicks.targets(AgxMath.Picker.PIVOT_XY))
        assertTrue(EngineProtocol.PICK_AGX.all { it in EngineProtocol.PICK_TARGETS })
        AgxMath.Picker.entries.forEach { assertTrue(AgxPicks.hint(it).isNotBlank()) }
        val m = model()
        // a missing statistic applies nothing
        assertEquals(EditOutcome.OUT_OF_RANGE, AgxPicks.apply(m, DarkroomModel.AGX, AgxMath.Picker.WHITE, emptyMap()))
        assertTrue(m.session.edits.isEmpty())
        val outcome = AgxPicks.apply(m, DarkroomModel.AGX, AgxMath.Picker.WHITE, mapOf(EngineProtocol.PICK_AGX_MAX to 0.18 * 8))
        assertEquals(EditOutcome.APPLIED, outcome)
        assertEquals(3f * 1.1f, m.session.value(L.AGX_WHITE)!!, 1e-5f)
    }

    @Test
    fun panelLayoutShowsDesktopsUnitsTracksAndPivotEv() {
        val p = m().let { it.agxParams(DarkroomModel.AGX)!! }
        assertNull(m().agxParams(DarkroomModel.SIGMOID))
        assertEquals(" EV", AgxPanelLayout.unit(L.AGX_WHITE))
        assertEquals("%", AgxPanelLayout.unit(L.AGX_SATURATION))
        assertEquals("°", AgxPanelLayout.unit(L.AGX_RED_ROTATION))
        assertEquals("", AgxPanelLayout.unit(L.AGX_CONTRAST))
        assertEquals("6.50 EV", AgxPanelLayout.valueText(L.AGX_WHITE, 6.5f))
        assertEquals("+2.0°", AgxPanelLayout.valueText(L.AGX_RED_ROTATION, Math.toRadians(2.0).toFloat()))
        // the pivot shows its EV and spans black..white, so it gets a sign
        val pivot = AgxPanelLayout.displayField(L.AGX_PIVOT_X, p)
        assertEquals("+0.00 EV", AgxPanelLayout.valueText(pivot, p[L.AGX_PIVOT_X]))
        assertEquals(16.5f, pivot.displayScale, 0f)
        assertEquals(-10f, pivot.displayOffset, 0f)
        // tracks: hue sliders sweep ±60° around the primary, purity sliders between white and the primary
        val red = AgxPanelLayout.trackStops(L.AGX_RED_INSET)!!
        assertEquals(20, red.size)
        assertArrayEquals(floatArrayOf(1f, 0f, 0f), red.first().second, 1e-6f)
        assertArrayEquals(floatArrayOf(1f, 1f, 1f), red.last().second, 1e-6f)
        val boost = AgxPanelLayout.trackStops(L.AGX_GREEN_OUTSET)!!
        assertArrayEquals(floatArrayOf(1f, 1f, 1f), boost.first().second, 1e-6f)
        assertArrayEquals(floatArrayOf(0f, 1f, 0f), boost.last().second, 1e-6f)
        val hue = AgxPanelLayout.trackStops(L.AGX_RED_ROTATION)!!
        assertArrayEquals(AgxPanelLayout.hsvToRgb(300f / 360f, 0.7f, 1f), hue.first().second, 1e-6f)
        val reversed = AgxPanelLayout.trackStops(L.AGX_RED_UNROTATION)!!
        assertArrayEquals(AgxPanelLayout.hsvToRgb(60f / 360f, 0.7f, 1f), reversed.first().second, 1e-6f)
        assertNull(AgxPanelLayout.trackStops(L.AGX_CONTRAST))
    }

    private fun m() = model()

    @Test
    fun panelRowsFollowGuiInitAndSectionsGroupTheirRows() {
        val settings = AgxPanelLayout.rows("settings")
        val sections = AgxPanelLayout.sectionsOf(settings)
        val sliders = settings.filterIsInstance<AgxPanelLayout.Row.Slider>()
        assertEquals(AgxMath.Picker.WHITE, sliders.first { it.field == L.AGX_WHITE }.picker)
        assertEquals(AgxMath.Picker.PIVOT_XY, sliders.first { it.field == L.AGX_PIVOT_Y }.picker)
        assertEquals(L.AGX_SECTION_GRAPH, sections[settings.indexOf(AgxPanelLayout.Row.Graph)])
        assertEquals(L.AGX_SECTION_ADVANCED, sections[settings.indexOfFirst { it == AgxPanelLayout.Row.Toggle(L.AGX_AUTO_GAMMA) }])
        assertEquals(L.AGX_SECTION_LOOK, sections.last())
        assertNull(sections[settings.indexOfFirst { it == AgxPanelLayout.Row.Slider(L.AGX_CONTRAST) }])
        // every field of the layout appears on exactly one page
        val all = (settings + AgxPanelLayout.rows("primaries")).mapNotNull {
            when (it) {
                is AgxPanelLayout.Row.Slider -> it.field
                is AgxPanelLayout.Row.Toggle -> it.field
                is AgxPanelLayout.Row.Combo -> it.field
                AgxPanelLayout.Row.ReverseAll -> L.AGX_REVERSE_ALL
                else -> null
            }
        }
        assertEquals(L.AGX.toSet(), all.toSet())
        assertEquals(all.size, all.toSet().size)
        // curve warnings
        val toe = AgxMath.toneMapping(AgxParamsFixture.toe())
        assertTrue(AgxPanelLayout.warning(L.AGX_TOE_POWER, toe) != null)
        assertNull(AgxPanelLayout.warning(L.AGX_SHOULDER_POWER, toe))
    }
}

private object AgxParamsFixture {
    fun toe() = droidtable.ui.AgxParams.read { it.neutral }.also {
        it[ModuleLayouts.AGX_CONTRAST] = 0.6f
        it[ModuleLayouts.AGX_PIVOT_Y] = 0.6f
    }
}
