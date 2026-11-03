// SPDX-License-Identifier: GPL-3.0-or-later
package darkdroid.storage

import darkdroid.engine.EngineOutcome
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SessionOpenerTest {
    private val baseline = TestXmp.build(items = listOf(TestXmp.exposureItem(0f)))
    private val store = SidecarStore(FakePrivateBackups(), clock = { 0L })
    private var defaultCalls = 0
    private var reply = EngineReply(EngineOutcome.SUCCESS, "", baseline)
    private val opener = SessionOpener(store) { defaultCalls++; reply }

    private fun ready(r: SessionOpenResult) = r as SessionOpenResult.Ready

    @Test
    fun anExistingSidecarIsUsedAndTheEngineIsNotAsked() {
        val existing = TestXmp.build(items = listOf(TestXmp.exposureItem(1f)))
        val r = ready(opener.open(FakeLocation(existing)))
        assertFalse(r.createsSidecar)
        assertEquals(1f, r.session.exposure()!!, 0f)
        assertTrue(r.session.opened.existsOnDisk)
        assertEquals(0, defaultCalls)
    }

    @Test
    fun aMissingSidecarOpensFromTheEnginesDefaultWithoutWritingAnything() {
        val location = FakeLocation(null)
        val r = ready(opener.open(location))
        assertTrue(r.createsSidecar)
        assertFalse(r.session.opened.existsOnDisk)
        assertArrayEquals(baseline, r.session.opened.bytes)
        assertEquals(0f, r.session.exposure()!!, 0f)
        assertEquals(1, defaultCalls)
        assertEquals(0, location.createCalls + location.overwriteCalls)
    }

    @Test
    fun engineFailuresAreReported() {
        for (bad in listOf(
            EngineReply(EngineOutcome.NATIVE_ERROR, "decoder failed", null),
            EngineReply(EngineOutcome.SUCCESS, "", null),
            EngineReply(EngineOutcome.SUCCESS, "", ByteArray(0)),
            EngineReply(EngineOutcome.SUCCESS, "", "junk".toByteArray()),
        )) {
            reply = bad
            val r = opener.open(FakeLocation(null)) as SessionOpenResult.Failed
            assertTrue(r.message, r.message.isNotEmpty())
        }
    }

    @Test
    fun anExceptionFromTheEngineIsReported() {
        val throwing = SessionOpener(store) { throw java.io.IOException("binder gone") }
        assertTrue((throwing.open(FakeLocation(null)) as SessionOpenResult.Failed).message.contains("binder gone"))
    }

    @Test
    fun theImageKindReachesBothSessionsSoAJpegCanAddItsBaseModules() {
        val existing = TestXmp.build(items = listOf(TestXmp.localContrastItem(0.25f)))
        assertTrue(ready(opener.open(FakeLocation(existing))).session.raw)
        val jpeg = SessionOpener(store, raw = false) { reply }
        val fromSidecar = ready(jpeg.open(FakeLocation(existing))).session
        assertFalse(fromSidecar.raw)
        assertTrue(fromSidecar.canEdit(ModuleLayouts.WB_RED))
        reply = EngineReply(EngineOutcome.SUCCESS, "", existing)
        val fromDefault = ready(jpeg.open(FakeLocation(null))).session
        assertFalse(fromDefault.raw)
        assertTrue(fromDefault.canEdit(ModuleLayouts.EXPOSURE))
    }

    @Test
    fun malformedAndUnreadableSidecarsFailWithoutAskingTheEngine() {
        assertTrue(opener.open(FakeLocation("junk".toByteArray())) is SessionOpenResult.Failed)
        assertTrue(opener.open(FakeLocation(baseline).apply { failRead = true }) is SessionOpenResult.Failed)
        assertEquals(0, defaultCalls)
    }
}