// SPDX-License-Identifier: GPL-3.0-or-later
package darkdroid.ui

import darkdroid.storage.EditOutcome
import darkdroid.storage.EditSession
import darkdroid.storage.ModuleLayouts
import darkdroid.storage.TestXmp
import darkdroid.storage.openedOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DarkroomModelTest {
    private fun model(items: List<TestXmp.Item> = listOf(TestXmp.exposureItem(0.5f)), order: String? = "4") =
        DarkroomModel(EditSession(openedOf(TestXmp.build(items = items, orderVersion = order))))

    @Test
    fun offersExposureLocalContrastAndSharpenWithTheirSliders() {
        val panels = model().panels()
        assertEquals(listOf("Exposure", "Local contrast", "Sharpen"), panels.map { it.title })
        assertEquals(listOf(4, 1, 3), panels.map { it.sliders.size })
        assertEquals(
            listOf("exposure", "exposureBlack", "exposureCompensateBias", "exposureCompensateHilite"),
            panels[0].sliders.map { it.field.id },
        )
        assertTrue(panels.none { it.edited })
        assertEquals(0.5f, panels[0].sliders[0].value, 0f)
        // modules the history lacks show their defaults and can be switched on
        assertEquals(0.25f, panels[1].sliders[0].value, 0f)
        assertEquals(listOf(2f, 0.5f, 0.5f), panels[2].sliders.map { it.value })
        assertTrue(panels.all { it.available })
    }

    @Test
    fun movingASliderMarksOnlyItsModuleAsEdited() {
        val m = model()
        assertEquals(EditOutcome.APPLIED, m.set("sharpenAmount", 1.2f))
        val panels = m.panels()
        assertEquals(listOf(false, false, true), panels.map { it.edited })
        assertEquals(1.2f, panels[2].sliders[1].value, 0f)
        assertTrue(m.hasPendingEdits)
        assertEquals(listOf("sharpen"), m.session.edits.map { it.operation })
    }

    @Test
    fun exposureTogglesAndBlackLevelAreEditedInPlace() {
        val m = model()
        assertEquals(EditOutcome.APPLIED, m.set("exposureCompensateBias", 1f))
        assertEquals(EditOutcome.APPLIED, m.set("exposureBlack", 0.05f))
        val exposure = m.panels()[0].sliders
        assertEquals(1f, exposure[2].value, 0f)
        assertEquals(0.05f, exposure[1].value, 0f)
        assertEquals(0.5f, exposure[0].value, 0f) // the exposure value is untouched
        val params = java.nio.ByteBuffer.wrap(m.session.edits.single().params).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        assertEquals(1, params.getInt(20))
        assertEquals(0.05f, params.getFloat(4), 0f)
        assertEquals(0, params.getInt(24)) // the fixture's highlight compensation is off
        m.set("exposureCompensateHilite", 1f)
        assertEquals(1, java.nio.ByteBuffer.wrap(m.session.edits.single().params).order(java.nio.ByteOrder.LITTLE_ENDIAN).getInt(24))
        m.set("exposureCompensateBias", 0.4f)
        assertEquals(0f, m.panels()[0].sliders[2].value, 0f)
    }

    @Test
    fun modulesCanBeSwitchedOnAndOff() {
        val m = model()
        assertEquals(listOf(true, false, false), m.panels().map { it.on })
        assertEquals(EditOutcome.APPLIED, m.setModuleOn("sharpen", true))
        assertEquals(listOf(true, false, true), m.panels().map { it.on })
        assertTrue(m.panels()[2].edited)
        assertEquals(EditOutcome.APPLIED, m.setModuleOn("exposure", false))
        assertFalse(m.panels()[0].on)
        assertEquals(listOf("sharpen", "exposure"), m.session.edits.map { it.operation })
        assertFalse(m.session.edits[1].enabled)
        m.resetModule("exposure")
        assertTrue(m.panels()[0].on)
        assertEquals(EditOutcome.NO_SUCH_INSTANCE, m.setModuleOn("nope", true))
    }

    @Test
    fun aModuleThatIsOffInTheHistoryShowsAsOffAndIsAvailable() {
        val m = model(
            listOf(
                TestXmp.exposureItem(0.5f),
                TestXmp.Item("bilat", 0, TestXmp.floatBlob(20, 12, 0.5f), modversion = 3, enabled = false),
            ),
        )
        val panel = m.panels()[1]
        assertFalse(panel.on)
        assertTrue(panel.available)
        assertEquals(0.5f, panel.sliders[0].value, 0f)
        m.setModuleOn("localContrast", true)
        assertTrue(m.panels()[1].on)
        assertTrue(m.session.edits.single().enabled)
    }

    @Test
    fun valuesAreKeptInsideTheSliderRange() {
        val m = model()
        m.set("exposure", 99f)
        assertEquals(ModuleLayouts.EXPOSURE.max, m.panels()[0].sliders[0].value, 0f)
        m.set("exposure", -99f)
        assertEquals(ModuleLayouts.EXPOSURE.min, m.panels()[0].sliders[0].value, 0f)
    }

    @Test
    fun resetsOneModuleOrEverything() {
        val m = model()
        m.set("exposure", 1f); m.set("sharpenAmount", 1f); m.set("localContrastDetail", 1f)
        m.resetModule("sharpen")
        assertEquals(listOf("exposure", "bilat"), m.session.edits.map { it.operation })
        assertEquals(0.5f, m.panels()[2].sliders[1].value, 0f)
        m.resetModule("unknown")
        m.resetAll()
        assertFalse(m.hasPendingEdits)
        assertEquals(0.5f, m.panels()[0].sliders[0].value, 0f)
    }

    @Test
    fun controlsThatCannotBeUsedAreDisabled() {
        // custom module order: sharpen and local contrast cannot be added; exposure still works
        val panels = model(order = "0").panels()
        assertTrue(panels[0].available)
        assertFalse(panels[1].available)
        assertFalse(panels[2].available)
        assertEquals(EditOutcome.NO_SUCH_INSTANCE, model(order = "0").set("sharpenAmount", 1f))
        assertEquals(EditOutcome.NO_SUCH_INSTANCE, model().set("nope", 1f))
    }

    @Test
    fun aSliderAtTheDefaultOfAnAbsentModuleIsNoEdit() {
        val m = model()
        m.set("sharpenAmount", 1f)
        m.set("sharpenAmount", 0.5f)
        assertFalse(m.hasPendingEdits)
        assertFalse(m.panels()[2].edited)
    }
}