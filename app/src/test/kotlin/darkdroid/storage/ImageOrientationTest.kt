// SPDX-License-Identifier: GPL-3.0-or-later
package darkdroid.storage

import darkdroid.storage.OrientationAction.*
import org.junit.Assert.*
import org.junit.Test

class ImageOrientationTest {
    private fun run(start: Int, vararg actions: OrientationAction) = actions.fold(start) { o, a -> ImageOrientation.apply(a, o) }

    @Test
    fun exifTagsMapToDarktablesFlagsAndOthersAreRejected() {
        assertEquals(listOf(0, 2, 3, 1, 4, 5, 7, 6), (1..8).map { ImageOrientation.fromExif(it) })
        assertNull(ImageOrientation.fromExif(0))
        assertNull(ImageOrientation.fromExif(9))
    }

    @Test
    fun rotatingFromTheUnrotatedStateFollowsDarktablesPresets() {
        assertEquals(5, run(0, ROTATE_CW)) // "rotate by -90 degrees"
        assertEquals(6, run(0, ROTATE_CCW)) // "rotate by 90 degrees"
        assertEquals(3, run(0, ROTATE_CW, ROTATE_CW))
        assertEquals(3, run(0, ROTATE_CCW, ROTATE_CCW)) // 180 needs no button of its own
        assertEquals(2, run(0, FLIP_HORIZONTALLY))
        assertEquals(1, run(0, FLIP_VERTICALLY))
    }

    @Test
    fun fourRotationsAndTwoFlipsReturnToTheStartFromEveryState() {
        for (start in 0..7) {
            assertEquals(start, run(start, ROTATE_CW, ROTATE_CW, ROTATE_CW, ROTATE_CW))
            assertEquals(start, run(start, ROTATE_CCW, ROTATE_CCW, ROTATE_CCW, ROTATE_CCW))
            assertEquals(start, run(start, ROTATE_CW, ROTATE_CCW))
            assertEquals(start, run(start, ROTATE_CCW, ROTATE_CW))
            assertEquals(start, run(start, FLIP_HORIZONTALLY, FLIP_HORIZONTALLY))
            assertEquals(start, run(start, FLIP_VERTICALLY, FLIP_VERTICALLY))
        }
    }

    @Test
    fun aFlipAfterARotationFlipsTheRotatedImageAndEveryStateIsReachable() {
        // rotated by 180 (two presses), then flipped horizontally: the result is the vertical flip
        assertEquals(1, run(0, ROTATE_CW, ROTATE_CW, FLIP_HORIZONTALLY))
        // rotate and flip combine: the transposed states 4 and 7 exist
        assertEquals(4, run(0, ROTATE_CW, FLIP_HORIZONTALLY))
        assertEquals(7, run(0, ROTATE_CCW, FLIP_HORIZONTALLY))
        // the flip direction follows the displayed image once x and y are swapped
        assertEquals(run(5, FLIP_VERTICALLY), 5 xor ImageOrientation.FLIP_X)
        val reached = mutableSetOf(0)
        val queue = ArrayDeque(listOf(0))
        while (queue.isNotEmpty()) {
            val o = queue.removeFirst()
            OrientationAction.entries.map { ImageOrientation.apply(it, o) }.filter { reached.add(it) }.forEach(queue::add)
        }
        assertEquals((0..7).toSet(), reached)
    }

    @Test(expected = IllegalArgumentException::class)
    fun anUnresolvedOrientationCannotBeTransformed() {
        ImageOrientation.apply(ROTATE_CW, ImageOrientation.AUTO)
    }
}
