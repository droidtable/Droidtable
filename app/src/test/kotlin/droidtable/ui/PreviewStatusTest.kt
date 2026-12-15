// SPDX-License-Identifier: GPL-3.0-or-later
package droidtable.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PreviewStatusTest {
    private fun label(rendering: Boolean = false, zoomUpdating: Boolean = false, zoomed: Boolean = false, panned: Boolean = false) =
        PreviewStatus.label(rendering, zoomUpdating, 1024, 579, 2400, zoomed, panned, 2.5f)

    @Test
    fun idleShowsSizeTimeAndTheZoomHint() {
        assertEquals("1024 x 579 px, 2 s, pinch or double-tap to zoom", label())
        assertEquals("1024 x 579 px, 2 s, moved (double-tap to center)", label(panned = true))
        assertTrue(label(zoomed = true, panned = true).matches(Regex("1024 x 579 px, 2 s, 2[.,]5x \\(double-tap to fit\\)")))
    }

    @Test
    fun aKnownOneToOneWidthShowsDesktopsPercent() {
        assertEquals(
            "1024 x 579 px, 2 s, 100 % (double-tap to fit)",
            PreviewStatus.label(false, false, 1024, 579, 2400, true, false, 5.86f, 99.7f),
        )
        // not zoomed: the hint, whatever the percent
        assertEquals("1024 x 579 px, 2 s, pinch or double-tap to zoom", PreviewStatus.label(false, false, 1024, 579, 2400, false, false, 1f, 17f))
    }

    @Test
    fun theZoomLabelIsDesktopsPercentOnceKnownElseTheMagnification() {
        assertEquals("1600 %", PreviewStatus.zoomLabel(96f, 1600.2f))
        assertTrue(PreviewStatus.zoomLabel(2.5f, null).matches(Regex("2[.,]5x")))
        assertTrue(PreviewStatus.zoomLabel(2.5f, Float.POSITIVE_INFINITY).matches(Regex("2[.,]5x")))
    }

    @Test
    fun aPreviewRenderOrAPendingZoomedRenderShowsUpdating() {
        assertEquals("Updating... 1024 x 579 px, 2 s, pinch or double-tap to zoom", label(rendering = true))
        assertTrue(label(zoomUpdating = true, zoomed = true).startsWith("Updating... 1024 x 579 px"))
        assertTrue(label(rendering = true, zoomUpdating = true).startsWith("Updating... 1024"))
        assertEquals(1, Regex("Updating").findAll(label(rendering = true, zoomUpdating = true)).count())
    }
}
