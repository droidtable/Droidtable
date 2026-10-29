// SPDX-License-Identifier: GPL-3.0-or-later
package darkdroid.storage

import android.content.Context
import android.provider.DocumentsContract
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SafPhotoFolderTest {
    @get:Rule
    val temp = TemporaryFolder()

    private lateinit var provider: FakeDocumentProvider
    private lateinit var folder: SafPhotoFolder
    private val xmp = TestXmp.build()

    @Before
    fun setUp() {
        provider = Robolectric.setupContentProvider(FakeDocumentProvider::class.java, FakeDocumentProvider.AUTHORITY)
        provider.root = temp.newFolder("photos")
        val tree = DocumentsContract.buildTreeDocumentUri(FakeDocumentProvider.AUTHORITY, "folder")
        folder = SafPhotoFolder(ApplicationProvider.getApplicationContext<Context>().contentResolver, tree)
        provider.add("IMG_1.CR2", byteArrayOf(1, 2, 3))
        provider.add("IMG_1.CR2.xmp", xmp)
        provider.add("IMG_2.CR2", byteArrayOf(4))
        provider.add("readme.txt", byteArrayOf(5))
    }

    @Test
    fun listsTheFolderAndPairsRawsWithTheirSidecars() {
        val entries = folder.list()
        assertEquals(listOf("IMG_1.CR2", "IMG_1.CR2.xmp", "IMG_2.CR2", "readme.txt"), entries.map { it.name })
        assertEquals(3L, entries.first { it.name == "IMG_1.CR2" }.size)
        val items = PhotoFolder.items(entries)
        assertEquals(listOf("IMG_1.CR2", "IMG_2.CR2"), items.map { it.raw.name })
        assertEquals("IMG_1.CR2.xmp", items[0].sidecar?.name)
        assertNull(items[1].sidecar)
    }

    @Test
    fun anExistingSidecarIsReadThroughItsLocation() {
        val item = PhotoFolder.items(folder.list())[0]
        val location = folder.sidecarLocation(item)
        assertEquals("IMG_1.CR2.xmp", location.name)
        assertArrayEquals(xmp, location.read())
    }

    @Test
    fun aMissingSidecarIsCreatedInTheFolderOnTheFirstSave() {
        val item = PhotoFolder.items(folder.list())[1]
        val location = folder.sidecarLocation(item)
        assertNull(location.stat())
        val store = SidecarStore(FakePrivateBackups(), clock = { 0L })
        val opened = (store.adoptDefault(xmp) as OpenResult.Opened).sidecar
        val staged = TestXmp.withEdit()
        assertTrue(store.save(location, opened, staged, TestXmp.editOf()) is SaveResult.Published)
        assertArrayEquals(staged, provider.bytes("IMG_2.CR2.xmp"))
        // a fresh listing now shows the sidecar next to its RAW
        assertEquals("IMG_2.CR2.xmp", PhotoFolder.items(folder.list())[1].sidecar?.name)
    }
}