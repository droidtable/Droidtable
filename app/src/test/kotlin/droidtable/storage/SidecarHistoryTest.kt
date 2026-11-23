// SPDX-License-Identifier: GPL-3.0-or-later
package droidtable.storage

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SidecarHistoryTest {
    private val items = listOf(
        TestXmp.exposureItem(0f),
        TestXmp.localContrastItem(0.5f),
        TestXmp.Item("exposure", 1, TestXmp.floatBlob(28, 8, 1f), name = "second", modversion = 7),
        TestXmp.Item("bilat", 0, TestXmp.floatBlob(20, 12, 0.7f), modversion = 3, enabled = false),
    )

    @Test
    fun historyReadsAllItemsAndTheEnd() {
        val h = SidecarModules.history(TestXmp.build(items = items))
        assertEquals(4, h.end)
        assertEquals(4, h.items.size)
        assertEquals(listOf("exposure", "bilat", "exposure", "bilat"), h.items.map { it.operation })
        assertEquals(listOf(0, 0, 1, 0), h.items.map { it.priority })
        assertEquals(listOf(0, 1, 2, 3), h.items.map { it.num })
        assertEquals("second", h.items[2].name)
        assertEquals(listOf(true, true, true, false), h.items.map { it.enabled })
        assertEquals(listOf(7, 3, 7, 3), h.items.map { it.modversion })
    }

    @Test
    fun historyEndCanBeBelowTheItemCount() {
        val h = SidecarModules.history(TestXmp.build(items = items, historyEnd = 2))
        assertEquals(2, h.end)
        assertEquals(4, h.items.size)
    }

    @Test
    fun truncateDropsLaterItemsSetsTheEndAndRemovesTheirMasks() {
        val xmp = TestXmp.build(items = items, masks = listOf(0 to 11, 2 to 12, 3 to 13))
        val truncated = SidecarModules.truncateHistory(xmp, 2)!!
        val h = SidecarModules.history(truncated)
        assertEquals(2, h.end)
        assertEquals(2, h.items.size)
        assertEquals(listOf("exposure", "bilat"), h.items.map { it.operation })
        // the masks of the removed items (mask_num >= 2) are gone, the rest stays
        val masks = XmpCanonical.versionedDescription(XmpCanonical.parse(truncated))
            .getElementsByTagNameNS(XmpCanonical.RDF_NS, "li").let { lis ->
                (0 until lis.length).map { lis.item(it) as org.w3c.dom.Element }
                    .filter { (it.parentNode as? org.w3c.dom.Element)?.parentNode?.let { p -> p.localName == "masks_history" } == true }
                    .map { it.getAttributeNS(XmpCanonical.DT_NS, "mask_num").toInt() }
            }
        assertEquals(listOf(0), masks)
        // the truncated file still resolves instances like darktable
        assertEquals(0f, ModuleLayouts.read(ModuleLayouts.EXPOSURE, SidecarModules.activeInstance(truncated, "exposure", 0)!!.params), 0f)
        assertNull(SidecarModules.activeInstance(truncated, "exposure", 1))
    }

    @Test
    fun truncateToTheCurrentEndKeepsEverything() {
        val xmp = TestXmp.build(items = items, historyEnd = 3)
        val h = SidecarModules.truncateHistory(xmp, 3)!!
        val parsed = SidecarModules.history(h)
        assertEquals(3, parsed.end)
        assertEquals(3, parsed.items.size)
    }

    @Test
    fun truncateRefusesOutOfRangeAndForwardSteps() {
        val xmp = TestXmp.build(items = items, historyEnd = 2)
        assertNull(SidecarModules.truncateHistory(xmp, -1))
        assertNull(SidecarModules.truncateHistory(xmp, 5))
        assertNull(SidecarModules.truncateHistory(xmp, 3)) // beyond history_end
    }

    @Test
    fun truncationKeepsTheRestOfTheSidecarSemantically() {
        val xmp = TestXmp.build(items = items, masks = listOf(1 to 11), rights = listOf("owner"))
        val truncated = SidecarModules.truncateHistory(xmp, 1)!!
        val before = XmpCanonical.canonical(XmpCanonical.parse(xmp))
        val after = XmpCanonical.canonical(XmpCanonical.parse(truncated))
        // only the history stack, its end and the mask list may differ
        val diffs = XmpCanonical.differences(before, after)
        assertTrue(diffs.isNotEmpty())
        assertTrue(diffs.all { it.contains("history") || it.contains("masks_history") })
    }

    // exposure p0, bilat p0, exposure p1 twice (the second wins), bilat p0 again switched off (wins)
    private val dupItems = listOf(
        TestXmp.exposureItem(0f),
        TestXmp.localContrastItem(0.5f),
        TestXmp.Item("exposure", 1, TestXmp.floatBlob(28, 8, 1f), name = "second", modversion = 7),
        TestXmp.Item("exposure", 1, TestXmp.floatBlob(28, 8, 2f), name = "second", modversion = 7),
        TestXmp.Item("bilat", 0, TestXmp.floatBlob(20, 12, 0.7f), modversion = 3, enabled = false),
    )

    private fun historyLis(bytes: ByteArray): List<org.w3c.dom.Element> {
        val desc = XmpCanonical.versionedDescription(XmpCanonical.parse(bytes))
        return desc.getElementsByTagNameNS(XmpCanonical.RDF_NS, "li").let { lis ->
            (0 until lis.length).map { lis.item(it) as org.w3c.dom.Element }
                .filter { (it.parentNode as? org.w3c.dom.Element)?.parentNode?.localName == "history" }
        }
    }

    private fun maskLis(bytes: ByteArray): List<org.w3c.dom.Element> {
        val desc = XmpCanonical.versionedDescription(XmpCanonical.parse(bytes))
        return desc.getElementsByTagNameNS(XmpCanonical.RDF_NS, "li").let { lis ->
            (0 until lis.length).map { lis.item(it) as org.w3c.dom.Element }
                .filter { (it.parentNode as? org.w3c.dom.Element)?.parentNode?.localName == "masks_history" }
        }
    }

    @Test
    fun compressKeepsOnlyTheLastItemPerInstanceAndRenumbers() {
        val xmp = TestXmp.build(items = dupItems)
        val c = SidecarModules.compressHistory(xmp)!!
        val h = SidecarModules.history(c)
        assertEquals(3, h.end)
        assertEquals(3, h.items.size)
        assertEquals(listOf("exposure", "exposure", "bilat"), h.items.map { it.operation })
        assertEquals(listOf(0, 1, 0), h.items.map { it.priority })
        assertEquals(listOf(0, 1, 2), h.items.map { it.num })
        assertEquals(listOf(true, true, false), h.items.map { it.enabled })
        // the last item of each instance still wins, exactly as before the compression
        assertEquals(2f, ModuleLayouts.read(ModuleLayouts.EXPOSURE, SidecarModules.activeInstance(c, "exposure", 1)!!.params), 0f)
        assertEquals(2f, ModuleLayouts.read(ModuleLayouts.EXPOSURE, SidecarModules.activeInstance(xmp, "exposure", 1)!!.params), 0f)
        assertEquals(0f, ModuleLayouts.read(ModuleLayouts.EXPOSURE, SidecarModules.activeInstance(c, "exposure", 0)!!.params), 0f)
        assertTrue(SidecarModules.instanceState(c, "bilat", 0) is InstanceState.Disabled)
    }

    @Test
    fun compressIsNullWithoutDuplicatesOrWhenHistoryEndIsMidStack() {
        // one item per instance, no masks, no mask manager: nothing to compress
        assertNull(SidecarModules.compressHistory(TestXmp.build(items = listOf(TestXmp.exposureItem(0f), TestXmp.localContrastItem(0.5f)))))
        assertNull(SidecarModules.compressHistory(TestXmp.build(items = dupItems, historyEnd = 3)))
        assertNull(SidecarModules.compressHistory(TestXmp.build(items = emptyList(), historyEnd = 0)))
    }

    @Test
    fun compressRemovesMaskManagerEntriesAndReownsMasksToASlot0Manager() {
        val manager = TestXmp.Item("mask_manager", 0, "00000000", modversion = 2, enabled = false, blend = "aabb")
        val xmp = TestXmp.build(items = dupItems + manager, masks = listOf(0 to 11, 2 to 12, 3 to 13, 4 to 14))
        val c = SidecarModules.compressHistory(xmp)!!
        val h = SidecarModules.history(c)
        assertEquals(4, h.end) // the slot-0 manager plus the three kept items
        assertEquals("mask_manager", h.items.first().operation)
        assertEquals(0, h.items.first().num)
        assertEquals(false, h.items.first().enabled)
        // the manager row is cloned, keeping its params and blend blob
        val first = historyLis(c).first()
        assertEquals("00000000", first.getAttributeNS(XmpCanonical.DT_NS, "params"))
        assertEquals("aabb", first.getAttributeNS(XmpCanonical.DT_NS, "blendop_params"))
        // only the last mask snapshot survives, re-owned to num 0
        val masks = maskLis(c)
        assertEquals(listOf(14), masks.map { it.getAttributeNS(XmpCanonical.DT_NS, "mask_id").toInt() })
        assertEquals(listOf("0"), masks.map { it.getAttributeNS(XmpCanonical.DT_NS, "mask_num") })
    }

    @Test
    fun compressSynthesizesAMaskManagerWhenNoneExists() {
        val xmp = TestXmp.build(items = dupItems, masks = listOf(1 to 21, 3 to 22))
        val c = SidecarModules.compressHistory(xmp)!!
        val first = historyLis(c).first()
        assertEquals("mask_manager", first.getAttributeNS(XmpCanonical.DT_NS, "operation"))
        assertEquals("2", first.getAttributeNS(XmpCanonical.DT_NS, "modversion"))
        assertEquals("00000000", first.getAttributeNS(XmpCanonical.DT_NS, "params"))
        assertEquals("14", first.getAttributeNS(XmpCanonical.DT_NS, "blendop_version"))
        // the default blend blob at version 14 (420 bytes, colorspace "none")
        assertEquals(BlendParams.SIZE, XmpCanonical.decodeBlob(first.getAttributeNS(XmpCanonical.DT_NS, "blendop_params")).size)
        val masks = maskLis(c)
        assertEquals(listOf(22), masks.map { it.getAttributeNS(XmpCanonical.DT_NS, "mask_id").toInt() })
        assertEquals(listOf("0"), masks.map { it.getAttributeNS(XmpCanonical.DT_NS, "mask_num") })
        assertEquals(4, SidecarModules.history(c).end)
    }

    @Test
    fun compressRemovesAMaskManagerWhenNoMasksRemain() {
        val manager = TestXmp.Item("mask_manager", 0, "00000000", modversion = 2, enabled = false)
        val xmp = TestXmp.build(items = dupItems + manager)
        val c = SidecarModules.compressHistory(xmp)!!
        assertEquals(listOf("exposure", "exposure", "bilat"), SidecarModules.history(c).items.map { it.operation })
    }

    @Test
    fun compressionKeepsTheRestOfTheSidecarSemantically() {
        val xmp = TestXmp.build(items = dupItems, masks = listOf(1 to 11, 4 to 12), rights = listOf("owner"))
        val c = SidecarModules.compressHistory(xmp)!!
        val diffs = XmpCanonical.differences(
            XmpCanonical.canonical(XmpCanonical.parse(xmp)),
            XmpCanonical.canonical(XmpCanonical.parse(c)),
        )
        assertTrue(diffs.isNotEmpty())
        assertTrue(diffs.all { it.contains("history") || it.contains("masks_history") })
    }
}
