// SPDX-License-Identifier: GPL-3.0-or-later
package droidtable.storage

import android.content.ContentResolver
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import java.io.File
import java.io.IOException
import org.junit.Assert.assertArrayEquals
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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SafSidecarLocationTest {
    @get:Rule
    val temp = TemporaryFolder()

    private lateinit var provider: FakeDocumentProvider
    private lateinit var resolver: ContentResolver
    private val original = TestXmp.build()

    @Before
    fun setUp() {
        provider = Robolectric.setupContentProvider(FakeDocumentProvider::class.java, FakeDocumentProvider.AUTHORITY)
        provider.root = temp.newFolder("documents")
        resolver = ApplicationProvider.getApplicationContext<Context>().contentResolver
        provider.add("IMG_1.CR2.xmp", original)
    }

    private fun location(parent: Boolean = true) = SafSidecarLocation(
        resolver, provider.uri("IMG_1.CR2.xmp"), "IMG_1.CR2.xmp", if (parent) provider.uri("folder") else null,
    )

    @Test
    fun statsReadsAndReportsAMissingDocument() {
        val stat = location().stat()!!
        assertEquals(original.size.toLong(), stat.size)
        assertEquals(File(provider.root, "IMG_1.CR2.xmp").lastModified(), stat.lastModified)
        assertArrayEquals(original, location().read())
        File(provider.root, "IMG_1.CR2.xmp").delete()
        assertNull(location().stat())
    }

    @Test
    fun statTreatsAMissingDocumentWrappedByTheBinderAsGone() {
        // The real provider fails the query of a deleted document with a FileNotFoundException that arrives
        // across the binder flattened into an IllegalArgumentException's message (no cause is set; phone logcat
        // 2026-11-25, after Delete edit removed the sidecar and the verification queried it again); the fake
        // mimics that. stat must report "gone" — returning null — not throw, or the caller's coroutine crashes.
        val neverExisted = SafSidecarLocation(resolver, provider.uri("never.CR2.xmp"), "never.CR2.xmp")
        assertNull(neverExisted.stat())
        val deleted = location()
        assertNotNull(deleted.stat())
        File(provider.root, "IMG_1.CR2.xmp").delete()
        assertNull(deleted.stat())
    }

    @Test
    fun overwriteTruncatesInsteadOfLeavingATail() {
        val shorter = original.copyOf(original.size / 2)
        location().overwrite(shorter)
        assertArrayEquals(shorter, provider.bytes("IMG_1.CR2.xmp"))
        location().overwrite(original)
        assertArrayEquals(original, provider.bytes("IMG_1.CR2.xmp"))
    }

    @Test
    fun anUnwritableDocumentFailsWithAnException() {
        provider.failOpenForWrite = true
        try {
            location().overwrite(original)
            throw AssertionError("expected an exception")
        } catch (expected: java.io.FileNotFoundException) {
        }
        assertArrayEquals(original, provider.bytes("IMG_1.CR2.xmp"))
    }

    @Test
    fun createsVerifiesAndDeletesASibling() {
        val sidecar = location()
        sidecar.createSibling("IMG_1.CR2.xmp.droidtable-bak-1", original)
        assertArrayEquals(original, provider.bytes("IMG_1.CR2.xmp.droidtable-bak-1"))
        assertTrue(sidecar.deleteSibling("IMG_1.CR2.xmp.droidtable-bak-1"))
        assertNull(provider.bytes("IMG_1.CR2.xmp.droidtable-bak-1"))
        assertFalse(sidecar.deleteSibling("never-created"))
    }

    @Test
    fun withoutFolderAccessSiblingsAreRefused() {
        try {
            location(parent = false).createSibling("x.bak", original)
            throw AssertionError("expected IOException")
        } catch (expected: IOException) {
        }
    }

    @Test
    fun aProviderThatRefusesToCreateIsAnIoError() {
        provider.refuseCreate = true
        try {
            location().createSibling("x.bak", original)
            throw AssertionError("expected IOException")
        } catch (expected: IOException) {
        }
    }

    @Test
    fun theStoreSavesThroughTheProviderWithABesideBackupThatIsRemoved() {
        val store = SidecarStore(FakePrivateBackups(), clock = { 0L })
        val sidecar = location()
        val opened = (store.open(sidecar) as OpenResult.Opened).sidecar
        val staged = TestXmp.withEdit()
        val result = store.save(sidecar, opened, staged, TestXmp.editOf()) as SaveResult.Published
        assertNull(result.backupKept)
        assertArrayEquals(staged, provider.bytes("IMG_1.CR2.xmp"))
        assertEquals(listOf("IMG_1.CR2.xmp"), provider.root.list()!!.toList())
    }

    @Test
    fun theStoreFallsBackToPrivateBackupsWithoutFolderAccess() {
        val privateBackups = FakePrivateBackups()
        val store = SidecarStore(privateBackups, clock = { 0L }, keepBackupAfterSuccess = true)
        val sidecar = location(parent = false)
        val opened = (store.open(sidecar) as OpenResult.Opened).sidecar
        val result = store.save(sidecar, opened, TestXmp.withEdit(), TestXmp.editOf()) as SaveResult.Published
        assertEquals(BackupPlace.APP_PRIVATE, result.backupKept!!.place)
        assertEquals(1, privateBackups.files.size)
    }

    @Test
    fun anExternalChangeIsDetectedAsAConflictThroughTheProvider() {
        val store = SidecarStore(FakePrivateBackups(), clock = { 0L })
        val sidecar = location()
        val opened = (store.open(sidecar) as OpenResult.Opened).sidecar
        File(provider.root, "IMG_1.CR2.xmp").apply { writeBytes(TestXmp.build(rights = listOf("changed"))) }
        val result = store.save(sidecar, opened, TestXmp.withEdit(), TestXmp.editOf())
        assertTrue("was $result", result is SaveResult.Conflict)
        assertNotNull(provider.bytes("IMG_1.CR2.xmp"))
    }

    private fun missing(parent: Boolean = true) = SafSidecarLocation(
        resolver, null, "IMG_2.CR2.xmp", if (parent) provider.uri("folder") else null,
    )

    @Test
    fun aMissingSidecarReportsNoStatAndIsCreatedInTheGrantedFolder() {
        val l = missing()
        assertNull(l.stat())
        l.create(original)
        assertArrayEquals(original, provider.bytes("IMG_2.CR2.xmp"))
        assertEquals(original.size.toLong(), l.stat()!!.size)
        assertArrayEquals(original, l.read())
        try {
            l.create(original)
            throw AssertionError("expected IOException")
        } catch (expected: IOException) {
        }
    }

    @Test
    fun creatingNeedsFolderAccess() {
        try {
            missing(parent = false).create(original)
            throw AssertionError("expected IOException")
        } catch (expected: IOException) {
        }
        provider.refuseCreate = true
        try {
            missing().create(original)
            throw AssertionError("expected IOException")
        } catch (expected: IOException) {
        }
    }

    @Test
    fun aSidecarThatAppearedMeanwhileMakesTheProviderRenameAndTheCreateFailsCleanly() {
        provider.add("IMG_2.CR2.xmp", TestXmp.build(rights = listOf("someone else")))
        try {
            missing().create(original)
            throw AssertionError("expected IOException")
        } catch (expected: IOException) {
        }
        // the other file is untouched and the provider's renamed document was removed again
        assertEquals(listOf("IMG_1.CR2.xmp", "IMG_2.CR2.xmp"), provider.root.list()!!.sorted())
        assertArrayEquals(TestXmp.build(rights = listOf("someone else")), provider.bytes("IMG_2.CR2.xmp"))
    }

    @Test
    fun deleteRemovesACreatedSidecar() {
        val l = missing()
        assertTrue(l.delete()) // nothing to delete
        l.create(original)
        assertTrue(l.delete())
        assertNull(provider.bytes("IMG_2.CR2.xmp"))
        assertNull(l.stat())
    }

    @Test
    fun theStoreCreatesTheFirstSidecarThroughTheProvider() {
        val store = SidecarStore(FakePrivateBackups(), clock = { 0L })
        val l = missing()
        val opened = (store.adoptDefault(original) as OpenResult.Opened).sidecar
        val staged = TestXmp.withEdit()
        val result = store.save(l, opened, staged, TestXmp.editOf()) as SaveResult.Published
        assertArrayEquals(staged, provider.bytes("IMG_2.CR2.xmp"))
        assertTrue(result.sidecar.existsOnDisk)
        assertEquals(listOf("IMG_1.CR2.xmp", "IMG_2.CR2.xmp"), provider.root.list()!!.sorted())
    }
}
