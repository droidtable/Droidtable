// SPDX-License-Identifier: GPL-3.0-or-later
package droidtable.storage

import java.nio.ByteBuffer
import java.nio.ByteOrder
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
        assertNull(ModuleLayouts.defaultParams("exposure"))
    }

    @Test
    fun nonRawDefaultsAreTheBytesDesktopDarktableUsesForAJpeg() {
        // Dumped from darktable 5.6.2's default_params for a JPEG, identical in both workflows.
        assertEquals(
            "00000000000000000000000000004842000080c00000000001000000",
            XmpCanonical.hex(ModuleLayouts.defaultParams("exposure", raw = false)!!),
        )
        assertEquals(
            "0000803f0000803f0000803f0000803f00000000",
            XmpCanonical.hex(ModuleLayouts.defaultParams("temperature", raw = false)!!),
        )
        assertEquals(
            "0000803f" + "00".repeat(16) + "0000803f" + "00".repeat(16) + "0000803f" + "00".repeat(76) +
                "02000000020000000400000001000000fa7eaa3efa7eaa3e00589c450000803f0100000002000000",
            XmpCanonical.hex(ModuleLayouts.defaultParams("channelmixerrgb", raw = false)!!),
        )
        listOf("exposure", "temperature", "channelmixerrgb", "bilat", "sharpen", "colorbalancergb", "vignette", "toneequal", "sigmoid", "primaries", "nlmeans", "hazeremoval", "hotpixels", "cacorrect", "cacorrectrgb", "grain", "censorize", "blurs", "enlargecanvas", "borders", "retouch", "colorharmonizer", "bloom").forEach {
            assertTrue(it, ModuleLayouts.canAddAbsent(it))
        }
        assertFalse(ModuleLayouts.canAddAbsent("flip"))
        assertNull(ModuleLayouts.defaultParams("flip", raw = false))
        assertArrayEquals(ModuleLayouts.defaultParams("bilat"), ModuleLayouts.defaultParams("bilat", raw = false))
    }

    @Test
    fun cropDefaultsAndIntegerRatioFields() {
        // darktable 5.6.2 crop v3 default_params for a RAW and a JPEG (dumped): the uncropped box, ratio -1/-1.
        val crop = ModuleLayouts.defaultParams("crop")!!
        assertEquals("00000000" + "00000000" + "0000803f" + "0000803f" + "ffffffff" + "ffffffff", XmpCanonical.hex(crop))
        assertArrayEquals(crop, ModuleLayouts.defaultParams("crop", raw = false))
        assertTrue(ModuleLayouts.canAddAbsent("crop"))
        assertEquals(-1f, ModuleLayouts.read(ModuleLayouts.CROP_RATIO_D, crop), 0f)
        assertEquals(1f, ModuleLayouts.read(ModuleLayouts.CROP_BOTTOM, crop), 0f)
        val written = ModuleLayouts.write(ModuleLayouts.CROP_RATIO_N, ModuleLayouts.write(ModuleLayouts.CROP_RATIO_D, crop, -3.4f), 2f)
        val buffer = ByteBuffer.wrap(written).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(2, buffer.getInt(16))
        assertEquals(-3, buffer.getInt(20))
        assertEquals(0.25f, ModuleLayouts.read(ModuleLayouts.CROP_TOP, ModuleLayouts.write(ModuleLayouts.CROP_TOP, written, 0.25f)), 0f)
    }

    @Test
    fun defaultBlendFollowsTheModuleBlendColorspace() {
        fun colorspace(hex: String) = ByteBuffer.wrap(XmpCanonical.decodeBlob(hex)).order(ByteOrder.LITTLE_ENDIAN).getInt(4)
        assertEquals(0, colorspace(ModuleLayouts.defaultBlendHex("temperature")))
        assertEquals(0, colorspace(ModuleLayouts.defaultBlendHex("temperature", sceneReferred = false)))
        assertEquals(0, colorspace(ModuleLayouts.defaultBlendHex("crop")))
        // no blending support: blend colorspace none (0) in both workflows
        assertEquals(0, colorspace(ModuleLayouts.defaultBlendHex("cacorrect")))
        assertEquals(0, colorspace(ModuleLayouts.defaultBlendHex("cacorrect", sceneReferred = false)))
        assertEquals(0, colorspace(ModuleLayouts.defaultBlendHex("enlargecanvas")))
        assertEquals(0, colorspace(ModuleLayouts.defaultBlendHex("enlargecanvas", sceneReferred = false)))
        listOf("exposure", "channelmixerrgb", "colorbalancergb", "vignette", "toneequal", "sigmoid", "primaries", "hazeremoval", "cacorrectrgb", "censorize", "blurs", "colorharmonizer").forEach {
            assertEquals(4, colorspace(ModuleLayouts.defaultBlendHex(it)))
            assertEquals(3, colorspace(ModuleLayouts.defaultBlendHex(it, sceneReferred = false)))
        }
        // Lab modules (bilat, grain, bloom) blend in Lab (2) in both workflows
        assertEquals(2, colorspace(ModuleLayouts.defaultBlendHex("bilat")))
        assertEquals(2, colorspace(ModuleLayouts.defaultBlendHex("grain")))
        assertEquals(2, colorspace(ModuleLayouts.defaultBlendHex("grain", sceneReferred = false)))
        assertEquals(2, colorspace(ModuleLayouts.defaultBlendHex("bloom")))
        assertEquals(2, colorspace(ModuleLayouts.defaultBlendHex("bloom", sceneReferred = false)))
        // raw modules (highlights, hotpixels) blend in the raw colorspace (1) in both workflows
        assertEquals(1, colorspace(ModuleLayouts.defaultBlendHex("highlights")))
        assertEquals(1, colorspace(ModuleLayouts.defaultBlendHex("highlights", sceneReferred = false)))
        assertEquals(1, colorspace(ModuleLayouts.defaultBlendHex("hotpixels")))
        assertEquals(1, colorspace(ModuleLayouts.defaultBlendHex("hotpixels", sceneReferred = false)))
        assertEquals(ModuleLayouts.DEFAULT_BLEND_HEX.length, ModuleLayouts.defaultBlendHex("temperature").length)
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

    @Test
    fun lensLayoutMatchesTheV10StructAndThe8136Fixture() {
        // docs/IMG_8136.CR2.xmp's lens item, decoded: darktable 5.6.2 lens.cc dt_iop_lens_params_t, 356 bytes
        val inst = instance(TestXmp.build(items = listOf(TestXmp.lensItem())), op = "lens")!!
        assertEquals(10, inst.modversion)
        assertEquals(356, inst.params.size)
        assertTrue(ModuleLayouts.supports(ModuleLayouts.LENS_METHOD, inst))
        assertFalse(ModuleLayouts.supports(ModuleLayouts.LENS_METHOD, ModuleInstance("lens", 0, 9, ByteArray(356))))
        assertEquals(1f, ModuleLayouts.read(ModuleLayouts.LENS_METHOD, inst.params), 0f)
        assertEquals(7f, ModuleLayouts.read(ModuleLayouts.LENS_MODFLAGS, inst.params), 0f)
        assertEquals(0f, ModuleLayouts.read(ModuleLayouts.LENS_INVERSE, inst.params), 0f)
        assertEquals(1f, ModuleLayouts.read(ModuleLayouts.LENS_SCALE, inst.params), 0f)
        assertEquals(24f, ModuleLayouts.read(ModuleLayouts.LENS_FOCAL, inst.params), 0f)
        assertEquals(8f, ModuleLayouts.read(ModuleLayouts.LENS_APERTURE, inst.params), 0f)
        assertEquals(2.625f, ModuleLayouts.read(ModuleLayouts.LENS_DISTANCE, inst.params), 0f)
        assertEquals(1f, ModuleLayouts.read(ModuleLayouts.LENS_TARGET_GEOM, inst.params), 0f)
        assertEquals(0f, ModuleLayouts.read(ModuleLayouts.LENS_TCA_OVERRIDE, inst.params), 0f)
        assertEquals(1f, ModuleLayouts.read(ModuleLayouts.LENS_TCA_R, inst.params), 0f)
        assertEquals(1f, ModuleLayouts.read(ModuleLayouts.LENS_TCA_B, inst.params), 0f)
        assertEquals(1f, ModuleLayouts.read(ModuleLayouts.LENS_COR_DIST, inst.params), 0f)
        assertEquals(1f, ModuleLayouts.read(ModuleLayouts.LENS_SCALE_MD, inst.params), 0f)
        assertEquals(0f, ModuleLayouts.read(ModuleLayouts.LENS_HAS_BEEN_SET, inst.params), 0f)
        assertEquals(0f, ModuleLayouts.read(ModuleLayouts.LENS_V_STRENGTH, inst.params), 0f)
        assertEquals(0.5f, ModuleLayouts.read(ModuleLayouts.LENS_V_RADIUS, inst.params), 0f)
        assertEquals("Canon EOS M5", ModuleLayouts.readString(ModuleLayouts.LENS_CAMERA, inst.params))
        assertEquals("Canon EF-M 15-45mm f/3.5-6.3 IS STM", ModuleLayouts.readString(ModuleLayouts.LENS_LENS, inst.params))
        // writes touch only their own bytes, strings included
        val w = ModuleLayouts.write(ModuleLayouts.LENS_SCALE, inst.params, 1.5f)
        assertEquals(1.5f, ModuleLayouts.read(ModuleLayouts.LENS_SCALE, w), 0f)
        assertEquals("Canon EOS M5", ModuleLayouts.readString(ModuleLayouts.LENS_CAMERA, w))
        assertArrayEquals(inst.params.copyOfRange(0, 12), w.copyOfRange(0, 12))
        val ws = ModuleLayouts.writeString(ModuleLayouts.LENS_CAMERA, inst.params, "X")
        assertEquals("X", ModuleLayouts.readString(ModuleLayouts.LENS_CAMERA, ws))
        assertEquals(0.toByte(), ws[37]) // zero-terminated
        assertEquals(0.toByte(), ws[36 + 127]) // zero-padded to the full 128 bytes
        assertEquals("Canon EF-M 15-45mm f/3.5-6.3 IS STM", ModuleLayouts.readString(ModuleLayouts.LENS_LENS, ws))
        // the corrections enum coerces to the nearest of its bitmask values
        assertEquals(6, ModuleLayouts.LENS_MODFLAGS.coerceChoice(6.4f))
        assertEquals(7, ModuleLayouts.LENS_MODFLAGS.coerceChoice(6.6f))
        assertEquals(5, ModuleLayouts.LENS_MODFLAGS.coerceChoice(4.6f))
    }

    @Test(expected = IllegalArgumentException::class)
    fun numericReadRejectsStringFields() {
        ModuleLayouts.read(ModuleLayouts.LENS_CAMERA, ByteArray(356))
    }

    @Test
    fun lensDefaultsAndBlendFollowDesktop() {
        // on a RAW the defaults are camera-dependent: only an existing instance is edited
        assertNull(ModuleLayouts.defaultParams("lens"))
        // on a JPEG: the neutral Lensfun-method defaults, has_been_set on so desktop keeps the app's params
        val jpeg = ModuleLayouts.defaultParams("lens", raw = false)!!
        assertEquals(356, jpeg.size)
        assertEquals(1f, ModuleLayouts.read(ModuleLayouts.LENS_METHOD, jpeg), 0f)
        assertEquals(7f, ModuleLayouts.read(ModuleLayouts.LENS_MODFLAGS, jpeg), 0f)
        assertEquals(0f, ModuleLayouts.read(ModuleLayouts.LENS_INVERSE, jpeg), 0f)
        assertEquals(1f, ModuleLayouts.read(ModuleLayouts.LENS_SCALE, jpeg), 0f)
        assertEquals(1000f, ModuleLayouts.read(ModuleLayouts.LENS_DISTANCE, jpeg), 0f)
        assertEquals(1f, ModuleLayouts.read(ModuleLayouts.LENS_TARGET_GEOM, jpeg), 0f)
        assertEquals(1f, ModuleLayouts.read(ModuleLayouts.LENS_TCA_R, jpeg), 0f)
        assertEquals(1f, ModuleLayouts.read(ModuleLayouts.LENS_COR_DIST, jpeg), 0f)
        assertEquals(1f, ModuleLayouts.read(ModuleLayouts.LENS_SCALE_MD, jpeg), 0f)
        assertEquals(1f, ModuleLayouts.read(ModuleLayouts.LENS_HAS_BEEN_SET, jpeg), 0f)
        assertEquals(0f, ModuleLayouts.read(ModuleLayouts.LENS_V_STRENGTH, jpeg), 0f)
        assertEquals(0.5f, ModuleLayouts.read(ModuleLayouts.LENS_V_RADIUS, jpeg), 0f)
        assertEquals("", ModuleLayouts.readString(ModuleLayouts.LENS_CAMERA, jpeg))
        assertEquals("", ModuleLayouts.readString(ModuleLayouts.LENS_LENS, jpeg))
        assertTrue(ModuleLayouts.canAddAbsent("lens"))
        // lens has no blending support: darktable stores blend colorspace "none" (as IMG_8136.CR2.xmp's lens item does)
        val colorspace = ByteBuffer.wrap(XmpCanonical.decodeBlob(ModuleLayouts.defaultBlendHex("lens")))
            .order(ByteOrder.LITTLE_ENDIAN).getInt(4)
        assertEquals(0, colorspace)
    }

    @Test
    fun documentOverloadsMatchTheBytesOverloads() {
        val xmp = TestXmp.build(items = listOf(
            TestXmp.exposureItem(0f),
            TestXmp.Item("exposure", 1, TestXmp.exposureParams, name = "second"),
        ))
        val doc = XmpCanonical.parse(xmp)
        val bytesHistory = SidecarModules.history(xmp)
        val docHistory = SidecarModules.history(doc)
        assertEquals(bytesHistory.end, docHistory.end)
        assertEquals(bytesHistory.items.size, docHistory.items.size)
        assertArrayEquals(
            (SidecarModules.instanceState(xmp, "exposure", 0) as InstanceState.Active).instance.params,
            (SidecarModules.instanceState(doc, "exposure", 0) as InstanceState.Active).instance.params,
        )
        assertEquals(SidecarModules.labelOf(xmp, "exposure", 1), SidecarModules.labelOf(doc, "exposure", 1))
        assertEquals("second", SidecarModules.labelOf(doc, "exposure", 1))
        assertEquals(SidecarModules.hasOrderSlot(xmp, "exposure", 0), SidecarModules.hasOrderSlot(doc, "exposure", 0))
    }
}