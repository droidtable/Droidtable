// SPDX-License-Identifier: GPL-3.0-or-later
package droidtable.ui

import android.app.Application
import android.provider.DocumentsContract
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import droidtable.storage.FakeDocumentProvider
import droidtable.storage.FolderMemory
import droidtable.storage.PrefsFolderStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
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
class DarkroomViewModelFolderPickTest {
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
        model = DarkroomViewModel(app)
        models.put("model", model)
    }

    @After
    fun tearDown() {
        models.clear()
        Dispatchers.resetMain()
    }

    @Test
    fun prepareFolderPickReleasesThePersistedGrantSoThePickerAcceptsTheFolderAgain() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val tree = DocumentsContract.buildTreeDocumentUri(FakeDocumentProvider.AUTHORITY, "folder")
        model.chooseFolder(tree)
        assertEquals(listOf(tree.toString()), FolderMemory.grantedTrees(app.contentResolver))

        model.prepareFolderPick()

        assertEquals(emptyList<String>(), FolderMemory.grantedTrees(app.contentResolver))
        assertNull(PrefsFolderStore(app).tree)

        // The same tree can be granted again once the picker returns it.
        model.chooseFolder(tree)
        assertEquals(listOf(tree.toString()), FolderMemory.grantedTrees(app.contentResolver))
    }

    @Test
    fun prepareFolderPickWithoutARememberedFolderDoesNothing() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        model.prepareFolderPick()
        assertEquals(emptyList<String>(), FolderMemory.grantedTrees(app.contentResolver))
        assertNull(PrefsFolderStore(app).tree)
    }
}
