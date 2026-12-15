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
                zoomed -> ", ${zoomLabel(scale, percent)} (double-tap to fit)"
                panned -> ", moved (double-tap to center)"
                else -> ", pinch or double-tap to zoom"
            }

    /** desktop's zoom label: the zoom in percent of the image's pixels once its 1:1 width is known, else the magnification. */
    fun zoomLabel(scale: Float, percent: Float?): String =
        if (percent != null && percent.isFinite()) "%d %%".format(percent.roundToInt()) else "%.1fx".format(scale)
}
