// SPDX-License-Identifier: GPL-3.0-or-later
package darkdroid.ui

import darkdroid.settings.Workflow

/** darktable's module-group icons (dtgtk/paint.c `dtgtk_cairo_paint_modulegroup_*`). */
enum class ModuleGroupIcon { ACTIVE, BASIC, COLOR, CORRECT, EFFECT }

/** One module group: its name, its icon and darktable's operations in it. */
class ModuleGroup(val name: String, val icon: ModuleGroupIcon, val operations: List<String>)

/**
 * darktable's module groups (libs/modulegroups.c). The built-in presets "workflow: scene-referred" and
 * "workflow: display-referred" are copied word for word; the preset follows the app's workflow (display-referred
 * uses its preset, every other workflow the scene-referred one, whose tone mapper is the workflow's). Before the named
 * groups comes darktable's "active modules" group: the modules switched on. Groups without an app module are hidden.
 * Inside a group, the modules are listed like in darktable's right panel: the last one of the pixelpipe on top.
 */
object ModuleGroups {
    /** darktable's "active modules" group (DT_MODULEGROUP_ACTIVE_PIPE). */
    val ACTIVE = ModuleGroup("active modules", ModuleGroupIcon.ACTIVE, emptyList())

    /** darktable's selected group by default: `plugins/darkroom/groups` = 2, the second named group. */
    private const val DEFAULT_INDEX = 1

    fun preset(workflow: Workflow): List<ModuleGroup> =
        if (workflow == Workflow.DISPLAY_REFERRED) DISPLAY_REFERRED else sceneReferred(workflow)

    /** The groups to show for the app's [operations]: "active modules" and every named group holding one of them. */
    fun shown(workflow: Workflow, operations: Collection<String>): List<ModuleGroup> =
        listOf(ACTIVE) + preset(workflow).filter { g -> g.operations.any { it in operations } }

    /**
     * The group shown for the remembered [selected] name: darktable's default ("color") when nothing is remembered,
     * "active modules" when the group is not shown.
     */
    fun resolve(selected: String?, shown: List<ModuleGroup>, workflow: Workflow): ModuleGroup {
        val name = selected ?: preset(workflow)[DEFAULT_INDEX].name
        return shown.firstOrNull { it.name == name } ?: ACTIVE
    }

    /** darktable's `_lib_modulegroups_toggle`: tapping the selected group deselects it, which shows the active modules. */
    fun tapped(current: ModuleGroup, tapped: ModuleGroup): ModuleGroup = if (tapped.name == current.name) ACTIVE else tapped

    /**
     * The panels of [group], the last in the pixelpipe ([order]: positions by operation) first. An operation without a
     * position goes last.
     */
    fun visible(panels: List<ModulePanel>, group: ModuleGroup, order: Map<String, Int>): List<ModulePanel> =
        panels.filter { if (group.icon == ModuleGroupIcon.ACTIVE) it.on else it.operation in group.operations }
            .sortedByDescending { order[it.operation] ?: Int.MIN_VALUE }

    private val CORRECT = listOf(
        "cacorrect", "cacorrectrgb", "denoiseprofile", "hazeremoval", "hotpixels", "lens", "retouch", "liquify",
        "rasterfile", "sharpen", "nlmeans",
    )

    private val DISPLAY_REFERRED = listOf(
        ModuleGroup("base", ModuleGroupIcon.BASIC, listOf(
            "basecurve", "toneequal", "crop", "ashift", "flip", "exposure", "temperature", "rgbcurve", "rgblevels", "bilat",
            "shadhi", "highlights",
        )),
        ModuleGroup("color", ModuleGroupIcon.COLOR, listOf(
            "channelmixerrgb", "colorbalancergb", "colorcorrection", "colorzones", "monochrome", "velvia",
        )),
        ModuleGroup("correct", ModuleGroupIcon.CORRECT, CORRECT),
        ModuleGroup("effect", ModuleGroupIcon.EFFECT, listOf(
            "borders", "enlargecanvas", "colorize", "graduatednd", "grain", "overlay", "splittoning", "vignette",
            "watermark", "censorize",
        )),
    )

    private fun sceneReferred(workflow: Workflow): List<ModuleGroup> {
        val none = workflow == Workflow.NONE
        val toneMappers = listOfNotNull(
            "filmicrgb".takeIf { workflow == Workflow.FILMIC || none },
            "sigmoid".takeIf { workflow == Workflow.SIGMOID || none },
            "agx".takeIf { workflow == Workflow.AGX || none },
        )
        return listOf(
            ModuleGroup("base", ModuleGroupIcon.BASIC, toneMappers + listOf(
                "toneequal", "crop", "ashift", "flip", "exposure", "temperature", "bilat", "highlights",
            )),
            ModuleGroup("color", ModuleGroupIcon.COLOR, listOf(
                "channelmixerrgb", "colorbalancergb", "colorequal", "colorharmonizer", "primaries",
            )),
            ModuleGroup("correct", ModuleGroupIcon.CORRECT, CORRECT),
            ModuleGroup("effect", ModuleGroupIcon.EFFECT, listOf(
                "atrous", "borders", "enlargecanvas", "graduatednd", "grain", "overlay", "vignette", "watermark",
                "censorize", "blurs", "diffuse",
            )),
        )
    }
}
