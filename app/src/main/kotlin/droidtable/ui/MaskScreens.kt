// SPDX-License-Identifier: GPL-3.0-or-later
package droidtable.ui

import android.graphics.Bitmap
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.VerticalDivider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Fill
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import droidtable.R
import droidtable.engine.EngineProtocol
import kotlinx.coroutines.delay
import droidtable.storage.BrushPoint
import droidtable.storage.CirclePoint
import droidtable.storage.EllipsePoint
import droidtable.storage.GradientPoint
import droidtable.storage.MaskForm
import droidtable.storage.MaskStateBits
import droidtable.storage.MaskType
import droidtable.storage.PathPoint
import kotlin.math.hypot

/*
 * The full-screen mask editor (Roadmap_mask.md M3). Compose UI cannot run as a JVM test, so the logic sits in
 * tested classes: the form list, group and shape edits in MaskEditor (MaskEditorTest), the preview↔stored
 * coordinate mapping, darktable's outlines and the drag shapes in MaskGeometry.kt (MaskGeometryTest; the engine's
 * geometry itself is proven by tools/Test-HostMaskGeometry.ps1) and the touch-to-image math in CropViewport. What
 * remains here is drawing and wiring, checked on the phone.
 */

// shape, icon, accessibility label
internal val SHAPE_BUTTONS = listOf(
    Triple(MaskType.CIRCLE, R.drawable.ic_shape_circle, "Circle"),
    Triple(MaskType.ELLIPSE, R.drawable.ic_shape_ellipse, "Ellipse"),
    Triple(MaskType.PATH, R.drawable.ic_shape_path, "Path"),
    Triple(MaskType.BRUSH, R.drawable.ic_shape_brush, "Brush"),
    Triple(MaskType.GRADIENT, R.drawable.ic_shape_gradient, "Gradient"),
)

internal val COMBINE_MODES = listOf(
    MaskStateBits.USE or MaskStateBits.SHOW to "Union",
    MaskStateBits.USE or MaskStateBits.SHOW or MaskStateBits.INTERSECTION to "Intersection",
    MaskStateBits.USE or MaskStateBits.SHOW or MaskStateBits.DIFFERENCE to "Difference",
    MaskStateBits.USE or MaskStateBits.SHOW or MaskStateBits.EXCLUSION to "Exclusion",
    MaskStateBits.USE or MaskStateBits.SHOW or MaskStateBits.SUM to "Sum",
)

/** The full-screen mask editor: X cancels, the check button accepts through the edit session. */
@Composable
fun MaskEditorScreen(model: DarkroomViewModel) {
    val editing = model.maskEditing ?: return
    val editor = editing.editor
    // line mode (graduated density): the mask views position the module's graduated line as one gradient form
    val lineMode = editor.lineMode
    var revision by remember(editor) { mutableIntStateOf(0) }
    // the shape tool is shared by the canvas (drag creates) and the controls (picker)
    var shapeTool by remember(editor) { mutableStateOf<Int?>(null) }
    // zoom/pan of the canvas, the same ViewTransform as the darkroom preview; reset per editor session
    var transform by remember(editor) { mutableStateOf(ViewTransform()) }
    // the "show mask" overlay: the engine-rendered mask of the edited instance (protocol 10,
    // dd_host_render_mask — darktable's own "show mask", drawn + parametric + blur/feathering)
    var showMask by remember(editor) { mutableStateOf(false) }
    LaunchedEffect(editor, showMask, revision) {
        if (!showMask || !EngineProtocol.MASK_PREVIEW_SUPPORTED) {
            model.maskOverlay = null
            return@LaunchedEffect
        }
        delay(400) // debounce drags: the effect restarts on every revision change
        model.maskOverlay = model.renderMaskOverlay(editing.panelId)
    }
    BackHandler { model.cancelMaskEditor() }
    // like the darkroom: landscape puts the controls in a right-hand column and the menu bar as a vertical
    // strip on the right edge; portrait keeps the top bar and the bottom controls
    val mode = LayoutMode.forWidth(LocalConfiguration.current.screenWidthDp)
    val landscape = mode != LayoutMode.COMPACT ||
        LocalConfiguration.current.screenWidthDp > LocalConfiguration.current.screenHeightDp
    val canvas: @Composable (Modifier) -> Unit = { modifier ->
        Box(modifier, contentAlignment = Alignment.Center) {
            MaskCanvas(
                editing.editor, editing.mapping, editing.bitmap, transform, { transform = it }, model.maskOverlay,
                shapeTool, { shapeTool = it }, revision, { revision++ },
            )
        }
    }
    val controls: @Composable (Modifier) -> Unit = { modifier ->
        MaskControls(editor, shapeTool, { shapeTool = it }, revision, { revision++ }, editing.rasterSources, modifier, lineMode)
    }
    if (landscape) {
        Row(Modifier.fillMaxSize().background(Color.Black)) {
            canvas(Modifier.weight(1f).fillMaxHeight())
            controls(Modifier.width(LayoutMode.controlColumnWidthDp(mode).dp).fillMaxHeight())
            VerticalDivider()
            MaskSideMenuBar(model, showMask, { showMask = it }, transform, { transform = it }, lineMode, editor.operation)
        }
    } else {
        Column(Modifier.fillMaxSize().background(Color.Black)) {
            MaskMenuBar(model, showMask, { showMask = it }, transform, { transform = it }, lineMode, editor.operation)
            canvas(Modifier.weight(1f).fillMaxWidth())
            controls(Modifier.fillMaxWidth())
        }
    }
}

/** Portrait menu bar: X cancels, the title, the mask overlay toggle, zoom and the check button accepts. */
@Composable
private fun MaskMenuBar(
    model: DarkroomViewModel, showMask: Boolean, onShowMask: (Boolean) -> Unit,
    transform: ViewTransform, onResetTransform: (ViewTransform) -> Unit,
    lineMode: Boolean = false, operation: String = "",
) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        IconButton(model::cancelMaskEditor) { Text("\u2715", color = Color.White, fontSize = 22.sp) }
        Text(if (lineMode) "Graduated line" else "Masks", Modifier.weight(1f), color = Color.White, style = MaterialTheme.typography.titleMedium)
        if (EngineProtocol.MASK_PREVIEW_SUPPORTED && !lineMode) IconButton(
            onClick = { onShowMask(!showMask) },
            colors = if (showMask) IconButtonDefaults.iconButtonColors(
                containerColor = MaterialTheme.colorScheme.primaryContainer,
                contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
            ) else IconButtonDefaults.iconButtonColors(),
        ) { Icon(painterResource(R.drawable.ic_mask_show), if (showMask) "Hide the mask overlay" else "Show the mask overlay", Modifier.size(20.dp)) }
        if (transform.zoomed) {
            Text("%.1fx".format(transform.scale), color = Color.White, style = MaterialTheme.typography.labelMedium)
            IconButton({ onResetTransform(ViewTransform()) }) { Text("1:1", color = Color.White, fontSize = 14.sp) }
        }
        IconButton(model::acceptMaskEditor) { Text("\u2713", color = Color.White, fontSize = 24.sp) }
    }
}

/**
 * Right-side bar of the mask editor in landscape, like the darkroom's [DarkroomSideMenuBar]: the check button
 * accepts on top, then cancel and the mask overlay toggle, the zoom reset at the bottom.
 */
@Composable
private fun MaskSideMenuBar(
    model: DarkroomViewModel, showMask: Boolean, onShowMask: (Boolean) -> Unit,
    transform: ViewTransform, onResetTransform: (ViewTransform) -> Unit,
    lineMode: Boolean = false, operation: String = "",
) {
    Column(
        // opaque dark background: a zoomed photo must not show through behind the icons
        Modifier.width(LayoutMode.MENU_BAR_DP.dp).fillMaxHeight().background(Color.Black).padding(vertical = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        IconButton(model::acceptMaskEditor) { Text("\u2713", color = Color.White, fontSize = 24.sp) }
        IconButton(model::cancelMaskEditor) { Text("\u2715", color = Color.White, fontSize = 22.sp) }
        if (EngineProtocol.MASK_PREVIEW_SUPPORTED && !lineMode) IconButton(
            onClick = { onShowMask(!showMask) },
            colors = if (showMask) IconButtonDefaults.iconButtonColors(
                containerColor = MaterialTheme.colorScheme.primaryContainer,
                contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
            ) else IconButtonDefaults.iconButtonColors(),
        ) { Icon(painterResource(R.drawable.ic_mask_show), if (showMask) "Hide the mask overlay" else "Show the mask overlay", Modifier.size(20.dp)) }
        Spacer(Modifier.weight(1f))
        if (transform.zoomed) {
            IconButton({ onResetTransform(ViewTransform()) }) { Text("1:1", color = Color.White, fontSize = 14.sp) }
        }
    }
}

/** The shape picker and the selected form's controls (feather — compression/curvature for a gradient —, opacity, combine, invert, delete). */
@Composable
private fun MaskControls(
    editor: MaskEditor, shapeTool: Int?, onShapeTool: (Int?) -> Unit, revision: Int, onChanged: () -> Unit,
    rasterSources: List<RasterSource> = emptyList(), modifier: Modifier = Modifier, lineMode: Boolean = false,
) {
    val scroll = rememberScrollState()
    // slight dark background at 55% opacity, fixed behind the scrolling content: a zoomed photo must not
    // show through behind the sliders
    Column(
        modifier.background(Color.Black.copy(alpha = 0.55f)).verticalScroll(scroll).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        check(revision >= 0)
        // in line mode (graduated density) the only shape is the gradient that positions the line
        val tools = if (lineMode) SHAPE_BUTTONS.filter { it.first == MaskType.GRADIENT } else SHAPE_BUTTONS
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            tools.forEach { (shape, icon, label) ->
                FilterChip(
                    selected = shapeTool == shape,
                    onClick = { onShapeTool(if (shapeTool == shape) null else shape) },
                    label = { Icon(painterResource(icon), label, Modifier.size(20.dp)) },
                )
            }
        }
        if (lineMode) {
            Text(
                "Drag on the image to draw the graduated line; drag its anchor or rotation handle to move it. The check button stores its position.",
                color = Color.White, style = MaterialTheme.typography.bodySmall,
            )
        }
        // the raster mask (blend_gui.c's raster box): mode switch, source combo, polarity — no drawn forms
        if (!lineMode) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Raster mask", color = Color.White, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
            Switch(checked = editor.blend.raster, onCheckedChange = { editor.setRaster(it); onChanged() })
        }
        if (!lineMode && editor.blend.raster) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Source", color = Color.White, style = MaterialTheme.typography.bodyMedium)
                var open by remember { mutableStateOf(false) }
                val current = editor.selectedRasterSource(rasterSources)
                Box {
                    OutlinedButton({ open = true }) {
                        Text(current?.label ?: "no mask used")
                        Text(" \u25BE")
                    }
                    DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                        DropdownMenuItem(text = { Text("no mask used") }, onClick = {
                            open = false
                            editor.setRasterSource(null)
                            onChanged()
                        })
                        rasterSources.forEach { src ->
                            DropdownMenuItem(text = { Text(src.label) }, onClick = {
                                open = false
                                editor.setRasterSource(src.operation, src.priority)
                                onChanged()
                            })
                        }
                    }
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Invert polarity", color = Color.White, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                Switch(checked = editor.blend.rasterMaskInvert != 0, onCheckedChange = { editor.setRasterInvert(it); onChanged() })
            }
        }
        val children = editor.children
        if (children.isNotEmpty()) {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                children.forEach { (point, form) ->
                    FilterChip(
                        selected = editor.selectedId == point.formId,
                        onClick = { editor.select(point.formId); onChanged() },
                        label = { Text(form?.name ?: "#${point.formId}") },
                    )
                }
            }
        }
        val sel = editor.selectedId?.let { id -> children.firstOrNull { it.first.formId == id } }
        // in line mode the line's position and rotation are all that matters; blend controls stay hidden
        if (sel != null && !lineMode) {
            val (point, form) = sel
            HorizontalDivider()
            if (form != null && form.shape != MaskType.GROUP) {
                val first = form.points.firstOrNull()
                if (first is GradientPoint) {
                    // gradients have no border: their ramp width is the compression, their line bend the
                    // curvature — both also draggable on the canvas (COMPRESSION / CURVATURE handles)
                    var compression by remember(form.formid, first.compression) { mutableStateOf(first.compression) }
                    Text("Compression: %.3f".format(compression), color = Color.White, style = MaterialTheme.typography.bodyMedium)
                    Slider(
                        value = compression, onValueChange = { compression = it },
                        onValueChangeFinished = { editor.setCompression(form.formid, compression); onChanged() },
                        valueRange = 0.001f..1f,
                    )
                    var curvature by remember(form.formid, first.curvature) { mutableStateOf(first.curvature) }
                    Text("Curvature: %.3f".format(curvature), color = Color.White, style = MaterialTheme.typography.bodyMedium)
                    Slider(
                        value = curvature, onValueChange = { curvature = it },
                        onValueChangeFinished = { editor.setCurvature(form.formid, curvature); onChanged() },
                        valueRange = -2f..2f,
                    )
                } else {
                    var feather by remember(form.formid) { mutableStateOf(first?.let { borderOf(it) } ?: 0.02f) }
                    Text("Feather: %.3f".format(feather), color = Color.White, style = MaterialTheme.typography.bodyMedium)
                    Slider(
                        value = feather, onValueChange = { feather = it },
                        onValueChangeFinished = { editor.setBorder(form.formid, feather); onChanged() },
                        valueRange = 0f..0.5f,
                    )
                }
            }
            var opacity by remember(point.formId) { mutableStateOf(point.opacity) }
            Text("Opacity: %.0f %%".format(opacity * 100), color = Color.White, style = MaterialTheme.typography.bodyMedium)
            Slider(
                value = opacity, onValueChange = { opacity = it },
                onValueChangeFinished = { editor.setChildOpacity(point.formId, opacity); onChanged() },
                valueRange = 0f..1f,
            )
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Combine", color = Color.White, style = MaterialTheme.typography.bodyMedium)
                var open by remember { mutableStateOf(false) }
                Box {
                    OutlinedButton({ open = true }) {
                        Text(COMBINE_MODES.firstOrNull { it.first == point.state }?.second ?: "Union")
                        Text(" \u25BE")
                    }
                    DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                        COMBINE_MODES.forEach { (state, label) ->
                            DropdownMenuItem(text = { Text(label) }, onClick = {
                                open = false
                                editor.setChildState(point.formId, state)
                                onChanged()
                            })
                        }
                    }
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Invert mask", color = Color.White, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                Switch(checked = editor.blend.maskCombine and 0x01 != 0, onCheckedChange = { editor.setInvert(it); onChanged() })
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilledTonalButton({ editor.duplicateForm(point.formId); onChanged() }) { Text("Duplicate") }
                FilledTonalButton({ editor.deleteForm(point.formId); onChanged() }) { Text("Delete") }
            }
        }
    }
}

private fun borderOf(p: droidtable.storage.MaskPoint): Float = when (p) {
    is CirclePoint -> p.border
    is EllipsePoint -> p.border
    is PathPoint -> p.borderX
    is BrushPoint -> p.borderX
    else -> 0.02f
}

/**
 * The preview bitmap with the mask forms drawn on it. One finger creates (with a shape tool), moves, resizes or
 * rotates a shape, or pans when zoomed and no shape is hit; two fingers pinch-zoom and pan; a double tap zooms in
 * at the tap or back to the fit (the same [ViewTransform] as the darkroom preview). With [sourceMode] a drag
 * instead places the clone/heal source point through [onPlaceSource] (the retouch editor); [extraDraw] draws on
 * top (its source crosshair).
 */
@Composable
internal fun MaskCanvas(
    editor: MaskEditor, mapping: MaskMapping, bitmap: Bitmap, transform: ViewTransform, onTransform: (ViewTransform) -> Unit,
    overlay: Bitmap?, shapeTool: Int?, onShapeTool: (Int?) -> Unit, revision: Int, onChanged: () -> Unit,
    sourceMode: Boolean = false, onPlaceSource: ((Float, Float) -> Unit)? = null,
    extraDraw: (androidx.compose.ui.graphics.drawscope.DrawScope.(CropViewport) -> Unit)? = null,
) {
    val image = remember(bitmap) { bitmap.asImageBitmap() }
    val density = LocalDensity.current
    val insetPx = with(density) { 24.dp.toPx() }
    val touchPx = with(density) { 24.dp.toPx() }
    val linePx = with(density) { 2.dp.toPx() }
    val handlePx = with(density) { 6.dp.toPx() }
    var canvasSize by remember { mutableStateOf(IntSize.Zero) }
    // the size the fit and zoom are computed against: the first layout's size. The controls panel only
    // shrinks the canvas height, and the image must stay exactly as it was, so the reference is kept.
    var refSize by remember(editor) { mutableStateOf<IntSize?>(null) }
    // drag state: what is being dragged and the last module-coordinate point
    var dragHit by remember(editor) { mutableStateOf(MaskEditor.Hit.NONE) }
    var dragStart by remember(editor) { mutableStateOf<Pair<Float, Float>?>(null) }
    var last by remember(editor) { mutableStateOf<Pair<Float, Float>?>(null) }
    var rubber by remember(editor) { mutableStateOf<Pair<Pair<Float, Float>, Pair<Float, Float>>?>(null) }
    // read live in the gesture handlers (the pointerInput keys do not include them)
    val currentTransform by rememberUpdatedState(transform)
    val currentTool by rememberUpdatedState(shapeTool)
    val currentSourceMode by rememberUpdatedState(sourceMode)
    val currentPlaceSource by rememberUpdatedState(onPlaceSource)

    fun viewW() = (refSize ?: canvasSize).width.toFloat()
    fun viewH() = (refSize ?: canvasSize).height.toFloat()
    // the scale-1 fit keeps the inset margin; zoom/pan is clamped against the full canvas, like ViewTransform
    fun fit() = ViewTransform.fit((viewW() - 2 * insetPx).coerceAtLeast(0f), (viewH() - 2 * insetPx).coerceAtLeast(0f), bitmap.width, bitmap.height)
    fun viewport(t: ViewTransform) = CropViewport(viewW(), viewH(), bitmap.width, bitmap.height, insetPx, t.scale, t.offsetX, t.offsetY)

    Canvas(
        Modifier.fillMaxSize().onSizeChanged { size ->
            canvasSize = size
            if (size == IntSize.Zero) return@onSizeChanged
            val r = refSize
            if (r == null) { refSize = size; return@onSizeChanged }
            if (r.width != size.width) {
                // a width change (rotation) gets a new reference and re-anchors the zoom; a pure height
                // change is the controls panel and keeps the reference, so nothing moves or resizes
                refSize = size
                onTransform(currentTransform.resizedTo(r.width.toFloat(), r.height.toFloat(), size.width.toFloat(), size.height.toFloat(), fit()))
            }
        }.pointerInput(editor, bitmap) {
            awaitEachGesture {
                var event = awaitPointerEvent()
                val down = event.changes.firstOrNull { it.pressed } ?: return@awaitEachGesture
                var v = viewport(currentTransform)
                if (!v.usable) return@awaitEachGesture
                // touch px -> preview fraction -> module input fraction
                val fx = v.fractionX(down.position.x)
                val fy = v.fractionY(down.position.y)
                val (mx, my) = mapping.toModule(fx, fy)
                val tol = mapping.unitTolerance(fx, fy, v.toleranceX(touchPx), v.toleranceY(touchPx))
                val tool = currentTool
                val src = currentSourceMode && currentPlaceSource != null
                // select / grab an existing shape: the selected one first, then any other child
                val hitId = if (tool != null || src) null else editor.children.firstOrNull { it.first.formId == editor.selectedId }
                    ?.let { if (editor.hitAt(mx, my, tol) != MaskEditor.Hit.NONE) it.first.formId else null }
                    ?: editor.children.firstOrNull { (p, _) ->
                        editor.select(p.formId)
                        val h = editor.hitAt(mx, my, tol)
                        editor.select(null)
                        h != MaskEditor.Hit.NONE
                    }?.first?.formId
                var placingSource = false
                if (src) {
                    // place the clone/heal source: drag from here, placed at the release point
                    placingSource = true
                    dragStart = mx to my
                    rubber = (mx to my) to (mx to my)
                } else if (tool != null) {
                    // a new shape: drag from here to the release point
                    dragStart = mx to my
                    rubber = (mx to my) to (mx to my)
                } else if (hitId != null) {
                    editor.select(hitId)
                    dragHit = editor.hitAt(mx, my, tol)
                    dragStart = mx to my
                    last = mx to my
                    onChanged()
                }
                down.consume()
                var pinching = false
                var lastCentroid = Offset(down.position.x, down.position.y)
                var lastSpan = 0f
                var lastPan = Offset(down.position.x, down.position.y)
                while (true) {
                    event = awaitPointerEvent()
                    val downs = event.changes.filter { it.pressed }
                    if (downs.size >= 2 && !pinching) {
                        pinching = true
                        rubber = null // a pinch cancels a shape creation in progress
                    }
                    if (downs.isEmpty()) break
                    if (pinching) {
                        // two fingers: pinch zooms about the centroid, the centroid move pans
                        val c = centroid(downs)
                        val span = span(downs)
                        var t = currentTransform
                        if (lastSpan > 0f && span > 0f) t = t.zoomedBy(span / lastSpan, c.x, c.y, viewW(), viewH(), fit())
                        onTransform(t.pannedBy(c.x - lastCentroid.x, c.y - lastCentroid.y, viewW(), viewH(), fit()))
                        lastCentroid = c
                        if (span > 0f) lastSpan = span
                        event.changes.forEach { it.consume() }
                        onChanged()
                        continue
                    }
                    val change = event.changes.firstOrNull { it.id == down.id } ?: continue
                    if (change.isConsumed) continue
                    v = viewport(currentTransform)
                    val (cx, cy) = mapping.toModule(v.fractionX(change.position.x), v.fractionY(change.position.y))
                    if (placingSource) {
                        rubber = dragStart!! to (cx to cy)
                    } else if (tool != null) {
                        rubber = dragStart!! to (cx to cy)
                    } else if (hitId != null) {
                        val (px, py) = last!!
                        when (dragHit) {
                            MaskEditor.Hit.MOVE -> editor.moveSelected(cx - px, cy - py)
                            MaskEditor.Hit.RESIZE -> editor.resizeSelectedBetween(px, py, cx, cy)
                            MaskEditor.Hit.ROTATE -> editor.rotateSelectedToward(cx, cy)
                            MaskEditor.Hit.FEATHER -> editor.featherSelectedTo(cx, cy)
                            MaskEditor.Hit.COMPRESSION -> editor.compressionSelectedTo(cx, cy)
                            MaskEditor.Hit.CURVATURE -> editor.curvatureSelectedTo(cx, cy)
                            else -> Unit
                        }
                        last = cx to cy
                    } else {
                        // no shape under the finger: pan, which only moves while zoomed (clamped at the fit)
                        onTransform(currentTransform.pannedBy(change.position.x - lastPan.x, change.position.y - lastPan.y, viewW(), viewH(), fit()))
                        lastPan = change.position
                    }
                    change.consume()
                    onChanged()
                }
                if (placingSource) {
                    val (_, b) = rubber ?: (mx to my) to (mx to my)
                    currentPlaceSource?.invoke(b.first, b.second)
                } else if (tool != null) {
                    val (a, b) = rubber ?: (mx to my) to (mx to my)
                    // ignore a plain tap: a shape needs a real drag
                    if (hypot(b.first - a.first, b.second - a.second) > 0.005f) {
                        val id = editor.addShapeFromDrag(tool, a.first, a.second, b.first, b.second)
                        if (id > 0) onShapeTool(null)
                    }
                }
                dragHit = MaskEditor.Hit.NONE
                dragStart = null
                last = null
                rubber = null
                onChanged()
            }
        }
        .pointerInput(editor, bitmap) {
            // double tap: zoom in at the tap, or back to the fit when already zoomed
            detectTapGestures(onDoubleTap = { at ->
                onTransform(currentTransform.doubleTapped(at.x, at.y, viewW(), viewH(), fit()))
            })
        },
    ) {
        check(revision >= 0)
        val v = viewport(transform)
        if (!v.usable) return@Canvas
        drawImage(image, dstOffset = IntOffset(v.left.toInt(), v.top.toInt()), dstSize = IntSize(v.width.toInt(), v.height.toInt()))
        // the "show mask" overlay: yellow where the group's mask is 1, following the zoom
        overlay?.let { ov ->
            drawImage(ov.asImageBitmap(), dstOffset = IntOffset(v.left.toInt(), v.top.toInt()), dstSize = IntSize(v.width.toInt(), v.height.toInt()))
        }
        // draw every child form of the instance's group, in module coordinates mapped back to preview px
        val outline = Color.White
        val selected = Color(0xFF66CCFF)
        for ((point, form) in editor.children) {
            if (form == null) continue
            val color = if (form.formid == editor.selectedId) selected else outline
            drawForm(form, mapping, editor.space, v, color, linePx, handlePx, form.formid == editor.selectedId)
        }
        // the rubber band of a new shape (or the source crosshair while placing it)
        rubber?.let { (a, b) ->
            val pa = toPx(a, mapping, v)
            val pb = toPx(b, mapping, v)
            if (currentSourceMode && currentPlaceSource != null) {
                drawCircle(selected, handlePx * 1.5f, pb)
                drawLine(selected, pa, pb, strokeWidth = linePx)
            } else {
                drawLine(selected, pa, pb, strokeWidth = linePx)
            }
        }
        // retouch: the selected form's source crosshair and its connector to the form center
        extraDraw?.invoke(this, v)
    }
}

internal fun toPx(p: Pair<Float, Float>, mapping: MaskMapping, v: CropViewport): Offset {
    val (fx, fy) = mapping.fromModule(p.first, p.second)
    return Offset(v.pixelX(fx), v.pixelY(fy))
}

/** The centroid of the currently pressed pointers, for pinch pan. */
private fun centroid(downs: List<PointerInputChange>): Offset = Offset(
    downs.sumOf { it.position.x.toDouble() }.toFloat() / downs.size,
    downs.sumOf { it.position.y.toDouble() }.toFloat() / downs.size,
)

/** The largest distance between two pressed pointers, for the pinch zoom factor (0 with fewer than two). */
private fun span(downs: List<PointerInputChange>): Float {
    if (downs.size < 2) return 0f
    var max = 0f
    for (i in downs.indices) for (j in i + 1 until downs.size) {
        max = maxOf(max, hypot(downs[i].position.x - downs[j].position.x, downs[i].position.y - downs[j].position.y))
    }
    return max
}

/**
 * Draws one form's outline in preview pixels: darktable's outline points in stored coordinates ([MaskOutlines]),
 * each mapped through the engine's mask geometry, so lens, rotation and orientation bend it exactly like on the
 * desktop; handles at the center/anchor and on the rotation handle.
 */
internal fun androidx.compose.ui.graphics.drawscope.DrawScope.drawForm(
    form: MaskForm, mapping: MaskMapping, space: MaskSpace, v: CropViewport, color: Color, linePx: Float, handlePx: Float,
    withHandles: Boolean,
) {
    for (line in MaskOutlines.of(form, space)) {
        if (line.points.size < 2) continue
        val path = Path()
        line.points.forEachIndexed { k, p ->
            val o = toPx(p, mapping, v)
            if (k == 0) path.moveTo(o.x, o.y) else path.lineTo(o.x, o.y)
        }
        if (line.closed) path.close()
        drawPath(path, color, style = Stroke(linePx))
    }
    // the feather: a dashed outline one border outside the shape, draggable to change the border
    val dash = Stroke(linePx, pathEffect = PathEffect.dashPathEffect(floatArrayOf(linePx * 4f, linePx * 3f)))
    for (line in MaskOutlines.border(form, space)) {
        if (line.points.size < 2) continue
        val path = Path()
        line.points.forEachIndexed { k, p ->
            val o = toPx(p, mapping, v)
            if (k == 0) path.moveTo(o.x, o.y) else path.lineTo(o.x, o.y)
        }
        if (line.closed) path.close()
        drawPath(path, color, style = dash)
    }
    when (val p = form.points.firstOrNull()) {
        is CirclePoint -> if (withHandles) drawCircle(color, handlePx, toPx(p.centerX to p.centerY, mapping, v))
        is EllipsePoint -> if (withHandles) {
            drawCircle(color, handlePx, toPx(p.centerX to p.centerY, mapping, v))
            drawCircle(color, handlePx, toPx(MaskOutlines.ellipseHandle(p, space), mapping, v))
        }
        is GradientPoint -> {
            val a = toPx(p.anchorX to p.anchorY, mapping, v)
            val b = toPx(MaskOutlines.gradientHandle(p, space, MaskEditor.GRADIENT_HANDLE), mapping, v)
            drawCircle(color, handlePx, a)
            // the arrow points to the side where the mask rises to 1
            drawLine(color, a, b, strokeWidth = linePx)
            if (withHandles) {
                drawCircle(color, handlePx, b)
                // the compression handle: a diamond at the ramp width on the rising side, with the
                // anchor-to-handle segment highlighted as the ramp extent
                val k = toPx(MaskOutlines.gradientCompressionHandle(p, space), mapping, v)
                drawLine(color, a, k, strokeWidth = linePx * 2f)
                drawLine(color, k + Offset(handlePx, 0f), k + Offset(0f, handlePx), strokeWidth = linePx)
                drawLine(color, k + Offset(0f, handlePx), k + Offset(-handlePx, 0f), strokeWidth = linePx)
                drawLine(color, k + Offset(-handlePx, 0f), k + Offset(0f, -handlePx), strokeWidth = linePx)
                drawLine(color, k + Offset(0f, -handlePx), k + Offset(handlePx, 0f), strokeWidth = linePx)
                // the curvature handle: a filled dot on the bent line at half a diagonal along it
                drawCircle(color, handlePx * 0.8f, toPx(MaskOutlines.gradientCurvatureHandle(p, space), mapping, v), style = Fill)
            }
        }
        is PathPoint, is BrushPoint -> if (withHandles) {
            form.points.forEach { pt ->
                val corner = when (pt) {
                    is PathPoint -> pt.cornerX to pt.cornerY
                    is BrushPoint -> pt.cornerX to pt.cornerY
                    else -> null
                }
                corner?.let { drawCircle(color, handlePx, toPx(it, mapping, v)) }
            }
        }
        else -> Unit
    }
}
