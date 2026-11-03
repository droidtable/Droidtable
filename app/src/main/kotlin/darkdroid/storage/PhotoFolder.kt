// SPDX-License-Identifier: GPL-3.0-or-later
package darkdroid.storage

/** One entry of a folder listing; [uri] is opaque to this class (a content URI string on Android). */
data class FolderEntry(val name: String, val uri: String, val size: Long? = null, val isDirectory: Boolean = false)

/** An image and the sidecar next to it, if there is one. [raw] is also used for non-RAW source images. */
data class PhotoItem(val raw: FolderEntry, val sidecar: FolderEntry?) {
    /** darktable's name for the sidecar: the source image's file name plus `.xmp`. */
    val sidecarName: String get() = raw.name + ".xmp"
}

/**
 * Pairs the image files of a folder with their sidecars (the sidecar is never picked by hand; it is
 * the `<image file name>.xmp` in the same folder). RAW-only by default; the Lighttable keeps the full image listing
 * so its filters can change without reading the provider again. Duplicate versions (`<name>_01.<ext>.xmp`) are not paired.
 */
object PhotoFolder {
    val RAW_EXTENSIONS = setOf(
        "cr2", "cr3", "crw", "nef", "nrw", "arw", "srf", "sr2", "dng", "raf", "orf", "rw2", "pef", "srw", "rwl", "iiq",
        "3fr", "erf", "mef", "mos", "kdc", "dcr", "x3f", "gpr",
    )
    val NON_RAW_EXTENSIONS = setOf(
        "jpg", "jpeg", "jpe", "png", "tif", "tiff", "ppm", "pfm", "exr", "hdr", "rgbe", "avif", "heic", "heif", "jp2", "j2k",
    )

    fun isRaw(name: String): Boolean = name.substringAfterLast('.', "").lowercase() in RAW_EXTENSIONS

    fun isImage(name: String): Boolean = isRaw(name) || name.substringAfterLast('.', "").lowercase() in NON_RAW_EXTENSIONS

    fun items(entries: List<FolderEntry>, includeNonRaw: Boolean = false): List<PhotoItem> {
        val files = entries.filter { !it.isDirectory }
        val sidecars = files.filter { it.name.endsWith(".xmp", ignoreCase = true) }
        return files.filter { if (includeNonRaw) isImage(it.name) else isRaw(it.name) }
            .sortedBy { it.name.lowercase() }
            .map { raw ->
                val wanted = raw.name + ".xmp"
                // darktable writes the exact name; a provider that changes case is still the same sidecar
                val sidecar = sidecars.firstOrNull { it.name == wanted } ?: sidecars.firstOrNull { it.name.equals(wanted, ignoreCase = true) }
                PhotoItem(raw, sidecar)
            }
    }
}