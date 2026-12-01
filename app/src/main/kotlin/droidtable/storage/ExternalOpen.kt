// SPDX-License-Identifier: GPL-3.0-or-later
package droidtable.storage

/**
 * Pure string helpers for "Open with" (Step 5, design 2026-11-14): deriving the SAF parent tree and the sidecar
 * document of an ACTION_VIEW uri. No Android classes, so this is plain JVM-tested ([ExternalOpenTest]).
 */
object ExternalOpen {
    /** ExternalStorageProvider's authority: its document ids are `primary:DCIM/IMG_1234.CR2`-style paths. */
    const val EXTERNAL_STORAGE_AUTHORITY = "com.android.externalstorage.documents"

    /** MediaStore's authority: file managers often hand over `content://media/external/images/media/<id>` uris. */
    const val MEDIA_STORE_AUTHORITY = "media"

    /**
     * The document id of a document uri — plain (`.../document/<id>`) or inside a tree
     * (`.../tree/<treeId>/document/<id>`, what folder listings build), segments already URL-decoded by
     * `Uri.pathSegments`. Null for tree uris, children uris and non-document uris.
     */
    fun documentId(pathSegments: List<String>): String? {
        val i = pathSegments.indexOf("document")
        return if (i >= 0 && i + 1 < pathSegments.size) pathSegments[i + 1] else null
    }

    /** [documentId] when [authority] is the external storage provider, else null (no tree can be derived there). */
    fun externalDocumentId(authority: String?, pathSegments: List<String>, storageAuthority: String = EXTERNAL_STORAGE_AUTHORITY): String? =
        if (authority == storageAuthority) documentId(pathSegments) else null

    /**
     * The parent tree document id of a document id: `primary:DCIM/IMG_1234.CR2` -> `primary:DCIM`; a file in the
     * storage root (`primary:IMG_1234.CR2`) -> the root `primary:`; a plain relative id (`DCIM/IMG.CR2`) -> `DCIM`.
     * Null when the id has neither a path nor a storage prefix (nothing to derive a tree from).
     */
    fun parentTreeId(documentId: String): String? {
        val slash = documentId.lastIndexOf('/')
        if (slash >= 0) return documentId.substring(0, slash)
        val colon = documentId.indexOf(':')
        return if (colon >= 0) documentId.substring(0, colon + 1) else null
    }

    /** The sidecar document id next to [documentId]: `<documentId>.xmp`. */
    fun sidecarDocumentId(documentId: String): String = "$documentId.xmp"

    /**
     * The path below the primary external storage when a uri encodes it: FileProvider uris of file managers
     * embed the real path (`content://<their.provider>/root/storage/emulated/0/DCIM/IMG.CR2`), DownloadsProvider
     * `raw:` document ids embed it percent-encoded (`/document/raw:%2Fstorage%2F...`), as do `file://` uris.
     * [path] is the *decoded* uri path (`Uri.getPath`), so both forms are covered. Returns e.g.
     * `Download/IMG.CR2`, or null when the uri carries no storage path (MediaStore ids, `msf:` ids, plain
     * `primary:` document ids). `/sdcard/` is accepted as an alias of `/storage/emulated/0/`.
     */
    fun storageRelativePath(path: String?): String? {
        val p = path ?: return null
        return p.substringAfter("/storage/emulated/0/", "").ifEmpty { null }
            ?: p.substringAfter("/sdcard/", "").ifEmpty { null }
    }

    /** The `primary:` document id for a storage-relative path: `Download/IMG.CR2` -> `primary:Download/IMG.CR2`. */
    fun primaryId(storageRelativePath: String): String = "primary:$storageRelativePath"

    /**
     * True when the granted tree [treeDocId] is an ancestor folder of [documentId] (or the storage root
     * `primary:`): a persisted grant on `primary:Documents` covers `primary:Documents/test/IMG.CR2`, but a
     * grant on tree X only covers tree X's own document uris — not the deeper tree uri `tree/X/sub`.
     */
    fun isCoveredBy(documentId: String, treeDocId: String): Boolean {
        val prefix = if (treeDocId.endsWith(":")) treeDocId else "$treeDocId/"
        return documentId.startsWith(prefix)
    }

    /**
     * MediaStore volume names of the primary external storage contain "external" or "primary"
     * (`external`, `external_primary`); the internal volume is `internal`.
     */
    fun isExternalVolumeName(volumeName: String): Boolean =
        volumeName.contains("external", ignoreCase = true) || volumeName.contains("primary", ignoreCase = true)

    /**
     * The storage-relative path of a MediaStore row (queried on the VIEW-granted uri itself, so no storage
     * permission is needed): the absolute [data] (`_data`) path when the provider still returns it, else
     * `relative_path` + [displayName] of an external collection (`Documents/test/` + `IMG_7894.CR2` ->
     * `Documents/test/IMG_7894.CR2`). Null when neither yields a path below the primary external storage
     * (internal volume, missing columns) — then no tree can be derived.
     */
    fun mediaStoreStorageRelativePath(
        data: String?,
        volumeName: String?,
        relativePath: String?,
        displayName: String?,
        collectionExternal: Boolean,
    ): String? {
        storageRelativePath(data)?.let { return it }
        val external = collectionExternal && (volumeName == null || isExternalVolumeName(volumeName))
        if (!external || displayName == null || relativePath == null) return null
        val rel = when {
            relativePath.endsWith("/") -> relativePath
            relativePath.isEmpty() -> ""
            else -> "$relativePath/"
        }
        return rel + displayName
    }

    /**
     * The tree uri string for [authority] and [treeDocumentId]: `content://<authority>/tree/<encoded id>`, the
     * format `DocumentsContract.isTreeUri`/`getTreeDocumentId` expect. [encodeSegment] is the percent-encoding of
     * `Uri.encode` for ASCII document ids (unreserved chars kept, everything else `%XX`).
     */
    fun treeUriString(authority: String, treeDocumentId: String): String =
        "content://$authority/tree/${encodeSegment(treeDocumentId)}"

    /** The document uri string of [documentId] under [authority]: `content://<authority>/document/<encoded id>`. */
    fun documentUriString(authority: String, documentId: String): String =
        "content://$authority/document/${encodeSegment(documentId)}"

    fun encodeSegment(s: String): String {
        val out = StringBuilder(s.length)
        for (byte in s.toByteArray(Charsets.UTF_8)) {
            val c = byte.toInt() and 0xFF
            val unreserved = (c in 'A'.code..'Z'.code) || (c in 'a'.code..'z'.code) || (c in '0'.code..'9'.code) ||
                c == '-'.code || c == '_'.code || c == '.'.code || c == '~'.code
            if (unreserved) out.append(c.toChar()) else out.append(String.format("%%%02X", c))
        }
        return out.toString()
    }
}
