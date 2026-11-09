// SPDX-License-Identifier: GPL-3.0-or-later
package darkdroid.ui

import darkdroid.settings.Workflow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class ModuleGroupsTest {
    private val appOps = listOf(
        "temperature", "highlights", "exposure", "channelmixerrgb", "colorbalancergb", "bilat", "sharpen", "flip", "crop",
        "lens",
    )

    private fun panel(op: String, on: Boolean = false) = ModulePanel(op, op, emptyList(), false, on, operation = op)

    @Test
    fun thePresetsAreDarktablesAndFollowTheWorkflow() {
        assertEquals(listOf("base", "color", "correct", "effect"), ModuleGroups.preset(Workflow.SIGMOID).map { it.name })
        assertEquals(
            listOf(ModuleGroupIcon.BASIC, ModuleGroupIcon.COLOR, ModuleGroupIcon.CORRECT, ModuleGroupIcon.EFFECT),
            ModuleGroups.preset(Workflow.DISPLAY_REFERRED).map { it.icon },
        )
        val base = { w: Workflow -> ModuleGroups.preset(w)[0].operations }
        assertEquals(listOf("sigmoid", "toneequal"), base(Workflow.SIGMOID).take(2))
        assertEquals(listOf("filmicrgb", "toneequal"), base(Workflow.FILMIC).take(2))
        assertEquals(listOf("agx", "toneequal"), base(Workflow.AGX).take(2))
        assertEquals(listOf("filmicrgb", "sigmoid", "agx", "toneequal"), base(Workflow.NONE).take(4))
        assertEquals(listOf("basecurve", "toneequal"), base(Workflow.DISPLAY_REFERRED).take(2))
        assertTrue("shadhi" in base(Workflow.DISPLAY_REFERRED) && "shadhi" !in base(Workflow.SIGMOID))
        assertTrue("velvia" in ModuleGroups.preset(Workflow.DISPLAY_REFERRED)[1].operations)
        assertTrue("primaries" in ModuleGroups.preset(Workflow.FILMIC)[1].operations)
        assertTrue("diffuse" in ModuleGroups.preset(Workflow.AGX)[3].operations)
    }

    @Test
    fun theAppsModulesFallIntoTheSameGroupsInBothPresets() {
        listOf(Workflow.SIGMOID, Workflow.DISPLAY_REFERRED).forEach { w ->
            val groups = ModuleGroups.preset(w).associate { it.name to appOps.filter(it.operations::contains) }
            assertEquals(listOf("highlights", "exposure", "temperature", "bilat", "flip", "crop").sorted(), groups["base"]!!.sorted())
            assertEquals(listOf("channelmixerrgb", "colorbalancergb"), groups["color"])
            assertEquals(listOf("sharpen", "lens"), groups["correct"])
            assertEquals(emptyList<String>(), groups["effect"])
        }
    }

    @Test
    fun groupsWithoutAnAppModuleAreHidden() {
        val shown = ModuleGroups.shown(Workflow.SIGMOID, appOps)
        assertEquals(listOf("active modules", "base", "color", "correct"), shown.map { it.name })
        assertEquals(ModuleGroupIcon.ACTIVE, shown[0].icon)
        assertEquals(listOf("active modules", "correct"), ModuleGroups.shown(Workflow.SIGMOID, listOf("sharpen")).map { it.name })
    }

    @Test
    fun theDefaultIsColorAndAnUnknownOrHiddenGroupFallsBackToTheActiveModules() {
        val shown = ModuleGroups.shown(Workflow.SIGMOID, appOps)
        assertEquals("color", ModuleGroups.resolve(null, shown, Workflow.SIGMOID).name)
        assertEquals("correct", ModuleGroups.resolve("correct", shown, Workflow.SIGMOID).name)
        assertSame(ModuleGroups.ACTIVE, ModuleGroups.resolve("active modules", shown, Workflow.SIGMOID))
        assertSame(ModuleGroups.ACTIVE, ModuleGroups.resolve("effect", shown, Workflow.SIGMOID))
        assertSame(ModuleGroups.ACTIVE, ModuleGroups.resolve("bogus", shown, Workflow.SIGMOID))
        val onlySharpen = ModuleGroups.shown(Workflow.SIGMOID, listOf("sharpen"))
        assertSame(ModuleGroups.ACTIVE, ModuleGroups.resolve(null, onlySharpen, Workflow.SIGMOID))
    }

    @Test
    fun tappingTheSelectedGroupShowsTheActiveModules() {
        val (_, base, color) = ModuleGroups.shown(Workflow.SIGMOID, appOps)
        assertSame(color, ModuleGroups.tapped(base, color))
        assertSame(ModuleGroups.ACTIVE, ModuleGroups.tapped(color, color))
        assertSame(ModuleGroups.ACTIVE, ModuleGroups.tapped(ModuleGroups.ACTIVE, ModuleGroups.ACTIVE))
        assertSame(base, ModuleGroups.tapped(ModuleGroups.ACTIVE, base))
    }

    @Test
    fun aGroupListsItsModulesWithTheLastOfThePipeOnTop() {
        val panels = appOps.map { panel(it, on = it == "exposure" || it == "sharpen") }
        val order = appOps.withIndex().associate { it.value to it.index }
        val base = ModuleGroups.preset(Workflow.SIGMOID)[0]
        assertEquals(
            listOf("crop", "flip", "bilat", "exposure", "highlights", "temperature"),
            ModuleGroups.visible(panels, base, order).map { it.operation },
        )
        assertEquals(listOf("sharpen", "exposure"), ModuleGroups.visible(panels, ModuleGroups.ACTIVE, order).map { it.operation })
        // an operation without a position goes last
        assertEquals(
            listOf("flip", "bilat", "exposure", "highlights", "temperature", "crop"),
            ModuleGroups.visible(panels, base, order - "crop").map { it.operation },
        )
    }
}
