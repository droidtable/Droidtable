// SPDX-License-Identifier: GPL-3.0-or-later
package droidtable.diagnostics

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DiagnosticsTest {
    @get:Rule val temp = TemporaryFolder()

    private fun log(maxBytes: Long = 256 * 1024) = DiagnosticsLog(File(temp.root, "log/diagnostics.log"), maxBytes) { 0L }

    @Test
    fun redactsPathsUrisAndPhotoNames() {
        assertEquals(
            "Cannot create <path> for <file> (<path>), sidecar <file>.",
            Redaction.clean("Cannot create /data/user/0/droidtable/x for IMG_7894.CR2 (content://media/a/b), sidecar IMG_7894.CR2.xmp."),
        )
    }

    @Test
    fun keepsOrdinaryTextAndNumbers() {
        val text = "render success status=0 stage=decode 25.3 s (Foo.kt:12) killed by signal 9"
        assertEquals(text, Redaction.clean(text))
    }

    @Test
    fun redactsWindowsPaths() {
        assertEquals("open <path> failed", Redaction.clean("open C:\\photos\\a.jpg failed"))
    }

    @Test
    fun logLineHasTimeEventAndRedactedSingleLineDetail() {
        val log = log()
        log.add("request", "render failed\n  at /data/x/IMG_1.CR2")
        assertEquals("1970-01-01T00:00:00Z request render failed | at <path>", log.tail())
    }

    @Test
    fun tailReturnsOnlyTheNewestLinesOldestFirst() {
        val log = log()
        repeat(5) { log.add("e$it") }
        assertEquals(listOf("e3", "e4"), log.tail(2).lines().map { it.substringAfter(' ') })
    }

    @Test
    fun rollsOverAndKeepsTheOlderFileInTheTail() {
        val log = log(maxBytes = 200)
        repeat(30) { log.add("event$it") }
        val kept = log.tail(1000).lines()
        assertTrue(kept.last().endsWith("event29"))
        assertTrue(File(temp.root, "log/diagnostics.log.1").exists())
        assertFalse(kept.first().endsWith("event0"))
    }

    @Test
    fun reportListsVersionsMemoryAndLog() {
        val text = DiagnosticsReport.build(
            DiagnosticsInfo("0.1.0", "5.6.2-dd.53", "5.6.2", "17", 37, "Fairphone FP6", 12L shl 30, 6L shl 30),
            "line1",
        )
        assertTrue(text, text.contains("App: 0.1.0") && text.contains("Engine: 5.6.2-dd.53, darktable 5.6.2"))
        assertTrue(text, text.contains("Android 17 (API 37), Fairphone FP6") && text.contains("6144 MiB available of 12288 MiB"))
        assertTrue(text.trimEnd().endsWith("line1"))
    }

    @Test
    fun emptyLogIsStated() {
        val text = DiagnosticsReport.build(DiagnosticsInfo("0.1.0", null, null, "17", 37, "x", 0, 0), "")
        assertTrue(text, text.contains("(the log is empty)") && text.contains("Engine: unknown"))
    }
}
