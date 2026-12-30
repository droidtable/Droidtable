// SPDX-License-Identifier: GPL-3.0-or-later
package droidtable.storage

import droidtable.engine.EngineProtocol
import droidtable.ui.DarkroomModel
import droidtable.ui.SliderModel
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale
import org.junit.Assert.*
import org.junit.Test

class ColorBalanceRgbTest {
    private val fields = ModuleLayouts.COLOR_BALANCE_RGB
    private fun model(item: TestXmp.Item? = null, order: String = "4") =
        DarkroomModel(EditSession(openedOf(TestXmp.build(items = listOfNotNull(TestXmp.exposureItem(0f), item), orderVersion = order))))
    private fun panel(m: DarkroomModel) = m.panels().first { it.id == DarkroomModel.COLOR_BALANCE_RGB }
    private fun item(params: ByteArray, version: Int = 5, enabled: Boolean = true) =
        TestXmp.Item("colorbalancergb", 0, TestXmp.gz(params), modversion = version, enabled = enabled, blend = "abcd")

    @Test
    fun allThirtyThreeFieldsMatchThePinnedNativeStruct() {
        assertEquals(33, fields.size)
        assertEquals((0..32).map { it * 4 }, fields.map { it.offset }.sorted())
        assertEquals(fields.size, fields.map { it.id }.toSet().size)
        val expected = listOf(
            "cbShadowsLuminance", "cbShadowsChroma", "cbShadowsHue",
            "cbMidtonesLuminance", "cbMidtonesChroma", "cbMidtonesHue",
            "cbHighlightsLuminance", "cbHighlightsChroma", "cbHighlightsHue",
            "cbGlobalLuminance", "cbGlobalChroma", "cbGlobalHue",
            "cbShadowsFalloff", "cbWhiteFulcrum", "cbHighlightsFalloff",
            "cbChromaShadows", "cbChromaHighlights", "cbChromaGlobal", "cbChromaMidtones",
            "cbSaturationGlobal", "cbSaturationHighlights", "cbSaturationMidtones", "cbSaturationShadows",
            "cbHueShift", "cbBrillianceGlobal", "cbBrillianceHighlights", "cbBrillianceMidtones", "cbBrillianceShadows",
            "cbMaskGray", "cbVibrance", "cbGrayFulcrum", "cbContrast", "cbSaturationFormula",
        )
        assertEquals(expected, fields.sortedBy { it.offset }.map { it.id })
        val original = ByteArray(132) { 0x55 }
        fields.forEach { f ->
            val value = if (f.choices != null) 1f else 0.375f
            val changed = ModuleLayouts.write(f, original, value)
            assertEquals(value, ModuleLayouts.read(f, changed), 0f)
            assertArrayEquals(original.copyOfRange(0, f.offset), changed.copyOfRange(0, f.offset))
            assertArrayEquals(original.copyOfRange(f.offset + 4, 132), changed.copyOfRange(f.offset + 4, 132))
            assertTrue(ModuleLayouts.supports(f, ModuleInstance("colorbalancergb", 0, 5, changed)))
        }
        assertEquals(1, ByteBuffer.wrap(ModuleLayouts.write(ModuleLayouts.CB_SATURATION_FORMULA, original, 1f))
            .order(ByteOrder.LITTLE_ENDIAN).getInt(128))
    }

    @Test
    fun defaultsAreNeutralAndMatchDarktableIntrospection() {
        val p = ModuleLayouts.defaultParams("colorbalancergb")!!
        assertEquals(132, p.size)
        fields.forEach { assertEquals(it.neutral, ModuleLayouts.read(it, p), 0f) }
        assertEquals(1f, ModuleLayouts.read(ModuleLayouts.CB_SHADOWS_FALLOFF, p), 0f)
        assertEquals(0.1845f, ModuleLayouts.read(ModuleLayouts.CB_MASK_GRAY, p), 0f)
        assertEquals(1f, ModuleLayouts.read(ModuleLayouts.CB_SATURATION_FORMULA, p), 0f)
        assertTrue("colorbalancergb" in EngineProtocol.EDITABLE_OPERATIONS)
    }

    @Test
    fun theThreeTabsUseDesktopControlOrderAndOnlyShowTheSelectedPage() {
        val m = model()
        assertEquals(listOf("master", "4 ways", "masks"), panel(m).pages)
        assertEquals("master", panel(m).page)
        assertEquals(listOf("Tap a value for precise numeric entry."), panel(m).notes)
        val expected = listOf(
            listOf("cbHueShift", "cbVibrance", "cbContrast") +
                listOf("Chroma", "Saturation", "Brilliance").flatMap { grade ->
                    listOf("Global", "Shadows", "Midtones", "Highlights").map { "cb$grade$it" }
                },
            listOf("Global", "Shadows", "Highlights", "Midtones").flatMap { tone ->
                listOf("Luminance", "Hue", "Chroma").map { "cb$tone$it" }
            },
            listOf("cbSaturationFormula", "cbShadowsFalloff", "cbMaskGray", "cbHighlightsFalloff", "cbWhiteFulcrum", "cbGrayFulcrum"),
        )
        panel(m).pages.forEachIndexed { i, page ->
            m.selectPage(DarkroomModel.COLOR_BALANCE_RGB, page)
            assertEquals(expected[i], panel(m).sliders.filter { it.visible }.map { it.field.id })
        }
        assertFalse(m.hasPendingEdits)
        m.selectPage(DarkroomModel.COLOR_BALANCE_RGB, "unknown")
        assertEquals("masks", panel(m).page)
        m.selectPage(DarkroomModel.COLOR_CALIBRATION, "R")
        assertEquals("masks", panel(m).page)
        assertEquals("R", m.panels().first { it.id == DarkroomModel.COLOR_CALIBRATION }.page)
        assertEquals(
            listOf("Global offset", "Shadows lift", "Highlights gain", "Power"),
            (ModuleLayouts.CB_GLOBAL + ModuleLayouts.CB_SHADOWS + ModuleLayouts.CB_HIGHLIGHTS + ModuleLayouts.CB_MIDTONES)
                .mapNotNull { it.section }.distinct(),
        )
    }

    @Test
    fun editsAcrossTabsCoalesceAndResetOrSwitchOffWithoutLosingTheOpenedParams() {
        val m = model()
        assertFalse(panel(m).on)
        assertTrue(panel(m).available)
        listOf(ModuleLayouts.CB_CONTRAST to 0.2f, ModuleLayouts.CB_SHADOWS[2] to 0.1f, ModuleLayouts.CB_WHITE_FULCRUM to 1f)
            .forEach { (f, v) -> assertEquals(EditOutcome.APPLIED, m.set(f.id, v)) }
        assertEquals(listOf("colorbalancergb"), m.session.edits.map { it.operation })
        assertTrue(panel(m).on)
        assertTrue(panel(m).edited)
        m.setModuleOn(DarkroomModel.COLOR_BALANCE_RGB, false)
        assertFalse(m.hasPendingEdits) // no history item is added for an absent, disabled module
        m.setModuleOn(DarkroomModel.COLOR_BALANCE_RGB, true)
        assertEquals(0.2f, ModuleLayouts.read(ModuleLayouts.CB_CONTRAST, m.session.edits.single().params), 0f)
        m.resetModule(DarkroomModel.COLOR_BALANCE_RGB)
        assertFalse(m.hasPendingEdits)
        val baseline = ModuleLayouts.write(ModuleLayouts.CB_VIBRANCE, ModuleLayouts.defaultParams("colorbalancergb")!!, 0.3f)
        val existing = model(item(baseline, enabled = false))
        assertEquals(0.3f, panel(existing).sliders.first { it.field == ModuleLayouts.CB_VIBRANCE }.value, 0f)
        existing.set(ModuleLayouts.CB_HUE_SHIFT.id, 20f)
        assertTrue(panel(existing).on)
        existing.resetAll()
        assertFalse(panel(existing).on)
        assertFalse(existing.hasPendingEdits)
    }

    @Test
    fun hardAndSoftRangesAndPercentDisplayKeepNativeUnits() {
        val m = model()
        m.set("cbGlobalChroma", 9f)
        assertEquals(1f, m.session.value(ModuleLayouts.CB_GLOBAL[2])!!, 0f)
        assertEquals(0f..1f, panel(m).sliders.first { it.field.id == "cbGlobalChroma" }.range)
        m.set("cbWhiteFulcrum", -99f)
        assertEquals(-16f, m.session.value(ModuleLayouts.CB_WHITE_FULCRUM)!!, 0f)
        assertEquals(EditOutcome.OUT_OF_RANGE, m.set("cbVibrance", Float.NaN))
        assertEquals(EditOutcome.APPLIED, m.set("cbSaturationFormula", -3f))
        assertEquals(0f, m.session.value(ModuleLayouts.CB_SATURATION_FORMULA)!!, 0f)
        val before = Locale.getDefault()
        try {
            Locale.setDefault(Locale.US)
            assertEquals("Global vibrance (%): 12.50", SliderModel(ModuleLayouts.CB_VIBRANCE, 0.125f, true).text)
            assertEquals("Hue shift (°): 30.0", SliderModel(ModuleLayouts.CB_HUE_SHIFT, 30f, true).text)
        } finally {
            Locale.setDefault(before)
        }
        assertEquals(0f..0.01f, SliderModel(ModuleLayouts.CB_GLOBAL[2], 0f, true).range)
    }

    @Test
    fun numericEntryCanReachTheHardRangeAndRejectsInvalidOrNonFiniteValues() {
        val s = SliderModel(ModuleLayouts.CB_GLOBAL[2], 0f, true)
        assertEquals(0.1f, s.parseValue("10")!!, 0f) // percent, beyond the slider's 1% soft maximum
        assertEquals(0.125f, s.parseValue(" 12,5 ")!!, 0f)
        assertEquals(1f, s.parseValue("100")!!, 0f)
        listOf("", "abc", "NaN", "Infinity", "-1", "101").forEach { assertNull(s.parseValue(it)) }
        val ev = SliderModel(ModuleLayouts.CB_WHITE_FULCRUM, 0f, true)
        assertEquals(-16f, ev.parseValue("-16")!!, 0f)
        assertEquals(16f, ev.parseValue("16")!!, 0f)
        assertNull(ev.parseValue("16.1"))
    }

    @Test
    fun unsupportedLayoutsAndMissingCustomOrderSlotsCannotBeEdited() {
        val defaults = ModuleLayouts.defaultParams("colorbalancergb")!!
        assertFalse(panel(model(item(defaults, version = 4))).available)
        assertEquals(EditOutcome.UNSUPPORTED_MODULE_VERSION, model(item(ByteArray(128))).set("cbContrast", 0.1f))
        assertFalse(panel(model(order = "0")).available)
        assertEquals(EditOutcome.NO_SUCH_INSTANCE, model(order = "0").set("cbContrast", 0.1f))
    }

    @Test
    fun validatorAcceptsNewAndExistingColorBalanceEditsAndPreservesBlendState() {
        val defaults = ModuleLayouts.defaultParams("colorbalancergb")!!
        val originalItem = item(defaults)
        val opened = TestXmp.build(items = listOf(originalItem))
        val session = EditSession(openedOf(opened))
        session.set(ModuleLayouts.CB_CONTRAST, 0.1f)
        val edited = item(session.edits.single().params)
        val candidate = TestXmp.build(items = listOf(originalItem, edited), currentHash = TestXmp.HASH_B)
        assertEquals(SidecarValidation.Accepted, SidecarValidator.validate(opened, candidate, session.edits))
        val m = model()
        m.set("cbContrast", 0.1f)
        val edit = m.session.edits.single()
        val created = TestXmp.build(
            items = listOf(TestXmp.exposureItem(0f), TestXmp.newInstanceItem("colorbalancergb", edit.params, 5)),
            currentHash = TestXmp.HASH_B,
        )
        assertEquals(SidecarValidation.Accepted, SidecarValidator.validate(m.session.opened.bytes, created, m.session.edits))
    }

    @Test
    fun newInstancesAcceptOnlyExactNativeDisplayOrSceneBlendDefaults() {
        val m = model()
        m.set("cbContrast", 0.1f)
        val edit = m.session.edits.single()
        listOf(false, true).forEach { scene ->
            val blend = ModuleLayouts.defaultBlendHex("colorbalancergb", scene)
            val candidate = TestXmp.build(
                items = listOf(TestXmp.exposureItem(0f), TestXmp.Item(
                    "colorbalancergb", 0, TestXmp.gz(edit.params), modversion = 5, blend = blend,
                )), currentHash = TestXmp.HASH_B,
            )
            assertEquals(SidecarValidation.Accepted, SidecarValidator.validate(m.session.opened.bytes, candidate, m.session.edits))
            val bytes = TestXmp.hex(blend)
            val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            assertEquals(if (scene) 4 else 3, buffer.getInt(4))
            assertEquals(if (scene) -6.64385619f else 0f, buffer.getFloat(356), 0f)
            buffer.putFloat(16, 50f) // changing opacity is never part of a parameter edit
            val tampered = TestXmp.build(
                items = listOf(TestXmp.exposureItem(0f), TestXmp.Item(
                    "colorbalancergb", 0, TestXmp.gz(edit.params), modversion = 5, blend = TestXmp.gz(bytes),
                )), currentHash = TestXmp.HASH_B,
            )
            assertTrue(SidecarValidator.validate(m.session.opened.bytes, tampered, m.session.edits) is SidecarValidation.Rejected)
        }
        assertEquals(ModuleLayouts.DEFAULT_BLEND_HEX, ModuleLayouts.defaultBlendHex("bilat"))
        assertEquals(ModuleLayouts.DEFAULT_BLEND_HEX, ModuleLayouts.defaultBlendHex("sharpen"))
        val lab = TestXmp.build(items = listOf(TestXmp.exposureItem(0f), TestXmp.Item(
            "colorbalancergb", 0, TestXmp.gz(edit.params), modversion = 5, blend = ModuleLayouts.DEFAULT_BLEND_HEX,
        )), currentHash = TestXmp.HASH_B)
        assertTrue(SidecarValidator.validate(m.session.opened.bytes, lab, m.session.edits) is SidecarValidation.Rejected)
    }

    @Test
    fun allTwentyNineDarkroomModulesCanBeSavedInOneRequest() {
        val m = DarkroomModel(EditSession(openedOf(TestXmp.build(items = listOf(
            TestXmp.exposureItem(0f), TestXmp.whiteBalanceItem(), TestXmp.colorCalibrationItem(adaptation = 4),
            TestXmp.flipItem(0), TestXmp.highlightsItem(), TestXmp.lensItem(),
        ) + TestXmp.rawModuleItems()))))
        m.cropRendered(m.cropFrameKey(), 1000, 667) // rotate and perspective needs the input aspect
        // a RAW gets filmic rgb's defaults from the engine (dd_host_module_defaults)
        m.session.absentDefaults = mapOf("filmicrgb" to ModuleLayouts.filmicDefaults())
        listOf("wbRed" to 2.5f, "exposure" to 1f, "ccGamut" to 2f, "cbContrast" to 0.1f,
            "localContrastDetail" to 0.8f, "sharpenAmount" to 1f, "orientation" to 5f, "cropLeft" to 0.1f,
            "hlClip" to 0.9f, "ashiftRotation" to 2f, "lensScale" to 1.5f, "vigBrightness" to -0.9f,
            "teMidtones" to 1f, "sgContrast" to 2f, "primRedHue" to 0.3f, "ceSatRed" to 1.5f, "nlStrength" to 60f, "hzStrength" to 0.5f, "hpThreshold" to 0.5f, "caIterations" to 5f, "crRadius" to 12f, "grStrength" to 80f, "czPixelate" to 100f, "blRadius" to 32f, "ecRight" to 25f, "frSize" to 0.2f, "rtNumScales" to 3f, "chPullStrength" to 0.7f, "dnStrength" to 2f, "rfMode" to 1f, "gdDensity" to 3f, "agxContrast" to 2f, "fmContrast" to 2f, "atMix" to 1.5f, "dfFirst" to -0.25f, "rpWhite" to 15000f, "dmMethod" to 0f, "ciNormalize" to 1f, "coProfile" to 2f, "rcX01" to 0.9f, "rlLevels00" to 0.1f, "bloomSize" to 42f).forEach { (id, value) ->
            assertEquals(EditOutcome.APPLIED, m.set(id, value))
        }
        assertEquals(EngineProtocol.MAX_EDITS, m.session.edits.size)
    }
}
