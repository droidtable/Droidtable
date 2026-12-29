// SPDX-License-Identifier: GPL-3.0-or-later
package droidtable.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.IconToggleButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Fill
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.input.pointer.AwaitPointerEventScope
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.min
import androidx.compose.ui.unit.sp
import droidtable.R
import droidtable.storage.ModuleLayouts

/*
 * The rgb curve and rgb levels cards, laid out like desktop darktable 5.6.2 (rgbcurve.c / rgblevels.c gui_init): the
 * "mode" combobox, the R/G/B tabs (only for independent channels), the graph, the pickers, the interpolation method,
 * "compensate middle gray" and "preserve colors" (linked mode only). The graph is square like desktop's drawing area,
 * capped at GRAPH_MAX so the portrait controls keep room (the controls never take more than half the screen). Touch
 * mapping (shared with the contrast equalizer and color equalizer graphs): touching a node (or a levels handle) and
 * dragging moves it, the graph redraws while the finger moves and the edit (one batched edit, one render) follows on
 * release; a double-tap on a curve node is desktop's right-click (delete, or reset an end node), elsewhere desktop's
 * double-click (reset the tab's curve or levels); a long press away from the nodes is desktop's ctrl+click (a node on
 * the curve, which the finger then drags), on a node or handle it starts a slow drag. The logic lives in RgbCurveEditor / RgbLevelsEditor /
 * RgbPicks (JVM-tested); these composables only draw and wire, so they have no unit test of their own.
 * Not ported: the histogram behind the graphs (desktop draws the module's input histogram, which the engine does not
 * report), the graph zoom, and the output value of the "show color" picker.
 */

private val GRAPH_MAX = 240.dp
private val TEXT = 13.sp
/** A finger's hit radius around a curve node (desktop: 0.04 of the graph for a mouse pointer). */
private val FINGER = 20.dp

@Composable
private fun RgbCombo(s: SliderModel, instance: Int, model: DarkroomViewModel) {
    var open by remember(s.field.id) { mutableStateOf(false) }
    val labels = s.field.choices!!
    Column(Modifier.fillMaxWidth().padding(horizontal = 8.dp)) {
        Text(s.field.label.lowercase(), fontSize = TEXT, color = DarktableColors.bauhausFg)
        Box {
            OutlinedButton({ open = true }, Modifier.fillMaxWidth(), enabled = s.enabled) {
                Text(labels.getOrNull(Math.round(s.value)) ?: "unknown", Modifier.weight(1f), color = DarktableColors.bauhausFg, fontSize = TEXT)
                Text("\u25BE", color = DarktableColors.bauhausFg)
            }
            DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                labels.forEachIndexed { i, text ->
                    DropdownMenuItem(text = { Text(text) }, onClick = { open = false; model.setSlider(s.field.id, i.toFloat(), instance) })
                }
            }
        }
    }
}

@Composable
private fun RgbToggle(s: SliderModel, instance: Int, model: DarkroomViewModel) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(s.field.label.lowercase(), Modifier.weight(1f), fontSize = TEXT, color = DarktableColors.bauhausFg)
        Switch(checked = s.value >= 0.5f, onCheckedChange = { model.setSlider(s.field.id, if (it) 1f else 0f, instance) }, enabled = s.enabled)
    }
}

@Composable
private fun RgbTabs(selected: Int, tooltips: List<String>, onSelect: (Int) -> Unit) {
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        RgbCurveEditor.TABS.forEachIndexed { i, name ->
            FilterChip(
                selected = selected == i, onClick = { onSelect(i) }, label = { Text(name) },
                modifier = Modifier.semantics { contentDescription = tooltips[i] },
            )
        }
    }
}

@Composable
private fun Pipette(description: String, enabled: Boolean, tint: Color? = null, onClick: () -> Unit) {
    IconButton(onClick = onClick, enabled = enabled, modifier = Modifier.size(40.dp)) {
        Icon(painterResource(R.drawable.ic_pipette), description, Modifier.size(20.dp), tint = tint ?: androidx.compose.material3.LocalContentColor.current)
    }
}

/** The graph's side: square like desktop's drawing area, at most [GRAPH_MAX]. */
@Composable
private fun SquareGraph(content: @Composable (Modifier) -> Unit) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        content(Modifier.fillMaxWidth().height(min(maxWidth, GRAPH_MAX)))
    }
}

/**
 * The phases of one touch on a graph: the finger lifted without moving ([Tap]), moved past the touch slop ([Drag]),
 * rested for the long-press time ([LongPress]), or another finger joined ([Cancel]).
 */
private enum class TouchStart { Tap, Drag, LongPress, Cancel }

private suspend fun AwaitPointerEventScope.classify(down: PointerInputChange): TouchStart {
    var result: TouchStart? = null
    withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) {
        while (result == null) {
            val event = awaitPointerEvent()
            val c = event.changes.firstOrNull { it.id == down.id }
            event.changes.forEach { it.consume() }
            result = when {
                c == null || event.changes.count { it.pressed } >= 2 -> TouchStart.Cancel
                !c.pressed -> TouchStart.Tap
                (c.position - down.position).getDistance() > viewConfiguration.touchSlop -> TouchStart.Drag
                else -> null
            }
        }
    }
    return result ?: TouchStart.LongPress
}

private suspend fun AwaitPointerEventScope.awaitAllUp() {
    while (true) {
        val event = awaitPointerEvent()
        event.changes.forEach { it.consume() }
        if (event.changes.none { it.pressed }) return
    }
}

// ---- rgb curve ----

@Composable
fun RgbCurvePanel(panel: ModulePanel, model: DarkroomViewModel, modifier: Modifier = Modifier) {
    val sliders = remember(panel) { panel.sliders.associateBy { it.field } }
    val current = RgbCurveParams.read { f -> sliders[f]?.value ?: f.neutral }
    val enabled = panel.available
    val editor = remember(panel.id) { RgbCurveEditor(current) }
    editor.sync(current)
    var tick by remember { mutableIntStateOf(0) }
    val shown = model.rgbCurveShown?.takeIf { it.first == panel.id }?.second

    Column(modifier.background(DarktableColors.pluginBg).padding(vertical = 4.dp)) {
        sliders[ModuleLayouts.RC_AUTOSCALE]?.let { RgbCombo(it, panel.instance, model) }
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            if (editor.showsTabs) RgbTabs(editor.channel, RgbCurveEditor.TAB_TOOLTIPS) { editor.selectChannel(it); tick++ }
            Spacer(Modifier.weight(1f))
            // desktop's "show color" picker: a toggle that keeps the picked area's mean and range on the graph
            IconToggleButton(
                checked = shown != null, enabled = enabled,
                onCheckedChange = { model.openRgbPick(RgbPick(panel.id, editor.channel, RgbPick.Action.CURVE_SHOW)) },
                modifier = Modifier.size(40.dp).semantics { stateDescription = if (shown != null) "On" else "Off" },
                colors = IconButtonDefaults.iconToggleButtonColors(
                    checkedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                    checkedContentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                ),
            ) { Icon(painterResource(R.drawable.ic_pipette), "Pick GUI color from image", Modifier.size(20.dp)) }
            // desktop's "create curve" picker; its ctrl/shift variants are menu entries here
            var createOpen by remember { mutableStateOf(false) }
            Box {
                IconButton(onClick = { createOpen = true }, enabled = enabled, modifier = Modifier.size(40.dp)) {
                    Icon(painterResource(R.drawable.ic_wand), "Create a curve based on an area from the image", Modifier.size(20.dp))
                }
                DropdownMenu(expanded = createOpen, onDismissRequest = { createOpen = false }) {
                    listOf(
                        RgbCurveMath.CreateCurve.FLAT to RgbPick.Action.CURVE_FLAT,
                        RgbCurveMath.CreateCurve.POSITIVE to RgbPick.Action.CURVE_POSITIVE,
                        RgbCurveMath.CreateCurve.NEGATIVE to RgbPick.Action.CURVE_NEGATIVE,
                    ).forEach { (kind, action) ->
                        DropdownMenuItem(
                            text = { Text(kind.label) },
                            onClick = { createOpen = false; model.openRgbPick(RgbPick(panel.id, editor.channel, action)) },
                        )
                    }
                }
            }
        }
        SquareGraph { m ->
            RgbCurveGraph(editor, tick, enabled, shown, m, onChange = { tick++ }, onCommit = { model.setRgbCurve(panel.id, it) })
        }
        // one "interpolation method" for all three curves; it shows R's type like gui_update
        sliders[ModuleLayouts.RC_TYPE[0]]?.let { RgbCombo(it, panel.instance, model) }
        sliders[ModuleLayouts.RC_COMPENSATE]?.let { RgbToggle(it, panel.instance, model) }
        sliders[ModuleLayouts.RC_PRESERVE]?.takeIf { it.visible }?.let { RgbCombo(it, panel.instance, model) }
    }
}

@Composable
private fun RgbCurveGraph(
    editor: RgbCurveEditor, tick: Int, enabled: Boolean, shown: FloatArray?, modifier: Modifier,
    onChange: () -> Unit, onCommit: (RgbCurveParams) -> Unit,
) {
    val measurer = rememberTextMeasurer()
    val commit by rememberUpdatedState(onCommit)
    val changed by rememberUpdatedState(onChange)
    Canvas(
        modifier.semantics { contentDescription = "rgb curve ${RgbCurveEditor.TABS[editor.channel]} graph" }
            .pointerInput(enabled) {
                if (!enabled) return@pointerInput
                var lastTap = -1L
                var lastTapPos = Offset.Zero
                awaitEachGesture {
                    val inset = 1.dp.toPx()
                    val w = size.width - 2 * inset
                    val h = size.height - 2 * inset
                    fun gx(p: Offset) = ((p.x - inset).coerceIn(0f, w)) / w
                    fun gy(p: Offset) = 1f - ((p.y - inset).coerceIn(0f, h)) / h
                    val rx = maxOf(RgbCurveEditor.HIT_RADIUS, FINGER.toPx() / w)
                    val ry = maxOf(RgbCurveEditor.HIT_RADIUS, FINGER.toPx() / h)
                    val down = awaitFirstDown(requireUnconsumed = false)
                    down.consume()
                    val start = editor.params.copy()
                    val doubleTap = lastTap >= 0 && down.uptimeMillis - lastTap < viewConfiguration.doubleTapTimeoutMillis &&
                        (down.position - lastTapPos).getDistance() < viewConfiguration.touchSlop * 4
                    if (doubleTap) {
                        lastTap = -1L
                        editor.doubleTap(gx(down.position), gy(down.position), rx, ry)
                        changed()
                        awaitAllUp()
                        if (editor.params != start) commit(editor.params.copy())
                        editor.release()
                        changed()
                        return@awaitEachGesture
                    }
                    editor.press(gx(down.position), gy(down.position), rx, ry)
                    changed()
                    val kind = classify(down)
                    if (kind == TouchStart.LongPress) {
                        // ctrl+click away from the nodes adds one on the curve; either way the finger may drag on
                        editor.longPress()
                        changed()
                    }
                    when (kind) {
                        TouchStart.Tap -> {
                            lastTap = down.uptimeMillis
                            lastTapPos = down.position
                        }
                        TouchStart.Cancel -> {
                            editor.cancel(start)
                            awaitAllUp()
                        }
                        TouchStart.Drag, TouchStart.LongPress -> while (true) {
                            val event = awaitPointerEvent()
                            event.changes.forEach { it.consume() }
                            val pressed = event.changes.filter { it.pressed }
                            if (pressed.isEmpty()) break
                            if (pressed.size >= 2) {
                                editor.cancel(start)
                                changed()
                                awaitAllUp()
                                break
                            }
                            val c = pressed.firstOrNull { it.id == down.id } ?: pressed.first()
                            editor.drag(gx(c.position), gy(c.position))
                            changed()
                        }
                    }
                    if (editor.params != start) commit(editor.params.copy())
                    editor.release()
                    changed()
                }
            },
    ) {
        if (tick < 0) return@Canvas // reads tick: redraw on editor changes
        drawRgbCurve(editor, shown, measurer)
    }
}

private val GRID = Color(.1f, .1f, .1f)

private fun DrawScope.drawRgbCurve(editor: RgbCurveEditor, shown: FloatArray?, measurer: TextMeasurer) {
    val inset = 1.dp.toPx()
    drawRect(Color(.2f, .2f, .2f))
    val width = size.width - 2 * inset
    val height = size.height - 2 * inset
    translate(inset, inset) {
        drawRect(GRID, size = Size(width, height), style = Stroke(1.dp.toPx()))
        drawRect(Color(.3f, .3f, .3f), size = Size(width, height))
        val thin = 0.4.dp.toPx()
        // dt_draw_grid: 4 solid divisions, 8 dashed ones
        for (k in 1 until 4) {
            drawLine(GRID, Offset(k / 4f * width, 0f), Offset(k / 4f * width, height), thin)
            drawLine(GRID, Offset(0f, k / 4f * height), Offset(width, k / 4f * height), thin)
        }
        val dash = PathEffect.dashPathEffect(floatArrayOf(4.dp.toPx(), 4.dp.toPx()))
        for (k in 1 until 8 step 2) {
            drawLine(GRID, Offset(k / 8f * width, 0f), Offset(k / 8f * width, height), thin, pathEffect = dash)
            drawLine(GRID, Offset(0f, k / 8f * height), Offset(width, k / 8f * height), thin, pathEffect = dash)
        }
        drawLine(GRID, Offset(0f, height), Offset(width, 0f), thin)
        if (!editor.editable) return@translate
        fun pt(x: Float, y: Float) = Offset(x * width, height - y * height)
        val p = editor.params
        val ch = editor.channel
        for (k in 0 until p.numNodes[ch]) {
            drawCircle(Color(.6f, .6f, .6f), 3.dp.toPx(), pt(p.x[ch][k], p.y[ch][k]), style = Stroke(1.dp.toPx()))
        }
        if (shown != null) {
            // the "show color" picker: the picked area's range and mean on the input axis
            val (mean, min, max) = RgbCurveMath.pickerScale(p, ch, shown).let { Triple(it[0], it[1], it[2]) }
            drawRect(Color(.7f, .5f, .5f, .33f), Offset(min * width, 0f), Size(maxOf(max - min, 0f) * width, height))
            drawLine(Color(.9f, .7f, .7f, .5f), Offset(mean * width, 0f), Offset(mean * width, height), 1.dp.toPx())
            val text = measurer.measure(
                "%.1f".format(java.util.Locale.ROOT, mean * 255f),
                TextStyle(color = Color(.1f, .1f, .1f), fontWeight = FontWeight.Bold, fontSize = (.06f * height).toSp()),
            )
            drawText(text, topLeft = Offset(.02f * width, .02f * height))
        }
        editor.readout()?.let { readout ->
            val text = measurer.measure(
                readout, TextStyle(color = Color(.1f, .1f, .1f), fontWeight = FontWeight.Bold, fontSize = (.06f * height).toSp()),
            )
            drawText(text, topLeft = Offset(.98f * width - text.size.width, .98f * height - text.size.height))
            drawCircle(Color(.9f, .9f, .9f), 4.dp.toPx(), pt(p.x[ch][editor.selected], p.y[ch][editor.selected]), style = Stroke(1.dp.toPx()))
        }
        val line = editor.polyline()
        if (line.isNotEmpty()) {
            val path = Path()
            line.forEachIndexed { i, (x, y) -> val o = pt(x, y); if (i == 0) path.moveTo(o.x, o.y) else path.lineTo(o.x, o.y) }
            drawPath(path, Color(.9f, .9f, .9f), style = Stroke(2.dp.toPx()))
        }
    }
}

// ---- rgb levels ----

@Composable
fun RgbLevelsPanel(panel: ModulePanel, model: DarkroomViewModel, modifier: Modifier = Modifier) {
    val sliders = remember(panel) { panel.sliders.associateBy { it.field } }
    val current = RgbLevelsParams.read { f -> sliders[f]?.value ?: f.neutral }
    val enabled = panel.available
    val editor = remember(panel.id) { RgbLevelsEditor(current) }
    editor.sync(current)
    var tick by remember { mutableIntStateOf(0) }

    Column(modifier.background(DarktableColors.pluginBg).padding(vertical = 4.dp)) {
        sliders[ModuleLayouts.RL_AUTOSCALE]?.let { RgbCombo(it, panel.instance, model) }
        if (editor.showsTabs) Row(Modifier.padding(horizontal = 8.dp)) {
            RgbTabs(editor.channel, RgbCurveEditor.TAB_TOOLTIPS) { editor.selectChannel(it); tick++ }
        }
        SquareGraph { m ->
            RgbLevelsGraph(editor, tick, enabled, m, onChange = { tick++ }, onCommit = { model.setRgbLevels(panel.id, it) })
        }
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), horizontalArrangement = Arrangement.SpaceEvenly) {
            Pipette("Pick black point from image", enabled, Color.Black) {
                model.openRgbPick(RgbPick(panel.id, editor.channel, RgbPick.Action.LEVELS_BLACK))
            }
            Pipette("Pick medium gray point from image", enabled, Color(.5f, .5f, .5f)) {
                model.openRgbPick(RgbPick(panel.id, editor.channel, RgbPick.Action.LEVELS_GRAY))
            }
            Pipette("Pick white point from image", enabled, Color.White) {
                model.openRgbPick(RgbPick(panel.id, editor.channel, RgbPick.Action.LEVELS_WHITE))
            }
        }
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            OutlinedButton({ model.rgbLevelsAuto(panel.id, editor.channel) }, Modifier.weight(1f), enabled = enabled) {
                Text("auto", color = DarktableColors.bauhausFg, fontSize = TEXT)
            }
            Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                Pipette("Apply auto levels based on a region defined by the user", enabled) {
                    model.openRgbPick(RgbPick(panel.id, editor.channel, RgbPick.Action.LEVELS_AUTO))
                }
            }
        }
        sliders[ModuleLayouts.RL_PRESERVE]?.takeIf { it.visible }?.let { RgbCombo(it, panel.instance, model) }
    }
}

@Composable
private fun RgbLevelsGraph(
    editor: RgbLevelsEditor, tick: Int, enabled: Boolean, modifier: Modifier,
    onChange: () -> Unit, onCommit: (RgbLevelsParams) -> Unit,
) {
    val commit by rememberUpdatedState(onCommit)
    val changed by rememberUpdatedState(onChange)
    Canvas(
        modifier.semantics { contentDescription = "rgb levels: drag handles to set black, gray, and white points" }
            .pointerInput(enabled) {
                if (!enabled) return@pointerInput
                var lastTap = -1L
                var lastTapPos = Offset.Zero
                awaitEachGesture {
                    val inset = 5.dp.toPx()
                    val w = size.width - 2 * inset
                    fun gx(p: Offset) = ((p.x - inset).coerceIn(0f, w)) / w
                    val down = awaitFirstDown(requireUnconsumed = false)
                    down.consume()
                    val start = editor.params.copy()
                    val doubleTap = lastTap >= 0 && down.uptimeMillis - lastTap < viewConfiguration.doubleTapTimeoutMillis &&
                        (down.position - lastTapPos).getDistance() < viewConfiguration.touchSlop * 4
                    if (doubleTap) {
                        lastTap = -1L
                        editor.doubleTap()
                        awaitAllUp()
                    } else {
                        editor.press(gx(down.position))
                        changed()
                        when (classify(down)) {
                            TouchStart.Tap -> {
                                lastTap = down.uptimeMillis
                                lastTapPos = down.position
                            }
                            TouchStart.Cancel -> awaitAllUp()
                            // a finger resting before it moves is a slow drag
                            TouchStart.Drag, TouchStart.LongPress -> while (true) {
                                val event = awaitPointerEvent()
                                event.changes.forEach { it.consume() }
                                val pressed = event.changes.filter { it.pressed }
                                if (pressed.isEmpty()) break
                                val c = pressed.firstOrNull { it.id == down.id } ?: pressed.first()
                                editor.drag(gx(c.position))
                                changed()
                            }
                        }
                    }
                    if (editor.params != start) commit(editor.params.copy())
                    editor.release()
                    changed()
                }
            },
    ) {
        if (tick < 0) return@Canvas // reads tick: redraw on editor changes
        drawRgbLevels(editor)
    }
}

private fun DrawScope.drawRgbLevels(editor: RgbLevelsEditor) {
    val inset = 5.dp.toPx()
    drawRect(Color(.2f, .2f, .2f))
    val width = size.width - 2 * inset
    val height = size.height - 2 * inset
    val levels = editor.levels()
    translate(inset, inset) {
        drawRect(GRID, size = Size(width, height), style = Stroke(1.dp.toPx()))
        drawRect(Color(.3f, .3f, .3f), size = Size(width, height))
        for (k in 1 until 4) drawLine(GRID, Offset(k / 4f * width, 0f), Offset(k / 4f * width, height), 0.4.dp.toPx())
        for (k in 0 until 3) {
            val color = if (k == editor.handle) Color.White else Color(.7f, .7f, .7f)
            drawLine(color, Offset(width * levels[k], height), Offset(width * levels[k], 0f), 2.dp.toPx())
        }
        // the handles: black, gray and white triangles under the graph, filled while dragged
        val arrw = 7.dp.toPx()
        val base = height + inset - 1.dp.toPx()
        val colors = listOf(Color.Black, Color(.5f, .5f, .5f), Color.White)
        for (k in 0 until 3) {
            val cx = width * levels[k]
            val tri = Path().apply {
                moveTo(cx - arrw * .5f, base)
                lineTo(cx, base - arrw)
                lineTo(cx + arrw * .5f, base)
                close()
            }
            drawPath(tri, colors[k], style = if (k == editor.handle) Fill else Stroke(1.dp.toPx()))
        }
    }
}
