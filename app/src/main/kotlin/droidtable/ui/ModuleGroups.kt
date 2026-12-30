// SPDX-License-Identifier: GPL-3.0-or-later
package droidtable.ui

import droidtable.settings.Workflow
import droidtable.storage.ModuleLayouts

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

    /**
     * darktable's names (each module's `name()`) of the scene-referred preset's modules, in darktable 5.6.2's v5.0
     * pixelpipe order (iop_order.c `v50_order`), first processed first. Used for the placeholder headers of the
     * modules the app cannot edit yet.
     */
    private val SCENE_REFERRED_NAMES = linkedMapOf(
        "rasterfile" to "external raster masks", "cacorrect" to "raw chromatic aberrations", "hotpixels" to "hot pixels",
        "denoiseprofile" to "denoise (profiled)", "cacorrectrgb" to "chromatic aberrations", "hazeremoval" to "haze removal",
        "enlargecanvas" to "enlarge canvas", "overlay" to "composite", "liquify" to "liquify", "retouch" to "retouch",
        "graduatednd" to "graduated density", "diffuse" to "diffuse or sharpen", "censorize" to "censorize",
        "blurs" to "blurs", "nlmeans" to "astrophoto denoise", "atrous" to "contrast equalizer",
        "colorharmonizer" to "color harmonizer", "sigmoid" to "sigmoid", "agx" to "AgX", "filmicrgb" to "filmic rgb",
        "bloom" to "bloom", "grain" to "grain", "borders" to "framing", "watermark" to "watermark",
    )

    /** A module of darktable's group the app has no card for yet: its operation, darktable's name, and
     *  whether darktable flags it deprecated (IOP_FLAGS_DEPRECATED — shown with a stop sign, never interactive). */
    class Missing(val operation: String, val name: String, val deprecated: Boolean = false)

    /** darktable's `name()` of the deprecated modules, for their headers. */
    private val DEPRECATED_NAMES = mapOf(
        "basicadj" to "basic adjustments", "channelmixer" to "channel mixer", "clahe" to "old local contrast",
        "clipping" to "crop and rotate", "colisa" to "contrast brightness saturation", "colortransfer" to "color transfer",
        "defringe" to "defringe", "equalizer" to "legacy equalizer", "filmic" to "filmic",
        "globaltonemap" to "global tonemap", "invert" to "invert", "levels" to "levels", "relight" to "fill light",
        "spots" to "spot removal", "vibrance" to "vibrance", "zonesystem" to "zone system",
    )

    /** darktable's `name()` of [operation] for a header, falling back to the operation itself. */
    fun nameOf(operation: String): String =
        SCENE_REFERRED_NAMES[operation] ?: DEPRECATED_NAMES[operation] ?: operation

    /**
     * Scene-referred workflows only (a development aid): the modules of [group] that are not among the app's
     * [operations], as name-only placeholders, the last in the pixelpipe first like the cards. None for the
     * display-referred workflow and for "active modules".
     */
    fun missing(workflow: Workflow, group: ModuleGroup, operations: Collection<String>): List<Missing> {
        if (workflow == Workflow.DISPLAY_REFERRED || group.icon == ModuleGroupIcon.ACTIVE) return emptyList()
        val order = SCENE_REFERRED_NAMES.keys.toList()
        return group.operations.filter { it !in operations }
            .sortedByDescending { order.indexOf(it) }
            .map { Missing(it, nameOf(it), it in ModuleLayouts.DEPRECATED_OPERATIONS) }
    }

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

    /** Whether [group] is the [selected] one: the group row highlights its background (like the menubar buttons). */
    fun isSelected(selected: ModuleGroup, group: ModuleGroup): Boolean = selected.name == group.name

    /**
     * The panels of [group], the last in the pixelpipe ([order]: positions by operation) first. An operation without a
     * position goes last.
     */
    fun visible(panels: List<ModulePanel>, group: ModuleGroup, order: Map<String, Int>): List<ModulePanel> =
        panels.filter { if (group.icon == ModuleGroupIcon.ACTIVE) it.on else it.operation in group.operations }
            .sortedByDescending { order[it.operation] ?: Int.MIN_VALUE }

    /**
     * The module search (the magnifier button of the group row): all app modules whose title or operation contains
     * [query] (case-insensitive), alphabetical by title. A blank query matches nothing. A module switched on from the
     * results lands in the "active modules" group through [visible], like any other switched-on module.
     */
    fun search(panels: List<ModulePanel>, query: String): List<ModulePanel> {
        val q = query.trim().lowercase()
        if (q.isEmpty()) return emptyList()
        return panels.filter { q in it.title.lowercase() || q in it.operation.lowercase() || q in it.name.lowercase() }
            .sortedBy { it.title.lowercase() }
    }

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
            "watermark", "censorize", "bloom",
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
                "censorize", "blurs", "diffuse", "bloom",
            )),
        )
    }
}
