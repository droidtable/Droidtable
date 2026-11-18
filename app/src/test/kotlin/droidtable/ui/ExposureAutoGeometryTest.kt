// SPDX-License-Identifier: GPL-3.0-or-later
package droidtable.ui

import androidx.compose.ui.geometry.Rect
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ExposureAutoGeometryTest {

    @Test
    fun aDraggedRectMapsToTheNormalizedImageBox() {
        // 1000x500 view, 2000x1000 image: fit is 1000x500, centered (origin 0,0)
        val box = ExposureAutoGeometry.normalizedBox(Rect(100f, 50f, 700f, 350f), 1000f, 500f, 2000, 1000)!!
        assertArrayEquals(doubleArrayOf(0.1, 0.1, 0.7, 0.7), box, 1e-6)
    }

    @Test
    fun theImageIsCenteredInTheView() {
        // 1000x1000 view, 2000x1000 image: fit is 1000x500, origin (0, 250)
        val box = ExposureAutoGeometry.normalizedBox(Rect(100f, 300f, 500f, 700f), 1000f, 1000f, 2000, 1000)!!
        assertArrayEquals(doubleArrayOf(0.1, 0.1, 0.5, 0.9), box, 1e-6)
    }

    @Test
    fun aReversedDragIsSortedAndClamped() {
        val box = ExposureAutoGeometry.normalizedBox(Rect(900f, 400f, 50f, 100f), 1000f, 500f, 2000, 1000)!!
        assertArrayEquals(doubleArrayOf(0.05, 0.2, 0.9, 0.8), box, 1e-6)
        // dragged outside the image: clamped to 0..1
        val outside = ExposureAutoGeometry.normalizedBox(Rect(-50f, -50f, 1200f, 600f), 1000f, 500f, 2000, 1000)!!
        assertArrayEquals(doubleArrayOf(0.0, 0.0, 1.0, 1.0), outside, 1e-6)
    }

    @Test
    fun aTapOrTinyRectIsNoRegion() {
        assertNull(ExposureAutoGeometry.normalizedBox(Rect(100f, 100f, 105f, 105f), 1000f, 500f, 2000, 1000))
        assertNull(ExposureAutoGeometry.normalizedBox(Rect(100f, 100f, 100f, 100f), 1000f, 500f, 2000, 1000))
    }

    @Test
    fun aZeroSizedViewFitsNothing() {
        assertNull(ExposureAutoGeometry.normalizedBox(Rect(0f, 0f, 10f, 10f), 0f, 0f, 2000, 1000))
        assertEquals(0f, ViewTransform.fit(0f, 0f, 2000, 1000).width, 0f)
    }
}
