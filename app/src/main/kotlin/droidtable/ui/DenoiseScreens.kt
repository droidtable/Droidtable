// SPDX-License-Identifier: GPL-3.0-or-later
package droidtable.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/*
 * The full-screen "Edit denoise" wavelet curve editor of the denoise (profiled) card, drawn like desktop darktable
 * 5.6.2 (denoiseprofile.c denoiseprofile_draw and its channel notebooks): all six channel curves overlaid in one
 * graph (the selected one opaque, the rest at alpha 0.3, desktop's colors), the knots of the selected channel,
 * the 8x8 grid and the coarse/fine (x) and smooth/noisy (y) legends. Dragging paints the curve with a gaussian
 * brush (the "Brush" slider is desktop's scroll wheel), double-tap resets the channel. Compose UI cannot run as a
 * JVM test, so the logic sits in DenoiseEditor (DenoiseEditorTest); what remains here is drawing and wiring,
 * checked on the phone.
 */

private val GRAPH_TEXT = TextStyle(fontSize = 11.sp, color = DarktableColors.graphFg)
private val GRAPH_HEIGHT = 300.dp
/** The graph frame's inset (desktop's DT_IOP_DENOISE_PROFILE_INSET), room for the legends. */
private val INSET = 24.dp

/** Desktop's curve colors per channel: RGB mode all/R/G/B, Y0U0V0 mode Y0/U0V0; `null` = not drawn (alpha 0). */
private fun channelColor(colorMode: Int, ch: Int, alpha: Float): Color? = when (colorMode) {
    DenoiseEditor.COLOR_RGB -> when (ch) {
        DenoiseEditor.CH_ALL -> Color(0.7f, 0.7f, 0.7f, alpha)
        DenoiseEditor.CH_R -> Color(0.7f, 0.1f, 0.1f, alpha)
        DenoiseEditor.CH_G -> Color(0.1f, 0.7f, 0.1f, alpha)
        DenoiseEditor.CH_B -> Color(0.1f, 0.1f, 0.7f, alpha)
        else -> null
    }
    else -> when (ch) {
        DenoiseEditor.CH_Y0 -> Color(0.7f, 0.7f, 0.7f, alpha)
        DenoiseEditor.CH_U0V0 -> Color(0.8f, 0.4f, 0.0f, alpha)
        else -> null
    }
}

@Composable
fun DenoiseEditorScreen(model: DarkroomViewModel) {
    val editing = model.denoiseEditing ?: return
    val editor = editing.editor
    val bitmap = editing.bitmap
    var revision by remember(editor) { mutableIntStateOf(0) }
    BackHandler { model.cancelDenoiseEditor() }
    val imageBitmap = remember(bitmap) { bitmap.asImageBitmap() }
    Column(Modifier.fillMaxSize().background(Color.Black)) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(model::cancelDenoiseEditor) { Text("\u2715", color = Color.White, fontSize = 22.sp) }
            Text("Edit denoise", Modifier.weight(1f), color = Color.White, style = MaterialTheme.typography.titleMedium)
            IconButton(model::acceptDenoiseEditor) { Text("\u2713", color = Color.White, fontSize = 24.sp) }
        }
        // the current preview, fitted like the other full-screen editors (crop/vignette/masks)
        Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
            Canvas(Modifier.fillMaxSize()) {
                val fit = ViewTransform.fit(size.width, size.height, bitmap.width, bitmap.height)
                drawImage(
                    imageBitmap,
                    dstOffset = IntOffset(((size.width - fit.width) / 2f).toInt(), ((size.height - fit.height) / 2f).toInt()),
                    dstSize = IntSize(fit.width.toInt(), fit.height.toInt()),
                )
            }
        }
        // portrait: the controls below take at most half of the screen height and scroll internally, so the other half
        // always stays free for the image (the graph's drag gesture consumes its drags, so it still paints)
        val maxControls = LayoutMode.portraitControlsMaxDp(LocalConfiguration.current.screenHeightDp).dp
        Column(Modifier.fillMaxWidth().heightIn(max = maxControls).verticalScroll(rememberScrollState())) {
            // the channel tabs, like desktop's notebook (all/R/G/B in RGB mode, Y0/U0V0 in Y0U0V0)
            Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                editor.channels().forEach { ch ->
                    TextButton({ editor.selectChannel(ch); revision++ }) {
                        Text(
                            DenoiseEditor.CHANNEL_NAMES.getValue(ch),
                            color = if (ch == editor.channel) Color.White else Color.Gray,
                        )
                    }
                }
            }
            DenoiseGraph(editor, revision) { revision++ }
            // the brush radius: desktop's scroll wheel over the graph
            Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Brush", Modifier.padding(end = 8.dp), color = Color.White, style = MaterialTheme.typography.bodyMedium)
                Slider(
                    value = editor.brushRadius,
                    onValueChange = { editor.brushRadius = it; revision++ },
                    valueRange = DenoiseEditor.BRUSH_MIN..DenoiseEditor.BRUSH_MAX,
                    modifier = Modifier.weight(1f),
                )
            }
            Text(
                "Drag on the graph to shape the curve; double-tap resets the channel. Left is coarse, right is fine; top is smooth, bottom is noisy.",
                Modifier.padding(12.dp), color = Color.White, style = MaterialTheme.typography.bodyMedium,
            )
        }
    }
}

@Composable
private fun DenoiseGraph(editor: DenoiseEditor, revision: Int, onChanged: () -> Unit) {
    val measurer = rememberTextMeasurer()
    // the last pointer position on the graph (normalized, y up), for the brush focus circle
    var pointer by remember(editor) { mutableStateOf<Pair<Float, Float>?>(null) }
    Canvas(
        Modifier.fillMaxWidth().height(GRAPH_HEIGHT)
            .semantics { contentDescription = "Denoise wavelet curve graph" }
            .pointerInput(editor) {
                detectTapGestures(onDoubleTap = {
                    editor.resetChannel()
                    onChanged()
                })
            }
            .pointerInput(editor) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val pad = INSET.toPx()
                    val w = size.width.toFloat() - 2 * pad
                    val h = size.height.toFloat() - 2 * pad
                    if (w <= 0f || h <= 0f) return@awaitEachGesture
                    fun fx(x: Float) = ((x - pad) / w).coerceIn(0f, 1f)
                    fun fy(y: Float) = (1f - (y - pad) / h).coerceIn(0f, 1f)
                    editor.press(fx(down.position.x), fy(down.position.y))
                    pointer = fx(down.position.x) to fy(down.position.y)
                    down.consume()
                    onChanged()
                    drag(down.id) { change ->
                        editor.drag(fx(change.position.x), fy(change.position.y))
                        pointer = fx(change.position.x) to fy(change.position.y)
                        change.consume()
                        onChanged()
                    }
                    editor.release()
                    onChanged()
                }
            },
    ) {
        check(revision >= 0) // recomposes when the editor changed
        val pad = INSET.toPx()
        val frame = Rect(pad, pad, size.width - pad, size.height - pad)
        val gw = frame.width
        val gh = frame.height
        // background, border, desktop's 8x8 grid
        drawRect(DarktableColors.graphBg, frame.topLeft, Size(gw, gh))
        drawRect(DarktableColors.graphBorder, frame.topLeft, Size(gw, gh), style = Stroke(0.5.dp.toPx()))
        for (k in 1 until 8) {
            val x = frame.left + k / 8f * gw
            val y = frame.top + k / 8f * gh
            drawLine(DarktableColors.graphBorder, Offset(x, frame.top), Offset(x, frame.bottom), 0.5.dp.toPx())
            drawLine(DarktableColors.graphBorder, Offset(frame.left, y), Offset(frame.right, y), 0.5.dp.toPx())
        }
        // legends: coarse/fine on x, smooth/noisy on y (desktop's rotated corner labels, drawn flat here)
        fun centered(text: String, cx: Float, cy: Float) {
            val t = measurer.measure(text, GRAPH_TEXT)
            drawText(t, topLeft = Offset(cx - t.size.width / 2f, cy - t.size.height / 2f))
        }
        centered("coarse", frame.left + 0.06f * gw, frame.top - 0.5f * pad)
        centered("fine", frame.right - 0.06f * gw, frame.top - 0.5f * pad)
        centered("smooth", frame.left + 0.5f * gw, frame.top - 0.5f * pad)
        centered("noisy", frame.left + 0.5f * gw, frame.bottom + 0.5f * pad + 6f)
        translate(frame.left, frame.top) {
            // all channel curves, the selected one drawn last and opaque (denoiseprofile_draw's loop)
            for (i in 0 until DenoiseEditor.CHANNELS) {
                val ch = (editor.channel + i + 1) % DenoiseEditor.CHANNELS
                val alpha = if (i == DenoiseEditor.CHANNELS - 1) 1f else 0.3f
                val color = channelColor(editor.colorMode(), ch, alpha) ?: continue
                val lut = editor.curveLut(ch) ?: continue
                val path = Path()
                lut.forEachIndexed { k, v ->
                    val x = k / (lut.size - 1f) * gw
                    val y = (1f - v) * gh
                    if (k == 0) path.moveTo(x, y) else path.lineTo(x, y)
                }
                drawPath(path, color, style = Stroke(2.dp.toPx(), join = StrokeJoin.Round))
            }
            // the selected channel's knots
            for (k in 0 until DenoiseEditor.BANDS) {
                val x = editor.x(editor.channel, k) * gw
                val y = (1f - editor.y(editor.channel, k)) * gh
                val r = 4.dp.toPx()
                drawCircle(DarktableColors.graphBg, r, Offset(x, y))
                drawCircle(DarktableColors.graphFg, r, Offset(x, y), style = Stroke(2.dp.toPx()))
            }
            // the brush focus circle at the last pointer position, sized by the brush radius
            // (denoiseprofile_draw's mouse focus circle; redrawn when the Brush slider moves)
            pointer?.let { (px, py) ->
                drawCircle(
                    Color(0.9f, 0.9f, 0.9f, 0.5f), editor.brushRadius * gw,
                    Offset(px * gw, (1f - py) * gh), style = Stroke(1.5.dp.toPx()),
                )
            }
        }
    }
}
