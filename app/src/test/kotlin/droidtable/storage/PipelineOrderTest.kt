// SPDX-License-Identifier: GPL-3.0-or-later
package droidtable.storage

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PipelineOrderTest {
    private fun sorted(positions: Map<String, Int>) = positions.entries.sortedBy { it.value }.map { it.key }

    // darktable 5.6.2 iop_order.c v50_order / v30_order / v50_jpg_order reduced to the editable operations
    private val v50 = listOf(
        "rawprepare", "temperature", "rasterfile", "highlights", "cacorrect", "hotpixels", "demosaic", "denoiseprofile",
        "lens", "cacorrectrgb", "hazeremoval", "ashift", "flip", "enlargecanvas", "retouch", "exposure", "toneequal", "crop",
        "graduatednd", "colorin", "channelmixerrgb", "diffuse", "censorize", "blurs", "primaries", "nlmeans", "atrous",
        "sharpen", "colorharmonizer", "colorequal", "colorbalancergb", "rgbcurve", "rgblevels", "sigmoid", "agx", "filmicrgb",
        "bilat", "bloom", "grain",
        "vignette", "colorout", "borders",
    )
    // v50_jpg_order: colorin right after demosaic
    private val v50Jpg = v50.filter { it != "colorin" }.toMutableList().apply { add(indexOf("demosaic") + 1, "colorin") }
    // v30_jpg_order: like v5.0 JPG with agx before sigmoid
    private val v30Jpg = v50Jpg.map { if (it == "sigmoid") "agx" else if (it == "agx") "sigmoid" else it }

    @Test
    fun theBuiltInOrdersAreDarktables() {
        assertEquals(
            listOf(
                "rawprepare", "temperature", "rasterfile", "highlights", "cacorrect", "hotpixels", "demosaic", "denoiseprofile",
                "exposure", "retouch", "lens", "cacorrectrgb", "ashift", "flip", "enlargecanvas", "toneequal", "crop",
                "graduatednd", "hazeremoval", "colorin", "channelmixerrgb", "diffuse", "censorize", "blurs", "primaries",
                "colorharmonizer", "colorequal", "colorbalancergb", "bloom", "nlmeans", "atrous", "bilat", "sigmoid", "agx",
                "filmicrgb", "rgblevels", "rgbcurve", "sharpen", "grain", "colorout", "vignette", "borders",
            ),
            sorted(PipelineOrder.positions(PipelineOrder.LEGACY, null, false)),
        )
        listOf(PipelineOrder.V30, PipelineOrder.V50).forEach {
            assertEquals(v50, sorted(PipelineOrder.positions(it, null, true)))
        }
        assertEquals(v50Jpg, sorted(PipelineOrder.positions(PipelineOrder.V50_JPG, null, true)))
        assertEquals(v30Jpg, sorted(PipelineOrder.positions(PipelineOrder.V30_JPG, null, true)))
    }

    @Test
    fun everyEditableOperationHasAPlaceInEveryBuiltInOrder() {
        // a missing one had no position: rasterfile was never offered as a raster-mask source
        (PipelineOrder.LEGACY..PipelineOrder.V50_JPG).forEach { version ->
            assertEquals(
                "version $version", droidtable.engine.EngineProtocol.EDITABLE_OPERATIONS.toSet(),
                PipelineOrder.builtIn(version)!!.toSet(),
            )
        }
    }

    @Test
    fun aMissingOrUnknownVersionUsesDarktablesDefaultForTheWorkflow() {
        assertEquals(v50, sorted(PipelineOrder.positions(null, null, false)))
        assertEquals(PipelineOrder.builtIn(PipelineOrder.LEGACY), sorted(PipelineOrder.positions(null, null, true)))
        assertEquals(v50, sorted(PipelineOrder.positions(9, null, false)))
        // a custom order without its list
        assertEquals(v50, sorted(PipelineOrder.positions(PipelineOrder.CUSTOM, null, false)))
    }

    @Test
    fun aCustomOrderFollowsItsListAndPutsMissingOperationsFirst() {
        val list = "rawprepare,0,temperature,0,highlights,0,sharpen,0,exposure,0,sharpen,1,flip,0,crop,0,colorbalancergb,0,bilat,0"
        assertEquals(
            listOf(
                "rasterfile", "cacorrect", "hotpixels", "demosaic", "denoiseprofile", "lens", "cacorrectrgb", "hazeremoval",
                "ashift", "enlargecanvas", "retouch", "toneequal", "graduatednd", "colorin", "channelmixerrgb", "diffuse",
                "censorize", "blurs", "primaries", "nlmeans", "atrous", "colorharmonizer", "colorequal", "rgbcurve", "rgblevels",
                "sigmoid", "agx",
                "filmicrgb", "bloom", "grain", "vignette", "colorout", "borders", "rawprepare", "temperature", "highlights",
                "sharpen", "exposure", "flip", "crop", "colorbalancergb", "bilat",
            ),
            sorted(PipelineOrder.positions(PipelineOrder.CUSTOM, list, false)).filter { it in v50 },
        )
        val missing = sorted(PipelineOrder.positions(PipelineOrder.CUSTOM, "rawprepare,0", false))
        // the operations the list lacks run before its rawprepare, in v5.0 order
        assertEquals(v50.filter { it != "rawprepare" } + "rawprepare", missing.filter { it in v50 })
    }

    @Test
    fun theOrderIsReadFromTheSidecar() {
        assertEquals(PipelineOrder.builtIn(PipelineOrder.LEGACY), sorted(PipelineOrder.of(TestXmp.build(orderVersion = "1"), false)).filter { it in v50 })
        assertEquals(v50, sorted(PipelineOrder.of(TestXmp.build(orderVersion = null), false)))
        assertEquals(v50, sorted(PipelineOrder.of("not xml".toByteArray(), false)))
        val custom = TestXmp.build(orderVersion = "0", extraDescriptionAttributes = "darktable:iop_order_list=\"bilat,0,exposure,0\"")
        val positions = PipelineOrder.of(custom, false)
        assertTrue(positions.getValue("bilat") < positions.getValue("exposure"))
    }
}
