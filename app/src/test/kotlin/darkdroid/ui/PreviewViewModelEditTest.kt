// SPDX-License-Identifier: GPL-3.0-or-later
package darkdroid.ui

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import darkdroid.storage.FakeDocumentProvider
import darkdroid.storage.TestXmp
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

/** The edit state machine of the debug action; rendering and saving need the engine process (Step 4e). */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PreviewViewModelEditTest {
    @get:Rule
    val temp = TemporaryFolder()

    private lateinit var provider: FakeDocumentProvider
    private lateinit var model: PreviewViewModel

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        provider = Robolectric.setupContentProvider(FakeDocumentProvider::class.java, FakeDocumentProvider.AUTHORITY)
        provider.root = temp.newFolder("documents")
        model = PreviewViewModel(ApplicationProvider.getApplicationContext<Application>())
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun pickSidecar(id: String, bytes: ByteArray?) {
        if (bytes != null) provider.add(id, bytes)
        model.pickSidecar(provider.uri(id))
        // The sidecar is opened on Dispatchers.IO; wait for the result to land.
        val deadline = System.currentTimeMillis() + 10_000
        while (model.exposureEv == null && model.saveMessage == null && System.currentTimeMillis() < deadline) Thread.sleep(20)
    }

    private val editable = TestXmp.build(items = listOf(TestXmp.exposureItem(0.25f)))

    @Test
    fun openingAnEditableSidecarShowsItsExposure() {
        pickSidecar("a.xmp", editable)
        assertEquals(0.25f, model.exposureEv!!, 0f)
        assertEquals("a.xmp", model.sidecar!!.name)
        assertFalse(model.hasPendingEdit)
        assertNull(model.saveMessage)
        assertTrue(model.canEdit)
    }

    @Test
    fun adjustingAndResettingTracksThePendingEdit() {
        pickSidecar("a.xmp", editable)
        model.adjustExposure(0.5f)
        assertEquals(0.75f, model.exposureEv!!, 0f)
        assertTrue(model.hasPendingEdit)
        model.adjustExposure(-0.5f)
        assertEquals(0.25f, model.exposureEv!!, 0f)
        assertFalse(model.hasPendingEdit)
        model.adjustExposure(1f)
        model.resetEdits()
        assertEquals(0.25f, model.exposureEv!!, 0f)
        assertFalse(model.hasPendingEdit)
    }

    @Test
    fun pickingAnotherSidecarDropsTheEdit() {
        pickSidecar("a.xmp", editable)
        model.adjustExposure(1f)
        pickSidecar("b.xmp", TestXmp.build(items = listOf(TestXmp.exposureItem(2f))))
        assertEquals(2f, model.exposureEv!!, 0f)
        assertFalse(model.hasPendingEdit)
    }

    @Test
    fun aSidecarWithoutAnEditableExposureSaysSo() {
        pickSidecar("a.xmp", TestXmp.build(items = listOf(TestXmp.localContrastItem(0.5f))))
        assertNull(model.exposureEv)
        model.adjustExposure(0.5f)
        assertTrue(model.saveMessage!!.contains("no active exposure"))
        assertFalse(model.hasPendingEdit)
    }

    @Test
    fun malformedAndMissingSidecarsAreExplained() {
        pickSidecar("bad.xmp", "not xml".toByteArray())
        assertTrue(model.saveMessage!!.contains("cannot be edited"))
        assertNull(model.exposureEv)
        model.adjustExposure(1f) // no session: ignored
        assertFalse(model.hasPendingEdit)

        pickSidecar("gone.xmp", null)
        assertNotNull(model.saveMessage)
        assertTrue(model.saveMessage!!.contains("does not exist"))
    }

    @Test
    fun editingNeedsASidecarAndSavingNeedsBothFiles() {
        assertFalse(model.canEdit)
        model.save() // no files picked: nothing happens
        assertFalse(model.saving)
    }
}
