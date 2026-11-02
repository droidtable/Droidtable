// SPDX-License-Identifier: GPL-3.0-or-later
package darkdroid.ui

import darkdroid.storage.EditSession
import darkdroid.storage.TestXmp
import darkdroid.storage.openedOf
import org.junit.Assert.*
import org.junit.Test

class ExpandedModulesTest {
    @Test
    fun everyModuleStartsCollapsedAndTheTitleTogglesOnlyThatModule() {
        val start = ExpandedModules()
        assertFalse(start.isOpen("exposure"))
        val one = start.toggle("exposure")
        assertTrue(one.isOpen("exposure"))
        assertFalse(one.isOpen("localContrast"))
        val two = one.toggle("localContrast")
        assertTrue(two.isOpen("exposure") && two.isOpen("localContrast"))
        assertEquals(one, two.toggle("localContrast"))
        assertEquals(start, one.toggle("exposure"))
    }

    @Test
    fun expandingOrCollapsingNeverChangesModuleStateOrEdits() {
        val model = DarkroomModel(EditSession(openedOf(TestXmp.build(items = listOf(TestXmp.exposureItem(0f))))))
        model.set("exposure", 1f)
        val before = model.panels().map { Triple(it.id, it.on, it.edited) }
        var expanded = ExpandedModules()
        model.panels().forEach { expanded = expanded.toggle(it.id) }
        model.panels().forEach { expanded = expanded.toggle(it.id) }
        assertEquals(before, model.panels().map { Triple(it.id, it.on, it.edited) })
        assertEquals(1, model.session.edits.size)
    }
}
