// SPDX-License-Identifier: GPL-3.0-or-later
package darkdroid.ui

import kotlin.math.abs

/**
 * The full-screen crop editor's state: the box, the aspect ratio [d]:[n] and a drag in progress, in fractions of the
 * uncropped image whose width / height is [frameAspect]. Nothing reaches the edit session until the editor is accepted
 * ([DarkroomModel.acceptCropEditor]); cancelling simply drops this object. Positions are fractions of the image too:
 * the Compose overlay converts touch pixels before calling [press]/[move].
 */
class CropEditor(box: CropBox, d: Int, n: Int, val frameAspect: Double) {
    var box: CropBox = box
        private set
    var d: Int = d
        private set
    var n: Int = n
        private set

    private var drag: CropGeometry.Drag? = null
    private var startX = 0f
    private var startY = 0f

    val aspectIndex: Int get() = CropGeometry.aspectIndex(d, n)

    /** The portrait/landscape toggle (crop.c: a negative `ratio_d`). */
    val portrait: Boolean get() = d < 0

    /** Whether a drag is in progress, and which part of the box it holds ([CropGeometry.GRAB_LEFT] ...). */
    val grab: Int? get() = drag?.grab

    /** crop.c `_event_aspect_presets_changed`: a preset is landscape again, applied to the box's height. */
    fun setAspect(index: Int) {
        val preset = CropGeometry.ASPECTS.getOrNull(index) ?: return
        d = abs(preset.d)
        n = preset.n
        box = CropGeometry.applyAspect(box, CropGeometry.GRAB_HORIZONTAL, d, n, frameAspect)
    }

    /** crop.c `_event_key_swap`: toggles portrait/landscape and fits the box by the matching dimension. */
    fun togglePortrait() {
        d = -d
        val horizontal = (frameAspect >= 1) == (d < 0)
        box = CropGeometry.applyAspect(
            box, if (horizontal) CropGeometry.GRAB_HORIZONTAL else CropGeometry.GRAB_VERTICAL, d, n, frameAspect,
        )
    }

    /** Starts a drag at ([px], [py]) when it is within [tolX]/[tolY] of the box; `false` when it misses the box. */
    fun press(px: Float, py: Float, tolX: Float, tolY: Float): Boolean {
        val grab = CropGeometry.grabAt(box, px, py, tolX, tolY)
        if (grab == CropGeometry.GRAB_NONE) return false
        drag = CropGeometry.startDrag(box, grab, px, py)
        startX = px
        startY = py
        return true
    }

    fun move(px: Float, py: Float) {
        val current = drag ?: return
        box = CropGeometry.dragTo(box, current, startX, startY, px, py, d, n, frameAspect)
    }

    fun release() {
        drag = null
    }
}
