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
}
