// SPDX-License-Identifier: GPL-3.0-or-later
package droidtable.storage

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DuplicatesTest {
    @Test
    fun theSidecarNamePutsTheIndexInFrontOfTheImageExtension() {
        assertEquals("IMG_8136_01.CR2.xmp", Duplicates.sidecarName("IMG_8136.CR2", 1))
        assertEquals("IMG_8136_02.CR2.xmp", Duplicates.sidecarName("IMG_8136.CR2", 2))
        assertEquals("IMG_8136_100.CR2.xmp", Duplicates.sidecarName("IMG_8136.CR2", 100))
        assertEquals("photo_01.jpg.xmp", Duplicates.sidecarName("photo.jpg", 1))
        assertEquals("noext_07.xmp", Duplicates.sidecarName("noext", 7))
    }

    @Test
    fun indexOfRecognizesDuplicatesOfTheGivenImageOnly() {
        assertEquals(1, Duplicates.indexOf("IMG_8136_01.CR2.xmp", "IMG_8136.CR2"))
        assertEquals(12, Duplicates.indexOf("img_8136_12.cr2.XMP", "IMG_8136.CR2")) // case-insensitive
        assertNull(Duplicates.indexOf("IMG_8136.CR2.xmp", "IMG_8136.CR2")) // the exact sidecar is not a duplicate
        assertNull(Duplicates.indexOf("IMG_8136.CR2_01.xmp", "IMG_8136.CR2")) // _NN after the extension is not darktable's form
        assertNull(Duplicates.indexOf("IMG_8136_01.JPG.xmp", "IMG_8136.CR2")) // different image extension
        assertNull(Duplicates.indexOf("IMG_8137_01.CR2.xmp", "IMG_8136.CR2")) // another image
        assertNull(Duplicates.indexOf("notes_01.txt", "IMG_8136.CR2"))
        assertNull(Duplicates.indexOf("IMG_8136_xx.CR2.xmp", "IMG_8136.CR2"))
    }

    @Test
    fun nextIndexTakesTheNextFreeNumber() {
        assertEquals(1, Duplicates.nextIndex("IMG_8136.CR2", emptyList()))
        assertEquals(2, Duplicates.nextIndex("IMG_8136.CR2", listOf("IMG_8136.CR2", "IMG_8136.CR2.xmp", "IMG_8136_01.CR2.xmp")))
        assertEquals(4, Duplicates.nextIndex("IMG_8136.CR2", listOf("IMG_8136_01.CR2.xmp", "IMG_8136_03.CR2.xmp"))) // gaps are fine
        assertEquals(100, Duplicates.nextIndex("IMG_8136.CR2", listOf("IMG_8136_99.CR2.xmp")))
        assertEquals(1, Duplicates.nextIndex("IMG_8136.CR2", listOf("IMG_8137_05.CR2.xmp", "notes.txt")))
    }
}
