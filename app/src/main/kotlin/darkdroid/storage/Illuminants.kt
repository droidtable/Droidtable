// SPDX-License-Identifier: GPL-3.0-or-later
package darkdroid.storage

import kotlin.math.atan2
import kotlin.math.cbrt
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * The illuminant math of darktable 5.6.2 that color calibration's GUI uses (`common/illuminants.h`,
 * `common/colorspaces_inline_conversions.h`), ported with the same float formulas so the darkroom writes the same
 * x/y/temperature as the desktop. The camera illuminant ("as shot") needs the raw file and is not available here.
 */
object Illuminants {
    const val PIPE = 0
    const val A = 1
    const val D = 2
    const val E = 3
    const val F = 4
    const val LED = 5
    const val BB = 6
    const val CUSTOM = 7
    const val CAMERA = 10

    const val TEMPERATURE_MIN = 1667f
    const val TEMPERATURE_MAX = 25000f

    private val FLUORESCENT = arrayOf(
        floatArrayOf(0.31310f, 0.33727f), floatArrayOf(0.37208f, 0.37529f), floatArrayOf(0.40910f, 0.39430f),
        floatArrayOf(0.44018f, 0.40329f), floatArrayOf(0.31379f, 0.34531f), floatArrayOf(0.37790f, 0.38835f),
        floatArrayOf(0.31292f, 0.32933f), floatArrayOf(0.34588f, 0.35875f), floatArrayOf(0.37417f, 0.37281f),
        floatArrayOf(0.34609f, 0.35986f), floatArrayOf(0.38052f, 0.37713f), floatArrayOf(0.43695f, 0.40441f),
    )
    private val LEDS = arrayOf(
        floatArrayOf(0.4560f, 0.4078f), floatArrayOf(0.4357f, 0.4012f), floatArrayOf(0.3756f, 0.3723f),
        floatArrayOf(0.3422f, 0.3502f), floatArrayOf(0.3118f, 0.3236f), floatArrayOf(0.4474f, 0.4066f),
        floatArrayOf(0.4557f, 0.4211f), floatArrayOf(0.4560f, 0.4548f), floatArrayOf(0.3781f, 0.3775f),
    )
    private const val D50_X = 0.34567f
    private const val D50_Y = 0.35850f
    private const val D50_U = 0.20915914598542354f
    private const val D50_V = 0.488075320769787f

    /** McCamy-style CCT of a chromaticity (Lee), valid from about 3000 K. */
    fun xyToCct(x: Float, y: Float): Float {
        val n = (x - 0.3366f) / (y - 0.1735f)
        return -949.86315f + 6253.80338f * exp(-n / 0.92159f) + 28.70599f * exp(-n / 0.20039f) +
            0.00004f * exp(-n / 0.07125f)
    }

    /** Daylight locus; (0, -0.275) outside 4000..25000 K like darktable. */
    fun daylightXy(t: Float): FloatArray {
        val x = when {
            t >= 4000f && t <= 7000f -> ((-4.6070e9f / t + 2.9678e6f) / t + 0.09911e3f) / t + 0.244063f
            t > 7000f && t <= 25000f -> ((-2.0064e9f / t + 1.9018e6f) / t + 0.24748e3f) / t + 0.237040f
            else -> 0f
        }
        return floatArrayOf(x, (-3f * x + 2.87f) * x - 0.275f)
    }

    /** Planckian locus; zeros outside 1667..25000 K. */
    fun blackbodyXy(t: Float): FloatArray {
        val x = when {
            t >= 1667f && t <= 4000f -> ((-0.2661239e9f / t - 0.2343589e6f) / t + 0.8776956e3f) / t + 0.179910f
            t > 4000f && t <= 25000f -> ((-3.0258469e9f / t + 2.1070379e6f) / t + 0.2226347e3f) / t + 0.240390f
            else -> 0f
        }
        val y = when {
            t >= 1667f && t <= 2222f -> ((-1.1063814f * x - 1.34811020f) * x + 2.18555832f) * x - 0.20219683f
            t > 2222f && t <= 4000f -> ((-0.9549476f * x - 1.37418593f) * x + 2.09137015f) * x - 0.16748867f
            t > 4000f && t <= 25000f -> ((3.0817580f * x - 5.87338670f) * x + 3.75112997f) * x - 0.37001483f
            else -> 0f
        }
        return floatArrayOf(x, y)
    }

    /** `illuminant_to_xy` without an image: the chromaticity of a standard illuminant, or `null` (custom, camera, out of range). */
    fun toXy(illuminant: Int, temperature: Float, fluo: Int, led: Int): FloatArray? {
        val xy = when (illuminant) {
            PIPE -> floatArrayOf(D50_X, D50_Y)
            E -> floatArrayOf(1f / 3f, 1f / 3f)
            A -> floatArrayOf(0.44757f, 0.40745f)
            F -> FLUORESCENT.getOrNull(fluo)?.copyOf()
            LED -> LEDS.getOrNull(led)?.copyOf()
            D -> daylightXy(temperature).takeIf { it[0] != 0f && it[1] != 0f } ?: blackbodyXy(temperature)
            BB -> blackbodyXy(temperature)
            else -> null
        }
        return xy?.takeIf { it[0] != 0f && it[1] != 0f }
    }

    /** Closest temperature on the Planckian/daylight locus by brute force (65536 samples, like darktable). */
    fun cctReverseLookup(x: Float, y: Float): Float {
        var best = Float.MAX_VALUE
        var bestT = 0f
        val samples = 1 shl 16
        for (i in 0 until samples) {
            val step = (i.toFloat() / (samples - 1).toFloat()).pow(4f)
            val t = TEMPERATURE_MIN + step * (TEMPERATURE_MAX - TEMPERATURE_MIN)
            val xy = if (t >= 4000f) daylightXy(t) else blackbodyXy(t)
            val dx = xy[0] - x
            val dy = xy[1] - y
            val r = sqrt(dx * dx + dy * dy)
            if (r < best) {
                best = r
                bestT = t
            }
        }
        return bestT
    }

    /** The temperature `_check_if_close_to_daylight` commits for illuminants that do not set one. */
    fun closestTemperature(x: Float, y: Float): Float {
        val t = xyToCct(x, y)
        return if (t < 3000f && t > 1667f) cctReverseLookup(x, y) else t
    }

    /** The temperature the custom hue/chroma sliders commit (`_illum_xy_callback`). */
    fun customTemperature(x: Float, y: Float): Float {
        val t = xyToCct(x, y)
        return if (t < 3000f) cctReverseLookup(x, y) else t
    }

    /** Hue (degrees, 0..360) and chroma of an illuminant x/y at Y = 1 (`dt_xyY_to_Lch`). */
    fun hueChroma(x: Float, y: Float): FloatArray {
        val den = -2f * x + 12f * y + 3f
        val u = 4f * x / den
        val v = 9f * y / den
        val l = 116f * cbrt(1f) - 16f
        val us = 13f * l * (u - D50_U)
        val vs = 13f * l * (v - D50_V)
        val c = sqrt(vs * vs + us * us)
        var h = atan2(vs, us)
        if (h < 0f) h += (2.0 * Math.PI).toFloat()
        return floatArrayOf(Math.toDegrees(h.toDouble()).toFloat(), c)
    }

    /** x/y of hue (degrees) and chroma at L = 100 (`dt_Lch_to_xyY`). */
    fun hueChromaToXy(hueDegrees: Float, chroma: Float): FloatArray {
        val h = Math.toRadians(hueDegrees.toDouble()).toFloat()
        val l = 100f
        val us = chroma * cos(h)
        val vs = chroma * sin(h)
        val u = us / (l * 13f) + D50_U
        val v = vs / (l * 13f) + D50_V
        val den = 6f * u - 16f * v + 12f
        return floatArrayOf(9f * u / den, 4f * v / den)
    }
}
