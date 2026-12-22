// SPDX-License-Identifier: GPL-3.0-or-later
package droidtable.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MemoryGuardTest {
    private val gib = 1024L * 1024 * 1024

    private fun guard(available: Long, threshold: Long = 0, engine: Long = 0) =
        MemoryGuard({ MemorySnapshot(available, threshold, engine) }, requiredBytes = 3 * gib)

    @Test
    fun allowsWhenEnoughIsAvailable() {
        assertNull(guard(available = 4 * gib).refusal())
    }

    @Test
    fun allowsExactlyTheRequiredAmount() {
        assertNull(guard(available = 3 * gib).refusal())
    }

    @Test
    fun refusesWhenTooLittleIsAvailable() {
        val message = guard(available = 2 * gib).refusal()
        assertNotNull(message)
        assertTrue(message!!, message.contains("2.0 GB available") && message.contains("3.0 GB needed"))
    }

    @Test
    fun lowMemoryThresholdIsNotUsable() {
        assertNotNull(guard(available = 3 * gib, threshold = gib / 2).refusal())
    }

    @Test
    fun runningEngineMemoryCountsAsAvailable() {
        assertNull(guard(available = 2 * gib, engine = gib).refusal())
    }

    @Test
    fun negativeHeadroomIsReportedAsZero() {
        val message = guard(available = gib / 4, threshold = gib).refusal()
        assertTrue(message!!, message.contains("0.0 GB available"))
    }

    @Test
    fun defaultBudgetCoversTheMeasuredPeak() {
        val measuredPeak = 2360L * 1024 * 1024
        assertTrue(MemoryGuard.REQUIRED_BYTES > measuredPeak)
        assertEquals(null, MemoryGuard({ MemorySnapshot(Long.MAX_VALUE / 2, 0, 0) }).refusal())
    }
}
