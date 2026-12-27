// SPDX-License-Identifier: GPL-3.0-or-later
package droidtable.storage

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** Re-reading a sidecar exactly when the listing says it changed (issue #5). */
class EditStateCacheTest {
    private val edited = TestXmp.build(currentHash = TestXmp.HASH_A)
    private val reset = TestXmp.build(
        currentHash = TestXmp.HASH_B, extraDescriptionAttributes = "darktable:history_auto_hash=\"${TestXmp.HASH_B}\"",
    )
    private var content: ByteArray? = edited
    private var reads = 0
    private val cache = EditStateCache { reads++; content }

    private fun photo(size: Long? = 100, lastModified: Long? = 1_000) = PhotoItem(
        FolderEntry("IMG_1.CR2", "content://x/IMG_1.CR2"),
        FolderEntry("IMG_1.CR2.xmp", "content://x/IMG_1.CR2.xmp", size = size, lastModified = lastModified),
    )

    @Test
    fun aPhotoWithoutSidecarNeedsNoRead() {
        assertSame(EditState.UNEDITED, cache.stateOf(PhotoItem(FolderEntry("IMG_2.CR2", "content://x/IMG_2.CR2"), null), false))
        assertEquals(0, reads)
    }

    @Test
    fun anUnchangedListingEntryReusesTheState() {
        val first = cache.stateOf(photo(), false)
        assertTrue(first.altered)
        assertEquals(first, cache.stateOf(photo(), false))
        assertEquals(1, reads)
    }

    @Test
    fun aChangedModificationTimeOrSizeReadsTheSidecarAgain() {
        val before = cache.stateOf(photo(), false)
        content = reset // desktop darktable reset the edit
        val after = cache.stateOf(photo(lastModified = 2_000), false)
        assertFalse(after.altered)
        assertNotEquals(before.version, after.version)
        cache.stateOf(photo(size = 120, lastModified = 2_000), false)
        assertEquals(3, reads)
    }

    @Test
    fun withoutAModificationTimeTheSidecarIsReadEveryTime() {
        cache.stateOf(photo(lastModified = null), false)
        cache.stateOf(photo(lastModified = null), false)
        assertEquals(2, reads)
    }

    @Test
    fun theWorkflowIsPartOfTheCachedState() {
        cache.stateOf(photo(), false)
        cache.stateOf(photo(), true)
        assertEquals(2, reads)
    }

    @Test
    fun anUnreadableSidecarCountsAsNoneAndIsNotCached() {
        content = null
        assertSame(EditState.UNEDITED, cache.stateOf(photo(), false))
        content = edited
        assertTrue(cache.stateOf(photo(), false).altered)
    }

    @Test
    fun freshBypassesTheCache() {
        cache.stateOf(photo(), false)
        content = reset
        assertFalse(cache.fresh(photo(), false).altered)
        assertEquals(2, reads)
    }
}
