// SPDX-License-Identifier: GPL-3.0-or-later
package darkdroid.ui

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class PreviewSchedulerTest {
    /** advanceUntilIdle ignores backgroundScope, where the scheduler runs. */
    private fun TestScope.settle() {
        advanceTimeBy(10_000)
        runCurrent()
    }

    @Test
    fun aBurstOfChangesBecomesOneRenderAfterTheDelay() = runTest {
        var renders = 0
        val scheduler = PreviewScheduler(backgroundScope, 100) { renders++ }
        repeat(5) { scheduler.request() }
        advanceTimeBy(99)
        runCurrent()
        assertEquals(0, renders)
        advanceTimeBy(2)
        runCurrent()
        assertEquals(1, renders)
        settle()
        assertEquals(1, renders)
        assertFalse(scheduler.active)
    }

    @Test
    fun changesDuringARenderCauseExactlyOneMoreRenderAndNeverInterruptIt() = runTest {
        val gates = mutableListOf<CompletableDeferred<Unit>>()
        var finished = 0
        val scheduler = PreviewScheduler(backgroundScope, 10) {
            val gate = CompletableDeferred<Unit>().also { gates += it }
            gate.await()
            finished++
        }
        scheduler.request()
        advanceTimeBy(11)
        runCurrent()
        assertEquals(1, gates.size)
        repeat(3) { scheduler.request() }
        runCurrent()
        assertEquals(1, gates.size)
        assertTrue(scheduler.active)
        gates[0].complete(Unit)
        advanceTimeBy(11)
        runCurrent()
        assertEquals(1, finished)
        assertEquals(2, gates.size)
        gates[1].complete(Unit)
        settle()
        assertEquals(2, finished)
        assertEquals(2, gates.size)
        assertFalse(scheduler.active)
    }

    @Test
    fun aRequestAfterIdleStartsAgainAndStopDropsPendingWork() = runTest {
        var renders = 0
        val scheduler = PreviewScheduler(backgroundScope, 10) { renders++ }
        scheduler.request()
        settle()
        scheduler.request()
        settle()
        assertEquals(2, renders)
        scheduler.request()
        scheduler.stop()
        settle()
        assertEquals(2, renders)
        assertFalse(scheduler.active)
    }
}