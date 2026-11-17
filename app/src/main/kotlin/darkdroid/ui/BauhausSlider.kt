// SPDX-License-Identifier: GPL-3.0-or-later
package darkdroid.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.util.Locale

/** darktable's default theme colors (data/themes/darktable.css) for the bauhaus widgets and graphs. */
object DarktableColors {
    val pluginBg = Color(0xFF303030)        // plugin_bg_color, grey_20
    val bauhausBg = Color(0xFF242424)       // shade(plugin_bg_color, 0.75)
    val bauhausFill = Color(0xFF8A8A8A)     // shade(plugin_label_color = grey_60, 0.95)
    val bauhausFg = Color(0xFFB9B9B9)       // fg_color, grey_75
    val indicatorBorder = Color(0xFF303030) // grey_20
    val graphBg = Color(0xFF262626)         // grey_15
    val graphBorder = Color(0xFF111111)     // grey_05
    val graphFg = Color(0xFFB9B9B9)         // grey_75
    val insetHistogram = Color(0xFF9E9E9E).copy(alpha = 0.5f) // alpha(grey_65, 0.5)
    val warning = Color(0xFFBF8000)         // rgb(0.75, 0.5, 0) in toneequal.c
}

/** The pure math of [BauhausSlider] (JVM-tested in BauhausSliderTest), after bauhaus.c. */
object BauhausSliderGeometry {
    /** The value's position in 0..1 along the slider's (soft) range. NaN maps to 0: the semantics'
     *  ProgressBarRangeInfo rejects a NaN current and would crash the composition. */
    fun fraction(value: Float, range: ClosedFloatingPointRange<Float>): Float {
        val span = range.endInclusive - range.start
        return if (span <= 0f || value.isNaN()) 0f else ((value - range.start) / span).coerceIn(0f, 1f)
    }

    /** The value at x on a slider of `width`. */
    fun valueAt(x: Float, width: Float, range: ClosedFloatingPointRange<Float>): Float {
        if (width <= 0f) return range.start
        return range.start + (x / width).coerceIn(0f, 1f) * (range.endInclusive - range.start)
    }

    /** Where the fill starts: the position of 0, clamped into the slider (bauhaus' "origin"). */
    fun originFraction(range: ClosedFloatingPointRange<Float>): Float = fraction(0f, range)

    /** The soft range, widened to hold the value and kept inside the hard range, like dt_bauhaus_slider_set. */
    fun range(value: Float, softMin: Float, softMax: Float, hardMin: Float, hardMax: Float): ClosedFloatingPointRange<Float> =
        minOf(softMin, value).coerceAtLeast(hardMin)..maxOf(softMax, value).coerceAtMost(hardMax)

    /** dt_bauhaus_slider_get_text: a "+" sign when the hard range spans 0, then the unit. */
    fun format(value: Float, digits: Int, unit: String, hardMin: Float, hardMax: Float): String =
        String.format(Locale.ROOT, if (hardMin * hardMax < 0f) "%+.${digits}f" else "%.${digits}f", value) + unit

    /**
     * Whether a tap at ([x], [y]) hits the value text, which opens numeric entry: above [textBottom] (the text line)
     * and right of [valueStart] less a [slop] for the small touch target. Other taps set the value at x.
     */
    fun isValueTap(x: Float, y: Float, valueStart: Float, textBottom: Float, slop: Float): Boolean =
        valueStart >= 0f && y < textBottom && x >= valueStart - slop
}

/**
 * A darktable bauhaus slider: the label on the left and the value on the right on one line, under them the thin
 * baseline filled from 0 to the value and the triangle marker. Tapping or dragging horizontally sets the value at
 * that position (vertical drags scroll the panel); tapping the value text calls [onValueClick] (numeric entry).
 * [quad] is the optional button at the right end (the wand). Drawing only; the math is in [BauhausSliderGeometry].
 */
@Composable
fun BauhausSlider(
    label: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    valueText: String,
    enabled: Boolean,
    onValueChange: (Float) -> Unit,
    /** Drag moves; when `null`, drags call [onValueChange]. With [onDragEnd], a drag commits on release only. */
    onValueDrag: ((Float) -> Unit)? = null,
    /** The finger lifted after a drag; the caller commits the last [onValueDrag] value here. */
    onDragEnd: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
    onValueClick: (() -> Unit)? = null,
    /** bauhaus' color stops (positions 0..1 over [range]): drawn at 40 % alpha, the fill screened over them. */
    gradient: List<Pair<Float, Color>>? = null,
    /** The native value where the fill starts (bauhaus' display zero, e.g. 1.0 for an offset of -100 %). */
    origin: Float = 0f,
    quad: (@Composable () -> Unit)? = null,
) {
    val measurer = rememberTextMeasurer()
    val style = TextStyle(fontSize = 13.sp)
    val currentRange by rememberUpdatedState(range)
    val onChange by rememberUpdatedState(onValueChange)
    val onDrag by rememberUpdatedState(onValueDrag)
    val onEnd by rememberUpdatedState(onDragEnd)
    val onClick by rememberUpdatedState(onValueClick)
    // where the last frame drew the value text: start x and the text line's bottom (read only by the tap handler)
    val textBounds = remember { floatArrayOf(-1f, 0f) }
    val slop = with(LocalDensity.current) { 24.dp.toPx() }
    Row(modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.weight(1f)) {
            Canvas(
                Modifier.fillMaxWidth().height(40.dp)
                    .semantics {
                        contentDescription = label
                        stateDescription = valueText
                        // a range info plus setProgress makes this an adjustable slider for TalkBack
                        progressBarRangeInfo = ProgressBarRangeInfo(
                            current = BauhausSliderGeometry.fraction(value, range), range = 0f..1f,
                        )
                        if (enabled) {
                            setProgress { f ->
                                onChange(
                                    currentRange.start + f.coerceIn(0f, 1f) * (currentRange.endInclusive - currentRange.start),
                                )
                                true
                            }
                        } else {
                            disabled()
                        }
                    }
                    .pointerInput(enabled) {
                        if (!enabled) return@pointerInput
                        detectTapGestures {
                            val entry = onClick
                            if (entry != null && BauhausSliderGeometry.isValueTap(it.x, it.y, textBounds[0], textBounds[1], slop)) {
                                entry()
                            } else {
                                onChange(BauhausSliderGeometry.valueAt(it.x, size.width.toFloat(), currentRange))
                            }
                        }
                    }
                    .pointerInput(enabled) {
                        if (!enabled) return@pointerInput
                        detectHorizontalDragGestures(
                            onDragEnd = { onEnd?.invoke() },
                            onDragCancel = { onEnd?.invoke() }, // commit the last drag value on cancel too
                        ) { change, _ ->
                            change.consume()
                            val v = BauhausSliderGeometry.valueAt(change.position.x, size.width.toFloat(), currentRange)
                            val drag = onDrag
                            if (drag != null) drag(v) else onChange(v)
                        }
                    },
            ) {
                val pad = 4.dp.toPx()
                val border = 1.5.dp.toPx()
                val textColor = if (enabled) DarktableColors.bauhausFg else DarktableColors.bauhausFg.copy(alpha = 0.4f)
                val valueLayout = measurer.measure(valueText, style.copy(color = textColor))
                val lineHeight = valueLayout.size.height.toFloat()
                val baselineSize = lineHeight / 3f
                val top = (size.height - (lineHeight + pad + baselineSize + border)) / 2f
                val w = size.width

                // baseline (background, then the fill from 0 to the value)
                val htm = top + lineHeight + pad
                val htM = baselineSize - border
                drawRect(DarktableColors.bauhausBg, Offset(0f, htm), Size(w, htM))
                if (gradient != null && gradient.size >= 2) {
                    drawRect(
                        Brush.horizontalGradient(*gradient.toTypedArray(), startX = 0f, endX = w),
                        Offset(0f, htm), Size(w, htM), alpha = 0.4f,
                    )
                }
                val originX = BauhausSliderGeometry.fraction(origin, range) * w
                val position = BauhausSliderGeometry.fraction(value, range) * w
                drawRect(
                    DarktableColors.bauhausFill, Offset(minOf(originX, position), htm),
                    Size(kotlin.math.abs(position - originX), htM),
                    blendMode = if (gradient != null) BlendMode.Screen else BlendMode.SrcOver,
                )

                if (enabled) {
                    // the triangle marker, pointing up and centered on the baseline
                    val r = (baselineSize + border) * 0.95f
                    val cy = htm + htM / 2f
                    fun triangle(radius: Float) = Path().apply {
                        moveTo(position, cy - radius)
                        lineTo(position - 0.866f * radius, cy + 0.5f * radius)
                        lineTo(position + 0.866f * radius, cy + 0.5f * radius)
                        close()
                    }
                    drawPath(triangle(r), DarktableColors.indicatorBorder, style = Stroke(border, join = StrokeJoin.Round))
                    drawPath(triangle(r - border), DarktableColors.bauhausFg)
                }
                // the value text is always drawn, dimmed when disabled (textColor)
                val valueWidth = valueLayout.size.width.toFloat()
                drawText(valueLayout, topLeft = Offset(w - valueWidth, top))
                textBounds[0] = if (enabled) w - valueWidth else -1f
                textBounds[1] = top + lineHeight + pad
                val labelWidth = (w - valueWidth - pad).toInt()
                if (labelWidth > 0) {
                    val labelLayout = measurer.measure(
                        label, style.copy(color = textColor), overflow = TextOverflow.Ellipsis, maxLines = 1,
                        constraints = Constraints(maxWidth = labelWidth),
                    )
                    drawText(labelLayout, topLeft = Offset(0f, top))
                }
            }
        }
        quad?.invoke()
    }
}
