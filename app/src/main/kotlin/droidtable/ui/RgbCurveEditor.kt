// SPDX-License-Identifier: GPL-3.0-or-later
package droidtable.ui

import droidtable.storage.ModuleLayouts
import kotlin.math.cbrt

/**
 * The params of darktable 5.6.2's rgb curve (rgbcurve v1): the nodes `x[3][20]`/`y[3][20]` (R, G, B; in the linked
 * mode only R is used), the node counts, the interpolation types, the mode ([autoscale]), "compensate middle gray"
 * and "preserve colors". Read from and written back through the [ModuleLayouts.RGB_CURVE] fields.
 */
class RgbCurveParams(
    val x: Array<FloatArray>,
    val y: Array<FloatArray>,
    val numNodes: IntArray,
    val type: IntArray,
    var autoscale: Int,
    var compensate: Boolean,
    var preserve: Int,
) {
    fun copy() = RgbCurveParams(
        Array(CHANNELS) { x[it].copyOf() }, Array(CHANNELS) { y[it].copyOf() }, numNodes.copyOf(), type.copyOf(),
        autoscale, compensate, preserve,
    )

    /** The value of [f] (one of [ModuleLayouts.RGB_CURVE]) in these params. */
    operator fun get(f: ModuleLayouts.Field): Float = when (f) {
        ModuleLayouts.RC_AUTOSCALE -> autoscale.toFloat()
        ModuleLayouts.RC_COMPENSATE -> if (compensate) 1f else 0f
        ModuleLayouts.RC_PRESERVE -> preserve.toFloat()
        in ModuleLayouts.RC_NUM_NODES -> numNodes[ModuleLayouts.RC_NUM_NODES.indexOf(f)].toFloat()
        in ModuleLayouts.RC_TYPE -> type[ModuleLayouts.RC_TYPE.indexOf(f)].toFloat()
        else -> {
            val i = f.offset / 8
            if (f.offset % 8 == 0) x[i / MAX_NODES][i % MAX_NODES] else y[i / MAX_NODES][i % MAX_NODES]
        }
    }

    /** The fields whose value differs from [before], with this value, in [ModuleLayouts.RGB_CURVE] order. */
    fun changes(before: RgbCurveParams): List<Pair<ModuleLayouts.Field, Float>> =
        ModuleLayouts.RGB_CURVE.filter { get(it) != before[it] }.map { it to get(it) }

    /** The nodes of [ch] in use (x, y). */
    fun nodes(ch: Int): Pair<FloatArray, FloatArray> = x[ch].copyOf(numNodes[ch]) to y[ch].copyOf(numNodes[ch])

    override fun equals(other: Any?): Boolean = other is RgbCurveParams && changes(other).isEmpty()
    override fun hashCode(): Int = ModuleLayouts.RGB_CURVE.fold(0) { h, f -> 31 * h + get(f).hashCode() }

    companion object {
        const val CHANNELS = ModuleLayouts.RC_CHANNELS
        const val MAX_NODES = ModuleLayouts.RC_MAX_NODES

        fun read(value: (ModuleLayouts.Field) -> Float) = RgbCurveParams(
            Array(CHANNELS) { c -> FloatArray(MAX_NODES) { k -> value(ModuleLayouts.RC_X[c][k]) } },
            Array(CHANNELS) { c -> FloatArray(MAX_NODES) { k -> value(ModuleLayouts.RC_Y[c][k]) } },
            IntArray(CHANNELS) { c -> Math.round(value(ModuleLayouts.RC_NUM_NODES[c])) },
            IntArray(CHANNELS) { c -> Math.round(value(ModuleLayouts.RC_TYPE[c])) },
            Math.round(value(ModuleLayouts.RC_AUTOSCALE)),
            value(ModuleLayouts.RC_COMPENSATE) >= 0.5f,
            Math.round(value(ModuleLayouts.RC_PRESERVE)),
        )

        /** rgbcurve.c init: the module's default params. */
        fun defaults() = read { it.neutral }
    }
}

/**
 * rgbcurve.c's GUI logic that is not pointer handling: the mode and "compensate middle gray" cascades of gui_changed,
 * the interpolation combobox, the "create curve" picker (color_picker_apply) and the values the "show color" picker
 * draws (picker_scale). The work profile's middle-gray compensation (dt_ioppr_compensate_middle_grey: gray RGB to Lab
 * L / 100, and back) is computed for a matrix profile whose white is D50 (Y = x for gray x), which every working
 * profile darktable offers is; the result differs from desktop's matrix arithmetic only in float rounding.
 */
object RgbCurveMath {
    const val R = 0
    const val MIN_X_DISTANCE = 0.0025f

    /** dt_ioppr_compensate_middle_grey for a gray [x]: Lab L / 100 of Y = x (dt_XYZ_to_Lab). */
    fun compensate(x: Float): Float {
        val epsilon = 216.0f / 24389.0f
        val kappa = 24389.0f / 27.0f
        val f = if (x > epsilon) cbrt(x) else (kappa * x + 16.0f) / 116.0f
        return ((116.0f * (f - 0.0f)) - 16.0f) * .01f
    }

    /** dt_ioppr_uncompensate_middle_grey: Y of Lab L = 100 [x] (dt_Lab_to_XYZ), the gray it came from. */
    fun uncompensate(x: Float): Float {
        val scaled = (x * 100f + 16.0f) * (1.0f / 116.0f)
        val epsilon = 0.20689655172413796f
        val kappa = 24389.0f / 27.0f
        return if (scaled > epsilon) scaled * scaled * scaled else (116.0f * scaled - 16.0f) / kappa
    }

    private fun isIdentity(p: RgbCurveParams, ch: Int): Boolean {
        for (k in 0 until p.numNodes[ch]) if (p.x[ch][k] != p.y[ch][k]) return false
        return true
    }

    /**
     * gui_changed for the mode combobox: switching to independent channels while the G and B curves are untouched
     * (identity) copies the R curve (all 20 node slots, its count and type) to them.
     */
    fun autoscaleChanged(p: RgbCurveParams) {
        if (p.autoscale != ModuleLayouts.RC_INDEPENDENT || !isIdentity(p, 1) || !isIdentity(p, 2)) return
        for (ch in 1..2) {
            p.x[R].copyInto(p.x[ch])
            p.y[R].copyInto(p.y[ch])
            p.numNodes[ch] = p.numNodes[R]
            p.type[ch] = p.type[R]
        }
    }

    /** gui_changed for "compensate middle gray": every used node of every channel moves into (or out of) Lab L. */
    fun compensateChanged(p: RgbCurveParams) {
        for (ch in 0 until RgbCurveParams.CHANNELS) for (k in 0 until p.numNodes[ch]) {
            if (p.compensate) {
                p.x[ch][k] = compensate(p.x[ch][k])
                p.y[ch][k] = compensate(p.y[ch][k])
            } else {
                p.x[ch][k] = uncompensate(p.x[ch][k])
                p.y[ch][k] = uncompensate(p.y[ch][k])
            }
        }
    }

    /** interpolator_callback: the "interpolation method" combobox sets all three curves' type. */
    fun setType(p: RgbCurveParams, type: Int) {
        for (ch in 0 until RgbCurveParams.CHANNELS) p.type[ch] = type
    }

    /** _add_node: inserts (x, y) before the first node with a larger x and returns its index. */
    fun addNode(p: RgbCurveParams, ch: Int, x: Float, y: Float): Int {
        val nodes = p.numNodes[ch]
        var selected = -1
        if (p.x[ch][0] > x) selected = 0
        else {
            for (k in 1 until nodes) {
                if (p.x[ch][k] > x) {
                    selected = k
                    break
                }
            }
        }
        if (selected == -1) selected = nodes
        for (i in nodes downTo selected + 1) {
            p.x[ch][i] = p.x[ch][i - 1]
            p.y[ch][i] = p.y[ch][i - 1]
        }
        p.x[ch][selected] = x
        p.y[ch][selected] = y
        p.numNodes[ch]++
        return selected
    }

    /** Resets channel [ch] to the defaults: its count, type and all 20 node slots (the picker's reset). */
    fun resetChannel(p: RgbCurveParams, ch: Int) {
        val d = RgbCurveParams.defaults()
        p.numNodes[ch] = d.numNodes[ch]
        p.type[ch] = d.type[ch]
        d.x[ch].copyInto(p.x[ch])
        d.y[ch].copyInto(p.y[ch])
    }

    /** What the "create curve" picker makes: a flat curve, or one 0.05 above (ctrl) or below (shift) at the mean. */
    enum class CreateCurve(val sign: Int, val label: String) {
        FLAT(0, "create a flat curve"),
        POSITIVE(1, "create a positive curve"),
        NEGATIVE(-1, "create a negative curve"),
    }

    /** CLIP. */
    private fun clip(v: Float) = v.coerceIn(0f, 1f)

    /**
     * color_picker_apply for "create curve": [stats] are dd_host_pick_stats' values at the module's input (mean, min
     * and max RGB at 0, 3, 6; the work-profile luminance of the mean, min and max at 9, 10, 11). The current channel's
     * curve is reset, then the box min, mean (x minus, y plus the increment) and max become nodes; when that gives five
     * nodes, one more goes half way between nodes 1 and 3 (shifted by the increment), exactly like desktop.
     */
    fun createCurve(p: RgbCurveParams, ch: Int, stats: FloatArray, kind: CreateCurve) {
        resetChannel(p, ch)
        val increment = 0.05f * kind.sign
        fun addFromPicker(rgbOffset: Int, luminance: Float, inc: Float) {
            val v = if (p.autoscale == ModuleLayouts.RC_LINKED) luminance else stats[rgbOffset + ch]
            val c = if (p.compensate) compensate(v) else v
            addNode(p, ch, clip(c - inc), clip(c + inc))
        }
        addFromPicker(3, stats[10], 0f)
        addFromPicker(0, stats[9], increment)
        addFromPicker(6, stats[11], 0f)
        if (p.numNodes[ch] == 5) {
            val n = p.x[ch] to p.y[ch]
            addNode(
                p, ch,
                n.first[1] - increment + (n.first[3] - n.first[1]) / 2f,
                n.second[1] + increment + (n.second[3] - n.second[1]) / 2f,
            )
        }
    }

    /**
     * picker_scale for the "show color" picker's overlay: the channel [ch]'s position on the graph's x axis of the
     * mean, min and max in [stats] (linked: their luminance; with middle-gray compensation in Lab L), clipped to [0, 1].
     */
    fun pickerScale(p: RgbCurveParams, ch: Int, stats: FloatArray): FloatArray {
        val linked = p.autoscale == ModuleLayouts.RC_LINKED
        val rgbOffsets = intArrayOf(0, 3, 6)
        return FloatArray(3) { i ->
            // the linked mode scales the luminance into channel 0 and zeroes the others
            val v = when {
                linked && ch != R -> 0f
                linked -> stats[9 + i]
                else -> stats[rgbOffsets[i] + ch]
            }
            clip(if (p.compensate && !(linked && ch != R)) compensate(v) else v)
        }
    }
}

/**
 * rgbcurve.c's curve area as pure JVM logic (RgbCurveEditorTest): the R/G/B tab ([channel]), the selected node and
 * the pointer handling of `_area_motion_notify_callback`, `_area_button_press_callback` and `_move_point_internal`
 * (with `_sanity_check`'s minimum x distance 0.0025 between nodes). A finger is desktop's mouse, mapped like the
 * other Droidtable graphs (contrast equalizer, color equalizer):
 * - touch + drag on a node ([press] selects the node within the hit radius, [drag] moves it by the finger's motion;
 *   a move that would pass a neighbour or come closer than 0.0025 to it is refused as a whole, like desktop);
 * - touch + drag away from the nodes: desktop's click-drag on empty space, which inserts a node at the pointer on the
 *   first motion and drags it (a tap without motion adds nothing);
 * - double-tap on a node: desktop's right-click (deletes the node; the first/last node goes back to (0,0)/(1,1)), like
 *   the color equalizer's double-tap that acts on the node under the finger;
 * - double-tap away from the nodes: desktop's double-click, the reset of the current curve;
 * - long press away from the nodes: desktop's ctrl+click (a node on the curve at that x, which the finger then drags);
 *   a long press on a node just starts a slow drag (as on the color equalizer graph).
 * There is no hover: the selection (and desktop's "x / y (+d)" readout) lasts while the finger is down. The graph
 * redraws while the finger moves; the composable commits one edit when it lifts (like every Droidtable graph).
 * Not ported: desktop's zoom/pan of the graph (a key held with the scroll wheel), the arrow keys and the scroll wheel
 * nudging a node by 0.001 — a drag covers them on a touch screen.
 */
class RgbCurveEditor(params: RgbCurveParams) {
    companion object {
        const val R = 0
        const val G = 1
        const val B = 2
        val TABS = listOf("R", "G", "B")
        val TAB_TOOLTIPS = listOf("curve nodes for r channel", "curve nodes for g channel", "curve nodes for b channel")
        /** DT_IOP_RGBCURVE_RES: the drawn curve's samples. */
        const val RES = 256
        /** Desktop's hover radius: 0.04 of the graph in each axis (compared as squares). */
        const val HIT_RADIUS = 0.04f
    }

    var params: RgbCurveParams = params.copy()
        private set

    /** The R/G/B tab (g->channel); the linked mode edits R only. */
    var channel: Int = R
        private set

    /** The selected node: its index, -1 none, -2 none and no insertion until the next touch (desktop's guard). */
    var selected: Int = -1
        private set

    var dragging: Boolean = false
        private set

    private var mouseX = 0f
    private var mouseY = 0f

    /**
     * Takes the instance's params when no gesture is running. A changed mode returns to the R tab like gui_changed.
     */
    fun sync(current: RgbCurveParams) {
        if (dragging) return
        if (current.autoscale != params.autoscale) channel = R
        params = current.copy()
    }

    /** The tabs are shown only for independent channels (_rgbcurve_show_hide_controls). */
    val showsTabs: Boolean get() = params.autoscale == ModuleLayouts.RC_INDEPENDENT

    fun selectChannel(ch: Int) {
        if (ch in 0..2) channel = ch
        selected = -1
    }

    /** Whether the current tab's curve can be edited (desktop ignores G and B in the linked mode). */
    val editable: Boolean get() = params.autoscale == ModuleLayouts.RC_INDEPENDENT || channel == R

    /**
     * The hover test of the motion handler without a button: the nearest node within the radius, in graph units per
     * axis ([rx], [ry]: desktop's 0.04; the composable widens them to a finger's size).
     */
    fun nodeAt(mx: Float, my: Float, rx: Float = HIT_RADIUS, ry: Float = HIT_RADIUS): Int {
        var min = 1f
        var nearest = -1
        val ch = channel
        for (k in 0 until params.numNodes[ch]) {
            val dx = (mx - params.x[ch][k]) / rx
            val dy = (my - params.y[ch][k]) / ry
            val dist = dx * dx + dy * dy
            if (dist < min) {
                min = dist
                nearest = k
            }
        }
        return nearest
    }

    /** A finger down at ([mx], [my]) (graph units, y up): the hover selection, then the button press. */
    fun press(mx: Float, my: Float, rx: Float = HIT_RADIUS, ry: Float = HIT_RADIUS) {
        mouseX = mx.coerceIn(0f, 1f)
        mouseY = my.coerceIn(0f, 1f)
        selected = if (editable) nodeAt(mouseX, mouseY, rx, ry) else -1
        dragging = true
    }

    /**
     * The motion with the button down: the selected node moves by the pointer's motion; without one, a node is
     * inserted at the pointer (while there is room) and becomes the dragged node.
     */
    fun drag(mx: Float, my: Float) {
        if (!dragging || !editable) return
        val oldX = mouseX
        val oldY = mouseY
        mouseX = mx.coerceIn(0f, 1f)
        mouseY = my.coerceIn(0f, 1f)
        val ch = channel
        if (selected >= 0) {
            movePoint(mouseX - oldX, mouseY - oldY)
        } else if (params.numNodes[ch] < RgbCurveParams.MAX_NODES && selected >= -1) {
            selected = RgbCurveMath.addNode(params, ch, mouseX, mouseY)
        }
    }

    /** The finger lifts: no hover on a touch screen, so the selection ends. */
    fun release() {
        dragging = false
        selected = -1
    }

    /** A gesture taken over by another (a pinch, a cancelled touch): back to [before]. */
    fun cancel(before: RgbCurveParams) {
        params = before.copy()
        release()
    }

    /** _move_point_internal: both coordinates move, or neither when the new x fails _sanity_check. */
    private fun movePoint(dx: Float, dy: Float) {
        val ch = channel
        val newX = (params.x[ch][selected] + dx).coerceIn(0f, 1f)
        val newY = (params.y[ch][selected] + dy).coerceIn(0f, 1f)
        if (sane(newX, selected, params.numNodes[ch], params.x[ch])) {
            params.x[ch][selected] = newX
            params.y[ch][selected] = newY
        }
    }

    /** _sanity_check: x stays more than 0.0025 from both neighbours, and strictly between them. */
    private fun sane(x: Float, selected: Int, nodes: Int, xs: FloatArray): Boolean {
        val minDist = RgbCurveMath.MIN_X_DISTANCE
        if ((selected > 0 && x - xs[selected - 1] <= minDist) || (selected < nodes - 1 && xs[selected + 1] - x <= minDist)) return false
        if ((selected > 0 && xs[selected - 1] >= x) || (selected < nodes - 1 && xs[selected + 1] <= x)) return false
        return true
    }

    /**
     * The double-tap at ([mx], [my]). On a node it is desktop's right-click: the first and last node go back to (0,0)
     * and (1,1), any other node is deleted. Away from the nodes it is desktop's double-click: the current curve back to
     * the defaults (count, type, the first nodes); on G or B of the linked mode desktop switches to independent
     * channels instead (unreachable while the tabs are hidden).
     */
    fun doubleTap(mx: Float, my: Float, rx: Float = HIT_RADIUS, ry: Float = HIT_RADIUS) {
        val ch = channel
        val k = if (editable) nodeAt(mx.coerceIn(0f, 1f), my.coerceIn(0f, 1f), rx, ry) else -1
        if (k >= 0) {
            removeNode(k)
        } else if (editable) {
            val d = RgbCurveParams.defaults()
            params.numNodes[ch] = d.numNodes[ch]
            params.type[ch] = d.type[ch]
            for (i in 0 until d.numNodes[ch]) {
                params.x[ch][i] = d.x[ch][i]
                params.y[ch][i] = d.y[ch][i]
            }
        } else if (ch != R) {
            params.autoscale = ModuleLayouts.RC_INDEPENDENT
        }
        selected = -2
    }

    /** Desktop's right-click on node [k]: the end nodes reset to (0,0)/(1,1), an inner node is deleted. */
    private fun removeNode(k: Int) {
        val ch = channel
        val nodes = params.numNodes[ch]
        if (k == 0 || k == nodes - 1) {
            val reset = if (k == 0) 0f else 1f
            params.x[ch][k] = reset
            params.y[ch][k] = reset
            return
        }
        for (i in k until nodes - 1) {
            params.x[ch][i] = params.x[ch][i + 1]
            params.y[ch][i] = params.y[ch][i + 1]
        }
        params.x[ch][nodes - 1] = 0f
        params.y[ch][nodes - 1] = 0f
        params.numNodes[ch]--
    }

    /**
     * The finger rests (long press) where it went down. On a node nothing happens (a slow drag follows, like the color
     * equalizer graph); away from the nodes it is desktop's ctrl+click: a node on the curve at the finger's x, which
     * the rest of the drag then moves. Returns whether a node was added.
     */
    fun longPress(): Boolean {
        if (!dragging || !editable || selected >= 0) return false
        val ch = channel
        if (params.numNodes[ch] >= RgbCurveParams.MAX_NODES) return false
        val (xs, ys) = params.nodes(ch)
        val y = DtDrawCurve.calcValue(params.type[ch], xs, ys, mouseX)
        if (y < 0f || y > 1f) return false
        selected = RgbCurveMath.addNode(params, ch, mouseX, y)
        return true
    }

    /** The interpolation combobox. */
    fun setType(type: Int) = RgbCurveMath.setType(params, type)

    /** The drawn curve of the current tab: 256 samples (x = k / 255), or `null` when its nodes are not increasing. */
    fun curve(): FloatArray? {
        val (xs, ys) = params.nodes(channel)
        return DtDrawCurve.sample(params.type[channel], xs, ys, RES)
    }

    /**
     * The polyline desktop draws (_area_draw_callback): the samples up to the last node, past it the exponential
     * extrapolation fitted to the samples at 0.7..1.0 of the last node's x. Empty when the curve cannot be sampled.
     */
    fun polyline(): List<Pair<Float, Float>> {
        val ys = curve() ?: return emptyList()
        val xm = params.x[channel][params.numNodes[channel] - 1]
        val xf = floatArrayOf(0.7f * xm, 0.8f * xm, 0.9f * xm, 1.0f * xm)
        val yf = FloatArray(4) { ys[(xf[it] * RES).toInt().coerceIn(0, RES - 1)] }
        val coeffs = DtDrawCurve.estimateExp(xf, yf)
        return (0 until RES).map { k ->
            val xx = k / (RES - 1f)
            xx to if (k > 0 && xx > xm) DtDrawCurve.evalExp(coeffs, xx) else ys[k]
        }
    }

    /** The selected node's readout ("%.1f / %.1f ( %+.1f)" in 0..255), or `null` without a selection. */
    fun readout(): String? {
        if (selected < 0 || !editable) return null
        val x = params.x[channel][selected] * 255f
        val y = params.y[channel][selected] * 255f
        return "%.1f / %.1f ( %+.1f)".format(java.util.Locale.ROOT, x, y, y - x)
    }
}
