// SPDX-License-Identifier: GPL-3.0-or-later
package droidtable.ui

import droidtable.engine.EngineProtocol
import droidtable.storage.EditOutcome

/**
 * AgX's five color pickers (agx.c gui_init: the white and black relative exposure, "auto tune levels", the pivot's
 * relative exposure and its target output) on the app's region editor: which engine statistics each picker needs
 * (dd_host_agx_pick, one session-info request per statistic) and how they become params ([DarkroomModel.agxApplyPick]).
 */
object AgxPicks {
    /** The pick targets ([EngineProtocol.PICK_AGX]) the picker reads, in request order. */
    fun targets(which: AgxMath.Picker): List<String> = when (which) {
        AgxMath.Picker.BLACK -> listOf(EngineProtocol.PICK_AGX_MIN)
        AgxMath.Picker.WHITE -> listOf(EngineProtocol.PICK_AGX_MAX)
        AgxMath.Picker.AUTO_TUNE -> listOf(EngineProtocol.PICK_AGX_MIN, EngineProtocol.PICK_AGX_MAX)
        AgxMath.Picker.PIVOT_X, AgxMath.Picker.PIVOT_XY -> listOf(EngineProtocol.PICK_AGX_LUMINANCE)
    }

    /** The region editor's hint: desktop's picker tooltips. */
    fun hint(which: AgxMath.Picker): String = when (which) {
        AgxMath.Picker.BLACK -> "Drag a region: its darkest value becomes the black point"
        AgxMath.Picker.WHITE -> "Drag a region: its brightest value becomes the white point"
        AgxMath.Picker.AUTO_TUNE -> "Drag a region: set black and white relative exposure from it"
        AgxMath.Picker.PIVOT_X -> "Drag a region: its average luminance sets the pivot relative to mid-gray"
        AgxMath.Picker.PIVOT_XY ->
            "Drag a region: its average luminance sets the pivot; the output follows the current curve"
    }

    /** Applies the measured [values] (pick target to value) to the card [panelId]. */
    fun apply(model: DarkroomModel, panelId: String, which: AgxMath.Picker, values: Map<String, Double>): EditOutcome {
        if (targets(which).any { values[it]?.isFinite() != true }) return EditOutcome.OUT_OF_RANGE
        fun v(target: String) = values[target]?.toFloat() ?: 0f
        return model.agxApplyPick(
            panelId, which, v(EngineProtocol.PICK_AGX_MIN), v(EngineProtocol.PICK_AGX_MAX),
            v(EngineProtocol.PICK_AGX_LUMINANCE),
        )
    }
}
