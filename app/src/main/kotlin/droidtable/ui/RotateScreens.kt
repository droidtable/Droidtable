// SPDX-License-Identifier: GPL-3.0-or-later
package droidtable.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalIconToggleButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.VerticalDivider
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
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import droidtable.R

/*
 * The full-screen straightening editor of the rotate and perspective card. Compose UI cannot run as a JVM test, so the
 * logic sits in tested classes: the line, its angle and the preview turn in RotateEditor (RotateEditorTest), the
 * commit in DarkroomModel (AshiftModelTest) and the touch-to-image math in CropViewport (CropViewportTest). What
 * remains here is drawing and wiring, checked on the phone.
 */

/**
 * The level image (ashift's rotation 0, no crop) with a fixed grid. In view A the user draws a line along something
 * that should be horizontal or vertical and drags its end dots; view B shows the image turned by the resulting
 * rotation, and the line can be drawn and dragged there too. While the line is drawn or an end dot is dragged, a loupe
 * magnifies the finger's surroundings (3x, in the top corner away from it) so the endpoints can be placed precisely,
 * like the mask editor's loupe. X and the back gesture cancel, the check button applies
 * the rotation. The magnifier button switches to zoom mode: pinch, drag and double-tap then only zoom and move the
 * image ([ViewTransform]) and the line is not touched. Like the other editors, landscape puts the menu bar as a
 * vertical strip on the right screen edge; the angle and the hint then overlay the canvas.
 */
@Composable
fun RotateEditorScreen(model: DarkroomViewModel) {
    val editing = model.rotateEditing ?: return
    val editor = editing.editor
    var revision by remember(editor) { mutableIntStateOf(0) }
    // the displayed image size in pixels, needed for the line's angle and minimum length
    var shown by remember(editor) { mutableStateOf(0f to 0f) }
    // zoom mode (the menubar's magnifier button): gestures pan/zoom the image and never touch the line
    var zoomMode by remember(editor) { mutableStateOf(false) }
    // zoom/pan of the canvas, the same ViewTransform as the darkroom preview; reset per editor session
    var transform by remember(editor) { mutableStateOf(ViewTransform()) }
    BackHandler { model.cancelRotateEditor() }
    check(revision >= 0) // recomposes the angle with the current line
    val angle = editor.result(shown.first, shown.second) ?: editor.rotation
    val imageReady = editing.image != null
    val onAccept: () -> Unit = { model.acceptRotateEditor(shown.first, shown.second) }
    val onChanged: () -> Unit = { revision++ }
    val hint = if (zoomMode) "Zoom mode: pinch or double-tap to zoom, drag to move the image. The line is not changed."
        else if (editor.rotatedPreview) "Preview of the rotated image. Draw or drag the line to adjust it."
        else "Draw a line along a horizontal or vertical edge."
    val mode = LayoutMode.forWidth(LocalConfiguration.current.screenWidthDp)
    val landscape = mode != LayoutMode.COMPACT ||
        LocalConfiguration.current.screenWidthDp > LocalConfiguration.current.screenHeightDp
    val canvas: @Composable (Modifier) -> Unit = { modifier ->
        // clipped: a zoomed photo must not paint over the menu bar or the controls
        Box(modifier.clipToBounds(), contentAlignment = Alignment.Center) {
            val image = editing.image
            if (image == null) {
                CircularProgressIndicator()
            } else {
                RotateCanvas(
                    editor, image, revision, zoomMode, transform, { transform = it }, { w, h -> shown = w to h },
                    model.editorFullWidth(image) ?: Float.POSITIVE_INFINITY, model.editorZoomed,
                    { r, p -> model.editorZoomView(image, r, p) },
                ) { revision++ }
                EditorZoomDisposal(model)
            }
            if (landscape) {
                // the side bar has no room for a title: the angle and the hint overlay the canvas edges
                Column(Modifier.fillMaxSize().padding(8.dp)) {
                    Text(
                        "Rotation: %.2f\u00B0".format(angle), color = Color.White, style = MaterialTheme.typography.titleMedium,
                        modifier = Modifier.background(Color.Black.copy(alpha = 0.55f)).padding(horizontal = 8.dp, vertical = 4.dp),
                    )
                    Spacer(Modifier.weight(1f))
                    Text(
                        hint, color = Color.White, style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.background(Color.Black.copy(alpha = 0.55f)).padding(horizontal = 8.dp, vertical = 4.dp),
                    )
                }
            }
        }
    }
    if (landscape) {
        Row(Modifier.fillMaxSize().background(Color.Black)) {
            canvas(Modifier.weight(1f).fillMaxHeight())
            VerticalDivider()
            RotateSideMenuBar(model, editor, zoomMode, { zoomMode = !zoomMode }, transform, { transform = it }, onAccept, imageReady, onChanged)
        }
    } else {
        Column(Modifier.fillMaxSize().background(Color.Black)) {
            RotateMenuBar(model, editor, angle, zoomMode, { zoomMode = !zoomMode }, transform, { transform = it }, onAccept, imageReady, onChanged)
            canvas(Modifier.weight(1f).fillMaxWidth())
            Text(hint, Modifier.padding(12.dp), color = Color.White, style = MaterialTheme.typography.bodyMedium)
        }
    }
}

/** Portrait menu bar: X cancels, the title with the current angle, the zoom toggle, the preview toggle, the check accepts. */
@Composable
private fun RotateMenuBar(
    model: DarkroomViewModel, editor: RotateEditor, angle: Float,
    zoomMode: Boolean, onZoomMode: () -> Unit,
    transform: ViewTransform, onResetTransform: (ViewTransform) -> Unit,
    onAccept: () -> Unit, imageReady: Boolean, onChanged: () -> Unit,
) {
    // opaque dark background: a zoomed photo must not show through behind the icons
    Row(Modifier.fillMaxWidth().background(Color.Black).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        IconButton(model::cancelRotateEditor) { Text("\u2715", color = Color.White, fontSize = 22.sp) }
        Text(
            "Rotation: %.2f\u00B0".format(angle), Modifier.weight(1f), color = Color.White,
            style = MaterialTheme.typography.titleMedium,
        )
        ZoomToggle(zoomMode, onZoomMode)
        if (transform.zoomed) {
            Text(PreviewStatus.zoomLabel(transform.scale, model.editorZoomPercent), color = Color.White, style = MaterialTheme.typography.labelMedium)
            IconButton({ onResetTransform(ViewTransform()) }) { Text("Fit", color = Color.White, fontSize = 14.sp) }
        }
        PreviewToggle(editor.rotatedPreview, imageReady) { editor.togglePreview(); onChanged() }
        IconButton(onAccept, enabled = imageReady) {
            Text("\u2713", color = if (imageReady) Color.White else Color.Gray, fontSize = 24.sp)
        }
    }
}

/**
 * Right-side bar of the rotate editor in landscape, like the other editors': the check button accepts on top, then
 * cancel, the zoom and preview toggles; the zoom reset sits at the bottom.
 */
@Composable
private fun RotateSideMenuBar(
    model: DarkroomViewModel, editor: RotateEditor,
    zoomMode: Boolean, onZoomMode: () -> Unit,
    transform: ViewTransform, onResetTransform: (ViewTransform) -> Unit,
    onAccept: () -> Unit, imageReady: Boolean, onChanged: () -> Unit,
) {
    Column(
        // opaque dark background: a zoomed photo must not show through behind the icons
        Modifier.width(LayoutMode.MENU_BAR_DP.dp).fillMaxHeight().background(Color.Black).padding(vertical = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        IconButton(onAccept, enabled = imageReady) {
            Text("\u2713", color = if (imageReady) Color.White else Color.Gray, fontSize = 24.sp)
        }
        IconButton(model::cancelRotateEditor) { Text("\u2715", color = Color.White, fontSize = 22.sp) }
        ZoomToggle(zoomMode, onZoomMode)
        PreviewToggle(editor.rotatedPreview, imageReady) { editor.togglePreview(); onChanged() }
        Spacer(Modifier.weight(1f))
        if (transform.zoomed) {
            IconButton({ onResetTransform(ViewTransform()) }) { Text("Fit", color = Color.White, fontSize = 14.sp) }
        }
    }
}

/** The zoom-mode toggle: the magnifier, highlighted while on. */
@Composable
private fun ZoomToggle(on: Boolean, onClick: () -> Unit) {
    IconButton(
        onClick = onClick,
        colors = if (on) IconButtonDefaults.iconButtonColors(
            containerColor = MaterialTheme.colorScheme.primaryContainer,
            contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
        ) else IconButtonDefaults.iconButtonColors(),
    ) {
        Icon(
            painterResource(R.drawable.ic_zoom),
            if (on) "Leave the zoom mode" else "Zoom and move the image without touching the line",
            Modifier.size(20.dp),
        )
    }
}

/**
 * The preview vs line toggle: the eye, like the menubar toggles of the darkroom — checked (filled) shows the rotated
 * image (preview mode), unchecked (transparent) the line mode.
 */
@Composable
private fun PreviewToggle(on: Boolean, enabled: Boolean, onClick: () -> Unit) {
    FilledTonalIconToggleButton(
        checked = on, onCheckedChange = { onClick() }, enabled = enabled,
        colors = IconButtonDefaults.filledTonalIconToggleButtonColors().withTransparentUncheckedContainer(),
        modifier = Modifier.semantics { stateDescription = if (on) "preview" else "line" },
    ) {
        Icon(painterResource(R.drawable.ic_mask_show), if (on) "Show the line view" else "Preview the rotated image")
    }
}

@Composable
private fun RotateCanvas(
    editor: RotateEditor,
    bitmap: android.graphics.Bitmap,
    revision: Int,
    zoomMode: Boolean,
    transform: ViewTransform,
    onTransform: (ViewTransform) -> Unit,
    onShown: (Float, Float) -> Unit,
    fullWidth: Float,
    zoomed: EditorZoomed?,
    onZoomView: (ZoomDetail.Request?, Float?) -> Unit,
    onChanged: () -> Unit,
) {
    val image = remember(bitmap) { bitmap.asImageBitmap() }
    val zoomedImage = remember(zoomed) { zoomed?.bitmap?.asImageBitmap() }
    val currentFullWidth by rememberUpdatedState(fullWidth)
    val density = LocalDensity.current
    val insetPx = with(density) { 24.dp.toPx() }
    val touchPx = with(density) { 24.dp.toPx() }
    val dotPx = with(density) { 6.dp.toPx() }
    val linePx = with(density) { 2.dp.toPx() }
    val gridPx = with(density) { 40.dp.toPx() }
    val loupePx = with(density) { 64.dp.toPx() }
    val marginPx = with(density) { 12.dp.toPx() }
    var canvasSize by remember { mutableStateOf(IntSize.Zero) }
    // the loupe: the finger's canvas position while the line is drawn or an end dot is dragged
    var loupe by remember(editor) { mutableStateOf<Offset?>(null) }
    // read live in the gesture handlers (the pointerInput keys do not include the transform)
    val currentTransform by rememberUpdatedState(transform)
    // the scale-1 fit keeps the inset margin; pan is free against the full canvas, like the mask editor
    fun fit() = ViewTransform.fit(
        (canvasSize.width - 2 * insetPx).toFloat().coerceAtLeast(0f),
        (canvasSize.height - 2 * insetPx).toFloat().coerceAtLeast(0f),
        bitmap.width, bitmap.height,
    )
    fun viewport(t: ViewTransform) = CropViewport(
        canvasSize.width.toFloat(), canvasSize.height.toFloat(), bitmap.width, bitmap.height, insetPx,
        t.scale, t.offsetX, t.offsetY,
    )
    // the visible part of the (possibly turned) photo for its sharp render, and the zoom percent
    LaunchedEffect(transform, canvasSize, bitmap, fullWidth, revision) {
        val v = viewport(transform)
        val request = if (!v.usable) null else EditorZoom.rotatedRequest(
            canvasSize.width.toFloat(), canvasSize.height.toFloat(), v.left, v.top, v.width, v.height,
            editor.displayTurn(v.width, v.height), bitmap.width, fullWidth,
        )
        onZoomView(request, ViewTransform.percent(transform.scale, fullWidth, fit()))
    }
    Canvas(
        // clipped to the canvas: a zoomed image must not draw over the menu bar and the hint
        Modifier.fillMaxSize().clipToBounds().onSizeChanged { size ->
            val old = canvasSize
            canvasSize = size
            val f = fit()
            onShown(f.width, f.height)
            if (old != IntSize.Zero && old != size) {
                // the layout changed (device rotated): keep the image centre where it was, re-clamped for the new size
                onTransform(currentTransform.resizedTo(old.width.toFloat(), old.height.toFloat(), size.width.toFloat(), size.height.toFloat(), f))
            }
        }.pointerInput(editor, bitmap, zoomMode) {
            if (zoomMode) {
                // zoom mode: pinch zooms about the centroid, a drag pans; the line is never touched
                detectTransformGestures { centroid, pan, zoom, _ ->
                    val w = canvasSize.width.toFloat()
                    val h = canvasSize.height.toFloat()
                    onTransform(currentTransform.zoomedBy(zoom, centroid.x, centroid.y, w, h, fit(), ViewTransform.maxScale(currentFullWidth, fit())).pannedBy(pan.x, pan.y, w, h, fit()))
                    onChanged()
                }
            } else {
                awaitEachGesture {
                    val down = awaitFirstDown()
                    val v = viewport(currentTransform)
                    if (!v.usable) return@awaitEachGesture
                    fun point(o: Offset) = RotateEditor.Point(v.fractionX(o.x), v.fractionY(o.y))
                    editor.press(point(down.position), v.width, v.height, touchPx)
                    loupe = down.position
                    down.consume()
                    onChanged()
                    drag(down.id) { change ->
                        editor.drag(point(change.position))
                        loupe = change.position
                        change.consume()
                        onChanged()
                    }
                    editor.release()
                    loupe = null
                    onChanged()
                }
            }
        }.pointerInput(editor, bitmap, zoomMode) {
            // zoom mode only: double tap zooms in at the tap, or back to the fit when already zoomed
            if (zoomMode) detectTapGestures(onDoubleTap = { at ->
                onTransform(currentTransform.doubleTapped(at.x, at.y, canvasSize.width.toFloat(), canvasSize.height.toFloat(), fit(), ViewTransform.doubleTapScale(currentFullWidth, fit())))
                onChanged()
            })
        },
    ) {
        check(revision >= 0) // redraws when the editor changed
        val v = viewport(transform)
        if (!v.usable) return@Canvas
        val centre = Offset(v.left + v.width / 2, v.top + v.height / 2)
        // the photo, grid and line; [k] is the loupe's magnification (line widths stay)
        fun DrawScope.scene(k: Float) {
            clipRect(v.left, v.top, v.left + v.width, v.top + v.height) {
                val turn = editor.displayTurn(v.width, v.height)
                rotate(turn, pivot = centre) {
                    drawImage(
                        image, dstOffset = IntOffset(v.left.toInt(), v.top.toInt()),
                        dstSize = IntSize(v.width.toInt(), v.height.toInt()),
                    )
                    drawEditorZoomed(zoomed, zoomedImage, bitmap, v.left, v.top, v.width, v.height)
                }
            }
            val grid = Color.White.copy(alpha = 0.35f)
            var x = centre.x % gridPx
            while (x < size.width) {
                if (x >= v.left && x <= v.left + v.width) drawLine(grid, Offset(x, v.top), Offset(x, v.top + v.height), linePx / 2 / k)
                x += gridPx
            }
            var y = centre.y % gridPx
            while (y < size.height) {
                if (y >= v.top && y <= v.top + v.height) drawLine(grid, Offset(v.left, y), Offset(v.left + v.width, y), linePx / 2 / k)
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
                drawLine(colour, pa, pb, linePx / k)
                drawCircle(colour, dotPx / k, pa)
                drawCircle(colour, dotPx / k, pb)
            }
        }
        scene(1f)
        // the loupe: 3x around the finger, in the top corner away from it (like the mask editor's)
        loupe?.let { f ->
            val k = 3f
            val center = if (f.x < size.width / 2f) Offset(size.width - loupePx - marginPx, loupePx + marginPx)
            else Offset(loupePx + marginPx, loupePx + marginPx)
            val clip = Path().apply { addOval(Rect(center, loupePx)) }
            clipPath(clip) {
                drawRect(Color.Black, topLeft = center - Offset(loupePx, loupePx), size = Size(2 * loupePx, 2 * loupePx))
                withTransform({
                    translate(center.x - f.x * k, center.y - f.y * k)
                    scale(k, k, pivot = Offset.Zero)
                }) { scene(k) }
            }
            drawCircle(Color.White, loupePx, center, style = Stroke(linePx))
            val arm = dotPx * 1.5f
            drawLine(Color(0xFFFFB300), center - Offset(arm, 0f), center + Offset(arm, 0f), strokeWidth = linePx / 2f)
            drawLine(Color(0xFFFFB300), center - Offset(0f, arm), center + Offset(0f, arm), strokeWidth = linePx / 2f)
        }
    }
}