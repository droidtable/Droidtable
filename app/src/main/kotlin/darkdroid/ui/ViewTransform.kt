// SPDX-License-Identifier: GPL-3.0-or-later
package darkdroid.ui

import kotlin.math.max
import kotlin.math.min

/**
 * Zoom and pan of the Darkroom preview. The image is fitted into the viewport at scale 1; [scale] magnifies it about the
 * viewport center and [offsetX]/[offsetY] move it, in viewport pixels. Every operation keeps the image covering the
 * viewport (no empty border while zoomed in) and the scale within [MIN_SCALE] and [MAX_SCALE]. Pure JVM logic; the
 * Compose layer only feeds it gestures.
 */
class ViewTransform(val scale: Float = MIN_SCALE, val offsetX: Float = 0f, val offsetY: Float = 0f) {
    /** The size the image occupies at scale 1: fitted into the viewport, aspect ratio kept. */
    class Fit(val width: Float, val height: Float)

    val zoomed: Boolean get() = scale > MIN_SCALE + EPSILON

    /** Zooms by [factor] keeping the image point under ([focusX], [focusY]) (viewport pixels from its top left) fixed. */
    fun zoomedBy(factor: Float, focusX: Float, focusY: Float, viewW: Float, viewH: Float, fit: Fit): ViewTransform {
        val next = (scale * factor).coerceIn(MIN_SCALE, MAX_SCALE)
        val k = next / scale
        val px = focusX - viewW / 2
        val py = focusY - viewH / 2
        return ViewTransform(next, px - (px - offsetX) * k, py - (py - offsetY) * k).clamped(viewW, viewH, fit)
    }

    fun pannedBy(dx: Float, dy: Float, viewW: Float, viewH: Float, fit: Fit): ViewTransform =
        ViewTransform(scale, offsetX + dx, offsetY + dy).clamped(viewW, viewH, fit)

    /** Double tap: back to the fitted view when zoomed, otherwise [DOUBLE_TAP_SCALE] at the tapped point. */
    fun doubleTapped(focusX: Float, focusY: Float, viewW: Float, viewH: Float, fit: Fit): ViewTransform =
        if (zoomed) ViewTransform() else ViewTransform().zoomedBy(DOUBLE_TAP_SCALE, focusX, focusY, viewW, viewH, fit)

    /**
     * The view was resized (a panel appeared or disappeared, the device rotated). The image centre sits at
     * `view/2 + offset` on screen, so the offset compensates half the size change to keep the centre where it
     * was, then re-clamps for the new size; [fit] is the fit for the NEW size.
     */
    fun resizedTo(oldW: Float, oldH: Float, newW: Float, newH: Float, fit: Fit): ViewTransform =
        ViewTransform(scale, offsetX + (oldW - newW) / 2, offsetY + (oldH - newH) / 2).clamped(newW, newH, fit)

    fun clamped(viewW: Float, viewH: Float, fit: Fit): ViewTransform {
        val limitX = max(0f, (scale * fit.width - viewW) / 2)
        val limitY = max(0f, (scale * fit.height - viewH) / 2)
        return ViewTransform(scale, offsetX.coerceIn(-limitX, limitX), offsetY.coerceIn(-limitY, limitY))
    }

    companion object {
        const val MIN_SCALE = 1f
        const val MAX_SCALE = 8f
        const val DOUBLE_TAP_SCALE = 2.5f
        private const val EPSILON = 0.01f

        /** The image fitted into the viewport (like ContentScale.Fit); a zero-sized input fits to nothing. */
        fun fit(viewW: Float, viewH: Float, imageW: Int, imageH: Int): Fit {
            if (viewW <= 0f || viewH <= 0f || imageW <= 0 || imageH <= 0) return Fit(0f, 0f)
            val ratio = min(viewW / imageW, viewH / imageH)
            return Fit(imageW * ratio, imageH * ratio)
        }
    }
}