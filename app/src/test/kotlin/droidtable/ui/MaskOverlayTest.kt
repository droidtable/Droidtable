// SPDX-License-Identifier: GPL-3.0-or-later
package droidtable.ui

import org.junit.Assert.assertArrayEquals
import org.junit.Test

class MaskOverlayTest {
    @Test
    fun maskBecomesTheAlphaOfAYellowOverlay() {
        val gray = intArrayOf(
            0xFF000000.toInt(), // mask 0: fully transparent
            0xFFFFFFFF.toInt(), // mask 1: opaque yellow
            0xFF808080.toInt(), // feathered edge: half
            0xFF404040.toInt(),
        )
        assertArrayEquals(
            intArrayOf(0x00FFFF00, 0xFFFFFF00.toInt(), 0x80FFFF00.toInt(), 0x40FFFF00),
            MaskOverlay.tint(gray),
        )
    }

    @Test
    fun alphaComesFromTheRedChannelOnly() {
        // the engine writes R = G = B = mask; the source alpha and the other channels must not leak in
        assertArrayEquals(intArrayOf(0x12FFFF00), MaskOverlay.tint(intArrayOf(0x00123456)))
    }

    @Test
    fun emptyInputGivesEmptyOverlay() {
        assertArrayEquals(IntArray(0), MaskOverlay.tint(IntArray(0)))
    }
}
