// SPDX-License-Identifier: GPL-3.0-or-later
package darkdroid.ui

/**
 * 3x3 color matrices for the GUI color math (JVM-tested through ColorEqualizerTest). The sRGB profile is built like
 * darktable's lcms `cmsCreateRGBProfile`: D65 primaries, colorants Bradford-adapted to the D50 PCS.
 */
object ColorMatrices {
    private val BRADFORD = arrayOf(
        doubleArrayOf(0.8951, 0.2664, -0.1614),
        doubleArrayOf(-0.7502, 1.7135, 0.0367),
        doubleArrayOf(0.0389, -0.0685, 1.0296),
    )
    /** The D50 white point (XYZ, Y = 1) of the ICC profile connection space. */
    val D50 = doubleArrayOf(0.9642, 1.0, 0.8249)
    private val SRGB = arrayOf(doubleArrayOf(0.64, 0.33), doubleArrayOf(0.30, 0.60), doubleArrayOf(0.15, 0.06))

    fun xyToXYZ(x: Double, y: Double) = doubleArrayOf(x / y, 1.0, (1.0 - x - y) / y)

    /** The sRGB profile's colorant matrix: linear sRGB -> XYZ D50 (rows X, Y, Z; columns R, G, B). */
    fun srgbToXyzD50(): Array<DoubleArray> {
        val d65 = xyToXYZ(0.31271, 0.32902)
        return matMul(adaptation(d65, D50), rgbToXyz(SRGB, d65))
    }

    /** lcms' Bradford chromatic adaptation from white [from] to white [to] (XYZ). */
    fun adaptation(from: DoubleArray, to: DoubleArray): Array<DoubleArray> {
        val src = mul(BRADFORD, from)
        val dst = mul(BRADFORD, to)
        val diag = Array(3) { r -> DoubleArray(3) { c -> if (r == c) dst[r] / src[r] else 0.0 } }
        return matMul(invert(BRADFORD), matMul(diag, BRADFORD))
    }

    /** RGB -> XYZ for [primaries] (xy) and [white] (XYZ, Y = 1), Lindbloom's construction. */
    fun rgbToXyz(primaries: Array<DoubleArray>, white: DoubleArray): Array<DoubleArray> {
        val p = Array(3) { r -> DoubleArray(3) { c -> xyToXYZ(primaries[c][0], primaries[c][1])[r] } }
        val s = mul(invert(p), white)
        return Array(3) { r -> DoubleArray(3) { c -> p[r][c] * s[c] } }
    }

    fun mul(m: Array<DoubleArray>, v: DoubleArray) = DoubleArray(3) { r -> m[r][0] * v[0] + m[r][1] * v[1] + m[r][2] * v[2] }

    fun matMul(a: Array<DoubleArray>, b: Array<DoubleArray>) =
        Array(3) { r -> DoubleArray(3) { c -> (0..2).sumOf { k -> a[r][k] * b[k][c] } } }

    fun invert(m: Array<DoubleArray>): Array<DoubleArray> {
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

    fun toDouble(m: Array<FloatArray>) = Array(3) { r -> DoubleArray(3) { c -> m[r][c].toDouble() } }
    fun toFloat(m: Array<DoubleArray>) = Array(3) { r -> FloatArray(3) { c -> m[r][c].toFloat() } }
}
