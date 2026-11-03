// SPDX-License-Identifier: GPL-3.0-or-later
package darkdroid.ui

import darkdroid.storage.EditOutcome
import darkdroid.storage.EditSession
import darkdroid.storage.OrientationAction
import darkdroid.storage.TestXmp
import darkdroid.storage.openedOf
import darkdroid.ui.CropGeometry.Edge
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class CropModelTest {
    private fun model(vararg extra: TestXmp.Item, frame: Double? = 1.5): DarkroomModel {
        val items = listOf(TestXmp.exposureItem(0.5f)) + extra
        return DarkroomModel(EditSession(openedOf(TestXmp.build(items = items)))).also { it.cropFrameAspect = frame }
    }

    private class Crop(val cx: Float, val cy: Float, val cw: Float, val ch: Float, val n: Int, val d: Int, val on: Boolean)

    private fun DarkroomModel.cropEdit(): Crop? = session.edits.firstOrNull { it.operation == "crop" }?.let {
        val b = ByteBuffer.wrap(it.params).order(ByteOrder.LITTLE_ENDIAN)
        Crop(b.getFloat(0), b.getFloat(4), b.getFloat(8), b.getFloat(12), b.getInt(16), b.getInt(20), it.enabled)
    }

    private fun DarkroomModel.cropPanel() = panels().single { it.id == DarkroomModel.CROP }

    @Test
    fun anAbsentCropIsOfferedWithItsCustomControlsOnly() {
        val m = model(frame = null)
        val panel = m.cropPanel()
        assertEquals("Crop", panel.title)
        assertTrue(panel.available)
        assertFalse(panel.on)
        assertTrue(panel.sliders.none { it.visible })
        val state = m.cropState()
        assertEquals(CropBox.FULL, state.box)
        assertEquals(CropGeometry.ORIGINAL, state.aspectIndex) // -1/-1 shows as the original image
        assertFalse(state.portrait)
        assertFalse(state.editable) // no preview size yet
        assertEquals(EditOutcome.OUT_OF_RANGE, m.setCropMargin(Edge.LEFT, 0.1f))
        assertNull(m.openCropEditor())
        assertFalse(m.hasPendingEdits)
        m.cropFrameAspect = 1.5
        assertTrue(m.cropState().editable)
    }

    @Test
    fun switchingCropOnSelectsTheOriginalImageRatio() {
        val m = model()
        assertEquals(EditOutcome.APPLIED, m.setModuleOn(DarkroomModel.CROP, true))
        val crop = m.cropEdit()!!
        assertEquals(listOf(0f, 0f, 1f, 1f), listOf(crop.cx, crop.cy, crop.cw, crop.ch))
        assertEquals(0, crop.n)
        assertEquals(1, crop.d)
        assertTrue(crop.on)
        assertTrue(m.cropPanel().on)
        // a stored choice is kept
        val kept = model(TestXmp.cropItem(ratioN = 2, ratioD = 3, enabled = false))
        assertEquals(EditOutcome.APPLIED, kept.setModuleOn(DarkroomModel.CROP, true))
        assertEquals(3, kept.cropEdit()!!.d)
    }

    @Test
    fun marginSlidersMoveOneEdgeAndSwitchCropOn() {
        val m = model(TestXmp.cropItem(ratioN = 0, ratioD = 0, enabled = false))
        assertEquals(EditOutcome.APPLIED, m.setCropMargin(Edge.RIGHT, 0.2f))
        assertEquals(EditOutcome.APPLIED, m.setCropMargin(Edge.TOP, 0.1f))
        val crop = m.cropEdit()!!
        assertEquals(0.8f, crop.cw, 1e-6f)
        assertEquals(0.1f, crop.cy, 1e-6f)
        assertEquals(0, crop.d)
        assertTrue(crop.on)
        assertEquals(0.2f, m.cropState().margins.getValue(Edge.RIGHT), 1e-6f)
        assertEquals(EditOutcome.OUT_OF_RANGE, m.setCropMargin(Edge.LEFT, Float.NaN))
    }

    @Test
    fun aspectPresetsAndThePortraitToggleFitTheBox() {
        val m = model()
        assertEquals(EditOutcome.APPLIED, m.setCropAspect(2)) // square
        var crop = m.cropEdit()!!
        assertEquals(1, crop.d)
        assertEquals(1, crop.n)
        assertEquals(1.0, (crop.cw - crop.cx) * 1.5 / (crop.ch - crop.cy), 1e-5)
        assertEquals(EditOutcome.APPLIED, m.setCropAspect(11)) // 3:2
        assertEquals(EditOutcome.APPLIED, m.toggleCropPortrait())
        crop = m.cropEdit()!!
        assertEquals(-3, crop.d)
        assertEquals(2, crop.n)
        assertTrue(m.cropState().portrait)
        assertEquals(11, m.cropState().aspectIndex)
        assertEquals(2.0 / 3, (crop.cw - crop.cx) * 1.5 / (crop.ch - crop.cy), 1e-5)
        assertEquals(EditOutcome.OUT_OF_RANGE, m.setCropAspect(22))
    }

    @Test
    fun theEditorOnlyChangesTheSessionWhenAccepted() {
        val m = model(TestXmp.cropItem(0.1f, 0.1f, 0.9f, 0.9f, ratioN = 0, ratioD = 0, enabled = false))
        val editor = m.openCropEditor()!!
        assertEquals(1.5, editor.frameAspect, 0.0)
        assertEquals(CropGeometry.FREEHAND, editor.aspectIndex)
        assertTrue(editor.press(0.9f, 0.5f, 0.05f, 0.05f))
        assertEquals(CropGeometry.GRAB_RIGHT, editor.grab)
        editor.move(0.6f, 0.5f)
        editor.release()
        assertNull(editor.grab)
        assertFalse(editor.press(0.95f, 0.05f, 0.01f, 0.01f))
        assertFalse(m.hasPendingEdits) // cancelling is just dropping the editor
        assertEquals(EditOutcome.APPLIED, m.acceptCropEditor(editor))
        val crop = m.cropEdit()!!
        assertEquals(0.6f, crop.cw, 1e-6f)
        assertEquals(0.1f, crop.cx, 1e-6f)
        assertTrue(crop.on)
    }

    @Test
    fun acceptingAnUnchangedBoxStillSwitchesCropOn() {
        val m = model()
        val editor = m.openCropEditor()!!
        assertEquals(EditOutcome.APPLIED, m.acceptCropEditor(editor))
        val crop = m.cropEdit()!!
        assertTrue(crop.on)
        assertEquals(1, crop.d)
        assertEquals(CropBox.FULL, m.renderedCropBox())
    }

    @Test
    fun editorAspectAndToggleFollowTheDesktopHandlers() {
        val editor = CropEditor(CropBox.FULL, 0, 0, 1.5)
        editor.setAspect(2)
        assertEquals(1.0, editor.box.w * 1.5 / editor.box.h, 1e-5)
        editor.setAspect(11)
        editor.togglePortrait()
        assertTrue(editor.portrait)
        assertEquals(2.0 / 3, editor.box.w * 1.5 / editor.box.h, 1e-5)
        editor.setAspect(11) // choosing a preset makes it landscape again
        assertFalse(editor.portrait)
        editor.setAspect(99)
        assertEquals(11, editor.aspectIndex)
    }

    @Test
    fun rotatingTransformsAnExistingCropAndKeepsItsState() {
        val m = model(TestXmp.flipItem(0), TestXmp.cropItem(0.1f, 0.2f, 0.7f, 0.9f, ratioN = 0, ratioD = 0, enabled = false))
        m.imageOrientation = 0
        assertEquals(EditOutcome.APPLIED, m.transform(OrientationAction.ROTATE_CW))
        val crop = m.cropEdit()!!
        assertEquals(listOf(0.1f, 0.1f, 0.8f, 0.7f), listOf(crop.cx, crop.cy, crop.cw, crop.ch).map { Math.round(it * 1e5f) / 1e5f })
        assertFalse(crop.on)
        assertEquals(setOf("flip", "crop"), m.session.edits.map { it.operation }.toSet())
        // an uncropped image only changes the orientation
        val plain = model(TestXmp.flipItem(0))
        plain.imageOrientation = 0
        assertEquals(EditOutcome.APPLIED, plain.transform(OrientationAction.FLIP_HORIZONTALLY))
        assertEquals(listOf("flip"), plain.session.edits.map { it.operation })
        // Auto does not touch the crop, like desktop
        val auto = model(TestXmp.flipItem(5), TestXmp.cropItem(0.1f, 0.2f, 0.7f, 0.9f))
        assertEquals(EditOutcome.APPLIED, auto.autoOrientation())
        assertNull(auto.cropEdit())
    }

    @Test
    fun theRenderedBoxFollowsTheCropSwitch() {
        val on = model(TestXmp.cropItem(0.1f, 0.2f, 0.7f, 0.9f))
        assertEquals(CropBox.fromParams(0.1f, 0.2f, 0.7f, 0.9f), on.renderedCropBox())
        assertEquals(CropBox.FULL, model(TestXmp.cropItem(0.1f, 0.2f, 0.7f, 0.9f, enabled = false)).renderedCropBox())
    }

    @Test
    fun theEditorSeesTheWholeImage() {
        val off = model(TestXmp.cropItem(0.1f, 0.2f, 0.7f, 0.9f, enabled = false))
        off.set("sharpenAmount", 1f)
        assertEquals(off.session.edits.map { it.operation }, off.uncroppedEdits().map { it.operation })
        val on = model(TestXmp.cropItem(0.1f, 0.2f, 0.7f, 0.9f, ratioN = 2, ratioD = 3))
        on.set("sharpenAmount", 1f)
        on.setCropMargin(Edge.LEFT, 0.15f)
        val edits = on.uncroppedEdits()
        assertEquals(listOf("sharpen", "crop"), edits.map { it.operation })
        val crop = edits.last()
        assertFalse(crop.enabled)
        val b = ByteBuffer.wrap(crop.params).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(0.15f, b.getFloat(0), 1e-6f) // the pending box is kept for after the editor
        assertEquals(3, b.getInt(20))
        assertTrue(on.cropEdit()!!.on) // the session is unchanged
    }

    @Test
    fun thePreviewSizeGivesTheFrameUnlessTheRenderWasOvertaken() {
        val m = model(TestXmp.flipItem(0), TestXmp.cropItem(0.0f, 0.0f, 0.5f, 1.0f, ratioN = 0, ratioD = 0), frame = null)
        m.imageOrientation = 0
        assertFalse(m.cropState().editable)
        val key = m.cropFrameKey()
        // a 500 x 1000 preview of the left half: the uncropped frame is 1000 x 1000
        m.cropRendered(key, 500, 1000)
        assertEquals(1.0, m.cropFrameAspect!!, 1e-9)
        assertTrue(m.cropState().editable)
        // a render started before a crop change does not update the frame
        val stale = m.cropFrameKey()
        m.setCropMargin(Edge.RIGHT, 0.25f)
        m.cropRendered(stale, 100, 1000)
        assertEquals(1.0, m.cropFrameAspect!!, 1e-9)
        // rotating swaps the frame at once, and a render started before it is ignored
        val beforeRotate = m.cropFrameKey()
        val wide = model(TestXmp.flipItem(0), frame = 1.5).also { it.imageOrientation = 0 }
        assertEquals(EditOutcome.APPLIED, wide.transform(OrientationAction.ROTATE_CW))
        assertEquals(1 / 1.5, wide.cropFrameAspect!!, 1e-9)
        assertEquals(EditOutcome.APPLIED, m.transform(OrientationAction.ROTATE_CCW))
        m.cropRendered(beforeRotate, 100, 1000)
        assertEquals(1.0, m.cropFrameAspect!!, 1e-9)
    }

    @Test
    fun anEnabledLegacyClippingModuleGetsANote() {
        val clipping = TestXmp.Item("clipping", 0, "00".repeat(56), modversion = 5)
        assertEquals(listOf(DarkroomModel.NOTE_LEGACY_CLIPPING), model(clipping).cropPanel().notes)
        val off = TestXmp.Item("clipping", 0, "00".repeat(56), modversion = 5, enabled = false)
        assertTrue(model(off).cropPanel().notes.isEmpty())
        assertNotNull(model().openCropEditor())
    }
}
