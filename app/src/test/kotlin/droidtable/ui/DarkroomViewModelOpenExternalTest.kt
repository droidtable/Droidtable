// SPDX-License-Identifier: GPL-3.0-or-later
package droidtable.ui

import android.app.Application
import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import androidx.test.core.app.ApplicationProvider
import droidtable.storage.ExternalOpen
import droidtable.storage.FakeDocumentProvider
import droidtable.storage.PrefsFolderStore
import droidtable.storage.TestXmp
import java.io.File
import java.io.FileNotFoundException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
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

/**
 * "Open with" (Step 5, design 2026-11-14): [DarkroomViewModel.openExternal] on an ACTION_VIEW uri. The fake
 * provider stands in for ExternalStorageProvider; its authority is passed as the storage authority.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class DarkroomViewModelOpenExternalTest {
    @get:Rule
    val temp = TemporaryFolder()
    private lateinit var app: Application
    private lateinit var provider: FakeDocumentProvider
    private lateinit var media: FakeMediaProvider
    private lateinit var model: DarkroomViewModel

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        app = ApplicationProvider.getApplicationContext<Application>()
        PrefsFolderStore(app).tree = null
        provider = Robolectric.setupContentProvider(FakeDocumentProvider::class.java, FakeDocumentProvider.AUTHORITY)
        media = Robolectric.setupContentProvider(FakeMediaProvider::class.java, FakeMediaProvider.AUTHORITY)
        provider.root = temp.newFolder("storage")
        File(provider.root, "DCIM").mkdir()
        provider.add("DCIM/IMG_1.NEF", byteArrayOf(1, 2, 3))
        provider.add("DCIM/IMG_1.NEF.xmp", TestXmp.build())
        provider.add("notes.txt", "hello".toByteArray())
        model = DarkroomViewModel(app)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    /** The open runs through Dispatchers.IO, so wait for it with a real-time deadline. */
    private fun awaitOpen() {
        val deadline = System.currentTimeMillis() + 10_000
        while (model.current == null && model.message == null && System.currentTimeMillis() < deadline) {
            Thread.sleep(20)
        }
    }

    private fun awaitPendingGrant() {
        val deadline = System.currentTimeMillis() + 10_000
        while (model.pendingTreeGrant == null && model.current == null && model.message == null &&
            System.currentTimeMillis() < deadline
        ) {
            Thread.sleep(20)
        }
    }

    @Test
    fun nonImageUriIsRejectedWithoutOpeningAnything() {
        model.openExternal(provider.uri("notes.txt"), FakeDocumentProvider.AUTHORITY)
        assertNull(model.current)
        assertNull(model.folderName)
        assertTrue(model.message!!.contains("cannot open"))
        assertTrue(model.message!!.contains("notes.txt"))
    }

    @Test
    fun externalStorageDocumentOpensThroughItsParentTreeWithTheSidecarPaired() {
        model.openExternal(provider.uri("DCIM/IMG_1.NEF"), FakeDocumentProvider.AUTHORITY)
        awaitOpen()
        // the derived parent tree became the chosen folder and was remembered
        assertEquals("DCIM", model.folderName)
        assertEquals(
            ExternalOpen.treeUriString(FakeDocumentProvider.AUTHORITY, "DCIM"),
            PrefsFolderStore(app).tree,
        )
        val photo = model.current
        assertNotNull(photo)
        assertEquals("IMG_1.NEF", photo!!.raw.name)
        // the sidecar next to the RAW was paired from the listing, not picked by hand
        assertEquals("IMG_1.NEF.xmp", photo.sidecar?.name)
        assertEquals(
            "DCIM/IMG_1.NEF.xmp",
            ExternalOpen.documentId(android.net.Uri.parse(photo.sidecar!!.uri).pathSegments),
        )
    }

    @Test
    fun nonStorageDocumentFallsBackToTheReadOnlySingleFile() {
        provider.add("IMG_2.NEF", byteArrayOf(4, 5))
        provider.add("IMG_2.NEF.xmp", TestXmp.build())
        // the default storage authority does not match the fake provider: no tree can be derived
        model.openExternal(provider.uri("IMG_2.NEF"))
        awaitOpen()
        assertNull(model.folderName) // no folder was chosen
        val photo = model.current
        assertNotNull(photo)
        assertEquals(provider.uri("IMG_2.NEF").toString(), photo!!.raw.uri)
        // the sidecar document next to the VIEW uri is derived and read (existing XMP: no engine default needed)
        assertEquals("IMG_2.NEF.xmp", photo.sidecar?.name)
        assertEquals(
            ExternalOpen.documentUriString(FakeDocumentProvider.AUTHORITY, "IMG_2.NEF.xmp"),
            photo.sidecar?.uri,
        )
    }

    @Test
    fun nonRawImagesOpenTooAndProbeTheirSidecar() {
        provider.add("photo.jpg", byteArrayOf(6))
        provider.add("photo.jpg.xmp", TestXmp.build())
        model.openExternal(provider.uri("photo.jpg"))
        awaitOpen()
        val photo = model.current
        assertNotNull(photo)
        assertEquals("photo.jpg", photo!!.raw.name)
        assertEquals("photo.jpg.xmp", photo.sidecar?.name)
    }

    @Test
    fun standaloneWithoutSidecarDocumentOpensWithNoSidecarPaired() {
        provider.add("solo.png", byteArrayOf(7))
        model.openExternal(provider.uri("solo.png"))
        awaitOpen()
        val photo = model.current
        assertNotNull(photo)
        assertEquals("solo.png", photo!!.raw.name)
        // no XMP next to it: the sidecar is not fabricated, the engine default is the baseline
        assertNull(photo.sidecar)
        assertFalse(model.message?.contains("not a supported image") == true)
    }

    @Test
    fun ungrantedParentTreeAsksForTheFolderGrantThenOpensWithTheSidecar() {
        // the file sits in a folder the app cannot list yet
        model.openExternal(provider.uri("NEW/x.NEF"), FakeDocumentProvider.AUTHORITY)
        awaitPendingGrant()
        val pending = model.pendingTreeGrant
        assertNotNull(pending)
        assertNull(model.current)
        assertEquals(ExternalOpen.treeUriString(FakeDocumentProvider.AUTHORITY, "NEW"), pending!!.tree.toString())
        // the user grants the pre-seeded folder: the file is reopened through the tree, sidecar paired
        File(provider.root, "NEW").mkdir()
        provider.add("NEW/x.NEF", byteArrayOf(8))
        provider.add("NEW/x.NEF.xmp", TestXmp.build())
        model.onTreeGrantResult(pending.tree)
        assertNull(model.pendingTreeGrant)
        awaitOpen()
        assertEquals("NEW", model.folderName)
        val photo = model.current
        assertNotNull(photo)
        assertEquals("x.NEF", photo!!.raw.name)
        assertEquals("x.NEF.xmp", photo.sidecar?.name)
    }

    @Test
    fun fileManagerUriWithEmbeddedStoragePathPromptsForTheExternalStorageTree() {
        // a FileProvider-style uri (no "document" segment) whose path embeds the real storage path:
        // the parent tree is derived as the ExternalStorageProvider tree of that path
        val uri = android.net.Uri.parse("content://some.file.manager.fileprovider/root/storage/emulated/0/NEW/y.NEF")
        model.openExternal(uri) // default storage authority: the uri is not one of its documents
        awaitPendingGrant()
        val pending = model.pendingTreeGrant
        assertNotNull(pending)
        assertNull(model.current)
        assertEquals(uri, pending!!.file)
        assertEquals("y.NEF", pending.name)
        assertEquals(
            "content://com.android.externalstorage.documents/tree/primary%3ANEW",
            pending.tree.toString(),
        )
    }

    @Test
    fun downloadsProviderRawUriMapsToTheDownloadTree() {
        // DownloadsProvider serves files as `raw:/storage/emulated/0/Download/...` document ids (the slashes
        // arrive percent-encoded; Uri.getPath decodes them) — the tree must map to primary:Download
        val uri = android.net.Uri.parse(
            "content://com.android.providers.downloads.documents/document/raw%3A%2Fstorage%2Femulated%2F0%2FDownload%2FIMG_7894.CR2",
        )
        model.openExternal(uri)
        awaitPendingGrant()
        val pending = model.pendingTreeGrant
        assertNotNull(pending)
        assertEquals("IMG_7894.CR2", pending!!.name)
        assertEquals(
            "content://com.android.externalstorage.documents/tree/primary%3ADownload",
            pending.tree.toString(),
        )
    }

    @Test
    fun cancelledFolderGrantFallsBackToTheReadOnlySingleFile() {
        model.openExternal(provider.uri("NEW/y.NEF"), FakeDocumentProvider.AUTHORITY)
        awaitPendingGrant()
        val pending = model.pendingTreeGrant
        assertNotNull(pending)
        model.onTreeGrantResult(null) // user cancels the picker
        assertNull(model.pendingTreeGrant)
        awaitOpen()
        assertNull(model.folderName) // no folder chosen
        val photo = model.current
        assertNotNull(photo)
        assertEquals(pending!!.file.toString(), photo!!.raw.uri)
        assertNull(photo.sidecar)
    }

    @Test
    fun mediaStoreUriDerivesThePrimaryTreeFromItsRelativePath() {
        // file managers (e.g. cxinventor) hand over content://media/... uris; the VIEW grant makes the row
        // queryable, and relative_path + display_name map it to the primary: tree
        media.row = mapOf(
            "volume_name" to "external_primary",
            "relative_path" to "Documents/test/",
            "_display_name" to "IMG_7894.CR2",
        )
        val uri = Uri.parse("content://media/external/images/media/42")
        model.openExternal(uri)
        awaitPendingGrant()
        val pending = model.pendingTreeGrant
        assertNotNull(pending)
        assertNull(model.current)
        assertEquals(uri, pending!!.file)
        assertEquals("IMG_7894.CR2", pending.name)
        assertEquals(
            "content://com.android.externalstorage.documents/tree/primary%3ADocuments%2Ftest",
            pending.tree.toString(),
        )
    }

    @Test
    fun mediaStoreUriWithDataColumnUsesTheAbsolutePath() {
        media.row = mapOf("_data" to "/storage/emulated/0/DCIM/IMG_9.CR2", "_display_name" to "IMG_9.CR2")
        model.openExternal(Uri.parse("content://media/external/images/media/43"))
        awaitPendingGrant()
        val pending = model.pendingTreeGrant
        assertNotNull(pending)
        assertEquals("IMG_9.CR2", pending!!.name)
        assertEquals(
            "content://com.android.externalstorage.documents/tree/primary%3ADCIM",
            pending.tree.toString(),
        )
    }

    @Test
    fun mediaStoreUriOnTheInternalVolumeFallsBackToTheReadOnlySingleFile() {
        media.row = mapOf(
            "_data" to "/data/media/0/Pictures/x.CR2",
            "volume_name" to "internal",
            "relative_path" to "Pictures/",
            "_display_name" to "x.CR2",
        )
        model.openExternal(Uri.parse("content://media/internal/images/media/7"))
        awaitOpen()
        assertNull(model.folderName) // no tree can be derived from the internal volume
        val photo = model.current
        assertNotNull(photo)
        assertEquals("x.CR2", photo!!.raw.name)
        assertNull(photo.sidecar)
    }

    @Test
    fun mediaStoreUriWithGrantedParentTreeOpensThroughTheTreeWithTheSidecarPaired() {
        media.row = mapOf(
            "volume_name" to "external_primary",
            "relative_path" to "DCIM/",
            "_display_name" to "IMG_1.NEF",
        )
        // the tree is addressed through the (fake) storage authority, like ExternalStorageProvider in production
        model.openExternal(
            Uri.parse("content://media/external/images/media/44"),
            treeAuthority = FakeDocumentProvider.AUTHORITY,
        )
        awaitOpen()
        assertEquals("DCIM", model.folderName)
        val photo = model.current
        assertNotNull(photo)
        assertEquals("IMG_1.NEF", photo!!.raw.name)
        // the sidecar next to the RAW was paired from the tree listing
        assertEquals("IMG_1.NEF.xmp", photo.sidecar?.name)
        assertEquals(
            "primary:DCIM/IMG_1.NEF.xmp",
            ExternalOpen.documentId(Uri.parse(photo.sidecar!!.uri).pathSegments),
        )
    }

    @Test
    fun grantedAncestorTreeOpensSubfolderFilesDirectlyWithTheSidecarPaired() {
        // the app holds a grant on primary:DCIM; the file sits in a subfolder. A grant covers only its own
        // tree uri, so the file must be addressed as a document under the granted tree — no picker, no listing.
        val grantedTree = DocumentsContract.buildTreeDocumentUri(FakeDocumentProvider.AUTHORITY, "primary:DCIM")
        model.chooseFolder(grantedTree)
        File(provider.root, "DCIM/sub").mkdirs()
        provider.add("DCIM/sub/IMG_1.NEF", byteArrayOf(1, 2, 3))
        provider.add("DCIM/sub/IMG_1.NEF.xmp", TestXmp.build())
        media.row = mapOf(
            "volume_name" to "external_primary",
            "relative_path" to "DCIM/sub/",
            "_display_name" to "IMG_1.NEF",
        )
        model.openExternal(
            Uri.parse("content://media/external/images/media/45"),
            treeAuthority = FakeDocumentProvider.AUTHORITY,
        )
        awaitOpen()
        assertNull(model.pendingTreeGrant) // no picker: the ancestor grant covers the file
        assertEquals("DCIM", model.folderName)
        val photo = model.current
        assertNotNull(photo)
        assertEquals("IMG_1.NEF", photo!!.raw.name)
        assertEquals("IMG_1.NEF.xmp", photo.sidecar?.name)
        assertEquals(
            "primary:DCIM/sub/IMG_1.NEF",
            ExternalOpen.documentId(Uri.parse(photo.raw.uri).pathSegments),
        )
    }
}

/** Stand-in for MediaStore (`content://media/...`): serves one configurable row for every query. */
class FakeMediaProvider : ContentProvider() {
    // the app under test queries on Dispatchers.IO, so the row must be visible across threads
    @Volatile
    var row: Map<String, String?> = emptyMap()

    override fun onCreate() = true

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        args: Array<out String>?,
        sort: String?,
    ): Cursor {
        val columns = projection ?: arrayOf("_id")
        val cursor = MatrixCursor(columns)
        cursor.addRow(columns.map { row[it] })
        return cursor
    }

    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?) = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?) = 0
    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor = throw FileNotFoundException(uri.toString())

    companion object {
        const val AUTHORITY = "media"
    }
}
