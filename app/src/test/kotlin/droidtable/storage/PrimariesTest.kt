// SPDX-License-Identifier: GPL-3.0-or-later
package droidtable.storage

import droidtable.engine.EngineProtocol
import droidtable.ui.SliderModel
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PrimariesTest {
    @Test
    fun layoutMatchesTheV1Struct() {
        // darktable 5.6.2 primaries.c dt_iop_primaries_params_t (v1, 32 bytes): tint hue/purity, then R/G/B hue/purity.
        val fields = ModuleLayouts.PRIMARIES
        assertEquals(8, fields.size)
        assertEquals((0..7).map { it * 4 }, fields.map { it.offset }.sorted())
        assertEquals(32, fields.first().size)
        assertEquals(1, fields.first().modversion)
        assertEquals(
            listOf(
                "primTintHue", "primTintPurity", "primRedHue", "primRedPurity",
                "primGreenHue", "primGreenPurity", "primBlueHue", "primBluePurity",
            ),
            fields.sortedBy { it.offset }.map { it.id },
        )
        val original = ByteArray(32) { 0x55 }
        fields.forEach { f ->
            val changed = ModuleLayouts.write(f, original, 0.375f)
            assertEquals(0.375f, ModuleLayouts.read(f, changed), 0f)
            // only the field's own 4 bytes differ from the original
            assertTrue(changed.withIndex().all { (i, b) -> b == original[i] || (i >= f.offset && i < f.offset + 4) })
        }
    }

    @Test
    fun defaultsAreNeutralTintAndUnitPurities() {
        val d = ModuleLayouts.defaultParams("primaries")!!
        assertEquals(32, d.size)
        val buf = ByteBuffer.wrap(d).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(0f, buf.getFloat(0), 0f)   // tint hue
        assertEquals(0f, buf.getFloat(4), 0f)   // tint purity
        assertEquals(1f, buf.getFloat(12), 0f)  // red purity
        assertEquals(1f, buf.getFloat(20), 0f)  // green purity
        assertEquals(1f, buf.getFloat(28), 0f)  // blue purity
        assertTrue(ModuleLayouts.canAddAbsent("primaries"))
        assertTrue("primaries" in EngineProtocol.EDITABLE_OPERATIONS)
        assertTrue(ModuleLayouts.RGB_BLEND_OPERATIONS.contains("primaries"))
        assertEquals(4, ByteBuffer.wrap(XmpCanonical.decodeBlob(ModuleLayouts.defaultBlendHex("primaries")))
            .order(ByteOrder.LITTLE_ENDIAN).getInt(4)) // RGB blend in the scene-referred workflow
    }

    @Test
    fun hueAndPurityFieldMapsDriveTheSliderGradients() {
        assertEquals(
            mapOf("primTintHue" to 0, "primRedHue" to 0, "primGreenHue" to 1, "primBlueHue" to 2),
            ModuleLayouts.PRIM_HUE_FIELDS,
        )
        assertEquals("primTintHue", ModuleLayouts.PRIM_PURITY_FIELDS.getValue("primTintPurity"))
        assertEquals("primRedHue", ModuleLayouts.PRIM_PURITY_FIELDS.getValue("primRedPurity"))
        assertEquals("primGreenHue", ModuleLayouts.PRIM_PURITY_FIELDS.getValue("primGreenPurity"))
        assertEquals("primBlueHue", ModuleLayouts.PRIM_PURITY_FIELDS.getValue("primBluePurity"))
        assertEquals(5f, ModuleLayouts.primPuritySaturation("primTintPurity"), 0f)
        assertEquals(1f, ModuleLayouts.primPuritySaturation("primRedPurity"), 0f)
    }

    @Test
    fun allModuleSlidersCommitOnReleaseOnly() {
        val hue = SliderModel(ModuleLayouts.PRIM_RED_HUE, 0.1f, enabled = true, instance = 2)
        assertTrue(hue.commitsOnRelease)
        assertTrue(SliderModel(ModuleLayouts.EXPOSURE, 0f, enabled = true).commitsOnRelease)
        // every editable module field: a drag never re-renders the preview, only the release does
        ModuleLayouts.ALL.forEach { f ->
            assertTrue(f.id, SliderModel(f, f.neutral, enabled = true).commitsOnRelease)
        }
        // during a drag the slider shows the finger's value, with its text and range, for the same instance
        val shown = hue.showing(0.3f)
        assertEquals(0.3f, shown.value, 0f)
        assertEquals(hue.field, shown.field)
        assertEquals(2, shown.instance)
        assertTrue(shown.enabled)
        assertEquals(SliderModel(ModuleLayouts.PRIM_RED_HUE, 0.3f, enabled = true).text, shown.text)
    }

    @Test
    fun softRangesMatchDarktable() {
        // primaries.c _setup_hue_slider / _setup_purity_slider; the tint sliders keep their full range
        val twenty = Math.toRadians(20.0).toFloat()
        listOf(ModuleLayouts.PRIM_RED_HUE, ModuleLayouts.PRIM_GREEN_HUE, ModuleLayouts.PRIM_BLUE_HUE).forEach {
            assertEquals(-twenty, it.softMin, 1e-6f)
            assertEquals(twenty, it.softMax, 1e-6f)
            assertEquals(-Math.PI.toFloat(), it.min, 0f)
        }
        listOf(ModuleLayouts.PRIM_RED_PURITY, ModuleLayouts.PRIM_GREEN_PURITY, ModuleLayouts.PRIM_BLUE_PURITY).forEach {
            assertEquals(0.5f, it.softMin, 0f)
            assertEquals(1.5f, it.softMax, 0f)
        }
        assertEquals(ModuleLayouts.PRIM_TINT_HUE.min, ModuleLayouts.PRIM_TINT_HUE.softMin, 0f)
        // primaries.c gui_init: dt_bauhaus_slider_set_soft_range(achromatic_tint_purity, 0, 0.2)
        assertEquals(0f, ModuleLayouts.PRIM_TINT_PURITY.softMin, 0f)
        assertEquals(0.2f, ModuleLayouts.PRIM_TINT_PURITY.softMax, 0f)
    }

    @Test
    fun unitsMatchDarktable() {
        // hues in degrees with one digit (factor RAD_2_DEG), per-channel purities in percent with offset -100,
        // the tint purity in percent (primaries.c _setup_hue_slider / _setup_purity_slider / gui_init)
        val deg = (180.0 / Math.PI).toFloat()
        listOf(ModuleLayouts.PRIM_TINT_HUE, ModuleLayouts.PRIM_RED_HUE, ModuleLayouts.PRIM_GREEN_HUE, ModuleLayouts.PRIM_BLUE_HUE).forEach {
            assertEquals(it.id, deg, it.displayScale, 1e-4f)
            assertEquals(it.id, 1, it.decimals)
        }
        assertEquals("180.0", SliderModel(ModuleLayouts.PRIM_TINT_HUE, Math.PI.toFloat(), enabled = true).valueText)
        assertEquals(Math.PI.toFloat(), SliderModel(ModuleLayouts.PRIM_TINT_HUE, 0f, enabled = true).parseValue("180")!!, 1e-5f)
        assertNull(SliderModel(ModuleLayouts.PRIM_TINT_HUE, 0f, enabled = true).parseValue("181"))
        listOf(ModuleLayouts.PRIM_RED_PURITY, ModuleLayouts.PRIM_GREEN_PURITY, ModuleLayouts.PRIM_BLUE_PURITY).forEach {
            assertEquals(100f, it.displayScale, 0f)
            assertEquals(-100f, it.displayOffset, 0f)
        }
        assertEquals("0.0", SliderModel(ModuleLayouts.PRIM_RED_PURITY, 1f, enabled = true).valueText)
        assertEquals("10.0", SliderModel(ModuleLayouts.PRIM_TINT_PURITY, 0.1f, enabled = true).valueText)
    }
}
