// SPDX-License-Identifier: GPL-3.0-or-later
package droidtable.ui

import kotlin.math.abs
import kotlin.math.min

/**
 * Zoom and pan of the Darkroom preview (and the full-screen editors, which share it). The image is fitted into the
 * viewport at scale 1; [scale] magnifies it about the viewport center and [offsetX]/[offsetY] move it, in viewport
 * pixels. Panning is free and independent of the image's size: even a fully visible image can be dragged, until it
 * lies completely outside the viewport (a huge portion off-screen); double-tap brings it back to the fitted,
 * centered view. The scale stays within [MIN_SCALE] and a maximum: desktop's 1600 % of the image's pixels
 * ([maxScale]) once the 1:1 width is known, [MAX_SCALE] times the fit before. Pure JVM logic; the Compose layer only
 * feeds it gestures.
 */
class ViewTransform(val scale: Float = MIN_SCALE, val offsetX: Float = 0f, val offsetY: Float = 0f) {
    /** The size the image occupies at scale 1: fitted into the viewport, aspect ratio kept. */
    class Fit(val width: Float, val height: Float)

    val zoomed: Boolean get() = scale > MIN_SCALE + EPSILON

    /** The image is moved away from its fitted, centered position. */
    val panned: Boolean get() = abs(offsetX) > EPSILON || abs(offsetY) > EPSILON

    /** Zooms by [factor] keeping the image point under ([focusX], [focusY]) (viewport pixels from its top left) fixed. */
    fun zoomedBy(
        factor: Float, focusX: Float, focusY: Float, viewW: Float, viewH: Float, fit: Fit, maxScale: Float = MAX_SCALE,
    ): ViewTransform {
        // a view beyond [maxScale] (the comparison's frame differs from the preview's) is not pushed back by a pinch
        val next = (scale * factor).coerceIn(MIN_SCALE, maxOf(maxScale, scale))
        val k = next / scale
        val px = focusX - viewW / 2
        val py = focusY - viewH / 2
        return ViewTransform(next, px - (px - offsetX) * k, py - (py - offsetY) * k).clamped(viewW, viewH, fit)
    }

    fun pannedBy(dx: Float, dy: Float, viewW: Float, viewH: Float, fit: Fit): ViewTransform =
        ViewTransform(scale, offsetX + dx, offsetY + dy).clamped(viewW, viewH, fit)

    /**
     * Double tap: back to the fitted, centered view when zoomed or panned, otherwise [tapScale] at the tapped point
     * (the 1:1 view, [doubleTapScale], where the width is known).
     */
    fun doubleTapped(
        focusX: Float, focusY: Float, viewW: Float, viewH: Float, fit: Fit, tapScale: Float = DOUBLE_TAP_SCALE,
    ): ViewTransform =
        if (zoomed || panned) ViewTransform()
        else ViewTransform().zoomedBy(tapScale, focusX, focusY, viewW, viewH, fit, maxOf(tapScale, MIN_SCALE))

    /**
     * The view was resized (a panel appeared or disappeared, the device rotated). The image centre sits at
     * `view/2 + offset` on screen, so the offset compensates half the size change to keep the centre where it
     * was, then re-clamps for the new size; [fit] is the fit for the NEW size.
     */
    fun resizedTo(oldW: Float, oldH: Float, newW: Float, newH: Float, fit: Fit): ViewTransform =
        ViewTransform(scale, offsetX + (oldW - newW) / 2, offsetY + (oldH - newH) / 2).clamped(newW, newH, fit)

    /**
     * Clamps the offset so the image can be panned freely: the limit is half the viewport plus half the scaled
     * image, i.e. the image may be moved until it lies just fully outside the viewport (a huge portion — or all —
     * of it off-screen). Double-tap [doubleTapped] brings it back to the center.
     */
    fun clamped(viewW: Float, viewH: Float, fit: Fit): ViewTransform {
        val limitX = (viewW + scale * fit.width) / 2
        val limitY = (viewH + scale * fit.height) / 2
        return ViewTransform(scale, offsetX.coerceIn(-limitX, limitX), offsetY.coerceIn(-limitY, limitY))
    }

    companion object {
        const val MIN_SCALE = 1f
        /** The limit while the image's 1:1 width is unknown (and in the editors, which show the preview only). */
        const val MAX_SCALE = 8f
        const val DOUBLE_TAP_SCALE = 2.5f
        /** desktop's `_zoom_constraint_bounds` (`tscaletop`): at most 16 screen pixels per image pixel, 1600 %. */
        const val MAX_PIXEL_ZOOM = 16f
        private const val EPSILON = 0.01f

        /** The scale that shows the image at 1:1 (one image pixel per view pixel) for a [fullWidth] pixel wide image; null when unknown. */
        fun oneToOneScale(fullWidth: Float, fit: Fit): Float? =
            if (fullWidth.isFinite() && fullWidth > 0f && fit.width > 0f) fullWidth / fit.width else null

        /** The zoom limit: desktop's 1600 % of the image's pixels, never below the fit; [MAX_SCALE] while unknown. */
        fun maxScale(fullWidth: Float, fit: Fit): Float =
            oneToOneScale(fullWidth, fit)?.let { maxOf(MIN_SCALE, MAX_PIXEL_ZOOM * it) } ?: MAX_SCALE

        /** Double-tap's scale: the 1:1 view like desktop's 100 %, [DOUBLE_TAP_SCALE] when unknown or not larger than the fit. */
        fun doubleTapScale(fullWidth: Float, fit: Fit): Float =
            oneToOneScale(fullWidth, fit)?.takeIf { it > MIN_SCALE + EPSILON } ?: DOUBLE_TAP_SCALE

        /** The zoom in percent of the image's pixels (desktop's zoom label); null while the 1:1 width is unknown. */
        fun percent(scale: Float, fullWidth: Float, fit: Fit): Float? = oneToOneScale(fullWidth, fit)?.let { 100f * scale / it }

        /** The image fitted into the viewport (like ContentScale.Fit); a zero-sized input fits to nothing. */
        fun fit(viewW: Float, viewH: Float, imageW: Int, imageH: Int): Fit {
            if (viewW <= 0f || viewH <= 0f || imageW <= 0 || imageH <= 0) return Fit(0f, 0f)
            val ratio = min(viewW / imageW, viewH / imageH)
            return Fit(imageW * ratio, imageH * ratio)
        }
    }
}