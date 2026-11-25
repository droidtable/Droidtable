// SPDX-License-Identifier: GPL-3.0-or-later
package droidtable.ui

import android.app.Application
import android.provider.DocumentsContract
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import droidtable.storage.FakeDocumentProvider
import droidtable.storage.PrefsFolderStore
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

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class DarkroomViewModelDeleteEditTest {
    @get:Rule
    val temp = TemporaryFolder()
    private lateinit var provider: FakeDocumentProvider
    private lateinit var model: DarkroomViewModel
    private val models = ViewModelStore()

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        val app = ApplicationProvider.getApplicationContext<Application>()
        PrefsFolderStore(app).tree = null
        provider = Robolectric.setupContentProvider(FakeDocumentProvider::class.java, FakeDocumentProvider.AUTHORITY)
        provider.root = temp.newFolder("photos")
        provider.add("a.CR2", byteArrayOf(1))
        provider.add("a.CR2.xmp", byteArrayOf(2))
        provider.add("b.JPG", byteArrayOf(3))
        model = DarkroomViewModel(app)
        models.put("model", model)
        model.chooseFolder(DocumentsContract.buildTreeDocumentUri(FakeDocumentProvider.AUTHORITY, "folder"))
        await { model.photos.map { it.raw.name } == listOf("a.CR2") }
    }

    @After
    fun tearDown() {
        models.clear()
        Dispatchers.resetMain()
    }

    private fun await(condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 10_000
        while (!condition() && System.currentTimeMillis() < deadline) Thread.sleep(20)
        assertTrue("timeout; message=${model.message} busy=${model.busy} current=${model.current?.raw?.name} xmp=${provider.bytes("a.CR2.xmp")?.size}", condition())
    }

    private val photoWithSidecar get() = model.photos.single { it.raw.name == "a.CR2" }

    @Test
    fun confirmDeleteEditOnlyOpensTheDialogForPhotosWithASidecar() {
        model.confirmDeleteEdit(photoWithSidecar)
        assertEquals("a.CR2.xmp", model.deleteEditTarget?.sidecar?.name)
        model.dismissDeleteEdit()
        assertNull(model.deleteEditTarget)

        model.updateLighttableFilter(LighttableFilter(showNonRaw = true))
        val withoutSidecar = model.photos.single { it.raw.name == "b.JPG" }
        model.confirmDeleteEdit(withoutSidecar)
        assertNull(model.deleteEditTarget)
    }

    @Test
    fun deleteEditRemovesTheSidecarFileAndRefreshesTheListing() {
        val revisionBefore = model.thumbnailRevision
        model.confirmDeleteEdit(photoWithSidecar)
        model.deleteEdit(model.deleteEditTarget!!)
        await { provider.bytes("a.CR2.xmp") == null }

        assertEquals("Deleted a.CR2.xmp", model.message)
        assertNull(model.deleteEditTarget) // the dialog is closed
        assertFalse(model.busy)
        assertNotNull(provider.bytes("a.CR2")) // the RAW is untouched
        await { model.photos.single { it.raw.name == "a.CR2" }.sidecar == null }
        assertTrue(model.thumbnailRevision > revisionBefore) // the edited thumbnail is dropped
    }

    @Test
    fun deleteEditWithoutASidecarDoesNothing() {
        model.updateLighttableFilter(LighttableFilter(showNonRaw = true))
        val withoutSidecar = model.photos.single { it.raw.name == "b.JPG" }
        model.deleteEdit(withoutSidecar)
        assertNull(model.message)
        assertFalse(model.busy)
        assertNotNull(provider.bytes("b.JPG"))
        assertNotNull(provider.bytes("a.CR2.xmp"))
    }

    @Test
    fun deleteEditWhileBusyDoesNothing() {
        provider.add("c.CR2", byteArrayOf(4))
        provider.add("c.CR2.xmp", byteArrayOf(5))
        model.refresh()
        await { model.photos.map { it.raw.name } == listOf("a.CR2", "c.CR2") }
        // the first call sets busy synchronously; the second must be refused while it runs
        model.deleteEdit(photoWithSidecar)
        model.deleteEdit(model.photos.single { it.raw.name == "c.CR2" })
        await { provider.bytes("a.CR2.xmp") == null }
        assertNotNull(provider.bytes("c.CR2.xmp")) // the busy-guarded call never ran
    }

    @Test
    fun deleteEditOfTheOpenPhotoClosesIt() {
        val photo = photoWithSidecar
        model.current = photo
        model.deleteEdit(photo)
        await { provider.bytes("a.CR2.xmp") == null }
        assertNull(model.current)
    }

    @Test
    fun deleteEditOfAnotherPhotoKeepsTheOpenOne() {
        provider.add("c.CR2", byteArrayOf(4))
        provider.add("c.CR2.xmp", byteArrayOf(5))
        model.refresh()
        await { model.photos.map { it.raw.name } == listOf("a.CR2", "c.CR2") }
        val open = photoWithSidecar
        model.current = open
        model.deleteEdit(model.photos.single { it.raw.name == "c.CR2" })
        await { provider.bytes("c.CR2.xmp") == null }
        assertEquals(open, model.current)
        assertNotNull(provider.bytes("a.CR2.xmp"))
    }

    @Test
    fun aRefusedDeleteKeepsTheFileAndReportsIt() {
        provider.refuseDelete = true
        model.deleteEdit(photoWithSidecar)
        await { model.message != null && !model.busy }
        assertTrue("message was '${model.message}'", model.message!!.contains("refused"))
        assertNotNull(provider.bytes("a.CR2.xmp"))
        assertEquals("a.CR2.xmp", model.photos.single { it.raw.name == "a.CR2" }.sidecar?.name)
    }
}
