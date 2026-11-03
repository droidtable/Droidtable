// SPDX-License-Identifier: GPL-3.0-or-later
package darkdroid.storage

import darkdroid.storage.ModuleLayouts.CC_CHROMA
import darkdroid.storage.ModuleLayouts.CC_FLUO
import darkdroid.storage.ModuleLayouts.CC_HUE
import darkdroid.storage.ModuleLayouts.CC_ILLUMINANT
import darkdroid.storage.ModuleLayouts.CC_LED
import darkdroid.storage.ModuleLayouts.CC_TEMPERATURE
import darkdroid.storage.ModuleLayouts.CC_X
import darkdroid.storage.ModuleLayouts.CC_Y

/**
 * How white balance (`temperature`) and color calibration (`channelmixerrgb`) depend on each other, and the parameter
 * sync color calibration's desktop GUI does between its CAT controls (`gui_changed`, `_illum_xy_callback`).
 *
 * darktable's modern chromatic adaptation splits the work: white balance stays at "camera reference" (D65) and
 * color calibration's CAT adapts the illuminant. Both adapting would apply the white balance twice, so while the CAT
 * is active the darkroom locks the white balance coefficients; with adaptation "none" (or illuminant "same as
 * pipeline") the CAT does nothing and white balance is edited instead.
 */
object ColorCalibration {
    /** GUI state the desktop keeps between edits (the last daylight/Planckian temperature and the last hue). */
    class GuiState(var lastDaylight: Float, var lastBlackbody: Float, var lastHue: Float)

    fun guiState(read: (ModuleLayouts.Field) -> Float): GuiState {
        val t = read(CC_TEMPERATURE)
        return GuiState(t, t, Illuminants.hueChroma(read(CC_X), read(CC_Y))[0])
    }

    /** Whether color calibration adapts the white balance: on, adaptation not "none", illuminant not "same as pipeline". */
    fun catActive(on: Boolean, adaptation: Int, illuminant: Int): Boolean =
        on && adaptation != ModuleLayouts.ADAPTATION_NONE && illuminant != Illuminants.PIPE

    /** Hue (degrees) and chroma (%) the custom illuminant sliders show; a neutral illuminant keeps the last hue. */
    fun hueChroma(read: (ModuleLayouts.Field) -> Float, state: GuiState): FloatArray {
        val hc = Illuminants.hueChroma(read(CC_X), read(CC_Y))
        if (hc[1] < 1e-4f) hc[0] = state.lastHue else state.lastHue = hc[0]
        return hc
    }

    /**
     * The parameter writes that setting [field] to [value] causes: the field itself and the x/y/temperature the
     * desktop GUI derives from it. [read] gives the current (pre-edit) values.
     */
    fun writes(
        field: ModuleLayouts.Field,
        value: Float,
        read: (ModuleLayouts.Field) -> Float,
        state: GuiState,
    ): List<Pair<ModuleLayouts.Field, Float>> {
        if (field == CC_HUE || field == CC_CHROMA) {
            val hc = hueChroma(read, state)
            if (field == CC_HUE) {
                hc[0] = value
                state.lastHue = value
            } else {
                hc[1] = value
            }
            val xy = Illuminants.hueChromaToXy(hc[0], hc[1])
            return listOf(CC_X to xy[0], CC_Y to xy[1], CC_TEMPERATURE to Illuminants.customTemperature(xy[0], xy[1]))
        }
        if (field != CC_ILLUMINANT && field != CC_FLUO && field != CC_LED && field != CC_TEMPERATURE) return listOf(field to value)

        val values = HashMap<ModuleLayouts.Field, Float>()
        fun current(f: ModuleLayouts.Field) = values[f] ?: read(f)
        values[field] = value
        val illuminant = Math.round(current(CC_ILLUMINANT))
        if (field == CC_ILLUMINANT) {
            when (illuminant) {
                Illuminants.D -> values[CC_TEMPERATURE] = state.lastDaylight
                Illuminants.BB -> values[CC_TEMPERATURE] = state.lastBlackbody
            }
        } else if (field == CC_TEMPERATURE) {
            when (illuminant) {
                Illuminants.D -> state.lastDaylight = value
                Illuminants.BB -> state.lastBlackbody = value
            }
        }
        var x = current(CC_X)
        var y = current(CC_Y)
        if (illuminant != Illuminants.CUSTOM && illuminant != Illuminants.CAMERA) {
            Illuminants.toXy(illuminant, current(CC_TEMPERATURE), Math.round(current(CC_FLUO)), Math.round(current(CC_LED)))?.let {
                x = it[0]
                y = it[1]
                values[CC_X] = x
                values[CC_Y] = y
            }
        }
        if (illuminant != Illuminants.D && illuminant != Illuminants.BB && illuminant != Illuminants.CAMERA) {
            values[CC_TEMPERATURE] = Illuminants.closestTemperature(x, y)
        }
        return listOf(field to value) + values.filterKeys { it != field }.toList()
    }

    /**
     * The darkroom warnings about the dependency, like the desktop's: [catActive] is the CAT state, [wbOn]/[wbPreset]
     * describe white balance (`null` when the photo has no editable white balance).
     *
     * For a non-raw image ([raw] `false`) desktop darktable never reports white balance as missing (its default is
     * off there), and reports it applied twice only when the coefficients differ from the D65 ones, which are 1/1/1
     * without camera matrix ([wbCoefficients] red, green, blue).
     */
    fun warnings(
        catActive: Boolean,
        wbOn: Boolean?,
        wbPreset: Int?,
        raw: Boolean = true,
        wbCoefficients: List<Float> = emptyList(),
    ): List<String> {
        if (!catActive || wbOn == null) return emptyList()
        if (!raw) return if (wbOn && wbCoefficients.any { it != 1f }) listOf(WARNING_WB_TWICE) else emptyList()
        if (!wbOn) return listOf(WARNING_WB_MISSING)
        if (wbPreset != ModuleLayouts.WB_PRESET_D65 && wbPreset != ModuleLayouts.WB_PRESET_D65_LATE) return listOf(WARNING_WB_TWICE)
        return emptyList()
    }

    const val WARNING_WB_TWICE =
        "White balance applied twice: color calibration adapts the illuminant, so white balance should be " +
            "\"camera reference\". Set it in darktable, or set the adaptation to \"none\"."
    const val WARNING_WB_MISSING =
        "White balance is off: color calibration expects white balance at \"camera reference\". Switch it on."
    const val NOTE_WB_LOCKED =
        "Locked: color calibration adapts the white balance (CAT). Set its adaptation to \"none\" to edit the " +
            "coefficients here."
}
