// SPDX-License-Identifier: GPL-3.0-or-later
package droidtable.ui

import droidtable.storage.BlendParams
import kotlin.math.abs

/**
 * The 4-marker ramp of one blendif in/out channel, as darktable's gradient slider
 * (`src/dtgtk/gradientslider.c` + `blend_gui.c`'s filter): positions p0..p3 in 0..1; the mask
 * factor is 0 below p0, ramps up over p0..p1, is 1 over p1..p2, ramps down over p2..p3 and is 0
 * above p3 (blend.c `_blendif_compute_factor`), flipped when the channel's polarity bit is set.
 * Markers keep their order: marker k clamps into [p[k-1], p[k+1]] (gradientslider.c
 * `_clamp_marker`). Markers 1 and 2 are the upper (top) ones, 0 and 3 the lower (bottom) ones.
 * Pure JVM logic; the Compose slider in MaskScreens.kt only draws and feeds it drags.
 */
object BlendifRamp {
    const val MARKERS = 4

    /** The 4 ramp points of [channel] read from [blend]. */
    fun positions(blend: BlendParams, channel: Int): FloatArray =
        FloatArray(MARKERS) { blend.blendifParam(channel, it) }

    /** A copy of [positions] with marker [index] moved to [value], clamped to its neighbours like `_clamp_marker`. */
    fun moveMarker(positions: FloatArray, index: Int, value: Float): FloatArray {
        require(index in 0 until MARKERS)
        val min = if (index == 0) 0f else positions[index - 1]
        val max = if (index == MARKERS - 1) 1f else positions[index + 1]
        return positions.copyOf().also { it[index] = value.coerceIn(min, max) }
    }

    /**
     * The marker index for a touch at channel value [x]: the nearest marker of the touched side
     * within [tol] — the top markers 1,2 when [up], the bottom ones 0,3 otherwise, like
     * gradientslider.c's `_get_active_marker_from_screen`; -1 when none is close enough.
     */
    fun markerAt(positions: FloatArray, x: Float, up: Boolean, tol: Float): Int {
        val candidates = if (up) listOf(1, 2) else listOf(0, 3)
        val best = candidates.minByOrNull { abs(positions[it] - x) } ?: return -1
        return if (abs(positions[best] - x) <= tol) best else -1
    }

    /** The mask factor of the ramp at channel value [x] (blend.c `_blendif_compute_factor`); [invert] flips it. */
    fun factorAt(positions: FloatArray, x: Float, invert: Boolean): Float {
        val p = positions
        val f = when {
            x <= p[0] -> 0f
            x < p[1] -> (x - p[0]) / (p[1] - p[0]).coerceAtLeast(1e-6f)
            x <= p[2] -> 1f
            x < p[3] -> 1f - (x - p[2]) / (p[3] - p[2]).coerceAtLeast(1e-6f)
            else -> 0f
        }
        return if (invert) 1f - f else f
    }
}
