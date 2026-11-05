// SPDX-License-Identifier: GPL-3.0-or-later
package darkdroid.ui

import kotlin.math.abs
import kotlin.math.atan
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * The geometry of darktable 5.6.2's "rotate and perspective" module (ashift.c), ported with the same
 * float/double arithmetic: the homography, the "automatic cropping" fit (`do_crop` with its Nelder-Mead simplex from
 * ashift_nmsimplex.c), the output size (`modify_roi_out`) and the straightening line (`_calculate_straightening`).
 * Pure JVM logic.
 */
object AshiftGeometry {
    /** ashift.c `DEFAULT_F_LENGTH`: the focal length generic mode always uses. */
    const val DEFAULT_F_LENGTH = 28f

    /** The long edge, in pixels, of the frame the crop fit runs on (desktop uses its preview pipe's size). */
    const val FIT_LONG_EDGE = 1000

    private const val PI_F = Math.PI.toFloat()
    private const val FLT_MAX = Float.MAX_VALUE
    private const val FLT_MIN = 1.17549435e-38f

    /**
     * The params the geometry reads: rotation in degrees, lens shifts, shear, margins cl/cr/ct/cb (0..1) and the lens
     * model `commit_params` derives (generic mode: f 28 mm, no lens dependence, aspect 1; see [lensModel]).
     */
    data class Params(
        val rotation: Float,
        val lensShiftV: Float = 0f,
        val lensShiftH: Float = 0f,
        val shear: Float = 0f,
        val cl: Float = 0f,
        val cr: Float = 1f,
        val ct: Float = 0f,
        val cb: Float = 1f,
        val fLengthKb: Float = DEFAULT_F_LENGTH,
        val orthocorr: Float = 0f,
        val aspect: Float = 1f,
    )

    /** `commit_params`' lens model: (f_length_kb, orthocorr, aspect) for [mode] 0 generic or 1 specific. */
    fun lensModel(mode: Int, fLength: Float, cropFactor: Float, orthocorr: Float, aspect: Float): Triple<Float, Float, Float> =
        if (mode == 0) Triple(DEFAULT_F_LENGTH, 0f, 1f) else Triple(fLength * cropFactor, orthocorr, aspect)

    /** Automatic cropping margins cl/cr/ct/cb; `FULL` is what "off" and a failed fit commit. */
    data class Margins(val cl: Float, val cr: Float, val ct: Float, val cb: Float) {
        companion object {
            val FULL = Margins(0f, 1f, 0f, 1f)
        }
    }

    private fun deg2rad(deg: Float): Float = deg * PI_F / 180f

    private fun rad2deg(rad: Float): Float = rad / PI_F * 180f

    /** darktable's `mat3mul`: row-major 3x3, dst = a * b. */
    private fun mul(a: FloatArray, b: FloatArray): FloatArray {
        val dst = FloatArray(9)
        for (k in 0 until 3) for (i in 0 until 3) {
            var x = 0f
            for (j in 0 until 3) x += a[3 * k + j] * b[3 * j + i]
            dst[3 * k + i] = x
        }
        return dst
    }

    /** darktable's `mat3mulv`. */
    private fun mulv(m: FloatArray, v: FloatArray): FloatArray {
        val dst = FloatArray(3)
        for (k in 0 until 3) {
            var x = 0f
            for (i in 0 until 3) x += m[3 * k + i] * v[i]
            dst[k] = x
        }
        return dst
    }

    /** `vec3prodn`: the cross product, normalised to length 1 (left as is when it is null). */
    private fun cross(a: FloatArray, b: FloatArray): FloatArray {
        val l1 = a[1] * b[2] - a[2] * b[1]
        val l2 = a[2] * b[0] - a[0] * b[2]
        val l3 = a[0] * b[1] - a[1] * b[0]
        val sq = sqrt(l1 * l1 + l2 * l2 + l3 * l3)
        val f = if (sq > 0f) 1f / sq else 1f
        return floatArrayOf(l1 * f, l2 * f, l3 * f)
    }

    private fun isNull(v: FloatArray): Boolean = abs(v[0]) < 1e-10f && abs(v[1]) < 1e-10f && abs(v[2]) < 1e-10f

    /** `_homography`, forward direction: maps input (x, y, 1) of a [width] x [height] image to output coordinates. */
    fun homography(
        angle: Float, shiftV: Float, shiftH: Float, shear: Float, fLengthKb: Float, orthocorr: Float, aspect: Float,
        width: Int, height: Int,
    ): FloatArray {
        val u = width.toFloat()
        val v = height.toFloat()
        val phi = deg2rad(angle)
        val cosi = cos(phi)
        val sini = sin(phi)
        val ascale = sqrt(aspect)

        val horifac = 1f - orthocorr / 100f
        val exppaV = exp(shiftV)
        val fdbV = fLengthKb / (14.4f + (v / u - 1) * 7.2f)
        val radV = fdbV * (exppaV - 1f) / (exppaV + 1f)
        val alphaV = atan(radV).coerceIn(-1.5f, 1.5f)
        val rtV = sin(0.5f * alphaV)
        val rV = maxOf(0.1f, 2f * (horifac - 1f) * rtV * rtV + 1f)

        val vertifac = 1f - orthocorr / 100f
        val exppaH = exp(shiftH)
        val fdbH = fLengthKb / (14.4f + (u / v - 1) * 7.2f)
        val radH = fdbH * (exppaH - 1f) / (exppaH + 1f)
        val alphaH = atan(radH).coerceIn(-1.5f, 1.5f)
        val rtH = sin(0.5f * alphaH)
        val rH = maxOf(0.1f, 2f * (vertifac - 1f) * rtH * rtH + 1f)

        val swap = floatArrayOf(0f, 1f, 0f, 1f, 0f, 0f, 0f, 0f, 1f)
        var m = swap
        m = mul(
            floatArrayOf(
                cosi, -sini, -0.5f * v * cosi + 0.5f * u * sini + 0.5f * v,
                sini, cosi, -0.5f * v * sini - 0.5f * u * cosi + 0.5f * u,
                0f, 0f, 1f,
            ),
            m,
        )
        m = mul(floatArrayOf(1f, shear, 0f, shear, 1f, 0f, 0f, 0f, 1f), m)
        m = mul(
            floatArrayOf(
                exppaV, 0f, 0f,
                0.5f * ((exppaV - 1f) * u) / v, 2f * exppaV / (exppaV + 1f), -0.5f * ((exppaV - 1f) * u) / (exppaV + 1f),
                (exppaV - 1f) / v, 0f, 1f,
            ),
            m,
        )
        m = mul(floatArrayOf(1f, 0f, 0f, 0f, rV, 0.5f * u * (1f - rV), 0f, 0f, 1f), m)
        m = mul(swap, m)
        m = mul(
            floatArrayOf(
                exppaH, 0f, 0f,
                0.5f * ((exppaH - 1f) * v) / u, 2f * exppaH / (exppaH + 1f), -0.5f * ((exppaH - 1f) * v) / (exppaH + 1f),
                (exppaH - 1f) / u, 0f, 1f,
            ),
            m,
        )
        m = mul(floatArrayOf(1f, 0f, 0f, 0f, rH, 0.5f * v * (1f - rH), 0f, 0f, 1f), m)
        m = mul(floatArrayOf(1f * ascale, 0f, 0f, 0f, 1f / ascale, 0f, 0f, 0f, 1f), m)

        var umin = FLT_MAX
        var vmin = FLT_MAX
        var y = 0
        while (y < height) {
            var x = 0
            while (x < width) {
                val po = mulv(m, floatArrayOf(x.toFloat(), y.toFloat(), 1f))
                umin = minOf(umin, po[0] / po[2])
                vmin = minOf(vmin, po[1] / po[2])
                x += width - 1
            }
            y += height - 1
        }
        return mul(floatArrayOf(1f, 0f, -umin, 0f, 1f, -vmin, 0f, 0f, 1f), m)
    }

    /** The forward homography of [p] on a [width] x [height] input. */
    fun homography(p: Params, width: Int, height: Int): FloatArray =
        homography(p.rotation, p.lensShiftV, p.lensShiftH, p.shear, p.fLengthKb, p.orthocorr, p.aspect, width, height)

    /** `_isneutral`: the module leaves the image unchanged. */
    fun isNeutral(p: Params): Boolean {
        val eps = 1e-4f
        return abs(p.rotation) < eps && abs(p.lensShiftV) < eps && abs(p.lensShiftH) < eps && abs(p.shear) < eps &&
            abs(p.cl) < eps && abs(p.cr - 1f) < eps && abs(p.ct) < eps && abs(p.cb - 1f) < eps
    }

    /**
     * `modify_roi_out` at scale 1: the output size of a [width] x [height] input; the input size when the params are
     * neutral or the module bypasses itself (an output under 4 px).
     */
    fun outputSize(p: Params, width: Int, height: Int): Pair<Int, Int> {
        if (isNeutral(p)) return width to height
        val h = homography(p, width, height)
        var xm = FLT_MAX
        var xM = -FLT_MAX
        var ym = FLT_MAX
        var yM = -FLT_MAX
        var y = 0
        while (y < height) {
            var x = 0
            while (x < width) {
                val po = mulv(h, floatArrayOf(x.toFloat(), y.toFloat(), 1f))
                val px = po[0] / po[2]
                val py = po[1] / po[2]
                xm = minOf(xm, px)
                xM = maxOf(xM, px)
                ym = minOf(ym, py)
                yM = maxOf(yM, py)
                x += width - 1
            }
            y += height - 1
        }
        val w = floor((xM - xm + 1f) * (p.cr - p.cl)).toInt()
        val ht = floor((yM - ym + 1f) * (p.cb - p.ct)).toInt()
        return if (w < 4 || ht < 4) width to height else w to ht
    }

    /** The fit frame for an input of [inputAspect] (width / height): [FIT_LONG_EDGE] on the long side. */
    fun fitFrame(inputAspect: Double): Pair<Int, Int> =
        if (inputAspect >= 1) FIT_LONG_EDGE to maxOf(4, Math.round(FIT_LONG_EDGE / inputAspect).toInt())
        else maxOf(4, Math.round(FIT_LONG_EDGE * inputAspect).toInt()) to FIT_LONG_EDGE

    private const val ASPECT_EDGE = 100000

    /**
     * Width / height of the module's output for an input of [inputAspect], without `modify_roi_out`'s rounding to whole
     * pixels (the preview's size depends on its scale).
     */
    fun outputAspect(p: Params, inputAspect: Double): Double {
        if (isNeutral(p)) return inputAspect
        val height = Math.round(ASPECT_EDGE / inputAspect).toInt().coerceAtLeast(4)
        return exactOutputAspect(p, homography(p, ASPECT_EDGE, height), ASPECT_EDGE, height)
    }

    /**
     * The input aspect whose output has [outputAspect] (what a preview shows), found by bisection; `null` when no
     * aspect in 1:50..50:1 fits (for example a rotation of exactly 45 degrees, whose output is square for any input).
     */
    fun inputAspect(p: Params, outputAspect: Double): Double? {
        if (isNeutral(p)) return outputAspect
        fun f(k: Double): Double = outputAspect(p, k) - outputAspect
        var lo = Math.log(1.0 / 50)
        var hi = Math.log(50.0)
        var flo = f(Math.exp(lo))
        val fhi = f(Math.exp(hi))
        // near 45 degrees every input gives an almost square output, so the answer would be float noise
        if (kotlin.math.abs(fhi - flo) < 1e-3 * outputAspect) return null
        if ((flo > 0) == (fhi > 0) || flo == 0.0 || fhi == 0.0) return null
        repeat(60) {
            val mid = 0.5 * (lo + hi)
            val fm = f(Math.exp(mid))
            if ((fm > 0) == (flo > 0)) {
                lo = mid
                flo = fm
            } else {
                hi = mid
            }
        }
        return Math.exp(0.5 * (lo + hi))
    }

    /** The output aspect without rounding to whole pixels, for [inputAspect]'s search. */
    private fun exactOutputAspect(p: Params, h: FloatArray, width: Int, height: Int): Double {
        var xm = Double.MAX_VALUE
        var xM = -Double.MAX_VALUE
        var ym = Double.MAX_VALUE
        var yM = -Double.MAX_VALUE
        for (y in listOf(0, height - 1)) for (x in listOf(0, width - 1)) {
            val po = mulv(h, floatArrayOf(x.toFloat(), y.toFloat(), 1f))
            val px = po[0].toDouble() / po[2]
            val py = po[1].toDouble() / po[2]
            xm = minOf(xm, px)
            xM = maxOf(xM, px)
            ym = minOf(ym, py)
            yM = maxOf(yM, py)
        }
        return ((xM - xm + 1) * (p.cr - p.cl)) / ((yM - ym + 1) * (p.cb - p.ct))
    }

    private class CropFit(val width: Int, val height: Int, val homograph: FloatArray) {
        val edges = Array(4) { FloatArray(3) }
        var x = Float.NaN
        var y = Float.NaN
        var alpha = Float.NaN
    }

    /** `crop_constraint`. */
    private fun cropConstraint(params: DoubleArray, pcount: Int) {
        if (pcount > 0) params[0] = abs(params[0])
        if (pcount > 1) params[1] = abs(params[1])
        if (pcount > 2) params[2] = abs(params[2])
        if (pcount > 0 && params[0] > 1.0) params[0] = 1.0 - params[0]
        if (pcount > 1 && params[1] > 1.0) params[1] = 1.0 - params[1]
        if (pcount > 2 && params[2] > 0.5 * Math.PI) params[2] = 0.5 * Math.PI - params[2]
    }

    /** `crop_fitness`: minus the area of the largest rectangle with the given centre and aspect angle. */
    private fun cropFitness(params: DoubleArray, fit: CropFit): Double {
        val wd = fit.width.toFloat()
        val ht = fit.height.toFloat()
        val x = if (fit.x.isNaN()) params[0].toFloat() else fit.x
        val y = if (fit.y.isNaN()) params[1].toFloat() else fit.y
        val alpha = if (fit.alpha.isNaN()) params[2].toFloat() else fit.alpha
        val p = mulv(fit.homograph, floatArrayOf(x * wd, y * ht, 1f))
        p[0] /= p[2]
        p[1] /= p[2]
        p[2] = 1f
        val pa0 = floatArrayOf(p[0] + 10f * cos(alpha), p[1] + 10f * sin(alpha), 1f)
        val pa1 = floatArrayOf(p[0] + 10f * cos(alpha), p[1] - 10f * sin(alpha), 1f)
        val d = arrayOf(cross(p, pa0), cross(p, pa1))
        var d2min = FLT_MAX
        for (k in 0 until 4) {
            for (l in 0 until 2) {
                val i = cross(fit.edges[k], d[l])
                if (isNull(i)) {
                    d2min = 0f
                    break
                }
                if (i[2] == 0f) continue
                i[0] /= i[2]
                i[1] /= i[2]
                val d2 = (p[0] - i[0]) * (p[0] - i[0]) + (p[1] - i[1]) * (p[1] - i[1])
                d2min = minOf(d2min, d2)
            }
        }
        val a = 2f * d2min * sin(2f * alpha)
        return (-a).toDouble()
    }

    /** ashift_nmsimplex.c `simplex` (Nelder-Mead with constraints); returns the iterations used. */
    private fun simplex(
        objfunc: (DoubleArray) -> Double, start: DoubleArray, n: Int, epsilon: Double, scale: Double, maxiter: Int,
        constrain: (DoubleArray, Int) -> Unit,
    ): Int {
        val alpha = 1.0
        val beta = 0.5
        val gamma = 2.0
        val v = Array(n + 1) { DoubleArray(n) }
        val f = DoubleArray(n + 1)
        val vr = DoubleArray(n)
        val ve = DoubleArray(n)
        val vc = DoubleArray(n)
        val vm = DoubleArray(n)

        val pn = scale * (sqrt((n + 1).toDouble()) - 1 + n) / (n * sqrt(2.0))
        val qn = scale * (sqrt((n + 1).toDouble()) - 1) / (n * sqrt(2.0))
        for (i in 0 until n) v[0][i] = start[i]
        for (i in 1..n) for (j in 0 until n) v[i][j] = (if (i - 1 == j) pn else qn) + start[j]
        // The original constrains only the vertex its loop variable last pointed at (j == n).
        constrain(v[n], n)
        for (j in 0..n) f[j] = objfunc(v[j])

        var itr = 1
        while (itr <= maxiter) {
            var vg = 0
            for (j in 0..n) if (f[j] > f[vg]) vg = j
            var vs = 0
            for (j in 0..n) if (f[j] < f[vs]) vs = j
            var vh = vs
            for (j in 0..n) if (f[j] > f[vh] && f[j] < f[vg]) vh = j

            for (j in 0 until n) {
                var cent = 0.0
                for (m in 0..n) if (m != vg) cent += v[m][j]
                vm[j] = cent / n
            }

            for (j in 0 until n) vr[j] = vm[j] + alpha * (vm[j] - v[vg][j])
            constrain(vr, n)
            val fr = objfunc(vr)

            if (fr < f[vh] && fr >= f[vs]) {
                for (j in 0 until n) v[vg][j] = vr[j]
                f[vg] = fr
            }

            if (fr < f[vs]) {
                for (j in 0 until n) ve[j] = vm[j] + gamma * (vr[j] - vm[j])
                constrain(ve, n)
                val fe = objfunc(ve)
                if (fe < fr) {
                    for (j in 0 until n) v[vg][j] = ve[j]
                    f[vg] = fe
                } else {
                    for (j in 0 until n) v[vg][j] = vr[j]
                    f[vg] = fr
                }
            }

            if (fr >= f[vh]) {
                if (fr < f[vg] && fr >= f[vh]) {
                    for (j in 0 until n) vc[j] = vm[j] + beta * (vr[j] - vm[j])
                } else {
                    for (j in 0 until n) vc[j] = vm[j] - beta * (vm[j] - v[vg][j])
                }
                constrain(vc, n)
                val fc = objfunc(vc)
                if (fc < f[vg]) {
                    for (j in 0 until n) v[vg][j] = vc[j]
                    f[vg] = fc
                } else {
                    for (row in 0..n) {
                        if (row != vs) for (j in 0 until n) v[row][j] = v[vs][j] + (v[row][j] - v[vs][j]) / 2.0
                    }
                    constrain(v[vg], n)
                    f[vg] = objfunc(v[vg])
                    constrain(v[vh], n)
                    f[vh] = objfunc(v[vh])
                }
            }

            var fsum = 0.0
            for (j in 0..n) fsum += f[j]
            val favg = fsum / (n + 1)
            var s = 0.0
            for (j in 0..n) s += (f[j] - favg).pow(2.0) / n
            s = sqrt(s)
            if (s < epsilon) break
            itr++
        }

        var vs = 0
        for (j in 0..n) if (f[j] < f[vs]) vs = j
        for (j in 0 until n) start[j] = v[vs][j]
        return itr
    }

    /**
     * `do_crop` on a [width] x [height] input (ashift's input, before orientation): the margins of automatic cropping
     * mode [cropMode] (0 off, 1 largest area, 2 original format). `null` when the fit fails; desktop then commits
     * [Margins.FULL], sets the mode to off and shows "automatic cropping failed".
     */
    fun autoCrop(p: Params, cropMode: Int, width: Int, height: Int): Margins? {
        if (cropMode == 0) return Margins.FULL
        val fit = CropFit(width, height, homography(p, width, height))
        val wd = fit.width.toFloat()
        val ht = fit.height.toFloat()
        val vc = arrayOf(
            floatArrayOf(0f, 0f, 1f), floatArrayOf(0f, ht, 1f), floatArrayOf(wd, ht, 1f), floatArrayOf(wd, 0f, 1f),
        )
        val v = Array(4) { mulv(fit.homograph, vc[it]) }
        var xmin = FLT_MAX
        var ymin = FLT_MAX
        var xmax = FLT_MIN
        var ymax = FLT_MIN
        for (n in 0 until 4) {
            v[n][0] /= v[n][2]
            v[n][1] /= v[n][2]
            v[n][2] = 1f
            xmin = minOf(xmin, v[n][0])
            xmax = maxOf(xmax, v[n][0])
            ymin = minOf(ymin, v[n][1])
            ymax = maxOf(ymax, v[n][1])
        }
        val owd = xmax - xmin
        val oht = ymax - ymin
        for (n in 0 until 4) {
            val e = cross(v[n], v[(n + 1) % 4])
            e.copyInto(fit.edges[n])
        }

        val params = DoubleArray(3)
        val pcount: Int
        params[0] = 0.5
        params[1] = 0.5
        if (cropMode == 1) {
            params[2] = atan2(fit.height.toFloat(), fit.width.toFloat()).toDouble()
            pcount = 3
        } else {
            fit.alpha = atan2(fit.height.toFloat(), fit.width.toFloat())
            pcount = 2
        }

        val iter = simplex({ cropFitness(it, fit) }, params, pcount, 100.0, 0.5, 100, ::cropConstraint)
        if (iter >= 100) return null

        if (fit.x.isNaN()) fit.x = params[0].toFloat()
        if (fit.y.isNaN()) fit.y = params[1].toFloat()
        if (fit.alpha.isNaN()) fit.alpha = params[2].toFloat()

        val a = abs(cropFitness(params, fit)).toFloat()
        if (a == 0f) return null
        val d = sqrt(a / (2f * sin(2f * fit.alpha)))
        val pt = mulv(fit.homograph, floatArrayOf(fit.x * wd, fit.y * ht, 1f))
        pt[0] /= pt[2]
        pt[1] /= pt[2]
        val m = Margins(
            ((pt[0] - d * cos(fit.alpha)) / owd).coerceIn(0f, 1f),
            ((pt[0] + d * cos(fit.alpha)) / owd).coerceIn(0f, 1f),
            ((pt[1] - d * sin(fit.alpha)) / oht).coerceIn(0f, 1f),
            ((pt[1] + d * sin(fit.alpha)) / oht).coerceIn(0f, 1f),
        )
        if (m.cr - m.cl <= 0f || m.cb - m.ct <= 0f) return null
        return m
    }

    /**
     * `_calculate_straightening`: the rotation change, in degrees, that makes a line along ([dx], [dy]) (in the
     * module's own coordinates, before orientation) horizontal or vertical, whichever is closer. Desktop subtracts it
     * from the current rotation. `null` for a zero-length line.
     */
    fun straightening(dx: Float, dy: Float): Float? {
        if (dx == 0f && dy == 0f) return null
        var x = dx
        var y = dy
        if (x < 0) {
            x = -x
            y = -y
        }
        val angle = atan2(y, x)
        if (!(angle >= -PI_F / 2 && angle <= PI_F / 2)) return null
        val close = when {
            angle > PI_F / 4 -> PI_F / 2 - angle
            angle < -PI_F / 4 -> -PI_F / 2 - angle
            else -> -angle
        }
        var a = rad2deg(close)
        if (a < -180f) a += 360f
        if (a > 180f) a -= 360f
        return a
    }
}
