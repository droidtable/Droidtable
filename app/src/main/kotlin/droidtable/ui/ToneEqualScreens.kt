// SPDX-License-Identifier: GPL-3.0-or-later
package droidtable.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import droidtable.R
import droidtable.storage.ModuleLayouts

/*
 * The tone equalizer's "advanced" tab, drawn like desktop darktable 5.6.2 (toneequal.c area_draw/_init_drawing
 * and the bauhaus sliders below it): the [-8, 0] EV graph with its EV legends, the black-to-white gradients on both
 * axes, the 8x8 grid, the ground level, the compensated mask histogram, the radial-basis curve and the nine nodes
 * with their fill bars; then "curve smoothing" and the two mask compensation sliders with their wand buttons.
 * Dragging a node vertically sets that band through the normal edit path. All math (histogram remap, deciles,
 * curve, frame layout, slider mapping) is in ToneEqualGeometry / BauhausSliderGeometry and JVM-tested; these
 * composables only draw and wire, so they have no unit test of their own.
 */

private val GRAPH_TEXT = TextStyle(fontSize = 11.sp, color = DarktableColors.graphFg)

/** The pixel sizes of the graph's layout for a density and text measurer, like _init_drawing. */
private class GraphMetrics(measurer: TextMeasurer, density: Density) {
    val pad = with(density) { 4.dp.toPx() }
    /** desktop's line_height: the ink height of "X" (about 0.7 of the text line). */
    val line = measurer.measure("X", GRAPH_TEXT).size.height * 0.7f
    val signWidth = measurer.measure("-", GRAPH_TEXT).size.width / 2f
    val yLabelWidth = listOf("+2", "-2", "+0").maxOf { measurer.measure(it, GRAPH_TEXT).size.width }.toFloat()
    fun frame(width: Float, height: Float) = ToneEqualGeometry.graphFrame(width, height, line, pad, signWidth, yLabelWidth)
}

@Composable
fun ToneEqualAdvancedPage(panel: ModulePanel, model: DarkroomViewModel, modifier: Modifier = Modifier) {
    val slider = { f: ModuleLayouts.Field -> panel.sliders.first { it.field == f } }
    Column(modifier.background(DarktableColors.pluginBg).padding(vertical = 4.dp)) {
        ToneEqualGraph(panel, model)
        val smoothing = slider(ModuleLayouts.TE_SMOOTHING)
        val min = ToneEqualGeometry.SMOOTHING_SLIDER_MIN
        val max = ToneEqualGeometry.SMOOTHING_SLIDER_MAX
        // a drag only shows its value; the edit (and the preview recompute) happens on release
        var dragSmoothing by remember { mutableStateOf<Float?>(null) }
        // dragSmoothing is already in slider units; only the stored value needs the log conversion
        // (converting a negative drag value again would give NaN and crash the slider's semantics)
        val sv = dragSmoothing ?: ToneEqualGeometry.smoothingToSlider(smoothing.value)
        // the field id of the slider whose value is being typed in, or null
        var entering by remember { mutableStateOf<String?>(null) }
        if (entering == smoothing.field.id) ValueEntryDialog(
            "curve smoothing", "%.2f".format(sv), min, max, 1f,
            onSet = { model.setSlider(smoothing.field.id, ToneEqualGeometry.sliderToSmoothing(it), panel.instance); entering = null },
            onDismiss = { entering = null },
        )
        BauhausSlider(
            label = "curve smoothing", value = sv,
            range = BauhausSliderGeometry.range(
                sv, ToneEqualGeometry.SMOOTHING_SLIDER_SOFT_MIN, ToneEqualGeometry.SMOOTHING_SLIDER_SOFT_MAX, min, max,
            ),
            valueText = BauhausSliderGeometry.format(sv, 2, "", min, max), enabled = smoothing.enabled,
            onValueChange = { model.setSlider(smoothing.field.id, ToneEqualGeometry.sliderToSmoothing(it.coerceIn(min, max)), panel.instance) },
            onValueDrag = { dragSmoothing = it },
            onDragEnd = {
                dragSmoothing?.let { model.setSlider(smoothing.field.id, ToneEqualGeometry.sliderToSmoothing(it.coerceIn(min, max)), panel.instance) }
                dragSmoothing = null
            },
            // keep the baseline's right end aligned with the sliders that have a wand button
            modifier = Modifier.padding(start = 8.dp, end = 52.dp),
            onValueClick = { entering = smoothing.field.id },
        )
        listOf(ModuleLayouts.TE_EXPOSURE_BOOST, ModuleLayouts.TE_CONTRAST_BOOST).forEach { f ->
            val s = slider(f)
            // a drag only shows its value; the edit (and the preview recompute) happens on release
            var dragValue by remember(f.id) { mutableStateOf<Float?>(null) }
            val shown = dragValue?.let { s.showing(it) } ?: s
            if (entering == f.id) ModuleValueDialog(
                s, onSet = { model.setSlider(f.id, it, panel.instance); entering = null }, onDismiss = { entering = null },
            )
            BauhausSlider(
                label = f.label.replaceFirstChar { it.lowercase() }, value = shown.value, range = shown.range,
                valueText = BauhausSliderGeometry.format(shown.value, f.decimals, " EV", f.min, f.max), enabled = s.enabled,
                onValueChange = { model.setSlider(f.id, it, panel.instance) },
                onValueDrag = { dragValue = it },
                onDragEnd = {
                    dragValue?.let { model.setSlider(f.id, it, panel.instance) }
                    dragValue = null
                },
                modifier = Modifier.padding(start = 8.dp, end = 4.dp),
                onValueClick = { entering = f.id },
            ) {
                IconButton(onClick = { model.autoAdjustToneEqual(f.id, panel.instance) }, enabled = s.enabled) {
                    Icon(painterResource(R.drawable.ic_wand), TONE_EQUAL_AUTO_HINT, tint = DarktableColors.bauhausFg)
                }
            }
        }
    }
}

@Composable
fun ToneEqualGraph(panel: ModulePanel, model: DarkroomViewModel, modifier: Modifier = Modifier) {
    val scopes = (model.preview as? DarkroomPreview.Ready)?.scopes
    val sliderValue = { f: ModuleLayouts.Field -> panel.sliders.first { it.field == f }.value }
    val method = sliderValue(ModuleLayouts.TE_METHOD).toInt().coerceIn(0, 2)
    val exposureBoost = sliderValue(ModuleLayouts.TE_EXPOSURE_BOOST)
    val contrastBoost = sliderValue(ModuleLayouts.TE_CONTRAST_BOOST)
    val sigma = sliderValue(ModuleLayouts.TE_SMOOTHING)
    val base = scopes?.toneEqual?.get(method)
    val extended = remember(base, exposureBoost, contrastBoost) {
        base?.let { ToneEqualGeometry.applyCompensation(it, exposureBoost, contrastBoost) }
    }
    val hist = remember(extended) { extended?.let(ToneEqualGeometry::graphHistogram) }
    val deciles = remember(extended) { extended?.takeIf { it.sum() > 0 }?.let(ToneEqualGeometry::deciles) }
    val bands = ModuleLayouts.TE_BANDS
    // a band being dragged: its value until the finger lifts, then one edit (and one preview render)
    var dragBand by remember { mutableStateOf<Pair<Int, Float>?>(null) }
    val bandValues = bands.mapIndexed { i, b -> dragBand?.takeIf { it.first == i }?.second ?: sliderValue(b) }
    val factors = remember(bandValues, sigma) { ToneEqualGeometry.solveFactors(bandValues, sigma) }
    val lut = remember(factors, sigma) { factors?.let { ToneEqualGeometry.curveLut(it, sigma) } }
    val measurer = rememberTextMeasurer()
    var grabbed by remember { mutableIntStateOf(-1) }

    Canvas(
        modifier.fillMaxWidth().height(230.dp)
            .semantics { contentDescription = "Tone equalizer graph" }
            .pointerInput(Unit) {
                val metrics = GraphMetrics(measurer, this)
                awaitEachGesture {
                    val down = awaitFirstDown()
                    val frame = metrics.frame(size.width.toFloat(), size.height.toFloat())
                    val x = down.position.x - frame.left
                    val distance = { i: Int -> kotlin.math.abs(ToneEqualGeometry.evToX(ToneEqualGeometry.BAND_CENTERS[i], frame.width) - x) }
                    val idx = bands.indices.minByOrNull(distance)?.takeIf { distance(it) <= 20.dp.toPx() }
                        ?: return@awaitEachGesture
                    grabbed = idx
                    drag(down.id) { change ->
                        change.consume()
                        dragBand = idx to ToneEqualGeometry.bandValueFromY(change.position.y, frame.top, frame.height)
                    }
                    dragBand?.let { (_, value) -> model.setSlider(bands[idx].id, value, panel.instance) }
                    dragBand = null
                    grabbed = -1
                }
            },
    ) {
        val m = GraphMetrics(measurer, this)
        val frame = m.frame(size.width, size.height)
        val gw = frame.width
        val gh = frame.height
        val line = m.line
        val pad = m.pad
        translate(frame.left, frame.top) {
            // legends: x from -8 to +0 EV above the graph, y from +2 to -2 EV on its right
            for (k in 0..8) {
                drawCentered(measurer.measure("%+.0f".format(-8f + k), GRAPH_TEXT), k / 8f * gw - m.signWidth, -0.5f * line - 2f * pad)
            }
            for (k in 0..4) {
                drawCentered(measurer.measure("%+.0f".format(2f - k), GRAPH_TEXT), gw + m.signWidth + 3f * pad, k / 4f * gh)
            }
            // perceptually even gradients on both axes
            drawRect(Brush.horizontalGradient(listOf(Color.Black, Color.White), 0f, gw), Offset(0f, gh + 2f * pad), Size(gw, line))
            drawRect(Brush.verticalGradient(listOf(Color.White, Color.Black), 0f, gh), Offset(-line - 2f * pad, 0f), Size(line, gh))
            // frame, background, grid, ground level
            drawRect(DarktableColors.graphBorder, Offset.Zero, Size(gw, gh), style = Stroke(0.5.dp.toPx()))
            drawRect(DarktableColors.graphBg, Offset.Zero, Size(gw, gh))
            for (k in 1 until 8) {
                val x = k / 8f * gw
                val y = k / 8f * gh
                drawLine(DarktableColors.graphBorder, Offset(x, 0f), Offset(x, gh), 0.5.dp.toPx())
                drawLine(DarktableColors.graphBorder, Offset(0f, y), Offset(gw, y), 0.5.dp.toPx())
            }
            drawLine(DarktableColors.graphFg, Offset(0f, gh / 2f), Offset(gw, gh / 2f), 1.dp.toPx())

            // the mask histogram. Desktop hides it while the module is off; the engine cannot run toneequal yet (switching
            // it on fails the preview and with it the histogram), so this prototype always shows it.
            val maxCount = hist?.maxOrNull() ?: 0
            if (hist != null && maxCount > 0) {
                val path = Path().apply {
                    moveTo(0f, gh)
                    for (k in hist.indices) {
                        val y = hist[k].toFloat() / maxCount * 0.96f
                        lineTo(k.toFloat() / (ToneEqualGeometry.UI_SAMPLES - 1) * gw, (1f - y) * gh)
                    }
                    lineTo(gw, gh)
                    close()
                }
                drawPath(path, DarktableColors.insetHistogram)
                if (deciles != null) {
                    if (deciles.second > -0.1f) drawWarning(gw - 2.5f * line, 0.5f * line, 2f * line)
                    if (deciles.first < -7.9f) drawWarning(0.5f * line, 0.5f * line, 2f * line)
                }
            }

            // the interpolated curve; orange through the nodes when the interpolation is unstable
            val curve = Path()
            if (lut != null) {
                lut.forEachIndexed { k, y ->
                    val x = k.toFloat() / (ToneEqualGeometry.UI_SAMPLES - 1) * gw
                    if (k == 0) curve.moveTo(x, y * gh) else curve.lineTo(x, y * gh)
                }
            } else {
                bandValues.forEachIndexed { i, v ->
                    val x = ToneEqualGeometry.evToX(ToneEqualGeometry.BAND_CENTERS[i], gw)
                    val y = ToneEqualGeometry.yFromBandValue(v, 0f, gh)
                    if (i == 0) curve.moveTo(x, y) else curve.lineTo(x, y)
                }
            }
            drawPath(
                curve, if (lut != null) DarktableColors.graphFg else DarktableColors.warning,
                style = Stroke(3.dp.toPx(), join = StrokeJoin.Round),
            )

            // nodes: fill bars from the ground level, then the bullets
            bandValues.forEachIndexed { i, v ->
                val x = ToneEqualGeometry.evToX(ToneEqualGeometry.BAND_CENTERS[i], gw)
                val y = ToneEqualGeometry.yFromBandValue(v, 0f, gh)
                drawLine(DarktableColors.bauhausFill, Offset(x, gh / 2f), Offset(x, y), 6.dp.toPx())
                val r = 4.dp.toPx()
                drawCircle(if (grabbed == i) DarktableColors.graphFg else DarktableColors.graphBg, r, Offset(x, y))
                drawCircle(DarktableColors.graphFg, r, Offset(x, y), style = Stroke(3.dp.toPx()))
            }

            // while dragging: desktop's cursor circle, sized by the curve smoothing
            if (grabbed >= 0 && lut != null) {
                val x = ToneEqualGeometry.evToX(ToneEqualGeometry.BAND_CENTERS[grabbed], gw)
                val k = ((ToneEqualGeometry.UI_SAMPLES - 1) * x / gw).toInt().coerceIn(0, ToneEqualGeometry.UI_SAMPLES - 1)
                val radius = sigma * gw / 8f / kotlin.math.sqrt(2f)
                drawCircle(DarktableColors.graphFg, radius, Offset(x, lut[k] * gh), style = Stroke(1.5.dp.toPx()))
            }
        }
    }
}

private fun DrawScope.drawCentered(text: TextLayoutResult, cx: Float, cy: Float) =
    drawText(text, topLeft = Offset(cx - text.size.width / 2f, cy - text.size.height / 2f))

/** The width a [bleedHorizontally] child is measured with: the parent's width plus both bleeds (unbounded stays so). */
fun bleedWidth(maxWidth: Int, bleedPx: Int): Int = if (maxWidth == Constraints.Infinity) maxWidth else maxWidth + 2 * bleedPx

/**
 * Widens the element by [amount] on both sides beyond its parent's padding (the module card's 12.dp), so it spans
 * the whole module area like desktop's graph and sliders. Compose rejects negative padding, hence the layout.
 */
fun Modifier.bleedHorizontally(amount: Dp): Modifier = layout { measurable, constraints ->
    val bleed = amount.roundToPx()
    val width = bleedWidth(constraints.maxWidth, bleed)
    val placeable = measurable.measure(constraints.copy(minWidth = width.takeIf { constraints.hasBoundedWidth } ?: 0, maxWidth = width))
    val ownWidth = (placeable.width - 2 * bleed).coerceIn(constraints.minWidth, constraints.maxWidth)
    layout(ownWidth, placeable.height) { placeable.place(-bleed, 0) }
}

/** dtgtk_cairo_paint_warning: an orange triangle with an exclamation mark, in a `size` square at (x, y). */
private fun DrawScope.drawWarning(x: Float, y: Float, size: Float) {
    val stroke = 0.1f * size
    val triangle = Path().apply {
        moveTo(x + 0.5f * size, y + 0.05f * size)
        lineTo(x + 0.95f * size, y + 0.9f * size)
        lineTo(x + 0.05f * size, y + 0.9f * size)
        close()
    }
    drawPath(triangle, DarktableColors.warning, style = Stroke(stroke, join = StrokeJoin.Round))
    drawLine(DarktableColors.warning, Offset(x + 0.5f * size, y + 0.35f * size), Offset(x + 0.5f * size, y + 0.62f * size), stroke, StrokeCap.Round)
    drawCircle(DarktableColors.warning, stroke * 0.6f, Offset(x + 0.5f * size, y + 0.76f * size))
}
