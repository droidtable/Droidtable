// SPDX-License-Identifier: GPL-3.0-or-later
package droidtable.storage

import droidtable.storage.TestXmp.HASH_B
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

fun openedOf(bytes: ByteArray) = OpenedSidecar(bytes, SidecarStat(bytes.size.toLong(), 1L), "hash")

class EditSessionTest {
    private val baseline = listOf(TestXmp.exposureItem(0f), TestXmp.localContrastItem(0.5f))
    private val xmp = TestXmp.build(items = baseline)
    private val session = EditSession(openedOf(xmp))

    @Test
    fun readsTheOpenedValues() {
        assertEquals(0f, session.exposure()!!, 0f)
        assertEquals(0.5f, session.localContrastDetail()!!, 0f)
        assertNull(session.edit)
        assertTrue(session.edits.isEmpty())
    }

    @Test
    fun adjustingProducesTheEditWithCompleteParams() {
        assertEquals(EditOutcome.APPLIED, session.adjustExposure(0.5f))
        val edit = session.edit!!
        assertEquals("exposure", edit.operation)
        assertEquals(0, edit.priority)
        assertArrayEquals(TestXmp.hex(TestXmp.floatBlob(28, 8, 0.5f)), edit.params)
        assertEquals(0.5f, session.exposure()!!, 0f)
        assertEquals(listOf(edit.operation), session.edits.map { it.operation })
    }

    @Test
    fun repeatedAdjustmentsCoalesceIntoOneEdit() {
        session.adjustExposure(0.5f)
        session.adjustExposure(0.25f)
        assertEquals(0.75f, session.exposure()!!, 0f)
        assertEquals(1, session.edits.size)
    }

    @Test
    fun returningToTheOpenedValueIsNoEdit() {
        session.adjustExposure(0.5f)
        session.adjustExposure(-0.5f)
        assertNull(session.edit)
    }

    @Test
    fun editsLocalContrastDetailOfBilat() {
        assertEquals(EditOutcome.APPLIED, session.adjustLocalContrastDetail(0.2f))
        val edit = session.edit!!
        assertEquals("bilat", edit.operation)
        assertEquals(0.7f, ModuleLayouts.read(ModuleLayouts.LOCAL_CONTRAST_DETAIL, edit.params), 1e-6f)
    }

    @Test
    fun severalModulesAreEditedTogetherInTheOrderTheyWereChanged() {
        session.adjustLocalContrastDetail(0.2f)
        session.adjustExposure(0.5f)
        assertEquals(listOf("bilat", "exposure"), session.edits.map { it.operation })
        assertNull(session.edit) // several edits: no single one
        session.reset()
        assertTrue(session.edits.isEmpty())
    }

    @Test
    fun anEditEqualToTheBaselineDoesNotBlockAnotherInstance() {
        session.adjustExposure(0.5f)
        session.adjustExposure(-0.5f)
        assertEquals(EditOutcome.APPLIED, session.adjustLocalContrastDetail(0.2f))
        assertEquals("bilat", session.edit!!.operation)
    }

    @Test
    fun resetDropsThePendingEdit() {
        session.adjustExposure(1f)
        session.reset()
        assertNull(session.edit)
        assertEquals(0f, session.exposure()!!, 0f)
    }

    @Test
    fun reportsWhyAnInstanceCannotBeEdited() {
        assertEquals(EditOutcome.NO_SUCH_INSTANCE, session.adjustExposure(1f, priority = 3))
        assertNull(session.exposure(priority = 3))

        val oldVersion = EditSession(openedOf(TestXmp.build(items = listOf(TestXmp.Item("exposure", 0, TestXmp.exposureParams)))))
        assertEquals(EditOutcome.UNSUPPORTED_MODULE_VERSION, oldVersion.adjustExposure(1f))
        assertNull(oldVersion.exposure())
        assertNull(oldVersion.edit)

        val broken = EditSession(openedOf("junk".toByteArray()))
        assertEquals(EditOutcome.MALFORMED_SIDECAR, broken.adjustExposure(1f))
        assertNull(broken.exposure())
    }

    @Test
    fun overflowingValuesAreRefusedWithoutChangingTheEdit() {
        assertEquals(EditOutcome.APPLIED, session.adjustExposure(Float.MAX_VALUE))
        assertEquals(EditOutcome.OUT_OF_RANGE, session.adjustExposure(Float.MAX_VALUE))
        assertEquals(Float.MAX_VALUE, session.exposure()!!, 0f)
    }

    @Test(expected = IllegalArgumentException::class)
    fun nonFiniteDeltasAreRejected() {
        session.adjustExposure(Float.NaN)
    }

    @Test
    fun rebaseContinuesFromThePublishedSidecar() {
        session.adjustExposure(0.5f)
        val published = TestXmp.build(items = baseline + TestXmp.exposureItem(0.5f), currentHash = HASH_B)
        session.rebase(openedOf(published))
        assertNull(session.edit)
        assertEquals(0.5f, session.exposure()!!, 0f)
        session.adjustExposure(0.5f)
        assertEquals(1f, session.exposure()!!, 0f)
    }

    private fun hex(bytes: ByteArray) = bytes.joinToString("") { "%02x".format(it) }

    @Test
    fun theExposureEditIsExactlyWhatTheValidatorAccepts() {
        session.adjustExposure(0.5f)
        val edit = session.edit!!
        val staged = TestXmp.build(items = baseline + TestXmp.Item("exposure", 0, hex(edit.params), modversion = 7), currentHash = HASH_B)
        assertEquals(SidecarValidation.Accepted, SidecarValidator.validate(xmp, staged, edit))
    }

    @Test
    fun theLocalContrastEditIsExactlyWhatTheValidatorAccepts() {
        session.adjustLocalContrastDetail(0.2f)
        val edit = session.edit!!
        val staged = TestXmp.build(items = baseline + TestXmp.Item("bilat", 0, hex(edit.params), modversion = 3), currentHash = HASH_B)
        assertEquals(SidecarValidation.Accepted, SidecarValidator.validate(xmp, staged, edit))
    }

    private val defaultHistory = TestXmp.build(items = listOf(TestXmp.exposureItem(0f)))
    private fun absent() = EditSession(openedOf(defaultHistory))

    @Test
    fun aModuleTheHistoryLacksStartsFromItsDefaultsAndIsSwitchedOnByTheFirstEdit() {
        val s = absent()
        assertEquals(2f, s.value(ModuleLayouts.SHARPEN_RADIUS)!!, 0f)
        assertEquals(0.5f, s.value(ModuleLayouts.SHARPEN_AMOUNT)!!, 0f)
        assertEquals(0.25f, s.localContrastDetail()!!, 0f)
        assertTrue(s.edits.isEmpty())
        assertEquals(EditOutcome.APPLIED, s.set(ModuleLayouts.SHARPEN_AMOUNT, 0.8f))
        val edit = s.edit!!
        assertEquals("sharpen", edit.operation)
        assertArrayEquals(TestXmp.sharpenParams(2f, 0.8f, 0.5f), edit.params)
        // back to the default: the module stays off, there is no edit
        s.set(ModuleLayouts.SHARPEN_AMOUNT, 0.5f)
        assertTrue(s.edits.isEmpty())
    }

    @Test
    fun theFieldsOfOneModuleShareOneEdit() {
        val s = absent()
        s.set(ModuleLayouts.SHARPEN_AMOUNT, 0.8f)
        s.set(ModuleLayouts.SHARPEN_RADIUS, 3f)
        assertEquals(1, s.edits.size)
        assertArrayEquals(TestXmp.sharpenParams(3f, 0.8f, 0.5f), s.edit!!.params)
    }

    @Test
    fun aWholeParamsPreviewEditSwapsTheBlobWithoutApplyingIt() {
        val s = absent()
        // the unchanged defaults of an absent module are no edit
        assertNull(s.paramsPreviewEdit("sharpen", 0, ModuleLayouts.defaultParams("sharpen")!!))
        // a changed blob yields the wire edit, switched on like a real edit, and the session stays untouched
        val changed = TestXmp.sharpenParams(2f, 0.8f, 0.5f)
        val preview = s.paramsPreviewEdit("sharpen", 0, changed)!!
        assertEquals("sharpen", preview.operation)
        assertTrue(preview.enabled)
        assertArrayEquals(changed, preview.params)
        assertTrue(s.edits.isEmpty())
        // an instance that cannot be resolved yields null
        assertNull(s.paramsPreviewEdit("sharpen", 3, changed))
    }

    private fun withDisabledLocalContrast() = EditSession(
        openedOf(
            TestXmp.build(
                items = listOf(
                    TestXmp.exposureItem(0f),
                    TestXmp.Item("bilat", 0, TestXmp.floatBlob(20, 12, 0.5f), modversion = 3, enabled = false),
                ),
            ),
        ),
    )

    @Test
    fun aModuleSwitchedOffInTheHistoryCanBeSwitchedOnAndEdited() {
        val s = withDisabledLocalContrast()
        assertTrue(s.canEdit(ModuleLayouts.LOCAL_CONTRAST_DETAIL))
        assertEquals(false, s.enabled("bilat"))
        assertEquals(0.5f, s.value(ModuleLayouts.LOCAL_CONTRAST_DETAIL)!!, 0f)
        assertNull(s.edit)

        assertEquals(EditOutcome.APPLIED, s.setEnabled("bilat", true))
        val on = s.edit!!
        assertEquals("bilat", on.operation)
        assertTrue(on.enabled)
        assertEquals(0.5f, ModuleLayouts.read(ModuleLayouts.LOCAL_CONTRAST_DETAIL, on.params), 0f)

        // switching it off again is the opened state
        s.setEnabled("bilat", false)
        assertNull(s.edit)
    }

    @Test
    fun movingASliderSwitchesADisabledModuleOnLikeDarktable() {
        val s = withDisabledLocalContrast()
        s.set(ModuleLayouts.LOCAL_CONTRAST_DETAIL, 1f)
        assertEquals(true, s.enabled("bilat"))
        assertTrue(s.edit!!.enabled)
        // moving the slider back to the opened value restores the opened (off) state: no edit
        s.set(ModuleLayouts.LOCAL_CONTRAST_DETAIL, 0.5f)
        assertEquals(false, s.enabled("bilat"))
        assertNull(s.edit)
    }

    @Test
    fun anEnabledModuleCanBeSwitchedOffAndOnAgain() {
        val s = session
        assertEquals(true, s.enabled("exposure"))
        assertEquals(EditOutcome.APPLIED, s.setEnabled("exposure", false))
        val off = s.edit!!
        assertFalse(off.enabled)
        assertEquals(s.opened.bytes.let { ModuleLayouts.read(ModuleLayouts.EXPOSURE, SidecarModules.activeInstance(it, "exposure", 0)!!.params) }, ModuleLayouts.read(ModuleLayouts.EXPOSURE, off.params), 0f)
        // a slider move switches it on again, with the new value
        s.set(ModuleLayouts.EXPOSURE, 1f)
        assertTrue(s.edit!!.enabled)
        s.setEnabled("exposure", false)
        s.setEnabled("exposure", true)
        assertEquals(true, s.enabled("exposure"))
    }

    @Test
    fun aModuleThatIsNotInTheHistoryCanOnlyBeSwitchedOn() {
        val s = absent()
        assertEquals(false, s.enabled("sharpen"))
        assertEquals(EditOutcome.APPLIED, s.setEnabled("sharpen", true))
        val on = s.edit!!
        assertTrue(on.enabled)
        assertEquals(0.5f, ModuleLayouts.read(ModuleLayouts.SHARPEN_AMOUNT, on.params), 0f)
        s.setEnabled("sharpen", false)
        assertNull(s.edit)
        s.set(ModuleLayouts.SHARPEN_AMOUNT, 1f)
        s.setEnabled("sharpen", false)
        assertNull(s.edit)
        assertEquals(EditOutcome.NO_SUCH_INSTANCE, EditSession(openedOf(TestXmp.build(items = listOf(TestXmp.exposureItem(0f)), orderVersion = "0"))).setEnabled("sharpen", true))
    }

    @Test
    fun switchingCountsAgainstTheEditLimit() {
        val s = absent()
        s.setEnabled("sharpen", true)
        s.setEnabled("bilat", true)
        s.set(ModuleLayouts.EXPOSURE, 1f)
        assertEquals(3, s.edits.size)
        assertEquals(EditOutcome.APPLIED, s.setEnabled("exposure", false))
    }

    @Test
    fun aCustomOrderTakesAModuleItsOrderListAlreadyHolds() {
        fun custom(list: String) = EditSession(
            openedOf(
                TestXmp.build(
                    items = listOf(TestXmp.exposureItem(0f)), orderVersion = "0",
                    extraDescriptionAttributes = "darktable:iop_order_list=\"$list\"",
                ),
            ),
        )
        val withSlot = custom("exposure,0,exposure,1,sharpen,0,bilat,0")
        assertTrue(withSlot.canEdit(ModuleLayouts.SHARPEN_AMOUNT))
        assertEquals(EditOutcome.APPLIED, withSlot.setEnabled("sharpen", true))
        assertTrue(withSlot.edit!!.enabled)
        // the list has no entry for this module or only for another instance: it stays refused
        assertFalse(custom("exposure,0,bilat,0").canEdit(ModuleLayouts.SHARPEN_AMOUNT))
        assertFalse(custom("exposure,0,sharpen,1").canEdit(ModuleLayouts.SHARPEN_AMOUNT))
        assertFalse(custom("sharpen").canEdit(ModuleLayouts.SHARPEN_AMOUNT))
    }

    @Test
    fun modulesThatCannotBeAddedAreRefused() {
        assertEquals(EditOutcome.NO_SUCH_INSTANCE, absent().set(ModuleLayouts.SHARPEN_AMOUNT, 1f, priority = 1))
        val custom = EditSession(openedOf(TestXmp.build(items = listOf(TestXmp.exposureItem(0f)), orderVersion = "0")))
        assertEquals(EditOutcome.NO_SUCH_INSTANCE, custom.set(ModuleLayouts.SHARPEN_AMOUNT, 1f))
        assertNull(custom.value(ModuleLayouts.SHARPEN_AMOUNT))
        val noOrder = EditSession(openedOf(TestXmp.build(items = listOf(TestXmp.exposureItem(0f)), orderVersion = null)))
        assertEquals(EditOutcome.NO_SUCH_INSTANCE, noOrder.set(ModuleLayouts.SHARPEN_AMOUNT, 1f))
        assertTrue(absent().canEdit(ModuleLayouts.SHARPEN_AMOUNT))
        assertFalse(absent().canEdit(ModuleLayouts.EXPOSURE, priority = 2))
    }

    @Test
    fun noMoreModulesThanOneSaveCanCarry() {
        val s = EditSession(openedOf(TestXmp.build(items = listOf(
            TestXmp.whiteBalanceItem(), TestXmp.exposureItem(0f), TestXmp.colorCalibrationItem(),
            TestXmp.localContrastItem(0.5f), TestXmp.localContrastItem(0.5f, priority = 1), TestXmp.flipItem(),
            TestXmp.highlightsItem(), TestXmp.lensItem()) + TestXmp.rawModuleItems())))
        assertEquals(EditOutcome.APPLIED, s.set(ModuleLayouts.WB_RED, 2.5f))
        assertEquals(EditOutcome.APPLIED, s.set(ModuleLayouts.HIGHLIGHTS_CLIP, 0.9f))
        assertEquals(EditOutcome.APPLIED, s.set(ModuleLayouts.EXPOSURE, 1f))
        assertEquals(EditOutcome.APPLIED, s.set(ModuleLayouts.CC_GAMUT, 2f))
        assertEquals(EditOutcome.APPLIED, s.set(ModuleLayouts.LOCAL_CONTRAST_DETAIL, 1f))
        assertEquals(EditOutcome.APPLIED, s.set(ModuleLayouts.LOCAL_CONTRAST_DETAIL, 1f, priority = 1))
        assertEquals(EditOutcome.APPLIED, s.set(ModuleLayouts.CB_CONTRAST, 0.1f))
        assertEquals(EditOutcome.APPLIED, s.set(ModuleLayouts.SHARPEN_AMOUNT, 1f))
        assertEquals(EditOutcome.APPLIED, s.set(ModuleLayouts.CROP_LEFT, 0.1f))
        assertEquals(EditOutcome.APPLIED, s.set(ModuleLayouts.ASHIFT_ROTATION, 2f))
        assertEquals(EditOutcome.APPLIED, s.set(ModuleLayouts.LENS_SCALE, 1.5f))
        assertEquals(EditOutcome.APPLIED, s.set(ModuleLayouts.VIGNETTE_BRIGHTNESS, -0.9f))
        assertEquals(EditOutcome.APPLIED, s.set(ModuleLayouts.TE_MIDTONES, 1f))
        assertEquals(EditOutcome.APPLIED, s.set(ModuleLayouts.SG_CONTRAST, 2f))
        assertEquals(EditOutcome.APPLIED, s.set(ModuleLayouts.PRIM_RED_HUE, 0.3f))
        assertEquals(EditOutcome.APPLIED, s.set(ModuleLayouts.CE_SATURATION[0], 1.5f))
        assertEquals(EditOutcome.APPLIED, s.set(ModuleLayouts.NL_STRENGTH, 60f))
        assertEquals(EditOutcome.APPLIED, s.set(ModuleLayouts.HZ_STRENGTH, 0.5f))
        assertEquals(EditOutcome.APPLIED, s.set(ModuleLayouts.HP_THRESHOLD, 0.5f))
        assertEquals(EditOutcome.APPLIED, s.set(ModuleLayouts.CA_ITERATIONS, 5f))
        assertEquals(EditOutcome.APPLIED, s.set(ModuleLayouts.CR_RADIUS, 12f))
        assertEquals(EditOutcome.APPLIED, s.set(ModuleLayouts.GR_STRENGTH, 80f))
        assertEquals(EditOutcome.APPLIED, s.set(ModuleLayouts.CZ_PIXELATE, 100f))
        assertEquals(EditOutcome.APPLIED, s.set(ModuleLayouts.BL_RADIUS, 32f))
        assertEquals(EditOutcome.APPLIED, s.set(ModuleLayouts.EC_RIGHT, 25f))
        assertEquals(EditOutcome.APPLIED, s.set(ModuleLayouts.CH_PULL_STRENGTH, 0.7f))
        assertEquals(EditOutcome.APPLIED, s.set(ModuleLayouts.FR_SIZE, 0.2f))
        assertEquals(EditOutcome.APPLIED, s.set(ModuleLayouts.RT_NUM_SCALES, 3f))
        assertEquals(EditOutcome.APPLIED, s.set(ModuleLayouts.DN_STRENGTH, 2f))
        assertEquals(EditOutcome.APPLIED, s.set(ModuleLayouts.RF_MODE, 1f))
        assertEquals(EditOutcome.APPLIED, s.set(ModuleLayouts.GD_DENSITY, 3f))
        assertEquals(EditOutcome.APPLIED, s.set(ModuleLayouts.AGX_CONTRAST, 2f))
        s.absentDefaults = mapOf("filmicrgb" to ModuleLayouts.filmicDefaults()) // a RAW: the engine's defaults
        assertEquals(EditOutcome.APPLIED, s.set(ModuleLayouts.FM_CONTRAST, 2f))
        assertEquals(EditOutcome.APPLIED, s.set(ModuleLayouts.AT_MIX, 1.5f))
        assertEquals(EditOutcome.APPLIED, s.set(ModuleLayouts.DF_FIRST, -0.25f))
        assertEquals(EditOutcome.APPLIED, s.set(ModuleLayouts.RP_WHITE, 15000f))
        assertEquals(EditOutcome.APPLIED, s.set(ModuleLayouts.DM_METHOD, 0f))
        assertEquals(EditOutcome.APPLIED, s.set(ModuleLayouts.CI_NORMALIZE, 1f))
        assertEquals(EditOutcome.APPLIED, s.set(ModuleLayouts.CO_PROFILE, 2f))
        assertEquals(EditOutcome.APPLIED, s.set(ModuleLayouts.RC_X[0][1], 0.9f))
        assertEquals(EditOutcome.APPLIED, s.set(ModuleLayouts.RL_LEVELS[0][0], 0.1f))
        assertEquals(EditOutcome.APPLIED, s.set(ModuleLayouts.BLOOM_SIZE, 42f))
        assertEquals(EditOutcome.TOO_MANY_EDITS, s.set(ModuleLayouts.ORIENTATION, 5f))
        // changing one that is already edited is always fine
        assertEquals(EditOutcome.APPLIED, s.set(ModuleLayouts.EXPOSURE, 2f))
    }

    @Test
    fun whiteBalanceAndColorCalibrationEditsAreWhatTheValidatorAccepts() {
        val base = listOf(TestXmp.whiteBalanceItem(), TestXmp.exposureItem(0f), TestXmp.colorCalibrationItem())
        val s = EditSession(openedOf(TestXmp.build(items = base)))
        assertEquals(1f, s.value(ModuleLayouts.CC_GAMUT)!!, 0f) // gz params are decoded
        assertEquals(EditOutcome.APPLIED, s.set(ModuleLayouts.WB_RED, 2.5f))
        assertEquals(EditOutcome.APPLIED, s.set(ModuleLayouts.CC_ILLUMINANT, 3f))
        assertEquals(EditOutcome.APPLIED, s.set(ModuleLayouts.CC_GAMUT, 0.5f))
        val edits = s.edits
        assertEquals(listOf("temperature", "channelmixerrgb"), edits.map { it.operation })
        val items = base + edits.map { e ->
            TestXmp.Item(e.operation, 0, e.params.joinToString("") { "%02x".format(it) },
                modversion = if (e.operation == "temperature") 4 else 3)
        }
        val before = TestXmp.build(items = base)
        val staged = TestXmp.build(items = items, currentHash = HASH_B)
        assertEquals(SidecarValidation.Accepted, SidecarValidator.validate(before, staged, edits))
        val noWb = EditSession(openedOf(TestXmp.build(items = listOf(TestXmp.exposureItem(0f)))))
        assertNull(noWb.value(ModuleLayouts.WB_RED))
        assertEquals(EditOutcome.NO_SUCH_INSTANCE, noWb.set(ModuleLayouts.WB_RED, 2f))
    }

    @Test
    fun threeModuleEditsAreExactlyWhatTheValidatorAccepts() {
        val s = absent()
        s.set(ModuleLayouts.EXPOSURE, 0.5f)
        s.set(ModuleLayouts.LOCAL_CONTRAST_DETAIL, 0.75f)
        s.set(ModuleLayouts.SHARPEN_AMOUNT, 0.8f)
        val edits = s.edits
        assertEquals(listOf("exposure", "bilat", "sharpen"), edits.map { it.operation })
        var items = listOf(TestXmp.exposureItem(0f))
        for (e in edits) {
            val hex = e.params.joinToString("") { "%02x".format(it) }
            items = items + if (e.operation == "exposure") TestXmp.Item("exposure", 0, hex, modversion = 7)
            else TestXmp.newInstanceItem(e.operation, e.params, if (e.operation == "bilat") 3 else 1)
        }
        val staged = TestXmp.build(items = items, currentHash = HASH_B)
        assertEquals(SidecarValidation.Accepted, SidecarValidator.validate(defaultHistory, staged, edits))
    }

    private val jpegHistory = TestXmp.build(items = listOf(TestXmp.localContrastItem(0.25f)))

    @Test
    fun aRawLacksTheCameraDependentDefaultsSoAbsentBaseModulesStayLocked() {
        val s = EditSession(openedOf(jpegHistory))
        listOf(ModuleLayouts.EXPOSURE, ModuleLayouts.WB_RED, ModuleLayouts.CC_TEMPERATURE).forEach {
            assertFalse(s.canEdit(it))
            assertEquals(EditOutcome.NO_SUCH_INSTANCE, s.set(it, 1.5f))
        }
        assertEquals(EditOutcome.NO_SUCH_INSTANCE, s.setEnabled("temperature", true))
    }

    @Test
    fun aJpegStartsExposureWhiteBalanceAndCalibrationFromDesktopDefaults() {
        val s = EditSession(openedOf(jpegHistory), raw = false)
        assertFalse(s.raw)
        listOf(ModuleLayouts.EXPOSURE, ModuleLayouts.WB_RED, ModuleLayouts.CC_TEMPERATURE).forEach { assertTrue(s.canEdit(it)) }
        assertEquals(0f, s.value(ModuleLayouts.EXPOSURE)!!, 0f)
        assertEquals(1f, s.value(ModuleLayouts.WB_RED)!!, 0f)
        assertEquals(0f, s.value(ModuleLayouts.WB_PRESET)!!, 0f)
        assertEquals(5003f, s.value(ModuleLayouts.CC_TEMPERATURE)!!, 0f)
        assertEquals(1f, s.value(ModuleLayouts.CC_ADAPTATION)!!, 0f)
        assertEquals(false, s.enabled("exposure"))
        // switching on alone keeps the neutral defaults, like the desktop's power button
        assertEquals(EditOutcome.APPLIED, s.setEnabled("temperature", true))
        assertArrayEquals(ModuleLayouts.defaultParams("temperature", raw = false), s.edits.single().params)
        assertEquals(EditOutcome.APPLIED, s.set(ModuleLayouts.EXPOSURE, 1f))
        assertEquals(EditOutcome.APPLIED, s.set(ModuleLayouts.WB_RED, 1.2f))
        assertEquals(EditOutcome.APPLIED, s.set(ModuleLayouts.CC_TEMPERATURE, 6500f))
        val edits = s.edits
        assertEquals(listOf("temperature", "exposure", "channelmixerrgb"), edits.map { it.operation })
        assertTrue(edits.all { it.enabled })
        assertEquals(1f, ModuleLayouts.read(ModuleLayouts.EXPOSURE, edits[1].params), 0f)
        assertEquals(1.2f, ModuleLayouts.read(ModuleLayouts.WB_RED, edits[0].params), 0f)
        assertEquals(6500f, ModuleLayouts.read(ModuleLayouts.CC_TEMPERATURE, edits[2].params), 0f)
        val versions = mapOf("temperature" to 4, "exposure" to 7, "channelmixerrgb" to 3)
        fun newItem(e: SidecarEdit, blend: String) =
            TestXmp.Item(e.operation, 0, hex(e.params), blend = blend, modversion = versions.getValue(e.operation))
        listOf(true, false).forEach { scene ->
            val staged = TestXmp.build(
                items = listOf(TestXmp.localContrastItem(0.25f)) + edits.map { newItem(it, ModuleLayouts.defaultBlendHex(it.operation, scene)) },
                currentHash = HASH_B,
            )
            assertEquals(SidecarValidation.Accepted, SidecarValidator.validate(jpegHistory, staged, edits))
        }
        // white balance never blends: a Lab or RGB blend state on the new item is not what darktable writes
        val wrongBlend = TestXmp.build(
            items = listOf(TestXmp.localContrastItem(0.25f)) + edits.map { newItem(it, ModuleLayouts.DEFAULT_BLEND_HEX) },
            currentHash = HASH_B,
        )
        assertTrue(SidecarValidator.validate(jpegHistory, wrongBlend, edits) is SidecarValidation.Rejected)
    }

    @Test
    fun switchingOffAModuleAJpegHistoryLacksLeavesNoEdit() {
        val s = EditSession(openedOf(jpegHistory), raw = false)
        s.setEnabled("exposure", false)
        assertTrue(s.edits.isEmpty())
        assertEquals(false, s.enabled("exposure"))
    }

    @Test
    fun addInstanceCreatesAPendingCopyAtTheNextPriority() {
        assertEquals(listOf(0), session.instancePriorities("exposure"))
        assertEquals(EditOutcome.APPLIED, session.addInstance("exposure"))
        assertEquals(listOf(0, 1), session.instancePriorities("exposure"))
        val edit = session.edits.single()
        assertEquals("exposure", edit.operation)
        assertEquals(1, edit.priority)
        assertTrue(edit.enabled)
        // the new instance starts as a copy of the opened one
        assertArrayEquals(TestXmp.hex(TestXmp.floatBlob(28, 8, 0f)), edit.params)
        assertEquals(0f, session.exposure(1)!!, 0f)
    }

    @Test
    fun instancesOfAModuleAreEditedIndependently() {
        session.addInstance("exposure")
        assertEquals(EditOutcome.APPLIED, session.adjustExposure(0.5f, 0))
        assertEquals(EditOutcome.APPLIED, session.adjustExposure(2f, 1))
        assertEquals(0.5f, session.exposure(0)!!, 0f)
        assertEquals(2f, session.exposure(1)!!, 0f)
        assertEquals(setOf(0, 1), session.edits.map { it.priority }.toSet())
        assertTrue(session.enabled("exposure", 0)!!)
        assertTrue(session.enabled("exposure", 1)!!)
    }

    @Test
    fun everyAddedInstanceGetsTheNextFreePriority() {
        session.addInstance("exposure")
        session.addInstance("exposure")
        assertEquals(listOf(0, 1, 2), session.instancePriorities("exposure"))
        assertEquals(setOf(1, 2), session.edits.map { it.priority }.toSet())
    }

    @Test
    fun addInstanceNeedsAnExistingInstanceOfTheModule() {
        assertEquals(EditOutcome.NO_SUCH_INSTANCE, session.addInstance("sharpen"))
        assertTrue(session.edits.isEmpty())
    }

    @Test
    fun aNewInstanceCanBeSwitchedOffAgainLeavingNoEdit() {
        session.addInstance("exposure")
        assertEquals(EditOutcome.APPLIED, session.setEnabled("exposure", false, 1))
        assertTrue(session.edits.isEmpty())
        assertEquals(listOf(0, 1), session.instancePriorities("exposure"))
    }

    @Test
    fun instanceLabelsComeFromTheMultiNamesOfTheOpenedHistory() {
        val labeled = TestXmp.build(items = listOf(
            TestXmp.exposureItem(0f),
            TestXmp.Item("exposure", 1, TestXmp.floatBlob(28, 8, 1f), name = "darken hair", modversion = 7),
            TestXmp.Item("exposure", 2, TestXmp.floatBlob(28, 8, 2f), name = "_builtin_scene-referred default", modversion = 7),
        ))
        val s = EditSession(openedOf(labeled))
        assertEquals(mapOf(1 to "darken hair"), s.instanceLabels("exposure"))
        assertEquals(listOf(0, 1, 2), s.instancePriorities("exposure"))
        assertEquals("darken hair", s.labelOf("exposure", 1))
        assertEquals("", s.labelOf("exposure", 0))
    }

    @Test
    fun settingALabelAloneIsAnEditCarryingTheName() {
        assertEquals(EditOutcome.APPLIED, session.setLabel("exposure", 0, "renamed base"))
        val edit = session.edit!!
        assertEquals("exposure", edit.operation)
        assertEquals(0, edit.priority)
        assertEquals("renamed base", edit.name)
        assertEquals("renamed base", session.labelOf("exposure", 0))
        // params untouched: the edit is the label only
        assertArrayEquals(TestXmp.hex(TestXmp.floatBlob(28, 8, 0f)), edit.params)
    }

    @Test
    fun renamingBackToTheOpenedLabelIsNoEdit() {
        val labeled = TestXmp.build(items = listOf(
            TestXmp.Item("exposure", 0, TestXmp.floatBlob(28, 8, 0f), name = "darken hair", modversion = 7),
        ))
        val s = EditSession(openedOf(labeled))
        assertEquals(EditOutcome.APPLIED, s.setLabel("exposure", 0, "other"))
        assertEquals(1, s.edits.size)
        assertEquals(EditOutcome.APPLIED, s.setLabel("exposure", 0, "darken hair"))
        assertTrue(s.edits.isEmpty())
    }

    @Test
    fun clearingALabelWritesAnEmptyName() {
        val labeled = TestXmp.build(items = listOf(
            TestXmp.Item("exposure", 0, TestXmp.floatBlob(28, 8, 0f), name = "darken hair", modversion = 7),
        ))
        val s = EditSession(openedOf(labeled))
        assertEquals(EditOutcome.APPLIED, s.setLabel("exposure", 0, ""))
        assertEquals("", s.edit!!.name)
    }

    @Test
    fun aNewInstanceCanBeLabeled() {
        session.addInstance("exposure")
        assertEquals(EditOutcome.APPLIED, session.setLabel("exposure", 1, "second"))
        val edit = session.edits.single { it.priority == 1 }
        assertEquals("second", edit.name)
        assertEquals("second", session.labelOf("exposure", 1))
    }

    @Test
    fun setLabelNeedsAnEditableInstance() {
        assertEquals(EditOutcome.NO_SUCH_INSTANCE, session.setLabel("sharpen", 0, "x"))
    }

    @Test
    fun parsesEachSidecarVersionOnceForRepeatedFieldReads() {
        val xmp = TestXmp.build(items = listOf(TestXmp.exposureItem(0f), TestXmp.localContrastItem(0.5f), TestXmp.exposureItem(1f)))
        val s = EditSession(openedOf(xmp))
        // OpenedSidecar copies the bytes, so the session's cache key is opened.bytes
        assertTrue(s.parsedOf(s.opened.bytes) === s.parsedOf(s.opened.bytes))
        // like DarkroomModel.panels on every slider release: every field's canEdit + value, plus per-module reads
        repeat(2) {
            ModuleLayouts.ALL.forEach { f -> s.canEdit(f); s.value(f) }
            s.instancePriorities("exposure")
            s.instanceLabels("exposure")
            s.labelOf("exposure", 0)
            s.savedEnd
        }
        assertEquals(1, s.parseCount)
        assertEquals(1f, s.exposure()!!, 0f)
        // rewinding to a saved step truncates the baseline into new bytes: one more parse, then cached again
        assertTrue(s.selectSavedStep(1))
        assertTrue(s.rewound)
        repeat(2) { ModuleLayouts.ALL.forEach { f -> s.canEdit(f); s.value(f) } }
        assertEquals(2, s.parseCount)
        assertEquals(0f, s.exposure()!!, 0f)
    }

    @Test
    fun aSidecarWithADeprecatedModuleEnabledOpensAndListsIt() {
        // "filmic" is IOP_FLAGS_DEPRECATED in desktop: present in old histories, not addable to new images
        val xmp = TestXmp.build(items = listOf(
            TestXmp.exposureItem(0f),
            TestXmp.Item("filmic", 0, "00".repeat(64), blend = "01", modversion = 4),
        ))
        val s = EditSession(openedOf(xmp))
        assertEquals(listOf("exposure", "filmic"), s.historyOperations())
        assertEquals(2, s.savedEnd)
        // readable through the usual darkroom paths; the module itself is not editable
        assertEquals(0f, s.exposure()!!, 0f)
    }

    @Test
    fun decodesTheMaskHistoryOncePerSidecarVersionForRepeatedFieldReads() {
        val xmp = TestXmp.build(
            items = listOf(TestXmp.exposureItem(0f), TestXmp.localContrastItem(0.5f)),
            maskEntries = listOf(TestXmp.MaskEntry(num = 0, id = 1, type = 2, points = "11".repeat(36), nb = 1)),
        )
        val s = EditSession(openedOf(xmp))
        // like DarkroomModel.panels on every slider release and module toggle: every field's canEdit + value,
        // plus the per-panel mask state — all on the same parsed sidecar
        repeat(2) {
            ModuleLayouts.ALL.forEach { f -> s.canEdit(f); s.value(f) }
            s.maskState("exposure", 0)
            s.effectiveForms()
        }
        assertEquals(1, s.parseCount)
        assertEquals(1, s.formsCount)
        // rewinding to a saved step truncates the baseline into new bytes: one more decode, then cached again
        assertTrue(s.selectSavedStep(1))
        assertTrue(s.rewound)
        repeat(2) { ModuleLayouts.ALL.forEach { f -> s.canEdit(f); s.value(f) } }
        assertEquals(2, s.parseCount)
        assertEquals(2, s.formsCount)
    }

    @Test
    fun resolvesEachInstanceOncePerSidecarVersionAndKeepsEditsIndependent() {
        val xmp = TestXmp.build(items = listOf(TestXmp.exposureItem(0.5f), TestXmp.localContrastItem(0.5f)))
        val s = EditSession(openedOf(xmp))
        repeat(3) { ModuleLayouts.ALL.forEach { f -> s.canEdit(f); s.value(f) } }
        val perVersion = s.baselineCount
        assertEquals(ModuleLayouts.ALL.map { it.operation }.distinct().size, perVersion)
        // an edit does not touch the cached baseline: undoing it reads the opened value again
        assertEquals(EditOutcome.APPLIED, s.set(ModuleLayouts.EXPOSURE, 1.5f))
        assertEquals(1.5f, s.exposure()!!, 0f)
        assertTrue(s.selectPendingStep(0))
        assertEquals(0.5f, s.exposure()!!, 0f)
        assertEquals(perVersion, s.baselineCount)
        // a rewound baseline is a new document: resolved afresh
        assertTrue(s.selectSavedStep(1))
        ModuleLayouts.ALL.forEach { f -> s.value(f) }
        assertEquals(2 * perVersion, s.baselineCount)
    }
}
