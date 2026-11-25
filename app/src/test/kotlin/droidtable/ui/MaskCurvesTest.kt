// SPDX-License-Identifier: GPL-3.0-or-later
package droidtable.ui

import droidtable.settings.BrushPressure
import droidtable.settings.BrushSmoothing
import droidtable.storage.BrushPoint
import droidtable.storage.MaskPointState
import droidtable.storage.PathPoint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Golden values from darktable 5.6.2's `path.c` (`_path_init_ctrl_points`, `_path_is_clockwise`,
 * `_get_ctrl_angle`/`_get_ctrl_scale`, `_update_bezier_ctrl_points`) and `brush.c` (`_brush_ramer_douglas_peucker`,
 * `_brush_init_ctrl_points`), extracted verbatim from droidtable-build\source and compiled with the msys64 ucrt64 gcc
 * + glib (Roadmap_mask.md M3b.1).
 */
class MaskCurvesTest {
    private val tol = 2e-6f

    private val cornersA = listOf(0.20f to 0.30f, 0.55f to 0.15f, 0.80f to 0.40f, 0.65f to 0.80f, 0.25f to 0.70f)

    private fun path(corners: List<Pair<Float, Float>>, sharp: Int = -1) = corners.mapIndexed { i, (x, y) ->
        if (i == sharp) PathPoint(x, y, x, y, x, y, 0.05f, 0.05f, MaskPointState.USER)
        else PathPoint(x, y, -1f, -1f, -1f, -1f, 0.05f, 0.05f, MaskPointState.NORMAL)
    }

    private fun assertPath(expected: FloatArray, actual: List<PathPoint>) {
        assertEquals(expected.size / 6, actual.size)
        actual.forEachIndexed { i, p ->
            val got = floatArrayOf(p.cornerX, p.cornerY, p.ctrl1X, p.ctrl1Y, p.ctrl2X, p.ctrl2Y)
            for (k in 0 until 6) assertEquals("point $i value $k", expected[i * 6 + k], got[k], tol)
        }
    }

    private fun assertBrush(expected: FloatArray, actual: List<BrushPoint>) {
        assertEquals(expected.size / 9, actual.size)
        actual.forEachIndexed { i, p ->
            val got = floatArrayOf(p.cornerX, p.cornerY, p.ctrl1X, p.ctrl1Y, p.ctrl2X, p.ctrl2Y, p.borderX, p.hardness, p.density)
            for (k in 0 until 9) assertEquals("node $i value $k", expected[i * 9 + k], got[k], tol)
        }
    }

    @Test
    fun pathControlsAreDarktablesCatmullRom() {
        val a = MaskCurves.initPathControls(path(cornersA))
        assertPath(floatArrayOf(
            0.200000003f, 0.300000012f, 0.150000006f, 0.391666651f, 0.25f, 0.208333358f,
            0.550000012f, 0.150000006f, 0.450000048f, 0.13333334f, 0.650000036f, 0.166666672f,
            0.800000012f, 0.400000006f, 0.783333361f, 0.291666716f, 0.816666663f, 0.508333325f,
            0.649999976f, 0.800000012f, 0.741666615f, 0.75000006f, 0.558333337f, 0.849999964f,
            0.25f, 0.699999988f, 0.325000018f, 0.783333302f, 0.175000012f, 0.616666615f,
        ), a)
        assertTrue(MaskCurves.isClockwise(a))
        assertFalse(MaskCurves.isClockwise(a.reversed()))
        // a corner drag: the corner moves with its controls, then the controls are initialised again
        val moved = a.toMutableList()
        val m = moved[1]
        moved[1] = m.copy(
            cornerX = m.cornerX + 0.05f, cornerY = m.cornerY + -0.05f,
            ctrl1X = m.ctrl1X + 0.05f, ctrl1Y = m.ctrl1Y + -0.05f, ctrl2X = m.ctrl2X + 0.05f, ctrl2Y = m.ctrl2Y + -0.05f,
        )
        assertPath(floatArrayOf(
            0.200000003f, 0.300000012f, 0.141666666f, 0.400000006f, 0.258333355f, 0.200000033f,
            0.600000024f, 0.100000009f, 0.50000006f, 0.0833333358f, 0.700000048f, 0.116666675f,
            0.800000012f, 0.400000006f, 0.791666687f, 0.283333331f, 0.808333397f, 0.51666671f,
            0.649999976f, 0.800000012f, 0.741666615f, 0.75000006f, 0.558333337f, 0.849999964f,
            0.25f, 0.699999988f, 0.325000018f, 0.783333302f, 0.175000012f, 0.616666615f,
        ), MaskCurves.initPathControls(moved))
    }

    @Test
    fun aSharpCornerKeepsItsControlsOnTheCorner() {
        assertPath(floatArrayOf(
            0.200000003f, 0.300000012f, 0.150000006f, 0.391666651f, 0.25f, 0.208333358f,
            0.550000012f, 0.150000006f, 0.450000048f, 0.13333334f, 0.650000036f, 0.166666672f,
            0.800000012f, 0.400000006f, 0.800000012f, 0.400000006f, 0.800000012f, 0.400000006f,
            0.649999976f, 0.800000012f, 0.741666615f, 0.75000006f, 0.558333337f, 0.849999964f,
            0.25f, 0.699999988f, 0.325000018f, 0.783333302f, 0.175000012f, 0.616666615f,
        ), MaskCurves.initPathControls(path(cornersA, sharp = 2)))
        assertPath(floatArrayOf(
            0.300000012f, 0.300000012f, 0.299999982f, 0.300000012f, 0.300000042f, 0.300000012f,
            0.699999988f, 0.600000024f, 0.699999988f, 0.600000024f, 0.699999988f, 0.600000024f,
        ), MaskCurves.initPathControls(path(listOf(0.3f to 0.3f, 0.7f to 0.6f))))
    }

    @Test
    fun theHostProofPathIsTheAppsPath() {
        // tools/Test-HostMaskGeometry.ps1's 6-corner path (corner 3 sharp, borders 0.003/0.006) is this output
        val corners = listOf(0.25f to 0.30f, 0.45f to 0.22f, 0.62f to 0.35f, 0.60f to 0.60f, 0.40f to 0.68f, 0.22f to 0.50f)
        val pts = MaskCurves.initPathControls(corners.mapIndexed { i, (x, y) ->
            val b = if (i % 2 == 1) 0.006f else 0.003f
            if (i == 3) PathPoint(x, y, x, y, x, y, b, b, MaskPointState.USER)
            else PathPoint(x, y, -1f, -1f, -1f, -1f, b, b, MaskPointState.NORMAL)
        })
        assertPath(floatArrayOf(
            0.25f, 0.300000012f, 0.211666659f, 0.346666694f, 0.288333327f, 0.25333336f,
            0.449999988f, 0.219999999f, 0.388333321f, 0.211666644f, 0.511666596f, 0.228333339f,
            0.620000005f, 0.349999994f, 0.595000029f, 0.286666662f, 0.644999981f, 0.413333327f,
            0.600000024f, 0.600000024f, 0.600000024f, 0.600000024f, 0.600000024f, 0.600000024f,
            0.400000006f, 0.680000007f, 0.463333338f, 0.696666658f, 0.336666673f, 0.663333356f,
            0.219999999f, 0.5f, 0.24499999f, 0.563333333f, 0.194999993f, 0.436666638f,
        ), pts)
    }

    @Test
    fun handleModesFollowDesktop() {
        val aspect = 1.5f
        val p = PathPoint(0.5f, 0.5f, 0.4f, 0.45f, 0.62f, 0.56f, 0.05f, 0.05f, MaskPointState.USER)
        val angle = MaskCurves.ctrlAngle(p, aspect)
        val scale = MaskCurves.ctrlScale(p, aspect)
        assertEquals(3.1415925f, angle, tol)
        assertEquals(0.833333254f, scale, tol)
        fun check(q: PathPoint, vararg e: Float) {
            assertEquals(e[0], q.ctrl1X, tol); assertEquals(e[1], q.ctrl1Y, tol)
            assertEquals(e[2], q.ctrl2X, tol); assertEquals(e[3], q.ctrl2Y, tol)
        }
        check(MaskCurves.moveHandle(p, 1, 0.42f, 0.38f, MaskCurves.HandleMode.LINKED, angle, scale, aspect), 0.419999987f, 0.379999995f, 0.596000016f, 0.643999994f)
        check(MaskCurves.moveHandle(p, 1, 0.42f, 0.38f, MaskCurves.HandleMode.SINGLE, angle, scale, aspect), 0.419999987f, 0.379999995f, 0.620000005f, 0.560000002f)
        check(MaskCurves.moveHandle(p, 1, 0.42f, 0.38f, MaskCurves.HandleMode.SYMMETRIC, angle, scale, aspect), 0.419999987f, 0.379999995f, 0.580000043f, 0.620000005f)
        check(MaskCurves.moveHandle(p, 2, 0.6f, 0.65f, MaskCurves.HandleMode.LINKED, angle, scale, aspect), 0.416666657f, 0.37500003f, 0.600000024f, 0.649999976f)
    }

    /** An L-shaped stroke with 41 samples, a little noise on the position and the border. */
    private val samples = (0 until 41).map { i ->
        val x = if (i <= 20) 0.1f + i * 0.01f else 0.3f + 0.001f * ((i * 3) % 5)
        val y = if (i <= 20) 0.5f + 0.001f * ((i * 3) % 5) else 0.5f + 0.01f * (i - 20)
        MaskCurves.Sample(x, y, 0.05f + 0.001f * (i % 3), 0.66f, 1.0f, 1.0f)
    }

    @Test
    fun brushStrokesAreSimplifiedLikeDesktop() {
        val medium = MaskCurves.simplify(samples, MaskCurves.epsilon2(BrushSmoothing.MEDIUM, 0.05f))
        assertBrush(floatArrayOf(
            0.100000001f, 0.5f, -1f, -1f, -1f, -1f, 0.0500000007f, 0.660000026f, 1f,
            0.299999982f, 0.5f, -1f, -1f, -1f, -1f, 0.0520000011f, 0.660000026f, 1f,
            0.300000012f, 0.699999988f, -1f, -1f, -1f, -1f, 0.050999999f, 0.660000026f, 1f,
        ), medium)
        assertBrush(floatArrayOf(
            0.100000001f, 0.5f, 0.0333333462f, 0.5f, 0.166666672f, 0.5f, 0.0500000007f, 0.660000026f, 1f,
            0.299999982f, 0.5f, 0.266666651f, 0.466666669f, 0.333333343f, 0.533333361f, 0.0520000011f, 0.660000026f, 1f,
            0.300000012f, 0.699999988f, 0.300000012f, 0.633333266f, 0.300000042f, 0.766666651f, 0.050999999f, 0.660000026f, 1f,
        ), MaskCurves.initBrushControls(medium))
        assertEquals(3, MaskCurves.simplify(samples, MaskCurves.epsilon2(BrushSmoothing.HIGH, 0.05f)).size)
        val low = MaskCurves.simplify(samples, MaskCurves.epsilon2(BrushSmoothing.LOW, 0.05f))
        assertEquals(23, low.size)
        assertEquals(0.120000005f, low[1].cornerX, tol)
        assertEquals(0.500999987f, low[1].cornerY, tol)
        assertEquals(0.0520000011f, low[1].borderX, tol)
        // the initialised low-smoothing stroke (golden: node 21 of 23)
        val init = MaskCurves.initBrushControls(low)
        assertEquals(0.30400002f, init[21].cornerX, tol)
        assertEquals(0.304500014f, init[21].ctrl1X, tol)
        assertEquals(0.673333347f, init[21].ctrl1Y, tol)
        assertEquals(0.686666667f, init[21].ctrl2Y, tol)
        assertEquals(0.298666686f, init[22].ctrl2X, tol)
    }

    @Test
    fun aTwoNodeStrokeMirrorsItsEnds() {
        val two = listOf(MaskCurves.Sample(0.2f, 0.2f, 0.05f, 0.66f, 1f, 1f), MaskCurves.Sample(0.6f, 0.3f, 0.05f, 0.66f, 1f, 1f))
        assertBrush(floatArrayOf(
            0.200000003f, 0.200000003f, 0.0666666627f, 0.166666672f, 0.333333343f, 0.233333349f, 0.0500000007f, 0.660000026f, 1f,
            0.600000024f, 0.300000012f, 0.466666698f, 0.266666651f, 0.733333349f, 0.333333343f, 0.0500000007f, 0.660000026f, 1f,
        ), MaskCurves.initBrushControls(MaskCurves.simplify(two, 0.0001f)))
    }

    @Test
    fun pressureFoldsIntoThePayloadLikeDesktop() {
        val s = MaskCurves.Sample(0.1f, 0.1f, 0.05f, 0.66f, 1f, 0.5f)
        assertEquals(0.025f, MaskCurves.applyPressure(s, BrushPressure.BRUSHSIZE_REL).border, 1e-7f)
        assertEquals(0.5f, MaskCurves.applyPressure(s, BrushPressure.HARDNESS_ABS).hardness, 0f)
        assertEquals(0.33f, MaskCurves.applyPressure(s, BrushPressure.HARDNESS_REL).hardness, 1e-7f)
        assertEquals(0.5f, MaskCurves.applyPressure(s, BrushPressure.OPACITY_ABS).density, 0f)
        assertEquals(0.5f, MaskCurves.applyPressure(s, BrushPressure.OPACITY_REL).density, 0f)
        val off = MaskCurves.applyPressure(s, BrushPressure.OFF)
        assertEquals(s.copy(pressure = 1f), off)
        // the floors: desktop never lets pressure drop hardness/opacity/size to zero
        val zero = s.copy(pressure = 0f)
        assertEquals(MaskCurves.HARDNESS_MIN, MaskCurves.applyPressure(zero, BrushPressure.HARDNESS_ABS).hardness, 0f)
        assertEquals(0.05f, MaskCurves.applyPressure(zero, BrushPressure.OPACITY_ABS).density, 0f)
        assertEquals(MaskCurves.BORDER_MIN, MaskCurves.applyPressure(zero, BrushPressure.BRUSHSIZE_REL).border, 0f)
    }

    @Test
    fun aTapPaintsADot() {
        val dot = MaskCurves.strokeFromSamples(
            listOf(MaskCurves.Sample(0.4f, 0.4f, 0.05f, 0.66f, 1f, 1f)),
            BrushPressure.OFF, BrushSmoothing.MEDIUM, 0.05f, 1e-3f,
        )
        assertEquals(2, dot.size)
        assertEquals(0.4f, dot[0].cornerX, 0f)
        assertEquals(0.40001f, dot[1].cornerX, 1e-7f)
        assertEquals(0.39999f, dot[1].cornerY, 1e-7f)
        assertTrue(dot.all { it.state == MaskPointState.NORMAL && it.ctrl1X != -1f })
    }
}
