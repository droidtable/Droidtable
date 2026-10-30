// SPDX-License-Identifier: GPL-3.0-or-later
package darkdroid.export

import org.junit.Assert.assertEquals
import org.junit.Test

class ConflictResolverTest {
    private fun resolve(mode: ConflictMode, existing: Map<String, Long?>, changedAt: Long = 100) =
        ConflictResolver.resolve(mode, "IMG_1.jpg", "jpg", existing, changedAt)

    @Test
    fun aFreeNameIsWrittenInEveryMode() {
        for (mode in ConflictMode.entries) {
            assertEquals(ConflictDecision.Write("IMG_1.jpg", replace = false), resolve(mode, mapOf("other.jpg" to 1L)))
        }
    }

    @Test
    fun uniqueAppendsTheFirstFreeTwoDigitSequence() {
        assertEquals(ConflictDecision.Write("IMG_1_01.jpg", false), resolve(ConflictMode.UNIQUE, mapOf("IMG_1.jpg" to 1L)))
        assertEquals(
            ConflictDecision.Write("IMG_1_03.jpg", false),
            resolve(ConflictMode.UNIQUE, mapOf("IMG_1.jpg" to 1L, "IMG_1_01.jpg" to 1L, "IMG_1_02.jpg" to 1L)),
        )
        val many = (1..99).associate { "IMG_1_%02d.jpg".format(it) to 1L as Long? } + ("IMG_1.jpg" to 1L)
        assertEquals(ConflictDecision.Write("IMG_1_100.jpg", false), resolve(ConflictMode.UNIQUE, many))
    }

    @Test
    fun overwriteReplacesAndSkipKeeps() {
        assertEquals(ConflictDecision.Write("IMG_1.jpg", true), resolve(ConflictMode.OVERWRITE, mapOf("IMG_1.jpg" to 1L)))
        assertEquals(
            ConflictDecision.Skip("IMG_1.jpg", "already exists"),
            resolve(ConflictMode.SKIP, mapOf("IMG_1.jpg" to 1L)),
        )
    }

    @Test
    fun overwriteIfChangedSkipsOnlyAnExportNewerThanTheEdit() {
        val mode = ConflictMode.OVERWRITE_IF_CHANGED
        assertEquals(
            ConflictDecision.Skip("IMG_1.jpg", "not modified since export"),
            resolve(mode, mapOf("IMG_1.jpg" to 101L)),
        )
        assertEquals(ConflictDecision.Write("IMG_1.jpg", true), resolve(mode, mapOf("IMG_1.jpg" to 100L)))
        assertEquals(ConflictDecision.Write("IMG_1.jpg", true), resolve(mode, mapOf("IMG_1.jpg" to 50L)))
        assertEquals(ConflictDecision.Write("IMG_1.jpg", true), resolve(mode, mapOf("IMG_1.jpg" to null)))
    }
}
