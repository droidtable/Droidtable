// SPDX-License-Identifier: GPL-3.0-or-later
package droidtable.ui

import droidtable.storage.EditOutcome
import droidtable.storage.EditSession
import droidtable.storage.TestXmp
import droidtable.storage.openedOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The pure snapshot model of docs/snapshot-comparison.md (decided 2026-11-24): the divider side cycle,
 * the immutable captured state, the rollback validation and `EditSession.rollbackTo`.
 */
class SnapshotTest {
    private val baseline = listOf(TestXmp.exposureItem(0f), TestXmp.localContrastItem(0.5f))
    private fun session() = EditSession(openedOf(TestXmp.build(items = baseline)))

    /** Captures [s]'s current edit state as a snapshot, like DarkroomViewModel.takeSnapshot will. */
    private fun capture(s: EditSession, id: Long = 1L) =
        SnapshotState(id, "photo-key", 1000L, s.activeSavedEnd, s.historyIndex, s.history.toList(), 1024, 768)

    @Test
    fun theSnapshotListIsCappedAtFour() {
        assertEquals(4, MAX_SNAPSHOTS)
    }

    @Test
    fun dividerTapCyclesLeftTopRightBottomAndBackToLeft() {
        assertEquals(SnapshotSide.TOP, SnapshotSide.LEFT.next())
        assertEquals(SnapshotSide.RIGHT, SnapshotSide.TOP.next())
        assertEquals(SnapshotSide.BOTTOM, SnapshotSide.RIGHT.next())
        assertEquals(SnapshotSide.LEFT, SnapshotSide.BOTTOM.next())
        var side = SnapshotSide.LEFT
        val cycle = (1..4).map { side = side.next(); side }
        assertEquals(listOf(SnapshotSide.TOP, SnapshotSide.RIGHT, SnapshotSide.BOTTOM, SnapshotSide.LEFT), cycle)
        // the divider is vertical while the snapshot is left or right of it
        assertTrue(SnapshotSide.LEFT.verticalDivider)
        assertFalse(SnapshotSide.TOP.verticalDivider)
        assertTrue(SnapshotSide.RIGHT.verticalDivider)
        assertFalse(SnapshotSide.BOTTOM.verticalDivider)
    }

    @Test
    fun theCapturedStateIsImmutable() {
        val s = session()
        assertEquals(EditOutcome.APPLIED, s.adjustExposure(0.5f))
        val prefix = s.history.toList().toMutableList()
        val snap = SnapshotState(7L, "photo-key", 42L, s.activeSavedEnd, s.historyIndex, prefix, 1024, 768)
        prefix.add(s.history.first()) // mutating the source list must not change the snapshot
        assertEquals(1, snap.historyPrefix.size)
        assertEquals(1, snap.historyIndex)
        assertEquals(s.savedEnd, snap.savedCursor)
        assertEquals(7L, snap.id)
        assertEquals(1024, snap.width)
    }

    @Test
    fun rollbackIsValidWhileTheHistoryStillStartsWithTheCapture() {
        val s = session()
        assertEquals(EditOutcome.APPLIED, s.adjustExposure(0.5f))
        val snap = capture(s)
        assertTrue(SnapshotRollback.canRollback(s, snap))
        // edits appended after the capture keep the prefix: the rollback stays valid
        assertEquals(EditOutcome.APPLIED, s.adjustLocalContrastDetail(0.2f))
        assertTrue(SnapshotRollback.canRollback(s, snap))
    }

    @Test
    fun rollbackIsInvalidAfterTheHistoryBranchedAway() {
        val s = session()
        assertEquals(EditOutcome.APPLIED, s.adjustExposure(0.5f))
        val snap = capture(s)
        assertTrue(s.selectHistoryStep(0))
        // a new edit after the undo drops the undone step: the history no longer starts with the capture
        assertEquals(EditOutcome.APPLIED, s.adjustLocalContrastDetail(0.2f))
        assertFalse(SnapshotRollback.canRollback(s, snap))
    }

    @Test
    fun rollbackRestoresTheCapturedStepsAndDropsTheLaterOnesPermanently() {
        val s = session()
        assertEquals(EditOutcome.APPLIED, s.adjustExposure(0.5f))
        val snap = capture(s) // historyIndex 1, prefix [exposure]
        assertEquals(EditOutcome.APPLIED, s.adjustLocalContrastDetail(0.2f))
        assertEquals(2, s.historyIndex)
        assertTrue(s.rollbackTo(snap.savedCursor, snap.historyIndex))
        assertEquals(listOf("exposure"), s.edits.map { it.operation })
        assertEquals(1, s.historyIndex)
        assertEquals(1, s.history.size) // bilat is gone for good: no redo
        assertFalse(s.selectHistoryStep(2))
        assertEquals(0.5f, s.exposure()!!, 0f)
        assertEquals(0.5f, s.localContrastDetail()!!, 0f) // back to the opened value
    }

    @Test
    fun rollbackRestoresTheSavedCursorToo() {
        val s = session() // savedEnd = 2
        assertTrue(s.selectSavedStep(1)) // rewound; not materialized because no edit follows yet
        val snap = capture(s) // savedCursor 1, no pending edits
        assertTrue(s.selectSavedStep(2))
        assertEquals(2, s.activeSavedEnd)
        assertTrue(SnapshotRollback.canRollback(s, snap))
        assertTrue(s.rollbackTo(snap.savedCursor, snap.historyIndex))
        assertEquals(1, s.activeSavedEnd)
        assertTrue(s.rewound)
        assertTrue(s.history.isEmpty())
    }

    @Test
    fun rollbackRestoresCursorAndPendingStepsTogether() {
        val s = session()
        assertEquals(EditOutcome.APPLIED, s.adjustExposure(0.5f))
        val snap = capture(s) // savedCursor 2, prefix [exposure], historyIndex 1
        assertTrue(s.selectSavedStep(1)) // rewind: the pending step is undone but kept
        assertEquals(1, s.activeSavedEnd)
        assertTrue(SnapshotRollback.canRollback(s, snap))
        assertTrue(s.rollbackTo(snap.savedCursor, snap.historyIndex))
        assertEquals(2, s.activeSavedEnd)
        assertFalse(s.rewound)
        assertEquals(listOf("exposure"), s.edits.map { it.operation })
        assertEquals(1, s.history.size)
        assertEquals(0.5f, s.exposure()!!, 0f)
    }

    @Test
    fun rollbackRefusesOutOfRangeValuesAndChangesNothing() {
        val s = session()
        assertEquals(EditOutcome.APPLIED, s.adjustExposure(0.5f))
        val operationsBefore = s.history.map { it.operation }
        assertFalse(s.rollbackTo(-1, 0))
        assertFalse(s.rollbackTo(s.savedEnd + 1, 0))
        assertFalse(s.rollbackTo(s.savedEnd, -1))
        assertFalse(s.rollbackTo(s.savedEnd, s.history.size + 1))
        assertEquals(operationsBefore, s.history.map { it.operation })
        assertEquals(1, s.historyIndex)
        assertEquals(s.savedEnd, s.activeSavedEnd)
    }

    @Test
    fun aCaptureFreezesTheEditStateAtTakeTime() {
        val s = session()
        assertEquals(EditOutcome.APPLIED, s.adjustExposure(0.5f))
        val cap = SnapshotCapture.of(s, 3L, "photo-key", 1234L)
        // later edits do not change the frozen capture
        assertEquals(EditOutcome.APPLIED, s.adjustLocalContrastDetail(0.2f))
        assertEquals(3L, cap.id)
        assertEquals("photo-key", cap.photoKey)
        assertEquals(1234L, cap.takenAtMillis)
        assertEquals(s.savedEnd, cap.savedCursor)
        assertEquals(1, cap.historyIndex)
        assertEquals(listOf("exposure"), cap.historyPrefix.map { it.operation })
        assertEquals(listOf("exposure"), cap.edits.map { it.operation })
        // the stored state keeps the frozen edit state and takes the bitmap's geometry
        val state = cap.toState(1024, 768)
        assertEquals(1024, state.width)
        assertEquals(768, state.height)
        assertEquals(1, state.historyIndex)
        assertEquals(listOf("exposure"), state.historyPrefix.map { it.operation })
        assertEquals(3L, state.id)
    }

    @Test
    fun rollbackToAnOlderSnapshotInvalidatesSnapshotsTakenAfterIt() {
        val s = session()
        assertEquals(EditOutcome.APPLIED, s.adjustExposure(0.5f))
        val older = capture(s, id = 1)
        assertEquals(EditOutcome.APPLIED, s.adjustLocalContrastDetail(0.2f))
        val newer = capture(s, id = 2) // prefix [exposure, bilat]
        assertTrue(SnapshotRollback.canRollback(s, older))
        assertTrue(SnapshotRollback.canRollback(s, newer))
        assertTrue(s.rollbackTo(older.savedCursor, older.historyIndex))
        // the older snapshot's prefix is exactly the restored state, so it stays valid...
        assertTrue(SnapshotRollback.canRollback(s, older))
        // ...but the newer snapshot's later steps were permanently discarded, so it is not rollback-able
        assertFalse(SnapshotRollback.canRollback(s, newer))
    }

    @Test
    fun editListsCompareByContent() {
        val s = session()
        assertTrue(s.sameEditsAs(emptyList()))
        assertTrue(s.sameEditLists(emptyList(), emptyList()))
        assertEquals(EditOutcome.APPLIED, s.adjustExposure(0.5f))
        val copy = s.edits.toList()
        assertTrue(s.sameEditsAs(copy))
        assertTrue(s.sameEditLists(copy, copy.toList()))
        assertFalse(s.sameEditsAs(emptyList()))
        assertFalse(s.sameEditLists(copy, emptyList()))
        assertEquals(EditOutcome.APPLIED, s.adjustExposure(0.25f))
        assertFalse(s.sameEditsAs(copy)) // the params changed
        assertFalse(s.sameEditLists(copy, s.edits))
    }
}
