// SPDX-License-Identifier: GPL-3.0-or-later
package droidtable.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Fill
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import droidtable.storage.ModuleLayouts

/*
 * The contrast equalizer card, laid out like desktop darktable 5.6.2 (atrous.c gui_init/area_draw): the luma/chroma/
 * edges tabs, the graph (graph_overlay background, 8x8 grid, the three filled curves with the selected tab on top,
 * and while a finger is on it the brush band, the knot dots, the brush circle and the coarse/fine and upper/lower
 * labels; the x knot triangles under it) and the mix slider. Desktop's presets (its header menu) are a "presets"
 * dropdown here. A finger is desktop's mouse: touching picks the curve under it and drags with the gaussian brush,
 * touching the strip under the graph moves the nearest inner x knot, a double-tap resets the curve under the
 * finger, a two-finger pinch sizes the brush (desktop's scroll wheel). The logic is AtrousEditor (JVM-tested in
 * AtrousEditorTest); these composables only draw and wire, so they have no unit test of their own. Not ported:
 * desktop's frequency stripes behind the curves (they depend on its zoomed full pipe, which the app does not have).
 */

private val GRAPH_HEIGHT = 200.dp // desktop's plugins/darkroom/atrous/graphheight default
private val INSET = 5.dp // atrous.c INSET
/** The touch strip under the graph that moves the x knots (desktop: the inset below the graph). */
private val X_STRIP = 24.dp

/** area_draw's curve colors (L, c, s) at full alpha; the alpha is .3/.4 times bgmul (0.5 for the other tabs). */
private fun areaColor(ch: Int, selected: Boolean): Color {
    val bgmul = if (selected) 1f else 0.5f
    return when (ch) {
        AtrousEditor.L -> Color(.6f, .6f, .6f, .3f * bgmul)
        AtrousEditor.C -> Color(.4f, .2f, 0f, .4f * bgmul)
        else -> Color(.1f, .2f, .3f, .4f * bgmul)
    }
}

private val GRAPH_OVERLAY = Color(0xFF777777) // darktable.css graph_overlay (grey_50)

@Composable
fun AtrousPanel(panel: ModulePanel, model: DarkroomViewModel, modifier: Modifier = Modifier) {
    val sliders = remember(panel) { panel.sliders.associateBy { it.field } }
    val current = AtrousParams.read { f -> sliders[f]?.value ?: f.neutral }
    val mix = sliders[ModuleLayouts.AT_MIX]
    val enabled = mix?.enabled ?: false
    val editor = remember(panel.id) { AtrousEditor(current) }
    editor.sync(current)
    var tick by remember { mutableIntStateOf(0) }
    var entering by remember { mutableStateOf(false) }
    if (entering && mix != null) {
        ModuleValueDialog(mix, onSet = { model.setSlider(mix.field.id, it, panel.instance); entering = false }, onDismiss = { entering = false })
    }

    Column(modifier.background(DarktableColors.pluginBg).padding(vertical = 4.dp)) {
        FlowRow(Modifier.padding(horizontal = 8.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            AtrousEditor.TABS.forEachIndexed { i, name ->
                FilterChip(
                    selected = editor.channel == i, onClick = { editor.selectChannel(i); tick++ },
                    label = { Text(name) }, modifier = Modifier.semantics { contentDescription = AtrousEditor.TAB_TOOLTIPS[i] },
                )
            }
            AtrousPresets(enabled) { index ->
                editor.applyPreset(index)
                model.setAtrous(panel.id, editor.params)
                tick++
            }
        }
        AtrousGraph(editor, tick, enabled, onChange = { tick++ }, onCommit = { model.setAtrous(panel.id, it) })
        if (mix != null) {
            var dragValue by remember(mix.field.id) { mutableStateOf<Float?>(null) }
            val shown = dragValue?.let { mix.showing(it) } ?: mix
            val f = mix.field
            BauhausSlider(
                label = "mix", value = shown.value, range = shown.range,
                valueText = BauhausSliderGeometry.format(shown.value, f.decimals, "", f.min, f.max),
                enabled = mix.enabled, onValueChange = { model.setSlider(f.id, it, panel.instance) },
                onValueDrag = { dragValue = it },
                onDragEnd = {
                    dragValue?.let { model.setSlider(f.id, it, panel.instance) }
                    dragValue = null
                },
                modifier = Modifier.padding(horizontal = 8.dp).semantics { contentDescription = "make effect stronger or weaker" },
                onValueClick = { entering = true },
            )
        }
    }
}

/** Desktop's built-in presets of the module (atrous.c init_presets), applied as params. */
@Composable
private fun AtrousPresets(enabled: Boolean, onPick: (Int) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        TextButton(onClick = { open = true }, enabled = enabled) { Text("presets \u25BE") }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            AtrousEditor.PRESETS.forEachIndexed { i, (name, _) ->
                DropdownMenuItem(text = { Text(name) }, onClick = { open = false; onPick(i) })
            }
        }
    }
}

@Composable
private fun AtrousGraph(
    editor: AtrousEditor,
    tick: Int,
    enabled: Boolean,
    onChange: () -> Unit,
    onCommit: (AtrousParams) -> Unit,
) {
    val measurer = rememberTextMeasurer()
    val commit by rememberUpdatedState(onCommit)
    val changed by rememberUpdatedState(onChange)
    Canvas(
        Modifier.fillMaxWidth().height(GRAPH_HEIGHT + X_STRIP)
            .semantics { contentDescription = "contrast equalizer ${AtrousEditor.TABS[editor.channel]} graph" }
            .pointerInput(enabled) {
                if (!enabled) return@pointerInput
                val inset = INSET.toPx()
                var lastUp = -1L
                var lastUpPos = Offset.Zero
                awaitEachGesture {
                    val w = size.width - 2 * inset
                    val gh = size.height - X_STRIP.toPx() - inset
                    fun graphX(p: Offset) = ((p.x - inset).coerceIn(0f, w)) / w
                    fun graphY(p: Offset) = 1f - ((p.y - inset).coerceIn(0f, gh)) / gh
                    fun below(p: Offset) = p.y > inset + gh
                    val down = awaitFirstDown(requireUnconsumed = false)
                    down.consume()
                    val doubleTap = lastUp >= 0 && down.uptimeMillis - lastUp < viewConfiguration.doubleTapTimeoutMillis &&
                        (down.position - lastUpPos).getDistance() < viewConfiguration.touchSlop * 4
                    val start = editor.params.copy()
                    var committed = start
                    fun commitIfChanged() {
                        if (editor.params != committed) {
                            committed = editor.params
                            commit(committed)
                        }
                    }
                    editor.touch(graphX(down.position), graphY(down.position), below(down.position))
                    if (doubleTap && !below(down.position)) editor.resetCurve()
                    changed()
                    var pinching = false
                    while (true) {
                        val event = awaitPointerEvent()
                        val pressed = event.changes.filter { it.pressed }
                        if (pressed.isEmpty()) {
                            lastUp = event.changes.firstOrNull()?.uptimeMillis ?: down.uptimeMillis
                            lastUpPos = event.changes.firstOrNull()?.position ?: down.position
                            break
                        }
                        event.changes.forEach { it.consume() }
                        if (pressed.size >= 2) {
                            // desktop's scroll wheel: a pinch sizes the brush and cancels the drag
                            if (!pinching) {
                                pinching = true
                                editor.cancelDrag()
                            }
                            editor.scaleRadius(event.calculateZoom())
                            changed()
                            continue
                        }
                        if (pinching || doubleTap) continue
                        val c = pressed.firstOrNull { it.id == down.id } ?: pressed.first()
                        editor.move(graphX(c.position), graphY(c.position))
                        commitIfChanged()
                        changed()
                    }
                    commitIfChanged()
                    if (doubleTap) lastUp = -1L
                    editor.release()
                    changed()
                }
            },
    ) {
        if (tick < 0) return@Canvas // reads tick: redraw on editor changes
        drawAtrousGraph(editor, measurer)
    }
}

private fun DrawScope.drawAtrousGraph(editor: AtrousEditor, measurer: androidx.compose.ui.text.TextMeasurer) {
    val inset = INSET.toPx()
    val width = size.width - 2 * inset
    val height = size.height - X_STRIP.toPx() - inset
    drawRect(GRAPH_OVERLAY, size = Size(size.width, inset + height + inset))
    translate(inset, inset) {
        drawRect(DarktableColors.graphBg, size = Size(width, height), style = Stroke(1.dp.toPx()))
        val thin = 0.4.dp.toPx()
        for (k in 1 until 8) {
            drawLine(DarktableColors.graphBg, Offset(k / 8f * width, 0f), Offset(k / 8f * width, height), thin)
            drawLine(DarktableColors.graphBg, Offset(0f, k / 8f * height), Offset(width, k / 8f * height), thin)
        }
        fun pt(p: Pair<Float, Float>) = Offset(p.first * width, height - p.second * height)
        fun path(points: List<Pair<Float, Float>>) = Path().apply {
            points.forEachIndexed { i, p -> val o = pt(p); if (i == 0) moveTo(o.x, o.y) else lineTo(o.x, o.y) }
            close()
        }
        var last = Color.Transparent
        editor.areas().forEach { a ->
            val color = areaColor(a.colorChannel, a.selected)
            val p = path(a.points)
            drawPath(p, color, style = Stroke(2.dp.toPx()))
            drawPath(p, color, style = Fill)
            last = color
        }
        if (editor.showsHover()) {
            val knotColor = if (editor.channel != editor.channel2) Color(.1f, .1f, .1f) else Color(.7f, .7f, .7f)
            editor.knots().forEachIndexed { k, kp ->
                val r = 3.dp.toPx()
                if (editor.xMove == k) drawCircle(knotColor, r, pt(kp))
                else drawCircle(knotColor, r, pt(kp), style = Stroke(1.dp.toPx()))
            }
            editor.brushBand()?.let { drawPath(path(it), last, style = Fill) }
            val mx = editor.mouseX.toFloat()
            drawCircle(
                Color(.9f, .9f, .9f, .5f), editor.radius * width,
                Offset(mx * width, height - editor.circleY() * height), style = Stroke(2.dp.toPx()),
            )
        }
        // the x positions of the inner knots: triangles under the graph
        val arrw = 7.dp.toPx()
        val base = height + inset - 1.dp.toPx()
        editor.xMarkers().forEachIndexed { i, x ->
            val cx = x * width
            val tri = Path().apply {
                moveTo(cx - arrw * .5f, base)
                lineTo(cx, base - arrw)
                lineTo(cx + arrw * .5f, base)
                close()
            }
            val color = Color(.6f, .6f, .6f)
            if (editor.xMove == i + 1) drawPath(tri, color, style = Fill) else drawPath(tri, color, style = Stroke(1.dp.toPx()))
        }
        if (editor.showsHover()) {
            val style = TextStyle(
                color = DarktableColors.graphBg, fontWeight = FontWeight.Bold, fontSize = (.06f * height).toSp(),
            )
            val coarse = measurer.measure("coarse", style)
            val fine = measurer.measure("fine", style)
            rotate(-90f, Offset(.02f * width, .14f * height + coarse.size.width)) {
                drawText(coarse, topLeft = Offset(.02f * width, .14f * height + coarse.size.width))
            }
            val fx = .98f * width - fine.size.height
            rotate(-90f, Offset(fx, .14f * height + fine.size.width)) {
                drawText(fine, topLeft = Offset(fx, .14f * height + fine.size.width))
            }
            val (upper, lower) = AtrousEditor.labels(editor.channel2)
            val u = measurer.measure(upper, style)
            val l = measurer.measure(lower, style)
            drawText(u, topLeft = Offset(.5f * (width - u.size.width), .08f * height - u.size.height))
            drawText(l, topLeft = Offset(.5f * (width - l.size.width), .98f * height - l.size.height))
        }
    }
}
