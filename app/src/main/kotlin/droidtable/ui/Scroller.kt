// SPDX-License-Identifier: GPL-3.0-or-later
package droidtable.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import droidtable.storage.ModuleLayouts
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.roundToLong

/**
 * The wheel "scroller" (Saulala's name for the UI element) some cards use instead of a slider: a wheel lying on its
 * side, of which only the round edge is visible, carrying a scale of ticks. The selected value is the one under the
 * center line (its number is shown next to the label); dragging scrolls the scale past the line (the content
 * follows the finger, so dragging left raises the
 * value), clamped at the hard range's ends without wrapping. Because the value is centered, the visible strip
 * shows only [ScrollerGeometry.WINDOW_FRACTION] of the range across the full width; the rest is reached by
 * dragging further. The value snaps to [ScrollerGeometry.step] (the field's display precision, but at least
 * [ScrollerGeometry.STEPS_PER_WINDOW] steps per visible window, rounded up to a 1/2/5 value). A drag only shows
 * its value; the edit (and the preview render) follows once when the finger lifts, like every slider and graph of
 * the app; a double-tap resets to the field's default. The math is in [ScrollerGeometry] (JVM-tested in
 * ScrollerTest); this composable only draws and wires.
 */

/**
 * The field ids whose module-card slider can be the wheel scroller (opt-in per module: all sliders of the exposure,
 * vignette, astrophoto denoise and rgb primaries modules — toggles and comboboxes are not in their field lists' slider
 * path and stay as they are). The scroller is shown for them only while Settings > "Slider style" is
 * [droidtable.settings.SliderStyle.SCROLLER].
 */
val SCROLLER_FIELD_IDS: Set<String> =
    setOf(ModuleLayouts.EXPOSURE.id, ModuleLayouts.EXPOSURE_BLACK.id) +
        ModuleLayouts.VIGNETTE.filter { !it.toggle && it.choices == null }.mapTo(HashSet()) { it.id } +
        ModuleLayouts.NLMEANS.filter { !it.toggle && it.choices == null }.mapTo(HashSet()) { it.id } +
        ModuleLayouts.PRIMARIES.filter { !it.toggle && it.choices == null }.mapTo(HashSet()) { it.id }

/** The pure math of [Scroller] (JVM-tested in ScrollerTest). */
object ScrollerGeometry {
    /** The visible window shows this fraction of the hard range across the full width. */
    const val WINDOW_FRACTION = 1f / 3f
    /** The snap step is at least the window span over this many steps, so the detents are visible. */
    const val STEPS_PER_WINDOW = 48f
    /** About this many labeled (major) ticks per visible window. */
    const val MAJOR_TICKS_PER_WINDOW = 6f
    /** The minor tick is the major interval over this, unless that would be under 3 px per tick. */
    const val MINOR_DIVISION = 5f

    /** The value span visible across the full width. */
    fun windowSpan(min: Float, max: Float): Float = (max - min) * WINDOW_FRACTION

    /** Pixels per native value unit: the window span fits the width. 0 when there is no room. */
    fun pxPerUnit(width: Float, min: Float, max: Float): Float {
        val span = windowSpan(min, max)
        return if (width <= 0f || span <= 0f) 0f else width / span
    }

    /**
     * The value under the center marker after dragging [dx] px to the right of the drag start (the scale follows the
     * finger, so dragging right lowers the value), clamped to the hard range: the scale stops at the ends.
     */
    fun dragValue(startValue: Float, dx: Float, width: Float, min: Float, max: Float): Float {
        val ppu = pxPerUnit(width, min, max)
        if (ppu <= 0f) return startValue.coerceIn(min, max)
        return (startValue - dx / ppu).coerceIn(min, max)
    }

    /** The smallest 1/2/5 * 10^k >= [x] (for [x] > 0); 0 otherwise. */
    fun niceStepUp(x: Float): Float {
        if (x <= 0f || x.isNaN()) return 0f
        val base = Math.pow(10.0, floor(log10(x.toDouble()))).toFloat()
        for (m in floatArrayOf(1f, 2f, 5f)) {
            val s = m * base
            if (s >= x) return s
        }
        return 10f * base
    }

    /**
     * The snap step in native units: the field's display precision (10^-decimals in display units), but at least
     * [STEPS_PER_WINDOW] steps per visible window, rounded up to a nice 1/2/5 value in DISPLAY units (exposure
     * -3..4 EV: 0.05 EV; a primaries hue slider in degrees: 0.5 deg), so the detents are clean in what the user sees.
     */
    fun step(min: Float, max: Float, decimals: Int, displayScale: Float): Float {
        val displaySpan = (max - min) * displayScale
        val displayStep = Math.pow(10.0, -decimals.toDouble()).toFloat()
        val minStep = displaySpan * WINDOW_FRACTION / STEPS_PER_WINDOW
        return niceStepUp(max(displayStep, minStep)) / displayScale
    }

    /** [value] snapped to the nearest multiple of [step], aligned to 0 when the hard range spans it, clamped. */
    fun snap(value: Float, step: Float, min: Float, max: Float): Float {
        if (step <= 0f) return value.coerceIn(min, max)
        val anchor = if (min <= 0f && max >= 0f) 0f else min
        return (anchor + ((value - anchor) / step).toDouble().roundToLong() * step).toFloat().coerceIn(min, max)
    }

    /**
     * The labeled tick interval in native units: about [MAJOR_TICKS_PER_WINDOW] major ticks per window, a nice
     * 1/2/5 value in display units (so a degree slider ticks at whole 5 deg).
     */
    fun tickInterval(min: Float, max: Float, displayScale: Float): Float =
        niceStepUp((max - min) * displayScale * WINDOW_FRACTION / MAJOR_TICKS_PER_WINDOW) / displayScale

    /** The value at gradient-stop position [p] (0..1 over [range]). */
    fun positionToValue(p: Float, range: ClosedFloatingPointRange<Float>): Float =
        range.start + p.coerceIn(0f, 1f) * (range.endInclusive - range.start)

    /**
     * The ticks in the visible window [[from], [to]] of a field with hard range [fieldMin]..[fieldMax] and major
     * interval [interval]: (value, isMajor) pairs, aligned to 0 when the hard range spans it. Minor ticks are the
     * interval over [MINOR_DIVISION] when they are at least 3 px apart at [width], else there are none.
     */
    fun ticks(width: Float, fieldMin: Float, fieldMax: Float, from: Float, to: Float, interval: Float): List<Pair<Float, Boolean>> {
        if (interval <= 0f) return emptyList()
        val anchor = if (fieldMin <= 0f && fieldMax >= 0f) 0f else fieldMin
        // the window is clamped to the hard range: no ticks beyond the ends
        val lo = from.coerceIn(fieldMin, fieldMax)
        val hi = to.coerceIn(fieldMin, fieldMax)
        if (hi < lo) return emptyList()
        val ppu = pxPerUnit(width, fieldMin, fieldMax)
        val minor = if (ppu > 0f && interval / MINOR_DIVISION * ppu >= 3f) interval / MINOR_DIVISION else 0f
        val tick = if (minor > 0f) minor else interval
        val k0 = ceil((lo - anchor) / tick).toLong()
        val k1 = floor((hi - anchor) / tick).toLong()
        val out = ArrayList<Pair<Float, Boolean>>()
        for (k in k0..k1) {
            val v = anchor + k * tick
            if (v < lo - 1e-6f || v > hi + 1e-6f) continue
            val major = minor <= 0f || run {
                val r = (v - anchor) / interval
                kotlin.math.abs(r - r.toDouble().roundToLong()) < 1e-4f
            }
            out += v to major
        }
        return out
    }

    /** The cylindrical fade of a tick [dx] px from the center in a [halfWidth]: 1 at the center, 0.6 at the edge. */
    fun cylinderFactor(dx: Float, halfWidth: Float): Float {
        if (halfWidth <= 0f) return 1f
        val t = (dx / halfWidth).coerceIn(-1f, 1f)
        return 1f - 0.4f * t * t
    }

    /** The display value text, bauhaus-style: a "+" sign when the hard range spans 0 (in display units). */
    fun format(value: Float, decimals: Int, displayScale: Float, displayOffset: Float, min: Float, max: Float): String =
        BauhausSliderGeometry.format(
            value * displayScale + displayOffset, decimals, "",
            min * displayScale + displayOffset, max * displayScale + displayOffset,
        )

    /** A compact tick label: the decimals of the interval in display units, with a sign when the range spans 0. */
    fun tickLabel(value: Float, interval: Float, displayScale: Float, displayOffset: Float, min: Float, max: Float): String {
        val digits = max(0, -floor(log10((interval * displayScale).toDouble())).toInt())
        return BauhausSliderGeometry.format(
            value * displayScale + displayOffset, digits, "",
            min * displayScale + displayOffset, max * displayScale + displayOffset,
        )
    }
}

/**
 * The wheel scroller: the scale ticks on the round side of a wheel lying horizontally, with a center line marking the
 * selected value (its number is next to the label, not repeated here). Dragging scrolls the scale ([onValueDrag] with the
 * snapped value, [onDragEnd] commits it on release); a double-tap calls [onDoubleTap] (reset to the default);
 * [onValueChange] is the immediate commit used by accessibility. [gradient] (stops at positions 0..1 over [range],
 * like the primaries sliders' color tracks) is drawn as a color band on the wheel's edge at the scale line, scrolling
 * with the ticks. Drawing only; the math is in [ScrollerGeometry].
 */
@Composable
fun Scroller(
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    step: Float,
    decimals: Int,
    displayScale: Float,
    displayOffset: Float,
    centerText: String,
    enabled: Boolean,
    onValueChange: (Float) -> Unit,
    onValueDrag: ((Float) -> Unit)? = null,
    onDragEnd: (() -> Unit)? = null,
    onDoubleTap: (() -> Unit)? = null,
    gradient: List<Pair<Float, Color>>? = null,
    modifier: Modifier = Modifier,
) {
    val measurer = rememberTextMeasurer()
    val currentValue by rememberUpdatedState(value)
    val currentRange by rememberUpdatedState(range)
    val onChange by rememberUpdatedState(onValueChange)
    val onDrag by rememberUpdatedState(onValueDrag)
    val onEnd by rememberUpdatedState(onDragEnd)
    val onReset by rememberUpdatedState(onDoubleTap)
    // [0] = pointer x at the drag start, [1] = the value at the drag start (the base of the drag; the live
    // [value] must not be used as the base: the caller feeds the draft back in as [value] during the drag)
    val dragAcc = remember { floatArrayOf(0f, 0f) }

    Canvas(
        modifier.fillMaxWidth().height(48.dp)
            .semantics {
                contentDescription = "scroller"
                stateDescription = centerText
                progressBarRangeInfo = ProgressBarRangeInfo(
                    current = BauhausSliderGeometry.fraction(value, range), range = 0f..1f,
                )
                if (enabled) {
                    setProgress { f ->
                        onChange(currentRange.start + f.coerceIn(0f, 1f) * (currentRange.endInclusive - currentRange.start))
                        true
                    }
                } else {
                    disabled()
                }
            }
            .pointerInput(enabled) {
                if (!enabled) return@pointerInput
                detectTapGestures(onDoubleTap = { onReset?.invoke() })
            }
            .pointerInput(enabled) {
                if (!enabled) return@pointerInput
                detectHorizontalDragGestures(
                    onDragStart = { dragAcc[0] = it.x; dragAcc[1] = currentValue },
                    onDragEnd = { onEnd?.invoke() },
                    onDragCancel = { onEnd?.invoke() }, // commit the last drag value on cancel too
                ) { change, _ ->
                    change.consume()
                    val min = currentRange.start
                    val max = currentRange.endInclusive
                    val v = ScrollerGeometry.snap(
                        ScrollerGeometry.dragValue(dragAcc[1], change.position.x - dragAcc[0], size.width.toFloat(), min, max),
                        step, min, max,
                    )
                    val drag = onDrag
                    if (drag != null) drag(v) else onChange(v)
                }
            },
    ) {
        val w = size.width
        val min = range.start
        val max = range.endInclusive
        val fg = if (enabled) DarktableColors.bauhausFg else DarktableColors.bauhausFg.copy(alpha = 0.4f)
        val fill = if (enabled) DarktableColors.bauhausFill else DarktableColors.bauhausFill.copy(alpha = 0.4f)
        // the wheel's round side: a background with rounded corners
        drawRoundRect(DarktableColors.bauhausBg, cornerRadius = CornerRadius(8.dp.toPx()), size = size)
        val centerX = w / 2f
        val ppu = ScrollerGeometry.pxPerUnit(w, min, max)
        val halfSpan = ScrollerGeometry.windowSpan(min, max) / 2f
        val lineY = 21.dp.toPx()
        // the color band on the wheel's edge (the primaries sliders' tracks), scrolling with the scale
        if (gradient != null && gradient.size >= 2) {
            val bandH = 8.dp.toPx()
            clipRect(0f, lineY - bandH / 2f, w, lineY + bandH / 2f) {
                for (i in 0 until gradient.size - 1) {
                    val (p0, c0) = gradient[i]
                    val (p1, c1) = gradient[i + 1]
                    val x0 = centerX + (ScrollerGeometry.positionToValue(p0, range) - value) * ppu
                    val x1 = centerX + (ScrollerGeometry.positionToValue(p1, range) - value) * ppu
                    if (x1 < 0f || x0 > w) continue
                    drawRect(
                        Brush.horizontalGradient(listOf(c0, c1), startX = x0, endX = x1),
                        topLeft = Offset(0f, lineY - bandH / 2f), size = Size(w, bandH),
                    )
                }
            }
        }
        // the center line over the scale, marking the selected value (the number itself is next to the label)
        drawLine(fg, Offset(centerX, lineY - 16.dp.toPx()), Offset(centerX, lineY + 16.dp.toPx()), 2.5.dp.toPx())
        // the scale: ticks on the wheel's edge, fading with the distance from the center
        val interval = ScrollerGeometry.tickInterval(min, max, displayScale)
        val from = value - halfSpan
        val to = value + halfSpan
        val tickStyle = TextStyle(color = fg, fontSize = 10.sp)
        for ((t, major) in ScrollerGeometry.ticks(w, min, max, from, to, interval)) {
            val x = centerX + (t - value) * ppu
            if (x < -24.dp.toPx() || x > w + 24.dp.toPx()) continue
            val f = ScrollerGeometry.cylinderFactor(x - centerX, w / 2f)
            val half = (if (major) 10.dp.toPx() else 5.dp.toPx()) * f
            drawLine(
                if (major) fill else fill.copy(alpha = 0.6f),
                Offset(x, lineY - half), Offset(x, lineY + half), if (major) 1.2.dp.toPx() else 0.8.dp.toPx(),
            )
            if (major && f > 0.75f) {
                val label = measurer.measure(ScrollerGeometry.tickLabel(t, interval, displayScale, displayOffset, min, max), tickStyle)
                drawText(label, topLeft = Offset(x - label.size.width / 2f, lineY + 11.dp.toPx()))
            }
        }
        // the scale baseline (the color band already has edges when a gradient is drawn)
        if (gradient == null) drawLine(fill.copy(alpha = 0.5f), Offset(0f, lineY), Offset(w, lineY), 0.8.dp.toPx())
    }
}
