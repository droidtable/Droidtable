// SPDX-License-Identifier: GPL-3.0-or-later
package droidtable.ui

import droidtable.storage.ModuleLayouts
import droidtable.storage.ModuleLayouts.Field
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sqrt

/** Filmic rgb's params as the GUI sees them: one value per field of [ModuleLayouts.FILMIC] (enums/toggles as numbers). */
class FilmicParams private constructor(private val v: FloatArray) {
    operator fun get(f: Field): Float = v[f.offset / 4]
    operator fun set(f: Field, value: Float) { v[f.offset / 4] = value }
    fun copy() = FilmicParams(v.copyOf())
    fun on(f: Field) = get(f) >= 0.5f
    fun int(f: Field) = Math.round(get(f))

    companion object {
        fun read(rd: (Field) -> Float): FilmicParams =
            FilmicParams(FloatArray(ModuleLayouts.FILMIC_SIZE / 4)).also { p -> ModuleLayouts.FILMIC.forEach { p[it] = rd(it) } }
    }
}

/**
 * Ports of darktable 5.6.2 filmicrgb.c's GUI-side math (golden-tested against the C code in FilmicMathTest): the spline
 * (`dt_iop_filmic_rgb_compute_spline`, `filmic_spline`), the desaturation curves and the log/exp mapping the graph
 * draws, `gui_changed`'s cascades (dynamic range scaling, middle-gray shift, auto hardness, reconstruction enabling),
 * `_compute_output_power` and the color pickers (`apply_auto_grey/black/white_point_source`, `apply_autotune`).
 * C's float math is followed (pow/log/exp through doubles rounded to float; the spline solves in double).
 */
object FilmicMath {
    private val L = ModuleLayouts
    private const val SAFETY_MARGIN = 0.01f
    private const val NORM_MIN = 1.52587890625e-05f // 2^-16
    private const val INVERSE_SQRT_3 = 0.5773502691896258f
    const val LOGBASE = 20f

    private fun powf(x: Float, y: Float): Float = x.toDouble().pow(y.toDouble()).toFloat()
    private fun log2f(x: Float): Float = (ln(x.toDouble()) / ln(2.0)).toFloat()
    private fun exp2f(x: Float): Float = 2.0.pow(x.toDouble()).toFloat()
    private fun expf(x: Float): Float = exp(x.toDouble()).toFloat()
    private fun clamp(x: Float, lo: Float, hi: Float): Float = if (x < lo) lo else if (x > hi) hi else x
    private fun clip(x: Float): Float = clamp(x, 0f, 1f)

    /** dt_iop_filmic_rgb_spline_t: the five nodes, the polynomial/rational coefficients per part (toe, shoulder, latitude). */
    class Spline(
        val x: FloatArray, val y: FloatArray,
        val m1: FloatArray, val m2: FloatArray, val m3: FloatArray, val m4: FloatArray, val m5: FloatArray,
        val latitudeMin: Float, val latitudeMax: Float, val shadows: Int, val highlights: Int,
        /** compute_spline's return: the v3 contrast was clamped (the GUI draws half circles at the latitude nodes). */
        val contrastClamped: Boolean,
    )

    private fun gaussSolve(a: DoubleArray, b: DoubleArray, n: Int) {
        // gaussian_elimination.h gauss_make_triangular + gauss_solve_triangular (row-major, partial pivoting)
        val p = IntArray(n)
        p[n - 1] = n - 1
        for (k in 0 until n) {
            var m = k
            for (i in k + 1 until n) if (abs(a[k + n * i]) > abs(a[k + n * m])) m = i
            p[k] = m
            val t1 = a[k + n * m]
            a[k + n * m] = a[k + n * k]
            a[k + n * k] = t1
            if (t1 == 0.0) return
            for (i in k + 1 until n) a[k + n * i] /= -t1
            if (k != m) for (i in k + 1 until n) {
                val t2 = a[i + n * m]; a[i + n * m] = a[i + n * k]; a[i + n * k] = t2
            }
            for (j in k + 1 until n) for (i in k + 1 until n) a[i + n * j] += a[k + j * n] * a[i + k * n]
        }
        for (k in 0 until n - 1) {
            val m = p[k]
            val t = b[m]; b[m] = b[k]; b[k] = t
            for (i in k + 1 until n) b[i] += a[k + n * i] * t
        }
        for (k in n - 1 downTo 1) {
            b[k] /= a[k + n * k]
            val t = b[k]
            for (i in 0 until k) b[i] -= a[k + n * i] * t
        }
        b[0] /= a[0]
    }

    /** filmicrgb.c `dt_iop_filmic_rgb_compute_spline`. */
    fun spline(p: FilmicParams): Spline {
        val power = p[L.FM_OUTPUT_POWER]
        val greyDisplay = if (p.on(L.FM_CUSTOM_GREY)) {
            powf(clamp(p[L.FM_GREY_TARGET], p[L.FM_BLACK_TARGET], p[L.FM_WHITE_TARGET]) / 100f, 1f / power)
        } else powf(0.1845f, 1f / power)
        val whiteSource = p[L.FM_WHITE_SOURCE]
        val blackSource = p[L.FM_BLACK_SOURCE]
        val dynamicRange = whiteSource - blackSource
        val blackLog = 0f
        val greyLog = abs(blackSource) / dynamicRange
        val whiteLog = 1f
        val splineVersion = p.int(L.FM_SPLINE_VERSION)
        val blackDisplay: Float
        val whiteDisplay: Float
        if (splineVersion == 0) {
            blackDisplay = clamp(p[L.FM_BLACK_TARGET], 0f, p[L.FM_GREY_TARGET]) / 100f
            whiteDisplay = max(p[L.FM_WHITE_TARGET], p[L.FM_GREY_TARGET]) / 100f
        } else {
            blackDisplay = powf(clamp(p[L.FM_BLACK_TARGET], 0f, p[L.FM_GREY_TARGET]) / 100f, 1f / power)
            whiteDisplay = powf(max(p[L.FM_WHITE_TARGET], p[L.FM_GREY_TARGET]) / 100f, 1f / power)
        }
        var toeLog: Float
        var shoulderLog: Float
        var toeDisplay: Float
        var shoulderDisplay: Float
        var contrast: Float
        var clamping = false
        val balance = clamp(p[L.FM_BALANCE], -50f, 50f) / 100f
        if (splineVersion < L.FILMIC_SPLINE_V3) {
            val latitude = clamp(p[L.FM_LATITUDE], 0f, 100f) / 100f * dynamicRange
            contrast = clamp(p[L.FM_CONTRAST], 1.00001f, 6f)
            toeLog = greyLog - latitude / dynamicRange * abs(blackSource / dynamicRange)
            shoulderLog = greyLog + latitude / dynamicRange * abs(whiteSource / dynamicRange)
            val linearIntercept = greyDisplay - contrast * greyLog
            toeDisplay = toeLog * contrast + linearIntercept
            shoulderDisplay = shoulderLog * contrast + linearIntercept
            val norm = sqrt(contrast * contrast + 1f)
            val coeff = -((2f * latitude) / dynamicRange) * balance
            toeDisplay += coeff * contrast / norm
            shoulderDisplay += coeff * contrast / norm
            toeLog += coeff / norm
            shoulderLog += coeff / norm
        } else {
            val hardness = power
            val latitude = clamp(p[L.FM_LATITUDE], 0f, 100f) / 100f
            val slope = p[L.FM_CONTRAST] * dynamicRange / 8f
            var minContrast = 1f
            minContrast = max(minContrast, (whiteDisplay - greyDisplay) / (whiteLog - greyLog))
            minContrast = max(minContrast, (greyDisplay - blackDisplay) / (greyLog - blackLog))
            minContrast += SAFETY_MARGIN
            contrast = slope / (hardness * powf(greyDisplay, hardness - 1f))
            val clamped = clamp(contrast, minContrast, 100f)
            clamping = clamped != contrast
            contrast = clamped
            val linearIntercept = greyDisplay - contrast * greyLog
            val xmin = (blackDisplay + SAFETY_MARGIN * (whiteDisplay - blackDisplay) - linearIntercept) / contrast
            val xmax = (whiteDisplay - SAFETY_MARGIN * (whiteDisplay - blackDisplay) - linearIntercept) / contrast
            toeLog = (1f - latitude) * greyLog + latitude * xmin
            shoulderLog = (1f - latitude) * greyLog + latitude * xmax
            val balanceCorrection = if (balance > 0f) 2f * balance * (shoulderLog - greyLog) else 2f * balance * (greyLog - toeLog)
            toeLog -= balanceCorrection
            shoulderLog -= balanceCorrection
            toeLog = max(toeLog, xmin)
            shoulderLog = min(shoulderLog, xmax)
            toeDisplay = toeLog * contrast + linearIntercept
            shoulderDisplay = shoulderLog * contrast + linearIntercept
        }
        val x = floatArrayOf(blackLog, toeLog, greyLog, shoulderLog, whiteLog)
        val y = floatArrayOf(blackDisplay, toeDisplay, greyDisplay, shoulderDisplay, whiteDisplay)
        val m1 = FloatArray(3); val m2 = FloatArray(3); val m3 = FloatArray(3); val m4 = FloatArray(3); val m5 = FloatArray(3)
        val tl = x[1].toDouble(); val tl2 = tl * tl; val tl3 = tl2 * tl; val tl4 = tl3 * tl
        val sl = x[3].toDouble(); val sl2 = sl * sl; val sl3 = sl2 * sl; val sl4 = sl3 * sl
        m2[2] = contrast
        m1[2] = y[1] - m2[2] * x[1]
        val shadows = p.int(L.FM_SHADOWS)
        val highlights = p.int(L.FM_HIGHLIGHTS)
        when (shadows) {
            0 -> {
                val a = doubleArrayOf(0.0, 0.0, 0.0, 0.0, 1.0, 0.0, 0.0, 0.0, 1.0, 0.0, tl4, tl3, tl2, tl, 1.0,
                    4 * tl3, 3 * tl2, 2 * tl, 1.0, 0.0, 12 * tl2, 6 * tl, 2.0, 0.0, 0.0)
                val b = doubleArrayOf(y[0].toDouble(), 0.0, y[1].toDouble(), m2[2].toDouble(), 0.0)
                gaussSolve(a, b, 5)
                m5[0] = b[0].toFloat(); m4[0] = b[1].toFloat(); m3[0] = b[2].toFloat(); m2[0] = b[3].toFloat(); m1[0] = b[4].toFloat()
            }
            1 -> {
                val a = doubleArrayOf(0.0, 0.0, 0.0, 1.0, tl3, tl2, tl, 1.0, 3 * tl2, 2 * tl, 1.0, 0.0, 6 * tl, 2.0, 0.0, 0.0)
                val b = doubleArrayOf(y[0].toDouble(), y[1].toDouble(), m2[2].toDouble(), 0.0)
                gaussSolve(a, b, 4)
                m5[0] = 0f; m4[0] = b[0].toFloat(); m3[0] = b[1].toFloat(); m2[0] = b[2].toFloat(); m1[0] = b[3].toFloat()
            }
            else -> {
                val px = toeLog - blackLog
                val py = toeDisplay - blackDisplay
                val g = contrast
                val bb = g / (2f * py) + (sqrt((px * g / py + 1f).let { it * it } - 4f) - 1f) / (2f * px)
                val c = py / g * (bb * px * px + px) / (bb * px * px + px - (py / g))
                m1[0] = c * g; m2[0] = bb; m3[0] = c; m4[0] = toeDisplay
            }
        }
        when (highlights) {
            1 -> {
                val a = doubleArrayOf(1.0, 1.0, 1.0, 1.0, sl3, sl2, sl, 1.0, 3 * sl2, 2 * sl, 1.0, 0.0, 6 * sl, 2.0, 0.0, 0.0)
                val b = doubleArrayOf(y[4].toDouble(), y[3].toDouble(), m2[2].toDouble(), 0.0)
                gaussSolve(a, b, 4)
                m5[1] = 0f; m4[1] = b[0].toFloat(); m3[1] = b[1].toFloat(); m2[1] = b[2].toFloat(); m1[1] = b[3].toFloat()
            }
            0 -> {
                val a = doubleArrayOf(1.0, 1.0, 1.0, 1.0, 1.0, 4.0, 3.0, 2.0, 1.0, 0.0, sl4, sl3, sl2, sl, 1.0,
                    4 * sl3, 3 * sl2, 2 * sl, 1.0, 0.0, 12 * sl2, 6 * sl, 2.0, 0.0, 0.0)
                val b = doubleArrayOf(y[4].toDouble(), 0.0, y[3].toDouble(), m2[2].toDouble(), 0.0)
                gaussSolve(a, b, 5)
                m5[1] = b[0].toFloat(); m4[1] = b[1].toFloat(); m3[1] = b[2].toFloat(); m2[1] = b[3].toFloat(); m1[1] = b[4].toFloat()
            }
            else -> {
                val px = whiteLog - shoulderLog
                val py = whiteDisplay - shoulderDisplay
                val g = contrast
                val bb = g / (2f * py) + (sqrt((px * g / py + 1f).let { it * it } - 4f) - 1f) / (2f * px)
                val c = py / g * (bb * px * px + px) / (bb * px * px + px - (py / g))
                m1[1] = c * g; m2[1] = bb; m3[1] = c; m4[1] = shoulderDisplay
            }
        }
        return Spline(x, y, m1, m2, m3, m4, m5, x[1], x[3], shadows, highlights, clamping)
    }

    /** filmicrgb.c `filmic_spline`. */
    fun splineAt(xv: Float, s: Spline): Float = when {
        xv < s.latitudeMin -> when (s.shadows) {
            0 -> s.m1[0] + xv * (s.m2[0] + xv * (s.m3[0] + xv * (s.m4[0] + xv * s.m5[0])))
            1 -> s.m1[0] + xv * (s.m2[0] + xv * (s.m3[0] + xv * s.m4[0]))
            else -> {
                val xi = s.latitudeMin - xv
                val rat = xi * (xi * s.m2[0] + 1f)
                s.m4[0] - s.m1[0] * rat / (rat + s.m3[0])
            }
        }
        xv > s.latitudeMax -> when (s.highlights) {
            0 -> s.m1[1] + xv * (s.m2[1] + xv * (s.m3[1] + xv * (s.m4[1] + xv * s.m5[1])))
            1 -> s.m1[1] + xv * (s.m2[1] + xv * (s.m3[1] + xv * s.m4[1]))
            else -> {
                val xi = xv - s.latitudeMax
                val rat = xi * (xi * s.m2[1] + 1f)
                s.m4[1] + s.m1[1] * rat / (rat + s.m3[1])
            }
        }
        else -> s.m1[2] + xv * s.m2[2]
    }

    /** `filmic_desaturate_v1` / `_v2` (the graph's gray desaturation curve, color science v3..v5). */
    fun desaturate(x: Float, version: Int, sigmaToe: Float, sigmaShoulder: Float, saturation: Float): Float {
        val rt = x
        val rs = 1f - x
        return if (version == L.FILMIC_COLORSCIENCE_V1) {
            val kt = expf(-0.5f * rt * rt / sigmaToe)
            val ks = expf(-0.5f * rs * rs / sigmaShoulder)
            1f - clip((kt + ks) / saturation)
        } else {
            val sat2 = 0.5f / sqrt(saturation)
            val kt = expf(-rt * rt / sigmaToe * sat2)
            val ks = expf(-rs * rs / sigmaShoulder * sat2)
            saturation - (kt + ks) * saturation
        }
    }

    fun logTonemapping(x: Float, grey: Float, black: Float, dynamicRange: Float): Float =
        clip((log2f(x / grey) - black) / dynamicRange)

    fun expTonemapping(x: Float, grey: Float, black: Float, dynamicRange: Float): Float = grey * exp2f(dynamicRange * x + black)

    /** gui/draw.h `dt_log_scale_axis`. */
    fun logScaleAxis(x: Float, base: Float = LOGBASE): Float = (ln((x * (base - 1f) + 1f).toDouble()) / ln(base.toDouble())).toFloat()

    // ---- gui_changed cascades ----

    /** `_compute_output_power`: the hardness that keeps middle gray on the identity line. */
    fun outputPower(p: FilmicParams): Float =
        clamp(
            (ln((p[L.FM_GREY_TARGET] / 100f).toDouble()) /
                ln((-p[L.FM_BLACK_SOURCE] / (p[L.FM_WHITE_SOURCE] - p[L.FM_BLACK_SOURCE])).toDouble())).toFloat(),
            L.FM_OUTPUT_POWER.min, L.FM_OUTPUT_POWER.max,
        )

    /**
     * filmicrgb.c `gui_changed` after [field] changed from [previous] (the new value already in [p]): dynamic range scaling
     * scales black and white, a new middle gray shifts them, auto hardness recomputes the hardness (exact: desktop sets
     * the slider inside a GUI update), and threshold/transition switch the highlight reconstruction on.
     */
    fun changed(p: FilmicParams, field: Field, previous: Float) {
        val cascade = field == L.FM_AUTO_HARDNESS || field == L.FM_SECURITY || field == L.FM_GREY_SOURCE ||
            field == L.FM_BLACK_SOURCE || field == L.FM_WHITE_SOURCE
        if (cascade) {
            if (field == L.FM_SECURITY) {
                val ratio = (p[L.FM_SECURITY] - previous) / (previous + 100f)
                val evMin = p[L.FM_BLACK_SOURCE]
                val evMax = p[L.FM_WHITE_SOURCE]
                p[L.FM_WHITE_SOURCE] = evMax + ratio * evMax
                p[L.FM_BLACK_SOURCE] = evMin + ratio * evMin
            } else if (field == L.FM_GREY_SOURCE) {
                val greyVar = log2f(previous / p[L.FM_GREY_SOURCE])
                p[L.FM_BLACK_SOURCE] = p[L.FM_BLACK_SOURCE] - greyVar
                p[L.FM_WHITE_SOURCE] = p[L.FM_WHITE_SOURCE] + greyVar
            }
            if (p.on(L.FM_AUTO_HARDNESS)) p[L.FM_OUTPUT_POWER] = outputPower(p)
        }
        if (field == L.FM_THRESHOLD || field == L.FM_FEATHER) p[L.FM_ENABLE_RECONSTRUCTION] = 1f
    }

    /** Whether the reconstruct page's balance sliders are sensitive (gui_changed's set_sensitive rules). */
    fun balanceEnabled(p: FilmicParams, f: Field): Boolean = when (f) {
        L.FM_BLOOM_VS_DETAILS, L.FM_GREY_VS_COLOR -> p.on(L.FM_ENABLE_RECONSTRUCTION)
        L.FM_STRUCTURE_VS_TEXTURE -> p.on(L.FM_ENABLE_RECONSTRUCTION) && p[L.FM_BLOOM_VS_DETAILS] != -100f
        else -> true
    }

    /** The saturation slider's label per color science (gui_changed). */
    fun saturationLabel(p: FilmicParams): String = when (p.int(L.FM_VERSION)) {
        0, L.FILMIC_COLORSCIENCE_V4 -> "extreme luminance saturation"
        1, 2 -> "mid-tones saturation"
        else -> "highlights saturation mix"
    }

    // ---- color pickers ----

    enum class Picker { GREY, BLACK, WHITE, AUTO_TUNE }

    /** `get_pixel_norm` of an RGB triple; [luminance] is the work-profile luminance of the same pixel. */
    fun pixelNorm(rgb: FloatArray, method: Int, luminance: Float): Float = when (method) {
        1 -> max(rgb[0], max(rgb[1], rgb[2]))
        3 -> {
            var num = 0f; var den = 0f
            for (c in 0 until 3) { val v = abs(rgb[c]); val sq = v * v; num += sq * v; den += sq }
            num / max(den, 1e-12f)
        }
        4 -> sqrt(rgb[0] * rgb[0] + rgb[1] * rgb[1] + rgb[2] * rgb[2])
        5 -> sqrt(rgb[0] * rgb[0] + rgb[1] * rgb[1] + rgb[2] * rgb[2]) * INVERSE_SQRT_3
        else -> luminance
    }

    /**
     * `color_picker_apply` for [which] with dd_host_pick_stats' [stats] (mean RGB, min RGB, max RGB, mean luminance).
     * The pickers set the hardness unconditionally (`_compute_output_power`), like desktop.
     */
    fun applyPick(p: FilmicParams, which: Picker, stats: FloatArray) {
        val mean = stats.copyOfRange(0, 3)
        val minimum = stats.copyOfRange(3, 6)
        val maximum = stats.copyOfRange(6, 9)
        val luminance = stats[9]
        fun pickedGrey() = clamp(100f * pixelNorm(mean, p.int(L.FM_PRESERVE_COLOR), luminance) / 2f, 0.001f, 100f)
        fun evMax() = clamp(log2f(pixelNorm(maximum, 1, 0f) / (p[L.FM_GREY_SOURCE] / 100f)), 1f, 16f) * (1f + p[L.FM_SECURITY] / 100f)
        fun evMin() = clamp(log2f(pixelNorm(minimum, 1, 0f) / (p[L.FM_GREY_SOURCE] / 100f)), -16f, -1f) * (1f + p[L.FM_SECURITY] / 100f)
        when (which) {
            Picker.GREY -> {
                val prev = p[L.FM_GREY_SOURCE]
                p[L.FM_GREY_SOURCE] = pickedGrey()
                val greyVar = log2f(prev / p[L.FM_GREY_SOURCE])
                p[L.FM_BLACK_SOURCE] = p[L.FM_BLACK_SOURCE] - greyVar
                p[L.FM_WHITE_SOURCE] = p[L.FM_WHITE_SOURCE] + greyVar
            }
            Picker.BLACK -> p[L.FM_BLACK_SOURCE] = max(evMin(), -16f)
            Picker.WHITE -> p[L.FM_WHITE_SOURCE] = evMax()
            Picker.AUTO_TUNE -> {
                if (p.on(L.FM_CUSTOM_GREY)) p[L.FM_GREY_SOURCE] = pickedGrey()
                val white = evMax()
                val black = evMin()
                p[L.FM_BLACK_SOURCE] = max(black, -16f)
                p[L.FM_WHITE_SOURCE] = white
            }
        }
        p[L.FM_OUTPUT_POWER] = outputPower(p)
    }

    // ---- the graph (dt_iop_tonecurve_draw) ----

    enum class GraphView(val title: String) {
        LOOK("look only"), BASECURVE("look + mapping (lin)"), BASECURVE_LOG("look + mapping (log)"),
        RANGES("dynamic range mapping");

        fun next() = entries[(ordinal + 1) % entries.size]
    }

    /** The graph's transform of a log-encoded x (0..1) for [view] (look: as is; lin/log: scene-linear, log-scaled). */
    fun graphX(xLog: Float, p: FilmicParams, view: GraphView): Float {
        val grey = p[L.FM_GREY_SOURCE] / 100f
        val dr = p[L.FM_WHITE_SOURCE] - p[L.FM_BLACK_SOURCE]
        return when (view) {
            GraphView.BASECURVE -> expTonemapping(xLog, grey, p[L.FM_BLACK_SOURCE], dr)
            GraphView.BASECURVE_LOG -> logScaleAxis(expTonemapping(xLog, grey, p[L.FM_BLACK_SOURCE], dr))
            else -> xLog
        }
    }

    /** The graph's transform of a display y (before the output power) for [view]. */
    fun graphY(yDisplay: Float, p: FilmicParams, view: GraphView): Float = when (view) {
        GraphView.BASECURVE -> powf(yDisplay, p[L.FM_OUTPUT_POWER])
        GraphView.BASECURVE_LOG -> logScaleAxis(powf(yDisplay, p[L.FM_OUTPUT_POWER]))
        else -> yDisplay
    }

    /** One sample of the drawn tone curve: graph x/y (0..1) and whether it overshoots the display range (orange). */
    data class CurvePoint(val x: Float, val y: Float, val out: Boolean)

    /** The tone curve's 256 samples as `dt_iop_tonecurve_draw` computes them for the look and base curve views. */
    fun toneCurve(p: FilmicParams, s: Spline, view: GraphView): List<CurvePoint> {
        val grey = p[L.FM_GREY_SOURCE] / 100f
        val dr = p[L.FM_WHITE_SOURCE] - p[L.FM_BLACK_SOURCE]
        val black = p[L.FM_BLACK_SOURCE]
        val power = p[L.FM_OUTPUT_POWER]
        val points = ArrayList<CurvePoint>(256)
        var xStart = 0f
        if (view == GraphView.BASECURVE || view == GraphView.BASECURVE_LOG) xStart = logTonemapping(xStart, grey, black, dr)
        if (view == GraphView.BASECURVE_LOG) xStart = logScaleAxis(xStart)
        var yStart = clip(splineAt(xStart, s))
        if (view == GraphView.BASECURVE) yStart = powf(yStart, power)
        else if (view == GraphView.BASECURVE_LOG) yStart = logScaleAxis(powf(yStart, power))
        points += CurvePoint(0f, yStart, false)
        val margin = 1e-5f
        for (k in 1 until 256) {
            var x = powf(k / 255f, 2.4f)
            var value = x
            if (view == GraphView.BASECURVE || view == GraphView.BASECURVE_LOG) value = logTonemapping(x, grey, black, dr)
            if (view == GraphView.BASECURVE_LOG) x = logScaleAxis(x)
            var y = splineAt(value, s)
            var out = false
            if (y > s.y[4] + margin) { y = min(y, 1f); out = true }
            else if (y < s.y[0] - margin) { y = max(y, 0f); out = true }
            if (view == GraphView.BASECURVE) y = powf(y, power)
            else if (view == GraphView.BASECURVE_LOG) y = logScaleAxis(powf(y, power))
            points += CurvePoint(x, y, out)
        }
        return points
    }

    /** The gray desaturation curve (color science v3..v5 only; empty otherwise): 256 graph points. */
    fun desaturationCurve(p: FilmicParams, s: Spline, view: GraphView): List<Pair<Float, Float>> {
        val version = p.int(L.FM_VERSION)
        if (version > 2) return emptyList()
        val saturation = 2f * p[L.FM_SATURATION] / 100f + 1f
        val sigmaToe = powf(s.latitudeMin / 3f, 2f)
        val sigmaShoulder = powf((1f - s.latitudeMax) / 3f, 2f)
        return (0 until 256).map { k ->
            val x = k / 255f
            graphX(x, p, view) to desaturate(x, version, sigmaToe, sigmaShoulder, saturation)
        }
    }

    /** A spline node on the graph: graph x/y, red when a latitude node hits the display bounds, half circle when clamped. */
    data class Node(val index: Int, val x: Float, val y: Float, val red: Boolean)

    fun nodes(p: FilmicParams, s: Spline, view: GraphView): List<Node> = (0 until 5).map { k ->
        val yMargin = SAFETY_MARGIN * 1.1f * (s.y[4] - s.y[0])
        val red = (k == 1 && s.y[k] - s.y[0] <= yMargin) || (k == 3 && s.y[4] - s.y[k] <= yMargin)
        Node(k, graphX(s.x[k], p, view), graphY(s.y[k], p, view), red)
    }

    /** The axis labels' texts for the look/base curve views: x at black, grey, white; y at black, grey, white. */
    fun axisLabels(p: FilmicParams, view: GraphView, xWhite: Float): List<String> {
        fun f0(v: Float) = String.format(java.util.Locale.ROOT, "%.0f", v)
        fun f1(v: Float) = String.format(java.util.Locale.ROOT, "%+.1f", v)
        val greySrc = p[L.FM_GREY_SOURCE]
        val xs = if (view == GraphView.LOOK) listOf(f1(p[L.FM_BLACK_SOURCE]), f1(0f), f1(p[L.FM_WHITE_SOURCE]))
        else listOf(
            f0(exp2f(p[L.FM_BLACK_SOURCE]) * greySrc), f0(greySrc),
            if (xWhite > 1f) "${f0(100f)} \u2192" else f0(exp2f(p[L.FM_WHITE_SOURCE]) * greySrc),
        )
        return xs + listOf(f0(p[L.FM_BLACK_TARGET]), f0(p[L.FM_GREY_TARGET]), f0(p[L.FM_WHITE_TARGET]))
    }

    /** The "dynamic range mapping" view's geometry (all in EV units relative to middle gray). */
    class Ranges(
        val displayDr: Float, val displayHlEv: Float, val displayLlEv: Float, val displayRealBlackEv: Float,
        val sceneHlEv: Float, val sceneLlEv: Float, val maxDr: Float, val greyEv: Float,
        /** latitude bounds in scene EV and display EV (relative to gray) */
        val sceneLatBottom: Float, val sceneLatTop: Float, val displayLatBottom: Float, val displayLatTop: Float,
        /** per whole scene EV i in [floor(black), ceil(white)): the display EV its arrow ends at (null outside the range) */
        val arrows: List<Pair<Int, Float?>>,
    )

    private fun displayEv(xLog: Float, p: FilmicParams, s: Spline, realBlack: Float, hl: Float): Float {
        var y = splineAt(xLog, s)
        y = powf(max(y, NORM_MIN), p[L.FM_OUTPUT_POWER])
        y = log2f(y / (p[L.FM_GREY_TARGET] / 100f))
        if (y < 0f) y = max(y, -realBlack) else if (y > 0f) y = min(y, hl)
        return y
    }

    fun ranges(p: FilmicParams, s: Spline): Ranges {
        val wt = p[L.FM_WHITE_TARGET]
        val gt = p[L.FM_GREY_TARGET]
        val bt = p[L.FM_BLACK_TARGET]
        val displayDr = 12f + log2f(wt / 100f)
        val hl = -log2f(gt / wt)
        val ll = displayDr - hl
        val realBlack = -max(log2f(bt / gt), -11.685887601778058f + hl - log2f(wt / 100f))
        val sceneHl = p[L.FM_WHITE_SOURCE]
        val sceneLl = -p[L.FM_BLACK_SOURCE]
        val maxDr = kotlin.math.ceil(max(hl, sceneHl)) + kotlin.math.ceil(max(ll, sceneLl))
        val greyEv = max(kotlin.math.ceil(hl), kotlin.math.ceil(sceneHl))
        val dr = p[L.FM_WHITE_SOURCE] - p[L.FM_BLACK_SOURCE]
        val arrows = (kotlin.math.floor(p[L.FM_BLACK_SOURCE]).toInt() until kotlin.math.ceil(p[L.FM_WHITE_SOURCE]).toInt()).map { i ->
            i to if (i > p[L.FM_BLACK_SOURCE] && i < p[L.FM_WHITE_SOURCE]) {
                displayEv((i - p[L.FM_BLACK_SOURCE]) / dr, p, s, realBlack, hl)
            } else null
        }
        return Ranges(
            displayDr, hl, ll, realBlack, sceneHl, sceneLl, maxDr, greyEv,
            (s.x[1] - s.x[2]) * dr, (s.x[3] - s.x[2]) * dr,
            displayEv(s.latitudeMin, p, s, realBlack, hl), displayEv(s.latitudeMax, p, s, realBlack, hl), arrows,
        )
    }

    /** The display zone shade of EV zone i (left to right from the display range start), sRGB-ish gray. */
    fun displayShade(i: Int): Float = powf(exp2f(-11f + i), 1f / 2.4f)

    /** The scene zone shade of whole EV i relative to gray. */
    fun sceneShade(i: Int): Float = powf(0.1845f * exp2f(i.toFloat()), 1f / 2.4f)
}
