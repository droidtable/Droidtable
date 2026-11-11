// SPDX-License-Identifier: GPL-3.0-or-later
package darkdroid.ui

import kotlin.math.exp
import kotlin.math.log2
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.sqrt

/**
 * The tone equalizer graph's pure math (JVM-tested in ToneEqualGeometryTest). It mirrors darktable's
 * toneequal.c UI: the extended histogram of log2(luminance) in EV over [EV_MIN, EV_MAX] (desktop's
 * TEMP_SAMPLES), transformed by the mask exposure/contrast compensation (luminance_mask.h: mask =
 * linear_contrast(exp2(exposure_boost) * lum, exp2(-4), exp2(contrast_boost))), then remapped onto the graph's
 * [-8, 0] EV range (UI_SAMPLES bins), plus the radial-basis curve through the nine 1-EV band nodes at
 * BAND_CENTERS. The preview pixels are 8-bit sRGB; they are linearized before the luminance norm, so the EV axis
 * matches desktop's (white = 0 EV) closely enough for a UI guide.
 */
object ToneEqualGeometry {

    /** The extended histogram (TEMP_SAMPLES = 2 * UI_SAMPLES in toneequal.c) over [EV_MIN, EV_MAX]. */
    const val BINS = 512
    const val EV_MIN = -10f
    const val EV_MAX = 6f
    /** The graph's samples (UI_SAMPLES) and its x range, -8 .. 0 EV like desktop. */
    const val UI_SAMPLES = 256
    const val GRAPH_EV_MIN = -8f
    const val GRAPH_EV_MAX = 0f
    /** CONTRAST_FULCRUM in toneequal.c: exp2(-4). */
    const val FULCRUM_EV = -4f
    /** The nine band centers in EV, -8 .. +0 (desktop labels the sliders "-8 EV" .. "+0 EV"). */
    val BAND_CENTERS = (0..8).map { -8f + it }
    const val BAND_MIN = -2f
    const val BAND_MAX = 2f

    /** sRGB EOTF: 0..255 -> linear 0..1. */
    fun srgbToLinear(c: Int): Float {
        val v = c / 255f
        return if (v <= 0.04045f) v / 12.92f else ((v + 0.055f) / 1.055f).pow(2.4f)
    }

    /** The luminance norm of one linear RGB pixel for a `method` value (luminance_mask.h): 0 L1 sum, 1 L2, 2 power norm. */
    fun luminance(r: Float, g: Float, b: Float, method: Int): Float = when (method) {
        0 -> r + g + b
        1 -> sqrt(r * r + g * g + b * b)
        else -> {
            val numerator = r * r * r + g * g * g + b * b * b
            val denominator = r * r + g * g + b * b
            if (denominator <= 0f) 0f else numerator / denominator
        }
    }

    fun evToBin(ev: Float): Int = ((ev - EV_MIN) / (EV_MAX - EV_MIN) * BINS).toInt().coerceIn(0, BINS - 1)

    /** Log2(luminance) histograms over [EV_MIN, EV_MAX] for all three methods, in one pass over the pixels. */
    fun logEvHistograms(argb: IntArray): Array<IntArray> {
        val out = Array(3) { IntArray(BINS) }
        for (p in argb) {
            val r = srgbToLinear((p shr 16) and 0xff)
            val g = srgbToLinear((p shr 8) and 0xff)
            val b = srgbToLinear(p and 0xff)
            for (m in 0..2) {
                val ev = log2(max(luminance(r, g, b, m), 1e-20f))
                out[m][evToBin(ev)]++
            }
        }
        return out
    }

    /**
     * The UI histogram for given compensation params: each bin's count is remapped through
     * `linear_contrast(exp2(exposureBoostEv) * v, exp2(FULCRUM_EV), exp2(contrastBoostEv))` in linear space
     * (bin-center approximation), exactly the transform luminance_mask.h applies per pixel.
     */
    fun applyCompensation(hist: IntArray, exposureBoostEv: Float, contrastBoostEv: Float): IntArray {
        val out = IntArray(BINS)
        val boost = exp2(exposureBoostEv)
        val contrast = exp2(contrastBoostEv)
        val fulcrum = exp2(FULCRUM_EV)
        for (i in 0 until BINS) {
            val n = hist[i]
            if (n == 0) continue
            val ev = EV_MIN + (i + 0.5f) * (EV_MAX - EV_MIN) / BINS
            val v = exp2(ev)
            val mask = max((boost * v - fulcrum) * contrast + fulcrum, 1e-20f)
            out[evToBin(log2(mask))] += n
        }
        return out
    }

    fun exp2(x: Float): Float = exp(x * 0.6931471805599453f)

    /* --- the wand buttons' auto-adjust, ported from toneequal.c auto_adjust_exposure/contrast_boost --- */

    /**
     * The raw (uncompensated) deciles in EV of [hist], recovered from the compensated histogram like desktop
     * reverts the current transform: fd/ld are the compensated deciles, fdOld/ldOld the raw ones.
     */
    private fun rawDeciles(hist: IntArray, exposureBoostEv: Float, contrastBoostEv: Float): Pair<Float, Float> {
        val (fd, ld) = deciles(applyCompensation(hist, exposureBoostEv, contrastBoostEv))
        val e = exp2(exposureBoostEv)
        val c = exp2(contrastBoostEv)
        val f = exp2(FULCRUM_EV)
        return (((exp2(fd) - f) / c + f) / e) to (((exp2(ld) - f) / c + f) / e)
    }

    /**
     * The wand on "mask exposure compensation": centers the exposure distribution on the -4 EV fulcrum,
     * spread over the [-7, -1] EV node range (auto_adjust_exposure_boost). [hist] is the raw log-luminance
     * histogram of the preview.
     */
    fun autoExposureBoost(hist: IntArray, exposureBoostEv: Float, contrastBoostEv: Float): Float {
        if (hist.sum() == 0) return exposureBoostEv
        val (fdOld, ldOld) = rawDeciles(hist, exposureBoostEv, contrastBoostEv)
        val f = exp2(FULCRUM_EV)
        val s1 = f - exp2(-7f)
        val s2 = exp2(-1f) - f
        val mix = fdOld * s2 + ldOld * s1
        if (mix <= 0f) return exposureBoostEv
        return log2(f * (s1 + s2) / mix)
    }

    /**
     * The wand on "mask contrast compensation": spreads 90 % of the histogram over [-7, -1] EV
     * (auto_adjust_contrast_boost), including desktop's blur-filter heuristics for the EIGF/guided details
     * modes. [details] is the preserve-details enum (2 = guided filter, 4 = EIGF).
     */
    fun autoContrastBoost(hist: IntArray, exposureBoostEv: Float, contrastBoostEv: Float, details: Int, feathering: Float): Float {
        if (hist.sum() == 0) return contrastBoostEv
        val (fdOld, ldOld) = rawDeciles(hist, exposureBoostEv, contrastBoostEv)
        val f = exp2(FULCRUM_EV)
        val s1 = f - exp2(-7f)
        val s2 = exp2(-1f) - f
        val mix = fdOld * s2 + ldOld * s1
        val span = ldOld - fdOld
        if (mix <= 0f || span <= 0f) return contrastBoostEv
        var c = log2(mix / (f * span) / exp2(contrastBoostEv))
        if (details == 4 && c > 0f) { // DT_TONEEQ_EIGF
            val correction = -0.0276f + 0.01823f * feathering + (0.7566f - 1f) * c
            if (feathering < 5f) c += correction
            else if (feathering < 10f) c += correction * (2f - feathering / 5f)
        } else if (details == 2 && c > 0f) { // DT_TONEEQ_GUIDED
            c = 0.0235f + 1.1225f * c
        }
        return contrastBoostEv + c
    }

    /**
     * The graph histogram (UI_SAMPLES bins over [-8, 0] EV) from the extended one, exactly like
     * compute_log_histogram_and_stats: every extended bin goes into one graph bin, clamped at both ends.
     */
    fun graphHistogram(extended: IntArray): IntArray {
        val out = IntArray(UI_SAMPLES)
        for (k in extended.indices) {
            val ev = 16f * k / (BINS - 1) - 10f
            val i = (((ev - GRAPH_EV_MIN) / (GRAPH_EV_MAX - GRAPH_EV_MIN)) * UI_SAMPLES).toInt().coerceIn(0, UI_SAMPLES - 1)
            out[i] += extended[k]
        }
        return out
    }

    /**
     * The 5 % and 95 % population positions in EV of the extended histogram, like desktop's "deciles". The graph
     * shows an orange warning when the first is below -7.9 EV or the last above -0.1 EV (out of the nodes' range).
     */
    fun deciles(extended: IntArray): Pair<Float, Float> {
        val total = extended.sum()
        val first = (total * 0.05f).toInt()
        val last = (total * (1f - 0.95f)).toInt()
        var population = 0
        var firstPos = 0
        for (k in extended.indices) {
            val prev = population
            population += extended[k]
            if (prev < first && first <= population) { firstPos = k; break }
        }
        population = 0
        var lastPos = 0
        for (k in extended.indices.reversed()) {
            val prev = population
            population += extended[k]
            if (prev < last && last <= population) { lastPos = k; break }
        }
        return (16f * firstPos / (BINS - 1) - 10f) to (16f * lastPos / (BINS - 1) - 10f)
    }

    /** X in the graph for an EV value of the [-8, 0] EV range. */
    fun evToX(ev: Float, width: Float): Float = (ev - GRAPH_EV_MIN) / (GRAPH_EV_MAX - GRAPH_EV_MIN) * width

    /** EV at x in the graph. */
    fun xToEv(x: Float, width: Float): Float = GRAPH_EV_MIN + x / width * (GRAPH_EV_MAX - GRAPH_EV_MIN)

    /** A band slider value (-2..2 EV) from a vertical drag position inside the graph. */
    fun bandValueFromY(y: Float, top: Float, height: Float): Float =
        ((1f - (y - top) / height) * (BAND_MAX - BAND_MIN) + BAND_MIN).coerceIn(BAND_MIN, BAND_MAX)

    /** The node's y for a band value, like init_nodes_y: (0.5 - EV / 4) * height. */
    fun yFromBandValue(value: Float, top: Float, height: Float): Float =
        top + (1f - (value - BAND_MIN) / (BAND_MAX - BAND_MIN)) * height

    /** The graph rectangle inside the canvas, in pixels. */
    data class GraphFrame(val left: Float, val top: Float, val width: Float, val height: Float)

    /**
     * Where the graph sits inside a `width` x `height` canvas, after _init_drawing: the y gradient and padding on
     * the left (line + 2 pad), the x legends above (line + 3 pad), the y legends (centered at sign + 3 pad right of
     * the graph) on the right and the x gradient below (2 pad + line, plus a pad of margin).
     */
    fun graphFrame(width: Float, height: Float, line: Float, pad: Float, signWidth: Float, yLabelWidth: Float): GraphFrame {
        val left = line + 2f * pad
        val top = line + 3f * pad
        val right = signWidth + 3f * pad + yLabelWidth / 2f + pad
        val bottom = 2f * pad + line + pad
        return GraphFrame(left, top, (width - left - right).coerceAtLeast(1f), (height - top - bottom).coerceAtLeast(1f))
    }

    /* --- the radial-basis curve, like toneequal.c's update_curve_lut --- */

    /** centers_ops: the eight gaussian centers splitting [-8, 0] EV into seven even steps. */
    val CENTERS_OPS = FloatArray(8) { -8f + it * 8f / 7f }

    /** p->smoothing default (sqrt(2)). */
    const val DEFAULT_SMOOTHING = 1.4142135f

    fun gaussianDenom(sigma: Float): Float = 2f * sigma * sigma

    fun gaussian(radius: Float, denom: Float): Float = exp(-radius * radius / denom)

    /**
     * The eight radial-basis weights through the nine nodes (band values in EV), like pseudo_solve on desktop's
     * interpolation matrix: the least-squares solution of A x = exp2(bands) via the normal equations and a
     * Cholesky decomposition. `null` when the decomposition fails (desktop draws the curve orange then).
     */
    fun solveFactors(bandsEv: List<Float>, sigma: Float): FloatArray? {
        require(bandsEv.size == BAND_CENTERS.size)
        val denom = gaussianDenom(sigma)
        val m = BAND_CENTERS.size
        val n = CENTERS_OPS.size
        val a = Array(m) { i -> DoubleArray(n) { j -> gaussian(BAND_CENTERS[i] - CENTERS_OPS[j], denom).toDouble() } }
        val y = DoubleArray(m) { exp2(bandsEv[it]).toDouble() }
        // normal equations: (A^T A) x = A^T y
        val ata = Array(n) { r -> DoubleArray(n) { c -> (0 until m).sumOf { a[it][r] * a[it][c] } } }
        val aty = DoubleArray(n) { r -> (0 until m).sumOf { a[it][r] * y[it] } }
        // Cholesky: ata = L L^T
        val l = Array(n) { DoubleArray(n) }
        for (i in 0 until n) {
            for (j in 0..i) {
                var sum = ata[i][j]
                for (k in 0 until j) sum -= l[i][k] * l[j][k]
                if (i == j) {
                    if (sum <= 0.0 || sum.isNaN()) return null
                    l[i][i] = kotlin.math.sqrt(sum)
                } else {
                    l[i][j] = sum / l[j][j]
                }
            }
        }
        val z = DoubleArray(n)
        for (i in 0 until n) z[i] = (aty[i] - (0 until i).sumOf { l[i][it] * z[it] }) / l[i][i]
        val x = DoubleArray(n)
        for (i in n - 1 downTo 0) x[i] = (z[i] - (i + 1 until n).sumOf { l[it][i] * x[it] }) / l[i][i]
        if (x.any { it.isNaN() || it.isInfinite() }) return null
        return FloatArray(n) { x[it].toFloat() }
    }

    /** pixel_correction: the linear gain at an exposure (clamped to [-8, 0] EV), itself clamped to [0.25, 4]. */
    fun pixelCorrection(ev: Float, factors: FloatArray, sigma: Float): Float {
        val denom = gaussianDenom(sigma)
        val expo = ev.coerceIn(GRAPH_EV_MIN, GRAPH_EV_MAX)
        var result = 0f
        for (i in CENTERS_OPS.indices) result += gaussian(expo - CENTERS_OPS[i], denom) * factors[i]
        return result.coerceIn(0.25f, 4f)
    }

    /** compute_lut_correction(g, 0.5, 4): the curve's y as a fraction of the graph height, for UI_SAMPLES x steps. */
    fun curveLut(factors: FloatArray, sigma: Float): FloatArray = FloatArray(UI_SAMPLES) { k ->
        val x = 8f * k / (UI_SAMPLES - 1) - 8f
        0.5f - log2(pixelCorrection(x, factors, sigma)) / 4f
    }

    /* --- the "curve smoothing" slider: desktop shows log_sqrt2(p->smoothing) - 1, not the stored value --- */

    const val SMOOTHING_SLIDER_MIN = -2.33f
    const val SMOOTHING_SLIDER_MAX = 1.67f
    const val SMOOTHING_SLIDER_SOFT_MIN = -1f
    const val SMOOTHING_SLIDER_SOFT_MAX = 1f

    fun smoothingToSlider(smoothing: Float): Float = (kotlin.math.ln(smoothing) / kotlin.math.ln(DEFAULT_SMOOTHING)) - 1f

    fun sliderToSmoothing(slider: Float): Float = DEFAULT_SMOOTHING.pow(1f + slider)
}
