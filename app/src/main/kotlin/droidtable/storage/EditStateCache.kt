// SPDX-License-Identifier: GPL-3.0-or-later
package droidtable.storage

/**
 * The Lighttable's [EditState] per photo (issue #5), read from the photo's sidecar through [read]. A state is reused
 * while the listing reports the same size and modification time for the sidecar, so tiles do not read every sidecar
 * on every redraw, yet a sidecar changed outside the app (desktop darktable, a sync client) gets a new state as soon
 * as the folder is listed again. A sidecar whose listing has no modification time is read every time. Thread-safe.
 */
class EditStateCache(private val read: (FolderEntry) -> ByteArray?) {
    private class Entry(val size: Long?, val lastModified: Long, val displayReferred: Boolean, val state: EditState)

    private val entries = HashMap<String, Entry>()

    /** The edit state of [photo]; a sidecar that cannot be read counts as no sidecar. */
    fun stateOf(photo: PhotoItem, displayReferred: Boolean): EditState {
        val sidecar = photo.sidecar ?: return EditState.UNEDITED
        val modified = sidecar.lastModified
        synchronized(entries) {
            entries[sidecar.uri]?.takeIf {
                modified != null && it.lastModified == modified && it.size == sidecar.size && it.displayReferred == displayReferred
            }?.let { return it.state }
        }
        val state = fresh(photo, displayReferred)
        if (modified != null && state !== EditState.UNEDITED) {
            synchronized(entries) { entries[sidecar.uri] = Entry(sidecar.size, modified, displayReferred, state) }
        }
        return state
    }

    /** The edit state of [photo] read from its sidecar now, bypassing the cache (to check a render is still current). */
    fun fresh(photo: PhotoItem, displayReferred: Boolean): EditState {
        val sidecar = photo.sidecar ?: return EditState.UNEDITED
        val bytes = read(sidecar) ?: return EditState.UNEDITED
        return EditState.of(bytes, displayReferred)
    }
}
