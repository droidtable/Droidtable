// SPDX-License-Identifier: GPL-3.0-or-later
package droidtable.storage

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.pow

/**
 * Desktop darktable 5.6.2's built-in presets (each module's `init_presets`) for modules that use the generic card:
 * the card shows them in a "presets" dropdown (the app has no preset menu of its own) and applies a preset's params
 * as one batch of field edits ([droidtable.ui.DarkroomModel.applyPreset]). Only the params are applied; desktop's
 * presets also carry a blend colorspace, which for these modules equals the default the app already writes. The
 * contrast equalizer keeps its presets with its graph editor ([droidtable.ui.AtrousEditor.PRESETS]). rgb curve's presets
 * carry desktop's display-referred RGB blend colorspace; the app applies their params with the workflow's default blend.
 */
object ModulePresets {
    class Preset(val name: String, val params: ByteArray)

    /** The presets of [operation] in desktop's order (empty: none). */
    fun of(operation: String): List<Preset> = when (operation) {
        "diffuse" -> DIFFUSE
        "rgbcurve" -> RGB_CURVE
        else -> emptyList()
    }

    @Suppress("LongParameterList")
    private fun diffuse(
        name: String, iterations: Int, radiusCenter: Int, radius: Int,
        first: Float, second: Float, third: Float, fourth: Float,
        a1: Float, a2: Float, a3: Float, a4: Float,
        sharpness: Float, regularization: Float, varianceThreshold: Float, threshold: Float,
    ) = Preset(
        name,
        ByteBuffer.allocate(ModuleLayouts.DF_SIZE).order(ByteOrder.LITTLE_ENDIAN)
            .putInt(0, iterations).putFloat(4, sharpness).putInt(8, radius).putFloat(12, regularization)
            .putFloat(16, varianceThreshold).putFloat(20, a1).putFloat(24, a2).putFloat(28, a3).putFloat(32, a4)
            .putFloat(36, threshold).putFloat(40, first).putFloat(44, second).putFloat(48, third).putFloat(52, fourth)
            .putInt(56, radiusCenter).array(),
    )

    /** diffuse.c init_presets, in its order. */
    private val DIFFUSE: List<Preset> by lazy {
        listOf(
            diffuse("lens deblur | soft", 8, 0, 8, -0.25f, 0.125f, -0.50f, 0.25f, 1f, 0f, 1f, 0f, 0f, 3f, 1f, 0f),
            diffuse("lens deblur | medium", 16, 0, 10, -0.25f, 0.125f, -0.50f, 0.25f, 1f, 0f, 1f, 0f, 0f, 3f, 1f, 0f),
            diffuse("lens deblur | hard", 24, 0, 12, -0.25f, 0.125f, -0.50f, 0.25f, 1f, 0f, 1f, 0f, 0f, 3f, 1f, 0f),
            diffuse("dehaze | default", 10, 0, 512, -0.20f, 0.10f, -0.20f, 0.10f, 2f, 0f, 2f, 0f, 0f, 2.5f, 0.25f, 0f),
            diffuse("dehaze | extra contrast", 10, 0, 512, -0.20f, 0.10f, -0.20f, 0.10f, 2f, 0f, 2f, 0f, 0.007f, 1f, 0.25f, 0f),
            diffuse("denoise | fine", 32, 2, 1, 0.06f, 0f, 0.06f, 0f, 2f, 0f, 2f, 0f, 0f, 4f, -0.25f, 0f),
            diffuse("denoise | medium", 32, 4, 3, 0.05f, 0f, 0.05f, 0f, 2f, 0f, 2f, 0f, 0f, 4f, -0.25f, 0f),
            diffuse("denoise | coarse", 32, 8, 6, 0.04f, 0f, 0.04f, 0f, 2f, 0f, 2f, 0f, 0f, 4f, -0.25f, 0f),
            diffuse("surface blur", 2, 0, 32, 1f, 1f, 1f, 1f, 4f, 4f, 4f, 4f, 0f, 4f, 0f, 0f),
            diffuse("artistic effects | bloom", 1, 0, 32, 0.5f, 0.5f, 0.5f, 0.5f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f),
            diffuse("sharpen demosaicing | no AA filter", 1, 0, 4, -0.25f, -0.25f, -0.25f, -0.25f, 1f, 1f, 1f, 1f, 0f, 1f, 0f, 0f),
            diffuse("sharpen demosaicing | AA filter", 1, 0, 8, -0.25f, -0.25f, -0.25f, -0.25f, 1f, 1f, 1f, 1f, 0f, 1f, 0f, 0f),
            diffuse("artistic effects | simulate watercolor", 4, 0, 64, 0f, 0f, 0.5f, 0.5f, 0f, 0f, 4f, 4f, 0f, 2f, 0f, 0f),
            diffuse("artistic effects | simulate line drawing", 50, 0, 64, -1f, -1f, -1f, -1f, -5f, -5f, -5f, -5f, 0f, 4f, 0f, 0f),
            diffuse("local contrast | normal", 10, 512, 384, -0.50f, 0f, 0f, -0.50f, -2.5f, 0f, 0f, -2.5f, 0f, 1f, 1f, 0f),
            diffuse("local contrast | fine", 5, 0, 170, -0.15f, 0.05f, 0.05f, -0.15f, 10f, 0f, 0f, 10f, 0f, 2f, 0f, 0f),
            diffuse("inpaint highlights", 32, 0, 4, 0f, 0f, 0f, 0.5f, 0f, 0f, 0f, 2f, 0f, 0f, 0f, 1.41f),
            diffuse("sharpness | fast", 1, 0, 128, 0f, 0f, -0.50f, 0f, 0f, 0f, 5f, 0f, 0f, 0.25f, 0.25f, 0f),
            diffuse("sharpness | normal", 3, 0, 3, 0.0065f, -0.25f, -0.25f, -0.2774f, 1f, 1f, 1f, 1f, 0f, 2.94f, 0f, 0f),
            diffuse("sharpness | strong", 6, 0, 3, 0.0065f, -0.25f, -0.25f, -0.2774f, 1f, 1f, 1f, 1f, 0f, 2.15f, 0.22f, 0f),
            diffuse("local contrast | fast", 1, 512, 512, 0f, 0f, -0.50f, 0f, 0f, 0f, 5f, 0f, 0f, 0.01f, 0.05f, 0f),
        )
    }

    /** rgbcurve.c init_presets, in its order: R (the linked curve) varies, G and B stay the 7-node identity. */
    private val RGB_CURVE: List<Preset> by lazy {
        val linearAb = floatArrayOf(0.0f, 0.08f, 0.3f, 0.5f, 0.7f, 0.92f, 1.0f)
        val linearL = floatArrayOf(0.0f, 0.08f, 0.17f, 0.50f, 0.83f, 0.92f, 1.0f)
        val rx = FloatArray(7)
        val ry = FloatArray(7)
        var rNodes = 6
        var rType = 0
        val out = ArrayList<Preset>()
        fun add(name: String) {
            val b = ByteBuffer.allocate(ModuleLayouts.RC_SIZE).order(ByteOrder.LITTLE_ENDIAN)
            for (k in 0 until 7) {
                b.putFloat(k * 8, rx[k]).putFloat(k * 8 + 4, ry[k])
                for (ch in 1..2) b.putFloat((ch * 20 + k) * 8, linearAb[k]).putFloat((ch * 20 + k) * 8 + 4, linearAb[k])
            }
            // curve_num_nodes, curve_type (R: cubic spline or monotonic, G/B cubic spline), linked, compensate, luminance
            b.putInt(480, rNodes).putInt(484, 7).putInt(488, 7).putInt(492, rType).putInt(496, 0).putInt(500, 0)
                .putInt(504, 0).putInt(508, 1).putInt(512, 1)
            out += Preset(name, b.array())
        }
        fun linear() = linearL.forEachIndexed { k, v -> rx[k] = v; ry[k] = v }
        fun contrast(a: Float, b: Float) {
            linear()
            ry[1] -= a; ry[2] -= b; ry[4] += b; ry[5] += a
        }
        fun gamma22() {
            for (k in 1 until 6) rx[k] = rx[k].toDouble().pow(2.2f.toDouble()).toFloat()
            for (k in 1 until 6) ry[k] = ry[k].toDouble().pow(2.2f.toDouble()).toFloat()
        }
        floatArrayOf(0.000000f, 0.003862f, 0.076613f, 0.169355f, 0.774194f, 1.000000f).copyInto(rx)
        floatArrayOf(0.000000f, 0.007782f, 0.156182f, 0.290352f, 0.773852f, 1.000000f).copyInto(ry)
        add("contrast | compression")
        rNodes = 7
        linear(); add("linear (gamma 1.0)")
        contrast(0.020f, 0.030f); add("contrast | medium (linear)")
        contrast(0.040f, 0.060f); add("contrast | high (linear)")
        contrast(0.020f, 0.030f); gamma22(); add("contrast | medium (gamma 2.2)")
        contrast(0.040f, 0.060f); gamma22(); add("contrast | high (gamma 2.2)")
        rType = 2
        linear()
        for (k in 1 until 6) ry[k] = linearL[k] * linearL[k]
        add("non-contrast curve | gamma 2.0")
        for (k in 1 until 6) ry[k] = kotlin.math.sqrt(linearL[k])
        add("non-contrast curve | gamma 0.5")
        for (k in 1 until 6) ry[k] = kotlin.math.ln(linearL[k] + 1.0f) / kotlin.math.ln(2.0f)
        add("non-contrast curve | logarithm (base 2)")
        for (k in 1 until 6) ry[k] = 2.0f.toDouble().pow(linearL[k].toDouble()).toFloat() - 1.0f
        add("non-contrast curve | exponential (base 2)")
        out
    }
}
