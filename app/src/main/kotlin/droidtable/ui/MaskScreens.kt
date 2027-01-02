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
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.systemGestureExclusion
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.IconToggleButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.VerticalDivider
import androidx.compose.material3.Switch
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Fill
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import droidtable.R
import droidtable.engine.EngineProtocol
import droidtable.settings.BrushPressure
import droidtable.settings.BrushSmoothing
import kotlinx.coroutines.delay
import droidtable.storage.BlendColorspace
import droidtable.storage.BlendModes
import droidtable.storage.Blendif
import droidtable.storage.BrushPoint
import droidtable.storage.CirclePoint
import droidtable.storage.EllipsePoint
import droidtable.storage.GradientPoint
import droidtable.storage.MaskCombine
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

// darktable's group needs a combine bit on every child after the first (group.c 438: none copies the shape over
// the ones before it), so "Union" carries DT_MASKS_STATE_UNION like desktop's
internal val COMBINE_MODES = listOf(
    MaskStateBits.USE or MaskStateBits.SHOW or MaskStateBits.UNION to "Union",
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
    var revision by remember(editor) { mutableIntStateOf(0) }
    // the shape tool is shared by the canvas (drag creates) and the controls (picker)
    var shapeTool by remember(editor) { mutableStateOf<Int?>(null) }
    // the path/brush options (sharp corners, handle mode, brush size ring); pressure/smoothing are app settings
    var tools by remember(editor) { mutableStateOf(MaskTools()) }
    val canvasTools = tools.copy(pressure = model.brushPressure, smoothing = model.brushSmoothing)
    // zoom/pan of the canvas, the same ViewTransform as the darkroom preview; reset per editor session
    var transform by remember(editor) { mutableStateOf(ViewTransform()) }
    // the "show mask" overlay: the engine-rendered mask of the edited instance (protocol 10,
    // dd_host_render_mask — darktable's own "show mask", drawn + parametric + blur/feathering)
    var showMask by remember(editor) { mutableStateOf(false) }
    // the blendif channel view (desktop's 'c' over a ramp slider, blend_gui.c): the display bits of the
    // selected channel, plus DISPLAY_OUTPUT for the out slider; 0 = off. Rendered instead of the yellow mask.
    var channelBits by remember(editor) { mutableIntStateOf(0) }
    LaunchedEffect(editor, showMask, channelBits, revision) {
        if ((!showMask && channelBits == 0) || !EngineProtocol.MASK_PREVIEW_SUPPORTED) {
            model.maskOverlay = null
            return@LaunchedEffect
        }
        delay(400) // debounce drags: the effect restarts on every revision change
        model.maskOverlay =
            if (channelBits != 0 && EngineProtocol.MASK_DISPLAY_SUPPORTED) model.renderMaskOverlay(editing.panelId, channelBits)
            else model.renderMaskOverlay(editing.panelId)
    }
    BackHandler { model.cancelMaskEditor() }
    // like the darkroom: landscape puts the controls in a right-hand column and the menu bar as a vertical
    // strip on the right edge; portrait keeps the top bar and the bottom controls
    val mode = LayoutMode.forWidth(LocalConfiguration.current.screenWidthDp)
    val landscape = mode != LayoutMode.COMPACT ||
        LocalConfiguration.current.screenWidthDp > LocalConfiguration.current.screenHeightDp
    val canvas: @Composable (Modifier) -> Unit = { modifier ->
        // clipped: a zoomed photo must not paint over the menu bar or the controls
        Box(modifier.clipToBounds(), contentAlignment = Alignment.Center) {
            MaskCanvas(
                editing.editor, editing.mapping, editing.bitmap, transform, { transform = it }, model.maskOverlay,
                shapeTool, { shapeTool = it }, revision, { revision++ }, tools = canvasTools,
                fullWidth = model.editorFullWidth(editing.bitmap) ?: Float.POSITIVE_INFINITY, zoomed = model.editorZoomed,
                onZoomView = { r, p -> model.editorZoomView(editing.bitmap, r, p) },
            )
            EditorZoomDisposal(model)
        }
    }
    val controls: @Composable (Modifier) -> Unit = { modifier ->
        MaskControls(editor, shapeTool, { shapeTool = it }, revision, { revision++ }, editing.rasterSources, modifier, tools,
            { tools = it }, channelBits) { bits -> channelBits = bits }
    }
    val undoRedo: @Composable () -> Unit = { UndoRedoButtons(editor, revision) { revision++ } }
    if (landscape) {
        Row(Modifier.fillMaxSize().background(Color.Black)) {
            canvas(Modifier.weight(1f).fillMaxHeight())
            controls(Modifier.width(LayoutMode.controlColumnWidthDp(mode).dp).fillMaxHeight())
            VerticalDivider()
            MaskSideMenuBar(model, showMask, { showMask = it }, transform, { transform = it }, undoRedo)
        }
    } else {
        // portrait: the controls (shape buttons, sliders, raster box) may take at most HALF of the
        // screen height — the panel scrolls internally — so the other half always stays free for the
        // image; the canvas takes the rest via weight(1f)
        val maxControls = LayoutMode.portraitControlsMaxDp(LocalConfiguration.current.screenHeightDp).dp
        Column(Modifier.fillMaxSize().background(Color.Black)) {
            MaskMenuBar(model, showMask, { showMask = it }, transform, { transform = it }, undoRedo)
            canvas(Modifier.weight(1f).fillMaxWidth())
            controls(Modifier.fillMaxWidth().heightIn(max = maxControls))
        }
    }
}

/** Portrait menu bar: X cancels, the title, the mask overlay toggle, zoom and the check button accepts. */
@Composable
private fun MaskMenuBar(
    model: DarkroomViewModel, showMask: Boolean, onShowMask: (Boolean) -> Unit,
    transform: ViewTransform, onResetTransform: (ViewTransform) -> Unit, undoRedo: @Composable () -> Unit = {},
) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        IconButton(model::cancelMaskEditor) { Text("\u2715", color = Color.White, fontSize = 22.sp) }
        Text("Masks", Modifier.weight(1f), color = Color.White, style = MaterialTheme.typography.titleMedium)
        undoRedo()
        if (EngineProtocol.MASK_PREVIEW_SUPPORTED) IconButton(
            onClick = { onShowMask(!showMask) },
            colors = if (showMask) IconButtonDefaults.iconButtonColors(
                containerColor = MaterialTheme.colorScheme.primaryContainer,
                contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
            ) else IconButtonDefaults.iconButtonColors(),
        ) { Icon(painterResource(R.drawable.ic_mask_show), if (showMask) "Hide the mask overlay" else "Show the mask overlay", Modifier.size(20.dp)) }
        if (transform.zoomed) {
            Text(PreviewStatus.zoomLabel(transform.scale, model.editorZoomPercent), color = Color.White, style = MaterialTheme.typography.labelMedium)
            IconButton({ onResetTransform(ViewTransform()) }) { Text("Fit", color = Color.White, fontSize = 14.sp) }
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
    transform: ViewTransform, onResetTransform: (ViewTransform) -> Unit, undoRedo: @Composable () -> Unit = {},
) {
    Column(
        // opaque dark background: a zoomed photo must not show through behind the icons
        Modifier.width(LayoutMode.MENU_BAR_DP.dp).fillMaxHeight().background(Color.Black).padding(vertical = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        IconButton(model::acceptMaskEditor) { Text("\u2713", color = Color.White, fontSize = 24.sp) }
        IconButton(model::cancelMaskEditor) { Text("\u2715", color = Color.White, fontSize = 22.sp) }
        if (EngineProtocol.MASK_PREVIEW_SUPPORTED) IconButton(
            onClick = { onShowMask(!showMask) },
            colors = if (showMask) IconButtonDefaults.iconButtonColors(
                containerColor = MaterialTheme.colorScheme.primaryContainer,
                contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
            ) else IconButtonDefaults.iconButtonColors(),
        ) { Icon(painterResource(R.drawable.ic_mask_show), if (showMask) "Hide the mask overlay" else "Show the mask overlay", Modifier.size(20.dp)) }
        undoRedo()
        Spacer(Modifier.weight(1f))
        if (transform.zoomed) {
            IconButton({ onResetTransform(ViewTransform()) }) { Text("Fit", color = Color.White, fontSize = 14.sp) }
        }
    }
}

/** The mask editor's own undo/redo ([MaskEditor.undo]): every canvas gesture and control action is one step. */
@Composable
internal fun UndoRedoButtons(editor: MaskEditor, revision: Int, onChanged: () -> Unit) {
    check(revision >= 0)
    IconButton({ if (editor.undo()) onChanged() }, enabled = editor.canUndo) {
        Text("\u21B6", color = if (editor.canUndo) Color.White else Color.Gray, fontSize = 22.sp)
    }
    IconButton({ if (editor.redo()) onChanged() }, enabled = editor.canRedo) {
        Text("\u21B7", color = if (editor.canRedo) Color.White else Color.Gray, fontSize = 22.sp)
    }
}

/**
 * The path and brush tools' bars (Roadmap_mask.md M3b): while the path tool is on, the corner count, the sharp-corner
 * toggle, undo corner, cancel and done; while the brush tool is on, the next stroke's size, hardness and opacity and
 * done. Shared by the mask and retouch editors.
 */
@Composable
internal fun PathBrushToolBar(
    editor: MaskEditor, shapeTool: Int?, onShapeTool: (Int?) -> Unit, tools: MaskTools, onTools: (MaskTools) -> Unit,
    revision: Int, onChanged: () -> Unit,
) {
    check(revision >= 0)
    val hint = MaterialTheme.typography.labelMedium
    when (shapeTool) {
        MaskType.PATH -> {
            val corners = editor.draft?.size ?: 0
            Text(
                "Tap to add corners, drag to place them; tap the first corner to close. Corners: $corners",
                color = Color.White, style = hint,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                FilterChip(
                    selected = tools.sharpCorners, onClick = { onTools(tools.copy(sharpCorners = !tools.sharpCorners)) },
                    label = { Text("Sharp corners") },
                )
                OutlinedButton({ editor.removeLastDraftCorner(); onChanged() }, enabled = corners > 0) { Text("Undo corner") }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedButton({ editor.cancelDraft(); onShapeTool(null); onChanged() }) { Text("Cancel") }
                FilledTonalButton({
                    if (editor.change { editor.finishDraft() } > 0) onShapeTool(null)
                    onChanged()
                }, enabled = corners >= 3) { Text("Done") }
            }
        }
        MaskType.BRUSH -> {
            Text("Paint with one finger; two fingers zoom and pan.", color = Color.White, style = hint)
            var size by remember(editor) { mutableStateOf(editor.brushSize) }
            Text("Size: %.3f".format(size), color = Color.White, style = MaterialTheme.typography.bodyMedium)
            Slider(
                value = size,
                onValueChange = { size = it; editor.brushSize = it; if (!tools.showBrushSize) onTools(tools.copy(showBrushSize = true)) },
                onValueChangeFinished = { onTools(tools.copy(showBrushSize = false)) },
                valueRange = 0.002f..0.5f,
            )
            var hardness by remember(editor) { mutableStateOf(editor.brushHardness) }
            Text("Hardness: %.0f %%".format(hardness * 100), color = Color.White, style = MaterialTheme.typography.bodyMedium)
            Slider(value = hardness, onValueChange = { hardness = it; editor.brushHardness = it }, valueRange = 0f..1f)
            var opacity by remember(editor) { mutableStateOf(editor.brushOpacity) }
            Text("Opacity: %.0f %%".format(opacity * 100), color = Color.White, style = MaterialTheme.typography.bodyMedium)
            Slider(value = opacity, onValueChange = { opacity = it; editor.brushOpacity = it }, valueRange = 0f..1f)
            FilledTonalButton({ onShapeTool(null) }) { Text("Done") }
        }
        else -> Unit
    }
}

/**
 * The selected path's corner bar (smooth/sharp, reset curve, delete corner, Bézier handle mode) and the selected
 * brush stroke's hardness, plus the double-tap hints. Shared by the mask and retouch editors.
 */
@Composable
internal fun SelectedCurveControls(editor: MaskEditor, tools: MaskTools, onTools: (MaskTools) -> Unit, revision: Int, onChanged: () -> Unit) {
    check(revision >= 0)
    val hint = MaterialTheme.typography.labelMedium
    val path = editor.selectedPathPoints()
    val brush = editor.selectedBrushPoints()
    val sel = editor.selectedPoint
    if (path.isNotEmpty()) {
        if (sel != null && sel in path.indices) {
            val p = path[sel]
            val sharp = editor.isSharp(p)
            Text("Corner ${sel + 1} of ${path.size}", color = Color.White, style = MaterialTheme.typography.bodyMedium)
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedButton({ editor.change { editor.toggleSharp(sel) }; onChanged() }) { Text(if (sharp) "Smooth" else "Sharp") }
                OutlinedButton(
                    { editor.change { editor.resetCurve(sel) }; onChanged() },
                    enabled = !sharp && p.state != droidtable.storage.MaskPointState.NORMAL,
                ) { Text("Reset curve") }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                OutlinedButton({ editor.change { editor.deletePoint(sel) }; onChanged() }, enabled = editor.canDeletePoint(sel)) {
                    Text("Delete corner")
                }
            }
            if (!sharp) {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("Handles", color = Color.White, style = MaterialTheme.typography.bodyMedium)
                    listOf(
                        MaskCurves.HandleMode.LINKED to "Linked",
                        MaskCurves.HandleMode.SINGLE to "Single",
                        MaskCurves.HandleMode.SYMMETRIC to "Symmetric",
                    ).forEach { (m, label) ->
                        FilterChip(selected = tools.handleMode == m, onClick = { onTools(tools.copy(handleMode = m)) }, label = { Text(label) })
                    }
                }
            }
        } else {
            Text("Tap a corner to edit it.", color = Color.White, style = hint)
        }
        Text("Double-tap a corner to remove it, the line to add a corner.", color = Color.White, style = hint)
    } else if (brush.isNotEmpty()) {
        val id = editor.selectedId ?: return
        var hardness by remember(id) { mutableStateOf(brush.first().hardness) }
        Text("Hardness: %.0f %%".format(hardness * 100), color = Color.White, style = MaterialTheme.typography.bodyMedium)
        Slider(
            value = hardness, onValueChange = { hardness = it },
            onValueChangeFinished = { editor.change { editor.setHardness(id, hardness) }; onChanged() },
            valueRange = 0f..1f,
        )
        Text("Double-tap a node to remove it, the stroke to add a node.", color = Color.White, style = hint)
    }
}

/** The shape picker and the selected form's controls (feather — compression/curvature for a gradient —, opacity, combine, invert, delete). */
@Composable
private fun MaskControls(
    editor: MaskEditor, shapeTool: Int?, onShapeTool: (Int?) -> Unit, revision: Int, onChanged: () -> Unit,
    rasterSources: List<RasterSource> = emptyList(), modifier: Modifier = Modifier,
    tools: MaskTools = MaskTools(), onTools: (MaskTools) -> Unit = {},
    channelBits: Int = 0, onChannelPreview: (Int) -> Unit = {},
) {
    val scroll = rememberScrollState()
    // slight dark background at 55% opacity, fixed behind the scrolling content: a zoomed photo must not
    // show through behind the sliders
    Column(
        modifier.background(Color.Black.copy(alpha = 0.55f)).verticalScroll(scroll).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        check(revision >= 0)
        // darktable's mask mode buttons (blend_gui.c): one exclusive mode, tapping the selected one switches off
        val mode = editor.mode
        Row(horizontalArrangement = Arrangement.spacedBy(2.dp), modifier = Modifier.fillMaxWidth()) {
            editor.modes().forEach { m ->
                val selected = m == mode
                IconToggleButton(
                    checked = selected,
                    onCheckedChange = {
                        editor.change { editor.setMode(m) }
                        if (!editor.mode.drawn) onShapeTool(null)
                        onChanged()
                    },
                    modifier = Modifier.weight(1f).height(40.dp),
                    colors = IconButtonDefaults.iconToggleButtonColors(
                        checkedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                    ),
                ) {
                    MaskModeIcon(m, if (selected) MaterialTheme.colorScheme.onPrimaryContainer else Color(0.8f, 0.8f, 0.8f), Modifier.size(22.dp))
                }
            }
        }
        Text(mode.label, color = Color.White, style = MaterialTheme.typography.labelMedium)
        // the drawn mask section (shape buttons, forms) only in the drawn modes, like desktop's masks box;
        // while a form is selected, the add-shape buttons stay hidden: the canvas tap outside any form
        // (or the selected child chip) deselects first
        if (mode.drawn && editor.selectedId == null) {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                SHAPE_BUTTONS.forEach { (shape, icon, label) ->
                    FilterChip(
                        selected = shapeTool == shape,
                        onClick = { onShapeTool(if (shapeTool == shape) null else shape) },
                        label = { Icon(painterResource(icon), label, Modifier.size(20.dp)) },
                    )
                }
            }
        }
        if (mode.drawn) PathBrushToolBar(editor, shapeTool, onShapeTool, tools, onTools, revision, onChanged)
        // the blend box (opacity, blend mode, colorspace) whenever masking is on, uniformly included
        if (mode != MaskEditor.Mode.OFF) BlendControls(editor, revision, onChanged)
        // the raster mask (blend_gui.c's raster box): source combo, polarity — no drawn forms
        if (mode == MaskEditor.Mode.RASTER) {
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
                            editor.change { editor.setRasterSource(null) }
                            onChanged()
                        })
                        rasterSources.forEach { src ->
                            DropdownMenuItem(text = { Text(src.label) }, onClick = {
                                open = false
                                editor.change { editor.setRasterSource(src.operation, src.priority) }
                                onChanged()
                            })
                        }
                    }
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Invert polarity", color = Color.White, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                Switch(checked = editor.blend.rasterMaskInvert != 0, onCheckedChange = { editor.change { editor.setRasterInvert(it) }; onChanged() })
            }
        }
        // the parametric mask (blend_gui.c's blendif box, Roadmap_mask.md M4): the channel/range controls
        if (mode.parametric) {
            ParametricControls(editor, revision, onChanged, channelBits, onChannelPreview)
        }
        val children = if (mode.drawn) editor.children else emptyList()
        if (children.isNotEmpty()) {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                children.forEach { (point, form) ->
                    FilterChip(
                        selected = editor.selectedId == point.formId,
                        // tapping the selected chip deselects it, like a canvas tap outside any form
                        onClick = { editor.select(if (editor.selectedId == point.formId) null else point.formId); onChanged() },
                        label = { Text(form?.name ?: "#${point.formId}") },
                    )
                }
            }
        }
        val sel = editor.selectedId?.let { id -> children.firstOrNull { it.first.formId == id } }
        if (sel != null) {
            val (point, form) = sel
            HorizontalDivider()
            if (form != null && form.shape != MaskType.GROUP) {
                val first = form.points.firstOrNull()
                if (first is GradientPoint) {
                    // gradients have no border: their ramp width is the compression, their line bend the
                    // curvature — also draggable on the canvas (the dashed ramp edges / the CURVATURE dot)
                    var compression by remember(form.formid, first.compression) { mutableStateOf(first.compression) }
                    Text("Compression: %.3f".format(compression), color = Color.White, style = MaterialTheme.typography.bodyMedium)
                    Slider(
                        value = compression, onValueChange = { compression = it },
                        onValueChangeFinished = { editor.change { editor.setCompression(form.formid, compression) }; onChanged() },
                        valueRange = 0.001f..1f,
                    )
                    var curvature by remember(form.formid, first.curvature) { mutableStateOf(first.curvature) }
                    Text("Curvature: %.3f".format(curvature), color = Color.White, style = MaterialTheme.typography.bodyMedium)
                    Slider(
                        value = curvature, onValueChange = { curvature = it },
                        onValueChangeFinished = { editor.change { editor.setCurvature(form.formid, curvature) }; onChanged() },
                        valueRange = -2f..2f,
                    )
                } else {
                    // a brush's border is its stroke width (desktop's brush size); a path sets every corner's border
                    var feather by remember(form.formid, revision) { mutableStateOf(first?.let { borderOf(it) } ?: 0.02f) }
                    val label = if (first is BrushPoint) "Size" else "Feather"
                    Text("$label: %.3f".format(feather), color = Color.White, style = MaterialTheme.typography.bodyMedium)
                    Slider(
                        value = feather, onValueChange = { feather = it },
                        onValueChangeFinished = { editor.change { editor.setBorder(form.formid, feather) }; onChanged() },
                        valueRange = 0f..0.5f,
                    )
                }
            }
            var opacity by remember(point.formId) { mutableStateOf(point.opacity) }
            Text("Opacity: %.0f %%".format(opacity * 100), color = Color.White, style = MaterialTheme.typography.bodyMedium)
            Slider(
                value = opacity, onValueChange = { opacity = it },
                onValueChangeFinished = { editor.change { editor.setChildOpacity(point.formId, opacity) }; onChanged() },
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
                                editor.change { editor.setChildState(point.formId, state) }
                                onChanged()
                            })
                        }
                    }
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Invert mask", color = Color.White, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                Switch(checked = editor.blend.maskCombine and 0x01 != 0, onCheckedChange = { editor.change { editor.setInvert(it) }; onChanged() })
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilledTonalButton({ editor.change { editor.duplicateForm(point.formId) }; onChanged() }) { Text("Duplicate") }
                FilledTonalButton({ editor.change { editor.deleteForm(point.formId) }; onChanged() }) { Text("Delete") }
            }
            if (shapeTool == null) SelectedCurveControls(editor, tools, onTools, revision, onChanged)
        }
    }
}

/**
 * The blending box (blend_gui.c's blend_box: the blend mode combo with its per-colorspace sections and the blend
 * order toggle, the fulcrum slider for scene-referred arithmetic modes, opacity) plus the blend colorspace combo
 * (desktop's blending options menu). It applies to the whole module, with or without a mask; using it on an
 * instance without a mask turns on desktop's "uniformly" mode ([MaskEditor.setBlendMode]).
 */
@Composable
private fun BlendControls(editor: MaskEditor, revision: Int, onChanged: () -> Unit) {
    val sections = editor.blendModeSections()
    if (sections.isEmpty()) return
    // the colorspace combo (blend_gui.c); RAW/NONE cannot be changed and have no blendif channels
    if (BlendColorspace.BLENDIF_COLORSPACES.any { it.first == editor.blend.blendCst }) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Colorspace", color = Color.White, style = MaterialTheme.typography.bodyMedium)
            var open by remember { mutableStateOf(false) }
            Box {
                OutlinedButton({ open = true }) {
                    Text(BlendColorspace.BLENDIF_COLORSPACES.firstOrNull { it.first == editor.blend.blendCst }?.second ?: "?")
                    Text(" ▾")
                }
                DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                    BlendColorspace.BLENDIF_COLORSPACES.forEach { (cst, label) ->
                        DropdownMenuItem(text = { Text(label) }, onClick = {
                            open = false
                            editor.change { editor.setBlendCst(cst) }
                            onChanged()
                        })
                    }
                }
            }
        }
    }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Blend mode", color = Color.White, style = MaterialTheme.typography.bodyMedium)
        var open by remember { mutableStateOf(false) }
        Box(Modifier.weight(1f)) {
            OutlinedButton({ open = true }) {
                Text(BlendModes.label(editor.blendMode))
                Text(" ▾")
            }
            DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                sections.forEach { section ->
                    // a section title like the combo's sections (dt_bauhaus_combobox_add_section)
                    DropdownMenuItem(
                        text = { Text(section.title, style = MaterialTheme.typography.labelSmall) },
                        onClick = {}, enabled = false,
                    )
                    section.modes.forEach { mode ->
                        DropdownMenuItem(
                            text = { Text(BlendModes.label(mode)) },
                            onClick = {
                                open = false
                                editor.change { editor.setBlendMode(mode) }
                                onChanged()
                            },
                            leadingIcon = { if (mode == editor.blendMode) Text("✓") },
                        )
                    }
                }
            }
        }
        // blend_gui.c's blend order toggle: by default the output is blended on top of the input
        FilterChip(
            selected = editor.blendReversed,
            onClick = { editor.change { editor.setBlendReversed(!editor.blendReversed) }; onChanged() },
            label = { Text("reverse") },
        )
    }
    if (editor.fulcrumEnabled) {
        // the soft range -3..3 EV, widened to show a stored value beyond it (hard range -18..18)
        val v = editor.blend.blendParameter
        val range = minOf(BlendModes.FULCRUM_SOFT_MIN, v)..maxOf(BlendModes.FULCRUM_SOFT_MAX, v)
        ParametricSlider(editor, "fulcrum-${editor.blendMode}", revision, "Fulcrum", v, range,
            { "%.2f EV".format(it) }, { setBlendParameter(it) }, onChanged)
    }
    ParametricSlider(editor, "opacity", revision, "Opacity", editor.blend.opacity, 0f..100f, { "%.0f %%".format(it) }, { setOpacity(it) }, onChanged)
    HorizontalDivider()
}

/**
 * The parametric (blendif) section of the mask controls (Roadmap_mask.md M4; blend_gui.c's blendif box):
 * the channel's in/out ramp + boost sliders and active/invert toggles, then the
 * mask refinement sliders and the combine combo (the colorspace and opacity are in [BlendControls]).
 * All edits go through [MaskEditor]'s undoable [MaskEditor.change].
 */
@Composable
private fun ParametricControls(editor: MaskEditor, revision: Int, onChanged: () -> Unit, channelBits: Int = 0, onChannelPreview: (Int) -> Unit = {}) {
    val channels = editor.channels()
    if (channels.isNotEmpty()) {
        // the selected channel tab is user state: key it on the colorspace only, NOT on revision —
        // revision changes on every ramp/boost edit and must not reset the tab (bug 2026-12-03)
        var tab by remember(editor.blend.blendCst) { mutableStateOf(0) }
        val ch = channels[tab.coerceIn(channels.indices)]
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Channel", color = Color.White, style = MaterialTheme.typography.bodyMedium)
            var open by remember { mutableStateOf(false) }
            Box {
                OutlinedButton({ open = true }) {
                    Text("${ch.label} (${ch.name})")
                    Text(" ▾")
                }
                DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                    channels.forEachIndexed { i, c ->
                        DropdownMenuItem(text = { Text("${c.label} (${c.name})") }, onClick = {
                            open = false
                            tab = i
                        })
                    }
                }
            }
        }
        for (inOut in 0..1) {
            val p = ch.paramChannel(inOut)
            // desktop's 'c' over the ramp slider (blend_gui.c): the channel view of this channel; the out
            // slider additionally sets DISPLAY_OUTPUT (blend_gui.c:2176-2181)
            val bits = Blendif.DISPLAY_CHANNEL or ch.displayChannel or if (inOut == 1) Blendif.DISPLAY_OUTPUT else 0
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(if (inOut == 0) "In" else "Out", color = Color.White, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                FilterChip(selected = channelBits == bits, onClick = { onChannelPreview(if (channelBits == bits) 0 else bits) },
                    label = { Text("c") })
                Text("active", color = Color.White, style = MaterialTheme.typography.bodySmall)
                Switch(checked = editor.channelActive(p), onCheckedChange = { editor.change { editor.setChannelActive(p, it) }; onChanged() })
                Text("invert", color = Color.White, style = MaterialTheme.typography.bodySmall)
                Switch(checked = editor.channelInverted(p), onCheckedChange = { editor.change { editor.setChannelInverted(p, it) }; onChanged() })
            }
            if (ch.boostEnabled) {
                ParametricSlider(editor, "boost-${editor.blend.blendCst}-${ch.label}-$inOut", revision,
                    "Boost", editor.boostFactorOf(ch, inOut), Blendif.BOOST_MIN..Blendif.BOOST_MAX,
                    { "%.1f EV".format(it) }, { setBoostFactor(ch, inOut, it) }, onChanged)
            }
            BlendifRampSlider(editor, ch, inOut, revision, onChanged)
        }
    }
    // blend_gui.c's mask refinement sliders (opacity is in the blending box)
    ParametricSlider(editor, "feather", revision, "Feather", editor.blend.featheringRadius, 0f..250f, { "%.0f px".format(it) }, { setFeatheringRadius(it) }, onChanged)
    ParametricSlider(editor, "blur", revision, "Blur", editor.blend.blurRadius, 0f..100f, { "%.0f px".format(it) }, { setBlurRadius(it) }, onChanged)
    ParametricSlider(editor, "contrast", revision, "Contrast", editor.blend.contrast, -1f..1f, { "%.0f %%".format(it * 100) }, { setContrast(it) }, onChanged)
    ParametricSlider(editor, "brightness", revision, "Brightness", editor.blend.brightness, -1f..1f, { "%.0f %%".format(it * 100) }, { setBrightness(it) }, onChanged)
    ParametricSlider(editor, "details", revision, "Details", editor.blend.details, -1f..1f, { "%.0f %%".format(it * 100) }, { setDetails(it) }, onChanged)
    // the combine-masks combo (blend_gui.c shows it in parametric mode)
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Combine", color = Color.White, style = MaterialTheme.typography.bodyMedium)
        var open by remember { mutableStateOf(false) }
        val current = editor.blend.maskCombine and (MaskCombine.INV or MaskCombine.INCL)
        Box {
            OutlinedButton({ open = true }) {
                Text(MaskCombine.MODES.firstOrNull { it.first == current }?.second ?: "exclusive")
                Text(" ▾")
            }
            DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                MaskCombine.MODES.forEach { (mode, label) ->
                    DropdownMenuItem(text = { Text(label) }, onClick = {
                        open = false
                        editor.change { editor.setMaskCombine(mode) }
                        onChanged()
                    })
                }
            }
        }
    }
}

/**
 * One blendif in/out ramp as darktable's gradient slider (dtgtk/gradientslider.c + blend_gui.c's channel
 * gradient tables): a gradient track with 4 draggable triangle markers — 1 and 2 above the track (filled),
 * 0 and 3 below it (open), swapped when the channel is inverted (blend_gui.c's marker styles). Dragging a
 * marker is one undoable change ([MaskEditor.beginChange]/[MaskEditor.commitChange]); the ramp math (marker
 * order clamp, hit test, factor curve) lives in the tested [BlendifRamp]. The slider is excluded from the
 * system back gesture (`systemGestureExclusion`), so on gesture-navigation phones an edge swipe starting
 * on it drags a marker instead of going back; only this row is excluded because Android caps the
 * total excluded area per edge.
 */
@Composable
private fun BlendifRampSlider(editor: MaskEditor, ch: Blendif.Channel, inOut: Int, revision: Int, onChanged: () -> Unit) {
    val p = ch.paramChannel(inOut)
    val key = "${editor.blend.blendCst}-${ch.label}-$inOut"
    val positions = remember(key, revision) { mutableStateOf(BlendifRamp.positions(editor.blend, p)) }
    var active by remember(key, revision) { mutableIntStateOf(-1) }
    val inverted = editor.channelInverted(p)
    Text("${if (inOut == 0) "In" else "Out"} ramp", color = Color.White, style = MaterialTheme.typography.bodyMedium)
    Canvas(
        modifier = Modifier
            .systemGestureExclusion()
            .fillMaxWidth()
            .height(48.dp)
            .pointerInput(key, revision) {
                detectDragGestures(
                    onDragStart = { offset ->
                        val x = (offset.x / size.width).coerceIn(0f, 1f)
                        val m = BlendifRamp.markerAt(positions.value, x, offset.y < size.height * 0.5f, 0.08f)
                        if (m >= 0) {
                            active = m
                            editor.beginChange()
                            val np = BlendifRamp.moveMarker(positions.value, m, x)
                            editor.setBlendifParam(p, m, np[m])
                            positions.value = np
                        }
                    },
                    onDrag = { change, _ ->
                        val m = active
                        if (m >= 0) {
                            change.consume()
                            val x = (change.position.x / size.width).coerceIn(0f, 1f)
                            val np = BlendifRamp.moveMarker(positions.value, m, x)
                            editor.setBlendifParam(p, m, np[m])
                            positions.value = np
                        }
                    },
                    onDragEnd = {
                        if (active >= 0) {
                            active = -1
                            editor.commitChange()
                            onChanged()
                        }
                    },
                )
            },
    ) {
        val w = size.width
        val trackTop = 16.dp.toPx()
        val trackH = 14.dp.toPx()
        val triH = 13.dp.toPx()
        val triHalf = triH * 0.62f
        // the channel's gradient track (blend_gui.c's _gradient_* colorstop tables)
        drawRect(
            brush = Brush.horizontalGradient(*ch.gradient.map { (stop, argb) -> stop to Color(argb) }.toTypedArray()),
            topLeft = Offset(0f, trackTop), size = Size(w, trackH),
        )
        drawRect(Color.White.copy(alpha = 0.35f), topLeft = Offset(0f, trackTop), size = Size(w, trackH), style = Stroke(1.dp.toPx()))
        // the 4 triangle markers: upper filled (1,2), lower open (0,3), swapped when inverted
        val upper = if (inverted) setOf(0, 3) else setOf(1, 2)
        for (i in 0 until BlendifRamp.MARKERS) {
            val cx = positions.value[i] * w
            val path = Path().apply {
                if (i in upper) {
                    moveTo(cx, trackTop)
                    lineTo(cx - triHalf, trackTop - triH)
                    lineTo(cx + triHalf, trackTop - triH)
                } else {
                    moveTo(cx, trackTop + trackH)
                    lineTo(cx - triHalf, trackTop + trackH + triH)
                    lineTo(cx + triHalf, trackTop + trackH + triH)
                }
                close()
            }
            if (i in upper) {
                drawPath(path, color = if (i == active) Color.Yellow else Color.White)
                drawPath(path, color = Color.Black, style = Stroke(1.dp.toPx()))
            } else {
                drawPath(path, color = Color.Black.copy(alpha = 0.55f))
                drawPath(path, color = if (i == active) Color.Yellow else Color.White, style = Stroke(1.5.dp.toPx()))
            }
        }
    }
}

/** One parametric slider: local state while dragging, committed as one undoable change on release. */
@Composable
private fun ParametricSlider(
    editor: MaskEditor, key: String, revision: Int, label: String, value: Float,
    range: ClosedFloatingPointRange<Float>, format: (Float) -> String,
    onCommit: MaskEditor.(Float) -> Unit, onChanged: () -> Unit,
) {
    var v by remember(key, revision) { mutableStateOf(value) }
    Text("$label: ${format(v)}", color = Color.White, style = MaterialTheme.typography.bodyMedium)
    Slider(
        value = v, onValueChange = { v = it },
        onValueChangeFinished = { editor.change { editor.onCommit(v) }; onChanged() },
        valueRange = range,
    )
}

private fun borderOf(p: droidtable.storage.MaskPoint): Float = when (p) {
    is CirclePoint -> p.border
    is EllipsePoint -> p.border
    is PathPoint -> p.borderX
    is BrushPoint -> p.borderX
    else -> 0.02f
}

/** The path/brush tool options the controls set and the canvas uses (Roadmap_mask.md M3b). */
internal data class MaskTools(
    /** The next path corner is sharp (desktop's ctrl+click). */
    val sharpCorners: Boolean = false,
    /** How dragging one Bézier handle moves the other one. */
    val handleMode: MaskCurves.HandleMode = MaskCurves.HandleMode.LINKED,
    val pressure: BrushPressure = BrushPressure.DEFAULT,
    val smoothing: BrushSmoothing = BrushSmoothing.DEFAULT,
    /** Draw the next brush stroke's size as a ring in the canvas center (while its slider moves). */
    val showBrushSize: Boolean = false,
)

/** What one canvas gesture does, decided when the finger goes down. */
private enum class GestureKind { NONE, SOURCE, CREATE, PATH, BRUSH, POINT, SHAPE, PAN }

/** A stylus' pressure; fingers (and mice) paint at full pressure, like desktop without a tablet. */
private fun pressureOf(change: PointerInputChange): Float =
    if (change.type == PointerType.Stylus || change.type == PointerType.Eraser) change.pressure else 1f

/**
 * The preview bitmap with the mask forms drawn on it. One finger creates (with a shape tool), moves, resizes or
 * rotates a shape, or pans when zoomed and no shape is hit; two fingers pinch-zoom and pan; a double tap zooms in
 * at the tap or back to the fit (the same [ViewTransform] as the darkroom preview). With the path tool each tap
 * adds a corner that follows the finger until lifted, a tap on the first corner closes the path; with the brush
 * tool one finger paints a stroke. On a selected path or brush a touch grabs a corner/node, the selected corner's
 * Bézier handles or feather dot, or a path segment; a double tap on a corner/node removes it (asking before the
 * whole form goes) and a double tap on a segment inserts a corner/node. A loupe magnifies the finger's surroundings
 * while a corner, handle, feather dot or the retouch source crosshair moves. When [sourceOfSelected] returns a
 * point (the retouch editor: the selected clone/heal form's source), a drag starting on that crosshair moves it
 * live through [onPlaceSource];
 * [extraDraw] draws on top (its yellow crosshair and connector). Every gesture is one [MaskEditor] undo step.
 */
@Composable
internal fun MaskCanvas(
    editor: MaskEditor, mapping: MaskMapping, bitmap: Bitmap, transform: ViewTransform, onTransform: (ViewTransform) -> Unit,
    overlay: Bitmap?, shapeTool: Int?, onShapeTool: (Int?) -> Unit, revision: Int, onChanged: () -> Unit,
    sourceOfSelected: (() -> Pair<Float, Float>?)? = null, onPlaceSource: ((Float, Float) -> Unit)? = null,
    extraDraw: (DrawScope.(CropViewport) -> Unit)? = null,
    tools: MaskTools = MaskTools(),
    // the zoom like the darkroom's: [fullWidth] is the photo's 1:1 width (1600 % limit, double-tap 100 %), [zoomed]
    // its sharp render of the visible part, [onZoomView] reports the visible request and the percent
    fullWidth: Float = Float.POSITIVE_INFINITY,
    zoomed: EditorZoomed? = null,
    onZoomView: (ZoomDetail.Request?, Float?) -> Unit = { _, _ -> },
) {
    val image = remember(bitmap) { bitmap.asImageBitmap() }
    val zoomedImage = remember(zoomed) { zoomed?.bitmap?.asImageBitmap() }
    val currentFullWidth by rememberUpdatedState(fullWidth)
    val density = LocalDensity.current
    val haptics = LocalHapticFeedback.current
    val insetPx = with(density) { 24.dp.toPx() }
    val touchPx = with(density) { 24.dp.toPx() }
    val linePx = with(density) { 2.dp.toPx() }
    val handlePx = with(density) { 6.dp.toPx() }
    val loupePx = with(density) { 64.dp.toPx() }
    val marginPx = with(density) { 12.dp.toPx() }
    var canvasSize by remember { mutableStateOf(IntSize.Zero) }
    // the size the fit and zoom are computed against: the first layout's size. The controls panel only
    // shrinks the canvas height, and the image must stay exactly as it was, so the reference is kept.
    var refSize by remember(editor) { mutableStateOf<IntSize?>(null) }
    // drag state: what is being dragged and the last module-coordinate point
    var dragHit by remember(editor) { mutableStateOf(MaskEditor.Hit.NONE) }
    var dragStart by remember(editor) { mutableStateOf<Pair<Float, Float>?>(null) }
    var last by remember(editor) { mutableStateOf<Pair<Float, Float>?>(null) }
    var rubber by remember(editor) { mutableStateOf<Pair<Pair<Float, Float>, Pair<Float, Float>>?>(null) }
    var pointDrag by remember(editor) { mutableStateOf<MaskEditor.PointHit?>(null) }
    // the loupe: the finger's canvas position while a corner, handle, feather dot or the retouch source moves
    var loupe by remember(editor) { mutableStateOf<Offset?>(null) }
    // a double tap would remove a path's third-last corner / a stroke's second-last node: ask about the whole form
    var confirmDelete by remember(editor) { mutableStateOf<Int?>(null) }
    // read live in the gesture handlers (the pointerInput keys do not include them)
    val currentTransform by rememberUpdatedState(transform)
    val currentTool by rememberUpdatedState(shapeTool)
    val currentSource by rememberUpdatedState(sourceOfSelected)
    val currentPlaceSource by rememberUpdatedState(onPlaceSource)
    val currentTools by rememberUpdatedState(tools)

    // leaving the path tool drops an unfinished path, like desktop leaving creation mode
    LaunchedEffect(editor, shapeTool) {
        if (shapeTool != MaskType.PATH && editor.draft != null) {
            editor.cancelDraft()
            onChanged()
        }
        if (shapeTool != MaskType.BRUSH) editor.cancelStroke()
    }

    fun viewW() = (refSize ?: canvasSize).width.toFloat()
    fun viewH() = (refSize ?: canvasSize).height.toFloat()
    // the scale-1 fit keeps the inset margin; pan is free against the full canvas, like ViewTransform (the image can be moved off-screen)
    fun fit() = ViewTransform.fit((viewW() - 2 * insetPx).coerceAtLeast(0f), (viewH() - 2 * insetPx).coerceAtLeast(0f), bitmap.width, bitmap.height)
    fun viewport(t: ViewTransform) = CropViewport(viewW(), viewH(), bitmap.width, bitmap.height, insetPx, t.scale, t.offsetX, t.offsetY)
    // the visible part of the photo (the canvas, which a controls panel may have shortened) and the zoom percent
    LaunchedEffect(transform, canvasSize, refSize, bitmap, fullWidth) {
        val v = viewport(transform)
        val request = if (!v.usable) null else ZoomDetail.requestFor(
            floatArrayOf(v.fractionX(0f), v.fractionY(0f), v.fractionX(canvasSize.width.toFloat()), v.fractionY(canvasSize.height.toFloat())),
            v.width / bitmap.width, bitmap.width, fullWidth,
        )
        onZoomView(request, ViewTransform.percent(transform.scale, fullWidth, fit()))
    }

    confirmDelete?.let { id ->
        val brush = editor.forms().firstOrNull { it.formid == id }?.shape == MaskType.BRUSH
        AlertDialog(
            onDismissRequest = { confirmDelete = null },
            title = { Text(if (brush) "Delete this brush stroke?" else "Delete this path?") },
            text = { Text(if (brush) "A brush stroke needs at least 2 nodes." else "A path needs at least 3 corners.") },
            confirmButton = {
                TextButton({
                    editor.change { editor.deleteForm(id) }
                    confirmDelete = null
                    onChanged()
                }) { Text("Delete") }
            },
            dismissButton = { TextButton({ confirmDelete = null }) { Text("Cancel") } },
        )
    }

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
            val slop = viewConfiguration.touchSlop
            val doubleTap = PointDoubleTap(viewConfiguration.doubleTapTimeoutMillis, touchPx * 2f)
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
                var kind = GestureKind.NONE
                // true when the finger already went up while a tap was being told from a drag
                var ended = false
                editor.beginChange()
                try {
                    // the selected clone/heal form's source crosshair wins over the shape underneath it
                    val srcPt = if (tool == null) currentSource?.invoke() else null
                    val draggingSource = srcPt != null && currentPlaceSource != null &&
                        editor.space.distance(srcPt.first, srcPt.second, mx, my) <= tol * 2f
                    val point = if (tool == null && !draggingSource) editor.pointHitAt(mx, my, tol) else null
                    if (point == null) doubleTap.reset()
                    when {
                        draggingSource -> {
                            // move the clone/heal source: updated live on every move, drawn by extraDraw,
                            // with the loupe like a corner or handle drag
                            kind = GestureKind.SOURCE
                            dragStart = mx to my
                            last = mx to my
                            loupe = down.position
                        }
                        tool == MaskType.PATH -> {
                            editor.startDraft()
                            if (editor.draftClosesAt(mx, my, tol * 1.5f)) {
                                // a tap on the first corner closes the path (desktop's creation_closing_form)
                                if (editor.finishDraft() > 0) onShapeTool(null)
                            } else {
                                // a new corner, following the finger until it is lifted
                                editor.addDraftCorner(mx, my, currentTools.sharpCorners)
                                kind = GestureKind.PATH
                                loupe = down.position
                            }
                        }
                        tool == MaskType.BRUSH -> {
                            editor.beginStroke(mx, my, pressureOf(down))
                            kind = GestureKind.BRUSH
                        }
                        tool != null -> {
                            // a new shape: drag from here to the release point
                            kind = GestureKind.CREATE
                            dragStart = mx to my
                            rubber = (mx to my) to (mx to my)
                        }
                        point != null -> {
                            if (point.part == MaskEditor.PointPart.CORNER || point.part == MaskEditor.PointPart.SEGMENT) {
                                // a corner or segment: a tap or a drag; a second tap on the same corner/node removes it,
                                // on the same segment inserts a corner/node there
                                var outcome = "drag"
                                while (true) {
                                    val ev = awaitPointerEvent()
                                    if (ev.changes.count { it.pressed } >= 2) break
                                    val ch = ev.changes.firstOrNull { it.id == down.id } ?: continue
                                    if (!ch.pressed) { outcome = "tap"; break }
                                    if ((ch.position - down.position).getDistance() > slop) break
                                }
                                when (outcome) {
                                    "tap" -> {
                                        if (doubleTap.tap(point, down.uptimeMillis, down.position.x, down.position.y)) {
                                            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                            if (point.part == MaskEditor.PointPart.CORNER) {
                                                if (!editor.deletePoint(point.index)) confirmDelete = editor.selectedId
                                            } else {
                                                editor.insertCorner(point.index, mx, my)
                                            }
                                        } else {
                                            editor.selectPoint(if (point.part == MaskEditor.PointPart.CORNER) point.index else null)
                                        }
                                        ended = true
                                    }
                                    else -> {
                                        doubleTap.reset()
                                        if (point.part == MaskEditor.PointPart.CORNER) editor.selectPoint(point.index)
                                        if (point.part == MaskEditor.PointPart.SEGMENT && editor.segmentDragMovesShape) {
                                            // a brush stroke: the segment is only for the double tap, a drag moves the shape
                                            dragHit = editor.hitAt(mx, my, tol)
                                            dragStart = mx to my
                                            last = mx to my
                                            kind = GestureKind.SHAPE
                                        } else {
                                            kind = GestureKind.POINT
                                        }
                                    }
                                }
                            } else {
                                doubleTap.reset()
                                if (point.part != MaskEditor.PointPart.FEATHER) editor.beginHandleDrag(point.index)
                                kind = GestureKind.POINT
                            }
                            if (kind == GestureKind.POINT) {
                                pointDrag = point
                                last = mx to my
                                if (point.part != MaskEditor.PointPart.SEGMENT) loupe = down.position
                            }
                        }
                        else -> {
                            // select / grab an existing shape: the selected one first, then any other child
                            val hitId = editor.shownChildren.firstOrNull { it.first.formId == editor.selectedId }
                                ?.let { if (editor.hitAt(mx, my, tol) != MaskEditor.Hit.NONE) it.first.formId else null }
                                ?: editor.shownChildren.firstOrNull { (p, _) -> editor.hitAt(mx, my, tol, p.formId) != MaskEditor.Hit.NONE }
                                    ?.first?.formId
                            if (hitId != null) {
                                editor.select(hitId)
                                dragHit = editor.hitAt(mx, my, tol)
                                dragStart = mx to my
                                last = mx to my
                                kind = GestureKind.SHAPE
                            } else {
                                kind = GestureKind.PAN
                            }
                        }
                    }
                    down.consume()
                    onChanged()
                    var pinching = false
                    var lastCentroid = Offset(down.position.x, down.position.y)
                    var lastSpan = 0f
                    var lastPan = Offset(down.position.x, down.position.y)
                    while (!ended) {
                        event = awaitPointerEvent()
                        val downs = event.changes.filter { it.pressed }
                        if (downs.size >= 2 && !pinching) {
                            pinching = true
                            // a pinch cancels only the gesture in progress: the corner being placed, the stroke
                            // being painted, a new shape's rubber band; placed corners stay
                            when (kind) {
                                GestureKind.PATH -> editor.removeLastDraftCorner()
                                GestureKind.BRUSH -> editor.cancelStroke()
                                else -> Unit
                            }
                            kind = GestureKind.NONE
                            rubber = null
                            loupe = null
                        }
                        if (downs.isEmpty()) break
                        if (pinching) {
                            // two fingers: pinch zooms about the centroid, the centroid move pans
                            val c = centroid(downs)
                            val span = span(downs)
                            var t = currentTransform
                            if (lastSpan > 0f && span > 0f) {
                                t = t.zoomedBy(span / lastSpan, c.x, c.y, viewW(), viewH(), fit(), ViewTransform.maxScale(currentFullWidth, fit()))
                            }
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
                        when (kind) {
                            GestureKind.SOURCE -> {
                                currentPlaceSource?.invoke(cx, cy)
                                loupe = change.position
                            }
                            GestureKind.PATH -> {
                                editor.moveDraftCorner(cx, cy)
                                loupe = change.position
                            }
                            GestureKind.BRUSH -> {
                                // every sample the touch screen delivered, not just one per frame
                                for (h in change.historical) {
                                    val (hx, hy) = mapping.toModule(v.fractionX(h.position.x), v.fractionY(h.position.y))
                                    editor.addStrokeSample(hx, hy, pressureOf(change))
                                }
                                editor.addStrokeSample(cx, cy, pressureOf(change))
                            }
                            GestureKind.CREATE -> rubber = dragStart!! to (cx to cy)
                            GestureKind.POINT -> {
                                val h = pointDrag!!
                                val (px, py) = last!!
                                when (h.part) {
                                    MaskEditor.PointPart.CORNER -> editor.moveCorner(h.index, cx, cy)
                                    MaskEditor.PointPart.CTRL1 -> editor.moveHandle(h.index, 1, cx, cy, currentTools.handleMode)
                                    MaskEditor.PointPart.CTRL2 -> editor.moveHandle(h.index, 2, cx, cy, currentTools.handleMode)
                                    MaskEditor.PointPart.FEATHER -> editor.setCornerFeather(h.index, cx, cy)
                                    MaskEditor.PointPart.SEGMENT -> editor.moveSegment(h.index, cx - px, cy - py)
                                }
                                last = cx to cy
                                if (h.part != MaskEditor.PointPart.SEGMENT) loupe = change.position
                            }
                            GestureKind.SHAPE -> {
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
                            }
                            GestureKind.PAN -> {
                                // no shape under the finger: pan — free at any scale, the image can be moved off-screen; double-tap centers it back
                                onTransform(currentTransform.pannedBy(change.position.x - lastPan.x, change.position.y - lastPan.y, viewW(), viewH(), fit()))
                                lastPan = change.position
                            }
                            GestureKind.NONE -> Unit
                        }
                        change.consume()
                        onChanged()
                    }
                    when (kind) {
                        GestureKind.BRUSH -> {
                            val id = editor.finishStroke(currentTools.pressure, currentTools.smoothing)
                            val next = MaskEditor.toolAfterStroke(id)
                            if (next != MaskType.BRUSH) onShapeTool(next)
                        }
                        GestureKind.CREATE -> {
                            val (a, b) = rubber ?: ((mx to my) to (mx to my))
                            // ignore a plain tap: a shape needs a real drag
                            if (hypot(b.first - a.first, b.second - a.second) > 0.005f) {
                                val id = editor.addShapeFromDrag(tool!!, a.first, a.second, b.first, b.second)
                                if (id > 0) onShapeTool(null)
                            }
                        }
                        else -> Unit
                    }
                } finally {
                    editor.commitChange()
                    dragHit = MaskEditor.Hit.NONE
                    dragStart = null
                    last = null
                    rubber = null
                    pointDrag = null
                    loupe = null
                    onChanged()
                }
            }
        }
        .pointerInput(editor, bitmap) {
            // whether a tap at [at] lands on a form (a corner/node/segment or any shown child)
            fun onShape(at: Offset): Boolean? {
                val v = viewport(currentTransform)
                if (!v.usable) return null
                val fx = v.fractionX(at.x)
                val fy = v.fractionY(at.y)
                val (mx, my) = mapping.toModule(fx, fy)
                val tol = mapping.unitTolerance(fx, fy, v.toleranceX(touchPx), v.toleranceY(touchPx))
                return editor.pointHitAt(mx, my, tol) != null ||
                    editor.shownChildren.any { (p, _) -> editor.hitAt(mx, my, tol, p.formId) != MaskEditor.Hit.NONE }
            }
            detectTapGestures(
                onTap = { at ->
                    // a tap outside every form deselects the selected mask (with no shape tool armed,
                    // where taps place corners/strokes instead); taps on a form are consumed by the
                    // drag handler above and never reach here
                    if (currentTool != null) return@detectTapGestures
                    val hit = onShape(at) ?: return@detectTapGestures
                    if (!hit && editor.selectedId != null) {
                        editor.select(null)
                        onChanged()
                    }
                },
                // double tap: zoom in at the tap, or back to the fit when already zoomed — not on a form, where a
                // double tap edits corners/nodes
                onDoubleTap = { at ->
                    if (onShape(at) != false) return@detectTapGestures
                    onTransform(currentTransform.doubleTapped(at.x, at.y, viewW(), viewH(), fit(), ViewTransform.doubleTapScale(currentFullWidth, fit())))
                },
            )
        },
    ) {
        check(revision >= 0)
        val v = viewport(transform)
        if (!v.usable) return@Canvas
        val outline = Color.White
        val selected = Color(0xFF66CCFF)
        // the photo, the mask overlay and every drawn form; [k] is the loupe's magnification (line widths stay)
        fun DrawScope.scene(k: Float) {
            drawImage(image, dstOffset = IntOffset(v.left.toInt(), v.top.toInt()), dstSize = IntSize(v.width.toInt(), v.height.toInt()))
            // the sharp render of the visible part while zoomed in (the overlay stays the preview-sized mask)
            drawEditorZoomed(zoomed, zoomedImage, bitmap, v.left, v.top, v.width, v.height)
            // the "show mask" overlay: yellow with the mask as alpha over the photo (the channel view is an
            // opaque false-color image), following the zoom
            overlay?.let { ov ->
                drawImage(ov.asImageBitmap(), dstOffset = IntOffset(v.left.toInt(), v.top.toInt()), dstSize = IntSize(v.width.toInt(), v.height.toInt()))
            }
            // every child form of the instance's group, in module coordinates mapped back to preview px
            for ((point, form) in editor.shownChildren) {
                if (form == null) continue
                val isSel = form.formid == editor.selectedId
                drawForm(
                    form, mapping, editor.space, v, if (isSel) selected else outline, linePx / k, handlePx / k, isSel,
                    !editor.singleLine, if (isSel) editor.selectedPoint else null,
                )
            }
            // the path being drawn: its corners, the curve closing back to the first corner (the closing target)
            val draft = if (shapeTool == MaskType.PATH) editor.draft else null
            if (draft != null) {
                editor.draftForm()?.let { drawForm(it, mapping, editor.space, v, selected, linePx / k, handlePx / k, true) }
                if (draft.size == 1) drawCircle(selected, handlePx / k, toPx(draft[0].cornerX to draft[0].cornerY, mapping, v))
                if (draft.size >= 3) {
                    drawCircle(Color(0xFFFFB300), handlePx * 1.8f / k, toPx(draft[0].cornerX to draft[0].cornerY, mapping, v), style = Stroke(linePx / k))
                }
            }
            // the brush stroke being painted: a translucent ribbon of the brush's width
            val stroke = editor.stroke
            if (stroke.isNotEmpty()) {
                val s0 = stroke[0]
                val p0 = toPx(s0.x to s0.y, mapping, v)
                val r = (toPx(editor.space.offset(s0.x, s0.y, s0.border, 0f), mapping, v) - p0).getDistance()
                val color = selected.copy(alpha = 0.4f)
                if (stroke.size == 1) {
                    drawCircle(color, r, p0)
                } else {
                    val path = Path()
                    stroke.forEachIndexed { i, s ->
                        val o = toPx(s.x to s.y, mapping, v)
                        if (i == 0) path.moveTo(o.x, o.y) else path.lineTo(o.x, o.y)
                    }
                    drawPath(path, color, style = Stroke(2 * r, cap = StrokeCap.Round, join = StrokeJoin.Round))
                }
            }
            // the rubber band of a new shape
            rubber?.let { (a, b) ->
                drawLine(selected, toPx(a, mapping, v), toPx(b, mapping, v), strokeWidth = linePx / k)
            }
            // retouch: the selected form's source crosshair and its connector to the form center
            extraDraw?.invoke(this, v)
        }
        scene(1f)
        // the next stroke's brush size, while its slider moves
        if (tools.showBrushSize) {
            val c = Offset(v.left + v.width / 2f, v.top + v.height / 2f)
            val (cx, cy) = mapping.toModule(0.5f, 0.5f)
            val r = (toPx(editor.space.offset(cx, cy, editor.brushSize, 0f), mapping, v) - c).getDistance()
            drawCircle(Color.White, r, c, style = Stroke(linePx))
            drawCircle(Color.Black, r + linePx, c, style = Stroke(linePx / 2f))
        }
        // the loupe: 3x around the finger, in the top corner away from it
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
            val arm = handlePx * 1.5f
            drawLine(Color(0xFFFFB300), center - Offset(arm, 0f), center + Offset(arm, 0f), strokeWidth = linePx / 2f)
            drawLine(Color(0xFFFFB300), center - Offset(0f, arm), center + Offset(0f, arm), strokeWidth = linePx / 2f)
        }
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
    withHandles: Boolean, curvatureHandle: Boolean = true, selectedPoint: Int? = null, withFeather: Boolean = true,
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
    for (line in if (withFeather) MaskOutlines.border(form, space) else emptyList()) {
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
                // the ramp edges are the dashed border lines above (dragged to change the compression); the
                // curvature handle: a filled dot on the bent line at half a diagonal along it
                if (curvatureHandle) {
                    drawCircle(color, handlePx * 0.8f, toPx(MaskOutlines.gradientCurvatureHandle(p, space), mapping, v), style = Fill)
                }
            }
        }
        is PathPoint, is BrushPoint -> if (withHandles) {
            form.points.forEachIndexed { i, pt ->
                val o = when (pt) {
                    is PathPoint -> toPx(pt.cornerX to pt.cornerY, mapping, v)
                    is BrushPoint -> toPx(pt.cornerX to pt.cornerY, mapping, v)
                    else -> return@forEachIndexed
                }
                val style = if (i == selectedPoint) Fill else Stroke(linePx)
                if (pt is PathPoint && isSharpCorner(pt)) {
                    // desktop draws sharp corners as squares, smooth ones as circles
                    drawRect(color, Offset(o.x - handlePx, o.y - handlePx), androidx.compose.ui.geometry.Size(2 * handlePx, 2 * handlePx), style = style)
                } else drawCircle(color, handlePx, o, style = style)
            }
            val sel = selectedPoint
            val path = form.points.filterIsInstance<PathPoint>()
            if (sel != null && sel in path.indices) {
                val p = path[sel]
                val c = toPx(p.cornerX to p.cornerY, mapping, v)
                if (!isSharpCorner(p)) {
                    // the Bézier handles of the selected corner
                    for (h in listOf(p.ctrl1X to p.ctrl1Y, p.ctrl2X to p.ctrl2Y)) {
                        val o = toPx(h, mapping, v)
                        drawLine(color, c, o, strokeWidth = linePx * 0.75f)
                        drawCircle(color, handlePx * 0.8f, o, style = Fill)
                    }
                }
                // its feather dot on the dashed outline
                MaskOutlines.cornerFeather(path, sel, space)?.let { f ->
                    val o = toPx(f, mapping, v)
                    drawLine(color, c, o, strokeWidth = linePx * 0.5f, pathEffect = PathEffect.dashPathEffect(floatArrayOf(linePx * 2f, linePx * 2f)))
                    drawCircle(Color(0xFFFFB300), handlePx * 0.8f, o, style = Fill)
                }
            }
        }
        else -> Unit
    }
}

/** A sharp path corner: both controls on the corner ([MaskEditor.isSharp]). */
internal fun isSharpCorner(p: PathPoint): Boolean =
    kotlin.math.abs(p.ctrl1X - p.cornerX) < 1e-7f && kotlin.math.abs(p.ctrl1Y - p.cornerY) < 1e-7f &&
        kotlin.math.abs(p.ctrl2X - p.cornerX) < 1e-7f && kotlin.math.abs(p.ctrl2Y - p.cornerY) < 1e-7f
