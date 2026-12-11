// SPDX-License-Identifier: GPL-3.0-or-later
package droidtable.storage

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

    @Test
    fun recognizesNonRawImagesButNotSidecarsOrUnrelatedDocuments() {
        for (ext in PhotoFolder.NON_RAW_EXTENSIONS) {
            assertTrue(ext, PhotoFolder.isImage("photo.${ext.uppercase()}"))
            assertFalse(ext, PhotoFolder.isRaw("photo.$ext"))
        }
        assertTrue(PhotoFolder.isImage("photo.CR2"))
        for (name in listOf("photo.jpg.xmp", "photo.png.backup", "notes.txt", "photo", "video.mp4")) {
            assertFalse(name, PhotoFolder.isImage(name))
        }
    }

    @Test
    fun duplicateSidecarsPairToTheSameImageAsAdditionalItems() {
        val items = PhotoFolder.items(
            listOf(
                file("IMG_1.CR2"), file("IMG_1.CR2.xmp"), file("IMG_1_01.CR2.xmp"),
                file("IMG_1_02.CR2.xmp"), file("IMG_1.CR2_01.xmp"), file("IMG_2.CR2"),
            ),
        )
        assertEquals(listOf("IMG_1.CR2", "IMG_1_01.CR2", "IMG_1_02.CR2", "IMG_2.CR2"), items.map { it.displayName })
        assertEquals(listOf("IMG_1.CR2", "IMG_1.CR2", "IMG_1.CR2", "IMG_2.CR2"), items.map { it.raw.name })
        assertEquals(listOf("IMG_1.CR2.xmp", "IMG_1_01.CR2.xmp", "IMG_1_02.CR2.xmp", null), items.map { it.sidecar?.name })
        // each duplicate is its own tile/session, keyed by the sidecar document, but shares the RAW
        assertEquals(4, items.map { it.key }.toSet().size)
        assertEquals(items[0].raw.uri, items[1].raw.uri)
        assertEquals(items[3].raw.uri, items[3].key) // no sidecar: the key is the RAW uri
        assertEquals("IMG_1_01.CR2.xmp", items[1].sidecarName)
        assertEquals("IMG_2.CR2.xmp", items[3].sidecarName) // no sidecar yet: darktable's default name
        // the malformed IMG_1.CR2_01.xmp (index after the extension) stays unpaired
    }

    @Test
    fun everyVersionHasItsOwnThumbnailKeyAndThePrimaryKeepsTheImageFile() {
        val items = PhotoFolder.items(
            listOf(
                file("IMG_1.CR2"), file("IMG_1.CR2.XMP"), file("IMG_1_01.CR2.xmp"), file("IMG_1_02.CR2.xmp"),
                file("IMG_2.CR2"), file("IMG_0001_01.CR2"), file("IMG_0001_01.CR2.xmp"),
            ),
        )
        val byName = items.associateBy { it.displayName }
        assertEquals(
            mapOf("IMG_1.CR2" to false, "IMG_1_01.CR2" to true, "IMG_1_02.CR2" to true, "IMG_2.CR2" to false, "IMG_0001_01.CR2" to false),
            byName.mapValues { it.value.isDuplicate },
        )
        // the primary (a case-changed exact sidecar too) and a photo without sidecar keep the image file as key, so
        // their stored thumbnails survive creating or deleting the sidecar; duplicates use their own sidecar
        assertEquals(
            mapOf(
                "IMG_1.CR2" to "content://x/IMG_1.CR2", "IMG_1_01.CR2" to "content://x/IMG_1_01.CR2.xmp",
                "IMG_1_02.CR2" to "content://x/IMG_1_02.CR2.xmp", "IMG_2.CR2" to "content://x/IMG_2.CR2",
                "IMG_0001_01.CR2" to "content://x/IMG_0001_01.CR2",
            ),
            byName.mapValues { it.value.thumbnailKey },
        )
        assertEquals(items.size, items.map { it.thumbnailKey }.toSet().size)
    }

    @Test
    fun anExactSidecarOfAnUnderscoreNumberedImageWinsOverTheDuplicatePattern() {
        val items = PhotoFolder.items(
            listOf(file("IMG_0001.CR2"), file("IMG_0001_01.CR2"), file("IMG_0001_01.CR2.xmp"), file("IMG_0001_02.CR2.xmp")),
        )
        assertEquals(listOf("IMG_0001.CR2", "IMG_0001_01.CR2", "IMG_0001_02.CR2"), items.map { it.displayName })
        assertEquals("IMG_0001_01.CR2.xmp", items[1].sidecar?.name) // exact pairing of the real IMG_0001_01.CR2
        assertEquals("IMG_0001_02.CR2.xmp", items[2].sidecar?.name) // duplicate of IMG_0001.CR2
        assertEquals("IMG_0001.CR2", items[2].raw.name)
        assertNull(items[0].sidecar)
    }

    @Test
    fun includesNonRawOnlyWhenRequestedAndPairsTheirExactSidecars() {
        val entries = listOf(
            file("c.png"), file("b.JPG"), file("b.JPG.xmp"), file("a.CR2"), file("c.xmp"),
            FolderEntry("directory.jpg", "content://x/directory.jpg", isDirectory = true), file("notes.txt"),
        )
        assertEquals(listOf("a.CR2"), PhotoFolder.items(entries).map { it.raw.name })
        val items = PhotoFolder.items(entries, includeNonRaw = true)
        assertEquals(listOf("a.CR2", "b.JPG", "c.png"), items.map { it.raw.name })
        assertEquals("b.JPG.xmp", items[1].sidecar?.name)
        assertEquals("b.JPG.xmp", items[1].sidecarName)
        assertNull(items[2].sidecar)
    }
}