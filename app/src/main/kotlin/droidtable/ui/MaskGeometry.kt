// SPDX-License-Identifier: GPL-3.0-or-later
package droidtable.ui

import droidtable.storage.BrushPoint
import droidtable.storage.CirclePoint
import droidtable.storage.EllipsePoint
import droidtable.storage.GradientPoint
import droidtable.storage.MaskForm
import droidtable.storage.MaskPoint
import droidtable.storage.PathPoint
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * darktable's normalization of drawn mask points: a stored point (x, y) is a fraction of the pixelpipe INPUT,
 * [width] x [height] pixels (the full sensor for a RAW, before rawprepare's border crop), while radii, borders and
 * other lengths are fractions of `MIN(width, height)` (circle.c, ellipse.c, path.c: `radius * MIN(wd, ht)`) and
 * angles are measured in input pixels, y down. "Unit" coordinates `(x * width, y * height) / MIN(width, height)`
 * make all of that isotropic; [SQUARE] is the neutral space for tests and the time before the engine answers.
 */
class MaskSpace(val width: Float, val height: Float) {
    init {
        require(width > 0f && height > 0f) { "the pipe input needs a size" }
    }

    private val unit = min(width, height)
    /** Unit lengths per stored fraction along x and y. */
    val scaleX: Float = width / unit
    val scaleY: Float = height / unit

    /** The distance of two stored points in units of MIN(width, height). */
    fun distance(ax: Float, ay: Float, bx: Float, by: Float): Float = hypot((bx - ax) * scaleX, (by - ay) * scaleY)

    /** darktable's angle (degrees, y down) of the direction from a to b in input pixels. */
    fun angle(ax: Float, ay: Float, bx: Float, by: Float): Float =
        Math.toDegrees(atan2(((by - ay) * scaleY).toDouble(), ((bx - ax) * scaleX).toDouble())).toFloat()

    /** The stored point [ux], [uy] units away from ([x], [y]). */
    fun offset(x: Float, y: Float, ux: Float, uy: Float): Pair<Float, Float> = (x + ux / scaleX) to (y + uy / scaleY)

    companion object {
        val SQUARE = MaskSpace(1f, 1f)
    }
}

/**
 * Maps points between the preview's normalized coordinates (fractions of the displayed, fully processed image) and
 * the sidecar's stored mask coordinates (fractions of the pixelpipe input, see [MaskSpace]). darktable's mask GUI
 * draws a stored point through every distorting module of the pipe (`dt_dev_distort_transform`: rawprepare's sensor
 * crop, lens, rotate and perspective, orientation, enlarge canvas, crop, ...) and stores a drawn point through the
 * inverse (`dt_dev_distort_backtransform`, circle.c). The engine samples both maps on a [grid] x [grid] lattice with
 * darktable's own transforms for the current edits (dd_host_mask_geometry), and this class interpolates them
 * bilinearly (linearly extrapolated outside 0..1), so it is exact wherever the map is affine (sensor crop,
 * orientation, crop, canvas) and within a fraction of a pixel for lens and perspective.
 *
 * Pure JVM logic; the Compose layer converts touch pixels to preview fractions and back.
 */
class MaskMapping private constructor(
    val space: MaskSpace,
    /** The preview's full-scale size in pixels (pipe output). */
    val previewWidth: Float,
    val previewHeight: Float,
    private val grid: Int,
    private val forward: FloatArray,
    private val backward: FloatArray,
) {
    /** Preview fraction → stored fraction. */
    fun toModule(fx: Float, fy: Float): Pair<Float, Float> = interpolate(backward, fx, fy)

    /** Stored fraction → preview fraction. */
    fun fromModule(x: Float, y: Float): Pair<Float, Float> = interpolate(forward, x, y)

    /**
     * The touch tolerance ([dfx], [dfy] preview fractions around the preview point ([fx], [fy])) as a length in mask
     * units, for [MaskEditor.hitAt].
     */
    fun unitTolerance(fx: Float, fy: Float, dfx: Float, dfy: Float): Float {
        val (x, y) = toModule(fx, fy)
        val (ax, ay) = toModule(fx + dfx, fy)
        val (bx, by) = toModule(fx, fy + dfy)
        return max(space.distance(x, y, ax, ay), space.distance(x, y, bx, by))
    }

    private fun interpolate(nodes: FloatArray, u: Float, v: Float): Pair<Float, Float> {
        val su = u * (grid - 1)
        val sv = v * (grid - 1)
        val i = floor(su).toInt().coerceIn(0, grid - 2)
        val j = floor(sv).toInt().coerceIn(0, grid - 2)
        val tx = su - i
        val ty = sv - j
        fun node(ii: Int, jj: Int, c: Int) = nodes[2 * (jj * grid + ii) + c]
        fun axis(c: Int): Float {
            val top = node(i, j, c) * (1 - tx) + node(i + 1, j, c) * tx
            val bottom = node(i, j + 1, c) * (1 - tx) + node(i + 1, j + 1, c) * tx
            return top * (1 - ty) + bottom * ty
        }
        return axis(0) to axis(1)
    }

    companion object {
        /**
         * Parses dd_host_mask_geometry's answer (droidtable_host.h): input w, h, preview w, h, then grid*grid forward
         * (stored → preview) and backward (preview → stored) pairs. `null` when it is malformed. A node the engine
         * could not map (not finite) takes the mean of its finite neighbours.
         */
        fun fromEngine(values: FloatArray): MaskMapping? {
            if (values.size < 4 + 16) return null
            val n = (values.size - 4) / 4
            val grid = sqrt(n.toDouble()).toInt()
            if (grid < 2 || 4 + 4 * grid * grid != values.size) return null
            val (iw, ih, pw, ph) = listOf(values[0], values[1], values[2], values[3])
            if (listOf(iw, ih, pw, ph).any { !it.isFinite() || it < 1f }) return null
            val forward = values.copyOfRange(4, 4 + 2 * n)
            val backward = values.copyOfRange(4 + 2 * n, values.size)
            if (!repair(forward, grid) || !repair(backward, grid)) return null
            return MaskMapping(MaskSpace(iw, ih), pw, ph, grid, forward, backward)
        }

        /**
         * Builds a mapping from two functions, sampled like the engine does; for tests and for darktable-exact affine
         * maps.
         */
        fun sampled(
            inputWidth: Float, inputHeight: Float, previewWidth: Float, previewHeight: Float, grid: Int,
            forward: (Float, Float) -> Pair<Float, Float>, backward: (Float, Float) -> Pair<Float, Float>,
        ): MaskMapping {
            val values = FloatArray(4 + 4 * grid * grid)
            values[0] = inputWidth; values[1] = inputHeight; values[2] = previewWidth; values[3] = previewHeight
            for ((offset, f) in listOf(4 to forward, 4 + 2 * grid * grid to backward)) {
                for (j in 0 until grid) for (i in 0 until grid) {
                    val (x, y) = f(i / (grid - 1f), j / (grid - 1f))
                    values[offset + 2 * (j * grid + i)] = x
                    values[offset + 2 * (j * grid + i) + 1] = y
                }
            }
            return fromEngine(values)!!
        }

        /** Replaces non-finite nodes by the mean of finite 4-neighbours, repeatedly; false when nothing is finite. */
        private fun repair(nodes: FloatArray, grid: Int): Boolean {
            fun ok(k: Int) = nodes[2 * k].isFinite() && nodes[2 * k + 1].isFinite()
            if ((0 until grid * grid).none(::ok)) return false
            var missing = (0 until grid * grid).filterNot(::ok)
            while (missing.isNotEmpty()) {
                val fixed = missing.mapNotNull { k ->
                    val i = k % grid
                    val j = k / grid
                    val near = listOf(i - 1 to j, i + 1 to j, i to j - 1, i to j + 1)
                        .filter { (a, b) -> a in 0 until grid && b in 0 until grid }.map { (a, b) -> b * grid + a }
                        .filter(::ok)
                    if (near.isEmpty()) null
                    else Triple(k, near.map { nodes[2 * it] }.average().toFloat(), near.map { nodes[2 * it + 1] }.average().toFloat())
                }
                fixed.forEach { (k, x, y) -> nodes[2 * k] = x; nodes[2 * k + 1] = y }
                missing = missing.filterNot(::ok)
            }
            return true
        }
    }
}

/**
 * The outlines darktable's mask GUI draws for a form, computed in stored coordinates exactly like the shapes'
 * `_points_to_transform` / `_get_points` functions (circle.c, ellipse.c, gradient.c, path.c, brush.c) before they
 * go through the distort transforms; the caller maps each point with [MaskMapping.fromModule]. Feather borders are
 * not drawn.
 */
object MaskOutlines {
    /** One polyline of stored points, closed when [closed]. */
    class Polyline(val points: List<Pair<Float, Float>>, val closed: Boolean)

    private const val SEGMENTS = 96

    /**
     * The two wing ends of an arrow head with its tip at ([toX], [toY]), pointing away from ([fromX], [fromY]), in
     * screen pixels: [head] long (shortened to the line), half as wide on each side; null for a line shorter than 1.
     */
    fun arrowHead(fromX: Float, fromY: Float, toX: Float, toY: Float, head: Float): Pair<Pair<Float, Float>, Pair<Float, Float>>? {
        val dx = toX - fromX
        val dy = toY - fromY
        val len = hypot(dx, dy)
        if (len < 1f) return null
        val ux = dx / len
        val uy = dy / len
        val h = minOf(head, len)
        val w = h * 0.5f
        val bx = toX - ux * h
        val by = toY - uy * h
        return (bx - uy * w to by + ux * w) to (bx + uy * w to by - ux * w)
    }

    /** masks.h `DT_MASKS_ELLIPSE_PROPORTIONAL` (1; 0 = equidistant/additive feather). */
    const val ELLIPSE_PROPORTIONAL = 1

    fun of(form: MaskForm, space: MaskSpace): List<Polyline> {
        val points = form.points
        return when (val p = points.firstOrNull()) {
            is CirclePoint -> listOf(circle(p, space))
            is EllipsePoint -> listOf(ellipse(p, space))
            is GradientPoint -> listOf(gradient(p, space))
            is PathPoint -> listOf(bezier(points, closed = true))
            is BrushPoint -> listOf(bezier(points, closed = false))
            else -> emptyList()
        }
    }

    /**
     * The feather (border) outline, drawn dashed: one outline [border] units outside the shape — a circle or
     * ellipse grown by the border (darktable's `_get_points_border`, the border in MIN(wd, ht) units), for a
     * path the outline offset by each corner's border to its outer side ([pathBorder]), for a brush the stroke's
     * width on both sides ([brushBorder]). Gradients have no border field.
     */
    fun border(form: MaskForm, space: MaskSpace): List<Polyline> {
        return when (val p = form.points.firstOrNull()) {
            is CirclePoint -> listOf(circle(p.copy(radius = p.radius + p.border), space))
            is EllipsePoint -> {
                // ellipse.c `_ellipse_get_points_border`: proportional flag scales the radii, else the border is added
                val prop = p.flags and ELLIPSE_PROPORTIONAL != 0
                val fx = if (prop) p.radiusX * (1f + p.border) else p.radiusX + p.border
                val fy = if (prop) p.radiusY * (1f + p.border) else p.radiusY + p.border
                listOf(ellipse(p.copy(radiusX = fx, radiusY = fy), space))
            }
            is PathPoint -> pathBorder(form.points.filterIsInstance<PathPoint>(), space)
            is BrushPoint -> brushBorder(form.points.filterIsInstance<BrushPoint>(), space)
            is GradientPoint -> gradientBorders(p, space)
            else -> emptyList()
        }
    }

    private const val BORDER_STEPS = 24

    /**
     * The corner ([k], [l]) segment's point and border offset at [t] in mask units: path.c / brush.c
     * `_border_get_XY` — the Bézier point plus `rad * (dy, -dx) / |d|`, with the radius eased between the two
     * corners' borders by `_smoothstep`.
     */
    private fun borderAt(
        a: Pair<Float, Float>, a2: Pair<Float, Float>, b1: Pair<Float, Float>, b: Pair<Float, Float>,
        t: Float, rad: Float, space: MaskSpace,
    ): FloatArray? {
        val sx = space.scaleX
        val sy = space.scaleY
        val ti = 1f - t
        val (cx, cy) = cubic(a, a2, b1, b, t)
        val da = 3f * ti * ti
        val db = 3f * (ti * ti - 2f * t * ti)
        val dc = 3f * (2f * t * ti - t * t)
        val dd = 3f * t * t
        val dx = (-a.first * da + a2.first * db + b1.first * dc + b.first * dd) * sx
        val dy = (-a.second * da + a2.second * db + b1.second * dc + b.second * dd) * sy
        val l = hypot(dx, dy)
        if (l == 0f) return null
        return floatArrayOf(cx * sx, cy * sy, dx / l, dy / l, rad)
    }

    /**
     * path.c `_path_get_pts_border`: one closed outline, each segment's points offset by the corners' borders
     * (corner k's `border[1]` easing into corner k+1's `border[0]`) to the outer side given by
     * `_path_is_clockwise`; desktop draws no border below 3 corners.
     */
    fun pathBorder(points: List<PathPoint>, space: MaskSpace): List<Polyline> {
        if (points.size < 3) return emptyList()
        val cw = if (MaskCurves.isClockwise(points)) 1f else -1f
        val out = ArrayList<Pair<Float, Float>>()
        for (k in points.indices) {
            val p = points[k]
            val q = points[(k + 1) % points.size]
            for (s in 0 until BORDER_STEPS) {
                val t = s / BORDER_STEPS.toFloat()
                val rad = cw * MaskCurves.smoothstep(p.borderY, q.borderX, t)
                val v = borderAt(p.cornerX to p.cornerY, p.ctrl2X to p.ctrl2Y, q.ctrl1X to q.ctrl1Y, q.cornerX to q.cornerY, t, rad, space) ?: continue
                out += (v[0] + v[4] * v[3]) / space.scaleX to (v[1] - v[4] * v[2]) / space.scaleY
            }
        }
        return listOf(Polyline(out, closed = true))
    }

    /**
     * The feather dot of path corner [k] (path.c's per-corner border handle): the corner moved by its border to the
     * outer side, perpendicular to the curve leaving it (a sharp corner has no tangent there; the curve just after
     * it is used). Null below 3 corners, like [pathBorder].
     */
    fun cornerFeather(points: List<PathPoint>, k: Int, space: MaskSpace): Pair<Float, Float>? {
        if (points.size < 3 || k !in points.indices) return null
        val cw = if (MaskCurves.isClockwise(points)) 1f else -1f
        val p = points[k]
        val q = points[(k + 1) % points.size]
        val rad = cw * p.borderX
        val a = p.cornerX to p.cornerY
        val v = borderAt(a, p.ctrl2X to p.ctrl2Y, q.ctrl1X to q.ctrl1Y, q.cornerX to q.cornerY, 0f, rad, space)
            ?: borderAt(a, p.ctrl2X to p.ctrl2Y, q.ctrl1X to q.ctrl1Y, q.cornerX to q.cornerY, 0.02f, rad, space)
            ?: return null
        val cx = p.cornerX * space.scaleX
        val cy = p.cornerY * space.scaleY
        return (cx + rad * v[3]) / space.scaleX to (cy - rad * v[2]) / space.scaleY
    }

    /**
     * brush.c's stroke outline: the brush's width ([BrushPoint.borderX], eased along each segment) on both sides of
     * the stroke, closed by half circles at both ends — one closed outline.
     */
    fun brushBorder(points: List<BrushPoint>, space: MaskSpace): List<Polyline> {
        if (points.size < 2) return emptyList()
        // per sample: center (units), unit tangent, radius
        val rows = ArrayList<FloatArray>()
        for (k in 0 until points.size - 1) {
            val p = points[k]
            val q = points[k + 1]
            val last = k == points.size - 2
            val steps = if (last) BORDER_STEPS + 1 else BORDER_STEPS
            for (s in 0 until steps) {
                val t = s / BORDER_STEPS.toFloat()
                val rad = MaskCurves.smoothstep(p.borderX, q.borderX, t)
                borderAt(p.cornerX to p.cornerY, p.ctrl2X to p.ctrl2Y, q.ctrl1X to q.ctrl1Y, q.cornerX to q.cornerY, t, rad, space)?.let { rows += it }
            }
        }
        if (rows.isEmpty()) {
            // a degenerate dot: a circle of the first node's width
            val p = points[0]
            return listOf(circle(CirclePoint(p.cornerX, p.cornerY, p.borderX, 0f), space))
        }
        fun back(x: Float, y: Float) = x / space.scaleX to y / space.scaleY
        val out = ArrayList<Pair<Float, Float>>()
        for (r in rows) out += back(r[0] + r[4] * r[3], r[1] - r[4] * r[2])
        val capSteps = 12
        rows.last().let { r ->
            for (i in 1 until capSteps) {
                val th = Math.PI * i / capSteps
                val c = kotlin.math.cos(th).toFloat()
                val s = kotlin.math.sin(th).toFloat()
                out += back(r[0] + r[4] * (c * r[3] + s * r[2]), r[1] + r[4] * (-c * r[2] + s * r[3]))
            }
        }
        for (r in rows.asReversed()) out += back(r[0] - r[4] * r[3], r[1] + r[4] * r[2])
        rows.first().let { r ->
            for (i in 1 until capSteps) {
                val th = Math.PI * i / capSteps
                val c = kotlin.math.cos(th).toFloat()
                val s = kotlin.math.sin(th).toFloat()
                out += back(r[0] - r[4] * (c * r[3] + s * r[2]), r[1] - r[4] * (-c * r[2] + s * r[3]))
            }
        }
        return listOf(Polyline(out, closed = true))
    }

    /**
     * gradient.c `_gradient_get_pts_border`: the two ramp edges, the (bent) line moved [GradientPoint.compression]
     * input diagonals to either side (anchors at `-(rotation -+ 90)`), drawn dashed by desktop. Dragging either edge
     * sets the compression ([MaskEditor.compressionSelectedTo]).
     */
    fun gradientBorders(p: GradientPoint, space: MaskSpace): List<Polyline> {
        val w = space.width.toDouble()
        val h = space.height.toDouble()
        val d = p.compression.coerceIn(0.001f, 1f) * hypot(w, h)
        val r = Math.toRadians(p.rotation.toDouble())
        return listOf(1.0, -1.0).map { side ->
            val ax = ((p.anchorX * w + side * d * sin(r)) / w).toFloat()
            val ay = ((p.anchorY * h + side * d * cos(r)) / h).toFloat()
            gradient(p.copy(anchorX = ax, anchorY = ay), space)
        }
    }

    /** circle.c `_points_to_transform`: center + radius * MIN(wd, ht) in input pixels. */
    fun circle(p: CirclePoint, space: MaskSpace): Polyline = Polyline(
        (0 until SEGMENTS).map { k ->
            val a = 2 * Math.PI * k / SEGMENTS
            space.offset(p.centerX, p.centerY, p.radius * cos(a).toFloat(), p.radius * sin(a).toFloat())
        },
        closed = true,
    )

    /**
     * ellipse.c `_points_to_transform`: the larger radius along the rotation (the rotation - 90° when radius[1] is the
     * larger), both radii * MIN(wd, ht), the angle in input pixels.
     */
    fun ellipse(p: EllipsePoint, space: MaskSpace): Polyline {
        val (a, b, v) = ellipseAxes(p)
        return Polyline(
            (0 until SEGMENTS).map { k ->
                val t = 2 * Math.PI * k / SEGMENTS
                val ux = a * cos(t) * cos(v) - b * sin(t) * sin(v)
                val uy = a * cos(t) * sin(v) + b * sin(t) * cos(v)
                space.offset(p.centerX, p.centerY, ux.toFloat(), uy.toFloat())
            },
            closed = true,
        )
    }

    /** The ellipse's major radius, minor radius (units) and the major axis angle (radians), as ellipse.c sorts them. */
    fun ellipseAxes(p: EllipsePoint): Triple<Double, Double, Double> =
        if (p.radiusX >= p.radiusY) Triple(p.radiusX.toDouble(), p.radiusY.toDouble(), Math.toRadians(p.rotation.toDouble()))
        else Triple(p.radiusY.toDouble(), p.radiusX.toDouble(), Math.toRadians(p.rotation - 90.0))

    /**
     * The feather (border) radii of an ellipse as ellipse.c `_ellipse_get_points_border` computes them, sorted
     * like [ellipseAxes] (major first): with [ELLIPSE_PROPORTIONAL] the border scales the radii (`r * (1 + border)`,
     * the desktop default — a stored border can be large, e.g. 7.0 on the fixtures), otherwise it is added
     * (`r + border`).
     */
    fun ellipseFeatherRadii(p: EllipsePoint): Pair<Double, Double> {
        val prop = p.flags and ELLIPSE_PROPORTIONAL != 0
        val fx = (if (prop) p.radiusX * (1f + p.border) else p.radiusX + p.border).toDouble()
        val fy = (if (prop) p.radiusY * (1f + p.border) else p.radiusY + p.border).toDouble()
        return if (p.radiusX >= p.radiusY) fx to fy else fy to fx
    }

    /**
     * gradient.c `_gradient_get_points`: the line through the anchor at `-rotation`, bent by the curvature
     * (y = curvature * x^2 in the line's frame), scaled by the input diagonal; points far outside the image are
     * dropped like darktable does.
     */
    fun gradient(p: GradientPoint, space: MaskSpace): Polyline {
        val w = space.width.toDouble()
        val h = space.height.toDouble()
        val scale = hypot(w, h)
        val v = Math.toRadians(-p.rotation.toDouble())
        val c = abs(p.curvature.toDouble())
        val xstart = if (c > 1.0) -sqrt(1.0 / c) else -1.0
        val count = SEGMENTS * 2
        val points = (0..count).mapNotNull { k ->
            val xi = xstart + (-2.0 * xstart) * k / count
            val yi = p.curvature * xi * xi
            val x = p.anchorX * w + (cos(v) * xi + sin(v) * yi) * scale
            val y = p.anchorY * h + (sin(v) * xi - cos(v) * yi) * scale
            if (x < -w || x > 2 * w || y < -h || y > 2 * h) null else (x / w).toFloat() to (y / h).toFloat()
        }
        return Polyline(points, closed = false)
    }

    /**
     * The point [units] from the gradient's anchor on the side where the mask rises to 1 (gradient.c `get_mask`:
     * the mask grows along (-sin r, -cos r) in input pixels); the editor's rotation handle.
     */
    fun gradientHandle(p: GradientPoint, space: MaskSpace, units: Float): Pair<Float, Float> {
        val r = Math.toRadians(p.rotation.toDouble())
        return space.offset(p.anchorX, p.anchorY, (-sin(r) * units).toFloat(), (-cos(r) * units).toFloat())
    }

    /**
     * A point on the gradient's rising ramp edge (one of [gradientBorders]): [p.compression] diagonal units from the
     * anchor on the rising side — where the mask ramp reaches 1 (gradient.c `get_mask`: the ramp width is the
     * compression, in units of the input diagonal, while [gradientHandle]'s units are of min(width, height)).
     */
    fun gradientCompressionHandle(p: GradientPoint, space: MaskSpace): Pair<Float, Float> {
        val diagOverUnit = hypot(space.width, space.height) / min(space.width, space.height)
        return gradientHandle(p, space, p.compression.coerceIn(0.001f, 1f) * diagOverUnit)
    }

    /**
     * The gradient's curvature handle: the point of the bent line at half a diagonal along it (line-frame
     * x = 0.5, y = curvature * x^2, the same curve as [gradient]), in stored coordinates.
     */
    fun gradientCurvatureHandle(p: GradientPoint, space: MaskSpace): Pair<Float, Float> {
        val w = space.width.toDouble()
        val h = space.height.toDouble()
        val scale = hypot(w, h)
        val v = Math.toRadians(-p.rotation.toDouble())
        val xi = 0.5
        val yi = p.curvature * xi * xi
        val x = p.anchorX * w + (cos(v) * xi + sin(v) * yi) * scale
        val y = p.anchorY * h + (sin(v) * xi - cos(v) * yi) * scale
        return (x / w).toFloat() to (y / h).toFloat()
    }

    /** The end of the ellipse's major axis; the editor's rotation handle. */
    fun ellipseHandle(p: EllipsePoint, space: MaskSpace): Pair<Float, Float> {
        val (a, _, v) = ellipseAxes(p)
        return space.offset(p.centerX, p.centerY, (a * cos(v)).toFloat(), (a * sin(v)).toFloat())
    }

    /**
     * path.c / brush.c: cubic Bézier segments corner(k), ctrl2(k), ctrl1(k+1), corner(k+1); a path closes back to its
     * first corner, a brush stroke stays open. Bézier curves are affine-invariant, so they are evaluated directly on
     * the stored fractions.
     */
    fun bezier(points: List<MaskPoint>, closed: Boolean): Polyline {
        val corners = points.mapNotNull(::controls)
        if (corners.size < 2) return Polyline(corners.map { it.corner }, closed = false)
        val segments = if (closed) corners.size else corners.size - 1
        val out = ArrayList<Pair<Float, Float>>()
        for (s in 0 until segments) {
            val a = corners[s]
            val b = corners[(s + 1) % corners.size]
            val steps = 24
            for (k in 0 until steps) out += cubic(a.corner, a.ctrl2, b.ctrl1, b.corner, k / steps.toFloat())
        }
        if (!closed) out += corners.last().corner
        return Polyline(out, closed)
    }

    private class Controls(val corner: Pair<Float, Float>, val ctrl1: Pair<Float, Float>, val ctrl2: Pair<Float, Float>)

    private fun controls(p: MaskPoint): Controls? = when (p) {
        is PathPoint -> Controls(p.cornerX to p.cornerY, p.ctrl1X to p.ctrl1Y, p.ctrl2X to p.ctrl2Y)
        is BrushPoint -> Controls(p.cornerX to p.cornerY, p.ctrl1X to p.ctrl1Y, p.ctrl2X to p.ctrl2Y)
        else -> null
    }

    private fun cubic(p0: Pair<Float, Float>, p1: Pair<Float, Float>, p2: Pair<Float, Float>, p3: Pair<Float, Float>, t: Float): Pair<Float, Float> {
        val u = 1 - t
        val a = u * u * u
        val b = 3 * u * u * t
        val c = 3 * u * t * t
        val d = t * t * t
        return (a * p0.first + b * p1.first + c * p2.first + d * p3.first) to (a * p0.second + b * p1.second + c * p2.second + d * p3.second)
    }
}

/**
 * Geometry helpers for the shapes the mask editor creates by dragging, in stored coordinates with darktable's
 * conventions ([MaskSpace]): a two-point drag defines a circle (center = first point, radius = the drag length), an
 * ellipse (center = midpoint, major radius = half the drag along its angle), a gradient (anchor = first point, the
 * mask rises towards the release point) and a straight two-point stroke for path and brush.
 */
object MaskShapes {

    /** The drag angle in degrees on the stored fractions (no aspect correction). */
    fun dragAngle(x0: Float, y0: Float, x1: Float, y1: Float): Float =
        Math.toDegrees(atan2((y1 - y0).toDouble(), (x1 - x0).toDouble())).toFloat()

    fun circlePoints(x0: Float, y0: Float, x1: Float, y1: Float, space: MaskSpace = MaskSpace.SQUARE): List<CirclePoint> {
        val r = space.distance(x0, y0, x1, y1).coerceAtLeast(0.005f)
        return listOf(CirclePoint(x0, y0, r, 0.02f))
    }

    fun ellipsePoints(x0: Float, y0: Float, x1: Float, y1: Float, space: MaskSpace = MaskSpace.SQUARE): List<EllipsePoint> {
        val rx = (space.distance(x0, y0, x1, y1) / 2f).coerceAtLeast(0.005f)
        val ry = (rx * 0.6f).coerceAtLeast(0.005f)
        return listOf(EllipsePoint((x0 + x1) / 2f, (y0 + y1) / 2f, rx, ry, space.angle(x0, y0, x1, y1), 0.02f, 0))
    }

    /** darktable's gradient rotation r makes the mask rise along (-sin r, -cos r), so r = atan2(-dx, -dy). */
    fun gradientPoints(x0: Float, y0: Float, x1: Float, y1: Float, space: MaskSpace = MaskSpace.SQUARE): List<GradientPoint> {
        val dx = (x1 - x0) * space.scaleX
        val dy = (y1 - y0) * space.scaleY
        val rotation = Math.toDegrees(atan2(-dx.toDouble(), -dy.toDouble())).toFloat()
        return listOf(GradientPoint(x0, y0, rotation, 0.5f, 0f, 0f, 1))
    }

    /** A straight stroke: control points at a third and two thirds, borders (feather) 0.02 units on both sides. */
    fun strokePoints(x0: Float, y0: Float, x1: Float, y1: Float, brush: Boolean): List<MaskPoint> {
        val ax = x0 + (x1 - x0) / 3f
        val ay = y0 + (y1 - y0) / 3f
        val bx = x0 + 2f * (x1 - x0) / 3f
        val by = y0 + 2f * (y1 - y0) / 3f
        val border = 0.02f
        return if (brush) {
            listOf(
                BrushPoint(x0, y0, x0, y0, ax, ay, border, border, 1f, 0.6f, 1),
                BrushPoint(x1, y1, bx, by, x1, y1, border, border, 1f, 0.6f, 1),
            )
        } else {
            listOf(
                PathPoint(x0, y0, x0, y0, ax, ay, border, border, 1),
                PathPoint(x1, y1, bx, by, x1, y1, border, border, 1),
            )
        }
    }
}
