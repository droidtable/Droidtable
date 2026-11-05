// SPDX-License-Identifier: GPL-3.0-or-later
package darkdroid.ui

import darkdroid.storage.EditOutcome
import darkdroid.storage.EditSession
import darkdroid.storage.ImageOrientation
import darkdroid.storage.ModuleLayouts
import darkdroid.storage.TestXmp
import darkdroid.storage.openedOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class AshiftModelTest {
    private val input = 1000.0 / 667

    private fun model(orientation: Int = 0, raw: Boolean = true): DarkroomModel {
        val items = listOf(TestXmp.exposureItem(0.5f), TestXmp.flipItem(orientation))
        return DarkroomModel(EditSession(openedOf(TestXmp.build(items = items)), raw))
    }

    /** A model that has seen a 1000 x 667 preview (667 x 1000 when [orientation] swaps). */
    private fun shown(orientation: Int = 0): DarkroomModel = model(orientation).also {
        val swap = orientation and ImageOrientation.SWAP_XY != 0
        it.cropRendered(it.cropFrameKey(), if (swap) 667 else 1000, if (swap) 1000 else 667)
    }

    private fun DarkroomModel.panel() = panels().single { it.id == DarkroomModel.ASHIFT }

    private fun DarkroomModel.margins() = ModuleLayouts.ASHIFT_MARGINS.map { session.value(it)!! }

    private fun assertMargins(expected: List<Float>, actual: List<Float>) =
        expected.zip(actual).forEach { (e, a) -> assertEquals(e, a, 2e-5f) }

    private val golden = listOf(0.0357606374f, 0.964061081f, 0.0809902549f, 0.919059575f)

    @Test
    fun theModuleIsOfferedWithRotationAndAutomaticCropping() {
        val panel = model().panel()
        assertEquals("Rotate and perspective", panel.title)
        assertTrue(panel.available)
        assertFalse(panel.on)
        assertEquals(listOf("ashiftRotation", "ashiftCropmode"), panel.sliders.map { it.field.id })
    }

    @Test
    fun controlsWaitForTheFirstPreview() {
        val m = model()
        assertNull(m.ashiftInputAspect)
        assertTrue(m.panel().notes.contains(DarkroomModel.NOTE_ASHIFT_WAITING))
        assertTrue(m.panel().sliders.none { it.enabled })
        assertFalse(m.panel().canStraighten)
        assertEquals(EditOutcome.OUT_OF_RANGE, m.set(ModuleLayouts.ASHIFT_ROTATION.id, 3.5f))
        assertNull(m.openRotateEditor())
        assertFalse(m.hasPendingEdits)
        m.cropRendered(m.cropFrameKey(), 1000, 667)
        assertEquals(input, m.ashiftInputAspect!!, 1e-9)
        assertFalse(m.panel().notes.contains(DarkroomModel.NOTE_ASHIFT_WAITING))
        assertTrue(m.panel().canStraighten)
    }

    @Test
    fun theInputAspectIsUnrotatedByTheOrientation() {
        val m = shown(ImageOrientation.SWAP_XY or ImageOrientation.FLIP_X)
        assertEquals(input, m.ashiftInputAspect!!, 1e-9)
    }

    @Test
    fun aRotationWritesTheAutomaticCropMarginsAndSwitchesTheModuleOn() {
        val m = shown()
        assertEquals(EditOutcome.APPLIED, m.set(ModuleLayouts.ASHIFT_ROTATION.id, 3.5f))
        assertTrue(m.panel().on)
        assertMargins(golden, m.margins())
        // crop's frame follows ashift's output
        val out = AshiftGeometry.outputAspect(m.renderedAshift()!!, input)
        assertEquals(out, m.cropFrameAspect!!, 1e-9)
        // automatic cropping off keeps the whole rotated image
        assertEquals(EditOutcome.APPLIED, m.set(ModuleLayouts.ASHIFT_CROPMODE.id, 0f))
        assertEquals(listOf(0f, 1f, 0f, 1f), m.margins())
        assertNull(m.takeNotice())
    }

    @Test
    fun aSwappedOrientationInvertsCropsFrame() {
        val m = shown(ImageOrientation.SWAP_XY or ImageOrientation.FLIP_X)
        m.set(ModuleLayouts.ASHIFT_ROTATION.id, 3.5f)
        assertMargins(golden, m.margins())
        assertEquals(1 / AshiftGeometry.outputAspect(m.renderedAshift()!!, input), m.cropFrameAspect!!, 1e-9)
    }

    @Test
    fun aFailedFitSwitchesAutomaticCroppingOffWithANotice() {
        // pure rotations always fit; this perspective (set on desktop, read-only here) does not at 45 degrees
        val (w, h) = AshiftGeometry.fitFrame(input)
        assertNull(AshiftGeometry.autoCrop(AshiftGeometry.Params(45f, -1f, 0.8f), ModuleLayouts.ASHIFT_CROP_LARGEST, w, h))
        val m = shown()
        assertEquals(EditOutcome.APPLIED, m.session.set(ModuleLayouts.ASHIFT_LENSSHIFT_V, -1f))
        assertEquals(EditOutcome.APPLIED, m.session.set(ModuleLayouts.ASHIFT_LENSSHIFT_H, 0.8f))
        assertTrue(m.panel().notes.contains(DarkroomModel.NOTE_ASHIFT_PERSPECTIVE))
        assertEquals(EditOutcome.APPLIED, m.set(ModuleLayouts.ASHIFT_ROTATION.id, 45f))
        assertEquals(ModuleLayouts.ASHIFT_CROP_OFF.toFloat(), m.session.value(ModuleLayouts.ASHIFT_CROPMODE))
        assertEquals(listOf(0f, 1f, 0f, 1f), m.margins())
        assertEquals(DarkroomModel.NOTE_AUTOCROP_FAILED, m.takeNotice())
        assertNull(m.takeNotice())
    }

    @Test
    fun theInputAspectIsLearnedThroughARotatedPreview() {
        val first = shown()
        first.set(ModuleLayouts.ASHIFT_ROTATION.id, 3.5f)
        val m = DarkroomModel(first.session)
        assertNull(m.ashiftInputAspect)
        val out = AshiftGeometry.outputAspect(m.renderedAshift()!!, input)
        m.cropRendered(m.cropFrameKey(), 1000, Math.round(1000 / out).toInt())
        assertEquals(input, m.ashiftInputAspect!!, 2e-3)
        // a later direct measurement is not overwritten by an estimate
        val direct = model()
        direct.cropRendered(direct.cropFrameKey(), 1000, 667)
        direct.set(ModuleLayouts.ASHIFT_ROTATION.id, 3.5f)
        direct.cropRendered(direct.cropFrameKey(), 1000, 600)
        assertEquals(input, direct.ashiftInputAspect!!, 1e-9)
    }

    @Test
    fun theEditorRendersTheLevelImageWithoutMargins() {
        val m = shown()
        assertTrue(m.rotateEditorEdits().none { it.operation == "ashift" })
        assertNull(m.rotateEditorKey().ashift)
        m.set(ModuleLayouts.ASHIFT_ROTATION.id, 3.5f)
        val edit = m.rotateEditorEdits().single { it.operation == "ashift" }
        assertTrue(edit.enabled)
        assertEquals(ModuleLayouts.ASHIFT_SIZE, edit.params.size)
        val b = ByteBuffer.wrap(edit.params).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(0f, b.getFloat(0), 0f)
        assertEquals(listOf(0f, 1f, 0f, 1f), listOf(b.getFloat(40), b.getFloat(44), b.getFloat(48), b.getFloat(52)))
        assertEquals(ModuleLayouts.ASHIFT_CROP_LARGEST, b.getInt(36))
        assertEquals(28f, b.getFloat(16), 0f)
        assertEquals(0f, m.rotateEditorKey().ashift!!.rotation, 0f)
        // the pending edit itself is untouched
        assertEquals(3.5f, m.session.value(ModuleLayouts.ASHIFT_ROTATION)!!, 0f)
    }

    @Test
    fun theEditorsCheckButtonAppliesItsRotation() {
        val m = shown()
        val editor = m.openRotateEditor()!!
        assertEquals(0f, editor.rotation, 0f)
        assertEquals(0, editor.orientation)
        assertEquals(EditOutcome.APPLIED, m.acceptRotateEditor(null))
        assertFalse(m.hasPendingEdits)
        assertEquals(EditOutcome.APPLIED, m.acceptRotateEditor(3.5f))
        assertTrue(m.panel().on)
        assertMargins(golden, m.margins())
        assertEquals(3.5f, m.openRotateEditor()!!.rotation, 0f)
    }

    @Test
    fun defaultsAreDesktopsForRawAndJpeg() {
        for (raw in listOf(true, false)) {
            val p = ModuleLayouts.defaultParams("ashift", raw)!!
            assertEquals(892, p.size)
            val b = ByteBuffer.wrap(p).order(ByteOrder.LITTLE_ENDIAN)
            assertEquals(listOf(0f, 0f, 0f, 0f, 28f, 1f, 100f, 1f), (0 until 8).map { b.getFloat(4 * it) })
            assertEquals(listOf(0, 1), listOf(b.getInt(32), b.getInt(36)))
            assertEquals(listOf(0f, 1f, 0f, 1f), listOf(b.getFloat(40), b.getFloat(44), b.getFloat(48), b.getFloat(52)))
        }
        assertTrue(ModuleLayouts.canAddAbsent("ashift"))
        assertTrue("ashift" in ModuleLayouts.NO_BLEND_OPERATIONS)
    }
}