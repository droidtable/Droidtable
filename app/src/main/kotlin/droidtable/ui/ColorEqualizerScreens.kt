// SPDX-License-Identifier: GPL-3.0-or-later
package droidtable.ui

import android.graphics.Bitmap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import droidtable.storage.ModuleLayouts
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/*
 * The color equalizer card, laid out like desktop darktable 5.6.2 (colorequal.c gui_init/gui_update): the hue,
 * saturation and brightness tabs show the curve graph (hue-colored background, 8x8 grid, ground level, the curve with
 * the 8 nodes and their fill bars, the hue legend below) and the node placement slider; under it either the options
 * in a collapsible section (default) or, after desktop's middle-click (a long press on the graph here), the channel's
 * 8 node sliders, with the options moved into a fourth tab. Dragging a node vertically sets its slider; a double tap
 * resets the node under the finger, or all nodes when it is not on one. The math (colors, curve, hit test, value
 * mapping, tab contents) is in ColorEqualizerGeometry/ColorEqualizerLayout and JVM-tested in ColorEqualizerTest;
 * these composables only draw and wire, so they have no unit test of their own. Not ported: the color pickers next to
 * node placement and white level, and the mask visualization buttons (they need engine picker/mask display support).
 */

private val CE_TEXT = 13.sp
private val GRAPH_HEIGHT = 200.dp // desktop's plugins/darkroom/colorequal/graphheight default

@Composable
fun ColorEqualizerPanel(panel: ModulePanel, model: DarkroomViewModel, modifier: Modifier = Modifier) {
    val showSliders = model.colorEqualizerSliders
    val page = panel.page ?: ColorEqualizerLayout.CHANNELS.first()
    val channel = if (page in ColorEqualizerLayout.CHANNELS) page else model.colorEqualizerChannel
    val content = ColorEqualizerLayout.content(page, showSliders)
    val slider = { f: ModuleLayouts.Field -> panel.sliders.first { it.field == f } }
    var entering by remember { mutableStateOf<String?>(null) }
    panel.sliders.firstOrNull { it.field.id == entering }?.let { s ->
        ModuleValueDialog(s, onSet = { model.setSlider(s.field.id, it, panel.instance); entering = null }, onDismiss = { entering = null })
    }
    @Composable
    fun bauhaus(s: SliderModel, label: String, gradient: List<Pair<Float, Color>>? = null, origin: Float = 0f) {
        val f = s.field
        // a drag only shows its value; the edit (and the preview recompute) happens on release
        var dragValue by remember(f.id) { mutableStateOf<Float?>(null) }
        val shown = dragValue?.let { s.showing(it) } ?: s
        val display = shown.value * f.displayScale + f.displayOffset
        BauhausSlider(
            label = label, value = shown.value, range = shown.range,
            valueText = BauhausSliderGeometry.format(
                display, f.decimals, ColorEqualizerLayout.unit(f),
                f.min * f.displayScale + f.displayOffset, f.max * f.displayScale + f.displayOffset,
            ),
            enabled = s.enabled, onValueChange = { model.setSlider(f.id, it, panel.instance) },
            onValueDrag = { dragValue = it },
            onDragEnd = {
                dragValue?.let { model.setSlider(f.id, it, panel.instance) }
                dragValue = null
            },
            modifier = Modifier.padding(horizontal = 8.dp), onValueClick = { entering = f.id },
            gradient = gradient, origin = origin,
        )
    }

    Column(modifier.background(DarktableColors.pluginBg).padding(vertical = 4.dp)) {
        if (content.graph) {
            ColorEqualizerGraph(panel, model, channel)
            bauhaus(slider(ModuleLayouts.CE_HUE_SHIFT), "node placement")
        }
        content.nodeSliders?.let { ch ->
            val hueShift = slider(ModuleLayouts.CE_HUE_SHIFT).value
            ModuleLayouts.ceNodes(ch).forEachIndexed { k, f ->
                val stops = remember(ch, k, hueShift) {
                    ColorEqualizerGeometry.sliderStops(ch, k, hueShift).map { (p, c) -> p to Color(c[0], c[1], c[2]) }
                }
                bauhaus(slider(f), ModuleLayouts.CE_NODE_NAMES[k], stops, origin = if (ch == "hue") 0f else 1f)
            }
        }
        if (content.options) {
            val baseId = panel.id.substringBefore('#')
            val revision = model.sectionRevision // subscribe to section toggles
            val collapsed = content.optionsCollapsible && model.isSectionCollapsed(baseId, DarkroomModel.CE_OPTIONS_SECTION)
            if (content.optionsCollapsible) {
                Row(
                    Modifier.fillMaxWidth().clickable { model.toggleSection(baseId, DarkroomModel.CE_OPTIONS_SECTION) }
                        .padding(horizontal = 8.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(if (collapsed) "\u25B8" else "\u25BE", Modifier.padding(end = 6.dp), color = DarktableColors.bauhausFg)
                    Text("options", fontSize = CE_TEXT, color = DarktableColors.bauhausFg)
                }
            }
            if (!collapsed) {
                val useFilter = slider(ModuleLayouts.CE_USE_FILTER).value >= 0.5f
                OPTIONS.filter { ColorEqualizerLayout.optionVisible(it, channel, useFilter) }.forEach { f ->
                    val s = slider(f)
                    if (f.toggle) {
                        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                f.label.lowercase(), Modifier.weight(1f), fontSize = CE_TEXT,
                                color = if (s.enabled) DarktableColors.bauhausFg else DarktableColors.bauhausFg.copy(alpha = 0.4f),
                            )
                            Checkbox(
                                checked = s.value >= 0.5f, enabled = s.enabled,
                                onCheckedChange = { model.setSlider(f.id, if (it) 1f else 0f, panel.instance) },
                                colors = CheckboxDefaults.colors(
                                    checkedColor = DarktableColors.bauhausFill, uncheckedColor = DarktableColors.bauhausFg,
                                    checkmarkColor = DarktableColors.pluginBg,
                                ),
                            )
                        }
                    } else {
                        bauhaus(s, f.label.lowercase())
                    }
                }
            }
        }
    }
}

/** The options in desktop's order. */
private val OPTIONS = listOf(
    ModuleLayouts.CE_WHITE_LEVEL, ModuleLayouts.CE_SMOOTHING_HUE, ModuleLayouts.CE_USE_FILTER,
    ModuleLayouts.CE_CHROMA_SIZE, ModuleLayouts.CE_THRESHOLD, ModuleLayouts.CE_CONTRAST, ModuleLayouts.CE_PARAM_SIZE,
)

/**
 * The graph: background of [channel] (computed off the main thread, at up to 512 px wide and scaled, since it is a
 * smooth gradient), grid, ground level, curve, nodes and the hue legend, with the node drag and double-tap reset.
 */
@Composable
private fun ColorEqualizerGraph(panel: ModulePanel, model: DarkroomViewModel, channel: String) {
    val slider = { f: ModuleLayouts.Field -> panel.sliders.first { it.field == f } }
    val nodes = ModuleLayouts.ceNodes(channel).map(slider)
    // a node being dragged: its value until the finger lifts, then one edit (and one preview render)
    var dragNode by remember { mutableStateOf<Pair<Int, Float>?>(null) }
    val values = nodes.mapIndexed { k, n -> dragNode?.takeIf { it.first == k }?.second ?: n.value }
    val smoothing = slider(ModuleLayouts.CE_SMOOTHING_HUE).value
    val hueShift = slider(ModuleLayouts.CE_HUE_SHIFT).value
    val enabled = nodes.all { it.enabled }
    val curve = remember(channel, values, smoothing, hueShift) {
        ColorEqualizerGeometry.curve(channel, values, smoothing, hueShift)
    }
    val legend = remember {
        ColorEqualizerGeometry.legendStops().map { (p, c) -> p to Color(c[0], c[1], c[2]) }
    }
    var graphSize by remember { mutableStateOf(IntSize.Zero) }
    val backgrounds = remember { mutableStateMapOf<Pair<String, IntSize>, ImageBitmap>() }
    val bgSize = if (graphSize.width > 0) {
        val w = minOf(graphSize.width, 512)
        IntSize(w, maxOf(2, graphSize.height * w / graphSize.width))
    } else IntSize.Zero
    LaunchedEffect(channel, bgSize) {
        if (bgSize.width < 2 || backgrounds.containsKey(channel to bgSize)) return@LaunchedEffect
        val bitmap = withContext(Dispatchers.Default) {
            val pixels = ColorEqualizerGeometry.background(channel, bgSize.width, bgSize.height)
            Bitmap.createBitmap(pixels, bgSize.width, bgSize.height, Bitmap.Config.ARGB_8888).asImageBitmap()
        }
        backgrounds[channel to bgSize] = bitmap
    }
    var selected by remember { mutableIntStateOf(0) }
    var onNode by remember { mutableStateOf(false) }
    val currentCurve by rememberUpdatedState(curve)
    val currentNodes by rememberUpdatedState(nodes)
    val currentChannel by rememberUpdatedState(channel)

    Canvas(
        Modifier.fillMaxWidth().height(GRAPH_HEIGHT)
            .semantics { contentDescription = "color equalizer $channel graph" }
            .pointerInput(enabled) {
                if (!enabled) return@pointerInput
                val inset = 4.dp.toPx()
                val epsilon = 20.dp.toPx() // desktop: 10 px for a mouse pointer; wider for a finger
                fun hit(x: Float, y: Float, graphHeight: Float) {
                    val pts = currentCurve.nodes
                    val w = size.width.toFloat()
                    selected = ColorEqualizerGeometry.nodeAt(x, pts[0].first * w, pts[1].first * w)
                    onNode = ColorEqualizerGeometry.onNode(y - inset, pts[selected].second * graphHeight, epsilon)
                }
                detectTapGestures(
                    onDoubleTap = {
                        val gh = graphHeight(size.height.toFloat(), inset)
                        hit(it.x, it.y, gh)
                        val reset = ColorEqualizerGeometry.resetValue(currentChannel)
                        if (onNode) model.setSlider(currentNodes[selected].field.id, reset, panel.instance)
                        else currentNodes.forEach { n -> model.setSlider(n.field.id, reset, panel.instance) }
                        onNode = false
                    },
                    onLongPress = {
                        // not on a node: a finger resting on one is the start of a slow drag
                        hit(it.x, it.y, graphHeight(size.height.toFloat(), inset))
                        if (!onNode) model.toggleColorEqualizerSliders()
                    },
                )
            }
            .pointerInput(enabled) {
                if (!enabled) return@pointerInput
                val inset = 4.dp.toPx()
                val epsilon = 20.dp.toPx()
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val gh = graphHeight(size.height.toFloat(), inset)
                    val pts = currentCurve.nodes
                    val w = size.width.toFloat()
                    selected = ColorEqualizerGeometry.nodeAt(down.position.x, pts[0].first * w, pts[1].first * w)
                    onNode = ColorEqualizerGeometry.onNode(down.position.y - inset, pts[selected].second * gh, epsilon)
                    if (!onNode) return@awaitEachGesture
                    val field = currentNodes[selected].field.id
                    val node = selected
                    drag(down.id) { change ->
                        change.consume()
                        dragNode = node to ColorEqualizerGeometry.valueAt(currentChannel, (change.position.y - inset) / gh)
                    }
                    dragNode?.let { (_, value) -> model.setSlider(field, value, panel.instance) }
                    dragNode = null
                    onNode = false // no hover on a touch screen: the highlight ends with the touch
                }
            },
    ) {
        val inset = 4.dp.toPx()
        val lineHeight = 9.dp.toPx()
        val w = size.width
        val gh = graphHeight(size.height, inset)
        if (graphSize != IntSize(w.toInt(), gh.toInt())) graphSize = IntSize(w.toInt(), gh.toInt())
        // the hue legend under the graph
        drawRect(Brush.horizontalGradient(*legend.toTypedArray(), startX = 0f, endX = w), Offset(0f, gh + 2 * inset), Size(w, lineHeight))
        translate(0f, inset) {
            val bg = backgrounds[channel to bgSize]
            if (bg != null) {
                drawImage(bg, dstOffset = IntOffset.Zero, dstSize = IntSize(w.toInt(), gh.toInt()))
            } else {
                drawRect(DarktableColors.graphBg, size = Size(w, gh))
            }
            clipRect(0f, 0f, w, gh) {
                val thin = 0.5.dp.toPx()
                for (k in 1 until 8) {
                    drawLine(DarktableColors.graphBorder, Offset(k / 8f * w, 0f), Offset(k / 8f * w, gh), thin, StrokeCap.Round)
                    drawLine(DarktableColors.graphBorder, Offset(0f, k / 8f * gh), Offset(w, k / 8f * gh), thin, StrokeCap.Round)
                }
                drawLine(DarktableColors.graphFg, Offset(0f, 0.5f * gh), Offset(w, 0.5f * gh), 1.dp.toPx())
                val path = Path()
                curve.points.forEachIndexed { i, (x, y) -> if (i == 0) path.moveTo(x * w, y * gh) else path.lineTo(x * w, y * gh) }
                drawPath(path, DarktableColors.graphFg, style = Stroke(2.dp.toPx()))
                curve.nodes.forEachIndexed { k, (x, y) ->
                    val xn = x * w
                    val yn = y * gh
                    drawLine(DarktableColors.bauhausFill, Offset(xn, 0.5f * gh), Offset(xn, yn), 6.dp.toPx())
                    val r = 4.dp.toPx()
                    drawCircle(
                        if (onNode && selected == k % ColorEqualizerGeometry.NODES) DarktableColors.graphFg else DarktableColors.graphBg,
                        r, Offset(xn, yn),
                    )
                    drawCircle(DarktableColors.graphFg, r, Offset(xn, yn), style = Stroke(3.dp.toPx()))
                }
            }
        }
    }
}

/** desktop: the graph leaves the text line height plus two insets for the legend, and one inset on top. */
private fun androidx.compose.ui.unit.Density.graphHeight(total: Float, inset: Float): Float =
    total - (9.dp.toPx() + 2 * inset) - inset
