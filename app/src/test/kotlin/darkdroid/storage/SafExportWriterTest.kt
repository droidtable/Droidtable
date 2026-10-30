// SPDX-License-Identifier: GPL-3.0-or-later
package darkdroid.storage

import android.content.Context
import android.provider.DocumentsContract
import androidx.test.core.app.ApplicationProvider
import darkdroid.export.ConflictMode
import darkdroid.export.ExportFormat
import darkdroid.export.ExportOutcome
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SafExportWriterTest {
    @get:Rule
    val temp = TemporaryFolder()

    private lateinit var provider: FakeDocumentProvider
    private lateinit var writer: SafExportWriter
    private lateinit var staged: File
    private val jpeg = byteArrayOf(-1, -40, 1, 2)

    @Before
    fun setUp() {
        provider = Robolectric.setupContentProvider(FakeDocumentProvider::class.java, FakeDocumentProvider.AUTHORITY)
        provider.root = temp.newFolder("photos")
        val tree = DocumentsContract.buildTreeDocumentUri(FakeDocumentProvider.AUTHORITY, FakeDocumentProvider.TREE_ROOT)
        writer = SafExportWriter(ApplicationProvider.getApplicationContext<Context>().contentResolver, tree)
        staged = temp.newFile("staged").apply { writeBytes(jpeg) }
    }

    private fun write(name: String = "darktable_exported/IMG_1.jpg", mode: ConflictMode = ConflictMode.UNIQUE, changedAt: Long = 0) =
        writer.write(staged, name, ExportFormat.JPEG, mode, changedAt)

    @Test
    fun createsTheSubfoldersAndWritesTheFile() {
        assertEquals(ExportOutcome.Written("darktable_exported/IMG_1.jpg", replaced = false), write())
        assertArrayEquals(jpeg, provider.bytes("darktable_exported/IMG_1.jpg"))
        assertEquals(
            ExportOutcome.Written("a/b/IMG_1.jpg", replaced = false),
            write("a/b/IMG_1.jpg"),
        )
        assertArrayEquals(jpeg, provider.bytes("a/b/IMG_1.jpg"))
    }

    @Test
    fun writesIntoTheFolderItself() {
        assertEquals(ExportOutcome.Written("IMG_1.jpg", false), write("IMG_1.jpg"))
        assertArrayEquals(jpeg, provider.bytes("IMG_1.jpg"))
    }

    @Test
    fun uniqueKeepsTheEarlierExports() {
        write()
        staged.writeBytes(byteArrayOf(7))
        assertEquals(ExportOutcome.Written("darktable_exported/IMG_1_01.jpg", false), write())
        assertArrayEquals(jpeg, provider.bytes("darktable_exported/IMG_1.jpg"))
        assertArrayEquals(byteArrayOf(7), provider.bytes("darktable_exported/IMG_1_01.jpg"))
    }

    @Test
    fun overwriteReplacesTheExistingDocument() {
        File(provider.root, "darktable_exported").mkdir()
        provider.add("darktable_exported/IMG_1.jpg", ByteArray(100) { 9 })
        assertEquals(ExportOutcome.Written("darktable_exported/IMG_1.jpg", replaced = true), write(mode = ConflictMode.OVERWRITE))
        assertArrayEquals(jpeg, provider.bytes("darktable_exported/IMG_1.jpg"))
        assertEquals(listOf("IMG_1.jpg"), File(provider.root, "darktable_exported").list()!!.toList())
    }

    @Test
    fun skipLeavesTheExistingFile() {
        File(provider.root, "darktable_exported").mkdir()
        provider.add("darktable_exported/IMG_1.jpg", byteArrayOf(9))
        assertEquals(
            ExportOutcome.Skipped("darktable_exported/IMG_1.jpg", "already exists"),
            write(mode = ConflictMode.SKIP),
        )
        assertArrayEquals(byteArrayOf(9), provider.bytes("darktable_exported/IMG_1.jpg"))
    }

    @Test
    fun overwriteIfChangedComparesTheExportWithTheEditTime() {
        File(provider.root, "darktable_exported").mkdir()
        val existing = provider.add("darktable_exported/IMG_1.jpg", byteArrayOf(9))
        existing.setLastModified(2_000_000L)
        assertTrue(write(mode = ConflictMode.OVERWRITE_IF_CHANGED, changedAt = 1_000_000L) is ExportOutcome.Skipped)
        assertArrayEquals(byteArrayOf(9), provider.bytes("darktable_exported/IMG_1.jpg"))
        assertEquals(
            ExportOutcome.Written("darktable_exported/IMG_1.jpg", replaced = true),
            write(mode = ConflictMode.OVERWRITE_IF_CHANGED, changedAt = 3_000_000L),
        )
        assertArrayEquals(jpeg, provider.bytes("darktable_exported/IMG_1.jpg"))
    }

    @Test
    fun aFileInTheWayOfASubfolderFails() {
        provider.add("darktable_exported", byteArrayOf(1))
        assertTrue(runCatching { write() }.exceptionOrNull() is IOException)
    }

    @Test
    fun unsafeNamesAreRejected() {
        for (name in listOf("../IMG_1.jpg", "a//IMG_1.jpg", "/IMG_1.jpg", "a/./IMG_1.jpg", "a\\b.jpg", "c:IMG.jpg", "")) {
            assertTrue(name, runCatching { write(name) }.exceptionOrNull() is IOException)
        }
        assertEquals(listOf<String>(), provider.root.list()!!.toList())
    }

    @Test
    fun aFailedCopyRemovesTheNewDocument() {
        provider.failOpenForWrite = true
        assertTrue(runCatching { write("IMG_1.jpg") }.exceptionOrNull() is IOException)
        assertFalse(File(provider.root, "IMG_1.jpg").exists())
    }

    @Test
    fun reportsTheLastModifiedTimeOfADocument() {
        provider.add("IMG_1.CR2.xmp", byteArrayOf(1)).setLastModified(5_000L)
        assertEquals(5_000L, writer.lastModified(provider.uri("IMG_1.CR2.xmp")))
        assertNull(writer.lastModified(provider.uri("missing.xmp")))
    }
}
