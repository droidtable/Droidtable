// SPDX-License-Identifier: GPL-3.0-or-later
package droidtable.ui

import kotlin.math.sqrt

/**
 * One structure line of darktable 5.6.2's "rotate and perspective" module (ashift.c `dt_iop_ashift_line_t`): its end
 * points in ashift's input pixel coordinates (before orientation), LSD's width, the fit weight and the line type flags.
 * Pure JVM data.
 */
data class AshiftLine(
    val x1: Float,
    val y1: Float,
    val x2: Float,
    val y2: Float,
    val type: Int,
    val width: Float = 1f,
    val weight: Float = 1f,
) {
    val length: Float get() = sqrt((x2 - x1) * (x2 - x1) + (y2 - y1) * (y2 - y1))

    val selected: Boolean get() = type and SELECTED != 0
    val vertical: Boolean get() = type and DIRVERT != 0
    val relevant: Boolean get() = type and RELEVANT != 0

    companion object {
        // dt_iop_ashift_linetype_t
        const val IRRELEVANT = 0
        const val RELEVANT = 1
        const val DIRVERT = 2
        const val SELECTED = 4
        const val MASK = RELEVANT or DIRVERT or SELECTED
        const val VERTICAL_NOT_SELECTED = RELEVANT or DIRVERT
        const val HORIZONTAL_NOT_SELECTED = RELEVANT
        const val VERTICAL_SELECTED = RELEVANT or DIRVERT or SELECTED
        const val HORIZONTAL_SELECTED = RELEVANT or SELECTED

        /** `_draw_basic_line`: a drawn line has width and weight 1. */
        fun drawn(x1: Float, y1: Float, x2: Float, y2: Float, type: Int) = AshiftLine(x1, y1, x2, y2, type)

        /** `_draw_retrieve_line_type`: a drawn line is horizontal when it runs more along x than along y. */
        fun drawnType(x1: Float, y1: Float, x2: Float, y2: Float): Int =
            if (kotlin.math.abs(x1 - x2) > kotlin.math.abs(y1 - y2)) HORIZONTAL_SELECTED else VERTICAL_SELECTED
    }
}
