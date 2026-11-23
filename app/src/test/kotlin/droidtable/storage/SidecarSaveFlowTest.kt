// SPDX-License-Identifier: GPL-3.0-or-later
package droidtable.storage

import droidtable.engine.EngineOutcome
import droidtable.storage.TestXmp.HASH_B
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SidecarSaveFlowTest {
    private val baseline = listOf(TestXmp.exposureItem(0f), TestXmp.localContrastItem(0.5f))
    private val original = TestXmp.build(items = baseline)
    private val privateBackups = FakePrivateBackups()
    private val store = SidecarStore(privateBackups, clock = { 0L })
    private var stagerCalls = 0
    /** The history a published candidate would contain; grows with every staged edit. */
    private var history = baseline
    private var stagerBehavior: (OpenedSidecar, List<SidecarEdit>) -> StageResult = { _, edits -> StageResult.Staged(stagedFor(edits.single())) }
    private val flow = SidecarSaveFlow(store) { opened, edit -> stagerCalls++; stagerBehavior(opened, edit) }

    private fun stagedFor(edit: SidecarEdit): ByteArray {
        val item = TestXmp.Item(edit.operation, edit.priority, edit.params.joinToString("") { "%02x".format(it) }, modversion = 7)
        history = history + item
        return TestXmp.build(items = history, currentHash = HASH_B)
    }

    private fun session(location: FakeLocation): EditSession =
        EditSession((store.open(location) as OpenResult.Opened).sidecar)

    @Test
    fun noEditSavesNothingAndDoesNotAskTheEngine() {
        val location = FakeLocation(original)
        val report = flow.save(location, session(location))
        assertEquals(SaveKind.NO_CHANGES, report.kind)
        assertEquals("No changes to save", report.message)
        assertEquals(0, stagerCalls)
        assertEquals(0, location.overwriteCalls)
    }

    @Test
    fun publishesAndRebasesTheSession() {
        val location = FakeLocation(original)
        val s = session(location)
        s.adjustExposure(0.5f)
        val report = flow.save(location, s)
        assertEquals(report.message, SaveKind.PUBLISHED, report.kind)
        assertTrue(report.published)
        assertNull(s.edit)
        assertArrayEquals(location.content, s.opened.bytes)
        assertEquals(0.5f, s.exposure()!!, 0f)
        assertTrue(location.siblings.isEmpty())
    }

    @Test
    fun theEngineReceivesTheOpenedSnapshotAndTheEdit() {
        val location = FakeLocation(original)
        val s = session(location)
        s.adjustExposure(0.5f)
        var seen: Pair<OpenedSidecar, List<SidecarEdit>>? = null
        stagerBehavior = { o, e -> seen = o to e; StageResult.Staged(stagedFor(e.single())) }
        flow.save(location, s)
        assertArrayEquals(original, seen!!.first.bytes)
        assertEquals("exposure", seen!!.second.single().operation)
    }

    @Test
    fun anEngineNoChangesAnswerWritesNothing() {
        val location = FakeLocation(original)
        val s = session(location)
        s.adjustExposure(0.5f)
        stagerBehavior = { _, _ -> StageResult.NoChanges }
        assertEquals(SaveKind.NO_CHANGES, flow.save(location, s).kind)
        assertEquals(0, location.overwriteCalls)
    }

    @Test
    fun anEngineFailureLeavesTheSidecarAndTheEditUntouched() {
        val location = FakeLocation(original)
        val s = session(location)
        s.adjustExposure(0.5f)
        stagerBehavior = { _, _ -> StageResult.Failed(EngineOutcome.WORKER_DIED, "killed") }
        val report = flow.save(location, s)
        assertEquals(SaveKind.FAILED_UNTOUCHED, report.kind)
        assertTrue(report.message.contains("worker-died") && report.message.contains("not changed"))
        assertEquals(0, location.overwriteCalls)
        assertEquals(0.5f, s.exposure()!!, 0f) // the edit survives for a retry
        assertFalse(s.edit == null)
    }

    @Test
    fun aCandidateThatChangesMoreThanTheEditIsNotSaved() {
        val location = FakeLocation(original)
        val s = session(location)
        s.adjustExposure(0.5f)
        stagerBehavior = { _, _ -> StageResult.Staged(TestXmp.build(items = baseline + TestXmp.Item("exposure", 0, "00"), currentHash = HASH_B, rights = listOf("other"))) }
        val report = flow.save(location, s)
        assertEquals(SaveKind.FAILED_UNTOUCHED, report.kind)
        assertEquals(0, location.overwriteCalls)
    }

    @Test
    fun aChangedSidecarIsAConflictAndTheSessionIsKept() {
        val location = FakeLocation(original)
        val s = session(location)
        s.adjustExposure(0.5f)
        location.modified += 1
        val report = flow.save(location, s)
        assertEquals(SaveKind.CONFLICT, report.kind)
        assertEquals(0, location.overwriteCalls)
        assertFalse(s.edit == null)
    }

    @Test
    fun noBackupMeansNoWrite() {
        val location = FakeLocation(original).apply { failSiblings = true }
        privateBackups.fail = true
        val s = session(location)
        s.adjustExposure(0.5f)
        assertEquals(SaveKind.FAILED_UNTOUCHED, flow.save(location, s).kind)
        assertEquals(0, location.overwriteCalls)
    }

    @Test
    fun aFailedWriteTellsWhereTheBackupIsAndWhetherTheOriginalCameBack() {
        val restored = FakeLocation(original).apply { truncateThenFail = true }
        val s1 = session(restored)
        s1.adjustExposure(0.5f)
        val r1 = flow.save(restored, s1)
        assertEquals(SaveKind.FAILED_AFTER_WRITE, r1.kind)
        assertEquals(true, r1.restored)
        assertTrue(r1.message.contains(r1.backup!!.reference))
        assertFalse(s1.edit == null)

        history = baseline
        val lost = FakeLocation(original).apply { truncateThenFail = true; failRestore = true }
        val s2 = session(lost)
        s2.adjustExposure(0.5f)
        val r2 = flow.save(lost, s2)
        assertEquals(false, r2.restored)
        assertTrue(r2.message.contains("NOT"))
    }

    @Test
    fun aCorruptWriteIsReportedAsFailedVerification() {
        val location = FakeLocation(original).apply { corruptWrites = true }
        val s = session(location)
        s.adjustExposure(0.5f)
        val report = flow.save(location, s)
        assertEquals(SaveKind.FAILED_AFTER_WRITE, report.kind)
        assertTrue(report.message.contains("did not verify"))
        assertArrayEquals(original, location.content)
    }

    @Test
    fun consecutiveSavesBuildOnEachOther() {
        val location = FakeLocation(original)
        val s = session(location)
        s.adjustExposure(0.5f)
        assertTrue(flow.save(location, s).published)
        s.adjustExposure(0.5f)
        assertTrue(flow.save(location, s).published)
        assertEquals(1f, s.exposure()!!, 0f)
    }

    @Test
    fun aRawWithoutSidecarGetsItsFirstSidecarAndTheSessionContinuesFromIt() {
        val location = FakeLocation(null)
        val s = EditSession((store.adoptDefault(original) as OpenResult.Opened).sidecar)
        s.adjustExposure(0.5f)
        val report = flow.save(location, s)
        assertEquals(report.message, SaveKind.PUBLISHED, report.kind)
        assertArrayEquals(location.content, s.opened.bytes)
        assertTrue(s.opened.existsOnDisk)
        s.adjustExposure(0.5f)
        assertTrue(flow.save(location, s).published)
        assertEquals(1f, s.exposure()!!, 0f)
    }

    @Test
    fun firstSaveFailuresAreExplainedWithoutBackupTalk() {
        val failing = FakeLocation(null).apply { failCreate = true }
        val s = EditSession((store.adoptDefault(original) as OpenResult.Opened).sidecar)
        s.adjustExposure(0.5f)
        val removed = flow.save(failing, s)
        assertEquals(SaveKind.FAILED_AFTER_WRITE, removed.kind)
        assertTrue(removed.message.contains("incomplete file was removed"))
        assertNull(removed.backup)

        history = baseline
        val stuck = FakeLocation(null).apply { failCreate = true; failDelete = true }
        val s2 = EditSession((store.adoptDefault(original) as OpenResult.Opened).sidecar)
        s2.adjustExposure(0.5f)
        assertTrue(flow.save(stuck, s2).message.contains("NOT be removed"))
    }

    @Test
    fun aRewoundHistoryStepIsPublishedEvenWithoutPendingEdits() {
        val location = FakeLocation(original)
        val s = session(location)
        assertTrue(s.selectSavedStep(1))
        assertTrue(s.rewound)
        assertTrue(s.edits.isEmpty())
        assertEquals(1, SidecarModules.history(s.baseline.bytes).end)
        assertEquals(2, SidecarModules.history(s.opened.bytes).end) // not removed until published
        // the engine rewrites the truncated baseline with a fresh current-hash
        stagerBehavior = { o, edits ->
            assertTrue(edits.isEmpty())
            assertEquals(1, SidecarModules.history(o.bytes).end)
            StageResult.Staged(TestXmp.build(items = baseline.take(1), currentHash = HASH_B))
        }
        val report = flow.save(location, s)
        assertEquals(report.message, SaveKind.PUBLISHED, report.kind)
        assertEquals(1, SidecarModules.history(location.content!!).end)
        assertEquals(listOf("exposure"), SidecarModules.history(location.content!!).items.map { it.operation })
        // the session continues from the published truncated sidecar
        assertFalse(s.rewound)
        assertEquals(1, SidecarModules.history(s.opened.bytes).end)
        assertEquals(0f, s.exposure()!!, 0f)
        // saving again without changes writes nothing
        stagerCalls = 0
        assertEquals(SaveKind.NO_CHANGES, flow.save(location, s).kind)
        assertEquals(0, stagerCalls)
    }

    @Test
    fun aPendingCompressionIsPublishedEvenWithoutPendingEdits() {
        // an opened sidecar with a duplicate exposure item: there is something to compress
        val dup = baseline + TestXmp.Item("exposure", 0, TestXmp.floatBlob(28, 8, 0.25f), modversion = 7)
        val originalDup = TestXmp.build(items = dup)
        val location = FakeLocation(originalDup)
        val s = EditSession((store.open(location) as OpenResult.Opened).sidecar)
        assertTrue(s.compress())
        assertTrue(s.isCompressed)
        assertTrue(s.edits.isEmpty())
        assertEquals(3, SidecarModules.history(s.opened.bytes).end) // not removed until published
        assertEquals(2, SidecarModules.history(s.baseline.bytes).end)
        val compressed = SidecarModules.compressHistory(originalDup)!!
        stagerBehavior = { o, edits ->
            assertTrue(edits.isEmpty())
            assertArrayEquals(compressed, o.bytes) // the engine stages the compressed baseline
            // the engine rewrites it with a fresh current-hash
            StageResult.Staged(String(compressed).replace(TestXmp.HASH_A, HASH_B).toByteArray())
        }
        val report = flow.save(location, s)
        assertEquals(report.message, SaveKind.PUBLISHED, report.kind)
        assertEquals(2, SidecarModules.history(location.content!!).end)
        assertEquals(listOf("bilat", "exposure"), SidecarModules.history(location.content!!).items.map { it.operation })
        // the session continues from the published compressed sidecar; the last exposure item won
        assertFalse(s.isCompressed)
        assertEquals(2, SidecarModules.history(s.opened.bytes).end)
        assertEquals(0.25f, s.exposure()!!, 0f)
        // saving again without changes writes nothing
        stagerCalls = 0
        assertEquals(SaveKind.NO_CHANGES, flow.save(location, s).kind)
        assertEquals(0, stagerCalls)
    }

    @Test
    fun severalModulesAreSavedInOneVerifiedPublish() {
        val location = FakeLocation(original)
        val s = session(location)
        s.adjustExposure(0.5f)
        s.adjustLocalContrastDetail(0.2f)
        var seen: List<SidecarEdit> = emptyList()
        stagerBehavior = { _, edits ->
            seen = edits
            var items = baseline
            for (e in edits) items = items + TestXmp.Item(e.operation, e.priority, e.params.joinToString("") { "%02x".format(it) }, modversion = if (e.operation == "exposure") 7 else 3)
            StageResult.Staged(TestXmp.build(items = items, currentHash = HASH_B))
        }
        val report = flow.save(location, s)
        assertEquals(report.message, SaveKind.PUBLISHED, report.kind)
        assertEquals(listOf("exposure", "bilat"), seen.map { it.operation })
        assertNull(s.edit)
        assertTrue(s.edits.isEmpty())
    }
}
