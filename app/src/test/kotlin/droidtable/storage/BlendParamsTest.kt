// SPDX-License-Identifier: GPL-3.0-or-later
package droidtable.storage

import java.io.File
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * The M0 blend-params model (Roadmap_mask.md): the pinned 420-byte `dt_develop_blend_params_t`
 * layout of darktable 5.6.2 (`src/develop/blend.h:180-222`), against the app's dumped default blend
 * and the real sidecars under `docs/` (git-ignored, skipped when absent).
 */
class BlendParamsTest {
    private val docs = generateSequence(File("").absoluteFile) { it.parentFile }
        .map { File(it, "docs") }.firstOrNull { File(it, "IMG_7894.CR2.xmp").isFile }

    private fun fixture(name: String): ByteArray = File(docs, name).readBytes()

    private fun parse(hex: String) = BlendParams.parse(XmpCanonical.decodeBlob(hex))

    @Test
    fun pinnedLayoutIs420BytesAtVersion14() {
        assertEquals(420, BlendParams.SIZE)
        assertEquals(14, BlendParams.VERSION)
        assertEquals(BlendParams.SIZE, XmpCanonical.decodeBlob(ModuleLayouts.DEFAULT_BLEND_HEX).size)
    }

    @Test(expected = XmpFormatException::class)
    fun wrongSizeIsRejected() {
        BlendParams.parse(ByteArray(419))
    }

    @Test
    fun defaultBlendDecodesToDarktablesValues() {
        val b = parse(ModuleLayouts.DEFAULT_BLEND_HEX)
        assertEquals(MaskMode.DISABLED, b.maskMode)
        assertEquals(BlendColorspace.LAB, b.blendCst)
        assertEquals(0x18, b.blendMode) // DEVELOP_BLEND_NORMAL2
        assertEquals(0f, b.blendParameter, 0f)
        assertEquals(100f, b.opacity, 0f)
        assertEquals(0, b.maskCombine)
        assertEquals(0, b.maskId)
        assertEquals(0, b.blendif)
        assertEquals(0f, b.featheringRadius, 0f)
        assertEquals(5, b.featheringGuide) // DEVELOP_MASK_GUIDE_OUT_AFTER_BLUR
        assertEquals(0f, b.blurRadius, 0f)
        assertEquals(0f, b.contrast, 0f)
        assertEquals(0f, b.brightness, 0f)
        assertEquals(0f, b.details, 0f)
        assertEquals(1, b.featherVersion)
        assertEquals(64, b.blendifParameters.size)
        assertEquals(16, b.blendifBoostFactors.size)
        assertEquals(0f, b.blendifParameters[0], 0f)
        assertEquals(1f, b.blendifParameters[2], 0f)
        assertEquals("", b.rasterMaskSource)
        assertEquals(0, b.rasterMaskInstance)
        assertEquals(-1, b.rasterMaskId) // INVALID_MASKID
        assertEquals(0, b.rasterMaskInvert)
    }

    @Test
    fun perModuleDefaultBlendColorspaceFollowsTheWorkflow() {
        assertEquals(BlendColorspace.RGB_SCENE, parse(ModuleLayouts.defaultBlendHex("exposure", sceneReferred = true)).blendCst)
        assertEquals(BlendColorspace.RGB_DISPLAY, parse(ModuleLayouts.defaultBlendHex("exposure", sceneReferred = false)).blendCst)
        assertEquals(BlendColorspace.RAW, parse(ModuleLayouts.defaultBlendHex("highlights")).blendCst)
        assertEquals(BlendColorspace.NONE, parse(ModuleLayouts.defaultBlendHex("crop")).blendCst)
        // scene-referred RGB modules get darktable's default Jz/Cz boost factors
        val scene = parse(ModuleLayouts.defaultBlendHex("colorbalancergb", sceneReferred = true))
        assertEquals(-6.64385619f, scene.blendifBoostFactors[8], 1e-6f)
        assertEquals(-6.64385619f, scene.blendifBoostFactors[13], 1e-6f)
    }

    @Test
    fun fieldsAreMutableAndCopyIsIndependent() {
        val b = parse(ModuleLayouts.DEFAULT_BLEND_HEX)
        val c = b.copy()
        b.maskMode = MaskMode.ENABLED or MaskMode.MASK
        b.maskId = 1792591814
        b.blendif = 0x600
        b.opacity = 80f
        assertEquals(MaskMode.DISABLED, c.maskMode)
        assertEquals(0, c.maskId)
        assertEquals(100f, c.opacity, 0f)
        assertTrue(b.drawn)
        assertTrue(b.parametric == false)
        b.maskMode = MaskMode.ENABLED or MaskMode.MASK or MaskMode.CONDITIONAL
        assertTrue(b.parametric)
        assertArrayEquals(b.toByteArray(), b.copy().toByteArray())
        // and parse(copy) agrees field by field
        val again = BlendParams.parse(b.toByteArray())
        assertEquals(b.maskId, again.maskId)
        assertEquals(b.blendif, again.blendif)
        assertEquals(b.opacity, again.opacity, 0f)
    }

    @Test
    fun everyFixtureHistoryItemCarriesA420ByteVersion14Blend() {
        assumeTrue("docs/ fixtures not present", docs != null)
        for (name in listOf("IMG_7894.CR2.xmp", "IMG_8136.CR2.xmp", "sample1.cr2.xmp")) {
            val doc = XmpCanonical.parse(fixture(name))
            val dt = XmpCanonical.DT_NS
            val description = XmpCanonical.versionedDescription(doc)
            val seqs = description.getElementsByTagNameNS(XmpCanonical.RDF_NS, "Seq")
            val history = (0 until seqs.length).map { seqs.item(it) as org.w3c.dom.Element }
                .first { (it.parentNode as org.w3c.dom.Element).localName == "history" }
            var node = history.firstChild
            var count = 0
            while (node != null) {
                if (node is org.w3c.dom.Element) {
                    val version = node.getAttributeNS(dt, "blendop_version")
                    assertEquals("$name item ${node.getAttributeNS(dt, "num")}", "14", version)
                    val blend = BlendParams.parse(XmpCanonical.decodeBlob(node.getAttributeNS(dt, "blendop_params")))
                    assertEquals(420, blend.toByteArray().size)
                    count++
                }
                node = node.nextSibling
            }
            assertTrue("$name has history items", count > 0)
        }
    }

    @Test
    fun fixtureBlendValuesMatchTheMaskedInstances() {
        assumeTrue("docs/ fixtures not present", docs != null)
        val dt = XmpCanonical.DT_NS

        fun blendOf(xmp: ByteArray, op: String, priority: Int): BlendParams {
            val doc = XmpCanonical.parse(xmp)
            return Masks.maskState(doc, op, priority)!!.blend!!
        }

        val img7894 = fixture("IMG_7894.CR2.xmp")
        val exposure1 = blendOf(img7894, "exposure", 1)
        assertEquals(MaskMode.ENABLED or MaskMode.MASK or MaskMode.CONDITIONAL, exposure1.maskMode)
        assertEquals(BlendColorspace.RGB_SCENE, exposure1.blendCst)
        assertEquals(1792591814, exposure1.maskId)
        assertEquals(1, exposure1.blendif)
        assertEquals(100f, exposure1.opacity, 0f)
        assertEquals(MaskMode.DISABLED, blendOf(img7894, "exposure", 0).maskMode)

        // sample1: tone equalizer drawn+parametric; exposure instance 1 parametric-only (mask_id 0)
        val sample1 = fixture("sample1.cr2.xmp")
        val toneEqual = blendOf(sample1, "toneequal", 0)
        assertEquals(MaskMode.MASK_CONDITIONAL or MaskMode.ENABLED, toneEqual.maskMode)
        assertEquals(1794407226, toneEqual.maskId)
        val parametricOnly = blendOf(sample1, "exposure", 1)
        assertEquals(0, parametricOnly.maskId)
        assertEquals(0x400, parametricOnly.blendif)
        assertEquals(0x600, blendOf(sample1, "exposure", 2).blendif)

        // IMG_8136: three drawn exposure instances
        val img8136 = fixture("IMG_8136.CR2.xmp")
        assertEquals(1792589427, blendOf(img8136, "exposure", 1).maskId)
        assertEquals(MaskMode.ENABLED or MaskMode.MASK, blendOf(img8136, "exposure", 2).maskMode)
        assertEquals(1792589820, blendOf(img8136, "exposure", 3).maskId)
    }

    // ---- M4 (Roadmap_mask.md): parametric (blendif) accessors and channel tables ----

    @Test
    fun blendifRampPointsAreMutablePerChannelAndSlot() {
        val b = parse(ModuleLayouts.DEFAULT_BLEND_HEX)
        // darktable's default ramp of every channel is 0,0,1,1 (blend fully, _default_blendop_params)
        for (c in 0 until Blendif.SIZE) {
            assertEquals(0f, b.blendifParam(c, 0), 0f)
            assertEquals(0f, b.blendifParam(c, 1), 0f)
            assertEquals(1f, b.blendifParam(c, 2), 0f)
            assertEquals(1f, b.blendifParam(c, 3), 0f)
        }
        b.setBlendifParam(1, 2, 0.4f)
        b.setBlendifParam(1, 3, 7f) // coerced into 0..1 like the GUI slider
        assertEquals(0.4f, b.blendifParam(1, 2), 0f)
        assertEquals(1f, b.blendifParam(1, 3), 0f)
        // the array view agrees, and a parse round-trip keeps the values
        assertEquals(0.4f, b.blendifParameters[1 * 4 + 2], 0f)
        val again = BlendParams.parse(b.toByteArray())
        assertEquals(0.4f, again.blendifParam(1, 2), 0f)
        assertEquals(1f, again.blendifParam(1, 3), 0f)
    }

    @Test(expected = IllegalArgumentException::class)
    fun blendifParamRejectsAnOutOfRangeChannel() {
        parse(ModuleLayouts.DEFAULT_BLEND_HEX).blendifParam(Blendif.SIZE, 0)
    }

    @Test
    fun boostFactorsAreMutablePerChannel() {
        val b = parse(ModuleLayouts.DEFAULT_BLEND_HEX)
        assertEquals(0f, b.boostFactor(0), 0f)
        b.setBoostFactor(8, -6.64385619f) // the Jz/Cz scene-referred default (blend.c)
        assertEquals(-6.64385619f, b.boostFactor(8), 1e-6f)
        assertEquals(-6.64385619f, b.blendifBoostFactors[8], 1e-6f)
        assertEquals(-6.64385619f, BlendParams.parse(b.toByteArray()).boostFactor(8), 1e-6f)
    }

    @Test
    fun channelTablesFollowBlendGui() {
        // blend_gui.c's Lab_channels / rgb_channels / rgbj_channels
        val lab = Blendif.channelsFor(BlendColorspace.LAB)
        assertEquals(listOf("L", "a", "b", "C", "h"), lab.map { it.label })
        assertEquals(0 to 4, lab[0].inChannel to lab[0].outChannel)
        assertEquals(9 to 13, lab[4].inChannel to lab[4].outChannel)
        assertTrue(lab[0].boostEnabled)
        assertTrue(!lab[4].boostEnabled) // hue has no boost factor
        val rgb = Blendif.channelsFor(BlendColorspace.RGB_DISPLAY)
        assertEquals(listOf("g", "R", "G", "B", "H", "S", "L"), rgb.map { it.label })
        val scene = Blendif.channelsFor(BlendColorspace.RGB_SCENE)
        assertEquals(listOf("g", "R", "G", "B", "Jz", "Cz", "hz"), scene.map { it.label })
        assertEquals(Blendif.JZ_CZ_BOOST_OFFSET, scene[4].boostOffset, 0f)
        assertEquals(8 to 12, scene[4].inChannel to scene[4].outChannel)
        assertEquals(10 to 14, scene[6].paramChannel(0) to scene[6].paramChannel(1))
        // RAW and NONE have no blendif channels (blend_gui.c asserts there)
        assertTrue(Blendif.channelsFor(BlendColorspace.RAW).isEmpty())
        assertTrue(Blendif.channelsFor(BlendColorspace.NONE).isEmpty())
        // the default masks are the colorspace masks
        assertEquals(Blendif.LAB_MASK, Blendif.defaultMask(BlendColorspace.LAB))
        assertEquals(Blendif.RGB_MASK, Blendif.defaultMask(BlendColorspace.RGB_SCENE))
        assertEquals(0, Blendif.defaultMask(BlendColorspace.RAW))
        assertEquals(0f, Blendif.DEFAULT_RAMP[0], 0f)
        assertEquals(1f, Blendif.DEFAULT_RAMP[3], 0f)
        // each tab's display_channel (blend_gui.c channel tables, pixelpipe.h bits) for the 'c' channel view
        assertEquals(Blendif.DISP_L, lab[0].displayChannel)
        assertEquals(Blendif.DISP_a, lab[1].displayChannel)
        assertEquals(Blendif.DISP_b, lab[2].displayChannel)
        assertEquals(Blendif.DISP_LCH_C, lab[3].displayChannel)
        assertEquals(Blendif.DISP_LCH_h, lab[4].displayChannel)
        assertEquals(Blendif.DISP_GRAY, rgb[0].displayChannel)
        assertEquals(Blendif.DISP_R, rgb[1].displayChannel)
        assertEquals(Blendif.DISP_G, rgb[2].displayChannel)
        assertEquals(Blendif.DISP_B, rgb[3].displayChannel)
        assertEquals(Blendif.DISP_HSL_H, rgb[4].displayChannel)
        assertEquals(Blendif.DISP_HSL_S, rgb[5].displayChannel)
        assertEquals(Blendif.DISP_HSL_l, rgb[6].displayChannel)
        assertEquals(Blendif.DISP_Jz, scene[4].displayChannel)
        assertEquals(Blendif.DISP_Cz, scene[5].displayChannel)
        assertEquals(Blendif.DISP_hz, scene[6].displayChannel)
    }

    @Test
    fun channelGradientsFollowBlendGui() {
        // every channel's track gradient: opaque stops, sorted in 0..1, from 0 to 1
        for (cst in listOf(BlendColorspace.LAB, BlendColorspace.RGB_DISPLAY, BlendColorspace.RGB_SCENE)) {
            for (ch in Blendif.channelsFor(cst)) {
                val g = ch.gradient
                assertTrue(g.isNotEmpty())
                assertEquals(0f, g.first().first, 0f)
                assertEquals(1f, g.last().first, 0f)
                for (i in g.indices) {
                    assertTrue(g[i].first in 0f..1f)
                    if (i > 0) assertTrue(g[i].first > g[i - 1].first)
                    assertEquals(0xFF000000L, g[i].second and 0xFF000000L)
                }
            }
        }
        val lab = Blendif.channelsFor(BlendColorspace.LAB)
        // L -> _gradient_gray: black at 0, NEUTRAL_GRAY (0.5) at 1
        assertEquals(0xFF000000L, lab[0].gradient.first().second)
        assertEquals(0xFF7F7F7FL, lab[0].gradient.last().second)
        assertEquals(0xFF3F3F3FL, lab[0].gradient.first { it.first == 0.5f }.second)
        // C -> _gradient_chroma: NEUTRAL_GRAY at 0, half-magenta at 1
        assertEquals(0xFF7F7F7FL, lab[3].gradient.first().second)
        assertEquals(0xFF7F007FL, lab[3].gradient.last().second)
        // a -> _gradient_a's first colorstop (blend_gui.c)
        assertEquals(0xFF02BF8FL, lab[1].gradient.first().second)
        // H (HSL hue) -> _gradient_hsl_hue: yellow-green at 0.167
        val rgb = Blendif.channelsFor(BlendColorspace.RGB_DISPLAY)
        assertEquals(0xFFBFBF3FL, rgb[4].gradient.first { it.first == 0.167f }.second)
    }
}
