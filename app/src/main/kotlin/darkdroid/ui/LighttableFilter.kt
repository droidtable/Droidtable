// SPDX-License-Identifier: GPL-3.0-or-later
package darkdroid.ui

import darkdroid.storage.PhotoFolder
import darkdroid.storage.PhotoItem

enum class SidecarFilter(val label: String) {
    ALL("All images"),
    WITHOUT("Without sidecar (not yet processed)"),
    WITH("With sidecar"),
}

/** Filters the full folder listing without changing it or the open Darkroom session. */
data class LighttableFilter(
    val showNonRaw: Boolean = false,
    val sidecars: SidecarFilter = SidecarFilter.ALL,
) {
    fun apply(photos: List<PhotoItem>): List<PhotoItem> = photos.filter { photo ->
        (showNonRaw || PhotoFolder.isRaw(photo.raw.name)) && when (sidecars) {
            SidecarFilter.ALL -> true
            SidecarFilter.WITHOUT -> photo.sidecar == null
            SidecarFilter.WITH -> photo.sidecar != null
        }
    }
}
