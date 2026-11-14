// SPDX-License-Identifier: GPL-3.0-or-later
package darkdroid.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import darkdroid.storage.ColorHarmonizerMath
import darkdroid.storage.ModuleLayouts
import darkdroid.R

/*
 * The color harmonizer card, laid out like desktop darktable 5.6.2 (colorharmonizer.c gui_init/gui_changed): the
 * harmony rule combobox, the anchor hue slider (RYB wheel degrees, rainbow track, picker quad) or — in custom mode
 * — the node count slider and one swatch+hue-slider row per node, the read-only swatch row for the named rules,
 * then pull strength, pull width, neutral color protection, smoothing, and the collapsible "saturation" section with
 * one gray→color slider per node. The colors and node geometry are in ColorHarmonizerGeometry/ColorHarmonizerMath
 * (JVM-tested); these composables only draw and wire. Not ported: the vectorscope sync row and the auto-detect
 * button (they need the engine's preview histogram); the RYB vectorscope in the scope panel shows the harmony
 * guide instead and dragging on the wheel sets the anchor hue.
 */

private val CH_TEXT = 13.sp

@Composable
fun ColorHarmonizerPanel(panel: ModulePanel, model: DarkroomViewModel, modifier: Modifier = Modifier) {
    val slider = { f: ModuleLayouts.Field -> panel.sliders.first { it.field == f } }
    var entering by remember { mutableStateOf<String?>(null) }
    panel.sliders.firstOrNull { it.field.id == entering }?.let { s ->
        ModuleValueDialog(s, onSet = { model.setSlider(s.field.id, it, panel.instance); entering = null }, onDismiss = { entering = null })
    }

    /** A bauhaus slider with an optional track gradient and picker quad; drags commit on release. */
    @Composable
    fun bauhaus(s: SliderModel, label: String, gradient: List<Pair<Float, Color>>? = null, picker: Boolean = false) {
        val f = s.field
        var dragValue by remember(f.id, panel.instance) { mutableStateOf<Float?>(null) }
        val shown = dragValue?.let { s.showing(it) } ?: s
        val display = shown.value * f.displayScale + f.displayOffset
        BauhausSlider(
            label = label, value = shown.value, range = shown.range,
            valueText = BauhausSliderGeometry.format(
                display, f.decimals, if (f.ucsHue) "°" else "", f.min * f.displayScale + f.displayOffset, f.max * f.displayScale + f.displayOffset,
            ),
            enabled = s.enabled, onValueChange = { model.setSlider(f.id, it, panel.instance) },
            onValueDrag = { dragValue = it },
            onDragEnd = {
                dragValue?.let { model.setSlider(f.id, it, panel.instance) }
                dragValue = null
            },
            modifier = Modifier.padding(horizontal = 8.dp), onValueClick = { entering = f.id },
            gradient = gradient,
            quad = if (picker) {
                {
                    IconButton(onClick = { model.openAutoPickEditor(f.id, panel.instance) }, enabled = s.enabled) {
                        Icon(painterResource(R.drawable.ic_pipette), "Auto ${f.label}: pick a hue from the image")
                    }
                }
            } else null,
        )
    }

    @Composable
    fun swatch(ucs: Float, modifier: Modifier = Modifier) {
        val rgb = remember(ucs) { ColorHarmonizerGeometry.swatchColor(ucs) }
        Box(modifier.size(24.dp).background(Color(rgb[0], rgb[1], rgb[2])))
    }

    val rule = slider(ModuleLayouts.CH_RULE)
    val isCustom = Math.round(rule.value) == ColorHarmonizerMath.RULE_CUSTOM
    val nodes = remember(panel.sliders.map { it.value to it.visible }) { ColorHarmonizerGeometry.panelNodes(panel) }

    Column(modifier.background(DarktableColors.pluginBg).padding(vertical = 4.dp)) {
        // the harmony rule combobox (dt_bauhaus_combobox_from_params "rule")
        val choices = ModuleLayouts.CH_RULE.choices!!
        var ruleOpen by remember { mutableStateOf(false) }
        Column(Modifier.fillMaxWidth().padding(horizontal = 8.dp)) {
            Text(ModuleLayouts.CH_RULE.label.lowercase(), fontSize = CH_TEXT, color = DarktableColors.bauhausFg)
            Box {
                OutlinedButton({ ruleOpen = true }, Modifier.fillMaxWidth(), enabled = rule.enabled) {
                    Text(
                        choices.getOrNull(choices.indices.firstOrNull { rule.field.choiceValue(it) == Math.round(rule.value) } ?: -1) ?: "unknown",
                        Modifier.weight(1f), color = DarktableColors.bauhausFg, fontSize = CH_TEXT,
                    )
                    Text("▾", color = DarktableColors.bauhausFg)
                }
                DropdownMenu(expanded = ruleOpen, onDismissRequest = { ruleOpen = false }) {
                    choices.forEachIndexed { i, label ->
                        DropdownMenuItem(
                            text = { Text(label) },
                            onClick = { ruleOpen = false; model.setSlider(ModuleLayouts.CH_RULE.id, rule.field.choiceValue(i).toFloat(), panel.instance) },
                        )
                    }
                }
            }
        }

        if (!isCustom) {
            // anchor hue slider with the RYB rainbow track and the color-picker quad
            val anchor = slider(ModuleLayouts.CH_ANCHOR)
            if (anchor.visible) {
                val stops = remember { ColorHarmonizerGeometry.hueStops(0f, 360f, anchor.range).map { (p, c) -> p to Color(c[0], c[1], c[2]) } }
                bauhaus(anchor, "anchor hue", stops, picker = true)
            }
            // the read-only swatches row of the rule's nodes
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp),
                horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                nodes.forEach { node -> swatch(node) }
            }
        } else {
            // node count slider, then one swatch + hue slider row per active node
            val numNodes = slider(ModuleLayouts.CH_NUM_NODES)
            if (numNodes.visible) bauhaus(numNodes, "nodes")
            ModuleLayouts.CH_CUSTOM_HUE.forEachIndexed { i, f ->
                val s = slider(f)
                if (!s.visible) return@forEachIndexed
                val stops = remember(i) { ColorHarmonizerGeometry.hueStops(0f, 360f, s.range).map { (p, c) -> p to Color(c[0], c[1], c[2]) } }
                val nodeUcs = nodes.getOrNull(i) ?: 0f
                Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    swatch(nodeUcs, Modifier.padding(end = 6.dp))
                    Box(Modifier.weight(1f)) { bauhaus(s, "hue ${i + 1}", stops, picker = true) }
                }
            }
        }

        listOf(ModuleLayouts.CH_PULL_STRENGTH, ModuleLayouts.CH_PULL_WIDTH, ModuleLayouts.CH_NEUTRAL_PROTECTION, ModuleLayouts.CH_SMOOTHING)
            .forEach { f -> bauhaus(slider(f), f.label.lowercase()) }

        // the collapsible "saturation" section with one slider per node, gray→node color
        val baseId = panel.id.substringBefore('#')
        val revision = model.sectionRevision // subscribe to section toggles
        val collapsed = model.isSectionCollapsed(baseId, ModuleLayouts.CH_SAT_SECTION)
        Row(
            Modifier.fillMaxWidth().clickable { model.toggleSection(baseId, ModuleLayouts.CH_SAT_SECTION) }
                .padding(horizontal = 8.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(if (collapsed) "▸" else "▾", Modifier.padding(end = 6.dp), color = DarktableColors.bauhausFg)
            Text(ModuleLayouts.CH_SAT_SECTION, fontSize = CH_TEXT, color = DarktableColors.bauhausFg)
        }
        if (!collapsed) {
            ModuleLayouts.CH_SATURATION.forEachIndexed { i, f ->
                val s = slider(f)
                if (!s.visible) return@forEachIndexed
                val nodeUcs = nodes.getOrNull(i) ?: 0f
                val stops = remember(nodeUcs, i) {
                    ColorHarmonizerGeometry.satStops(nodeUcs, f.min, f.max, s.range).map { (p, c) -> p to Color(c[0], c[1], c[2]) }
                }
                bauhaus(s, f.label.lowercase(), stops)
            }
        }
    }
}
