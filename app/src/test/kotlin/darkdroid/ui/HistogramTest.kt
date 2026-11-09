// SPDX-License-Identifier: GPL-3.0-or-later
package darkdroid.ui

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HistogramTest {
    private fun argb(a: Int, r: Int, g: Int, b: Int) = (a shl 24) or (r shl 16) or (g shl 8) or b

    @Test
    fun countsEachChannelIntoItsOwnBins() {
        val h = Histogram.of(intArrayOf(argb(255, 10, 20, 30), argb(255, 10, 0, 255), argb(0, 255, 20, 30)))
        assertEquals(Histogram.BINS, h.bins)
        assertEquals(2, h.red[10])
        assertEquals(1, h.red[255])
        assertEquals(2, h.green[20])
        assertEquals(1, h.green[0])
        assertEquals(2, h.blue[30])
        assertEquals(1, h.blue[255])
        assertEquals(3, h.red.sum())
        assertEquals(2, h.peak)
    }

    @Test
    fun alphaDoesNotLeakIntoRed() {
        val h = Histogram.of(intArrayOf(argb(0xff, 0, 0, 0), argb(0x80, 0, 0, 0)))
        assertEquals(2, h.red[0])
    }

    @Test
    fun heightsAreLogarithmicAndPeakAtOne() {
        val pixels = IntArray(100) { argb(255, 0, 0, 0) } + IntArray(1) { argb(255, 200, 0, 0) }
        val h = Histogram.of(pixels)
        val red = h.heights(Histogram.Channel.RED)
        // green and blue hold all 101 pixels in bin 0: they set the peak shared by every channel
        assertEquals(101, h.peak)
        assertEquals(1f, h.heights(Histogram.Channel.GREEN)[0], 1e-6f)
        assertEquals((Math.log(101.0) / Math.log(102.0)).toFloat(), red[0], 1e-6f)
        assertEquals((Math.log(2.0) / Math.log(102.0)).toFloat(), red[200], 1e-6f)
        assertTrue(red[200] > 1f / 100) // logarithmic, not linear
        assertEquals(0f, red[100], 0f)
        assertTrue(red.all { it in 0f..1f })
    }

    @Test
    fun anEmptyImageHasFlatZeroHeights() {
        val h = Histogram.of(IntArray(0))
        assertEquals(0, h.peak)
        assertArrayEquals(FloatArray(Histogram.BINS), h.heights(Histogram.Channel.GREEN), 0f)
    }

    @Test
    fun panelsStartHiddenAndToggleIndependently() {
        val start = DarkroomPanels()
        assertFalse(start.histogram)
        assertFalse(start.modules)
        val histogram = start.toggleHistogram()
        assertTrue(histogram.histogram)
        assertFalse(histogram.modules)
        val both = histogram.toggleModules()
        assertTrue(both.histogram && both.modules)
        assertEquals(DarkroomPanels(histogram = false, modules = true), both.toggleHistogram())
    }

    @Test
    fun modulesAndHistoryReplaceEachOther() {
        val start = DarkroomPanels()
        assertFalse(start.history)
        val history = start.toggleHistory()
        assertTrue(history.history)
        assertFalse(history.modules)
        val modules = history.toggleModules()
        assertTrue(modules.modules)
        assertFalse(modules.history)
        assertEquals(DarkroomPanels(history = true), modules.toggleHistory())
        assertEquals(DarkroomPanels(), history.toggleHistory())
    }
}
