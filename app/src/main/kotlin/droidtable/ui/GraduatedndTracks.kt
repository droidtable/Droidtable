// SPDX-License-Identifier: GPL-3.0-or-later
package droidtable.ui

/**
 * The graduated density card's slider tracks as darktable paints them (graduatednd.c gui_init): the hue slider is a
 * rainbow with stops at 0, .166, .322, .498, .664, .830 and 1, the saturation slider runs from dark grey (0.2) to the
 * fully saturated current hue (_update_saturation_slider_end_color: hsl2rgb(hue, 1, 0.5)). Positions are fractions of
 * the slider (both fields span 0..1); colors are linear 0..1 RGB triples.
 *
 * Pure JVM logic; JVM-tested in GraduatedndTest.
 */
object GraduatedndTracks {
    val HUE_STOPS: List<Pair<Float, FloatArray>> = listOf(
        0f to floatArrayOf(1f, 0f, 0f),
        0.166f to floatArrayOf(1f, 1f, 0f),
        0.322f to floatArrayOf(0f, 1f, 0f),
        0.498f to floatArrayOf(0f, 1f, 1f),
        0.664f to floatArrayOf(0f, 0f, 1f),
        0.830f to floatArrayOf(1f, 0f, 1f),
        1f to floatArrayOf(1f, 0f, 0f),
    )

    /** The saturation track for the current [hue] (0..1). */
    fun saturationStops(hue: Float): List<Pair<Float, FloatArray>> =
        listOf(0f to floatArrayOf(0.2f, 0.2f, 0.2f), 1f to hsl2rgb(hue, 1f, 0.5f))

    /** darktable's hsl2rgb (common/colorspaces.h; its hue2rgb works on the hue pre-scaled to 0..6). */
    fun hsl2rgb(h: Float, s: Float, l: Float): FloatArray {
        val m2 = if (l < 0.5f) l * (1f + s) else l + s - l * s
        val m1 = 2f * l - m2
        return floatArrayOf(hue2rgb(m1, m2, h + 1f / 3f), hue2rgb(m1, m2, h), hue2rgb(m1, m2, h - 1f / 3f))
    }

    private fun hue2rgb(m1: Float, m2: Float, hue: Float): Float {
        var h = hue
        if (h < 0f) h += 1f else if (h > 1f) h -= 1f
        return when {
            h < 1f / 6f -> m1 + (m2 - m1) * h * 6f
            h < 0.5f -> m2
            h < 2f / 3f -> m1 + (m2 - m1) * (2f / 3f - h) * 6f
            else -> m1
        }
    }
}
