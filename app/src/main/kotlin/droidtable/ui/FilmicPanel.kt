// SPDX-License-Identifier: GPL-3.0-or-later
package droidtable.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconToggleButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import droidtable.R
import droidtable.storage.ModuleLayouts
import kotlin.math.atan
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/*
 * The filmic rgb card, laid out like desktop darktable 5.6.2 (filmicrgb.c gui_init): the graph above the notebook
 * ([FilmicGraph], with desktop's two graph buttons — cycle the four views, toggle the axis labels — always shown since a
 * phone has no hover) and the five pages scene / reconstruct / look / display / options with desktop's sliders, pickers
 * ("auto tune levels" included), toggles, comboboxes and the "display highlight reconstruction mask" toggle. The math is
 * in FilmicMath and the rows in FilmicPanelLayout (JVM-tested); Compose UI cannot run as a JVM test, so these only draw.
 */

private val FM_TEXT = 13.sp
private val FM_ORANGE = Color(0.75f, 0.5f, 0f)
private val FM_RED = Color(0.8f, 0.35f, 0.35f)
private val FM_GRAY = Color(0.5f, 0.5f, 0.5f)

@Composable
fun FilmicPanel(panel: ModulePanel, model: DarkroomViewModel, modifier: Modifier = Modifier) {
    val params = model.filmicParams(panel.id) ?: return
    val sliders = panel.sliders.associateBy { it.field }
    var entering by remember { mutableStateOf<SliderModel?>(null) }
    entering?.let { s ->
        ModuleValueDialog(s, onSet = { model.setSlider(s.field.id, it, panel.instance); entering = null }, onDismiss = { entering = null })
    }

    @Composable
    fun label(text: String) {
        Text(text, Modifier.fillMaxWidth().padding(start = 8.dp, end = 8.dp, top = 10.dp, bottom = 2.dp),
            fontSize = FM_TEXT, color = DarktableColors.bauhausFg.copy(alpha = 0.75f))
    }

    @Composable
    fun picker(which: FilmicMath.Picker, enabled: Boolean, description: String) {
        IconButton(onClick = { model.openFilmicPick(panel.id, which) }, enabled = enabled, modifier = Modifier.size(40.dp)) {
            Icon(painterResource(R.drawable.ic_pipette), description, Modifier.size(20.dp))
        }
    }

    @Composable
    fun slider(s: SliderModel, which: FilmicMath.Picker?) {
        val f = s.field
        val enabled = s.enabled && FilmicPanelLayout.enabled(f, params)
        var dragValue by remember(f.id, panel.instance) { mutableStateOf<Float?>(null) }
        val shown = dragValue?.let { s.showing(it) } ?: s
        BauhausSlider(
            label = FilmicPanelLayout.label(f, params), value = shown.value, range = shown.range,
            valueText = FilmicPanelLayout.valueText(f, shown.value), enabled = enabled,
            onValueChange = { model.setSlider(f.id, it, panel.instance) },
            onValueDrag = { dragValue = it },
            onDragEnd = {
                dragValue?.let { model.setSlider(f.id, it, panel.instance) }
                dragValue = null
            },
            modifier = Modifier.padding(horizontal = 8.dp), onValueClick = { entering = s },
            quad = which?.let { w -> { picker(w, enabled, "Pick ${f.label.lowercase()} from the image") } },
        )
    }

    @Composable
    fun toggle(s: SliderModel) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(s.field.label.lowercase(), Modifier.weight(1f), fontSize = FM_TEXT, color = DarktableColors.bauhausFg)
            Switch(checked = s.value >= 0.5f, onCheckedChange = { model.setSlider(s.field.id, if (it) 1f else 0f, panel.instance) }, enabled = s.enabled)
        }
    }

    @Composable
    fun combo(s: SliderModel) {
        var open by remember(s.field.id) { mutableStateOf(false) }
        val labels = s.field.choices!!
        Column(Modifier.fillMaxWidth().padding(horizontal = 8.dp)) {
            Text(s.field.label.lowercase(), fontSize = FM_TEXT, color = DarktableColors.bauhausFg)
            Box {
                OutlinedButton({ open = true }, Modifier.fillMaxWidth(), enabled = s.enabled) {
                    Text(labels.getOrNull(Math.round(s.value)) ?: "unknown", Modifier.weight(1f), color = DarktableColors.bauhausFg, fontSize = FM_TEXT)
                    Text("\u25BE", color = DarktableColors.bauhausFg)
                }
                DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                    FilmicPanelLayout.choices(s.field).forEach { (value, text) ->
                        DropdownMenuItem(text = { Text(text) }, onClick = { open = false; model.setSlider(s.field.id, value.toFloat(), panel.instance) })
                    }
                }
            }
        }
    }

    Column(modifier.background(DarktableColors.pluginBg).padding(vertical = 4.dp)) {
        FilmicPanelLayout.rows(panel.page).forEach { row ->
            when (row) {
                is FilmicPanelLayout.Row.Label -> label(row.text)
                is FilmicPanelLayout.Row.Slider -> sliders[row.field]?.takeIf { it.visible }?.let { slider(it, row.picker) }
                is FilmicPanelLayout.Row.Toggle -> sliders[row.field]?.takeIf { it.visible }?.let { toggle(it) }
                is FilmicPanelLayout.Row.Combo -> sliders[row.field]?.takeIf { it.visible }?.let { combo(it) }
                FilmicPanelLayout.Row.AutoTune -> Row(
                    Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("auto tune levels", Modifier.weight(1f), fontSize = FM_TEXT, color = DarktableColors.bauhausFg)
                    picker(FilmicMath.Picker.AUTO_TUNE, panel.available, "Auto tune levels: fit the range to a region")
                }
                FilmicPanelLayout.Row.HighlightMask -> Row(
                    Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("display highlight reconstruction mask", Modifier.weight(1f), fontSize = FM_TEXT, color = DarktableColors.bauhausFg)
                    val shown = model.filmicMaskPanel == panel.id
                    // the module power button's toggle style: highlighted when on, the plain dimmed icon when off
                    IconToggleButton(
                        checked = shown, onCheckedChange = { model.toggleFilmicMask(panel.id) }, enabled = panel.available && panel.on,
                        modifier = Modifier.size(32.dp).semantics { stateDescription = if (shown) "On" else "Off" },
                        colors = IconButtonDefaults.iconToggleButtonColors(
                            contentColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f),
                            checkedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                            checkedContentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                        ),
                    ) {
                        Icon(painterResource(R.drawable.ic_mask_show), "Display highlight reconstruction mask", Modifier.size(20.dp))
                    }
                }
            }
        }
    }
}

/**
 * filmicrgb.c `dt_iop_tonecurve_draw`: the four graph views (look only, look + mapping lin/log, dynamic range mapping)
 * with the view and labels buttons in the right margin. Tap the view button to cycle forward, long-press to cycle back,
 * double-tap to return to "look only" (desktop's left click, right click and double click).
 */
@Composable
fun FilmicGraph(panel: ModulePanel, model: DarkroomViewModel, modifier: Modifier = Modifier) {
    val params = model.filmicParams(panel.id) ?: return
    val spline = remember(panel.sliders.map { it.value }) { FilmicMath.spline(params) }
    val view = model.filmicGraphView
    val labels = model.filmicGraphLabels
    val measurer = rememberTextMeasurer()
    Row(modifier.background(DarktableColors.pluginBg).padding(4.dp)) {
        Canvas(
            Modifier.weight(1f).height(200.dp).semantics { contentDescription = "filmic rgb graph: ${view.title}" },
        ) {
            if (view == FilmicMath.GraphView.RANGES) drawRanges(params, spline, labels, measurer)
            else drawCurves(params, spline, view, labels, measurer)
        }
        Column(Modifier.padding(start = 4.dp)) {
            Box(
                Modifier.size(32.dp).pointerInput(Unit) {
                    detectTapGestures(
                        onTap = { model.filmicGraphView = model.filmicGraphView.next() },
                        onLongPress = {
                            val all = FilmicMath.GraphView.entries
                            model.filmicGraphView = all[(model.filmicGraphView.ordinal + all.size - 1) % all.size]
                        },
                        onDoubleTap = { model.filmicGraphView = FilmicMath.GraphView.LOOK },
                    )
                }.semantics { contentDescription = "Cycle through graph views" },
                contentAlignment = Alignment.Center,
            ) { Text("\u21BB", color = DarktableColors.bauhausFg, fontSize = 18.sp) }
            Box(
                Modifier.size(32.dp).pointerInput(Unit) {
                    detectTapGestures(onTap = { model.filmicGraphLabels = !model.filmicGraphLabels })
                }.semantics { contentDescription = "Toggle axis labels and values display" },
                contentAlignment = Alignment.Center,
            ) { Text("T", color = DarktableColors.bauhausFg.copy(alpha = if (labels) 1f else 0.5f), fontSize = 16.sp) }
        }
    }
}

private fun DrawScope.text(measurer: TextMeasurer, s: String, x: Float, y: Float, centerX: Boolean = false, centerY: Boolean = false, size: Int = 11) {
    val layout = measurer.measure(s, TextStyle(fontSize = size.sp, color = DarktableColors.graphFg))
    drawText(layout, topLeft = Offset(
        if (centerX) x - layout.size.width / 2f else x,
        if (centerY) y - layout.size.height / 2f else y,
    ))
}

private fun DrawScope.drawCurves(p: FilmicParams, s: FilmicMath.Spline, view: FilmicMath.GraphView, labels: Boolean, measurer: TextMeasurer) {
    val inset = 4.dp.toPx()
    val lineHeight = measurer.measure("X", TextStyle(fontSize = 11.sp)).size.height.toFloat()
    val zero = measurer.measure("0", TextStyle(fontSize = 11.sp)).size.width.toFloat()
    val left = if (labels) 3f * zero + 2f * inset else inset
    val bottom = if (labels) 2f * lineHeight + 4f * inset else inset
    val top = 2f * lineHeight + inset
    val w = size.width - left - inset
    val h = size.height - bottom - top
    if (w <= 0f || h <= 0f) return
    fun gx(x: Float) = left + x * w
    fun gy(y: Float) = top + (1f - y) * h
    // legend (view title) at the top right
    val title = measurer.measure(view.title, TextStyle(fontSize = 12.sp, color = DarktableColors.graphFg))
    drawRect(DarktableColors.graphBg, Offset(size.width - title.size.width - 3f * inset, inset / 2f),
        Size(title.size.width + 2f * inset, title.size.height + inset))
    drawText(title, topLeft = Offset(size.width - title.size.width - 2f * inset, inset))
    drawRect(DarktableColors.graphBg, Offset(left, top), Size(w, h))
    drawRect(DarktableColors.graphBorder, Offset(left, top), Size(w, h), style = Stroke(0.5.dp.toPx()))
    for (k in 1 until 4) {
        val f = if (view == FilmicMath.GraphView.BASECURVE_LOG) FilmicMath.logScaleAxis(k / 4f) else k / 4f
        drawLine(DarktableColors.graphBorder, Offset(gx(f), top), Offset(gx(f), top + h), 0.5.dp.toPx())
        drawLine(DarktableColors.graphBorder, Offset(left, gy(f)), Offset(left + w, gy(f)), 0.5.dp.toPx())
    }
    drawLine(DarktableColors.graphBorder, Offset(gx(0f), gy(0f)), Offset(gx(1f), gy(1f)), 0.5.dp.toPx())
    val margin = 2.dp.toPx()
    clipRect(left - margin, top - margin, left + w + margin, top + h + margin) {
        val desat = FilmicMath.desaturationCurve(p, s, view)
        if (desat.isNotEmpty()) {
            val path = Path()
            desat.forEachIndexed { i, (x, y) -> if (i == 0) path.moveTo(gx(x), gy(y)) else path.lineTo(gx(x), gy(y)) }
            drawPath(path, FM_GRAY, style = Stroke(2.dp.toPx()))
        }
        val curve = FilmicMath.toneCurve(p, s, view)
        for (i in 1 until curve.size) {
            val a = curve[i - 1]; val b = curve[i]
            drawLine(if (b.out) FM_ORANGE else DarktableColors.graphFg, Offset(gx(a.x), gy(a.y)), Offset(gx(b.x), gy(b.y)), 2.dp.toPx())
        }
    }
    val nodes = FilmicMath.nodes(p, s, view)
    val r = 4.dp.toPx()
    clipRect(left - r, top - r, left + w + r, top + h + r) {
        val grey = nodes[2]
        drawCircle(FM_ORANGE, 6.dp.toPx(), Offset(gx(grey.x), gy(grey.y)))
        // the latitude's slope on screen: clamped contrast draws the latitude nodes as half circles across it
        val slope = (s.y[3] - s.y[1]) * w / ((s.x[3] - s.x[1]) * h)
        val angle = Math.toDegrees((atan(slope) + Math.PI / 2).toDouble()).toFloat()
        nodes.filter { it.index != 2 }.forEach { n ->
            val color = if (n.red) FM_RED else DarktableColors.graphFg
            val center = Offset(gx(n.x), gy(n.y))
            if (s.contrastClamped && (n.index == 1 || n.index == 3)) {
                // cairo's y-up angles drawn in Compose's y-down space: negate
                val start = if (n.index == 1) -(angle + 180f) else -angle
                drawArc(color, start - 180f, 180f, true, Offset(center.x - r, center.y - r), Size(2 * r, 2 * r))
            } else drawCircle(color, r, center)
        }
    }
    if (!labels) return
    val l = FilmicMath.axisLabels(p, view, nodes[4].x)
    val xLegendTop = top + h + 0.5f * lineHeight
    text(measurer, l[0], gx(nodes[0].x), xLegendTop, centerX = true)
    text(measurer, l[1], gx(nodes[2].x), xLegendTop, centerX = true)
    text(measurer, l[2], gx(min(nodes[4].x, 1f)), xLegendTop, centerX = true)
    listOf(3 to nodes[0], 4 to nodes[2], 5 to nodes[4]).forEach { (i, n) ->
        val layout = measurer.measure(l[i], TextStyle(fontSize = 11.sp))
        text(measurer, l[i], left - 2f * inset - layout.size.width, gy(n.y), centerY = true)
    }
    text(measurer, "% display", inset, top - lineHeight - inset, centerY = true)
    text(measurer, if (view == FilmicMath.GraphView.LOOK) "EV scene" else "% camera", left + w / 2f,
        top + h + 2f * inset + lineHeight, centerX = true)
}

private fun DrawScope.drawRanges(p: FilmicParams, s: FilmicMath.Spline, labels: Boolean, measurer: TextMeasurer) {
    val r = FilmicMath.ranges(p, s)
    val inset = 4.dp.toPx()
    val lineHeight = measurer.measure("X", TextStyle(fontSize = 11.sp)).size.height.toFloat()
    val yDisplay = size.height / 3f + lineHeight
    val yScene = 2f * size.height / 3f + lineHeight
    val displayTop = yDisplay - lineHeight / 2f
    val displayBottom = displayTop + lineHeight
    val sceneTop = yScene - lineHeight / 2f
    val sceneBottom = sceneTop + lineHeight
    var columnLeft = inset
    if (labels) {
        val d = measurer.measure("display", TextStyle(fontSize = 11.sp))
        val sc = measurer.measure("scene", TextStyle(fontSize = 11.sp))
        text(measurer, "display", 0f, yDisplay, centerY = true)
        text(measurer, "(%)", d.size.width / 2f, displayTop - 4f * inset - lineHeight, centerX = true)
        text(measurer, "scene", 0f, yScene, centerY = true)
        text(measurer, "(EV)", sc.size.width / 2f, sceneBottom + 2f * inset, centerX = true)
        val ax = min(d.size.width, sc.size.width) / 2f
        drawLine(DarktableColors.graphFg, Offset(ax, yScene - lineHeight), Offset(ax, yDisplay + lineHeight + inset), 1.dp.toPx())
        columnLeft = max(d.size.width, sc.size.width) + inset
    }
    val columnRight = size.width - columnLeft - inset
    val ev = columnRight / r.maxDr
    val greyX = size.width - r.greyEv * ev - inset
    val dr = p[ModuleLayouts.FM_WHITE_SOURCE] - p[ModuleLayouts.FM_BLACK_SOURCE]
    // latitude quad (contrast expansion)
    val quad = Path().apply {
        moveTo(greyX + r.sceneLatBottom * ev, sceneTop)
        lineTo(greyX + r.sceneLatTop * ev, sceneTop)
        lineTo(greyX + r.displayLatTop * ev, displayBottom)
        lineTo(greyX + r.displayLatBottom * ev, displayBottom)
        close()
    }
    drawPath(quad, DarktableColors.graphBg)
    val displayStart = greyX - r.displayLlEv * ev
    for (i in 0 until ceil(r.displayDr).toInt()) {
        val shade = FilmicMath.displayShade(i)
        drawRect(Color(shade, shade, shade), Offset(displayStart + i * ev, displayTop), Size(ev, lineHeight))
        drawRect(FM_ORANGE, Offset(displayStart + i * ev, displayTop), Size(ev, lineHeight), style = Stroke(1.dp.toPx()))
    }
    drawLine(FM_ORANGE, Offset(greyX, displayBottom + 2f * inset), Offset(greyX, displayTop - 2f * inset), 2.dp.toPx())
    r.arrows.forEach { (i, displayEv) ->
        val shade = FilmicMath.sceneShade(i)
        val x = greyX + i * ev
        drawRect(Color(shade, shade, shade), Offset(x, sceneTop), Size(ev, lineHeight))
        drawRect(FM_ORANGE, Offset(x, sceneTop), Size(ev, lineHeight), style = Stroke(1.dp.toPx()))
        if (displayEv != null) {
            drawLine(FM_ORANGE, Offset(x, sceneTop), Offset(greyX + displayEv * ev, displayBottom), (if (i == 0) 2 else 1).dp.toPx())
        }
    }
    val black = p[ModuleLayouts.FM_BLACK_SOURCE]
    val white = p[ModuleLayouts.FM_WHITE_SOURCE]
    drawLine(FM_ORANGE, Offset(greyX + black * ev, sceneTop), Offset(greyX - r.displayRealBlackEv * ev, displayBottom), 2.dp.toPx())
    drawLine(FM_ORANGE, Offset(greyX + white * ev, sceneTop), Offset(greyX + r.displayHlEv * ev, displayBottom), 2.dp.toPx())
    val ticks = listOf(greyX - r.displayRealBlackEv * ev, greyX, greyX + r.displayHlEv * ev)
    ticks.forEach { x -> drawLine(FM_ORANGE, Offset(x, displayBottom), Offset(x, displayTop - 2f * inset), 2.dp.toPx()) }
    val sceneTicks = listOf(greyX + black * ev, greyX, greyX + white * ev)
    sceneTicks.forEach { x -> drawLine(FM_ORANGE, Offset(x, sceneBottom + 2f * inset), Offset(x, sceneTop), 2.dp.toPx()) }
    fun f1(v: Float) = String.format(java.util.Locale.ROOT, "%+.1f", v)
    fun f0(v: Float) = String.format(java.util.Locale.ROOT, "%.0f", v)
    listOf(f1(black), f1(0f), f1(white)).zip(sceneTicks).forEach { (t, x) -> text(measurer, t, x, sceneBottom + 2f * inset, centerX = true) }
    listOf(f0(p[ModuleLayouts.FM_BLACK_TARGET]), f0(p[ModuleLayouts.FM_GREY_TARGET]), f0(p[ModuleLayouts.FM_WHITE_TARGET])).zip(ticks)
        .forEach { (t, x) -> text(measurer, t, x, displayTop - 4f * inset - lineHeight, centerX = true) }
    if (dr <= 0f) return
}
