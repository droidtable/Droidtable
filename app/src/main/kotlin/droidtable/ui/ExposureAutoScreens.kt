// SPDX-License-Identifier: GPL-3.0-or-later
package droidtable.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/*
 * The full-screen region editor of the pipette ("auto") buttons — the exposure card's "Auto exposure" and the
 * color balance rgb mask fulcrums — like desktop's spot picker box. The preview is shown fitted into the view;
 * the user drags a rectangle over it. X and the back gesture cancel, the check button asks the engine for the
 * region's value for the picked parameter (DarkroomViewModel.acceptAutoPick). Compose UI cannot run as a JVM
 * test, so the view-to-image mapping sits in ExposureAutoGeometry (ExposureAutoGeometryTest).
 */

@Composable
fun AutoPickEditorScreen(model: DarkroomViewModel) {
    val pick = model.autoPick ?: return
    val bitmap = pick.bitmap
    BackHandler { model.cancelAutoPick() }
    var viewW by remember { mutableStateOf(0f) }
    var viewH by remember { mutableStateOf(0f) }
    var dragStart by remember { mutableStateOf<Offset?>(null) }
    var rect by remember { mutableStateOf<Rect?>(null) }
    val imageBitmap = remember(bitmap) { bitmap.asImageBitmap() }
    val box = rect?.let { ExposureAutoGeometry.normalizedBox(it, viewW, viewH, bitmap.width, bitmap.height) }

    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        Canvas(
            Modifier.fillMaxSize().onSizeChanged {
                viewW = it.width.toFloat(); viewH = it.height.toFloat()
            }.pointerInput(Unit) {
                awaitEachGesture {
                    val down = awaitFirstDown()
                    if (!down.pressed) return@awaitEachGesture
                    dragStart = down.position
                    rect = Rect(down.position, down.position)
                    drag(down.id) { change ->
                        if (!change.pressed) return@drag
                        val start = dragStart ?: change.position
                        rect = Rect(start, change.position)
                    }
                }
            },
        ) {
            val fit = ViewTransform.fit(size.width, size.height, bitmap.width, bitmap.height)
            val originX = (size.width - fit.width) / 2f
            val originY = (size.height - fit.height) / 2f
            drawImage(
                imageBitmap, dstOffset = IntOffset(originX.toInt(), originY.toInt()),
                dstSize = androidx.compose.ui.unit.IntSize(fit.width.toInt(), fit.height.toInt()),
            )
            rect?.let {
                drawRect(
                    Color.White, topLeft = Offset(it.left, it.top),
                    size = androidx.compose.ui.geometry.Size(it.width, it.height), style = androidx.compose.ui.graphics.drawscope.Stroke(2.dp.toPx()),
                )
            }
        }
        Row(Modifier.fillMaxWidth().align(Alignment.TopCenter).padding(8.dp)) {
            IconButton(onClick = { model.cancelAutoPick() }) {
                Icon(painterResource(android.R.drawable.ic_menu_close_clear_cancel), "Cancel")
            }
            Text(
                pick.hint ?: AUTO_PICK_HINTS[pick.fieldId] ?: "Drag a region to measure",
                Modifier.weight(1f).padding(top = 12.dp), fontSize = 14.sp,
            )
            TextButton(onClick = { box?.let(model::acceptAutoPick) }, enabled = box != null) { Text("OK") }
        }
    }
}
