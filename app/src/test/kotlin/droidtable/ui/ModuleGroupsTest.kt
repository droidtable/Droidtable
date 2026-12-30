// SPDX-License-Identifier: GPL-3.0-or-later
package droidtable.ui

import droidtable.settings.Workflow
import droidtable.storage.ModuleLayouts
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class ModuleGroupsTest {
    private val appOps = listOf(
        "temperature", "highlights", "exposure", "channelmixerrgb", "colorbalancergb", "bilat", "sharpen", "flip", "crop",
        "lens", "grain", "censorize", "blurs", "enlargecanvas", "borders", "retouch", "colorharmonizer", "bloom",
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
        // rgb curve and rgb levels: in the display-referred preset's "base" group, but not in any group of the default
        // scene-referred preset (they only carry IOP_GROUP_TONE|GRADING and that preset has no tone group, like
        // desktop — there they appear under "active modules" only, when switched on)
        assertTrue("rgbcurve" in base(Workflow.DISPLAY_REFERRED) && "rgblevels" in base(Workflow.DISPLAY_REFERRED))
        assertTrue("rgbcurve" !in base(Workflow.SIGMOID) && "rgblevels" !in base(Workflow.SIGMOID))
        assertTrue("velvia" in ModuleGroups.preset(Workflow.DISPLAY_REFERRED)[1].operations)
        assertTrue("primaries" in ModuleGroups.preset(Workflow.FILMIC)[1].operations)
        assertTrue("diffuse" in ModuleGroups.preset(Workflow.AGX)[3].operations)
    }

    @Test
    fun theAppsModulesFallIntoTheSameGroupsInBothPresets() {
        listOf(Workflow.SIGMOID, Workflow.DISPLAY_REFERRED).forEach { w ->
            val groups = ModuleGroups.preset(w).associate { it.name to appOps.filter(it.operations::contains) }
            assertEquals(listOf("highlights", "exposure", "temperature", "bilat", "flip", "crop").sorted(), groups["base"]!!.sorted())
            // colorharmonizer is in the scene-referred color group only, like in darktable's presets
            val color = if (w == Workflow.DISPLAY_REFERRED) listOf("channelmixerrgb", "colorbalancergb")
                else listOf("channelmixerrgb", "colorbalancergb", "colorharmonizer")
            assertEquals(color, groups["color"])
            assertEquals(listOf("sharpen", "lens", "retouch"), groups["correct"])
            // blurs is only in the scene-referred effect group; borders, censorize, enlargecanvas and grain in both
            val effect = if (w == Workflow.DISPLAY_REFERRED) listOf("bloom", "borders", "censorize", "enlargecanvas", "grain")
                else listOf("bloom", "blurs", "borders", "censorize", "enlargecanvas", "grain")
            assertEquals(effect, groups["effect"]!!.sorted())
        }
    }

    @Test
    fun groupsWithoutAnAppModuleAreHidden() {
        val shown = ModuleGroups.shown(Workflow.SIGMOID, appOps)
        assertEquals(listOf("active modules", "base", "color", "correct", "effect"), shown.map { it.name })
        assertEquals(ModuleGroupIcon.ACTIVE, shown[0].icon)
        assertEquals(listOf("active modules", "correct"), ModuleGroups.shown(Workflow.SIGMOID, listOf("sharpen")).map { it.name })
    }

    @Test
    fun theDefaultIsColorAndAnUnknownOrHiddenGroupFallsBackToTheActiveModules() {
        val shown = ModuleGroups.shown(Workflow.SIGMOID, appOps)
        assertEquals("color", ModuleGroups.resolve(null, shown, Workflow.SIGMOID).name)
        assertEquals("correct", ModuleGroups.resolve("correct", shown, Workflow.SIGMOID).name)
        assertSame(ModuleGroups.ACTIVE, ModuleGroups.resolve("active modules", shown, Workflow.SIGMOID))
        assertEquals("effect", ModuleGroups.resolve("effect", shown, Workflow.SIGMOID).name)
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
    fun theSelectedGroupIsTheOneWithTheHighlightedBackground() {
        val (_, base, color) = ModuleGroups.shown(Workflow.SIGMOID, appOps)
        assertTrue(ModuleGroups.isSelected(color, color))
        assertTrue(!ModuleGroups.isSelected(color, base))
        assertTrue(!ModuleGroups.isSelected(ModuleGroups.ACTIVE, color))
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

    @Test
    fun theSearchMatchesTitleAndOperationCaseInsensitivelyAndSortsAlphabetically() {
        val panels = listOf(
            ModulePanel("rgbcurve", "RGB curve", emptyList(), false, operation = "rgbcurve"),
            ModulePanel("rgblevels", "RGB levels", emptyList(), false, operation = "rgblevels"),
            ModulePanel("vignette", "Vignette", emptyList(), false, operation = "vignette"),
            ModulePanel("bilat", "Local contrast", emptyList(), false, operation = "bilat"),
            ModulePanel("temperature", "White balance", emptyList(), false, operation = "temperature"),
        )
        // a blank query matches nothing
        assertTrue(ModuleGroups.search(panels, "").isEmpty())
        assertTrue(ModuleGroups.search(panels, "   ").isEmpty())
        assertTrue(ModuleGroups.search(panels, "xyz").isEmpty())
        // by title, case-insensitive
        assertEquals(listOf("RGB curve", "RGB levels"), ModuleGroups.search(panels, "rgb").map { it.title })
        assertEquals(listOf("RGB curve"), ModuleGroups.search(panels, "RGB CURVE").map { it.title })
        assertEquals(listOf("RGB curve"), ModuleGroups.search(panels, "curve").map { it.title })
        // by operation ("bilat" is local contrast's operation), and results are alphabetical by title
        assertEquals(listOf("Local contrast"), ModuleGroups.search(panels, "BILAT").map { it.title })
        assertEquals(
            listOf("RGB curve", "RGB levels", "Vignette", "White balance"),
            ModuleGroups.search(panels, "e").map { it.title },
        )
    }

    @Test
    fun missingModulesAreListedByNameForSceneReferredWorkflowsOnly() {
        val ops = appOps + listOf("ashift", "toneequal", "sigmoid", "primaries", "colorequal", "vignette")
        val color = ModuleGroups.preset(Workflow.SIGMOID)[1]
        // the color group holds only app modules now: nothing is missing
        val missing = ModuleGroups.missing(Workflow.SIGMOID, color, ops)
        assertTrue(missing.isEmpty())
        // effect: darktable's names, the last in the v5.0 pixelpipe first ("borders" is an app module now)
        val effect = ModuleGroups.missing(Workflow.SIGMOID, ModuleGroups.preset(Workflow.SIGMOID)[3], ops)
        assertEquals(
            listOf("watermark", "contrast equalizer", "diffuse or sharpen", "graduated density", "composite"),
            effect.map { it.name },
        )
        // the workflow's tone mapper: filmic is missing in the filmic workflow, none in sigmoid's
        assertTrue(ModuleGroups.missing(Workflow.SIGMOID, ModuleGroups.preset(Workflow.SIGMOID)[0], ops).isEmpty())
        assertEquals(listOf("filmic rgb"),
            ModuleGroups.missing(Workflow.FILMIC, ModuleGroups.preset(Workflow.FILMIC)[0], ops).map { it.name })
        // never for display-referred, nor for the active modules
        assertTrue(ModuleGroups.missing(Workflow.DISPLAY_REFERRED, ModuleGroups.preset(Workflow.DISPLAY_REFERRED)[3], ops).isEmpty())
        assertTrue(ModuleGroups.missing(Workflow.SIGMOID, ModuleGroups.ACTIVE, ops).isEmpty())
    }

    @Test
    fun deprecatedModuleNamesResolveForTheirHeaders() {
        assertEquals("filmic", ModuleGroups.nameOf("filmic"))
        assertEquals("crop and rotate", ModuleGroups.nameOf("clipping"))
        assertEquals("legacy equalizer", ModuleGroups.nameOf("equalizer"))
        assertEquals("somefuturemodule", ModuleGroups.nameOf("somefuturemodule"))
        // headers are not deprecated by default
        assertFalse(ModuleGroups.Missing("x", "X").deprecated)
        assertEquals("filmic", ModuleLayouts.DEPRECATED_OPERATIONS.first { ModuleGroups.nameOf(it) == "filmic" })
        assertEquals(16, ModuleLayouts.DEPRECATED_OPERATIONS.size)
    }
}