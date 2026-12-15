// SPDX-License-Identifier: GPL-3.0-or-later
package droidtable.ui

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * The zoom of the full-screen editors (masks, retouch, graduated density, rotate, perspective), like the darkroom's
 * ([ViewTransform], [ZoomDetail]): desktop's 1600 % limit and double-tap 100 % measured against the editor photo's 1:1
 * width, and the visible part of the photo for its sharp zoomed render. The editors draw the photo fitted with an inset,
 * rotated (rotate) or projectively warped (perspective); this is the pure geometry of those cases (EditorZoomTest).
 */
object EditorZoom {
    /**
     * The view of an editor photo [bitmapW] x [bitmapH] drawn at [left], [top], [width] x [height] (the [CropViewport])
     * and turned by [turnDegrees] about that rectangle's center, in a [viewW] x [viewH] canvas: the zoomed-render
     * request and the screen pixels per photo pixel.
     */
    fun rotatedRequest(
        viewW: Float, viewH: Float, left: Float, top: Float, width: Float, height: Float, turnDegrees: Float,
        bitmapW: Int, fullWidth: Float,
    ): ZoomDetail.Request? {
        if (width <= 0f || height <= 0f || bitmapW < 1) return null
        val cx = left + width / 2
        val cy = top + height / 2
        val visible = if (abs(turnDegrees) < 1e-4f) {
            floatArrayOf(-left / width, -top / height, (viewW - left) / width, (viewH - top) / height)
        } else {
            val corners = listOf(left to top, left + width to top, left + width to top + height, left to top + height)
                .map { (x, y) -> turn(x, y, cx, cy, turnDegrees) }
            ZoomDetail.visibleThrough(viewW, viewH, corners) { x, y ->
                val (ux, uy) = turn(x, y, cx, cy, -turnDegrees)
                (ux - left) / width to (uy - top) / height
            }
        }
        return ZoomDetail.requestFor(visible, width / bitmapW, bitmapW, fullWidth)
    }

    /** ([x], [y]) turned by [degrees] (clockwise on screen, like Compose's rotate) about ([cx], [cy]). */
    fun turn(x: Float, y: Float, cx: Float, cy: Float, degrees: Float): Pair<Float, Float> {
        val r = Math.toRadians(degrees.toDouble())
        val c = cos(r).toFloat()
        val s = sin(r).toFloat()
        val dx = x - cx
        val dy = y - cy
        return cx + dx * c - dy * s to cy + dx * s + dy * c
    }

    /**
     * The mean screen pixels per photo pixel of a [bitmapW] x [bitmapH] photo warped onto the quad [corners] (x, y of
     * its top left, top right, bottom right, bottom left on screen): the square root of the area ratio.
     */
    fun quadMagnification(corners: FloatArray, bitmapW: Int, bitmapH: Int): Float {
        if (corners.size != 8 || bitmapW < 1 || bitmapH < 1) return 0f
        var twice = 0f
        for (i in 0 until 4) {
            val j = (i + 1) % 4
            twice += corners[2 * i] * corners[2 * j + 1] - corners[2 * j] * corners[2 * i + 1]
        }
        return sqrt(abs(twice) / 2 / (bitmapW.toFloat() * bitmapH))
    }

    /**
     * The fit the zoom limits are measured against when the photo is shown [magnification1] screen pixels per photo
     * pixel at scale 1 (the perspective editor's warp): the photo's size on screen at scale 1.
     */
    fun photoFit(magnification1: Float, bitmapW: Int, bitmapH: Int): ViewTransform.Fit =
        ViewTransform.Fit(magnification1 * bitmapW, magnification1 * bitmapH)
}
