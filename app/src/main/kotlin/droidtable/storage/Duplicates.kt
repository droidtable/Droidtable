// SPDX-License-Identifier: GPL-3.0-or-later
package droidtable.storage

/**
 * darktable's duplicate-manager naming: a duplicate of the image `IMG_8136.CR2` gets the sidecar
 * `IMG_8136_01.CR2.xmp` — the index goes in front of the image extension, two digits, next free index — and the
 * RAW file itself is never copied; every duplicate shares the same RAW and has its own sidecar.
 * JVM-tested (DuplicatesTest).
 */
object Duplicates {
    private fun splitImageName(rawName: String): Pair<String, String> {
        val dot = rawName.lastIndexOf('.')
        return if (dot > 0) rawName.substring(0, dot) to rawName.substring(dot) else rawName to ""
    }

    /** The sidecar file name of duplicate [index] of the image [rawName], e.g. `IMG_8136_01.CR2.xmp`. */
    fun sidecarName(rawName: String, index: Int): String {
        val (base, ext) = splitImageName(rawName)
        return base + "_" + index.toString().padStart(2, '0') + ext + ".xmp"
    }

    /**
     * The duplicate index when [sidecarName] is a duplicate sidecar of the image [rawName]
     * (`<base>_NN.<ext>.xmp`), else `null`. The `_NN` must sit in front of the image extension, so
     * `IMG_2.CR2_01.xmp` is not a duplicate of `IMG_2.CR2`. Matching ignores case, like the provider.
     */
    fun indexOf(sidecarName: String, rawName: String): Int? {
        val (base, ext) = splitImageName(rawName)
        val pattern = Regex("^" + Regex.escape(base) + "_(\\d+)" + Regex.escape(ext) + "\\.xmp$", RegexOption.IGNORE_CASE)
        return pattern.find(sidecarName)?.groupValues?.get(1)?.toIntOrNull()
    }

    /** The next free duplicate index for [rawName] given the folder's existing file names (1 when there is none). */
    fun nextIndex(rawName: String, existingNames: Collection<String>): Int =
        existingNames.mapNotNull { indexOf(it, rawName) }.maxOrNull()?.plus(1) ?: 1
}
