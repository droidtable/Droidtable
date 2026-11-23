// SPDX-License-Identifier: GPL-3.0-or-later
package droidtable.ui

import droidtable.storage.ModuleLayouts
import droidtable.storage.ModuleLayouts.Field
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.round
import kotlin.math.sqrt

/** AgX's params as the GUI sees them: one value per field of [ModuleLayouts.AGX] (toggles and the enum as 0/1/n). */
class AgxParams private constructor(private val v: FloatArray) {
    operator fun get(f: Field): Float = v[f.offset / 4]
    operator fun set(f: Field, value: Float) { v[f.offset / 4] = value }
    fun copy() = AgxParams(v.copyOf())
    fun on(f: Field) = get(f) >= 0.5f

    companion object {
        private const val SLOTS = ModuleLayouts.AGX_SIZE / 4
        fun read(rd: (Field) -> Float): AgxParams =
            AgxParams(FloatArray(SLOTS)).also { p -> ModuleLayouts.AGX.forEach { p[it] = rd(it) } }
    }
}

/**
 * Ports of darktable 5.6.2 agx.c's GUI-side math (golden-tested against the C code in AgxMathTest): the tone curve
 * (`_calculate_tone_mapping_params`, `_apply_curve`) for the graph and the curve warnings, the cascades of
 * `gui_changed` (the pivot keeps its EV when the exposure range changes, dynamic range scaling scales black and white,
 * auto gamma), the "reset primaries" presets, "set from above", the color pickers (`color_picker_apply`) and "read
 * exposure". C's float math is followed (pow/log through doubles, rounded back to float).
 */
object AgxMath {
    private const val EPSILON = 1e-6f
    private const val DEFAULT_GAMMA = 2.2f
    private val L = ModuleLayouts

    class ToneMapping(
        val blackEv: Float, val whiteEv: Float, val rangeEv: Float, val gamma: Float,
        val pivotX: Float, val pivotY: Float,
        val targetBlack: Float, val toePower: Float, val toeTransitionX: Float, val toeTransitionY: Float,
        val toeScale: Float, val needConvexToe: Boolean, val toeFallbackCoefficient: Float, val toeFallbackPower: Float,
        val slope: Float, val intercept: Float,
        val targetWhite: Float, val shoulderPower: Float, val shoulderTransitionX: Float, val shoulderTransitionY: Float,
        val shoulderScale: Float, val needConcaveShoulder: Boolean,
        val shoulderFallbackCoefficient: Float, val shoulderFallbackPower: Float,
    )

    private fun powf(x: Float, y: Float): Float = x.toDouble().pow(y.toDouble()).toFloat()
    private fun log2f(x: Float): Float = (ln(x.toDouble()) / ln(2.0)).toFloat()
    private fun clampf(x: Float, lo: Float, hi: Float): Float = if (x < lo) lo else if (x > hi) hi else x

    private fun pivotYAtGamma(p: AgxParams, gamma: Float): Float =
        powf(clampf(p[L.AGX_PIVOT_Y], p[L.AGX_TARGET_BLACK], p[L.AGX_TARGET_WHITE]), 1f / gamma)

    /** `_adjust_pivot`: the clamped pivot x and the gamma (computed when auto gamma is on). */
    private fun pivotXAndGamma(p: AgxParams): Pair<Float, Float> {
        val pivotX = clampf(p[L.AGX_PIVOT_X], EPSILON, 1f - EPSILON)
        val gamma = if (p.on(L.AGX_AUTO_GAMMA)) {
            if (pivotX > 0f && p[L.AGX_PIVOT_Y] > 0f) log2f(p[L.AGX_PIVOT_Y]) / log2f(pivotX) else p[L.AGX_GAMMA]
        } else p[L.AGX_GAMMA]
        return pivotX to gamma
    }

    private fun scale(limitX: Float, limitY: Float, transitionX: Float, transitionY: Float, slope: Float, power: Float): Float {
        val projectedRise = slope * max(EPSILON, limitX - transitionX)
        val actualRise = max(EPSILON, limitY - transitionY)
        val base = max(EPSILON, powf(actualRise, -power) - powf(projectedRise, -power))
        return min(1e9f, powf(base, -1f / power))
    }

    private fun slopeGammaCompensation(gamma: Float, pivotY: Float, p: AgxParams): Float {
        val pivotYAtDefault = pivotYAtGamma(p, DEFAULT_GAMMA)
        val current = gamma * powf(max(EPSILON, pivotY), gamma - 1f)
        val default = DEFAULT_GAMMA * powf(max(EPSILON, pivotYAtDefault), DEFAULT_GAMMA - 1f)
        return current / default
    }

    /** agx.c `_calculate_tone_mapping_params` (the curve part). */
    fun toneMapping(p: AgxParams): ToneMapping {
        val whiteEv = p[L.AGX_WHITE]
        val blackEv = p[L.AGX_BLACK]
        val rangeEv = whiteEv - blackEv
        val (pivotX, gamma) = pivotXAndGamma(p)
        val pivotY = pivotYAtGamma(p, gamma)
        val rangeAdjustedSlope = p[L.AGX_CONTRAST] * (rangeEv / 16.5f)
        val slope = rangeAdjustedSlope / slopeGammaCompensation(gamma, pivotY, p)

        // toe
        val targetBlack = powf(p[L.AGX_TARGET_BLACK], 1f / gamma)
        val toePower = max(0.01f, p[L.AGX_TOE_POWER])
        val toeLengthY = (pivotY - targetBlack) * p[L.AGX_TOE_START]
        var dxBelow = toeLengthY / slope
        val toeTransitionX = max(EPSILON, pivotX - dxBelow)
        dxBelow = pivotX - toeTransitionX
        val toeTransitionY = pivotY - slope * dxBelow
        val toeScale = -scale(1f, 1f - targetBlack, 1f - toeTransitionX, 1f - toeTransitionY, slope, toePower)
        val toeLengthX = toeTransitionX
        val toeDy = max(EPSILON, toeTransitionY - targetBlack)
        val needConvexToe = toeDy / toeLengthX > slope
        val toeFallbackPower = slope * toeLengthX / toeDy
        val toeFallbackCoefficient = toeDy / powf(toeLengthX, toeFallbackPower)
        val intercept = toeTransitionY - slope * toeTransitionX

        // shoulder
        val targetWhite = powf(p[L.AGX_TARGET_WHITE], 1f / gamma)
        val shoulderLengthY = (targetWhite - pivotY) * p[L.AGX_SHOULDER_START]
        var dxAbove = shoulderLengthY / slope
        val shoulderTransitionX = min(1f - EPSILON, pivotX + dxAbove)
        dxAbove = shoulderTransitionX - pivotX
        val shoulderTransitionY = pivotY + slope * dxAbove
        val shoulderPower = max(0.01f, p[L.AGX_SHOULDER_POWER])
        val shoulderScale = scale(1f, targetWhite, shoulderTransitionX, shoulderTransitionY, slope, shoulderPower)
        val shoulderLengthX = 1f - shoulderTransitionX
        val shoulderDy = max(EPSILON, targetWhite - shoulderTransitionY)
        val needConcaveShoulder = shoulderDy / shoulderLengthX > slope
        val shoulderFallbackPower = slope * shoulderLengthX / shoulderDy
        val shoulderFallbackCoefficient = shoulderDy / powf(shoulderLengthX, shoulderFallbackPower)

        return ToneMapping(
            blackEv, whiteEv, rangeEv, gamma, pivotX, pivotY,
            targetBlack, toePower, toeTransitionX, toeTransitionY, toeScale, needConvexToe,
            toeFallbackCoefficient, toeFallbackPower, slope, intercept,
            targetWhite, shoulderPower, shoulderTransitionX, shoulderTransitionY, shoulderScale, needConcaveShoulder,
            shoulderFallbackCoefficient, shoulderFallbackPower,
        )
    }

    private fun sigmoid(x: Float, power: Float): Float = x / powf(1f + powf(x, power), 1f / power)

    private fun scaledSigmoid(x: Float, scale: Float, slope: Float, power: Float, tx: Float, ty: Float): Float =
        scale * sigmoid(slope * (x - tx) / scale, power) + ty

    /** agx.c `_apply_curve`: the curve's output (before linearization) at the log-encoded input [x] in 0..1. */
    fun applyCurve(x: Float, t: ToneMapping): Float {
        val result = when {
            x < t.toeTransitionX -> if (t.needConvexToe) {
                if (x < 0f) t.targetBlack else t.targetBlack + max(0f, t.toeFallbackCoefficient * powf(x, t.toeFallbackPower))
            } else scaledSigmoid(x, t.toeScale, t.slope, t.toePower, t.toeTransitionX, t.toeTransitionY)
            x <= t.shoulderTransitionX -> t.slope * x + t.intercept
            else -> if (t.needConcaveShoulder) {
                if (x >= 1f) t.targetWhite
                else t.targetWhite - max(0f, t.shoulderFallbackCoefficient * powf(1f - x, t.shoulderFallbackPower))
            } else scaledSigmoid(x, t.shoulderScale, t.slope, t.shoulderPower, t.shoulderTransitionX, t.shoulderTransitionY)
        }
        return clampf(result, t.targetBlack, t.targetWhite)
    }

    // ---- the pivot's EV display (_update_pivot_slider_settings: factor = range, offset = black) ----

    /** The pivot's input exposure in EV relative to mid-gray, as desktop's slider shows it. */
    fun pivotEv(p: AgxParams): Float = p[L.AGX_PIVOT_X] * (p[L.AGX_WHITE] - p[L.AGX_BLACK]) + p[L.AGX_BLACK]

    /** The pivot slider's default: 0 EV with the current range (`_update_pivot_slider_settings`). */
    fun pivotDefault(p: AgxParams): Float = -p[L.AGX_BLACK] / (p[L.AGX_WHITE] - p[L.AGX_BLACK])

    /** `_update_pivot_x`: keeps the pivot's EV (clamped into the new range) after the range changed. */
    fun keepPivotEv(p: AgxParams, oldBlack: Float, oldWhite: Float) {
        val black = p[L.AGX_BLACK]
        val white = p[L.AGX_WHITE]
        val pivotEv = oldBlack + p[L.AGX_PIVOT_X] * (oldWhite - oldBlack)
        p[L.AGX_PIVOT_X] = (clampf(pivotEv, black, white) - black) / (white - black)
    }

    /**
     * The gamma desktop's auto gamma writes (gui_changed: `_adjust_pivot`'s gamma set on the curve gamma slider, which
     * stores it rounded to the slider's 2 digits and clamped to its hard range); `null` while auto gamma is off.
     */
    fun autoGamma(p: AgxParams): Float? {
        if (!p.on(L.AGX_AUTO_GAMMA)) return null
        val g = clampf(pivotXAndGamma(p).second, L.AGX_GAMMA.min, L.AGX_GAMMA.max)
        return if (g.isNaN()) null else (round(g * 100.0) / 100.0).toFloat()
    }

    /**
     * agx.c `gui_changed` after [field] changed from [previous] (the new value is already in [p]): black/white keep the
     * pivot's EV, dynamic range scaling scales black and white by the same ratio, and auto gamma recomputes the gamma.
     */
    fun changed(p: AgxParams, field: Field, previous: Float) {
        when (field) {
            L.AGX_BLACK -> keepPivotEv(p, previous, p[L.AGX_WHITE])
            L.AGX_WHITE -> keepPivotEv(p, p[L.AGX_BLACK], previous)
            L.AGX_DR_SCALING -> {
                val ratio = (p[L.AGX_DR_SCALING] - previous) / (previous + 1f)
                val oldBlack = p[L.AGX_BLACK]
                val oldWhite = p[L.AGX_WHITE]
                p[L.AGX_BLACK] = oldBlack * (1f + ratio)
                p[L.AGX_WHITE] = oldWhite * (1f + ratio)
                keepPivotEv(p, oldBlack, oldWhite)
            }
        }
        autoGamma(p)?.let { p[L.AGX_GAMMA] = it }
    }

    // ---- primaries ----

    enum class PrimariesPreset(val label: String) { BLENDER_LIKE("blender-like"), SMOOTH("smooth"), UNMODIFIED("unmodified") }

    private fun deg2rad(d: Float) = (d * Math.PI / 180.0).toFloat()

    /** The "reset primaries" menu (`_set_blenderlike_primaries`, `_set_smooth_primaries`, `_set_unmodified_primaries`). */
    fun resetPrimaries(p: AgxParams, preset: PrimariesPreset) {
        p[L.AGX_DISABLE_PRIMARIES] = 0f
        p[L.AGX_REVERSE_ALL] = 0f
        when (preset) {
            PrimariesPreset.BLENDER_LIKE -> {
                p[L.AGX_BASE_PRIMARIES] = L.AGX_REC2020.toFloat()
                p[L.AGX_RED_INSET] = 0.29462451f; p[L.AGX_GREEN_INSET] = 0.25861925f; p[L.AGX_BLUE_INSET] = 0.14641371f
                p[L.AGX_RED_ROTATION] = 0.03540329f; p[L.AGX_GREEN_ROTATION] = -0.02108586f
                p[L.AGX_BLUE_ROTATION] = -0.06305724f
                p[L.AGX_MASTER_OUTSET] = 1f; p[L.AGX_MASTER_UNROTATION] = 0f
                p[L.AGX_RED_OUTSET] = 0.290776401758f; p[L.AGX_GREEN_OUTSET] = 0.263155400753f
                p[L.AGX_BLUE_OUTSET] = 0.045810721815f
                copyRotations(p)
            }
            PrimariesPreset.SMOOTH -> {
                p[L.AGX_BASE_PRIMARIES] = L.AGX_WORK_PROFILE.toFloat()
                p[L.AGX_RED_INSET] = 0.1f; p[L.AGX_GREEN_INSET] = 0.1f; p[L.AGX_BLUE_INSET] = 0.15f
                p[L.AGX_RED_ROTATION] = deg2rad(2f); p[L.AGX_GREEN_ROTATION] = deg2rad(-1f)
                p[L.AGX_BLUE_ROTATION] = deg2rad(-3f)
                p[L.AGX_MASTER_OUTSET] = 0f
                p[L.AGX_RED_OUTSET] = p[L.AGX_RED_INSET]; p[L.AGX_GREEN_OUTSET] = p[L.AGX_GREEN_INSET]
                p[L.AGX_BLUE_OUTSET] = p[L.AGX_BLUE_INSET]
                p[L.AGX_MASTER_UNROTATION] = 1f
                copyRotations(p)
            }
            PrimariesPreset.UNMODIFIED -> {
                p[L.AGX_BASE_PRIMARIES] = L.AGX_REC2020.toFloat()
                listOf(L.AGX_RED_INSET, L.AGX_RED_ROTATION, L.AGX_GREEN_INSET, L.AGX_GREEN_ROTATION, L.AGX_BLUE_INSET,
                    L.AGX_BLUE_ROTATION, L.AGX_RED_OUTSET, L.AGX_RED_UNROTATION, L.AGX_GREEN_OUTSET,
                    L.AGX_GREEN_UNROTATION, L.AGX_BLUE_OUTSET, L.AGX_BLUE_UNROTATION).forEach { p[it] = 0f }
                p[L.AGX_MASTER_OUTSET] = 1f; p[L.AGX_MASTER_UNROTATION] = 1f
            }
        }
    }

    private fun copyRotations(p: AgxParams) {
        p[L.AGX_RED_UNROTATION] = p[L.AGX_RED_ROTATION]
        p[L.AGX_GREEN_UNROTATION] = p[L.AGX_GREEN_ROTATION]
        p[L.AGX_BLUE_UNROTATION] = p[L.AGX_BLUE_ROTATION]
    }

    /** "set from above" (`_set_post_curve_primaries_from_pre_callback`): completely reverse, but keep it editable. */
    fun setFromAbove(p: AgxParams) {
        p[L.AGX_MASTER_OUTSET] = 1f
        p[L.AGX_MASTER_UNROTATION] = 1f
        p[L.AGX_RED_OUTSET] = p[L.AGX_RED_INSET]
        p[L.AGX_GREEN_OUTSET] = p[L.AGX_GREEN_INSET]
        p[L.AGX_BLUE_OUTSET] = p[L.AGX_BLUE_INSET]
        copyRotations(p)
    }

    // ---- color pickers (color_picker_apply) and "read exposure" ----

    enum class Picker { BLACK, WHITE, AUTO_TUNE, PIVOT_X, PIVOT_XY }

    private fun relativeEv(value: Float, p: AgxParams, lo: Float, hi: Float): Float =
        clampf(log2f(max(EPSILON, value) / 0.18f) * (1f + p[L.AGX_DR_SCALING]), lo, hi)

    /** `_apply_auto_black_exposure`: [minimum] is min3 of the picked area's minimum. */
    fun pickBlack(p: AgxParams, minimum: Float) {
        p[L.AGX_BLACK] = relativeEv(minimum, p, -20f, -0.1f)
    }

    /** `_apply_auto_white_exposure`: [maximum] is max3 of the picked area's maximum. */
    fun pickWhite(p: AgxParams, maximum: Float) {
        p[L.AGX_WHITE] = relativeEv(maximum, p, 0.1f, 20f)
    }

    private fun pickedPivotX(p: AgxParams, luminance: Float): Float {
        val black = p[L.AGX_BLACK]
        val white = p[L.AGX_WHITE]
        val ev = clampf(log2f(max(EPSILON, luminance) / 0.18f), black, white)
        return (ev - black) / (white - black)
    }

    /** `_apply_auto_pivot_x`: moves the pivot's input to the picked [luminance], keeping its output. */
    fun pickPivotX(p: AgxParams, luminance: Float) {
        p[L.AGX_PIVOT_X] = pickedPivotX(p, luminance)
    }

    /** `_apply_auto_pivot_xy`: moves the pivot to the picked [luminance] and keeps that point's current output. */
    fun pickPivotXY(p: AgxParams, luminance: Float) {
        val x = pickedPivotX(p, luminance)
        val y = applyCurve(x, toneMapping(p))
        p[L.AGX_PIVOT_Y] = powf(y, p[L.AGX_GAMMA])
        p[L.AGX_PIVOT_X] = x
    }

    /**
     * `color_picker_apply` after the picker [which] measured: the picker's own update, then the pivot keeps its EV in
     * the (possibly changed) range. [minimum]/[maximum]/[luminance] are the values
     * the picker needs (dd_host_agx_pick); the others are ignored.
     */
    fun applyPick(p: AgxParams, which: Picker, minimum: Float = 0f, maximum: Float = 0f, luminance: Float = 0f) {
        val oldBlack = p[L.AGX_BLACK]
        val oldWhite = p[L.AGX_WHITE]
        when (which) {
            Picker.BLACK -> pickBlack(p, minimum)
            Picker.WHITE -> pickWhite(p, maximum)
            Picker.AUTO_TUNE -> { pickBlack(p, minimum); pickWhite(p, maximum) }
            Picker.PIVOT_X -> pickPivotX(p, luminance)
            Picker.PIVOT_XY -> pickPivotXY(p, luminance)
        }
        // color_picker_apply sets the auto gamma only on the slider, inside a GUI update: the param keeps its value
        keepPivotEv(p, oldBlack, oldWhite)
    }

    /** `_adjust_relative_exposure_from_exposure_params` for the effective [exposure] (EV) of the exposure module. */
    fun readExposure(p: AgxParams, exposure: Float) {
        val oldBlack = p[L.AGX_BLACK]
        val oldWhite = p[L.AGX_WHITE]
        val scaling = 1f + p[L.AGX_DR_SCALING]
        p[L.AGX_BLACK] = clampf((-8f + 0.5f * exposure) * scaling, -20f, -0.1f)
        p[L.AGX_WHITE] = clampf(((4.0 + 0.8 * exposure) * scaling).toFloat(), 0.1f, 20f)
        keepPivotEv(p, oldBlack, oldWhite)
    }

    // ---- the graph's guides (_agx_draw_curve) ----

    /** The linear output guides (fractions of display white) and their y on the graph (before linearization). */
    val LINEAR_GUIDES = floatArrayOf(0.18f / 16f, 0.18f / 8f, 0.18f / 4f, 0.18f / 2f, 0.18f, 0.18f * 2f, 0.18f * 4f, 1f)

    fun guideY(linear: Float, t: ToneMapping): Float = powf(linear, 1f / t.gamma)

    /** The whole EVs with a vertical guide, and whether each gets a label (every 5 EV and both ends). */
    fun evGuides(t: ToneMapping): List<Pair<Int, Boolean>> {
        if (t.rangeEv <= EPSILON) return emptyList()
        val first = kotlin.math.ceil(t.blackEv).toInt()
        val last = floor(t.whiteEv).toInt()
        return (first..last).map { ev -> ev to (ev % 5 == 0 || ev == first || ev == last) }
    }

    /** The x (0..1) of [ev] on the graph. */
    fun evX(ev: Int, t: ToneMapping): Float = clampf((ev - t.blackEv) / t.rangeEv, 0f, 1f)

}
