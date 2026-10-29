// SPDX-License-Identifier: GPL-3.0-or-later
package darkdroid.storage

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PhotoFolderTest {
    private fun file(name: String) = FolderEntry(name, "content://x/$name", 10)

    @Test
    fun recognizesRawFilesByExtensionIgnoringCase() {
        for (name in listOf("a.CR2", "b.nef", "c.ARW", "d.Dng", "e.raf", "f.cr3")) assertTrue(name, PhotoFolder.isRaw(name))
        for (name in listOf("a.jpg", "b.xmp", "c", "d.png", "e.txt", ".cr2x")) assertFalse(name, PhotoFolder.isRaw(name))
    }

    @Test
    fun pairsEachRawWithItsDarktableNamedSidecarOnly() {
        val items = PhotoFolder.items(
            listOf(
                file("IMG_2.CR2"), file("IMG_1.CR2"), file("IMG_1.CR2.xmp"), file("IMG_2.xmp"), file("IMG_2.CR2_01.xmp"),
                file("notes.txt"), file("IMG_3.jpg"), FolderEntry("sub", "content://x/sub", null, isDirectory = true),
                FolderEntry("sub2.CR2", "content://x/sub2.CR2", null, isDirectory = true),
            ),
        )
        assertEquals(listOf("IMG_1.CR2", "IMG_2.CR2"), items.map { it.raw.name })
        assertEquals("IMG_1.CR2.xmp", items[0].sidecar?.name)
        assertNull(items[1].sidecar) // IMG_2.xmp and the duplicate version are not its sidecar
        assertEquals("IMG_2.CR2.xmp", items[1].sidecarName)
    }

    @Test
    fun aProviderThatChangesTheCaseOfTheSidecarNameStillMatches() {
        val items = PhotoFolder.items(listOf(file("IMG_1.CR2"), file("img_1.cr2.XMP")))
        assertEquals("img_1.cr2.XMP", items.single().sidecar?.name)
    }

    @Test
    fun anExactNameWinsOverACaseVariant() {
        val items = PhotoFolder.items(listOf(file("IMG_1.CR2"), file("IMG_1.cr2.xmp"), file("IMG_1.CR2.xmp")))
        assertEquals("IMG_1.CR2.xmp", items.single().sidecar?.name)
    }

    @Test
    fun sortsByNameIgnoringCaseAndHandlesAnEmptyFolder() {
        assertEquals(listOf("a.CR2", "B.CR2", "c.CR2"), PhotoFolder.items(listOf(file("c.CR2"), file("B.CR2"), file("a.CR2"))).map { it.raw.name })
        assertTrue(PhotoFolder.items(emptyList()).isEmpty())
    }
}