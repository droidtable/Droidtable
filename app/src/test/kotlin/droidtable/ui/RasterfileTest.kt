// SPDX-License-Identifier: GPL-3.0-or-later
package droidtable.ui

import droidtable.engine.EngineProtocol
import droidtable.storage.BlendColorspace
import droidtable.storage.BlendParams
import droidtable.storage.EditOutcome
import droidtable.storage.EditSession
import droidtable.storage.MaskMode
import droidtable.storage.ModuleLayouts
import droidtable.storage.SidecarValidation
import droidtable.storage.SidecarValidator
import droidtable.storage.TestXmp
import droidtable.storage.XmpCanonical
import droidtable.storage.openedOf
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The external raster masks module (rasterfile v1) and the raster-mask use side (the blend params' raster
 * fields, edited in the mask editor like desktop's blend_gui.c raster box).
 */
class RasterfileTest {
    private fun le(params: ByteArray) = ByteBuffer.wrap(params).order(ByteOrder.LITTLE_ENDIAN)

    private fun blendHex(block: BlendParams.() -> Unit = {}): String {
        val b = BlendParams.parse(XmpCanonical.decodeBlob(ModuleLayouts.DEFAULT_BLEND_HEX))
        b.blendCst = BlendColorspace.RGB_SCENE
        b.apply(block)
        return XmpCanonical.hex(b.toByteArray())
    }

    private fun model(items: List<TestXmp.Item> = listOf(TestXmp.exposureItem(0.5f)), raw: Boolean = true) =
        DarkroomModel(EditSession(openedOf(TestXmp.build(items = items)), raw = raw))

    @Test
    fun layoutAndDefaultsMatchThePinnedV1Struct() {
        // darktable 5.6.2 rasterfile.c dt_iop_rasterfile_params_t: v1, mode int at 0, path[2048] at 4, file[2048] at 2052
        val rf = ModuleLayouts.RASTERFILE
        assertEquals(listOf(ModuleLayouts.RF_MODE), rf) // the card's only slider; path/file are string fields (in ALL)
        assertTrue(rf.all { it.operation == "rasterfile" && it.modversion == 1 && it.size == 4100 })
        assertEquals(listOf(0, 4, 2052), listOf(ModuleLayouts.RF_MODE, ModuleLayouts.RF_PATH, ModuleLayouts.RF_FILE).map { it.offset })
        assertTrue(ModuleLayouts.RF_PATH.string && ModuleLayouts.RF_PATH.stringLength == 2048)
        assertTrue(ModuleLayouts.RF_FILE.string && ModuleLayouts.RF_FILE.stringLength == 2048)
        // string fields stay out of ALL (EditSession.value reads only non-string fields); RF_MODE represents the module there
        assertTrue(ModuleLayouts.RF_MODE in ModuleLayouts.ALL)
        assertFalse(ModuleLayouts.RF_PATH in ModuleLayouts.ALL)
        // the mode combobox lists darktable's enum in declaration order (rasterfile.c dt_iop_rasterfile_mode_t)
        assertEquals(
            listOf(
                "all RGB channels", "only red", "only green", "only blue",
                "red and green", "red and blue", "green and blue",
            ),
            ModuleLayouts.RF_MODE.choices,
        )
        assertEquals(listOf(7, 1, 2, 4, 3, 5, 6), ModuleLayouts.RF_MODE.values)
        assertEquals(7f, ModuleLayouts.RF_MODE.neutral, 0f) // all RGB channels
        val d = ModuleLayouts.defaultParams("rasterfile")!!
        assertEquals(4100, d.size)
        assertEquals(7, le(d).getInt(0))
        assertTrue(d.copyOfRange(4, 4100).all { it == 0.toByte() }) // empty path/file
        assertTrue("rasterfile" in EngineProtocol.EDITABLE_OPERATIONS)
        assertTrue(ModuleLayouts.canAddAbsent("rasterfile"))
        // IOP_FLAGS_WRITE_RASTER only, no blending: default blend colorspace NONE
        val blend = XmpCanonical.decodeBlob(ModuleLayouts.defaultBlendHex("rasterfile"))
        assertEquals(BlendColorspace.NONE, le(blend).getInt(4))
    }

    @Test
    fun theCardEditsModeAndRasterFileAndValidates() {
        val m = model()
        val panel = m.panels().single { it.id == DarkroomModel.RASTERFILE }
        assertEquals("External raster masks", panel.title)
        assertTrue(panel.available)
        assertEquals(EditOutcome.APPLIED, m.set("rfMode", 1f)) // only red
        assertEquals(EditOutcome.APPLIED, m.setRasterFile(DarkroomModel.RASTERFILE, "/data/raster", "mask.pfm"))
        val e = m.session.edits.single { it.operation == "rasterfile" }
        assertEquals(4100, e.params.size)
        assertEquals(1, le(e.params).getInt(0))
        assertEquals("/data/raster", ModuleLayouts.readString(ModuleLayouts.RF_PATH, e.params))
        assertEquals("mask.pfm", ModuleLayouts.readString(ModuleLayouts.RF_FILE, e.params))
        // long paths truncate zero-terminated at the 2048-byte string fields (dt_strlcpy_to_fixed)
        val long = "x".repeat(3000)
        assertEquals(EditOutcome.APPLIED, m.setRasterFile(DarkroomModel.RASTERFILE, long, long))
        val e2 = m.session.edits.single { it.operation == "rasterfile" }
        assertEquals("x".repeat(2047), ModuleLayouts.readString(ModuleLayouts.RF_PATH, e2.params))
        assertEquals("x".repeat(2047), ModuleLayouts.readString(ModuleLayouts.RF_FILE, e2.params))
        // the validator accepts the new-instance save
        var items = listOf(TestXmp.exposureItem(0.5f))
        for (ed in m.session.edits) items = items + TestXmp.newInstanceItem(ed.operation, ed.params, 1)
        val staged = TestXmp.build(items = items, currentHash = TestXmp.HASH_B)
        assertEquals(
            SidecarValidation.Accepted,
            SidecarValidator.validate(TestXmp.build(items = listOf(TestXmp.exposureItem(0.5f))), staged, m.session.edits),
        )
    }

    @Test
    fun maskEditorRasterModeSourceAndPolarityFollowDesktop() {
        val editor = MaskEditor("exposure", 0, BlendParams.parse(XmpCanonical.decodeBlob(ModuleLayouts.DEFAULT_BLEND_HEX)).toByteArray(), emptyList())
        assertFalse(editor.blend.raster)
        // the mode radio "raster mask": mask_mode = ENABLED | RASTER (blend_gui.c _blendop_masks_mode_callback)
        editor.setRaster(true)
        assertEquals(MaskMode.ENABLED or MaskMode.RASTER, editor.blend.maskMode)
        // the combo entry: source op name, instance priority, id BLEND_RASTER_ID (0)
        editor.setRasterSource("rasterfile", 0)
        assertEquals("rasterfile", editor.blend.rasterMaskSource)
        assertEquals(0, editor.blend.rasterMaskInstance)
        assertEquals(MaskEditor.BLEND_RASTER_ID, editor.blend.rasterMaskId)
        editor.setRasterInvert(true)
        assertEquals(1, editor.blend.rasterMaskInvert)
        // "no mask used": empty source, instance 0, id INVALID_MASKID (-1)
        editor.setRasterSource(null)
        assertEquals("", editor.blend.rasterMaskSource)
        assertEquals(0, editor.blend.rasterMaskInstance)
        assertEquals(MaskEditor.INVALID_MASK_ID, editor.blend.rasterMaskId)
        // the source string is a char[20]: longer op names truncate zero-terminated at 19 chars
        editor.setRasterSource("averylongoperationname", 2)
        assertEquals("averylongoperationn", editor.blend.rasterMaskSource) // 19 chars + NUL
        assertEquals(2, editor.blend.rasterMaskInstance)
        // off clears the mode and the source (the mode radio "off")
        editor.setRaster(false)
        assertEquals(MaskMode.DISABLED, editor.blend.maskMode)
        assertEquals("", editor.blend.rasterMaskSource)
        assertEquals(MaskEditor.INVALID_MASK_ID, editor.blend.rasterMaskId)
        // selectedRasterSource resolves the current combo entry
        val sources = listOf(RasterSource("rasterfile", 0, "External raster masks"), RasterSource("highlights", 0, "Highlight reconstruction"))
        editor.setRasterSource("rasterfile", 0)
        assertEquals(sources[0], editor.selectedRasterSource(sources))
        editor.setRasterSource(null)
        assertNull(editor.selectedRasterSource(sources))
    }

    @Test
    fun rasterSourcesListsEarlierAdvertisingInstancesLikeTheDesktopCombo() {
        val items = listOf(
            TestXmp.newInstanceItem("rasterfile", ModuleLayouts.defaultParams("rasterfile")!!, 1),
            TestXmp.Item("highlights", 0, TestXmp.floatBlob(48, 0, 0f), modversion = 4),
            TestXmp.Item(
                "exposure", 0, TestXmp.exposureParams,
                blend = blendHex { maskMode = MaskMode.ENABLED or MaskMode.MASK; maskId = 100 }, modversion = 7,
            ),
        )
        val xmp = TestXmp.build(
            items = items, orderVersion = "0",
            extraDescriptionAttributes = "darktable:iop_order_list=\"rasterfile,0,highlights,0,exposure,0,toneequal,0\"",
        )
        val m = DarkroomModel(EditSession(openedOf(xmp), raw = true))
        // toneequal (last in the pipe) can use all three: rasterfile and highlights advertise always
        // (IOP_FLAGS_WRITE_RASTER), exposure advertises because its mask mode has ENABLED without RASTER
        assertEquals(
            listOf("rasterfile", "highlights", "exposure"),
            m.rasterSources("toneequal", false).map { it.operation },
        )
        // exposure can use only the two earlier WRITE_RASTER modules; the target itself is excluded
        assertEquals(
            listOf("rasterfile", "highlights"),
            m.rasterSources("exposure", false).map { it.operation },
        )
        // rasterfile is first in the pipe: no sources
        assertTrue(m.rasterSources("rasterfile", false).isEmpty())
    }

    @Test
    fun aRasterOnlyMaskEditIsBlendOnlyAndValidatorAccepted() {
        val items = listOf(
            TestXmp.newInstanceItem("rasterfile", ModuleLayouts.defaultParams("rasterfile")!!, 1),
            TestXmp.Item("exposure", 0, TestXmp.exposureParams, blend = blendHex(), modversion = 7),
        )
        val m = model(items)
        val editor = m.openMaskEditor("exposure")!!
        editor.setRaster(true)
        editor.setRasterSource("rasterfile", 0)
        editor.setRasterInvert(true)
        assertEquals(EditOutcome.APPLIED, m.acceptMaskEditor(editor))
        val edit = m.session.edits.single { it.operation == "exposure" }
        // no drawn forms involved: a plain blend edit, no form rows (like desktop's dt_dev_add_history_item)
        assertNull(edit.masks)
        val b = BlendParams.parse(edit.blend!!)
        assertEquals(MaskMode.ENABLED or MaskMode.RASTER, b.maskMode)
        assertEquals("rasterfile", b.rasterMaskSource)
        assertEquals(0, b.rasterMaskInstance)
        assertEquals(0, b.rasterMaskId)
        assertEquals(1, b.rasterMaskInvert)
        // the validator accepts the folded-in-place item carrying the new blend and no mask rows
        val staged = TestXmp.build(
            items = listOf(
                TestXmp.newInstanceItem("rasterfile", ModuleLayouts.defaultParams("rasterfile")!!, 1),
                TestXmp.Item("exposure", 0, TestXmp.exposureParams, blend = XmpCanonical.hex(edit.blend!!), modversion = 7),
            ),
            currentHash = TestXmp.HASH_B,
        )
        assertEquals(SidecarValidation.Accepted, SidecarValidator.validate(TestXmp.build(items = items), staged, m.session.edits))
        assertNotNull(editor)
    }
}
