// SPDX-License-Identifier: GPL-3.0-or-later
package darkdroid.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/*
 * The full-screen straightening editor of the rotate and perspective card. Compose UI cannot run as a JVM test, so the
 * logic sits in tested classes: the line, its angle and the preview turn in RotateEditor (RotateEditorTest), the
 * commit in DarkroomModel (AshiftModelTest) and the touch-to-image math in CropViewport (CropViewportTest). What
 * remains here is drawing and wiring, checked on the phone.
 */

/**
 * The level image (ashift's rotation 0, no crop) with a fixed grid. In view A the user draws a line along something
 * that should be horizontal or vertical and drags its end dots; view B shows the image turned by the resulting
 * rotation, and the line can be drawn and dragged there too. X and the back gesture cancel, the check button applies
 * the rotation.
 */
@Composable
fun RotateEditorScreen(model: DarkroomViewModel) {
    val editing = model.rotateEditing ?: return
    val editor = editing.editor
    var revision by remember(editor) { mutableIntStateOf(0) }
    // the displayed image size in pixels, needed for the line's angle and minimum length
    var shown by remember(editor) { mutableStateOf(0f to 0f) }
    BackHandler { model.cancelRotateEditor() }
    Column(Modifier.fillMaxSize().background(Color.Black)) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(model::cancelRotateEditor) { Text("\u2715", color = Color.White, fontSize = 22.sp) }
            check(revision >= 0) // recomposes the title with the current angle
            val angle = editor.result(shown.first, shown.second) ?: editor.rotation
            Text(
                "Rotation: %.2f\u00B0".format(angle), Modifier.weight(1f), color = Color.White,
                style = MaterialTheme.typography.titleMedium,
            )
            TextButton({ editor.togglePreview(); revision++ }, enabled = editing.image != null) {
                Text(if (editor.rotatedPreview) "Line" else "Preview", color = Color.White)
            }
            IconButton({ model.acceptRotateEditor(shown.first, shown.second) }, enabled = editing.image != null) {
                Text("\u2713", color = if (editing.image != null) Color.White else Color.Gray, fontSize = 24.sp)
            }
        }
        Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
            val image = editing.image
            if (image == null) {
                CircularProgressIndicator()
            } else {
                RotateCanvas(editor, image, revision, { w, h -> shown = w to h }) { revision++ }
            }
        }
        Text(
            if (editor.rotatedPreview) "Preview of the rotated image. Draw or drag the line to adjust it."
            else "Draw a line along a horizontal or vertical edge.",
            Modifier.padding(12.dp), color = Color.White, style = MaterialTheme.typography.bodyMedium,
        )
    }
}

@Composable
private fun RotateCanvas(
    editor: RotateEditor,
    bitmap: android.graphics.Bitmap,
    revision: Int,
    onShown: (Float, Float) -> Unit,
    onChanged: () -> Unit,
) {
    val image = remember(bitmap) { bitmap.asImageBitmap() }
    val density = LocalDensity.current
    val insetPx = with(density) { 24.dp.toPx() }
    val touchPx = with(density) { 24.dp.toPx() }
    val dotPx = with(density) { 6.dp.toPx() }
    val linePx = with(density) { 2.dp.toPx() }
    val gridPx = with(density) { 40.dp.toPx() }
    var canvasSize by remember { mutableStateOf(IntSize.Zero) }
    fun viewport() = CropViewport(canvasSize.width.toFloat(), canvasSize.height.toFloat(), bitmap.width, bitmap.height, insetPx)
    Canvas(
        Modifier.fillMaxSize().onSizeChanged {
            canvasSize = it
            val v = viewport()
            onShown(v.width, v.height)
        }.pointerInput(editor, bitmap) {
            awaitEachGesture {
                val down = awaitFirstDown()
                val v = viewport()
                if (!v.usable) return@awaitEachGesture
                fun point(o: Offset) = RotateEditor.Point(v.fractionX(o.x), v.fractionY(o.y))
                editor.press(point(down.position), v.width, v.height, touchPx)
                down.consume()
                onChanged()
                drag(down.id) { change ->
                    editor.drag(point(change.position))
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
        val centre = Offset(v.left + v.width / 2, v.top + v.height / 2)
        clipRect(v.left, v.top, v.left + v.width, v.top + v.height) {
            val turn = editor.displayTurn(v.width, v.height)
            rotate(turn, pivot = centre) {
                drawImage(
                    image, dstOffset = IntOffset(v.left.toInt(), v.top.toInt()),
                    dstSize = IntSize(v.width.toInt(), v.height.toInt()),
                )
            }
        }
        val grid = Color.White.copy(alpha = 0.35f)
        var x = centre.x % gridPx
        while (x < size.width) {
            if (x >= v.left && x <= v.left + v.width) drawLine(grid, Offset(x, v.top), Offset(x, v.top + v.height), linePx / 2)
            x += gridPx
        }
        var y = centre.y % gridPx
        while (y < size.height) {
            if (y >= v.top && y <= v.top + v.height) drawLine(grid, Offset(v.left, y), Offset(v.left + v.width, y), linePx / 2)
            y += gridPx
        }
        val a = editor.start
        val b = editor.end
        if (a != null && b != null) {
            val sa = editor.shown(a, v.width, v.height)
            val sb = editor.shown(b, v.width, v.height)
            val pa = Offset(v.pixelX(sa.x), v.pixelY(sa.y))
            val pb = Offset(v.pixelX(sb.x), v.pixelY(sb.y))
            val colour = if (editor.lengthPx(v.width, v.height) < RotateEditor.MIN_LINE_PX) Color.Gray else Color.Yellow
            drawLine(colour, pa, pb, linePx)
            drawCircle(colour, dotPx, pa)
            drawCircle(colour, dotPx, pb)
        }
    }
}