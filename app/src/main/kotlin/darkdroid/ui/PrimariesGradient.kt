// SPDX-License-Identifier: GPL-3.0-or-later
package darkdroid.ui

import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin

/**
 * The colors of the rgb primaries module's slider tracks, ported from darktable 5.6.2 primaries.c
 * (`_paint_hue_slider`, `_paint_purity_slider`, `_rotated_primary_to_display_RGB`) and custom_primaries.c
 * (`dt_rotate_and_scale_primary`).
 *
 * Assumes darktable's default linear Rec2020 work profile and an sRGB display. Like darktable's lcms-built profiles,
 * the primaries and white point are the D50-adapted (Bradford) colorants, so a hue rotation happens around D50 in xy.
 * Colors are sRGB-encoded r, g, b in 0..1.
 */
object PrimariesGradient {
    /** Stops per track, as darktable's `DT_BAUHAUS_SLIDER_MAX_STOPS`. */
    const val STOPS = 20

    private val BRADFORD = arrayOf(
        doubleArrayOf(0.8951, 0.2664, -0.1614),
        doubleArrayOf(-0.7502, 1.7135, 0.0367),
        doubleArrayOf(0.0389, -0.0685, 1.0296),
    )
    private val D50 = doubleArrayOf(0.9642, 1.0, 0.8249)
    private val D65 = xyToXYZ(0.31271, 0.32902)
    private val REC2020 = arrayOf(doubleArrayOf(0.708, 0.292), doubleArrayOf(0.170, 0.797), doubleArrayOf(0.131, 0.046))
    private val SRGB = arrayOf(doubleArrayOf(0.64, 0.33), doubleArrayOf(0.30, 0.60), doubleArrayOf(0.15, 0.06))

    /** lcms' D65 -> D50 adaptation, applied to the profiles' colorants. */
    private val ADAPT = adaptation(D65, D50)

    /** The work profile's D50-adapted primaries and white point in xy, as darktable reads them from the ICC tags. */
    private val WORK_PRIMARIES = REC2020.map { xy -> toXy(mul(ADAPT, xyToXYZ(xy[0], xy[1]))) }
    private val WHITE = toXy(D50)

    /** XYZ (D50) -> linear sRGB: the inverse of the sRGB profile's D50-adapted colorant matrix. */
    private val XYZ_TO_SRGB = invert(matMul(ADAPT, rgbToXyz(SRGB, D65)))

    /**
     * The track of a hue slider rotating [primary] (0 red, 1 green, 2 blue; the tint hue uses red): darktable's
     * stops over the hard range [hardMin]..[hardMax] (radians), shown on the [visible] range (positions 0..1).
     */
    fun hueStops(
        primary: Int, hardMin: Float, hardMax: Float, visible: ClosedFloatingPointRange<Float>,
    ): List<Pair<Float, FloatArray>> = window(
        (0 until STOPS).map { i ->
            val stop = i / (STOPS - 1f)
            stop to encode(rotatedPrimary(primary, (hardMin + stop * (hardMax - hardMin)).toDouble(), 0.4))
        },
        hardMin, hardMax, visible,
    )

    /**
     * The track of a purity slider: white to [primary] rotated by [hue]. [saturation] is darktable's: full color is
     * reached at purity `hardMin + (1 - hardMin) / saturation`.
     */
    fun purityStops(
        primary: Int, hue: Float, saturation: Float, hardMin: Float, hardMax: Float,
        visible: ClosedFloatingPointRange<Float>,
    ): List<Pair<Float, FloatArray>> {
        val color = rotatedPrimary(primary, hue.toDouble(), 0.0)
        return window(
            (0 until STOPS).map { i ->
                val stop = i / (STOPS - 1f)
                val t = min(hardMin + stop * saturation * (hardMax - hardMin), 1f).toDouble()
                stop to encode(DoubleArray(3) { c -> 1.0 - t + t * color[c] })
            },
            hardMin, hardMax, visible,
        )
    }

    /**
     * Bauhaus draws the stops of the hard range zoomed to the soft range (`(pos - offset) / zoom`), interpolating
     * the encoded colors linearly. This keeps the stops inside the [visible] range and adds the interpolated ends.
     */
    internal fun window(
        stops: List<Pair<Float, FloatArray>>, hardMin: Float, hardMax: Float, visible: ClosedFloatingPointRange<Float>,
    ): List<Pair<Float, FloatArray>> {
        val span = visible.endInclusive - visible.start
        if (span <= 0f) {
            val c = colorAt(stops, (visible.start - hardMin) / (hardMax - hardMin))
            return listOf(0f to c, 1f to c)
        }
        val zoom = span / (hardMax - hardMin)
        val offset = (visible.start - hardMin) / (hardMax - hardMin)
        val inside = stops.map { (p, c) -> (p - offset) / zoom to c }.filter { it.first > 0f && it.first < 1f }
        return listOf(0f to colorAt(stops, offset)) + inside + (1f to colorAt(stops, offset + zoom))
    }

    private fun colorAt(stops: List<Pair<Float, FloatArray>>, pos: Float): FloatArray {
        if (pos <= stops.first().first) return stops.first().second
        val i = stops.indexOfFirst { it.first >= pos }
        if (i < 0) return stops.last().second
        val (p0, c0) = stops[i - 1]
        val (p1, c1) = stops[i]
        val t = (pos - p0) / (p1 - p0)
        return FloatArray(3) { c -> c0[c] + t * (c1[c] - c0[c]) }
    }

    /** `_rotated_primary_to_display_RGB`: the primary rotated by [angle], in linear sRGB normalized to max 1. */
    internal fun rotatedPrimary(primary: Int, angle: Double, desaturate: Double): DoubleArray {
        val p = WORK_PRIMARIES[primary]
        val a = atan2(p[1] - WHITE[1], p[0] - WHITE[0]) + angle
        val d = distanceToEdge(cos(a), sin(a))
        val x = WHITE[0] + d * cos(a)
        val y = WHITE[1] + d * sin(a)
        val rgb = mul(XYZ_TO_SRGB, doubleArrayOf(x / y, 1.0, (1.0 - x - y) / y))
        val offset = -min(rgb.min(), 0.0) + desaturate
        for (c in 0..2) rgb[c] += offset
        val displayOffset = -min(rgb.min(), 0.0)
        val scale = 1.0 / (rgb.max() + displayOffset)
        return DoubleArray(3) { c -> scale * (rgb[c] + displayOffset) }
    }

    private fun distanceToEdge(cosA: Double, sinA: Double): Double {
        val (x1, y1) = WHITE[0] to WHITE[1]
        val (x2, y2) = x1 + cosA to y1 + sinA
        var best = Double.MAX_VALUE
        for (i in 0..2) {
            val (x3, y3) = WORK_PRIMARIES[i][0] to WORK_PRIMARIES[i][1]
            val n = WORK_PRIMARIES[(i + 1) % 3]
            val (x4, y4) = n[0] to n[1]
            val den = (x1 - x2) * (y3 - y4) - (x3 - x4) * (y1 - y2)
            if (den == 0.0) continue
            val t = ((x1 - x3) * (y3 - y4) - (x3 - x4) * (y1 - y3)) / den
            if (t >= 0.0 && t < best) best = t
        }
        return best
    }

    /** The sRGB tone response curve. */
    private fun encode(linear: DoubleArray) = FloatArray(3) { c ->
        val v = linear[c].coerceIn(0.0, 1.0)
        (if (v <= 0.0031308) 12.92 * v else 1.055 * v.pow(1 / 2.4) - 0.055).toFloat()
    }

    private fun xyToXYZ(x: Double, y: Double) = doubleArrayOf(x / y, 1.0, (1.0 - x - y) / y)
    private fun toXy(v: DoubleArray): DoubleArray { val s = v.sum(); return doubleArrayOf(v[0] / s, v[1] / s) }

    private fun adaptation(from: DoubleArray, to: DoubleArray): Array<DoubleArray> {
        val src = mul(BRADFORD, from)
        val dst = mul(BRADFORD, to)
        val diag = Array(3) { r -> DoubleArray(3) { c -> if (r == c) dst[r] / src[r] else 0.0 } }
        return matMul(invert(BRADFORD), matMul(diag, BRADFORD))
    }

    /** RGB -> XYZ for [primaries] (xy) and [white] (XYZ, Y = 1), Lindbloom's construction. */
    private fun rgbToXyz(primaries: Array<DoubleArray>, white: DoubleArray): Array<DoubleArray> {
        val p = Array(3) { r -> DoubleArray(3) { c -> xyToXYZ(primaries[c][0], primaries[c][1])[r] } }
        val s = mul(invert(p), white)
        return Array(3) { r -> DoubleArray(3) { c -> p[r][c] * s[c] } }
    }

    private fun mul(m: Array<DoubleArray>, v: DoubleArray) =
        DoubleArray(3) { r -> m[r][0] * v[0] + m[r][1] * v[1] + m[r][2] * v[2] }

    private fun matMul(a: Array<DoubleArray>, b: Array<DoubleArray>) =
        Array(3) { r -> DoubleArray(3) { c -> (0..2).sumOf { k -> a[r][k] * b[k][c] } } }

    private fun invert(m: Array<DoubleArray>): Array<DoubleArray> {
        val (a, b, c) = Triple(m[0][0], m[0][1], m[0][2])
        val (d, e, f) = Triple(m[1][0], m[1][1], m[1][2])
        val (g, h, i) = Triple(m[2][0], m[2][1], m[2][2])
        val det = a * (e * i - f * h) - b * (d * i - f * g) + c * (d * h - e * g)
        return arrayOf(
            doubleArrayOf((e * i - f * h) / det, (c * h - b * i) / det, (b * f - c * e) / det),
            doubleArrayOf((f * g - d * i) / det, (a * i - c * g) / det, (c * d - a * f) / det),
            doubleArrayOf((d * h - e * g) / det, (b * g - a * h) / det, (a * e - b * d) / det),
        )
    }
}
