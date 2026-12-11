// SPDX-License-Identifier: GPL-3.0-or-later
package droidtable.storage

import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The card's multi-instance menu at the session level: new, duplicate and delete instance (darktable's rules). */
class EditSessionInstancesTest {
    private val exposure = ModuleLayouts.EXPOSURE

    private fun exposureParams(ev: Float) = ByteBuffer.allocate(28).order(ByteOrder.LITTLE_ENDIAN).apply { putFloat(8, ev) }.array()

    private fun session(vararg items: TestXmp.Item, raw: Boolean = true) =
        EditSession(openedOf(TestXmp.build(items = items.toList())), raw = raw)

    @Test
    fun aNewInstanceStartsFromTheDefaultsADuplicateFromTheSourcesPendingState() {
        val s = session(TestXmp.exposureItem(0.5f))
        assertEquals(EditOutcome.APPLIED, s.set(exposure, 1.5f, 0))
        // new: the engine's defaults for the photo (darktable's dt_iop_reload_defaults)
        assertEquals(EditOutcome.APPLIED, s.addInstance("exposure", source = 0, copy = false, defaults = exposureParams(0.7f)))
        assertEquals(0.7f, s.value(exposure, 1)!!, 0f)
        // duplicate: the source's pending value, not the opened one
        assertEquals(EditOutcome.APPLIED, s.addInstance("exposure", source = 0, copy = true))
        assertEquals(1.5f, s.value(exposure, 2)!!, 0f)
        assertEquals(listOf(0, 1, 2), s.instancePriorities("exposure"))
        assertTrue(s.edits.single { it.priority == 1 }.enabled)
    }

    @Test
    fun aNewInstanceWithoutDefaultsFallsBackToTheImageIndependentOnes() {
        // exposure's defaults depend on the RAW (workflow, camera): nothing to start from without the engine
        assertEquals(EditOutcome.NO_SUCH_INSTANCE, session(TestXmp.exposureItem(0.5f)).addInstance("exposure", 0, copy = false))
        // a JPEG's exposure defaults are fixed
        val jpeg = session(TestXmp.exposureItem(0.5f), raw = false)
        assertEquals(EditOutcome.APPLIED, jpeg.addInstance("exposure", 0, copy = false))
        assertArrayEquals(ModuleLayouts.defaultParams("exposure", raw = false, sceneReferred = true), jpeg.paramsOf("exposure", 1))
        // the wrong size is no default
        assertEquals(EditOutcome.NO_SUCH_INSTANCE, session(TestXmp.exposureItem(0.5f)).addInstance("exposure", 0, false, ByteArray(4)))
    }

    @Test
    fun deletingAnInstanceAddedInThisSessionDropsIt() {
        val s = session(TestXmp.exposureItem(0.5f))
        assertEquals(EditOutcome.NO_SUCH_INSTANCE, s.deleteInstance("exposure", 0)) // the only instance stays
        assertEquals(EditOutcome.APPLIED, s.addInstance("exposure", 0))
        assertEquals(EditOutcome.APPLIED, s.deleteInstance("exposure", 1))
        assertEquals(listOf(0), s.instancePriorities("exposure"))
        assertTrue(s.edits.isEmpty())
        assertFalse(s.baselineChanged)
    }

    @Test
    fun deletingASavedInstanceChangesTheBaselineUntilResetOrSave() {
        val s = session(TestXmp.exposureItem(0.5f), TestXmp.exposureItem(1f, priority = 1))
        assertEquals(EditOutcome.APPLIED, s.set(exposure, 2f, 1))
        assertEquals(EditOutcome.APPLIED, s.deleteInstance("exposure", 1))
        assertEquals(listOf(0), s.instancePriorities("exposure"))
        assertTrue(s.edits.isEmpty()) // its pending edit went with it
        assertTrue(s.baselineChanged)
        assertEquals(listOf(0), SidecarModules.history(s.baseline.bytes).items.map { it.priority })
        // the file's stat and hash stay, for the conflict check of the save
        assertEquals(s.opened.sha256, s.baseline.sha256)
        s.reset()
        assertFalse(s.baselineChanged)
        assertEquals(listOf(0, 1), s.instancePriorities("exposure"))
        assertEquals(1f, s.value(exposure, 1)!!, 0f)
    }

    @Test
    fun deletingTheBaseInstanceMakesTheNextOneTheBaseWithItsPendingEdit() {
        val s = session(TestXmp.exposureItem(0.5f), TestXmp.exposureItem(1f, priority = 1))
        assertEquals(EditOutcome.APPLIED, s.set(exposure, 2f, 1))
        assertEquals(EditOutcome.APPLIED, s.deleteInstance("exposure", 0))
        assertEquals(listOf(0), s.instancePriorities("exposure"))
        assertEquals(2f, s.value(exposure, 0)!!, 0f)
        assertEquals(listOf(0), s.edits.map { it.priority })
        assertEquals(listOf(0), SidecarModules.history(s.baseline.bytes).items.map { it.priority })
    }

    @Test
    fun deletingTheSavedBaseWhenOnlyASessionInstanceRemainsPromotesThatOne() {
        val s = session(TestXmp.exposureItem(0.5f))
        assertEquals(EditOutcome.APPLIED, s.addInstance("exposure", 0, copy = false, defaults = exposureParams(0.7f)))
        assertEquals(EditOutcome.APPLIED, s.deleteInstance("exposure", 0))
        assertEquals(listOf(0), s.instancePriorities("exposure"))
        assertEquals(0.7f, s.value(exposure, 0)!!, 0f)
        val edit = s.edits.single()
        assertEquals(0, edit.priority)
        assertTrue(edit.enabled)
    }
}
