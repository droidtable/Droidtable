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
    fun choiceFieldsAreLittleEndianIntsKeptInsideTheChoices() {
        val defaults = ModuleLayouts.defaultParams("bilat")!!
        val mode = ModuleLayouts.LOCAL_CONTRAST_MODE
        assertEquals(1f, ModuleLayouts.read(mode, defaults), 0f)
        val bilateral = ModuleLayouts.write(mode, defaults, 0f)
        assertArrayEquals(byteArrayOf(0, 0, 0, 0), bilateral.copyOfRange(0, 4))
        assertArrayEquals(defaults.copyOfRange(4, 20), bilateral.copyOfRange(4, 20))
        assertEquals(1f, ModuleLayouts.read(mode, ModuleLayouts.write(mode, defaults, 5f)), 0f)
        assertEquals(0f, ModuleLayouts.read(mode, ModuleLayouts.write(mode, defaults, 0.4f)), 0f)
        // every local contrast field matches the defaults darktable documents
        assertEquals(
            listOf(1f, 0.25f, 0.5f, 0.5f, 0.5f),
            listOf(mode, ModuleLayouts.LOCAL_CONTRAST_DETAIL, ModuleLayouts.LOCAL_CONTRAST_HIGHLIGHTS,
                ModuleLayouts.LOCAL_CONTRAST_SHADOWS, ModuleLayouts.LOCAL_CONTRAST_MIDTONE).map { ModuleLayouts.read(it, defaults) },
        )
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

    @Test
    fun whiteBalanceAndColorCalibrationLayoutsReadAndWrite() {
        val wb = instance(TestXmp.build(items = listOf(TestXmp.whiteBalanceItem(preset = 4))), op = "temperature")!!
        assertTrue(ModuleLayouts.supports(ModuleLayouts.WB_RED, wb))
        assertEquals(2f, ModuleLayouts.read(ModuleLayouts.WB_RED, wb.params), 0f)
        assertEquals(1.5f, ModuleLayouts.read(ModuleLayouts.WB_BLUE, wb.params), 0f)
        assertEquals(4f, ModuleLayouts.read(ModuleLayouts.WB_PRESET, wb.params), 0f)
        val cc = instance(TestXmp.build(items = listOf(TestXmp.colorCalibrationItem())), op = "channelmixerrgb")!!
        assertEquals(160, cc.params.size)
        assertEquals(2f, ModuleLayouts.read(ModuleLayouts.CC_ILLUMINANT, cc.params), 0f)
        assertEquals(1f, ModuleLayouts.read(ModuleLayouts.CC_ADAPTATION, cc.params), 0f)
        assertEquals(6044f, ModuleLayouts.read(ModuleLayouts.CC_TEMPERATURE, cc.params), 0f)
        assertEquals(1f, ModuleLayouts.read(ModuleLayouts.CC_CLIP, cc.params), 0f)
        assertEquals(1f, ModuleLayouts.read(ModuleLayouts.CC_GREEN[1], cc.params), 0f)
        val written = ModuleLayouts.write(ModuleLayouts.CC_ILLUMINANT, cc.params, 9.6f)
        assertEquals(Illuminants.CAMERA.toFloat(), ModuleLayouts.read(ModuleLayouts.CC_ILLUMINANT, written), 0f)
        assertNull(ModuleLayouts.defaultParams("temperature"))
        assertNull(ModuleLayouts.defaultParams("channelmixerrgb"))
    }

    @Test
    fun choicesWithExplicitValuesCoerceToTheClosestValue() {
        assertEquals(-1, ModuleLayouts.WB_PRESET.coerceChoice(-7f))
        assertEquals(2, ModuleLayouts.WB_PRESET.coerceChoice(2.2f))
        assertEquals(7, ModuleLayouts.CC_ILLUMINANT.coerceChoice(8.4f))
        assertEquals(Illuminants.CAMERA, ModuleLayouts.CC_ILLUMINANT.coerceChoice(8.6f))
        assertEquals(Illuminants.CAMERA, ModuleLayouts.CC_ILLUMINANT.choiceValue(8))
        assertEquals(1, ModuleLayouts.LOCAL_CONTRAST_MODE.coerceChoice(5f))
        assertEquals(3, ModuleLayouts.EXPOSURE.coerceChoice(2.6f))
    }

    @Test(expected = IllegalArgumentException::class)
    fun derivedFieldsAreNotStored() {
        ModuleLayouts.read(ModuleLayouts.CC_HUE, ByteArray(160))
    }
}