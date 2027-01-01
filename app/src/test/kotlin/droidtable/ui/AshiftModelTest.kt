// SPDX-License-Identifier: GPL-3.0-or-later
package droidtable.ui

import droidtable.storage.EditOutcome
import droidtable.storage.EditSession
import droidtable.storage.ImageOrientation
import droidtable.storage.ModuleLayouts
import droidtable.storage.TestXmp
import droidtable.storage.openedOf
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
    fun theModuleIsOfferedWithDesktopsControls() {
        val panel = model().panel()
        assertEquals("Rotate and perspective", panel.title)
        assertTrue(panel.available)
        assertFalse(panel.on)
        assertEquals(
            listOf(
                "ashiftRotation", "ashiftCropmode", "ashiftLensshiftV", "ashiftLensshiftH", "ashiftShear", "ashiftMode",
                "ashiftFLength", "ashiftCropFactor", "ashiftAspect",
            ),
            panel.sliders.map { it.field.id },
        )
        // the lens model's "specific" sliders show only in specific mode, inside the manual perspective section
        assertEquals(
            listOf(true, true, true, true, true, true, false, false, false),
            panel.sliders.map { it.visible },
        )
        assertTrue(panel.sliders.drop(2).all { it.field.section == ModuleLayouts.ASHIFT_MANUAL_SECTION })
        assertNull(panel.structure)
    }

    @Test
    fun perspectiveSlidersRecropLikeRotation() {
        val m = shown()
        assertEquals(EditOutcome.APPLIED, m.set(ModuleLayouts.ASHIFT_LENSSHIFT_V.id, 0.3f))
        assertEquals(EditOutcome.APPLIED, m.set(ModuleLayouts.ASHIFT_SHEAR.id, 0.02f))
        assertEquals(EditOutcome.APPLIED, m.set(ModuleLayouts.ASHIFT_LENSSHIFT_H.id, -0.1f))
        assertEquals(EditOutcome.APPLIED, m.set(ModuleLayouts.ASHIFT_ROTATION.id, 2f))
        assertTrue(m.panel().on)
        val (w, h) = AshiftGeometry.fitFrame(input)
        val expected = AshiftGeometry.autoCrop(AshiftGeometry.Params(2f, 0.3f, -0.1f, 0.02f), 1, w, h)!!
        assertMargins(listOf(expected.cl, expected.cr, expected.ct, expected.cb), m.margins())
        // the hard ranges hold
        m.set(ModuleLayouts.ASHIFT_SHEAR.id, 3f)
        assertEquals(0.5f, m.session.value(ModuleLayouts.ASHIFT_SHEAR)!!, 0f)
    }

    @Test
    fun theSpecificLensModelShowsItsSlidersAndChangesTheGeometry() {
        val m = shown()
        m.set(ModuleLayouts.ASHIFT_LENSSHIFT_V.id, 0.4f)
        val generic = m.margins()
        assertEquals(EditOutcome.APPLIED, m.set(ModuleLayouts.ASHIFT_MODE.id, 1f))
        assertTrue(m.panel().sliders.all { it.visible })
        assertEquals(EditOutcome.APPLIED, m.set(ModuleLayouts.ASHIFT_F_LENGTH.id, 50f))
        assertEquals(EditOutcome.APPLIED, m.set(ModuleLayouts.ASHIFT_CROP_FACTOR.id, 1.5f))
        val p = m.ashiftParams()
        assertEquals(75f, p.fLengthKb, 1e-4f)
        assertEquals(100f, p.orthocorr, 0f)
        assertTrue(generic != m.margins())
    }

    @Test
    fun lensShiftLabelsFollowTheScreenDirection() {
        fun labels(m: DarkroomModel) = m.panel().sliders.filter {
            it.field == ModuleLayouts.ASHIFT_LENSSHIFT_V || it.field == ModuleLayouts.ASHIFT_LENSSHIFT_H
        }.map { it.label }
        assertEquals(listOf("Lens shift (vertical)", "Lens shift (horizontal)"), labels(shown()))
        assertEquals(listOf("Lens shift (horizontal)", "Lens shift (vertical)"), labels(shown(ImageOrientation.SWAP_XY)))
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
        // pure rotations always fit; this perspective does not at 45 degrees
        val (w, h) = AshiftGeometry.fitFrame(input)
        assertNull(AshiftGeometry.autoCrop(AshiftGeometry.Params(45f, -1f, 0.8f), ModuleLayouts.ASHIFT_CROP_LARGEST, w, h))
        val m = shown()
        assertEquals(EditOutcome.APPLIED, m.set(ModuleLayouts.ASHIFT_LENSSHIFT_V.id, -1f))
        assertEquals(EditOutcome.APPLIED, m.set(ModuleLayouts.ASHIFT_LENSSHIFT_H.id, 0.8f))
        assertNull(m.takeNotice())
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

    private val keystone = listOf(
        AshiftLine.drawn(300f, 100f, 250f, 600f, AshiftLine.VERTICAL_SELECTED),
        AshiftLine.drawn(700f, 100f, 750f, 600f, AshiftLine.VERTICAL_SELECTED),
        AshiftLine.drawn(300f, 100f, 700f, 110f, AshiftLine.HORIZONTAL_SELECTED),
        AshiftLine.drawn(250f, 600f, 750f, 590f, AshiftLine.HORIZONTAL_SELECTED),
    )

    @Test
    fun thePerspectiveEditorRendersAshiftsInput() {
        val m = shown()
        assertTrue(m.perspectiveEditorEdits().none { it.operation == "ashift" })
        m.set(ModuleLayouts.ASHIFT_ROTATION.id, 3.5f)
        m.set(ModuleLayouts.ASHIFT_LENSSHIFT_V.id, 0.2f)
        val edit = m.perspectiveEditorEdits().single { it.operation == "ashift" }
        val b = ByteBuffer.wrap(edit.params).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(listOf(0f, 0f, 0f, 0f), (0 until 4).map { b.getFloat(4 * it) })
        assertEquals(listOf(0f, 1f, 0f, 1f), listOf(b.getFloat(40), b.getFloat(44), b.getFloat(48), b.getFloat(52)))
        assertTrue(AshiftGeometry.isNeutral(m.perspectiveEditorKey().ashift!!))
        assertEquals(0.2f, m.session.value(ModuleLayouts.ASHIFT_LENSSHIFT_V)!!, 0f)
    }

    @Test
    fun theEditorGetsAshiftsInputSizeAndTheCurrentParams() {
        assertNull(model().openPerspectiveEditor(PerspectiveEditor.Method.QUAD, 1000, 667))
        val m = shown(ImageOrientation.SWAP_XY)
        m.set(ModuleLayouts.ASHIFT_ROTATION.id, 1.5f)
        val e = m.openPerspectiveEditor(PerspectiveEditor.Method.QUAD, 667, 1000)!!
        assertEquals(1000, e.inputWidth)
        assertEquals(667, e.inputHeight)
        assertTrue(e.isFlipped)
        assertEquals(1.5f, e.params.rotation, 0f)
        assertEquals(4, e.lines.size)
    }

    @Test
    fun acceptingTheEditorWritesTheFitAndRemembersTheStructure() {
        val m = shown()
        val e = m.openPerspectiveEditor(PerspectiveEditor.Method.LINES, 1000, 667)!!
        // nothing drawn, nothing fitted: no edit, no structure
        assertEquals(EditOutcome.APPLIED, m.acceptPerspectiveEditor(e))
        assertFalse(m.hasPendingEdits)
        assertNull(m.perspectiveStructure)
        val q = m.openPerspectiveEditor(PerspectiveEditor.Method.QUAD, 1000, 667)!!
        q.press(PerspectiveEditor.Point(0.2f, 0.2f), 1000f, 667f, 20f)
        q.drag(PerspectiveEditor.Point(0.25f, 0.2f), 1000f, 667f, 20f)
        q.release()
        val r = q.fit(AshiftFit.VERTICALLY) as AshiftFit.Result.Success
        assertEquals(EditOutcome.APPLIED, m.acceptPerspectiveEditor(q))
        assertTrue(m.panel().on)
        assertEquals(r.lensShiftV, m.session.value(ModuleLayouts.ASHIFT_LENSSHIFT_V)!!, 0f)
        assertEquals(r.rotation, m.session.value(ModuleLayouts.ASHIFT_ROTATION)!!, 0f)
        val (w, h) = AshiftGeometry.fitFrame(input)
        val expected = AshiftGeometry.autoCrop(m.ashiftParams(), 1, w, h)!!
        assertMargins(listOf(expected.cl, expected.cr, expected.ct, expected.cb), m.margins())
        assertEquals(PerspectiveEditor.Method.QUAD, m.panel().structure)
        // the next editor session starts from the remembered rectangle
        assertEquals(q.lines, m.openPerspectiveEditor(PerspectiveEditor.Method.QUAD, 1000, 667)!!.lines)
        // a reset drops it, like desktop's gui_reset
        m.resetModule(DarkroomModel.ASHIFT)
        assertNull(m.panel().structure)
    }

    @Test
    fun theCardsFitButtonsUseTheRememberedStructure() {
        val m = shown()
        assertEquals(EditOutcome.OUT_OF_RANGE, m.fitPerspective(AshiftFit.VERTICALLY))
        val e = m.openPerspectiveEditor(PerspectiveEditor.Method.LINES, 1000, 667)!!
        e.setDetected(keystone)
        m.acceptPerspectiveEditor(e)
        assertFalse(m.hasPendingEdits)
        assertEquals(PerspectiveEditor.Method.AUTO, m.panel().structure)
        // the same golden values as desktop's fit (AshiftFitTest), on a 1000 x 667 input
        assertEquals(EditOutcome.APPLIED, m.fitPerspective(AshiftFit.BOTH))
        assertNull(m.takeNotice())
        assertEquals(0.24845767f, m.session.value(ModuleLayouts.ASHIFT_ROTATION)!!, 2e-4f)
        assertEquals(0.30078581f, m.session.value(ModuleLayouts.ASHIFT_LENSSHIFT_V)!!, 2e-4f)
        assertEquals(-0.0908471942f, m.session.value(ModuleLayouts.ASHIFT_LENSSHIFT_H)!!, 2e-4f)
        assertTrue(m.panel().on)
    }

    @Test
    fun editedLinesAreSavedInTheParamsAndReadBackForTheirMethod() {
        val m = shown()
        assertNull(m.savedPerspectivePoints(PerspectiveEditor.Method.LINES))
        val e = m.openPerspectiveEditor(PerspectiveEditor.Method.LINES, 1000, 667)!!
        e.press(PerspectiveEditor.Point(0.2f, 0.2f), 1000f, 667f, 20f)
        e.drag(PerspectiveEditor.Point(0.25f, 0.8f), 1000f, 667f, 20f)
        e.release()
        assertTrue(e.structureEdited)
        // the engine's stored-reference points (dd_host_ashift_points) join the edit and switch the module on, even
        // without a fit (desktop saves on every line change)
        val stored = floatArrayOf(410f, 270f, 515f, 1080f)
        assertEquals(EditOutcome.APPLIED, m.acceptPerspectiveEditor(e, stored))
        assertTrue(m.panel().on)
        assertEquals(stored.toList(), m.savedPerspectivePoints(PerspectiveEditor.Method.LINES)!!.toList())
        assertNull(m.savedPerspectivePoints(PerspectiveEditor.Method.QUAD))
        // no map from the engine: the accept still works and nothing is saved
        val q = m.openPerspectiveEditor(PerspectiveEditor.Method.QUAD, 1000, 667)!!
        assertEquals(EditOutcome.APPLIED, m.acceptPerspectiveEditor(q, null))
        assertNull(m.savedPerspectivePoints(PerspectiveEditor.Method.QUAD))
    }

    @Test
    fun aFitWithoutEnoughLinesChangesNothingAndSaysWhy() {
        val m = shown()
        val e = m.openPerspectiveEditor(PerspectiveEditor.Method.LINES, 1000, 667)!!
        e.setDetected(keystone.take(3))
        m.acceptPerspectiveEditor(e)
        assertEquals(EditOutcome.APPLIED, m.fitPerspective(AshiftFit.HORIZONTALLY))
        assertEquals(DarkroomModel.NOTE_FIT_NOT_ENOUGH_LINES, m.takeNotice())
        assertFalse(m.hasPendingEdits)
    }
}