// SPDX-License-Identifier: GPL-3.0-or-later
package darkdroid.ui

import kotlin.math.abs
import kotlin.math.cbrt
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.roundToInt

/** The scope shown in the bottom panel; a tap on the panel moves to [next]. */
enum class ScopeMode(val label: String) {
    HISTOGRAM("Histogram"),
    WAVEFORM("Waveform"),
    VECTORSCOPE("Vectorscope (u*v*)"),
    VECTORSCOPE_RYB("Vectorscope (RYB)");

    fun next(): ScopeMode = entries[(ordinal + 1) % entries.size]
}

/**
 * The scopes panel's height in dp. darktable's desktop default `plugins/darkroom/histogram/graphheight` is 180
 * (range 100..300); on a phone the bottom panel gets the taller one, the side-by-side darkroom of a large screen
 * a shorter one.
 */
fun scopePanelHeightDp(sideBySide: Boolean): Int = if (sideBySide) 120 else 150

/** A small ARGB image drawn by the UI as is; row 0 is the top. */
class ScopeImage(val width: Int, val height: Int, val argb: IntArray) {
    operator fun get(x: Int, y: Int): Int = argb[y * width + x]
}

/**
 * All scopes of one displayed preview, computed once per render from its 8-bit sRGB pixels. Like [Histogram] they show
 * what the screen shows; they do not read or change darktable's pipeline.
 */
class Scopes(
    val histogram: Histogram,
    val waveform: ScopeImage,
    val vectorscope: ScopeImage,
    val vectorscopeRange: Float,
    /** Log2(luminance) histograms per luminance-estimator method, for the tone equalizer graph. */
    val toneEqual: Array<IntArray>,
    argb: IntArray,
) {
    private val pixels = argb

    /** The RYB vectorscope (darktable's harmony wheel), computed on first use. */
    val vectorscopeRyb: ScopeImage by lazy { VectorscopeRyb.of(pixels) }

    companion object {
        fun of(argb: IntArray, width: Int, height: Int): Scopes {
            val vectorscope = Vectorscope.of(argb)
            return Scopes(
                Histogram.of(argb), Waveform.of(argb, width, height), vectorscope.image, vectorscope.range,
                ToneEqualGeometry.logEvHistograms(argb), argb,
            )
        }
    }
}

/**
 * RGB waveform: x is the image column (grouped into at most [MAX_COLUMNS]), y the 8-bit value with 255 at the top. Each
 * channel's count is log scaled against the largest count of any channel and written into its own colour channel, so
 * the three overlap additively as in darktable.
 */
object Waveform {
    const val MAX_COLUMNS = 512
    const val LEVELS = 256

    fun of(argb: IntArray, width: Int, height: Int): ScopeImage {
        require(width >= 0 && height >= 0 && argb.size >= width * height) { "pixels do not match $width x $height" }
        val columns = width.coerceIn(1, MAX_COLUMNS)
        val r = IntArray(columns * LEVELS)
        val g = IntArray(columns * LEVELS)
        val b = IntArray(columns * LEVELS)
        for (y in 0 until height) {
            for (x in 0 until width) {
                val p = argb[y * width + x]
                val col = (x.toLong() * columns / width).toInt()
                r[row((p shr 16) and 0xff) * columns + col]++
                g[row((p shr 8) and 0xff) * columns + col]++
                b[row(p and 0xff) * columns + col]++
            }
        }
        val peak = maxOf(r.maxOrNull() ?: 0, g.maxOrNull() ?: 0, b.maxOrNull() ?: 0)
        val out = IntArray(columns * LEVELS) {
            (0xff shl 24) or (level(r[it], peak) shl 16) or (level(g[it], peak) shl 8) or level(b[it], peak)
        }
        return ScopeImage(columns, LEVELS, out)
    }

    private fun row(value: Int) = LEVELS - 1 - value
}

/**
 * Vectorscope in CIELUV u*v* (darktable's default vectorscope space), D65 white in the centre. The scale adapts to the
 * most saturated pixel ([range] is the u*v* distance from the centre to the edge, at least [MIN_RANGE]). Each point
 * takes the hue of the pixels that fall on it, at full value, darkened by its log-scaled count.
 */
object Vectorscope {
    /** Odd, so neutral colours have an exact centre bin. */
    const val SIZE = 255
    const val MIN_RANGE = 20f

    private const val UN = 0.19783000664283f
    private const val VN = 0.46831999493879f
    private val LINEAR = FloatArray(256) {
        val c = it / 255f
        if (c <= 0.04045f) c / 12.92f else ((c + 0.055f) / 1.055f).toDouble().pow(2.4).toFloat()
    }

    class Result(val image: ScopeImage, val range: Float)

    /** u* and v* of one 8-bit sRGB colour. */
    fun uv(r: Int, g: Int, b: Int): Pair<Float, Float> {
        val lr = LINEAR[r]
        val lg = LINEAR[g]
        val lb = LINEAR[b]
        val x = 0.4124564f * lr + 0.3575761f * lg + 0.1804375f * lb
        val y = 0.2126729f * lr + 0.7151522f * lg + 0.0721750f * lb
        val z = 0.0193339f * lr + 0.1191920f * lg + 0.9503041f * lb
        val denominator = x + 15f * y + 3f * z
        if (denominator <= 0f) return 0f to 0f
        val l = if (y > 216f / 24389f) 116f * cbrt(y) - 16f else y * 24389f / 27f
        return 13f * l * (4f * x / denominator - UN) to 13f * l * (9f * y / denominator - VN)
    }

    fun of(argb: IntArray): Result {
        val u = FloatArray(argb.size)
        val v = FloatArray(argb.size)
        var range = MIN_RANGE
        for (i in argb.indices) {
            val p = argb[i]
            val (pu, pv) = uv((p shr 16) and 0xff, (p shr 8) and 0xff, p and 0xff)
            u[i] = pu
            v[i] = pv
            range = max(range, max(abs(pu), abs(pv)))
        }
        val count = IntArray(SIZE * SIZE)
        val sumR = LongArray(SIZE * SIZE)
        val sumG = LongArray(SIZE * SIZE)
        val sumB = LongArray(SIZE * SIZE)
        for (i in argb.indices) {
            val bin = bin(u[i], v[i], range)
            val p = argb[i]
            count[bin]++
            sumR[bin] += ((p shr 16) and 0xff).toLong()
            sumG[bin] += ((p shr 8) and 0xff).toLong()
            sumB[bin] += (p and 0xff).toLong()
        }
        val peak = count.maxOrNull() ?: 0
        val out = IntArray(SIZE * SIZE) { i ->
            val c = count[i]
            if (c == 0) return@IntArray 0xff000000.toInt()
            val brightest = maxOf(sumR[i], sumG[i], sumB[i])
            val shade = level(c, peak)
            fun channel(sum: Long) = if (brightest == 0L) shade else (sum * shade / brightest).toInt()
            (0xff shl 24) or (channel(sumR[i]) shl 16) or (channel(sumG[i]) shl 8) or channel(sumB[i])
        }
        return Result(ScopeImage(SIZE, SIZE, out), range)
    }

    /** The bin of (u*, v*): +u* to the right, +v* up. */
    fun bin(u: Float, v: Float, range: Float): Int {
        val x = ((u / range * 0.5f + 0.5f) * (SIZE - 1)).roundToInt().coerceIn(0, SIZE - 1)
        val y = ((0.5f - v / range * 0.5f) * (SIZE - 1)).roundToInt().coerceIn(0, SIZE - 1)
        return y * SIZE + x
    }
}

/**
 * The RYB vectorscope (darktable's `DT_LIB_HISTOGRAM_VECTORSCOPE_RYB`): a polar plot of the preview's pixels on the
 * RYB hue wheel — angle is the pixel's darktable UCS hue mapped through the Gossett table (see
 * [darkdroid.storage.ColorHarmonizerMath]), radius its UCS chroma. The wheel background is painted in the wheel's
 * hues; pixel counts brighten their bin logarithmically like [Vectorscope]. Angle 0 (RYB red) is at the right,
 * increasing counterclockwise.
 */
object VectorscopeRyb {
    /** Odd, so the centre is an exact bin. */
    const val SIZE = 255
    const val ANGLE_BINS = 360
    const val RADIAL_BINS = 64
    const val MIN_RANGE = 0.05f

    private val LINEAR = FloatArray(256) {
        val c = it / 255f
        if (c <= 0.04045f) c / 12.92f else ((c + 0.055f) / 1.055f).toDouble().pow(2.4).toFloat()
    }

    /** The wheel color per angle bin, computed once (each entry is a gamut-edge search). */
    private val wheel = Array(ANGLE_BINS) { a ->
        darkdroid.storage.ColorHarmonizerMath.hueToSrgb(
            darkdroid.storage.ColorHarmonizerMath.rybToUcs(a / ANGLE_BINS.toFloat()),
        )
    }

    fun of(argb: IntArray): ScopeImage {
        val count = LongArray(ANGLE_BINS * RADIAL_BINS)
        var range = MIN_RANGE
        val hue = FloatArray(argb.size)
        val chroma = FloatArray(argb.size)
        for (i in argb.indices) {
            val p = argb[i]
            val (h, c) = darkdroid.storage.ColorHarmonizerMath.linearRgbToUcsHueChroma(
                LINEAR[(p shr 16) and 0xff], LINEAR[(p shr 8) and 0xff], LINEAR[p and 0xff],
            )
            hue[i] = h
            chroma[i] = c
            range = max(range, c)
        }
        for (i in argb.indices) {
            val a = (darkdroid.storage.ColorHarmonizerMath.ucsToRyb(hue[i]) * ANGLE_BINS).toInt() % ANGLE_BINS
            val r = (chroma[i] / range * (RADIAL_BINS - 1)).roundToInt().coerceIn(0, RADIAL_BINS - 1)
            count[a * RADIAL_BINS + r]++
        }
        val peak = (count.maxOrNull() ?: 0L).toInt()
        val half = (SIZE - 1) / 2f
        val out = IntArray(SIZE * SIZE) { idx ->
            val x = idx % SIZE - half
            val y = half - idx / SIZE
            val dist = kotlin.math.sqrt(x * x + y * y) / half
            if (dist > 1f) return@IntArray 0xff000000.toInt()
            var ang = kotlin.math.atan2(y, x) / (2.0 * kotlin.math.PI)
            if (ang < 0.0) ang += 1.0
            val a = (ang * ANGLE_BINS).toInt() % ANGLE_BINS
            val r = (dist * (RADIAL_BINS - 1)).roundToInt().coerceIn(0, RADIAL_BINS - 1)
            val c = count[a * RADIAL_BINS + r]
            val wheel = wheel[a]
            val shade = if (c == 0L) 0.12f else 0.12f + 0.88f * level(c.toInt(), peak) / 255f
            val red = (wheel[0] * shade * 255f).roundToInt().coerceIn(0, 255)
            val green = (wheel[1] * shade * 255f).roundToInt().coerceIn(0, 255)
            val blue = (wheel[2] * shade * 255f).roundToInt().coerceIn(0, 255)
            (0xff shl 24) or (red shl 16) or (green shl 8) or blue
        }
        return ScopeImage(SIZE, SIZE, out)
    }
}

/** 0..255, logarithmic in [count] against [peak]. */
private fun level(count: Int, peak: Int): Int =
    if (count <= 0 || peak <= 0) 0 else (255.0 * ln(1.0 + count) / ln(1.0 + peak)).roundToInt().coerceIn(0, 255)
