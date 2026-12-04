// SPDX-License-Identifier: GPL-3.0-or-later
package droidtable.ui

import kotlin.math.abs

/**
 * The normal (cropped) preview's border inside a focused preview (protocol 18, dd_host_focus_frame): while the retouch
 * editor shows the whole image (crop, framing and the other cropping/decoration modules skipped, like desktop's
 * dt_iop_module_is_skipped), this is the crop frame desktop draws over it (crop.c gui_post_expose, "external": a thin
 * light outline, no dimming). [points] are (x, y) fractions of the focused preview, clockwise from the top left.
 */
class FocusFrame private constructor(val points: List<Pair<Float, Float>>) {
    /** Whether the frame is the whole focused preview (nothing was hidden): then nothing is drawn. */
    val isWholeImage: Boolean
        get() = points.all { (x, y) ->
            (near(x, 0f) || near(x, 1f) || near(y, 0f) || near(y, 1f)) && x in -EPS..1f + EPS && y in -EPS..1f + EPS
        }

    companion object {
        /** DD_FOCUS_FRAME_EDGE x 4 points, two floats each (droidtable_host.h). */
        const val EDGE = 16
        const val COUNT = 2 * 4 * EDGE
        private const val EPS = 1e-3f

        private fun near(a: Float, b: Float) = abs(a - b) <= EPS

        /** The engine's float array; null when absent, of the wrong size or not finite (no frame is drawn then). */
        fun fromEngine(values: FloatArray?): FocusFrame? {
            if (values == null || values.size != COUNT || values.any { !it.isFinite() }) return null
            return FocusFrame(List(COUNT / 2) { values[2 * it] to values[2 * it + 1] })
        }
    }
}
