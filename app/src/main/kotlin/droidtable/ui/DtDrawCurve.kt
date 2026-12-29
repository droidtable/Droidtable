// SPDX-License-Identifier: GPL-3.0-or-later
package droidtable.ui

import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.sqrt

/**
 * darktable 5.6.2's `dt_draw_curve_t` over [0, 1] x [0, 1] with all three interpolations of common/curve_tools.c —
 * [CUBIC_SPLINE] (`spline_cubic_set`/`spline_cubic_val`, natural boundary, `d3_np_fs`), [CATMULL_ROM]
 * (`catmull_rom_set`/`catmull_rom_val`) and [MONOTONE_HERMITE] (`monotone_hermite_set` with `catmull_rom_val`) —,
 * `CurveDataSample` and gui/draw.h's `dt_draw_curve_calc_value(s)`, plus develop/imageop_math.h's
 * `dt_iop_estimate_exp`/`dt_iop_eval_exp` (the extrapolation rgb curve draws past its last node). The arithmetic follows
 * the C code (float, with the double constants where the C promotes to double), so the samples match desktop's
 * (DtDrawCurveTest holds golden values of the C code compiled verbatim).
 */
object DtDrawCurve {
    const val CUBIC_SPLINE = 0
    const val CATMULL_ROM = 1
    const val MONOTONE_HERMITE = 2

    /** curve_tools.c `curvedata_anchors_max`. */
    const val MAX_ANCHORS = 20

    private const val EPSILON = 2 * java.lang.Float.MIN_NORMAL

    private fun increasing(x: FloatArray): Boolean {
        for (i in 0 until x.size - 1) if (x[i + 1] <= x[i]) return false
        return true
    }

    /** d3_np_fs: solves the tridiagonal system (overwrites [a]); `null` when a diagonal entry is zero. */
    private fun d3NpFs(n: Int, a: FloatArray, b: FloatArray): FloatArray? {
        if (n <= 0 || n > MAX_ANCHORS) return null
        for (i in 0 until n) if (a[1 + i * 3] == 0f) return null
        val x = b.copyOf(n)
        for (i in 1 until n) {
            val xmult = a[2 + (i - 1) * 3] / a[1 + (i - 1) * 3]
            a[1 + i * 3] = a[1 + i * 3] - xmult * a[0 + i * 3]
            x[i] = x[i] - xmult * x[i - 1]
        }
        x[n - 1] = x[n - 1] / a[1 + (n - 1) * 3]
        for (i in n - 2 downTo 0) x[i] = (x[i] - a[0 + (i + 1) * 3] * x[i + 1]) / a[1 + i * 3]
        return x
    }

    /** spline_cubic_set: second derivatives with zero second derivative at both ends (ibcbeg = ibcend = 2). */
    private fun cubicSet(t: FloatArray, y: FloatArray): FloatArray? {
        val n = t.size
        if (n <= 1 || !increasing(t)) return null
        val a = FloatArray(3 * n)
        val b = FloatArray(n)
        b[0] = 0f
        a[1] = 1f
        a[3] = 0f
        for (i in 1 until n - 1) {
            b[i] = (y[i + 1] - y[i]) / (t[i + 1] - t[i]) - (y[i] - y[i - 1]) / (t[i] - t[i - 1])
            a[2 + (i - 1) * 3] = ((t[i] - t[i - 1]) / 6.0).toFloat()
            a[1 + i * 3] = ((t[i + 1] - t[i - 1]) / 3.0).toFloat()
            a[0 + (i + 1) * 3] = ((t[i + 1] - t[i]) / 6.0).toFloat()
        }
        b[n - 1] = 0f
        a[2 + (n - 2) * 3] = 0f
        a[1 + (n - 1) * 3] = 1f
        return d3NpFs(n, a, b)
    }

    /** catmull_rom_set: the tangents. */
    private fun catmullRomSet(x: FloatArray, y: FloatArray): FloatArray? {
        val n = x.size
        if (n <= 1 || !increasing(x)) return null
        val m = FloatArray(n)
        m[0] = (y[1] - y[0]) / (x[1] - x[0])
        for (i in 1 until n - 1) m[i] = (y[i + 1] - y[i - 1]) / (x[i + 1] - x[i - 1])
        m[n - 1] = (y[n - 1] - y[n - 2]) / (x[n - 1] - x[n - 2])
        return m
    }

    /** monotone_hermite_set: tangents limited to keep each segment monotonic (n + 1 entries, like the C code). */
    private fun monotoneHermiteSet(x: FloatArray, y: FloatArray): FloatArray? {
        val n = x.size
        if (n <= 1 || !increasing(x)) return null
        val delta = FloatArray(n)
        val m = FloatArray(n + 1)
        for (i in 0 until n - 1) delta[i] = (y[i + 1] - y[i]) / (x[i + 1] - x[i])
        delta[n - 1] = delta[n - 2]
        m[0] = delta[0]
        m[n - 1] = delta[n - 1]
        for (i in 1 until n - 1) m[i] = (delta[i - 1] + delta[i]) * .5f
        for (i in 0 until n) {
            if (kotlin.math.abs(delta[i]) < EPSILON) {
                m[i] = 0f
                m[i + 1] = 0f
            } else {
                val alpha = m[i] / delta[i]
                val beta = m[i + 1] / delta[i]
                val tau = alpha * alpha + beta * beta
                if (tau > 9f) {
                    m[i] = 3f * alpha * delta[i] / sqrt(tau)
                    m[i + 1] = 3f * beta * delta[i] / sqrt(tau)
                }
            }
        }
        return m
    }

    /** interpolate_set: the spline parameters of [type], or `null` when the knots are not strictly increasing. */
    fun set(type: Int, x: FloatArray, y: FloatArray): FloatArray? = when (type) {
        CUBIC_SPLINE -> cubicSet(x, y)
        CATMULL_ROM -> catmullRomSet(x, y)
        else -> monotoneHermiteSet(x, y)
    }

    /** spline_cubic_val (the C mixes double constants into the float expression; the result is rounded once). */
    private fun cubicVal(t: FloatArray, tval: Float, y: FloatArray, ypp: FloatArray): Float {
        val n = t.size
        var ival = n - 2
        for (i in 0 until n - 1) {
            if (tval < t[i + 1]) {
                ival = i
                break
            }
        }
        val dt = tval - t[ival]
        val h = t[ival + 1] - t[ival]
        val inner = 0.5 * ypp[ival] + dt * ((ypp[ival + 1] - ypp[ival]) / (6.0 * h))
        val yval = y[ival] + dt * (((y[ival + 1] - y[ival]) / h).toDouble() - (ypp[ival + 1] / 6.0 + ypp[ival] / 3.0) * h + dt * inner)
        return yval.toFloat()
    }

    /** catmull_rom_val (the Hermite weights are double expressions stored as float, like the C code). */
    private fun catmullRomVal(x: FloatArray, xval: Float, y: FloatArray, tangents: FloatArray): Float {
        val n = x.size
        var ival = n - 2
        for (i in 0 until n - 2) {
            if (xval < x[i + 1]) {
                ival = i
                break
            }
        }
        val m0 = tangents[ival]
        val m1 = tangents[ival + 1]
        val h = x[ival + 1] - x[ival]
        val dx = (xval - x[ival]) / h
        val dx2 = dx * dx
        val dx3 = dx * dx2
        val h00 = ((2.0 * dx3) - (3.0 * dx2) + 1.0).toFloat()
        val h10 = ((1.0 * dx3) - (2.0 * dx2) + dx).toFloat()
        val h01 = ((-2.0 * dx3) + (3.0 * dx2)).toFloat()
        val h11 = ((1.0 * dx3) - (1.0 * dx2)).toFloat()
        return (h00 * y[ival]) + (h10 * h * m0) + (h01 * y[ival + 1]) + (h11 * h * m1)
    }

    /** interpolate_val: the spline of [type] at [xval] with the parameters [set] returned. */
    fun value(type: Int, x: FloatArray, y: FloatArray, params: FloatArray, xval: Float): Float =
        if (type == CUBIC_SPLINE) cubicVal(x, xval, y, params) else catmullRomVal(x, xval, y, params)

    /** dt_draw_curve_calc_value: the curve at [xval] clamped to [0, 1]; 0 when the knots are not increasing. */
    fun calcValue(type: Int, x: FloatArray, y: FloatArray, xval: Float): Float {
        val params = set(type, x, y) ?: return 0f
        return value(type, x, y, params, xval).coerceIn(0f, 1f)
    }

    /**
     * dt_draw_curve_calc_values(curve, 0, 1, [res], NULL, ys): CurveDataSample at [res] points (0x10000 fixed point,
     * flat before the first and after the last knot) as `sample / 0x10000`. `null` when the knots are not strictly
     * increasing (desktop then keeps its previous samples).
     */
    fun sample(type: Int, x: FloatArray, y: FloatArray, res: Int): FloatArray? {
        val params = set(type, x, y) ?: return null
        val n = x.size
        val outMax = 0xFFFF
        val step = (1.0 / (res - 1).toFloat()).toFloat()
        val firstPointX = (x[0] * (res - 1)).toInt()
        val firstPointY = (y[0] * outMax).toInt()
        val lastPointX = (x[n - 1] * (res - 1)).toInt()
        val lastPointY = (y[n - 1] * outMax).toInt()
        return FloatArray(res) { i ->
            val s = when {
                i < firstPointX -> firstPointY
                i > lastPointX -> lastPointY
                else -> ((value(type, x, y, params, i * step) * outMax) + 0.5).toInt().coerceIn(0, outMax)
            }
            (1f * s) * (1f / 0x10000)
        }
    }

    /** dt_iop_estimate_exp: y = coeff[1] * (x * coeff[0])^coeff[2] through the last point, averaging the exponent. */
    fun estimateExp(x: FloatArray, y: FloatArray): FloatArray {
        val num = x.size
        val x0 = x[num - 1]
        val y0 = y[num - 1]
        var g = 0f
        var cnt = 0
        for (k in 0 until num - 1) {
            val yy = y[k] / y0
            val xx = x[k] / x0
            if (yy > 0f && xx > 0f) {
                g += (ln(y[k] / y0) / ln(x[k] / x0))
                cnt++
            }
        }
        g = if (cnt != 0) g * (1f / cnt) else 1f
        return floatArrayOf(1f / x0, y0, g)
    }

    /** dt_iop_eval_exp. */
    fun evalExp(coeff: FloatArray, x: Float): Float = coeff[1] * (x * coeff[0]).pow(coeff[2])
}
