// SPDX-License-Identifier: GPL-3.0-or-later
package droidtable.ui

import droidtable.engine.EngineProtocol
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ZoomDetailTest {
    // a 1024 x 683 preview in a 1080 x 1800 portrait viewport: fitted 1080 wide, 720.35 high
    private val vw = 1080f
    private val vh = 1800f
    private val pw = 1024
    private val ph = 683

    @Test
    fun theFittedViewNeedsNoZoomedRender() {
        assertNull(ZoomDetail.request(ViewTransform(), vw, vh, pw, ph))
        // 1.2x is still below the 1.25 screen pixels per preview pixel
        assertNull(ZoomDetail.request(ViewTransform(1.15f), vw, vh, pw, ph))
        assertNotNull(ZoomDetail.request(ViewTransform(1.3f), vw, vh, pw, ph))
        // no viewport or no preview yet
        assertNull(ZoomDetail.request(ViewTransform(4f), 0f, 0f, pw, ph))
        assertNull(ZoomDetail.request(ViewTransform(4f), vw, vh, 0, 0))
    }

    @Test
    fun aCenteredZoomAsksForTheVisibleRectangleAtScreenResolution() {
        val r = ZoomDetail.request(ViewTransform(4f), vw, vh, pw, ph)!!
        assertEquals(0.375f, r.x0, 1e-5f)
        assertEquals(0.625f, r.x1, 1e-5f)
        val shownH = 4f * ph * vw / pw
        assertEquals((shownH / 2 - vh / 2) / shownH, r.y0, 1e-5f)
        assertEquals((shownH / 2 + vh / 2) / shownH, r.y1, 1e-5f)
        // a quarter of the 4320 px wide image is on screen: 1080 screen pixels
        assertEquals(1080, r.width)
        assertEquals(1080f / 0.25f, r.resolution, 1e-2f)
        assertArrayEquals(floatArrayOf(r.x0, r.y0, r.x1, r.y1), r.rect, 0f)
    }

    @Test
    fun aPannedViewIsClippedToTheImageAndAViewBesideItAsksForNothing() {
        // the image moved right: its left edge is on screen
        val r = ZoomDetail.request(ViewTransform(4f, 2000f, 0f), vw, vh, pw, ph)!!
        assertEquals(0f, r.x0, 0f)
        assertEquals((vw - 380f) / 4320f, r.x1, 1e-5f)
        assertEquals(Math.round((vw - 380f)), r.width)
        // moved completely off screen
        assertNull(ZoomDetail.request(ViewTransform(4f, 3000f, 0f), vw, vh, pw, ph))
    }

    @Test
    fun theImagesOneToOneLimitsTheResolution() {
        // known 1:1: 2000 output pixels per preview width
        val capped = ZoomDetail.request(ViewTransform(4f), vw, vh, pw, ph, maxResolution = 2000f)!!
        assertEquals(500, capped.width)
        // an image barely larger than the preview: rendering it would not be sharper than the preview
        assertNull(ZoomDetail.request(ViewTransform(4f), vw, vh, pw, ph, maxResolution = 1100f))
        // the engine's size limit
        val huge = ZoomDetail.request(ViewTransform(8f), 8000f, 8000f, pw, ph)!!
        assertEquals(EngineProtocol.MAX_REGION_SIDE, huge.width)
    }

    @Test
    fun aRenderCoversTheViewWhenItHoldsTheRectangleAtTheResolution() {
        val want = ZoomDetail.Request(0.3f, 0.3f, 0.5f, 0.6f, 1000)
        val have = ZoomDetail.Rendered(0.29f, 0.29f, 0.51f, 0.61f, pw, ph, 1100, 1500)
        assertTrue(ZoomDetail.covers(have, want))
        // a small pan inside it: still covered
        assertTrue(ZoomDetail.covers(have, ZoomDetail.Request(0.31f, 0.3f, 0.51f, 0.6f, 1000)))
        // panned beyond it, or zoomed in further (more resolution wanted): render again
        assertFalse(ZoomDetail.covers(have, ZoomDetail.Request(0.35f, 0.3f, 0.55f, 0.6f, 1000)))
        assertFalse(ZoomDetail.covers(have, ZoomDetail.Request(0.35f, 0.35f, 0.45f, 0.45f, 1000)))
        // zoomed out a little: the same pixels, slightly less wanted resolution
        assertTrue(ZoomDetail.covers(have, ZoomDetail.Request(0.3f, 0.3f, 0.5f, 0.6f, 900)))
    }

    @Test
    fun aRenderSmallerThanAskedIsTheImagesOneToOne() {
        val asked = ZoomDetail.Request(0.4f, 0.4f, 0.5f, 0.5f, 1080) // 10800 per preview width
        assertNull(ZoomDetail.capped(asked, ZoomDetail.Rendered(0.4f, 0.4f, 0.5f, 0.5f, pw, ph, 1080, 1080)))
        val capped = ZoomDetail.capped(asked, ZoomDetail.Rendered(0.4f, 0.4f, 0.5f, 0.5f, pw, ph, 600, 600))!!
        assertEquals(6000f, capped, 1e-2f)
    }

    @Test
    fun theRenderIsPlacedOverThePreviewWhereItBelongs() {
        val t = ViewTransform(4f, 100f, -50f)
        val r = ZoomDetail.request(t, vw, vh, pw, ph)!!
        val rendered = ZoomDetail.Rendered(r.x0, r.y0, r.x1, r.y1, pw, ph, r.width, 1600)
        val place = ZoomDetail.placement(rendered, t, vw, vh, pw, ph)!!
        // exactly the visible part: the viewport, clipped to the image
        assertEquals(0f, place[0], 1e-2f)
        assertEquals(0f, place[1], 1e-2f)
        assertEquals(vw, place[2], 1e-2f)
        assertEquals(vh, place[3], 1e-2f)
        // it moves with a later pan, like the preview under it
        val panned = ZoomDetail.placement(rendered, ViewTransform(4f, 160f, -50f), vw, vh, pw, ph)!!
        assertEquals(60f, panned[0], 1e-2f)
        // a render for another preview frame (an edit changed the size) is not placed
        assertNull(ZoomDetail.placement(rendered, t, vw, vh, pw, 700))
    }

    @Test
    fun afterAZoomOrPanALittleMoreThanTheViewIsRenderedLikeDesktop() {
        val r = ZoomDetail.Request(0.4f, 0.4f, 0.5f, 0.6f, 1000)
        val e = ZoomDetail.expanded(r)
        assertEquals(1.2f, ZoomDetail.ANTICIPATE_MOVE, 0f)
        assertEquals(0.39f, e.x0, 1e-5f)
        assertEquals(0.51f, e.x1, 1e-5f)
        assertEquals(0.38f, e.y0, 1e-5f)
        assertEquals(0.62f, e.y1, 1e-5f)
        // the same resolution, so 20 % more pixels across
        assertEquals(1200, e.width)
        assertTrue(ZoomDetail.covers(ZoomDetail.Rendered(e.x0, e.y0, e.x1, e.y1, pw, ph, e.width, 2400), r))
        // clipped at the image's edge
        val edge = ZoomDetail.expanded(ZoomDetail.Request(0f, 0.9f, 0.1f, 1f, 1000))
        assertEquals(0f, edge.x0, 0f)
        assertEquals(1f, edge.y1, 0f)
        assertEquals(1100, edge.width)
        // within the engine's limit
        assertEquals(EngineProtocol.MAX_REGION_SIDE, ZoomDetail.expanded(ZoomDetail.Request(0.1f, 0.1f, 0.9f, 0.9f, 4000)).width)
    }

    @Test
    fun theEnginesValuesAreReadSafely() {
        val ok = ZoomDetail.Rendered.of(floatArrayOf(0.1f, 0.2f, 0.3f, 0.4f, 1024f, 683f), 500, 400)!!
        assertEquals(ZoomDetail.Rendered(0.1f, 0.2f, 0.3f, 0.4f, 1024, 683, 500, 400), ok)
        assertEquals(500f / 0.2f, ok.resolution, 1e-2f)
        assertNull(ZoomDetail.Rendered.of(null, 500, 400))
        assertNull(ZoomDetail.Rendered.of(floatArrayOf(0.1f, 0.2f, 0.3f, 0.4f), 500, 400))
        assertNull(ZoomDetail.Rendered.of(floatArrayOf(0.3f, 0.2f, 0.1f, 0.4f, 1024f, 683f), 500, 400))
        assertNull(ZoomDetail.Rendered.of(floatArrayOf(0.1f, Float.NaN, 0.3f, 0.4f, 1024f, 683f), 500, 400))
        assertNull(ZoomDetail.Rendered.of(floatArrayOf(0.1f, 0.2f, 0.3f, 0.4f, 1024f, 683f), 0, 400))
    }

    @Test
    fun anyViewsRequestClipsTheVisibleBoxAndKeepsTheRules() {
        // the editors: a box partly outside the photo, 3 screen px per preview px
        val r = ZoomDetail.requestFor(floatArrayOf(-0.2f, 0.1f, 0.3f, 1.4f), 3f, 1000)!!
        assertEquals(0f, r.x0, 0f)
        assertEquals(1f, r.y1, 0f)
        assertEquals(900, r.width)
        assertEquals(600, ZoomDetail.requestFor(floatArrayOf(0f, 0f, 0.3f, 1f), 3f, 1000, 2000f)!!.width)
        assertNull(ZoomDetail.requestFor(floatArrayOf(0f, 0f, 0.3f, 1f), 1.2f, 1000))
        assertNull(ZoomDetail.requestFor(floatArrayOf(1.2f, 0f, 1.5f, 1f), 3f, 1000))
        assertNull(ZoomDetail.requestFor(null, 3f, 1000))
        assertNull(ZoomDetail.requestFor(floatArrayOf(0f, Float.NaN, 0.3f, 1f), 3f, 1000))
        // the 1:1 is no sharper than the preview: none
        assertNull(ZoomDetail.requestFor(floatArrayOf(0f, 0f, 0.3f, 1f), 3f, 1000, 1100f))
    }

    @Test
    fun theVisiblePartThroughAMappingDropsPointsOutsideThePhoto() {
        // the identity over a 100 x 100 view of a photo filling its middle 50 x 50 (25..75)
        val toPhoto = { x: Float, y: Float -> (x - 25f) / 50f to (y - 25f) / 50f }
        val corners = listOf(25f to 25f, 75f to 25f, 75f to 75f, 25f to 75f)
        assertArrayEquals(floatArrayOf(0f, 0f, 1f, 1f), ZoomDetail.visibleThrough(100f, 100f, corners, 16, toPhoto), 1e-4f)
        // zoomed in: the view shows the photo's middle 50 % (no corner on screen)
        val zoomedIn = { x: Float, y: Float -> 0.25f + x / 200f to 0.25f + y / 200f }
        val far = listOf(-50f to -50f, 150f to -50f, 150f to 150f, -50f to 150f)
        assertArrayEquals(floatArrayOf(0.25f, 0.25f, 0.75f, 0.75f), ZoomDetail.visibleThrough(100f, 100f, far, 16, zoomedIn), 1e-4f)
        // a mapping that fails everywhere (behind a warp's horizon): nothing
        assertNull(ZoomDetail.visibleThrough(100f, 100f, far, 16) { _, _ -> null })
        assertNull(ZoomDetail.bounds(listOf(Float.NaN to 1f)))
    }
}
