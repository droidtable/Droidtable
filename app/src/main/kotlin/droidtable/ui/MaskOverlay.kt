// SPDX-License-Identifier: GPL-3.0-or-later
package droidtable.ui

/**
 * The mask editor's "show mask" overlay from the engine's plain mask render (protocol 17): the PNG is the mask
 * as gray (1 where the mask is 1), and the overlay is yellow with that mask as its alpha. Drawn over the
 * preview the editor already shows, the result is preview*(1-m) + yellow*m, the color image outside the mask
 * and full yellow inside, while the photo itself stays the same while the mask is edited.
 */
object MaskOverlay {
    private const val YELLOW_RGB = 0xFFFF00

    /** Turns ARGB pixels of the gray mask PNG into yellow ARGB pixels whose alpha is the mask (the red channel). */
    fun tint(gray: IntArray): IntArray = IntArray(gray.size) { k -> (((gray[k] ushr 16) and 0xFF) shl 24) or YELLOW_RGB }
}
