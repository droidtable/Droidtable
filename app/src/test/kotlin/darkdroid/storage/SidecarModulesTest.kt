// SPDX-License-Identifier: GPL-3.0-or-later
package darkdroid.storage

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SidecarModulesTest {
    private fun instance(xmp: ByteArray, op: String = "exposure", priority: Int = 0) =
        SidecarModules.activeInstance(xmp, op, priority)

    @Test
    fun theLastItemOfAnInstanceWins() {
        val xmp = TestXmp.build(items = listOf(TestXmp.exposureItem(0f), TestXmp.exposureItem(1f)))
        val found = instance(xmp)!!
        assertEquals(7, found.modversion)
        assertEquals(1f, ModuleLayouts.read(ModuleLayouts.EXPOSURE, found.params), 0f)
    }

    @Test
    fun itemsBeyondHistoryEndAreIgnored() {
        val xmp = TestXmp.build(items = listOf(TestXmp.exposureItem(0f), TestXmp.exposureItem(1f)), historyEnd = 1)
        assertEquals(0f, ModuleLayouts.read(ModuleLayouts.EXPOSURE, instance(xmp)!!.params), 0f)
    }

    @Test
    fun instancesAreSeparatedByPriority() {
        val xmp = TestXmp.build(items = listOf(TestXmp.exposureItem(0f), TestXmp.exposureItem(2f, priority = 1)))
        assertEquals(2f, ModuleLayouts.read(ModuleLayouts.EXPOSURE, instance(xmp, priority = 1)!!.params), 0f)
        assertNull(instance(xmp, priority = 2))
    }

    @Test
    fun disabledOrMissingInstancesAreNotActive() {
        val xmp = TestXmp.build(items = listOf(TestXmp.exposureItem(0f), TestXmp.exposureItem(0f, enabled = false)))
        assertNull(instance(xmp))
        assertNull(instance(xmp, op = "bilat"))
    }

    @Test
    fun decodesCompressedParams() {
        val raw = TestXmp.hex(TestXmp.floatBlob(28, 8, 1.5f))
        val xmp = TestXmp.build(items = listOf(TestXmp.Item("exposure", 0, TestXmp.gz(raw), modversion = 7)))
        assertArrayEquals(raw, instance(xmp)!!.params)
    }

    @Test(expected = XmpFormatException::class)
    fun malformedSidecarsAreReported() {
        instance("nope".toByteArray())
    }

    @Test
    fun layoutsAreOnlySupportedAtTheVerifiedVersionAndSize() {
        val good = ModuleInstance("exposure", 0, 7, ByteArray(28))
        assertTrue(ModuleLayouts.supports(ModuleLayouts.EXPOSURE, good))
        assertFalse(ModuleLayouts.supports(ModuleLayouts.EXPOSURE, ModuleInstance("exposure", 0, 6, ByteArray(28))))
        assertFalse(ModuleLayouts.supports(ModuleLayouts.EXPOSURE, ModuleInstance("exposure", 0, 7, ByteArray(24))))
        assertFalse(ModuleLayouts.supports(ModuleLayouts.EXPOSURE, ModuleInstance("bilat", 0, 7, ByteArray(28))))
        assertTrue(ModuleLayouts.supports(ModuleLayouts.LOCAL_CONTRAST_DETAIL, ModuleInstance("bilat", 0, 3, ByteArray(20))))
    }

    @Test
    fun writesLittleEndianFloatsWithoutTouchingOtherBytes() {
        val original = ByteArray(28) { 9 }
        val changed = ModuleLayouts.write(ModuleLayouts.EXPOSURE, original, 0.5f)
        // 0.5f is 0x3f000000, stored little-endian at offset 8.
        assertArrayEquals(byteArrayOf(0, 0, 0, 0x3f), changed.copyOfRange(8, 12))
        assertArrayEquals(original.copyOfRange(0, 8), changed.copyOfRange(0, 8))
        assertArrayEquals(original.copyOfRange(12, 28), changed.copyOfRange(12, 28))
        assertEquals(0.5f, ModuleLayouts.read(ModuleLayouts.EXPOSURE, changed), 0f)
        assertEquals(9.toByte(), original[8])
    }

    @Test(expected = IllegalArgumentException::class)
    fun writeRejectsAWrongSize() {
        ModuleLayouts.write(ModuleLayouts.EXPOSURE, ByteArray(20), 1f)
    }
}