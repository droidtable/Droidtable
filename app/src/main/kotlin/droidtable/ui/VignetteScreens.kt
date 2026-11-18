// SPDX-License-Identifier: GPL-3.0-or-later
package droidtable.ui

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
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconToggleButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.IntOffset
import droidtable.R
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/*
 * The full-screen vignette overlay editor of the vignette card's "Edit vignette" button, like desktop's
 * vignette overlay: the preview is shown fitted into the view, the inner ellipse is the fall-off start and
 * the outer one the fall-off end, and the area outside is shaded. Drag the crosshair to move the center, an
 * inner-ring handle to set the fall-off start, an outer-ring handle to set the fall-off radius. X and the
 * back gesture cancel, OK commits through the normal edit path (DarkroomViewModel.acceptVignetteEditor).
 * Compose UI cannot run as a JVM test, so all geometry sits in VignetteGeometry (VignetteGeometryTest).
 */

@Composable
fun VignetteEditorScreen(model: DarkroomViewModel) {
    val editing = model.vignetteEditing ?: return
    val bitmap = editing.bitmap
    BackHandler { model.cancelVignetteEditor() }
    var params by remember(editing) { mutableStateOf(editing.initial) }
    var viewW by remember { mutableStateOf(0f) }
    var viewH by remember { mutableStateOf(0f) }
    var grabbed by remember { mutableStateOf<VignetteGeometry.HandlePos?>(null) }
    // the chain toggle: on (default) each ring drives its own parameter; off, the outer ring loses its
    // handles and the inner ring drives the width/height ratio (only meaningful with autoratio off)
    var linked by remember(editing) { mutableStateOf(true) }
    val imageBitmap = remember(bitmap) { bitmap.asImageBitmap() }

    Column(Modifier.fillMaxSize().background(Color.Black)) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { model.cancelVignetteEditor() }) {
                Text("\u2715", color = Color.White, fontSize = 22.sp)
            }
            Text(
                "Vignette: %.0f%% + %.0f%%".format(params.scale, params.falloff),
                Modifier.weight(1f), color = Color.White, style = MaterialTheme.typography.titleMedium,
            )
            if (!params.autoratio) {
                IconToggleButton(checked = linked, onCheckedChange = { linked = it }) {
                    Icon(
                        painterResource(R.drawable.ic_link), "Link the rings",
                        tint = if (linked) Color.White else Color.Gray,
                    )
                }
            }
            IconButton(onClick = { model.acceptVignetteEditor(params) }) {
                Text("\u2713", color = Color.White, fontSize = 24.sp)
            }
        }
        Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
            Canvas(
                Modifier.fillMaxSize().onSizeChanged {
                    viewW = it.width.toFloat(); viewH = it.height.toFloat()
                }.pointerInput(Unit) {
                    awaitEachGesture {
                        val down = awaitFirstDown()
                        if (!down.pressed) return@awaitEachGesture
                        val hit = VignetteGeometry.handleAt(down.position.x, down.position.y,
                            VignetteGeometry.handles(params, viewW, viewH, bitmap.width, bitmap.height, linked))
                        grabbed = hit
                        if (hit != null) {
                            drag(down.id) { change ->
                                if (!change.pressed) return@drag
                                val img = VignetteGeometry.viewToImage(change.position.x, change.position.y, viewW, viewH, bitmap.width, bitmap.height)
                                    ?: return@drag
                                params = VignetteGeometry.dragTo(hit, img.first, img.second, params, bitmap.width, bitmap.height, linked)
                            }
                        }
                        grabbed = null
                    }
                },
            ) {
                val fit = ViewTransform.fit(size.width, size.height, bitmap.width, bitmap.height)
                val originX = (size.width - fit.width) / 2f
                val originY = (size.height - fit.height) / 2f
                drawImage(imageBitmap, dstOffset = IntOffset(originX.toInt(), originY.toInt()), dstSize = IntSize(fit.width.toInt(), fit.height.toInt()))
    
                val centerImg = VignetteGeometry.centerPx(params, bitmap.width, bitmap.height)
                val (innerImg, outerImg) = VignetteGeometry.semiAxes(params, bitmap.width, bitmap.height)
                val (cx, cy) = VignetteGeometry.imageToView(centerImg.first, centerImg.second, size.width, size.height, bitmap.width, bitmap.height)
                val sx = fit.width / bitmap.width
                val sy = fit.height / bitmap.height
                val innerV = (innerImg.first * sx) to (innerImg.second * sy)
                val outerV = (outerImg.first * sx) to (outerImg.second * sy)
    
                // shade outside the outer ellipse
                val shade = Path().apply {
                    fillType = PathFillType.EvenOdd
                    addRect(androidx.compose.ui.geometry.Rect(0f, 0f, size.width, size.height))
                    addOval(androidx.compose.ui.geometry.Rect(cx - outerV.first, cy - outerV.second, cx + outerV.first, cy + outerV.second))
                }
                drawPath(shade, Color.Black.copy(alpha = 0.45f))
                // the two rings
                drawOval(Color.White, Offset(cx - innerV.first, cy - innerV.second), androidx.compose.ui.geometry.Size(innerV.first * 2, innerV.second * 2), style = Stroke(2.dp.toPx()))
                drawOval(Color.White.copy(alpha = 0.8f), Offset(cx - outerV.first, cy - outerV.second), androidx.compose.ui.geometry.Size(outerV.first * 2, outerV.second * 2), style = Stroke(2.dp.toPx()))
                // the center crosshair
                drawLine(Color.White, Offset(cx - 10.dp.toPx(), cy), Offset(cx + 10.dp.toPx(), cy), 2.dp.toPx())
                drawLine(Color.White, Offset(cx, cy - 10.dp.toPx()), Offset(cx, cy + 10.dp.toPx()), 2.dp.toPx())
                // the handles; the grabbed one is drawn larger
                for (h in VignetteGeometry.handles(params, size.width, size.height, bitmap.width, bitmap.height, linked)) {
                    val active = grabbed != null && grabbed!!.handle == h.handle && grabbed!!.axis == h.axis
                    drawCircle(Color.White, if (active) 9.dp.toPx() else 6.dp.toPx(), Offset(h.x, h.y))
                }
            }
        }
    }
}
