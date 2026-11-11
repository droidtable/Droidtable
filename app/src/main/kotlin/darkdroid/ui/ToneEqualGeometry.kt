// SPDX-License-Identifier: GPL-3.0-or-later
package darkdroid.ui

import kotlin.math.exp
import kotlin.math.log2
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.sqrt

/**
 * The tone equalizer graph's pure math (JVM-tested in ToneEqualGeometryTest). It mirrors darktable's
 * toneequal.c UI: a histogram of log2(luminance) in EV over [EV_MIN, EV_MAX], transformed by the mask
 * exposure/contrast compensation (luminance_mask.h: mask = linear_contrast(exp2(exposure_boost) * lum,
 * exp2(-4), exp2(contrast_boost))), with the nine 1-EV band handles at BAND_CENTERS. The preview pixels are
 * 8-bit sRGB; they are linearized before the luminance norm, so the EV axis matches desktop's (white = 0 EV)
 * closely enough for a UI guide.
 */
object ToneEqualGeometry {

    const val BINS = 256
    const val EV_MIN = -10f
    const val EV_MAX = 6f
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

    /** X in the graph for an EV value. */
    fun evToX(ev: Float, width: Float): Float = (ev - EV_MIN) / (EV_MAX - EV_MIN) * width

    /** EV at x in the graph. */
    fun xToEv(x: Float, width: Float): Float = EV_MIN + x / width * (EV_MAX - EV_MIN)

    /** A band slider value (-2..2 EV) from a vertical drag position inside the track. */
    fun bandValueFromY(y: Float, top: Float, height: Float): Float =
        ((1f - (y - top) / height) * (BAND_MAX - BAND_MIN) + BAND_MIN).coerceIn(BAND_MIN, BAND_MAX)

    /** The handle's y for a band value inside the track. */
    fun yFromBandValue(value: Float, top: Float, height: Float): Float =
        top + (1f - (value - BAND_MIN) / (BAND_MAX - BAND_MIN)) * height
}
