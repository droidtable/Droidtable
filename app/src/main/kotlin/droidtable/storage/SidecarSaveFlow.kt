// SPDX-License-Identifier: GPL-3.0-or-later
package droidtable.storage

/** Produces the candidate sidecar for an edit; the real implementation asks the engine process. */
fun interface SidecarStager {
    fun stage(opened: OpenedSidecar, edits: List<SidecarEdit>): StageResult
}

sealed class StageResult {
    class Staged(val bytes: ByteArray) : StageResult()

    /** The engine found the edit equal to the opened parameters. */
    object NoChanges : StageResult()

    /** [outcome] is an EngineOutcome value; the sidecar was not touched. */
    data class Failed(val outcome: String, val message: String) : StageResult()
}

enum class SaveKind {
    PUBLISHED,
    NO_CHANGES,

    /** Nothing was written; the user can retry or edit again. */
    FAILED_UNTOUCHED,

    /** The sidecar changed elsewhere; reopen it. Nothing was written. */
    CONFLICT,

    /** A write was attempted and failed; see [SaveReport.restored] and the backup. */
    FAILED_AFTER_WRITE,
}

/**
 * User-facing result of a save. [message] is for display; [backup] is where the previous sidecar
 * content can be found when a write went wrong.
 */
class SaveReport(
    val kind: SaveKind,
    val message: String,
    val backup: BackupInfo? = null,
    val restored: Boolean? = null,
) {
    val published: Boolean get() = kind == SaveKind.PUBLISHED
}

/**
 * Save flow of Step 4d: replay the session's edit in the engine, take the staged candidate, then
 * let [SidecarStore] validate, back up, publish and verify. A session is rebased onto the
 * published content only after a verified publish.
 */
class SidecarSaveFlow(private val store: SidecarStore, private val stager: SidecarStager) {
    /** [rawName] is the display name of the RAW the engine was given (expected as xmpMM:DerivedFrom). */
    fun save(location: SidecarLocation, session: EditSession, rawName: String? = null): SaveReport {
        val edits = session.edits
        // A rewound history step (session.rewound) or a pending history compression (session.isCompressed)
        // is a change even without pending edits.
        if (edits.isEmpty() && !session.rewound && !session.isCompressed) {
            return SaveReport(SaveKind.NO_CHANGES, "No changes to save")
        }
        val opened = session.baseline
        val staged = when (val result = stager.stage(opened, edits)) {
            is StageResult.Staged -> result.bytes
            StageResult.NoChanges -> return SaveReport(SaveKind.NO_CHANGES, "No changes to save")
            is StageResult.Failed -> return SaveReport(
                SaveKind.FAILED_UNTOUCHED,
                "The engine could not prepare the sidecar (${result.outcome}): ${result.message}. The sidecar was not changed.",
            )
        }
        return when (val result = store.save(location, opened, staged, edits, rawName, baselineChanged = session.rewound || session.isCompressed)) {
            SaveResult.NoChanges -> SaveReport(SaveKind.NO_CHANGES, "No changes to save")
            is SaveResult.Published -> {
                session.rebase(result.sidecar)
                SaveReport(SaveKind.PUBLISHED, "Sidecar saved and verified", result.backupKept)
            }
            is SaveResult.Rejected -> SaveReport(
                SaveKind.FAILED_UNTOUCHED,
                "The prepared sidecar changed more than the edit (${result.validation.detail}); it was not saved.",
            )
            is SaveResult.Conflict -> SaveReport(
                SaveKind.CONFLICT,
                "The sidecar changed since it was opened (${result.detail}). Reopen it and repeat the edit; nothing was written.",
            )
            is SaveResult.BackupFailed -> SaveReport(
                SaveKind.FAILED_UNTOUCHED,
                "No backup could be made, so the sidecar was not changed (${result.detail}).",
            )
            is SaveResult.PublishFailed -> SaveReport(
                SaveKind.FAILED_AFTER_WRITE,
                "Writing the sidecar failed (${result.detail}); " + restoreText(result.restored, result.backup),
                result.backup, result.restored,
            )
            is SaveResult.VerificationFailed -> SaveReport(
                SaveKind.FAILED_AFTER_WRITE,
                "The written sidecar did not verify (${result.detail}); " + restoreText(result.restored, result.backup),
                result.backup, result.restored,
            )
        }
    }

    private fun restoreText(restored: Boolean, backup: BackupInfo?) = when {
        // First save: there was no original, only a file this save created.
        backup == null && restored -> "the incomplete file was removed; no sidecar exists."
        backup == null -> "the incomplete file could NOT be removed. Delete the sidecar next to the RAW by hand."
        restored -> "the original was restored. A backup is at ${backup.reference}."
        else -> "the original could NOT be restored. Recover it from the backup at ${backup.reference}."
    }
}
