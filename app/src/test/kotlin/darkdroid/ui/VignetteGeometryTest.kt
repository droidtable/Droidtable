// SPDX-License-Identifier: GPL-3.0-or-later
package darkdroid.ui

import darkdroid.storage.EditOutcome
import darkdroid.storage.EditSession
import darkdroid.storage.ModuleLayouts
import darkdroid.storage.TestXmp
import darkdroid.storage.openedOf
import kotlin.math.abs
import org.junit.Assert.*
import org.junit.Test

class VignetteGeometryTest {
    private val p = VignetteGeometry.Params(scale = 80f, falloff = 50f, centerX = 0f, centerY = 0f, autoratio = true, whratio = 1f)
    // a 2000x1000 preview in a 1000x1000 view fits to 1000x500 centered
    private val viewW = 1000f; private val viewH = 1000f
    private val imageW = 2000; private val imageH = 1000

    @Test
    fun viewAndImageCoordinatesRoundTripThroughTheFit() {
        val fit = ViewTransform.fit(viewW, viewH, imageW, imageH)
        assertEquals(1000f, fit.width, 0.001f)
        assertEquals(500f, fit.height, 0.001f)
        val (vx, vy) = VignetteGeometry.imageToView(1000f, 500f, viewW, viewH, imageW, imageH)
        assertEquals(500f, vx, 0.001f) // image center -> view center
        assertEquals(500f, vy, 0.001f)
        val (ix, iy) = VignetteGeometry.viewToImage(vx, vy, viewW, viewH, imageW, imageH)!!
        assertEquals(1000f, ix, 0.001f)
        assertEquals(500f, iy, 0.001f)
        // a degenerate view maps to null
        assertNull(VignetteGeometry.viewToImage(0f, 0f, 0f, 0f, imageW, imageH))
    }

    @Test
    fun centerMapsLikeDesktopVignetteOverlay() {
        val (cx, cy) = VignetteGeometry.centerPx(p, imageW, imageH)
        assertEquals(1000f, cx, 0.001f) // center 0,0 -> image center
        assertEquals(500f, cy, 0.001f)
        val corner = VignetteGeometry.centerPx(p.copy(centerX = 1f, centerY = -1f), imageW, imageH)
        assertEquals(2000f, corner.first, 0.001f)
        assertEquals(0f, corner.second, 0.001f)
    }

    @Test
    fun semiAxesFollowTheDesktopFormulasWithAndWithoutWhratio() {
        // autoratio: semi-axes are scale/200 and (scale+falloff)/200 of the sides
        val (inner, outer) = VignetteGeometry.semiAxes(p, imageW, imageH)
        assertEquals(80f * 0.005f * 2000, inner.first, 0.001f)
        assertEquals(80f * 0.005f * 1000, inner.second, 0.001f)
        assertEquals((80f + 50f) * 0.005f * 2000, outer.first, 0.001f)
        assertEquals((80f + 50f) * 0.005f * 1000, outer.second, 0.001f)
        // autoratio off, landscape, whratio 0.5: w and fx scale by whratio, h and fy by the side factor
        val fixed = VignetteGeometry.semiAxes(p.copy(autoratio = false, whratio = 0.5f), imageW, imageH)
        assertEquals(inner.first * 0.5f, fixed.first.first, 0.001f)
        assertEquals(inner.second * 2f, fixed.first.second, 0.001f)
        assertEquals(outer.first * 0.5f, fixed.second.first, 0.001f)
        assertEquals(outer.second * 2f, fixed.second.second, 0.001f)
    }

    @Test
    fun handlesSitOnCenterAndRingCardinalPointsInViewCoordinates() {
        val hs = VignetteGeometry.handles(p, viewW, viewH, imageW, imageH)
        assertEquals(9, hs.size) // center + 4 inner + 4 outer
        assertEquals(VignetteGeometry.Handle.CENTER, hs[0].handle)
        assertEquals(500f, hs[0].x, 0.01f)
        assertEquals(500f, hs[0].y, 0.01f)
        // inner right handle: image x = center + 80*0.005*2000 = 1000+800 -> view 500 + 800*0.5 = 900
        val innerRight = hs.first { it.handle == VignetteGeometry.Handle.INNER && it.axis == VignetteGeometry.Axis.X && it.x > 500f }
        assertEquals(900f, innerRight.x, 0.01f)
        assertEquals(500f, innerRight.y, 0.01f)
        // outer top handle: image y = 500 - 130*0.005*1000 = 500-650 -> view 500 - 650*0.5 = 175
        val outerTop = hs.first { it.handle == VignetteGeometry.Handle.OUTER && it.axis == VignetteGeometry.Axis.Y && it.y < 500f }
        assertEquals(175f, outerTop.y, 0.01f)
    }

    @Test
    fun handleAtFindsTheNearestHandleWithinToleranceOnly() {
        val hs = VignetteGeometry.handles(p, viewW, viewH, imageW, imageH)
        val center = hs.first { it.handle == VignetteGeometry.Handle.CENTER }
        assertEquals(center, VignetteGeometry.handleAt(center.x + 5f, center.y - 5f, hs))
        assertNull(VignetteGeometry.handleAt(0f, 0f, hs)) // far from every handle
        assertNull(VignetteGeometry.handleAt(center.x + 100f, center.y, hs))
    }

    @Test
    fun draggingTheCenterMovesItClampedToMinusOneOne() {
        val hs = VignetteGeometry.handles(p, viewW, viewH, imageW, imageH)
        val center = hs.first { it.handle == VignetteGeometry.Handle.CENTER }
        // drag to the image's right edge (view x = 1000 -> image x = 2000)
        val moved = VignetteGeometry.dragTo(center, 2000f, 500f, p, imageW, imageH)
        assertEquals(1f, moved.centerX, 0.001f)
        assertEquals(0f, moved.centerY, 0.001f)
        // beyond the edge clamps
        val clamped = VignetteGeometry.dragTo(center, 9999f, -50f, p, imageW, imageH)
        assertEquals(1f, clamped.centerX, 0.001f)
        assertEquals(-1f, clamped.centerY, 0.001f)
    }

    @Test
    fun draggingAnInnerHandleSetsTheScaleFromItsAxisAndClamps() {
        val hs = VignetteGeometry.handles(p, viewW, viewH, imageW, imageH)
        val innerRight = hs.first { it.handle == VignetteGeometry.Handle.INNER && it.axis == VignetteGeometry.Axis.X && it.x > 500f }
        // image x 1500 -> (1500-1000)/2000 = 0.25 -> scale 50
        val r = VignetteGeometry.dragTo(innerRight, 1500f, 500f, p, imageW, imageH)
        assertEquals(50f, r.scale, 0.001f)
        assertEquals(50f, r.falloff, 0.001f) // untouched
        // the radius is the absolute axis distance: at the center it is 0, far out it clamps to 200
        assertEquals(0f, VignetteGeometry.dragTo(innerRight, 1000f, 500f, p, imageW, imageH).scale, 0.001f)
        assertEquals(100f, VignetteGeometry.dragTo(innerRight, 0f, 500f, p, imageW, imageH).scale, 0.001f)
        assertEquals(200f, VignetteGeometry.dragTo(innerRight, 5000f, 500f, p, imageW, imageH).scale, 0.001f)
        // a vertical inner handle reads the y axis with the absolute distance too
        val innerTop = hs.first { it.handle == VignetteGeometry.Handle.INNER && it.axis == VignetteGeometry.Axis.Y && it.y < 500f }
        assertEquals(50f, VignetteGeometry.dragTo(innerTop, 1000f, 750f, p, imageW, imageH).scale, 0.001f)
        // image y 250 -> |500-250|/1000 = 0.25 -> scale 50
        assertEquals(50f, VignetteGeometry.dragTo(innerTop, 1000f, 250f, p, imageW, imageH).scale, 0.001f)
    }

    @Test
    fun theLeftAndBottomHandlesWorkToo() {
        val hs = VignetteGeometry.handles(p, viewW, viewH, imageW, imageH)
        // the left inner handle sits at image x = 1000-800 = 200 (view 100); dragging it left must grow the scale
        val innerLeft = hs.first { it.handle == VignetteGeometry.Handle.INNER && it.axis == VignetteGeometry.Axis.X && it.x < 500f }
        assertEquals(100f, innerLeft.x, 0.01f)
        // |250-1000|/2000 = 0.375 -> scale 75
        assertEquals(75f, VignetteGeometry.dragTo(innerLeft, 250f, 500f, p, imageW, imageH).scale, 0.001f)
        // the bottom inner handle sits at image y = 500+400 = 900 (view 700); dragging down must grow the scale
        val innerBottom = hs.first { it.handle == VignetteGeometry.Handle.INNER && it.axis == VignetteGeometry.Axis.Y && it.y > 500f }
        assertEquals(700f, innerBottom.y, 0.01f)
        // |500-750|/1000 = 0.25 -> scale 50
        assertEquals(50f, VignetteGeometry.dragTo(innerBottom, 1000f, 750f, p, imageW, imageH).scale, 0.001f)
        // the left outer handle: image x 100 -> |100-1000|/2000 = 0.45 -> total 90 -> falloff 90-80 = 10
        val outerLeft = hs.first { it.handle == VignetteGeometry.Handle.OUTER && it.axis == VignetteGeometry.Axis.X && it.x < 500f }
        assertEquals(10f, VignetteGeometry.dragTo(outerLeft, 100f, 500f, p, imageW, imageH).falloff, 0.001f)
        // the bottom outer handle: image y 950 -> |500-950|/1000 = 0.45 -> total 90 -> falloff 10
        val outerBottom = hs.first { it.handle == VignetteGeometry.Handle.OUTER && it.axis == VignetteGeometry.Axis.Y && it.y > 500f }
        assertEquals(10f, VignetteGeometry.dragTo(outerBottom, 1000f, 950f, p, imageW, imageH).falloff, 0.001f)
        // inside the inner ring the falloff clamps to 0: image y 600 -> |500-600|/1000 = 0.1 -> total 20 -> falloff 0
        assertEquals(0f, VignetteGeometry.dragTo(outerBottom, 1000f, 600f, p, imageW, imageH).falloff, 0.001f)
    }

    @Test
    fun draggingAnOuterHandleSetsTheFalloffRelativeToTheScaleAndClamps() {
        val hs = VignetteGeometry.handles(p, viewW, viewH, imageW, imageH)
        val outerRight = hs.first { it.handle == VignetteGeometry.Handle.OUTER && it.axis == VignetteGeometry.Axis.X && it.x > 500f }
        // image x 1800 -> 0.4 -> total 80 -> falloff 80-80 = 0
        assertEquals(0f, VignetteGeometry.dragTo(outerRight, 1800f, 500f, p, imageW, imageH).falloff, 0.001f)
        // image x 1900 -> 0.45 -> total 90 -> falloff 10
        assertEquals(10f, VignetteGeometry.dragTo(outerRight, 1900f, 500f, p, imageW, imageH).falloff, 0.001f)
        // cannot exceed 200 - scale
        assertEquals(120f, VignetteGeometry.dragTo(outerRight, 9000f, 500f, p, imageW, imageH).falloff, 0.001f)
        assertEquals(80f, VignetteGeometry.dragTo(outerRight, 9000f, 500f, p, imageW, imageH).scale, 0.001f)
    }

    @Test
    fun ringDragsRoundTripAndFollowThePointerForEveryAspectMode() {
        for ((w, h) in listOf(2000 to 1000, 683 to 1024, 1000 to 1000)) {
            for (auto in listOf(false, true)) {
                for (ratio in listOf(0.25f, 0.5f, 1f, 1.5f, 1.75f)) {
                    val initial = p.copy(autoratio = auto, whratio = ratio, centerX = 0.2f, centerY = -0.3f)
                    val handles = VignetteGeometry.handles(initial, viewW, viewH, w, h)
                    for ((index, handle) in handles.withIndex()) {
                        if (handle.handle == VignetteGeometry.Handle.CENTER) continue
                        val label = "$w x $h auto=$auto ratio=$ratio handle=$handle"
                        val (ix, iy) = VignetteGeometry.viewToImage(handle.x, handle.y, viewW, viewH, w, h)!!
                        val unchanged = VignetteGeometry.dragTo(handle, ix, iy, initial, w, h)
                        assertEquals(label, initial.scale, unchanged.scale, 0.001f)
                        assertEquals(label, initial.falloff, unchanged.falloff, 0.001f)
                        val target = if (handle.handle == VignetteGeometry.Handle.INNER) {
                            initial.copy(scale = 100f)
                        } else {
                            initial.copy(falloff = 70f)
                        }
                        val targetHandle = VignetteGeometry.handles(target, viewW, viewH, w, h)[index]
                        val (tx, ty) = VignetteGeometry.viewToImage(targetHandle.x, targetHandle.y, viewW, viewH, w, h)!!
                        val moved = VignetteGeometry.dragTo(handle, tx, ty, initial, w, h)
                        assertEquals(label, target.scale, moved.scale, 0.001f)
                        assertEquals(label, target.falloff, moved.falloff, 0.001f)
                        assertEquals(label, initial.centerX, moved.centerX, 0f)
                        assertEquals(label, initial.centerY, moved.centerY, 0f)
                    }
                }
            }
        }
    }

    @Test
    fun portraitDefaultHorizontalDragInvertsTheDrawnRadiusEvenFromZeroScale() {
        val initial = p.copy(autoratio = false)
        val handle = VignetteGeometry.HandlePos(VignetteGeometry.Handle.INNER, VignetteGeometry.Axis.X, 0f, 0f)
        val ix = 341.5f + 409.6f
        assertEquals(80f, VignetteGeometry.dragTo(handle, ix, 512f, initial, 683, 1024).scale, 0.001f)
        assertEquals(80f, VignetteGeometry.dragTo(handle, ix, 512f, initial.copy(scale = 0f), 683, 1024).scale, 0.001f)
        val outer = handle.copy(handle = VignetteGeometry.Handle.OUTER)
        assertEquals(80f, VignetteGeometry.dragTo(outer, ix, 512f, initial.copy(scale = 0f, falloff = 0f), 683, 1024).falloff, 0.001f)
    }

    @Test
    fun collapsedManualAxesLeaveParamsUnchangedWhileTheOtherAxisStillWorks() {
        for ((w, h) in listOf(2000 to 1000, 683 to 1024)) {
            for (ratio in listOf(0f, 2f)) {
                val initial = p.copy(autoratio = false, whratio = ratio)
                val collapsed = if (ratio == 0f) VignetteGeometry.Axis.X else VignetteGeometry.Axis.Y
                for (ring in listOf(VignetteGeometry.Handle.INNER, VignetteGeometry.Handle.OUTER)) {
                    val handle = VignetteGeometry.HandlePos(ring, collapsed, 0f, 0f)
                    assertEquals(initial, VignetteGeometry.dragTo(handle, 9999f, 9999f, initial, w, h))
                    val otherAxis = if (collapsed == VignetteGeometry.Axis.X) VignetteGeometry.Axis.Y else VignetteGeometry.Axis.X
                    val moved = VignetteGeometry.dragTo(handle.copy(axis = otherAxis), 9999f, 9999f, initial, w, h)
                    if (ring == VignetteGeometry.Handle.INNER) {
                        assertEquals(200f, moved.scale, 0f)
                    } else {
                        assertEquals(120f, moved.falloff, 0f)
                    }
                }
            }
        }
    }

    @Test
    fun unlinkedModeDropsTheOuterHandlesAndDrivesWhratioFromTheInnerRing() {
        // linked (default): 9 handles, outer ring present
        assertEquals(9, VignetteGeometry.handles(p, viewW, viewH, imageW, imageH, linked = true).size)
        assertTrue(VignetteGeometry.handles(p, viewW, viewH, imageW, imageH, linked = true).any { it.handle == VignetteGeometry.Handle.OUTER })
        // unlinked: only center + 4 inner handles
        val hs = VignetteGeometry.handles(p, viewW, viewH, imageW, imageH, linked = false)
        assertEquals(5, hs.size)
        assertTrue(hs.none { it.handle == VignetteGeometry.Handle.OUTER })
        // the outer right handle (view x = 500 + 1300*0.5 = 1150) is gone when unlinked
        assertNull(VignetteGeometry.handleAt(1150f, 500f, VignetteGeometry.handles(p, viewW, viewH, imageW, imageH, linked = false)))
        assertEquals(VignetteGeometry.Handle.OUTER, VignetteGeometry.handleAt(1150f, 500f, VignetteGeometry.handles(p, viewW, viewH, imageW, imageH, linked = true))!!.handle)
        // an unlinked inner drag reshapes the ellipse: the grabbed axis follows the pointer, the other keeps its length
        val manual = p.copy(autoratio = false) // landscape whratio 1: inner semi-axes 800 x 800 image px
        val mhs = VignetteGeometry.handles(manual, viewW, viewH, imageW, imageH, linked = false)
        val innerRight = mhs.first { it.handle == VignetteGeometry.Handle.INNER && it.axis == VignetteGeometry.Axis.X && it.x > 500f }
        val innerTop = mhs.first { it.handle == VignetteGeometry.Handle.INNER && it.axis == VignetteGeometry.Axis.Y && it.y < 500f }
        // narrower: w 400, h 800 -> aspect 0.5 -> whratio 0.5, scale unchanged (height is the long axis)
        val narrow = VignetteGeometry.dragTo(innerRight, 1400f, 500f, manual, imageW, imageH, linked = false)
        assertEquals(0.5f, narrow.whratio, 0.001f)
        assertEquals(80f, narrow.scale, 0.001f)
        // wider: w 1600, h 800 -> aspect 2 -> whratio 1.5, scale grows with the long axis to 160
        val wide = VignetteGeometry.dragTo(innerRight, 2600f, 500f, manual, imageW, imageH, linked = false)
        assertEquals(1.5f, wide.whratio, 0.001f)
        assertEquals(160f, wide.scale, 0.001f)
        // flatter: h 400, w 800 -> aspect 2 -> whratio 1.5, scale stays 80
        val flat = VignetteGeometry.dragTo(innerTop, 1000f, 100f, manual, imageW, imageH, linked = false)
        assertEquals(1.5f, flat.whratio, 0.001f)
        assertEquals(80f, flat.scale, 0.001f)
        // grabbing a handle without moving keeps the shape (the old pointer-aspect math jumped to 0 or 2 here)
        val (hx, hy) = VignetteGeometry.viewToImage(innerRight.x, innerRight.y, viewW, viewH, imageW, imageH)!!
        assertEquals(1f, VignetteGeometry.dragTo(innerRight, hx, hy, manual, imageW, imageH, linked = false).whratio, 0.001f)
        // linked drags still drive scale/falloff
        assertEquals(50f, VignetteGeometry.dragTo(innerRight, 1500f, 500f, p, imageW, imageH, linked = true).scale, 0.001f)
        assertEquals(1f, VignetteGeometry.dragTo(innerRight, 1500f, 500f, p, imageW, imageH, linked = true).whratio, 0.001f)
    }

    @Test
    fun unlinkedDragsMoveOnlyTheGrabbedAxisForEveryOrientationAndRatio() {
        for ((w, h) in listOf(2000 to 1000, 683 to 1024, 1000 to 1000)) {
            for (ratio in listOf(0.25f, 0.5f, 1f, 1.5f, 1.75f)) {
                val initial = p.copy(autoratio = false, whratio = ratio, scale = 60f, centerX = 0.2f, centerY = -0.3f)
                val (cx, cy) = VignetteGeometry.centerPx(initial, w, h)
                val (inner, _) = VignetteGeometry.semiAxes(initial, w, h)
                for (axis in VignetteGeometry.Axis.values()) {
                    val handle = VignetteGeometry.HandlePos(VignetteGeometry.Handle.INNER, axis, 0f, 0f)
                    for (factor in listOf(1f, 0.6f, 1.4f)) {
                        val label = "$w x $h ratio=$ratio axis=$axis factor=$factor"
                        val (ix, iy) = if (axis == VignetteGeometry.Axis.X) (cx + inner.first * factor) to cy
                                       else cx to (cy - inner.second * factor)
                        val moved = VignetteGeometry.dragTo(handle, ix, iy, initial, w, h, linked = false)
                        val (axes, _) = VignetteGeometry.semiAxes(moved, w, h)
                        val expectW = if (axis == VignetteGeometry.Axis.X) inner.first * factor else inner.first
                        val expectH = if (axis == VignetteGeometry.Axis.Y) inner.second * factor else inner.second
                        assertEquals(label, expectW, axes.first, 0.01f)
                        assertEquals(label, expectH, axes.second, 0.01f)
                        assertEquals(label, initial.falloff, moved.falloff, 0f)
                        if (factor == 1f) assertEquals(label, ratio, moved.whratio, 0.001f)
                    }
                }
            }
        }
    }

    @Test
    fun theModelExposesAndAcceptsTheOverlayParamsAsOneEdit() {
        val m = DarkroomModel(EditSession(openedOf(TestXmp.build(items = listOf(TestXmp.exposureItem(0f))))))
        val params = m.vignetteParams()!!
        assertEquals(80f, params.scale, 0f)
        assertEquals(50f, params.falloff, 0f)
        assertEquals(0f, params.centerX, 0f)
        assertTrue(params.autoratio.not()) // default autoratio is off
        assertEquals(1f, params.whratio, 0f)
        val dragged = params.copy(scale = 120f, falloff = 90f, centerX = 0.25f, centerY = -0.5f, whratio = 1.5f)
        assertEquals(EditOutcome.APPLIED, m.acceptVignetteEditor(dragged))
        assertEquals(listOf("vignette"), m.session.edits.map { it.operation })
        val edit = m.session.edits.single()
        assertEquals(120f, ModuleLayouts.read(ModuleLayouts.VIGNETTE_SCALE, edit.params), 0f)
        assertEquals(90f, ModuleLayouts.read(ModuleLayouts.VIGNETTE_FALLOFF, edit.params), 0f)
        assertEquals(0.25f, ModuleLayouts.read(ModuleLayouts.VIGNETTE_CENTER_X, edit.params), 0f)
        assertEquals(-0.5f, ModuleLayouts.read(ModuleLayouts.VIGNETTE_CENTER_Y, edit.params), 0f)
        assertEquals(1.5f, ModuleLayouts.read(ModuleLayouts.VIGNETTE_WHRATIO, edit.params), 0f)
        // a wrong-version instance is not editable
        val broken = DarkroomModel(EditSession(openedOf(TestXmp.build(items = listOf(
            TestXmp.exposureItem(0f),
            TestXmp.Item("vignette", 0, TestXmp.gz(ByteArray(44)), modversion = 3),
        )))))
        assertNull(broken.vignetteParams())
        assertEquals(EditOutcome.UNSUPPORTED_MODULE_VERSION, broken.acceptVignetteEditor(dragged))
    }
}
