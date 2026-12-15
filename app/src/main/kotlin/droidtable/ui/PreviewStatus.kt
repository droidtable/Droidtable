// SPDX-License-Identifier: GPL-3.0-or-later
package droidtable.ui

import kotlin.math.roundToInt

/**
 * The status line under the darkroom photo: "Updating..." while a preview render or the zoomed view's sharp render of
 * the visible rectangle runs (after a zoom or pan the scaled preview is blurry until then), then the preview's size
 * and render time and a hint for the current zoom state.
 */
object PreviewStatus {
    fun label(
        rendering: Boolean, zoomUpdating: Boolean, width: Int, height: Int, millis: Long,
        zoomed: Boolean, panned: Boolean, scale: Float, percent: Float? = null,
    ): String =
        (if (rendering || zoomUpdating) "Updating... " else "") +
            "$width x $height px, ${millis / 1000} s" +
            when {
                // desktop's zoom label: percent of the image's pixels, once the 1:1 width is known
                zoomed && percent != null -> ", %d %% (double-tap to fit)".format(percent.roundToInt())
                zoomed -> ", %.1fx (double-tap to fit)".format(scale)
                panned -> ", moved (double-tap to center)"
                else -> ", pinch or double-tap to zoom"
            }
}
