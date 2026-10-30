// SPDX-License-Identifier: GPL-3.0-or-later
package darkdroid.export

import darkdroid.engine.ExportOptions
import java.io.File
import java.io.IOException

/** Where an export went: [path] is relative to the photo folder, `/`-separated. */
sealed interface ExportOutcome {
    val path: String
    val message: String

    data class Written(override val path: String, val replaced: Boolean) : ExportOutcome {
        override val message get() = if (replaced) "Exported to $path (replaced)" else "Exported to $path"
    }

    data class Skipped(override val path: String, val reason: String) : ExportOutcome {
        override val message get() = "Skipped $path: $reason"
    }
}

/** Stores an exported file under its expanded name (darktable's storage module; SafExportWriter on Android). */
fun interface ExportTarget {
    @Throws(IOException::class)
    fun write(staged: File, name: String, format: ExportFormat, mode: ConflictMode, changedAt: Long): ExportOutcome
}

/** The engine's answer to an export: the file was written to the staging file under [outputName], or not. */
sealed interface EngineExport {
    data class Done(val outputName: String) : EngineExport
    data class Failed(val message: String) : EngineExport
}

/**
 * One export as darktable's export button runs it: the engine develops the photo into a private staging file and
 * expands the file name pattern, then [target] stores the file, resolving name conflicts.
 */
class PhotoExporter(
    private val stagingDirectory: File,
    private val engine: suspend (staging: File, options: ExportOptions) -> EngineExport,
    private val target: ExportTarget,
) {
    /** @return the message for the user. */
    suspend fun export(settings: ExportSettings, changedAt: Long): String {
        settings.problem()?.let { return it }
        stagingDirectory.mkdirs()
        val staging = File.createTempFile("export", ".out", stagingDirectory)
        return try {
            when (val result = engine(staging, settings.toOptions())) {
                is EngineExport.Failed -> "Export failed: ${result.message}"
                is EngineExport.Done ->
                    target.write(staging, result.outputName, settings.format, settings.conflict, changedAt).message
            }
        } catch (e: IOException) {
            "Export failed: ${e.message}"
        } finally {
            staging.delete()
        }
    }
}
