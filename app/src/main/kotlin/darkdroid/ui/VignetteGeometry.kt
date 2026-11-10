// SPDX-License-Identifier: GPL-3.0-or-later
package darkdroid.ui

import kotlin.math.abs

/**
 * The vignette overlay editor's pure math (JVM-tested in VignetteGeometryTest); the Compose screen in
 * VignetteScreens.kt only draws and wires. The editor shows the preview bitmap fitted into the view like
 * ContentScale.Fit (see [ViewTransform.fit]); on it the vignette's inner ellipse (fall-off start, [Params.scale])
 * and outer ellipse (start + fall-off radius, [Params.falloff]) are drawn around [Params.center], exactly the
 * overlay desktop darktable draws in vignette.c gui_post_expose (same pixel formulas, same whratio factors).
 */
object VignetteGeometry {

    /** The editor's editable vignette state: the four fields the overlay controls plus the aspect inputs. */
    data class Params(
        val scale: Float,
        val falloff: Float,
        val centerX: Float,
        val centerY: Float,
        val autoratio: Boolean,
        val whratio: Float,
    )

    /** Which handle of the overlay a touch grabbed. */
    enum class Handle { CENTER, INNER, OUTER }

    /** A handle's axis: ring handles sit on the x or y axis through the center. */
    enum class Axis { X, Y }

    /** One handle in view coordinates. */
    data class HandlePos(val handle: Handle, val axis: Axis, val x: Float, val y: Float)

    /** Touch tolerance for grabbing a handle, in view pixels. */
    const val HANDLE_TOLERANCE_PX = 28f

    /** The vignette center in image pixels: center -1..1 maps to 0..image size (vignette.c gui_post_expose). */
    fun centerPx(p: Params, imageW: Int, imageH: Int): Pair<Float, Float> =
        ((p.centerX + 1f) * 0.5f * imageW) to ((p.centerY + 1f) * 0.5f * imageH)

    /**
     * The inner and outer ellipse semi-axes in image pixels: `scale/200` and `(scale+falloff)/200` of the
     * respective image side, with the whratio aspect factors desktop applies when autoratio is off.
     */
    fun semiAxes(p: Params, imageW: Int, imageH: Int): Pair<Pair<Float, Float>, Pair<Float, Float>> {
        var w = p.scale * 0.005f * imageW
        var h = p.scale * 0.005f * imageH
        var fx = w + p.falloff * 0.005f * imageW
        var fy = h + p.falloff * 0.005f * imageH
        if (!p.autoratio) {
            val bigger = maxOf(imageW, imageH).toFloat()
            val smaller = minOf(imageW, imageH).toFloat()
            val factor1 = bigger / smaller
            if (imageW >= imageH) {
                val factor2 = (2f - p.whratio) * factor1
                if (p.whratio <= 1f) {
                    h *= factor1; w *= p.whratio; fx *= p.whratio; fy *= factor1
                } else {
                    h *= factor2; fy *= factor2
                }
            } else {
                val factor2 = p.whratio * factor1
                if (p.whratio <= 1f) {
                    w *= factor2; fx *= factor2
                } else {
                    w *= factor1; h *= (2f - p.whratio); fx *= factor1; fy *= (2f - p.whratio)
                }
            }
        }
        return (w to h) to (fx to fy)
    }

    /** Maps image pixel coordinates to view coordinates with the fitted image centered (see [ViewTransform.fit]). */
    fun imageToView(ix: Float, iy: Float, viewW: Float, viewH: Float, imageW: Int, imageH: Int): Pair<Float, Float> {
        val fit = ViewTransform.fit(viewW, viewH, imageW, imageH)
        val ox = (viewW - fit.width) / 2f
        val oy = (viewH - fit.height) / 2f
        return (ox + ix * fit.width / imageW) to (oy + iy * fit.height / imageH)
    }

    /** Maps view coordinates to image pixels, or `null` when the fitted image is degenerate. */
    fun viewToImage(x: Float, y: Float, viewW: Float, viewH: Float, imageW: Int, imageH: Int): Pair<Float, Float>? {
        val fit = ViewTransform.fit(viewW, viewH, imageW, imageH)
        if (fit.width <= 0f || fit.height <= 0f) return null
        val ox = (viewW - fit.width) / 2f
        val oy = (viewH - fit.height) / 2f
        return ((x - ox) * imageW / fit.width) to ((y - oy) * imageH / fit.height)
    }

    /** The overlay's handles in view coordinates: the center plus the four cardinal points of each ring. */
    fun handles(p: Params, viewW: Float, viewH: Float, imageW: Int, imageH: Int): List<HandlePos> {
        val (cx, cy) = centerPx(p, imageW, imageH)
        val (inner, outer) = semiAxes(p, imageW, imageH)
        val ring = mutableListOf<HandlePos>()
        fun add(handle: Handle, axis: Axis, ix: Float, iy: Float) {
            val (x, y) = imageToView(ix, iy, viewW, viewH, imageW, imageH)
            ring += HandlePos(handle, axis, x, y)
        }
        add(Handle.CENTER, Axis.X, cx, cy)
        for ((sx, sy) in listOf(1f to 0f, -1f to 0f)) add(Handle.INNER, Axis.X, cx + sx * inner.first, cy)
        for ((sx, sy) in listOf(0f to 1f, 0f to -1f)) add(Handle.INNER, Axis.Y, cx, cy + sy * inner.second)
        for ((sx, sy) in listOf(1f to 0f, -1f to 0f)) add(Handle.OUTER, Axis.X, cx + sx * outer.first, cy)
        for ((sx, sy) in listOf(0f to 1f, 0f to -1f)) add(Handle.OUTER, Axis.Y, cx, cy + sy * outer.second)
        return ring
    }

    /** The handle nearest to [x], [y] within [tolerance] view pixels, or `null`. */
    fun handleAt(x: Float, y: Float, handles: List<HandlePos>, tolerance: Float = HANDLE_TOLERANCE_PX): HandlePos? =
        handles.minByOrNull { (it.x - x) * (it.x - x) + (it.y - y) * (it.y - y) }
            ?.takeIf { (it.x - x) * (it.x - x) + (it.y - y) * (it.y - y) <= tolerance * tolerance }

    /**
     * Applies a drag of [grabbed] to the pointer position [ix], [iy] in image pixels: the center handle moves
     * [Params.centerX]/[centerY] (clamped to -1..1), an inner ring handle sets [Params.scale] from the handle's
     * axis (0..200 %), an outer ring handle sets [Params.falloff] so the outer edge follows the pointer
     * (0..200 % minus the current scale).
     */
    fun dragTo(grabbed: HandlePos, ix: Float, iy: Float, p: Params, imageW: Int, imageH: Int): Params {
        val (cx, cy) = centerPx(p, imageW, imageH)
        return when (grabbed.handle) {
            Handle.CENTER -> p.copy(
                centerX = (2f * ix / imageW - 1f).coerceIn(-1f, 1f),
                centerY = (2f * iy / imageH - 1f).coerceIn(-1f, 1f),
            )
            Handle.INNER, Handle.OUTER -> {
                // Use the drawn radius at 200% to invert every aspect factor, even when scale is zero.
                val (axes, _) = semiAxes(p.copy(scale = 200f, falloff = 0f), imageW, imageH)
                val radius = if (grabbed.axis == Axis.X) axes.first else axes.second
                // At manual ratio 0 or 2 this axis collapses and cannot control either radius.
                if (radius == 0f) return p
                val distance = if (grabbed.axis == Axis.X) abs(ix - cx) else abs(iy - cy)
                val percent = 200f * distance / radius
                if (grabbed.handle == Handle.INNER) {
                    p.copy(scale = percent.coerceIn(0f, 200f))
                } else {
                    p.copy(falloff = (percent - p.scale).coerceIn(0f, 200f - p.scale))
                }
            }
        }
    }
}
