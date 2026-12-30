// SPDX-License-Identifier: GPL-3.0-or-later
package droidtable.ui

import droidtable.storage.EditOutcome
import droidtable.storage.EditSession
import droidtable.storage.OpenedSidecar
import droidtable.storage.SidecarModules
import droidtable.storage.TestXmp
import droidtable.storage.openedOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HistoryPanelTest {
    private val items = listOf(TestXmp.exposureItem(0.5f), TestXmp.localContrastItem(0.5f))
    private fun model(itemList: List<TestXmp.Item> = items, historyEnd: Int = itemList.size) =
        DarkroomModel(EditSession(openedOf(TestXmp.build(items = itemList, historyEnd = historyEnd))))

    @Test
    fun theSavedStepsAreReadFromTheSidecar() {
        val steps = model().historySteps()
        assertEquals(listOf("Exposure", "Local contrast"), steps.map { it.label })
        assertEquals(listOf("exposure", "bilat"), steps.map { it.operation })
        assertEquals(listOf(true, true), steps.map { it.saved })
        assertEquals(listOf(false, true), steps.map { it.current }) // the last saved step is the opened state
    }

    @Test
    fun aSwitchedOffOrNamedSavedStepIsMarkedInItsLabel() {
        val m = model(
            listOf(
                TestXmp.exposureItem(0.5f),
                TestXmp.Item("bilat", 0, TestXmp.floatBlob(20, 12, 0.5f), modversion = 3, enabled = false),
                TestXmp.Item("exposure", 1, TestXmp.floatBlob(28, 8, 1f), name = "second", modversion = 7),
            ),
        )
        assertEquals(listOf("Exposure", "Local contrast (off)", "Exposure second"), m.historySteps().map { it.label })
    }

    @Test
    fun anEmptyHistoryShowsTheBaseStep() {
        val withDisk = model(listOf(TestXmp.exposureItem(0.5f)), historyEnd = 0)
        assertEquals(listOf("As opened"), withDisk.historySteps().map { it.label })
        assertTrue(withDisk.historySteps().single().current)
        val noSidecar = DarkroomModel(
            EditSession(OpenedSidecar(TestXmp.build(items = listOf(TestXmp.exposureItem(0.5f)), historyEnd = 0), null, "hash")),
        )
        assertEquals("Default (no XMP yet)", noSidecar.historySteps().single().label)
    }

    @Test
    fun pendingEditsAreStepsAfterTheSavedOnes() {
        val m = model()
        assertEquals(EditOutcome.APPLIED, m.set("sharpenAmount", 1.2f))
        val steps = m.historySteps()
        assertEquals(listOf("Exposure", "Local contrast", "Sharpen"), steps.map { it.label })
        assertEquals(listOf(true, true, false), steps.map { it.saved })
        assertEquals(listOf(false, false, true), steps.map { it.current })
    }

    @Test
    fun selectingAnOlderSavedStepMarksItCurrentButRemovesNothingYet() {
        val m = model()
        m.set("sharpenAmount", 1.2f) // pending edit on top
        assertTrue(m.selectHistoryStep(0)) // the first saved step
        // all rows stay: the revoked steps are only removed by the next edit
        val steps = m.historySteps()
        assertEquals(listOf("Exposure", "Local contrast", "Sharpen"), steps.map { it.label })
        assertEquals(listOf(true, false, false), steps.map { it.current })
        assertTrue(m.session.rewound)
        assertTrue(m.hasChanges)
        // the sidecar still has its full history; the effective baseline is truncated
        assertEquals(2, SidecarModules.history(m.session.opened.bytes).end)
        assertEquals(1, SidecarModules.history(m.session.baseline.bytes).end)
        // the pending sharpen edit is undone for now
        val panels = m.panels()
        assertEquals(listOf(false, false, false, false, false, false, false, false, false, false, false, false, false, false, false, false, false, false, false, false, false, false, false, false, false, false, false, false, false, false, false, false, false, false, false, false, false, false, false, false, false, false), panels.map { it.edited })
        // out of range changes nothing
        assertFalse(m.selectHistoryStep(5))
        assertFalse(m.selectHistoryStep(-1))
        assertTrue(m.session.rewound)
    }

    @Test
    fun jumpingBackToTheLatestStepRestoresThePendingEdits() {
        val m = model()
        m.set("sharpenAmount", 1.2f)
        assertTrue(m.selectHistoryStep(0))
        assertTrue(m.selectHistoryStep(2)) // the pending sharpen step again
        assertFalse(m.session.rewound)
        assertEquals(listOf(false, false, true), m.historySteps().map { it.current })
        assertTrue(m.panels()[9].edited)
        assertEquals(1.2f, m.panels()[9].sliders[1].value, 0f)
    }

    @Test
    fun theNextEditAfterAJumpRemovesTheRevokedSteps() {
        val m = model()
        m.set("sharpenAmount", 1.2f)
        assertTrue(m.selectHistoryStep(0))
        assertEquals(EditOutcome.APPLIED, m.set("exposure", 1f))
        // the saved step after the cursor and the undone pending step are gone; the new edit is a pending row
        assertEquals(listOf("Exposure", "Exposure"), m.historySteps().map { it.label })
        assertEquals(listOf(true, false), m.historySteps().map { it.saved })
        assertEquals(listOf(false, true), m.historySteps().map { it.current })
        assertEquals(1, SidecarModules.history(m.session.opened.bytes).end)
        assertFalse(m.session.rewound)
        assertTrue(m.hasChanges)
    }

    @Test
    fun selectingTheLastSavedStepCancelsARewindWithoutRemovingAnything() {
        val m = model()
        m.set("sharpenAmount", 1.2f)
        assertTrue(m.selectHistoryStep(0))
        assertTrue(m.selectHistoryStep(1)) // the last saved step
        assertFalse(m.session.rewound)
        assertFalse(m.hasChanges)
        assertEquals(2, SidecarModules.history(m.session.opened.bytes).end)
        assertEquals(listOf(false, true, false), m.historySteps().map { it.current })
        // the pending step is still there for jumping back
        assertTrue(m.selectHistoryStep(2))
        assertTrue(m.panels()[9].edited)
    }

    // exposure p0, bilat p0, exposure p1 twice (the second wins): compressible
    private val dupItems = listOf(
        TestXmp.exposureItem(0.5f),
        TestXmp.localContrastItem(0.5f),
        TestXmp.Item("exposure", 1, TestXmp.floatBlob(28, 8, 1f), name = "second", modversion = 7),
        TestXmp.Item("exposure", 1, TestXmp.floatBlob(28, 8, 2f), name = "second", modversion = 7),
    )

    @Test
    fun theCompressButtonCollapsesTheSavedStackUntilSaved() {
        val m = model(dupItems)
        assertTrue(m.canCompress)
        assertTrue(m.compressHistory())
        assertTrue(m.session.isCompressed)
        assertTrue(m.hasChanges)
        // the panel shows the compressed stack: one row per module instance
        val steps = m.historySteps()
        assertEquals(listOf("Exposure", "Local contrast", "Exposure second"), steps.map { it.label })
        assertEquals(listOf(true, true, true), steps.map { it.saved })
        assertEquals(listOf(false, false, true), steps.map { it.current })
        // the opened sidecar is untouched until saved
        assertEquals(4, SidecarModules.history(m.session.opened.bytes).end)
        // saved rows are not selectable while the compression is pending
        assertFalse(m.selectHistoryStep(0))
        assertTrue(m.session.isCompressed)
        // a pending edit still appears after the compressed saved rows and materializes the compression
        assertEquals(EditOutcome.APPLIED, m.set("sharpenAmount", 1.2f))
        assertFalse(m.session.isCompressed)
        assertEquals(listOf("Exposure", "Local contrast", "Exposure second", "Sharpen"), m.historySteps().map { it.label })
        assertEquals(3, SidecarModules.history(m.session.opened.bytes).end)
    }

    @Test
    fun aPendingCompressionCanBeCancelledWithTheSameButton() {
        val m = model(dupItems)
        assertTrue(m.compressHistory())
        assertTrue(m.session.isCompressed)
        assertTrue(m.compressHistory()) // toggles back
        assertFalse(m.session.isCompressed)
        assertFalse(m.hasChanges)
        assertEquals(4, m.historySteps().size)
        assertTrue(m.canCompress) // still something to compress
        assertEquals(4, SidecarModules.history(m.session.baseline.bytes).end)
    }

    @Test
    fun theCompressButtonIsOffWhenThereIsNothingToCompressOrWhileRewound() {
        val m = model()
        assertFalse(m.canCompress)
        assertFalse(m.compressHistory())
        val d = model(dupItems)
        d.set("sharpenAmount", 1.2f)
        assertTrue(d.selectHistoryStep(0)) // rewound
        assertFalse(d.canCompress)
        assertFalse(d.compressHistory())
        assertFalse(d.session.isCompressed)
    }

    @Test
    fun selectingAPendingStepUndoesTheLaterEditsAndMarksItCurrent() {
        val m = model()
        m.set("exposure", 1f)
        m.set("sharpenAmount", 1.2f)
        assertTrue(m.selectHistoryStep(2)) // the pending exposure step (rows: 2 saved + 2 pending)
        val steps = m.historySteps()
        assertEquals(listOf(false, false, true, false), steps.map { it.current })
        val panels = m.panels()
        assertEquals(listOf(false, false, true, false, false, false, false, false, false, false, false, false, false, false, false, false, false, false, false, false, false, false, false, false, false, false, false, false, false, false, false, false, false, false, false, false, false, false, false, false, false, false), panels.map { it.edited })
        assertEquals(1f, panels[2].sliders[0].value, 0f)
        assertEquals(0.5f, panels[9].sliders[1].value, 0f) // sharpen back to default
        // and forward again redoes it
        assertTrue(m.selectHistoryStep(3))
        assertEquals(listOf(false, false, false, true), m.historySteps().map { it.current })
        assertTrue(m.panels()[9].edited)
    }
}
