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
        assertEquals(listOf(1, 1, 3), panels.map { it.sliders.size })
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