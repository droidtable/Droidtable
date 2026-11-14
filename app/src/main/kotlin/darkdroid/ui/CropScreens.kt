// SPDX-License-Identifier: GPL-3.0-or-later
package darkdroid.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/*
 * The crop card's controls and the full-screen crop editor. Compose UI cannot run as a JVM test, so the logic sits in
 * tested classes: the box, ratio and drag rules in CropGeometry/CropEditor, the card state and commits in
 * DarkroomModel (CropModelTest), and the touch-to-image math in CropViewport (CropViewportTest). What remains here is
 * drawing and wiring, checked on the phone.
 */

private val EDGE_LABELS = listOf(
    CropGeometry.Edge.LEFT to "Left", CropGeometry.Edge.RIGHT to "Right",
    CropGeometry.Edge.TOP to "Top", CropGeometry.Edge.BOTTOM to "Bottom",
)

/** The aspect dropdown and the portrait/landscape toggle, used in the card and in the editor. */
@Composable
private fun CropAspectRow(aspectIndex: Int, portrait: Boolean, enabled: Boolean, onAspect: (Int) -> Unit, onTogglePortrait: () -> Unit) {
    var open by remember { mutableStateOf(false) }
    val fixed = aspectIndex > CropGeometry.FREEHAND
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.weight(1f)) {
            OutlinedButton({ open = true }, Modifier.fillMaxWidth(), enabled = enabled) {
                Text(CropGeometry.ASPECTS.getOrNull(aspectIndex)?.label ?: "custom", Modifier.weight(1f), maxLines = 1)
                Text("\u25BE")
            }
            DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                CropGeometry.ASPECTS.forEachIndexed { i, aspect ->
                    DropdownMenuItem(text = { Text(aspect.label) }, onClick = { open = false; onAspect(i) })
                }
            }
        }
        OutlinedButton(onTogglePortrait, enabled = enabled && fixed) { Text(if (portrait) "Portrait" else "Landscape") }
    }
}

/** The crop card's body: aspect, margins in percent and "Edit crop". */
@Composable
fun CropControls(model: DarkroomViewModel) {
    val state = model.cropState ?: return
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text("Aspect", style = MaterialTheme.typography.bodyMedium)
        CropAspectRow(state.aspectIndex, state.portrait, state.editable, model::setCropAspect) { model.toggleCropPortrait() }
        EDGE_LABELS.forEach { (edge, label) ->
            val margin = state.margins[edge] ?: 0f
            // a drag only shows its value; the edit (and the preview recompute) happens on release
            var dragMargin by remember(edge) { mutableStateOf<Float?>(null) }
            val shown = dragMargin ?: margin
            var entering by remember(edge) { mutableStateOf(false) }
            Text(
                "$label margin: %.1f %%".format(shown * 100), style = MaterialTheme.typography.bodyMedium,
                // tap the value for numeric entry in percent
                modifier = Modifier.fillMaxWidth().clickable(enabled = state.editable) { entering = true },
            )
            if (entering) ValueEntryDialog(
                "$label margin (%)", "%.1f".format(margin * 100), 0f, 1f, 100f,
                onSet = { model.setCropMargin(edge, it); entering = false }, onDismiss = { entering = false },
            )
            Slider(
                value = shown, onValueChange = { dragMargin = it },
                onValueChangeFinished = {
                    dragMargin?.let { model.setCropMargin(edge, it) }
                    dragMargin = null
                },
                valueRange = 0f..1f, enabled = state.editable,
            )
        }
        FilledTonalButton(model::openCropEditor, Modifier.fillMaxWidth(), enabled = state.editable) { Text("Edit crop") }
        if (!state.editable) Text("Available once the preview is shown.", style = MaterialTheme.typography.labelMedium)
    }
}

/**
 * The full-screen crop editor: the uncropped image, the box with handles at the corners and edge midpoints, a
 * rule-of-thirds grid and the darkened outside. X and the back gesture cancel, the check button accepts. Dragging
 * changes only the editor; nothing renders until it is accepted.
 */
@Composable
fun CropEditorScreen(model: DarkroomViewModel) {
    val editing = model.cropEditing ?: return
    val editor = editing.editor
    // the editor is a plain object; this counter tells Compose to redraw after it changed
    var revision by remember(editor) { mutableIntStateOf(0) }
    BackHandler { model.cancelCropEditor() }
    Column(Modifier.fillMaxSize().background(Color.Black)) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(model::cancelCropEditor) { Text("\u2715", color = Color.White, fontSize = 22.sp) }
            Text("Crop", Modifier.weight(1f), color = Color.White, style = MaterialTheme.typography.titleMedium)
            IconButton(model::acceptCropEditor, enabled = editing.image != null) {
                Text("\u2713", color = if (editing.image != null) Color.White else Color.Gray, fontSize = 24.sp)
            }
        }
        Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
            val image = editing.image
            if (image == null) CircularProgressIndicator() else CropCanvas(editor, image, revision) { revision++ }
        }
        Box(Modifier.padding(12.dp)) {
            check(revision >= 0) // recomposes the row with the editor's current ratio
            CropAspectRow(
                editor.aspectIndex, editor.portrait, editing.image != null,
                { editor.setAspect(it); revision++ }, { editor.togglePortrait(); revision++ },
            )
        }
    }
}

@Composable
private fun CropCanvas(editor: CropEditor, bitmap: android.graphics.Bitmap, revision: Int, onChanged: () -> Unit) {
    val image = remember(bitmap) { bitmap.asImageBitmap() }
    val density = LocalDensity.current
    val insetPx = with(density) { 24.dp.toPx() }
    val touchPx = with(density) { 24.dp.toPx() }
    val handlePx = with(density) { 6.dp.toPx() }
    val linePx = with(density) { 2.dp.toPx() }
    var canvasSize by remember { mutableStateOf(IntSize.Zero) }
    fun viewport() = CropViewport(canvasSize.width.toFloat(), canvasSize.height.toFloat(), bitmap.width, bitmap.height, insetPx)
    Canvas(
        Modifier.fillMaxSize().onSizeChanged { canvasSize = it }.pointerInput(editor, bitmap) {
            awaitEachGesture {
                val down = awaitFirstDown()
                val v = viewport()
                if (!v.usable) return@awaitEachGesture
                val hit = editor.press(
                    v.fractionX(down.position.x), v.fractionY(down.position.y), v.toleranceX(touchPx), v.toleranceY(touchPx),
                )
                if (!hit) return@awaitEachGesture
                down.consume()
                onChanged()
                drag(down.id) { change ->
                    editor.move(v.fractionX(change.position.x), v.fractionY(change.position.y))
                    change.consume()
                    onChanged()
                }
                editor.release()
                onChanged()
            }
        },
    ) {
        check(revision >= 0) // redraws when the editor changed
        val v = viewport()
        if (!v.usable) return@Canvas
        drawImage(
            image, dstOffset = IntOffset(v.left.toInt(), v.top.toInt()), dstSize = IntSize(v.width.toInt(), v.height.toInt()),
        )
        val box = editor.box
        val l = v.pixelX(box.x)
        val t = v.pixelY(box.y)
        val r = v.pixelX(box.right)
        val b = v.pixelY(box.bottom)
        val shade = Color.Black.copy(alpha = 0.6f)
        drawRect(shade, Offset(v.left, v.top), Size(v.width, t - v.top))
        drawRect(shade, Offset(v.left, b), Size(v.width, v.top + v.height - b))
        drawRect(shade, Offset(v.left, t), Size(l - v.left, b - t))
        drawRect(shade, Offset(r, t), Size(v.left + v.width - r, b - t))
        val grid = Color.White.copy(alpha = 0.5f)
        for (i in 1..2) {
            val x = l + (r - l) * i / 3
            val y = t + (b - t) * i / 3
            drawLine(grid, Offset(x, t), Offset(x, b), strokeWidth = linePx / 2)
            drawLine(grid, Offset(l, y), Offset(r, y), strokeWidth = linePx / 2)
        }
        drawRect(Color.White, Offset(l, t), Size(r - l, b - t), style = Stroke(linePx))
        val mx = (l + r) / 2
        val my = (t + b) / 2
        listOf(l to t, mx to t, r to t, r to my, r to b, mx to b, l to b, l to my).forEach { (x, y) ->
            drawCircle(Color.White, handlePx, Offset(x, y))
        }
    }
}
