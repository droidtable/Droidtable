// SPDX-License-Identifier: GPL-3.0-or-later
package droidtable.ui

import android.graphics.Bitmap
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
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
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import droidtable.R
import droidtable.storage.BrushPoint
import droidtable.storage.CirclePoint
import droidtable.storage.EllipsePoint
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.IntSize
import androidx.compose.foundation.Canvas
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.drag
import androidx.compose.ui.geometry.Size
import androidx.compose.foundation.layout.height
import androidx.compose.ui.graphics.Brush
import droidtable.storage.GradientPoint
import droidtable.storage.MaskType
import droidtable.storage.ModuleLayouts
import droidtable.storage.PathPoint

/*
 * The full-screen retouch editor. It reuses the mask editor's canvas (MaskCanvas), coordinate mapping and shape
 * tools: a drawn shape is the retouch target. A clone/heal form's source point (MaskForm.source) is placed
 * automatically at desktop's initial_source_pos offset when the form is drawn or switched to clone/heal
 * (RetouchEditor.ensureSource), shown as a yellow crosshair with a connector to the form's center, and moved by
 * dragging the crosshair directly (with the loupe, like the mask editor's point drags) — there is no source-mode
 * button. The menu bar's preview toggle (the mask
 * preview's icon, like "Edit graduated density") shows the photo rendered with the retouch effect as drawn,
 * re-rendered after each change (debounced); nothing is applied until the check button. The per-form
 * algorithm/scale/blur/fill live
 * in the module params' rt_forms array, edited through RetouchEditor. Compose UI cannot run as a JVM test, so
 * the logic sits in RetouchEditor/MaskEditor (JVM-tested); what remains here is drawing and wiring, checked on
 * the phone.
 */

private val RT_ALGO_LABELS = listOf("clone", "heal", "blur", "fill") // values 1..4

/** The full-screen retouch editor: X cancels, the check button accepts through the edit session. */
@Composable
fun RetouchEditorScreen(model: DarkroomViewModel) {
    val editing = model.retouchEditing ?: return
    val editor = editing.editor
    var revision by remember(editor) { mutableIntStateOf(0) }
    var shapeTool by remember(editor) { mutableStateOf<Int?>(null) }
    // the path/brush options shared with the mask editor (Roadmap_mask.md M3b)
    var tools by remember(editor) { mutableStateOf(MaskTools()) }
    var transform by remember(editor) { mutableStateOf(ViewTransform()) }
    var canvasSize by remember { mutableStateOf(IntSize.Zero) }
    // the preview toggle: while on, the photo is re-rendered with the retouch effect as drawn now (debounced)
    var showPreview by remember(editor) { mutableStateOf(false) }
    // desktop's "display wavelet scale": the photo shows the current scale (engine render, protocol 20); auto levels on
    // the first display of a detail scale with default levels, or on the auto levels button
    var displayScale by remember(editor) { mutableStateOf(false) }
    var autoRequest by remember(editor) { mutableStateOf(false) }
    var levelsTick by remember(editor) { mutableIntStateOf(0) }
    LaunchedEffect(editor, showPreview, displayScale, autoRequest, revision) {
        if (showPreview || displayScale) delay(400) // debounce drags: the effect restarts on every revision change
        val auto = displayScale && (autoRequest || editor.takeFirstDisplayAutoLevels())
        model.refreshRetouchPreview(showPreview || displayScale, if (!displayScale) 0 else if (auto) 2 else 1)
        if (auto) {
            autoRequest = false
            levelsTick++
        }
    }
    BackHandler { model.cancelRetouchEditor() }
    val mode = LayoutMode.forWidth(LocalConfiguration.current.screenWidthDp)
    val landscape = mode != LayoutMode.COMPACT ||
        LocalConfiguration.current.screenWidthDp > LocalConfiguration.current.screenHeightDp
    // every change also places the default source on clone/heal forms that have none yet (drawn or switched)
    fun changed() {
        editor.forms().forEach { editor.ensureSource(it.formid) }
        revision++
    }
    // a clone/heal form loaded without a source (0, 0) gets one as soon as the editor opens
    LaunchedEffect(editor) { changed() }
    // the source crosshair of the selected clone/heal form: connector from the form's center to the source point
    val extraDraw: DrawScope.(CropViewport) -> Unit = { v ->
        // the crop frame over the whole image, like desktop's crop gui_post_expose while another module has the
        // focus ("external": a thin light outline at 60 %, no dimming)
        editing.frame?.let { frame ->
            val outline = Path().apply {
                frame.points.forEachIndexed { i, (fx, fy) ->
                    if (i == 0) moveTo(v.pixelX(fx), v.pixelY(fy)) else lineTo(v.pixelX(fx), v.pixelY(fy))
                }
                close()
            }
            drawPath(outline, Color.White.copy(alpha = 0.6f), style = Stroke(1.5.dp.toPx()))
        }
        val sel = editor.mask.selectedId
        // the source copies: each clone/heal shape's outline shifted onto its source, the area it copies from
        // (the selected one solid, the others dimmed)
        editor.mask.shownChildren.forEach { (point, _) ->
            val copy = editor.sourceForm(point.formId) ?: return@forEach
            val alpha = if (point.formId == sel) 0.9f else 0.45f
            drawForm(copy, editing.mapping, editor.mask.space, v, Color(0xFFFFB300).copy(alpha = alpha), 1.5.dp.toPx(), 0f,
                withHandles = false, withFeather = false)
        }
        val form = sel?.let { id -> editor.mask.forms().firstOrNull { it.formid == id } }
        val center = form?.let { editor.anchorOf(it.formid) }
        if (form != null && center != null && usesSource(editor.formAlgorithm(form.formid))) {
            val src = form.source
            val sp = toPx(src[0] to src[1], editing.mapping, v)
            val cp = toPx(center, editing.mapping, v)
            val color = Color(0xFFFFB300)
            drawLine(color, cp, sp, strokeWidth = 2f)
            // the arrow head at the target: the copy goes from the source to the shape
            MaskOutlines.arrowHead(sp.x, sp.y, cp.x, cp.y, 14.dp.toPx())?.let { (a, b) ->
                drawLine(color, cp, Offset(a.first, a.second), strokeWidth = 2f)
                drawLine(color, cp, Offset(b.first, b.second), strokeWidth = 2f)
            }
            drawCircle(color, 8f, sp, style = Stroke(2f))
            drawLine(color, sp + Offset(-12f, 0f), sp + Offset(12f, 0f), strokeWidth = 2f)
            drawLine(color, sp + Offset(0f, -12f), sp + Offset(0f, 12f), strokeWidth = 2f)
        }
    }
    val canvas: @Composable (Modifier) -> Unit = { modifier ->
        // clipped: a zoomed photo must not paint over the menu bar or the controls
        Box(modifier.clipToBounds().onSizeChanged { canvasSize = it }, contentAlignment = Alignment.Center) {
            val shown = model.retouchPreview ?: editing.bitmap
            MaskCanvas(
                editor.mask, editing.mapping, shown, transform, { transform = it }, null,
                shapeTool, { shapeTool = it }, revision, { changed() },
                sourceOfSelected = {
                    val form = editor.mask.selectedId?.let { id -> editor.mask.forms().firstOrNull { it.formid == id } }
                    if (form != null && usesSource(editor.formAlgorithm(form.formid))) form.source[0] to form.source[1]
                    else null
                },
                onPlaceSource = { x, y ->
                    editor.mask.selectedId?.let { editor.setSource(it, x, y) }
                },
                extraDraw = extraDraw,
                tools = tools.copy(pressure = model.brushPressure, smoothing = model.brushSmoothing),
                // the wavelet scale display keeps the photo's 1:1 width
                fullWidth = (model.editorFullWidth(shown) ?: model.editorFullWidth(editing.bitmap)) ?: Float.POSITIVE_INFINITY,
                zoomed = model.editorZoomed, onZoomView = { r, p -> model.editorZoomView(shown, r, p) },
                // like the other shapes, a finished stroke switches to editing it (size, source, algorithm)
                continuousBrush = false,
            )
            EditorZoomDisposal(model)
        }
    }
    // the shown photo's pixels per full-resolution pixel: dwt.c's preview_scale for the "visible at this zoom" marks
    val shownBitmap = model.retouchPreview ?: editing.bitmap
    val previewScale = run {
        val space = editor.mask.space
        val fit = ViewTransform.fit(canvasSize.width.toFloat(), canvasSize.height.toFloat(), shownBitmap.width, shownBitmap.height)
        if (space.width > 1f && fit.width > 0f) transform.scale * fit.width / space.width else 1f
    }
    val controls: @Composable (Modifier) -> Unit = { modifier ->
        RetouchControls(
            editor, shapeTool, { shapeTool = it }, revision, { changed() }, modifier, tools, { tools = it }, previewScale,
            ScaleDisplay(displayScale, { displayScale = it }, { editor.autoLevelsDone = true; autoRequest = true }, levelsTick),
        )
    }
    if (landscape) {
        Row(Modifier.fillMaxSize().background(Color.Black)) {
            canvas(Modifier.weight(1f).fillMaxHeight())
            controls(Modifier.width(LayoutMode.controlColumnWidthDp(mode).dp).fillMaxHeight())
            VerticalDivider()
            RetouchSideMenuBar(model, showPreview, { showPreview = it }, transform) { transform = it }
        }
    } else {
        // portrait: the controls take at most half of the screen height (they scroll internally), so the other half
        // always stays free for the image; the canvas takes the rest via weight(1f)
        val maxControls = LayoutMode.portraitControlsMaxDp(LocalConfiguration.current.screenHeightDp).dp
        Column(Modifier.fillMaxSize().background(Color.Black)) {
            RetouchMenuBar(model, showPreview, { showPreview = it }, transform) { transform = it }
            canvas(Modifier.weight(1f).fillMaxWidth())
            controls(Modifier.fillMaxWidth().heightIn(max = maxControls))
        }
    }
}

/** The preview toggle: the mask preview's icon, highlighted while on, a small spinner while it renders. */
@Composable
private fun PreviewToggle(model: DarkroomViewModel, on: Boolean, onToggle: (Boolean) -> Unit) {
    IconButton(
        onClick = { onToggle(!on) },
        colors = if (on) IconButtonDefaults.iconButtonColors(
            containerColor = MaterialTheme.colorScheme.primaryContainer,
            contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
        ) else IconButtonDefaults.iconButtonColors(),
    ) {
        if (on && model.retouchPreviewing) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
        else Icon(painterResource(R.drawable.ic_mask_show), if (on) "Hide the preview" else "Show the preview", Modifier.size(20.dp))
    }
}

/** Portrait menu bar: X cancels, the title, the preview toggle, zoom reset and the check button accepts. */
@Composable
private fun RetouchMenuBar(
    model: DarkroomViewModel, showPreview: Boolean, onShowPreview: (Boolean) -> Unit,
    transform: ViewTransform, onResetTransform: (ViewTransform) -> Unit,
) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        IconButton(model::cancelRetouchEditor) { Text("\u2715", color = Color.White, fontSize = 22.sp) }
        Text("Retouch", Modifier.weight(1f), color = Color.White, style = MaterialTheme.typography.titleMedium)
        PreviewToggle(model, showPreview, onShowPreview)
        if (transform.zoomed) {
            Text(PreviewStatus.zoomLabel(transform.scale, model.editorZoomPercent), color = Color.White, style = MaterialTheme.typography.labelMedium)
            IconButton({ onResetTransform(ViewTransform()) }) { Text("Fit", color = Color.White, fontSize = 14.sp) }
        }
        IconButton(model::acceptRetouchEditor) { Text("\u2713", color = Color.White, fontSize = 24.sp) }
    }
}

/** Right-side bar of the retouch editor in landscape, like the darkroom's side menu bar. */
@Composable
private fun RetouchSideMenuBar(
    model: DarkroomViewModel, showPreview: Boolean, onShowPreview: (Boolean) -> Unit,
    transform: ViewTransform, onResetTransform: (ViewTransform) -> Unit,
) {
    Column(
        Modifier.width(LayoutMode.MENU_BAR_DP.dp).fillMaxHeight().background(Color.Black).padding(vertical = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        IconButton(model::acceptRetouchEditor) { Text("\u2713", color = Color.White, fontSize = 24.sp) }
        IconButton(model::cancelRetouchEditor) { Text("\u2715", color = Color.White, fontSize = 22.sp) }
        PreviewToggle(model, showPreview, onShowPreview)
        Spacer(Modifier.weight(1f))
        if (transform.zoomed) {
            IconButton({ onResetTransform(ViewTransform()) }) { Text("Fit", color = Color.White, fontSize = 14.sp) }
        }
    }
}

/**
 * The retouch editor's controls: the shape tools (the target — the clone/heal source is placed automatically and
 * moved by dragging its yellow crosshair), the form list, and the selected form's mask controls (feather,
 * opacity, combine, invert, duplicate, delete — all on the wrapped [MaskEditor]) plus its retouch settings:
 * algorithm, wavelet scale, and the blur/fill parameters of its algorithm.
 */
@Composable
private fun RetouchControls(
    editor: RetouchEditor, shapeTool: Int?, onShapeTool: (Int?) -> Unit,
    revision: Int, onChanged: () -> Unit,
    modifier: Modifier = Modifier,
    tools: MaskTools = MaskTools(), onTools: (MaskTools) -> Unit = {},
    previewScale: Float = 1f,
    scaleDisplay: ScaleDisplay = ScaleDisplay(),
) {
    val scroll = rememberScrollState()
    val mask = editor.mask
    Column(
        modifier.background(Color.Black.copy(alpha = 0.55f)).verticalScroll(scroll).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        check(revision >= 0)
        WaveletDecompose(editor, previewScale, revision, onChanged, scaleDisplay)
        HorizontalDivider()
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            SHAPE_BUTTONS.forEach { (shape, icon, label) ->
                FilterChip(
                    selected = shapeTool == shape,
                    onClick = { onShapeTool(if (shapeTool == shape) null else shape) },
                    label = { Icon(painterResource(icon), label, Modifier.size(20.dp)) },
                )
            }
        }
        Text(
            "Pick a shape tool and drag on the photo to draw a retouch target. Drag the yellow crosshair to move its source.",
            color = Color.White, style = MaterialTheme.typography.labelMedium,
        )
        PathBrushToolBar(mask, shapeTool, onShapeTool, tools, onTools, revision, onChanged)
        // only the current scale's forms, like desktop (the others are kept, shown on their scale)
        val children = mask.shownChildren
        if (children.isNotEmpty()) {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                children.forEach { (point, form) ->
                    FilterChip(
                        selected = mask.selectedId == point.formId,
                        onClick = { mask.select(point.formId); onChanged() },
                        label = { Text(form?.name ?: "#${point.formId}") },
                    )
                }
            }
        }
        val sel = mask.selectedId?.let { id -> children.firstOrNull { it.first.formId == id } }
        if (sel != null) {
            val (point, form) = sel
            HorizontalDivider()
            if (form != null && form.shape != MaskType.GROUP) {
                val first = form.points.firstOrNull()
                if (first !is GradientPoint) {
                    var feather by remember(form.formid) { mutableStateOf(borderOf(first)) }
                    Text("Feather: %.3f".format(feather), color = Color.White, style = MaterialTheme.typography.bodyMedium)
                    Slider(
                        value = feather, onValueChange = { feather = it },
                        onValueChangeFinished = { mask.setBorder(form.formid, feather); onChanged() },
                        valueRange = 0f..0.5f,
                    )
                }
            }
            // the form's retouch settings (rt_forms entry): algorithm and wavelet scale always, blur/fill per algo
            val rt = editor.retouchFormOf(point.formId)
            val algo = rt?.algorithm ?: editor.algorithm()
            RetouchDropdown(
                "Algorithm", RT_ALGO_LABELS[(algo - 1).coerceIn(0, 3)],
                RT_ALGO_LABELS.mapIndexed { i, l -> i + 1 to l },
            ) { editor.setFormAlgorithm(point.formId, it); onChanged() }
            // move the shape to another scale; it then shows on that scale only
            val scales = (0..editor.numScales() + 1).map { it to RetouchScales.scaleName(it, editor.numScales()) }
            RetouchDropdown(
                "Wavelet scale", RetouchScales.scaleName(editor.formScale(point.formId), editor.numScales()),
                scales,
            ) {
                editor.setFormScale(point.formId, it)
                if (!editor.isShown(point.formId)) mask.select(null)
                onChanged()
            }
            if (algo == ModuleLayouts.RT_ALGORITHM_BLUR) {
                RetouchDropdown(
                    "Blur type", if (rt?.blurType == 1) "bilateral" else "gaussian",
                    listOf(0 to "gaussian", 1 to "bilateral"),
                ) { t -> editor.setFormBlur(point.formId, t, rt?.blurRadius ?: 10f); onChanged() }
                var radius by remember(point.formId) { mutableStateOf(rt?.blurRadius ?: 10f) }
                Text("Blur radius: %.1f px".format(radius), color = Color.White, style = MaterialTheme.typography.bodyMedium)
                Slider(
                    value = radius, onValueChange = { radius = it },
                    onValueChangeFinished = { editor.setFormBlur(point.formId, rt?.blurType ?: 0, radius); onChanged() },
                    valueRange = 0.1f..200f,
                )
            }
            if (algo == ModuleLayouts.RT_ALGORITHM_FILL) {
                RetouchDropdown(
                    "Fill mode", if (rt?.fillMode == 1) "color" else "erase",
                    listOf(0 to "erase", 1 to "color"),
                ) { m -> editor.setFormFill(point.formId, m, rt?.fillColor ?: floatArrayOf(0f, 0f, 0f), rt?.fillBrightness ?: 0f); onChanged() }
                listOf("Red", "Green", "Blue").forEachIndexed { i, name ->
                    var c by remember(point.formId) { mutableStateOf((rt?.fillColor ?: floatArrayOf(0f, 0f, 0f))[i]) }
                    Text("Fill $name: %.2f".format(c), color = Color.White, style = MaterialTheme.typography.bodyMedium)
                    Slider(
                        value = c, onValueChange = { c = it },
                        onValueChangeFinished = {
                            val col = (rt?.fillColor ?: floatArrayOf(0f, 0f, 0f)).copyOf().also { it[i] = c }
                            editor.setFormFill(point.formId, rt?.fillMode ?: 0, col, rt?.fillBrightness ?: 0f)
                            onChanged()
                        },
                        valueRange = 0f..1f,
                    )
                }
                var bright by remember(point.formId) { mutableStateOf(rt?.fillBrightness ?: 0f) }
                Text("Brightness: %.0f %%".format(bright * 100), color = Color.White, style = MaterialTheme.typography.bodyMedium)
                Slider(
                    value = bright, onValueChange = { bright = it },
                    onValueChangeFinished = {
                        editor.setFormFill(point.formId, rt?.fillMode ?: 0, rt?.fillColor ?: floatArrayOf(0f, 0f, 0f), bright)
                        onChanged()
                    },
                    valueRange = -1f..1f,
                )
            }
            var opacity by remember(point.formId) { mutableStateOf(point.opacity) }
            Text("Opacity: %.0f %%".format(opacity * 100), color = Color.White, style = MaterialTheme.typography.bodyMedium)
            Slider(
                value = opacity, onValueChange = { opacity = it },
                onValueChangeFinished = { mask.setChildOpacity(point.formId, opacity); onChanged() },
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
                                mask.setChildState(point.formId, state)
                                onChanged()
                            })
                        }
                    }
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Invert mask", color = Color.White, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                Switch(checked = mask.blend.maskCombine and 0x01 != 0, onCheckedChange = { mask.setInvert(it); onChanged() })
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilledTonalButton({ mask.duplicateForm(point.formId); onChanged() }) { Text("Duplicate") }
                FilledTonalButton({ mask.deleteForm(point.formId); onChanged() }) { Text("Delete") }
            }
            if (shapeTool == null) SelectedCurveControls(mask, tools, onTools, revision, onChanged)
        }
    }
}

/** A labeled dropdown row for a per-form retouch setting (not a module field, so drawn by hand). */
@Composable
private fun RetouchDropdown(label: String, current: String, options: List<Pair<Int, String>>, onPick: (Int) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(label, color = Color.White, style = MaterialTheme.typography.bodyMedium)
        var open by remember { mutableStateOf(false) }
        Box {
            OutlinedButton({ open = true }) {
                Text(current)
                Text(" \u25BE")
            }
            DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                options.forEach { (v, l) ->
                    DropdownMenuItem(text = { Text(l) }, onClick = { open = false; onPick(v) })
                }
            }
        }
    }
}

/** True when the algorithm uses the clone/heal source point (blur and fill ignore it). */
private fun usesSource(algorithm: Int): Boolean =
    algorithm == ModuleLayouts.RT_ALGORITHM_CLONE || algorithm == ModuleLayouts.RT_ALGORITHM_HEAL

private fun borderOf(p: droidtable.storage.MaskPoint?): Float = when (p) {
    is CirclePoint -> p.border
    is EllipsePoint -> p.border
    is PathPoint -> p.borderX
    is BrushPoint -> p.borderX
    else -> 0.02f
}

/**
 * desktop's "wavelet decompose" section (retouch.c): the decompose bar — 17 boxes for the original, the detail scales
 * and the residual; drag the top band to set where merging starts, the bottom band for the number of scales, tap a box
 * for the current scale (whose shapes are shown and edited); a top line marks the scales visible at the current zoom,
 * an orange bottom line the scales that carry shapes — its labels, desktop's size limit and the cut/paste buttons. The
 * rules are in [RetouchScales] and [RetouchEditor] (JVM-tested); this is drawing and wiring, checked on the phone.
 */
/** The "display wavelet scale" toggle's state and the auto levels button, owned by the editor screen. */
internal class ScaleDisplay(
    val on: Boolean = false,
    val onToggle: (Boolean) -> Unit = {},
    val onAutoLevels: () -> Unit = {},
    /** Bumped when the engine's auto levels were stored, so the levels slider redraws. */
    val levelsTick: Int = 0,
)

@Composable
private fun WaveletDecompose(
    editor: RetouchEditor, previewScale: Float, revision: Int, onChanged: () -> Unit, display: ScaleDisplay = ScaleDisplay(),
) {
    check(revision >= 0)
    val num = editor.numScales()
    val merge = editor.mergeFrom()
    val curr = editor.currScale()
    val withShapes = editor.scalesWithShapes()
    val space = editor.mask.space
    val firstVisible = RetouchScales.firstScaleVisible(num, previewScale)
    Text("wavelet decompose", color = Color.White, style = MaterialTheme.typography.titleSmall)
    val density = LocalDensity.current
    val lw = with(density) { 1.dp.toPx() }
    Canvas(
        Modifier.fillMaxWidth().height(48.dp).pointerInput(editor) {
            awaitEachGesture {
                val down = awaitFirstDown()
                val w = size.width.toFloat()
                val h = size.height.toFloat()
                fun apply(t: RetouchScales.Target) = when (t) {
                    is RetouchScales.Target.MergeFrom -> editor.setMergeFrom(t.scale)
                    is RetouchScales.Target.NumScales -> editor.setNumScales(t.scale)
                    is RetouchScales.Target.Scale -> editor.setCurrScale(t.scale)
                }
                // the band is chosen on touch down; a drag follows along it (desktop drags the slider arrows)
                val first = RetouchScales.target(down.position.x, down.position.y, w, h, lw)
                apply(first)
                onChanged()
                down.consume()
                drag(down.id) { change ->
                    change.consume()
                    val y = when (first) {
                        is RetouchScales.Target.MergeFrom -> 0f
                        is RetouchScales.Target.NumScales -> h
                        is RetouchScales.Target.Scale -> h / 2
                    }
                    val t = RetouchScales.target(change.position.x, y, w, h, lw)
                    if (t != first || t is RetouchScales.Target.Scale) { apply(t); onChanged() }
                }
            }
        },
    ) {
        val inset = Math.round(RetouchScales.INSET * size.height).toFloat()
        val sh = 3f * lw + inset
        val boxW = (size.width - 2f * inset) / RetouchScales.BOXES
        val boxH = size.height - 2f * sh
        drawRect(Color(0.15f, 0.15f, 0.15f))
        for (i in 0 until RetouchScales.BOXES) {
            val g = RetouchScales.box(i, num, merge).grey
            drawRect(Color(g, g, g), Offset(boxW * i + inset, sh), Size(boxW, boxH))
            if (RetouchScales.visibleAtZoom(i, num, firstVisible)) {
                drawRect(Color(0.5f, 0.5f, 0.5f), Offset(boxW * i + inset, lw), Size(boxW, 2f * lw))
            }
            if (i in withShapes) {
                drawRect(Color(0.75f, 0.5f, 0f), Offset(boxW * i + inset + lw / 2, size.height - sh), Size(boxW - lw, 2f * lw))
            }
            drawRect(Color(0.066f, 0.066f, 0.066f), Offset(boxW * i + inset, sh), Size(boxW, boxH), style = Stroke(lw))
        }
        val dot = RetouchScales.dotGrey(curr, num, merge)
        drawCircle(Color(dot, dot, dot), 0.5f * inset, Offset(boxW * (0.5f + curr) + inset, 0.5f * boxH + sh))
        fun triangle(cx: Float, tipY: Float, baseY: Float) {
            val p = Path().apply {
                moveTo(cx, tipY); lineTo(cx - inset, baseY); lineTo(cx + inset, baseY); close()
            }
            drawPath(p, Color(0.67f, 0.67f, 0.67f))
        }
        // bottom arrow: the number of scales; top arrow: merge from
        triangle(boxW * (0.5f + num) + inset, size.height - sh, size.height)
        triangle(boxW * (0.5f + merge) + inset, sh, 0f)
    }
    Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        Text("scales: $num", color = Color.White, style = MaterialTheme.typography.bodyMedium)
        Text("current: $curr", color = Color.White, style = MaterialTheme.typography.bodyMedium)
        Text("merge from: $merge", color = Color.White, style = MaterialTheme.typography.bodyMedium)
    }
    // desktop's "max scale is %i for this image size" (dwt_get_max_scale at the current zoom)
    if (space.width > 1f && space.height > 1f) {
        val max = RetouchScales.maxScale(space.width.toInt(), space.height.toInt(), previewScale.coerceAtMost(1f))
        if (num > max) Text("max scale is $max for this image size", color = Color(0xFFFFB300), style = MaterialTheme.typography.labelMedium)
    }
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        val cutting = editor.cutScale >= 0
        FilterChip(
            selected = cutting, onClick = { editor.cut(); onChanged() }, enabled = cutting || curr in withShapes,
            label = { Text("Cut shapes") },
        )
        OutlinedButton({ editor.paste(); onChanged() }, enabled = cutting && editor.cutScale != curr) {
            Text("Paste to current")
        }
    }
    // desktop's "display wavelet scale" button and, while on, its "preview single scale" section
    FilterChip(
        selected = display.on, onClick = { display.onToggle(!display.on) },
        label = { Text("Display wavelet scale") },
    )
    if (display.on) {
        Text("preview single scale", color = Color.White, style = MaterialTheme.typography.titleSmall)
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            PreviewLevelsSlider(editor, revision, display.levelsTick, onChanged, Modifier.weight(1f))
            OutlinedButton(display.onAutoLevels) { Text("Auto levels") }
        }
    }
}

/**
 * desktop's levels gradient slider (retouch.c gui_init: black to neutral gray, three markers — black, gray, white —
 * with proportional markers and a 0.05 spacing, RetouchScales.moveMarker); the levels are stored on release.
 */
@Composable
private fun PreviewLevelsSlider(editor: RetouchEditor, revision: Int, levelsTick: Int, onChanged: () -> Unit, modifier: Modifier) {
    check(revision >= 0)
    var positions by remember(editor, levelsTick, revision) {
        mutableStateOf(editor.previewLevels().map { RetouchScales.levelPosition(it) }.toDoubleArray())
    }
    val density = LocalDensity.current
    val markerPx = with(density) { 9.dp.toPx() }
    Canvas(
        modifier.height(36.dp).pointerInput(editor) {
            awaitEachGesture {
                val down = awaitFirstDown()
                val w = size.width.toFloat() - 2 * markerPx
                fun pos(x: Float) = ((x - markerPx) / w).toDouble()
                val start = positions
                val k = start.indices.minByOrNull { kotlin.math.abs(start[it] - pos(down.position.x)) } ?: return@awaitEachGesture
                down.consume()
                drag(down.id) { change ->
                    change.consume()
                    positions = RetouchScales.moveMarker(positions, k, pos(change.position.x))
                }
                editor.setPreviewLevels(positions.map { RetouchScales.positionLevel(it) }.toFloatArray())
                onChanged()
            }
        },
    ) {
        val w = size.width - 2 * markerPx
        val barTop = size.height * 0.15f
        val barH = size.height * 0.4f
        drawRect(
            Brush.horizontalGradient(listOf(Color.Black, Color(0.5f, 0.5f, 0.5f)), startX = markerPx, endX = markerPx + w),
            Offset(markerPx, barTop), Size(w, barH),
        )
        positions.forEachIndexed { i, p ->
            val x = markerPx + (p * w).toFloat()
            val path = Path().apply {
                moveTo(x, barTop + barH); lineTo(x - markerPx, size.height); lineTo(x + markerPx, size.height); close()
            }
            // the gray marker filled, black and white open, like GRADIENT_SLIDER_MARKER_LOWER_FILLED/OPEN_BIG
            if (i == 1) drawPath(path, Color(0.8f, 0.8f, 0.8f)) else drawPath(path, Color(0.8f, 0.8f, 0.8f), style = Stroke(1.5f))
        }
    }
}