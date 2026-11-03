// SPDX-License-Identifier: GPL-3.0-or-later
package darkdroid.ui

import darkdroid.storage.OrientationAction
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.withSign

/**
 * The crop rectangle in fractions 0..1 of crop's input (the rotated, uncropped image): left [x], top [y], width [w]
 * and height [h], darktable crop.c's GUI box (`clip_x`, `clip_y`, `clip_w`, `clip_h`).
 */
data class CropBox(val x: Float, val y: Float, val w: Float, val h: Float) {
    val right: Float get() = x + w
    val bottom: Float get() = y + h

    /** Whether the box covers the whole image (crop.c treats exactly 0,0,1,1 as "no crop"). */
    val full: Boolean get() = x == 0f && y == 0f && right == 1f && bottom == 1f

    companion object {
        val FULL = CropBox(0f, 0f, 1f, 1f)

        /** The box of crop params `cx`, `cy`, `cw` (right edge) and `ch` (bottom edge). */
        fun fromParams(cx: Float, cy: Float, cw: Float, ch: Float) = CropBox(cx, cy, cw - cx, ch - cy)
    }
}

/** One of crop.c's aspect presets: the ratio [d]:[n] (0:0 freehand, 1:0 the original image's ratio). */
data class CropAspect(val name: String, val d: Int, val n: Int) {
    /** The dropdown label, like crop.c's `_aspect_format`: the name and, for a fixed ratio, its value. */
    val label: String get() = if (n == 0) name else "%s  %4.2f".format(java.util.Locale.ROOT, name, d.toFloat() / n)
}

/**
 * darktable 5.6.2 crop.c's GUI geometry as pure functions: the aspect ratio of a preset, enforcing it on the box
 * (`_aspect_apply`), dragging an edge, a corner or the whole box (`button_pressed`/`mouse_moved`), the margin
 * sliders (`gui_changed`), committing the params (`_commit_box`'s clamping) and the transform of an existing crop by
 * the orientation buttons (`_crop_handle_flip`).
 *
 * [frameAspect] is always the width / height of crop's uncropped input in pixels. The original-image preset uses it
 * instead of the sensor size (`image_storage.p_width/p_height`); both have the same long/short ratio unless a module
 * before crop changes the shape. `_commit_box`'s pixel alignment of fixed ratios is not applied: the engine's
 * export aligns the size itself (`modify_roi_out`).
 */
object CropGeometry {
    const val MIN_SIZE = 0.01f

    const val GRAB_LEFT = 1
    const val GRAB_TOP = 2
    const val GRAB_RIGHT = 4
    const val GRAB_BOTTOM = 8
    const val GRAB_ALL = GRAB_LEFT or GRAB_TOP or GRAB_RIGHT or GRAB_BOTTOM
    const val GRAB_NONE = 16
    const val GRAB_HORIZONTAL = GRAB_LEFT or GRAB_RIGHT
    const val GRAB_VERTICAL = GRAB_TOP or GRAB_BOTTOM

    /** crop.c's preset list (already in its sorted order). */
    val ASPECTS = listOf(
        CropAspect("freehand", 0, 0),
        CropAspect("original image", 1, 0),
        CropAspect("square", 1, 1),
        CropAspect("10:8 in print", 2445, 2032),
        CropAspect("5:4, 4x5, 8x10", 5, 4),
        CropAspect("11x14", 14, 11),
        CropAspect("45x35, portrait", 45, 35),
        CropAspect("8.5x11, letter", 110, 85),
        CropAspect("4:3, VGA, TV", 4, 3),
        CropAspect("5x7", 7, 5),
        CropAspect("ISO 216, DIN 476, A4", 14142136, 10000000),
        CropAspect("3:2, 4x6, 35mm", 3, 2),
        CropAspect("16:10, 8x5", 16, 10),
        CropAspect("golden cut", 16180340, 10000000),
        CropAspect("16:9, HDTV", 16, 9),
        CropAspect("widescreen", 185, 100),
        CropAspect("2:1, Univisium", 2, 1),
        CropAspect("CinemaScope", 235, 100),
        CropAspect("21:9", 237, 100),
        CropAspect("anamorphic", 239, 100),
        CropAspect("65:24, XPan", 65, 24),
        CropAspect("3:1, panorama", 300, 100),
    )
    const val FREEHAND = 0
    const val ORIGINAL = 1

    /**
     * The preset index of params ratio [d]:[n] (the sign of [d] is the portrait toggle), `-1` when it is not in the
     * list. darktable's "use the last choice" (-1/-1) shows as the original image, which the app uses as its choice.
     */
    fun aspectIndex(d: Int, n: Int): Int {
        if (d == -1 && n == -1) return ORIGINAL
        if (d == 0 && n == 0) return FREEHAND
        if (n == 0) return ORIGINAL
        val ad = abs(d)
        return ASPECTS.indexOfFirst { it.n != 0 && (it.d == ad && it.n == n || it.d == n && it.n == ad) }
    }

    /**
     * crop.c `_aspect_ratio_get`: the box's width / height in pixels for ratio [d]:[n], or `-1` for freehand. A ratio
     * is the same as its inverse (3:2 = 2:3): it is landscape, or portrait when [d] is negative (the toggle).
     */
    fun aspect(d: Int, n: Int, frameAspect: Double): Double {
        if (d == 0 && n == 0) return -1.0
        if (n == 0) {
            if (!(frameAspect > 0)) return 0.0
            val landscape = frameAspect >= 1
            val regular = (d > 0 && landscape) || (d < 0 && !landscape)
            return if (regular) frameAspect else 1 / frameAspect
        }
        val dd = d.toDouble()
        val nd = n.toDouble()
        val dn = max(abs(dd), abs(nd)).withSign(dd)
        val nn = min(abs(dd), abs(nd)).withSign(nd)
        return if (dn < 0) -nn / dn else dn / nn
    }

    /**
     * crop.c `_aspect_apply`: forces the box to the ratio [d]:[n] after the [grab] region changed, then fits it into the
     * image. On a portrait frame the ratio is inverted, so the box's long side follows the image's long side.
     */
    fun applyAspect(box: CropBox, grab: Int, d: Int, n: Int, frameAspect: Double): CropBox {
        var aspect = aspect(d, n, frameAspect)
        if (frameAspect < 1 && aspect != 0.0) aspect = 1 / aspect
        if (aspect <= 0) return box
        var x = max(box.x.toDouble(), 0.0)
        var y = max(box.y.toDouble(), 0.0)
        var w = min(box.w.toDouble(), 1.0)
        var h = min(box.h.toDouble(), 1.0)
        // With iwd / iht = frameAspect: target_h = iwd * w / (iht * aspect), target_w = iht * h * aspect / iwd.
        val targetH = frameAspect * box.w / aspect
        val targetW = box.h * aspect / frameAspect
        when {
            grab == GRAB_TOP or GRAB_LEFT -> {
                x = x + w - (targetW + w) * .5
                y = y + h - (targetH + h) * .5
                w = (targetW + w) * .5
                h = (targetH + h) * .5
            }
            grab == GRAB_TOP or GRAB_RIGHT -> {
                y = y + h - (targetH + h) * .5
                w = (targetW + w) * .5
                h = (targetH + h) * .5
            }
            grab == GRAB_BOTTOM or GRAB_RIGHT -> {
                w = (targetW + w) * .5
                h = (targetH + h) * .5
            }
            grab == GRAB_BOTTOM or GRAB_LEFT -> {
                h = (targetH + h) * .5
                x = x + w - (targetW + w) * .5
                w = (targetW + w) * .5
            }
            grab and GRAB_HORIZONTAL != 0 -> {
                val off = targetH - h
                h += off
                y -= .5 * off
            }
            grab and GRAB_VERTICAL != 0 -> {
                val off = targetW - w
                w += off
                x -= .5 * off
            }
        }
        if (x < 0) {
            val prevH = h
            h *= (w + x) / w
            w += x
            x = 0.0
            if (grab and GRAB_TOP != 0) y += prevH - h
        }
        if (y < 0) {
            val prevW = w
            w *= (h + y) / h
            h += y
            y = 0.0
            if (grab and GRAB_LEFT != 0) x += prevW - w
        }
        if (x + w > 1) {
            val prevH = h
            h *= (1 - x) / w
            w = 1 - x
            if (grab and GRAB_TOP != 0) y += prevH - h
        }
        if (y + h > 1) {
            val prevW = w
            w *= (1 - y) / h
            h = 1 - y
            if (grab and GRAB_LEFT != 0) x += prevW - w
        }
        val cx = x.coerceIn(0.0, 1.0)
        val cy = y.coerceIn(0.0, 1.0)
        return CropBox(cx.toFloat(), cy.toFloat(), w.coerceIn(0.0, 1 - x).toFloat(), h.coerceIn(0.0, 1 - y).toFloat())
    }

    /**
     * Which part of [box] a touch at ([px], [py]) grabs: an edge or corner within [tolX]/[tolY] (fractions of the
     * image) of the border, inside or outside, the whole box inside it, or [GRAB_NONE] elsewhere.
     */
    fun grabAt(box: CropBox, px: Float, py: Float, tolX: Float, tolY: Float): Int {
        val insideX = px >= box.x - tolX && px <= box.right + tolX
        val insideY = py >= box.y - tolY && py <= box.bottom + tolY
        if (!insideX || !insideY) return GRAB_NONE
        // On a box narrower than two tolerances the nearer edge wins.
        val tx = min(tolX, box.w / 3)
        val ty = min(tolY, box.h / 3)
        var grab = 0
        if (px < box.x + tx) grab = grab or GRAB_LEFT else if (px > box.right - tx) grab = grab or GRAB_RIGHT
        if (py < box.y + ty) grab = grab or GRAB_TOP else if (py > box.bottom - ty) grab = grab or GRAB_BOTTOM
        return if (grab == 0) GRAB_ALL else grab
    }

    /** A drag in progress: crop.c's `cropping` region and `handle_x/y` offsets of the touch from the grabbed edges. */
    data class Drag(val grab: Int, val handleX: Float, val handleY: Float)

    /** crop.c `button_pressed`: starts dragging [grab] of [box] at ([px], [py]). */
    fun startDrag(box: CropBox, grab: Int, px: Float, py: Float): Drag {
        if (grab == GRAB_ALL) return Drag(grab, box.x, box.y)
        var hx = 0f
        var hy = 0f
        if (grab and GRAB_LEFT != 0) hx = px - box.x
        if (grab and GRAB_TOP != 0) hy = py - box.y
        if (grab and GRAB_RIGHT != 0) hx = px - box.right
        if (grab and GRAB_BOTTOM != 0) hy = py - box.bottom
        return Drag(grab, hx, hy)
    }

    /**
     * crop.c `mouse_moved`: the box while [drag] (started at ([startX], [startY])) is at ([px], [py]), with ratio
     * [d]:[n] enforced afterwards.
     */
    fun dragTo(
        box: CropBox, drag: Drag, startX: Float, startY: Float, px: Float, py: Float, d: Int, n: Int, frameAspect: Double,
    ): CropBox {
        val grab = drag.grab
        var x = box.x
        var y = box.y
        var w = box.w
        var h = box.h
        if (grab == GRAB_ALL) {
            x = min(1 - w, max(0f, drag.handleX + px - startX))
            y = min(1 - h, max(0f, drag.handleY + py - startY))
        } else {
            if (grab and GRAB_LEFT != 0) {
                val old = x
                x = min(max(0f, px - drag.handleX), x + w - MIN_SIZE)
                w = old + w - x
            }
            if (grab and GRAB_TOP != 0) {
                val old = y
                y = min(max(0f, py - drag.handleY), y + h - MIN_SIZE)
                h = old + h - y
            }
            if (grab and GRAB_RIGHT != 0) w = max(MIN_SIZE, min(1f, px - x - drag.handleX))
            if (grab and GRAB_BOTTOM != 0) h = max(MIN_SIZE, min(1f, py - y - drag.handleY))
            if (x + w > 1) w = 1 - x
            if (y + h > 1) h = 1 - y
        }
        return applyAspect(CropBox(x, y, w, h), grab, d, n, frameAspect)
    }

    /** The four margins, each a fraction of the image measured from its own edge: left, top, right, bottom. */
    enum class Edge { LEFT, TOP, RIGHT, BOTTOM }

    fun margin(box: CropBox, edge: Edge): Float = when (edge) {
        Edge.LEFT -> box.x
        Edge.TOP -> box.y
        Edge.RIGHT -> 1 - box.right
        Edge.BOTTOM -> 1 - box.bottom
    }

    /**
     * crop.c `gui_changed` for one slider: moves [edge] to [margin] (kept [MIN_SIZE] from the opposite edge, as the
     * desktop sliders' soft limits do) and enforces the ratio by the other dimension.
     */
    fun setMargin(box: CropBox, edge: Edge, margin: Float, d: Int, n: Int, frameAspect: Double): CropBox {
        val m = margin.coerceIn(0f, 1f)
        val moved = when (edge) {
            Edge.LEFT -> min(m, box.right - MIN_SIZE).let { CropBox(it, box.y, box.right - it, box.h) }
            Edge.TOP -> min(m, box.bottom - MIN_SIZE).let { CropBox(box.x, it, box.w, box.bottom - it) }
            Edge.RIGHT -> max(1 - m, box.x + MIN_SIZE).let { CropBox(box.x, box.y, it - box.x, box.h) }
            Edge.BOTTOM -> max(1 - m, box.y + MIN_SIZE).let { CropBox(box.x, box.y, box.w, it - box.y) }
        }
        val grab = when (edge) {
            Edge.LEFT -> GRAB_LEFT
            Edge.TOP -> GRAB_TOP
            Edge.RIGHT -> GRAB_RIGHT
            Edge.BOTTOM -> GRAB_BOTTOM
        }
        return applyAspect(moved, grab, d, n, frameAspect)
    }

    /** `_commit_box`'s clamping into params: `cx`, `cy`, `cw` (right edge), `ch` (bottom edge). */
    fun toParams(box: CropBox): FloatArray = floatArrayOf(
        box.x.coerceIn(0f, 1 - MIN_SIZE),
        box.y.coerceIn(0f, 1 - MIN_SIZE),
        box.right.coerceIn(MIN_SIZE, 1f),
        box.bottom.coerceIn(MIN_SIZE, 1f),
    )

    /**
     * crop.c `_crop_handle_flip`: the params `cx, cy, cw, ch` after the orientation button [action], so the crop keeps
     * the same part of the photo; an uncropped 0,0,1,1 stays unchanged (`null`).
     */
    fun transform(params: FloatArray, action: OrientationAction): FloatArray? {
        val (cx, cy, cw, ch) = params.toList()
        if (cx == 0f && cy == 0f && cw == 1f && ch == 1f) return null
        return when (action) {
            OrientationAction.FLIP_HORIZONTALLY -> floatArrayOf(1f - cw, cy, 1f - cx, ch)
            OrientationAction.FLIP_VERTICALLY -> floatArrayOf(cx, 1f - ch, cw, 1f - cy)
            OrientationAction.ROTATE_CW -> floatArrayOf(1f - ch, cx, 1f - cy, cw)
            OrientationAction.ROTATE_CCW -> floatArrayOf(cy, 1f - cw, ch, 1f - cx)
        }
    }

    /**
     * The width / height of crop's uncropped input, from a render of the photo cropped to [box]: the bitmap
     * [width] x [height] covers [box]'s fraction of each side. `null` for an empty size.
     */
    fun frameAspect(width: Int, height: Int, box: CropBox): Double? {
        if (width <= 0 || height <= 0 || box.w <= 0 || box.h <= 0) return null
        return (width / box.w.toDouble()) / (height / box.h.toDouble())
    }
}
