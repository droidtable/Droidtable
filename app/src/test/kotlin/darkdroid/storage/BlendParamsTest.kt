// SPDX-License-Identifier: GPL-3.0-or-later
package darkdroid.storage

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
}
