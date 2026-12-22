// SPDX-License-Identifier: GPL-3.0-or-later
package droidtable.diagnostics

/** The facts about app, engine and phone that go on top of a diagnostics file. */
data class DiagnosticsInfo(
    val appVersion: String,
    val engineVersion: String?,
    val darktableVersion: String?,
    val androidRelease: String,
    val sdk: Int,
    val device: String,
    val totalRamBytes: Long,
    val availableRamBytes: Long,
)

/** Builds the text a tester shares: a header with the versions and the memory, then the recent log lines. */
object DiagnosticsReport {
    fun build(info: DiagnosticsInfo, logTail: String): String = buildString {
        appendLine("Droidtable diagnostics")
        appendLine("App: ${info.appVersion}")
        appendLine("Engine: ${info.engineVersion ?: "unknown"}, darktable ${info.darktableVersion ?: "unknown"}")
        appendLine("Android ${info.androidRelease} (API ${info.sdk}), ${info.device}")
        appendLine("Memory: ${mib(info.availableRamBytes)} MiB available of ${mib(info.totalRamBytes)} MiB")
        appendLine("No photo names or paths are included; names and paths in messages are replaced.")
        appendLine()
        appendLine(if (logTail.isBlank()) "(the log is empty)" else logTail)
    }

    private fun mib(bytes: Long) = bytes / (1024 * 1024)
}
