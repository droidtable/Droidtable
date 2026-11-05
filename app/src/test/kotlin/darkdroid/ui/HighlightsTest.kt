// SPDX-License-Identifier: GPL-3.0-or-later
package darkdroid.ui

import darkdroid.engine.EngineProtocol
import darkdroid.storage.EditOutcome
import darkdroid.storage.EditSession
import darkdroid.storage.ModuleLayouts
import darkdroid.storage.SidecarValidation
import darkdroid.storage.SidecarValidator
import darkdroid.storage.TestXmp
import darkdroid.storage.XmpCanonical
import darkdroid.storage.openedOf
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class HighlightsTest {
    private fun raw(mode: Int = 5) =
        DarkroomModel(EditSession(openedOf(TestXmp.build(items = listOf(TestXmp.exposureItem(0f), TestXmp.highlightsItem(mode))))))

    private fun jpeg() =
        DarkroomModel(EditSession(openedOf(TestXmp.build(items = listOf(TestXmp.localContrastItem(0.25f)))), raw = false))

    private fun DarkroomModel.panel() = panels().first { it.id == DarkroomModel.HIGHLIGHTS }
    private fun DarkroomModel.visible() = panel().sliders.filter { it.visible }.map { it.field.id }
    private fun DarkroomModel.hidden() = panel().sliders.first { it.field.id == "hlMode" }.hiddenChoices

    @Test
    fun layoutAndNonRawDefaultsMatchDesktop() {
        assertTrue("highlights" in EngineProtocol.EDITABLE_OPERATIONS)
        assertEquals(10, EngineProtocol.MAX_EDITS)
        // darktable 5.6.2 highlights v4 default_params for a JPEG, both workflows (dumped)
        val jpeg = ModuleLayouts.defaultParams("highlights", raw = false)!!
        assertEquals(
            "00000000" + "0000803f" + "00000000" + "00000000" + "0000803f" + "00000000" + "1e000000" + "06000000" +
                "cdcccc3e" + "00000040" + "00000000" + "00000000",
            XmpCanonical.hex(jpeg),
        )
        assertNull(ModuleLayouts.defaultParams("highlights"))
        assertTrue(ModuleLayouts.canAddAbsent("highlights"))
        assertEquals(10, ModuleLayouts.HIGHLIGHTS.size)
        assertEquals(0.4f, ModuleLayouts.read(ModuleLayouts.HIGHLIGHTS_CANDIDATING, jpeg), 1e-6f)
        assertEquals(30f, ModuleLayouts.read(ModuleLayouts.HIGHLIGHTS_ITERATIONS, jpeg), 0f)
        val written = ModuleLayouts.write(ModuleLayouts.HIGHLIGHTS_ITERATIONS, jpeg, 41.6f)
        assertEquals(42, ByteBuffer.wrap(written).order(ByteOrder.LITTLE_ENDIAN).getInt(24))
        assertEquals(1, ByteBuffer.wrap(ModuleLayouts.write(ModuleLayouts.HIGHLIGHTS_RECOVERY, jpeg, 1f))
            .order(ByteOrder.LITTLE_ENDIAN).getInt(40))
    }

    @Test
    fun defaultBlendIsRawColorspaceInBothWorkflows() {
        val expected = XmpCanonical.decodeBlob(ModuleLayouts.DEFAULT_BLEND_HEX)
        ByteBuffer.wrap(expected).order(ByteOrder.LITTLE_ENDIAN).putInt(4, 1)
        assertArrayEquals(expected, XmpCanonical.decodeBlob(ModuleLayouts.defaultBlendHex("highlights")))
        assertArrayEquals(expected, XmpCanonical.decodeBlob(ModuleLayouts.defaultBlendHex("highlights", sceneReferred = false)))
    }

    @Test
    fun rawOffersEveryMethodAndDesktopVisibility() {
        val m = raw()
        assertTrue(m.panel().available)
        assertTrue(m.panel().on)
        assertEquals(emptySet<Int>(), m.hidden())
        assertEquals(listOf("hlMode", "hlClip"), m.visible())
        assertEquals(EditOutcome.APPLIED, m.set("hlMode", 4f))
        assertEquals(listOf("hlMode", "hlClip", "hlCombine", "hlCandidating", "hlRecovery"), m.visible())
        assertEquals(EditOutcome.APPLIED, m.set("hlRecovery", 5f))
        assertEquals(
            listOf("hlMode", "hlClip", "hlCombine", "hlCandidating", "hlRecovery", "hlStrength", "hlNoise"), m.visible(),
        )
        assertEquals(EditOutcome.APPLIED, m.set("hlMode", 3f))
        assertEquals(listOf("hlMode", "hlClip", "hlNoise", "hlIterations", "hlSolidColor", "hlScales"), m.visible())
        assertEquals(EditOutcome.APPLIED, m.set("hlClip", 0.8f))
        assertEquals(listOf("highlights"), m.session.edits.map { it.operation })
        val p = ByteBuffer.wrap(m.session.edits.single().params).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(3, p.getInt(0))
        assertEquals(0.8f, p.getFloat(16), 0f)
        assertEquals(5, p.getInt(40))
    }

    @Test
    fun xTransHasNoGuidedLaplacians() {
        assertTrue(DarkroomModel.isXTrans("DSCF0001.RAF"))
        assertFalse(DarkroomModel.isXTrans("IMG_1.CR2"))
        val m = raw()
        m.xTrans = true
        assertEquals(setOf(ModuleLayouts.HL_LAPLACIAN_MODE), m.hidden())
        assertEquals(EditOutcome.OUT_OF_RANGE, m.set("hlMode", 3f))
        assertEquals(EditOutcome.APPLIED, m.set("hlMode", 4f))
    }

    @Test
    fun jpegOnlyClipsAndAddsANewInstanceThatValidates() {
        val m = jpeg()
        val panel = m.panel()
        assertTrue(panel.available)
        assertFalse(panel.on)
        assertEquals(listOf(DarkroomModel.NOTE_HIGHLIGHTS_NON_RAW), panel.notes)
        assertEquals(setOf(5, 1, 4, 3, 2), m.hidden())
        assertEquals(listOf("hlMode", "hlClip"), m.visible())
        assertEquals(EditOutcome.OUT_OF_RANGE, m.set("hlMode", 5f))
        assertEquals(EditOutcome.APPLIED, m.set("hlClip", 0.8f))
        assertTrue(m.panel().on)
        val edit = m.session.edits.single()
        val created = TestXmp.build(
            items = listOf(TestXmp.localContrastItem(0.25f), TestXmp.newInstanceItem("highlights", edit.params, 4)),
            currentHash = TestXmp.HASH_B,
        )
        assertEquals(SidecarValidation.Accepted, SidecarValidator.validate(m.session.opened.bytes, created, m.session.edits))
        val labBlend = TestXmp.build(
            items = listOf(
                TestXmp.localContrastItem(0.25f),
                TestXmp.Item("highlights", 0, XmpCanonical.hex(edit.params), modversion = 4),
            ),
            currentHash = TestXmp.HASH_B,
        )
        assertFalse(SidecarValidator.validate(m.session.opened.bytes, labBlend, m.session.edits) is SidecarValidation.Accepted)
    }

    @Test
    fun aRawWithoutHighlightsCannotAddIt() {
        val m = DarkroomModel(EditSession(openedOf(TestXmp.build(items = listOf(TestXmp.exposureItem(0f))))))
        assertFalse(m.panel().available)
        assertEquals(EditOutcome.NO_SUCH_INSTANCE, m.set("hlClip", 0.8f))
    }
}
