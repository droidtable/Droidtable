// SPDX-License-Identifier: GPL-3.0-or-later
package darkdroid.ui

import darkdroid.storage.FolderEntry
import darkdroid.storage.PhotoFolder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class LighttableFilterTest {
    private fun file(name: String) = FolderEntry(name, "content://photos/$name")
    private val photos = PhotoFolder.items(
        listOf(file("a.CR2"), file("a.CR2.xmp"), file("b.NEF"), file("c.JPG"), file("c.JPG.xmp"), file("d.PNG")),
        includeNonRaw = true,
    )

    @Test
    fun defaultsToAllRawImages() {
        val filter = LighttableFilter()
        assertFalse(filter.showNonRaw)
        assertEquals(SidecarFilter.ALL, filter.sidecars)
        assertEquals(listOf("a.CR2", "b.NEF"), filter.apply(photos).map { it.raw.name })
    }

    @Test
    fun combinesEachSidecarChoiceWithTheNonRawCheckbox() {
        val expected = mapOf(
            SidecarFilter.ALL to listOf(listOf("a.CR2", "b.NEF"), listOf("a.CR2", "b.NEF", "c.JPG", "d.PNG")),
            SidecarFilter.WITHOUT to listOf(listOf("b.NEF"), listOf("b.NEF", "d.PNG")),
            SidecarFilter.WITH to listOf(listOf("a.CR2"), listOf("a.CR2", "c.JPG")),
        )
        for (sidecars in SidecarFilter.entries) {
            for ((index, nonRaw) in listOf(false, true).withIndex()) {
                assertEquals(expected.getValue(sidecars)[index], LighttableFilter(nonRaw, sidecars).apply(photos).map { it.raw.name })
            }
        }
    }

    @Test
    fun filteringDoesNotDiscardEntriesAndCanBeReversed() {
        val filtered = LighttableFilter(sidecars = SidecarFilter.WITH).apply(photos)
        assertEquals(listOf(photos[0]), filtered)
        assertEquals(4, photos.size)
        assertEquals(photos, LighttableFilter(showNonRaw = true).apply(photos))
        assertEquals(emptyList<Any>(), LighttableFilter().apply(emptyList()))
    }

    @Test
    fun anImageMovesBetweenSidecarFiltersWhenTheListingIsRefreshed() {
        val without = LighttableFilter(sidecars = SidecarFilter.WITHOUT)
        val with = LighttableFilter(sidecars = SidecarFilter.WITH)
        val before = PhotoFolder.items(listOf(file("a.CR2")))
        val after = PhotoFolder.items(listOf(file("a.CR2"), file("a.CR2.xmp")))
        assertEquals(before, without.apply(before))
        assertEquals(emptyList<Any>(), with.apply(before))
        assertEquals(emptyList<Any>(), without.apply(after))
        assertEquals(after, with.apply(after))
    }
}
