// SPDX-License-Identifier: GPL-3.0-or-later
package droidtable.storage

/**
 * The Lighttable's [EditState] per photo (issue #5), read from the photo's sidecar through [read]. A state is reused
 * while the listing reports the same size and modification time for the sidecar, so tiles do not read every sidecar
 * on every redraw, yet a sidecar changed outside the app (desktop darktable, a sync client) gets a new state as soon
 * as the folder is listed again. A sidecar whose listing has no modification time is read every time. A photo without a
 * sidecar gets darktable's import rating (issue #6): the camera's rating from [cameraRating], else the initial rating;
 * it is cached by the same rule on the image file. Thread-safe.
 */
class EditStateCache(
    private val read: (FolderEntry) -> ByteArray?,
    private val cameraRating: (FolderEntry) -> Int? = { null },
) {
    private class Entry(val size: Long?, val lastModified: Long, val displayReferred: Boolean, val state: EditState)
    private class RatingEntry(val size: Long?, val lastModified: Long, val rating: Int?)

    private val entries = HashMap<String, Entry>()
    private val ratings = HashMap<String, RatingEntry>()

    /** The edit state of [photo]; a sidecar that cannot be read counts as no sidecar. */
    fun stateOf(photo: PhotoItem, displayReferred: Boolean): EditState {
        val sidecar = photo.sidecar ?: return unedited(photo.raw)
        val modified = sidecar.lastModified
        synchronized(entries) {
            entries[sidecar.uri]?.takeIf {
                modified != null && it.lastModified == modified && it.size == sidecar.size && it.displayReferred == displayReferred
            }?.let { return it.state }
        }
        val state = fresh(photo, displayReferred)
        // a sidecar that could not be read is not cached: the next load tries again
        if (modified != null && state.version != EditState.NO_SIDECAR) {
            synchronized(entries) { entries[sidecar.uri] = Entry(sidecar.size, modified, displayReferred, state) }
        }
        return state
    }

    /** The edit state of [photo] read from its sidecar now, bypassing the cache (to check a render is still current). */
    fun fresh(photo: PhotoItem, displayReferred: Boolean): EditState {
        val sidecar = photo.sidecar ?: return unedited(photo.raw)
        val bytes = read(sidecar) ?: return unedited(photo.raw)
        return EditState.of(bytes, displayReferred)
    }

    /** No sidecar: not altered, and the rating darktable's import would give the image file [raw]. */
    private fun unedited(raw: FolderEntry): EditState {
        val modified = raw.lastModified
        val cached = synchronized(ratings) {
            ratings[raw.uri]?.takeIf { modified != null && it.lastModified == modified && it.size == raw.size }
        }
        val rating = if (cached != null) cached.rating else cameraRating(raw).also { value ->
            if (modified != null) synchronized(ratings) { ratings[raw.uri] = RatingEntry(raw.size, modified, value) }
        }
        return if (rating == null || rating == PhotoLabels.INITIAL_RATING) EditState.UNEDITED
        else EditState.UNEDITED.copy(labels = PhotoLabels(rating))
    }
}
