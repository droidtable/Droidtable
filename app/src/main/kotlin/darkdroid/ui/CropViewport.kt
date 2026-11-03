// SPDX-License-Identifier: GPL-3.0-or-later
package darkdroid.ui

import kotlin.math.min

/**
 * Where the full-screen crop editor draws the uncropped image: an [imageWidth] x [imageHeight] image fitted into a
 * [canvasWidth] x [canvasHeight] area, [inset] pixels from each side so the handles on the image border stay
 * touchable. Converts between touch pixels and the [CropEditor]'s image fractions.
 */
class CropViewport(canvasWidth: Float, canvasHeight: Float, imageWidth: Int, imageHeight: Int, inset: Float) {
    val width: Float
    val height: Float
    val left: Float
    val top: Float

    init {
        val availableW = (canvasWidth - 2 * inset).coerceAtLeast(0f)
        val availableH = (canvasHeight - 2 * inset).coerceAtLeast(0f)
        val scale = if (imageWidth <= 0 || imageHeight <= 0) 0f else min(availableW / imageWidth, availableH / imageHeight)
        width = imageWidth * scale
        height = imageHeight * scale
        left = (canvasWidth - width) / 2
        top = (canvasHeight - height) / 2
    }

    /** Whether the image has a drawable size. */
    val usable: Boolean get() = width > 0 && height > 0

    fun fractionX(px: Float): Float = (px - left) / width
    fun fractionY(py: Float): Float = (py - top) / height
    fun pixelX(fraction: Float): Float = left + fraction * width
    fun pixelY(fraction: Float): Float = top + fraction * height

    /** A touch tolerance of [pixels] as fractions of the image's width and height. */
    fun toleranceX(pixels: Float): Float = pixels / width
    fun toleranceY(pixels: Float): Float = pixels / height
}
