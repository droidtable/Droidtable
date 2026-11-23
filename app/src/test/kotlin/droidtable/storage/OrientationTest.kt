// SPDX-License-Identifier: GPL-3.0-or-later
package droidtable.storage

import droidtable.engine.EngineProtocol
import droidtable.ui.DarkroomModel
import droidtable.storage.OrientationAction
import org.junit.Assert.*
import org.junit.Test

class OrientationTest {
    private fun model(vararg items: TestXmp.Item) =
        DarkroomModel(EditSession(openedOf(TestXmp.build(items = listOf(TestXmp.exposureItem(0f)) + items))))
    private fun panel(m: DarkroomModel) = m.panels().first { it.id == DarkroomModel.ORIENTATION }

    @Test
    fun theLayoutMatchesDarktablesFlipStructAndOrientationFlags() {
        val f = ModuleLayouts.ORIENTATION
        assertEquals(listOf("flip", 2, 4, 0), listOf(f.operation, f.modversion, f.size, f.offset))
        assertEquals(listOf(-1, 0, 1, 2, 3, 4, 5, 6, 7), (0 until f.choices!!.size).map { f.choiceValue(it) })
        assertTrue(f.iconChoices)
        assertTrue("flip" in EngineProtocol.EDITABLE_OPERATIONS)
        assertNull(ModuleLayouts.defaultParams("flip"))
        val minusOne = ModuleLayouts.write(f, ByteArray(4), -1f)
        assertArrayEquals(byteArrayOf(-1, -1, -1, -1), minusOne)
        assertEquals(-1f, ModuleLayouts.read(f, minusOne), 0f)
        assertEquals(5f, ModuleLayouts.read(f, ModuleLayouts.write(f, ByteArray(4), 5f)), 0f)
        assertEquals(6, f.coerceChoice(6.4f))
        assertEquals(-1, f.coerceChoice(-9f))
    }

    @Test
    fun theButtonsApplyTheirActionToTheCurrentStateAndAutoResolvesFromThePhoto() {
        val m = model(TestXmp.flipItem())
        m.imageOrientation = 6 // a portrait photo (EXIF 8)
        assertEquals(-1f, panel(m).sliders.single().value, 0f)
        assertTrue(panel(m).canTransform)
        assertFalse(m.hasPendingEdits)
        assertEquals(EditOutcome.APPLIED, m.transform(OrientationAction.ROTATE_CW))
        assertEquals(0f, panel(m).sliders.single().value, 0f) // auto (6) rotated clockwise is upright-unrotated
        assertEquals(EditOutcome.APPLIED, m.transform(OrientationAction.ROTATE_CW))
        assertEquals(5f, panel(m).sliders.single().value, 0f)
        // two rotations then a flip act on the rotated state, as on the desktop
        assertEquals(EditOutcome.APPLIED, m.transform(OrientationAction.ROTATE_CW))
        assertEquals(3f, panel(m).sliders.single().value, 0f)
        assertEquals(EditOutcome.APPLIED, m.transform(OrientationAction.FLIP_HORIZONTALLY))
        assertEquals(1f, panel(m).sliders.single().value, 0f)
        assertEquals("Flip vertically", ModuleLayouts.ORIENTATION.choices!![2])
        assertEquals(1f, ModuleLayouts.read(ModuleLayouts.ORIENTATION, m.session.edits.single().params), 0f)
        assertTrue(panel(m).edited)
        assertEquals(EditOutcome.APPLIED, m.autoOrientation())
        assertEquals(-1f, panel(m).sliders.single().value, 0f)
        assertFalse(m.hasPendingEdits) // back at the opened value
        m.transform(OrientationAction.ROTATE_CCW)
        m.resetModule(DarkroomModel.ORIENTATION)
        assertEquals(-1f, panel(m).sliders.single().value, 0f)
    }

    @Test
    fun anUnknownPhotoOrientationBlocksTransformsOnlyWhileAutoIsSet() {
        val m = model(TestXmp.flipItem())
        assertNull(m.imageOrientation)
        assertFalse(panel(m).canTransform)
        assertTrue(panel(m).notes.single().contains("could not be read"))
        assertEquals(EditOutcome.OUT_OF_RANGE, m.transform(OrientationAction.ROTATE_CW))
        assertFalse(m.hasPendingEdits)
        val explicit = model(TestXmp.flipItem(orientation = 2))
        assertTrue(panel(explicit).canTransform)
        assertTrue(panel(explicit).notes.isEmpty())
        assertEquals(EditOutcome.APPLIED, explicit.transform(OrientationAction.FLIP_HORIZONTALLY))
        assertEquals(0f, panel(explicit).sliders.single().value, 0f)
        assertEquals(EditOutcome.APPLIED, explicit.autoOrientation())
    }

    @Test
    fun aPhotoWithoutAnExifOrientationTagResolvesAutoToNoRotationLikeTheEngine() {
        // darktable leaves img->orientation at ORIENTATION_NONE when no EXIF tag is found (exif.cc), so a
        // non-RAW image without a readable tag — a messenger-stripped JPEG — is "no rotation" for the engine;
        // only a RAW container the reader cannot parse keeps the orientation unknown
        assertEquals(0, ImageOrientation.fromExifTag(null, raw = false))
        assertEquals(6, ImageOrientation.fromExifTag(8, raw = false))
        assertEquals(0, ImageOrientation.fromExifTag(1, raw = true))
        assertNull(ImageOrientation.fromExifTag(null, raw = true))
        // with that resolution, Auto transforms work immediately and the rotate-and-perspective module
        // unlocks as soon as the first preview is shown (its input aspect is learned from the render)
        val m = model(TestXmp.flipItem())
        m.imageOrientation = ImageOrientation.fromExifTag(null, raw = false)
        assertTrue(panel(m).canTransform)
        assertTrue(panel(m).notes.isEmpty())
        assertEquals(EditOutcome.APPLIED, m.transform(OrientationAction.ROTATE_CW))
        assertEquals(ImageOrientation.apply(OrientationAction.ROTATE_CW, 0).toFloat(), panel(m).sliders.single().value, 0f)
        assertNull(m.openRotateEditor()) // no preview yet: the input aspect is unknown
        m.cropRendered(m.cropFrameKey(), 1024, 768)
        assertNotNull(m.openRotateEditor())
    }

    @Test
    fun anExistingOrientationOtherThanThePresetsIsShownAndTransforms() {
        val m = model(TestXmp.flipItem(orientation = 7))
        assertEquals(7f, panel(m).sliders.single().value, 0f)
        assertEquals("Transverse", ModuleLayouts.ORIENTATION.choices!![8])
        assertEquals(EditOutcome.APPLIED, m.transform(OrientationAction.ROTATE_CW))
        assertEquals(ImageOrientation.apply(OrientationAction.ROTATE_CW, 7).toFloat(), panel(m).sliders.single().value, 0f)
    }

    @Test
    fun withoutAFlipItemTheModuleIsNotAvailableAndRefusesEdits() {
        val m = model()
        m.imageOrientation = 0
        assertFalse(panel(m).available)
        assertEquals(EditOutcome.NO_SUCH_INSTANCE, m.transform(OrientationAction.ROTATE_CW))
        assertEquals(EditOutcome.NO_SUCH_INSTANCE, m.set("orientation", 5f))
        val other = DarkroomModel(EditSession(openedOf(TestXmp.build(items = listOf(
            TestXmp.exposureItem(0f), TestXmp.Item("flip", 0, "ffffffff", modversion = 1),
        )))))
        assertFalse(panel(other).available)
    }

    @Test
    fun switchingTheModuleOffIsAnEditAndTheValidatorAcceptsTheAppendedItem() {
        val flip = TestXmp.flipItem()
        val opened = TestXmp.build(items = listOf(TestXmp.exposureItem(0f), flip))
        val m = model(flip)
        m.set("orientation", 6f)
        val edit = m.session.edits.single()
        val candidate = TestXmp.build(
            items = listOf(TestXmp.exposureItem(0f), flip, TestXmp.Item(
                "flip", 0, edit.params.joinToString("") { "%02x".format(it) }, modversion = 2,
            )),
            currentHash = TestXmp.HASH_B,
        )
        assertEquals(SidecarValidation.Accepted, SidecarValidator.validate(opened, candidate, m.session.edits))
        assertEquals(EditOutcome.APPLIED, m.setModuleOn(DarkroomModel.ORIENTATION, false))
        assertFalse(panel(m).on)
    }
}
