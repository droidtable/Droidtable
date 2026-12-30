// SPDX-License-Identifier: GPL-3.0-or-later
package droidtable.storage

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PasteHistoryTest {
    private val sourceItems = listOf(
        TestXmp.exposureItem(0.5f),
        TestXmp.localContrastItem(0.7f),
        TestXmp.Item("exposure", 1, TestXmp.floatBlob(28, 8, 2f), name = "second", modversion = 7),
    )
    private val destItems = listOf(
        TestXmp.exposureItem(0f),
        TestXmp.flipItem(1),
        TestXmp.Item("bilat", 0, TestXmp.floatBlob(20, 12, 0.3f), modversion = 3, enabled = false),
    )

    private fun source() = TestXmp.build(
        items = sourceItems, masks = listOf(0 to 21, 2 to 23),
        orderList = "exposure,0,bilat,0,exposure,1", currentHash = TestXmp.HASH_A,
    )

    private fun dest() = TestXmp.build(
        items = destItems, masks = listOf(1 to 31),
        orderList = "exposure,0,flip,0,bilat,0", rights = listOf("owner", "editor"),
        currentHash = TestXmp.HASH_B, extraDescriptionAttributes = TestXmp.derivedFrom("dest.cr2"),
    )

    private fun desc(bytes: ByteArray) = XmpCanonical.versionedDescription(XmpCanonical.parse(bytes))

    private fun historyOps(bytes: ByteArray) = SidecarModules.history(bytes).let { h ->
        h.items.map { it.operation to it.priority to it.enabled } to h.end
    }

    private fun maskNums(bytes: ByteArray): List<Int> {
        val d = desc(bytes)
        return d.getElementsByTagNameNS(XmpCanonical.RDF_NS, "li").let { lis ->
            (0 until lis.length).map { lis.item(it) as org.w3c.dom.Element }
                .filter { (it.parentNode as? org.w3c.dom.Element)?.parentNode?.let { p -> p.localName == "masks_history" } == true }
                .map { it.getAttributeNS(XmpCanonical.DT_NS, "mask_num").toInt() }
        }
    }

    @Test
    fun overwriteReplacesTheHistoryMasksAndOrderAndRenumbers() {
        val pasted = SidecarModules.pasteHistory(source(), dest(), PasteMode.OVERWRITE)!!
        val (ops, end) = historyOps(pasted)
        assertEquals(3, end)
        assertEquals(listOf("exposure" to 0 to true, "bilat" to 0 to true, "exposure" to 1 to true), ops)
        assertEquals(listOf(0, 1, 2), SidecarModules.history(pasted).items.map { it.num })
        // the source's masks follow their items' renumbering (0->0, 2->2 here)
        assertEquals(listOf(0, 2), maskNums(pasted))
        assertEquals("exposure,0,bilat,0,exposure,1", desc(pasted).getAttributeNS(XmpCanonical.DT_NS, "iop_order_list"))
        // a fresh 16-byte current-hash, not the source's or the destination's
        val hash = desc(pasted).getAttributeNS(XmpCanonical.DT_NS, "history_current_hash")
        assertEquals(32, hash.length)
        assertNotEquals(TestXmp.HASH_A, hash)
        assertNotEquals(TestXmp.HASH_B, hash)
        // everything outside the history differs from nothing: rating/rights/DerivedFrom stay the destination's
        assertEquals(listOf("owner", "editor"), desc(pasted).getElementsByTagNameNS("http://purl.org/dc/elements/1.1/", "rights")
            .let { r -> (0 until r.length).map { r.item(it) as org.w3c.dom.Element } }
            .flatMap { (0 until it.getElementsByTagNameNS(XmpCanonical.RDF_NS, "li").length).map { i -> it.getElementsByTagNameNS(XmpCanonical.RDF_NS, "li").item(i).textContent } })
    }

    @Test
    fun overwriteWithoutCopyOrderKeepsTheDestinationsOrderList() {
        val pasted = SidecarModules.pasteHistory(source(), dest(), PasteMode.OVERWRITE, copyOrder = false)!!
        assertEquals("exposure,0,flip,0,bilat,0", desc(pasted).getAttributeNS(XmpCanonical.DT_NS, "iop_order_list"))
    }

    @Test
    fun appendMergesPerInstanceWithTheSourceWinning() {
        val pasted = SidecarModules.pasteHistory(source(), dest(), PasteMode.APPEND)!!
        val h = SidecarModules.history(pasted)
        assertEquals(4, h.end)
        // the dest-only instance (flip p0) is kept; the source wins for exposure p0 and bilat p0 (the destination's
        // disabled bilat row is replaced by the source's enabled one) and adds its exposure p1
        assertEquals(
            listOf(
                "flip" to 0 to true,
                "exposure" to 0 to true, "bilat" to 0 to true, "exposure" to 1 to true,
            ),
            h.items.map { it.operation to it.priority to it.enabled },
        )
        assertEquals(listOf(0, 1, 2, 3), h.items.map { it.num })
        // the winning exposure item is the source's (0.5 EV), not the destination's 0
        assertEquals(0.5f, ModuleLayouts.read(ModuleLayouts.EXPOSURE, SidecarModules.activeInstance(pasted, "exposure", 0)!!.params), 0f)
        // masks: the destination's row remapped through the destination renumbering (old 1 -> new 0), then the
        // source's rows remapped through the source renumbering (old 0 -> 1, old 2 -> 3)
        assertEquals(listOf(0, 1, 3), maskNums(pasted))
        // the order list keeps the destination's entries and gains the source's exposure,1
        assertEquals(
            "exposure,0,flip,0,bilat,0,exposure,1",
            desc(pasted).getAttributeNS(XmpCanonical.DT_NS, "iop_order_list"),
        )
    }

    @Test
    fun appendWithoutNewMasksKeepsTheDestinationsMasksOnly() {
        val src = TestXmp.build(items = listOf(TestXmp.exposureItem(1f)))
        val pasted = SidecarModules.pasteHistory(src, dest(), PasteMode.APPEND)!!
        // the destination's mask row (old mask_num 1 = the flip item) follows the renumbering to its new slot 0
        assertEquals(listOf(0), maskNums(pasted))
    }

    @Test
    fun pasteNeedsAHistoryToCopyButAnEmptyDestinationIsFine() {
        val empty = TestXmp.build(items = emptyList())
        // nothing to copy from an empty history
        assertNull(SidecarModules.pasteHistory(empty, dest(), PasteMode.OVERWRITE))
        // onto an empty destination the overwrite just installs the source's stack
        val pasted = SidecarModules.pasteHistory(source(), empty, PasteMode.OVERWRITE)!!
        assertEquals(3, SidecarModules.history(pasted).end)
    }

    @Test
    fun pasteChangesOnlyTheHistoryMasksOrderAndHash() {
        val pasted = SidecarModules.pasteHistory(source(), dest(), PasteMode.OVERWRITE)!!
        val diffs = XmpCanonical.differences(XmpCanonical.canonical(XmpCanonical.parse(dest())), XmpCanonical.canonical(XmpCanonical.parse(pasted)))
        assertTrue(diffs.isNotEmpty())
        assertTrue(diffs.all {
            it.contains("history") || it.contains("masks_history") || it.contains("iop_order_list") ||
                it.contains("history_end") || it.contains("history_current_hash")
        })
    }

    @Test
    fun theValidatorAcceptsExactlyTheRecomputedPaste() {
        val src = source()
        val dst = dest()
        val staged = SidecarModules.pasteHistory(src, dst, PasteMode.APPEND)!!
        assertEquals(SidecarValidation.Accepted, SidecarValidator.validatePaste(dst, staged, src, PasteMode.APPEND))
        // a staged file with one more change is rejected
        val tampered = SidecarModules.pasteHistory(src, dst, PasteMode.OVERWRITE)!!
        val rejected = SidecarValidator.validatePaste(dst, tampered, src, PasteMode.APPEND)
        assertTrue(rejected is SidecarValidation.Rejected)
        assertEquals(RejectReason.UNAPPROVED_CHANGE, (rejected as SidecarValidation.Rejected).reason)
    }
}
