// SPDX-License-Identifier: GPL-3.0-or-later
package droidtable.ui

import droidtable.storage.EditOutcome
import droidtable.storage.EditSession
import droidtable.storage.ImageOptions
import droidtable.storage.ModuleLayouts
import droidtable.storage.TestXmp
import droidtable.storage.openedOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The cards of the always-on RAW modules: raw black/white point, demosaic, input and output color profile. */
class RawModulePanelsTest {
    private fun model(items: List<TestXmp.Item> = TestXmp.rawModuleItems()) =
        DarkroomModel(EditSession(openedOf(TestXmp.build(items = listOf(TestXmp.exposureItem(0.5f)) + items))))

    private fun DarkroomModel.panel(id: String) = panels().first { it.id == id }
    private fun ModulePanel.shown() = sliders.filter { it.visible }.map { it.field.id }

    @Test
    fun theCardsAreAlwaysOnSingleInstanceModules() {
        val m = model()
        for (id in listOf(DarkroomModel.RAWPREPARE, DarkroomModel.DEMOSAIC, DarkroomModel.COLORIN, DarkroomModel.COLOROUT)) {
            val p = m.panel(id)
            assertTrue(id, p.available)
            assertTrue(id, p.on)
            assertFalse(id, p.switchable)
            assertEquals(EditOutcome.OUT_OF_RANGE, m.setModuleOn(id, false))
            assertEquals(EditOutcome.NO_SUCH_INSTANCE, m.addModuleInstance(id))
            assertEquals(EditOutcome.NO_SUCH_INSTANCE, m.renameInstance(id, "x"))
        }
        assertTrue(m.panel("exposure").switchable)
        assertEquals("Raw black/white point", m.panel(DarkroomModel.RAWPREPARE).title)
    }

    @Test
    fun theCardsFollowTheEnginesImageOptions() {
        val m = model()
        assertEquals(listOf("rpBlack0", "rpBlack1", "rpBlack2", "rpBlack3", "rpWhite"), m.panel(DarkroomModel.RAWPREPARE).shown())
        assertEquals(listOf("dmMethod", "dmColorSmoothing", "dmGreenEq", "dmCaptureSharpen"), m.panel(DarkroomModel.DEMOSAIC).shown())
        m.imageOptions = ImageOptions(true, true, ImageOptions.Sensor.XTRANS, true, false, true, setOf(11, 12), false)
        assertEquals(listOf("rpBlack0", "rpWhite", "rpFlatField"), m.panel(DarkroomModel.RAWPREPARE).shown())
        val demosaic = m.panel(DarkroomModel.DEMOSAIC)
        assertEquals(listOf("dmMethod", "dmColorSmoothing", "dmCaptureSharpen"), demosaic.shown())
        assertTrue(ModuleLayouts.DM_RCD in demosaic.sliders.first { it.field == ModuleLayouts.DM_METHOD }.hiddenChoices)
        assertEquals(setOf(9, 10, 13, 14), m.panel(DarkroomModel.COLORIN).sliders.first { it.field == ModuleLayouts.CI_PROFILE }.hiddenChoices)
        // a method the sensor does not offer cannot be picked, nor desktop's re-flagging monochrome passthrough
        assertEquals(EditOutcome.OUT_OF_RANGE, m.set("dmMethod", ModuleLayouts.DM_PPG.toFloat()))
        assertEquals(EditOutcome.OUT_OF_RANGE, m.set("dmMethod", ModuleLayouts.DM_PASSTHR_MONOX.toFloat()))
        assertEquals(EditOutcome.APPLIED, m.set("dmMethod", 1026f))
        // a non-raw image: only the notes of desktop's "non_raw" pages
        m.imageOptions = m.imageOptions!!.copy(raw = false, demosaic = false)
        assertEquals(emptyList<String>(), m.panel(DarkroomModel.RAWPREPARE).shown())
        assertEquals(listOf(DarkroomModel.NOTE_DEMOSAIC_NOT_RAW), m.panel(DarkroomModel.DEMOSAIC).notes)
    }

    @Test
    fun aMonochromesFirstBlackLevelSetsAllFour() {
        val m = model()
        m.imageOptions = ImageOptions(true, true, ImageOptions.Sensor.BAYER, true, false, false, setOf(11), false)
        assertEquals(EditOutcome.APPLIED, m.set("rpBlack0", 600f))
        assertEquals(listOf(600f, 600f, 600f, 600f), ModuleLayouts.RP_BLACK.map { m.session.value(it) })
        assertEquals(1, m.session.edits.size)
    }

    @Test
    fun pickingAProfileClearsItsFileNameInOneEdit() {
        // desktop's sidecar with an ICC file as input profile
        val params = java.nio.ByteBuffer.allocate(1044).order(java.nio.ByteOrder.LITTLE_ENDIAN).putInt(0, 0).putInt(528, 4).array()
        "MyCamera.icc".toByteArray().copyInto(params, 4)
        val colorin = TestXmp.Item("colorin", 0, params.joinToString("") { "%02x".format(it) }, modversion = 7)
        val m = model(TestXmp.rawModuleItems().filter { it.operation != "colorin" } + colorin)
        assertTrue(m.panel(DarkroomModel.COLORIN).notes.single().contains("MyCamera.icc"))
        // before the engine reported the image's profiles, only the chosen one is offered
        assertEquals(EditOutcome.OUT_OF_RANGE, m.set("ciProfile", 11f))
        m.imageOptions = ImageOptions(true, true, ImageOptions.Sensor.BAYER, false, false, false, setOf(11), false)
        assertEquals(EditOutcome.APPLIED, m.set("ciProfile", 11f))
        assertEquals("", m.session.stringValue(ModuleLayouts.CI_FILENAME))
        assertEquals(11f, m.session.value(ModuleLayouts.CI_PROFILE))
        assertEquals(4f, m.session.value(ModuleLayouts.CI_WORK))
        assertEquals(emptyList<String>(), m.panel(DarkroomModel.COLORIN).notes)
        assertEquals(1, m.session.edits.size)
        // the export profile; XYZ and Lab only with darktable's allow_lab_output
        assertEquals(EditOutcome.APPLIED, m.set("coProfile", 21f))
        assertEquals(21f, m.session.value(ModuleLayouts.CO_PROFILE))
        assertEquals(EditOutcome.OUT_OF_RANGE, m.set("coProfile", 6f))
        assertEquals(listOf(DarkroomModel.NOTE_COLOROUT), m.panel(DarkroomModel.COLOROUT).notes)
    }

    @Test
    fun theCaptureRadiusZeroIsExplained() {
        val m = model()
        assertEquals(EditOutcome.APPLIED, m.set("dmCaptureSharpen", 1f))
        assertEquals(listOf(DarkroomModel.NOTE_CAPTURE_RADIUS_AUTO), m.panel(DarkroomModel.DEMOSAIC).notes)
        assertEquals(EditOutcome.APPLIED, m.set("dmCsRadius", 0.8f))
        assertEquals(emptyList<String>(), m.panel(DarkroomModel.DEMOSAIC).notes)
    }
}
