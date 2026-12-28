// SPDX-License-Identifier: GPL-3.0-or-later
package droidtable.storage

/**
 * The edit state a Lighttable thumbnail depends on (issue #5). [altered] is darktable's `dt_image_altered`: true when
 * the photo's history differs from both its basic and its auto-applied history, so darktable shows a pixelpipe render
 * instead of the camera's embedded preview. [version] identifies the sidecar content a thumbnail was rendered from: the
 * SHA-256 of the sidecar without its rating and color labels ([SidecarLabels.fingerprint], so a star change never
 * re-renders), or [NO_SIDECAR]. A stored render with a different version is stale. [labels] are the photo's rating
 * and color labels (issue #6).
 */
data class EditState(val altered: Boolean, val version: String, val labels: PhotoLabels = PhotoLabels.DEFAULT) {
    companion object {
        const val NO_SIDECAR = "none"

        /** A photo without a sidecar: never altered. */
        val UNEDITED = EditState(false, NO_SIDECAR)

        /**
         * The edit state of a photo whose sidecar holds [sidecar] (`null` when there is none). [displayReferred] is
         * darktable's `dt_is_display_referred()`, which only matters for sidecars without history hashes.
         */
        fun of(sidecar: ByteArray?, displayReferred: Boolean = false): EditState =
            if (sidecar == null) UNEDITED else EditState(altered(sidecar, displayReferred), versionOf(sidecar), labelsOf(sidecar))

        fun versionOf(sidecar: ByteArray): String = SidecarLabels.fingerprint(sidecar)

        /** The sidecar's rating and color labels; darktable's defaults when it cannot be read. */
        fun labelsOf(sidecar: ByteArray): PhotoLabels = try {
            SidecarLabels.read(sidecar)
        } catch (e: XmpFormatException) {
            PhotoLabels.DEFAULT
        }

        /**
         * darktable's rule: with history hashes in the sidecar, `dt_history_hash_get_status` reports CURRENT (altered)
         * when the current hash is set and equals neither the basic nor the auto-applied hash. A sidecar without any
         * hash falls back to `_image_altered_deprecated` (exif.cc): any enabled item below `history_end` other than
         * the modules every image gets. A sidecar that cannot be read is not altered, as darktable cannot import its
         * history either.
         */
        fun altered(sidecar: ByteArray, displayReferred: Boolean = false): Boolean {
            val document = try {
                XmpCanonical.parse(sidecar)
            } catch (e: XmpFormatException) {
                return false
            }
            val description = XmpCanonical.versionedDescription(document)
            fun hash(name: String): String? =
                description.getAttributeNS(XmpCanonical.DT_NS, name).takeIf { it.isNotEmpty() }?.let(::decoded)
            val basic = hash("history_basic_hash")
            val auto = hash("history_auto_hash")
            val current = hash("history_current_hash")
            if (basic != null || auto != null || current != null) {
                return current != null && current != basic && current != auto
            }
            val defaults = if (displayReferred) DEFAULT_OPERATIONS + "basecurve" else DEFAULT_OPERATIONS
            val history = SidecarModules.history(document)
            return history.items.any { it.num < history.end && it.enabled && it.operation !in defaults }
        }

        /** The decoded bytes' fingerprint, so two encodings of one hash compare equal; the raw text if undecodable. */
        private fun decoded(value: String): String = try {
            XmpCanonical.payload(value)["sha256"] as String
        } catch (e: Exception) {
            value
        }

        /** The operations `_image_altered_deprecated` ignores. */
        private val DEFAULT_OPERATIONS = setOf(
            "flip", "dither", "highlights", "rawprepare", "colorin", "colorout", "gamma", "demosaic", "temperature",
        )
    }
}
