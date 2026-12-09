// SPDX-License-Identifier: GPL-3.0-or-later
package droidtable.ui

import droidtable.storage.ModuleLayouts
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.pow

/**
 * The params of darktable 5.6.2's contrast equalizer (atrous v2): [octaves], the knots `x[5][6]`/`y[5][6]` (channel
 * L, c, s, Lt, ct by 6 bands, coarse to fine) and [mix]. Read from and written back through the
 * [ModuleLayouts.ATROUS] fields.
 */
class AtrousParams(
    var octaves: Int,
    val x: Array<FloatArray>,
    val y: Array<FloatArray>,
    var mix: Float,
) {
    fun copy() = AtrousParams(octaves, Array(CHANNELS) { x[it].copyOf() }, Array(CHANNELS) { y[it].copyOf() }, mix)

    /** The value of [f] (one of [ModuleLayouts.ATROUS]) in these params. */
    operator fun get(f: ModuleLayouts.Field): Float = when (f) {
        ModuleLayouts.AT_MIX -> mix
        ModuleLayouts.AT_OCTAVES -> octaves.toFloat()
        else -> {
            val i = (f.offset - 4) / 4
            if (f.offset < 124) x[i / BANDS][i % BANDS] else y[(i - CHANNELS * BANDS) / BANDS][(i - CHANNELS * BANDS) % BANDS]
        }
    }

    /** The fields whose value differs from [before], with this value, in [ModuleLayouts.ATROUS] order. */
    fun changes(before: AtrousParams): List<Pair<ModuleLayouts.Field, Float>> =
        ModuleLayouts.ATROUS.filter { get(it) != before[it] }.map { it to get(it) }

    override fun equals(other: Any?): Boolean = other is AtrousParams && changes(other).isEmpty()
    override fun hashCode(): Int = ModuleLayouts.ATROUS.fold(0) { h, f -> 31 * h + get(f).hashCode() }

    companion object {
        const val BANDS = ModuleLayouts.AT_BANDS
        const val CHANNELS = ModuleLayouts.AT_CHANNELS

        fun read(value: (ModuleLayouts.Field) -> Float) = AtrousParams(
            Math.round(value(ModuleLayouts.AT_OCTAVES)),
            Array(CHANNELS) { c -> FloatArray(BANDS) { k -> value(ModuleLayouts.AT_X[c][k]) } },
            Array(CHANNELS) { c -> FloatArray(BANDS) { k -> value(ModuleLayouts.AT_Y[c][k]) } },
            value(ModuleLayouts.AT_MIX),
        )

        /** atrous.c init: the module's default params. */
        fun defaults() = read { it.neutral }
    }
}

/**
 * darktable's `dt_draw_curve_t` with a Catmull-Rom spline over [0, 1] x [0, 1] (curve_tools.c `catmull_rom_set`,
 * `catmull_rom_val` and `CurveDataSample`; draw.h `dt_draw_curve_calc_value(s)`), in the same float arithmetic.
 */
object AtrousCurve {
    /** catmull_rom_set: the tangents, or `null` when the knots are not strictly increasing. */
    fun tangents(xs: FloatArray, ys: FloatArray): FloatArray? {
        val n = xs.size
        if (n <= 1) return null
        for (i in 0 until n - 1) if (xs[i + 1] <= xs[i]) return null
        val m = FloatArray(n)
        m[0] = (ys[1] - ys[0]) / (xs[1] - xs[0])
        for (i in 1 until n - 1) m[i] = (ys[i + 1] - ys[i - 1]) / (xs[i + 1] - xs[i - 1])
        m[n - 1] = (ys[n - 1] - ys[n - 2]) / (xs[n - 1] - xs[n - 2])
        return m
    }

    /** catmull_rom_val (the Hermite weights are double expressions stored as float, like the C code). */
    fun value(xs: FloatArray, ys: FloatArray, m: FloatArray, t: Float): Float {
        val n = xs.size
        var ival = n - 2
        for (i in 0 until n - 2) {
            if (t < xs[i + 1]) {
                ival = i
                break
            }
        }
        val h = xs[ival + 1] - xs[ival]
        val dx = (t - xs[ival]) / h
        val dx2 = dx * dx
        val dx3 = dx * dx2
        val h00 = ((2.0 * dx3) - (3.0 * dx2) + 1.0).toFloat()
        val h10 = ((1.0 * dx3) - (2.0 * dx2) + dx).toFloat()
        val h01 = ((-2.0 * dx3) + (3.0 * dx2)).toFloat()
        val h11 = ((1.0 * dx3) - (1.0 * dx2)).toFloat()
        return (h00 * ys[ival]) + (h10 * h * m[ival]) + (h01 * ys[ival + 1]) + (h11 * h * m[ival + 1])
    }

    /** dt_draw_curve_calc_value: the spline at [t] clamped to [0, 1]; 0 for knots that are not increasing. */
    fun calcValue(xs: FloatArray, ys: FloatArray, t: Float): Float {
        val m = tangents(xs, ys) ?: return 0f
        return value(xs, ys, m, t).coerceIn(0f, 1f)
    }

    /**
     * dt_draw_curve_calc_values(curve, 0, 1, [res], ...): CurveDataSample at [res] points (0x10000 fixed point,
     * flat before the first and after the last knot), as floats `sample / 0x10000`. `null` for knots that are not
     * increasing (desktop then keeps the previous samples).
     */
    fun sample(xs: FloatArray, ys: FloatArray, res: Int = AtrousEditor.RES): FloatArray? {
        val m = tangents(xs, ys) ?: return null
        val n = xs.size
        val outMax = 0xFFFF
        val step = (1.0 / (res - 1).toFloat()).toFloat()
        val firstPointX = (xs[0] * (res - 1)).toInt()
        val firstPointY = (ys[0] * outMax).toInt()
        val lastPointX = (xs[n - 1] * (res - 1)).toInt()
        val lastPointY = (ys[n - 1] * outMax).toInt()
        return FloatArray(res) { i ->
            val s = when {
                i < firstPointX -> firstPointY
                i > lastPointX -> lastPointY
                else -> ((value(xs, ys, m, i * step) * outMax) + 0.5).toInt().coerceIn(0, outMax)
            }
            s * (1f / 0x10000)
        }
    }
}

/**
 * The contrast equalizer graph of darktable 5.6.2 atrous.c as pure JVM logic (AtrousEditorTest): the luma/chroma/
 * edges tabs ([channel]) and the curve under the pointer ([channel2]: the main curve or, for luma and chroma, the
 * threshold curve), mix (`_apply_mix`), the gaussian brush (`get_params`) with desktop's non-accumulative drag from
 * the press-time snapshot, moving the inner x knots below the graph, the double-click reset, the brush radius and the
 * 16 built-in presets. Touch replaces the mouse: [touch] is desktop's enter + motion + button press, [move] the
 * motion while dragging, [release] the button release + leave (a finger does not hover), and a pinch scales the
 * radius like the scroll wheel. The composable (AtrousScreens.kt) only draws [areas]/[brushBand]/[knots] and wires
 * the gestures; each finished gesture becomes one edit of the changed fields.
 */
class AtrousEditor(params: AtrousParams) {
    companion object {
        const val BANDS = ModuleLayouts.AT_BANDS
        const val L = 0
        const val C = 1
        const val S = 2
        const val LT = 3
        const val CT = 4
        /** atrous.c RES: the curves are sampled at 64 points for drawing. */
        const val RES = 64
        const val RADIUS_DEFAULT = 1f / BANDS
        const val RADIUS_MIN = 0.25f / BANDS
        const val RADIUS_MAX = 1f
        val TABS = listOf("luma", "chroma", "edges")
        val TAB_TOOLTIPS = listOf(
            "change lightness at each feature size",
            "change color saturation at each feature size",
            "change edge halos at each feature size\nonly changes results of luma and chroma tabs",
        )

        /** The upper and lower graph labels of [channel2] (area_draw). */
        fun labels(channel2: Int): Pair<String, String> = when (channel2) {
            L, C -> "contrasty" to "smooth"
            LT, CT -> "smooth" to "noisy"
            else -> "bold" to "dull"
        }

        /** The threshold curve paired with a tab (L -> Lt, c -> ct, edges has none, so itself). */
        fun pair(channel: Int): Int = when (channel) {
            L -> LT
            C -> CT
            else -> channel
        }

        private val DEFAULTS = AtrousParams.defaults()

        /** _apply_mix: a knot moved [mix] - 1 times its distance away from the default knot. */
        fun applyMix(ch: Int, k: Int, mix: Float, px: Float, py: Float): Pair<Float, Float> {
            val dx = DEFAULTS.x[ch][k]
            val dy = DEFAULTS.y[ch][k]
            return minOf(1f, maxOf(0f, px + (mix - 1f) * (px - dx))) to minOf(1f, maxOf(0f, py + (mix - 1f) * (py - dy)))
        }

        /** get_params: the gaussian brush of radius [rad] at [mouseX] pulling channel [ch] towards [mouseY]. */
        fun brush(p: AtrousParams, ch: Int, mouseX: Double, mouseY: Double, rad: Float) {
            for (k in 0 until BANDS) {
                val d = mouseX - p.x[ch][k]
                val f = exp((-d * d / (rad * rad)).toFloat())
                p.y[ch][k] = maxOf(0.0, minOf(1.0, (1 - f) * p.y[ch][k] + f * mouseY)).toFloat()
            }
        }

        private val SQRT_PI = PI.toFloat().pow(0.5f) // powf(M_PI, 0.5f)

        /**
         * atrous.c `GAUSS(x, sigma)` as the macro expands for each argument (`0.5 * sigma` is a double expression,
         * `sigma` and `2 * sigma` are float ones): exp(-(1 - x)^2 / s^2) / (2 s sqrt(pi)), rounded to float.
         */
        private fun gaussFine(x: Float, sigma: Float): Float {
            val num = -(1.0f - x) * (1.0f - x)
            val arg = (num / (0.5 * sigma * 0.5 * sigma)).toFloat()
            return (exp(arg) / (2.0 * 0.5 * sigma * SQRT_PI)).toFloat()
        }

        private fun gaussMedium(x: Float, sigma: Float): Float =
            (exp(-(1.0f - x) * (1.0f - x) / (sigma * sigma)) / (2.0 * sigma * SQRT_PI)).toFloat()

        private fun gaussCoarse(x: Float, sigma: Float): Float =
            (exp(-(1.0f - x) * (1.0f - x) / (2 * sigma * 2 * sigma)) / (2.0 * 2 * sigma * SQRT_PI)).toFloat()

        private fun preset(fill: (AtrousParams, Int) -> Unit, after: (AtrousParams) -> Unit = {}): AtrousParams {
            val p = AtrousParams(7, Array(5) { FloatArray(BANDS) }, Array(5) { FloatArray(BANDS) }, 1f)
            for (k in 0 until BANDS) {
                val x = (k / (BANDS - 1.0)).toFloat()
                for (c in 0 until 5) p.x[c][k] = x
                fill(p, k)
            }
            after(p)
            return p
        }

        private fun deblur(fine: Boolean, medium: Boolean, coarse: Boolean, coeffDiv: Float, noiseDiv: Float): AtrousParams {
            val sigma = 3f / (BANDS - 1).toFloat()
            return preset({ p, k ->
                val x = k / (BANDS - 1).toFloat()
                val fineG = gaussFine(x, sigma)
                val mediumG = gaussMedium(x, sigma)
                val coarseG = gaussCoarse(x, sigma)
                // C: (coarse + medium + fine), (medium + fine) or fine, in float
                val sum = when {
                    coarse -> coarseG + mediumG + fineG
                    medium -> mediumG + fineG
                    else -> fineG
                }
                p.y[L][k] = 0.5f + sum / coeffDiv
                p.y[S][k] = p.y[L][k]
                p.y[C][k] = 0.5f
                p.y[LT][k] = sum / noiseDiv
                p.y[CT][k] = p.y[LT][k]
            })
        }

        /** atrous.c init_presets in desktop's order (params only; desktop also stores display-RGB blending). */
        val PRESETS: List<Pair<String, AtrousParams>> by lazy {
            // C's evaluation order: `.35f * k` in float, then the division by (BANDS - 1.0) in double
            val kf = { a: Float, k: Int -> (a * k) / (BANDS - 1.0) }
            listOf(
                "coarse" to preset({ p, k ->
                    p.y[L][k] = maxOf(.5f, (.75f - kf(.5f, k)).toFloat())
                    p.y[C][k] = maxOf(.5f, (.55f - kf(.5f, k)).toFloat())
                    p.y[S][k] = minOf(.5f, (.2f + kf(.35f, k)).toFloat())
                }),
                "denoise & sharpen" to preset({ p, k ->
                    p.y[L][k] = .5f + .25f * k / BANDS.toFloat()
                    p.y[C][k] = .5f
                    p.y[S][k] = .5f
                    p.y[LT][k] = .2f * k / BANDS.toFloat()
                    p.y[CT][k] = .3f * k / BANDS.toFloat()
                }),
                "sharpen" to preset({ p, k ->
                    p.y[L][k] = .5f + .25f * k / BANDS.toFloat()
                    p.y[C][k] = .5f
                    p.y[S][k] = .5f
                }),
                "denoise chroma" to preset({ p, k ->
                    p.y[L][k] = .5f
                    p.y[C][k] = .5f
                    p.y[CT][k] = maxOf(0f, (.60f * k / BANDS.toFloat()) - 0.30f)
                }),
                "denoise" to preset({ p, k ->
                    p.y[L][k] = .5f
                    p.y[C][k] = .5f
                    p.y[S][k] = .5f
                    p.y[LT][k] = .2f * k / BANDS.toFloat()
                    p.y[CT][k] = .3f * k / BANDS.toFloat()
                }),
                "bloom" to preset({ p, k ->
                    p.y[L][k] = minOf(.5f, (.3f + kf(.35f, k)).toFloat())
                    p.y[C][k] = .5f
                }, after = { it.y[L][0] = .5f }),
                "clarity" to preset({ p, k ->
                    p.y[L][k] = 0.6f
                    p.y[C][k] = .55f
                }),
                "deblur | large blur | strength 3" to deblur(fine = true, medium = true, coarse = true, 16f, 128f),
                "deblur | medium blur | strength 3" to deblur(fine = true, medium = true, coarse = false, 16f, 128f),
                "deblur | fine blur | strength 3" to deblur(fine = true, medium = false, coarse = false, 16f, 128f),
                "deblur | large blur | strength 2" to deblur(fine = true, medium = true, coarse = true, 24f, 192f),
                "deblur | medium blur | strength 2" to deblur(fine = true, medium = true, coarse = false, 24f, 192f),
                "deblur | fine blur | strength 2" to deblur(fine = true, medium = false, coarse = false, 24f, 192f),
                "deblur | large blur | strength 1" to deblur(fine = true, medium = true, coarse = true, 32f, 128f),
                "deblur | medium blur | strength 1" to deblur(fine = true, medium = true, coarse = false, 32f, 128f),
                "deblur | fine blur | strength 1" to deblur(fine = true, medium = false, coarse = false, 32f, 128f),
            )
        }
    }

    /** The params shown and edited; [sync] replaces them while no gesture runs. */
    var params: AtrousParams = params.copy()
        private set
    /** The selected tab (L, c or s). */
    var channel: Int = L
        private set
    /** The curve under the finger: [channel] or its threshold curve. */
    var channel2: Int = L
        private set
    /** The pointer in [0, 1] (y up; -1: none), doubles like desktop's mouse_x/mouse_y. */
    var mouseX = -1.0
        private set
    var mouseY = -1.0
        private set
    var radius = RADIUS_DEFAULT
        private set
    var dragging = false
        private set
    /** The x knot being moved below the graph (-1: none). */
    var xMove = -1
        private set
    /** Whether a finger is on the graph (desktop's in_curve: mix is not applied to the drawing then). */
    var inCurve = false
        private set
    private var mousePick = 0.0
    private var dragParams = params.copy()

    /** New params from the model (another control, undo, reset) while not dragging. */
    fun sync(p: AtrousParams) {
        if (!dragging) {
            params = p.copy()
            dragParams = p.copy()
        }
    }

    /** tab_switch: both curves follow the tab. */
    fun selectChannel(ch: Int) {
        if (ch in L..S) {
            channel = ch
            channel2 = ch
        }
    }

    /** area_scrolled / a pinch: the brush radius scaled by [factor] within desktop's limits. */
    fun scaleRadius(factor: Float) {
        radius = (radius * factor).coerceIn(RADIUS_MIN, RADIUS_MAX)
    }

    /** The scroll wheel step of area_scrolled ([delta] notches). */
    fun scroll(delta: Int) = scaleRadius(1f + 0.1f * delta)

    /** The mix of the drawing: 1 while a finger is on the graph (in_curve), the params' mix otherwise. */
    fun drawMix(): Float = if (inCurve) 1f else params.mix

    /**
     * area_motion_notify without a drag at graph position ([x], [y]) in [0, 1] (y up); [below] when the pointer is
     * in the strip under the graph (desktop's `event->y > height`), which picks the nearest x knot to move.
     */
    fun hover(x: Float, y: Float, below: Boolean) {
        inCurve = true
        if (!dragging) mouseX = x.coerceIn(0f, 1f).toDouble()
        mouseY = if (below) 0.0 else y.coerceIn(0f, 1f).toDouble()
        if (dragging) return
        val ch2 = pair(channel)
        val p = params
        if (below) {
            xMove = 0
            var dist = abs(p.x[channel][0] - mouseX).toFloat()
            for (k in 1 until BANDS) {
                val d2 = abs(p.x[channel][k] - mouseX).toFloat()
                if (d2 < dist) {
                    xMove = k
                    dist = d2
                }
            }
        } else {
            var dist = 1000000f
            for (k in 0 until BANDS) {
                val d2 = abs(p.x[channel][k] - mouseX).toFloat()
                if (d2 < dist) {
                    channel2 = if (abs(mouseY - p.y[channel][k]) < abs(mouseY - p.y[ch2][k])) channel else ch2
                    dist = d2
                }
            }
            xMove = -1
        }
    }

    /** area_button_press (single): snapshot the params, the pick offset of the curve under the pointer, drag. */
    fun press(x: Float, y: Float) {
        dragParams = params.copy()
        val (xs, ys) = curveKnots(channel2, 1f)
        mousePick = AtrousCurve.calcValue(xs, ys, x.coerceIn(0f, 1f)) - y.coerceIn(0f, 1f).toDouble()
        dragging = true
    }

    /** A finger down: desktop's enter + motion + press. */
    fun touch(x: Float, y: Float, below: Boolean) {
        hover(x, y, below)
        press(x, y)
    }

    /** area_motion_notify while dragging: the params recomputed from the press-time snapshot. */
    fun move(x: Float, y: Float) {
        if (!dragging) return
        mouseY = y.coerceIn(0f, 1f).toDouble()
        val p = dragParams.copy()
        if (xMove >= 0) {
            val mx = x.coerceIn(0f, 1f)
            if (xMove > 0 && xMove < BANDS - 1) {
                val minx = p.x[channel][xMove - 1] + 0.001f
                val maxx = p.x[channel][xMove + 1] - 0.001f
                val v = minOf(maxx, maxOf(minx, mx))
                p.x[channel][xMove] = v
                p.x[pair(channel)][xMove] = v
            }
        } else {
            brush(p, channel2, mouseX, mouseY + mousePick, radius)
        }
        params = p
    }

    /** A second finger (pinch) during a drag: back to the press-time params, the hover stays. */
    fun cancelDrag() {
        if (!dragging) return
        params = dragParams.copy()
        dragging = false
    }

    /** area_button_release + leave: the drag ends, mix is drawn again and the hover state goes. */
    fun release() {
        dragging = false
        dragParams = params.copy()
        inCurve = false
        mouseX = -1.0
        mouseY = -1.0
        xMove = -1
    }

    /** The double-click: [channel2]'s knots back to the defaults (the gesture before it already picked channel2). */
    fun resetCurve() {
        val p = params.copy()
        for (k in 0 until BANDS) {
            p.x[channel2][k] = DEFAULTS.x[channel2][k]
            p.y[channel2][k] = DEFAULTS.y[channel2][k]
        }
        params = p
        dragParams = p.copy()
    }

    /** Applies preset [index] of [PRESETS] (the mix becomes the preset's 1). */
    fun applyPreset(index: Int) {
        val p = PRESETS.getOrNull(index)?.second ?: return
        params = p.copy()
        dragParams = p.copy()
    }

    /** The knots of curve [ch] with [mix] applied. */
    fun curveKnots(ch: Int, mix: Float): Pair<FloatArray, FloatArray> {
        val xs = FloatArray(BANDS)
        val ys = FloatArray(BANDS)
        for (k in 0 until BANDS) {
            val (x, y) = applyMix(ch, k, mix, params.x[ch][k], params.y[ch][k])
            xs[k] = x
            ys[k] = y
        }
        return xs to ys
    }

    /** One filled curve of the graph: [colorChannel] picks the color, [selected] the full alpha (bgmul 1). */
    class Area(val colorChannel: Int, val selected: Boolean, val points: List<Pair<Float, Float>>)

    /**
     * area_draw's three filled curves, the selected tab last; points in [0, 1] (y up). Luma and chroma fill between
     * the threshold curve and the main curve, edges down to the bottom.
     */
    fun areas(): List<Area> {
        val mix = drawMix()
        val out = ArrayList<Area>(3)
        for (i in 0..2) {
            var ch = (channel + i + 1) % 3
            val colorChannel = ch
            var ch2 = when (ch) {
                L -> LT
                C -> CT
                else -> -1
            }
            if (channel2 == ch2) {
                ch2 = ch
                ch = channel2
            }
            val pts = ArrayList<Pair<Float, Float>>(2 * RES + 2)
            if (ch2 >= 0) {
                val (xs, ys) = curveKnots(ch2, mix)
                val lower = AtrousCurve.sample(xs, ys) ?: FloatArray(RES)
                pts += 1f to params.y[ch2][BANDS - 1]
                for (k in RES - 2 downTo 0) pts += k / (RES - 1f) to lower[k]
            } else {
                pts += 0f to 0f
            }
            val (xs, ys) = curveKnots(ch, mix)
            val upper = AtrousCurve.sample(xs, ys) ?: FloatArray(RES)
            for (k in 0 until RES) pts += k / (RES - 1f) to upper[k]
            if (ch2 < 0) pts += 1f to 0f
            out += Area(colorChannel, i == 2, pts)
        }
        return out
    }

    /** Whether the hover decorations (knots, brush band, circle, labels) show: desktop's `mouse_y > 0 || dragging`. */
    fun showsHover(): Boolean = mouseY > 0 || dragging

    /**
     * The min/max band of the brush: [channel2]'s curve with the brush pulled fully up and fully down at the
     * pointer, as one closed outline (min forward, max backward). `null` without hover.
     */
    fun brushBand(): List<Pair<Float, Float>>? {
        if (!showsHover()) return null
        val up = params.copy().also { brush(it, channel2, mouseX, 1.0, radius) }
        val down = params.copy().also { brush(it, channel2, mouseX, 0.0, radius) }
        val min = AtrousCurve.sample(up.x[channel2], up.y[channel2]) ?: return null
        val max = AtrousCurve.sample(down.x[channel2], down.y[channel2]) ?: return null
        val pts = ArrayList<Pair<Float, Float>>(2 * RES)
        for (k in 0 until RES) pts += k / (RES - 1f) to min[k]
        for (k in RES - 1 downTo 0) pts += k / (RES - 1f) to max[k]
        return pts
    }

    /** The centre height of the brush circle on [channel2]'s drawn curve (desktop's interpolation, quirks included). */
    fun circleY(): Float {
        val (xs, ys) = curveKnots(channel2, drawMix())
        val drawn = AtrousCurve.sample(xs, ys) ?: return 0f
        val pos = (RES * mouseX).toFloat()
        var k = pos.toInt()
        val f = k - pos
        if (k >= RES - 1) k = RES - 2
        return f * drawn[k] + (1 - f) * drawn[k + 1]
    }

    /** The knot dots while hovering: desktop's positions (channel2's knots with the tab's default for mix). */
    fun knots(): List<Pair<Float, Float>> {
        val mix = drawMix()
        return (0 until BANDS).map { k -> applyMix(channel, k, mix, params.x[channel2][k], params.y[channel2][k]) }
    }

    /** The x positions of the 4 movable knots of the tab (the triangles under the graph, k = 1..4). */
    fun xMarkers(): List<Float> = (1 until BANDS - 1).map { params.x[channel][it] }
}
