// SPDX-License-Identifier: GPL-3.0-or-later
package darkdroid.storage

import darkdroid.engine.EngineProtocol
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertEquals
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
        assertEquals(setOf("primRedHue", "primGreenHue", "primBlueHue"), ModuleLayouts.PRIM_HUE_FIELDS.keys)
        assertEquals(0f, ModuleLayouts.PRIM_HUE_FIELDS.getValue("primRedHue"))
        assertEquals(120f, ModuleLayouts.PRIM_HUE_FIELDS.getValue("primGreenHue"))
        assertEquals(240f, ModuleLayouts.PRIM_HUE_FIELDS.getValue("primBlueHue"))
        assertEquals("primRedHue", ModuleLayouts.PRIM_PURITY_FIELDS.getValue("primRedPurity"))
        assertEquals("primGreenHue", ModuleLayouts.PRIM_PURITY_FIELDS.getValue("primGreenPurity"))
        assertEquals("primBlueHue", ModuleLayouts.PRIM_PURITY_FIELDS.getValue("primBluePurity"))
    }
}
