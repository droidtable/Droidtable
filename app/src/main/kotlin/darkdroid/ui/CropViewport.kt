// SPDX-License-Identifier: GPL-3.0-or-later
package darkdroid.ui

import kotlin.math.min

/**
 * Where a full-screen editor draws the image: an [imageWidth] x [imageHeight] image fitted into a
 * [canvasWidth] x [canvasHeight] area, [inset] pixels from each side so the handles on the image border stay
 * touchable. [scale]/[offsetX]/[offsetY] zoom and pan the image about the canvas centre (a [ViewTransform]);
 * at the default 1/0/0 the plain fit is drawn. Converts between touch pixels and the image's fractions.
 */
class CropViewport(
    canvasWidth: Float, canvasHeight: Float, imageWidth: Int, imageHeight: Int, inset: Float,
    scale: Float = 1f, offsetX: Float = 0f, offsetY: Float = 0f,
) {
    val width: Float
    val height: Float
    val left: Float
    val top: Float

    init {
        val availableW = (canvasWidth - 2 * inset).coerceAtLeast(0f)
        val availableH = (canvasHeight - 2 * inset).coerceAtLeast(0f)
        val fit = if (imageWidth <= 0 || imageHeight <= 0) 0f else min(availableW / imageWidth, availableH / imageHeight)
        width = imageWidth * fit * scale
        height = imageHeight * fit * scale
        left = (canvasWidth - width) / 2 + offsetX
        top = (canvasHeight - height) / 2 + offsetY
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
