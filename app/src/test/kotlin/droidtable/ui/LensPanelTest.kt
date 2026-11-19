// SPDX-License-Identifier: GPL-3.0-or-later
package droidtable.ui

import droidtable.engine.EngineProtocol
import droidtable.storage.EditOutcome
import droidtable.storage.EditSession
import droidtable.storage.ModuleLayouts
import droidtable.storage.TestXmp
import droidtable.storage.openedOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LensPanelTest {

    private fun model(items: List<TestXmp.Item> = listOf(TestXmp.exposureItem(0.5f), TestXmp.lensItem()), raw: Boolean = true) =
        DarkroomModel(EditSession(openedOf(TestXmp.build(items = items)), raw = raw))

    private fun DarkroomModel.lens() = panels().single { it.id == DarkroomModel.LENS }
    private fun DarkroomModel.visibleLens() = lens().sliders.filter { it.visible }.map { it.field.id }

    @Test
    fun lensIsAnEditableOperationOfTheDarkroom() {
        assertTrue("lens" in EngineProtocol.EDITABLE_OPERATIONS)
        assertEquals(30, EngineProtocol.MAX_EDITS)
    }

    @Test
    fun theLensfunInstanceShowsTheLensfunControlsWithCameraAndLensNotes() {
        val m = model()
        val p = m.lens()
        assertEquals("Lens correction", p.title)
        assertEquals("lens", p.operation)
        assertTrue(p.available)
        assertTrue(p.on)
        assertEquals(listOf("Camera: Canon EOS M5", "Lens: Canon EF-M 15-45mm f/3.5-6.3 IS STM"), p.notes)
        // Lensfun mode: the corrections dropdown, the Lensfun controls and the always-on vignette trio;
        // the TCA sliders stay hidden while the override is off, the metadata fine-tunes are in the other mode
        assertEquals(
            listOf(
                "lensMethod", "lensModflags", "lensInverse", "lensScale", "lensFocal", "lensAperture", "lensDistance",
                "lensTargetGeom", "lensTcaOverride", "lensVStrength", "lensVRadius", "lensVSteepness",
            ),
            m.visibleLens(),
        )
        val sliders = p.sliders.associateBy { it.field.id }
        assertEquals(1f, sliders.getValue("lensMethod").value, 0f)
        assertEquals(7f, sliders.getValue("lensModflags").value, 0f)
        assertEquals(1f, sliders.getValue("lensScale").value, 0f)
        assertEquals(24f, sliders.getValue("lensFocal").value, 0f)
        assertFalse(m.hasPendingEdits)
    }

    @Test
    fun theTcaSlidersAppearWithTheOverride() {
        val m = model()
        assertEquals(EditOutcome.APPLIED, m.set("lensTcaOverride", 1f))
        assertTrue(m.visibleLens().containsAll(listOf("lensTcaR", "lensTcaB")))
        assertEquals(EditOutcome.APPLIED, m.set("lensTcaR", 1.005f))
        val params = m.session.edits.single().params
        assertEquals(1.005f, ModuleLayouts.read(ModuleLayouts.LENS_TCA_R, params), 0f)
    }

    @Test
    fun theEmbeddedMetadataMethodShowsItsFineTunes() {
        val m = model(listOf(TestXmp.exposureItem(0.5f), TestXmp.lensItem(method = 0)))
        assertEquals(
            listOf(
                "lensMethod", "lensModflags", "lensCorDist", "lensCorVig", "lensCorCaR", "lensCorCaB", "lensScaleMd",
                "lensVStrength", "lensVRadius", "lensVSteepness",
            ),
            m.visibleLens(),
        )
    }

    @Test
    fun onlyManualVignetteHidesTheCorrectionsDropdown() {
        val m = model(listOf(TestXmp.exposureItem(0.5f), TestXmp.lensItem(method = 2)))
        assertEquals(listOf("lensMethod", "lensVStrength", "lensVRadius", "lensVSteepness"), m.visibleLens())
    }

    @Test
    fun switchingTheMethodSwitchesTheVisibleControls() {
        val m = model()
        assertEquals(EditOutcome.APPLIED, m.set("lensMethod", 0f))
        assertTrue("lensScale" !in m.visibleLens())
        assertTrue("lensCorDist" in m.visibleLens())
        assertEquals(EditOutcome.APPLIED, m.set("lensMethod", 2f))
        assertTrue("lensModflags" !in m.visibleLens())
    }

    @Test
    fun theFirstEditMarksTheParamsAsUserSetSoDesktopKeepsThem() {
        val m = model()
        assertEquals(EditOutcome.APPLIED, m.set("lensScale", 1.5f))
        val params = m.session.edits.single().params
        assertEquals(1.5f, ModuleLayouts.read(ModuleLayouts.LENS_SCALE, params), 0f)
        // has_been_set: desktop's gui_update would otherwise re-run the EXIF/Lensfun autodetection over the params
        assertEquals(1f, ModuleLayouts.read(ModuleLayouts.LENS_HAS_BEEN_SET, params), 0f)
        assertTrue(m.lens().edited)
        // the camera/lens strings are untouched
        assertEquals("Canon EOS M5", ModuleLayouts.readString(ModuleLayouts.LENS_CAMERA, params))
    }

    @Test
    fun aRawWithoutALensInstanceIsLockedAndAJpegCanAddItWithTheNeutralDefaults() {
        val raw = model(listOf(TestXmp.exposureItem(0.5f)))
        assertFalse(raw.lens().available)
        assertEquals(emptyList<String>(), raw.lens().notes)
        assertEquals(EditOutcome.NO_SUCH_INSTANCE, raw.set("lensScale", 1.5f))

        val jpeg = model(listOf(TestXmp.exposureItem(0.5f)), raw = false)
        assertTrue(jpeg.lens().available)
        assertEquals(EditOutcome.APPLIED, jpeg.set("lensScale", 1.5f))
        val params = jpeg.session.edits.single().params
        assertEquals(356, params.size)
        assertEquals(1f, ModuleLayouts.read(ModuleLayouts.LENS_METHOD, params), 0f) // Lensfun method
        assertEquals(1.5f, ModuleLayouts.read(ModuleLayouts.LENS_SCALE, params), 0f)
        assertEquals(1f, ModuleLayouts.read(ModuleLayouts.LENS_HAS_BEEN_SET, params), 0f)
    }

    @Test
    fun engineLensDefaultsLetARawWithoutAnInstanceAddTheModule() {
        val m = model(listOf(TestXmp.exposureItem(0.5f)))
        assertFalse(m.lens().available)
        // the card's switch stays usable while the engine search is allowed
        m.lensSearchable = true
        assertTrue(m.lens().available)
        assertEquals(EditOutcome.NO_SUCH_INSTANCE, m.setModuleOn(DarkroomModel.LENS, true))
        // the engine's search result (dd_host_lens_defaults) arrives: it becomes the new instance's baseline
        m.session.absentDefaults = mapOf("lens" to TestXmp.hex(TestXmp.lensItem().params))
        assertEquals(EditOutcome.APPLIED, m.setModuleOn(DarkroomModel.LENS, true))
        assertTrue(m.lens().on)
        assertEquals(EditOutcome.APPLIED, m.set("lensScale", 1.5f))
        val params = m.session.edits.single().params
        assertEquals(356, params.size)
        assertEquals(24f, ModuleLayouts.read(ModuleLayouts.LENS_FOCAL, params), 0f) // from the engine's defaults
        assertEquals(1f, ModuleLayouts.read(ModuleLayouts.LENS_METHOD, params), 0f)
        assertEquals(1.5f, ModuleLayouts.read(ModuleLayouts.LENS_SCALE, params), 0f)
        assertEquals(1f, ModuleLayouts.read(ModuleLayouts.LENS_HAS_BEEN_SET, params), 0f)
        assertEquals(listOf("Camera: Canon EOS M5", "Lens: Canon EF-M 15-45mm f/3.5-6.3 IS STM"), m.lens().notes)
    }
}
