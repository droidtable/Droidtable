// SPDX-License-Identifier: GPL-3.0-or-later
package darkdroid.storage

import darkdroid.engine.EngineProtocol
import darkdroid.ui.DarkroomModel
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.*
import org.junit.Test

class VignetteTest {
    private val fields = ModuleLayouts.VIGNETTE
    private fun model(item: TestXmp.Item? = null, order: String = "4") =
        DarkroomModel(EditSession(openedOf(TestXmp.build(items = listOfNotNull(TestXmp.exposureItem(0f), item), orderVersion = order))))
    private fun panel(m: DarkroomModel) = m.panels().first { it.id == DarkroomModel.VIGNETTE }
    private fun item(params: ByteArray, version: Int = 4, enabled: Boolean = true) =
        TestXmp.Item("vignette", 0, TestXmp.gz(params), modversion = version, enabled = enabled, blend = "abcd")

    @Test
    fun allTenFieldsMatchThePinnedNativeStruct() {
        // darktable 5.6.2 vignette.c dt_iop_vignette_params_t (v4, 44 bytes): scale, falloff_scale, brightness,
        // saturation, center.x/y, autoratio, whratio, shape, dithering, unbound; the last one has no desktop widget.
        assertEquals(10, fields.size)
        assertEquals((0..9).map { it * 4 }, fields.map { it.offset }.sorted())
        assertEquals(fields.size, fields.map { it.id }.toSet().size)
        assertEquals(
            listOf(
                "vigScale", "vigFalloff", "vigBrightness", "vigSaturation", "vigCenterX", "vigCenterY",
                "vigAutoratio", "vigWhratio", "vigShape", "vigDithering",
            ),
            fields.sortedBy { it.offset }.map { it.id },
        )
        val original = ByteArray(44) { 0x55 }
        fields.forEach { f ->
            val value = if (f.choices != null || f.toggle) 1f else 0.375f
            val changed = ModuleLayouts.write(f, original, value)
            assertEquals(value, ModuleLayouts.read(f, changed), 0f)
            assertArrayEquals(original.copyOfRange(0, f.offset), changed.copyOfRange(0, f.offset))
            assertArrayEquals(original.copyOfRange(f.offset + 4, 44), changed.copyOfRange(f.offset + 4, 44))
            assertTrue(ModuleLayouts.supports(f, ModuleInstance("vignette", 0, 4, changed)))
        }
        // autoratio and dithering are int32 fields: the toggle reads/writes 0/1, the enum its choice value
        assertEquals(1f, ModuleLayouts.read(ModuleLayouts.VIGNETTE_AUTORATIO, ModuleLayouts.write(ModuleLayouts.VIGNETTE_AUTORATIO, original, 1f)), 0f)
        assertEquals(2, ByteBuffer.wrap(ModuleLayouts.write(ModuleLayouts.VIGNETTE_DITHERING, original, 2f))
            .order(ByteOrder.LITTLE_ENDIAN).getInt(36))
    }

    @Test
    fun defaultsMatchDarktableIntrospectionAndTheModuleIsEditableWithRgbBlend() {
        val p = ModuleLayouts.defaultParams("vignette")!!
        assertEquals(44, p.size)
        fields.forEach { assertEquals(it.neutral, ModuleLayouts.read(it, p), 0f) }
        assertEquals(80f, ModuleLayouts.read(ModuleLayouts.VIGNETTE_SCALE, p), 0f)
        assertEquals(50f, ModuleLayouts.read(ModuleLayouts.VIGNETTE_FALLOFF, p), 0f)
        assertEquals(-0.5f, ModuleLayouts.read(ModuleLayouts.VIGNETTE_BRIGHTNESS, p), 0f)
        assertEquals(1f, ModuleLayouts.read(ModuleLayouts.VIGNETTE_WHRATIO, p), 0f)
        assertArrayEquals(p, ModuleLayouts.defaultParams("vignette", raw = false))
        assertTrue(ModuleLayouts.canAddAbsent("vignette"))
        assertTrue("vignette" in EngineProtocol.EDITABLE_OPERATIONS)
        // vignette.c default_colorspace is IOP_CS_RGB, so the default blend follows the workflow like exposure
        fun colorspace(hex: String) = ByteBuffer.wrap(XmpCanonical.decodeBlob(hex)).order(ByteOrder.LITTLE_ENDIAN).getInt(4)
        assertEquals(4, colorspace(ModuleLayouts.defaultBlendHex("vignette")))
        assertEquals(3, colorspace(ModuleLayouts.defaultBlendHex("vignette", sceneReferred = false)))
    }

    @Test
    fun editsCoalesceAndResetOrSwitchOffWithoutLosingTheOpenedParams() {
        val m = model()
        assertFalse(panel(m).on)
        assertTrue(panel(m).available)
        assertEquals(EditOutcome.APPLIED, m.set("vigBrightness", -0.9f))
        assertEquals(EditOutcome.APPLIED, m.set("vigShape", 2f))
        assertEquals(listOf("vignette"), m.session.edits.map { it.operation })
        assertTrue(panel(m).on)
        assertTrue(panel(m).edited)
        m.setModuleOn(DarkroomModel.VIGNETTE, false)
        assertFalse(m.hasPendingEdits) // no history item is added for an absent, disabled module
        m.setModuleOn(DarkroomModel.VIGNETTE, true)
        assertEquals(-0.9f, ModuleLayouts.read(ModuleLayouts.VIGNETTE_BRIGHTNESS, m.session.edits.single().params), 0f)
        m.resetModule(DarkroomModel.VIGNETTE)
        assertFalse(m.hasPendingEdits)
        // an existing instance keeps its params; a wrong version or a missing custom-order slot blocks edits
        val defaults = ModuleLayouts.defaultParams("vignette")!!
        val existing = model(item(ModuleLayouts.write(ModuleLayouts.VIGNETTE_SCALE, defaults, 120f), enabled = false))
        assertEquals(120f, panel(existing).sliders.first { it.field == ModuleLayouts.VIGNETTE_SCALE }.value, 0f)
        existing.set("vigBrightness", -0.2f)
        assertTrue(panel(existing).on)
        assertFalse(panel(model(item(defaults, version = 3))).available)
        assertEquals(EditOutcome.UNSUPPORTED_MODULE_VERSION, model(item(ByteArray(40))).set("vigScale", 90f))
        assertFalse(panel(model(order = "0")).available)
    }

    @Test
    fun hardRangeClampingAndDitheringChoicesFollowTheFieldRules() {
        val m = model()
        m.set("vigScale", 999f)
        assertEquals(200f, m.session.value(ModuleLayouts.VIGNETTE_SCALE)!!, 0f)
        m.set("vigCenterX", -5f)
        assertEquals(-1f, m.session.value(ModuleLayouts.VIGNETTE_CENTER_X)!!, 0f)
        assertEquals(EditOutcome.OUT_OF_RANGE, m.set("vigBrightness", Float.NaN))
        assertEquals(EditOutcome.APPLIED, m.set("vigDithering", 9f)) // coerced to the last choice
        assertEquals(2f, m.session.value(ModuleLayouts.VIGNETTE_DITHERING)!!, 0f)
    }

    @Test
    fun validatorAcceptsNewAndExistingVignetteEditsWithTheRgbDefaultBlend() {
        val m = model()
        m.set("vigBrightness", -0.9f)
        val edit = m.session.edits.single()
        // existing instance: blend state is copied unchanged
        val originalItem = item(ModuleLayouts.defaultParams("vignette")!!)
        val opened = TestXmp.build(items = listOf(originalItem))
        val session = EditSession(openedOf(opened))
        session.set(ModuleLayouts.VIGNETTE_SATURATION, -0.8f)
        val candidate = TestXmp.build(
            items = listOf(originalItem, item(session.edits.single().params)), currentHash = TestXmp.HASH_B,
        )
        assertEquals(SidecarValidation.Accepted, SidecarValidator.validate(opened, candidate, session.edits))
        // new instance: exactly the two native RGB default blends are accepted, anything else rejected
        listOf(false, true).forEach { scene ->
            val blend = ModuleLayouts.defaultBlendHex("vignette", scene)
            val created = TestXmp.build(
                items = listOf(TestXmp.exposureItem(0f), TestXmp.Item("vignette", 0, TestXmp.gz(edit.params), modversion = 4, blend = blend)),
                currentHash = TestXmp.HASH_B,
            )
            assertEquals(SidecarValidation.Accepted, SidecarValidator.validate(m.session.opened.bytes, created, m.session.edits))
        }
        val wrongBlend = TestXmp.build(
            items = listOf(TestXmp.exposureItem(0f), TestXmp.Item(
                "vignette", 0, TestXmp.gz(edit.params), modversion = 4, blend = ModuleLayouts.DEFAULT_BLEND_HEX,
            )), currentHash = TestXmp.HASH_B,
        )
        // the generic (non-RGB) default blend is not one of the two native RGB defaults, so it is rejected
        assertTrue(SidecarValidator.validate(m.session.opened.bytes, wrongBlend, m.session.edits) is SidecarValidation.Rejected)
    }
}
