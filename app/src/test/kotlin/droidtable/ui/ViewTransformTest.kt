// SPDX-License-Identifier: GPL-3.0-or-later
package droidtable.ui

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
    fun aKnownFullWidthLimitsTheZoomToDesktops1600Percent() {
        // a 6000 px wide image fitted to 1000 view px: 1:1 is scale 6, desktop's 1600 % is scale 96
        assertEquals(6f, ViewTransform.oneToOneScale(6000f, fit)!!, 1e-4f)
        assertEquals(96f, ViewTransform.maxScale(6000f, fit), 1e-3f)
        assertEquals(96f, ViewTransform().zoomedBy(1000f, 500f, 400f, w, h, fit, ViewTransform.maxScale(6000f, fit)).scale, 1e-3f)
        assertEquals(1600f, ViewTransform.percent(96f, 6000f, fit)!!, 0.1f)
        // unknown: the 8x fallback and no percent
        assertEquals(ViewTransform.MAX_SCALE, ViewTransform.maxScale(Float.POSITIVE_INFINITY, fit), 0f)
        assertEquals(null, ViewTransform.oneToOneScale(0f, fit))
        assertEquals(null, ViewTransform.percent(2f, Float.NaN, fit))
        // a tiny image (1:1 smaller than the fit) can still be zoomed up to 16 of its pixels per view pixel, never below the fit
        assertEquals(1.6f, ViewTransform.maxScale(100f, fit), 1e-4f)
        assertEquals(ViewTransform.MIN_SCALE, ViewTransform.maxScale(10f, fit), 0f)
    }

    @Test
    fun aViewAboveTheLimitIsNotPushedBackByAPinch() {
        val far = ViewTransform(40f)
        assertEquals(40f, far.zoomedBy(1.5f, 500f, 400f, w, h, fit).scale, 1e-3f)
        assertEquals(20f, far.zoomedBy(0.5f, 500f, 400f, w, h, fit).scale, 1e-3f)
    }

    @Test
    fun doubleTapGoesToOneToOneWhenTheWidthIsKnown() {
        val tap = ViewTransform.doubleTapScale(6000f, fit)
        assertEquals(6f, tap, 1e-4f)
        val oneToOne = ViewTransform().doubleTapped(750f, 400f, w, h, fit, tap)
        assertEquals(6f, oneToOne.scale, 1e-4f)
        // the tapped point stays under the finger
        assertEquals(750f, w / 2 + oneToOne.offsetX + oneToOne.scale * (750f - w / 2), 0.01f)
        assertEquals(100f, ViewTransform.percent(oneToOne.scale, 6000f, fit)!!, 0.01f)
        // and back to the fit
        assertEquals(1f, oneToOne.doubleTapped(750f, 400f, w, h, fit, tap).scale, 0f)
        // unknown or an image not larger than the view at 1:1: the old 2.5x
        assertEquals(ViewTransform.DOUBLE_TAP_SCALE, ViewTransform.doubleTapScale(Float.POSITIVE_INFINITY, fit), 0f)
        assertEquals(ViewTransform.DOUBLE_TAP_SCALE, ViewTransform.doubleTapScale(800f, fit), 0f)
    }

    @Test
    fun panningCanPushTheImageFullyOffScreen() {
        val t = ViewTransform(2f)
        // at 2x the image is 2000 wide in a 1000 wide viewport: it can move until it lies fully outside:
        // (1000 + 2000) / 2 = 1500 either way
        assertEquals(1500f, t.pannedBy(10_000f, 0f, w, h, fit).offsetX, 0.01f)
        assertEquals(-1500f, t.pannedBy(-10_000f, 0f, w, h, fit).offsetX, 0.01f)
        // vertically the fitted height (667) doubles to 1334 in 800: (800 + 1334) / 2
        assertEquals((h + 2f * fit.height) / 2, t.pannedBy(0f, 10_000f, w, h, fit).offsetY, 0.01f)
        assertEquals(30f, t.pannedBy(30f, 0f, w, h, fit).offsetX, 0.01f)
    }

    @Test
    fun anImageThatFitsTheViewportCanBePannedFreely() {
        // 1.0x: the fitted image is 1000 x 666.67 in 1000 x 800 — smaller than the viewport, but still draggable
        val t = ViewTransform().pannedBy(120f, -80f, w, h, fit)
        assertEquals(120f, t.offsetX, 0.01f)
        assertEquals(-80f, t.offsetY, 0.01f)
        assertTrue(t.panned)
        assertFalse(t.zoomed)
        // a huge drag moves it until it lies fully outside: (1000 + 1000)/2 and (800 + 666.67)/2
        val far = ViewTransform().pannedBy(10_000f, 10_000f, w, h, fit)
        assertEquals((w + fit.width) / 2, far.offsetX, 0.01f)
        assertEquals((h + fit.height) / 2, far.offsetY, 0.01f)
    }

    @Test
    fun zoomingOutKeepsTheFocusedPointAndClampsToTheFreeLimits() {
        val panned = ViewTransform(4f).pannedBy(-1500f, 0f, w, h, fit)
        assertEquals(-1500f, panned.offsetX, 0.01f)
        val out = panned.zoomedBy(0.25f, 500f, 400f, w, h, fit)
        assertEquals(1f, out.scale, 0f)
        // the offset scales with k = 0.25 about the focus at the viewport center: -1500 * 0.25 = -375,
        // within the free limit (1000 + 1000)/2 = 1000 at scale 1, so it is not recentered
        assertEquals(-375f, out.offsetX, 0.01f)
        assertEquals(0f, out.offsetY, 0f)
        assertTrue(out.panned)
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
    fun doubleTapCentersAPannedImageBack() {
        // panned at the fit scale: double-tap centers it instead of zooming
        val panned = ViewTransform().pannedBy(300f, -200f, w, h, fit)
        val centered = panned.doubleTapped(500f, 400f, w, h, fit)
        assertEquals(1f, centered.scale, 0f)
        assertEquals(0f, centered.offsetX, 0f)
        assertEquals(0f, centered.offsetY, 0f)
        assertFalse(centered.zoomed)
        assertFalse(centered.panned)
        // zoomed AND panned: double-tap resets to the plain fitted view as well
        val both = ViewTransform(3f, 400f, 100f).doubleTapped(500f, 400f, w, h, fit)
        assertEquals(1f, both.scale, 0f)
        assertEquals(0f, both.offsetX, 0f)
        assertEquals(0f, both.offsetY, 0f)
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
        val t = ViewTransform(2f, 1500f, 0f) // fully off-screen right in the 1000-wide view (limit 1500)
        val newW = 600f
        val newFit = ViewTransform.fit(newW, h, 1024, 683) // 600 x 400
        val r = t.resizedTo(w, h, newW, h, newFit)
        // the compensated offset would be 1500 + 200 = 1700, but the new free limit is (600 + 2*600)/2 = 900
        assertEquals(900f, r.offsetX, 0.01f)
        assertEquals(0f, r.offsetY, 0.01f)
    }

    @Test
    fun resizingAtTheFitKeepsTheImageWhereItWas() {
        val newFit = ViewTransform.fit(700f, 400f, 1024, 683) // 700 x 466.67
        val r = ViewTransform().resizedTo(w, h, 700f, 400f, newFit)
        assertEquals(1f, r.scale, 0f)
        // the compensated offset (150, 200) is within the free limits (700+700)/2 and (400+466.67)/2, so the
        // image does not jump back to the center on a resize — it keeps its screen position
        assertEquals(150f, r.offsetX, 0.01f)
        assertEquals(200f, r.offsetY, 0.01f)
    }

    @Test
    fun aZeroSizedViewportNeverProducesNaN() {
        val none = ViewTransform.fit(0f, 0f, 0, 0)
        val t = ViewTransform().zoomedBy(2f, 0f, 0f, 0f, 0f, none)
        assertFalse(t.offsetX.isNaN())
        assertFalse(t.offsetY.isNaN())
    }
}