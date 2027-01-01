// SPDX-License-Identifier: GPL-3.0-or-later
package droidtable.ui

import droidtable.storage.BrushPoint
import droidtable.storage.CirclePoint
import droidtable.storage.EllipsePoint
import droidtable.storage.GradientPoint
import droidtable.storage.MaskForm
import droidtable.storage.MaskPoint
import droidtable.storage.MaskPoints
import droidtable.storage.MaskType
import droidtable.storage.PathPoint
import kotlin.math.abs
import kotlin.math.hypot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * M3 (Roadmap_mask.md): [MaskMapping] interpolates the engine's sampled darktable distort map (dd_host_mask_geometry;
 * the map itself is proven against rawprepare/orientation/crop goldens and rendered masks by
 * tools/Test-HostMaskGeometry.ps1), [MaskSpace] applies darktable's MIN(width, height) units, [MaskOutlines] draws the
 * shapes like circle.c/ellipse.c/gradient.c/path.c, and [MaskShapes] builds dragged shapes with the same conventions.
 */
class MaskGeometryTest {

    @Test
    fun theArrowHeadPointsAtTheTarget() {
        // source left, target right: the wings sit behind the tip, above and below the line
        val (a, b) = MaskOutlines.arrowHead(0f, 0f, 100f, 0f, 14f)!!
        assertEquals(86f to 7f, a)
        assertEquals(86f to -7f, b)
        // a line shorter than the head: the head shrinks to the line
        val (c, _) = MaskOutlines.arrowHead(0f, 0f, 0f, 10f, 14f)!!
        assertEquals(-5f, c.first, 1e-6f)
        assertEquals(0f, c.second, 1e-6f)
        // source on the target: no direction, no head
        assertNull(MaskOutlines.arrowHead(5f, 5f, 5.5f, 5f, 14f))
    }

    // IMG_7894: a 6288 x 4056 Canon sensor, rawprepare crops 266 px left and 38 px top, EXIF 8 (flip flags
    // FLIP_X | SWAP_XY), so the 6022 x 4018 image displays as 4018 x 6022 portrait.
    private val iw = 6288f
    private val ih = 4056f
    private val left = 266f
    private val top = 38f
    private val sw = iw - left
    private val sh = ih - top

    private fun img7894(grid: Int = 65) = MaskMapping.sampled(iw, ih, sh, sw, grid,
        forward = { u, v ->
            val x = (u * iw - left) / sw
            val y = (v * ih - top) / sh
            y to (1 - x)
        },
        backward = { fx, fy ->
            val x = 1 - fy
            val y = fx
            (x * sw + left) / iw to (y * sh + top) / ih
        },
    )

    private fun assertClose(expected: Pair<Float, Float>, actual: Pair<Float, Float>, eps: Float = 1e-4f) {
        assertEquals(expected.first, actual.first, eps)
        assertEquals(expected.second, actual.second, eps)
    }

    private fun form(shape: Int, points: List<MaskPoint>) =
        MaskForm(0, 1, shape, "f", MaskForm.VERSION, floatArrayOf(0f, 0f), MaskPoints.encode(points), points.size)

    // ---- MaskMapping --------------------------------------------------------------

    @Test
    fun storedPointsGoThroughTheSensorCropAndTheOrientation() {
        val m = img7894()
        // the stored center of the image is not the displayed center: the sensor border shifts it
        val shown = m.fromModule(0.5f, 0.5f)
        assertClose((0.5f * ih - top) / sh to 1 - (0.5f * iw - left) / sw, shown)
        assertEquals(0.4953f, shown.first, 1e-4f)
        assertEquals(0.5221f, shown.second, 1e-4f)
        assertClose(0.5f to 0.5f, m.toModule(shown.first, shown.second))
    }

    @Test
    fun interpolationIsExactForAffineMapsAndRoundTrips() {
        val m = img7894(grid = 9)
        for (p in listOf(0.13f to 0.77f, 0.5f to 0.5f, 0.02f to 0.98f, 0.9f to 0.05f)) {
            val shown = m.fromModule(p.first, p.second)
            assertClose(p, m.toModule(shown.first, shown.second), 1e-5f)
        }
    }

    @Test
    fun pointsOutsideTheGridAreExtrapolatedLinearly() {
        val m = img7894()
        // a stored point in the sensor border (left of rawprepare's crop) shows below the portrait image
        val shown = m.fromModule(0.01f, 0.5f)
        assertTrue(shown.second > 1f)
        assertClose(0.01f to 0.5f, m.toModule(shown.first, shown.second))
    }

    @Test
    fun fromEngineReadsTheSizesAndRejectsMalformedAnswers() {
        val m = img7894(grid = 3)
        assertEquals(iw, m.space.width, 0f)
        assertEquals(ih, m.space.height, 0f)
        assertEquals(sh, m.previewWidth, 0f)
        assertEquals(sw, m.previewHeight, 0f)
        assertNull(MaskMapping.fromEngine(FloatArray(7)))
        assertNull(MaskMapping.fromEngine(FloatArray(4 + 4 * 9 + 2) { 1f }))
        val zeroSize = FloatArray(4 + 4 * 9) { 0.5f }.also { it[0] = 0f }
        assertNull(MaskMapping.fromEngine(zeroSize))
        val allNaN = FloatArray(4 + 4 * 9) { Float.NaN }.also { it[0] = 10f; it[1] = 10f; it[2] = 10f; it[3] = 10f }
        assertNull(MaskMapping.fromEngine(allNaN))
    }

    @Test
    fun nodesTheEngineCouldNotMapTakeTheirNeighboursMean() {
        val grid = 3
        val values = FloatArray(4 + 4 * grid * grid)
        values[0] = 100f; values[1] = 100f; values[2] = 100f; values[3] = 100f
        for (j in 0 until grid) for (i in 0 until grid) for (offset in listOf(4, 4 + 2 * grid * grid)) {
            values[offset + 2 * (j * grid + i)] = i / 2f
            values[offset + 2 * (j * grid + i) + 1] = j / 2f
        }
        values[4 + 2 * 4] = Float.NaN // forward center node
        val m = MaskMapping.fromEngine(values)
        assertNotNull(m)
        assertClose(0.5f to 0.5f, m!!.fromModule(0.5f, 0.5f), 1e-6f)
    }

    @Test
    fun unitToleranceMeasuresTheTouchRadiusInMaskUnits() {
        // identity map on a 2:1 input: one preview fraction across is 2 units, down is 1 unit
        val m = MaskMapping.sampled(200f, 100f, 200f, 100f, 3, { u, v -> u to v }, { u, v -> u to v })
        assertEquals(0.2f, m.unitTolerance(0.5f, 0.5f, 0.1f, 0.05f), 1e-5f)
    }

    // ---- MaskSpace ----------------------------------------------------------------

    @Test
    fun maskSpaceUsesMinOfWidthAndHeightAsTheUnit() {
        val s = MaskSpace(iw, ih)
        assertEquals(iw / ih, s.scaleX, 1e-6f)
        assertEquals(1f, s.scaleY, 0f)
        // a horizontal stored distance of 0.1 is 0.1 * 6288 px = 0.155 units of 4056 px
        assertEquals(0.1f * iw / ih, s.distance(0.2f, 0.5f, 0.3f, 0.5f), 1e-5f)
        // 45° in pixels is not 45° in stored fractions
        val (x, y) = s.offset(0.5f, 0.5f, 0.1f, 0.1f)
        assertEquals(45f, s.angle(0.5f, 0.5f, x, y), 1e-3f)
        assertTrue(abs(MaskShapes.dragAngle(0.5f, 0.5f, x, y) - 45f) > 5f)
    }

    // ---- MaskOutlines -------------------------------------------------------------

    @Test
    fun circleOutlineHasDarktablesRadiusTimesMinDimension() {
        val s = MaskSpace(iw, ih)
        val line = MaskOutlines.circle(CirclePoint(0.4f, 0.5f, 0.2f, 0.01f), s)
        assertTrue(line.closed)
        for ((x, y) in line.points) assertEquals(0.2f, s.distance(0.4f, 0.5f, x, y), 1e-5f)
        // the stored x extent is r * MIN / width, not r: the pre-fix overlay drew it 1.55 times too wide
        assertEquals(0.4f + 0.2f * ih / iw, line.points.maxOf { it.first }, 1e-4f)
        assertEquals(0.5f + 0.2f, line.points.maxOf { it.second }, 1e-4f)
    }

    @Test
    fun ellipseOutlineFollowsTheRotationInPixelsAndTheLargerRadius() {
        val s = MaskSpace(iw, ih)
        val p = EllipsePoint(0.5f, 0.5f, 0.2f, 0.1f, 30f, 0.01f, 0)
        val (hx, hy) = MaskOutlines.ellipseHandle(p, s)
        assertEquals(0.2f, s.distance(0.5f, 0.5f, hx, hy), 1e-5f)
        assertEquals(30f, s.angle(0.5f, 0.5f, hx, hy), 1e-3f)
        val line = MaskOutlines.ellipse(p, s)
        assertEquals(0.2f, line.points.maxOf { s.distance(0.5f, 0.5f, it.first, it.second) }, 1e-3f)
        assertEquals(0.1f, line.points.minOf { s.distance(0.5f, 0.5f, it.first, it.second) }, 1e-3f)
        // radius[1] larger: ellipse.c takes rotation - 90° for the major axis
        val tall = EllipsePoint(0.5f, 0.5f, 0.1f, 0.2f, 30f, 0.01f, 0)
        val (tx, ty) = MaskOutlines.ellipseHandle(tall, s)
        assertEquals(-60f, s.angle(0.5f, 0.5f, tx, ty), 1e-3f)
        assertEquals(0.2f, s.distance(0.5f, 0.5f, tx, ty), 1e-5f)
    }

    @Test
    fun gradientLineRunsAtMinusRotationAndTheHandleOnTheRisingSide() {
        val s = MaskSpace(iw, ih)
        val flat = MaskOutlines.gradient(GradientPoint(0.5f, 0.6f, 0f, 0.5f, 0f, 0f, 1), s)
        assertFalse(flat.closed)
        assertTrue(flat.points.size > 10)
        for ((_, y) in flat.points) assertEquals(0.6f, y, 1e-5f)
        // rotation 0: the mask rises upwards (gradient.c get_mask), so the handle is above the anchor
        val (ux, uy) = MaskOutlines.gradientHandle(GradientPoint(0.5f, 0.6f, 0f, 0.5f, 0f, 0f, 1), s, 0.1f)
        assertEquals(0.5f, ux, 1e-6f)
        assertEquals(0.5f, uy, 1e-6f)
        // rotation 90: the line is vertical and the mask rises to the left
        val vertical = MaskOutlines.gradient(GradientPoint(0.5f, 0.6f, 90f, 0.5f, 0f, 0f, 1), s)
        for ((x, _) in vertical.points) assertEquals(0.5f, x, 1e-5f)
        val (lx, _) = MaskOutlines.gradientHandle(GradientPoint(0.5f, 0.6f, 90f, 0.5f, 0f, 0f, 1), s, 0.1f)
        assertTrue(lx < 0.5f)
        // a curved gradient bends away from the line
        val curved = MaskOutlines.gradient(GradientPoint(0.5f, 0.5f, 0f, 0.5f, 0f, 0.5f, 1), s)
        assertTrue(curved.points.any { abs(it.second - 0.5f) > 0.01f })
    }

    @Test
    fun pathsAndBrushesAreBezierCurvesThroughTheirCorners() {
        val path = listOf(
            PathPoint(0.2f, 0.2f, 0.1f, 0.2f, 0.3f, 0.1f, 0.02f, 0.02f, 1),
            PathPoint(0.8f, 0.2f, 0.7f, 0.1f, 0.9f, 0.3f, 0.02f, 0.02f, 1),
            PathPoint(0.5f, 0.8f, 0.6f, 0.9f, 0.4f, 0.9f, 0.02f, 0.02f, 1),
        )
        val line = MaskOutlines.of(form(MaskType.PATH, path), MaskSpace.SQUARE).single()
        assertTrue(line.closed)
        assertClose(0.2f to 0.2f, line.points.first(), 1e-6f)
        assertTrue(line.points.any { abs(it.first - 0.8f) < 1e-6f && abs(it.second - 0.2f) < 1e-6f })
        // the first segment's midpoint is the cubic Bézier at t = 0.5, above the straight chord (ctrl y 0.1)
        val mid = line.points[12]
        assertClose(0.5f to 0.125f, mid, 1e-5f)
        val brush = MaskShapes.strokePoints(0.1f, 0.5f, 0.7f, 0.5f, brush = true)
        val stroke = MaskOutlines.of(form(MaskType.BRUSH, brush), MaskSpace.SQUARE).single()
        assertFalse(stroke.closed)
        assertClose(0.7f to 0.5f, stroke.points.last(), 1e-6f)
        for ((_, y) in stroke.points) assertEquals(0.5f, y, 1e-6f)
    }

    @Test
    fun featherOutlinesSitOneBorderOutsideTheShape() {
        val s = MaskSpace(iw, ih)
        // circle: the dashed outline is the circle grown by the border
        val c = MaskOutlines.border(form(MaskType.CIRCLE, listOf(CirclePoint(0.4f, 0.5f, 0.2f, 0.05f))), s).single()
        assertTrue(c.closed)
        for ((x, y) in c.points) assertEquals(0.25f, s.distance(0.4f, 0.5f, x, y), 1e-5f)
        // ellipse, additive (flags 0): both radii grow by the border
        val e = MaskOutlines.border(form(MaskType.ELLIPSE, listOf(EllipsePoint(0.5f, 0.5f, 0.2f, 0.1f, 0f, 0.05f, 0))), s).single()
        assertTrue(e.closed)
        assertEquals(0.25f, e.points.maxOf { s.distance(0.5f, 0.5f, it.first, it.second) }, 1e-3f)
        assertEquals(0.15f, e.points.minOf { s.distance(0.5f, 0.5f, it.first, it.second) }, 1e-3f)
        // ellipse, proportional (flags 1, like the desktop default and the fixtures' border 7.0): radii scale by 1 + border
        val prop = MaskOutlines.border(form(MaskType.ELLIPSE, listOf(EllipsePoint(0.5f, 0.5f, 0.2f, 0.1f, 0f, 0.25f, 1))), s).single()
        assertEquals(0.25f, prop.points.maxOf { s.distance(0.5f, 0.5f, it.first, it.second) }, 1e-3f)
        assertEquals(0.125f, prop.points.minOf { s.distance(0.5f, 0.5f, it.first, it.second) }, 1e-3f)
        // the fixture ellipse: border 7.0 proportional stays on the image instead of 7 radii away
        val big = MaskOutlines.border(form(MaskType.ELLIPSE, listOf(EllipsePoint(0.5f, 0.5f, 0.035f, 0.028f, 0f, 7.0364f, 1))), s).single()
        assertEquals(0.035f * 8.0364f, big.points.maxOf { s.distance(0.5f, 0.5f, it.first, it.second) }, 1e-3f)
        // a straight brush stroke: one closed ribbon, its width (borderX) on both sides plus round caps
        val stroke = MaskShapes.strokePoints(0.1f, 0.5f, 0.7f, 0.5f, brush = true)
        val ribbon = MaskOutlines.border(form(MaskType.BRUSH, stroke), MaskSpace.SQUARE).single()
        assertTrue(ribbon.closed)
        assertEquals(0.52f, ribbon.points.maxOf { it.second }, 1e-5f)
        assertEquals(0.48f, ribbon.points.minOf { it.second }, 1e-5f)
        assertEquals(0.72f, ribbon.points.maxOf { it.first }, 1e-3f)
        assertEquals(0.08f, ribbon.points.minOf { it.first }, 1e-3f)
        // a gradient's ramp edges are its dashed border lines (gradient.c _gradient_get_pts_border), one per side
        val g = GradientPoint(0.5f, 0.5f, 0f, 0.1f, 0f, 0f, 1)
        val edges = MaskOutlines.border(form(MaskType.GRADIENT, listOf(g)), MaskSpace.SQUARE)
        assertEquals(2, edges.size)
        val shift = (0.1 * kotlin.math.hypot(1.0, 1.0)).toFloat()
        for ((_, y) in edges[0].points) assertEquals(0.5f + shift, y, 1e-5f)
        for ((_, y) in edges[1].points) assertEquals(0.5f - shift, y, 1e-5f)
    }

    @Test
    fun pathFeatherLiesOutsideWithEachCornersBorder() {
        // a clockwise square (y down): the border goes outside whichever way the corners are listed
        val corners = listOf(0.3f to 0.3f, 0.7f to 0.3f, 0.7f to 0.7f, 0.3f to 0.7f)
        fun square(list: List<Pair<Float, Float>>, borders: List<Float>) = MaskCurves.initPathControls(
            list.mapIndexed { i, (x, y) -> PathPoint(x, y, x, y, x, y, borders[i], borders[i], droidtable.storage.MaskPointState.USER) },
        )
        for (order in listOf(corners, corners.reversed())) {
            val pts = square(order, listOf(0.05f, 0.05f, 0.05f, 0.05f))
            val outline = MaskOutlines.border(form(MaskType.PATH, pts), MaskSpace.SQUARE).single()
            assertTrue(outline.closed)
            // sharp corners: straight edges, offset 0.05 outward
            assertEquals(0.25f, outline.points.minOf { it.second }, 1e-5f)
            assertEquals(0.75f, outline.points.maxOf { it.first }, 1e-5f)
            for ((x, y) in outline.points) assertTrue("($x, $y) inside", x <= 0.3f + 1e-5f || x >= 0.7f - 1e-5f || y <= 0.3f + 1e-5f || y >= 0.7f - 1e-5f)
        }
        // per-corner borders: the top edge eases from corner 0's 0.02 to corner 1's 0.1 (path.c _smoothstep); a sharp
        // corner has no tangent at t = 0, so the segment's first border point is at t = 1/24 (desktop skips it too)
        val pts = square(corners, listOf(0.02f, 0.1f, 0.05f, 0.05f))
        val top = MaskOutlines.border(form(MaskType.PATH, pts), MaskSpace.SQUARE).single().points.take(23)
        assertEquals(0.3f - MaskCurves.smoothstep(0.02f, 0.1f, 1f / 24f), top.first().second, 1e-5f)
        assertEquals(0.3f - MaskCurves.smoothstep(0.02f, 0.1f, 0.5f), top[11].second, 1e-5f)
        // below 3 corners desktop draws no border
        assertTrue(MaskOutlines.border(form(MaskType.PATH, pts.take(2)), MaskSpace.SQUARE).isEmpty())
    }

    // ---- MaskShapes ---------------------------------------------------------------

    @Test
    fun circleFromDragMeasuresTheRadiusInMaskUnits() {
        val s = MaskSpace(iw, ih)
        val pts = MaskShapes.circlePoints(0.3f, 0.4f, 0.5f, 0.4f, s)
        assertEquals(0.3f, pts.single().centerX, 1e-6f)
        assertEquals(0.4f, pts.single().centerY, 1e-6f)
        assertEquals(0.2f * iw / ih, pts.single().radius, 1e-5f)
        assertEquals(0.2f, MaskShapes.circlePoints(0.3f, 0.4f, 0.5f, 0.4f).single().radius, 1e-6f)
    }

    @Test
    fun ellipseFromDragUsesMidpointHalfLengthAndPixelAngle() {
        val s = MaskSpace(iw, ih)
        val (x1, y1) = s.offset(0.4f, 0.4f, 0.2f, 0.2f)
        val e = MaskShapes.ellipsePoints(0.4f, 0.4f, x1, y1, s).single()
        assertEquals((0.4f + x1) / 2, e.centerX, 1e-6f)
        assertEquals(45f, e.rotation, 1e-3f)
        assertEquals(hypot(0.2f, 0.2f) / 2, e.radiusX, 1e-5f)
        assertEquals(e.radiusX * 0.6f, e.radiusY, 1e-6f)
    }

    @Test
    fun gradientFromDragRisesTowardsTheReleasePoint() {
        val s = MaskSpace(iw, ih)
        // drag upwards: rotation 0 (the mask rises upwards)
        assertEquals(0f, MaskShapes.gradientPoints(0.5f, 0.7f, 0.5f, 0.3f, s).single().rotation, 1e-3f)
        // drag to the right: rotation -90
        assertEquals(-90f, MaskShapes.gradientPoints(0.2f, 0.5f, 0.6f, 0.5f, s).single().rotation, 1e-3f)
        val g = MaskShapes.gradientPoints(0.25f, 0.75f, 0.6f, 0.4f, s).single()
        assertEquals(0.25f, g.anchorX, 0f)
        assertEquals(0.75f, g.anchorY, 0f)
        // the handle lies in the drag direction
        val (hx, hy) = MaskOutlines.gradientHandle(g, s, 0.1f)
        assertEquals(s.angle(0.25f, 0.75f, 0.6f, 0.4f), s.angle(0.25f, 0.75f, hx, hy), 1e-2f)
    }

    @Test
    fun strokeFromDragHasStraightControlsAndPositiveBorders() {
        val path = MaskShapes.strokePoints(0.1f, 0.1f, 0.4f, 0.4f, brush = false)
        assertEquals(2, path.size)
        assertTrue(path.all { it.shape == MaskType.PATH })
        val p0 = path[0] as PathPoint
        assertEquals(0.2f, p0.ctrl2X, 1e-6f)
        assertTrue(p0.borderX > 0f && p0.borderY > 0f)
        val brush = MaskShapes.strokePoints(0.1f, 0.1f, 0.4f, 0.4f, brush = true)
        assertTrue(brush.all { it.shape == MaskType.BRUSH && (it as BrushPoint).borderX > 0f && it.borderY > 0f })
    }
}
