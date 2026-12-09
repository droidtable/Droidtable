// SPDX-License-Identifier: GPL-3.0-or-later
package droidtable.storage

import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Desktop darktable 5.6.2's built-in presets (each module's `init_presets`) for modules that use the generic card:
 * the card shows them in a "presets" dropdown (the app has no preset menu of its own) and applies a preset's params
 * as one batch of field edits ([droidtable.ui.DarkroomModel.applyPreset]). Only the params are applied; desktop's
 * presets also carry a blend colorspace, which for these modules equals the default the app already writes. The
 * contrast equalizer keeps its presets with its graph editor ([droidtable.ui.AtrousEditor.PRESETS]).
 */
object ModulePresets {
    class Preset(val name: String, val params: ByteArray)

    /** The presets of [operation] in desktop's order (empty: none). */
    fun of(operation: String): List<Preset> = when (operation) {
        "diffuse" -> DIFFUSE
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
}
