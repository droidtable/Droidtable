// SPDX-License-Identifier: GPL-3.0-or-later
package droidtable.ui

import kotlin.math.atanh
import kotlin.math.sqrt
import kotlin.math.tanh

/**
 * The automatic perspective fit of darktable 5.6.2's "rotate and perspective" module (ashift.c `nmsfit` with
 * `model_fitness`): a Nelder-Mead simplex that turns the selected structure lines vertical and horizontal by changing
 * rotation, the lens shifts and shear. Pure JVM logic.
 */
object AshiftFit {
    // dt_iop_ashift_fitaxis_t
    const val ROTATION = 1
    const val LENS_VERT = 2
    const val LENS_HOR = 4
    const val SHEAR = 8
    const val LINES_VERT = 16
    const val LINES_HOR = 32
    const val LENS_BOTH = LENS_VERT or LENS_HOR
    const val LINES_BOTH = LINES_VERT or LINES_HOR
    const val VERTICALLY = ROTATION or LENS_VERT or LINES_VERT
    const val HORIZONTALLY = ROTATION or LENS_HOR or LINES_HOR
    const val BOTH = ROTATION or LENS_VERT or LENS_HOR or LINES_VERT or LINES_HOR
    const val VERTICALLY_NO_ROTATION = LENS_VERT or LINES_VERT
    const val HORIZONTALLY_NO_ROTATION = LENS_HOR or LINES_HOR
    const val BOTH_NO_ROTATION = LENS_VERT or LENS_HOR or LINES_VERT or LINES_HOR
    const val BOTH_SHEAR = BOTH or SHEAR
    const val ROTATION_VERTICAL_LINES = ROTATION or LINES_VERT
    const val ROTATION_HORIZONTAL_LINES = ROTATION or LINES_HOR
    const val ROTATION_BOTH_LINES = ROTATION or LINES_VERT or LINES_HOR
    private const val FLIP = LENS_VERT or LENS_HOR or LINES_VERT or LINES_HOR

    /** ashift.c `MINIMUM_FITLINES`: lines needed in each direction the fit uses. */
    const val MINIMUM_FITLINES = 2

    // the fit ranges desktop's reload_defaults sets (the parameters' hard ranges)
    private const val ROTATION_RANGE = 180.0
    private const val LENSSHIFT_RANGE = 2.0
    private const val SHEAR_RANGE = 0.5
    private const val NMS_EPSILON = 1e-3
    private const val NMS_SCALE = 1.0
    private const val NMS_ITERATIONS = 400

    /** `dt_iop_ashift_nmsresult_t`. */
    sealed class Result {
        data class Success(val rotation: Float, val lensShiftV: Float, val lensShiftH: Float, val shear: Float) : Result()
        object NotEnoughLines : Result()
        object DidNotConverge : Result()
        object Insane : Result()
    }

    /** Selected vertical and horizontal lines (`_update_lines_count`). */
    fun counts(lines: List<AshiftLine>): Pair<Int, Int> =
        lines.count { it.type and AshiftLine.MASK == AshiftLine.VERTICAL_SELECTED } to
            lines.count { it.type and AshiftLine.MASK == AshiftLine.HORIZONTAL_SELECTED }

    private fun logit(x: Double, min: Double, max: Double): Double {
        val eps = 1.0e-6
        val p = ((x - min) / (max - min)).coerceIn(eps, 1.0 - eps)
        return 2.0 * atanh(2.0 * p - 1.0)
    }

    private fun ilogit(l: Double, min: Double, max: Double): Double {
        val p = 0.5 * (1.0 + tanh(0.5 * l))
        return p * (max - min) + min
    }

    private class Fit(
        val lines: List<AshiftLine>,
        val width: Int,
        val height: Int,
        val p: AshiftGeometry.Params,
        var rotation: Float,
        var lensShiftV: Float,
        var lensShiftH: Float,
        var shear: Float,
        var linetype: Int,
        var linemask: Int,
        var count: Int = 0,
    )

    /** `vec3lnorm`: scales a line so that x^2 + y^2 = 1. */
    private fun lnorm(v: FloatArray) {
        val sq = sqrt(v[0] * v[0] + v[1] * v[1])
        val f = if (sq > 0f) 1f / sq else 1f
        v[0] *= f
        v[1] *= f
        v[2] *= f
    }

    /** `model_fitness`: the weighted deviation of the selected lines from vertical/horizontal after the homography. */
    private fun fitness(params: DoubleArray, fit: Fit): Double {
        var pcount = 0
        var rotation = fit.rotation
        var lensShiftV = fit.lensShiftV
        var lensShiftH = fit.lensShiftH
        var shear = fit.shear
        if (rotation.isNaN()) rotation = ilogit(params[pcount++], -ROTATION_RANGE, ROTATION_RANGE).toFloat()
        if (lensShiftV.isNaN()) lensShiftV = ilogit(params[pcount++], -LENSSHIFT_RANGE, LENSSHIFT_RANGE).toFloat()
        if (lensShiftH.isNaN()) lensShiftH = ilogit(params[pcount++], -LENSSHIFT_RANGE, LENSSHIFT_RANGE).toFloat()
        if (shear.isNaN()) shear = ilogit(params[pcount++], -SHEAR_RANGE, SHEAR_RANGE).toFloat()
        check(pcount == fit.count)

        val h = AshiftGeometry.homography(
            rotation, lensShiftV, lensShiftH, shear, fit.p.fLengthKb, fit.p.orthocorr, fit.p.aspect, fit.width, fit.height,
        )
        var sumsqV = 0.0
        var sumsqH = 0.0
        var weightV = 0.0
        var weightH = 0.0
        var countV = 0
        var countH = 0
        var count = 0
        for (line in fit.lines) {
            if (line.type and fit.linemask != fit.linetype) continue
            val vertical = line.type and AshiftLine.DIRVERT != 0
            val p1 = AshiftGeometry.mulv(h, floatArrayOf(line.x1, line.y1, 1f))
            val p2 = AshiftGeometry.mulv(h, floatArrayOf(line.x2, line.y2, 1f))
            val l = AshiftGeometry.cross(p1, p2)
            lnorm(l)
            // scalar product with the perpendicular axis: Ah (0, 1, 0) for vertical lines, Av (1, 0, 0) for horizontal
            val s = if (vertical) l[1] else l[0]
            if (vertical) {
                sumsqV += s * s * line.weight
                weightV += line.weight
                countV++
            } else {
                sumsqH += s * s * line.weight
                weightH += line.weight
                countH++
            }
            count++
        }
        val v = if (weightV > 0.0 && count > 0) sumsqV / weightV * countV.toFloat() / count else 0.0
        val hz = if (weightH > 0.0 && count > 0) sumsqH / weightH * countH.toFloat() / count else 0.0
        return sqrt(1.0 - (1.0 - v) * (1.0 - hz)) * 1.0e6
    }

    /**
     * `nmsfit`: fits the parameters [dir] names (a combination of the flags above, as desktop's fit buttons pass them)
     * to [lines] given in ashift's input pixels of a [width] x [height] image. [p] holds the current rotation, lens
     * shifts and shear and `commit_params`' lens model. [isFlipped]: the image is shown turned by 90 degrees (the
     * orientation swaps x and y), so a one-direction fit uses the other direction, as on desktop.
     */
    fun fit(p: AshiftGeometry.Params, lines: List<AshiftLine>, width: Int, height: Int, dir: Int, isFlipped: Boolean): Result {
        if (lines.isEmpty()) return Result.NotEnoughLines
        if (dir == 0) return Result.Success(p.rotation, p.lensShiftV, p.lensShiftH, p.shear)
        val (verticalCount, horizontalCount) = counts(lines)
        val fit = Fit(
            lines, width, height, p, p.rotation, p.lensShiftV, p.lensShiftH, p.shear,
            AshiftLine.RELEVANT or AshiftLine.SELECTED, AshiftLine.MASK,
        )
        var mdir = dir
        if (mdir and LENS_BOTH != LENS_BOTH && mdir and LENS_BOTH != 0) {
            if (isFlipped) mdir = mdir xor FLIP
            if (mdir and LINES_BOTH == 0) mdir = mdir or LINES_BOTH
        }
        val params = DoubleArray(4)
        var pcount = 0
        var enough = true
        if (mdir and ROTATION != 0) {
            params[pcount++] = logit(fit.rotation.toDouble(), -ROTATION_RANGE, ROTATION_RANGE)
            fit.rotation = Float.NaN
        }
        if (mdir and LENS_VERT != 0) {
            params[pcount++] = logit(fit.lensShiftV.toDouble(), -LENSSHIFT_RANGE, LENSSHIFT_RANGE)
            fit.lensShiftV = Float.NaN
        }
        if (mdir and LENS_HOR != 0) {
            params[pcount++] = logit(fit.lensShiftH.toDouble(), -LENSSHIFT_RANGE, LENSSHIFT_RANGE)
            fit.lensShiftH = Float.NaN
        }
        if (mdir and SHEAR != 0) {
            params[pcount++] = logit(fit.shear.toDouble(), -SHEAR_RANGE, SHEAR_RANGE)
            fit.shear = Float.NaN
        }
        fit.count = pcount
        if (mdir and LINES_VERT != 0) {
            fit.linetype = fit.linetype or AshiftLine.DIRVERT
            enough = enough && verticalCount >= MINIMUM_FITLINES
        }
        if (mdir and LINES_HOR != 0) {
            enough = enough && horizontalCount >= MINIMUM_FITLINES
        }
        if (mdir and LINES_BOTH == LINES_BOTH) {
            fit.linetype = AshiftLine.RELEVANT or AshiftLine.SELECTED
            fit.linemask = AshiftLine.RELEVANT or AshiftLine.SELECTED
        }
        if (!enough) return Result.NotEnoughLines

        val iter = AshiftGeometry.simplex({ fitness(it, fit) }, params, pcount, NMS_EPSILON, NMS_SCALE, NMS_ITERATIONS, null)
        if (iter >= NMS_ITERATIONS) return Result.DidNotConverge

        pcount = 0
        val rotation = if (fit.rotation.isNaN()) ilogit(params[pcount++], -ROTATION_RANGE, ROTATION_RANGE).toFloat() else fit.rotation
        val lensShiftV = if (fit.lensShiftV.isNaN()) ilogit(params[pcount++], -LENSSHIFT_RANGE, LENSSHIFT_RANGE).toFloat() else fit.lensShiftV
        val lensShiftH = if (fit.lensShiftH.isNaN()) ilogit(params[pcount++], -LENSSHIFT_RANGE, LENSSHIFT_RANGE).toFloat() else fit.lensShiftH
        val shear = if (fit.shear.isNaN()) ilogit(params[pcount++], -SHEAR_RANGE, SHEAR_RANGE).toFloat() else fit.shear

        // an area growth above 4 counts as degenerate
        val h = AshiftGeometry.homography(rotation, lensShiftV, lensShiftH, shear, p.fLengthKb, p.orthocorr, p.aspect, width, height)
        var xm = Float.MAX_VALUE
        var xM = -Float.MAX_VALUE
        var ym = Float.MAX_VALUE
        var yM = -Float.MAX_VALUE
        var y = 0
        while (y < height) {
            var x = 0
            while (x < width) {
                val po = AshiftGeometry.mulv(h, floatArrayOf(x.toFloat(), y.toFloat(), 1f))
                xm = minOf(xm, po[0] / po[2])
                ym = minOf(ym, po[1] / po[2])
                xM = maxOf(xM, po[0] / po[2])
                yM = maxOf(yM, po[1] / po[2])
                x += width - 1
            }
            y += height - 1
        }
        if ((xM - xm) * (yM - ym) > 4f * width * height) return Result.Insane
        return Result.Success(rotation, lensShiftV, lensShiftH, shear)
    }
}
