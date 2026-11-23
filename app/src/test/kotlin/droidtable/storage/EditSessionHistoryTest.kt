// SPDX-License-Identifier: GPL-3.0-or-later
package droidtable.storage

import droidtable.storage.TestXmp.HASH_B
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EditSessionHistoryTest {
    private val baseline = listOf(TestXmp.exposureItem(0f), TestXmp.localContrastItem(0.5f))
    private fun session() = EditSession(openedOf(TestXmp.build(items = baseline)))

    @Test
    fun historyStartsEmptyAtTheOpenedState() {
        val s = session()
        assertTrue(s.history.isEmpty())
        assertEquals(0, s.historyIndex)
        assertTrue(s.selectHistoryStep(0))
        assertFalse(s.selectHistoryStep(1))
        assertFalse(s.selectHistoryStep(-1))
        assertTrue(s.history.isEmpty())
    }

    @Test
    fun stepsAppearInTheOrderTheModulesWereFirstChanged() {
        val s = session()
        s.adjustLocalContrastDetail(0.2f)
        s.adjustExposure(0.5f)
        assertEquals(listOf("bilat", "exposure"), s.history.map { it.operation })
        assertEquals(2, s.historyIndex)
        // moving a pending slider again stays one step
        s.adjustExposure(0.25f)
        assertEquals(2, s.history.size)
        assertEquals(0.75f, s.exposure()!!, 0f)
    }

    @Test
    fun selectingAnOlderStepUndoesTheLaterEdits() {
        val s = session()
        s.adjustExposure(0.5f)
        s.adjustLocalContrastDetail(0.2f)
        assertTrue(s.selectHistoryStep(1))
        assertEquals(listOf("exposure"), s.edits.map { it.operation })
        assertEquals(1, s.historyIndex)
        assertEquals(0.5f, s.exposure()!!, 0f)
        assertEquals(0.5f, s.localContrastDetail()!!, 0f) // back to the opened value
        assertTrue(s.selectHistoryStep(0))
        assertTrue(s.edits.isEmpty())
        assertEquals(0f, s.exposure()!!, 0f)
        assertEquals(0, s.historyIndex)
    }

    @Test
    fun selectingALaterStepRestoresTheUndoneEditsExactly() {
        val s = session()
        s.adjustExposure(0.5f)
        s.adjustLocalContrastDetail(0.2f)
        val before = s.edits
        assertTrue(s.selectHistoryStep(0))
        assertTrue(s.edits.isEmpty())
        assertTrue(s.selectHistoryStep(2))
        assertEquals(2, s.edits.size)
        assertEquals(before.map { it.operation }, s.edits.map { it.operation })
        before.zip(s.edits).forEach { (a, b) -> assertArrayEquals(a.params, b.params); assertEquals(a.enabled, b.enabled) }
        assertEquals(0.7f, s.localContrastDetail()!!, 1e-6f)
    }

    @Test
    fun aNewEditAfterAnUndoDropsTheUndoneSteps() {
        val s = session()
        s.adjustExposure(0.5f)
        s.adjustLocalContrastDetail(0.2f)
        assertTrue(s.selectHistoryStep(1))
        // a fresh edit of the undone module starts a new branch
        assertEquals(EditOutcome.APPLIED, s.adjustLocalContrastDetail(0.1f))
        assertEquals(listOf("exposure", "bilat"), s.history.map { it.operation })
        assertEquals(2, s.historyIndex)
        assertEquals(0.6f, s.localContrastDetail()!!, 1e-6f)
        assertFalse(s.selectHistoryStep(3))
    }

    @Test
    fun changingAPendingModuleAfterAnUndoAlsoDropsTheUndoneSteps() {
        val s = session()
        s.adjustExposure(0.5f)
        s.adjustLocalContrastDetail(0.2f)
        assertTrue(s.selectHistoryStep(1))
        assertEquals(EditOutcome.APPLIED, s.adjustExposure(0.1f))
        assertEquals(1, s.history.size)
        assertEquals(0.6f, s.exposure()!!, 0f)
    }

    @Test
    fun aChangeThatKeepsTheEditListKeepsTheUndoneSteps() {
        val s = session()
        s.adjustExposure(0.5f)
        s.adjustLocalContrastDetail(0.2f)
        assertTrue(s.selectHistoryStep(1))
        // setting the already pending value again is APPLIED but no new step: redo stays possible
        assertEquals(EditOutcome.APPLIED, s.set(ModuleLayouts.EXPOSURE, 0.5f))
        assertEquals(2, s.history.size)
        assertEquals(1, s.historyIndex)
        assertTrue(s.selectHistoryStep(2))
        assertEquals(0.7f, s.localContrastDetail()!!, 1e-6f)
    }

    @Test
    fun moduleSwitchesAreHistoryStepsToo() {
        val s = session()
        assertEquals(EditOutcome.APPLIED, s.setEnabled("exposure", false))
        assertEquals(1, s.history.size)
        assertFalse(s.history.single().enabled)
        assertEquals(1, s.historyIndex)
        assertTrue(s.selectHistoryStep(0))
        assertTrue(s.edits.isEmpty())
        assertEquals(true, s.enabled("exposure"))
        assertTrue(s.selectHistoryStep(1))
        assertEquals(false, s.enabled("exposure"))
        assertEquals(1, s.edits.size)
    }

    @Test
    fun resetKeepsTheStepsForRedo() {
        val s = session()
        s.adjustExposure(0.5f)
        s.adjustLocalContrastDetail(0.2f)
        s.reset()
        assertTrue(s.edits.isEmpty())
        assertEquals(2, s.history.size)
        assertEquals(0, s.historyIndex)
        assertTrue(s.selectHistoryStep(2))
        assertEquals(listOf("exposure", "bilat"), s.edits.map { it.operation })
    }

    @Test
    fun discardRemovesTheStepFromPendingAndUndone() {
        val s = session()
        s.adjustExposure(0.5f)
        s.adjustLocalContrastDetail(0.2f)
        assertTrue(s.selectHistoryStep(1)) // bilat undone
        s.discard("bilat")
        assertEquals(listOf("exposure"), s.history.map { it.operation })
        assertTrue(s.selectHistoryStep(0))
        s.discard("exposure")
        assertTrue(s.history.isEmpty())
        assertEquals(0, s.historyIndex)
    }

    @Test
    fun selectingAnOlderSavedStepOnlyMovesTheCursor() {
        val s = session()
        s.adjustExposure(0.5f)
        s.adjustLocalContrastDetail(0.2f)
        assertTrue(s.selectSavedStep(1))
        // nothing is removed yet: the opened sidecar keeps its full history, the pending steps stay known
        assertEquals(2, SidecarModules.history(s.opened.bytes).end)
        assertEquals(listOf("exposure", "bilat"), s.history.map { it.operation })
        assertTrue(s.rewound)
        assertEquals(1, s.activeSavedEnd)
        // but the effective baseline is truncated
        assertEquals(1, SidecarModules.history(s.baseline.bytes).end)
        assertTrue(s.edits.isEmpty())
        assertEquals(0f, s.exposure()!!, 0f) // the exposure item (num 0) is active
        // bilat (num 1) is beyond the cursor: it reads as the module default now, not the opened 0.5
        assertEquals(0.25f, s.value(ModuleLayouts.LOCAL_CONTRAST_DETAIL)!!, 0f)
        assertEquals(false, s.enabled("bilat"))
        // the on-disk identity is kept for the conflict check
        assertEquals(1L, s.baseline.stat!!.lastModified)
        assertEquals("hash", s.baseline.sha256)
    }

    @Test
    fun jumpingBetweenStepsKeepsEverythingUntilTheNextEdit() {
        val s = session()
        s.adjustExposure(0.5f)
        s.adjustLocalContrastDetail(0.2f)
        assertTrue(s.selectSavedStep(1))
        assertTrue(s.rewound)
        // jump back to the latest step: full sidecar, both pending edits again
        assertTrue(s.selectPendingStep(2))
        assertFalse(s.rewound)
        assertEquals(2, s.activeSavedEnd)
        assertEquals(listOf("exposure", "bilat"), s.edits.map { it.operation })
        assertEquals(0.5f, s.exposure()!!, 0f)
        assertEquals(0.7f, s.localContrastDetail()!!, 1e-6f)
        // and back to the older saved step once more
        assertTrue(s.selectSavedStep(1))
        assertTrue(s.rewound)
        assertTrue(s.edits.isEmpty())
        assertEquals(listOf("exposure", "bilat"), s.history.map { it.operation })
    }

    @Test
    fun theNextEditAfterAJumpRemovesTheRevokedSteps() {
        val s = session()
        s.adjustExposure(0.5f)
        s.adjustLocalContrastDetail(0.2f)
        assertTrue(s.selectSavedStep(1))
        // a normal change now: the revoked saved step (num 1) and the undone pending step are gone
        assertEquals(EditOutcome.APPLIED, s.adjustExposure(0.3f))
        assertFalse(s.rewound)
        assertEquals(1, SidecarModules.history(s.opened.bytes).end)
        assertEquals(1, s.savedEnd)
        assertEquals(listOf("exposure"), s.history.map { it.operation })
        assertEquals(0.3f, s.exposure()!!, 0f)
        assertEquals(0.25f, s.value(ModuleLayouts.LOCAL_CONTRAST_DETAIL)!!, 0f)
    }

    @Test
    fun selectingTheFullSavedEndCancelsARewindWithoutRemovingAnything() {
        val s = session()
        s.adjustExposure(0.5f)
        val before = s.opened.bytes
        assertTrue(s.selectSavedStep(1))
        assertTrue(s.rewound)
        assertTrue(s.selectSavedStep(2))
        assertFalse(s.rewound)
        assertArrayEquals(before, s.opened.bytes)
        assertTrue(s.edits.isEmpty())
        assertEquals(listOf("exposure"), s.history.map { it.operation })
    }

    @Test
    fun savedStepSelectionRefusesOutOfRangeSteps() {
        val s = session()
        assertFalse(s.selectSavedStep(-1))
        assertFalse(s.selectSavedStep(3))
        assertFalse(s.rewound)
        assertEquals(2, s.activeSavedEnd)
    }

    @Test
    fun selectingSavedStepZeroEmptiesTheEffectiveHistory() {
        val s = session()
        assertTrue(s.selectSavedStep(0))
        assertEquals(0, SidecarModules.history(s.baseline.bytes).end)
        assertTrue(s.rewound)
        assertEquals(null, s.exposure())
    }

    @Test
    fun rebaseAfterASaveResetsTheSavedCursor() {
        val s = session()
        assertTrue(s.selectSavedStep(1))
        val published = TestXmp.build(items = baseline.take(1) + TestXmp.exposureItem(0.5f), currentHash = HASH_B)
        s.rebase(openedOf(published))
        assertFalse(s.rewound)
        assertEquals(2, s.savedEnd)
        assertEquals(2, s.activeSavedEnd)
        assertEquals(0.5f, s.exposure()!!, 0f)
    }

    @Test
    fun rebaseClearsTheHistory() {
        val s = session()
        s.adjustExposure(0.5f)
        assertTrue(s.selectHistoryStep(0))
        val published = TestXmp.build(items = baseline + TestXmp.exposureItem(0.5f), currentHash = HASH_B)
        s.rebase(openedOf(published))
        assertTrue(s.history.isEmpty())
        assertEquals(0, s.historyIndex)
        assertEquals(0.5f, s.exposure()!!, 0f)
        // and the session keeps editing from there
        assertEquals(EditOutcome.APPLIED, s.adjustExposure(0.5f))
        assertEquals(listOf("exposure"), s.history.map { it.operation })
    }

    // exposure p0, bilat p0, exposure p1 twice (the second wins): compressible
    private val dupBaseline = listOf(
        TestXmp.exposureItem(0f),
        TestXmp.localContrastItem(0.5f),
        TestXmp.Item("exposure", 1, TestXmp.floatBlob(28, 8, 1f), name = "second", modversion = 7),
        TestXmp.Item("exposure", 1, TestXmp.floatBlob(28, 8, 2f), name = "second", modversion = 7),
    )
    private fun dupSession() = EditSession(openedOf(TestXmp.build(items = dupBaseline)))

    @Test
    fun aPendingCompressionBecomesTheBaselineButNotTheOpenedSidecar() {
        val s = dupSession()
        assertTrue(s.compress())
        assertTrue(s.isCompressed)
        assertFalse(s.rewound)
        assertEquals(4, SidecarModules.history(s.opened.bytes).end) // untouched until saved or edited
        assertEquals(3, SidecarModules.history(s.baseline.bytes).end) // the compressed stack
        assertEquals(3, s.panelHistory().items.size)
        // the last item of the duplicate instance still wins
        assertEquals(2f, s.value(ModuleLayouts.EXPOSURE, 1)!!, 0f)
        assertEquals(0f, s.exposure()!!, 0f)
        // the on-disk identity is kept for the conflict check
        assertEquals(1L, s.baseline.stat!!.lastModified)
        assertEquals("hash", s.baseline.sha256)
        assertFalse(s.compress()) // already pending
        s.clearCompress()
        assertFalse(s.isCompressed)
        assertEquals(4, SidecarModules.history(s.baseline.bytes).end)
    }

    @Test
    fun compressIsRefusedWhileRewoundLikeOnDesktop() {
        val s = dupSession()
        assertTrue(s.selectSavedStep(2))
        assertTrue(s.rewound)
        assertFalse(s.compress())
        assertFalse(s.isCompressed)
    }

    @Test
    fun theNextEditMaterializesTheCompressionIntoTheOpenedSidecar() {
        val s = dupSession()
        assertTrue(s.compress())
        assertEquals(EditOutcome.APPLIED, s.adjustExposure(0.5f))
        assertFalse(s.isCompressed)
        assertEquals(3, SidecarModules.history(s.opened.bytes).end)
        assertEquals(3, SidecarModules.history(s.baseline.bytes).end)
        assertEquals(0.5f, s.exposure()!!, 0f)
        assertEquals(2f, s.value(ModuleLayouts.EXPOSURE, 1)!!, 0f)
    }

    @Test
    fun resetClearsAPendingCompression() {
        val s = dupSession()
        assertTrue(s.compress())
        s.reset()
        assertFalse(s.isCompressed)
        assertFalse(s.rewound)
        assertEquals(4, SidecarModules.history(s.baseline.bytes).end)
    }

    @Test
    fun rebaseClearsAPendingCompression() {
        val s = dupSession()
        assertTrue(s.compress())
        val published = SidecarModules.compressHistory(TestXmp.build(items = dupBaseline))!!
        s.rebase(openedOf(published))
        assertFalse(s.isCompressed)
        assertEquals(3, s.savedEnd)
        assertEquals(2f, s.value(ModuleLayouts.EXPOSURE, 1)!!, 0f)
    }
}
