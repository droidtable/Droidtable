// SPDX-License-Identifier: GPL-3.0-or-later
package droidtable.ui

import kotlin.math.min
import kotlin.math.roundToInt

/**
 * The retouch module's wavelet scales (darktable 5.6.2 retouch.c "wavelet decompose" section and common/dwt.c):
 * the limits of number of scales / current scale / merge from, the decompose bar's boxes, colours, indicator lines and
 * touch targets, and dwt.c's image-size and zoom rules. Pure JVM logic (RetouchScalesTest, golden-tested against the
 * compiled dwt.c functions); the bar is drawn by RetouchScreens.kt.
 */
object RetouchScales {
    /** RETOUCH_MAX_SCALES: the detail scales 1..15. */
    const val MAX_SCALES = 15

    /** RETOUCH_NO_SCALES: the bar's boxes — original (0), the detail scales and the residual. */
    const val BOXES = MAX_SCALES + 2

    /** RT_WDBAR_INSET: the bar's side inset and the slider bands, as a share of its height. */
    const val INSET = 0.2f

    /** The number of scales after rt_num_scales_update (0..15). */
    fun clampNumScales(n: Int) = n.coerceIn(0, MAX_SCALES)

    /** The current scale after rt_curr_scale_update: 0 original .. 16 (the residual box of 15 scales). */
    fun clampCurrScale(c: Int) = c.coerceIn(0, MAX_SCALES + 1)

    /** Merge from after rt_merge_from_scale_update: 0 (off) .. the number of scales. */
    fun clampMergeFrom(m: Int, numScales: Int) = m.coerceIn(0, numScales)

    /** What one box of the bar stands for (rt_wdbar_draw's background colours). */
    enum class Box(val grey: Float) {
        ORIGINAL(0.1f),
        INACTIVE(0.15f),
        ACTIVE(0.35f),
        MERGED(0.5f),
        RESIDUAL(0.8f),
    }

    /** rt_wdbar_draw: box [i] for [numScales] scales merged from [mergeFrom]. */
    fun box(i: Int, numScales: Int, mergeFrom: Int): Box = when {
        i == 0 -> Box.ORIGINAL
        i == numScales + 1 -> Box.RESIDUAL
        i in mergeFrom..numScales && mergeFrom > 0 -> Box.MERGED
        i <= numScales -> Box.ACTIVE
        else -> Box.INACTIVE
    }

    /** The current-scale dot's grey: active on a merged scale, the merge colour otherwise (rt_wdbar_draw). */
    fun dotGrey(currScale: Int, numScales: Int, mergeFrom: Int): Float =
        if (currScale in mergeFrom..numScales && mergeFrom > 0) Box.ACTIVE.grey else Box.MERGED.grey

    /** The top line: a detail scale that is visible at the current zoom ([firstVisible] from [firstScaleVisible]). */
    fun visibleAtZoom(i: Int, numScales: Int, firstVisible: Int): Boolean {
        val first = if (firstVisible > 0) firstVisible else MAX_SCALES
        return i >= first && i <= numScales
    }

    /** What a touch on the bar targets: the merge-from band on top, the number-of-scales band at the bottom, a box. */
    sealed class Target {
        data class MergeFrom(val scale: Int) : Target()
        data class NumScales(val scale: Int) : Target()
        data class Scale(val scale: Int) : Target()
    }

    /**
     * rt_wdbar_motion_notify's geometry for a bar of [width] x [height] pixels with line width [lw]: the x position
     * selects a box (the side insets clamp to the first/last one), y the band — on or above `3 lw + inset` the top
     * slider (merge from), on or below `height - (3 lw + inset)` the bottom slider (number of scales).
     */
    fun target(x: Float, y: Float, width: Float, height: Float, lw: Float): Target {
        val inset = (INSET * height).roundToInt().toFloat()
        val boxW = (width - 2f * inset) / BOXES
        val mx = (x - inset).coerceIn(0f, width - 2f * inset - 1f)
        val scale = (mx / boxW).toInt()
        val sh = 3f * lw + inset
        return when {
            y <= sh -> Target.MergeFrom(scale)
            y >= height - sh -> Target.NumScales(scale)
            else -> Target.Scale(scale)
        }
    }

    /**
     * dwt.c `_get_max_scale`: the largest number of scales an image of [width] x [height] (full resolution) supports at
     * [previewScale] — the smallest edge must reach 2^scales. Float arithmetic as in C (unsigned shifts, float products).
     */
    fun maxScale(width: Int, height: Int, previewScale: Float): Int {
        var maxScale = 0
        var size = min(width, height).toLong() and 0xFFFFFFFFL
        size = size shr 1
        var sizeTmp = size.toFloat() * previewScale
        while (sizeTmp > 0f) {
            size = size shr 1
            sizeTmp = size.toFloat() * previewScale
            maxScale++
        }
        val full = (min(width, height).toLong() and 0xFFFFFFFFL).toFloat()
        while (maxScale > 0 && (1 shl maxScale).toFloat() * previewScale >= full) maxScale--
        return maxScale
    }

    /**
     * dwt.c `_first_scale_visible`: the first detail scale whose wavelet radius is at least one pixel at
     * [previewScale] (`sc = 1 << lev; sc *= preview_scale` truncates to int), 0 when none of [numScales] is.
     */
    fun firstScaleVisible(numScales: Int, previewScale: Float): Int {
        for (lev in 0 until numScales) {
            val sc = ((1 shl lev).toFloat() * previewScale).toInt()
            if (sc > 0) return lev + 1
        }
        return 0
    }

    /** The label under the bar (rt_update_wd_bar_labels plus the scale names of the per-shape menu). */
    fun scaleName(scale: Int, numScales: Int): String = when {
        scale == 0 -> "original"
        scale > numScales -> "residual"
        else -> "scale $scale"
    }
}
