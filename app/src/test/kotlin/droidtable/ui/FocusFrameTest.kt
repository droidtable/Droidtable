// SPDX-License-Identifier: GPL-3.0-or-later
package droidtable.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FocusFrameTest {
    /** A clockwise rectangle border like dd_host_focus_frame: top, right, bottom, left edge, EDGE samples each. */
    private fun rect(x0: Float, y0: Float, x1: Float, y1: Float): FloatArray {
        val out = FloatArray(FocusFrame.COUNT)
        val n = FocusFrame.EDGE
        for (e in 0 until 4) for (i in 0 until n) {
            val t = i.toFloat() / n
            val x = when (e) { 0 -> x0 + t * (x1 - x0); 1 -> x1; 2 -> x1 - t * (x1 - x0); else -> x0 }
            val y = when (e) { 0 -> y0; 1 -> y0 + t * (y1 - y0); 2 -> y1; else -> y1 - t * (y1 - y0) }
            out[2 * (e * n + i)] = x
            out[2 * (e * n + i) + 1] = y
        }
        return out
    }

    @Test
    fun parsesTheEnginePolygon() {
        val frame = FocusFrame.fromEngine(rect(0.1f, 0.2f, 0.8f, 0.9f))!!
        assertEquals(4 * FocusFrame.EDGE, frame.points.size)
        assertEquals(0.1f to 0.2f, frame.points[0])
        assertEquals(0.8f to 0.2f, frame.points[FocusFrame.EDGE]) // the top right corner starts the right edge
        assertFalse(frame.isWholeImage)
    }

    @Test
    fun theUnitSquareMeansNothingWasHidden() {
        assertTrue(FocusFrame.fromEngine(rect(0f, 0f, 1f, 1f))!!.isWholeImage)
        assertTrue(FocusFrame.fromEngine(rect(0.0004f, -0.0005f, 0.9995f, 1f))!!.isWholeImage)
        // a crop along one side only still shows a frame
        assertFalse(FocusFrame.fromEngine(rect(0f, 0f, 1f, 0.7f))!!.isWholeImage)
    }

    @Test
    fun rejectsMissingWrongSizedOrNonFiniteValues() {
        assertNull(FocusFrame.fromEngine(null))
        assertNull(FocusFrame.fromEngine(FloatArray(10)))
        val bad = rect(0.1f, 0.1f, 0.9f, 0.9f).also { it[5] = Float.NaN }
        assertNull(FocusFrame.fromEngine(bad))
    }
}
