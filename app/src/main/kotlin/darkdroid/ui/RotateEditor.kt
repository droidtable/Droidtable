// SPDX-License-Identifier: GPL-3.0-or-later
package darkdroid.ui

import darkdroid.storage.ImageOrientation
import kotlin.math.hypot

/**
 * The full-screen straightening editor ("Edit" on the rotate and perspective card), like desktop's right-drag line.
 * The image it shows is rendered with ashift's rotation at 0 and without crop or ashift margins, after orientation
 * [orientation] (darktable's flip flags, see [ImageOrientation]). The user draws a line between two points, given as
 * fractions 0..1 of the displayed image; its ends can be dragged. [result] is the new ashift rotation. Pure JVM logic.
 */
class RotateEditor(
    /** ashift's rotation before the editor opened, in degrees. */
    val rotation: Float,
    /** The displayed image's orientation flags (resolved, never "auto"). */
    val orientation: Int,
) {
    data class Point(val x: Float, val y: Float)

    var start: Point? = null
        private set
    var end: Point? = null
        private set

    /** Off (A): the image stays level and only the line is drawn. On (B): the image is turned by [previewRotation]. */
    var rotatedPreview: Boolean = false
        private set

    private var grabbed: Int = -1

    fun togglePreview() {
        rotatedPreview = !rotatedPreview
    }

    /**
     * A finger goes down at [p] on a [widthPx] x [heightPx] image: an end dot within [touchPx] is grabbed, otherwise
     * a new line starts at [p].
     */
    fun press(p: Point, widthPx: Float, heightPx: Float, touchPx: Float) {
        val c = clamp(p)
        val ends = listOf(start, end)
        val near = ends.withIndex()
            .filter { (_, e) -> e != null && hypot((e.x - c.x) * widthPx, (e.y - c.y) * heightPx) <= touchPx }
            .minByOrNull { (_, e) -> hypot((e!!.x - c.x) * widthPx, (e.y - c.y) * heightPx) }
        if (near != null) {
            grabbed = near.index
            return
        }
        start = c
        end = c
        grabbed = 1
    }

    /** The finger moves to [p]: the grabbed end follows, kept inside the image. */
    fun drag(p: Point) {
        val c = clamp(p)
        when (grabbed) {
            0 -> start = c
            1 -> end = c
        }
    }

    fun release() {
        grabbed = -1
    }

    /** The line's on-screen length on a [widthPx] x [heightPx] image; 0 without a line. */
    fun lengthPx(widthPx: Float, heightPx: Float): Float {
        val a = start ?: return 0f
        val b = end ?: return 0f
        return hypot((b.x - a.x) * widthPx, (b.y - a.y) * heightPx)
    }

    /**
     * The new rotation for a [widthPx] x [heightPx] display of the image; `null` without a usable line (desktop
     * ignores lines under [MIN_LINE_PX] on screen). The line is mapped back through the orientation and levelled to
     * the nearer axis (`_calculate_straightening`). The image was rendered at rotation 0, so desktop's `rotation -= a`
     * becomes `-a`.
     */
    fun result(widthPx: Float, heightPx: Float): Float? {
        val a = start ?: return null
        val b = end ?: return null
        if (lengthPx(widthPx, heightPx) < MIN_LINE_PX) return null
        val pa = unorient(a)
        val pb = unorient(b)
        val swap = orientation and ImageOrientation.SWAP_XY != 0
        // the image before orientation is widthPx x heightPx, or heightPx x widthPx when the orientation swaps
        val w = if (swap) heightPx else widthPx
        val h = if (swap) widthPx else heightPx
        val change = AshiftGeometry.straightening((pb.x - pa.x) * w, (pb.y - pa.y) * h) ?: return null
        return 0f - change
    }

    /**
     * The clockwise angle, in degrees, to turn the displayed image by for preview B: the rotation it would get
     * ([result], or [rotation] without a line). ashift turns counter-clockwise for positive angles; a mirroring
     * orientation reverses that on screen.
     */
    fun previewRotation(widthPx: Float, heightPx: Float): Float {
        val r = result(widthPx, heightPx) ?: rotation
        return if (mirrored) r else -r
    }

    private val mirrored: Boolean get() = Integer.bitCount(orientation and 7) % 2 == 1

    /** flip.c's mapping undone: displayed fractions back to the fractions of the image before orientation. */
    private fun unorient(p: Point): Point {
        var x = p.x
        var y = p.y
        if (orientation and ImageOrientation.SWAP_XY != 0) {
            val t = x
            x = y
            y = t
        }
        if (orientation and ImageOrientation.FLIP_X != 0) x = 1f - x
        if (orientation and ImageOrientation.FLIP_Y != 0) y = 1f - y
        return Point(x, y)
    }

    private fun clamp(p: Point) = Point(p.x.coerceIn(0f, 1f), p.y.coerceIn(0f, 1f))

    companion object {
        /** Desktop ignores straightening lines shorter than this on screen. */
        const val MIN_LINE_PX = 25f
    }
}