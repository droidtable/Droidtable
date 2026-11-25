// SPDX-License-Identifier: GPL-3.0-or-later
package droidtable.ui

import droidtable.storage.BrushPoint
import droidtable.storage.MaskPointState
import droidtable.storage.PathPoint
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

/**
 * Ports of darktable 5.6.2's path/brush curve helpers (`src/develop/masks/path.c`, `brush.c`), used by the mask
 * editor to build and edit multi-point paths and painted brush strokes exactly like desktop does (Roadmap_mask.md
 * M3b). All coordinates are stored mask fractions; the `-1` sentinel in a control point means "not set yet", as in
 * darktable. Golden-tested against the C compiled verbatim (MaskCurvesTest).
 */
object MaskCurves {
    /** brush.c `HARDNESS_MIN`. */
    const val HARDNESS_MIN = 0.0005f
    /** brush.c `BORDER_MIN`. */
    const val BORDER_MIN = 0.00005f
    /** path.c: the smallest border of a new corner (`MAX(0.0005f, masks_border)`). */
    const val PATH_BORDER_MIN = 0.0005f

    /** darktableconfig.xml defaults: `plugins/darkroom/masks/{path,brush}/border`, brush hardness and density. */
    const val DEFAULT_PATH_BORDER = 0.05f
    const val DEFAULT_BRUSH_BORDER = 0.05f
    const val DEFAULT_BRUSH_HARDNESS = 0.66f
    const val DEFAULT_BRUSH_DENSITY = 1.0f

    /** darktable's `dt_masks_pressure_sensitivity_mode_t` (the `pressure_sensitivity` preference). */
    enum class Pressure { OFF, HARDNESS_ABS, HARDNESS_REL, OPACITY_ABS, OPACITY_REL, BRUSHSIZE_REL }

    /** The `brush_smoothing` preference and its RDP factor (brush.c 1890-1897). */
    enum class Smoothing(val factor: Float) { LOW(0.0025f), MEDIUM(0.01f), HIGH(0.04f) }

    /** path.c `dt_masks_path_edit_mode_t`: how dragging one Bézier handle moves the other one. */
    enum class HandleMode { LINKED, SINGLE, SYMMETRIC }

    /** A mutable corner, like `dt_masks_point_path_t` / `_brush_t` while darktable edits its list. */
    private class Node(
        var cx: Float, var cy: Float, var c1x: Float, var c1y: Float, var c2x: Float, var c2y: Float, val state: Int,
    )

    private fun node(p: PathPoint) = Node(p.cornerX, p.cornerY, p.ctrl1X, p.ctrl1Y, p.ctrl2X, p.ctrl2Y, p.state)
    private fun node(p: BrushPoint) = Node(p.cornerX, p.cornerY, p.ctrl1X, p.ctrl1Y, p.ctrl2X, p.ctrl2Y, p.state)

    /** path.c / brush.c `_catmull_to_bezier`: (bx1, by1, bx2, by2). */
    private fun catmull(a: Node, b: Node, c: Node, d: Node): FloatArray = floatArrayOf(
        (-a.cx + 6 * b.cx + c.cx) / 6, (-a.cy + 6 * b.cy + c.cy) / 6,
        (b.cx + 6 * c.cx - d.cx) / 6, (b.cy + 6 * c.cy - d.cy) / 6,
    )

    /**
     * path.c `_path_init_ctrl_points`: every [MaskPointState.NORMAL] corner gets catmull-rom controls from its
     * neighbours (wrapping around the closed path); a neighbour's facing control is only filled when still `-1`.
     */
    fun initPathControls(points: List<PathPoint>): List<PathPoint> {
        val nb = points.size
        if (nb < 2) return points
        val n = points.map(::node)
        for (k in 0 until nb) {
            val p3 = n[k]
            if (p3.state and MaskPointState.NORMAL == 0) continue
            val p2 = n[(k - 1 + nb) % nb]
            val p1 = n[(k - 2 + 2 * nb) % nb]
            val p4 = n[(k + 1) % nb]
            val p5 = n[(k + 2) % nb]
            var b = catmull(p1, p2, p3, p4)
            if (p2.c2x == -1f) p2.c2x = b[0]
            if (p2.c2y == -1f) p2.c2y = b[1]
            p3.c1x = b[2]; p3.c1y = b[3]
            b = catmull(p2, p3, p4, p5)
            if (p4.c1x == -1f) p4.c1x = b[2]
            if (p4.c1y == -1f) p4.c1y = b[3]
            p3.c2x = b[0]; p3.c2y = b[1]
        }
        return points.mapIndexed { i, p -> val m = n[i]; p.copy(ctrl1X = m.c1x, ctrl1Y = m.c1y, ctrl2X = m.c2x, ctrl2Y = m.c2y) }
    }

    /**
     * brush.c `_brush_init_ctrl_points`: like [initPathControls] on an open stroke, the missing neighbours at both
     * ends mirrored through the end corners.
     */
    fun initBrushControls(points: List<BrushPoint>): List<BrushPoint> {
        if (points.size < 2) return points
        val n = points.map(::node)
        for (k in n.indices) {
            val p3 = n[k]
            if (p3.state and MaskPointState.NORMAL == 0) continue
            var p2 = n.getOrNull(k - 1)
            var p1 = n.getOrNull(k - 2)
            var p4 = n.getOrNull(k + 1)
            var p5 = n.getOrNull(k + 2)
            if (p1 == null && p2 == null) {
                val q = p4!!
                p1 = Node(2 * p3.cx - q.cx, 2 * p3.cy - q.cy, 0f, 0f, 0f, 0f, 0)
                p2 = Node(p1.cx, p1.cy, 0f, 0f, 0f, 0f, 0)
            } else if (p1 == null) {
                p1 = Node(2 * p2!!.cx - p3.cx, 2 * p2.cy - p3.cy, 0f, 0f, 0f, 0f, 0)
            }
            if (p4 == null && p5 == null) {
                val q = p2!!
                p4 = Node(2 * p3.cx - q.cx, 2 * p3.cy - q.cy, 0f, 0f, 0f, 0f, 0)
                p5 = Node(p4.cx, p4.cy, 0f, 0f, 0f, 0f, 0)
            } else if (p5 == null) {
                p5 = Node(2 * p4!!.cx - p3.cx, 2 * p4.cy - p3.cy, 0f, 0f, 0f, 0f, 0)
            }
            var b = catmull(p1, p2!!, p3, p4!!)
            if (p2.c2x == -1f) p2.c2x = b[0]
            if (p2.c2y == -1f) p2.c2y = b[1]
            p3.c1x = b[2]; p3.c1y = b[3]
            b = catmull(p2, p3, p4, p5)
            if (p4.c1x == -1f) p4.c1x = b[2]
            if (p4.c1y == -1f) p4.c1y = b[3]
            p3.c2x = b[0]; p3.c2y = b[1]
        }
        return points.mapIndexed { i, p -> val m = n[i]; p.copy(ctrl1X = m.c1x, ctrl1Y = m.c1y, ctrl2X = m.c2x, ctrl2Y = m.c2y) }
    }

    /** path.c `_path_is_clockwise` (TRUE with fewer than 3 corners). */
    fun isClockwise(points: List<PathPoint>): Boolean {
        if (points.size < 3) return true
        var sum = 0f
        for (k in points.indices) {
            val a = points[k]
            val b = points[(k + 1) % points.size]
            sum += (b.cornerX - a.cornerX) * (b.cornerY + a.cornerY)
        }
        return sum < 0
    }

    // ---- Bézier handles (path.c 172-445) -------------------------------------------

    private fun angle2d(x1: Float, y1: Float, xr: Float, yr: Float): Float = atan2(y1 - yr, x1 - xr)

    /** path.c `_get_ctrl_angle`: the angle from ctrl1 to ctrl2 around the corner, x scaled by [aspect]. */
    fun ctrlAngle(p: PathPoint, aspect: Float): Float =
        angle2d(p.ctrl2X * aspect, p.ctrl2Y, p.cornerX * aspect, p.cornerY) - angle2d(p.ctrl1X * aspect, p.ctrl1Y, p.cornerX * aspect, p.cornerY)

    /** path.c `_get_ctrl_scale`: |ctrl1 - corner| / |ctrl2 - corner|. */
    fun ctrlScale(p: PathPoint, aspect: Float): Float {
        val xr = p.cornerX * aspect
        val l1 = hypot(p.ctrl1X * aspect - xr, p.ctrl1Y - p.cornerY)
        val l2 = hypot(p.ctrl2X * aspect - xr, p.ctrl2Y - p.cornerY)
        return l1 / l2
    }

    /**
     * path.c `_update_bezier_ctrl_points`: [ctrl] (1 or 2) moves to ([x], [y]); the other control follows [mode]
     * (LINKED = desktop's no-modifier mode keeping the drag-start [angle] and [scale], SINGLE = shift, SYMMETRIC =
     * ctrl). The caller sets the corner's state to USER, like desktop.
     */
    fun moveHandle(p: PathPoint, ctrl: Int, x: Float, y: Float, mode: HandleMode, angle: Float, scale: Float, aspect: Float): PathPoint {
        var x1 = p.ctrl1X; var y1 = p.ctrl1Y; var x2 = p.ctrl2X; var y2 = p.ctrl2Y
        val moveP2: Boolean
        if (ctrl == 1) { x1 = x; y1 = y; moveP2 = true } else { x2 = x; y2 = y; moveP2 = false }
        val xr = p.cornerX
        val yr = p.cornerY
        when (mode) {
            HandleMode.LINKED -> {
                // _set_ctrl_scale
                run {
                    val x1a = x1 * aspect; val x2a = x2 * aspect; val xra = xr * aspect
                    if (!moveP2) {
                        val l2 = hypot(x2a - xra, y2 - yr)
                        val a1 = angle2d(x1a, y1, xra, yr)
                        val l1 = l2 * scale
                        x1 = (xra + l1 * cos(a1)) / aspect
                        y1 = yr + l1 * sin(a1)
                    } else {
                        val l1 = hypot(x1a - xra, y1 - yr)
                        val a2 = angle2d(x2a, y2, xra, yr)
                        val l2 = l1 / scale
                        x2 = (xra + l2 * cos(a2)) / aspect
                        y2 = yr + l2 * sin(a2)
                    }
                }
                // _set_ctrl_angle
                run {
                    val x1a = x1 * aspect; val x2a = x2 * aspect; val xra = xr * aspect
                    if (!moveP2) {
                        val l1 = hypot(x1a - xra, y1 - yr)
                        val a1 = angle2d(x2a, y2, xra, yr) - angle
                        x1 = (xra + l1 * cos(a1)) / aspect
                        y1 = yr + l1 * sin(a1)
                    } else {
                        val l2 = hypot(x2a - xra, y2 - yr)
                        val a2 = angle2d(x1a, y1, xra, yr) + angle
                        x2 = (xra + l2 * cos(a2)) / aspect
                        y2 = yr + l2 * sin(a2)
                    }
                }
            }
            HandleMode.SINGLE -> Unit
            HandleMode.SYMMETRIC -> if (!moveP2) {
                x1 = xr - (x2 - xr); y1 = yr - (y2 - yr)
            } else {
                x2 = xr - (x1 - xr); y2 = yr - (y1 - yr)
            }
        }
        return p.copy(ctrl1X = x1, ctrl1Y = y1, ctrl2X = x2, ctrl2Y = y2)
    }

    // ---- brush strokes (brush.c 58-190, 1828-1905) -----------------------------------

    /** One recorded brush sample: position (stored fractions) and darktable's payload (border, hardness, density, pressure). */
    data class Sample(val x: Float, val y: Float, val border: Float, val hardness: Float, val density: Float, val pressure: Float)

    /** brush.c 1859-1888: folds the pen pressure into the payload per [mode]; the pressure becomes 1. */
    fun applyPressure(s: Sample, mode: Pressure): Sample {
        val p = s.pressure
        return when (mode) {
            Pressure.BRUSHSIZE_REL -> s.copy(border = maxOf(BORDER_MIN, s.border * p), pressure = 1f)
            Pressure.HARDNESS_ABS -> s.copy(hardness = maxOf(HARDNESS_MIN, p), pressure = 1f)
            Pressure.HARDNESS_REL -> s.copy(hardness = maxOf(HARDNESS_MIN, s.hardness * p), pressure = 1f)
            Pressure.OPACITY_ABS -> s.copy(density = maxOf(0.05f, p), pressure = 1f)
            Pressure.OPACITY_REL -> s.copy(density = maxOf(0.05f, s.density * p), pressure = 1f)
            Pressure.OFF -> s.copy(pressure = 1f)
        }
    }

    /** brush.c 1899-1903: the squared RDP tolerance for the brush [border]. */
    fun epsilon2(smoothing: Smoothing, border: Float): Float =
        smoothing.factor * maxOf(BORDER_MIN, border) * maxOf(BORDER_MIN, border)

    /** brush.c `_brush_point_line_distance2` on the slice [from] until [from] + [count]. */
    private fun distance2(s: List<Sample>, from: Int, count: Int, index: Int): Float {
        val p = s[from + index]
        val a = s[from]
        val e = s[from + count - 1]
        val r1 = p.x - a.x
        val r2 = p.y - a.y
        val r3 = e.x - a.x
        val r4 = e.y - a.y
        val r5 = e.border - a.border
        val r6 = e.hardness - a.hardness
        val r7 = e.density - a.density
        val r = r1 * r3 + r2 * r4
        val l = r3 * r3 + r4 * r4
        val t = r / l
        val dx: Float; val dy: Float; val db: Float; val dh: Float; val dd: Float
        if (l == 0f) {
            dx = p.x - a.x; dy = p.y - a.y; db = p.border - a.border; dh = p.hardness - a.hardness; dd = p.density - a.density
        } else if (t < 0f) {
            dx = p.x - a.x; dy = p.y - a.y; db = p.border - a.border; dh = p.hardness - a.hardness; dd = p.density - a.density
        } else if (t > 1f) {
            dx = p.x - e.x; dy = p.y - e.y; db = p.border - e.border; dh = p.hardness - e.hardness; dd = p.density - e.density
        } else {
            dx = p.x - (a.x + t * r3); dy = p.y - (a.y + t * r4); db = p.border - (a.border + t * r5)
            dh = p.hardness - (a.hardness + t * r6); dd = p.density - (a.density + t * r7)
        }
        return dx * dx + dy * dy + 1.0f * (db * db) + 0.01f * dh * dh + 0.01f * (dd * dd)
    }

    private fun brushPoint(s: Sample) =
        BrushPoint(s.x, s.y, -1f, -1f, -1f, -1f, s.border, s.border, s.density, s.hardness, MaskPointState.NORMAL)

    /** brush.c `_brush_ramer_douglas_peucker`: the stroke's nodes (controls `-1`, to be set by [initBrushControls]). */
    fun simplify(samples: List<Sample>, epsilon2: Float): List<BrushPoint> = rdp(samples, 0, samples.size, epsilon2)

    private fun rdp(s: List<Sample>, from: Int, count: Int, epsilon2: Float): List<BrushPoint> {
        var dmax2 = 0f
        var index = 0
        for (i in 1 until count - 1) {
            val d2 = distance2(s, from, count, i)
            if (d2 > dmax2) { index = i; dmax2 = d2 }
        }
        return if (dmax2 >= epsilon2) {
            rdp(s, from, index + 1, epsilon2).dropLast(1) + rdp(s, from + index, count - index, epsilon2)
        } else {
            listOf(brushPoint(s[from]), brushPoint(s[from + count - 1]))
        }
    }

    /**
     * brush.c's stroke creation on release (1828-1905): a single sample becomes a dot (a second sample 0.01 input
     * pixels away, like desktop's 0.01 screen units), then pressure, simplification and control initialisation.
     */
    fun strokeFromSamples(samples: List<Sample>, pressure: Pressure, smoothing: Smoothing, border: Float, pixel: Float): List<BrushPoint> {
        if (samples.isEmpty()) return emptyList()
        val raw = if (samples.size == 1) {
            val s = samples[0]
            samples + s.copy(x = s.x + 0.01f * pixel, y = s.y - 0.01f * pixel)
        } else samples
        val folded = raw.map { applyPressure(it, pressure) }
        return initBrushControls(simplify(folded, epsilon2(smoothing, border)))
    }

    // ---- outlines (display) ------------------------------------------------------

    /** path.c `_smoothstep`: the border radius along a segment. */
    fun smoothstep(a: Float, b: Float, t: Float): Float = a + (b - a) * t * t * (3f - 2f * t)
}
