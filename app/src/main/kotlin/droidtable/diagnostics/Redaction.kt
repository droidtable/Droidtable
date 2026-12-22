// SPDX-License-Identifier: GPL-3.0-or-later
package droidtable.diagnostics

import droidtable.storage.PhotoFolder

/**
 * Removes what could identify a person or a photo from a diagnostics text: anything that looks like a path or an
 * URI, and every name ending in a photo or sidecar extension. Counts, outcomes and error texts stay.
 */
object Redaction {
    private val fileExtensions = PhotoFolder.RAW_EXTENSIONS + PhotoFolder.NON_RAW_EXTENSIONS + "xmp"
    private const val WRAPPERS = "(\"'[<>"
    private const val TRAILERS = ")\"'],;:<>."

    fun clean(text: String): String = text.split(Regex("(?<=\\s)|(?=\\s)")).joinToString("") { cleanToken(it) }

    private fun cleanToken(token: String): String {
        if (token.isBlank()) return token
        val start = token.indexOfFirst { it !in WRAPPERS }.let { if (it < 0) token.length else it }
        val end = token.indexOfLast { it !in TRAILERS }.let { if (it < start) start else it + 1 }
        val core = token.substring(start, end)
        val replacement = when {
            core.contains('/') || core.contains('\\') -> "<path>"
            core.contains('.') && core.substringAfterLast('.').lowercase() in fileExtensions -> "<file>"
            else -> return token
        }
        return token.substring(0, start) + replacement + token.substring(end)
    }
}
