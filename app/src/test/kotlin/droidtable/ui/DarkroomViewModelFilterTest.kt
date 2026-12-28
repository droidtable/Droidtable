// SPDX-License-Identifier: GPL-3.0-or-later
package droidtable.ui

import android.app.Application
import android.provider.DocumentsContract
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import droidtable.storage.ColorLabel
import droidtable.storage.FakeDocumentProvider
import droidtable.storage.PhotoLabels
import droidtable.storage.PrefsFolderStore
import droidtable.storage.SidecarLabels
import droidtable.storage.TestXmp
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

    // ---- rating and color labels (issue #6) ------------------------------------------------------------------

    private fun await(condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 10_000
        while (!condition() && System.currentTimeMillis() < deadline) Thread.sleep(20)
        assertTrue(condition())
    }

    @Test
    fun theFilterIsRememberedForTheNextStart() {
        val filter = LighttableFilter(rating = RatingFilter.THREE, colors = ColorFilter(include = setOf(ColorLabel.RED)))
        model.updateLighttableFilter(filter)
        assertEquals(filter, DarkroomViewModel(ApplicationProvider.getApplicationContext<Application>()).also { models.put("second", it) }.lighttableFilter)
    }

    @Test
    fun labelsComeWithTheListingAndDriveTheRatingFilter() {
        provider.add(
            "a.CR2.xmp",
            String(TestXmp.build(extraDescriptionAttributes = "xmlns:xmp=\"http://ns.adobe.com/xap/1.0/\" xmp:Rating=\"4\""), Charsets.UTF_8).toByteArray(),
        )
        model.refresh()
        await { model.photos.singleOrNull()?.sidecar != null && model.labelsOf(model.photos.single()).rating == 4 }
        model.updateLighttableFilter(LighttableFilter(rating = RatingFilter.FIVE))
        assertTrue(model.photos.isEmpty())
        assertEquals(1, model.ratingCounts[RatingFilter.FOUR])
    }

    @Test
    fun aStarOrColorTapIsWrittenIntoTheSidecar() {
        provider.add("a.CR2.xmp", TestXmp.build())
        model.refresh()
        await { model.photos.singleOrNull()?.sidecar != null }
        model.tapRating(model.photos.single(), 3)
        await { !model.busy && model.labelsOf(model.photos.single()).rating == 3 }
        model.toggleColor(model.photos.single(), ColorLabel.BLUE)
        await { !model.busy && ColorLabel.BLUE in model.labelsOf(model.photos.single()).colors }
        assertEquals(PhotoLabels(3, setOf(ColorLabel.BLUE)), SidecarLabels.read(provider.root.resolve("a.CR2.xmp").readBytes()))
        assertEquals(null, model.message)
    }
}
