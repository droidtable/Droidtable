// SPDX-License-Identifier: GPL-3.0-or-later
package darkdroid.storage

import java.io.IOException
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Fault-injecting fake of a document-provider sidecar with no atomic-replace guarantee. */
class FakeLocation(var content: ByteArray?, override val name: String = "IMG_0001.CR2.xmp") : SidecarLocation {
    var modified = 1_000L
    val siblings = mutableMapOf<String, ByteArray>()
    var overwriteCalls = 0
    var failSiblings = false
    var failStat = false
    var failRead = false

    /** Throws after truncating, like a provider failing mid-write. */
    var truncateThenFail = false
    var corruptWrites = false
    var failRestore = false
    var failCreate = false
    var corruptCreate = false
    var failDelete = false
    var createCalls = 0
    var onRead: (() -> Unit)? = null

    override fun stat(): SidecarStat? {
        if (failStat) throw IOException("stat failed")
        return content?.let { SidecarStat(it.size.toLong(), modified) }
    }

    override fun read(): ByteArray {
        onRead?.invoke()
        if (failRead) throw IOException("read failed")
        return content?.copyOf() ?: throw IOException("missing")
    }

    override fun overwrite(data: ByteArray) {
        overwriteCalls++
        val isRestore = content != null && overwriteCalls > 1
        if (failRestore && isRestore) throw IOException("restore failed")
        if (truncateThenFail && overwriteCalls == 1) {
            content = ByteArray(0)
            throw IOException("provider write failed")
        }
        content = if (corruptWrites && overwriteCalls == 1) data.copyOf(data.size / 2) else data.copyOf()
        modified++
    }

    override fun create(data: ByteArray) {
        createCalls++
        if (content != null) throw IOException("already exists")
        content = if (failCreate || corruptCreate) data.copyOf(data.size / 2) else data.copyOf()
        modified++
        if (failCreate) throw IOException("provider create failed")
    }

    override fun delete(): Boolean {
        if (failDelete) return false
        content = null
        return true
    }

    override fun createSibling(siblingName: String, data: ByteArray) {
        if (failSiblings) throw IOException("provider refuses siblings")
        siblings[siblingName] = data.copyOf()
    }

    override fun deleteSibling(siblingName: String) = siblings.remove(siblingName) != null
}

class FakePrivateBackups : PrivateBackups {
    val files = mutableMapOf<String, ByteArray>()
    var fail = false

    override fun write(backupName: String, data: ByteArray): String {
        if (fail) throw IOException("private storage full")
        files[backupName] = data.copyOf()
        return "private/$backupName"
    }

    override fun delete(reference: String) = files.remove(reference.removePrefix("private/")) != null
}

class SidecarStoreTest {
    private val original = TestXmp.build()
    private val staged = TestXmp.withEdit()
    private val edit = TestXmp.editOf()
    private val privateBackups = FakePrivateBackups()
    private val store = SidecarStore(privateBackups, clock = { 1_700_000_000_123L })

    private fun opened(location: FakeLocation): OpenedSidecar =
        (store.open(location) as OpenResult.Opened).sidecar

    @Test
    fun openRecordsContentIdentity() {
        val location = FakeLocation(original)
        val sidecar = opened(location)
        assertArrayEquals(original, sidecar.bytes)
        assertEquals(SidecarStat(original.size.toLong(), 1_000L), sidecar.stat)
        assertEquals(64, sidecar.sha256.length)
    }

    @Test
    fun openReportsMissingMalformedAndFailedSidecars() {
        assertEquals(OpenResult.Missing, store.open(FakeLocation(null)))
        assertTrue(store.open(FakeLocation("garbage".toByteArray())) is OpenResult.Malformed)
        assertTrue(store.open(FakeLocation(original).apply { failRead = true }) is OpenResult.Failed)
        assertTrue(store.open(FakeLocation(original).apply { failStat = true }) is OpenResult.Failed)
    }

    @Test
    fun openDetectsAChangeWhileReading() {
        val location = FakeLocation(original)
        location.onRead = { location.modified++ }
        assertTrue(store.open(location) is OpenResult.Failed)
    }

    @Test
    fun noEditWritesNothing() {
        val location = FakeLocation(original)
        val result = store.save(location, opened(location), staged, null)
        assertEquals(SaveResult.NoChanges, result)
        assertEquals(0, location.overwriteCalls)
        assertTrue(location.siblings.isEmpty() && privateBackups.files.isEmpty())
    }

    @Test
    fun savePublishesVerifiesAndDropsTheBackup() {
        val location = FakeLocation(original)
        val result = store.save(location, opened(location), staged, edit) as SaveResult.Published
        assertArrayEquals(staged, location.content)
        assertNull(result.backupKept)
        assertTrue(location.siblings.isEmpty())
        assertArrayEquals(staged, result.sidecar.bytes)
        // The returned snapshot is a valid baseline for the next save.
        assertEquals(result.sidecar.stat, location.stat())
    }

    @Test
    fun theRawNameIsPassedToTheValidator() {
        val desktop = TestXmp.build(extraDescriptionAttributes = TestXmp.derivedFrom("sample1.cr2"))
        val stagedFile = TestXmp.build(
            items = TestXmp.items() + TestXmp.Item("exposure", 0, TestXmp.editedParams), currentHash = TestXmp.HASH_B,
            extraDescriptionAttributes = TestXmp.derivedFrom("IMG_0001.CR2"),
        )
        val location = FakeLocation(desktop)
        val sidecar = opened(location)
        assertTrue(store.save(location, sidecar, stagedFile, edit) is SaveResult.Rejected)
        assertTrue(store.save(location, sidecar, stagedFile, edit, rawName = "IMG_0001.CR2") is SaveResult.Published)
    }

    @Test
    fun backupIsCreatedBesideTheSidecarWithTimestampedName() {
        val location = FakeLocation(original)
        val seen = mutableListOf<String>()
        location.onRead = { seen += location.siblings.keys }
        store.save(location, opened(location), staged, edit)
        val expected = "IMG_0001.CR2.xmp.darkdroid-bak-20231114T221320123Z"
        assertTrue(seen.contains(expected))
    }

    @Test
    fun backupCanBeKeptAfterSuccess() {
        val keeper = SidecarStore(privateBackups, clock = { 0L }, keepBackupAfterSuccess = true)
        val location = FakeLocation(original)
        val sidecar = (keeper.open(location) as OpenResult.Opened).sidecar
        val result = keeper.save(location, sidecar, staged, edit) as SaveResult.Published
        val backup = result.backupKept!!
        assertEquals(BackupPlace.BESIDE_SIDECAR, backup.place)
        assertArrayEquals(original, location.siblings[backup.reference])
    }

    @Test
    fun invalidStagedFileNeverTouchesTheSidecar() {
        val location = FakeLocation(original)
        val sidecar = opened(location)
        val lossy = TestXmp.withEdit(params = TestXmp.exposureParams, base = TestXmp.items().take(1))
        val result = store.save(location, sidecar, lossy, edit)
        assertTrue(result is SaveResult.Rejected)
        val garbage = store.save(location, sidecar, "junk".toByteArray(), edit) as SaveResult.Rejected
        assertEquals(RejectReason.MALFORMED_STAGED, garbage.validation.reason)
        assertEquals(0, location.overwriteCalls)
        assertTrue(location.siblings.isEmpty())
        assertArrayEquals(original, location.content)
    }

    @Test
    fun conflictByModificationTime() {
        val location = FakeLocation(original)
        val sidecar = opened(location)
        location.modified += 5
        assertConflictAndUntouched(location, sidecar)
    }

    @Test
    fun conflictBySize() {
        val location = FakeLocation(original)
        val sidecar = opened(location)
        location.content = original + " ".toByteArray()
        assertConflictAndUntouched(location, sidecar)
    }

    @Test
    fun conflictByContentWhenSizeAndTimeAreUnchanged() {
        val location = FakeLocation(original)
        val sidecar = opened(location)
        val tampered = original.copyOf()
        val at = String(tampered).indexOf("owner")
        tampered[at] = 'O'.code.toByte()
        location.content = tampered
        assertConflictAndUntouched(location, sidecar)
    }

    @Test
    fun conflictWhenSidecarWasRemovedOrCannotBeRechecked() {
        val removed = FakeLocation(original)
        val sidecar = opened(removed)
        removed.content = null
        assertConflictAndUntouched(removed, sidecar)

        val unreadable = FakeLocation(original)
        val sidecar2 = opened(unreadable)
        unreadable.failStat = true
        assertConflictAndUntouched(unreadable, sidecar2)
    }

    private fun assertConflictAndUntouched(location: FakeLocation, sidecar: OpenedSidecar) {
        val before = location.content?.copyOf()
        val result = store.save(location, sidecar, staged, edit)
        assertTrue("expected conflict, was $result", result is SaveResult.Conflict)
        assertEquals(0, location.overwriteCalls)
        assertTrue(location.siblings.isEmpty() && privateBackups.files.isEmpty())
        if (before == null) assertNull(location.content) else assertArrayEquals(before, location.content)
    }

    @Test
    fun backupFallsBackToAppPrivateStorage() {
        val location = FakeLocation(original).apply { failSiblings = true }
        val result = store.save(location, opened(location), staged, edit)
        assertTrue(result is SaveResult.Published)
        assertArrayEquals(staged, location.content)
        assertTrue("private backup removed after verified publish", privateBackups.files.isEmpty())
    }

    @Test
    fun failureToBackUpAnywhereBlocksThePublish() {
        val location = FakeLocation(original).apply { failSiblings = true }
        privateBackups.fail = true
        val result = store.save(location, opened(location), staged, edit)
        assertTrue(result is SaveResult.BackupFailed)
        assertEquals(0, location.overwriteCalls)
        assertArrayEquals(original, location.content)
    }

    @Test
    fun providerWriteFailureRestoresOriginalAndKeepsBackup() {
        val location = FakeLocation(original).apply { truncateThenFail = true }
        val result = store.save(location, opened(location), staged, edit) as SaveResult.PublishFailed
        assertTrue(result.restored)
        assertArrayEquals(original, location.content)
        assertArrayEquals(original, location.siblings[result.backup!!.reference])
    }

    @Test
    fun failedRestoreIsReportedAndTheBackupHoldsTheOriginal() {
        val location = FakeLocation(original).apply { truncateThenFail = true; failRestore = true }
        val result = store.save(location, opened(location), staged, edit) as SaveResult.PublishFailed
        assertFalse(result.restored)
        assertArrayEquals(original, location.siblings[result.backup!!.reference])
    }

    @Test
    fun corruptReadBackRestoresAndKeepsTheBackup() {
        val location = FakeLocation(original).apply { corruptWrites = true }
        val result = store.save(location, opened(location), staged, edit) as SaveResult.VerificationFailed
        assertTrue(result.restored)
        assertArrayEquals(original, location.content)
        assertNotNull(location.siblings[result.backup!!.reference])
    }

    @Test
    fun unreadablePublishedFileIsNotReportedAsSuccess() {
        val location = FakeLocation(original)
        val sidecar = opened(location)
        var reads = 0
        location.onRead = {
            // 1st read: conflict recheck; 2nd: read-back; later: restore verification.
            if (++reads == 2) location.failRead = true else location.failRead = false
        }
        val result = store.save(location, sidecar, staged, edit)
        assertTrue("was $result", result is SaveResult.VerificationFailed)
        assertArrayEquals(original, location.content)
    }

    @Test
    fun secondSaveFromThePublishedSnapshotWorks() {
        val location = FakeLocation(original)
        val first = store.save(location, opened(location), staged, edit) as SaveResult.Published
        val params2 = "0000803f0000000000000000000000000000803f00000000000000000000803f"
        val staged2 = TestXmp.build(
            items = TestXmp.items() + TestXmp.Item("exposure", 0, TestXmp.editedParams) +
                TestXmp.Item("exposure", 0, params2),
            currentHash = "0f0e0d0c0b0a09080706050403020100",
        )
        val second = store.save(location, first.sidecar, staged2, TestXmp.editOf(params2))
        assertTrue("was $second", second is SaveResult.Published)
        assertArrayEquals(staged2, location.content)
    }

    // First save of a RAW without sidecar: the baseline is the engine's default, nothing exists on disk yet.
    private fun defaultOpened() = (store.adoptDefault(original) as OpenResult.Opened).sidecar

    @Test
    fun adoptedDefaultsHaveNoFileYet() {
        val d = defaultOpened()
        assertFalse(d.existsOnDisk)
        assertNull(d.stat)
        assertArrayEquals(original, d.bytes)
        assertTrue(store.adoptDefault("junk".toByteArray()) is OpenResult.Malformed)
    }

    @Test
    fun firstSaveCreatesTheSidecarWithoutABackup() {
        val location = FakeLocation(null)
        val result = store.save(location, defaultOpened(), staged, edit) as SaveResult.Published
        assertArrayEquals(staged, location.content)
        assertNull(result.backupKept)
        assertTrue(result.sidecar.existsOnDisk)
        assertTrue(location.siblings.isEmpty() && privateBackups.files.isEmpty())
        assertEquals(0, location.overwriteCalls)
    }

    @Test
    fun firstSaveIsAConflictWhenASidecarAppearedMeanwhile() {
        val location = FakeLocation(original)
        val result = store.save(location, defaultOpened(), staged, edit)
        assertTrue("was $result", result is SaveResult.Conflict)
        assertEquals(0, location.createCalls)
        assertArrayEquals(original, location.content)
    }

    @Test
    fun firstSaveStillValidatesTheCandidate() {
        val location = FakeLocation(null)
        val lossy = TestXmp.withEdit(base = TestXmp.items().take(1))
        assertTrue(store.save(location, defaultOpened(), lossy, edit) is SaveResult.Rejected)
        assertEquals(0, location.createCalls)
        assertNull(location.content)
    }

    @Test
    fun aFailedCreateLeavesNoHalfWrittenFile() {
        val location = FakeLocation(null).apply { failCreate = true }
        val result = store.save(location, defaultOpened(), staged, edit) as SaveResult.PublishFailed
        assertTrue(result.restored)
        assertNull(result.backup)
        assertNull(location.content)
    }

    @Test
    fun aFailedCreateThatCannotBeCleanedUpIsReported() {
        val location = FakeLocation(null).apply { failCreate = true; failDelete = true }
        val result = store.save(location, defaultOpened(), staged, edit) as SaveResult.PublishFailed
        assertFalse(result.restored)
    }

    @Test
    fun aCorruptFirstSidecarIsRemoved() {
        val location = FakeLocation(null).apply { corruptCreate = true }
        val result = store.save(location, defaultOpened(), staged, edit) as SaveResult.VerificationFailed
        assertTrue(result.restored)
        assertNull(result.backup)
        assertNull(location.content)
    }
}
