// SPDX-License-Identifier: GPL-3.0-or-later
package droidtable.ui

import android.graphics.Bitmap
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate

/** Clears the editors' zoomed view and percent when the editor leaves the screen. */
@Composable
internal fun EditorZoomDisposal(model: DarkroomViewModel) {
    DisposableEffect(Unit) { onDispose { model.editorZoomView(null, null, null) } }
}

/** Whether [zoomed] is a render of [source] (the photo the editor draws now, at its size). */
internal fun EditorZoomed.shows(source: Bitmap): Boolean =
    this.source === source && rendered.previewWidth == source.width && rendered.previewHeight == source.height

/**
 * Draws [zoomed] ([image] is its bitmap) over the photo [source] drawn at [left], [top], [width] x [height]: its
 * rectangle of the photo at the same place, sharper. Nothing when it shows another photo.
 */
internal fun DrawScope.drawEditorZoomed(
    zoomed: EditorZoomed?, image: ImageBitmap?, source: Bitmap, left: Float, top: Float, width: Float, height: Float,
) {
    if (zoomed == null || image == null || !zoomed.shows(source)) return
    val r = zoomed.rendered
    translate(left + r.x0 * width, top + r.y0 * height) {
        scale((r.x1 - r.x0) * width / image.width, (r.y1 - r.y0) * height / image.height, pivot = Offset.Zero) {
            drawImage(image)
        }
    }
}
