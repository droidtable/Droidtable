// SPDX-License-Identifier: GPL-3.0-or-later
package droidtable.ui

import droidtable.engine.EngineProtocol
import droidtable.storage.EditOutcome
import droidtable.storage.EditSession
import droidtable.storage.ModuleLayouts
import droidtable.storage.SidecarValidation
import droidtable.storage.SidecarValidator
import droidtable.storage.TestXmp
import droidtable.storage.XmpCanonical
import droidtable.storage.openedOf
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DenoiseprofileTest {
    private fun model(raw: Boolean = true) =
        DarkroomModel(EditSession(openedOf(TestXmp.build(items = listOf(TestXmp.exposureItem(0.5f)))), raw = raw))

    private fun DarkroomModel.panel() = panels().single { it.id == DarkroomModel.DENOISEPROFILE }
    private fun DarkroomModel.visible() = panel().sliders.filter { it.visible }.map { it.field.id }

    private val toggles = listOf("dnWbAdaptiveAnscombe", "dnFixAnscombeAndNlmeansNorm", "dnUseNewVst", "dnCompensateHilitePres")

    @Test
    fun denoiseprofileIsAnEditableOperationOfTheDarkroom() {
        assertTrue("denoiseprofile" in EngineProtocol.EDITABLE_OPERATIONS)
        assertTrue(ModuleLayouts.canAddAbsent("denoiseprofile"))
        assertEquals(14, ModuleLayouts.DENOISEPROFILE.size)
    }

    @Test
    fun layoutMatchesThePinnedNativeStruct() {
        // darktable 5.6.2 denoiseprofile.c dt_iop_denoiseprofile_params_t: v12, 416 bytes; every offset verified
        // against the decoded denoiseprofile item of docs/IMG_8136.CR2.xmp
        val dn = ModuleLayouts.DENOISEPROFILE
        assertTrue(dn.all { it.operation == "denoiseprofile" && it.modversion == 12 && it.size == 416 })
        assertEquals(
            listOf(56, 8, 28, 12, 16, 0, 4, 20, 24, 408, 396, 400, 404, 412),
            dn.map { it.offset },
        )
        val d = ModuleLayouts.defaultParams("denoiseprofile")!!
        assertEquals(416, d.size)
        fun floatAt(offset: Int) = ByteBuffer.wrap(d).order(ByteOrder.LITTLE_ENDIAN).getFloat(offset)
        // write/read round-trips at a few offsets
        assertEquals(2f, ModuleLayouts.read(ModuleLayouts.DN_STRENGTH, ModuleLayouts.write(ModuleLayouts.DN_STRENGTH, d, 2f)), 0f)
        assertEquals(2f, floatAt(0).let { ModuleLayouts.read(ModuleLayouts.DN_RADIUS, ModuleLayouts.write(ModuleLayouts.DN_RADIUS, d, 2f)) }, 0f)
        assertEquals(0, ByteBuffer.wrap(ModuleLayouts.write(ModuleLayouts.DN_WB_ADAPTIVE, d, 0f)).order(ByteOrder.LITTLE_ENDIAN).getInt(396))
        assertEquals(4, ByteBuffer.wrap(ModuleLayouts.write(ModuleLayouts.DN_MODE, d, 4f)).order(ByteOrder.LITTLE_ENDIAN).getInt(56)) // wavelets auto
        assertEquals(0.5f, floatAt(228), 0f) // y[0][0]
        assertEquals(1f, floatAt(60 + 6 * 4), 0f) // x[0][6] = 6/6
    }

    @Test
    fun defaultsMatchDesktop() {
        // darktable 5.6.2 init_presets/introspection defaults (image-independent: a[0] = -1 autodetects the noise
        // profile from the EXIF, so the module can also be added to a RAW without an instance)
        val d = ModuleLayouts.defaultParams("denoiseprofile")!!
        fun f(offset: Int) = ByteBuffer.wrap(d).order(ByteOrder.LITTLE_ENDIAN).getFloat(offset)
        fun i(offset: Int) = ByteBuffer.wrap(d).order(ByteOrder.LITTLE_ENDIAN).getInt(offset)
        assertEquals(1f, f(0), 0f) // radius
        assertEquals(7f, f(4), 0f) // nbhood
        assertEquals(1f, f(8), 0f) // strength
        assertEquals(1f, f(12), 0f) // shadows
        assertEquals(0f, f(16), 0f) // bias
        assertEquals(0f, f(20), 0f) // scattering
        assertEquals(0.1f, f(24), 0f) // central_pixel_weight
        assertEquals(1f, f(28), 0f) // overshooting
        assertEquals(-1f, f(32), 0f) // a[0]: autodetect
        assertEquals(1, i(56)) // mode: wavelets
        assertEquals(1, i(396)) // wb_adaptive_anscombe
        assertEquals(1, i(400)) // fix_anscombe_and_nlmeans_norm
        assertEquals(1, i(404)) // use_new_vst
        assertEquals(1, i(408)) // wavelet_color_mode: Y0U0V0
        assertEquals(1, i(412)) // compensate_hilite_pres
    }

    @Test
    fun theModeComboboxListsDartablesEnumInDeclarationOrder() {
        assertEquals(
            listOf("non-local means", "non-local means auto", "wavelets", "wavelets auto", "compute variance"),
            ModuleLayouts.DN_MODE.choices,
        )
        assertEquals(listOf(0, 3, 1, 4, 2), ModuleLayouts.DN_MODE.values)
        assertEquals(1f, ModuleLayouts.DN_MODE.neutral, 0f) // wavelets is the default
        assertEquals(4, ModuleLayouts.DN_MODE.coerceChoice(3.6f)) // nearest enum value: wavelets auto
        assertEquals(listOf("RGB", "Y0U0V0"), ModuleLayouts.DN_WAVELET_COLOR_MODE.choices)
    }

    @Test
    fun slidersFollowTheModeLikeDesktopsGuiUpdate() {
        val m = model()
        // default mode wavelets (1, manual): strength, preserve shadows, bias correction, color mode and the toggles
        assertEquals(listOf("dnMode", "dnStrength", "dnShadows", "dnBias", "dnWaveletColorMode") + toggles, m.visible())
        // non-local means, manual (0): patch size, search radius, scattering, central pixel weight, shadows, bias
        assertEquals(EditOutcome.APPLIED, m.set("dnMode", 0f))
        assertEquals(
            listOf("dnMode", "dnStrength", "dnShadows", "dnBias", "dnRadius", "dnNbhood", "dnScattering", "dnCentralPixelWeight") + toggles,
            m.visible(),
        )
        // non-local means auto (3): overshooting and central pixel weight instead of the manual sliders
        assertEquals(EditOutcome.APPLIED, m.set("dnMode", 3f))
        assertEquals(listOf("dnMode", "dnStrength", "dnOvershooting", "dnCentralPixelWeight") + toggles, m.visible())
        // wavelets auto (4): overshooting, color mode
        assertEquals(EditOutcome.APPLIED, m.set("dnMode", 4f))
        assertEquals(listOf("dnMode", "dnStrength", "dnOvershooting", "dnWaveletColorMode") + toggles, m.visible())
        // compute variance (2): only the common controls
        assertEquals(EditOutcome.APPLIED, m.set("dnMode", 2f))
        assertEquals(listOf("dnMode", "dnStrength") + toggles, m.visible())
    }

    @Test
    fun defaultBlendIsRgbLikeDesktopsWrittenSidecars() {
        // docs/IMG_8136.CR2.xmp's denoiseprofile item carries blend colorspace 4 (RGB scene)
        val expected = XmpCanonical.decodeBlob(ModuleLayouts.DEFAULT_BLEND_HEX)
        val buffer = ByteBuffer.wrap(expected).order(ByteOrder.LITTLE_ENDIAN)
        buffer.putInt(4, 4)
        // darktable blend.c: default Jz/Cz input/output boost factors in scene RGB
        listOf(356, 360, 372, 376).forEach { buffer.putFloat(it, -6.64385619f) }
        assertArrayEquals(expected, XmpCanonical.decodeBlob(ModuleLayouts.defaultBlendHex("denoiseprofile")))
        buffer.putInt(4, 3)
        listOf(356, 360, 372, 376).forEach { buffer.putFloat(it, 0f) }
        assertArrayEquals(expected, XmpCanonical.decodeBlob(ModuleLayouts.defaultBlendHex("denoiseprofile", sceneReferred = false)))
    }

    @Test
    fun anEditProducesAValidatorAcceptedNewInstance() {
        val m = model()
        assertEquals(EditOutcome.APPLIED, m.set("dnStrength", 2f))
        assertEquals(EditOutcome.APPLIED, m.set("dnMode", 0f))
        val edits = m.session.edits
        assertEquals(listOf("denoiseprofile"), edits.map { it.operation })
        var items = listOf(TestXmp.exposureItem(0.5f))
        for (e in edits) items = items + TestXmp.newInstanceItem(e.operation, e.params, 12)
        val staged = TestXmp.build(items = items, currentHash = TestXmp.HASH_B)
        assertEquals(SidecarValidation.Accepted, SidecarValidator.validate(TestXmp.build(items = listOf(TestXmp.exposureItem(0.5f))), staged, edits))
    }

    @Test
    fun thePreviewRendersTheEditedCurveWithoutApplyingIt() {
        val m = model()
        assertEquals(EditOutcome.APPLIED, m.set("dnMode", 1f)) // the editor opens only in a wavelet mode
        val before = m.session.edits.map { it.operation to it.params.toList() }
        val editor = m.openDenoiseEditor(DarkroomModel.DENOISEPROFILE)!!
        // unchanged curve: the preview renders exactly the pending edits
        assertEquals(before, m.denoisePreviewEdits(editor).map { it.operation to it.params.toList() })
        // a drag paints the curve with the gaussian brush
        editor.press(0.5f, 0.5f)
        editor.drag(0.5f, 0.9f)
        editor.release()
        val edits = m.denoisePreviewEdits(editor)
        val dn = edits.single { it.operation == "denoiseprofile" }
        assertTrue(dn.enabled)
        assertArrayEquals(editor.params(), dn.params)
        // nothing reached the session: its edits are unchanged
        assertEquals(before, m.session.edits.map { it.operation to it.params.toList() })
    }
}
