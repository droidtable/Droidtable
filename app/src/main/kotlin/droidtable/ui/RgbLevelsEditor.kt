// SPDX-License-Identifier: GPL-3.0-or-later
package droidtable.ui

import droidtable.storage.ModuleLayouts

/**
 * The params of darktable 5.6.2's rgb levels (rgblevels v1): the mode ([autoscale]), "preserve colors" and
 * `levels[3][3]` (per channel black, gray and white point; the linked mode uses channel 0). Read from and written back
 * through the [ModuleLayouts.RGB_LEVELS] fields.
 */
class RgbLevelsParams(var autoscale: Int, var preserve: Int, val levels: Array<FloatArray>) {
    fun copy() = RgbLevelsParams(autoscale, preserve, Array(3) { levels[it].copyOf() })

    operator fun get(f: ModuleLayouts.Field): Float = when (f) {
        ModuleLayouts.RL_AUTOSCALE -> autoscale.toFloat()
        ModuleLayouts.RL_PRESERVE -> preserve.toFloat()
        else -> ((f.offset - 8) / 4).let { levels[it / 3][it % 3] }
    }

    /** The fields whose value differs from [before], with this value, in [ModuleLayouts.RGB_LEVELS] order. */
    fun changes(before: RgbLevelsParams): List<Pair<ModuleLayouts.Field, Float>> =
        ModuleLayouts.RGB_LEVELS.filter { get(it) != before[it] }.map { it to get(it) }

    override fun equals(other: Any?): Boolean = other is RgbLevelsParams && changes(other).isEmpty()
    override fun hashCode(): Int = ModuleLayouts.RGB_LEVELS.fold(0) { h, f -> 31 * h + get(f).hashCode() }

    companion object {
        fun read(value: (ModuleLayouts.Field) -> Float) = RgbLevelsParams(
            Math.round(value(ModuleLayouts.RL_AUTOSCALE)),
            Math.round(value(ModuleLayouts.RL_PRESERVE)),
            Array(3) { c -> FloatArray(3) { k -> value(ModuleLayouts.RL_LEVELS[c][k]) } },
        )

        /** rgblevels.c init: black 0, gray 0.5, white 1. */
        fun defaults() = read { it.neutral }
    }
}

/**
 * rgblevels.c's levels area and pickers as pure JVM logic (RgbLevelsEditorTest): the R/G/B tab ([channel]), the handle
 * nearest to the pointer ([handle], `_area_motion_notify_callback`), its drag with `_rgblevels_move_handle`'s limits (the
 * gray point keeps its relative position while black or white move; 0.05 of room between the points), the
 * double-click reset, the black/gray/white pickers (color_picker_apply) and "auto" levels (`_auto_levels`). A finger is
 * desktop's mouse, mapped like the other Droidtable graphs: touching picks the nearest handle (desktop's hover) and a
 * drag moves it, a double-tap resets the channel's levels; the graph redraws while the finger moves and the composable
 * commits one edit when it lifts. Not ported: the scroll wheel nudging a handle by 0.002 (a drag covers it).
 */
class RgbLevelsEditor(params: RgbLevelsParams) {
    companion object {
        val TABS = RgbCurveEditor.TABS
        const val BLACK = 0
        const val GRAY = 1
        const val WHITE = 2
        /** FLT_EPSILON. */
        private const val FLT_EPSILON = 1.1920929e-07f

        /**
         * _rgblevels_move_handle's arithmetic (double constants inside float math, like the C code): moves handle
         * [handle] of [levels] to [newPos] within its limits; moving black or white keeps gray at
         * [dragStartPercentage] between them.
         */
        fun moveHandle(handle: Int, newPos: Float, levels: FloatArray, dragStartPercentage: Float) {
            if (handle < 0 || handle > 2) return
            var minX = 0f
            var maxX = 1f
            val dsp = dragStartPercentage
            when (handle) {
                0 -> {
                    maxX = minOf((levels[2] - (0.05 / dsp)).toFloat(), 1f)
                    maxX = minOf(((levels[2] * (1 - dsp) - 0.05) / (1 - dsp)).toFloat(), maxX)
                }
                1 -> {
                    minX = (levels[0] + 0.05).toFloat()
                    maxX = (levels[2] - 0.05).toFloat()
                }
                2 -> {
                    minX = maxOf(((0.05 / dsp) + levels[0]).toFloat(), 0f)
                    minX = maxOf(((levels[0] * (1 - dsp) + 0.05) / (1 - dsp)).toFloat(), minX)
                }
            }
            levels[handle] = minOf(maxX, maxOf(minX, newPos))
            if (handle != 1) levels[1] = levels[0] + (dsp * (levels[2] - levels[0]))
        }

        /**
         * color_picker_apply for the black (0), gray (1) or white (2) picker: [mean] is the picked box's mean of the R
         * channel (desktop reads `*self->picked_color`, channel 0, whatever the tab). Black above gray lands just
         * below gray, white below gray just above it; a gray outside black..white is ignored. Returns whether it changed.
         */
        fun applyPick(p: RgbLevelsParams, channel: Int, which: Int, mean: Float): Boolean {
            val l = p.levels[channel]
            val before = l.copyOf()
            when (which) {
                BLACK -> l[0] = if (mean > l[1]) l[1] - FLT_EPSILON else mean
                GRAY -> if (!(mean < l[0] || mean > l[2])) l[1] = mean
                WHITE -> l[2] = if (mean < l[1]) l[1] + FLT_EPSILON else mean
            }
            return !before.contentEquals(l)
        }

        /** The value index pair (min, max) of the dd_host_pick_stats answer for _auto_levels' measure. */
        private fun autoIndices(p: RgbLevelsParams, channel: Int): List<Pair<Int, Int>> = when {
            p.autoscale == ModuleLayouts.RC_INDEPENDENT -> listOf(12 + channel to 15 + channel)
            p.preserve == 0 -> (0..2).map { 12 + it to 15 + it }
            else -> listOf(18 + 2 * (p.preserve - 1) to 19 + 2 * (p.preserve - 1))
        }

        /**
         * _auto_levels from dd_host_pick_stats' undenoised per-pixel extremes of the box: independent channels use
         * [channel]'s values, the linked mode all channels (preserve colors "none") or the selected RGB norm, and
         * write channel 0. Black and white are the extremes clamped to [0, 1], gray their mean.
         */
        fun autoLevels(p: RgbLevelsParams, channel: Int, stats: FloatArray) {
            val ch = if (p.autoscale == ModuleLayouts.RC_INDEPENDENT) channel else 0
            var min = Float.MAX_VALUE
            var max = -Float.MAX_VALUE
            for ((lo, hi) in autoIndices(p, channel)) {
                min = minOf(min, stats[lo])
                max = maxOf(max, stats[hi])
            }
            val l = p.levels[ch]
            l[0] = min.coerceIn(0f, 1f)
            l[2] = max.coerceIn(0f, 1f)
            l[1] = (l[2] + l[0]) / 2f
        }
    }

    var params: RgbLevelsParams = params.copy()
        private set

    var channel: Int = 0
        private set

    /** The handle the pointer is nearest to (g->handle_move), -1 while no finger is down. */
    var handle: Int = -1
        private set

    var dragging: Boolean = false
        private set

    private var dragStartPercentage = 0.5f

    /** Takes the instance's params when no gesture runs; a changed mode returns to the R tab like gui_changed. */
    fun sync(current: RgbLevelsParams) {
        if (dragging) return
        if (current.autoscale != params.autoscale) channel = 0
        params = current.copy()
    }

    /** The tabs are shown only for independent channels (_rgblevels_show_hide_controls). */
    val showsTabs: Boolean get() = params.autoscale == ModuleLayouts.RC_INDEPENDENT

    fun selectChannel(ch: Int) {
        if (ch in 0..2) channel = ch
    }

    /** The levels drawn and edited: the tab's (the linked mode's tab is always R, channel 0). */
    fun levels(): FloatArray = params.levels[channel]

    /** The motion without a button: the nearest handle (ties keep the lower one) and the gray point's relative position. */
    private fun hover(mx: Float) {
        val l = params.levels[channel]
        dragStartPercentage = (l[1] - l[0]) / (l[2] - l[0])
        var h = 0
        var dist = kotlin.math.abs(l[0] - mx)
        for (k in 1 until 3) {
            val d2 = kotlin.math.abs(l[k] - mx)
            if (d2 < dist) {
                h = k
                dist = d2
            }
        }
        handle = h
    }

    /** A finger down at [mx] (0..1 across the graph): the hover, then the button press. */
    fun press(mx: Float) {
        hover(mx.coerceIn(0f, 1f))
        dragging = true
    }

    fun drag(mx: Float) {
        if (!dragging) return
        moveHandle(handle, mx.coerceIn(0f, 1f), params.levels[channel], dragStartPercentage)
    }

    fun release() {
        dragging = false
        handle = -1
    }

    /** The double-click: the tab's levels back to 0, 0.5, 1. */
    fun doubleTap() {
        val d = RgbLevelsParams.defaults()
        d.levels[channel].copyInto(params.levels[channel])
        dragStartPercentage = 0.5f
    }
}
