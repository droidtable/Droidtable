// SPDX-License-Identifier: GPL-3.0-or-later
package darkdroid.storage

import darkdroid.engine.EngineProtocol
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BlursTest {

    @Test
    fun layoutMatchesTheV1Struct() {
        // darktable 5.6.2 blurs.c dt_iop_blurs_params_t (v1, 36 bytes): type enum, radius, then the per-type
        // sliders (lens: blades, concavity, linearity, rotation; motion: angle, curvature, offset). The desktop
        // shows the radius first, then the type combobox.
        val fields = ModuleLayouts.BLURS
        assertEquals(9, fields.size)
        assertEquals(listOf(4, 0, 8, 12, 16, 20, 24, 28, 32), fields.map { it.offset })
        assertEquals(36, fields.first().size)
        assertEquals(1, fields.first().modversion)
        assertEquals(
            listOf("blRadius", "blType", "blBlades", "blConcavity", "blLinearity", "blRotation", "blAngle", "blCurvature", "blOffset"),
            fields.map { it.id },
        )
        assertEquals(listOf("lens", "motion", "gaussian"), ModuleLayouts.BL_TYPE.choices)
        assertTrue(ModuleLayouts.BL_RADIUS.integer)
        assertEquals(64f, ModuleLayouts.BL_RADIUS.softMax, 0f) // desktop soft max 64 px
        assertEquals(256f, ModuleLayouts.BL_RADIUS.max, 0f)
        // the per-type sliders show only in their mode (gui_changed hides the others)
        assertNull(ModuleLayouts.BL_RADIUS.mode)
        assertNull(ModuleLayouts.BL_TYPE.mode)
        listOf(ModuleLayouts.BL_BLADES, ModuleLayouts.BL_CONCAVITY, ModuleLayouts.BL_LINEARITY, ModuleLayouts.BL_ROTATION)
            .forEach { assertEquals(ModuleLayouts.BLUR_LENS, it.mode) }
        listOf(ModuleLayouts.BL_ANGLE, ModuleLayouts.BL_CURVATURE, ModuleLayouts.BL_OFFSET)
            .forEach { assertEquals(ModuleLayouts.BLUR_MOTION, it.mode) }
        // rotation and direction are radians natively, degrees on desktop
        assertEquals(57.2957795f, ModuleLayouts.BL_ROTATION.displayScale, 0.001f)
        assertEquals(-57.2957795f, ModuleLayouts.BL_ANGLE.displayScale, 0.001f)
        val original = ByteArray(36) { 0x55 }
        fields.forEach { f ->
            val v = if (f.choices != null || f.integer) 2f else 3.5f
            val changed = ModuleLayouts.write(f, original, v)
            assertEquals(v, ModuleLayouts.read(f, changed), 0f)
            assertTrue(changed.withIndex().all { (i, b) -> b == original[i] || (i >= f.offset && i < f.offset + 4) })
        }
    }

    @Test
    fun defaultsAreLensRadius8Blades5Concavity1Linearity1() {
        val d = ModuleLayouts.defaultParams("blurs")!!
        assertEquals(36, d.size)
        val buf = ByteBuffer.wrap(d).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(0, buf.getInt(0)) // type lens
        assertEquals(8, buf.getInt(4))
        assertEquals(5, buf.getInt(8))
        assertEquals(1f, buf.getFloat(12), 0f)
        assertEquals(1f, buf.getFloat(16), 0f)
        assertEquals(0f, buf.getFloat(20), 0f)
        assertEquals(0f, buf.getFloat(24), 0f)
        assertEquals(0f, buf.getFloat(28), 0f)
        assertEquals(0f, buf.getFloat(32), 0f)
        assertArrayEquals(d, ModuleLayouts.defaultParams("blurs", raw = false))
        assertTrue(ModuleLayouts.canAddAbsent("blurs"))
        assertTrue("blurs" in EngineProtocol.EDITABLE_OPERATIONS)
        // RGB module with blending: the default blend colorspace follows the workflow (scene 4 / display 3)
        assertTrue(ModuleLayouts.RGB_BLEND_OPERATIONS.contains("blurs"))
        assertEquals(4, ByteBuffer.wrap(XmpCanonical.decodeBlob(ModuleLayouts.defaultBlendHex("blurs")))
            .order(ByteOrder.LITTLE_ENDIAN).getInt(4))
        assertEquals(3, ByteBuffer.wrap(XmpCanonical.decodeBlob(ModuleLayouts.defaultBlendHex("blurs", sceneReferred = false)))
            .order(ByteOrder.LITTLE_ENDIAN).getInt(4))
    }
}
