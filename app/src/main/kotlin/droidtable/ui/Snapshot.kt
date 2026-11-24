// SPDX-License-Identifier: GPL-3.0-or-later
package droidtable.ui

import droidtable.storage.EditSession
import droidtable.storage.SidecarEdit

/**
 * The maximum number of snapshots kept for the open photo (docs/snapshot-comparison.md, decided
 * 2026-11-24). Each snapshot holds one preview-sized bitmap copy (~4 MB at 1024 px), so the list is
 * capped; taking one beyond the cap replaces the oldest.
 */
const val MAX_SNAPSHOTS = 4

/**
 * Which side of the split comparison shows the snapshot. Tapping the divider rotates it 90° and cycles
 * the side through [next]: LEFT → TOP → RIGHT → BOTTOM → LEFT (decided 2026-11-24).
 */
enum class SnapshotSide {
    LEFT, TOP, RIGHT, BOTTOM;

    /** The side after one divider tap (a 90° rotation). */
    fun next(): SnapshotSide = when (this) {
        LEFT -> TOP
        TOP -> RIGHT
        RIGHT -> BOTTOM
        BOTTOM -> LEFT
    }

    /** True while the divider is vertical (snapshot left or right of it). */
    val verticalDivider: Boolean get() = this == LEFT || this == RIGHT
}

/**
 * One captured snapshot (docs/snapshot-comparison.md S1): the immutable edit state at capture time —
 * the saved XMP history cursor [savedCursor], the pending-history position [historyIndex] and the
 * session's whole [historyPrefix] then — plus the preview's geometry. The preview bitmap itself is
 * owned by the `DarkroomViewModel` (keyed by [id]), so this model stays testable without Android.
 *
 * A snapshot belongs to exactly one photo ([photoKey]); it never touches XMP, save or export by
 * itself. The rollback target is only valid while the session's history still starts with the captured
 * prefix — see [SnapshotRollback.canRollback].
 */
class SnapshotState(
    val id: Long,
    val photoKey: String,
    val takenAtMillis: Long,
    val savedCursor: Int,
    val historyIndex: Int,
    historyPrefix: List<SidecarEdit>,
    val width: Int,
    val height: Int,
) {
    /** The session's [EditSession.history] at capture, copied: later edits never change it. */
    val historyPrefix: List<SidecarEdit> = historyPrefix.toList()
}

/** Rollback validation of a captured [SnapshotState] against the session's current history. */
object SnapshotRollback {
    /**
     * True while [session]'s history still starts with the snapshot's captured prefix, i.e. the session
     * has not branched away from the captured steps (a new edit after an undo drops the undone steps
     * and diverges). A diverged history makes the rollback meaningless, so the caller refuses it.
     */
    fun canRollback(session: EditSession, snapshot: SnapshotState): Boolean =
        session.historyStartsWith(snapshot.historyPrefix)
}

/**
 * A snapshot being captured: the edit state frozen when "Take snapshot" was pressed. The preview
 * bitmap is attached only when a render of exactly the current edits completes — either immediately
 * (the visible preview already shows them) or later via the ViewModel's pending capture — so a queued
 * newer edit never produces a stale capture (decided 2026-11-24: wait for the fresh render).
 */
class SnapshotCapture(
    val id: Long,
    val photoKey: String,
    val takenAtMillis: Long,
    val savedCursor: Int,
    val historyIndex: Int,
    historyPrefix: List<SidecarEdit>,
    edits: List<SidecarEdit>,
) {
    /** The session's [EditSession.history] at capture, copied. */
    val historyPrefix: List<SidecarEdit> = historyPrefix.toList()

    /** The pending edits at capture, copied; the bitmap must be a render of exactly these. */
    val edits: List<SidecarEdit> = edits.toList()

    /** The immutable [SnapshotState] once the preview geometry is known. */
    fun toState(width: Int, height: Int) =
        SnapshotState(id, photoKey, takenAtMillis, savedCursor, historyIndex, historyPrefix, width, height)

    companion object {
        /** Freezes [session]'s current edit state as a capture with id [id]. */
        fun of(session: EditSession, id: Long, photoKey: String, takenAtMillis: Long) = SnapshotCapture(
            id, photoKey, takenAtMillis, session.activeSavedEnd, session.historyIndex,
            session.history.toList(), session.edits.toList(),
        )
    }
}
