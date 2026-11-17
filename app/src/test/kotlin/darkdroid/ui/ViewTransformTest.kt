// SPDX-License-Identifier: GPL-3.0-or-later
package darkdroid.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ViewTransformTest {
    // a 1000 x 800 viewport showing a 3:2 image: fitted to 1000 x 666.67
    private val w = 1000f
    private val h = 800f
    private val fit = ViewTransform.fit(w, h, 1024, 683)

    @Test
    fun fitKeepsTheAspectRatio() {
        assertEquals(1000f, fit.width, 0.01f)
        assertEquals(1000f * 683 / 1024, fit.height, 0.01f)
        val tall = ViewTransform.fit(400f, 800f, 1000, 1000)
        assertEquals(400f, tall.width, 0.01f)
        assertEquals(400f, tall.height, 0.01f)
        assertEquals(0f, ViewTransform.fit(0f, 800f, 10, 10).width, 0f)
        assertEquals(0f, ViewTransform.fit(100f, 100f, 0, 10).height, 0f)
    }

    @Test
    fun startsFittedAndNotZoomed() {
        val t = ViewTransform()
        assertFalse(t.zoomed)
        assertEquals(1f, t.scale, 0f)
    }

    @Test
    fun zoomKeepsThePointUnderTheFingerFixed() {
        val t = ViewTransform().zoomedBy(2f, 750f, 400f, w, h, fit)
        assertEquals(2f, t.scale, 0f)
        // the point at x=750 (250 right of the center) must stay at 750 on screen: 500 + offset + 2 * 250 = 750 -> -250 + ...
        val screenX = w / 2 + t.offsetX + t.scale * (750f - w / 2)
        assertEquals(750f, screenX, 0.01f)
    }

    @Test
    fun zoomIsLimitedToTheScaleRange() {
        assertEquals(ViewTransform.MAX_SCALE, ViewTransform().zoomedBy(100f, 500f, 400f, w, h, fit).scale, 0f)
        assertEquals(ViewTransform.MIN_SCALE, ViewTransform().zoomedBy(0.1f, 500f, 400f, w, h, fit).scale, 0f)
        val zoomedOut = ViewTransform(4f).zoomedBy(0.01f, 500f, 400f, w, h, fit)
        assertEquals(1f, zoomedOut.scale, 0f)
        assertEquals(0f, zoomedOut.offsetX, 0f)
        assertEquals(0f, zoomedOut.offsetY, 0f)
    }

    @Test
    fun panningStopsWhereTheImageEdgeMeetsTheViewport() {
        val t = ViewTransform(2f)
        // at 2x the image is 2000 wide in a 1000 wide viewport: 500 either way
        assertEquals(500f, t.pannedBy(10_000f, 0f, w, h, fit).offsetX, 0.01f)
        assertEquals(-500f, t.pannedBy(-10_000f, 0f, w, h, fit).offsetX, 0.01f)
        // vertically the fitted height (667) doubles to 1334 in 800: half the surplus either way
        assertEquals((2f * fit.height - h) / 2, t.pannedBy(0f, 10_000f, w, h, fit).offsetY, 0.01f)
        assertEquals(30f, t.pannedBy(30f, 0f, w, h, fit).offsetX, 0.01f)
    }

    @Test
    fun anImageSmallerThanTheViewportCannotBePanned() {
        // 1.0x: the fitted image is 666.67 high in 800, so no vertical pan; 1000 wide, so no horizontal pan either
        val t = ViewTransform().pannedBy(120f, -80f, w, h, fit)
        assertEquals(0f, t.offsetX, 0f)
        assertEquals(0f, t.offsetY, 0f)
        // at 1.1x it is 734 high in 800: still none vertically, but 50 horizontally
        val s = ViewTransform(1.1f).pannedBy(500f, 500f, w, h, fit)
        assertEquals(50f, s.offsetX, 0.01f)
        assertEquals(0f, s.offsetY, 0.01f)
    }

    @Test
    fun zoomingOutRecentersTheImage() {
        val panned = ViewTransform(4f).pannedBy(-1500f, 0f, w, h, fit)
        assertEquals(-1500f, panned.offsetX, 0.01f)
        val out = panned.zoomedBy(0.25f, 500f, 400f, w, h, fit)
        assertEquals(1f, out.scale, 0f)
        assertEquals(0f, out.offsetX, 0f)
    }

    @Test
    fun doubleTapZoomsInAtThePointAndBackOut() {
        val zoomed = ViewTransform().doubleTapped(900f, 300f, w, h, fit)
        assertTrue(zoomed.zoomed)
        assertEquals(ViewTransform.DOUBLE_TAP_SCALE, zoomed.scale, 0f)
        val screenX = w / 2 + zoomed.offsetX + zoomed.scale * (900f - w / 2)
        assertEquals(900f, screenX, 0.01f)
        val back = zoomed.doubleTapped(900f, 300f, w, h, fit)
        assertFalse(back.zoomed)
        assertEquals(0f, back.offsetX, 0f)
    }

    @Test
    fun resizingKeepsTheImageCentreAtItsScreenPosition() {
        val t = ViewTransform(3f, 120f, -60f).clamped(w, h, fit)
        val newW = 800f
        val newH = 500f
        val newFit = ViewTransform.fit(newW, newH, 1024, 683)
        val r = t.resizedTo(w, h, newW, newH, newFit)
        assertEquals(3f, r.scale, 0f)
        // the image centre sits at view/2 + offset on screen and must not move
        assertEquals(w / 2 + t.offsetX, newW / 2 + r.offsetX, 0.01f)
        assertEquals(h / 2 + t.offsetY, newH / 2 + r.offsetY, 0.01f)
    }

    @Test
    fun resizingReclampsWhenTheNewViewIsTighter() {
        val t = ViewTransform(2f, 500f, 0f) // at the right edge in the 1000-wide view
        val newW = 600f
        val newFit = ViewTransform.fit(newW, h, 1024, 683) // 600 x 400
        val r = t.resizedTo(w, h, newW, h, newFit)
        // the compensated offset would be 500 + 200 = 700, but the new limit is (2*600 - 600)/2 = 300
        assertEquals(300f, r.offsetX, 0.01f)
        assertEquals(0f, r.offsetY, 0.01f)
    }

    @Test
    fun resizingAtTheFitStaysCentred() {
        val newFit = ViewTransform.fit(700f, 400f, 1024, 683)
        val r = ViewTransform().resizedTo(w, h, 700f, 400f, newFit)
        assertEquals(1f, r.scale, 0f)
        assertEquals(0f, r.offsetX, 0f)
        assertEquals(0f, r.offsetY, 0f)
    }

    @Test
    fun aZeroSizedViewportNeverProducesNaN() {
        val none = ViewTransform.fit(0f, 0f, 0, 0)
        val t = ViewTransform().zoomedBy(2f, 0f, 0f, 0f, 0f, none)
        assertFalse(t.offsetX.isNaN())
        assertFalse(t.offsetY.isNaN())
    }
}