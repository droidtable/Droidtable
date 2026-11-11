// SPDX-License-Identifier: GPL-3.0-or-later
package darkdroid.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.dp
import darkdroid.storage.ModuleLayouts

/*
 * The tone equalizer graph of the "advanced" tab, like desktop's toneeqgraph: the compensated log-luminance
 * histogram (EV on the x axis, from the preview pixels) with the nine 1-EV band handles on top. Dragging a
 * handle vertically sets that band's value through the normal edit path. The histogram math is in
 * ToneEqualGeometry (ToneEqualGeometryTest); this composable only draws and wires.
 */

@Composable
fun ToneEqualGraph(panel: ModulePanel, model: DarkroomViewModel, modifier: Modifier = Modifier) {
    val scopes = (model.preview as? DarkroomPreview.Ready)?.scopes
    val sliderValue = { f: ModuleLayouts.Field -> panel.sliders.first { it.field == f }.value }
    val method = sliderValue(ModuleLayouts.TE_METHOD).toInt().coerceIn(0, 2)
    val exposureBoost = sliderValue(ModuleLayouts.TE_EXPOSURE_BOOST)
    val contrastBoost = sliderValue(ModuleLayouts.TE_CONTRAST_BOOST)
    val base = scopes?.toneEqual?.get(method) ?: IntArray(ToneEqualGeometry.BINS)
    val hist = remember(base, exposureBoost, contrastBoost) {
        ToneEqualGeometry.applyCompensation(base, exposureBoost, contrastBoost)
    }
    val bands = ModuleLayouts.TE_BANDS
    val bandValues = bands.map { sliderValue(it) }
    var grabbed by remember { mutableStateOf(-1) }
    var w by remember { mutableStateOf(0f) }
    var h by remember { mutableStateOf(0f) }

    Canvas(
        modifier.height(180.dp).fillMaxWidth().onSizeChanged {
            w = it.width.toFloat(); h = it.height.toFloat()
        }.pointerInput(bands, bandValues) {
            awaitEachGesture {
                val down = awaitFirstDown()
                if (!down.pressed) return@awaitEachGesture
                val x = down.position.x
                val idx = bands.indices.minByOrNull { kotlin.math.abs(ToneEqualGeometry.evToX(ToneEqualGeometry.BAND_CENTERS[it], w) - x) }
                    ?.takeIf { kotlin.math.abs(ToneEqualGeometry.evToX(ToneEqualGeometry.BAND_CENTERS[it], w) - x) <= 24.dp.toPx() }
                grabbed = idx ?: -1
                if (idx == null || idx < 0) return@awaitEachGesture
                val top = 8.dp.toPx()
                val trackH = h - 2 * top
                drag(down.id) { change ->
                    if (!change.pressed) return@drag
                    model.setSlider(bands[idx].id, ToneEqualGeometry.bandValueFromY(change.position.y, top, trackH))
                }
                grabbed = -1
            }
        },
    ) {
        val top = 8.dp.toPx()
        val trackH = size.height - 2 * top
        // background and histogram
        drawRect(Color(0xFF202020))
        val maxCount = hist.maxOrNull() ?: 1
        if (maxCount > 0) {
            val path = Path().apply {
                moveTo(0f, size.height)
                for (i in hist.indices) {
                    val ev = ToneEqualGeometry.EV_MIN + (i + 0.5f) * (ToneEqualGeometry.EV_MAX - ToneEqualGeometry.EV_MIN) / ToneEqualGeometry.BINS
                    val x = ToneEqualGeometry.evToX(ev, size.width)
                    val y = size.height - (hist[i].toFloat() / maxCount) * (size.height * 0.96f)
                    lineTo(x, y)
                }
                lineTo(size.width, size.height)
                close()
            }
            drawPath(path, Color.White.copy(alpha = 0.3f))
        }
        // band separators and tracks with handles
        bands.indices.forEach { i ->
            val x = ToneEqualGeometry.evToX(ToneEqualGeometry.BAND_CENTERS[i], size.width)
            drawLine(Color.White.copy(alpha = 0.15f), Offset(x, 0f), Offset(x, size.height))
            drawLine(Color.White.copy(alpha = if (grabbed == i) 0.9f else 0.5f), Offset(x, top), Offset(x, top + trackH), 2.dp.toPx())
            val y = ToneEqualGeometry.yFromBandValue(bandValues[i], top, trackH)
            drawCircle(Color.White, if (grabbed == i) 9.dp.toPx() else 6.dp.toPx(), Offset(x, y))
        }
        // fulcrum marker (-4 EV)
        val fx = ToneEqualGeometry.evToX(ToneEqualGeometry.FULCRUM_EV, size.width)
        drawLine(Color.White.copy(alpha = 0.25f), Offset(fx, 0f), Offset(fx, size.height), 1.dp.toPx())
    }
}
