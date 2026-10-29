// SPDX-License-Identifier: GPL-3.0-or-later
package darkdroid.storage

import darkdroid.storage.TestXmp.HASH_B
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

        val disabled = EditSession(openedOf(TestXmp.build(items = listOf(TestXmp.exposureItem(0f, enabled = false)))))
        assertEquals(EditOutcome.NO_SUCH_INSTANCE, disabled.adjustExposure(1f))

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
    fun modulesThatCannotBeAddedAreRefused() {
        assertEquals(EditOutcome.NO_SUCH_INSTANCE, absent().set(ModuleLayouts.SHARPEN_AMOUNT, 1f, priority = 1))
        val custom = EditSession(openedOf(TestXmp.build(items = listOf(TestXmp.exposureItem(0f)), orderVersion = "0")))
        assertEquals(EditOutcome.NO_SUCH_INSTANCE, custom.set(ModuleLayouts.SHARPEN_AMOUNT, 1f))
        assertNull(custom.value(ModuleLayouts.SHARPEN_AMOUNT))
        val noOrder = EditSession(openedOf(TestXmp.build(items = listOf(TestXmp.exposureItem(0f)), orderVersion = null)))
        assertEquals(EditOutcome.NO_SUCH_INSTANCE, noOrder.set(ModuleLayouts.SHARPEN_AMOUNT, 1f))
        val disabled = EditSession(openedOf(TestXmp.build(items = listOf(TestXmp.exposureItem(0f), TestXmp.Item("bilat", 0, TestXmp.floatBlob(20, 12, 0.5f), modversion = 3, enabled = false)))))
        assertEquals(EditOutcome.NO_SUCH_INSTANCE, disabled.set(ModuleLayouts.LOCAL_CONTRAST_DETAIL, 1f))
        assertFalse(disabled.canEdit(ModuleLayouts.LOCAL_CONTRAST_DETAIL))
        assertTrue(absent().canEdit(ModuleLayouts.SHARPEN_AMOUNT))
        assertFalse(absent().canEdit(ModuleLayouts.EXPOSURE, priority = 2))
    }

    @Test
    fun noMoreModulesThanOneSaveCanCarry() {
        val s = EditSession(openedOf(TestXmp.build(items = listOf(
            TestXmp.exposureItem(0f), TestXmp.localContrastItem(0.5f), TestXmp.localContrastItem(0.5f, priority = 1)))))
        assertEquals(EditOutcome.APPLIED, s.set(ModuleLayouts.EXPOSURE, 1f))
        assertEquals(EditOutcome.APPLIED, s.set(ModuleLayouts.LOCAL_CONTRAST_DETAIL, 1f))
        assertEquals(EditOutcome.APPLIED, s.set(ModuleLayouts.LOCAL_CONTRAST_DETAIL, 1f, priority = 1))
        assertEquals(EditOutcome.TOO_MANY_EDITS, s.set(ModuleLayouts.SHARPEN_AMOUNT, 1f))
        // changing one that is already edited is always fine
        assertEquals(EditOutcome.APPLIED, s.set(ModuleLayouts.EXPOSURE, 2f))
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
}
