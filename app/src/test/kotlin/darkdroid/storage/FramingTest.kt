// SPDX-License-Identifier: GPL-3.0-or-later
package darkdroid.storage

import darkdroid.engine.EngineProtocol
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FramingTest {

    @Test
    fun layoutMatchesTheV4Struct() {
        // darktable 5.6.2 borders.c dt_iop_borders_params_t (v4, 120 bytes, op "borders", name "framing"):
        // color[3], aspect, aspect_text[20], aspect_orient, size, pos_h, pos_h_text[20], pos_v, pos_v_text[20],
        // frame_size, frame_offset, frame_color[3], max_border_size, basis — the unused *_text strings and the
        // legacy-only max_border_size get no fields. Display order as in the desktop's gui_init.
        val fields = ModuleLayouts.FRAMING
        assertEquals(15, fields.size)
        assertEquals(
            listOf(116, 40, 12, 12, 36, 44, 68, 0, 4, 8, 92, 96, 100, 104, 108),
            fields.map { it.offset },
        )
        assertEquals(120, fields.first().size)
        assertEquals(4, fields.first().modversion)
        assertEquals(
            listOf(
                "frBasis", "frSize", "frAspect", "frAspectCustom", "frOrient", "frPosH", "frPosV",
                "frColorR", "frColorG", "frColorB", "frFrameSize", "frFrameOffset", "frFrameColorR", "frFrameColorG",
                "frFrameColorB",
            ),
            fields.map { it.id },
        )
        assertEquals(listOf("auto", "width", "height", "shorter side", "longer side"), ModuleLayouts.FR_BASIS.choices)
        assertEquals(listOf("auto", "portrait", "landscape"), ModuleLayouts.FR_ORIENT.choices)
        // the aspect combobox is float-valued: 0 = image, -1 = constant border, else width/height presets
        assertEquals(20, ModuleLayouts.FR_ASPECT.choices!!.size)
        assertEquals(20, ModuleLayouts.FR_ASPECT.floatChoices!!.size)
        assertEquals(0f, ModuleLayouts.FR_ASPECT.floatChoiceValue(0), 0f)
        assertEquals(-1f, ModuleLayouts.FR_ASPECT.floatChoiceValue(19), 0f)
        assertEquals(16f / 9f, ModuleLayouts.FR_ASPECT.floatChoiceValue(5), 0f)
        // the custom-ratio slider shares the aspect offset and hides for image/constant border
        assertEquals(ModuleLayouts.FR_ASPECT.offset, ModuleLayouts.FR_ASPECT_CUSTOM.offset)
        var aspect = -1f
        val read = { f: ModuleLayouts.Field -> if (f === ModuleLayouts.FR_ASPECT) aspect else 0f }
        assertFalse(ModuleLayouts.FR_ASPECT_CUSTOM.shownWhen!!(read))
        aspect = 1.5f
        assertTrue(ModuleLayouts.FR_ASPECT_CUSTOM.shownWhen!!(read))
        // size, position and frame line show as percent like the desktop's "%" bauhaus format
        assertEquals(100f, ModuleLayouts.FR_SIZE.displayScale, 0f)
        assertEquals(100f, ModuleLayouts.FR_FRAME_SIZE.displayScale, 0f)
        val original = ByteArray(120) { 0x55 }
        fields.forEach { f ->
            val v = when {
                f.floatChoices != null -> f.floatChoiceValue(5)
                f.choices != null -> 2f
                else -> 0.35f
            }
            val changed = ModuleLayouts.write(f, original, v)
            assertEquals(v, ModuleLayouts.read(f, changed), 0f)
            assertTrue(changed.withIndex().all { (i, b) -> b == original[i] || (i >= f.offset && i < f.offset + 4) })
        }
    }

    @Test
    fun aspectPresetsAreWrittenAsFloatsAndMatchedWithin001() {
        val original = ModuleLayouts.defaultParams("borders")!!
        ModuleLayouts.FR_ASPECT.floatChoices!!.forEachIndexed { i, preset ->
            val changed = ModuleLayouts.write(ModuleLayouts.FR_ASPECT, original, preset)
            assertEquals(preset, ModuleLayouts.read(ModuleLayouts.FR_ASPECT, changed), 0f)
            assertEquals(preset, ByteBuffer.wrap(changed).order(ByteOrder.LITTLE_ENDIAN).getFloat(12), 0f)
            assertEquals(i, ModuleLayouts.FR_ASPECT.choices!!.indices.firstOrNull { ModuleLayouts.FR_ASPECT.floatChoiceValue(it) == preset })
        }
        // a custom slider value is stored verbatim; coercing it snaps to the nearest preset (desktop: 0.01)
        val custom = ModuleLayouts.write(ModuleLayouts.FR_ASPECT_CUSTOM, original, 1.3f)
        assertEquals(1.3f, ModuleLayouts.read(ModuleLayouts.FR_ASPECT, custom), 0f)
        assertEquals(16f / 9f, ModuleLayouts.FR_ASPECT.coerceFloatChoice(1.75f), 0f)
        assertEquals(11f / 8.5f, ModuleLayouts.FR_ASPECT.coerceFloatChoice(1.3f), 0f)
    }

    @Test
    fun defaultsAreWhiteConstantBorderTenPercent() {
        val d = ModuleLayouts.defaultParams("borders")!!
        assertEquals(120, d.size)
        val buf = ByteBuffer.wrap(d).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(1f, buf.getFloat(0), 0f) // border color white
        assertEquals(1f, buf.getFloat(4), 0f)
        assertEquals(1f, buf.getFloat(8), 0f)
        assertEquals(-1f, buf.getFloat(12), 0f) // aspect: constant border
        assertEquals(0, buf.getInt(36)) // orientation auto
        assertEquals(0.1f, buf.getFloat(40), 0f) // size 10 %
        assertEquals(0.5f, buf.getFloat(44), 0f) // pos_h centered
        assertEquals(0.5f, buf.getFloat(68), 0f) // pos_v centered
        assertEquals(0f, buf.getFloat(92), 0f) // no frame line
        assertEquals(0.5f, buf.getFloat(96), 0f) // frame line offset centered
        assertEquals(0f, buf.getFloat(100), 0f) // frame line color black
        assertEquals(1, buf.getInt(112)) // max_border_size (legacy-only in v4)
        assertEquals(0, buf.getInt(116)) // basis auto
        assertArrayEquals(d, ModuleLayouts.defaultParams("borders", raw = false))
        assertTrue(ModuleLayouts.canAddAbsent("borders"))
        assertTrue("borders" in EngineProtocol.EDITABLE_OPERATIONS)
        // no IOP_FLAGS_SUPPORTS_BLENDING: blend colorspace none (0) in both workflows
        assertTrue(ModuleLayouts.NO_BLEND_OPERATIONS.contains("borders"))
        assertFalse("borders" in Masks.BLENDING_OPERATIONS)
        assertEquals(0, ByteBuffer.wrap(XmpCanonical.decodeBlob(ModuleLayouts.defaultBlendHex("borders")))
            .order(ByteOrder.LITTLE_ENDIAN).getInt(4))
        assertEquals(0, ByteBuffer.wrap(XmpCanonical.decodeBlob(ModuleLayouts.defaultBlendHex("borders", sceneReferred = false)))
            .order(ByteOrder.LITTLE_ENDIAN).getInt(4))
    }

    @Test
    fun turningOnFramingAppendsItWithTheDefaultsAndEditsItsFields() {
        val session = EditSession(openedOf(TestXmp.build(items = listOf(TestXmp.exposureItem(0.5f)))))
        assertEquals(EditOutcome.APPLIED, session.setEnabled("borders", true))
        val edit = session.edits.single()
        assertEquals("borders", edit.operation)
        assertTrue(edit.enabled)
        assertEquals(120, edit.params.size)
        assertEquals(-1f, ByteBuffer.wrap(edit.params).order(ByteOrder.LITTLE_ENDIAN).getFloat(12), 0f)
        assertEquals(EditOutcome.APPLIED, session.set(ModuleLayouts.FR_ASPECT, 16f / 9f))
        assertEquals(EditOutcome.APPLIED, session.set(ModuleLayouts.FR_SIZE, 0.2f))
        assertEquals(16f / 9f, session.value(ModuleLayouts.FR_ASPECT)!!, 0f)
        assertEquals(0.2f, session.value(ModuleLayouts.FR_SIZE)!!, 0f)
        val params = ByteBuffer.wrap(session.edits.single().params).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(16f / 9f, params.getFloat(12), 0f)
        assertEquals(0.2f, params.getFloat(40), 0f)
        // int enums still write ints
        assertEquals(EditOutcome.APPLIED, session.set(ModuleLayouts.FR_BASIS, 3f))
        assertEquals(3, ByteBuffer.wrap(session.edits.single().params).order(ByteOrder.LITTLE_ENDIAN).getInt(116))
    }
}
