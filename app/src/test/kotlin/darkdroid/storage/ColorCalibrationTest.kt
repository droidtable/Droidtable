// SPDX-License-Identifier: GPL-3.0-or-later
package darkdroid.storage

import darkdroid.storage.ModuleLayouts.CC_CHROMA
import darkdroid.storage.ModuleLayouts.CC_FLUO
import darkdroid.storage.ModuleLayouts.CC_GAMUT
import darkdroid.storage.ModuleLayouts.CC_HUE
import darkdroid.storage.ModuleLayouts.CC_ILLUMINANT
import darkdroid.storage.ModuleLayouts.CC_LED
import darkdroid.storage.ModuleLayouts.CC_TEMPERATURE
import darkdroid.storage.ModuleLayouts.CC_X
import darkdroid.storage.ModuleLayouts.CC_Y
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ColorCalibrationTest {
    private fun reader(vararg values: Pair<ModuleLayouts.Field, Float>): (ModuleLayouts.Field) -> Float {
        val m = mapOf(CC_ILLUMINANT to 2f, CC_FLUO to 2f, CC_LED to 4f, CC_TEMPERATURE to 6044f, CC_X to 0.32f, CC_Y to 0.34f) + values
        return { m.getValue(it) }
    }

    @Test
    fun theCatIsActiveOnlyWhenItAdapts() {
        assertTrue(ColorCalibration.catActive(true, 1, Illuminants.D))
        assertFalse(ColorCalibration.catActive(false, 1, Illuminants.D))
        assertFalse(ColorCalibration.catActive(true, ModuleLayouts.ADAPTATION_NONE, Illuminants.D))
        assertFalse(ColorCalibration.catActive(true, 1, Illuminants.PIPE))
    }

    @Test
    fun otherFieldsAreWrittenAlone() {
        val read = reader()
        assertEquals(listOf(CC_GAMUT to 2f), ColorCalibration.writes(CC_GAMUT, 2f, read, ColorCalibration.guiState(read)))
    }

    @Test
    fun choosingDaylightRestoresTheLastDaylightTemperature() {
        val read = reader(CC_ILLUMINANT to Illuminants.F.toFloat())
        val state = ColorCalibration.GuiState(5000f, 3200f, 0f)
        val w = ColorCalibration.writes(CC_ILLUMINANT, Illuminants.D.toFloat(), read, state).toMap()
        assertEquals(2f, w.getValue(CC_ILLUMINANT), 0f)
        assertEquals(5000f, w.getValue(CC_TEMPERATURE), 0f)
        val xy = Illuminants.daylightXy(5000f)
        assertEquals(xy[0], w.getValue(CC_X), 0f)
        assertEquals(xy[1], w.getValue(CC_Y), 0f)
        val bb = ColorCalibration.writes(CC_ILLUMINANT, Illuminants.BB.toFloat(), read, state).toMap()
        assertEquals(3200f, bb.getValue(CC_TEMPERATURE), 0f)
    }

    @Test
    fun aTemperatureEditIsRememberedPerLocus() {
        val state = ColorCalibration.GuiState(5000f, 3200f, 0f)
        ColorCalibration.writes(CC_TEMPERATURE, 5600f, reader(), state)
        assertEquals(5600f, state.lastDaylight, 0f)
        ColorCalibration.writes(CC_TEMPERATURE, 2800f, reader(CC_ILLUMINANT to Illuminants.BB.toFloat()), state)
        assertEquals(2800f, state.lastBlackbody, 0f)
        assertEquals(5600f, state.lastDaylight, 0f)
    }

    @Test
    fun fluorescentSetsItsChromaticityAndTheClosestTemperature() {
        val read = reader(CC_ILLUMINANT to Illuminants.F.toFloat())
        val w = ColorCalibration.writes(CC_FLUO, 6f, read, ColorCalibration.guiState(read)).toMap()
        assertEquals(6f, w.getValue(CC_FLUO), 0f)
        assertEquals(0.31292f, w.getValue(CC_X), 0f)
        assertEquals(0.32933f, w.getValue(CC_Y), 0f)
        assertEquals(Illuminants.closestTemperature(0.31292f, 0.32933f), w.getValue(CC_TEMPERATURE), 0f)
    }

    @Test
    fun customKeepsItsChromaticity() {
        val read = reader(CC_ILLUMINANT to Illuminants.D.toFloat())
        val w = ColorCalibration.writes(CC_ILLUMINANT, Illuminants.CUSTOM.toFloat(), read, ColorCalibration.guiState(read)).toMap()
        assertEquals(setOf(CC_ILLUMINANT, CC_TEMPERATURE), w.keys)
        assertEquals(Illuminants.closestTemperature(0.32f, 0.34f), w.getValue(CC_TEMPERATURE), 0f)
    }

    @Test
    fun hueAndChromaWriteXyAndTheirTemperature() {
        val read = reader(CC_ILLUMINANT to Illuminants.CUSTOM.toFloat())
        val state = ColorCalibration.guiState(read)
        val chroma = ColorCalibration.hueChroma(read, state)[1]
        val w = ColorCalibration.writes(CC_HUE, 90f, read, state).toMap()
        assertEquals(setOf(CC_X, CC_Y, CC_TEMPERATURE), w.keys)
        assertEquals(90f, state.lastHue, 0f)
        val hc = Illuminants.hueChroma(w.getValue(CC_X), w.getValue(CC_Y))
        assertEquals(90f, hc[0], 1e-2f)
        assertEquals(chroma, hc[1], 1e-2f)
        assertEquals(Illuminants.customTemperature(w.getValue(CC_X), w.getValue(CC_Y)), w.getValue(CC_TEMPERATURE), 0f)
        val c = ColorCalibration.writes(CC_CHROMA, 0f, read, state).toMap()
        assertEquals(0f, Illuminants.hueChroma(c.getValue(CC_X), c.getValue(CC_Y))[1], 1e-3f)
    }

    @Test
    fun aNeutralIlluminantKeepsTheLastHue() {
        val state = ColorCalibration.GuiState(5000f, 5000f, 123f)
        val hc = ColorCalibration.hueChroma(reader(CC_X to 0.34567f, CC_Y to 0.35850f), state)
        assertEquals(123f, hc[0], 0f)
    }

    @Test
    fun warnsWhenWhiteBalanceIsMissingOrAppliedTwice() {
        assertEquals(emptyList<String>(), ColorCalibration.warnings(false, true, 0))
        assertEquals(emptyList<String>(), ColorCalibration.warnings(true, null, null))
        assertEquals(listOf(ColorCalibration.WARNING_WB_MISSING), ColorCalibration.warnings(true, false, 4))
        assertEquals(listOf(ColorCalibration.WARNING_WB_TWICE), ColorCalibration.warnings(true, true, 0))
        assertEquals(emptyList<String>(), ColorCalibration.warnings(true, true, ModuleLayouts.WB_PRESET_D65))
        assertEquals(emptyList<String>(), ColorCalibration.warnings(true, true, ModuleLayouts.WB_PRESET_D65_LATE))
    }

    @Test
    fun aNonRawWarnsOnlyAboutCoefficientsThatDifferFromItsNeutralD65() {
        val neutral = listOf(1f, 1f, 1f)
        assertEquals(emptyList<String>(), ColorCalibration.warnings(true, false, 0, raw = false, wbCoefficients = neutral))
        assertEquals(emptyList<String>(), ColorCalibration.warnings(true, true, 0, raw = false, wbCoefficients = neutral))
        assertEquals(
            listOf(ColorCalibration.WARNING_WB_TWICE),
            ColorCalibration.warnings(true, true, 0, raw = false, wbCoefficients = listOf(1.2f, 1f, 1f)),
        )
        assertEquals(
            emptyList<String>(),
            ColorCalibration.warnings(true, false, 0, raw = false, wbCoefficients = listOf(1.2f, 1f, 1f)),
        )
        assertEquals(emptyList<String>(), ColorCalibration.warnings(false, true, 0, raw = false, wbCoefficients = listOf(2f, 1f, 1f)))
    }
}
