// SPDX-License-Identifier: GPL-3.0-or-later
package droidtable.storage

import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.w3c.dom.Document
import org.w3c.dom.Element

/** The final active history item of one module instance. */
class ModuleInstance(val operation: String, val priority: Int, val modversion: Int, params: ByteArray) {
    val params: ByteArray = params.copyOf()
}

/** One item of the sidecar's history stack, in file order. */
class SidecarHistoryItem(
    val num: Int,
    val operation: String,
    val priority: Int,
    val name: String,
    val enabled: Boolean,
    val modversion: Int?,
)

/** The sidecar's history stack: [end] is `darktable:history_end` (the active item count), [items] all items in the file. */
class SidecarHistory(val end: Int, val items: List<SidecarHistoryItem>)

/** How a copied history is pasted onto a photo (issue #7): darktable's DT_HISTORY_COPY_OVERWRITE / _APPEND. */
enum class PasteMode { OVERWRITE, APPEND }

/** Where a module instance stands in the opened history. */
sealed class InstanceState {
    class Active(val instance: ModuleInstance) : InstanceState()

    /** In the history but switched off; [instance] is its last item (`null` if that item cannot be read). */
    class Disabled(val instance: ModuleInstance?) : InstanceState()

    /** Not in the history at all (for example sharpen on an image with the default history). */
    object Absent : InstanceState()
}

/**
 * Reads module instances out of a sidecar the same way darktable resolves the active history:
 * the last item per (operation, multi_priority) within history_end wins, and it must be enabled.
 * Port of 	ools/prepare_host_edit_params.py.
 */
object SidecarModules {
    fun instanceState(sidecar: ByteArray, operation: String, priority: Int): InstanceState =
        instanceState(XmpCanonical.parse(sidecar), operation, priority)

    /** [instanceState] on an already parsed [document] (see [EditSession.parsedOf]). */
    fun instanceState(document: Document, operation: String, priority: Int): InstanceState {
        val dt = XmpCanonical.DT_NS
        val description = XmpCanonical.versionedDescription(document)
        val history = childSeq(description, "history") ?: return InstanceState.Absent
        val end = description.getAttributeNS(dt, "history_end").toIntOrNull() ?: return InstanceState.Absent
        val items = elements(history)
        val last = items.take(end).lastOrNull {
            it.getAttributeNS(dt, "operation") == operation && it.getAttributeNS(dt, "multi_priority").toIntOrNull() == priority
        } ?: return InstanceState.Absent
        val enabled = last.getAttributeNS(dt, "enabled") == "1"
        val modversion = last.getAttributeNS(dt, "modversion").toIntOrNull()
            ?: return if (enabled) InstanceState.Absent else InstanceState.Disabled(null)
        val instance =
            ModuleInstance(operation, priority, modversion, XmpCanonical.decodeBlob(last.getAttributeNS(dt, "params")))
        return if (enabled) InstanceState.Active(instance) else InstanceState.Disabled(instance)
    }

    fun activeInstance(sidecar: ByteArray, operation: String, priority: Int): ModuleInstance? =
        (instanceState(sidecar, operation, priority) as? InstanceState.Active)?.instance

    /**
     * The mask/blend state of an instance's active history item (Roadmap_mask.md M0): its
     * `blendop_params` and, when `mask_id` points at a group form, the group's children resolved
     * from `masks_history`. `null` when the instance has no active item.
     */
    fun maskState(sidecar: ByteArray, operation: String, priority: Int): MaskState? =
        Masks.maskState(sidecar, operation, priority)

    /** [maskState] on an already parsed [document] (see [EditSession.parsedOf]). */
    fun maskState(document: Document, operation: String, priority: Int): MaskState? =
        Masks.maskState(document, operation, priority)

    /**
     * Whether the sidecar's module order has a place for instance [priority] of [operation], so that the module can be
     * switched on without changing the order: always in a standard order (iop_order_version 1 to 5), and in a custom
     * one (0) when its `iop_order_list` already holds the entry (darktable lists every module there).
     */
    fun hasOrderSlot(sidecar: ByteArray, operation: String, priority: Int): Boolean =
        hasOrderSlot(XmpCanonical.parse(sidecar), operation, priority)

    /** [hasOrderSlot] on an already parsed [document]. */
    fun hasOrderSlot(document: Document, operation: String, priority: Int): Boolean =
        hasOrderSlot(XmpCanonical.versionedDescription(document), operation, priority)

    /** The history stack of [sidecar]: all items in file order plus `history_end` (the active item count). */
    fun history(sidecar: ByteArray): SidecarHistory = history(XmpCanonical.parse(sidecar))

    /** [history] on an already parsed [document] (see [EditSession.parsedOf]). */
    fun history(document: Document): SidecarHistory {
        val dt = XmpCanonical.DT_NS
        val description = XmpCanonical.versionedDescription(document)
        val seq = childSeq(description, "history") ?: return SidecarHistory(0, emptyList())
        val items = elements(seq).mapIndexed { i, li ->
            SidecarHistoryItem(
                li.getAttributeNS(dt, "num").toIntOrNull() ?: i,
                li.getAttributeNS(dt, "operation"),
                li.getAttributeNS(dt, "multi_priority").toIntOrNull() ?: 0,
                li.getAttributeNS(dt, "multi_name"),
                li.getAttributeNS(dt, "enabled") == "1",
                li.getAttributeNS(dt, "modversion").toIntOrNull(),
            )
        }
        val end = description.getAttributeNS(dt, "history_end").toIntOrNull() ?: items.size
        return SidecarHistory(end, items)
    }

    /** The multi_name of the last active history item of one instance ("" when unlabeled). */
    fun labelOf(sidecar: ByteArray, operation: String, priority: Int): String =
        labelOf(XmpCanonical.parse(sidecar), operation, priority)

    /** [labelOf] on an already parsed [document]. */
    fun labelOf(document: Document, operation: String, priority: Int): String {
        val h = history(document)
        return h.items.take(h.end).lastOrNull { it.operation == operation && it.priority == priority }?.name ?: ""
    }

    /**
     * Truncates the history stack to [end] active items, like darktable's history truncate (ctrl+click on a history
     * entry): history items with `num >= end` and the masks that belong to them (`mask_num >= end`) are removed and
     * `history_end` is set to [end]. Returns `null` when [end] is out of range or beyond the current `history_end`.
     */
    fun truncateHistory(sidecar: ByteArray, end: Int): ByteArray? {
        val document = XmpCanonical.parse(sidecar)
        val dt = XmpCanonical.DT_NS
        val description = XmpCanonical.versionedDescription(document)
        val seq = childSeq(description, "history") ?: return null
        val items = elements(seq)
        if (end < 0 || end > items.size) return null
        val currentEnd = description.getAttributeNS(dt, "history_end").toIntOrNull() ?: items.size
        if (end > currentEnd) return null
        elements(seq).forEachIndexed { i, li ->
            if ((li.getAttributeNS(dt, "num").toIntOrNull() ?: i) >= end) seq.removeChild(li)
        }
        description.setAttributeNS(dt, "darktable:history_end", end.toString())
        childSeq(description, "masks_history")?.let { masks ->
            elements(masks).forEach { li ->
                val maskNum = li.getAttributeNS(dt, "mask_num").toIntOrNull() ?: Int.MAX_VALUE
                if (maskNum >= end) masks.removeChild(li)
            }
        }
        return XmpCanonical.serialize(document)
    }

    /**
     * Compresses the history stack like darktable desktop's "compress history stack" button
     * (src/libs/history.c -> `_lib_history_truncate(TRUE)` -> `dt_history_compress_on_image` /
     * `dt_history_compress`, src/common/history.c): per module instance (operation, multi_priority)
     * only the last active item is kept, all `mask_manager` entries are removed, the `masks_history`
     * is reduced to its last active snapshot and re-owned by a mask manager at slot 0, and the stack
     * is renumbered from 0 with `history_end` on top. The rendered image does not change: an
     * instance's effective state is its last history item before and after. Returns `null` when
     * there is nothing to compress, or when `history_end` is not at the top of the stack (desktop
     * refuses to compress then as well, see `_history_end_attop`).
     */
    fun compressHistory(sidecar: ByteArray): ByteArray? {
        val document = XmpCanonical.parse(sidecar)
        val dt = XmpCanonical.DT_NS
        val description = XmpCanonical.versionedDescription(document)
        val seq = childSeq(description, "history") ?: return null
        val items = elements(seq)
        if (items.isEmpty()) return null
        val end = description.getAttributeNS(dt, "history_end").toIntOrNull() ?: items.size
        if (end != items.size) return null
        fun op(li: Element) = li.getAttributeNS(dt, "operation")
        fun priority(li: Element) = li.getAttributeNS(dt, "multi_priority").toIntOrNull() ?: 0
        fun itemNum(li: Element, index: Int) = li.getAttributeNS(dt, "num").toIntOrNull() ?: index
        fun maskNum(li: Element) = li.getAttributeNS(dt, "mask_num").toIntOrNull() ?: Int.MAX_VALUE
        // a mask_manager row to clone for the new slot-0 entry (its params/blend blobs are module-specific)
        val managerTemplate = items.firstOrNull { op(it) == "mask_manager" }
        val managerAtSlot0 = items.withIndex().any { (i, li) -> op(li) == "mask_manager" && itemNum(li, i) == 0 }
        // keep only the last item of each (operation, multi_priority); mask_manager entries are dropped
        val kept = mutableListOf<Element>()
        for ((i, li) in items.withIndex()) {
            if (op(li) == "mask_manager") continue
            val superseded = items.subList(i + 1, items.size).any { op(it) == op(li) && priority(it) == priority(li) }
            if (!superseded) kept += li
        }
        // masks_history: keep only the rows of the last active snapshot (MAX(num) with num < history_end)
        val masks = childSeq(description, "masks_history")
        val maskRows = masks?.let { elements(it) } ?: emptyList()
        val maxMaskNum = maskRows.map { maskNum(it) }.filter { it < end }.maxOrNull()
        val keptMasks = if (maxMaskNum == null) emptyList() else maskRows.filter { maskNum(it) == maxMaskNum }
        val duplicateDropped = kept.size != items.count { op(it) != "mask_manager" }
        val masksDropped = masks != null && keptMasks.size != maskRows.size
        // a mask manager removed for good (no masks left to re-own), or re-owning masks to slot 0
        val managerGone = managerTemplate != null && keptMasks.isEmpty()
        val reownMasks = keptMasks.isNotEmpty() && (maxMaskNum != 0 || !managerAtSlot0)
        if (!duplicateDropped && !masksDropped && !managerGone && !reownMasks) return null
        for (li in items) if (op(li) == "mask_manager" || kept.none { it === li }) seq.removeChild(li)
        if (masks != null) for (li in maskRows) if (keptMasks.none { it === li }) masks.removeChild(li)
        if (keptMasks.isNotEmpty()) {
            for (li in keptMasks) li.setAttributeNS(dt, "darktable:mask_num", "0")
            val manager = (managerTemplate?.cloneNode(true) as Element?)?.also {
                it.setAttributeNS(dt, "darktable:num", "0")
            } ?: document.createElementNS(XmpCanonical.RDF_NS, "rdf:li").also { li ->
                li.setAttributeNS(dt, "darktable:num", "0")
                li.setAttributeNS(dt, "darktable:operation", "mask_manager")
                li.setAttributeNS(dt, "darktable:enabled", "0")
                li.setAttributeNS(dt, "darktable:modversion", "2")
                li.setAttributeNS(dt, "darktable:params", "00000000")
                li.setAttributeNS(dt, "darktable:multi_name", "")
                li.setAttributeNS(dt, "darktable:multi_name_hand_edited", "0")
                li.setAttributeNS(dt, "darktable:multi_priority", "0")
                li.setAttributeNS(dt, "darktable:blendop_version", ModuleLayouts.DEFAULT_BLEND_VERSION)
                li.setAttributeNS(dt, "darktable:blendop_params", maskManagerBlendHex())
            }
            seq.insertBefore(manager, kept.firstOrNull())
            kept.add(0, manager)
        }
        // renumber the compressed stack from 0 and put history_end on top (dt_history_compress)
        kept.forEachIndexed { i, li -> li.setAttributeNS(dt, "darktable:num", i.toString()) }
        description.setAttributeNS(dt, "darktable:history_end", kept.size.toString())
        return XmpCanonical.serialize(document)
    }

    /**
     * Deletes one module instance like darktable's "delete" in the multi-instance menu (imageop.c
     * `_gui_delete_callback` -> `dt_dev_module_remove`): every history item of ([operation], [priority]) is removed
     * together with the masks snapshots those items wrote (`mask_num`), the stack is renumbered and `history_end`
     * shrinks by the removed active items. When the base instance (priority 0) is deleted, instance [newBase] — the
     * first remaining one in the history — becomes priority 0 in its items and in the order list, as darktable does;
     * `null` when no other instance is in the history, then the order list keeps the base slot for a later instance.
     * The `iop_order_list` drops the deleted instance's entry. Returns `null` when the instance has no history item.
     */
    fun removeInstance(sidecar: ByteArray, operation: String, priority: Int, newBase: Int? = null): ByteArray? {
        val document = XmpCanonical.parse(sidecar)
        val dt = XmpCanonical.DT_NS
        val description = XmpCanonical.versionedDescription(document)
        val seq = childSeq(description, "history") ?: return null
        val items = elements(seq)
        fun op(li: Element) = li.getAttributeNS(dt, "operation")
        fun prio(li: Element) = li.getAttributeNS(dt, "multi_priority").toIntOrNull() ?: 0
        fun itemNum(li: Element, index: Int) = li.getAttributeNS(dt, "num").toIntOrNull() ?: index
        val removed = items.withIndex().filter { (_, li) -> op(li) == operation && prio(li) == priority }
        if (removed.isEmpty()) return null
        val end = description.getAttributeNS(dt, "history_end").toIntOrNull() ?: items.size
        val removedNums = removed.map { (i, li) -> itemNum(li, i) }.toSet()
        for ((_, li) in removed) seq.removeChild(li)
        // renumber the remaining items in stack order; history_end loses the removed active items
        val renumbered = HashMap<Int, Int>()
        items.withIndex().filter { (_, li) -> removed.none { it.value === li } }.forEachIndexed { newNum, (i, li) ->
            renumbered[itemNum(li, i)] = newNum
            li.setAttributeNS(dt, "darktable:num", newNum.toString())
            if (newBase != null && priority == 0 && op(li) == operation && prio(li) == newBase) {
                li.setAttributeNS(dt, "darktable:multi_priority", "0")
            }
        }
        description.setAttributeNS(dt, "darktable:history_end", (end - removedNums.count { it < end }).toString())
        childSeq(description, "masks_history")?.let { masks ->
            for (li in elements(masks)) {
                val maskNum = li.getAttributeNS(dt, "mask_num").toIntOrNull() ?: continue
                if (maskNum in removedNums) masks.removeChild(li)
                else renumbered[maskNum]?.let { li.setAttributeNS(dt, "darktable:mask_num", it.toString()) }
            }
        }
        val list = description.getAttributeNS(dt, "iop_order_list")
        if (list.isNotEmpty()) {
            val pairs = list.split(',').chunked(2).filter { it.size == 2 }.map { it[0] to it[1] }
            val keepBaseSlot = priority == 0 && newBase == null
            val out = pairs.mapNotNull { (o, p) ->
                when {
                    o != operation -> o to p
                    p.toIntOrNull() == priority -> if (keepBaseSlot) o to p else null
                    priority == 0 && newBase != null && p.toIntOrNull() == newBase -> o to "0"
                    else -> o to p
                }
            }
            description.setAttributeNS(dt, "darktable:iop_order_list", out.joinToString(",") { "${it.first},${it.second}" })
        }
        return XmpCanonical.serialize(document)
    }

    /**
     * Pastes [source]'s history stack onto [dest] (issue #7, like darktable's `dt_history_copy_and_paste_on_image`):
     * [PasteMode.OVERWRITE] replaces the destination's history and masks with the source's, [PasteMode.APPEND] merges —
     * per module instance (operation, multi_priority) the source's last item wins, the destination's own instances are
     * kept, and the source's further instances are appended. The stack is renumbered from 0, `history_end` goes on top,
     * `masks_history` rows follow their items' renumbering (in APPEND the destination's masks are kept and the source's
     * masks are appended), and with [copyOrder] the `iop_order_list` follows (replaced in OVERWRITE, extended by the
     * source's entries for modules the destination lacks in APPEND). Only the history, the masks, the order list and the
     * current-history hash change; rating, labels, DerivedFrom and everything else stay the destination's.
     * `history_current_hash` is set to a deterministic hash of the new stack: darktable recomputes it natively on its
     * next write and no reader uses it for rendering. Returns `null` when either sidecar has no history.
     */
    fun pasteHistory(source: ByteArray, dest: ByteArray, mode: PasteMode, copyOrder: Boolean = true): ByteArray? {
        val srcDesc = XmpCanonical.versionedDescription(XmpCanonical.parse(source))
        val document = XmpCanonical.parse(dest)
        val dstDesc = XmpCanonical.versionedDescription(document)
        val dt = XmpCanonical.DT_NS
        val srcSeq = childSeq(srcDesc, "history") ?: return null
        val dstSeq = childSeq(dstDesc, "history") ?: return null
        val srcItems = elements(srcSeq)
        if (srcItems.isEmpty()) return null
        val dstItems = elements(dstSeq)
        fun op(li: Element) = li.getAttributeNS(dt, "operation")
        fun prio(li: Element) = li.getAttributeNS(dt, "multi_priority").toIntOrNull() ?: 0
        fun num(li: Element, index: Int) = li.getAttributeNS(dt, "num").toIntOrNull() ?: index

        // the rows of the pasted stack with their origin (source numbering or destination numbering) for mask remapping;
        // rows from the other document are imported, not cloned (cloneNode keeps the source document's owner)
        fun Element.into(dst: org.w3c.dom.Document) = if (ownerDocument === dst) cloneNode(true) as Element else dst.importNode(this, true) as Element
        val out = mutableListOf<Triple<Boolean, Int, Element>>()
        when (mode) {
            PasteMode.OVERWRITE -> srcItems.withIndex().forEach { (i, li) -> out += Triple(true, num(li, i), li.into(document)) }
            PasteMode.APPEND -> {
                val srcLast = linkedMapOf<Pair<String, Int>, Element>()
                srcItems.forEach { li -> srcLast[op(li) to prio(li)] = li }
                dstItems.withIndex().forEach { (i, li) ->
                    if ((op(li) to prio(li)) !in srcLast) out += Triple(false, num(li, i), li.into(document))
                }
                srcItems.withIndex().forEach { (i, li) ->
                    if (srcLast[op(li) to prio(li)] === li) out += Triple(true, num(li, i), li.into(document))
                }
            }
        }
        // renumber from 0; the maps key each origin file's old num to the new one (for mask remapping)
        val srcRenumber = HashMap<Int, Int>()
        val dstRenumber = HashMap<Int, Int>()
        out.forEachIndexed { newNum, (fromSource, oldNum, li) ->
            li.setAttributeNS(dt, "darktable:num", newNum.toString())
            if (fromSource) srcRenumber[oldNum] = newNum else dstRenumber[oldNum] = newNum
        }
        while (dstSeq.firstChild != null) dstSeq.removeChild(dstSeq.firstChild)
        for ((_, _, li) in out) dstSeq.appendChild(li)
        dstDesc.setAttributeNS(dt, "darktable:history_end", out.size.toString())

        // masks_history: OVERWRITE takes the source's rows, APPEND keeps the destination's and appends the source's
        val srcMasks = childSeq(srcDesc, "masks_history")?.let { elements(it) } ?: emptyList()
        val dstMasksSeq = childSeq(dstDesc, "masks_history")
        val dstMasks = dstMasksSeq?.let { elements(it) } ?: emptyList()
        val outMasks = mutableListOf<Element>()
        when (mode) {
            PasteMode.OVERWRITE -> srcMasks.forEach { li -> outMasks += li.into(document) }
            PasteMode.APPEND -> {
                dstMasks.forEach { li -> outMasks += li.into(document) }
                srcMasks.forEach { li -> outMasks += li.into(document) }
            }
        }
        if (outMasks.isNotEmpty()) {
            val seq = dstMasksSeq ?: run {
                val holder = document.createElementNS(dt, "darktable:masks_history")
                val seq = document.createElementNS(XmpCanonical.RDF_NS, "rdf:Seq")
                holder.appendChild(seq)
                dstDesc.appendChild(holder)
                seq
            }
            while (seq.firstChild != null) seq.removeChild(seq.firstChild)
            outMasks.forEachIndexed { i, li ->
                val oldNum = li.getAttributeNS(dt, "mask_num").toIntOrNull()
                // a source mask row maps through the source renumbering, a destination row through the destination's
                val isSourceRow = mode == PasteMode.OVERWRITE || (mode == PasteMode.APPEND && i >= dstMasks.size)
                val newNum = oldNum?.let { if (isSourceRow) srcRenumber[it] else dstRenumber[it] }
                if (newNum != null) li.setAttributeNS(dt, "darktable:mask_num", newNum.toString())
                seq.appendChild(li)
            }
        } else if (dstMasksSeq != null) {
            while (dstMasksSeq.firstChild != null) dstMasksSeq.removeChild(dstMasksSeq.firstChild)
        }

        // iop_order_list
        if (copyOrder) {
            val srcList = srcDesc.getAttributeNS(dt, "iop_order_list")
            when (mode) {
                PasteMode.OVERWRITE -> if (srcList.isNotEmpty()) dstDesc.setAttributeNS(dt, "darktable:iop_order_list", srcList)
                PasteMode.APPEND -> if (srcList.isNotEmpty()) {
                    val dstPairs = dstDesc.getAttributeNS(dt, "iop_order_list").split(',').chunked(2)
                        .filter { it.size == 2 }.map { it[0] to it[1] }.toMutableList()
                    val have = dstPairs.map { it.first to it.second.toIntOrNull() }.toSet()
                    srcList.split(',').chunked(2).filter { it.size == 2 }.forEach { (o, p) ->
                        if ((o to p.toIntOrNull()) !in have) dstPairs += o to p
                    }
                    dstDesc.setAttributeNS(dt, "darktable:iop_order_list", dstPairs.joinToString(",") { "${it.first},${it.second}" })
                }
            }
        }

        // a deterministic current-history hash (darktable recomputes it natively on its next write)
        val digest = java.security.MessageDigest.getInstance("SHA-256")
        for ((_, _, li) in out) {
            digest.update(li.getAttributeNS(dt, "operation").toByteArray())
            digest.update(li.getAttributeNS(dt, "multi_priority").toByteArray())
            digest.update(li.getAttributeNS(dt, "enabled").toByteArray())
            digest.update(li.getAttributeNS(dt, "params").toByteArray())
            digest.update(li.getAttributeNS(dt, "blendop_params").toByteArray())
        }
        dstDesc.setAttributeNS(dt, "darktable:history_current_hash", XmpCanonical.hex(digest.digest().copyOf(16)))
        return XmpCanonical.serialize(document)
    }

    /** darktable's default blend blob (blendop v14) with colorspace "none", as the mask manager carries it. */
    private fun maskManagerBlendHex(): String {
        val bytes = XmpCanonical.decodeBlob(ModuleLayouts.DEFAULT_BLEND_HEX)
        ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).putInt(4, 0)
        return XmpCanonical.hex(bytes)
    }

    /** The `rdf:Seq` child of the description's `darktable:[localName]` element. */
    private fun childSeq(description: Element, localName: String): Element? =
        description.getElementsByTagNameNS(XmpCanonical.RDF_NS, "Seq").let { seqs ->
            (0 until seqs.length).map { seqs.item(it) as Element }
                .firstOrNull { (it.parentNode as? Element)?.let { p -> p.namespaceURI == XmpCanonical.DT_NS && p.localName == localName } == true }
        }

    private fun elements(parent: Element): List<Element> {
        val out = mutableListOf<Element>()
        var node = parent.firstChild
        while (node != null) {
            if (node is Element) out += node
            node = node.nextSibling
        }
        return out
    }

    fun hasOrderSlot(description: Element, operation: String, priority: Int): Boolean {
        val version = description.getAttributeNS(XmpCanonical.DT_NS, "iop_order_version").toIntOrNull() ?: return false
        if (version != 0) return true
        return description.getAttributeNS(XmpCanonical.DT_NS, "iop_order_list").split(',').chunked(2)
            .any { it.size == 2 && it[0] == operation && it[1].toIntOrNull() == priority }
    }
}

/**
 * Float parameters of the editable modules at the pinned darktable 5.6.2 layouts (introspected, little-endian):
 * exposure v7 (28 bytes), bilat v3 (20 bytes), sharpen v1 (12 bytes), temperature v4 (20 bytes), channelmixerrgb
 * v3 (160 bytes), colorbalancergb v5 (132 bytes), flip v2 (4 bytes), crop v3 (24 bytes), highlights v4 (48 bytes),
 * ashift v5 (892 bytes), lens v10 (356 bytes), hotpixels v1 (16 bytes), cacorrect v2 (8 bytes), cacorrectrgb v1
 * (20 bytes), grain v2 (16 bytes), censorize v1 (16 bytes), blurs v1 (36 bytes), enlargecanvas v1 (20 bytes) and
 * colorharmonizer v1 (60 bytes), denoiseprofile v12 (416 bytes), rasterfile v1 (4100 bytes), rgbcurve v1 (516 bytes) and
 * rgblevels v1 (44 bytes).
 * Anything else is not editable.
 */
object ModuleLayouts {
    /**
     * One float of a module's params. [min], [max] and [neutral] are the range and default the darkroom offers;
     * the engine accepts any finite value.
     */
    class Field(
        val operation: String,
        val modversion: Int,
        val size: Int,
        val offset: Int,
        val id: String = operation,
        val label: String = operation,
        val min: Float = -1f,
        val max: Float = 1f,
        val neutral: Float = 0f,
        /** A 32-bit integer on/off switch (0 or 1) instead of a float; [min]/[max]/[neutral] are 0/1/default. */
        val toggle: Boolean = false,
        /** A 32-bit integer enum (a darktable combobox): the labels of the values 0, 1, ... */
        val choices: List<String>? = null,
        /** Shown only while the module's [choices] field has this value (darktable hides the other mode's sliders). */
        val mode: Int? = null,
        /** The enum values of [choices] when they are not 0, 1, ... (color calibration's "as shot" illuminant is 10). */
        val values: List<Int>? = null,
        /** Enum values the darkroom shows but cannot select (they need data only the desktop has). */
        val unselectable: Set<Int> = emptySet(),
        /** Shown only while this holds; it reads the module's other fields (darktable's dependent widgets). */
        val shownWhen: (((Field) -> Float) -> Boolean)? = null,
        /** Not stored in the params but computed from other fields (color calibration's hue and chroma). */
        val derived: Boolean = false,
        /** The notebook tab of the module that holds the control (`null`: the module has no tabs). */
        val page: String? = null,
        /** The slider's default range inside the hard [min]..[max] (darktable's soft range). */
        val softMin: Float = min,
        val softMax: Float = max,
        val decimals: Int = 3,
        /** Optional section heading inside a tab, as in darktable's module notebook. */
        val section: String? = null,
        /** Display multiplier only; edits and slider ranges stay in native units (percentages use 100). */
        val displayScale: Float = 1f,
        /** Added after [displayScale] for display (bauhaus' slider offset: color equalizer shows 1.0 as +0 %). */
        val displayOffset: Float = 0f,
        /** The [choices] are shown as rotate/flip action buttons (orientation) instead of a dropdown. */
        val iconChoices: Boolean = false,
        /** A 32-bit integer without a choice list (crop's aspect ratio terms); edits round to the nearest integer. */
        val integer: Boolean = false,
        /**
         * Float-valued combobox (framing's aspect ratio): [choices] are the labels of the [floatChoices] values
         * (0 = image aspect, -1 = constant border, otherwise width/height), read and written as floats, not ints.
         */
        val floatChoices: List<Float>? = null,
        /**
         * A hue stored as a darktable UCS fraction [0,1) but edited in RYB wheel degrees [0,360) like the desktop
         * (color harmonizer); read/write convert through [ColorHarmonizerMath]'s lookup tables.
         */
        val ucsHue: Boolean = false,
        /** A fixed-length, zero-terminated UTF-8 string of [stringLength] bytes (lens' camera/lens); read-only display. */
        val string: Boolean = false,
        val stringLength: Int = 0,
        /** An unsigned 16-bit integer (rawprepare's black levels and white point); edits round to 0..65535. */
        val uint16: Boolean = false,
    ) {
        /** The enum value of choice [index]. */
        fun choiceValue(index: Int): Int = values?.get(index) ?: index

        /** The valid enum value closest to [value]. */
        fun coerceChoice(value: Float): Int {
            val n = choices?.size ?: return Math.round(value)
            val all = (0 until n).map { choiceValue(it) }
            return all.minByOrNull { Math.abs(it - value) }!!
        }

        /** The float combobox value of entry [index]. */
        fun floatChoiceValue(index: Int): Float = floatChoices!![index]

        /** The valid [floatChoices] value closest to [value]. */
        fun coerceFloatChoice(value: Float): Float {
            val all = floatChoices ?: return value
            return all.minByOrNull { Math.abs(it - value) }!!
        }
    }

    val EXPOSURE = Field("exposure", 7, 28, 8, id = "exposure", label = "Exposure (EV)", min = -3f, max = 4f, neutral = 0f)
    val EXPOSURE_BLACK =
        Field("exposure", 7, 28, 4, id = "exposureBlack", label = "Black level correction", min = -0.1f, max = 0.1f, neutral = 0f)
    val EXPOSURE_COMPENSATE_BIAS = Field(
        "exposure", 7, 28, 20, id = "exposureCompensateBias", label = "Compensate camera exposure",
        min = 0f, max = 1f, neutral = 0f, toggle = true,
    )
    val EXPOSURE_COMPENSATE_HILITE = Field(
        "exposure", 7, 28, 24, id = "exposureCompensateHilite", label = "Compensate highlight preservation",
        min = 0f, max = 1f, neutral = 1f, toggle = true,
    )

    /**
     * Local contrast (bilat v3: mode, sigma_r, sigma_s, detail, midtone) with the desktop's sliders and ranges. In
     * local laplacian mode sigma_r/sigma_s are highlights/shadows, in bilateral mode contrast/coarseness.
     */
    const val LOCAL_CONTRAST_BILATERAL = 0
    const val LOCAL_CONTRAST_LAPLACIAN = 1
    val LOCAL_CONTRAST_MODE = Field(
        "bilat", 3, 20, 0, id = "localContrastMode", label = "Mode", min = 0f, max = 1f, neutral = 1f,
        choices = listOf("Bilateral grid", "Local laplacian filter"),
    )
    val LOCAL_CONTRAST_DETAIL =
        Field("bilat", 3, 20, 12, id = "localContrastDetail", label = "Detail", min = -1f, max = 4f, neutral = 0.25f)
    val LOCAL_CONTRAST_HIGHLIGHTS = Field(
        "bilat", 3, 20, 4, id = "localContrastHighlights", label = "Highlights", min = 0f, max = 2f, neutral = 0.5f,
        mode = LOCAL_CONTRAST_LAPLACIAN,
    )
    val LOCAL_CONTRAST_SHADOWS = Field(
        "bilat", 3, 20, 8, id = "localContrastShadows", label = "Shadows", min = 0f, max = 2f, neutral = 0.5f,
        mode = LOCAL_CONTRAST_LAPLACIAN,
    )
    val LOCAL_CONTRAST_MIDTONE = Field(
        "bilat", 3, 20, 16, id = "localContrastMidtone", label = "Midtone range", min = 0.001f, max = 1f, neutral = 0.5f,
        mode = LOCAL_CONTRAST_LAPLACIAN,
    )
    val LOCAL_CONTRAST_CONTRAST = Field(
        "bilat", 3, 20, 4, id = "localContrastContrast", label = "Contrast", min = 1f, max = 100f, neutral = 20f,
        mode = LOCAL_CONTRAST_BILATERAL,
    )
    val LOCAL_CONTRAST_COARSENESS = Field(
        "bilat", 3, 20, 8, id = "localContrastCoarseness", label = "Coarseness", min = 3f, max = 100f, neutral = 50f,
        mode = LOCAL_CONTRAST_BILATERAL,
    )
    val LOCAL_CONTRAST = listOf(
        LOCAL_CONTRAST_MODE, LOCAL_CONTRAST_DETAIL, LOCAL_CONTRAST_HIGHLIGHTS, LOCAL_CONTRAST_SHADOWS,
        LOCAL_CONTRAST_MIDTONE, LOCAL_CONTRAST_CONTRAST, LOCAL_CONTRAST_COARSENESS,
    )
    val SHARPEN_RADIUS = Field("sharpen", 1, 12, 0, id = "sharpenRadius", label = "Radius", min = 0f, max = 8f, neutral = 2f)
    val SHARPEN_AMOUNT = Field("sharpen", 1, 12, 4, id = "sharpenAmount", label = "Amount", min = 0f, max = 2f, neutral = 0.5f)
    val SHARPEN_THRESHOLD =
        Field("sharpen", 1, 12, 8, id = "sharpenThreshold", label = "Threshold", min = 0f, max = 20f, neutral = 0.5f)

    /**
     * White balance (temperature v4, 20 bytes: red, green, blue, various coefficients, then the int preset). The
     * darkroom offers the raw channel coefficients like the desktop's "channel coefficients" section; `various` is
     * the fourth channel of CYGM/RGBE sensors and is not shown. A coefficient edit makes the preset "user defined".
     */
    const val WB_PRESET_USER = 2
    const val WB_PRESET_D65 = 3
    const val WB_PRESET_D65_LATE = 4
    val WB_RED = Field("temperature", 4, 20, 0, id = "wbRed", label = "Red", min = 0f, max = 8f, neutral = 1f)
    val WB_GREEN = Field("temperature", 4, 20, 4, id = "wbGreen", label = "Green", min = 0f, max = 8f, neutral = 1f)
    val WB_BLUE = Field("temperature", 4, 20, 8, id = "wbBlue", label = "Blue", min = 0f, max = 8f, neutral = 1f)
    val WB_PRESET = Field(
        "temperature", 4, 20, 16, id = "wbPreset", label = "Settings", min = -1f, max = 4f, neutral = -1f,
        choices = listOf("unknown", "as shot", "by spot", "user defined", "camera reference", "as shot to reference"),
        values = listOf(-1, 0, 1, 2, 3, 4),
    )
    val WHITE_BALANCE = listOf(WB_RED, WB_GREEN, WB_BLUE)

    /**
     * Color calibration (channelmixerrgb v3, 160 bytes): six float[4] vectors red, green, blue, saturation, lightness,
     * grey at 0..95, six int normalize flags at 96..119, the int enums illuminant, illum_fluo, illum_led, adaptation
     * at 120..135, floats x, y, temperature, gamut at 136..151, int clip at 152 and int version at 156. The tabs,
     * labels, ranges and dependent visibility are the desktop's (`gui_init`, `_update_illuminants`).
     */
    const val ADAPTATION_NONE = 4
    private const val CC = "channelmixerrgb"
    private fun cc(
        offset: Int, id: String, label: String, page: String, min: Float = -2f, max: Float = 2f, neutral: Float = 0f,
        softMin: Float = min, softMax: Float = max, shownWhen: (((Field) -> Float) -> Boolean)? = null,
    ) = Field(CC, 3, 160, offset, id, label, min, max, neutral, shownWhen = shownWhen, page = page, softMin = softMin, softMax = softMax)

    private fun ccToggle(offset: Int, id: String, label: String, page: String, neutral: Float) =
        Field(CC, 3, 160, offset, id, label, 0f, 1f, neutral, toggle = true, page = page)

    val CC_ADAPTATION = Field(
        CC, 3, 160, 132, "ccAdaptation", "Adaptation", 0f, 4f, 1f, page = "CAT",
        choices = listOf("linear Bradford (ICC v4)", "CAT16 (CIECAM16)", "non-linear Bradford", "XYZ", "none (bypass)"),
    )
    private val catShown: ((Field) -> Float) -> Boolean = { read -> Math.round(read(CC_ADAPTATION)) != ADAPTATION_NONE }
    private fun illuminantIs(vararg values: Int): ((Field) -> Float) -> Boolean =
        { read -> catShown(read) && Math.round(read(CC_ILLUMINANT)) in values }

    val CC_ILLUMINANT = Field(
        CC, 3, 160, 120, "ccIlluminant", "Illuminant", 0f, 10f, 2f, page = "CAT",
        choices = listOf(
            "same as pipeline (D50)", "A (incandescent)", "D (daylight)", "E (equi-energy)", "F (fluorescent)",
            "LED (LED light)", "Planckian (black body)", "custom", "as shot in camera",
        ),
        values = listOf(0, 1, 2, 3, 4, 5, 6, 7, Illuminants.CAMERA), unselectable = setOf(Illuminants.CAMERA),
        shownWhen = catShown,
    )
    val CC_FLUO = Field(
        CC, 3, 160, 124, "ccFluo", "F source", 0f, 11f, 2f, page = "CAT", shownWhen = illuminantIs(Illuminants.F),
        choices = listOf(
            "F1 (Daylight 6430 K)", "F2 (Cool White 4230 K)", "F3 (White 3450 K)", "F4 (Warm White 2940 K)",
            "F5 (Daylight 6350 K)", "F6 (Lite White 4150 K)", "F7 (D65 simulator 6500 K)", "F8 (D50 simulator 5000 K)",
            "F9 (Cool White Deluxe 4150 K)", "F10 (Tuned RGB 5000 K)", "F11 (Tuned RGB 4000 K)", "F12 (Tuned RGB 3000 K)",
        ),
    )
    val CC_LED = Field(
        CC, 3, 160, 128, "ccLed", "LED source", 0f, 8f, 4f, page = "CAT", shownWhen = illuminantIs(Illuminants.LED),
        choices = listOf(
            "B1 (Blue 2733 K)", "B2 (Blue 2998 K)", "B3 (Blue 4103 K)", "B4 (Blue 5109 K)", "B5 (Blue 6598 K)",
            "BH1 (Blue-Red hybrid 2851 K)", "RGB1 (RGB 2840 K)", "V1 (Violet 2724 K)", "V2 (Violet 4070 K)",
        ),
    )
    val CC_TEMPERATURE = Field(
        CC, 3, 160, 144, "ccTemperature", "Temperature (K)", Illuminants.TEMPERATURE_MIN, Illuminants.TEMPERATURE_MAX,
        5003f, shownWhen = illuminantIs(Illuminants.D, Illuminants.BB), page = "CAT", softMin = 3000f, softMax = 7000f,
        decimals = 0,
    )
    val CC_HUE = Field(
        CC, 3, 160, -1, "ccHue", "Hue (°)", 0f, 360f, 0f, derived = true, page = "CAT",
        shownWhen = illuminantIs(Illuminants.CUSTOM), decimals = 1,
    )
    val CC_CHROMA = Field(
        CC, 3, 160, -1, "ccChroma", "Chroma (%)", 0f, 300f, 0f, derived = true, page = "CAT", softMax = 100f,
        shownWhen = illuminantIs(Illuminants.CUSTOM), decimals = 1,
    )
    val CC_X = Field(CC, 3, 160, 136, "ccX", "x", 0f, 1f, 0.333f, page = "CAT")
    val CC_Y = Field(CC, 3, 160, 140, "ccY", "y", 0f, 1f, 0.333f, page = "CAT")
    val CC_GAMUT = cc(148, "ccGamut", "Gamut compression", "CAT", 0f, 12f, 1f, softMax = 4f)
    val CC_CLIP = ccToggle(152, "ccClip", "Clip negative RGB from gamut", "CAT", 1f)
    val CC_VERSION = Field(
        CC, 3, 160, 156, "ccVersion", "Saturation algorithm", 0f, 2f, 2f, page = "colorfulness",
        choices = listOf("version 1 (2020)", "version 2 (2021)", "version 3 (Apr 2021)"),
    )

    private fun mixerPage(
        name: String, page: String, base: Int, normalizeOffset: Int, neutral: FloatArray, softMin: Float, softMax: Float,
    ): List<Field> = listOf("R", "G", "B").mapIndexed { i, c ->
        cc(base + 4 * i, "cc${name}$c", "Input $c", page, neutral = neutral[i], softMin = softMin, softMax = softMax)
    } + ccToggle(normalizeOffset, "cc${name}Normalize", "Normalize channels", page, 0f)

    val CC_RED = mixerPage("Red", "R", 0, 96, floatArrayOf(1f, 0f, 0f), -2f, 2f)
    val CC_GREEN = mixerPage("Green", "G", 16, 100, floatArrayOf(0f, 1f, 0f), -2f, 2f)
    val CC_BLUE = mixerPage("Blue", "B", 32, 104, floatArrayOf(0f, 0f, 1f), -2f, 2f)
    val CC_COLORFULNESS = mixerPage("Colorfulness", "colorfulness", 48, 108, floatArrayOf(0f, 0f, 0f), -1f, 1f)
    val CC_BRIGHTNESS = mixerPage("Brightness", "brightness", 64, 112, floatArrayOf(0f, 0f, 0f), -1f, 1f)
    val CC_GRAY = mixerPage("Gray", "gray", 80, 116, floatArrayOf(0f, 0f, 0f), 0f, 1f)
    val CC_PAGES = listOf("CAT", "R", "G", "B", "colorfulness", "brightness", "gray")

    /** The controls of color calibration in desktop order (x/y are written through hue/chroma and the illuminant). */
    val COLOR_CALIBRATION = listOf(
        CC_ADAPTATION, CC_ILLUMINANT, CC_FLUO, CC_LED, CC_TEMPERATURE, CC_HUE, CC_CHROMA, CC_GAMUT, CC_CLIP,
    ) + CC_RED + CC_GREEN + CC_BLUE + CC_COLORFULNESS.take(3) + CC_VERSION + CC_COLORFULNESS.drop(3) +
        CC_BRIGHTNESS + CC_GRAY

    /** colorbalancergb v5: 32 floats followed by the saturation formula enum, in native struct order. */
    val CB_PAGES = listOf("master", "4 ways", "masks")
    private fun cb(
        index: Int, id: String, label: String, page: String, section: String? = null,
        min: Float = -1f, max: Float = 1f, neutral: Float = 0f,
        softMin: Float = min, softMax: Float = max, percent: Boolean = true,
    ) = Field(
        "colorbalancergb", 5, 132, index * 4, id, label, min, max, neutral, page = page,
        softMin = softMin, softMax = softMax, decimals = if (percent) 2 else 1,
        section = section, displayScale = if (percent) 100f else 1f,
    )

    val CB_HUE_SHIFT = cb(23, "cbHueShift", "Hue shift (°)", "master", min = -180f, max = 180f, percent = false)
    val CB_VIBRANCE = cb(29, "cbVibrance", "Global vibrance (%)", "master", softMin = -0.5f, softMax = 0.5f)
    val CB_CONTRAST = cb(31, "cbContrast", "Contrast (%)", "master", softMin = -0.5f, softMax = 0.5f)
    private fun cbGrading(name: String, section: String, indices: List<Int>) =
        listOf("Global", "Shadows", "Midtones", "Highlights").mapIndexed { i, tone ->
            cb(
                indices[i], "cb$name$tone", "$tone (%)", "master", section,
                softMin = if (name == "Chroma" && i == 0) -0.5f else -1f,
                softMax = if (name == "Chroma" && i == 0) 0.5f else 1f,
            )
        }

    val CB_CHROMA = cbGrading("Chroma", "Linear chroma grading", listOf(17, 15, 18, 16))
    val CB_SATURATION = cbGrading("Saturation", "Perceptual saturation grading", listOf(19, 22, 21, 20))
    val CB_BRILLIANCE = cbGrading("Brilliance", "Perceptual brilliance grading", listOf(24, 27, 26, 25))
    private fun cbWay(name: String, section: String, index: Int, yRange: Float, cMax: Float) = listOf(
        cb(index, "cb${name}Luminance", "Luminance (%)", "4 ways", section, softMin = -yRange, softMax = yRange),
        cb(index + 2, "cb${name}Hue", "Hue (°)", "4 ways", section, min = 0f, max = 360f, percent = false),
        cb(index + 1, "cb${name}Chroma", "Chroma (%)", "4 ways", section, min = 0f, softMax = cMax),
    )

    val CB_GLOBAL = cbWay("Global", "Global offset", 9, 0.05f, 0.01f)
    val CB_SHADOWS = cbWay("Shadows", "Shadows lift", 0, 1f, 0.5f)
    val CB_HIGHLIGHTS = cbWay("Highlights", "Highlights gain", 6, 0.5f, 0.2f)
    val CB_MIDTONES = cbWay("Midtones", "Power", 3, 0.25f, 0.1f)
    val CB_SATURATION_FORMULA = Field(
        "colorbalancergb", 5, 132, 128, "cbSaturationFormula", "Saturation formula", 0f, 1f, 1f,
        choices = listOf("JzAzBz (2021)", "darktable UCS (2022)"), page = "masks",
    )
    val CB_SHADOWS_FALLOFF = cb(
        12, "cbShadowsFalloff", "Shadows fall-off (%)", "masks", "Luminance ranges", min = 0f, max = 3f, neutral = 1f,
    )
    val CB_MASK_GRAY = cb(
        28, "cbMaskGray", "Mask middle-gray fulcrum (%)", "masks", "Luminance ranges", min = 0f, neutral = 0.1845f,
    )
    val CB_HIGHLIGHTS_FALLOFF = cb(
        14, "cbHighlightsFalloff", "Highlights fall-off (%)", "masks", "Luminance ranges", min = 0f, max = 3f, neutral = 1f,
    )
    val CB_WHITE_FULCRUM = cb(
        13, "cbWhiteFulcrum", "White fulcrum (EV)", "masks", "Threshold", min = -16f, max = 16f,
        softMin = -2f, softMax = 2f, percent = false,
    )
    val CB_GRAY_FULCRUM = cb(
        30, "cbGrayFulcrum", "Contrast gray fulcrum (%)", "masks", "Threshold", min = 0f, neutral = 0.1845f,
        softMin = 0.1f, softMax = 0.5f,
    )
    val COLOR_BALANCE_RGB = listOf(CB_HUE_SHIFT, CB_VIBRANCE, CB_CONTRAST) + CB_CHROMA + CB_SATURATION +
        CB_BRILLIANCE + CB_GLOBAL + CB_SHADOWS + CB_HIGHLIGHTS + CB_MIDTONES +
        listOf(CB_SATURATION_FORMULA, CB_SHADOWS_FALLOFF, CB_MASK_GRAY, CB_HIGHLIGHTS_FALLOFF, CB_WHITE_FULCRUM, CB_GRAY_FULCRUM)

    /**
     * Orientation (flip v2, 4 bytes): darktable's `dt_image_orientation_t`, the flags 1 flip vertically, 2 flip
     * horizontally and 4 transpose, or -1 to follow the image's own orientation. The darkroom changes it with
     * rotate/flip action buttons applied to the current state ([ImageOrientation]); the labels name every value.
     */
    val ORIENTATION_VALUES = listOf(-1, 0, 1, 2, 3, 4, 5, 6, 7)
    val ORIENTATION = Field(
        "flip", 2, 4, 0, id = "orientation", label = "Transform", min = -1f, max = 7f, neutral = -1f,
        choices = listOf(
            "Auto", "No rotation", "Flip vertically", "Flip horizontally", "Rotate 180°", "Transpose",
            "Rotate 90° clockwise", "Rotate 90° counter-clockwise", "Transverse",
        ),
        values = ORIENTATION_VALUES, iconChoices = true,
    )

    /**
     * Crop (crop v3, 24 bytes): the box's left `cx`, top `cy`, **right** `cw` and **bottom** `ch` edges as fractions
     * 0..1 of crop's input, and the aspect ratio `ratio_n`/`ratio_d` (0/0 freehand, d = 1, n = 0 the original image,
     * a negative d the portrait toggle, -1/-1 "the last GUI choice"). The pipeline only uses the edges; the ratio
     * guides the GUI and the export's size alignment. The darkroom edits them through [droidtable.ui.CropGeometry].
     */
    val CROP_LEFT = Field("crop", 3, 24, 0, id = "cropLeft", label = "Left", min = 0f, max = 1f, neutral = 0f)
    val CROP_TOP = Field("crop", 3, 24, 4, id = "cropTop", label = "Top", min = 0f, max = 1f, neutral = 0f)
    val CROP_RIGHT = Field("crop", 3, 24, 8, id = "cropRight", label = "Right", min = 0f, max = 1f, neutral = 1f)
    val CROP_BOTTOM = Field("crop", 3, 24, 12, id = "cropBottom", label = "Bottom", min = 0f, max = 1f, neutral = 1f)
    val CROP_RATIO_N = Field(
        "crop", 3, 24, 16, id = "cropRatioN", label = "Aspect n", min = -1f, max = 16777216f, neutral = -1f, integer = true,
    )
    val CROP_RATIO_D = Field(
        "crop", 3, 24, 20, id = "cropRatioD", label = "Aspect d", min = -16777216f, max = 16777216f, neutral = -1f,
        integer = true,
    )
    val CROP = listOf(CROP_LEFT, CROP_TOP, CROP_RIGHT, CROP_BOTTOM, CROP_RATIO_N, CROP_RATIO_D)

    /**
     * Highlight reconstruction (highlights v4, 48 bytes): mode, the unused blendL/blendC, strength, clip, noise_level,
     * iterations, scales, candidating, combine, recovery and solid_color. Controls, order, ranges and visibility
     * follow darktable 5.6.2 highlights.c `gui_init`/`gui_changed`; the mode and recovery menus list desktop's order.
     */
    const val HL_CLIP_MODE = 0
    const val HL_OPPOSED_MODE = 5
    const val HL_SEGMENTS_MODE = 4
    const val HL_LAPLACIAN_MODE = 3
    private val hlSegments: ((Field) -> Float) -> Boolean = { it(HIGHLIGHTS_MODE).toInt() == HL_SEGMENTS_MODE }
    private val hlRebuild: ((Field) -> Float) -> Boolean = { hlSegments(it) && it(HIGHLIGHTS_RECOVERY).toInt() != 0 }
    private val hlLaplacian: ((Field) -> Float) -> Boolean = { it(HIGHLIGHTS_MODE).toInt() == HL_LAPLACIAN_MODE }
    val HIGHLIGHTS_MODE = Field(
        "highlights", 4, 48, 0, id = "hlMode", label = "Method", min = 0f, max = 5f, neutral = 5f,
        choices = listOf(
            "Inpaint opposed", "Reconstruct in LCh", "Clip highlights", "Segmentation based", "Guided laplacians",
            "Reconstruct color",
        ),
        values = listOf(HL_OPPOSED_MODE, 1, HL_CLIP_MODE, HL_SEGMENTS_MODE, HL_LAPLACIAN_MODE, 2),
    )
    val HIGHLIGHTS_CLIP = Field(
        "highlights", 4, 48, 16, id = "hlClip", label = "Clipping threshold", min = 0f, max = 2f, neutral = 1f,
    )
    val HIGHLIGHTS_COMBINE = Field(
        "highlights", 4, 48, 36, id = "hlCombine", label = "Combine segments", min = 0f, max = 8f, neutral = 2f,
        decimals = 0, shownWhen = hlSegments,
    )
    val HIGHLIGHTS_CANDIDATING = Field(
        "highlights", 4, 48, 32, id = "hlCandidating", label = "Candidating", min = 0f, max = 1f, neutral = 0.4f,
        decimals = 0, displayScale = 100f, shownWhen = hlSegments,
    )
    val HIGHLIGHTS_RECOVERY = Field(
        "highlights", 4, 48, 40, id = "hlRecovery", label = "Rebuild", min = 0f, max = 6f, neutral = 0f,
        choices = listOf(
            "Off", "Generic", "Flat generic", "Small segments", "Large segments", "Flat small segments",
            "Flat large segments",
        ),
        values = listOf(0, 5, 6, 1, 2, 3, 4), shownWhen = hlSegments,
    )
    val HIGHLIGHTS_STRENGTH = Field(
        "highlights", 4, 48, 12, id = "hlStrength", label = "Strength", min = 0f, max = 1f, neutral = 0f,
        decimals = 0, displayScale = 100f, shownWhen = hlRebuild,
    )
    val HIGHLIGHTS_NOISE = Field(
        "highlights", 4, 48, 20, id = "hlNoise", label = "Noise level", min = 0f, max = 0.5f, neutral = 0f,
        decimals = 4, shownWhen = { hlLaplacian(it) || hlRebuild(it) },
    )
    val HIGHLIGHTS_ITERATIONS = Field(
        "highlights", 4, 48, 24, id = "hlIterations", label = "Iterations", min = 1f, max = 256f, neutral = 30f,
        decimals = 0, integer = true, shownWhen = hlLaplacian,
    )
    val HIGHLIGHTS_SOLID_COLOR = Field(
        "highlights", 4, 48, 44, id = "hlSolidColor", label = "Inpaint a flat color", min = 0f, max = 1f, neutral = 0f,
        decimals = 0, displayScale = 100f, shownWhen = hlLaplacian,
    )
    val HIGHLIGHTS_SCALES = Field(
        "highlights", 4, 48, 28, id = "hlScales", label = "Diameter of reconstruction", min = 0f, max = 11f,
        neutral = 6f,
        choices = listOf(
            "2 px", "4 px", "8 px", "16 px", "32 px", "64 px", "128 px (slow)", "256 px (slow)", "512 px (very slow)",
            "1024 px (very slow)", "2048 px (insanely slow)", "4096 px (insanely slow)",
        ),
        shownWhen = hlLaplacian,
    )
    val HIGHLIGHTS = listOf(
        HIGHLIGHTS_MODE, HIGHLIGHTS_CLIP, HIGHLIGHTS_COMBINE, HIGHLIGHTS_CANDIDATING, HIGHLIGHTS_RECOVERY,
        HIGHLIGHTS_STRENGTH, HIGHLIGHTS_NOISE, HIGHLIGHTS_ITERATIONS, HIGHLIGHTS_SOLID_COLOR, HIGHLIGHTS_SCALES,
    )

    /**
     * Rotate and perspective (ashift v5, 892 bytes): rotation, the automatic cropping mode and the crop margins
     * cl/cr/ct/cb it computes (darktable 5.6.2 ashift.c), then desktop's collapsible "manual perspective" section:
     * the lens shifts, shear and the lens model with its "specific" sliders (focal length, crop factor, aspect adjust;
     * "lens dependence" stays hidden as on desktop). Ranges are `gui_init`'s soft ranges inside the params' hard
     * ranges. The margins are not controls: they are recomputed with every change, as desktop's `gui_changed` does.
     */
    const val ASHIFT_SIZE = 892
    const val ASHIFT_CROP_OFF = 0
    const val ASHIFT_CROP_LARGEST = 1
    const val ASHIFT_CROP_ASPECT = 2
    const val ASHIFT_MODE_GENERIC = 0
    const val ASHIFT_MODE_SPECIFIC = 1
    const val ASHIFT_MANUAL_SECTION = "Manual perspective"
    val ASHIFT_ROTATION = Field(
        "ashift", 5, ASHIFT_SIZE, 0, id = "ashiftRotation", label = "Rotation (°)", min = -180f, max = 180f, neutral = 0f,
        softMin = -10f, softMax = 10f, decimals = 2,
    )
    val ASHIFT_CROPMODE = Field(
        "ashift", 5, ASHIFT_SIZE, 36, id = "ashiftCropmode", label = "Automatic cropping", min = 0f, max = 2f,
        neutral = ASHIFT_CROP_LARGEST.toFloat(), choices = listOf("Off", "Largest area", "Original format"),
    )
    val ASHIFT_CL = Field("ashift", 5, ASHIFT_SIZE, 40, id = "ashiftCl", label = "Left", min = 0f, max = 1f, neutral = 0f)
    val ASHIFT_CR = Field("ashift", 5, ASHIFT_SIZE, 44, id = "ashiftCr", label = "Right", min = 0f, max = 1f, neutral = 1f)
    val ASHIFT_CT = Field("ashift", 5, ASHIFT_SIZE, 48, id = "ashiftCt", label = "Top", min = 0f, max = 1f, neutral = 0f)
    val ASHIFT_CB = Field("ashift", 5, ASHIFT_SIZE, 52, id = "ashiftCb", label = "Bottom", min = 0f, max = 1f, neutral = 1f)
    val ASHIFT_LENSSHIFT_V = Field(
        "ashift", 5, ASHIFT_SIZE, 4, id = "ashiftLensshiftV", label = "Lens shift (vertical)", min = -2f, max = 2f,
        neutral = 0f, softMin = -1f, softMax = 1f, decimals = 3, section = ASHIFT_MANUAL_SECTION,
    )
    val ASHIFT_LENSSHIFT_H = Field(
        "ashift", 5, ASHIFT_SIZE, 8, id = "ashiftLensshiftH", label = "Lens shift (horizontal)", min = -2f, max = 2f,
        neutral = 0f, softMin = -1f, softMax = 1f, decimals = 3, section = ASHIFT_MANUAL_SECTION,
    )
    val ASHIFT_SHEAR = Field(
        "ashift", 5, ASHIFT_SIZE, 12, id = "ashiftShear", label = "Shear", min = -0.5f, max = 0.5f, neutral = 0f,
        softMin = -0.2f, softMax = 0.2f, decimals = 3, section = ASHIFT_MANUAL_SECTION,
    )
    private val ashiftSpecific: ((Field) -> Float) -> Boolean = { read -> Math.round(read(ASHIFT_MODE)) == ASHIFT_MODE_SPECIFIC }
    val ASHIFT_F_LENGTH = Field(
        "ashift", 5, ASHIFT_SIZE, 16, id = "ashiftFLength", label = "Focal length (mm)", min = 1f, max = 2000f, neutral = 28f,
        softMin = 10f, softMax = 1000f, decimals = 0, section = ASHIFT_MANUAL_SECTION, shownWhen = ashiftSpecific,
    )
    val ASHIFT_CROP_FACTOR = Field(
        "ashift", 5, ASHIFT_SIZE, 20, id = "ashiftCropFactor", label = "Crop factor", min = 0.5f, max = 10f, neutral = 1f,
        softMin = 1f, softMax = 2f, decimals = 2, section = ASHIFT_MANUAL_SECTION, shownWhen = ashiftSpecific,
    )
    /** Hidden on desktop too (`gtk_widget_set_no_show_all`); kept for the lens model. */
    val ASHIFT_ORTHOCORR = Field(
        "ashift", 5, ASHIFT_SIZE, 24, id = "ashiftOrthocorr", label = "Lens dependence", min = 0f, max = 100f, neutral = 100f,
    )
    val ASHIFT_ASPECT = Field(
        "ashift", 5, ASHIFT_SIZE, 28, id = "ashiftAspect", label = "Aspect adjust", min = 0.5f, max = 2f, neutral = 1f,
        decimals = 2, section = ASHIFT_MANUAL_SECTION, shownWhen = ashiftSpecific,
    )
    /** 0 generic (f 28 mm, no lens dependence, aspect 1), 1 specific (the sliders above). */
    val ASHIFT_MODE = Field(
        "ashift", 5, ASHIFT_SIZE, 32, id = "ashiftMode", label = "Lens model", min = 0f, max = 1f,
        neutral = ASHIFT_MODE_GENERIC.toFloat(), choices = listOf("Generic", "Specific"), section = ASHIFT_MANUAL_SECTION,
    )
    private val ASHIFT_READ_ONLY = listOf(ASHIFT_ORTHOCORR)
    val ASHIFT_MARGINS = listOf(ASHIFT_CL, ASHIFT_CR, ASHIFT_CT, ASHIFT_CB)
    /** The card's controls in desktop's order. */
    val ASHIFT_CONTROLS = listOf(
        ASHIFT_ROTATION, ASHIFT_CROPMODE, ASHIFT_LENSSHIFT_V, ASHIFT_LENSSHIFT_H, ASHIFT_SHEAR, ASHIFT_MODE,
        ASHIFT_F_LENGTH, ASHIFT_CROP_FACTOR, ASHIFT_ASPECT,
    )
    val ASHIFT = ASHIFT_CONTROLS + ASHIFT_MARGINS

    /**
     * Lens correction (lens v10, 356 bytes, darktable 5.6.2 lens.cc `dt_iop_lens_params_t`): the int enums method,
     * modify_flags, inverse, target_geom and md_version, the floats scale, crop, focal, aperture, distance, tca_r/b,
     * the embedded-metadata fine-tunes, scale_md_v1/scale_md, the vignette trio and the gboolean tca_override/has_been_set,
     * and the fixed 128-byte strings camera and lens. The controls follow the desktop's `gui_init`/`gui_changed`:
     * the Lensfun controls only in Lensfun mode, the fine-tunes only in embedded-metadata mode, the TCA sliders only
     * with the TCA override on, the corrections dropdown never in only-vignette mode, and the manual vignette always.
     * Camera and lens are shown read-only (the desktop picks them from the Lensfun database, which the app cannot
     * list); `crop`, `md_version`, `scale_md_v1` and `has_been_set` are not controls (`has_been_set` is written by
     * the darkroom on the first edit, see [droidtable.ui.DarkroomModel]).
     */
    const val LENS_SIZE = 356
    const val LENS_METHOD_EMBEDDED = 0
    const val LENS_METHOD_LENSFUN = 1
    const val LENS_METHOD_ONLYVIGNETTE = 2
    private fun lens(
        offset: Int, id: String, label: String, min: Float, max: Float, neutral: Float,
        mode: Int? = null, choices: List<String>? = null, values: List<Int>? = null, toggle: Boolean = false,
        shownWhen: (((Field) -> Float) -> Boolean)? = null, decimals: Int = 3, displayScale: Float = 1f,
    ) = Field(
        "lens", 10, LENS_SIZE, offset, id, label, min, max, neutral, toggle = toggle, choices = choices, values = values,
        mode = mode, shownWhen = shownWhen, decimals = decimals, displayScale = displayScale,
    )

    val LENS_METHOD = lens(
        0, "lensMethod", "Correction method", 0f, 2f, LENS_METHOD_LENSFUN.toFloat(),
        choices = listOf("embedded metadata", "Lensfun database", "only manual vignette"),
    )
    private val lensNotOnlyVignette: ((Field) -> Float) -> Boolean =
        { Math.round(it(LENS_METHOD)) != LENS_METHOD_ONLYVIGNETTE }
    private val lensTcaOn: ((Field) -> Float) -> Boolean = { Math.round(it(LENS_TCA_OVERRIDE)) == 1 }
    val LENS_MODFLAGS = lens(
        4, "lensModflags", "Corrections", 0f, 7f, 7f, shownWhen = lensNotOnlyVignette,
        choices = listOf(
            "none", "all", "distortion & TCA", "distortion & vignetting", "TCA & vignetting",
            "only distortion", "only TCA", "only vignetting",
        ),
        values = listOf(0, 7, 5, 6, 3, 4, 1, 2),
    )
    val LENS_INVERSE = lens(
        8, "lensInverse", "Mode", 0f, 1f, 0f, mode = LENS_METHOD_LENSFUN,
        choices = listOf("correct", "distort"),
    )
    val LENS_SCALE = lens(12, "lensScale", "Scale", 0.1f, 2f, 1f, mode = LENS_METHOD_LENSFUN)
    val LENS_FOCAL = lens(20, "lensFocal", "Focal length (mm)", 0f, 1000f, 0f, mode = LENS_METHOD_LENSFUN, decimals = 1)
    val LENS_APERTURE = lens(24, "lensAperture", "Aperture (f-number)", 0f, 100f, 0f, mode = LENS_METHOD_LENSFUN, decimals = 1)
    val LENS_DISTANCE = lens(28, "lensDistance", "Distance to subject (m)", 0f, 10000f, 1000f, mode = LENS_METHOD_LENSFUN)
    val LENS_TARGET_GEOM = lens(
        32, "lensTargetGeom", "Target geometry", 0f, 8f, 1f, mode = LENS_METHOD_LENSFUN,
        choices = listOf(
            "unknown", "rectilinear", "fisheye", "panoramic", "equirectangular", "orthographic", "stereographic",
            "equisolid angle", "Thoby fisheye",
        ),
    )
    val LENS_TCA_OVERRIDE = lens(292, "lensTcaOverride", "TCA override", 0f, 1f, 0f, mode = LENS_METHOD_LENSFUN, toggle = true)
    val LENS_TCA_R = lens(
        296, "lensTcaR", "TCA red", 0.99f, 1.01f, 1f, mode = LENS_METHOD_LENSFUN, shownWhen = lensTcaOn, decimals = 5,
    )
    val LENS_TCA_B = lens(
        300, "lensTcaB", "TCA blue", 0.99f, 1.01f, 1f, mode = LENS_METHOD_LENSFUN, shownWhen = lensTcaOn, decimals = 5,
    )
    val LENS_COR_DIST = lens(304, "lensCorDist", "Distortion fine-tune", 0f, 2f, 1f, mode = LENS_METHOD_EMBEDDED)
    val LENS_COR_VIG = lens(308, "lensCorVig", "Vignetting fine-tune", 0f, 2f, 1f, mode = LENS_METHOD_EMBEDDED)
    val LENS_COR_CA_R = lens(312, "lensCorCaR", "TCA red fine-tune", 0f, 2f, 1f, mode = LENS_METHOD_EMBEDDED)
    val LENS_COR_CA_B = lens(316, "lensCorCaB", "TCA blue fine-tune", 0f, 2f, 1f, mode = LENS_METHOD_EMBEDDED)
    val LENS_SCALE_MD = lens(328, "lensScaleMd", "Image scale", 0.1f, 2f, 1f, mode = LENS_METHOD_EMBEDDED, decimals = 4)
    val LENS_V_STRENGTH = lens(336, "lensVStrength", "Strength", 0f, 1f, 0f, decimals = 1, displayScale = 100f)
    val LENS_V_RADIUS = lens(340, "lensVRadius", "Radius", 0f, 1f, 0.5f, decimals = 1, displayScale = 100f)
    val LENS_V_STEEPNESS = lens(344, "lensVSteepness", "Steepness", 0f, 1f, 0.5f, decimals = 1, displayScale = 100f)
    /** Written by the darkroom on the first lens edit, so desktop's `gui_update` keeps the params instead of re-running autodetection. */
    val LENS_HAS_BEEN_SET = lens(332, "lensHasBeenSet", "Has been set", 0f, 1f, 0f, toggle = true)
    /** Read-only display: the camera and lens strings of the existing instance. */
    val LENS_CAMERA = Field("lens", 10, LENS_SIZE, 36, id = "lensCamera", label = "Camera", string = true, stringLength = 128)
    val LENS_LENS = Field("lens", 10, LENS_SIZE, 164, id = "lensLens", label = "Lens", string = true, stringLength = 128)
    val LENS = listOf(
        LENS_METHOD, LENS_MODFLAGS, LENS_INVERSE, LENS_SCALE, LENS_FOCAL, LENS_APERTURE, LENS_DISTANCE,
        LENS_TARGET_GEOM, LENS_TCA_OVERRIDE, LENS_TCA_R, LENS_TCA_B, LENS_COR_DIST, LENS_COR_VIG, LENS_COR_CA_R,
        LENS_COR_CA_B, LENS_SCALE_MD, LENS_V_STRENGTH, LENS_V_RADIUS, LENS_V_STEEPNESS,
    )

    /**
     * Vignette (vignette v4, 44 bytes, darktable 5.6.2 vignette.c): fall-off start and radius in percent of the
     * largest image dimension, brightness and saturation reduction strength, the vignette center in -1..1 around
     * the image center, the automatic width/height ratio toggle with its manual ratio, the shape, and the dithering
     * mode. `unbound` has no desktop widget and stays at its default (on).
     */
    val VIGNETTE_SCALE =
        Field("vignette", 4, 44, 0, id = "vigScale", label = "Fall-off start (%)", min = 0f, max = 200f, neutral = 80f)
    val VIGNETTE_FALLOFF =
        Field("vignette", 4, 44, 4, id = "vigFalloff", label = "Fall-off radius (%)", min = 0f, max = 200f, neutral = 50f)
    val VIGNETTE_BRIGHTNESS =
        Field("vignette", 4, 44, 8, id = "vigBrightness", label = "Brightness", min = -1f, max = 1f, neutral = -0.5f)
    val VIGNETTE_SATURATION =
        Field("vignette", 4, 44, 12, id = "vigSaturation", label = "Saturation", min = -1f, max = 1f, neutral = -0.5f)
    val VIGNETTE_CENTER_X =
        Field("vignette", 4, 44, 16, id = "vigCenterX", label = "Horizontal center", min = -1f, max = 1f, neutral = 0f)
    val VIGNETTE_CENTER_Y =
        Field("vignette", 4, 44, 20, id = "vigCenterY", label = "Vertical center", min = -1f, max = 1f, neutral = 0f)
    val VIGNETTE_AUTORATIO =
        Field("vignette", 4, 44, 24, id = "vigAutoratio", label = "Automatic ratio", toggle = true, neutral = 0f)
    val VIGNETTE_WHRATIO =
        Field("vignette", 4, 44, 28, id = "vigWhratio", label = "Width/height ratio", min = 0f, max = 2f, neutral = 1f)
    val VIGNETTE_SHAPE = Field("vignette", 4, 44, 32, id = "vigShape", label = "Shape", min = 0f, max = 5f, neutral = 1f)
    val VIGNETTE_DITHERING = Field(
        "vignette", 4, 44, 36, id = "vigDithering", label = "Dithering",
        choices = listOf("off", "8-bit output", "16-bit output"), neutral = 0f,
    )
    val VIGNETTE = listOf(
        VIGNETTE_SCALE, VIGNETTE_FALLOFF, VIGNETTE_BRIGHTNESS, VIGNETTE_SATURATION, VIGNETTE_CENTER_X, VIGNETTE_CENTER_Y,
        VIGNETTE_AUTORATIO, VIGNETTE_WHRATIO, VIGNETTE_SHAPE, VIGNETTE_DITHERING,
    )

    /**
     * Tone equalizer (toneequal v2, 72 bytes, darktable 5.6.2 toneequal.c): noise plus the nine 1-EV band
     * sliders (desktop labels them -8 EV .. +0 EV), then smoothing diameter, curve smoothing, edges
     * refinement, mask quantization, the mask contrast/exposure compensation sliders (each with an auto-adjust
     * wand button), and the preserve-details / luminance-estimator dropdowns and the diffusion iterations.
     */
    /** Tone equalizer notebook tabs, as in desktop's gui_init. */
    val TE_PAGES = listOf("simple", "advanced", "masking")
    private fun teBand(index: Int, id: String, label: String) =
        Field("toneequal", 2, 72, 4 * index, id = id, label = label, min = -2f, max = 2f, neutral = 0f, page = "simple")

    val TE_NOISE = teBand(0, "teNoise", "-8 EV")
    val TE_ULTRA_DEEP_BLACKS = teBand(1, "teUltraDeepBlacks", "-7 EV")
    val TE_DEEP_BLACKS = teBand(2, "teDeepBlacks", "-6 EV")
    val TE_BLACKS = teBand(3, "teBlacks", "-5 EV")
    val TE_SHADOWS = teBand(4, "teShadows", "-4 EV")
    val TE_MIDTONES = teBand(5, "teMidtones", "-3 EV")
    val TE_HIGHLIGHTS = teBand(6, "teHighlights", "-2 EV")
    val TE_WHITES = teBand(7, "teWhites", "-1 EV")
    val TE_SPECULARS = teBand(8, "teSpeculars", "+0 EV")
    val TE_BANDS = listOf(
        TE_NOISE, TE_ULTRA_DEEP_BLACKS, TE_DEEP_BLACKS, TE_BLACKS, TE_SHADOWS,
        TE_MIDTONES, TE_HIGHLIGHTS, TE_WHITES, TE_SPECULARS,
    )
    val TE_BLENDING = Field(
        "toneequal", 2, 72, 36, id = "teBlending", label = "Smoothing diameter", min = 0.01f, max = 100f, neutral = 5f,
        page = "masking",
    )
    val TE_SMOOTHING = Field(
        "toneequal", 2, 72, 40, id = "teSmoothing", label = "Curve smoothing", min = 0.01f, max = 100f,
        neutral = 1.414213562f, page = "advanced",
    )
    val TE_FEATHERING = Field(
        "toneequal", 2, 72, 44, id = "teFeathering", label = "Edges refinement", min = 0.01f, max = 10000f, neutral = 1f,
        page = "masking",
    )
    val TE_QUANTIZATION = Field(
        "toneequal", 2, 72, 48, id = "teQuantization", label = "Mask quantization", min = 0f, max = 2f, neutral = 0f,
        page = "masking",
    )
    val TE_CONTRAST_BOOST = Field(
        "toneequal", 2, 72, 52, id = "teContrastBoost", label = "Mask contrast compensation", min = -16f, max = 16f, neutral = 0f,
        page = "advanced", softMin = -2f, softMax = 2f, decimals = 2,
    )
    val TE_EXPOSURE_BOOST = Field(
        "toneequal", 2, 72, 56, id = "teExposureBoost", label = "Mask exposure compensation", min = -16f, max = 16f, neutral = 0f,
        page = "advanced", softMin = -4f, softMax = 4f, decimals = 2,
    )
    /** The two compensation sliders with the auto-adjust (magic wand) button in the UI. */
    val TONE_EQUAL_AUTO_FIELDS = setOf(TE_CONTRAST_BOOST.id, TE_EXPOSURE_BOOST.id)
    val TE_DETAILS = Field(
        "toneequal", 2, 72, 60, id = "teDetails", label = "Preserve details", neutral = 4f,
        choices = listOf("no", "averaged guided filter", "guided filter", "averaged EIGF", "EIGF"), page = "masking",
    )
    val TE_METHOD = Field(
        "toneequal", 2, 72, 64, id = "teMethod", label = "Luminance estimator", neutral = 1f,
        choices = listOf("RGB sum", "RGB euclidean norm", "RGB power norm"), page = "masking",
    )
    val TE_ITERATIONS = Field(
        "toneequal", 2, 72, 68, id = "teIterations", label = "Filter diffusion", min = 1f, max = 20f, neutral = 1f,
        integer = true, page = "masking",
    )
    // List order is the display order inside a tab: simple bands, then advanced, then masking, like desktop.
    val TONE_EQUAL = TE_BANDS + listOf(
        TE_SMOOTHING, TE_EXPOSURE_BOOST, TE_CONTRAST_BOOST,
        TE_METHOD, TE_DETAILS, TE_ITERATIONS, TE_BLENDING, TE_FEATHERING, TE_QUANTIZATION,
    )

    /**
     * Sigmoid tone mapper (sigmoid v3, 56 bytes, darktable 5.6.2 sigmoid.c): contrast and skew, display target
     * white/black, the color processing dropdown, hue preservation, the per-channel inset/rotation triplets,
     * purity recovery and the base primaries dropdown. Auto-applied in the scene-referred (sigmoid) workflow.
     */
    private fun sg(
        offset: Int, id: String, label: String, min: Float, max: Float, neutral: Float,
        choices: List<String>? = null, section: String? = null,
    ) = Field("sigmoid", 3, 56, offset, id = id, label = label, min = min, max = max, neutral = neutral, choices = choices, section = section)

    val SG_CONTRAST = sg(0, "sgContrast", "Contrast", 0.1f, 10f, 1.5f)
    val SG_SKEW = sg(4, "sgSkew", "Skew", -1f, 1f, 0f)
    val SG_COLOR_PROCESSING = sg(
        16, "sgColorProcessing", "Color processing", 0f, 1f, 0f, choices = listOf("per channel", "RGB ratio"),
    )
    val SG_HUE = sg(20, "sgHue", "Preserve hue (%)", 0f, 100f, 100f)
    /** Collapsible dropdown panels, as in the request: display luminance and primaries. */
    val SG_DISPLAY_LUMINANCE_SECTION = "display luminance"
    val SG_PRIMARIES_SECTION = "primaries"
    val SG_WHITE_TARGET = sg(8, "sgWhiteTarget", "Target white", 20f, 1600f, 100f, section = SG_DISPLAY_LUMINANCE_SECTION)
    val SG_BLACK_TARGET = sg(12, "sgBlackTarget", "Target black", 0f, 15f, 0.0152f, section = SG_DISPLAY_LUMINANCE_SECTION)
    val SG_RED_INSET = sg(24, "sgRedInset", "Red attenuation", 0f, 0.99f, 0f, section = SG_PRIMARIES_SECTION)
    val SG_RED_ROTATION = sg(28, "sgRedRotation", "Red rotation", -0.4f, 0.4f, 0f, section = SG_PRIMARIES_SECTION)
    val SG_GREEN_INSET = sg(32, "sgGreenInset", "Green attenuation", 0f, 0.99f, 0f, section = SG_PRIMARIES_SECTION)
    val SG_GREEN_ROTATION = sg(36, "sgGreenRotation", "Green rotation", -0.4f, 0.4f, 0f, section = SG_PRIMARIES_SECTION)
    val SG_BLUE_INSET = sg(40, "sgBlueInset", "Blue attenuation", 0f, 0.99f, 0f, section = SG_PRIMARIES_SECTION)
    val SG_BLUE_ROTATION = sg(44, "sgBlueRotation", "Blue rotation", -0.4f, 0.4f, 0f, section = SG_PRIMARIES_SECTION)
    val SG_PURITY = sg(48, "sgPurity", "Recover purity", 0f, 1f, 0f, section = SG_PRIMARIES_SECTION)
    val SG_PRIMARIES = sg(
        52, "sgPrimaries", "Base primaries", 0f, 4f, 0f,
        choices = listOf("working profile", "Rec2020", "Display P3", "Adobe RGB (compatible)", "sRGB"),
        section = SG_PRIMARIES_SECTION,
    )
    // List order is the display order: top-level controls, then the two dropdown panels.
    val SIGMOID = listOf(
        SG_CONTRAST, SG_SKEW, SG_COLOR_PROCESSING, SG_HUE,
        SG_WHITE_TARGET, SG_BLACK_TARGET,
        SG_RED_INSET, SG_RED_ROTATION, SG_GREEN_INSET, SG_GREEN_ROTATION, SG_BLUE_INSET, SG_BLUE_ROTATION,
        SG_PURITY, SG_PRIMARIES,
    )
    /**
     * RGB primaries (primaries v1, 32 bytes, darktable 5.6.2 primaries.c): the achromatic tint's hue/purity and the
     * per-channel hue/purity of red, green and blue. The tracks are darktable's: a hue slider shows the work profile's
     * primary rotated across the slider, a purity slider white to the rotated primary (see PrimariesGradient). The
     * per-channel sliders have darktable's soft ranges, ±20° hue and 50..150 % purity, and its units: hues in degrees
     * (factor RAD_2_DEG, 1 digit), the per-channel purities in percent with offset -100 (1.0 shows +0 %), the tint
     * purity in percent (soft range 0..20 %).
     */
    private fun pr(
        offset: Int, id: String, label: String, min: Float, max: Float, neutral: Float,
        softMin: Float = min, softMax: Float = max, displayScale: Float = 1f, displayOffset: Float = 0f,
    ) = Field("primaries", 1, 32, offset, id = id, label = label, min = min, max = max, neutral = neutral,
        softMin = softMin, softMax = softMax, decimals = 1, displayScale = displayScale, displayOffset = displayOffset)

    private val PI = Math.PI.toFloat()
    private val HUE_SOFT = Math.toRadians(20.0).toFloat()
    private fun prHue(offset: Int, id: String, label: String) =
        pr(offset, id, label, -PI, PI, 0f, -HUE_SOFT, HUE_SOFT, displayScale = RAD_2_DEG)
    private fun prPurity(offset: Int, id: String, label: String) =
        pr(offset, id, label, 0.01f, 5f, 1f, 0.5f, 1.5f, displayScale = 100f, displayOffset = -100f)

    val PRIM_TINT_HUE = pr(0, "primTintHue", "Tint hue", -PI, PI, 0f, displayScale = RAD_2_DEG)
    val PRIM_TINT_PURITY = pr(4, "primTintPurity", "Tint purity", 0f, 0.99f, 0f, softMax = 0.2f, displayScale = 100f)
    val PRIM_RED_HUE = prHue(8, "primRedHue", "Red hue")
    val PRIM_RED_PURITY = prPurity(12, "primRedPurity", "Red purity")
    val PRIM_GREEN_HUE = prHue(16, "primGreenHue", "Green hue")
    val PRIM_GREEN_PURITY = prPurity(20, "primGreenPurity", "Green purity")
    val PRIM_BLUE_HUE = prHue(24, "primBlueHue", "Blue hue")
    val PRIM_BLUE_PURITY = prPurity(28, "primBluePurity", "Blue purity")
    /** Hue sliders by field id -> the primary they rotate (0 red, 1 green, 2 blue; the tint is anchored at red). */
    val PRIM_HUE_FIELDS = mapOf(
        PRIM_TINT_HUE.id to 0, PRIM_RED_HUE.id to 0, PRIM_GREEN_HUE.id to 1, PRIM_BLUE_HUE.id to 2,
    )
    /** Purity slider id -> its hue slider id. */
    val PRIM_PURITY_FIELDS = mapOf(
        PRIM_TINT_PURITY.id to PRIM_TINT_HUE.id,
        PRIM_RED_PURITY.id to PRIM_RED_HUE.id, PRIM_GREEN_PURITY.id to PRIM_GREEN_HUE.id, PRIM_BLUE_PURITY.id to PRIM_BLUE_HUE.id,
    )
    /** darktable's gradient saturation of a purity track: the tint reaches full color at 20 % instead of 100 %. */
    fun primPuritySaturation(purityId: String): Float = if (purityId == PRIM_TINT_PURITY.id) 5f else 1f
    val PRIMARIES = listOf(
        PRIM_TINT_HUE, PRIM_TINT_PURITY,
        PRIM_RED_HUE, PRIM_RED_PURITY, PRIM_GREEN_HUE, PRIM_GREEN_PURITY, PRIM_BLUE_HUE, PRIM_BLUE_PURITY,
    )

    /**
     * Astrophoto denoise (nlmeans v2, 16 bytes, darktable 5.6.2 nlmeans.c): patch size, strength, luminance and
     * chroma. The module works in Lab, so a new instance gets the default Lab blend (not the RGB one).
     */
    private fun nl(
        offset: Int, id: String, label: String, min: Float, max: Float, neutral: Float,
        softMax: Float = max, decimals: Int = 0, displayScale: Float = 1f,
    ) = Field(
        "nlmeans", 2, 16, offset, id = id, label = label, min = min, max = max, neutral = neutral,
        softMax = softMax, decimals = decimals, displayScale = displayScale,
    )

    // darktable's nlmeans gui_init: radius soft max 4, strength soft max 100 with "%" format (shown as-is + %),
    // luma/chroma 0..1 shown as percent (bauhaus factor 100), all 0 digits
    val NL_RADIUS = nl(0, "nlRadius", "Patch size", 0f, 10f, 2f, softMax = 4f)
    val NL_STRENGTH = nl(4, "nlStrength", "Strength (%)", 0f, 100000f, 50f, softMax = 100f)
    val NL_LUMA = nl(8, "nlLuma", "Luminance (%)", 0f, 1f, 0.5f, displayScale = 100f)
    val NL_CHROMA = nl(12, "nlChroma", "Chroma (%)", 0f, 1f, 1f, displayScale = 100f)
    val NLMEANS = listOf(NL_RADIUS, NL_STRENGTH, NL_LUMA, NL_CHROMA)

    /**
     * Haze removal (hazeremoval v3, 16 bytes, darktable 5.6.2 hazeremoval.c): strength and distance sliders plus the
     * compatibility-mode and adaptive toggles. darktable's GUI shows only the two sliders (distance with 3 digits).
     */
    private fun hz(offset: Int, id: String, label: String, min: Float, max: Float, neutral: Float, toggle: Boolean = false, decimals: Int = 3) =
        Field("hazeremoval", 3, 16, offset, id = id, label = label, min = min, max = max, neutral = neutral,
            toggle = toggle, decimals = decimals)

    val HZ_STRENGTH = hz(0, "hzStrength", "Strength", -1f, 1f, 0.2f)
    val HZ_DISTANCE = hz(4, "hzDistance", "Distance", 0f, 1f, 0.2f)
    val HZ_COMPATIBILITY = hz(8, "hzCompatibility", "Compatibility mode", 0f, 1f, 0f, toggle = true, decimals = 0)
    val HZ_ADAPTIVE = hz(12, "hzAdaptive", "Adaptive", 0f, 1f, 1f, toggle = true, decimals = 0)
    val HAZEREMOVAL = listOf(HZ_STRENGTH, HZ_DISTANCE, HZ_COMPATIBILITY, HZ_ADAPTIVE)

    /**
     * Bloom (bloom v1, 12 bytes, darktable 5.6.2 bloom.c): the Orton-effect sliders size, threshold and strength,
     * each 0..100 ($MIN/$MAX, no soft range), defaults 20/90/25. Lab colorspace, supports blending (a Lab blend).
     */
    private fun bl(offset: Int, id: String, label: String, neutral: Float) =
        Field("bloom", 1, 12, offset, id = id, label = label, min = 0f, max = 100f, neutral = neutral)

    val BLOOM_SIZE = bl(0, "bloomSize", "Size", 20f)
    val BLOOM_THRESHOLD = bl(4, "bloomThreshold", "Threshold", 90f)
    val BLOOM_STRENGTH = bl(8, "bloomStrength", "Strength", 25f)
    val BLOOM = listOf(BLOOM_SIZE, BLOOM_THRESHOLD, BLOOM_STRENGTH)

    /**
     * Denoise (profiled) (denoiseprofile v12, 416 bytes, darktable 5.6.2 denoiseprofile.c; layout verified against the
     * decoded denoiseprofile item of `docs/IMG_8136.CR2.xmp`). The mode combobox lists darktable's enum in declaration
     * order (nlmeans, its auto variant, wavelets, its auto variant, compute variance); the sliders show per mode like
     * desktop's `gui_update`: strength always, overshooting in the auto modes, shadows/bias in the manual modes,
     * patch size/search radius/scattering in manual non-local means, central pixel weight in both nlmeans modes, the
     * wavelet color mode in both wavelet modes. The wavelet curve arrays x/y (offsets 60..395, x[6][7]/y[6][7]) are
     * edited by the full-screen wavelet curve editor (DenoiseEditor/DenoiseScreens); the noise profile a/b (32..55,
     * a[0] = -1 autodetects from the EXIF) stays without an editor by design.
     */
    private fun dn(
        offset: Int, id: String, label: String, min: Float, max: Float, neutral: Float,
        toggle: Boolean = false, choices: List<String>? = null, values: List<Int>? = null,
        shownWhen: (((Field) -> Float) -> Boolean)? = null, decimals: Int = 2,
    ) = Field(
        "denoiseprofile", 12, 416, offset, id = id, label = label, min = min, max = max, neutral = neutral,
        toggle = toggle, choices = choices, values = values, shownWhen = shownWhen, decimals = decimals,
    )

    /** darktable's `mode` enum values in declaration order (the combobox order of `dt_bauhaus_combobox_from_params`). */
    val DN_MODE = dn(
        56, "dnMode", "Mode", 0f, 4f, 1f, decimals = 0,
        choices = listOf("non-local means", "non-local means auto", "wavelets", "wavelets auto", "compute variance"),
        values = listOf(0, 3, 1, 4, 2),
    )

    private fun dnModeIs(vararg modes: Int): (((Field) -> Float) -> Boolean) =
        { read -> Math.round(read(DN_MODE)) in modes }

    private val DN_MANUAL = dnModeIs(0, 1) // non-local means, wavelets
    private val DN_AUTO = dnModeIs(3, 4) // non-local means auto, wavelets auto
    private val DN_NLMEANS = dnModeIs(0, 3)
    private val DN_WAVELETS = dnModeIs(1, 4)

    val DN_STRENGTH = dn(8, "dnStrength", "Strength", 0.001f, 1000f, 1f)
    val DN_OVERSHOOTING = dn(28, "dnOvershooting", "Adjust autoset parameters", 0.001f, 1000f, 1f, shownWhen = DN_AUTO)
    val DN_SHADOWS = dn(12, "dnShadows", "Preserve shadows", 0f, 1.8f, 1f, shownWhen = DN_MANUAL)
    val DN_BIAS = dn(16, "dnBias", "Bias correction", -1000f, 100f, 0f, shownWhen = DN_MANUAL)
    val DN_RADIUS = dn(0, "dnRadius", "Patch size", 0f, 12f, 1f, shownWhen = dnModeIs(0))
    val DN_NBHOOD = dn(4, "dnNbhood", "Search radius", 1f, 30f, 7f, shownWhen = dnModeIs(0))
    val DN_SCATTERING = dn(20, "dnScattering", "Scattering", 0f, 20f, 0f, shownWhen = dnModeIs(0))
    val DN_CENTRAL = dn(24, "dnCentralPixelWeight", "Central pixel weight", 0f, 10f, 0.1f, shownWhen = DN_NLMEANS)
    val DN_WAVELET_COLOR_MODE = dn(
        408, "dnWaveletColorMode", "Color mode", 0f, 1f, 1f, decimals = 0, shownWhen = DN_WAVELETS,
        choices = listOf("RGB", "Y0U0V0"), values = listOf(0, 1),
    )
    val DN_WB_ADAPTIVE = dn(396, "dnWbAdaptiveAnscombe", "Whitebalance-adaptive transform", 0f, 1f, 1f, toggle = true, decimals = 0)
    val DN_FIX_ANS = dn(400, "dnFixAnscombeAndNlmeansNorm", "Fix various bugs in algorithm", 0f, 1f, 1f, toggle = true, decimals = 0)
    val DN_NEW_VST = dn(404, "dnUseNewVst", "Upgrade profiled transform", 0f, 1f, 1f, toggle = true, decimals = 0)
    val DN_COMP_HILITE = dn(412, "dnCompensateHilitePres", "Compensate highlight preservation", 0f, 1f, 1f, toggle = true, decimals = 0)
    val DENOISEPROFILE = listOf(
        DN_MODE, DN_STRENGTH, DN_OVERSHOOTING, DN_SHADOWS, DN_BIAS, DN_RADIUS, DN_NBHOOD, DN_SCATTERING, DN_CENTRAL,
        DN_WAVELET_COLOR_MODE, DN_WB_ADAPTIVE, DN_FIX_ANS, DN_NEW_VST, DN_COMP_HILITE,
    )

    /**
     * External raster masks (rasterfile v1, 4100 bytes, darktable 5.6.2 rasterfile.c): the mode combobox (which
     * channels of the PFM/PNG file to use, enum in declaration order) plus the file's directory and name as two
     * zero-terminated UTF-8 strings (process joins `path` + separator + `file`). The module has
     * IOP_FLAGS_WRITE_RASTER and no blending of its own, so its default blend colorspace is NONE. The app copies
     * a user-picked PFM/PNG into its private storage and points the pair there, so the engine can read the file
     * from disk at process time.
     */
    val RF_MODE = Field(
        "rasterfile", 1, 4100, 0, id = "rfMode", label = "Mode", min = 0f, max = 7f, neutral = 7f, decimals = 0,
        choices = listOf(
            "all RGB channels", "only red", "only green", "only blue",
            "red and green", "red and blue", "green and blue",
        ),
        values = listOf(7, 1, 2, 4, 3, 5, 6),
    )
    val RF_PATH = Field("rasterfile", 1, 4100, 4, id = "rfPath", label = "Path", string = true, stringLength = 2048)
    val RF_FILE = Field("rasterfile", 1, 4100, 2052, id = "rfFile", label = "File", string = true, stringLength = 2048)
    /** The card's editable controls: only the mode combobox — path/file are set by the file picker (string fields are read with readString, not as sliders; like lens' camera/lens they stay out of the card's field list but in [ALL]). */
    val RASTERFILE = listOf(RF_MODE)

    /**
     * Graduated density (graduatednd v1, 24 bytes, darktable 5.6.2 graduatednd.c): density/hardness/rotation/
     * offset/hue/saturation floats at 0/4/8/12/16/20. The introspection ranges are density [-8, 8] (default 1,
     * shown with an " EV" suffix), hardness [0, 100] (default 0, "%"), rotation [-180, 180] (default 0, shown
     * negated like desktop's factor -1), offset unbounded (default 50; the app's hard range allows the line outside
     * the image, -100..200), hue [0, 1] (default 0, shown as 0..360 degrees), saturation [0, 1] (default 0, "%").
     * rotation/offset (and hardness) are the graduated line; like desktop, offset has no slider — the card's "Edit
     * graduated density" view sets it with the line (see [droidtable.ui.GraduatedndGeometry]). The module supports
     * blending (RGB), so its default blend colorspace is scene/display RGB like the other RGB modules.
     */
    private fun gd(offset: Int, id: String, label: String, min: Float, max: Float, neutral: Float,
                   decimals: Int, displayScale: Float = 1f, shownWhen: (((Field) -> Float) -> Boolean)? = null) =
        Field("graduatednd", 1, 24, offset, id = id, label = label, min = min, max = max, neutral = neutral,
            decimals = decimals, displayScale = displayScale, shownWhen = shownWhen)

    val GD_DENSITY = gd(0, "gdDensity", "Density", -8f, 8f, 1f, 2)
    val GD_HARDNESS = gd(4, "gdHardness", "Hardness", 0f, 100f, 0f, 1)
    val GD_ROTATION = gd(8, "gdRotation", "Rotation", -180f, 180f, 0f, 1, displayScale = -1f)
    val GD_OFFSET = gd(12, "gdOffset", "Offset", -100f, 200f, 50f, 1, shownWhen = { false })
    val GD_HUE = gd(16, "gdHue", "Hue", 0f, 1f, 0f, 3, displayScale = 360f)
    val GD_SATURATION = gd(20, "gdSaturation", "Saturation", 0f, 1f, 0f, 3, displayScale = 100f)
    val GRADUATEDND = listOf(GD_DENSITY, GD_HARDNESS, GD_ROTATION, GD_OFFSET, GD_HUE, GD_SATURATION)

    /**
     * Contrast equalizer (atrous v2, 248 bytes, darktable 5.6.2 atrous.c dt_iop_atrous_params_t): `int32 octaves`
     * (0; commit_params recomputes it from the image size, so only presets change it), `float x[5][6]` (4) and
     * `float y[5][6]` (124) — channel L (luma), c (chroma), s (edges), Lt (luma threshold), ct (chroma threshold) by
     * 6 bands, coarse to fine — and `mix` (244, -2..2, default 1). Defaults (init): x = k/5 everywhere, y = 0.5, the
     * two thresholds y = 0. The x/y knots have no sliders: the card's graph ([droidtable.ui.AtrousEditor]) edits
     * them like desktop's drawing area; mix is the only slider. Blends in Lab (default_colorspace).
     */
    const val AT_BANDS = 6
    const val AT_CHANNELS = 5
    const val AT_SIZE = 248
    private val AT_HIDDEN: (((Field) -> Float) -> Boolean) = { false }
    val AT_OCTAVES = Field(
        "atrous", 2, AT_SIZE, 0, id = "atOctaves", label = "Octaves", min = 0f, max = 7f, neutral = 3f,
        integer = true, decimals = 0, shownWhen = AT_HIDDEN,
    )
    /** [AT_X]`[c][k]`: band k's position on the graph (0 coarse .. 1 fine) of channel c. */
    val AT_X: List<List<Field>> = (0 until AT_CHANNELS).map { c ->
        (0 until AT_BANDS).map { k ->
            Field("atrous", 2, AT_SIZE, 4 + (c * AT_BANDS + k) * 4, id = "atX$c$k", label = "x[$c][$k]",
                min = 0f, max = 1f, neutral = k / (AT_BANDS - 1f), shownWhen = AT_HIDDEN)
        }
    }
    /** [AT_Y]`[c][k]`: band k's value of channel c (0.5 is neutral for L/c/s, 0 for the thresholds). */
    val AT_Y: List<List<Field>> = (0 until AT_CHANNELS).map { c ->
        (0 until AT_BANDS).map { k ->
            Field("atrous", 2, AT_SIZE, 124 + (c * AT_BANDS + k) * 4, id = "atY$c$k", label = "y[$c][$k]",
                min = 0f, max = 1f, neutral = if (c >= 3) 0f else 0.5f, shownWhen = AT_HIDDEN)
        }
    }
    val AT_MIX = Field("atrous", 2, AT_SIZE, 244, id = "atMix", label = "Mix", min = -2f, max = 2f, neutral = 1f, decimals = 2)
    val ATROUS = listOf(AT_MIX, AT_OCTAVES) + AT_X.flatten() + AT_Y.flatten()

    /**
     * Diffuse or sharpen (diffuse v2, 60 bytes, darktable 5.6.2 diffuse.c dt_iop_diffuse_params_t): iterations (int,
     * 0), sharpness (4), radius span (int, 8), edge sensitivity (12), edge threshold (16), the four anisotropies
     * (20..32), luminance masking threshold (36), the four speeds (40..52) and central radius (int, 56). Shown in
     * desktop's gui_init order and sections with its soft ranges; bauhaus' "%" format on a hard max <= 10 shows the
     * value times 100 with two digits fewer (speeds and anisotropies 2 decimals, sharpness 1, threshold 0). RGB
     * blending (default_colorspace IOP_CS_RGB).
     */
    const val DF_SIZE = 60
    const val DF_SECTION_PROPERTIES = "properties"
    const val DF_SECTION_SPEED = "speed (sharpen \u2194 diffuse)"
    const val DF_SECTION_DIRECTION = "direction"
    const val DF_SECTION_EDGES = "edge management"
    const val DF_SECTION_SPATIALITY = "diffusion spatiality"
    private fun df(
        offset: Int, id: String, label: String, min: Float, max: Float, neutral: Float, section: String,
        decimals: Int, integer: Boolean = false, displayScale: Float = 1f, softMin: Float = min, softMax: Float = max,
    ) = Field(
        "diffuse", 2, DF_SIZE, offset, id = id, label = label, min = min, max = max, neutral = neutral,
        section = section, decimals = decimals, integer = integer, displayScale = displayScale,
        softMin = softMin, softMax = softMax,
    )

    val DF_ITERATIONS = df(0, "dfIterations", "Iterations", 0f, 500f, 1f, DF_SECTION_PROPERTIES, 0, integer = true, softMin = 1f, softMax = 128f)
    val DF_RADIUS_CENTER = df(56, "dfRadiusCenter", "Central radius", 0f, 1024f, 0f, DF_SECTION_PROPERTIES, 0, integer = true, softMax = 512f)
    val DF_RADIUS = df(8, "dfRadius", "Radius span", 0f, 2048f, 8f, DF_SECTION_PROPERTIES, 0, integer = true, softMin = 1f, softMax = 512f)
    val DF_FIRST = df(40, "dfFirst", "1st order speed", -1f, 1f, 0f, DF_SECTION_SPEED, 2, displayScale = 100f)
    val DF_SECOND = df(44, "dfSecond", "2nd order speed", -1f, 1f, 0f, DF_SECTION_SPEED, 2, displayScale = 100f)
    val DF_THIRD = df(48, "dfThird", "3rd order speed", -1f, 1f, 0f, DF_SECTION_SPEED, 2, displayScale = 100f)
    val DF_FOURTH = df(52, "dfFourth", "4th order speed", -1f, 1f, 0f, DF_SECTION_SPEED, 2, displayScale = 100f)
    val DF_ANISOTROPY_FIRST = df(20, "dfAnisotropyFirst", "1st order anisotropy", -10f, 10f, 0f, DF_SECTION_DIRECTION, 2, displayScale = 100f)
    val DF_ANISOTROPY_SECOND = df(24, "dfAnisotropySecond", "2nd order anisotropy", -10f, 10f, 0f, DF_SECTION_DIRECTION, 2, displayScale = 100f)
    val DF_ANISOTROPY_THIRD = df(28, "dfAnisotropyThird", "3rd order anisotropy", -10f, 10f, 0f, DF_SECTION_DIRECTION, 2, displayScale = 100f)
    val DF_ANISOTROPY_FOURTH = df(32, "dfAnisotropyFourth", "4th order anisotropy", -10f, 10f, 0f, DF_SECTION_DIRECTION, 2, displayScale = 100f)
    val DF_SHARPNESS = df(4, "dfSharpness", "Sharpness", -1f, 1f, 0f, DF_SECTION_EDGES, 1, displayScale = 100f, softMin = -0.25f, softMax = 0.25f)
    val DF_REGULARIZATION = df(12, "dfRegularization", "Edge sensitivity", 0f, 4f, 0f, DF_SECTION_EDGES, 2)
    val DF_VARIANCE_THRESHOLD = df(16, "dfVarianceThreshold", "Edge threshold", -2f, 2f, 0f, DF_SECTION_EDGES, 2)
    val DF_THRESHOLD = df(36, "dfThreshold", "Luminance masking threshold", 0f, 8f, 0f, DF_SECTION_SPATIALITY, 0, displayScale = 100f)
    val DIFFUSE = listOf(
        DF_ITERATIONS, DF_RADIUS_CENTER, DF_RADIUS, DF_FIRST, DF_SECOND, DF_THIRD, DF_FOURTH,
        DF_ANISOTROPY_FIRST, DF_ANISOTROPY_SECOND, DF_ANISOTROPY_THIRD, DF_ANISOTROPY_FOURTH,
        DF_SHARPNESS, DF_REGULARIZATION, DF_VARIANCE_THRESHOLD, DF_THRESHOLD,
    )

    /** common/rgb_norms.h dt_iop_rgb_norms_t's combobox entries (values 0..6), as rgb curve and rgb levels show them. */
    val RGB_NORM_NAMES = listOf("none", "luminance", "max RGB", "average RGB", "sum RGB", "norm RGB", "basic power")
    /** The two modes of rgb curve and rgb levels (dt_iop_rgbcurve_autoscale_t / dt_iop_rgblevels_autoscale_t). */
    val RGB_LINKED_NAMES = listOf("RGB, linked channels", "RGB, independent channels")
    private val RGB_HIDDEN: (((Field) -> Float) -> Boolean) = { false }

    /**
     * RGB curve (rgbcurve v1, 516 bytes, darktable 5.6.2 rgbcurve.c dt_iop_rgbcurve_params_t): `curve_nodes[3][20]`
     * as x/y float pairs (channel c, node k at `(c * 20 + k) * 8`), `int curve_num_nodes[3]` (480), `int curve_type[3]`
     * (492: 0 cubic spline, 1 centripetal (Catmull-Rom), 2 monotonic), the mode (504), "compensate middle gray"
     * (508) and "preserve colors" (512). The nodes, counts and types have no sliders: the card's graph
     * ([droidtable.ui.RgbCurveEditor]) and its single "interpolation method" combobox (which sets all three types,
     * like desktop's interpolator_callback) edit them. "Preserve colors" exists only in the linked mode (gui_changed).
     * RGB blending (default_colorspace IOP_CS_RGB).
     */
    const val RC_SIZE = 516
    const val RC_CHANNELS = 3
    const val RC_MAX_NODES = 20
    const val RC_LINKED = 0
    const val RC_INDEPENDENT = 1
    val RC_X: List<List<Field>> = (0 until RC_CHANNELS).map { c ->
        (0 until RC_MAX_NODES).map { k ->
            Field("rgbcurve", 1, RC_SIZE, (c * RC_MAX_NODES + k) * 8, id = "rcX$c$k", label = "x[$c][$k]",
                min = 0f, max = 1f, neutral = if (k == 1) 1f else 0f, shownWhen = RGB_HIDDEN)
        }
    }
    val RC_Y: List<List<Field>> = (0 until RC_CHANNELS).map { c ->
        (0 until RC_MAX_NODES).map { k ->
            Field("rgbcurve", 1, RC_SIZE, (c * RC_MAX_NODES + k) * 8 + 4, id = "rcY$c$k", label = "y[$c][$k]",
                min = 0f, max = 1f, neutral = if (k == 1) 1f else 0f, shownWhen = RGB_HIDDEN)
        }
    }
    val RC_NUM_NODES: List<Field> = (0 until RC_CHANNELS).map { c ->
        Field("rgbcurve", 1, RC_SIZE, 480 + 4 * c, id = "rcNumNodes$c", label = "Nodes[$c]", min = 0f,
            max = RC_MAX_NODES.toFloat(), neutral = 2f, integer = true, decimals = 0, shownWhen = RGB_HIDDEN)
    }
    val RC_TYPE: List<Field> = (0 until RC_CHANNELS).map { c ->
        Field("rgbcurve", 1, RC_SIZE, 492 + 4 * c, id = "rcType$c", label = "Interpolation method", min = 0f, max = 2f,
            neutral = 2f, choices = listOf("cubic spline", "centripetal spline", "monotonic spline"), shownWhen = RGB_HIDDEN)
    }
    val RC_AUTOSCALE = Field("rgbcurve", 1, RC_SIZE, 504, id = "rcAutoscale", label = "Mode", min = 0f, max = 1f,
        neutral = 0f, choices = RGB_LINKED_NAMES)
    val RC_COMPENSATE = Field("rgbcurve", 1, RC_SIZE, 508, id = "rcCompensateMiddleGrey", label = "Compensate middle gray",
        min = 0f, max = 1f, neutral = 0f, toggle = true)
    val RC_PRESERVE = Field("rgbcurve", 1, RC_SIZE, 512, id = "rcPreserveColors", label = "Preserve colors", min = 0f,
        max = 6f, neutral = 1f, choices = RGB_NORM_NAMES, shownWhen = { rd -> Math.round(rd(RC_AUTOSCALE)) == RC_LINKED })
    /** Desktop's widget order: mode, (tabs, pickers, graph, interpolation method), compensate middle gray, preserve colors. */
    val RGB_CURVE = listOf(RC_AUTOSCALE) + RC_TYPE + listOf(RC_COMPENSATE, RC_PRESERVE) + RC_NUM_NODES +
        RC_X.flatten() + RC_Y.flatten()

    /**
     * RGB levels (rgblevels v1, 44 bytes, darktable 5.6.2 rgblevels.c dt_iop_rgblevels_params_t): the mode (0),
     * "preserve colors" (4, linked mode only) and `float levels[3][3]` (8: channel c's black, gray and white point at
     * `8 + (c * 3 + k) * 4`, defaults 0, 0.5, 1). The levels have no sliders: the card's graph handles and pickers
     * ([droidtable.ui.RgbLevelsEditor]) edit them. RGB blending (default_colorspace IOP_CS_RGB).
     */
    const val RL_SIZE = 44
    val RL_AUTOSCALE = Field("rgblevels", 1, RL_SIZE, 0, id = "rlAutoscale", label = "Mode", min = 0f, max = 1f,
        neutral = 0f, choices = RGB_LINKED_NAMES)
    val RL_PRESERVE = Field("rgblevels", 1, RL_SIZE, 4, id = "rlPreserveColors", label = "Preserve colors", min = 0f,
        max = 6f, neutral = 1f, choices = RGB_NORM_NAMES, shownWhen = { rd -> Math.round(rd(RL_AUTOSCALE)) == RC_LINKED })
    val RL_LEVELS: List<List<Field>> = (0 until RC_CHANNELS).map { c ->
        listOf("black", "gray", "white").mapIndexed { k, name ->
            Field("rgblevels", 1, RL_SIZE, 8 + (c * 3 + k) * 4, id = "rlLevels$c$k", label = "$name[$c]",
                min = 0f, max = 1f, neutral = k * 0.5f, shownWhen = RGB_HIDDEN)
        }
    }
    val RGB_LEVELS = listOf(RL_AUTOSCALE) + RL_LEVELS.flatten() + RL_PRESERVE

    /**
     * Raw black/white point (rawprepare v2, 32 bytes, darktable 5.6.2 rawprepare.c): crop left/top/right/bottom
     * (int, 0..12), the four black levels (uint16, 16..22), the white point (uint16, 24) and the flat field mode (int,
     * 28). Desktop shows the black levels and white point (soft max 16384) and the flat field combobox; the crop
     * sliders exist only with the hidden `plugins/darkroom/rawprepare/allow_editing_crop` preference, so they are not
     * offered. Which black levels and whether the flat field show depends on the image ([RawModules]). No blending,
     * one instance, no on/off button.
     */
    const val RP_SIZE = 32
    private fun rp(offset: Int, id: String, label: String) = Field(
        "rawprepare", 2, RP_SIZE, offset, id = id, label = label, min = 0f, max = 65535f, neutral = 0f,
        softMax = 16384f, decimals = 0, uint16 = true,
    )
    val RP_BLACK = (0 until 4).map { rp(16 + 2 * it, "rpBlack$it", "Black level $it") }
    val RP_WHITE = rp(24, "rpWhite", "White point")
    val RP_FLAT_FIELD = Field(
        "rawprepare", 2, RP_SIZE, 28, id = "rpFlatField", label = "Flat field correction", min = 0f, max = 1f,
        neutral = 0f, choices = listOf("disabled", "embedded GainMap"), decimals = 0,
    )
    val RAWPREPARE = RP_BLACK + RP_WHITE + RP_FLAT_FIELD

    /**
     * Demosaic (demosaic v6, 48 bytes, darktable 5.6.2 demosaic.c): match greens (int, 0), edge threshold (4), color
     * smoothing (int, 8), method (int, 12), LMMSE refine (int, 16), dual threshold (20), capture sharpen radius (24),
     * contrast sensitivity (28), corner boost (32), iterations (int, 36), sharp center (40) and the capture sharpen
     * toggle (44). [DM_METHOD] holds desktop's whole method enum in its order; the image's sensor decides which
     * entries the menu shows ([RawModules.hiddenChoices]), like desktop's four sensor-specific comboboxes.
     */
    const val DM_SIZE = 48
    const val DM_SECTION_CAPTURE = "capture sharpen controls"
    const val DM_PPG = 0
    const val DM_AMAZE = 1
    const val DM_VNG4 = 2
    const val DM_PASSTHROUGH_MONOCHROME = 3
    const val DM_PASSTHROUGH_COLOR = 4
    const val DM_RCD = 5
    const val DM_LMMSE = 6
    const val DM_MONO = 7
    const val DM_XTRANS = 1024
    const val DM_DUAL = 2048
    const val DM_MARKESTEIJN = DM_XTRANS or 1
    const val DM_PASSTHR_MONOX = DM_XTRANS or 3
    const val DM_PASSTHR_COLORX = DM_XTRANS or 5
    val DM_METHOD = Field(
        "demosaic", 6, DM_SIZE, 12, id = "dmMethod", label = "Method", min = 0f, max = 3074f, neutral = DM_RCD.toFloat(),
        choices = listOf(
            "PPG", "AMaZE", "VNG4", "RCD", "LMMSE", "RCD (dual)", "AMaZE (dual)", "passthrough (monochrome)",
            "photosite color (debug)", "VNG", "Markesteijn 1-pass", "Markesteijn 3-pass", "frequency domain chroma",
            "Markesteijn 3-pass (dual)", "passthrough (monochrome)", "photosite color (debug)", "Monochrome",
        ),
        values = listOf(
            DM_PPG, DM_AMAZE, DM_VNG4, DM_RCD, DM_LMMSE, DM_DUAL or DM_RCD, DM_DUAL or DM_AMAZE, DM_PASSTHROUGH_MONOCHROME,
            DM_PASSTHROUGH_COLOR, DM_XTRANS, DM_MARKESTEIJN, DM_XTRANS or 2, DM_XTRANS or 4, DM_DUAL or DM_XTRANS or 2,
            DM_PASSTHR_MONOX, DM_PASSTHR_COLORX, DM_MONO,
        ),
        // desktop then flags the image monochrome and reloads it (gui_changed), which the engine does not do
        unselectable = setOf(DM_PASSTHROUGH_MONOCHROME, DM_PASSTHR_MONOX),
        decimals = 0,
    )
    val DM_DUAL_THRESHOLD = Field("demosaic", 6, DM_SIZE, 20, id = "dmDualThreshold", label = "Dual threshold",
        min = 0f, max = 1f, neutral = 0.2f, decimals = 2)
    val DM_MEDIAN_THRESHOLD = Field("demosaic", 6, DM_SIZE, 4, id = "dmMedianThreshold", label = "Edge threshold",
        min = 0f, max = 1f, neutral = 0f, decimals = 3)
    val DM_LMMSE_REFINE = Field("demosaic", 6, DM_SIZE, 16, id = "dmLmmseRefine", label = "LMMSE refine",
        min = 0f, max = 4f, neutral = 1f, choices = listOf("basic", "median", "3x median", "refine & medians", "2x refine + medians"),
        decimals = 0)
    val DM_COLOR_SMOOTHING = Field("demosaic", 6, DM_SIZE, 8, id = "dmColorSmoothing", label = "Color smoothing",
        min = 0f, max = 5f, neutral = 0f, choices = listOf("disabled", "once", "twice", "three times", "four times", "five times"),
        decimals = 0)
    val DM_GREEN_EQ = Field("demosaic", 6, DM_SIZE, 0, id = "dmGreenEq", label = "Match greens",
        min = 0f, max = 3f, neutral = 0f, choices = listOf("disabled", "local average", "full average", "full and local average"),
        decimals = 0)
    val DM_CS_ENABLED = Field("demosaic", 6, DM_SIZE, 44, id = "dmCaptureSharpen", label = "Capture sharpen",
        min = 0f, max = 1f, neutral = 0f, toggle = true, decimals = 0)
    val DM_CS_ITERATIONS = Field("demosaic", 6, DM_SIZE, 36, id = "dmCsIterations", label = "Iterations",
        min = 1f, max = 25f, neutral = 8f, integer = true, decimals = 0, section = DM_SECTION_CAPTURE)
    /** 0 is darktable's "calculate automatically": the pipe derives the radius from the raw data on every run. */
    val DM_CS_RADIUS = Field("demosaic", 6, DM_SIZE, 24, id = "dmCsRadius", label = "Radius (px)",
        min = 0f, max = 1.5f, neutral = 0f, decimals = 2, section = DM_SECTION_CAPTURE)
    val DM_CS_THRESHOLD = Field("demosaic", 6, DM_SIZE, 28, id = "dmCsThreshold", label = "Contrast sensitivity",
        min = 0f, max = 1f, neutral = 0.4f, decimals = 2, section = DM_SECTION_CAPTURE)
    val DM_CS_BOOST = Field("demosaic", 6, DM_SIZE, 32, id = "dmCsBoost", label = "Corner boost (px)",
        min = 0f, max = 1.5f, neutral = 0f, decimals = 2, section = DM_SECTION_CAPTURE)
    /** bauhaus' "%" format with 0 digits: 0..1 shown as 0..100 %. */
    val DM_CS_CENTER = Field("demosaic", 6, DM_SIZE, 40, id = "dmCsCenter", label = "Sharp center (%)",
        min = 0f, max = 1f, neutral = 0f, decimals = 0, displayScale = 100f, section = DM_SECTION_CAPTURE)
    /** Desktop's gui_init order. */
    val DEMOSAIC = listOf(
        DM_METHOD, DM_DUAL_THRESHOLD, DM_MEDIAN_THRESHOLD, DM_LMMSE_REFINE, DM_COLOR_SMOOTHING, DM_GREEN_EQ,
        DM_CS_ENABLED, DM_CS_ITERATIONS, DM_CS_RADIUS, DM_CS_THRESHOLD, DM_CS_BOOST, DM_CS_CENTER,
    )

    /**
     * Input color profile (colorin v7, 1044 bytes, darktable 5.6.2 colorin.c): input profile type (int, 0), its ICC file
     * name (char[512], 4), intent (int, 516), gamut clipping (int, 520), blue mapping (int, 524), working profile type
     * (int, 528) and its file name (char[512], 532). The profile comboboxes list darktable's profiles in the order of
     * its profile registry (colorspaces.c) by `dt_colorspaces_color_profile_type_t`; picking one also clears the file
     * name, like `_profile_changed`. The image-specific input profiles come from the engine ([RawModules]).
     */
    const val CI_SIZE = 1044
    const val CI_FILE_LENGTH = 512
    val CI_PROFILE = Field(
        "colorin", 7, CI_SIZE, 0, id = "ciProfile", label = "Input profile", min = 0f, max = 26f, neutral = 12f,
        choices = ColorProfiles.INPUT.map { it.second }, values = ColorProfiles.INPUT.map { it.first }, decimals = 0,
    )
    val CI_FILENAME = Field("colorin", 7, CI_SIZE, 4, id = "ciFilename", label = "Input profile file", string = true,
        stringLength = CI_FILE_LENGTH)
    val CI_WORK = Field(
        "colorin", 7, CI_SIZE, 528, id = "ciWork", label = "Working profile", min = 0f, max = 26f, neutral = 4f,
        choices = ColorProfiles.WORK.map { it.second }, values = ColorProfiles.WORK.map { it.first }, decimals = 0,
    )
    val CI_WORK_FILENAME = Field("colorin", 7, CI_SIZE, 532, id = "ciWorkFilename", label = "Working profile file",
        string = true, stringLength = CI_FILE_LENGTH)
    val CI_NORMALIZE = Field(
        "colorin", 7, CI_SIZE, 520, id = "ciNormalize", label = "Gamut clipping", min = 0f, max = 4f, neutral = 0f,
        choices = listOf("off", "sRGB", "Adobe RGB (compatible)", "linear Rec709 RGB", "linear Rec2020 RGB"), decimals = 0,
    )
    val COLORIN = listOf(CI_PROFILE, CI_WORK, CI_NORMALIZE)

    /**
     * Output color profile (colorout v5, 520 bytes, darktable 5.6.2 colorout.c): export profile type (int, 0), its ICC
     * file name (char[512], 4) and the rendering intent (int, 516). The intent combobox shows only with the
     * `plugins/lighttable/export/force_lcms2` preference (off by default), so it is not offered. The darkroom always
     * shows the display profile; this profile applies to exports, as on the desktop.
     */
    const val CO_SIZE = 520
    val CO_PROFILE = Field(
        "colorout", 5, CO_SIZE, 0, id = "coProfile", label = "Export profile", min = 0f, max = 26f, neutral = 1f,
        choices = ColorProfiles.OUTPUT.map { it.second }, values = ColorProfiles.OUTPUT.map { it.first }, decimals = 0,
    )
    val CO_FILENAME = Field("colorout", 5, CO_SIZE, 4, id = "coFilename", label = "Export profile file", string = true,
        stringLength = CI_FILE_LENGTH)
    val COLOROUT = listOf(CO_PROFILE)

    /**
     * AgX (agx v7, 144 bytes, darktable 5.6.2 agx.c dt_iop_agx_params_t): 35 four-byte fields in struct order —
     * look (lift, slope, brightness, saturation, preserve hue), the log mapping (black/white relative exposure,
     * dynamic range scaling), the curve (pivot x/y, contrast, toe/shoulder start and power, gamma, auto gamma,
     * target black/white) and the primaries (base primaries enum, disable toggle, inset/rotation per channel, the
     * two master ratios, outset/unrotation per channel, reverse all). Ranges, soft ranges, digits and display
     * factors are desktop's (gui_init; dt_bauhaus_slider_from_params gives every slider 2 digits), the neutral values the
     * introspection defaults. The card is drawn by
     * [droidtable.ui.AgxPanel] on desktop's two notebook pages; [droidtable.ui.AgxMath] holds the GUI's cascades
     * (pivot kept on its EV, auto gamma, presets, pickers).
     */
    const val AGX_SIZE = 144
    const val AGX_PAGE_SETTINGS = "settings"
    const val AGX_PAGE_PRIMARIES = "primaries"
    const val AGX_SECTION_GRAPH = "show curve"
    const val AGX_SECTION_ADVANCED = "advanced curve parameters"
    const val AGX_SECTION_LOOK = "look"
    /** agx.c's base primaries enum (DT_AGX_EXPORT_PROFILE..DT_AGX_SRGB); the default is Rec2020. */
    const val AGX_REC2020 = 2
    const val AGX_WORK_PROFILE = 1
    private fun ag(
        offset: Int, id: String, label: String, min: Float, max: Float, neutral: Float,
        softMin: Float = min, softMax: Float = max, decimals: Int = 2, displayScale: Float = 1f,
        page: String = AGX_PAGE_SETTINGS, section: String? = null, toggle: Boolean = false,
        choices: List<String>? = null, shownWhen: (((Field) -> Float) -> Boolean)? = null,
    ) = Field("agx", 7, AGX_SIZE, offset, id = id, label = label, min = min, max = max, neutral = neutral,
        softMin = softMin, softMax = softMax, decimals = if (toggle || choices != null) 0 else decimals,
        displayScale = displayScale, page = page, section = section, toggle = toggle, choices = choices,
        shownWhen = shownWhen)

    private val AGX_RAD_2_DEG = (180.0 / Math.PI).toFloat()
    private const val AGX_ROTATION_LIMIT = 0.5236f
    // settings page: input exposure range
    val AGX_WHITE = ag(24, "agxWhite", "White relative exposure", 0.1f, 20f, 6.5f, 1f, 10f)
    val AGX_BLACK = ag(20, "agxBlack", "Black relative exposure", -20f, -0.1f, -10f, -20f, -1f)
    val AGX_DR_SCALING = ag(28, "agxDrScaling", "Dynamic range scaling", -0.5f, 2f, 0.1f, -0.5f, 0.5f, 2, 100f)
    // settings page: basic curve parameters; the pivot's x is shown in EV (AgxMath.pivotEv)
    val AGX_PIVOT_X = ag(32, "agxPivotX", "Pivot relative exposure", 0f, 1f, 0.606060606061f, decimals = 2)
    val AGX_PIVOT_Y = ag(36, "agxPivotY", "Pivot target output", 0f, 1f, 0.18f, decimals = 2, displayScale = 100f)
    val AGX_CONTRAST = ag(40, "agxContrast", "Contrast", 0.1f, 10f, 3f, 0.1f, 5f)
    val AGX_SHOULDER_POWER = ag(56, "agxShoulderPower", "Shoulder power", 0f, 10f, 3.3f, 1f, 5f)
    val AGX_TOE_POWER = ag(52, "agxToePower", "Toe power", 0f, 10f, 1.5f, 1f, 5f)
    // settings page: advanced curve parameters
    private fun agAdv(offset: Int, id: String, label: String, min: Float, max: Float, neutral: Float,
                      softMin: Float = min, softMax: Float = max, decimals: Int = 2, displayScale: Float = 100f,
                      toggle: Boolean = false, shownWhen: (((Field) -> Float) -> Boolean)? = null) =
        ag(offset, id, label, min, max, neutral, softMin, softMax, decimals, displayScale,
            section = AGX_SECTION_ADVANCED, toggle = toggle, shownWhen = shownWhen)
    val AGX_SHOULDER_START = agAdv(48, "agxShoulderStart", "Shoulder start", 0f, 1f, 0f)
    val AGX_TARGET_WHITE = agAdv(72, "agxTargetWhite", "Target white", 0.2f, 1f, 1f, 0.5f, 1f)
    val AGX_TOE_START = agAdv(44, "agxToeStart", "Toe start", 0f, 1f, 0f)
    val AGX_TARGET_BLACK = agAdv(68, "agxTargetBlack", "Target black", 0f, 0.15f, 0f, 0f, 0.025f)
    val AGX_AUTO_GAMMA = agAdv(64, "agxAutoGamma", "Keep the pivot on the diagonal", 0f, 1f, 0f, toggle = true)
    val AGX_GAMMA = agAdv(
        60, "agxGamma", "Curve y gamma", 0.01f, 100f, 2.2f, 1f, 5f, 2, 1f,
        shownWhen = { rd -> rd(AGX_AUTO_GAMMA) < 0.5f },
    )
    // settings page: look
    private fun agLook(offset: Int, id: String, label: String, min: Float, max: Float, neutral: Float,
                       softMin: Float, softMax: Float, decimals: Int = 2, displayScale: Float = 1f) =
        ag(offset, id, label, min, max, neutral, softMin, softMax, decimals, displayScale, section = AGX_SECTION_LOOK)
    val AGX_SLOPE = agLook(4, "agxSlope", "Slope", 0f, 10f, 1f, 0f, 2f)
    val AGX_LIFT = agLook(0, "agxLift", "Lift", -1f, 1f, 0f, -0.5f, 0.5f, 2)
    val AGX_BRIGHTNESS = agLook(8, "agxBrightness", "Brightness", 0f, 100f, 1f, 0f, 2f)
    val AGX_SATURATION = agLook(12, "agxSaturation", "Saturation", 0f, 10f, 1f, 0f, 2f, 2, 100f)
    val AGX_HUE_MIX = agLook(16, "agxHueMix", "Preserve hue", 0f, 1f, 0.6f, 0f, 1f, 2, 100f)
    // primaries page
    val AGX_BASE_PRIMARIES = ag(
        76, "agxBasePrimaries", "Base primaries", 0f, 5f, AGX_REC2020.toFloat(), page = AGX_PAGE_PRIMARIES,
        choices = listOf("export profile", "working profile", "Rec2020", "Display P3", "Adobe RGB (compatible)", "sRGB"),
    )
    val AGX_DISABLE_PRIMARIES = ag(
        80, "agxDisablePrimaries", "Disable adjustments", 0f, 1f, 0f, page = AGX_PAGE_PRIMARIES, toggle = true,
    )
    private val agxAdjustable: ((Field) -> Float) -> Boolean = { rd -> rd(AGX_DISABLE_PRIMARIES) < 0.5f }
    private val agxReversible: ((Field) -> Float) -> Boolean =
        { rd -> rd(AGX_DISABLE_PRIMARIES) < 0.5f && rd(AGX_REVERSE_ALL) < 0.5f }
    private fun agPurity(offset: Int, id: String, label: String, post: Boolean) =
        ag(offset, id, label, 0f, 0.99f, 0f, decimals = 2, displayScale = 100f, page = AGX_PAGE_PRIMARIES,
            shownWhen = if (post) agxReversible else agxAdjustable)
    private fun agHue(offset: Int, id: String, label: String, post: Boolean) =
        ag(offset, id, label, -AGX_ROTATION_LIMIT, AGX_ROTATION_LIMIT, 0f, decimals = 1, displayScale = AGX_RAD_2_DEG,
            page = AGX_PAGE_PRIMARIES, shownWhen = if (post) agxReversible else agxAdjustable)
    val AGX_RED_INSET = agPurity(84, "agxRedInset", "Red attenuation", false)
    val AGX_RED_ROTATION = agHue(88, "agxRedRotation", "Red rotation", false)
    val AGX_GREEN_INSET = agPurity(92, "agxGreenInset", "Green attenuation", false)
    val AGX_GREEN_ROTATION = agHue(96, "agxGreenRotation", "Green rotation", false)
    val AGX_BLUE_INSET = agPurity(100, "agxBlueInset", "Blue attenuation", false)
    val AGX_BLUE_ROTATION = agHue(104, "agxBlueRotation", "Blue rotation", false)
    val AGX_REVERSE_ALL = ag(
        140, "agxReverseAll", "Reverse all", 0f, 1f, 0f, page = AGX_PAGE_PRIMARIES, toggle = true,
        shownWhen = { rd -> rd(AGX_DISABLE_PRIMARIES) < 0.5f },
    )
    val AGX_MASTER_OUTSET = ag(
        108, "agxMasterOutset", "Master purity boost", 0f, 2f, 1f, decimals = 2, displayScale = 100f,
        page = AGX_PAGE_PRIMARIES, shownWhen = agxReversible,
    )
    val AGX_MASTER_UNROTATION = ag(
        112, "agxMasterUnrotation", "Master rotation reversal", 0f, 2f, 1f, decimals = 2, displayScale = 100f,
        page = AGX_PAGE_PRIMARIES, shownWhen = agxReversible,
    )
    val AGX_RED_OUTSET = agPurity(116, "agxRedOutset", "Red purity boost", true)
    val AGX_RED_UNROTATION = agHue(120, "agxRedUnrotation", "Red reverse rotation", true)
    val AGX_GREEN_OUTSET = agPurity(124, "agxGreenOutset", "Green purity boost", true)
    val AGX_GREEN_UNROTATION = agHue(128, "agxGreenUnrotation", "Green reverse rotation", true)
    val AGX_BLUE_OUTSET = agPurity(132, "agxBlueOutset", "Blue purity boost", true)
    val AGX_BLUE_UNROTATION = agHue(136, "agxBlueUnrotation", "Blue reverse rotation", true)
    /** Desktop's widget order: the settings page (exposure range, basic curve, advanced, look), then primaries. */
    val AGX = listOf(
        AGX_WHITE, AGX_BLACK, AGX_DR_SCALING,
        AGX_PIVOT_X, AGX_PIVOT_Y, AGX_CONTRAST, AGX_SHOULDER_POWER, AGX_TOE_POWER,
        AGX_SHOULDER_START, AGX_TARGET_WHITE, AGX_TOE_START, AGX_TARGET_BLACK, AGX_AUTO_GAMMA, AGX_GAMMA,
        AGX_SLOPE, AGX_LIFT, AGX_BRIGHTNESS, AGX_SATURATION, AGX_HUE_MIX,
        AGX_BASE_PRIMARIES, AGX_DISABLE_PRIMARIES,
        AGX_RED_INSET, AGX_RED_ROTATION, AGX_GREEN_INSET, AGX_GREEN_ROTATION, AGX_BLUE_INSET, AGX_BLUE_ROTATION,
        AGX_REVERSE_ALL, AGX_MASTER_OUTSET, AGX_MASTER_UNROTATION,
        AGX_RED_OUTSET, AGX_RED_UNROTATION, AGX_GREEN_OUTSET, AGX_GREEN_UNROTATION, AGX_BLUE_OUTSET, AGX_BLUE_UNROTATION,
    )

    /**
     * Filmic rgb (filmicrgb v6, 116 bytes, darktable 5.6.2 filmicrgb.c dt_iop_filmicrgb_params_t): 29 four-byte fields
     * in struct order — 18 floats, then the preserve-chrominance/color-science enums, the auto-hardness and
     * custom-gray toggles, the reconstruction iterations (int), the noise distribution and shadows/highlights curve
     * enums, the ICC black compensation and spline-version fields (no desktop widget, kept unchanged) and the
     * reconstruction toggle. Desktop's notebook pages (scene, reconstruct, look, display, options), slider ranges, soft
     * ranges, digits and units (gui_init); values are stored as shown (percent and EV), so no display scaling.
     * [droidtable.ui.FilmicPanel] draws the card, [droidtable.ui.FilmicMath] holds the spline, graph and cascades.
     */
    const val FILMIC_SIZE = 116
    const val FILMIC_PAGE_SCENE = "scene"
    const val FILMIC_PAGE_RECONSTRUCT = "reconstruct"
    const val FILMIC_PAGE_LOOK = "look"
    const val FILMIC_PAGE_DISPLAY = "display"
    const val FILMIC_PAGE_OPTIONS = "options"
    val FILMIC_PAGES = listOf(FILMIC_PAGE_SCENE, FILMIC_PAGE_RECONSTRUCT, FILMIC_PAGE_LOOK, FILMIC_PAGE_DISPLAY, FILMIC_PAGE_OPTIONS)
    /** filmicrgb.c enum values the GUI logic needs. */
    const val FILMIC_COLORSCIENCE_V1 = 0
    const val FILMIC_COLORSCIENCE_V4 = 3
    const val FILMIC_COLORSCIENCE_V5 = 4
    const val FILMIC_METHOD_EUCLIDEAN_V1 = 4
    const val FILMIC_SPLINE_V3 = 2
    private fun fm(
        index: Int, id: String, label: String, min: Float, max: Float, neutral: Float, page: String,
        softMin: Float = min, softMax: Float = max, decimals: Int = 2, toggle: Boolean = false,
        choices: List<String>? = null, integer: Boolean = false,
        shownWhen: (((Field) -> Float) -> Boolean)? = null, unselectable: Set<Int> = emptySet(),
    ) = Field("filmicrgb", 6, FILMIC_SIZE, index * 4, id = id, label = label, min = min, max = max, neutral = neutral,
        softMin = softMin, softMax = softMax, decimals = if (toggle || choices != null || integer) 0 else decimals,
        page = page, toggle = toggle, choices = choices, integer = integer, shownWhen = shownWhen,
        unselectable = unselectable)

    private val CURVE_TYPES = listOf("hard", "soft", "safe")
    // scene
    val FM_GREY_SOURCE = fm(0, "fmGreySource", "Middle gray luminance", 0f, 100f, 18.45f, FILMIC_PAGE_SCENE, 0.1f, 36f,
        shownWhen = { rd -> rd(FM_CUSTOM_GREY) >= 0.5f })
    val FM_WHITE_SOURCE = fm(2, "fmWhiteSource", "White relative exposure", 0.1f, 16f, 4f, FILMIC_PAGE_SCENE, 2f, 8f)
    val FM_BLACK_SOURCE = fm(1, "fmBlackSource", "Black relative exposure", -16f, -0.1f, -8f, FILMIC_PAGE_SCENE, -14f, -3f)
    val FM_SECURITY = fm(8, "fmSecurity", "Dynamic range scaling", -50f, 200f, 0f, FILMIC_PAGE_SCENE, -50f, 50f)
    // reconstruct
    val FM_ENABLE_RECONSTRUCTION = fm(28, "fmEnableReconstruction", "Enable highlight reconstruction", 0f, 1f, 0f,
        FILMIC_PAGE_RECONSTRUCT, toggle = true)
    val FM_THRESHOLD = fm(3, "fmThreshold", "Threshold", -6f, 6f, 0f, FILMIC_PAGE_RECONSTRUCT)
    val FM_FEATHER = fm(4, "fmFeather", "Transition", 0.25f, 6f, 3f, FILMIC_PAGE_RECONSTRUCT)
    val FM_STRUCTURE_VS_TEXTURE = fm(7, "fmStructureVsTexture", "Structure \u2194 texture", -100f, 100f, 0f, FILMIC_PAGE_RECONSTRUCT)
    val FM_BLOOM_VS_DETAILS = fm(5, "fmBloomVsDetails", "Bloom \u2194 reconstruct", -100f, 100f, 100f, FILMIC_PAGE_RECONSTRUCT)
    val FM_GREY_VS_COLOR = fm(6, "fmGreyVsColor", "Gray \u2194 colorful details", -100f, 100f, 100f, FILMIC_PAGE_RECONSTRUCT)
    // look
    val FM_CONTRAST = fm(14, "fmContrast", "Contrast", 0f, 5f, 1f, FILMIC_PAGE_LOOK, 0.5f, 3f, decimals = 3)
    val FM_OUTPUT_POWER = fm(12, "fmOutputPower", "Hardness", 1f, 10f, 4f, FILMIC_PAGE_LOOK,
        shownWhen = { rd -> rd(FM_AUTO_HARDNESS) < 0.5f })
    val FM_LATITUDE = fm(13, "fmLatitude", "Linear region", 0.01f, 99f, 0.01f, FILMIC_PAGE_LOOK, 0.1f, 90f)
    val FM_BALANCE = fm(16, "fmBalance", "Shadows \u2194 highlights balance", -50f, 50f, 0f, FILMIC_PAGE_LOOK)
    val FM_SATURATION = fm(15, "fmSaturation", "Extreme luminance saturation", -200f, 200f, 0f, FILMIC_PAGE_LOOK, -50f, 50f)
    // display
    val FM_BLACK_TARGET = fm(10, "fmBlackTarget", "Target black luminance", 0f, 20f, 0.01517634f, FILMIC_PAGE_DISPLAY, decimals = 4)
    val FM_GREY_TARGET = fm(9, "fmGreyTarget", "Target middle gray", 1f, 50f, 18.45f, FILMIC_PAGE_DISPLAY, decimals = 4,
        shownWhen = { rd -> rd(FM_CUSTOM_GREY) >= 0.5f })
    val FM_WHITE_TARGET = fm(11, "fmWhiteTarget", "Target white luminance", 0f, 1600f, 100f, FILMIC_PAGE_DISPLAY,
        softMax = 100f, decimals = 4)
    // options
    val FM_VERSION = fm(19, "fmVersion", "Color science", 0f, 4f, 4f, FILMIC_PAGE_OPTIONS,
        choices = listOf("v3 (2019)", "v4 (2020)", "v5 (2021)", "v6 (2022)", "v7 (2023)"))
    val FM_PRESERVE_COLOR = fm(18, "fmPreserveColor", "Preserve chrominance", 0f, 5f, 3f, FILMIC_PAGE_OPTIONS,
        choices = listOf("no", "max RGB", "luminance Y", "RGB power norm", "RGB euclidean norm (legacy)", "RGB euclidean norm"),
        shownWhen = { rd -> Math.round(rd(FM_VERSION)) != FILMIC_COLORSCIENCE_V5 })
    val FM_HIGHLIGHTS = fm(25, "fmHighlights", "Contrast in highlights", 0f, 2f, 0f, FILMIC_PAGE_OPTIONS, choices = CURVE_TYPES)
    val FM_SHADOWS = fm(24, "fmShadows", "Contrast in shadows", 0f, 2f, 0f, FILMIC_PAGE_OPTIONS, choices = CURVE_TYPES)
    val FM_CUSTOM_GREY = fm(21, "fmCustomGrey", "Use custom middle-gray values", 0f, 1f, 0f, FILMIC_PAGE_OPTIONS, toggle = true)
    val FM_AUTO_HARDNESS = fm(20, "fmAutoHardness", "Auto adjust hardness", 0f, 1f, 1f, FILMIC_PAGE_OPTIONS, toggle = true)
    val FM_HQ_RECONSTRUCTION = fm(22, "fmHqReconstruction", "Iterations of high-quality reconstruction", 0f, 10f, 1f,
        FILMIC_PAGE_OPTIONS, integer = true)
    val FM_NOISE_LEVEL = fm(17, "fmNoiseLevel", "Add noise in highlights", 0f, 6f, 0.2f, FILMIC_PAGE_OPTIONS)
    val FM_NOISE_DISTRIBUTION = fm(23, "fmNoiseDistribution", "Type of noise", 0f, 2f, 1f, FILMIC_PAGE_OPTIONS,
        choices = listOf("uniform", "gaussian", "poissonian"))
    // no desktop widget: carried unchanged
    val FM_COMPENSATE_ICC_BLACK = fm(26, "fmCompensateIccBlack", "Compensate output ICC profile black point", 0f, 1f, 0f,
        FILMIC_PAGE_OPTIONS, toggle = true, shownWhen = { false })
    val FM_SPLINE_VERSION = fm(27, "fmSplineVersion", "Spline handling", 0f, 2f, 2f, FILMIC_PAGE_OPTIONS,
        choices = listOf("v1 (2019)", "v2 (2020)", "v3 (2021)"), shownWhen = { false })
    /** Desktop's widget order per page (gui_init). */
    val FILMIC = listOf(
        FM_GREY_SOURCE, FM_WHITE_SOURCE, FM_BLACK_SOURCE, FM_SECURITY,
        FM_ENABLE_RECONSTRUCTION, FM_THRESHOLD, FM_FEATHER, FM_STRUCTURE_VS_TEXTURE, FM_BLOOM_VS_DETAILS, FM_GREY_VS_COLOR,
        FM_CONTRAST, FM_OUTPUT_POWER, FM_LATITUDE, FM_BALANCE, FM_SATURATION,
        FM_BLACK_TARGET, FM_GREY_TARGET, FM_WHITE_TARGET,
        FM_VERSION, FM_PRESERVE_COLOR, FM_HIGHLIGHTS, FM_SHADOWS, FM_CUSTOM_GREY, FM_AUTO_HARDNESS,
        FM_HQ_RECONSTRUCTION, FM_NOISE_LEVEL, FM_NOISE_DISTRIBUTION, FM_COMPENSATE_ICC_BLACK, FM_SPLINE_VERSION,
    )

    /** filmicrgb v6 introspection defaults (reload_defaults keeps them for a non-raw image and display-referred). */
    fun filmicDefaults(): ByteArray {
        val b = ByteBuffer.allocate(FILMIC_SIZE).order(ByteOrder.LITTLE_ENDIAN)
        FILMIC.forEach { f ->
            if (f.toggle || f.choices != null || f.integer) b.putInt(f.offset, Math.round(f.neutral)) else b.putFloat(f.offset, f.neutral)
        }
        return b.array()
    }

    /**
     * Hot pixels (hotpixels v1, 16 bytes, darktable 5.6.2 hotpixels.c): the threshold and strength sliders (both 4
     * digits in the GUI) plus the "detect by 3 neighbors" (permissive) and "mark fixed pixels" (markfixed) toggles, in
     * the desktop's widget order. The module works on raw pixels (its blend colorspace is raw, like highlights).
     */
    private fun hp(offset: Int, id: String, label: String, min: Float, max: Float, neutral: Float, toggle: Boolean = false) =
        Field("hotpixels", 1, 16, offset, id = id, label = label, min = min, max = max, neutral = neutral,
            toggle = toggle, decimals = if (toggle) 0 else 4)

    val HP_THRESHOLD = hp(4, "hpThreshold", "Threshold", 0f, 1f, 0.05f)
    val HP_STRENGTH = hp(0, "hpStrength", "Strength", 0f, 1f, 0.25f)
    val HP_PERMISSIVE = hp(12, "hpPermissive", "Detect by 3 neighbors", 0f, 1f, 0f, toggle = true)
    val HP_MARKFIXED = hp(8, "hpMarkfixed", "Mark fixed pixels", 0f, 1f, 0f, toggle = true)
    val HOTPIXELS = listOf(HP_THRESHOLD, HP_STRENGTH, HP_PERMISSIVE, HP_MARKFIXED)

    /**
     * Raw chromatic aberrations (cacorrect v2, 8 bytes, darktable 5.6.2 cacorrect.c — not to be confused with
     * cacorrectrgb "chromatic aberrations", which works in RGB after demosaic): the iterations combobox (the enum
     * starts at 1: once..five times, default twice) and the "avoid colorshift" toggle, in the desktop's widget
     * order. Bayer raw only, and it supports no blending.
     */
    val CA_ITERATIONS = Field(
        "cacorrect", 2, 8, 4, id = "caIterations", label = "Iterations", min = 1f, max = 5f, neutral = 2f,
        choices = listOf("once", "twice", "three times", "four times", "five times"), values = listOf(1, 2, 3, 4, 5),
        decimals = 0,
    )
    val CA_AVOIDSHIFT = Field(
        "cacorrect", 2, 8, 0, id = "caAvoidshift", label = "Avoid colorshift", min = 0f, max = 1f, neutral = 0f,
        toggle = true, decimals = 0,
    )
    val CACORRECT = listOf(CA_ITERATIONS, CA_AVOIDSHIFT)

    /**
     * Chromatic aberrations (cacorrectrgb v1, 20 bytes, darktable 5.6.2 cacorrectrgb.c — the RGB module after
     * demosaic; cacorrect is "raw chromatic aberrations"): the guide-channel combobox (red/green/blue), the
     * radius and strength sliders (radius soft range 1..20 as in `reload_defaults`), then the "advanced
     * parameters" section with the correction-mode combobox and the "very large chromatic aberration" toggle, in
     * the desktop's widget order. RGB blend.
     */
    const val CR_ADVANCED_SECTION = "advanced parameters"
    private fun cr(
        offset: Int, id: String, label: String, min: Float, max: Float, neutral: Float,
        choices: List<String>? = null, toggle: Boolean = false, section: String? = null, softMax: Float = max,
    ) = Field(
        "cacorrectrgb", 1, 20, offset, id = id, label = label, min = min, max = max, neutral = neutral,
        choices = choices, toggle = toggle, section = section, softMin = min, softMax = softMax,
        decimals = if (toggle || choices != null) 0 else 2,
    )

    val CR_GUIDE = cr(0, "crGuide", "Guide", 0f, 2f, 1f, choices = listOf("red", "green", "blue"))
    val CR_RADIUS = cr(4, "crRadius", "Radius", 1f, 500f, 5f, softMax = 20f)
    val CR_STRENGTH = cr(8, "crStrength", "Strength", 0f, 4f, 0.5f)
    val CR_MODE = cr(
        12, "crMode", "Correction mode", 0f, 2f, 0f, choices = listOf("standard", "darken only", "brighten only"),
        section = CR_ADVANCED_SECTION,
    )
    val CR_REFINE = cr(16, "crRefine", "Very large chromatic aberration", 0f, 1f, 0f, toggle = true, section = CR_ADVANCED_SECTION)
    val CACORRECT_RGB = listOf(CR_GUIDE, CR_RADIUS, CR_STRENGTH, CR_MODE, CR_REFINE)

    /**
     * Grain (grain v2, 16 bytes, darktable 5.6.2 grain.c): the channel combobox (hue/saturation/lightness/RGB —
     * the desktop GUI does not show it, presets change it), the coarseness slider (shown as film ISO: scale x
     * 213.2, 0 digits), the strength and the mid-tones bias (both "%"). Works in Lab and supports blending.
     */
    const val GRAIN_SCALE_FACTOR = 213.2f
    val GR_CHANNEL = Field(
        "grain", 2, 16, 0, id = "grChannel", label = "Channel", min = 0f, max = 3f, neutral = 2f,
        choices = listOf("hue", "saturation", "lightness", "RGB"), decimals = 0,
    )
    val GR_SCALE = Field(
        "grain", 2, 16, 4, id = "grScale", label = "Coarseness", min = 20f / GRAIN_SCALE_FACTOR,
        max = 6400f / GRAIN_SCALE_FACTOR, neutral = 1600f / GRAIN_SCALE_FACTOR, displayScale = GRAIN_SCALE_FACTOR,
        decimals = 0,
    )
    val GR_STRENGTH = Field("grain", 2, 16, 8, id = "grStrength", label = "Strength", min = 0f, max = 100f, neutral = 25f)
    val GR_MIDTONES = Field("grain", 2, 16, 12, id = "grMidtones", label = "Mid-tones bias", min = 0f, max = 100f, neutral = 100f)
    val GRAIN = listOf(GR_CHANNEL, GR_SCALE, GR_STRENGTH, GR_MIDTONES)

    /**
     * Censorize (censorize v1, 16 bytes, darktable 5.6.2 censorize.c): the input blur radius, pixelization radius,
     * output blur radius and noise level, in the desktop's widget order. RGB blend.
     */
    private fun cz(offset: Int, id: String, label: String, min: Float, max: Float, neutral: Float, decimals: Int = 2) =
        Field("censorize", 1, 16, offset, id = id, label = label, min = min, max = max, neutral = neutral, decimals = decimals)

    val CZ_RADIUS_1 = cz(0, "czRadius1", "Input blur radius", 0f, 500f, 0f)
    val CZ_PIXELATE = cz(4, "czPixelate", "Pixelization radius", 0f, 500f, 0f)
    val CZ_RADIUS_2 = cz(8, "czRadius2", "Output blur radius", 0f, 500f, 0f)
    val CZ_NOISE = cz(12, "czNoise", "Noise level", 0f, 1f, 0f, decimals = 3)
    val CENSORIZE = listOf(CZ_RADIUS_1, CZ_PIXELATE, CZ_RADIUS_2, CZ_NOISE)

    /**
     * Blurs (blurs v1, 36 bytes, darktable 5.6.2 blurs.c): the radius (soft range to 64 px as on desktop), the
     * blur-type combobox (lens/motion/gaussian) and the per-type sliders — lens: diaphragm blades, concavity,
     * linearity, rotation; motion: direction, curvature, offset; gaussian shows only the radius. Rotation and
     * direction are radians natively, degrees on desktop. RGB blend.
     */
    const val BLUR_LENS = 0
    const val BLUR_MOTION = 1
    const val BLUR_GAUSSIAN = 2
    private const val RAD_2_DEG = 57.2957795f
    private fun bl(
        offset: Int, id: String, label: String, min: Float, max: Float, neutral: Float, integer: Boolean = false,
        mode: Int? = null, softMax: Float = max, displayScale: Float = 1f, decimals: Int = 2,
    ) = Field(
        "blurs", 1, 36, offset, id = id, label = label, min = min, max = max, neutral = neutral, integer = integer,
        mode = mode, softMin = min, softMax = softMax, displayScale = displayScale, decimals = decimals,
    )

    val BL_RADIUS = bl(4, "blRadius", "Radius", 4f, 256f, 8f, integer = true, softMax = 64f, decimals = 0)
    val BL_TYPE = Field(
        "blurs", 1, 36, 0, id = "blType", label = "Blur type", min = 0f, max = 2f, neutral = 0f,
        choices = listOf("lens", "motion", "gaussian"), decimals = 0,
    )
    val BL_BLADES = bl(8, "blBlades", "Diaphragm blades", 3f, 11f, 5f, integer = true, mode = BLUR_LENS, decimals = 0)
    val BL_CONCAVITY = bl(12, "blConcavity", "Concavity", 1f, 9f, 1f, mode = BLUR_LENS)
    val BL_LINEARITY = bl(16, "blLinearity", "Linearity", 0f, 1f, 1f, mode = BLUR_LENS)
    val BL_ROTATION = bl(20, "blRotation", "Rotation", -1.5707964f, 1.5707964f, 0f, mode = BLUR_LENS, displayScale = RAD_2_DEG, decimals = 1)
    val BL_ANGLE = bl(24, "blAngle", "Direction", -3.1415927f, 3.1415927f, 0f, mode = BLUR_MOTION, displayScale = -RAD_2_DEG, decimals = 1)
    val BL_CURVATURE = bl(28, "blCurvature", "Curvature", -2f, 2f, 0f, mode = BLUR_MOTION)
    val BL_OFFSET = bl(32, "blOffset", "Offset", -1f, 1f, 0f, mode = BLUR_MOTION)
    val BLURS = listOf(
        BL_RADIUS, BL_TYPE, BL_BLADES, BL_CONCAVITY, BL_LINEARITY, BL_ROTATION, BL_ANGLE, BL_CURVATURE, BL_OFFSET,
    )

    /**
     * Enlarge canvas (enlargecanvas v1, 20 bytes, darktable 5.6.2 enlargecanvas.c): the percent sliders of the
     * four sides and the border color combobox (green/red/blue/black/white), in the desktop's widget order. No
     * blending support (its flags() sets no IOP_FLAGS_SUPPORTS_BLENDING).
     */
    private fun ec(offset: Int, id: String, label: String) =
        Field("enlargecanvas", 1, 20, offset, id = id, label = label, min = 0f, max = 100f, neutral = 0f)

    val EC_LEFT = ec(0, "ecLeft", "Percent left")
    val EC_RIGHT = ec(4, "ecRight", "Percent right")
    val EC_TOP = ec(8, "ecTop", "Percent top")
    val EC_BOTTOM = ec(12, "ecBottom", "Percent bottom")
    val EC_COLOR = Field(
        "enlargecanvas", 1, 20, 16, id = "ecColor", label = "Color", min = 0f, max = 4f, neutral = 0f,
        choices = listOf("green", "red", "blue", "black", "white"), decimals = 0,
    )
    val ENLARGE_CANVAS = listOf(EC_LEFT, EC_RIGHT, EC_TOP, EC_BOTTOM, EC_COLOR)

    /**
     * Framing (op "borders", v4, 120 bytes, darktable 5.6.2 borders.c — its `name()` is "framing"): the basis
     * combobox and the border size in percent of it, the aspect ratio combobox (float presets: 0 = image aspect,
     * -1 = constant border, otherwise width/height — [Field.floatChoices]) with a custom ratio slider for any
     * other value, the orientation and the picture position in percent, then the border color and the frame
     * line (size/offset in percent of the border, color). `max_border_size` (offset 112) only matters to
     * legacy_params in v4 and gets no control. No blending support (no IOP_FLAGS_SUPPORTS_BLENDING).
     */
    private const val BORDERS = "borders"
    const val FR_BORDER_SECTION = "border color"
    const val FR_FRAME_SECTION = "frame line"
    private fun frRgb(offset: Int, prefix: String, section: String, neutral: Float) =
        listOf("Red", "Green", "Blue").mapIndexed { i, name ->
            Field(
                BORDERS, 4, 120, offset + 4 * i, id = prefix + name.first(), label = name,
                min = 0f, max = 1f, neutral = neutral, section = section, decimals = 2,
            )
        }

    val FR_BASIS = Field(
        BORDERS, 4, 120, 116, id = "frBasis", label = "Basis", min = 0f, max = 4f, neutral = 0f,
        choices = listOf("auto", "width", "height", "shorter side", "longer side"), decimals = 0,
    )
    val FR_SIZE = Field(
        BORDERS, 4, 120, 40, id = "frSize", label = "Border size", min = 0f, max = 0.5f, neutral = 0.1f,
        displayScale = 100f, decimals = 2,
    )
    val FR_ASPECT = Field(
        BORDERS, 4, 120, 12, id = "frAspect", label = "Aspect ratio", min = -1f, max = 3f, neutral = -1f,
        choices = listOf(
            "image", "3:1", "95:33", "CinemaScope 2.39:1", "2:1", "16:9", "5:3", "US Legal 8.5x14", "golden cut",
            "16:10", "3:2 (4x6, 10x15cm)", "A4", "DIN", "7:5", "4:3", "US Letter 8.5x11", "14:11", "5:4 (8x10)",
            "square", "constant border",
        ),
        floatChoices = listOf(
            0f, 3f, 95f / 33f, 2.39f, 2f, 16f / 9f, 5f / 3f, 14f / 8.5f, 1.61803398874989479f, 16f / 10f,
            3f / 2f, 297f / 210f, 1.41421356237309504880.toFloat(), 7f / 5f, 4f / 3f, 11f / 8.5f, 14f / 11f,
            5f / 4f, 1f, -1f,
        ),
        decimals = 2,
    )
    /** The same float as [FR_ASPECT], as a slider for a custom ratio; hidden for image/constant border. */
    val FR_ASPECT_CUSTOM = Field(
        BORDERS, 4, 120, 12, id = "frAspectCustom", label = "Custom aspect ratio", min = 1f, max = 3f, neutral = 1.5f,
        shownWhen = { read -> read(FR_ASPECT) > 0f }, decimals = 2,
    )
    val FR_ORIENT = Field(
        BORDERS, 4, 120, 36, id = "frOrient", label = "Orientation", min = 0f, max = 2f, neutral = 0f,
        choices = listOf("auto", "portrait", "landscape"), decimals = 0,
    )
    val FR_POS_H = Field(
        BORDERS, 4, 120, 44, id = "frPosH", label = "Horizontal position", min = 0f, max = 1f, neutral = 0.5f,
        displayScale = 100f, decimals = 1,
    )
    val FR_POS_V = Field(
        BORDERS, 4, 120, 68, id = "frPosV", label = "Vertical position", min = 0f, max = 1f, neutral = 0.5f,
        displayScale = 100f, decimals = 1,
    )
    val FR_COLOR = frRgb(0, "frColor", FR_BORDER_SECTION, 1f)
    val FR_FRAME_SIZE = Field(
        BORDERS, 4, 120, 92, id = "frFrameSize", label = "Size", min = 0f, max = 1f, neutral = 0f,
        section = FR_FRAME_SECTION, displayScale = 100f, decimals = 2,
    )
    val FR_FRAME_OFFSET = Field(
        BORDERS, 4, 120, 96, id = "frFrameOffset", label = "Offset", min = 0f, max = 1f, neutral = 0.5f,
        section = FR_FRAME_SECTION, displayScale = 100f, decimals = 2,
    )
    val FR_FRAME_COLOR = frRgb(100, "frFrameColor", FR_FRAME_SECTION, 0f)
    /** Display order as in the desktop's gui_init: basis, size, aspect, orientation, position, colors, frame line. */
    val FRAMING = listOf(FR_BASIS, FR_SIZE, FR_ASPECT, FR_ASPECT_CUSTOM, FR_ORIENT, FR_POS_H, FR_POS_V) +
        FR_COLOR + listOf(FR_FRAME_SIZE, FR_FRAME_OFFSET) + FR_FRAME_COLOR

    /**
     * Retouch (retouch v3, 13260 bytes, darktable 5.6.2 retouch.c): `rt_forms[300]` of 44 bytes each (formid, scale,
     * algorithm, blur_type, blur_radius, fill_mode, fill_color[3], fill_brightness, distort_mode) at offset 0 —
     * coded by [RetouchForms], not a [Field] — then the scalars at 13200+: algorithm (the desktop's default for
     * newly drawn forms; heal per darktableconfig's default_algo), num_scales/curr_scale/merge_from_scale (the
     * wavelet decompose bar: 0 = original image, 1..15 detail scales, num_scales+1 = residual), preview_levels[3]
     * (single-scale preview only — no control), blur_type/blur_radius, fill_mode/fill_color/fill_brightness and
     * max_heal_iter (no desktop slider). The blur/fill controls show only in their algorithm mode, like bilat's.
     * RGB module with blending, but IOP_FLAGS_NO_MASKS: the card gets the dedicated retouch editor instead of the
     * generic mask button.
     */
    private const val RT = "retouch"
    const val RETOUCH_SIZE = 13260
    const val RETOUCH_FORMS = 300
    const val RETOUCH_FORM_SIZE = 44
    const val RETOUCH_MAX_SCALES = 15
    const val RT_ALGORITHM_NONE = 0
    const val RT_ALGORITHM_CLONE = 1
    const val RT_ALGORITHM_HEAL = 2
    const val RT_ALGORITHM_BLUR = 3
    const val RT_ALGORITHM_FILL = 4
    private fun rt(
        offset: Int, id: String, label: String, min: Float, max: Float, neutral: Float,
        choices: List<String>? = null, integer: Boolean = false, mode: Int? = null, decimals: Int = 2,
        displayScale: Float = 1f, unselectable: Set<Int> = emptySet(),
        shownWhen: (((Field) -> Float) -> Boolean)? = null,
    ) = Field(
        RT, 3, RETOUCH_SIZE, offset, id = id, label = label, min = min, max = max, neutral = neutral,
        choices = choices, integer = integer, mode = mode, decimals = decimals, displayScale = displayScale,
        unselectable = unselectable, shownWhen = shownWhen,
    )

    /** The wavelet scale fields are set on the "Edit retouch" view's decompose bar; the card shows a summary note. */
    private val RT_ON_BAR: ((Field) -> Float) -> Boolean = { false }

    val RT_ALGORITHM = rt(
        13200, "rtAlgorithm", "Algorithm", 0f, 4f, RT_ALGORITHM_HEAL.toFloat(),
        choices = listOf("unused", "clone", "heal", "blur", "fill"), unselectable = setOf(RT_ALGORITHM_NONE), decimals = 0,
    )
    val RT_NUM_SCALES = rt(13204, "rtNumScales", "Number of scales", 0f, RETOUCH_MAX_SCALES.toFloat(), 0f, integer = true, decimals = 0, shownWhen = RT_ON_BAR)
    val RT_CURR_SCALE = rt(13208, "rtCurrScale", "Current scale", 0f, (RETOUCH_MAX_SCALES + 1).toFloat(), 0f, integer = true, decimals = 0, shownWhen = RT_ON_BAR)
    val RT_MERGE_FROM = rt(13212, "rtMergeFrom", "Merge from scale", 0f, (RETOUCH_MAX_SCALES + 1).toFloat(), 0f, integer = true, decimals = 0, shownWhen = RT_ON_BAR)
    /**
     * The "preview single scale" levels (preview_levels[3], RETOUCH_PREVIEW_LVL_MIN..MAX = -3..3, defaults -3, 0, 3), set
     * in "Edit retouch" while a wavelet scale is displayed; not card controls, so not in [RETOUCH].
     */
    val RT_PREVIEW_LEVELS = listOf("Levels black", "Levels gray", "Levels white").mapIndexed { i, label ->
        rt(13216 + 4 * i, "rtPreviewLevel$i", label, -3f, 3f, listOf(-3f, 0f, 3f)[i], shownWhen = RT_ON_BAR)
    }
    val RT_BLUR_TYPE = rt(
        13228, "rtBlurType", "Blur type", 0f, 1f, 0f, choices = listOf("gaussian", "bilateral"), mode = RT_ALGORITHM_BLUR, decimals = 0,
    )
    val RT_BLUR_RADIUS = rt(13232, "rtBlurRadius", "Blur radius", 0.1f, 200f, 10f, mode = RT_ALGORITHM_BLUR)
    val RT_FILL_MODE = rt(
        13236, "rtFillMode", "Fill mode", 0f, 1f, 0f, choices = listOf("erase", "color"), mode = RT_ALGORITHM_FILL, decimals = 0,
    )
    val RT_FILL_COLOR = listOf("Red", "Green", "Blue").mapIndexed { i, name ->
        rt(13240 + 4 * i, "rtFillColor" + name.first(), name, 0f, 1f, 0f, mode = RT_ALGORITHM_FILL)
    }
    val RT_FILL_BRIGHTNESS = rt(
        13252, "rtFillBrightness", "Brightness", -1f, 1f, 0f, mode = RT_ALGORITHM_FILL, displayScale = 100f,
    )
    /** Display order as in the desktop's gui_init: algorithm, wavelet bar, then the blur/fill sections. */
    val RETOUCH = listOf(
        RT_ALGORITHM, RT_NUM_SCALES, RT_CURR_SCALE, RT_MERGE_FROM, RT_BLUR_TYPE, RT_BLUR_RADIUS, RT_FILL_MODE,
    ) + RT_FILL_COLOR + listOf(RT_FILL_BRIGHTNESS)

    /**
     * Color harmonizer (colorharmonizer v1, 60 bytes, darktable 5.6.2 colorharmonizer.c): the harmony rule
     * combobox, the anchor hue, then — in custom mode — the node count and the per-node hue sliders, otherwise the
     * read-only swatch row (drawn by the panel, not a field); then pull strength, pull width, neutral color
     * protection, smoothing and the per-node saturation sliders in a "saturation" section. Hue fields are stored
     * as UCS fractions but edited in RYB wheel degrees like the desktop ([Field.ucsHue], [ColorHarmonizerMath]).
     * RGB blend.
     */
    const val CH_SAT_SECTION = "saturation"
    private fun ch(
        offset: Int, id: String, label: String, min: Float, max: Float, neutral: Float,
        choices: List<String>? = null, integer: Boolean = false, ucsHue: Boolean = false,
        shownWhen: (((Field) -> Float) -> Boolean)? = null, section: String? = null,
        decimals: Int = 2, displayScale: Float = 1f,
    ) = Field(
        "colorharmonizer", 1, 60, offset, id = id, label = label, min = min, max = max, neutral = neutral,
        choices = choices, integer = integer, ucsHue = ucsHue, shownWhen = shownWhen, section = section,
        decimals = decimals, displayScale = displayScale,
    )

    /** The number of harmony nodes the current rule places on the wheel (the custom rule's count slider decides). */
    private fun chNodeCount(read: (Field) -> Float): Int {
        val rule = Math.round(read(CH_RULE))
        return if (rule == ColorHarmonizerMath.RULE_CUSTOM) Math.round(read(CH_NUM_NODES))
        else ColorHarmonizerMath.nodeCount(rule)
    }

    val CH_RULE = ch(0, "chRule", "Harmony rule", 0f, 9f, 3f, choices = ColorHarmonizerMath.RULE_CHOICES, decimals = 0)
    val CH_ANCHOR = ch(
        4, "chAnchor", "Anchor hue", 0f, 360f, ColorHarmonizerMath.ucsToRyb(0.1f) * 360f, ucsHue = true, decimals = 1,
        shownWhen = { read -> Math.round(read(CH_RULE)) != ColorHarmonizerMath.RULE_CUSTOM },
    )
    val CH_NUM_NODES = ch(
        36, "chNumNodes", "Nodes", 2f, 4f, 4f, integer = true, decimals = 0,
        shownWhen = { read -> Math.round(read(CH_RULE)) == ColorHarmonizerMath.RULE_CUSTOM },
    )
    val CH_CUSTOM_HUE = (0 until ColorHarmonizerMath.MAX_NODES).map { i ->
        ch(
            20 + 4 * i, "chCustomHue$i", "Node ${i + 1} hue", 0f, 360f, 0f, ucsHue = true, decimals = 1,
            shownWhen = { read -> Math.round(read(CH_RULE)) == ColorHarmonizerMath.RULE_CUSTOM && i < Math.round(read(CH_NUM_NODES)) },
        )
    }
    val CH_PULL_STRENGTH = ch(8, "chPullStrength", "Pull strength", 0f, 1f, 0f)
    val CH_NEUTRAL_PROTECTION = ch(12, "chNeutralProtection", "Neutral color protection", 0f, 1f, 0.5f)
    val CH_PULL_WIDTH = ch(16, "chPullWidth", "Pull width", 0.25f, 4f, 1f)
    val CH_SMOOTHING = ch(56, "chSmoothing", "Smoothing", 0f, 2f, 0f)
    val CH_SATURATION = (0 until ColorHarmonizerMath.MAX_NODES).map { i ->
        ch(
            40 + 4 * i, "chSat$i", "Hue ${i + 1}", 0f, 2f, 1f, section = CH_SAT_SECTION,
            decimals = 0, displayScale = 100f,
            shownWhen = { read -> i < chNodeCount(read) },
        )
    }
    /** Display order as in the desktop's gui_init: rule, anchor, node count, custom rows, the rest, saturation section. */
    val COLOR_HARMONIZER = listOf(CH_RULE, CH_ANCHOR, CH_NUM_NODES) + CH_CUSTOM_HUE +
        listOf(CH_PULL_STRENGTH, CH_PULL_WIDTH, CH_NEUTRAL_PROTECTION, CH_SMOOTHING) + CH_SATURATION

    /**
     * Color equalizer (colorequal v4, 128 bytes, darktable 5.6.2 colorequal.c): the guided-filter options (saturation
     * threshold, hue curve, contrast, white level, hue analysis radius, effect radius, use guided filter), then the
     * 8 saturation, 8 hue and 8 brightness nodes (red, orange, yellow, green, cyan, blue, lavender, magenta) and the
     * node placement. Tabs as on desktop: hue, saturation, brightness and options (see ColorEqualizerScreens).
     * Saturation and brightness show like bauhaus' "%" format with offset -100 (1.0 = +0 %), hues in degrees.
     */
    val CE_PAGES = listOf("hue", "saturation", "brightness", "options")
    val CE_NODE_NAMES = listOf("red", "orange", "yellow", "green", "cyan", "blue", "lavender", "magenta")
    private fun ce(
        offset: Int, id: String, label: String, min: Float, max: Float, neutral: Float, page: String?,
        decimals: Int = 2, displayScale: Float = 1f, displayOffset: Float = 0f, softMin: Float = min, softMax: Float = max,
        toggle: Boolean = false,
    ) = Field(
        "colorequal", 4, 128, offset, id = id, label = label, min = min, max = max, neutral = neutral, page = page,
        decimals = decimals, displayScale = displayScale, displayOffset = displayOffset, softMin = softMin,
        softMax = softMax, toggle = toggle,
    )

    val CE_THRESHOLD = ce(0, "ceThreshold", "Saturation threshold", 0f, 0.3f, 0.1f, "options", decimals = 1, displayScale = 100f)
    val CE_SMOOTHING_HUE = ce(4, "ceSmoothingHue", "Hue curve", 0.05f, 2f, 1f, "options")
    val CE_CONTRAST = ce(8, "ceContrast", "Contrast", -1f, 1f, 0f, "options", decimals = 3)
    val CE_WHITE_LEVEL = ce(12, "ceWhiteLevel", "White level", -2f, 16f, 1f, "options", softMin = -2f, softMax = 2f)
    val CE_CHROMA_SIZE = ce(16, "ceChromaSize", "Hue analysis radius", 1f, 10f, 1.5f, "options", decimals = 1)
    val CE_PARAM_SIZE = ce(20, "ceParamSize", "Effect radius", 1f, 128f, 1f, "options", decimals = 1)
    val CE_USE_FILTER = ce(24, "ceUseFilter", "Use guided filter", 0f, 1f, 1f, "options", toggle = true)
    private fun ceNode(group: Int, page: String, prefix: String, min: Float, max: Float, neutral: Float, percent: Boolean) =
        CE_NODE_NAMES.mapIndexed { i, name ->
            ce(
                28 + 32 * group + 4 * i, prefix + name.replaceFirstChar { it.uppercase() },
                name.replaceFirstChar { it.uppercase() }, min, max, neutral, page,
                displayScale = if (percent) 100f else 1f, displayOffset = if (percent) -100f else 0f,
            )
        }
    val CE_SATURATION = ceNode(0, "saturation", "ceSat", 0f, 2f, 1f, percent = true)
    val CE_HUE = ceNode(1, "hue", "ceHue", -180f, 180f, 0f, percent = false)
    val CE_BRIGHTNESS = ceNode(2, "brightness", "ceBright", 0f, 2f, 1f, percent = true)
    val CE_HUE_SHIFT = ce(124, "ceHueShift", "Node placement", -23f, 23f, 0f, null, decimals = 0)
    /** The node sliders of a tab, in node order. */
    fun ceNodes(page: String): List<Field> = when (page) {
        "hue" -> CE_HUE
        "saturation" -> CE_SATURATION
        "brightness" -> CE_BRIGHTNESS
        else -> emptyList()
    }
    /** Display order: node placement, the node sliders of the three tabs, then the options section. */
    val COLOR_EQUALIZER = listOf(CE_HUE_SHIFT) + CE_HUE + CE_SATURATION + CE_BRIGHTNESS + listOf(
        CE_WHITE_LEVEL, CE_SMOOTHING_HUE, CE_USE_FILTER, CE_CHROMA_SIZE, CE_THRESHOLD, CE_CONTRAST, CE_PARAM_SIZE,
    )
    val ALL = listOf(
        EXPOSURE, EXPOSURE_BLACK, EXPOSURE_COMPENSATE_BIAS, EXPOSURE_COMPENSATE_HILITE) + LOCAL_CONTRAST +
        listOf(SHARPEN_RADIUS, SHARPEN_AMOUNT, SHARPEN_THRESHOLD) + WHITE_BALANCE + WB_PRESET +
        COLOR_CALIBRATION + CC_X + CC_Y + COLOR_BALANCE_RGB + PRIMARIES + NLMEANS + ORIENTATION + CROP + HIGHLIGHTS +
        ASHIFT + ASHIFT_READ_ONLY + LENS + LENS_HAS_BEEN_SET + LENS_CAMERA + LENS_LENS + VIGNETTE + TONE_EQUAL + SIGMOID +
        HAZEREMOVAL + HOTPIXELS + CACORRECT + CACORRECT_RGB + GRAIN + CENSORIZE + BLURS + ENLARGE_CANVAS +
        FRAMING + RETOUCH + COLOR_HARMONIZER + COLOR_EQUALIZER + DENOISEPROFILE + RASTERFILE + GRADUATEDND + AGX + FILMIC +
        ATROUS + DIFFUSE + RAWPREPARE + DEMOSAIC + COLORIN + CI_FILENAME + CI_WORK_FILENAME + COLOROUT + CO_FILENAME +
        RGB_CURVE + RGB_LEVELS + BLOOM

    /**
     * Default params of modules the default history does not contain (the engine switches them on with their first
     * edit): bilat mode 1, sigma 0.5/0.5, detail 0.25, midtone 0.5; sharpen 2.0/0.5/0.5; colorbalancergb neutral
     * grading, fall-offs 1, gray fulcrums 0.1845, saturation formula UCS; vignette 80/50 % fall-off, -0.5 brightness
     * and saturation, centered, shape 1, no dithering, unbound.
     *
     * With [raw] `false` (JPEG, PNG, TIFF, ...) also the modules a RAW history always holds, with the image-independent
     * defaults desktop darktable 5.6.2 gives a non-raw image in both workflows: exposure manual 0 EV, black 0,
     * deflicker 50 %/-4 EV, no bias compensation, highlight compensation on; white balance coefficients 1/1/1/1 "as
     * shot"; color calibration identity mixer, CAT16 with illuminant D 5003 K (x = y = 0.333), gamut compression 1,
     * clipping on, version 2. On a RAW they depend on the camera, so `null` there: only an existing instance is edited.
     *
     * Crop's default is the full image with ratio -1/-1 for RAW and JPEG in both workflows (the image's `usercrop`,
     * which only some DNGs set; such a DNG's history is not checked here).
     *
     * Highlight reconstruction on a non-raw image: clip mode, clip 1, iterations 30, scales 6 (128 px), candidating
     * 0.4, combine 2, rest 0 (blendL 1), as desktop writes in both workflows. A RAW's history always holds it (opposed,
     * with a camera-dependent clip), so `null` there.
     *
     * Rotate and perspective for RAW and non-raw images in both workflows: generic mode, orthocorr 100, aspect 1,
     * "largest area" cropping with full margins, no drawn lines. Desktop writes the image's EXIF focal length and crop
     * factor; the app writes ashift's own defaults 28 mm / 1. Generic mode does not use them, so the pixels are the
     * same; only the bytes differ (see docs/native-engine.md).
     *
     * Lens correction on a non-raw image: the neutral Lensfun-method defaults with empty camera/lens strings and
     * `has_been_set` on (so desktop keeps the app's params instead of re-running its EXIF autodetection). On a RAW
     * the defaults are camera-dependent, so `null` there: only an existing instance is edited.
     */
    fun defaultParams(operation: String, raw: Boolean = true, sceneReferred: Boolean = true): ByteArray? = when (operation) {
        "bilat" -> ByteBuffer.allocate(20).order(ByteOrder.LITTLE_ENDIAN)
            .putInt(1).putFloat(0.5f).putFloat(0.5f).putFloat(0.25f).putFloat(0.5f).array()
        "sharpen" -> ByteBuffer.allocate(12).order(ByteOrder.LITTLE_ENDIAN).putFloat(2f).putFloat(0.5f).putFloat(0.5f).array()
        "colorbalancergb" -> ByteBuffer.allocate(132).order(ByteOrder.LITTLE_ENDIAN)
            .putFloat(48, 1f).putFloat(56, 1f).putFloat(112, 0.1845f).putFloat(120, 0.1845f).putInt(128, 1).array()
        "exposure" -> if (raw) null else ByteBuffer.allocate(28).order(ByteOrder.LITTLE_ENDIAN)
            .putFloat(12, 50f).putFloat(16, -4f).putInt(24, 1).array()
        "temperature" -> if (raw) null else ByteBuffer.allocate(20).order(ByteOrder.LITTLE_ENDIAN)
            .putFloat(1f).putFloat(1f).putFloat(1f).putFloat(1f).putInt(0).array()
        "channelmixerrgb" -> if (raw) null else ByteBuffer.allocate(160).order(ByteOrder.LITTLE_ENDIAN)
            .putFloat(0, 1f).putFloat(20, 1f).putFloat(40, 1f)
            .putInt(120, 2).putInt(124, 2).putInt(128, 4).putInt(132, 1)
            .putFloat(136, 0.333f).putFloat(140, 0.333f).putFloat(144, 5003f).putFloat(148, 1f)
            .putInt(152, 1).putInt(156, 2).array()
        "crop" -> ByteBuffer.allocate(24).order(ByteOrder.LITTLE_ENDIAN)
            .putFloat(0f).putFloat(0f).putFloat(1f).putFloat(1f).putInt(-1).putInt(-1).array()
        "vignette" -> ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
            .putFloat(0, 80f).putFloat(4, 50f).putFloat(8, -0.5f).putFloat(12, -0.5f)
            .putFloat(28, 1f).putFloat(32, 1f).putInt(36, 0).putInt(40, 1).array()
        "toneequal" -> ByteBuffer.allocate(72).order(ByteOrder.LITTLE_ENDIAN)
            .putFloat(36, 5f).putFloat(40, 1.414213562f).putFloat(44, 1f)
            .putInt(60, 4).putInt(64, 1).putInt(68, 1).array()
        "sigmoid" -> ByteBuffer.allocate(56).order(ByteOrder.LITTLE_ENDIAN)
            .putFloat(0, 1.5f).putFloat(8, 100f).putFloat(12, 0.0152f).putFloat(20, 100f).array()
        // primaries v1 defaults: neutral tint and hues, unit purities
        "primaries" -> ByteBuffer.allocate(32).order(ByteOrder.LITTLE_ENDIAN)
            .putFloat(12, 1f).putFloat(20, 1f).putFloat(28, 1f).array()
        // nlmeans v2 defaults: patch size 2, strength 50, luma 0.5, chroma 1
        "nlmeans" -> ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN)
            .putFloat(0, 2f).putFloat(4, 50f).putFloat(8, 0.5f).putFloat(12, 1f).array()
        // hazeremoval v3 defaults: strength 0.2, distance 0.2, compatibility off, adaptive on
        "hazeremoval" -> ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN)
            .putFloat(0, 0.2f).putFloat(4, 0.2f).putInt(12, 1).array()
        // hotpixels v1 defaults: strength 0.25, threshold 0.05, markfixed and permissive off (image-independent)
        "hotpixels" -> ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN)
            .putFloat(0, 0.25f).putFloat(4, 0.05f).array()
        // bloom v1 defaults: size 20, threshold 90, strength 25
        "bloom" -> ByteBuffer.allocate(12).order(ByteOrder.LITTLE_ENDIAN)
            .putFloat(0, 20f).putFloat(4, 90f).putFloat(8, 25f).array()
        // denoiseprofile v12 defaults (image-independent: the noise profile autodetects from the EXIF, a[0] = -1):
        // patch size 1, search radius 7, strength 1, preserve shadows 1, bias 0, scattering 0, central pixel
        // weight 0.1, overshooting 1, mode wavelets, wavelet color mode Y0U0V0, all four toggles on, wavelet
        // curve x[c][b] = b/6 and y[c][b] = 0.5
        "denoiseprofile" -> ByteBuffer.allocate(416).order(ByteOrder.LITTLE_ENDIAN).also { b ->
            b.putFloat(0, 1f).putFloat(4, 7f).putFloat(8, 1f).putFloat(12, 1f).putFloat(16, 0f)
                .putFloat(20, 0f).putFloat(24, 0.1f).putFloat(28, 1f)
                .putFloat(32, -1f) // a[0]: autodetect the noise profile
                .putInt(56, 1) // mode: wavelets
            for (c in 0 until 6) for (band in 0 until 7) {
                b.putFloat(60 + (c * 7 + band) * 4, band / 6f)
                b.putFloat(228 + (c * 7 + band) * 4, 0.5f)
            }
            b.putInt(396, 1).putInt(400, 1).putInt(404, 1).putInt(408, 1).putInt(412, 1)
        }.array()
        // rasterfile v1 defaults: mode all RGB channels, empty path/file (image-independent); the module has
        // IOP_FLAGS_WRITE_RASTER only, so no blending (NO_BLEND_OPERATIONS)
        "rasterfile" -> ByteBuffer.allocate(4100).order(ByteOrder.LITTLE_ENDIAN).putInt(0, 7).array()
        // graduatednd v1 defaults (image-independent): density 1 EV, hardness 0 %, rotation 0, offset 50 %,
        // hue 0, saturation 0 (neutral gray)
        "graduatednd" -> ByteBuffer.allocate(24).order(ByteOrder.LITTLE_ENDIAN)
            .putFloat(0, 1f).putFloat(12, 50f).array()
        // atrous v2 defaults (image-independent, init): octaves 3, x = k/5 for every channel, y = 0.5 except the
        // luma/chroma thresholds (0), mix 1
        "atrous" -> ByteBuffer.allocate(AT_SIZE).order(ByteOrder.LITTLE_ENDIAN).also { b ->
            ATROUS.forEach { f -> if (f.integer) b.putInt(f.offset, Math.round(f.neutral)) else b.putFloat(f.offset, f.neutral) }
        }.array()
        // diffuse v2 defaults (image-independent, introspection): 1 iteration, radius span 8 px, everything else 0
        "diffuse" -> ByteBuffer.allocate(DF_SIZE).order(ByteOrder.LITTLE_ENDIAN).putInt(0, 1).putInt(8, 8).array()
        // rgbcurve v1 defaults (image-independent, init): every channel the identity (0,0)-(1,1) with 2 monotonic nodes,
        // linked channels, no middle-gray compensation, preserve colors by luminance
        "rgbcurve" -> ByteBuffer.allocate(RC_SIZE).order(ByteOrder.LITTLE_ENDIAN).also { b ->
            RGB_CURVE.forEach { f -> if (f.toggle || f.integer || f.choices != null) b.putInt(f.offset, Math.round(f.neutral)) else b.putFloat(f.offset, f.neutral) }
        }.array()
        // rgblevels v1 defaults (image-independent, init): black 0, gray 0.5, white 1 per channel, linked, luminance
        "rgblevels" -> ByteBuffer.allocate(RL_SIZE).order(ByteOrder.LITTLE_ENDIAN).also { b ->
            RGB_LEVELS.forEach { f -> if (f.choices != null) b.putInt(f.offset, Math.round(f.neutral)) else b.putFloat(f.offset, f.neutral) }
        }.array()
        // agx v7: reload_defaults gives the scene-referred workflows _set_scene_referred_default_params (the
        // default curve and look plus the Blender-like primaries); display-referred and "none" keep the
        // introspection defaults (unmodified primaries, both master ratios 1)
        "agx" -> agxDefaults(sceneReferred)
        // filmicrgb v6: reload_defaults moves black/white with the camera's exposure bias and computes the hardness on
        // a RAW in the scene-referred workflows (dt_image_is_matrix_correction_supported), so a RAW gets its defaults
        // from the engine (dd_host_module_defaults, EditSession.absentDefaults); a non-raw image keeps the
        // introspection defaults
        "filmicrgb" -> if (raw) null else filmicDefaults()
        // cacorrect v2 defaults: avoidshift off, iterations twice (image-independent; Bayer raw only at runtime)
        "cacorrect" -> ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN)
            .putInt(4, 2).array()
        // cacorrectrgb v1 defaults (reload_defaults sets them unconditionally): guide green, radius 5, strength
        // 0.5, standard mode, refine off
        "cacorrectrgb" -> ByteBuffer.allocate(20).order(ByteOrder.LITTLE_ENDIAN)
            .putInt(0, 1).putFloat(4, 5f).putFloat(8, 0.5f).array()
        // grain v2 defaults: channel lightness, coarseness 1600/213.2 (ISO 1600), strength 25, mid-tones bias 100
        "grain" -> ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN)
            .putInt(0, 2).putFloat(4, 1600f / GRAIN_SCALE_FACTOR).putFloat(8, 25f).putFloat(12, 100f).array()
        // censorize v1 defaults: input blur, pixelization, output blur and noise all 0 (image-independent)
        "censorize" -> ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN).array()
        // blurs v1 defaults: lens blur, radius 8 px, 5 blades, concavity 1, linearity 1, the rest 0
        "blurs" -> ByteBuffer.allocate(36).order(ByteOrder.LITTLE_ENDIAN)
            .putInt(4, 8).putInt(8, 5).putFloat(12, 1f).putFloat(16, 1f).array()
        // enlargecanvas v1 defaults: no enlargement on any side, green border (image-independent)
        "enlargecanvas" -> ByteBuffer.allocate(20).order(ByteOrder.LITTLE_ENDIAN).array()
        // retouch v3 defaults: no forms (rt_forms zeroed), algorithm heal (darktableconfig default_algo 2),
        // no wavelet scales, gaussian blur radius 10, fill erase with black color, max_heal_iter 2000
        // (image-independent)
        "retouch" -> ByteBuffer.allocate(RETOUCH_SIZE).order(ByteOrder.LITTLE_ENDIAN)
            .putInt(13200, RT_ALGORITHM_HEAL)
            // retouch.c init(): preview_levels RETOUCH_PREVIEW_LVL_MIN, 0, RETOUCH_PREVIEW_LVL_MAX
            .putFloat(13216, -3f).putFloat(13220, 0f).putFloat(13224, 3f)
            .putInt(13228, 0)
            .putFloat(13232, 10f)
            .putInt(13236, 0)
            .putFloat(13252, 0f)
            .putInt(13256, 2000).array()
        // borders v4 ("framing") defaults: white border, constant border (aspect -1), auto orientation, size
        // 10 % of the basis, picture centered, no frame line, frame line offset centered, black frame line,
        // max_border_size on (legacy-only in v4), auto basis (image-independent)
        "borders" -> ByteBuffer.allocate(120).order(ByteOrder.LITTLE_ENDIAN)
            .putFloat(0, 1f).putFloat(4, 1f).putFloat(8, 1f)
            .putFloat(12, -1f)
            .putInt(36, 0)
            .putFloat(40, 0.1f).putFloat(44, 0.5f).putFloat(68, 0.5f)
            .putFloat(96, 0.5f)
            .putInt(112, 1).putInt(116, 0).array()
        // colorharmonizer v1 defaults: complementary rule, anchor hue 0.1 (UCS), pull width 1, neutral protection
        // 0.5, 4 custom nodes at hue 0, per-node saturation 1, no smoothing (image-independent)
        "colorharmonizer" -> ByteBuffer.allocate(60).order(ByteOrder.LITTLE_ENDIAN)
            .putInt(0, 3).putFloat(4, 0.1f).putFloat(12, 0.5f).putFloat(16, 1f).putInt(36, 4)
            .putFloat(40, 1f).putFloat(44, 1f).putFloat(48, 1f).putFloat(52, 1f).array()
        // colorequal v4 defaults: threshold 0.1, hue curve 1, contrast 0, white level 1 EV, radii 1.5/1, guided
        // filter on, saturation/brightness nodes 1, hue nodes and node placement 0
        "colorequal" -> ByteBuffer.allocate(128).order(ByteOrder.LITTLE_ENDIAN).apply {
            putFloat(0, 0.1f).putFloat(4, 1f).putFloat(12, 1f).putFloat(16, 1.5f).putFloat(20, 1f).putInt(24, 1)
            for (i in 0 until 8) { putFloat(28 + 4 * i, 1f); putFloat(92 + 4 * i, 1f) }
        }.array()
        "highlights" -> if (raw) null else ByteBuffer.allocate(48).order(ByteOrder.LITTLE_ENDIAN)
            .putInt(0, HL_CLIP_MODE).putFloat(4, 1f).putFloat(16, 1f).putInt(24, 30).putInt(28, 6)
            .putFloat(32, 0.4f).putFloat(36, 2f).array()
        "ashift" -> ByteBuffer.allocate(ASHIFT_SIZE).order(ByteOrder.LITTLE_ENDIAN)
            .putFloat(16, 28f).putFloat(20, 1f).putFloat(24, 100f).putFloat(28, 1f).putInt(36, ASHIFT_CROP_LARGEST)
            .putFloat(44, 1f).putFloat(52, 1f).array()
        // Lens correction on a non-raw image: the neutral Lensfun-method defaults (the camera/lens strings stay
        // empty, so the engine applies no database correction until the desktop picks a lens). On a RAW they depend
        // on the camera's EXIF, so `null` there: only an existing instance is edited.
        "lens" -> if (raw) null else ByteBuffer.allocate(LENS_SIZE).order(ByteOrder.LITTLE_ENDIAN)
            .putInt(0, LENS_METHOD_LENSFUN).putInt(4, 7).putInt(8, 0)
            .putFloat(12, 1f).putFloat(16, 1f).putFloat(28, 1000f).putInt(32, 1)
            .putFloat(296, 1f).putFloat(300, 1f)
            .putFloat(304, 1f).putFloat(308, 1f).putFloat(312, 1f).putFloat(316, 1f).putFloat(320, 1f)
            .putFloat(328, 1f).putInt(332, 1)
            .putFloat(340, 0.5f).putFloat(344, 0.5f).array()
        else -> null
    }

    /** Whether some image kind lets [operation] be switched on when its history lacks it. */
    fun canAddAbsent(operation: String): Boolean = defaultParams(operation, raw = false) != null

    /**
     * agx.c v7 default params: the introspection defaults, and with [sceneReferred] reload_defaults'
     * _set_scene_referred_default_params (curve/look defaults with pivot x = 10/16.5 and _set_blenderlike_primaries).
     */
    fun agxDefaults(sceneReferred: Boolean): ByteArray {
        val b = ByteBuffer.allocate(AGX_SIZE).order(ByteOrder.LITTLE_ENDIAN)
        AGX.forEach { f -> if (f.toggle || f.choices != null) b.putInt(f.offset, Math.round(f.neutral)) else b.putFloat(f.offset, f.neutral) }
        // _set_default_curve_and_look_params: pivot x = -black / (white - black), in float like the C code
        b.putFloat(AGX_PIVOT_X.offset, 10f / (6.5f - -10f))
        if (sceneReferred) {
            b.putFloat(AGX_RED_INSET.offset, 0.29462451f).putFloat(AGX_GREEN_INSET.offset, 0.25861925f)
                .putFloat(AGX_BLUE_INSET.offset, 0.14641371f)
                .putFloat(AGX_RED_ROTATION.offset, 0.03540329f).putFloat(AGX_GREEN_ROTATION.offset, -0.02108586f)
                .putFloat(AGX_BLUE_ROTATION.offset, -0.06305724f)
                .putFloat(AGX_MASTER_OUTSET.offset, 1f).putFloat(AGX_MASTER_UNROTATION.offset, 0f)
                .putFloat(AGX_RED_OUTSET.offset, 0.290776401758f).putFloat(AGX_GREEN_OUTSET.offset, 0.263155400753f)
                .putFloat(AGX_BLUE_OUTSET.offset, 0.045810721815f)
                .putFloat(AGX_RED_UNROTATION.offset, 0.03540329f).putFloat(AGX_GREEN_UNROTATION.offset, -0.02108586f)
                .putFloat(AGX_BLUE_UNROTATION.offset, -0.06305724f)
        }
        return b.array()
    }

    /** Native blend state (blendop_version 14, no mask) of a module switched on by its first edit. */
    const val DEFAULT_BLEND_VERSION = "14"
    val DEFAULT_BLEND_HEX: String = "000000000200000018000000000000000000c84200000000000000000000000000000000" +
        "050000000000000000000000000000000000000001000000000000000000000000000000" +
        "000000000000803f0000803f00000000000000000000803f0000803f0000000000000000" +
        "0000803f0000803f00000000000000000000803f0000803f00000000000000000000803f" +
        "0000803f00000000000000000000803f0000803f00000000000000000000803f0000803f" +
        "00000000000000000000803f0000803f00000000000000000000803f0000803f00000000" +
        "000000000000803f0000803f00000000000000000000803f0000803f0000000000000000" +
        "0000803f0000803f00000000000000000000803f0000803f00000000000000000000803f" +
        "0000803f00000000000000000000803f0000803f00000000000000000000803f0000803f" +
        "000000000000000000000000000000000000000000000000000000000000000000000000" +
        "000000000000000000000000000000000000000000000000000000000000000000000000" +
        "00000000000000000000000000000000ffffffff00000000"

    /** Modules working in RGB that support blending: their default blend colorspace follows the workflow. */
    val RGB_BLEND_OPERATIONS =
        setOf("colorbalancergb", "exposure", "channelmixerrgb", "vignette", "toneequal", "sigmoid", "primaries",
            "colorequal", "hazeremoval", "cacorrectrgb", "censorize", "blurs", "colorharmonizer", "retouch",
            "denoiseprofile", "graduatednd", "agx", "filmicrgb", "diffuse", "rgbcurve", "rgblevels")

    /** Modules without blending support (darktable stores blend colorspace "none" for them). */
    val NO_BLEND_OPERATIONS =
        setOf("temperature", "crop", "ashift", "lens", "cacorrect", "enlargecanvas", "borders", "rasterfile",
            "rawprepare", "demosaic", "colorin", "colorout")

    /**
     * darktable 5.6.2's `IOP_FLAGS_DEPRECATED` modules (`src/develop/imageop.h`): desktop hides them from the
     * module-adding UI (`src/libs/modulegroups.c`), so they only exist in already-written histories. The app
     * treats them the same: rendered and exported when the opened sidecar has them, never editable, addable or
     * maskable — the UI shows a deprecated header only.
     */
    val DEPRECATED_OPERATIONS = setOf(
        "basicadj", "channelmixer", "clahe", "clipping", "colisa", "colortransfer", "defringe", "equalizer",
        "filmic", "globaltonemap", "invert", "levels", "relight", "spots", "vibrance", "zonesystem",
    )

    /** Modules blending in the raw colorspace (their default_colorspace is raw, without a pipe), in both workflows. */
    val RAW_BLEND_OPERATIONS = setOf("highlights", "hotpixels")

    /**
     * darktable blend.c default per module: RGB modules use display (3) or scene (4) RGB blending by workflow,
     * modules without blending colorspace none (0), raw modules raw (1), Lab modules Lab (2). Desktop darktable 5.6.2
     * writes exactly these bytes for a JPEG (verified for bilat, colorbalancergb, exposure, channelmixerrgb,
     * temperature and highlights, both workflows).
     */
    fun defaultBlendHex(operation: String, sceneReferred: Boolean = true): String {
        val fixed = when (operation) {
            in NO_BLEND_OPERATIONS -> 0
            in RAW_BLEND_OPERATIONS -> 1
            else -> null
        }
        if (fixed != null) {
            val bytes = XmpCanonical.decodeBlob(DEFAULT_BLEND_HEX)
            ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).putInt(4, fixed)
            return XmpCanonical.hex(bytes)
        }
        if (operation !in RGB_BLEND_OPERATIONS) return DEFAULT_BLEND_HEX
        val bytes = XmpCanonical.decodeBlob(DEFAULT_BLEND_HEX)
        val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        buffer.putInt(4, if (sceneReferred) 4 else 3)
        if (sceneReferred) {
            // darktable blend.c: default Jz/Cz input/output boost factors in scene RGB.
            listOf(356, 360, 372, 376).forEach { buffer.putFloat(it, -6.64385619f) }
        }
        return XmpCanonical.hex(bytes)
    }

    fun supports(field: Field, instance: ModuleInstance) =
        instance.operation == field.operation && instance.modversion == field.modversion && instance.params.size == field.size

    fun read(field: Field, params: ByteArray): Float {
        require(!field.derived) { "derived fields are not stored" }
        require(!field.string) { "string fields are read with readString" }
        return ByteBuffer.wrap(params).order(ByteOrder.LITTLE_ENDIAN).let {
            when {
                field.toggle -> if (it.getInt(field.offset) != 0) 1f else 0f
                field.uint16 -> (it.getShort(field.offset).toInt() and 0xFFFF).toFloat()
                field.floatChoices != null -> it.getFloat(field.offset)
                field.choices != null || field.integer -> it.getInt(field.offset).toFloat()
                field.ucsHue -> ColorHarmonizerMath.ucsToRyb(it.getFloat(field.offset)) * 360f
                else -> it.getFloat(field.offset)
            }
        }
    }

    fun write(field: Field, params: ByteArray, value: Float): ByteArray {
        require(params.size == field.size) { "unexpected parameter size" }
        require(!field.derived) { "derived fields are not stored" }
        require(!field.string) { "string fields are written with writeString" }
        val copy = params.copyOf()
        ByteBuffer.wrap(copy).order(ByteOrder.LITTLE_ENDIAN).let {
            when {
                field.toggle -> it.putInt(field.offset, if (value >= 0.5f) 1 else 0)
                field.uint16 -> it.putShort(field.offset, Math.round(value).coerceIn(0, 0xFFFF).toShort())
                field.floatChoices != null -> it.putFloat(field.offset, field.coerceFloatChoice(value))
                field.choices != null -> it.putInt(field.offset, field.coerceChoice(value))
                field.integer -> it.putInt(field.offset, Math.round(value))
                field.ucsHue -> it.putFloat(field.offset, ColorHarmonizerMath.rybToUcs(value / 360f))
                else -> it.putFloat(field.offset, value)
            }
        }
        return copy
    }

    /** The string of a [Field.string] field: UTF-8 up to the first zero byte inside its [Field.stringLength] bytes. */
    fun readString(field: Field, params: ByteArray): String {
        require(field.string) { "not a string field" }
        require(params.size == field.size) { "unexpected parameter size" }
        val limit = field.offset + field.stringLength
        var end = limit
        for (i in field.offset until limit) {
            if (params[i] == 0.toByte()) { end = i; break }
        }
        return params.decodeToString(field.offset, end)
    }

    /** Writes [value] into a [Field.string] field, truncated and zero-padded to its full [Field.stringLength]. */
    fun writeString(field: Field, params: ByteArray, value: String): ByteArray {
        require(field.string) { "not a string field" }
        require(params.size == field.size) { "unexpected parameter size" }
        val copy = params.copyOf()
        val bytes = value.toByteArray(Charsets.UTF_8).copyOf(field.stringLength)
        System.arraycopy(bytes, 0, copy, field.offset, field.stringLength)
        return copy
    }
}

/**
 * One entry of retouch's `rt_forms[300]` (44 bytes at `index * 44`, darktable 5.6.2 retouch.c
 * `dt_iop_retouch_form_data_t`): formid, scale (0 = original image, 1..15 = wavelet detail scale, 16 = residual),
 * algorithm (clone/heal/blur/fill — [ModuleLayouts.RT_ALGORITHM_*]), blur_type, blur_radius, fill_mode,
 * fill_color[3], fill_brightness, distort_mode (2 for forms the app writes; 1 is the legacy mode).
 */
class RetouchForm(
    val formId: Int,
    val scale: Int,
    val algorithm: Int,
    val blurType: Int,
    val blurRadius: Float,
    val fillMode: Int,
    val fillColor: FloatArray,
    val fillBrightness: Float,
    val distortMode: Int,
) {
    fun with(formId: Int = this.formId, scale: Int = this.scale, algorithm: Int = this.algorithm,
             blurType: Int = this.blurType, blurRadius: Float = this.blurRadius, fillMode: Int = this.fillMode,
             fillColor: FloatArray = this.fillColor, fillBrightness: Float = this.fillBrightness,
             distortMode: Int = this.distortMode) =
        RetouchForm(formId, scale, algorithm, blurType, blurRadius, fillMode, fillColor.copyOf(), fillBrightness, distortMode)
}

/** Reading and writing retouch's `rt_forms` array inside a 13260-byte params blob. */
object RetouchForms {
    private fun buffer(params: ByteArray) =
        ByteBuffer.wrap(params).order(ByteOrder.LITTLE_ENDIAN)

    /** The entry for [formId], or `null` when the form has none. */
    fun get(params: ByteArray, formId: Int): RetouchForm? {
        require(params.size == ModuleLayouts.RETOUCH_SIZE) { "unexpected parameter size" }
        val buf = buffer(params)
        for (i in 0 until ModuleLayouts.RETOUCH_FORMS) {
            val off = i * ModuleLayouts.RETOUCH_FORM_SIZE
            if (buf.getInt(off) == formId) {
                return RetouchForm(
                    formId, buf.getInt(off + 4), buf.getInt(off + 8), buf.getInt(off + 12), buf.getFloat(off + 16),
                    buf.getInt(off + 20), floatArrayOf(buf.getFloat(off + 24), buf.getFloat(off + 28), buf.getFloat(off + 32)),
                    buf.getFloat(off + 36), buf.getInt(off + 40),
                )
            }
        }
        return null
    }

    /** All non-free entries, in array order. */
    fun all(params: ByteArray): List<RetouchForm> {
        require(params.size == ModuleLayouts.RETOUCH_SIZE) { "unexpected parameter size" }
        val buf = buffer(params)
        return (0 until ModuleLayouts.RETOUCH_FORMS).mapNotNull { i ->
            val off = i * ModuleLayouts.RETOUCH_FORM_SIZE
            if (buf.getInt(off) == 0) null else get(params, buf.getInt(off))
        }
    }

    /** Writes [form] into its slot (the slot of its formid, else the first free one); returns the new blob. */
    fun put(params: ByteArray, form: RetouchForm): ByteArray {
        require(params.size == ModuleLayouts.RETOUCH_SIZE) { "unexpected parameter size" }
        val copy = params.copyOf()
        val buf = buffer(copy)
        var off = -1
        for (i in 0 until ModuleLayouts.RETOUCH_FORMS) {
            val o = i * ModuleLayouts.RETOUCH_FORM_SIZE
            if (buf.getInt(o) == form.formId) { off = o; break }
            if (off < 0 && buf.getInt(o) == 0) off = o
        }
        require(off >= 0) { "rt_forms is full" }
        buf.putInt(off, form.formId)
        buf.putInt(off + 4, form.scale)
        buf.putInt(off + 8, form.algorithm)
        buf.putInt(off + 12, form.blurType)
        buf.putFloat(off + 16, form.blurRadius)
        buf.putInt(off + 20, form.fillMode)
        buf.putFloat(off + 24, form.fillColor.getOrElse(0) { 0f })
        buf.putFloat(off + 28, form.fillColor.getOrElse(1) { 0f })
        buf.putFloat(off + 32, form.fillColor.getOrElse(2) { 0f })
        buf.putFloat(off + 36, form.fillBrightness)
        buf.putInt(off + 40, form.distortMode)
        return copy
    }

    /** Frees the slot of [formId] (formid 0); returns the new blob. */
    fun remove(params: ByteArray, formId: Int): ByteArray {
        require(params.size == ModuleLayouts.RETOUCH_SIZE) { "unexpected parameter size" }
        val copy = params.copyOf()
        val buf = buffer(copy)
        for (i in 0 until ModuleLayouts.RETOUCH_FORMS) {
            val off = i * ModuleLayouts.RETOUCH_FORM_SIZE
            if (buf.getInt(off) == formId) {
                for (j in off until off + ModuleLayouts.RETOUCH_FORM_SIZE) copy[j] = 0
                break
            }
        }
        return copy
    }

    /**
     * Synchronizes the array with the group's children [formIds] (in group order): entries for forms that are
     * gone are freed, and every child without an entry gets [newForm] (the editor supplies scale/algorithm from
     * the module's current ones, distort_mode 2). Existing entries keep their per-form settings.
     */
    fun sync(params: ByteArray, formIds: List<Int>, newForm: (formId: Int) -> RetouchForm): ByteArray {
        var out = params
        for (f in all(out)) if (f.formId !in formIds) out = remove(out, f.formId)
        for (id in formIds) if (get(out, id) == null) out = put(out, newForm(id))
        return out
    }
}