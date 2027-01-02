// SPDX-License-Identifier: GPL-3.0-or-later
package droidtable.ui

import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import androidx.activity.compose.BackHandler
import androidx.annotation.DrawableRes
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import droidtable.R

/*
 * The perspective part of the rotate and perspective card and its full-screen editor. Compose UI cannot run as a JVM
 * test, so the logic sits in tested classes: the mapping, the structure gestures and the fits in PerspectiveEditor
 * (PerspectiveEditorTest), the fit itself in AshiftFit (AshiftFitTest), the line detection in AshiftLineDetector
 * (AshiftLineDetectorTest) and the commit in DarkroomModel (AshiftModelTest). What remains here is drawing and
 * wiring, checked on the phone. Desktop's ctrl/shift-click variants of the buttons are long presses here.
 */

private class ButtonVariant(val label: String, val value: Int)

private val FIT_V_VARIANTS = listOf(
    ButtonVariant("Fit rotation and lens shift", AshiftFit.VERTICALLY),
    ButtonVariant("Only fit rotation", AshiftFit.ROTATION_VERTICAL_LINES),
    ButtonVariant("Only fit lens shift", AshiftFit.VERTICALLY_NO_ROTATION),
)
private val FIT_H_VARIANTS = listOf(
    ButtonVariant("Fit rotation and lens shift", AshiftFit.HORIZONTALLY),
    ButtonVariant("Only fit rotation", AshiftFit.ROTATION_HORIZONTAL_LINES),
    ButtonVariant("Only fit lens shift", AshiftFit.HORIZONTALLY_NO_ROTATION),
)
private val FIT_BOTH_VARIANTS = listOf(
    ButtonVariant("Fit rotation, lens shift and shear", AshiftFit.BOTH_SHEAR),
    ButtonVariant("Only fit rotation", AshiftFit.ROTATION_BOTH_LINES),
    ButtonVariant("Only fit lens shift", AshiftFit.BOTH_NO_ROTATION),
    ButtonVariant("Only fit rotation and lens shift", AshiftFit.BOTH),
)
private val AUTO_VARIANTS = listOf(
    ButtonVariant("Analyse line structure", AshiftLineDetector.ENHANCE_NONE),
    ButtonVariant("With edge enhancement", AshiftLineDetector.ENHANCE_EDGES),
    ButtonVariant("With detail enhancement", AshiftLineDetector.ENHANCE_DETAIL),
    ButtonVariant("With edge and detail enhancement", AshiftLineDetector.ENHANCE_EDGES or AshiftLineDetector.ENHANCE_DETAIL),
)

/**
 * An icon button like desktop's dtgtk buttons: [checked] fills it (a toggled structure button); a tap runs
 * [variants]' first entry, a long press offers all of them (desktop's ctrl/shift-click).
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun RowScope.VariantButton(
    @DrawableRes icon: Int, description: String, enabled: Boolean, checked: Boolean, variants: List<ButtonVariant>,
    onSelect: (Int) -> Unit, dark: Boolean = false,
) {
    var menu by remember { mutableStateOf(false) }
    val container = when {
        checked -> MaterialTheme.colorScheme.primaryContainer
        dark -> Color.White.copy(alpha = 0.12f)
        else -> MaterialTheme.colorScheme.surfaceVariant
    }
    val content = when {
        !enabled -> (if (dark) Color.White else MaterialTheme.colorScheme.onSurface).copy(alpha = 0.38f)
        checked -> MaterialTheme.colorScheme.onPrimaryContainer
        dark -> Color.White
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    Box(Modifier.weight(1f)) {
        Surface(
            color = container, contentColor = content, shape = RoundedCornerShape(8.dp),
            modifier = Modifier.fillMaxWidth().height(40.dp).clip(RoundedCornerShape(8.dp))
                .semantics { stateDescription = if (checked) "active" else "inactive" }
                .combinedClickable(
                    enabled = enabled, onClickLabel = variants.first().label,
                    onLongClickLabel = if (variants.size > 1) "More options" else null,
                    onLongClick = if (variants.size > 1) ({ menu = true }) else null,
                    onClick = { onSelect(variants.first().value) },
                ),
        ) {
            Box(contentAlignment = Alignment.Center) { Icon(painterResource(icon), description, Modifier.size(22.dp)) }
        }
        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
            variants.forEach { v ->
                DropdownMenuItem(text = { Text(v.label) }, onClick = { menu = false; onSelect(v.value) })
            }
        }
    }
}

/** desktop's "structure" row: draw lines, perspective rectangle, automatic analysis (long press: enhancements). */
@Composable
private fun StructureButtons(
    current: PerspectiveEditor.Method?, enabled: Boolean, dark: Boolean,
    onSelect: (PerspectiveEditor.Method, Int) -> Unit,
) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        VariantButton(
            R.drawable.ic_structure_lines, "Manually draw structure lines", enabled, current == PerspectiveEditor.Method.LINES,
            listOf(ButtonVariant("Draw structure lines", 0)), { onSelect(PerspectiveEditor.Method.LINES, 0) }, dark,
        )
        VariantButton(
            R.drawable.ic_structure_quad, "Manually define perspective rectangle", enabled, current == PerspectiveEditor.Method.QUAD,
            listOf(ButtonVariant("Define perspective rectangle", 0)), { onSelect(PerspectiveEditor.Method.QUAD, 0) }, dark,
        )
        VariantButton(
            R.drawable.ic_structure_auto, "Automatically analyse line structure", enabled, current == PerspectiveEditor.Method.AUTO,
            AUTO_VARIANTS, { onSelect(PerspectiveEditor.Method.AUTO, it) }, dark,
        )
    }
}

/** desktop's "fit" row: vertical, horizontal, both (long press: only rotation / only lens shift / ...). */
@Composable
private fun FitButtons(enabled: Boolean, dark: Boolean, onFit: (Int) -> Unit) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        VariantButton(
            R.drawable.ic_fit_vertical, "Automatically correct for vertical perspective distortion", enabled, false,
            FIT_V_VARIANTS, onFit, dark,
        )
        VariantButton(
            R.drawable.ic_fit_horizontal, "Automatically correct for horizontal perspective distortion", enabled, false,
            FIT_H_VARIANTS, onFit, dark,
        )
        VariantButton(
            R.drawable.ic_fit_both, "Automatically correct for vertical and horizontal perspective distortions", enabled,
            false, FIT_BOTH_VARIANTS, onFit, dark,
        )
    }
}

@Composable
private fun LabeledRow(label: String, color: Color, content: @Composable () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.width(76.dp), color = color, style = MaterialTheme.typography.bodyMedium)
        Box(Modifier.weight(1f)) { content() }
    }
}

/**
 * The card's "perspective" section below the sliders, desktop's grid of structure and fit buttons. A structure
 * button opens the perspective editor with that method; the fit buttons work on the structure the editor left
 * (desktop's are insensitive until a structure exists).
 */
@Composable
fun PerspectiveCardControls(panel: ModulePanel, model: DarkroomViewModel) {
    HorizontalDivider(Modifier.padding(vertical = 4.dp))
    Text("Perspective", style = MaterialTheme.typography.titleSmall)
    val color = MaterialTheme.colorScheme.onSurface
    LabeledRow("Structure", color) {
        StructureButtons(panel.structure, panel.canStraighten, dark = false) { method, enhance ->
            model.openPerspectiveEditor(method, enhance)
        }
    }
    LabeledRow("Fit", color) {
        FitButtons(panel.canStraighten && panel.structure != null, dark = false, onFit = model::fitPerspective)
    }
    Text("Long-press a button for more options.", style = MaterialTheme.typography.labelMedium)
}

/**
 * The full-screen perspective editor: ashift's input shown corrected by the current parameters (desktop shows the
 * module's output while it has focus) with the structure lines on it and the automatic cropping area. The bottom
 * bar holds desktop's structure and fit buttons; a fit changes the image at once. X and the back gesture cancel,
 * the check button applies the fitted parameters as one edit. Like the rotation editor, the magnifier switches to
 * zoom mode, and landscape moves the bars to a column on the right.
 */
@Composable
fun PerspectiveEditorScreen(model: DarkroomViewModel) {
    val editing = model.perspectiveEditing ?: return
    val editor = editing.editor
    var tick by remember(editor) { mutableIntStateOf(0) }
    var zoomMode by remember(editor) { mutableStateOf(false) }
    var transform by remember(editor) { mutableStateOf(ViewTransform()) }
    BackHandler { model.cancelPerspectiveEditor() }
    val changed: () -> Unit = { tick++ }
    val ready = editor != null && !editing.busy
    val config = LocalConfiguration.current
    val landscape = LayoutMode.forWidth(config.screenWidthDp) != LayoutMode.COMPACT || config.screenWidthDp > config.screenHeightDp
    check(tick >= 0)
    val method = editor?.method ?: editing.method
    val values = editor?.params?.let {
        "Rotation %.2f\u00B0 \u00B7 lens shift %.3f / %.3f \u00B7 shear %.3f".format(it.rotation, it.lensShiftV, it.lensShiftH, it.shear)
    } ?: ""
    val hint = when {
        zoomMode -> "Zoom mode: pinch or double-tap to zoom, drag to move the image."
        editing.busy -> "Analysing the line structure\u2026"
        method == PerspectiveEditor.Method.LINES -> "Drag to draw a line along a vertical or horizontal edge. Drag a line or its end to move it, long-press to remove it."
        method == PerspectiveEditor.Method.QUAD -> "Drag the corners or sides of the rectangle onto a shape that should be rectangular."
        else -> "Tap or sweep over lines to select or deselect them; long-press deselects."
    }
    val onStructure: (PerspectiveEditor.Method, Int) -> Unit = { m, enhance -> model.selectPerspectiveMethod(m, enhance); changed() }
    val onFit: (Int) -> Unit = { dir -> model.fitPerspectiveEditor(dir); changed() }
    val canvas: @Composable (Modifier) -> Unit = { modifier ->
        // clipped: a zoomed photo must not paint over the menu bar or the controls
        Box(modifier.clipToBounds(), contentAlignment = Alignment.Center) {
            val image = editing.image
            if (image != null && editor != null) {
                // the editor's own revision too: lines restored from the params arrive after the editor opened
                PerspectiveCanvas(
                    editor, image, tick + editor.revision, zoomMode, transform, { transform = it }, changed,
                    model.editorFullWidth(image) ?: Float.POSITIVE_INFINITY, model.editorZoomed,
                ) { r, p -> model.editorZoomView(image, r, p) }
                EditorZoomDisposal(model)
            }
            if (!ready) CircularProgressIndicator()
            if (landscape) {
                Column(Modifier.fillMaxSize().padding(8.dp)) {
                    OverlayText(values, MaterialTheme.typography.titleSmall)
                    Spacer(Modifier.weight(1f))
                    OverlayText(hint, MaterialTheme.typography.bodyMedium)
                }
            }
        }
    }
    if (landscape) {
        Row(Modifier.fillMaxSize().background(Color.Black)) {
            canvas(Modifier.weight(1f).fillMaxHeight())
            VerticalDivider()
            Column(
                Modifier.width(220.dp).fillMaxHeight().background(Color.Black).padding(8.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(model::cancelPerspectiveEditor) { Text("\u2715", color = Color.White, fontSize = 22.sp) }
                    Spacer(Modifier.weight(1f))
                    EditorZoomToggle(zoomMode) { zoomMode = !zoomMode }
                    if (transform.zoomed) {
                    Text(PreviewStatus.zoomLabel(transform.scale, model.editorZoomPercent), color = Color.White, style = MaterialTheme.typography.labelMedium)
                    IconButton({ transform = ViewTransform() }) { Text("Fit", color = Color.White, fontSize = 14.sp) }
                }
                    IconButton(model::acceptPerspectiveEditor, enabled = ready) {
                        Text("\u2713", color = if (ready) Color.White else Color.Gray, fontSize = 24.sp)
                    }
                }
                Text("Structure", color = Color.White, style = MaterialTheme.typography.bodyMedium)
                StructureButtons(method, ready, dark = true, onSelect = onStructure)
                Text("Fit", color = Color.White, style = MaterialTheme.typography.bodyMedium)
                FitButtons(ready && editor?.lines?.isNotEmpty() == true, dark = true, onFit = onFit)
            }
        }
    } else {
        Column(Modifier.fillMaxSize().background(Color.Black)) {
            Row(Modifier.fillMaxWidth().background(Color.Black).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(model::cancelPerspectiveEditor) { Text("\u2715", color = Color.White, fontSize = 22.sp) }
                Text("Perspective", Modifier.weight(1f), color = Color.White, style = MaterialTheme.typography.titleMedium)
                EditorZoomToggle(zoomMode) { zoomMode = !zoomMode }
                if (transform.zoomed) {
                    Text(PreviewStatus.zoomLabel(transform.scale, model.editorZoomPercent), color = Color.White, style = MaterialTheme.typography.labelMedium)
                    IconButton({ transform = ViewTransform() }) { Text("Fit", color = Color.White, fontSize = 14.sp) }
                }
                IconButton(model::acceptPerspectiveEditor, enabled = ready) {
                    Text("\u2713", color = if (ready) Color.White else Color.Gray, fontSize = 24.sp)
                }
            }
            canvas(Modifier.weight(1f).fillMaxWidth())
            Column(Modifier.fillMaxWidth().background(Color.Black).padding(horizontal = 12.dp, vertical = 6.dp)) {
                Text(values, color = Color.White, style = MaterialTheme.typography.labelLarge)
                Text(hint, color = Color.White.copy(alpha = 0.8f), style = MaterialTheme.typography.bodySmall)
                LabeledRow("Structure", Color.White) { StructureButtons(method, ready, dark = true, onSelect = onStructure) }
                LabeledRow("Fit", Color.White) { FitButtons(ready && editor?.lines?.isNotEmpty() == true, dark = true, onFit = onFit) }
            }
        }
    }
}

@Composable
private fun OverlayText(text: String, style: androidx.compose.ui.text.TextStyle) {
    if (text.isEmpty()) return
    Text(
        text, color = Color.White, style = style,
        modifier = Modifier.background(Color.Black.copy(alpha = 0.55f)).padding(horizontal = 8.dp, vertical = 4.dp),
    )
}

/** The zoom-mode toggle: the magnifier, highlighted while on. */
@Composable
private fun EditorZoomToggle(on: Boolean, onClick: () -> Unit) {
    IconButton(
        onClick = onClick,
        colors = if (on) IconButtonDefaults.iconButtonColors(
            containerColor = MaterialTheme.colorScheme.primaryContainer,
            contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
        ) else IconButtonDefaults.iconButtonColors(contentColor = Color.White),
    ) {
        Icon(painterResource(R.drawable.ic_zoom), if (on) "Leave the zoom mode" else "Zoom and move the image", Modifier.size(20.dp))
    }
}

/** desktop's line colours (`_update_colors`). */
private fun lineColor(c: PerspectiveEditor.LineColor): Color = when (c) {
    PerspectiveEditor.LineColor.GREEN -> Color(0xFF00CC00)
    PerspectiveEditor.LineColor.RED -> Color(0xFFDD0000)
    PerspectiveEditor.LineColor.BLUE -> Color(0xFF3388FF)
    PerspectiveEditor.LineColor.YELLOW -> Color(0xFFE6E600)
    PerspectiveEditor.LineColor.GREY -> Color(0xFF808080)
}

private enum class PressKind { TAP, MOVE, LONG }

@Composable
private fun PerspectiveCanvas(
    editor: PerspectiveEditor,
    bitmap: android.graphics.Bitmap,
    tick: Int,
    zoomMode: Boolean,
    transform: ViewTransform,
    onTransform: (ViewTransform) -> Unit,
    onChanged: () -> Unit,
    // the zoom like the darkroom's, measured against the input photo's 1:1 width as warped on screen
    fullWidth: Float,
    zoomed: EditorZoomed?,
    onZoomView: (ZoomDetail.Request?, Float?) -> Unit,
) {
    val zoomedBitmap = zoomed?.takeIf { it.shows(bitmap) }
    val currentFullWidth by rememberUpdatedState(fullWidth)
    val density = LocalDensity.current
    val insetPx = with(density) { 24.dp.toPx() }
    val touchPx = with(density) { 20.dp.toPx() }
    val dotPx = with(density) { 5.dp.toPx() }
    val linePx = with(density) { 2.dp.toPx() }
    var canvasSize by remember { mutableStateOf(IntSize.Zero) }
    val currentTransform by rememberUpdatedState(transform)
    val paint = remember { Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG) }
    // the displayed (corrected) image's virtual size: its aspect changes with every fit
    fun shownSize(): Pair<Int, Int> {
        val a = editor.displayAspect
        return if (a >= 1f) 1000 to maxOf(1, Math.round(1000 / a)) else maxOf(1, Math.round(1000 * a)) to 1000
    }
    fun fit(): ViewTransform.Fit {
        val (w, h) = shownSize()
        return ViewTransform.fit(
            (canvasSize.width - 2 * insetPx).coerceAtLeast(0f), (canvasSize.height - 2 * insetPx).coerceAtLeast(0f), w, h,
        )
    }
    fun viewport(t: ViewTransform): CropViewport {
        val (w, h) = shownSize()
        return CropViewport(canvasSize.width.toFloat(), canvasSize.height.toFloat(), w, h, insetPx, t.scale, t.offsetX, t.offsetY)
    }
    // the input photo's corners on screen under [t] (top left, top right, bottom right, bottom left)
    fun photoCorners(t: ViewTransform): FloatArray {
        val v = viewport(t)
        val out = FloatArray(8)
        editor.bitmapCorners().forEachIndexed { i, c ->
            out[2 * i] = v.pixelX(c.x)
            out[2 * i + 1] = v.pixelY(c.y)
        }
        return out
    }
    // the photo's size on screen at scale 1: the zoom limit and double-tap's 100 % are measured against it
    fun photoFit() = EditorZoom.photoFit(EditorZoom.quadMagnification(photoCorners(ViewTransform()), bitmap.width, bitmap.height), bitmap.width, bitmap.height)
    LaunchedEffect(transform, canvasSize, bitmap, fullWidth, tick) {
        if (canvasSize == IntSize.Zero) return@LaunchedEffect
        val dst = photoCorners(transform)
        val src = floatArrayOf(0f, 0f, bitmap.width.toFloat(), 0f, bitmap.width.toFloat(), bitmap.height.toFloat(), 0f, bitmap.height.toFloat())
        val toScreen = Matrix()
        val toPhoto = Matrix()
        val request = if (!toScreen.setPolyToPoly(src, 0, dst, 0, 4) || !toScreen.invert(toPhoto)) null else {
            val point = FloatArray(2)
            val visible = ZoomDetail.visibleThrough(
                canvasSize.width.toFloat(), canvasSize.height.toFloat(), (0 until 4).map { dst[2 * it] to dst[2 * it + 1] },
            ) { x, y ->
                point[0] = x
                point[1] = y
                toPhoto.mapPoints(point)
                point[0] / bitmap.width to point[1] / bitmap.height
            }
            ZoomDetail.requestFor(visible, EditorZoom.quadMagnification(dst, bitmap.width, bitmap.height), bitmap.width, fullWidth)
        }
        onZoomView(request, ViewTransform.percent(transform.scale, fullWidth, photoFit()))
    }
    Canvas(
        Modifier.fillMaxSize().clipToBounds().onSizeChanged { size ->
            val old = canvasSize
            canvasSize = size
            if (old != IntSize.Zero && old != size) {
                onTransform(currentTransform.resizedTo(old.width.toFloat(), old.height.toFloat(), size.width.toFloat(), size.height.toFloat(), fit()))
            }
        }.pointerInput(editor, zoomMode) {
            if (zoomMode) {
                detectTransformGestures { centroid, pan, zoom, _ ->
                    val w = canvasSize.width.toFloat()
                    val h = canvasSize.height.toFloat()
                    onTransform(currentTransform.zoomedBy(zoom, centroid.x, centroid.y, w, h, fit(), ViewTransform.maxScale(currentFullWidth, photoFit())).pannedBy(pan.x, pan.y, w, h, fit()))
                }
            } else {
                awaitEachGesture {
                    val down = awaitFirstDown()
                    val v = viewport(currentTransform)
                    if (!v.usable) return@awaitEachGesture
                    fun point(o: Offset) = PerspectiveEditor.Point(v.fractionX(o.x), v.fractionY(o.y))
                    down.consume()
                    // a tap, a drag or a long press (desktop's right click) decide what the touch does
                    var kind = PressKind.LONG
                    withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) {
                        while (true) {
                            val change = awaitPointerEvent().changes.firstOrNull { it.id == down.id }
                            if (change == null || !change.pressed) {
                                kind = PressKind.TAP
                                break
                            }
                            if ((change.position - down.position).getDistance() > viewConfiguration.touchSlop) {
                                kind = PressKind.MOVE
                                break
                            }
                        }
                    }
                    when (kind) {
                        PressKind.LONG -> {
                            editor.longPress(point(down.position), v.width, v.height, touchPx)
                            onChanged()
                            drag(down.id) { it.consume() }
                        }
                        PressKind.TAP -> {
                            editor.press(point(down.position), v.width, v.height, touchPx)
                            editor.release()
                            onChanged()
                        }
                        PressKind.MOVE -> {
                            editor.press(point(down.position), v.width, v.height, touchPx)
                            onChanged()
                            drag(down.id) { change ->
                                editor.drag(point(change.position), v.width, v.height, touchPx)
                                change.consume()
                                onChanged()
                            }
                            editor.release()
                            onChanged()
                        }
                    }
                }
            }
        }.pointerInput(editor, zoomMode) {
            if (zoomMode) detectTapGestures(onDoubleTap = { at ->
                onTransform(currentTransform.doubleTapped(at.x, at.y, canvasSize.width.toFloat(), canvasSize.height.toFloat(), fit(), ViewTransform.doubleTapScale(currentFullWidth, photoFit())))
            })
        },
    ) {
        check(tick >= 0) // redraws when the editor changed
        val v = viewport(transform)
        if (!v.usable) return@Canvas
        drawRect(Color(0xFF202020), Offset(v.left, v.top), Size(v.width, v.height))
        // the projective warp of the input image: four corners determine it exactly
        val corners = editor.bitmapCorners()
        val src = floatArrayOf(0f, 0f, bitmap.width.toFloat(), 0f, bitmap.width.toFloat(), bitmap.height.toFloat(), 0f, bitmap.height.toFloat())
        val dst = FloatArray(8)
        corners.forEachIndexed { i, c ->
            dst[2 * i] = v.pixelX(c.x)
            dst[2 * i + 1] = v.pixelY(c.y)
        }
        val matrix = Matrix()
        clipRect(v.left, v.top, v.left + v.width, v.top + v.height) {
            if (matrix.setPolyToPoly(src, 0, dst, 0, 4)) {
                drawIntoCanvas { canvas ->
                    canvas.nativeCanvas.save()
                    canvas.nativeCanvas.concat(matrix)
                    canvas.nativeCanvas.drawBitmap(bitmap, 0f, 0f, paint)
                    // the sharp render of the visible part, warped with the photo
                    zoomedBitmap?.let { z ->
                        val r = z.rendered
                        canvas.nativeCanvas.drawBitmap(
                            z.bitmap, null,
                            RectF(r.x0 * bitmap.width, r.y0 * bitmap.height, r.x1 * bitmap.width, r.y1 * bitmap.height), paint,
                        )
                    }
                    canvas.nativeCanvas.restore()
                }
            }
            // outside the automatic cropping area is shaded, like desktop's crop box
            val c = editor.cropArea()
            val l = v.pixelX(c[0])
            val t = v.pixelY(c[1])
            val r = v.pixelX(c[2])
            val b = v.pixelY(c[3])
            val shade = Color.Black.copy(alpha = 0.5f)
            drawRect(shade, Offset(v.left, v.top), Size(v.width, t - v.top))
            drawRect(shade, Offset(v.left, b), Size(v.width, v.top + v.height - b))
            drawRect(shade, Offset(v.left, t), Size(l - v.left, b - t))
            drawRect(shade, Offset(r, t), Size(v.left + v.width - r, b - t))
            drawRect(Color.White.copy(alpha = 0.7f), Offset(l, t), Size(r - l, b - t), style = Stroke(linePx / 2))
        }
        val drawn = editor.method != PerspectiveEditor.Method.AUTO
        editor.lines.forEachIndexed { i, line ->
            val a = editor.toDisplay(line.x1, line.y1)
            val b = editor.toDisplay(line.x2, line.y2)
            val pa = Offset(v.pixelX(a.x), v.pixelY(a.y))
            val pb = Offset(v.pixelX(b.x), v.pixelY(b.y))
            val color = lineColor(editor.colorOf(line))
            drawLine(color, pa, pb, if (drawn) linePx else linePx * 0.75f)
            // the drawn methods show their grabbable end points (a rectangle has four corners on its first two sides)
            if (drawn && (editor.method == PerspectiveEditor.Method.LINES || i < 2)) {
                drawCircle(color, dotPx, pa)
                drawCircle(color, dotPx, pb)
            }
        }
    }
}
