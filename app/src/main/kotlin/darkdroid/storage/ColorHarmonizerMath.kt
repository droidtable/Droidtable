// SPDX-License-Identifier: GPL-3.0-or-later
package darkdroid.storage

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.pow
import kotlin.math.sin

/**
 * The pure math of darktable 5.6.2's color harmonizer (src/iop/colorharmonizer.c, src/common/color_ryb.h,
 * src/common/color_harmony.h, src/common/colorspaces_inline_conversions.h): the UCS↔RYB hue lookup tables the
 * module builds once at load (`_build_hue_luts`) and the harmony-rule sector geometry of the vectorscope guide
 * (`dt_color_harmony_get_sector_angles`). The params store UCS hue fractions [0,1); the GUI shows RYB wheel
 * degrees, like the desktop.
 */
object ColorHarmonizerMath {
    /** darktable's Gossett paint-mixing control points (color_ryb.h `dt_color_ryb_x_vtx`/`y_vtx`). */
    private val RYB_X = floatArrayOf(0f, 1f / 6, 2f / 6, 3f / 6, 4f / 6, 5f / 6, 1f)
    private val RYB_Y = floatArrayOf(0f, 1f / 3, 0.472217f, 0.611105f, 0.715271f, 5f / 6, 1f)

    /** `dt_rgb_hue_to_ryb_hue`: piecewise-linear mapping of an RGB HSV hue [0,1) to the RYB wheel. */
    fun rgbHueToRyb(h: Float): Float {
        val hc = h - floor(h)
        var i = 0
        while (i < 5 && hc >= RYB_X[i + 1]) i++
        val t = (hc - RYB_X[i]) / (RYB_X[i + 1] - RYB_X[i])
        return RYB_Y[i] + t * (RYB_Y[i + 1] - RYB_Y[i])
    }

    private const val L_STAR_RANGE = 2.098883786377f
    private const val L_STAR_UPPER = 2.09885f
    private const val TWO_PI = 6.28318530717958647693f
    private const val PI = 3.14159265358979323846f

    /** `Y_to_dt_UCS_L_star`. */
    fun yToLStar(y: Float): Float {
        val yHat = y.pow(0.631651345306265f)
        return L_STAR_RANGE * yHat / (yHat + 1.12426773749357f)
    }

    /** `dt_UCS_JCH_to_xyY` + `dt_xyY_to_XYZ`: a darktable UCS JCH color as CIE XYZ (D65). */
    fun jchToXyz(j: Float, c: Float, h: Float, lWhite: Float): FloatArray {
        val lStar = (j * lWhite).coerceIn(0f, L_STAR_UPPER)
        val m = if (lStar != 0f) (c * lWhite / (15.932993652962535f * lStar.pow(0.6523997524738018f))).pow(0.8322850678616855f) else 0f
        val uStar = m * cos(h)
        val vStar = m * sin(h)
        val uvStar = floatArrayOf(-5.037522385190711f * uStar - 2.504856328185843f * vStar, 4.760029407436461f * uStar + 2.874012963239247f * vStar)
        val factors = floatArrayOf(1.39656225667f, 1.4513954287f)
        val halves = floatArrayOf(1.49217352929f, 1.52488637914f)
        val uv = FloatArray(2) { -halves[it] * uvStar[it] / (abs(uvStar[it]) - factors[it]) }
        val uf = floatArrayOf(0.167171472114775f, -0.150959086409163f, 0.940254742367f)
        val vf = floatArrayOf(0.141299802443708f, -0.155185060382272f, 1.0f)
        val off = floatArrayOf(-0.00801531300850582f, -0.00843312433578007f, -0.0256325967652889f)
        val xyD = FloatArray(3) { uf[it] * uv[0] + vf[it] * uv[1] + off[it] }
        val div = if (xyD[2] >= 0f) maxOf(Float.MIN_VALUE, xyD[2]) else minOf(-Float.MIN_VALUE, xyD[2])
        val x = xyD[0] / div
        val y = xyD[1] / div
        val bigY = (1.12426773749357f * lStar / (L_STAR_RANGE - lStar)).pow(1.5831518565279648f)
        return floatArrayOf(bigY * x / y, bigY, bigY * (1f - x - y) / y)
    }

    /** `dt_XYZ_to_Rec709_D65` + the sRGB gamma: XYZ (D65) as gamma-encoded sRGB. */
    fun xyzToSrgb(xyz: FloatArray): FloatArray = FloatArray(3) { c ->
        val lin = when (c) {
            0 -> 3.2404542f * xyz[0] - 1.5371385f * xyz[1] - 0.4985314f * xyz[2]
            1 -> -0.9692660f * xyz[0] + 1.8760108f * xyz[1] + 0.0415560f * xyz[2]
            else -> 0.0556434f * xyz[0] - 0.2040259f * xyz[1] + 1.0572252f * xyz[2]
        }
        if (lin <= 0.0031308f) 12.92f * lin else 1.055f * lin.pow(1f / 2.4f) - 0.055f
    }

    /** sRGB gamma to linear (as `Vectorscope.LINEAR`). */
    fun srgbToLinear(c: Float): Float = if (c <= 0.04045f) c / 12.92f else ((c + 0.055f) / 1.055f).pow(2.4f)

    /** `_dt_RGB_2_Hue` on a linear RGB color: the HSV hue in [0,1). */
    fun hcvHue(rgb: FloatArray): Float {
        val min = minOf(rgb[0], rgb[1], rgb[2])
        val max = maxOf(rgb[0], rgb[1], rgb[2])
        val delta = max - min
        if (abs(max) <= 1e-6f || abs(delta) <= 1e-6f) return 0f
        val hue = if (rgb[0] == max) (rgb[1] - rgb[2]) / delta
        else if (rgb[1] == max) 2f + (rgb[2] - rgb[0]) / delta
        else 4f + (rgb[0] - rgb[1]) / delta
        return (hue / 6f) - floor(hue / 6f)
    }

    /** colorharmonizer.c `_find_max_chroma`: the UCS chroma of the sRGB gamut boundary at [hue] (J = 0.65). */
    fun findMaxChroma(hue: Float): Float {
        val lWhite = yToLStar(1f)
        val h = hue * TWO_PI - PI
        var lo = 0f
        var hi = 2f
        repeat(16) {
            val mid = (lo + hi) * 0.5f
            val rgb = xyzToSrgb(jchToXyz(0.65f, mid, h, lWhite))
            if (rgb[0] in 0f..1f && rgb[1] in 0f..1f && rgb[2] in 0f..1f) lo = mid else hi = mid
        }
        return lo
    }

    /** `dt_UCS_JCH_to_sRGB` clamped to the display gamut, the hue given as a UCS fraction [0,1). */
    fun ucsJchToSrgb(j: Float, c: Float, ucsHue: Float): FloatArray {
        val rgb = xyzToSrgb(jchToXyz(j, c, ucsHue * TWO_PI - PI, yToLStar(1f)))
        return FloatArray(3) { rgb[it].coerceIn(0f, 1f) }
    }

    /** colorharmonizer.c `_hue_to_srgb`: a UCS hue [0,1) as display sRGB at mid brightness (85 % of the gamut edge). */
    fun hueToSrgb(hue: Float): FloatArray = ucsJchToSrgb(0.65f, findMaxChroma(hue) * 0.85f, hue)

    /** colorharmonizer.c `_ucs_hue_to_ryb_hue`: a UCS hue through sRGB and HCV to the RYB wheel. */
    fun ucsHueToRybHue(ucs: Float): Float {
        val srgb = hueToSrgb(ucs)
        return rgbHueToRyb(hcvHue(FloatArray(3) { srgbToLinear(srgb[it]) }))
    }

    /** colorharmonizer.c `COLORHARMONIZER_RYB_INVERSE_STEPS` and `_build_hue_luts` / `_hue_lerp`. */
    const val LUT_STEPS = 720

    private fun hueLerp(a: Float, b: Float, t: Float): Float {
        var (x, y) = a to b
        if (y - x > 0.5f) y -= 1f else if (x - y > 0.5f) x -= 1f
        val r = x + t * (y - x)
        return if (r < 0f) r + 1f else r
    }

    private val ucsToRybLut = FloatArray(LUT_STEPS) { i -> ucsHueToRybHue(i / LUT_STEPS.toFloat()) }
    private val rybToUcsLut: FloatArray = FloatArray(LUT_STEPS) { j ->
        val target = j / LUT_STEPS.toFloat()
        var bestDist = 1f
        var bestUcs = 0f
        for (i in 0 until LUT_STEPS) {
            var d = abs(ucsToRybLut[i] - target)
            if (d > 0.5f) d = 1f - d
            if (d < bestDist) { bestDist = d; bestUcs = i / LUT_STEPS.toFloat() }
        }
        bestUcs
    }

    /** colorharmonizer.c `_ucs_to_ryb_fast`: UCS hue fraction to RYB wheel fraction. */
    fun ucsToRyb(ucs: Float): Float {
        val pos = ucs * LUT_STEPS
        val i0 = pos.toInt() % LUT_STEPS
        val i1 = (i0 + 1) % LUT_STEPS
        return hueLerp(ucsToRybLut[i0], ucsToRybLut[i1], pos - pos.toInt())
    }

    /** colorharmonizer.c `_ryb_to_ucs_fast`: RYB wheel fraction to UCS hue fraction. */
    fun rybToUcs(ryb: Float): Float {
        val pos = ryb * LUT_STEPS
        val i0 = pos.toInt() % LUT_STEPS
        val i1 = (i0 + 1) % LUT_STEPS
        return hueLerp(rybToUcsLut[i0], rybToUcsLut[i1], pos - pos.toInt())
    }

    /** The harmony rule enum of colorharmonizer v1 (`dt_iop_colorharmonizer_rule_t`) with its GUI labels. */
    val RULE_CHOICES = listOf(
        "monochromatic", "analogous", "analogous complementary", "complementary", "split complementary",
        "dyad", "triad", "tetrad", "square", "custom",
    )
    const val RULE_CUSTOM = 9
    const val MAX_NODES = 4

    /**
     * color_harmony.h `dt_color_harmony_get_sector_angles`' table: node count and RYB offsets per guide type
     * (index 0 is NONE; the module's rule r uses type r+1).
     */
    private val SECTOR_TABLE = listOf(
        0 to floatArrayOf(0f),
        1 to floatArrayOf(0f / 12f),
        3 to floatArrayOf(-1f / 12f, 0f / 12f, 1f / 12f),
        4 to floatArrayOf(-1f / 12f, 0f / 12f, 1f / 12f, 6f / 12f),
        2 to floatArrayOf(0f / 12f, 6f / 12f),
        3 to floatArrayOf(0f / 12f, 5f / 12f, 7f / 12f),
        2 to floatArrayOf(-1f / 12f, 1f / 12f),
        3 to floatArrayOf(0f / 12f, 4f / 12f, 8f / 12f),
        4 to floatArrayOf(-1f / 12f, 1f / 12f, 5f / 12f, 7f / 12f),
        4 to floatArrayOf(0f / 12f, 3f / 12f, 6f / 12f, 9f / 12f),
    )

    /** The number of harmony nodes [rule] places on the wheel (0 for "custom"). */
    fun nodeCount(rule: Int): Int = if (rule == RULE_CUSTOM) 0 else SECTOR_TABLE.getOrNull(rule + 1)?.first ?: 0

    /** The RYB node angles (fractions of the wheel) of guide [type] rotated by [rotationDeg]. */
    fun sectorAngles(type: Int, rotationDeg: Int): FloatArray {
        val (n, offsets) = SECTOR_TABLE.getOrNull(type) ?: return floatArrayOf()
        val anchor = rotationDeg / 360f
        return FloatArray(n) { i ->
            val a = offsets[i] + anchor
            a - floor(a)
        }
    }

    /**
     * colorharmonizer.c `get_harmony_nodes`: the node hues in UCS fractions for [rule] with [anchorUcs], or the
     * first [customN] of [customUcs] in custom mode.
     */
    fun harmonyNodes(rule: Int, anchorUcs: Float, customUcs: FloatArray? = null, customN: Int = 0): FloatArray {
        if (rule == RULE_CUSTOM) {
            val n = customN.coerceIn(1, MAX_NODES)
            return FloatArray(n) { i -> customUcs?.get(i.coerceAtMost(MAX_NODES - 1)) ?: 0f }
        }
        val rotation = Math.round(ucsToRyb(anchorUcs) * 360f).toInt() % 360
        return sectorAngles(rule + 1, rotation).map { rybToUcs(it) }.toFloatArray()
    }

    /**
     * A linear sRGB color's UCS hue fraction and chroma (for the hue auto-pick and the RYB vectorscope):
     * Rec709→XYZ (D65)→xyY→`xyY_to_dt_UCS_UV`→`dt_UCS_LUV_to_JCH`.
     */
    fun linearRgbToUcsHueChroma(r: Float, g: Float, b: Float): Pair<Float, Float> {
        val x = 0.4124564f * r + 0.3575761f * g + 0.1804375f * b
        val y = 0.2126729f * r + 0.7151522f * g + 0.0721750f * b
        val z = 0.0193339f * r + 0.1191920f * g + 0.9503041f * b
        val sum = x + y + z
        if (sum <= 0f) return 0f to 0f
        val xyY = floatArrayOf(x / sum, y / sum, y)
        val xF = floatArrayOf(-0.783941002840055f, 0.745273540913283f, 0.318707282433486f)
        val yF = floatArrayOf(0.277512987809202f, -0.205375866083878f, 2.16743692732158f)
        val offsets = floatArrayOf(0.153836578598858f, -0.165478376301988f, 0.291320554395942f)
        val uvd = FloatArray(3) { xF[it] * xyY[0] + yF[it] * xyY[1] + offsets[it] }
        val div = if (uvd[2] >= 0f) maxOf(Float.MIN_VALUE, uvd[2]) else minOf(-Float.MIN_VALUE, uvd[2])
        val factors = floatArrayOf(1.39656225667f, 1.4513954287f)
        val halves = floatArrayOf(1.49217352929f, 1.52488637914f)
        val uvStar = FloatArray(2) { c -> factors[c] * (uvd[c] / div) / (abs(uvd[c] / div) + halves[c]) }
        val u = -1.124983854323892f * uvStar[0] - 0.980483721769325f * uvStar[1]
        val v = 1.86323315098672f * uvStar[0] + 1.971853092390862f * uvStar[1]
        // the module stores (JCH hue + pi) / 2pi as the [0,1) fraction (colorharmonizer.c _picked_color_to_hue)
        var h = (atan2(v, u) + PI) / TWO_PI
        if (h >= 1f) h -= 1f
        // dt_UCS_LUV_to_JCH chroma at this color's lightness
        val lStar = yToLStar(y)
        val lWhite = yToLStar(1f)
        val m2 = u * u + v * v
        val c = 15.932993652962535f * lStar.pow(0.6523997524738018f) * m2.pow(0.6007557017508491f) / lWhite
        return h to c
    }

    /** A linear sRGB color's UCS hue fraction (see [linearRgbToUcsHueChroma]). */
    fun linearRgbToUcsHue(r: Float, g: Float, b: Float): Float = linearRgbToUcsHueChroma(r, g, b).first
}
