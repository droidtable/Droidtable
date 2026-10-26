// SPDX-License-Identifier: GPL-3.0-or-later
package darkdroid.storage

import darkdroid.storage.TestXmp.HASH_B
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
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
    fun onlyOneEditedInstanceAtATime() {
        session.adjustExposure(0.5f)
        assertEquals(EditOutcome.ANOTHER_EDIT_PENDING, session.adjustLocalContrastDetail(0.2f))
        assertEquals(0.5f, session.localContrastDetail()!!, 0f)
        session.reset()
        assertEquals(EditOutcome.APPLIED, session.adjustLocalContrastDetail(0.2f))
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
}
