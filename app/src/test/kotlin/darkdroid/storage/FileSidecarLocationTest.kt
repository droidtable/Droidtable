// SPDX-License-Identifier: GPL-3.0-or-later
package darkdroid.storage

import java.io.File
import java.io.IOException
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class FileSidecarLocationTest {
    @get:Rule
    val temp = TemporaryFolder()

    private val original = TestXmp.build()

    private fun location(content: ByteArray? = original): FileSidecarLocation {
        val file = File(temp.root, "IMG_1.CR2.xmp")
        if (content == null) file.delete() else file.writeBytes(content)
        return FileSidecarLocation(file)
    }

    @Test
    fun statsReadsAndReportsAMissingFile() {
        val present = location()
        assertEquals("IMG_1.CR2.xmp", present.name)
        assertEquals(original.size.toLong(), present.stat()!!.size)
        assertArrayEquals(original, present.read())
        assertNull(location(null).stat())
    }

    @Test
    fun overwriteTruncates() {
        val l = location()
        l.overwrite(byteArrayOf(1, 2))
        assertArrayEquals(byteArrayOf(1, 2), File(temp.root, "IMG_1.CR2.xmp").readBytes())
    }

    @Test
    fun siblingsAreCreatedBesideAndNeverOverwritten() {
        val l = location()
        l.createSibling("IMG_1.CR2.xmp.darkdroid-bak-1", original)
        assertArrayEquals(original, File(temp.root, "IMG_1.CR2.xmp.darkdroid-bak-1").readBytes())
        try {
            l.createSibling("IMG_1.CR2.xmp.darkdroid-bak-1", byteArrayOf(0))
            throw AssertionError("expected IOException")
        } catch (expected: IOException) {
        }
        assertTrue(l.deleteSibling("IMG_1.CR2.xmp.darkdroid-bak-1"))
        assertFalse(l.deleteSibling("IMG_1.CR2.xmp.darkdroid-bak-1"))
    }

    @Test
    fun theStoreSavesThroughAFileLocation() {
        val store = SidecarStore(FakePrivateBackups(), clock = { 0L })
        val l = location()
        val opened = (store.open(l) as OpenResult.Opened).sidecar
        val staged = TestXmp.withEdit()
        assertTrue(store.save(l, opened, staged, TestXmp.editOf()) is SaveResult.Published)
        assertArrayEquals(staged, File(temp.root, "IMG_1.CR2.xmp").readBytes())
        assertEquals(listOf("IMG_1.CR2.xmp"), temp.root.list()!!.toList())
    }

    @Test
    fun createsOnlyWhenAbsentAndCanBeDeleted() {
        val l = location(null)
        assertNull(l.stat())
        l.create(original)
        assertArrayEquals(original, File(temp.root, "IMG_1.CR2.xmp").readBytes())
        try {
            l.create(byteArrayOf(1))
            throw AssertionError("expected IOException")
        } catch (expected: IOException) {
        }
        assertArrayEquals(original, File(temp.root, "IMG_1.CR2.xmp").readBytes())
        assertTrue(l.delete())
        assertNull(l.stat())
    }
}