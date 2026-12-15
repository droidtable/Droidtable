// SPDX-License-Identifier: GPL-3.0-or-later
package droidtable.ui

import droidtable.engine.EngineProtocol
import kotlin.math.roundToInt

/**
 * The zoomed view (protocol 19, dd_host_render_region), desktop's full pipe beside its preview pipe: while the
 * Darkroom preview is magnified, the engine renders only the visible rectangle at screen resolution (at most 1:1)
 * and the app draws it over the scaled preview. Rectangles are fractions of the preview (x0, y0, x1, y1); a
 * resolution is output pixels per preview width. Pure JVM logic (ZoomDetailTest); the ViewModel schedules the
 * renders and the composable draws [placement].
 */
object ZoomDetail {
    /** Screen pixels per preview pixel from which a zoomed render is worth it (below, the preview is sharp enough). */
    const val MIN_MAGNIFICATION = 1.25f
    /** A zoomed render that covers the view at this share of the wanted resolution is kept. */
    const val RESOLUTION_SLACK = 0.95f
    /**
     * desktop's `darkroom/ui/anticipate_move` default: after a zoom or pan the full pipe renders this much more than
     * the visible area (centered), so small pans need no new render and the cut-out's edges, where modules lack
     * input context, stay off screen. After an edit desktop renders just the visible area (factor 1).
     */
    const val ANTICIPATE_MOVE = 1.2f
    private const val EPSILON = 1e-4f

    /** The visible rectangle of the preview and the output width to render it at. */
    data class Request(val x0: Float, val y0: Float, val x1: Float, val y1: Float, val width: Int) {
        val rect: FloatArray get() = floatArrayOf(x0, y0, x1, y1)
        /** Output pixels per preview width. */
        val resolution: Float get() = width / (x1 - x0)
    }

    /** A zoomed render: the rectangle it shows, the preview size the fractions refer to, and its pixel size. */
    data class Rendered(
        val x0: Float, val y0: Float, val x1: Float, val y1: Float,
        val previewWidth: Int, val previewHeight: Int, val pixelWidth: Int, val pixelHeight: Int,
    ) {
        val resolution: Float get() = pixelWidth / (x1 - x0)

        companion object {
            /** From the engine's six values (EngineResult.regionRect) and the decoded bitmap's size; null when malformed. */
            fun of(values: FloatArray?, pixelWidth: Int, pixelHeight: Int): Rendered? {
                if (values == null || values.size != 6 || values.any { !it.isFinite() } || pixelWidth < 1 || pixelHeight < 1) return null
                if (!(values[0] < values[2] && values[1] < values[3])) return null
                return Rendered(values[0], values[1], values[2], values[3], values[4].roundToInt(), values[5].roundToInt(), pixelWidth, pixelHeight)
            }
        }
    }

    /**
     * What the zoomed view should render for transform [t] of a [previewWidth] x [previewHeight] preview in a
     * [viewWidth] x [viewHeight] viewport: the visible rectangle at the screen's resolution, limited to
     * [maxResolution] (the image's 1:1, once known); `null` when the preview is magnified too little or the
     * engine could not render it sharper than the preview.
     */
    fun request(
        t: ViewTransform, viewWidth: Float, viewHeight: Float, previewWidth: Int, previewHeight: Int,
        maxResolution: Float = Float.POSITIVE_INFINITY,
    ): Request? {
        val fit = ViewTransform.fit(viewWidth, viewHeight, previewWidth, previewHeight)
        if (fit.width <= 0f || fit.height <= 0f) return null
        val shownW = t.scale * fit.width
        val shownH = t.scale * fit.height
        val left = viewWidth / 2 + t.offsetX - shownW / 2
        val top = viewHeight / 2 + t.offsetY - shownH / 2
        val visible = floatArrayOf(-left / shownW, -top / shownH, (viewWidth - left) / shownW, (viewHeight - top) / shownH)
        return requestFor(visible, shownW / previewWidth, previewWidth, maxResolution)
    }

    /**
     * The request for any view of a [previewWidth] wide preview (the full-screen editors draw it fitted with an inset,
     * rotated or warped): [visible] is the bounding box of the preview fractions on screen (x0, y0, x1, y1; clipped to
     * the preview here) and [magnification] the screen pixels per preview pixel. Null when too little is magnified,
     * nothing is visible, or the engine could not render it sharper than the preview.
     */
    fun requestFor(visible: FloatArray?, magnification: Float, previewWidth: Int, maxResolution: Float = Float.POSITIVE_INFINITY): Request? {
        if (visible == null || visible.size != 4 || visible.any { it.isNaN() } || previewWidth < 1) return null
        if (!(magnification >= MIN_MAGNIFICATION) || !magnification.isFinite()) return null
        val x0 = visible[0].coerceIn(0f, 1f)
        val y0 = visible[1].coerceIn(0f, 1f)
        val x1 = visible[2].coerceIn(0f, 1f)
        val y1 = visible[3].coerceIn(0f, 1f)
        if (x1 - x0 < EPSILON || y1 - y0 < EPSILON) return null
        val width = minOf((x1 - x0) * previewWidth * magnification, maxResolution * (x1 - x0))
        if (width < (x1 - x0) * previewWidth * MIN_MAGNIFICATION) return null
        return Request(x0, y0, x1, y1, width.roundToInt().coerceIn(1, EngineProtocol.MAX_REGION_SIDE))
    }

    /** The bounding box (x0, y0, x1, y1) of [points] (x, y pairs, preview fractions); null without a finite point. */
    fun bounds(points: List<Pair<Float, Float>>): FloatArray? {
        val finite = points.filter { it.first.isFinite() && it.second.isFinite() }
        if (finite.isEmpty()) return null
        return floatArrayOf(finite.minOf { it.first }, finite.minOf { it.second }, finite.maxOf { it.first }, finite.maxOf { it.second })
    }

    /**
     * The view's visible part of an image drawn through a mapping whose inverse is [toImage] (view pixels to image
     * fractions; a rotation or a projective warp): the bounds of the image points under a [steps] x [steps] grid over
     * the [viewWidth] x [viewHeight] view plus the image corners [cornersOnView] (view pixels) that lie in the view.
     * Grid points outside the image are dropped, so a warp's far side (behind its horizon) cannot spoil the box.
     */
    fun visibleThrough(
        viewWidth: Float, viewHeight: Float, cornersOnView: List<Pair<Float, Float>>,
        steps: Int = 16, toImage: (Float, Float) -> Pair<Float, Float>?,
    ): FloatArray? {
        if (viewWidth <= 0f || viewHeight <= 0f) return null
        val inside = ArrayList<Pair<Float, Float>>()
        for (j in 0..steps) for (i in 0..steps) {
            val p = toImage(viewWidth * i / steps, viewHeight * j / steps) ?: continue
            if (p.first in -EPSILON..1f + EPSILON && p.second in -EPSILON..1f + EPSILON) inside += p
        }
        val corners = listOf(0f to 0f, 1f to 0f, 1f to 1f, 0f to 1f)
        cornersOnView.forEachIndexed { k, (x, y) -> if (k < 4 && x in 0f..viewWidth && y in 0f..viewHeight) inside += corners[k] }
        return bounds(inside)
    }

    /**
     * [r] grown by [factor] about its center (clipped to the preview) at the same resolution, like desktop's
     * anticipate_move; the width stays within the engine's limit.
     */
    fun expanded(r: Request, factor: Float = ANTICIPATE_MOVE): Request {
        val cx = (r.x0 + r.x1) / 2
        val cy = (r.y0 + r.y1) / 2
        val hw = (r.x1 - r.x0) * factor / 2
        val hh = (r.y1 - r.y0) * factor / 2
        val x0 = (cx - hw).coerceAtLeast(0f)
        val x1 = (cx + hw).coerceAtMost(1f)
        val y0 = (cy - hh).coerceAtLeast(0f)
        val y1 = (cy + hh).coerceAtMost(1f)
        val width = (r.resolution * (x1 - x0)).roundToInt().coerceIn(1, EngineProtocol.MAX_REGION_SIDE)
        return Request(x0, y0, x1, y1, width)
    }

    /** Whether [have] already shows [want]: it covers the rectangle at (nearly) the wanted resolution. */
    fun covers(have: Rendered, want: Request): Boolean =
        have.x0 <= want.x0 + EPSILON && have.y0 <= want.y0 + EPSILON &&
            have.x1 >= want.x1 - EPSILON && have.y1 >= want.y1 - EPSILON &&
            have.resolution >= RESOLUTION_SLACK * want.resolution

    /**
     * The image's 1:1 resolution when the engine capped [rendered] there (it came back clearly smaller than [asked]
     * wanted); `null` when it was rendered at the asked resolution.
     */
    fun capped(asked: Request, rendered: Rendered): Float? =
        rendered.resolution.takeIf { it < RESOLUTION_SLACK * asked.resolution }

    /**
     * Where [rendered] goes on screen under transform [t] (left, top, right, bottom in viewport pixels); `null` when
     * it refers to another preview size than the [previewWidth] x [previewHeight] one shown (an edit changed the frame).
     */
    fun placement(
        rendered: Rendered, t: ViewTransform, viewWidth: Float, viewHeight: Float, previewWidth: Int, previewHeight: Int,
    ): FloatArray? {
        if (rendered.previewWidth != previewWidth || rendered.previewHeight != previewHeight) return null
        val fit = ViewTransform.fit(viewWidth, viewHeight, previewWidth, previewHeight)
        if (fit.width <= 0f || fit.height <= 0f) return null
        val shownW = t.scale * fit.width
        val shownH = t.scale * fit.height
        val left = viewWidth / 2 + t.offsetX - shownW / 2
        val top = viewHeight / 2 + t.offsetY - shownH / 2
        return floatArrayOf(
            left + rendered.x0 * shownW, top + rendered.y0 * shownH, left + rendered.x1 * shownW, top + rendered.y1 * shownH,
        )
    }
}
