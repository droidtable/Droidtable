// SPDX-License-Identifier: GPL-3.0-or-later
package droidtable.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import droidtable.R
import droidtable.storage.ModuleLayouts
import droidtable.storage.ModuleLayouts.Field

/*
 * The AgX card, laid out like desktop darktable 5.6.2 (agx.c gui_init) on its two notebook pages (the card's
 * "settings" / "primaries" tabs): the input exposure range with the white/black pickers, dynamic range scaling,
 * "auto tune levels" and the camera button ("read exposure"); the basic curve parameters with the pivot pickers and
 * the toe/shoulder warnings; the collapsible "show curve" graph, "advanced curve parameters" and "look" sections; and
 * on the primaries page the base primaries, "disable adjustments", the "reset primaries" menu, the colored
 * before/after tone mapping sliders, "reverse all" and "set from above". Everything computed is in AgxMath /
 * AgxPanelLayout / AgxPicks (JVM-tested); Compose UI cannot run as a JVM test, so these composables only draw and
 * wire. Desktop's optional "curve" tab (conf enable_curve_tab, off by default) is not offered.
 */

private val AGX_TEXT = 13.sp
private val AGX_WARNING_COLOR = Color(0xFFBF8000) // cairo (0.75, 0.5, 0): agx.c's curve warnings
private val AGX_ACTIVE = Color(0xFFE6E6E6)

@Composable
fun AgxPanel(panel: ModulePanel, model: DarkroomViewModel, modifier: Modifier = Modifier) {
    val params = model.agxParams(panel.id) ?: return
    val tone = remember(panel.sliders.map { it.value }) { AgxMath.toneMapping(params) }
    val sliders = panel.sliders.associateBy { it.field }
    val baseId = panel.id.substringBefore('#')
    val revision = model.sectionRevision // subscribe to section toggles
    var entering by remember { mutableStateOf<SliderModel?>(null) }
    entering?.let { s ->
        ModuleValueDialog(s, onSet = { model.setSlider(s.field.id, it, panel.instance); entering = null }, onDismiss = { entering = null })
    }
    val adjustable = !params.on(ModuleLayouts.AGX_DISABLE_PRIMARIES)

    @Composable
    fun label(text: String) {
        Text(text, Modifier.fillMaxWidth().padding(start = 8.dp, end = 8.dp, top = 10.dp, bottom = 2.dp),
            fontSize = AGX_TEXT, color = DarktableColors.bauhausFg.copy(alpha = 0.75f))
    }

    @Composable
    fun slider(s: SliderModel, picker: AgxMath.Picker?) {
        val f = AgxPanelLayout.displayField(s.field, params)
        val shownModel = SliderModel(f, s.value, s.enabled, s.visible, s.hiddenChoices, s.instance, s.label)
        var dragValue by remember(f.id, panel.instance) { mutableStateOf<Float?>(null) }
        val shown = dragValue?.let { shownModel.showing(it) } ?: shownModel
        val stops = remember(f.id) { AgxPanelLayout.trackStops(f)?.map { (p, c) -> p to Color(c[0], c[1], c[2]) } }
        val warning = AgxPanelLayout.warning(f, tone)
        var showWarning by remember(f.id) { mutableStateOf(false) }
        BauhausSlider(
            label = f.label.lowercase(), value = shown.value, range = shown.range,
            valueText = AgxPanelLayout.valueText(f, shown.value), enabled = s.enabled,
            onValueChange = { model.setSlider(f.id, it, panel.instance) },
            onValueDrag = { dragValue = it },
            onDragEnd = {
                dragValue?.let { model.setSlider(f.id, it, panel.instance) }
                dragValue = null
            },
            modifier = Modifier.padding(horizontal = 8.dp), onValueClick = { entering = shownModel },
            gradient = stops,
            quad = when {
                warning != null -> {
                    {
                        IconButton(onClick = { showWarning = !showWarning }, modifier = Modifier.size(40.dp)) {
                            Text("\u26A0", color = AGX_WARNING_COLOR, fontSize = 18.sp)
                        }
                    }
                }
                picker != null -> {
                    {
                        IconButton(onClick = { model.openAgxPick(panel.id, picker) }, enabled = s.enabled, modifier = Modifier.size(40.dp)) {
                            Icon(painterResource(R.drawable.ic_pipette), "Pick ${f.label.lowercase()} from the image", Modifier.size(20.dp))
                        }
                    }
                }
                else -> null
            },
        )
        if (warning != null && showWarning) {
            Text(warning, Modifier.padding(horizontal = 8.dp), fontSize = 12.sp, color = AGX_WARNING_COLOR)
        }
    }

    @Composable
    fun toggle(s: SliderModel, trailing: (@Composable () -> Unit)? = null) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(s.field.label.lowercase(), Modifier.weight(1f), fontSize = AGX_TEXT, color = DarktableColors.bauhausFg)
            trailing?.invoke()
            Switch(checked = s.value >= 0.5f, onCheckedChange = { model.setSlider(s.field.id, if (it) 1f else 0f, panel.instance) }, enabled = s.enabled)
        }
    }

    @Composable
    fun combo(s: SliderModel) {
        val choices = s.field.choices!!
        var open by remember { mutableStateOf(false) }
        Column(Modifier.fillMaxWidth().padding(horizontal = 8.dp)) {
            Text(s.field.label.lowercase(), fontSize = AGX_TEXT, color = DarktableColors.bauhausFg)
            Box {
                OutlinedButton({ open = true }, Modifier.fillMaxWidth(), enabled = s.enabled) {
                    Text(choices.getOrNull(Math.round(s.value)) ?: "unknown", Modifier.weight(1f), color = DarktableColors.bauhausFg, fontSize = AGX_TEXT)
                    Text("\u25BE", color = DarktableColors.bauhausFg)
                }
                DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                    choices.forEachIndexed { i, text ->
                        DropdownMenuItem(text = { Text(text) }, onClick = { open = false; model.setSlider(s.field.id, i.toFloat(), panel.instance) })
                    }
                }
            }
        }
    }

    val rows = AgxPanelLayout.rows(panel.page)
    val sections = AgxPanelLayout.sectionsOf(rows)
    Column(modifier.background(DarktableColors.pluginBg).padding(vertical = 4.dp)) {
        rows.forEachIndexed { index, row ->
            val section = sections[index]
            if (section != null && model.isSectionCollapsed(baseId, section)) return@forEachIndexed
            when (row) {
                is AgxPanelLayout.Row.Label -> if (panel.page != ModuleLayouts.AGX_PAGE_PRIMARIES || adjustable) label(row.text)
                is AgxPanelLayout.Row.Section -> {
                    val collapsed = model.isSectionCollapsed(baseId, row.title)
                    Row(
                        Modifier.fillMaxWidth().clickable { model.toggleSection(baseId, row.title) }
                            .padding(horizontal = 8.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(row.title, Modifier.weight(1f), fontSize = AGX_TEXT, color = DarktableColors.bauhausFg)
                        Text(if (collapsed) "\u25B8" else "\u25BE", color = DarktableColors.bauhausFg)
                    }
                }
                is AgxPanelLayout.Row.Slider -> sliders[row.field]?.takeIf { it.visible }?.let { slider(it, row.picker) }
                is AgxPanelLayout.Row.Toggle -> sliders[row.field]?.takeIf { it.visible }?.let { toggle(it) }
                is AgxPanelLayout.Row.Combo -> sliders[row.field]?.takeIf { it.visible }?.let { combo(it) }
                AgxPanelLayout.Row.AutoTune -> Row(
                    Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("auto tune levels", Modifier.weight(1f), fontSize = AGX_TEXT, color = DarktableColors.bauhausFg)
                    IconButton(onClick = { model.openAgxPick(panel.id, AgxMath.Picker.AUTO_TUNE) }, enabled = panel.available) {
                        Icon(painterResource(R.drawable.ic_pipette), "Auto tune levels: set black and white relative exposure from a region", Modifier.size(20.dp))
                    }
                    IconButton(onClick = { model.agxReadExposure(panel.id) }, enabled = panel.available) {
                        Icon(painterResource(R.drawable.ic_camera), "Read exposure from metadata and exposure module", Modifier.size(20.dp))
                    }
                }
                AgxPanelLayout.Row.Graph -> AgxCurveGraph(tone, Modifier.fillMaxWidth().height(200.dp).padding(horizontal = 8.dp))
                AgxPanelLayout.Row.ResetPrimaries -> if (adjustable) {
                    var open by remember { mutableStateOf(false) }
                    Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text("reset primaries", Modifier.weight(1f), fontSize = AGX_TEXT, color = DarktableColors.bauhausFg)
                        Box {
                            IconButton(onClick = { open = true }, enabled = panel.available) {
                                Icon(painterResource(R.drawable.ic_styles), "Reset primaries to a predefined configuration", Modifier.size(20.dp))
                            }
                            DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                                AgxMath.PrimariesPreset.entries.forEach { preset ->
                                    DropdownMenuItem(text = { Text(preset.label) }, onClick = { open = false; model.agxResetPrimaries(panel.id, preset) })
                                }
                            }
                        }
                    }
                }
                AgxPanelLayout.Row.ReverseAll -> sliders[ModuleLayouts.AGX_REVERSE_ALL]?.takeIf { it.visible }?.let { s ->
                    toggle(s) {
                        OutlinedButton(
                            { model.agxSetFromAbove(panel.id) }, Modifier.padding(end = 8.dp),
                            enabled = s.enabled && s.value < 0.5f,
                        ) { Text("set from above", fontSize = 12.sp, color = DarktableColors.bauhausFg) }
                    }
                }
            }
        }
    }
}

/** agx.c `_agx_draw_curve`: the tone curve over the log-encoded input with the EV and linear-output guides. */
@Composable
private fun AgxCurveGraph(t: AgxMath.ToneMapping, modifier: Modifier) {
    val measurer = rememberTextMeasurer()
    val style = TextStyle(fontSize = 11.sp, color = DarktableColors.graphFg)
    Canvas(modifier) {
        val inset = 4.dp.toPx()
        val lineHeight = measurer.measure("X", style).size.height.toFloat()
        val left = 3f * lineHeight + 2f * inset
        val bottom = 2f * lineHeight + 2f * inset
        val top = inset + 0.5f * lineHeight
        val w = size.width - inset - left
        val h = size.height - bottom - top
        if (w <= 0f || h <= 0f) return@Canvas
        fun gx(x: Float) = left + x * w
        fun gy(y: Float) = top + h - y * h
        drawRect(DarktableColors.graphBg, Offset(left, top), Size(w, h))
        drawRect(DarktableColors.graphBorder, Offset(left, top), Size(w, h), style = Stroke(0.5.dp.toPx()))
        drawLine(DarktableColors.graphBorder.copy(alpha = 0.5f), Offset(gx(0f), gy(0f)), Offset(gx(1f), gy(1f)))
        val dash = PathEffect.dashPathEffect(floatArrayOf(4.dp.toPx(), 4.dp.toPx()))
        val guide = DarktableColors.graphFg.copy(alpha = 0.4f)
        AgxMath.LINEAR_GUIDES.forEach { linear ->
            val y = gy(AgxMath.guideY(linear, t))
            drawLine(guide, Offset(gx(0f), y), Offset(gx(1f), y), strokeWidth = 0.5.dp.toPx(), pathEffect = dash)
            val text = measurer.measure("%.0f%%".format(100f * linear), style)
            val ly = (y - text.size.height / 2f).coerceIn(top - text.size.height / 2f, top + h - text.size.height / 2f)
            drawText(text, topLeft = Offset(left - text.size.width - inset / 2f, ly))
        }
        AgxMath.evGuides(t).forEach { (ev, labeled) ->
            val x = gx(AgxMath.evX(ev, t))
            drawLine(guide, Offset(x, gy(0f)), Offset(x, gy(1f)), strokeWidth = 0.5.dp.toPx(), pathEffect = dash)
            if (labeled) {
                val text = measurer.measure("$ev", style)
                val lx = (x - text.size.width / 2f).coerceIn(left - text.size.width / 2f, left + w - text.size.width / 2f)
                drawText(text, topLeft = Offset(lx, top + h + inset / 2f))
            }
        }
        val steps = 200
        fun curve(from: Int, to: Int, color: Color) {
            val path = Path()
            for (k in from..to) {
                val x = k.toFloat() / steps
                val p = Offset(gx(x), gy(AgxMath.applyCurve(x, t)))
                if (k == from) path.moveTo(p.x, p.y) else path.lineTo(p.x, p.y)
            }
            drawPath(path, color, style = Stroke(2.dp.toPx()))
        }
        curve(0, steps, DarktableColors.graphFg)
        if (t.needConvexToe) curve(0, kotlin.math.ceil(t.toeTransitionX * steps).toInt(), AGX_WARNING_COLOR)
        if (t.needConcaveShoulder) curve(kotlin.math.floor(t.shoulderTransitionX * steps).toInt(), steps, AGX_WARNING_COLOR)
        val r = 4.dp.toPx()
        clipRect(left - r, top - r, left + w + r, top + h + r) {
            points(t, r, ::gx, ::gy)
        }
    }
}

private fun DrawScope.points(t: AgxMath.ToneMapping, r: Float, gx: (Float) -> Float, gy: (Float) -> Float) {
    listOf(
        t.toeTransitionX to t.toeTransitionY, t.shoulderTransitionX to t.shoulderTransitionY, t.pivotX to t.pivotY,
    ).forEach { (x, y) -> drawCircle(AGX_ACTIVE, r, Offset(gx(x), gy(y))) }
}
