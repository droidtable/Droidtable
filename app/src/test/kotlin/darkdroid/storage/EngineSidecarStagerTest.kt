// SPDX-License-Identifier: GPL-3.0-or-later
package darkdroid.storage

import darkdroid.engine.EngineOutcome
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class EngineSidecarStagerTest {
    private val opened = openedOf(TestXmp.build())
    private val edit = TestXmp.editOf()

    private fun stage(reply: () -> EngineReply) = EngineSidecarStager { _, _ -> reply() }.stage(opened, listOf(edit))

    @Test
    fun passesTheStagedBytesOnSuccess() {
        val bytes = byteArrayOf(1, 2, 3)
        val result = stage { EngineReply(EngineOutcome.SUCCESS, "", bytes) } as StageResult.Staged
        assertArrayEquals(bytes, result.bytes)
    }

    @Test
    fun handsTheOpenedBytesAndTheEditToTheEngine() {
        var seen: Pair<ByteArray, List<SidecarEdit>>? = null
        EngineSidecarStager { o, e -> seen = o to e; EngineReply(EngineOutcome.NO_CHANGES, "", null) }.stage(opened, listOf(edit))
        assertArrayEquals(opened.bytes, seen!!.first)
        assertEquals(listOf(edit), seen!!.second)
    }

    @Test
    fun anEmptyOrMissingSuccessIsNotTrusted() {
        for (bytes in listOf<ByteArray?>(null, ByteArray(0))) {
            val result = stage { EngineReply(EngineOutcome.SUCCESS, "", bytes) } as StageResult.Failed
            assertEquals(EngineOutcome.IO_ERROR, result.outcome)
        }
    }

    @Test
    fun noChangesAndFailuresAreMapped() {
        assertEquals(StageResult.NoChanges, stage { EngineReply(EngineOutcome.NO_CHANGES, "", null) })
        val failed = stage { EngineReply(EngineOutcome.TIMEOUT, "too slow", null) } as StageResult.Failed
        assertEquals(StageResult.Failed(EngineOutcome.TIMEOUT, "too slow"), failed)
    }

    @Test
    fun exceptionsBecomeIoErrors() {
        val failed = stage { throw java.io.IOException("disk full") } as StageResult.Failed
        assertEquals(EngineOutcome.IO_ERROR, failed.outcome)
        assertTrue(failed.message.contains("disk full"))
    }
}