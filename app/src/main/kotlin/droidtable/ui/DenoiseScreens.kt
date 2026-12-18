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
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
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
import androidx.compose.ui.layout.onSizeChanged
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
import kotlinx.coroutines.delay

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
    // zoom/pan of the photo, the same ViewTransform as the darkroom preview and the other full-screen editors
    var transform by remember(editor) { mutableStateOf(ViewTransform()) }
    // the photo follows the curve being edited: after each change (finger up) it is re-rendered with the curve as
    // drawn now, debounced like the retouch and graduated density previews; nothing is applied until the check
    var renderedParams by remember(editor) { mutableStateOf(editor.params()) }
    LaunchedEffect(editor, revision) {
        val params = editor.params()
        if (params.contentEquals(renderedParams)) return@LaunchedEffect
        delay(400) // debounce drags: the effect restarts on every revision change
        model.refreshDenoisePreview()
        renderedParams = params
    }
    BackHandler { model.cancelDenoiseEditor() }
    Column(Modifier.fillMaxSize().background(Color.Black)) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(model::cancelDenoiseEditor) { Text("\u2715", color = Color.White, fontSize = 22.sp) }
            Text("Edit denoise", Modifier.weight(1f), color = Color.White, style = MaterialTheme.typography.titleMedium)
            if (model.denoisePreviewing) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
            if (transform.zoomed) {
                Text(PreviewStatus.zoomLabel(transform.scale, model.editorZoomPercent), color = Color.White, style = MaterialTheme.typography.labelMedium)
                IconButton({ transform = ViewTransform() }) { Text("Fit", color = Color.White, fontSize = 14.sp) }
            }
            IconButton(model::acceptDenoiseEditor) { Text("\u2713", color = Color.White, fontSize = 24.sp) }
        }
        // the photo with the curve's effect as drawn now (re-rendered after each change), else the plain preview;
        // clipped so a zoomed photo cannot paint over the menu bar
        Box(Modifier.weight(1f).fillMaxWidth().clipToBounds(), contentAlignment = Alignment.Center) {
            val shown = model.denoisePreview ?: editing.bitmap
            DenoisePhotoCanvas(
                shown, transform, { transform = it },
                (model.editorFullWidth(shown) ?: model.editorFullWidth(editing.bitmap)) ?: Float.POSITIVE_INFINITY,
                model.editorZoomed,
                { r, p -> model.editorZoomView(shown, r, p) },
            )
            EditorZoomDisposal(model)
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

/**
 * The denoise editor's photo: the current preview with the same zoom and pan as the other full-screen editors —
 * [ViewTransform] (pinch zoom, drag pan, double-tap to 100 % or back to the fit, desktop's 1600 % limit measured
 * against [fullWidth], the photo's 1:1 width). While magnified it reports the visible rectangle and the zoom
 * percent through [onZoomView] ([DarkroomViewModel.editorZoomView]) and draws the engine's sharp render of the
 * visible part over the photo ([drawEditorZoomed]). At scale 1 the photo is drawn fitted with no inset, exactly
 * as before ([CropViewport] at the default transform is the same centered fit).
 */
@Composable
private fun DenoisePhotoCanvas(
    bitmap: android.graphics.Bitmap, transform: ViewTransform, onTransform: (ViewTransform) -> Unit,
    fullWidth: Float, zoomed: EditorZoomed?, onZoomView: (ZoomDetail.Request?, Float?) -> Unit,
) {
    val image = remember(bitmap) { bitmap.asImageBitmap() }
    val zoomedImage = remember(zoomed) { zoomed?.bitmap?.asImageBitmap() }
    var canvasSize by remember(bitmap) { mutableStateOf(IntSize.Zero) }
    // read live in the gesture handlers (the pointerInput keys do not include them)
    val currentTransform by rememberUpdatedState(transform)
    val currentFullWidth by rememberUpdatedState(fullWidth)
    fun fit() = ViewTransform.fit(canvasSize.width.toFloat(), canvasSize.height.toFloat(), bitmap.width, bitmap.height)
    fun viewport(t: ViewTransform) = CropViewport(
        canvasSize.width.toFloat(), canvasSize.height.toFloat(), bitmap.width, bitmap.height, 0f, t.scale, t.offsetX, t.offsetY,
    )
    // the visible part of the photo for its sharp render, and the zoom percent, like the other editors
    LaunchedEffect(transform, canvasSize, bitmap, fullWidth) {
        val v = viewport(transform)
        val request = if (!v.usable) null else EditorZoom.rotatedRequest(
            canvasSize.width.toFloat(), canvasSize.height.toFloat(), v.left, v.top, v.width, v.height,
            0f, bitmap.width, fullWidth,
        )
        onZoomView(request, ViewTransform.percent(transform.scale, fullWidth, fit()))
    }
    Canvas(
        Modifier.fillMaxSize().onSizeChanged { size ->
            val old = canvasSize
            canvasSize = size
            if (old != IntSize.Zero && old != size) {
                // the layout changed (device rotated): keep the image centre where it was, re-clamped for the new size
                onTransform(currentTransform.resizedTo(old.width.toFloat(), old.height.toFloat(), size.width.toFloat(), size.height.toFloat(), fit()))
            }
        }.pointerInput(bitmap) {
            detectTransformGestures { centroid, pan, zoom, _ ->
                val w = canvasSize.width.toFloat()
                val h = canvasSize.height.toFloat()
                val f = fit()
                onTransform(currentTransform.zoomedBy(zoom, centroid.x, centroid.y, w, h, f, ViewTransform.maxScale(currentFullWidth, f)).pannedBy(pan.x, pan.y, w, h, f))
            }
        }.pointerInput(bitmap) {
            detectTapGestures(onDoubleTap = { at ->
                val f = fit()
                onTransform(currentTransform.doubleTapped(at.x, at.y, canvasSize.width.toFloat(), canvasSize.height.toFloat(), f, ViewTransform.doubleTapScale(currentFullWidth, f)))
            })
        },
    ) {
        val v = viewport(transform)
        if (!v.usable) return@Canvas
        drawImage(image, dstOffset = IntOffset(v.left.toInt(), v.top.toInt()), dstSize = IntSize(v.width.toInt(), v.height.toInt()))
        // the sharp render of the visible part while zoomed in
        drawEditorZoomed(zoomed, zoomedImage, bitmap, v.left, v.top, v.width, v.height)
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
                // The double-tap reset is detected in this drag handler, like the atrous graph: the down is
                // consumed here, so a separate detectTapGestures block would never see it (phone check 2026-12-11).
                var lastUp = -1L
                var lastUpPos = Offset.Zero
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val pad = INSET.toPx()
                    val w = size.width.toFloat() - 2 * pad
                    val h = size.height.toFloat() - 2 * pad
                    if (w <= 0f || h <= 0f) return@awaitEachGesture
                    fun fx(x: Float) = ((x - pad) / w).coerceIn(0f, 1f)
                    fun fy(y: Float) = (1f - (y - pad) / h).coerceIn(0f, 1f)
                    down.consume()
                    val doubleTap = lastUp >= 0 && down.uptimeMillis - lastUp < viewConfiguration.doubleTapTimeoutMillis &&
                        (down.position - lastUpPos).getDistance() < viewConfiguration.touchSlop * 4
                    if (doubleTap) {
                        // desktop's double-tap on the graph resets the channel (denoiseprofile_button_press)
                        editor.resetChannel()
                        pointer = null
                        lastUp = -1L // a third tap must not reset again
                        onChanged()
                    } else {
                        editor.press(fx(down.position.x), fy(down.position.y))
                        pointer = fx(down.position.x) to fy(down.position.y)
                        onChanged()
                    }
                    while (true) {
                        val event = awaitPointerEvent()
                        val pressed = event.changes.filter { it.pressed }
                        if (pressed.isEmpty()) {
                            if (!doubleTap) {
                                lastUp = event.changes.firstOrNull()?.uptimeMillis ?: down.uptimeMillis
                                lastUpPos = event.changes.firstOrNull()?.position ?: down.position
                            }
                            break
                        }
                        event.changes.forEach { it.consume() }
                        if (doubleTap) continue
                        val c = pressed.firstOrNull { it.id == down.id } ?: pressed.first()
                        editor.drag(fx(c.position.x), fy(c.position.y))
                        pointer = fx(c.position.x) to fy(c.position.y)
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
