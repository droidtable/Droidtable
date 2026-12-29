// SPDX-License-Identifier: GPL-3.0-or-later
package droidtable.ui

import droidtable.storage.EditOutcome

/**
 * An rgb curve or rgb levels picker the region editor measures for: the card ([panelId]), the tab it was started from
 * ([channel], desktop's g->channel at pick time) and what the measurement becomes ([action]). Every picker reads
 * dd_host_pick_stats (protocol 15/24) at the module's input, like desktop's module pickers.
 */
class RgbPick(val panelId: String, val channel: Int, val action: Action) {
    enum class Action(val hint: String) {
        /** rgb curve "create curve" (desktop: drag / ctrl+drag / shift+drag over an area). */
        CURVE_FLAT("Drag a region; a flat curve is created from its darkest, mean and brightest values"),
        CURVE_POSITIVE("Drag a region; a positive curve is created from its darkest, mean and brightest values"),
        CURVE_NEGATIVE("Drag a region; a negative curve is created from its darkest, mean and brightest values"),
        /** rgb curve "show color": the region's mean and range drawn on the graph. */
        CURVE_SHOW("Drag a region; its mean and range are shown on the graph"),
        LEVELS_BLACK("Drag a region; its mean (red channel) becomes the black point"),
        LEVELS_GRAY("Drag a region; its mean (red channel) becomes the medium gray point"),
        LEVELS_WHITE("Drag a region; its mean (red channel) becomes the white point"),
        /** rgb levels "auto region" (the whole image is "auto", measured without the region editor). */
        LEVELS_AUTO("Drag a region; the levels are set from its darkest and brightest pixels"),
    }

    /** The darktable operation the picker measures at. */
    val operation: String
        get() = if (action.name.startsWith("CURVE")) DarkroomModel.RGB_CURVE else DarkroomModel.RGB_LEVELS
}

/** What a finished rgb curve / rgb levels measurement does to the card's params (pure logic, RgbCurveEditorTest/RgbLevelsEditorTest). */
object RgbPicks {
    /**
     * darktable's "create curve" inserts the box minimum next to the (0,0) node even when it is 0 (black pixels in the
     * box), or the maximum next to (1,1) when it is 1: two nodes at the same input value, a curve darktable cannot
     * interpolate (CurveDataSample fails and its table keeps old or uninitialized values). The app writes the same params
     * as desktop and says so.
     */
    const val NOTE_INVALID_CURVE = "The picked area holds black or clipped pixels, so darktable's create curve put two nodes at " +
        "the same input value; darktable renders such a curve unpredictably. Undo it or pick another area."

    /** The notice after [pick] was applied: [NOTE_INVALID_CURVE] when the created curve has nodes that are not increasing. */
    fun notice(m: DarkroomModel, pick: RgbPick): String? {
        if (pick.operation != DarkroomModel.RGB_CURVE || pick.action == RgbPick.Action.CURVE_SHOW) return null
        val (xs, _) = m.rgbCurveParams(pick.panelId).nodes(pick.channel)
        for (i in 0 until xs.size - 1) if (xs[i + 1] <= xs[i]) return NOTE_INVALID_CURVE
        return null
    }

    /** The whole image, for rgb levels' "auto" button (desktop measures the whole preview input). */
    val WHOLE_IMAGE = doubleArrayOf(0.0, 0.0, 1.0, 1.0)

    /**
     * Applies dd_host_pick_stats' [stats] for [pick] through [m] (one batched edit); `null` for "show color", which
     * changes no params (the view model keeps the stats for the graph overlay).
     */
    fun apply(m: DarkroomModel, pick: RgbPick, stats: FloatArray): EditOutcome? = when (pick.action) {
        RgbPick.Action.CURVE_FLAT -> m.rgbCurveCreateCurve(pick.panelId, pick.channel, stats, RgbCurveMath.CreateCurve.FLAT)
        RgbPick.Action.CURVE_POSITIVE ->
            m.rgbCurveCreateCurve(pick.panelId, pick.channel, stats, RgbCurveMath.CreateCurve.POSITIVE)
        RgbPick.Action.CURVE_NEGATIVE ->
            m.rgbCurveCreateCurve(pick.panelId, pick.channel, stats, RgbCurveMath.CreateCurve.NEGATIVE)
        RgbPick.Action.CURVE_SHOW -> null
        RgbPick.Action.LEVELS_BLACK -> m.rgbLevelsPick(pick.panelId, pick.channel, RgbLevelsEditor.BLACK, stats)
        RgbPick.Action.LEVELS_GRAY -> m.rgbLevelsPick(pick.panelId, pick.channel, RgbLevelsEditor.GRAY, stats)
        RgbPick.Action.LEVELS_WHITE -> m.rgbLevelsPick(pick.panelId, pick.channel, RgbLevelsEditor.WHITE, stats)
        RgbPick.Action.LEVELS_AUTO -> m.rgbLevelsAuto(pick.panelId, pick.channel, stats)
    }
}
