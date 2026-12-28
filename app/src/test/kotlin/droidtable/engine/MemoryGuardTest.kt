// SPDX-License-Identifier: GPL-3.0-or-later
package droidtable.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MemoryGuardTest {
    private val gib = 1024L * 1024 * 1024
    private var available = 4 * gib
    private var limit = MemoryLimit.HARD

    private fun guard(threshold: Long = 0, engine: Long = 0) =
        MemoryGuard({ MemorySnapshot(available, threshold, engine) }, requiredBytes = 3 * gib, limit = { limit })

    @Test
    fun runsWhenEnoughIsAvailable() {
        assertEquals(MemoryDecision.Run, guard().decide())
        available = 3 * gib
        assertEquals(MemoryDecision.Run, guard().decide()) // exactly the required amount
    }

    @Test
    fun theHardLimitRefusesWhenTooLittleIsAvailable() {
        available = 2 * gib
        val decision = guard().decide()
        assertTrue(decision is MemoryDecision.Refuse)
        val message = (decision as MemoryDecision.Refuse).message
        assertTrue(message, message.contains("2.0 GB available") && message.contains("3.0 GB needed") && message.contains("warn only"))
    }

    @Test
    fun lowMemoryThresholdIsNotUsable() {
        available = 3 * gib
        assertTrue(guard(threshold = gib / 2).decide() is MemoryDecision.Refuse)
    }

    @Test
    fun runningEngineMemoryCountsAsAvailable() {
        available = 2 * gib
        assertEquals(MemoryDecision.Run, guard(engine = gib).decide())
    }

    @Test
    fun negativeHeadroomIsReportedAsZero() {
        available = gib / 4
        val message = (guard(threshold = gib).decide() as MemoryDecision.Refuse).message
        assertTrue(message, message.contains("0.0 GB available"))
    }

    @Test
    fun theSoftLimitRunsAndWarnsOncePerLowMemoryEpisode() {
        limit = MemoryLimit.SOFT
        val guard = guard()
        available = 2 * gib
        val first = guard.decide()
        assertTrue(first is MemoryDecision.Warn)
        assertTrue((first as MemoryDecision.Warn).message.contains("2.0 GB free"))
        // the preview renders of an edit do not repeat it
        assertEquals(MemoryDecision.Run, guard.decide())
        assertEquals(MemoryDecision.Run, guard.decide())
        // enough memory ends the episode; the next shortage warns again
        available = 4 * gib
        assertEquals(MemoryDecision.Run, guard.decide())
        available = gib
        assertTrue(guard.decide() is MemoryDecision.Warn)
    }

    @Test
    fun theLimitIsReadForEveryRequest() {
        val guard = guard()
        available = 2 * gib
        assertTrue(guard.decide() is MemoryDecision.Refuse)
        limit = MemoryLimit.SOFT
        assertTrue(guard.decide() is MemoryDecision.Warn)
        limit = MemoryLimit.HARD
        assertTrue(guard.decide() is MemoryDecision.Refuse)
    }

    @Test
    fun requestsWithoutThePixelPipelineSkipTheGuard() {
        assertFalse(MemoryGuard.isGuarded("render", embeddedPreview = true))
        assertFalse(MemoryGuard.isGuarded("writeSidecar"))
        assertTrue(MemoryGuard.isGuarded("render"))
        assertTrue(MemoryGuard.isGuarded("export"))
        assertTrue(MemoryGuard.isGuarded("sessionInfo"))
    }

    @Test
    fun defaultBudgetCoversTheMeasuredPeakAndTheDefaultLimitIsHard() {
        val measuredPeak = 2360L * 1024 * 1024
        assertTrue(MemoryGuard.REQUIRED_BYTES > measuredPeak)
        assertEquals(MemoryLimit.HARD, MemoryLimit.DEFAULT)
        assertEquals(MemoryDecision.Run, MemoryGuard({ MemorySnapshot(Long.MAX_VALUE / 2, 0, 0) }).decide())
        assertTrue(MemoryGuard({ MemorySnapshot(gib, 0, 0) }).decide() is MemoryDecision.Refuse)
    }
}