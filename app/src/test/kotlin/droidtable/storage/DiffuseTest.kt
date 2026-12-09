// SPDX-License-Identifier: GPL-3.0-or-later
package droidtable.storage

import droidtable.engine.EngineProtocol
import droidtable.ui.DarkroomModel
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DiffuseTest {
    /**
     * diffuse.c init_presets compiled verbatim with droidtable-build\msys64\ucrt64\bin\gcc.exe (the struct and the
     * dt_gui_presets_add_generic calls unchanged, the call printing name|version|size|params hex).
     */
    private val golden = """        lens deblur | soft|2|60|080000000000000008000000000040400000803f0000803f000000000000803f0000000000000000000080be0000003e000000bf0000803e00000000
        lens deblur | medium|2|60|10000000000000000a000000000040400000803f0000803f000000000000803f0000000000000000000080be0000003e000000bf0000803e00000000
        lens deblur | hard|2|60|18000000000000000c000000000040400000803f0000803f000000000000803f0000000000000000000080be0000003e000000bf0000803e00000000
        dehaze | default|2|60|0a0000000000000000020000000020400000803e0000004000000000000000400000000000000000cdcc4cbecdcccc3dcdcc4cbecdcccc3d00000000
        dehaze | extra contrast|2|60|0a0000004260e53b000200000000803f0000803e0000004000000000000000400000000000000000cdcc4cbecdcccc3dcdcc4cbecdcccc3d00000000
        denoise | fine|2|60|20000000000000000100000000008040000080be00000040000000000000004000000000000000008fc2753d000000008fc2753d0000000002000000
        denoise | medium|2|60|20000000000000000300000000008040000080be0000004000000000000000400000000000000000cdcc4c3d00000000cdcc4c3d0000000004000000
        denoise | coarse|2|60|20000000000000000600000000008040000080be00000040000000000000004000000000000000000ad7233d000000000ad7233d0000000008000000
        surface blur|2|60|020000000000000020000000000080400000000000008040000080400000804000008040000000000000803f0000803f0000803f0000803f00000000
        artistic effects | bloom|2|60|010000000000000020000000000000000000000000000000000000000000000000000000000000000000003f0000003f0000003f0000003f00000000
        sharpen demosaicing | no AA filter|2|60|0100000000000000040000000000803f000000000000803f0000803f0000803f0000803f00000000000080be000080be000080be000080be00000000
        sharpen demosaicing | AA filter|2|60|0100000000000000080000000000803f000000000000803f0000803f0000803f0000803f00000000000080be000080be000080be000080be00000000
        artistic effects | simulate watercolor|2|60|0400000000000000400000000000004000000000000000000000000000008040000080400000000000000000000000000000003f0000003f00000000
        artistic effects | simulate line drawing|2|60|32000000000000004000000000008040000000000000a0c00000a0c00000a0c00000a0c000000000000080bf000080bf000080bf000080bf00000000
        local contrast | normal|2|60|0a00000000000000800100000000803f0000803f000020c00000000000000000000020c000000000000000bf0000000000000000000000bf00020000
        local contrast | fine|2|60|0500000000000000aa000000000000400000000000002041000000000000000000002041000000009a9919becdcc4c3dcdcc4c3d9a9919be00000000
        inpaint highlights|2|60|200000000000000004000000000000000000000000000000000000000000000000000040e17ab43f0000000000000000000000000000003f00000000
        sharpness | fast|2|60|0100000000000000800000000000803e0000803e00000000000000000000a04000000000000000000000000000000000000000bf0000000000000000
        sharpness | normal|2|60|030000000000000003000000f6283c40000000000000803f0000803f0000803f0000803f00000000f4fdd43b000080be000080be5f078ebe00000000
        sharpness | strong|2|60|0600000000000000030000009a990940ae47613e0000803f0000803f0000803f0000803f00000000f4fdd43b000080be000080be5f078ebe00000000
        local contrast | fast|2|60|0100000000000000000200000ad7233ccdcc4c3d00000000000000000000a04000000000000000000000000000000000000000bf0000000000020000
    """.trimIndent().lines().map { line ->
        // name|version|size|hex; the names contain ' | ' themselves, so split from the right
        val parts = line.split('|')
        listOf(parts.dropLast(3).joinToString("|")) + parts.takeLast(3)
    }

    private fun hex(b: ByteArray) = b.joinToString("") { "%02x".format(it) }

    @Test
    fun layoutMatchesTheV2Struct() {
        val fields = ModuleLayouts.DIFFUSE
        assertEquals(15, fields.size)
        assertEquals((0 until 15).map { it * 4 }, fields.map { it.offset }.sorted())
        assertTrue(fields.all { it.operation == "diffuse" && it.modversion == 2 && it.size == 60 })
        assertEquals(listOf(0, 8, 56), fields.filter { it.integer }.map { it.offset }.sorted())
        // desktop's gui_init order and sections
        assertEquals(
            listOf("Iterations", "Central radius", "Radius span", "1st order speed", "2nd order speed", "3rd order speed",
                "4th order speed", "1st order anisotropy", "2nd order anisotropy", "3rd order anisotropy",
                "4th order anisotropy", "Sharpness", "Edge sensitivity", "Edge threshold", "Luminance masking threshold"),
            fields.map { it.label },
        )
        assertEquals(
            listOf(ModuleLayouts.DF_SECTION_PROPERTIES, ModuleLayouts.DF_SECTION_SPEED, ModuleLayouts.DF_SECTION_DIRECTION,
                ModuleLayouts.DF_SECTION_EDGES, ModuleLayouts.DF_SECTION_SPATIALITY),
            fields.map { it.section }.distinct(),
        )
        // soft ranges and bauhaus' "%" display (x100, two digits fewer)
        assertEquals(1f to 128f, ModuleLayouts.DF_ITERATIONS.softMin to ModuleLayouts.DF_ITERATIONS.softMax)
        assertEquals(1f to 512f, ModuleLayouts.DF_RADIUS.softMin to ModuleLayouts.DF_RADIUS.softMax)
        assertEquals(0f to 512f, ModuleLayouts.DF_RADIUS_CENTER.softMin to ModuleLayouts.DF_RADIUS_CENTER.softMax)
        assertEquals(-0.25f to 0.25f, ModuleLayouts.DF_SHARPNESS.softMin to ModuleLayouts.DF_SHARPNESS.softMax)
        assertEquals(100f, ModuleLayouts.DF_FIRST.displayScale, 0f)
        assertEquals(2, ModuleLayouts.DF_ANISOTROPY_FOURTH.decimals)
        assertEquals(1, ModuleLayouts.DF_SHARPNESS.decimals)
        assertEquals(0, ModuleLayouts.DF_THRESHOLD.decimals)
        assertEquals(1f, ModuleLayouts.DF_REGULARIZATION.displayScale, 0f)
        val original = ByteArray(60) { 0x33 }
        fields.forEach { f ->
            val changed = ModuleLayouts.write(f, original, if (f.integer) 5f else 0.75f)
            assertEquals(if (f.integer) 5f else 0.75f, ModuleLayouts.read(f, changed), 0f)
            assertTrue(changed.withIndex().all { (i, b) -> b == original[i] || (i >= f.offset && i < f.offset + 4) })
        }
    }

    @Test
    fun defaultsAreDarktables() {
        val d = ModuleLayouts.defaultParams("diffuse")!!
        val b = ByteBuffer.wrap(d).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(60, d.size)
        assertEquals(1, b.getInt(0))
        assertEquals(8, b.getInt(8))
        ModuleLayouts.DIFFUSE.forEach { assertEquals(it.id, it.neutral, ModuleLayouts.read(it, d), 0f) }
        assertTrue(ModuleLayouts.canAddAbsent("diffuse"))
        assertTrue("diffuse" in EngineProtocol.EDITABLE_OPERATIONS)
        assertTrue("diffuse" in Masks.BLENDING_OPERATIONS)
        assertTrue("diffuse" in ModuleLayouts.RGB_BLEND_OPERATIONS)
        assertEquals(4, ByteBuffer.wrap(XmpCanonical.decodeBlob(ModuleLayouts.defaultBlendHex("diffuse")))
            .order(ByteOrder.LITTLE_ENDIAN).getInt(4))
        // iop_order.c: right after color calibration, before censorize
        for ((v, scene) in listOf(PipelineOrder.V50 to false, PipelineOrder.LEGACY to true)) {
            val o = PipelineOrder.positions(v, null, scene)
            assertEquals(o.getValue("channelmixerrgb") + 1, o.getValue("diffuse"))
            assertEquals(o.getValue("diffuse") + 1, o.getValue("censorize"))
        }
    }

    @Test
    fun presetsAreDesktopsByteForByte() {
        val presets = ModulePresets.of("diffuse")
        assertEquals(golden.map { it[0] }, presets.map { it.name })
        golden.zip(presets).forEach { (g, p) ->
            assertEquals(g[0], "2", g[1])
            assertEquals(g[0], "60", g[2])
            assertEquals(g[0], g[3], hex(p.params))
        }
        assertEquals(emptyList<ModulePresets.Preset>(), ModulePresets.of("exposure"))
    }

    @Test
    fun theCardAppliesAPresetAsOneBatch() {
        val m = DarkroomModel(EditSession(openedOf(TestXmp.build(items = listOf(TestXmp.exposureItem(0f))))))
        val panel = { m.panels().first { it.operation == "diffuse" } }
        assertEquals("Diffuse or sharpen", panel().title)
        assertTrue(panel().available)
        assertFalse(panel().on)
        assertEquals(ModuleLayouts.DIFFUSE, panel().sliders.map { it.field })
        assertEquals("1st order speed: 0.00", panel().sliders.first { it.field == ModuleLayouts.DF_FIRST }.text)
        // the defaults as a "preset" change nothing
        assertEquals(EditOutcome.APPLIED, m.applyPreset(DarkroomModel.DIFFUSE, ModuleLayouts.defaultParams("diffuse")!!))
        assertFalse(panel().edited)
        val deblur = ModulePresets.of("diffuse").first { it.name == "lens deblur | medium" }
        assertEquals(EditOutcome.APPLIED, m.applyPreset(DarkroomModel.DIFFUSE, deblur.params))
        assertTrue(panel().on)
        assertTrue(panel().edited)
        val value = { f: ModuleLayouts.Field -> panel().sliders.first { it.field == f }.value }
        ModuleLayouts.DIFFUSE.forEach { assertEquals(it.id, ModuleLayouts.read(it, deblur.params), value(it), 0f) }
        assertEquals("1st order speed: -25.00", panel().sliders.first { it.field == ModuleLayouts.DF_FIRST }.text)
        assertEquals("Iterations: 16", panel().sliders.first { it.field == ModuleLayouts.DF_ITERATIONS }.text)
        assertEquals(EditOutcome.NO_SUCH_INSTANCE, m.applyPreset("nope", deblur.params))
    }
}