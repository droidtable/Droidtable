// SPDX-License-Identifier: GPL-3.0-or-later
package droidtable.storage

/** The orientation module's actions on the current orientation, as darktable's flip module applies them. */
enum class OrientationAction { ROTATE_CCW, ROTATE_CW, FLIP_HORIZONTALLY, FLIP_VERTICALLY }

/**
 * darktable's `dt_image_orientation_t` flags (flip.c, image.h): 1 flips vertically, 2 flips horizontally and 4
 * transposes (swaps x and y); -1 means "follow the photo's own orientation". The actions copy `do_rotate`, `_flip_h`
 * and `_flip_v` of flip.c, so a sequence of buttons reaches the same states as on the desktop.
 */
object ImageOrientation {
    const val AUTO = -1
    const val NONE = 0
    const val FLIP_Y = 1
    const val FLIP_X = 2
    const val SWAP_XY = 4

    /**
     * darktable's flags for an EXIF orientation tag (`dt_image_orientation_to_flip_bits`); `null` for values outside
     * 1..8 (the reader, [EmbeddedPreview.rawOrientation], already reports an out-of-range tag value as 1, matching
     * darktable's default branch, so "auto" agrees with the engine). For the Canon CR2 fixtures (EXIF 1 and 8) the
     * flags equal what "auto" renders, pixel for pixel.
     */
    fun fromExif(tag: Int): Int? = when (tag) {
        1 -> NONE
        2 -> FLIP_X
        3 -> FLIP_Y or FLIP_X
        4 -> FLIP_Y
        5 -> SWAP_XY
        6 -> FLIP_Y or SWAP_XY
        7 -> FLIP_Y or FLIP_X or SWAP_XY
        8 -> FLIP_X or SWAP_XY
        else -> null
    }

    /**
     * The photo's own orientation flags behind an "auto" orientation, from the EXIF tag the reader found
     * ([EmbeddedPreview.rawOrientation], `null` when absent or unreadable). darktable leaves the image orientation
     * at ORIENTATION_NONE when the photo has no EXIF orientation tag (exif.cc only sets `img->orientation` from a
     * tag it finds), so a non-RAW image without a readable tag — a JPEG whose EXIF is the only possible source,
     * e.g. one stripped by a messenger app — resolves to [NONE], exactly like the engine renders it, and the
     * rotate controls work. A RAW container the reader cannot parse at all keeps the orientation unknown (`null`):
     * the engine may still read an orientation from it, so "auto" stays unresolved there.
     */
    fun fromExifTag(tag: Int?, raw: Boolean): Int? = when {
        tag != null -> fromExif(tag)
        !raw -> NONE
        else -> null
    }

    /** The orientation after [action]; [orientation] is a resolved value 0..7. */
    fun apply(action: OrientationAction, orientation: Int): Int {
        require(orientation in 0..7) { "orientation must be resolved" }
        val swapped = orientation and SWAP_XY != 0
        return when (action) {
            OrientationAction.ROTATE_CCW -> (orientation xor if (swapped) FLIP_Y else FLIP_X) xor SWAP_XY
            OrientationAction.ROTATE_CW -> (orientation xor if (swapped) FLIP_X else FLIP_Y) xor SWAP_XY
            OrientationAction.FLIP_HORIZONTALLY -> orientation xor if (swapped) FLIP_Y else FLIP_X
            OrientationAction.FLIP_VERTICALLY -> orientation xor if (swapped) FLIP_X else FLIP_Y
        }
    }
}
