// SPDX-License-Identifier: GPL-3.0-or-later
package darkdroid.ui

import kotlin.math.ln

/**
 * RGB histogram of the displayed preview. It counts the 8-bit display values of the rendered preview, so it shows what
 * the screen shows; it is not darktable's pipeline histogram and does not touch processing.
 */
class Histogram private constructor(val red: IntArray, val green: IntArray, val blue: IntArray) {
    val bins: Int get() = red.size

    /** The highest count in any channel; 0 for an empty image. */
    val peak: Int = maxOf(red.maxOrNull() ?: 0, green.maxOrNull() ?: 0, blue.maxOrNull() ?: 0)

    /**
     * Bar heights in 0..1 for [channel], scaled logarithmically against [peak] like darktable's default histogram, so
     * small counts stay visible next to a large peak.
     */
    fun heights(channel: Channel): FloatArray {
        val counts = when (channel) {
            Channel.RED -> red
            Channel.GREEN -> green
            Channel.BLUE -> blue
        }
        if (peak == 0) return FloatArray(bins)
        val top = ln(1.0 + peak)
        return FloatArray(bins) { (ln(1.0 + counts[it]) / top).toFloat() }
    }

    enum class Channel { RED, GREEN, BLUE }

    companion object {
        const val BINS = 256

        /** Counts packed ARGB pixels (as from `Bitmap.getPixels`); alpha is ignored. */
        fun of(argb: IntArray): Histogram {
            val r = IntArray(BINS)
            val g = IntArray(BINS)
            val b = IntArray(BINS)
            for (p in argb) {
                r[(p shr 16) and 0xff]++
                g[(p shr 8) and 0xff]++
                b[p and 0xff]++
            }
            return Histogram(r, g, b)
        }
    }
}

/** Which Darkroom panels the menubar has switched on (all start off) and which scope the bottom panel shows. */
data class DarkroomPanels(
    val histogram: Boolean = false,
    val modules: Boolean = false,
    val history: Boolean = false,
    val scope: ScopeMode = ScopeMode.HISTOGRAM,
) {
    fun toggleHistogram() = copy(histogram = !histogram)
    /** The module panel and the history panel replace each other. */
    fun toggleModules() = copy(modules = !modules, history = false)
    fun toggleHistory() = copy(history = !history, modules = false)
    fun nextScope() = copy(scope = scope.next())
}
