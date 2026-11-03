// SPDX-License-Identifier: GPL-3.0-or-later
package darkdroid.ui

import android.app.Application
import android.provider.DocumentsContract
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import darkdroid.storage.FakeDocumentProvider
import darkdroid.storage.PrefsFolderStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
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
class DarkroomViewModelFilterTest {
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
        provider.add("b.JPG", byteArrayOf(2))
        provider.add("b.JPG.xmp", byteArrayOf(3))
        model = DarkroomViewModel(app)
        models.put("model", model)
        model.chooseFolder(DocumentsContract.buildTreeDocumentUri(FakeDocumentProvider.AUTHORITY, "folder"))
        awaitNames(listOf("a.CR2"))
    }

    @After
    fun tearDown() {
        models.clear()
        Dispatchers.resetMain()
    }

    private fun awaitNames(expected: List<String>) {
        val deadline = System.currentTimeMillis() + 10_000
        while (model.photos.map { it.raw.name } != expected && System.currentTimeMillis() < deadline) Thread.sleep(20)
        assertEquals(expected, model.photos.map { it.raw.name })
    }

    @Test
    fun changingFiltersUsesTheFullListingWithoutReadingTheFolderAgain() {
        provider.root.resolve("b.JPG").delete()
        model.updateLighttableFilter(LighttableFilter(showNonRaw = true))
        assertEquals(listOf("a.CR2", "b.JPG"), model.photos.map { it.raw.name })
        model.updateLighttableFilter(LighttableFilter(showNonRaw = true, sidecars = SidecarFilter.WITH))
        assertEquals(listOf("b.JPG"), model.photos.map { it.raw.name })
        model.updateLighttableFilter(LighttableFilter())
        assertEquals(listOf("a.CR2"), model.photos.map { it.raw.name })
    }

    @Test
    fun refreshingReevaluatesSidecarPresenceWithoutResettingFilters() {
        val filter = LighttableFilter(sidecars = SidecarFilter.WITH)
        model.updateLighttableFilter(filter)
        assertTrue(model.photos.isEmpty())
        provider.add("a.CR2.xmp", byteArrayOf(4))
        model.refresh()
        awaitNames(listOf("a.CR2"))
        assertEquals(filter, model.lighttableFilter)
        assertEquals("a.CR2.xmp", model.photos.single().sidecar?.name)
        model.updateLighttableFilter(filter.copy(sidecars = SidecarFilter.WITHOUT))
        assertTrue(model.photos.isEmpty())
    }
}
