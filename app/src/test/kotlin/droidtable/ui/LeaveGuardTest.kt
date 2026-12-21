// SPDX-License-Identifier: GPL-3.0-or-later
package droidtable.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LeaveGuardTest {
    private var unsaved = false
    private var ran = 0
    private val guard = LeaveGuard { unsaved }

    @Test
    fun leavesImmediatelyWhenNothingIsUnsaved() {
        assertTrue(guard.leave { ran++ })
        assertEquals(1, ran)
        assertFalse(guard.waiting)
    }

    @Test
    fun holdsTheActionWhileEditsAreUnsaved() {
        unsaved = true
        assertFalse(guard.leave { ran++ })
        assertEquals(0, ran)
        assertTrue(guard.waiting)
    }

    @Test
    fun discardRunsTheHeldActionOnce() {
        unsaved = true
        guard.leave { ran++ }
        guard.discard()
        guard.discard()
        assertEquals(1, ran)
        assertFalse(guard.waiting)
    }

    @Test
    fun cancelDropsTheHeldAction() {
        unsaved = true
        guard.leave { ran++ }
        guard.cancel()
        guard.discard()
        assertEquals(0, ran)
        assertFalse(guard.waiting)
    }

    @Test
    fun takePendingHandsOverTheActionForTheSave() {
        unsaved = true
        guard.leave { ran++ }
        val action = guard.takePending()
        assertFalse(guard.waiting)
        assertEquals(0, ran)
        action?.invoke()
        assertEquals(1, ran)
        assertNull(guard.takePending())
    }

    @Test
    fun aNewRequestReplacesAnOlderHeldOne() {
        unsaved = true
        guard.leave { ran += 10 }
        guard.leave { ran += 1 }
        guard.discard()
        assertEquals(1, ran)
    }
}
