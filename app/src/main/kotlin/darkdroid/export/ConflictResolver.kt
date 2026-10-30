// SPDX-License-Identifier: GPL-3.0-or-later
package darkdroid.export

/** What to do with an exported file whose name may already be taken, decided as darktable's disk storage does. */
sealed interface ConflictDecision {
    val fileName: String

    /** Write [fileName]; [replace] means the existing file of that name is overwritten. */
    data class Write(override val fileName: String, val replace: Boolean) : ConflictDecision

    data class Skip(override val fileName: String, val reason: String) : ConflictDecision
}

/** darktable 5.6.2 imageio/storage/disk.c `store`, conflict handling. */
object ConflictResolver {
    /**
     * @param fileName the expanded file name including ".[extension]".
     * @param existing last-modified times (ms, null if unknown) of the files already in the target folder, by name.
     * @param changedAt when the image was last edited (ms), for [ConflictMode.OVERWRITE_IF_CHANGED].
     */
    fun resolve(
        mode: ConflictMode,
        fileName: String,
        extension: String,
        existing: Map<String, Long?>,
        changedAt: Long,
    ): ConflictDecision {
        if (fileName !in existing) return ConflictDecision.Write(fileName, replace = false)
        return when (mode) {
            ConflictMode.OVERWRITE -> ConflictDecision.Write(fileName, replace = true)
            ConflictMode.SKIP -> ConflictDecision.Skip(fileName, "already exists")
            ConflictMode.OVERWRITE_IF_CHANGED -> {
                // An unknown time counts as 0 there, so the file is exported again.
                val exportedAt = existing[fileName] ?: 0L
                if (exportedAt > changedAt) ConflictDecision.Skip(fileName, "not modified since export")
                else ConflictDecision.Write(fileName, replace = true)
            }
            ConflictMode.UNIQUE -> {
                val stem = fileName.removeSuffix(".$extension")
                var sequence = 1
                var candidate: String
                do {
                    candidate = "${stem}_${sequence.toString().padStart(2, '0')}.$extension"
                    sequence++
                } while (candidate in existing)
                ConflictDecision.Write(candidate, replace = false)
            }
        }
    }
}
