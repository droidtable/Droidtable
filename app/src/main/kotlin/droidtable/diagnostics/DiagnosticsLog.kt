// SPDX-License-Identifier: GPL-3.0-or-later
package droidtable.diagnostics

import java.io.File
import java.io.IOException
import java.time.Instant

/**
 * A small rolling log in the app's private storage: the engine requests and their outcomes, engine deaths, memory
 * refusals and crashes. It exists so a tester can share what happened without adb. Texts are passed through
 * [Redaction] before they are written. At most about 2 x [maxBytes] stay on disk (the file and its predecessor).
 * Diagnostics must never break the app, so write errors are swallowed.
 */
class DiagnosticsLog(
    private val file: File,
    private val maxBytes: Long = 256 * 1024,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val older = File(file.path + ".1")

    @Synchronized
    fun add(event: String, detail: String = "") {
        try {
            file.parentFile?.mkdirs()
            if (file.length() >= maxBytes) {
                older.delete()
                file.renameTo(older)
            }
            val text = Redaction.clean(detail).replace(Regex("\\s*[\\r\\n]+\\s*"), " | ").take(MAX_DETAIL)
            file.appendText("${Instant.ofEpochMilli(clock())} $event${if (text.isEmpty()) "" else " $text"}\n")
        } catch (_: IOException) {
        }
    }

    /** The newest [maxLines] lines, oldest first. */
    @Synchronized
    fun tail(maxLines: Int = 400): String = try {
        listOf(older, file).filter { it.exists() }.flatMap { it.readLines() }.takeLast(maxLines).joinToString("\n")
    } catch (_: IOException) {
        ""
    }

    private companion object {
        const val MAX_DETAIL = 600
    }
}
