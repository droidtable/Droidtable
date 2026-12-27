// SPDX-License-Identifier: GPL-3.0-or-later
package droidtable.storage

/**
 * One entry of a folder listing; [uri] is opaque to this class (a content URI string on Android). [lastModified]
 * (milliseconds, `null` when the provider does not report it) lets the Lighttable notice a sidecar that changed
 * outside the app.
 */
data class FolderEntry(
    val name: String,
    val uri: String,
    val size: Long? = null,
    val isDirectory: Boolean = false,
    val lastModified: Long? = null,
)

/** An image and the sidecar next to it, if there is one. [raw] is also used for non-RAW source images. */
data class PhotoItem(val raw: FolderEntry, val sidecar: FolderEntry?) {
    /** The sidecar's actual file name, or darktable's `<image>.xmp` when none exists yet. */
    val sidecarName: String get() = sidecar?.name ?: raw.name + ".xmp"

    /** What the Lighttable shows: the sidecar's image name for duplicates (`IMG_8136_01.CR2`), else the image name. */
    val displayName: String
        get() = sidecar?.name?.let { Regex("\\.xmp$", RegexOption.IGNORE_CASE).replace(it, "") } ?: raw.name

    /** Identity of the tile and the engine session: the sidecar document when there is one (duplicates share the RAW). */
    val key: String get() = sidecar?.uri ?: raw.uri

    /** True for darktable's duplicate versions (`<name>_NN.<ext>.xmp`), which share the image file with its primary. */
    val isDuplicate: Boolean get() = sidecar != null && !sidecar.name.equals(raw.name + ".xmp", ignoreCase = true)

    /**
     * The lighttable thumbnail's store key: the image file for the primary version (stored thumbnails keep working
     * when its sidecar is created or deleted), the duplicate's own sidecar for a duplicate, so every version shows its
     * own edits instead of sharing the primary's thumbnail.
     */
    val thumbnailKey: String get() = if (isDuplicate) sidecar!!.uri else raw.uri
}

/**
 * Pairs the image files of a folder with their sidecars (the sidecar is never picked by hand; it is
 * the `<image file name>.xmp` in the same folder). darktable's duplicate versions (`<name>_01.<ext>.xmp`, see
 * [Duplicates]) pair to the same image as additional items, after the exact sidecar was consumed — so a real image
 * `IMG_0001_01.CR2` keeps its exact sidecar `IMG_0001_01.CR2.xmp` and is not mistaken for a duplicate of `IMG_0001.CR2`.
 * RAW-only by default; the Lighttable keeps the full image listing so its filters can change without reading the
 * provider again.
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
        val images = files.filter { if (includeNonRaw) isImage(it.name) else isRaw(it.name) }
        val used = HashSet<String>() // sidecar names already paired, lowercased
        val exact = HashMap<String, FolderEntry?>() // image uri -> its exact sidecar
        for (image in images) {
            val wanted = image.name + ".xmp"
            // darktable writes the exact name; a provider that changes case is still the same sidecar
            val sidecar = sidecars.firstOrNull { it.name == wanted } ?: sidecars.firstOrNull { it.name.equals(wanted, ignoreCase = true) }
            if (sidecar != null) used += sidecar.name.lowercase()
            exact[image.uri] = sidecar
        }
        val out = mutableListOf<PhotoItem>()
        for (image in images) {
            out += PhotoItem(image, exact[image.uri])
            // the image's duplicate versions, after its exact sidecar was consumed
            for (sidecar in sidecars) {
                if (sidecar.name.lowercase() in used) continue
                if (Duplicates.indexOf(sidecar.name, image.name) != null) {
                    used += sidecar.name.lowercase()
                    out += PhotoItem(image, sidecar)
                }
            }
        }
        return out.sortedBy { it.displayName.lowercase() }
    }
}