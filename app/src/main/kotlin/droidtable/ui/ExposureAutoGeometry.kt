// SPDX-License-Identifier: GPL-3.0-or-later
package droidtable.ui

import androidx.compose.ui.geometry.Rect

/**
 * The exposure-auto region editor's pure math (JVM-tested in ExposureAutoGeometryTest); the Compose screen in
 * ExposureAutoScreens.kt only draws and wires. The editor shows the preview bitmap fitted into the view like
 * ContentScale.Fit (centered, see [ViewTransform.fit]), and the user drags a rectangle over it.
 */
object ExposureAutoGeometry {

    /** The minimum drag size as a fraction of the image, so a tap is no region. */
    const val MIN_FRACTION = 0.02f

    /**
     * The drag rectangle [rect] in view coordinates mapped to the pick box normalized to the displayed image
     * (x0, y0, x1, y1 in 0..1, sorted and clamped), or `null` when the image is not shown or the rectangle is
     * smaller than [MIN_FRACTION] of the image.
     */
    fun normalizedBox(rect: Rect, viewW: Float, viewH: Float, imageW: Int, imageH: Int): DoubleArray? {
        val fit = ViewTransform.fit(viewW, viewH, imageW, imageH)
        if (fit.width <= 0f || fit.height <= 0f) return null
        val originX = (viewW - fit.width) / 2f
        val originY = (viewH - fit.height) / 2f
        val x0 = ((rect.left - originX) / fit.width).coerceIn(0f, 1f)
        val y0 = ((rect.top - originY) / fit.height).coerceIn(0f, 1f)
        val x1 = ((rect.right - originX) / fit.width).coerceIn(0f, 1f)
        val y1 = ((rect.bottom - originY) / fit.height).coerceIn(0f, 1f)
        val left = minOf(x0, x1); val right = maxOf(x0, x1)
        val top = minOf(y0, y1); val bottom = maxOf(y0, y1)
        if (right - left < MIN_FRACTION || bottom - top < MIN_FRACTION) return null
        return doubleArrayOf(left.toDouble(), top.toDouble(), right.toDouble(), bottom.toDouble())
    }
}
