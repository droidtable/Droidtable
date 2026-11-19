// SPDX-License-Identifier: GPL-3.0-or-later
package droidtable.ui

import droidtable.storage.ModuleLayouts
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.exp

/**
 * The full-screen "Edit denoise" editor's state for the wavelet curve arrays of denoiseprofile v12 (darktable 5.6.2
 * `denoiseprofile.c`): x[6][7] at offset 60 and y[6][7] at offset 228 — the first index is the channel (all, R, G, B,
 * Y0, U0V0), the second the band (7 bands, coarse to fine). Like desktop's graph, dragging paints the y values with a
 * gaussian brush around the pointer ([dt_iop_denoiseprofile_get_params]); the x knots stay at their loaded values
 * (desktop 5.6.2 never moves them), and a double-tap resets the channel's curve to the defaults. The channel tabs
 * are all/R/G/B in RGB color mode and Y0/U0V0 in Y0U0V0 (desktop's two notebooks). The curve is drawn through a
 * Catmull-Rom spline over the 7 knots plus the two boundary anchors desktop adds (curve_tools.c `catmull_rom_set`/
 * `catmull_rom_val`, `CurveDataSample`), sampled at 64 points and clamped to [0, 1].
 *
 * Pure JVM logic (DenoiseEditorTest); the screens live in DenoiseScreens.kt and are checked on the phone. The edit
 * lands through [droidtable.storage.EditSession.setParams] as one whole-params edit, like retouch's `rt_forms`.
 */
class DenoiseEditor(val operation: String, val priority: Int, params: ByteArray) {
    companion object {
        /** DT_IOP_DENOISE_PROFILE_BANDS: 7 bands per curve. */
        const val BANDS = 7
        /** DT_DENOISE_PROFILE_NONE: the channel count of the x/y arrays. */
        const val CHANNELS = 6
        /** The x[6][7] array's offset in the v12 params (the y array follows at [Y_OFFSET]). */
        const val X_OFFSET = 60
        const val Y_OFFSET = 228
        const val CH_ALL = 0
        const val CH_R = 1
        const val CH_G = 2
        const val CH_B = 3
        const val CH_Y0 = 4
        const val CH_U0V0 = 5
        const val COLOR_RGB = 0
        const val COLOR_Y0U0V0 = 1
        /** DT_IOP_DENOISE_PROFILE_RES: the curve is sampled at 64 points for drawing. */
        const val CURVE_RES = 64
        /** Desktop's brush radius limits (denoiseprofile_scrolled): [0.2/7, 1], default 1/(7*2). */
        const val BRUSH_MIN = 0.2f / BANDS
        const val BRUSH_MAX = 1f
        const val BRUSH_DEFAULT = 1f / (BANDS * 2)
        val CHANNEL_NAMES = mapOf(CH_ALL to "all", CH_R to "R", CH_G to "G", CH_B to "B", CH_Y0 to "Y0", CH_U0V0 to "U0V0")
    }

    private var params: ByteArray = params.copyOf()

    /** The edited channel; set to the color mode's first tab on open, like desktop's gui_changed/gui_reset. */
    var channel: Int = if (colorMode() == COLOR_Y0U0V0) CH_Y0 else CH_ALL
        private set

    /** The brush radius of a drag (desktop's mouse_radius). */
    var brushRadius: Float = BRUSH_DEFAULT

    private var pick = 0f
    private var dragging = false

    init {
        require(params.size == ModuleLayouts.DN_MODE.size) { "unexpected denoiseprofile parameter size" }
    }

    private fun buf() = ByteBuffer.wrap(params).order(ByteOrder.LITTLE_ENDIAN)

    /** The wavelet color mode (offset 408): 0 = RGB, 1 = Y0U0V0. */
    fun colorMode(): Int = buf().getInt(408)

    /** The mode (offset 56); the graph exists only in the two wavelet modes, like desktop's box_wavelets. */
    fun mode(): Int = buf().getInt(56)

    fun x(ch: Int, band: Int): Float = buf().getFloat(X_OFFSET + (ch * BANDS + band) * 4)

    fun y(ch: Int, band: Int): Float = buf().getFloat(Y_OFFSET + (ch * BANDS + band) * 4)

    private fun setY(ch: Int, band: Int, value: Float) {
        ByteBuffer.wrap(params).order(ByteOrder.LITTLE_ENDIAN).putFloat(Y_OFFSET + (ch * BANDS + band) * 4, value)
    }

    /** The channel tabs of the current color mode (desktop's channel_tabs / channel_tabs_Y0U0V0). */
    fun channels(): List<Int> =
        if (colorMode() == COLOR_RGB) listOf(CH_ALL, CH_R, CH_G, CH_B) else listOf(CH_Y0, CH_U0V0)

    fun selectChannel(ch: Int) {
        if (ch in channels()) channel = ch
    }

    /**
     * The 9 spline anchors of [ch]'s curve: the 7 knots plus desktop's boundary anchors (draw: point 0 at
     * x[BANDS-2]-1 with y[0], point BANDS+1 at x[1]+1 with y[BANDS-1]). `null` when the x knots are not strictly
     * increasing (catmull_rom_set's requirement; desktop then draws nothing).
     */
    private fun anchors(ch: Int): Pair<FloatArray, FloatArray>? {
        val xs = FloatArray(BANDS + 2)
        val ys = FloatArray(BANDS + 2)
        xs[0] = x(ch, BANDS - 2) - 1f
        ys[0] = y(ch, 0)
        for (k in 0 until BANDS) {
            xs[k + 1] = x(ch, k)
            ys[k + 1] = y(ch, k)
        }
        xs[BANDS + 1] = x(ch, 1) + 1f
        ys[BANDS + 1] = y(ch, BANDS - 1)
        for (i in 0 until xs.size - 1) if (xs[i + 1] <= xs[i]) return null
        return xs to ys
    }

    /** catmull_rom_set/catmull_rom_val: the spline value at [t], or `null` for non-monotonic knots. */
    private fun splineValue(ch: Int, t: Float): Float? {
        val (xs, ys) = anchors(ch) ?: return null
        val n = xs.size
        val m = FloatArray(n)
        m[0] = (ys[1] - ys[0]) / (xs[1] - xs[0])
        for (i in 1 until n - 1) m[i] = (ys[i + 1] - ys[i - 1]) / (xs[i + 1] - xs[i - 1])
        m[n - 1] = (ys[n - 1] - ys[n - 2]) / (xs[n - 1] - xs[n - 2])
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
        val dx3 = dx2 * dx
        val h00 = 2f * dx3 - 3f * dx2 + 1f
        val h10 = dx3 - 2f * dx2 + dx
        val h01 = -2f * dx3 + 3f * dx2
        val h11 = dx3 - dx2
        return h00 * ys[ival] + h10 * h * m[ival] + h01 * ys[ival + 1] + h11 * h * m[ival + 1]
    }

    /** dt_draw_curve_calc_value: the curve's value at [t] clamped to [0, 1] (`null` for non-monotonic knots). */
    fun curveValue(ch: Int, t: Float): Float? = splineValue(ch, t)?.coerceIn(0f, 1f)

    /**
     * CurveDataSample: the drawn curve sampled at [res] points over [0, 1], each clamped to [0, 1] through the
     * output resolution (desktop's 0x10000 fixed point with the +0.5 rounding). `null` for non-monotonic knots.
     */
    fun curveLut(ch: Int, res: Int = CURVE_RES): FloatArray? {
        val (xs, ys) = anchors(ch) ?: return null
        val n = xs.size
        val m = FloatArray(n)
        m[0] = (ys[1] - ys[0]) / (xs[1] - xs[0])
        for (i in 1 until n - 1) m[i] = (ys[i + 1] - ys[i - 1]) / (xs[i + 1] - xs[i - 1])
        m[n - 1] = (ys[n - 1] - ys[n - 2]) / (xs[n - 1] - xs[n - 2])
        val out = FloatArray(res)
        val firstPointX = (xs[0] * (res - 1)).toInt()
        val lastPointX = (xs[n - 1] * (res - 1)).toInt()
        val firstPointY = (ys[0] * 0xFFFF).toInt()
        val lastPointY = (ys[n - 1] * 0xFFFF).toInt()
        for (i in 0 until res) {
            out[i] = when {
                i < firstPointX -> firstPointY / 65536f
                i > lastPointX -> lastPointY / 65536f
                else -> {
                    val t = i / (res - 1f)
                    var ival = n - 2
                    for (j in 0 until n - 2) {
                        if (t < xs[j + 1]) {
                            ival = j
                            break
                        }
                    }
                    val h = xs[ival + 1] - xs[ival]
                    val dx = (t - xs[ival]) / h
                    val dx2 = dx * dx
                    val dx3 = dx2 * dx
                    val v = (2f * dx3 - 3f * dx2 + 1f) * ys[ival] +
                        (dx3 - 2f * dx2 + dx) * h * m[ival] +
                        (-2f * dx3 + 3f * dx2) * ys[ival + 1] +
                        (dx3 - dx2) * h * m[ival + 1]
                    ((v * 0xFFFF + 0.5f).toInt()).coerceIn(0, 0xFFFF) / 65536f
                }
            }
        }
        return out
    }

    /**
     * A drag starts at (mouseX, mouseY) (both in [0, 1], y up): the brush then follows the pointer with the offset
     * captured here (denoiseprofile_button_press: mouse_pick = curve value under the pointer minus the pointer y).
     */
    fun press(mouseX: Float, mouseY: Float) {
        dragging = true
        pick = (curveValue(channel, mouseX.coerceIn(0f, 1f)) ?: 0f) - mouseY
    }

    /**
     * A drag move: dt_iop_denoiseprofile_get_params paints every band's y toward the pointer with a gaussian
     * falloff of [brushRadius] around the pointer's x. The x knots are not changed (desktop 5.6.2's x_move is
     * never set).
     */
    fun drag(mouseX: Float, mouseY: Float) {
        if (!dragging) return
        val mx = mouseX.coerceIn(0f, 1f)
        val target = mouseY.coerceIn(0f, 1f) + pick
        val rad2 = brushRadius * brushRadius
        for (k in 0 until BANDS) {
            val dx = mx - x(channel, k)
            val f = exp(-(dx * dx) / rad2)
            setY(channel, k, (1f - f) * y(channel, k) + f * target)
        }
    }

    fun release() {
        dragging = false
    }

    /** Double-tap: reset the current channel's curve to the module defaults (denoiseprofile_button_press). */
    fun resetChannel() {
        val defaults = ModuleLayouts.defaultParams(operation) ?: return
        val d = ByteBuffer.wrap(defaults).order(ByteOrder.LITTLE_ENDIAN)
        val p = ByteBuffer.wrap(params).order(ByteOrder.LITTLE_ENDIAN)
        for (k in 0 until BANDS) {
            p.putFloat(X_OFFSET + (channel * BANDS + k) * 4, d.getFloat(X_OFFSET + (channel * BANDS + k) * 4))
            p.putFloat(Y_OFFSET + (channel * BANDS + k) * 4, d.getFloat(Y_OFFSET + (channel * BANDS + k) * 4))
        }
    }

    /** Whether the channel's curve still equals the defaults. */
    fun isDefaultChannel(ch: Int): Boolean {
        val defaults = ModuleLayouts.defaultParams(operation) ?: return false
        val d = ByteBuffer.wrap(defaults).order(ByteOrder.LITTLE_ENDIAN)
        val p = buf()
        for (k in 0 until BANDS) {
            if (p.getFloat(X_OFFSET + (ch * BANDS + k) * 4) != d.getFloat(X_OFFSET + (ch * BANDS + k) * 4)) return false
            if (p.getFloat(Y_OFFSET + (ch * BANDS + k) * 4) != d.getFloat(Y_OFFSET + (ch * BANDS + k) * 4)) return false
        }
        return true
    }

    /** The edited whole-params blob (accepted through EditSession.setParams). */
    fun params(): ByteArray = params.copyOf()
}
