// SPDX-License-Identifier: GPL-3.0-or-later
package droidtable.storage

import java.io.IOException
import java.security.MessageDigest
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

data class SidecarStat(val size: Long, val lastModified: Long)

/**
 * The sidecar as the document provider exposes it. Implementations must not assume atomic
 * replace or rename: [overwrite] is a truncating write and may fail half way.
 */
interface SidecarLocation {
    /** File name of the sidecar, for example `IMG_0001.CR2.xmp`. */
    val name: String

    /** `null` when the sidecar does not exist. */
    @Throws(IOException::class)
    fun stat(): SidecarStat?

    @Throws(IOException::class)
    fun read(): ByteArray

    @Throws(IOException::class)
    fun overwrite(data: ByteArray)

    /** Creates the sidecar, which must not exist yet (first save of a RAW without sidecar). Throws if it exists. */
    @Throws(IOException::class)
    fun create(data: ByteArray)

    /** Removes the sidecar again, to undo a first save that failed verification. */
    fun delete(): Boolean

    /** Creates [siblingName] next to the sidecar; throws when the provider refuses. */
    @Throws(IOException::class)
    fun createSibling(siblingName: String, data: ByteArray)

    fun deleteSibling(siblingName: String): Boolean
}

/** App-private fallback when no backup can be created beside the sidecar. */
interface PrivateBackups {
    /** Stores a backup and returns a reference the user can be pointed at. */
    @Throws(IOException::class)
    fun write(backupName: String, data: ByteArray): String

    fun delete(reference: String): Boolean
}

/**
 * Content identity recorded when a sidecar is opened, rechecked before publishing. [stat] is `null` for the default
 * sidecar of a RAW that has none: the bytes are the baseline the engine created, and the first save creates the file.
 */
class OpenedSidecar internal constructor(bytes: ByteArray, val stat: SidecarStat?, val sha256: String) {
    val bytes: ByteArray = bytes.copyOf()

    /** `false` while no sidecar exists next to the RAW. */
    val existsOnDisk: Boolean get() = stat != null
}

enum class BackupPlace { BESIDE_SIDECAR, APP_PRIVATE }

data class BackupInfo(val place: BackupPlace, val reference: String)

sealed class OpenResult {
    class Opened(val sidecar: OpenedSidecar) : OpenResult()

    /** No sidecar exists; creating a first sidecar is not part of Step 4c. */
    object Missing : OpenResult()
    data class Malformed(val detail: String) : OpenResult()
    data class Failed(val detail: String) : OpenResult()
}

sealed class SaveResult {
    /** No edit was requested; nothing was written (owner decision, 4a.3). */
    object NoChanges : SaveResult()

    /** The sidecar is published and verified (for a first save: created); [backupKept] is `null` unless a backup was kept. */
    class Published(val sidecar: OpenedSidecar, val backupKept: BackupInfo?) : SaveResult()

    /** The staged sidecar failed validation. The sidecar was not touched. */
    data class Rejected(val validation: SidecarValidation.Rejected) : SaveResult()

    /** The sidecar changed since it was opened. Reopen and redo the edit; nothing was written. */
    data class Conflict(val detail: String) : SaveResult()

    /** No backup could be made anywhere, so nothing was written. */
    data class BackupFailed(val detail: String) : SaveResult()

    /**
     * The write failed. [restored] tells whether the original content is verified back in place (for a first save:
     * whether the half-written file was removed). [backup] is `null` for a first save, which has nothing to back up.
     */
    data class PublishFailed(val detail: String, val restored: Boolean, val backup: BackupInfo?) : SaveResult()

    /** The write succeeded but read-back differs from the staged file. */
    data class VerificationFailed(val detail: String, val restored: Boolean, val backup: BackupInfo?) : SaveResult()
}

/**
 * Safe sidecar saves on document providers (Step 4c):
 * validate staged file -> recheck conflict -> backup -> truncating publish -> read-back verify
 * -> drop backup. The backup is kept whenever anything after it goes wrong.
 */
class SidecarStore(
    private val privateBackups: PrivateBackups,
    private val clock: () -> Long = System::currentTimeMillis,
    private val keepBackupAfterSuccess: Boolean = false,
) {
    /**
     * Adopts the default sidecar the engine created for a RAW that has none (see [OpenResult.Missing]) as the baseline
     * of an edit session. Nothing exists on disk until the first save creates the file.
     */
    fun adoptDefault(defaultSidecar: ByteArray): OpenResult {
        try {
            XmpCanonical.parse(defaultSidecar)
        } catch (e: XmpFormatException) {
            return OpenResult.Malformed(e.message ?: "invalid default sidecar")
        }
        return OpenResult.Opened(OpenedSidecar(defaultSidecar, null, sha256(defaultSidecar)))
    }

    fun open(location: SidecarLocation): OpenResult {
        try {
            val before = location.stat() ?: return OpenResult.Missing
            val bytes = location.read()
            val after = location.stat()
            if (after != before) return OpenResult.Failed("sidecar changed while it was being read")
            try {
                XmpCanonical.parse(bytes)
            } catch (e: XmpFormatException) {
                return OpenResult.Malformed(e.message ?: "invalid sidecar")
            }
            return OpenResult.Opened(OpenedSidecar(bytes, before, sha256(bytes)))
        } catch (e: IOException) {
            return OpenResult.Failed(e.message ?: "I/O error")
        }
    }

    fun save(
        location: SidecarLocation,
        opened: OpenedSidecar,
        staged: ByteArray,
        edit: SidecarEdit?,
        rawName: String? = null,
    ): SaveResult = save(location, opened, staged, listOfNotNull(edit), rawName)

    fun save(
        location: SidecarLocation,
        opened: OpenedSidecar,
        staged: ByteArray,
        edits: List<SidecarEdit>,
        rawName: String? = null,
        baselineChanged: Boolean = false,
    ): SaveResult {
        // A rewound (truncated) history is a change of the baseline itself and must be published even without edits.
        if (edits.isEmpty() && !baselineChanged) return SaveResult.NoChanges

        val validation = SidecarValidator.validate(opened.bytes, staged, edits, rawName, adoptStagedHash = baselineChanged)
        if (validation is SidecarValidation.Rejected) return SaveResult.Rejected(validation)
        return publish(location, opened, staged)
    }

    /**
     * Publishes a rating or color-label change (issue #6): [staged] must equal [opened] with exactly [labels] set
     * ([SidecarLabels.expected]), checked semantically like an edit save; then the same conflict check, backup,
     * publish and read-back verification. An [opened] default sidecar (no file yet) is created.
     */
    fun saveLabels(location: SidecarLocation, opened: OpenedSidecar, staged: ByteArray, labels: PhotoLabels): SaveResult {
        val validation = SidecarValidator.validateLabels(opened.bytes, staged, labels)
        if (validation is SidecarValidation.Rejected) return SaveResult.Rejected(validation)
        return publish(location, opened, staged)
    }

    /**
     * Publishes a pasted history (issue #7): [staged] must equal [opened] with [source]'s history pasted in [mode]
     * (validated by recomputing the paste), then the same conflict check, backup, publish and read-back verification.
     * An [opened] default sidecar (no file yet) is created.
     */
    fun savePaste(location: SidecarLocation, opened: OpenedSidecar, staged: ByteArray, source: ByteArray, mode: PasteMode): SaveResult {
        val validation = SidecarValidator.validatePaste(opened.bytes, staged, source, mode)
        if (validation is SidecarValidation.Rejected) return SaveResult.Rejected(validation)
        return publish(location, opened, staged)
    }

    private fun publish(location: SidecarLocation, opened: OpenedSidecar, staged: ByteArray): SaveResult {
        conflict(location, opened)?.let { return SaveResult.Conflict(it) }

        if (opened.stat == null) return createFirst(location, staged)

        val backup = makeBackup(location, opened) ?: return SaveResult.BackupFailed("no backup location accepted the original sidecar")

        try {
            location.overwrite(staged)
        } catch (e: IOException) {
            return SaveResult.PublishFailed(e.message ?: "write failed", restore(location, opened), backup)
        }

        val stagedHash = sha256(staged)
        val verified = try {
            sha256(location.read()) == stagedHash
        } catch (e: IOException) {
            false
        }
        if (!verified) {
            return SaveResult.VerificationFailed("read-back differs from the staged sidecar", restore(location, opened), backup)
        }

        val published = try {
            val stat = location.stat() ?: throw IOException("sidecar vanished after publish")
            OpenedSidecar(staged, stat, stagedHash)
        } catch (e: IOException) {
            return SaveResult.VerificationFailed(e.message ?: "stat failed", restore(location, opened), backup)
        }
        if (keepBackupAfterSuccess) return SaveResult.Published(published, backup)
        return SaveResult.Published(published, if (deleteBackup(location, backup)) null else backup)
    }

    /**
     * First save of a RAW that had no sidecar: nothing to back up or restore. The file is created (the provider refuses
     * if one exists), verified by read-back, and removed again if it does not verify.
     */
    private fun createFirst(location: SidecarLocation, staged: ByteArray): SaveResult {
        try {
            location.create(staged)
        } catch (e: IOException) {
            // A half-created file would look like a sidecar to the next open.
            val removed = try { location.stat() == null || location.delete() } catch (_: IOException) { false }
            return SaveResult.PublishFailed(e.message ?: "create failed", removed, null)
        }
        val stagedHash = sha256(staged)
        val verified = try {
            sha256(location.read()) == stagedHash
        } catch (e: IOException) {
            false
        }
        val stat = try { location.stat() } catch (_: IOException) { null }
        if (!verified || stat == null) {
            return SaveResult.VerificationFailed("read-back differs from the staged sidecar", location.delete(), null)
        }
        return SaveResult.Published(OpenedSidecar(staged, stat, stagedHash), null)
    }

    /** Null when the sidecar is exactly as opened; otherwise why not. */
    private fun conflict(location: SidecarLocation, opened: OpenedSidecar): String? = try {
        val stat = location.stat()
        when {
            opened.stat == null -> if (stat == null) null else "a sidecar appeared next to the RAW since it was opened"
            stat == null -> "sidecar was removed since it was opened"
            stat.size != opened.stat.size -> "sidecar size changed since it was opened"
            stat.lastModified != opened.stat.lastModified -> "sidecar modification time changed since it was opened"
            sha256(location.read()) != opened.sha256 -> "sidecar content changed since it was opened"
            else -> null
        }
    } catch (e: IOException) {
        "sidecar could not be rechecked: ${e.message}"
    }

    private fun makeBackup(location: SidecarLocation, opened: OpenedSidecar): BackupInfo? {
        val stamp = TIMESTAMP.format(Instant.ofEpochMilli(clock()))
        val backupName = "${location.name}.droidtable-bak-$stamp"
        try {
            location.createSibling(backupName, opened.bytes)
            return BackupInfo(BackupPlace.BESIDE_SIDECAR, backupName)
        } catch (e: IOException) {
            // Provider refused a sibling; fall back to app-private storage.
        }
        return try {
            BackupInfo(BackupPlace.APP_PRIVATE, privateBackups.write(backupName, opened.bytes))
        } catch (e: IOException) {
            null
        }
    }

    private fun deleteBackup(location: SidecarLocation, backup: BackupInfo): Boolean = when (backup.place) {
        BackupPlace.BESIDE_SIDECAR -> location.deleteSibling(backup.reference)
        BackupPlace.APP_PRIVATE -> privateBackups.delete(backup.reference)
    }

    /** Writes the opened content back and verifies it; the backup stays regardless. */
    private fun restore(location: SidecarLocation, opened: OpenedSidecar): Boolean = try {
        location.overwrite(opened.bytes)
        sha256(location.read()) == opened.sha256
    } catch (e: IOException) {
        false
    }

    private fun sha256(bytes: ByteArray): String = XmpCanonical.hex(MessageDigest.getInstance("SHA-256").digest(bytes))

    private companion object {
        val TIMESTAMP: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmssSSS'Z'").withZone(ZoneOffset.UTC)
    }
}
