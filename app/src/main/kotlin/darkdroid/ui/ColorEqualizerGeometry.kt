// SPDX-License-Identifier: GPL-3.0-or-later
package darkdroid.ui

import darkdroid.storage.ModuleLayouts
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

/**
 * The color equalizer's tabs and which controls a tab shows, after darktable 5.6.2 colorequal.c `gui_update` /
 * `gui_changed` (JVM-tested in ColorEqualizerTest).
 */
object ColorEqualizerLayout {
    val CHANNELS = listOf("hue", "saturation", "brightness")
    const val OPTIONS = "options"

    /** The notebook tabs: "options" only exists while the node sliders are shown. */
    fun tabs(showSliders: Boolean): List<String> = if (showSliders) CHANNELS + OPTIONS else CHANNELS

    /** What a tab shows: the graph with node placement, the node sliders of a channel, and the options. */
    data class Content(
        val graph: Boolean,
        /** The channel whose 8 node sliders are listed, or `null`. */
        val nodeSliders: String?,
        /** The options are shown: under a collapsible "options" header ([optionsCollapsible]) or as the tab itself. */
        val options: Boolean,
        val optionsCollapsible: Boolean,
    )

    fun content(page: String, showSliders: Boolean): Content = when {
        page == OPTIONS && showSliders -> Content(graph = false, nodeSliders = null, options = true, optionsCollapsible = false)
        showSliders -> Content(graph = true, nodeSliders = page, options = false, optionsCollapsible = false)
        else -> Content(graph = true, nodeSliders = null, options = true, optionsCollapsible = true)
    }

    /**
     * Whether an options control is shown: the hue curve only on the hue channel, the guided filter's settings only
     * while it is used.
     */
    fun optionVisible(field: ModuleLayouts.Field, channel: String, useFilter: Boolean): Boolean = when (field) {
        ModuleLayouts.CE_SMOOTHING_HUE -> channel == "hue"
        ModuleLayouts.CE_THRESHOLD, ModuleLayouts.CE_CONTRAST, ModuleLayouts.CE_CHROMA_SIZE,
        ModuleLayouts.CE_PARAM_SIZE -> useFilter
        else -> true
    }

    /** The unit bauhaus shows after a control's value. */
    fun unit(field: ModuleLayouts.Field): String = when {
        field in ModuleLayouts.CE_HUE || field == ModuleLayouts.CE_HUE_SHIFT -> "°"
        field in ModuleLayouts.CE_SATURATION || field in ModuleLayouts.CE_BRIGHTNESS ||
            field == ModuleLayouts.CE_THRESHOLD -> "%"
        field == ModuleLayouts.CE_WHITE_LEVEL -> " EV"
        field == ModuleLayouts.CE_CHROMA_SIZE || field == ModuleLayouts.CE_PARAM_SIZE -> " px"
        else -> ""
    }
}

/**
 * The math of the color equalizer's graph and slider gradients, ported from darktable 5.6.2 colorequal.c
 * (`_periodic_RBF_interpolate`, `_iop_colorequalizer_draw`, `_init_graph_backgrounds`, `_draw_sliders_*_gradient`,
 * `_area_set_value`, the node hit test) and its helpers (darktable_ucs_22_helpers.h, colorspaces_inline_conversions.h,
 * choleski.h). Single-precision like the C code. The display is assumed to be sRGB: its D50 ICC matrices come from
 * lcms' Bradford-adapted colorants and are re-adapted to D65 with CAT16, like `D65_adapt_iccprofile`.
 * Colors are sRGB-encoded r, g, b in 0..1. JVM-tested against a C reference in ColorEqualizerTest.
 */
object ColorEqualizerGeometry {
    const val NODES = 8
    const val LUT_ELEM = 512
    const val SLIDER_BRIGHTNESS = 0.65f
    private const val ANGLE_SHIFT = 20f
    private const val PI_F = PI.toFloat()
    private const val TWO_PI_F = (2 * PI).toFloat()

    /** colorequal.c `_conventional_hue_deg_to_ucs_rad`: red is at 20° in darktable UCS 22. */
    fun conventionalHueToUcs(deg: Float): Float = (deg + ANGLE_SHIFT) * PI_F / 180f

    /** The hue angle (UCS radians) of node [k], including the node placement [hueShift] in degrees. */
    fun hueNode(k: Int, hueShift: Float): Float = conventionalHueToUcs(k * 360f / NODES + hueShift)

    // ---- the RBF curve ----

    /**
     * `_periodic_RBF_interpolate`: the curve through the 8 [nodes] over the hue ring, sampled at [LUT_ELEM] hues
     * from -π (index 0) on; [clip] keeps it non-negative.
     */
    fun interpolate(nodes: FloatArray, smoothing: Float, hueShift: Float, clip: Boolean): FloatArray {
        val m = ceil(3f * sqrt(smoothing)).toInt()
        val a = Array(NODES) { FloatArray(NODES) }
        for (i in 0 until NODES) for (j in 0 until NODES) {
            var sum = 0f
            for (l in 0 until m) {
                sum += cosineCoeff(l, smoothing) * cos(l * abs(hueNode(i, hueShift) - hueNode(j, hueShift)))
            }
            a[i][j] = exp(sum)
        }
        val lambdas = nodes.copyOf()
        pseudoSolve(a, lambdas)
        return FloatArray(LUT_ELEM) { i ->
            val hue = (i * 360f / LUT_ELEM) * PI_F / 180f - PI_F
            var value = 0f
            for (k in 0 until NODES) {
                var r = 0f
                for (l in 0 until m) r += cosineCoeff(l, smoothing) * cos(l * abs(hue - hueNode(k, hueShift)))
                value += lambdas[k] * exp(r)
            }
            if (clip) maxOf(0f, value) else value
        }
    }

    private fun cosineCoeff(l: Int, c: Float) = exp(-(l * l).toFloat() / c)

    /** choleski.h `pseudo_solve` for a square system: least squares through A'A x = A'y; the result goes into [y]. */
    internal fun pseudoSolve(a: Array<FloatArray>, y: FloatArray) {
        val n = y.size
        val aa = Array(n) { FloatArray(n) }
        for (i in 0 until n) for (j in 0..i) { var s = 0f; for (k in 0 until n) s += a[k][i] * a[k][j]; aa[i][j] = s }
        val ay = FloatArray(n) { i -> var s = 0f; for (k in 0 until n) s += a[k][i] * y[k]; s }
        val l = Array(n) { FloatArray(n) }
        for (i in 0 until n) for (j in 0..i) {
            var s = 0f
            for (k in 0 until j) s += l[i][k] * l[j][k]
            l[i][j] = if (i == j) sqrt(aa[i][i] - s) else (aa[i][j] - s) / l[j][j]
        }
        val b = FloatArray(n)
        for (i in 0 until n) { var s = ay[i]; for (j in 0 until i) s -= l[i][j] * b[j]; b[i] = s / l[i][i] }
        for (i in n - 1 downTo 0) { var s = b[i]; for (j in n - 1 downTo i + 1) s -= l[j][i] * y[j]; y[i] = s / l[i][i] }
    }

    /** darktable_ucs_22_helpers.h `lookup_gamut`: linear interpolation in a [LUT_ELEM] hue LUT; [hue] in [-π, π[. */
    fun lookup(lut: FloatArray, hue: Float): Float {
        val x = LUT_ELEM * (hue + PI_F) / TWO_PI_F
        val prev = floor(x)
        val next = ceil(x)
        val xi = prev.toInt() and (LUT_ELEM - 1)
        val xii = next.toInt() and (LUT_ELEM - 1)
        val y = lut[xi]
        return y + if (xi != xii) (x - prev) * (lut[xii] - y) else 0f
    }

    /** How a channel's curve is plotted: y = (offset - value * factor) * height. */
    class Plot(val smoothing: Float, val clip: Boolean, val offset: Float, val factor: Float)

    fun plot(channel: String, smoothingHue: Float): Plot = when (channel) {
        "hue" -> Plot(smoothingHue, clip = false, offset = 0.5f, factor = 1f / TWO_PI_F)
        else -> Plot(1f, clip = true, offset = 1f, factor = 0.5f)
    }

    /** The node values of a channel as the curve takes them (hue nodes in radians, like `_pack_hue`). */
    fun pack(channel: String, values: List<Float>): FloatArray =
        FloatArray(NODES) { if (channel == "hue") values[it] * PI_F / 180f else values[it] }

    /** The graph's curve and nodes, as fractions of the graph width/height (y from the top). */
    class Curve(val points: List<Pair<Float, Float>>, val nodes: List<Pair<Float, Float>>)

    /**
     * `_iop_colorequalizer_draw`: the curve of [channel] through [values] (its 8 node values in native units), drawn
     * from the unshifted nodes and moved right by [hueShift]; nodes 0..8 (the last repeats the first).
     */
    fun curve(channel: String, values: List<Float>, smoothingHue: Float, hueShift: Float): Curve {
        val plot = plot(channel, smoothingHue)
        val lut = interpolate(pack(channel, values), 1f / plot.smoothing * PI_F, 0f, plot.clip)
        val dx = hueShift / 360f
        val first = (-dx * 360).toInt()
        fun y(hueDeg: Float): Float {
            var hue = conventionalHueToUcs(hueDeg)
            hue = if (hue < PI_F) hue else -TWO_PI_F + hue
            return plot.offset - lookup(lut, hue) * plot.factor
        }
        val points = (first until 360 + first).map { k -> (k / 359f + dx) to y(k.toFloat()) }
        val nodes = (0..NODES).map { k -> (k / NODES.toFloat() + dx) to y(k * 360f / NODES) }
        return Curve(points, nodes)
    }

    /**
     * `_area_set_value`: the native value of a node dragged to [pos] (0 top .. 1 bottom of the graph), through the
     * slider's bauhaus factor and offset and clamped into its hard range like `dt_bauhaus_slider_set_val`.
     */
    fun valueAt(channel: String, pos: Float): Float {
        val p = pos.coerceIn(0f, 1f)
        return when (channel) {
            // display degrees, factor 1
            "hue" -> ((0.5f - p) * ((100f / 180f) * 100f) / (1f / TWO_PI_F)).coerceIn(-180f, 180f)
            // display percent with offset -100: native = (display + 100) / 100
            else -> (((0.5f - p) * 100f / 0.5f + 100f) / 100f).coerceIn(0f, 2f)
        }
    }

    /** A node's reset value (double-click): the middle of the graph. */
    fun resetValue(channel: String): Float = valueAt(channel, 0.5f)

    /**
     * The motion handler's hit test: the node under graph x [x] (pixels; [nodeX0] and [nodeX1] are the first two
     * nodes' x) and whether the pointer is within [epsilon] pixels of its y [nodeY].
     */
    fun nodeAt(x: Float, nodeX0: Float, nodeX1: Float): Int = ((x - nodeX0) / (nodeX1 - nodeX0) + 0.5f).toInt() % NODES

    fun onNode(y: Float, nodeY: Float, epsilon: Float): Boolean = abs(nodeY - y) < epsilon

    // ---- colors ----

    private val CAT16_D50_TO_D65 = arrayOf(
        floatArrayOf(9.89466254e-01f, -4.00304626e-02f, 4.40530317e-02f),
        floatArrayOf(-5.40518733e-03f, 1.00666069e+00f, -1.75551955e-03f),
        floatArrayOf(-4.03920992e-04f, 1.50768030e-02f, 1.30210211e+00f),
    )
    private val CAT16_D65_TO_D50 = arrayOf(
        floatArrayOf(1.01085433e+00f, 4.07086103e-02f, -3.41445825e-02f),
        floatArrayOf(5.42814201e-03f, 9.93581926e-01f, 1.15592039e-03f),
        floatArrayOf(2.50722468e-04f, -1.14918759e-02f, 7.67964947e-01f),
    )

    /** The sRGB display: RGB -> XYZ D65 (the gamut LUT's input) and XYZ D65 -> linear RGB, CAT16-adapted. */
    private val DISPLAY_IN: Array<FloatArray>
    private val DISPLAY_OUT: Array<FloatArray>

    init {
        val srgbD50 = ColorMatrices.srgbToXyzD50()
        DISPLAY_IN = ColorMatrices.toFloat(ColorMatrices.matMul(ColorMatrices.toDouble(CAT16_D50_TO_D65), srgbD50))
        DISPLAY_OUT = ColorMatrices.toFloat(
            ColorMatrices.matMul(ColorMatrices.invert(srgbD50), ColorMatrices.toDouble(CAT16_D65_TO_D50)),
        )
    }

    /** `dt_UCS_22_build_gamut_LUT` of the display: the squared colorfulness of its gamut boundary per hue. */
    val displayGamut: FloatArray by lazy { buildGamutLut(DISPLAY_IN) }

    /** `get_minimum_saturation(gamut_LUT, 0.2, 1)`: the saturation every hue reaches at lightness 0.2. */
    val maxSaturation: Float by lazy { minimumSaturation(displayGamut, 0.2f, 1f) }

    private const val D65_X = 0.31271f
    private const val D65_Y = 0.32902f

    private fun deltaH(h1: Float, h2: Float): Float {
        var d = h1 - h2
        d += if (d < -PI_F) TWO_PI_F else 0f
        d -= if (d > PI_F) TWO_PI_F else 0f
        return d
    }

    private fun buildGamutLut(input: Array<FloatArray>): FloatArray {
        val lut = FloatArray(LUT_ELEM)
        val sampler = FloatArray(LUT_ELEM)
        fun xy(c: Int): FloatArray {
            val x = input[0][c]; val y = input[1][c]; val z = input[2][c]
            val s = x + y + z
            return floatArrayOf(x / s, y / s)
        }
        val r = xy(0); val g = xy(1); val b = xy(2)
        val hR = atan2(r[1] - D65_Y, r[0] - D65_X)
        val hG = atan2(g[1] - D65_Y, g[0] - D65_X)
        val hB = atan2(b[1] - D65_Y, b[0] - D65_X)
        for (i in 0 until 50 * LUT_ELEM) {
            val angle = -PI_F + i.toFloat() / (50 * LUT_ELEM).toFloat() * TWO_PI_F
            val tanA = tan(angle)
            val t1 = deltaH(angle, hB) / deltaH(hR, hB)
            val t2 = deltaH(angle, hR) / deltaH(hG, hR)
            val t3 = deltaH(angle, hG) / deltaH(hB, hG)
            fun edge(p: FloatArray, q: FloatArray): FloatArray {
                val t = (D65_Y - p[1] + tanA * (p[0] - D65_X)) / (q[1] - p[1] + tanA * (p[0] - q[0]))
                return floatArrayOf(p[0] + t * (q[0] - p[0]), p[1] + t * (q[1] - p[1]))
            }
            val xyT = when {
                t1 == t1.coerceIn(0f, 1f) -> edge(b, r)
                t2 == t2.coerceIn(0f, 1f) -> edge(r, g)
                t3 == t3.coerceIn(0f, 1f) -> edge(g, b)
                else -> floatArrayOf(0f, 0f)
            }
            val uv = xyToUcsUv(xyT[0], xyT[1])
            val hue = atan2(uv[1], uv[0])
            var index = ((LUT_ELEM - 1).toFloat() * (hue + PI_F) / TWO_PI_F).roundToInt()
            if (index < 0) index += LUT_ELEM
            if (index >= LUT_ELEM) index -= LUT_ELEM
            lut[index] += uv[0] * uv[0] + uv[1] * uv[1]
            sampler[index] += 1f
        }
        for (k in 0 until LUT_ELEM) lut[k] = lut[k] / maxOf(1f, sampler[k])
        return lut
    }

    private fun xyToUcsUv(x: Float, y: Float): FloatArray {
        val xf = floatArrayOf(-0.783941002840055f, 0.745273540913283f, 0.318707282433486f)
        val yf = floatArrayOf(0.277512987809202f, -0.205375866083878f, 2.16743692732158f)
        val off = floatArrayOf(0.153836578598858f, -0.165478376301988f, 0.291320554395942f)
        val uvd = FloatArray(3) { xf[it] * x + yf[it] * y + off[it] }
        val div = if (uvd[2] >= 0f) maxOf(java.lang.Float.MIN_NORMAL, uvd[2]) else minOf(-java.lang.Float.MIN_NORMAL, uvd[2])
        uvd[0] /= div; uvd[1] /= div
        val factors = floatArrayOf(1.39656225667f, 1.4513954287f)
        val halves = floatArrayOf(1.49217352929f, 1.52488637914f)
        val uvStar = FloatArray(2) { factors[it] * uvd[it] / (abs(uvd[it]) + halves[it]) }
        return floatArrayOf(
            -1.124983854323892f * uvStar[0] - 0.980483721769325f * uvStar[1],
            1.86323315098672f * uvStar[0] + 1.971853092390862f * uvStar[1],
        )
    }

    private fun jchToHsb(j: Float, c: Float, h: Float): FloatArray {
        val b = j * (c.pow(1.33654221029386f) + 1f)
        return floatArrayOf(h, if (b > 0f) c / b else 0f, b)
    }

    private fun hsbToJch(h: Float, s: Float, b: Float): FloatArray {
        val c = s * b
        return floatArrayOf(b / (c.pow(1.33654221029386f) + 1f), c, h)
    }

    private fun boundaryChroma(j: Float, colorfulness2: Float, lWhite: Float) =
        15.932993652962535f * (j * lWhite).pow(0.6523997524738018f) * colorfulness2.pow(0.6007557017508491f) / lWhite

    private fun minimumSaturation(gamut: FloatArray, lightness: Float, lWhite: Float): Float {
        val minimum = gamut.fold(Float.MAX_VALUE) { a, v -> minOf(a, v) }
        return jchToHsb(lightness, boundaryChroma(lightness, minimum, lWhite), 0f)[1]
    }

    private fun softClip(x: Float, soft: Float, hard: Float): Float {
        val norm = hard - soft
        return if (x > soft) soft + (1f - exp(-(x - soft) / norm)) * norm else x
    }

    private const val L_STAR_RANGE = 2.098883786377f
    private const val L_STAR_UPPER = 2.09885f

    /** `_build_dt_UCS_HSB_gradients`: a darktable UCS HSB color, gamut-mapped to the display, as sRGB. */
    fun hsbToRgb(hue: Float, saturation: Float, brightness: Float): FloatArray {
        // gamut_map_HSB with L_white 1
        val jch0 = hsbToJch(hue, saturation, brightness)
        val maxChroma = boundaryChroma(jch0[0], lookup(displayGamut, jch0[2]), 1f)
        val boundary = jchToHsb(jch0[0], maxChroma, jch0[2])
        val s = softClip(saturation, 0.8f * boundary[1], boundary[1])
        // dt_UCS_HSB_to_XYZ
        val jch = hsbToJch(hue, s, brightness)
        val lStar = jch[0].coerceIn(0f, L_STAR_UPPER)
        val m = if (lStar != 0f) (jch[1] / (15.932993652962535f * lStar.pow(0.6523997524738018f))).pow(0.8322850678616855f) else 0f
        val u = m * cos(jch[2])
        val v = m * sin(jch[2])
        val uvStar = floatArrayOf(-5.037522385190711f * u - 2.504856328185843f * v, 4.760029407436461f * u + 2.874012963239247f * v)
        val factors = floatArrayOf(1.39656225667f, 1.4513954287f)
        val halves = floatArrayOf(1.49217352929f, 1.52488637914f)
        val uv = FloatArray(2) { -halves[it] * uvStar[it] / (abs(uvStar[it]) - factors[it]) }
        val uf = floatArrayOf(0.167171472114775f, -0.150959086409163f, 0.940254742367256f)
        val vf = floatArrayOf(0.141299802443708f, -0.155185060382272f, 1.000000000000000f)
        val off = floatArrayOf(-0.00801531300850582f, -0.00843312433578007f, -0.0256325967652889f)
        val xyd = FloatArray(3) { uf[it] * uv[0] + vf[it] * uv[1] + off[it] }
        val div = if (xyd[2] >= 0f) maxOf(java.lang.Float.MIN_NORMAL, xyd[2]) else minOf(-java.lang.Float.MIN_NORMAL, xyd[2])
        val x = xyd[0] / div
        val y = xyd[1] / div
        val bigY = (1.12426773749357f * lStar / (L_STAR_RANGE - lStar)).pow(1.5831518565279648f)
        val xyz = floatArrayOf(bigY * x / y, bigY, bigY * (1f - x - y) / y)
        return FloatArray(3) { c ->
            val lin = DISPLAY_OUT[c][0] * xyz[0] + DISPLAY_OUT[c][1] * xyz[1] + DISPLAY_OUT[c][2] * xyz[2]
            encode(lin).coerceIn(0f, 1f)
        }
    }

    private fun encode(v: Float): Float {
        val c = maxOf(v, 0f)
        return if (c <= 0.0031308f) 12.92f * c else 1.055f * c.pow(1f / 2.4f) - 0.055f
    }

    /** The x-axis legend under the graph: 360 stops of the hue ring from red on. */
    fun legendStops(): List<Pair<Float, FloatArray>> =
        (0 until 360).map { k -> k / 360f to hsbToRgb(conventionalHueToUcs(k.toFloat()), maxSaturation, SLIDER_BRIGHTNESS) }

    /**
     * `_init_graph_backgrounds`: the background pixel (i row, j column) of a graph of [width] x [height] for [channel],
     * as displayed. Desktop writes r, g, b into a cairo RGB24 surface whose bytes are b, g, r, so the displayed
     * red and blue are swapped; this keeps that look.
     */
    fun backgroundPixel(channel: String, i: Int, j: Int, width: Int, height: Int): FloatArray {
        val x = 360f * (width - j - 1).toFloat() / (width - 1f) - 90f
        val y = 1f - i.toFloat() / (height - 1f)
        val hue = if (x < -180f) conventionalHueToUcs(x + 180f) else conventionalHueToUcs(x)
        val rgb = when (channel) {
            "hue" -> hsbToRgb(hue - (y - 0.5f) * TWO_PI_F, maxSaturation, SLIDER_BRIGHTNESS)
            "saturation" -> hsbToRgb(hue, maxSaturation * y, SLIDER_BRIGHTNESS)
            else -> hsbToRgb(hue, maxSaturation, 1.25f * SLIDER_BRIGHTNESS * y)
        }
        return floatArrayOf(rgb[2], rgb[1], rgb[0])
    }

    /** The whole background of [channel] as ARGB pixels (8-bit like the cairo surface), row by row. */
    fun background(channel: String, width: Int, height: Int): IntArray = IntArray(width * height) { idx ->
        val px = backgroundPixel(channel, idx / width, idx % width, width, height)
        (0xFF shl 24) or (byte(px[0]) shl 16) or (byte(px[1]) shl 8) or byte(px[2])
    }

    private fun byte(v: Float) = (v.coerceIn(0f, 1f) * 255f).roundToInt()

    /**
     * `_init_sliders`: the 20 gradient stops of node [k]'s slider in [channel] with node placement [hueShift] (over
     * the slider's hard range: saturation 0..max, hue ±180° around the node, brightness 0..1).
     */
    fun sliderStops(channel: String, k: Int, hueShift: Float): List<Pair<Float, FloatArray>> {
        val hue = hueNode(k, hueShift)
        return (0 until STOPS).map { i ->
            val stop = i / (STOPS - 1f)
            stop to when (channel) {
                "saturation" -> hsbToRgb(hue, stop * maxSaturation, SLIDER_BRIGHTNESS)
                "hue" -> hsbToRgb(hue - PI_F + stop * TWO_PI_F, maxSaturation, SLIDER_BRIGHTNESS)
                else -> {
                    val b = stop * (1f - 0.001f)
                    hsbToRgb(hue, maxSaturation, b + 0.001f)
                }
            }
        }.let { stops -> if (channel == "brightness") stops.map { (p, c) -> p * (1f - 0.001f) to c } else stops }
    }

    /** Stops per slider gradient (`DT_BAUHAUS_SLIDER_MAX_STOPS`). */
    const val STOPS = 20
}
