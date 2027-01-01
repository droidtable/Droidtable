// SPDX-License-Identifier: GPL-3.0-or-later
package droidtable.ui

import droidtable.storage.BlendColorspace
import droidtable.storage.BlendParams
import droidtable.storage.CirclePoint
import droidtable.storage.ColorCalibration
import droidtable.storage.ColorHarmonizerMath
import droidtable.storage.EditOutcome
import droidtable.storage.EditSession
import droidtable.storage.GroupPoint
import droidtable.storage.Illuminants
import droidtable.storage.MaskForm
import droidtable.storage.MaskMode
import droidtable.storage.MaskPoints
import droidtable.storage.MaskStateBits
import droidtable.storage.MaskType
import droidtable.storage.ModuleLayouts
import droidtable.storage.TestXmp
import droidtable.storage.XmpCanonical
import droidtable.storage.openedOf
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DarkroomModelTest {
    private fun model(items: List<TestXmp.Item> = listOf(TestXmp.exposureItem(0.5f)), order: String? = "4") =
        DarkroomModel(EditSession(openedOf(TestXmp.build(items = items, orderVersion = order))))

    @Test
    fun offersTheModulesInPipelineOrderWithTheirSliders() {
        val panels = model().panels()
        assertEquals(listOf("White balance", "Highlight reconstruction", "Exposure", "Color calibration", "Color balance rgb", "RGB primaries", "Astrophoto denoise", "Color equalizer", "Local contrast", "Sharpen", "Orientation", "Rotate and perspective", "Crop", "Lens correction", "Vignette", "Tone equalizer", "Sigmoid", "Haze removal", "Hot pixels", "Raw chromatic aberrations", "Chromatic aberrations", "Grain", "Censorize", "Blurs", "Enlarge canvas", "Framing", "Retouch", "Color harmonizer", "Denoise (profiled)", "External raster masks", "Graduated density", "AgX", "Filmic rgb", "Contrast equalizer", "Diffuse or sharpen", "Raw black/white point", "Demosaic", "Input color profile", "Output color profile", "RGB curve", "RGB levels", "Bloom"), panels.map { it.title })
        assertEquals(listOf(3, 4, 33, 7, 3), listOf(panels[0], panels[2], panels[4], panels[8], panels[9]).map { it.sliders.size })
        assertEquals(
            listOf("exposure", "exposureBlack", "exposureCompensateBias", "exposureCompensateHilite"),
            panels[2].sliders.map { it.field.id },
        )
        assertTrue(panels.none { it.edited })
        assertEquals(0.5f, panels[2].sliders[0].value, 0f)
        // modules the history lacks show their defaults and can be switched on
        assertEquals(0.25f, panels[8].sliders[1].value, 0f)
        assertEquals(listOf(2f, 0.5f, 0.5f), panels[9].sliders.map { it.value })
        assertEquals(listOf(false, false, true, false, true, true, true, true, true, true, false, true, true, false, true, true, true, true, true, true, true, true, true, true, true, true, true, true, true, true, true, true, false, true, true, false, false, false, false, true, true, true), panels.map { it.available })
        // white balance and color calibration have image-dependent defaults: only an existing instance is editable
        assertTrue(panels[0].notes.isEmpty())
    }

    @Test
    fun panelsNameTheirOperationAndThePipelineOrderComesFromTheSidecar() {
        val m = model(order = "1")
        assertEquals(
            listOf("temperature", "highlights", "exposure", "channelmixerrgb", "colorbalancergb", "primaries", "nlmeans", "colorequal", "bilat", "sharpen", "flip", "ashift", "crop", "lens", "vignette", "toneequal", "sigmoid", "hazeremoval", "hotpixels", "cacorrect", "cacorrectrgb", "grain", "censorize", "blurs", "enlargecanvas", "borders", "retouch", "colorharmonizer", "denoiseprofile", "rasterfile", "graduatednd", "agx", "filmicrgb", "atrous", "diffuse", "rawprepare", "demosaic", "colorin", "colorout", "rgbcurve", "rgblevels", "bloom"),
            m.panels().map { it.operation },
        )
        val order = m.pipelineOrder(displayReferred = false)
        assertTrue(order.getValue("exposure") < order.getValue("flip"))
        assertTrue(order.getValue("bilat") < order.getValue("sharpen"))
        val v50 = model(order = "4").pipelineOrder(displayReferred = true)
        assertTrue(v50.getValue("flip") < v50.getValue("exposure"))
        assertTrue(v50.getValue("sharpen") < v50.getValue("colorbalancergb"))
        assertTrue(m.pipelineOrder(false) === m.pipelineOrder(false))
    }

    @Test
    fun setAllAppliesSeveralFieldsAsOneActionAndStopsAtTheFirstFailure() {
        val m = model()
        assertEquals(EditOutcome.APPLIED, m.setAll(listOf("sharpenAmount" to 1.2f, "exposureBlack" to 0.05f)))
        val panels = m.panels()
        assertEquals(1.2f, panels[9].sliders[1].value, 0f)
        assertEquals(0.05f, panels[2].sliders[1].value, 0f)
        assertEquals(listOf("sharpen", "exposure"), m.session.edits.map { it.operation })
        assertEquals(EditOutcome.NO_SUCH_INSTANCE, m.setAll(listOf("nope" to 1f, "exposure" to 2f)))
        assertEquals(0.5f, m.panels()[2].sliders[0].value, 0f)
        assertEquals(EditOutcome.APPLIED, m.setAll(emptyList()))
    }

    @Test
    fun movingASliderMarksOnlyItsModuleAsEdited() {
        val m = model()
        assertEquals(EditOutcome.APPLIED, m.set("sharpenAmount", 1.2f))
        val panels = m.panels()
        assertEquals(listOf(false, false, false, false, false, false, false, false, false, true, false, false, false, false, false, false, false, false, false, false, false, false, false, false, false, false, false, false, false, false, false, false, false, false, false, false, false, false, false, false, false, false), panels.map { it.edited })
        assertEquals(1.2f, panels[9].sliders[1].value, 0f)
        assertTrue(m.hasPendingEdits)
        assertEquals(listOf("sharpen"), m.session.edits.map { it.operation })
    }

    @Test
    fun exposureTogglesAndBlackLevelAreEditedInPlace() {
        val m = model()
        assertEquals(EditOutcome.APPLIED, m.set("exposureCompensateBias", 1f))
        assertEquals(EditOutcome.APPLIED, m.set("exposureBlack", 0.05f))
        val exposure = m.panels()[2].sliders
        assertEquals(1f, exposure[2].value, 0f)
        assertEquals(0.05f, exposure[1].value, 0f)
        assertEquals(0.5f, exposure[0].value, 0f) // the exposure value is untouched
        val params = java.nio.ByteBuffer.wrap(m.session.edits.single().params).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        assertEquals(1, params.getInt(20))
        assertEquals(0.05f, params.getFloat(4), 0f)
        assertEquals(0, params.getInt(24)) // the fixture's highlight compensation is off
        m.set("exposureCompensateHilite", 1f)
        assertEquals(1, java.nio.ByteBuffer.wrap(m.session.edits.single().params).order(java.nio.ByteOrder.LITTLE_ENDIAN).getInt(24))
        m.set("exposureCompensateBias", 0.4f)
        assertEquals(0f, m.panels()[2].sliders[2].value, 0f)
    }

    @Test
    fun modulesCanBeSwitchedOnAndOff() {
        val m = model()
        assertEquals(listOf(false, false, true, false, false, false, false, false, false, false, false, false, false, false, false, false, false, false, false, false, false, false, false, false, false, false, false, false, false, false, false, false, false, false, false, false, false, false, false, false, false, false), m.panels().map { it.on })
        assertEquals(EditOutcome.APPLIED, m.setModuleOn("sharpen", true))
        assertEquals(listOf(false, false, true, false, false, false, false, false, false, true, false, false, false, false, false, false, false, false, false, false, false, false, false, false, false, false, false, false, false, false, false, false, false, false, false, false, false, false, false, false, false, false), m.panels().map { it.on })
        assertTrue(m.panels()[9].edited)
        assertEquals(EditOutcome.APPLIED, m.setModuleOn("exposure", false))
        assertFalse(m.panels()[2].on)
        assertEquals(listOf("sharpen", "exposure"), m.session.edits.map { it.operation })
        assertFalse(m.session.edits[1].enabled)
        m.resetModule("exposure")
        assertTrue(m.panels()[2].on)
        assertEquals(EditOutcome.NO_SUCH_INSTANCE, m.setModuleOn("nope", true))
    }

    @Test
    fun aModuleThatIsOffInTheHistoryShowsAsOffAndIsAvailable() {
        val m = model(
            listOf(
                TestXmp.exposureItem(0.5f),
                TestXmp.Item("bilat", 0, TestXmp.floatBlob(20, 12, 0.5f), modversion = 3, enabled = false),
            ),
        )
        val panel = m.panels()[8]
        assertFalse(panel.on)
        assertTrue(panel.available)
        assertEquals(0.5f, panel.sliders[1].value, 0f)
        m.setModuleOn("localContrast", true)
        assertTrue(m.panels()[8].on)
        assertTrue(m.session.edits.single().enabled)
    }

    @Test
    fun valuesAreKeptInsideTheSliderRange() {
        val m = model()
        m.set("exposure", 99f)
        assertEquals(ModuleLayouts.EXPOSURE.max, m.panels()[2].sliders[0].value, 0f)
        m.set("exposure", -99f)
        assertEquals(ModuleLayouts.EXPOSURE.min, m.panels()[2].sliders[0].value, 0f)
    }

    @Test
    fun resetsOneModuleOrEverything() {
        val m = model()
        m.set("exposure", 1f); m.set("sharpenAmount", 1f); m.set("localContrastDetail", 1f)
        m.resetModule("sharpen")
        assertEquals(listOf("exposure", "bilat"), m.session.edits.map { it.operation })
        assertEquals(0.5f, m.panels()[9].sliders[1].value, 0f)
        m.resetModule("unknown")
        m.resetAll()
        assertFalse(m.hasPendingEdits)
        assertEquals(0.5f, m.panels()[2].sliders[0].value, 0f)
    }

    @Test
    fun controlsThatCannotBeUsedAreDisabled() {
        // custom module order: sharpen and local contrast cannot be added; exposure still works
        val panels = model(order = "0").panels()
        assertTrue(panels[2].available)
        assertFalse(panels[4].available)
        assertFalse(panels[5].available)
        assertFalse(panels[8].available)
        assertFalse(panels[9].available)
        assertEquals(EditOutcome.NO_SUCH_INSTANCE, model(order = "0").set("sharpenAmount", 1f))
        assertEquals(EditOutcome.NO_SUCH_INSTANCE, model().set("nope", 1f))
    }

    @Test
    fun aSliderAtTheDefaultOfAnAbsentModuleIsNoEdit() {
        val m = model()
        m.set("sharpenAmount", 1f)
        m.set("sharpenAmount", 0.5f)
        assertFalse(m.hasPendingEdits)
        assertFalse(m.panels()[9].edited)
    }

    private fun localContrast(m: DarkroomModel) = m.panels()[8].sliders.associateBy { it.field.id }

    private fun visibleIds(m: DarkroomModel) = m.panels()[8].sliders.filter { it.visible }.map { it.field.id }

    @Test
    fun localContrastOffersAllDesktopParametersOfTheLaplacianMode() {
        val m = model()
        val s = localContrast(m)
        assertEquals(1f, s.getValue("localContrastMode").value, 0f)
        assertEquals(
            listOf("localContrastMode", "localContrastDetail", "localContrastHighlights", "localContrastShadows", "localContrastMidtone"),
            visibleIds(m),
        )
        assertEquals(0.5f, s.getValue("localContrastHighlights").value, 0f)
        assertEquals(0.5f, s.getValue("localContrastShadows").value, 0f)
        assertEquals(0.5f, s.getValue("localContrastMidtone").value, 0f)

        m.set("localContrastHighlights", 0.8f); m.set("localContrastShadows", 1.2f); m.set("localContrastMidtone", 0.3f)
        m.set("localContrastDetail", -0.5f)
        val p = java.nio.ByteBuffer.wrap(m.session.edits.single().params).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        assertEquals(1, p.getInt(0))
        assertEquals(0.8f, p.getFloat(4), 0f)
        assertEquals(1.2f, p.getFloat(8), 0f)
        assertEquals(-0.5f, p.getFloat(12), 0f)
        assertEquals(0.3f, p.getFloat(16), 0f)
    }

    @Test
    fun switchingToBilateralShowsItsSlidersWithDarktableDefaults() {
        val m = model()
        m.set("localContrastMidtone", 0.3f)
        assertEquals(EditOutcome.APPLIED, m.set("localContrastMode", 0f))
        assertEquals(listOf("localContrastMode", "localContrastDetail", "localContrastContrast", "localContrastCoarseness"), visibleIds(m))
        val s = localContrast(m)
        assertEquals(20f, s.getValue("localContrastContrast").value, 0f)
        assertEquals(50f, s.getValue("localContrastCoarseness").value, 0f)
        assertEquals(0.3f, s.getValue("localContrastMidtone").value, 0f) // kept, like on the desktop
        m.set("localContrastContrast", 35f); m.set("localContrastCoarseness", 200f)
        val p = java.nio.ByteBuffer.wrap(m.session.edits.single().params).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        assertEquals(0, p.getInt(0))
        assertEquals(35f, p.getFloat(4), 0f)
        assertEquals(100f, p.getFloat(8), 0f) // kept inside the slider range
        // back to local laplacian: its defaults, not the bilateral sigmas
        m.set("localContrastMode", 1f)
        assertEquals(0.5f, localContrast(m).getValue("localContrastHighlights").value, 0f)
        assertEquals(0.5f, localContrast(m).getValue("localContrastShadows").value, 0f)
    }

    @Test
    fun choosingTheCurrentModeKeepsTheSigmasAndModesAreClamped() {
        val m = model()
        m.set("localContrastHighlights", 0.9f)
        m.set("localContrastMode", 1f)
        assertEquals(0.9f, localContrast(m).getValue("localContrastHighlights").value, 0f)
        m.set("localContrastMode", 7f)
        assertEquals(1f, localContrast(m).getValue("localContrastMode").value, 0f)
        m.set("localContrastMode", -3f)
        assertEquals(0f, localContrast(m).getValue("localContrastMode").value, 0f)
    }

    @Test
    fun aBilateralHistoryShowsTheBilateralSliders() {
        // the fixture's bilat params are all zero except detail: mode 0 (bilateral grid)
        val m = model(listOf(TestXmp.exposureItem(0.5f), TestXmp.Item("bilat", 0, TestXmp.floatBlob(20, 12, 0.5f), modversion = 3)))
        assertEquals(listOf("localContrastMode", "localContrastDetail", "localContrastContrast", "localContrastCoarseness"), visibleIds(m))
        assertFalse(m.hasPendingEdits)
    }

    private fun wbCc(
        adaptation: Int = 1, illuminant: Int = 2, wbPreset: Int = 4, wbOn: Boolean = true, ccOn: Boolean = true,
    ) = model(listOf(
        TestXmp.whiteBalanceItem(preset = wbPreset, enabled = wbOn), TestXmp.exposureItem(0.5f),
        TestXmp.colorCalibrationItem(illuminant = illuminant, adaptation = adaptation, enabled = ccOn),
    ))

    private fun DarkroomModel.panel(id: String) = panels().first { it.id == id }
    private fun DarkroomModel.slider(id: String) = panels().flatMap { it.sliders }.first { it.field.id == id }
    private fun visible(m: DarkroomModel, id: String) =
        m.panel(id).sliders.filter { it.visible }.map { it.field.id }

    @Test
    fun aJpegOffersItsAbsentBaseModulesAndWarnsLikeTheDesktop() {
        val m = DarkroomModel(EditSession(openedOf(TestXmp.build(items = listOf(TestXmp.localContrastItem(0.25f)))), raw = false))
        listOf(DarkroomModel.WHITE_BALANCE, "exposure", DarkroomModel.COLOR_CALIBRATION).forEach {
            val panel = m.panel(it)
            assertTrue(it, panel.available)
            assertFalse(it, panel.on)
        }
        assertEquals(EditOutcome.APPLIED, m.set("exposure", 1f))
        assertTrue(m.panel("exposure").on)
        assertEquals(EditOutcome.APPLIED, m.set("wbRed", 1.2f))
        assertFalse(m.catActive)
        // color calibration on: its CAT locks white balance; a JPEG's white balance is off by default, not "missing"
        assertEquals(EditOutcome.APPLIED, m.setModuleOn(DarkroomModel.COLOR_CALIBRATION, true))
        assertTrue(m.catActive)
        assertTrue(m.panel(DarkroomModel.WHITE_BALANCE).notes.contains(ColorCalibration.NOTE_WB_LOCKED))
        assertEquals(listOf(ColorCalibration.WARNING_WB_TWICE), m.panel(DarkroomModel.COLOR_CALIBRATION).notes)
        assertEquals(EditOutcome.APPLIED, m.setModuleOn(DarkroomModel.WHITE_BALANCE, false))
        assertEquals(emptyList<String>(), m.panel(DarkroomModel.COLOR_CALIBRATION).notes)
        // a module the history lacked leaves no edit when switched off again
        assertEquals(listOf("exposure", "channelmixerrgb"), m.session.edits.map { it.operation })
    }

    @Test
    fun whiteBalanceIsLockedWhileColorCalibrationAdapts() {
        val m = wbCc()
        assertTrue(m.catActive)
        val wb = m.panel(DarkroomModel.WHITE_BALANCE)
        assertTrue(wb.available)
        assertTrue(wb.on)
        assertEquals(listOf(2f, 1f, 1.5f), wb.sliders.map { it.value })
        assertTrue(wb.sliders.none { it.enabled })
        assertEquals(listOf("Settings: as shot to reference", ColorCalibration.NOTE_WB_LOCKED), wb.notes)
        assertEquals(EditOutcome.OUT_OF_RANGE, m.set("wbRed", 2.5f))
        assertFalse(m.hasPendingEdits)
        // the module switch still works (the desktop warns when white balance is off)
        assertEquals(EditOutcome.APPLIED, m.setModuleOn(DarkroomModel.WHITE_BALANCE, false))
        assertEquals(listOf(ColorCalibration.WARNING_WB_MISSING), m.panel(DarkroomModel.COLOR_CALIBRATION).notes)
    }

    @Test
    fun withoutAdaptationWhiteBalanceIsEditedAndTheCatControlsHide() {
        val m = wbCc()
        assertEquals(EditOutcome.APPLIED, m.set("ccAdaptation", ModuleLayouts.ADAPTATION_NONE.toFloat()))
        assertFalse(m.catActive)
        assertEquals(listOf("ccAdaptation", "ccGamut", "ccClip"), visible(m, DarkroomModel.COLOR_CALIBRATION))
        val wb = m.panel(DarkroomModel.WHITE_BALANCE)
        assertTrue(wb.sliders.all { it.enabled })
        assertEquals(listOf("Settings: as shot to reference"), wb.notes)
        assertEquals(EditOutcome.APPLIED, m.set("wbRed", 2.5f))
        val p = java.nio.ByteBuffer.wrap(m.session.edits.first { it.operation == "temperature" }.params)
            .order(java.nio.ByteOrder.LITTLE_ENDIAN)
        assertEquals(2.5f, p.getFloat(0), 0f)
        assertEquals(ModuleLayouts.WB_PRESET_USER, p.getInt(16))
        assertEquals("Settings: user defined", m.panel(DarkroomModel.WHITE_BALANCE).notes.first())
        // switching off color calibration or choosing "same as pipeline" also stops the CAT
        assertFalse(wbCc(ccOn = false).catActive)
        assertFalse(wbCc(illuminant = 0).catActive)
        assertTrue(wbCc(ccOn = false).panel(DarkroomModel.WHITE_BALANCE).sliders.all { it.enabled })
    }

    @Test
    fun warnsWhenWhiteBalanceIsNotTheCameraReference() {
        val m = wbCc(wbPreset = 0)
        assertEquals(listOf(ColorCalibration.WARNING_WB_TWICE), m.panel(DarkroomModel.COLOR_CALIBRATION).notes)
        assertTrue(ColorCalibration.WARNING_WB_TWICE in m.panel(DarkroomModel.WHITE_BALANCE).notes)
        assertTrue(wbCc().panel(DarkroomModel.COLOR_CALIBRATION).notes.isEmpty())
        // without color calibration in the history there is no lock and no warning
        val alone = model(listOf(TestXmp.whiteBalanceItem(preset = 0), TestXmp.exposureItem(0.5f)))
        assertFalse(alone.catActive)
        assertEquals(listOf("Settings: as shot"), alone.panel(DarkroomModel.WHITE_BALANCE).notes)
        assertFalse(alone.panel(DarkroomModel.COLOR_CALIBRATION).available)
    }

    @Test
    fun colorCalibrationShowsTheDesktopTabsAndDependentControls() {
        val m = wbCc()
        val cc = m.panel(DarkroomModel.COLOR_CALIBRATION)
        assertEquals(ModuleLayouts.CC_PAGES, cc.pages)
        assertEquals("CAT", cc.page)
        assertEquals(listOf("ccAdaptation", "ccIlluminant", "ccTemperature", "ccGamut", "ccClip"), visible(m, cc.id))
        assertEquals(6044f, m.slider("ccTemperature").value, 0f)
        assertEquals("Temperature (K): 6044", m.slider("ccTemperature").text)
        assertEquals(3000f..7000f, m.slider("ccTemperature").range)

        m.set("ccIlluminant", Illuminants.F.toFloat())
        assertEquals(listOf("ccAdaptation", "ccIlluminant", "ccFluo", "ccGamut", "ccClip"), visible(m, cc.id))
        m.set("ccIlluminant", Illuminants.CUSTOM.toFloat())
        assertEquals(listOf("ccAdaptation", "ccIlluminant", "ccHue", "ccChroma", "ccGamut", "ccClip"), visible(m, cc.id))
        assertEquals(EditOutcome.APPLIED, m.set("ccHue", 200f))
        assertEquals(200f, m.slider("ccHue").value, 0.05f)

        m.selectPage(cc.id, "R")
        assertEquals(listOf("ccRedR", "ccRedG", "ccRedB", "ccRedNormalize"), visible(m, cc.id))
        assertEquals(listOf(1f, 0f, 0f), m.panel(cc.id).sliders.filter { it.visible }.take(3).map { it.value })
        m.selectPage(cc.id, "nope")
        assertEquals("R", m.panel(cc.id).page)
        m.selectPage(cc.id, "colorfulness")
        assertEquals(
            listOf("ccColorfulnessR", "ccColorfulnessG", "ccColorfulnessB", "ccVersion", "ccColorfulnessNormalize"),
            visible(m, cc.id),
        )
    }

    @Test
    fun aDaylightTemperatureEditMovesTheIlluminantChromaticity() {
        val m = wbCc()
        assertEquals(EditOutcome.APPLIED, m.set("ccTemperature", 5000f))
        val p = java.nio.ByteBuffer.wrap(m.session.edits.single().params).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        val xy = Illuminants.daylightXy(5000f)
        assertEquals(5000f, p.getFloat(144), 0f)
        assertEquals(xy[0], p.getFloat(136), 0f)
        assertEquals(xy[1], p.getFloat(140), 0f)
        // the last daylight temperature comes back after a detour through another illuminant
        m.set("ccIlluminant", Illuminants.E.toFloat())
        m.set("ccIlluminant", Illuminants.D.toFloat())
        assertEquals(5000f, m.slider("ccTemperature").value, 0f)
        m.resetModule(DarkroomModel.COLOR_CALIBRATION)
        assertFalse(m.hasPendingEdits)
        assertEquals(6044f, m.slider("ccTemperature").value, 0f)
    }

    @Test
    fun asShotInCameraIsShownButCannotBeChosen() {
        val m = wbCc()
        assertEquals(setOf(Illuminants.CAMERA), m.slider("ccIlluminant").field.unselectable)
        assertEquals(EditOutcome.OUT_OF_RANGE, m.set("ccIlluminant", Illuminants.CAMERA.toFloat()))
        assertEquals(EditOutcome.OUT_OF_RANGE, m.set("ccIlluminant", 9f)) // closest valid value is 10
        assertFalse(m.hasPendingEdits)
        val camera = wbCc(illuminant = Illuminants.CAMERA)
        assertEquals(Illuminants.CAMERA.toFloat(), camera.slider("ccIlluminant").value, 0f)
        assertTrue(camera.catActive)
    }

    @Test
    fun theSliderRangeWidensToAnOutOfRangeValue() {
        val m = wbCc()
        m.set("ccTemperature", 9000f)
        assertEquals(3000f..9000f, m.slider("ccTemperature").range)
        m.set("ccGamut", 99f)
        assertEquals(12f, m.slider("ccGamut").value, 0f)
        assertEquals(0f..12f, m.slider("ccGamut").range)
    }

    @Test
    fun eachInstanceGetsItsOwnModuleCard() {
        val m = model()
        assertEquals("Exposure", m.panel("exposure").title)
        assertEquals(0, m.panel("exposure").instance)
        assertEquals(listOf("exposure"), m.panels().filter { it.operation == "exposure" }.map { it.id })

        assertEquals(EditOutcome.APPLIED, m.addModuleInstance("exposure"))
        // the new instance appears as its own card right after the base one, a copy of its params
        val cards = m.panels().filter { it.operation == "exposure" }
        assertEquals(listOf("exposure", "exposure#1"), cards.map { it.id })
        assertEquals(listOf("Exposure", "Exposure 2"), cards.map { it.title })
        assertEquals(listOf(0, 1), cards.map { it.instance })
        assertEquals(0.5f, cards[1].sliders[0].value, 0f)

        // the two cards are edited independently
        assertEquals(EditOutcome.APPLIED, m.set("exposure", 1f, 1))
        assertEquals(EditOutcome.APPLIED, m.set("exposure", 2f, 0))
        assertEquals(1f, m.panel("exposure#1").sliders[0].value, 0f)
        assertEquals(2f, m.panel("exposure").sliders[0].value, 0f)
        assertTrue(m.panel("exposure#1").edited)
        assertTrue(m.panel("exposure").edited)
    }

    @Test
    fun switchingOffAndResettingUseTheCardInstance() {
        val m = model()
        m.addModuleInstance("exposure")
        assertEquals(EditOutcome.APPLIED, m.setModuleOn("exposure", false))
        assertFalse(m.panel("exposure").on)
        assertTrue(m.panel("exposure#1").on)
        assertEquals(EditOutcome.APPLIED, m.setModuleOn("exposure#1", false))
        assertFalse(m.panel("exposure#1").on)

        assertEquals(EditOutcome.APPLIED, m.set("exposure", 2f, 0))
        m.resetModule("exposure")
        assertFalse(m.panel("exposure").edited)
        assertEquals(0.5f, m.panel("exposure").sliders[0].value, 0f)
    }

    @Test
    fun instanceCardsShowTheMultiNameLabelsOfTheSidecar() {
        val m = model(items = listOf(
            TestXmp.exposureItem(0.5f),
            TestXmp.Item("exposure", 1, TestXmp.floatBlob(28, 8, 1f), name = "darken hair", modversion = 7),
            TestXmp.Item("exposure", 2, TestXmp.floatBlob(28, 8, 2f), name = "_builtin_scene-referred default", modversion = 7),
        ))
        val cards = m.panels().filter { it.operation == "exposure" }
        assertEquals(listOf("exposure", "exposure#1", "exposure#2"), cards.map { it.id })
        assertEquals(listOf("Exposure", "Exposure (darken hair)", "Exposure 3"), cards.map { it.title })
        // the card shows the module's name and, in a quieter grey, the label or instance number
        assertEquals(listOf("Exposure", "Exposure", "Exposure"), cards.map { it.name })
        assertEquals(listOf("", "(darken hair)", "3"), cards.map { it.instanceSuffix })
        // a pending new instance has no label yet: numbered fallback
        assertEquals(EditOutcome.APPLIED, m.addModuleInstance("exposure"))
        assertEquals("Exposure 4", m.panel("exposure#3").title)
        assertEquals("4", m.panel("exposure#3").instanceSuffix)
        // a panel built without a name shows its whole title as the name
        assertEquals("", ModulePanel("x", "Exposure (a)", emptyList(), edited = false).instanceSuffix)
    }

    @Test
    fun thePencilButtonRenamesTheCardInstance() {
        val m = model()
        assertEquals(EditOutcome.APPLIED, m.renameInstance("exposure", "my label"))
        assertEquals("Exposure (my label)", m.panel("exposure").title)
        assertEquals("my label", m.session.labelOf("exposure", 0))
        assertEquals("my label", m.session.edits.single().name)

        // renaming an added instance lands on that instance's card only
        m.addModuleInstance("exposure")
        assertEquals(EditOutcome.APPLIED, m.renameInstance("exposure#1", "second"))
        assertEquals("Exposure (my label)", m.panel("exposure").title)
        assertEquals("Exposure (second)", m.panel("exposure#1").title)

        // renaming back to the opened label removes the edit again
        assertEquals(EditOutcome.APPLIED, m.renameInstance("exposure", ""))
        assertEquals("Exposure", m.panel("exposure").title)
        assertTrue(m.session.edits.none { it.priority == 0 })
    }

    @Test
    fun switchingTheHarmonyRuleToCustomSeedsTheNodesFromThePreviousRule() {
        val m = model()
        val panel = m.panel(DarkroomModel.COLOR_HARMONIZER)
        assertEquals("Color harmonizer", panel.title)
        // default rule: complementary (3); switching to custom seeds the two complementary nodes
        assertEquals(EditOutcome.APPLIED, m.set("chRule", 9f))
        assertEquals(9f, m.session.value(ModuleLayouts.CH_RULE)!!, 0f)
        assertEquals(2f, m.session.value(ModuleLayouts.CH_NUM_NODES)!!, 0f)
        val anchor = m.session.value(ModuleLayouts.CH_ANCHOR)!! // RYB degrees
        val expected = ColorHarmonizerMath.harmonyNodes(3, ColorHarmonizerMath.rybToUcs(anchor / 360f))
        for (i in 0..1) {
            val nodeDeg = m.session.value(ModuleLayouts.CH_CUSTOM_HUE[i])!!
            assertEquals(ColorHarmonizerMath.ucsToRyb(expected[i]) * 360f, nodeDeg, 1f)
        }
        // the custom hue sliders become visible, the anchor slider hides (darktable's _update_visibility)
        val sliders = m.panel(DarkroomModel.COLOR_HARMONIZER).sliders
        assertTrue(sliders.first { it.field == ModuleLayouts.CH_ANCHOR }.visible.not())
        assertTrue(sliders.first { it.field == ModuleLayouts.CH_NUM_NODES }.visible)
        assertTrue(sliders.filter { it.field in ModuleLayouts.CH_CUSTOM_HUE }.take(2).all { it.visible })
        assertTrue(sliders.filter { it.field in ModuleLayouts.CH_CUSTOM_HUE }.drop(2).all { !it.visible })
        // saturation rows follow the node count
        assertTrue(sliders.filter { it.field in ModuleLayouts.CH_SATURATION }.take(2).all { it.visible })
        assertTrue(sliders.filter { it.field in ModuleLayouts.CH_SATURATION }.drop(2).all { !it.visible })
        // switching back to a named rule hides the custom rows again
        assertEquals(EditOutcome.APPLIED, m.set("chRule", 3f))
        val sliders2 = m.panel(DarkroomModel.COLOR_HARMONIZER).sliders
        assertTrue(sliders2.first { it.field == ModuleLayouts.CH_ANCHOR }.visible)
        assertTrue(sliders2.none { it.field in ModuleLayouts.CH_CUSTOM_HUE && it.visible })
    }

    // ---- masks (Roadmap_mask.md M3) ---------------------------------------------

    private fun maskBlendHex(): String {
        val b = BlendParams.parse(XmpCanonical.decodeBlob(ModuleLayouts.DEFAULT_BLEND_HEX))
        b.blendCst = BlendColorspace.RGB_SCENE
        b.maskMode = MaskMode.ENABLED or MaskMode.MASK
        b.maskId = 100
        return XmpCanonical.hex(b.toByteArray())
    }

    private fun maskEntry(form: MaskForm) = TestXmp.MaskEntry(
        form.num, form.formid, form.type, form.name, form.version, XmpCanonical.hex(form.pointsBlob), form.nb,
        XmpCanonical.hex(ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN)
            .putFloat(form.source[0]).putFloat(form.source[1]).array()),
    )

    @Test
    fun anAbsentRotateAndPerspectiveTakesTheEnginesExifDefaults() {
        val m = model()
        assertTrue(m.wantsAshiftDefaults())
        // the engine's reload_defaults for this photo: 50 mm on a 1.5 crop sensor instead of 28 mm / 1
        val engine = ModuleLayouts.write(ModuleLayouts.ASHIFT_CROP_FACTOR,
            ModuleLayouts.write(ModuleLayouts.ASHIFT_F_LENGTH, ModuleLayouts.defaultParams("ashift", true)!!, 50f), 1.5f)
        assertFalse(m.adoptAshiftDefaults(ByteArray(12))) // wrong size
        assertTrue(m.adoptAshiftDefaults(engine))
        assertFalse(m.wantsAshiftDefaults())
        assertEquals(50f, m.session.value(ModuleLayouts.ASHIFT_F_LENGTH, 0)!!, 0f)
        assertEquals(1.5f, m.session.value(ModuleLayouts.ASHIFT_CROP_FACTOR, 0)!!, 0f)
        // the first edit starts from them, so the saved params carry the EXIF lens
        assertEquals(EditOutcome.APPLIED, m.session.set(ModuleLayouts.ASHIFT_ROTATION, 1f))
        val params = m.session.edits.single { it.operation == "ashift" }.params
        assertEquals(50f, ModuleLayouts.read(ModuleLayouts.ASHIFT_F_LENGTH, params), 0f)
        // a photo whose history has rotate and perspective keeps its own params
        val inHistory = model(listOf(TestXmp.exposureItem(0.5f),
            TestXmp.Item("ashift", 0, XmpCanonical.hex(ModuleLayouts.defaultParams("ashift", true)!!), modversion = 5)))
        assertFalse(inHistory.wantsAshiftDefaults())
        assertFalse(inHistory.adoptAshiftDefaults(engine))
    }

    private fun blendlessModel() = model(listOf(
        TestXmp.Item("exposure", 0, TestXmp.exposureParams, blend = ModuleLayouts.DEFAULT_BLEND_HEX, modversion = 7),
    ))

    private fun maskedModel(): DarkroomModel {
        // one history item -> history_end 1, so the mask rows carry num 0
        val circle = MaskForm(0, 50, MaskType.CIRCLE, "circle #50", MaskForm.VERSION, floatArrayOf(0f, 0f),
            MaskPoints.encode(listOf(CirclePoint(0.5f, 0.5f, 0.1f, 0.02f))), 1)
        val group = MaskForm(0, 100, MaskType.GROUP or MaskType.CLONE, "group `exposure'", MaskForm.VERSION,
            floatArrayOf(0f, 0f),
            MaskPoints.encode(listOf(GroupPoint(50, 100, MaskStateBits.USE or MaskStateBits.SHOW, 1f))), 1)
        val xmp = TestXmp.build(
            items = listOf(TestXmp.Item("exposure", 0, TestXmp.exposureParams, blend = maskBlendHex(), modversion = 7)),
            maskEntries = listOf(maskEntry(circle), maskEntry(group)),
        )
        return DarkroomModel(EditSession(openedOf(xmp)))
    }

    @Test
    fun maskButtonOnlyOnBlendingModulesWithAnInstance() {
        val m = blendlessModel()
        val exposure = m.panels().first { it.operation == "exposure" }
        val flip = m.panels().first { it.operation == "flip" }
        assertNotNull(exposure.mask)
        assertNull(flip.mask)
        // no drawn mask in the opened sidecar: nothing drawn, nothing edited, not active
        assertEquals(false, exposure.mask!!.drawn)
        assertEquals(false, exposure.mask!!.edited)
        assertEquals(0, exposure.mask!!.formCount)
        assertEquals(false, exposure.mask!!.active)
        // an instance without a blend blob in the history cannot be masked: no button
        assertNull(model().panels().first { it.operation == "exposure" }.mask)
    }

    @Test
    fun maskSummaryCountsTheOpenedDrawnForms() {
        val m = maskedModel()
        val exposure = m.panels().first { it.operation == "exposure" }
        assertEquals(true, exposure.mask!!.drawn)
        assertEquals(1, exposure.mask!!.formCount)
        assertEquals(false, exposure.mask!!.edited)
        assertEquals(true, exposure.mask!!.active)
    }

    @Test
    fun maskSummaryActiveCoversDrawnParametricAndPending() {
        assertEquals(false, MaskSummary(drawn = false, parametric = false, formCount = 0, edited = false).active)
        assertEquals(true, MaskSummary(drawn = true, parametric = false, formCount = 1, edited = false).active)
        assertEquals(true, MaskSummary(drawn = false, parametric = true, formCount = 0, edited = false).active)
        assertEquals(true, MaskSummary(drawn = false, parametric = false, formCount = 0, edited = true).active)
        assertEquals(true, MaskSummary(drawn = false, parametric = false, formCount = 0, edited = false, raster = true).active)
    }

    @Test
    fun aSavedRasterMaskHighlightsTheMaskButton() {
        val blend = BlendParams.parse(XmpCanonical.decodeBlob(ModuleLayouts.defaultBlendHex("exposure", sceneReferred = true))).apply {
            maskMode = MaskMode.ENABLED or MaskMode.RASTER
        }
        val xmp = TestXmp.build(
            items = listOf(TestXmp.Item("exposure", 0, TestXmp.floatBlob(28, 8, 0.5f), modversion = 7, blend = XmpCanonical.hex(blend.toByteArray()))),
        )
        val mask = DarkroomModel(EditSession(openedOf(xmp))).panels().first { it.operation == "exposure" }.mask!!
        assertEquals(true, mask.raster)
        assertEquals(false, mask.drawn)
        assertEquals(false, mask.edited)
        assertEquals(true, mask.active)
    }

    @Test
    fun acceptingTheMaskEditorMarksThePanelEdited() {
        val m = blendlessModel()
        val panel = m.panels().first { it.operation == "exposure" }
        val editor = m.openMaskEditor(panel.id)
        assertNotNull(editor)
        val id = editor!!.addShapeFromDrag(MaskType.CIRCLE, 0.3f, 0.3f, 0.5f, 0.3f)
        assertTrue(id > 0)
        assertEquals(EditOutcome.APPLIED, m.acceptMaskEditor(editor))
        val after = m.panels().first { it.operation == "exposure" }
        assertEquals(true, after.mask!!.edited)
        assertEquals(true, after.mask!!.drawn)
        assertEquals(1, after.mask!!.formCount)
        assertEquals(true, after.mask!!.active)
        assertEquals(true, after.edited)
    }

    @Test
    fun openMaskEditorIsNullForNonBlendingModules() {
        val m = blendlessModel()
        val flip = m.panels().first { it.operation == "flip" }
        assertNull(m.openMaskEditor(flip.id))
    }

    @Test
    fun theRetouchEditorOpensOnceTheModuleIsOnTheEditButtonSwitchesItOnFirst() {
        // the sidecar has no retouch item and the module is off: the editor refuses (the old error path)
        val m = model()
        assertEquals(false, m.session.enabled(DarkroomModel.RETOUCH, 0))
        assertNull(m.openRetouchEditor(DarkroomModel.RETOUCH))
        // what "Edit retouch" now does when the module is off: switch it on, then the editor opens
        assertEquals(EditOutcome.APPLIED, m.setModuleOn(DarkroomModel.RETOUCH, true))
        assertEquals(true, m.session.enabled(DarkroomModel.RETOUCH, 0))
        val editor = m.openRetouchEditor(DarkroomModel.RETOUCH)
        assertNotNull(editor)
        assertEquals(DarkroomModel.RETOUCH, editor!!.operation)
        assertEquals(0, editor.priority)
        assertTrue(editor.forms().isEmpty())
        // accepting applies params + mask in one edit and keeps the module on
        assertEquals(EditOutcome.APPLIED, m.acceptRetouchEditor(editor))
        assertEquals(true, m.session.enabled(DarkroomModel.RETOUCH, 0))
    }

    @Test
    fun aNewRetouchInstanceKeepsTheOtherModulesFormsAndIds() {
        // exposure has circle 50 in group 100; retouch is absent from the history
        val m = maskedModel()
        assertEquals(EditOutcome.APPLIED, m.setModuleOn(DarkroomModel.RETOUCH, true))
        val editor = m.openRetouchEditor(DarkroomModel.RETOUCH)!!
        assertEquals(setOf(50, 100), editor.forms().map { it.formid }.toSet())
        val id = editor.mask.addShapeFromDrag(MaskType.CIRCLE, 0.3f, 0.3f, 0.5f, 0.3f)
        assertTrue(id > 100)
        assertEquals(EditOutcome.APPLIED, m.acceptRetouchEditor(editor))
        val masks = m.session.pendingEdit(DarkroomModel.RETOUCH, 0)!!.masks!!
        val ids = masks.map { it.formid }
        assertTrue(ids.containsAll(listOf(50, 100, id)))
        assertEquals(ids.size, ids.toSet().size)
        // retouch's own group is new, so exposure's mask_id 100 still selects exposure's circle
        val retouchGroup = BlendParams.parse(m.session.pendingEdit(DarkroomModel.RETOUCH, 0)!!.blend!!).maskId
        assertTrue(retouchGroup != 100 && retouchGroup in ids)
        assertEquals(1, m.panels().first { it.operation == "exposure" }.mask!!.formCount)
    }

    @Test
    fun maskGatesFollowTheEngineReportedBlendingOps() {
        val m = maskedModel()
        val exposure = m.panels().first { it.operation == "exposure" }
        assertNotNull(exposure.mask)
        assertNotNull(m.openMaskEditorForOperation("exposure", 0))
        // protocol 11: the engine-reported set replaces the hardcoded fallback everywhere
        m.blendingOps = emptySet()
        assertNull(m.maskSummary("exposure", 0))
        assertNull(m.openMaskEditorForOperation("exposure", 0))
        assertNull(m.openMaskEditor(exposure.id))
        // a module the app cannot edit yet (a missing-module header) goes through the same gate
        m.blendingOps = setOf("exposure", "somefuturemodule")
        assertNotNull(m.openMaskEditorForOperation("exposure", 0))
        assertNull(m.openMaskEditorForOperation("somefuturemodule", 0)) // no instance in the history
        assertNull(m.openMaskEditorForOperation("flip", 0)) // not in the engine's set
    }

    @Test
    fun deprecatedModulesInTheSidecarGetAHeaderAndNoInteraction() {
        // "levels" is IOP_FLAGS_DEPRECATED: the sidecar has it enabled, so it renders and exports — but the
        // app shows only a stop-sign header and offers no interaction
        val xmp = TestXmp.build(items = listOf(
            TestXmp.exposureItem(0.5f),
            TestXmp.Item("levels", 0, "00".repeat(48), modversion = 3, blend = ModuleLayouts.DEFAULT_BLEND_HEX),
        ))
        val m = DarkroomModel(EditSession(openedOf(xmp)))
        // readable: panels and history work, and there is no card for levels
        assertTrue(m.panels().none { it.operation == "levels" })
        assertEquals(2, m.historySteps().size)
        // the deprecated header
        val dep = m.deprecatedModules()
        assertEquals(listOf("levels"), dep.map { it.operation })
        assertTrue(dep[0].deprecated)
        assertEquals("levels", dep[0].name)
        // no interaction, even if the engine's blending set includes the operation
        m.blendingOps = setOf("levels")
        assertNull(m.maskSummary("levels", 0))
        assertNull(m.openMaskEditorForOperation("levels", 0))
        assertNull(m.openMaskEditor("levels"))
    }

    @Test
    fun turningOnAnAbsentModuleShowsTheMaskButtonAndOpensTheEditorWithTheDefaultBlend() {
        val m = model() // only exposure in the history; grain is absent
        // not turned on yet: no button
        assertNull(m.panels().first { it.operation == "grain" }.mask)
        assertNull(m.openMaskEditor("grain"))
        assertEquals(EditOutcome.APPLIED, m.setModuleOn("grain", true))
        // turned on: the button appears, with the default blend and no forms yet
        val panel = m.panels().first { it.operation == "grain" }
        assertNotNull(panel.mask)
        assertEquals(false, panel.mask!!.drawn)
        assertEquals(false, panel.mask!!.edited)
        assertEquals(0, panel.mask!!.formCount)
        val editor = m.openMaskEditor(panel.id)
        assertNotNull(editor)
        assertEquals(BlendParams.SIZE, editor!!.blendBytes().size)
        assertArrayEquals(ModuleLayouts.defaultBlendHex("grain", sceneReferred = true).let(XmpCanonical::decodeBlob), editor.blendBytes())
        assertTrue(editor.forms().isEmpty())
        // drawing a shape and accepting produces one mask edit on the turned-on instance
        editor.addShapeFromDrag(MaskType.CIRCLE, 0.3f, 0.3f, 0.5f, 0.3f)
        assertEquals(EditOutcome.APPLIED, m.acceptMaskEditor(editor))
        assertEquals(true, m.panels().first { it.operation == "grain" }.mask!!.edited)
    }

    @Test
    fun aNewInstanceCanBeMaskedBeforeAnySaveAndKeepsTheImagesOtherForms() {
        // the opened history already holds a drawn form (of another instance): it must survive the new instance's mask
        val xmp = TestXmp.build(
            items = listOf(TestXmp.exposureItem(0.5f)),
            maskEntries = listOf(TestXmp.MaskEntry(num = 0, id = 7, type = 2, points = "11".repeat(36), nb = 1)),
            orderVersion = "4",
        )
        val m = DarkroomModel(EditSession(openedOf(xmp)))
        assertEquals(EditOutcome.APPLIED, m.addModuleInstance("exposure"))
        val panel = m.panels().first { it.operation == "exposure" && it.instance == 1 }
        // the card's mask button is there right away, with darktable's default blend and no mask of its own
        assertNotNull(panel.mask)
        assertEquals(false, panel.mask!!.drawn)
        val editor = m.openMaskEditor(panel.id)!!
        assertArrayEquals(ModuleLayouts.defaultBlendHex("exposure", sceneReferred = true).let(XmpCanonical::decodeBlob), editor.blendBytes())
        assertEquals(listOf(7), editor.forms().map { it.formid })
        assertNull(editor.group)
        editor.addShapeFromDrag(MaskType.CIRCLE, 0.3f, 0.3f, 0.5f, 0.3f)
        assertEquals(EditOutcome.APPLIED, m.acceptMaskEditor(editor))
        val edit = m.session.edits.single { it.priority == 1 }
        assertEquals("exposure", edit.operation)
        assertNotNull(edit.blend)
        val ids = edit.masks!!.map { it.formid }
        assertTrue(7 in ids) // the other form is carried, not dropped from the image's form set
        assertTrue(ids.size >= 3) // plus the new circle and its group
        assertEquals(ids.size, ids.distinct().size)
        assertEquals(true, m.panels().first { it.operation == "exposure" && it.instance == 1 }.mask!!.drawn)
        // the first instance is untouched
        assertTrue(m.session.edits.none { it.priority == 0 })
    }

    @Test
    fun duplicateInstanceCopiesTheBlendAndSharesTheDrawnShapesThroughANewGroup() {
        val blend = BlendParams.parse(XmpCanonical.decodeBlob(ModuleLayouts.defaultBlendHex("exposure", sceneReferred = true))).apply {
            maskId = 5
            maskMode = MaskMode.ENABLED or MaskMode.MASK
            opacity = 60f
        }
        val xmp = TestXmp.build(
            items = listOf(TestXmp.Item("exposure", 0, TestXmp.floatBlob(28, 8, 0.5f), modversion = 7, blend = XmpCanonical.hex(blend.toByteArray()))),
            maskEntries = listOf(
                TestXmp.MaskEntry(0, 6, MaskType.CIRCLE, points = XmpCanonical.hex(CirclePoint(0.5f, 0.5f, 0.1f, 0.05f).encode())),
                TestXmp.MaskEntry(0, 5, MaskType.GROUP, points = XmpCanonical.hex(GroupPoint(6, 5, 3, 1f).encode())),
            ),
        )
        val m = DarkroomModel(EditSession(openedOf(xmp)))
        assertEquals(EditOutcome.APPLIED, m.addModuleInstance("exposure", copy = true))
        val edit = m.session.edits.single { it.priority == 1 }
        val copied = BlendParams.parse(edit.blend!!)
        assertEquals(60f, copied.opacity, 0f)
        assertEquals(MaskMode.ENABLED or MaskMode.MASK, copied.maskMode)
        assertEquals(7, copied.maskId) // a group of its own
        val forms = edit.masks!!
        assertEquals(listOf(5, 6, 7), forms.map { it.formid }.sorted()) // the image's forms are kept
        val group = forms.single { it.formid == 7 }
        assertEquals(MaskType.GROUP, group.shape)
        assertEquals(listOf(GroupPoint(6, 7, 3, 1f)), group.points) // the same circle, parented to the new group
        // the source instance keeps its mask, and the "+" menu can delete one of the two now
        assertTrue(m.session.edits.none { it.priority == 0 })
        assertEquals(listOf(2, 2), m.panels().filter { it.operation == "exposure" }.map { it.instanceCount })
        // a new instance starts with darktable's default blend, sent explicitly: the engine's duplicate would take the
        // base instance's blend (and its mask)
        assertEquals(EditOutcome.APPLIED, m.addModuleInstance("exposure", copy = false, defaults = TestXmp.floatBlob(28, 8, 0.7f).let(XmpCanonical::decodeBlob)))
        val fresh = m.session.edits.single { it.priority == 2 }
        assertArrayEquals(m.session.defaultBlend("exposure"), fresh.blend)
        assertEquals(null, fresh.masks)
        // duplicating an instance without a mask sends its own blend too, not the base's
        assertEquals(EditOutcome.APPLIED, m.addModuleInstance("exposure#2", copy = true))
        assertArrayEquals(m.session.defaultBlend("exposure"), m.session.edits.single { it.priority == 3 }.blend)
        // their explicit default blends are no mask: the mask button is not highlighted; the copied mask still is
        assertFalse(m.maskSummary("exposure", 2)!!.active)
        assertFalse(m.maskSummary("exposure", 3)!!.active)
        assertTrue(m.maskSummary("exposure", 1)!!.active)
    }
}