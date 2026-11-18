// SPDX-License-Identifier: GPL-3.0-or-later
package darkdroid.ui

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
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.VerticalDivider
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
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import darkdroid.R
import darkdroid.storage.BrushPoint
import darkdroid.storage.CirclePoint
import darkdroid.storage.EllipsePoint
import darkdroid.storage.GradientPoint
import darkdroid.storage.MaskType
import darkdroid.storage.ModuleLayouts
import darkdroid.storage.PathPoint

/*
 * The full-screen retouch editor. It reuses the mask editor's canvas (MaskCanvas), coordinate mapping and shape
 * tools: a drawn shape is the retouch target, and the "Source" tool places the clone/heal source point
 * (MaskForm.source, drawn as a crosshair with a connector to the form's center, like the desktop). The per-form
 * algorithm/scale/blur/fill live in the module params' rt_forms array, edited through RetouchEditor. Compose UI
 * cannot run as a JVM test, so the logic sits in RetouchEditor/MaskEditor (JVM-tested); what remains here is
 * drawing and wiring, checked on the phone.
 */

private val RT_ALGO_LABELS = listOf("clone", "heal", "blur", "fill") // values 1..4

/** The full-screen retouch editor: X cancels, the check button accepts through the edit session. */
@Composable
fun RetouchEditorScreen(model: DarkroomViewModel) {
    val editing = model.retouchEditing ?: return
    val editor = editing.editor
    var revision by remember(editor) { mutableIntStateOf(0) }
    var shapeTool by remember(editor) { mutableStateOf<Int?>(null) }
    var sourceMode by remember(editor) { mutableStateOf(false) }
    var transform by remember(editor) { mutableStateOf(ViewTransform()) }
    BackHandler { model.cancelRetouchEditor() }
    val mode = LayoutMode.forWidth(LocalConfiguration.current.screenWidthDp)
    val landscape = mode != LayoutMode.COMPACT ||
        LocalConfiguration.current.screenWidthDp > LocalConfiguration.current.screenHeightDp
    // the source crosshair of the selected form: connector from the form's center to the source point
    val extraDraw: DrawScope.(CropViewport) -> Unit = { v ->
        val sel = editor.mask.selectedId
        val form = sel?.let { id -> editor.mask.forms().firstOrNull { it.formid == id } }
        val src = form?.source
        val center = form?.points?.firstOrNull().let { p -> when (p) {
            is CirclePoint -> p.centerX to p.centerY
            is EllipsePoint -> p.centerX to p.centerY
            is PathPoint -> p.cornerX to p.cornerY
            is BrushPoint -> p.cornerX to p.cornerY
            is GradientPoint -> p.anchorX to p.anchorY
            else -> null
        } }
        if (form != null && src != null && center != null && (src[0] != 0f || src[1] != 0f)) {
            val sp = toPx(src[0] to src[1], editing.mapping, v)
            val cp = toPx(center, editing.mapping, v)
            val color = Color(0xFFFFB300)
            drawLine(color, cp, sp, strokeWidth = 2f)
            drawCircle(color, 8f, sp, style = Stroke(2f))
            drawLine(color, sp + Offset(-12f, 0f), sp + Offset(12f, 0f), strokeWidth = 2f)
            drawLine(color, sp + Offset(0f, -12f), sp + Offset(0f, 12f), strokeWidth = 2f)
        }
    }
    val canvas: @Composable (Modifier) -> Unit = { modifier ->
        Box(modifier, contentAlignment = Alignment.Center) {
            MaskCanvas(
                editor.mask, editing.mapping, editing.bitmap, transform, { transform = it }, null,
                shapeTool, { shapeTool = it }, revision, { revision++ },
                sourceMode = sourceMode,
                onPlaceSource = { x, y ->
                    editor.mask.selectedId?.let { editor.setSource(it, x, y) }
                    revision++
                },
                extraDraw = extraDraw,
            )
        }
    }
    val controls: @Composable (Modifier) -> Unit = { modifier ->
        RetouchControls(editor, shapeTool, { shapeTool = it }, sourceMode, { sourceMode = it }, revision, { revision++ }, modifier)
    }
    if (landscape) {
        Row(Modifier.fillMaxSize().background(Color.Black)) {
            canvas(Modifier.weight(1f).fillMaxHeight())
            controls(Modifier.width(LayoutMode.controlColumnWidthDp(mode).dp).fillMaxHeight())
            VerticalDivider()
            RetouchSideMenuBar(model, transform) { transform = it }
        }
    } else {
        Column(Modifier.fillMaxSize().background(Color.Black)) {
            RetouchMenuBar(model, transform) { transform = it }
            canvas(Modifier.weight(1f).fillMaxWidth())
            controls(Modifier.fillMaxWidth())
        }
    }
}

/** Portrait menu bar: X cancels, the title, zoom reset and the check button accepts. */
@Composable
private fun RetouchMenuBar(model: DarkroomViewModel, transform: ViewTransform, onResetTransform: (ViewTransform) -> Unit) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        IconButton(model::cancelRetouchEditor) { Text("\u2715", color = Color.White, fontSize = 22.sp) }
        Text("Retouch", Modifier.weight(1f), color = Color.White, style = MaterialTheme.typography.titleMedium)
        if (transform.zoomed) {
            Text("%.1fx".format(transform.scale), color = Color.White, style = MaterialTheme.typography.labelMedium)
            IconButton({ onResetTransform(ViewTransform()) }) { Text("1:1", color = Color.White, fontSize = 14.sp) }
        }
        IconButton(model::acceptRetouchEditor) { Text("\u2713", color = Color.White, fontSize = 24.sp) }
    }
}

/** Right-side bar of the retouch editor in landscape, like the darkroom's side menu bar. */
@Composable
private fun RetouchSideMenuBar(model: DarkroomViewModel, transform: ViewTransform, onResetTransform: (ViewTransform) -> Unit) {
    Column(
        Modifier.width(LayoutMode.MENU_BAR_DP.dp).fillMaxHeight().background(Color.Black).padding(vertical = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        IconButton(model::acceptRetouchEditor) { Text("\u2713", color = Color.White, fontSize = 24.sp) }
        IconButton(model::cancelRetouchEditor) { Text("\u2715", color = Color.White, fontSize = 22.sp) }
        Spacer(Modifier.weight(1f))
        if (transform.zoomed) {
            IconButton({ onResetTransform(ViewTransform()) }) { Text("1:1", color = Color.White, fontSize = 14.sp) }
        }
    }
}

/**
 * The retouch editor's controls: the shape tools (the target) and the "Source" tool (places the clone/heal
 * source of the selected form on the canvas), the form list, and the selected form's mask controls (feather,
 * opacity, combine, invert, duplicate, delete — all on the wrapped [MaskEditor]) plus its retouch settings:
 * algorithm, wavelet scale, and the blur/fill parameters of its algorithm.
 */
@Composable
private fun RetouchControls(
    editor: RetouchEditor, shapeTool: Int?, onShapeTool: (Int?) -> Unit,
    sourceMode: Boolean, onSourceMode: (Boolean) -> Unit, revision: Int, onChanged: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val scroll = rememberScrollState()
    val mask = editor.mask
    Column(
        modifier.background(Color.Black.copy(alpha = 0.55f)).verticalScroll(scroll).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        check(revision >= 0)
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            SHAPE_BUTTONS.forEach { (shape, icon, label) ->
                FilterChip(
                    selected = shapeTool == shape,
                    onClick = { onShapeTool(if (shapeTool == shape) null else shape); onSourceMode(false) },
                    label = { Icon(painterResource(icon), label, Modifier.size(20.dp)) },
                )
            }
            FilterChip(
                selected = sourceMode,
                onClick = { onSourceMode(!sourceMode); onShapeTool(null) },
                label = { Text("Source") },
            )
        }
        Text(
            if (sourceMode) "Drag on the photo to place the selected shape's source point."
            else "Pick a shape tool and drag on the photo to draw a retouch target.",
            color = Color.White, style = MaterialTheme.typography.labelMedium,
        )
        val children = mask.children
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
            val scales = (0..editor.numScales() + 1).map { it to (if (it == 0) "original" else if (it > editor.numScales()) "residual" else "scale $it") }
            RetouchDropdown(
                "Wavelet scale", scales.firstOrNull { it.first == (rt?.scale ?: editor.currScale()) }?.second ?: "original",
                scales,
            ) { editor.setFormScale(point.formId, it); onChanged() }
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

private fun borderOf(p: darkdroid.storage.MaskPoint?): Float = when (p) {
    is CirclePoint -> p.border
    is EllipsePoint -> p.border
    is PathPoint -> p.borderX
    is BrushPoint -> p.borderX
    else -> 0.02f
}
