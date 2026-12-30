// SPDX-License-Identifier: GPL-3.0-or-later
package droidtable.storage

import org.w3c.dom.Element

/**
 * One edit the owner approved for a save: the complete params of a module instance, whether it is switched on
 * afterwards, and optionally its label (multi_name; null = unchanged, empty = cleared).
 * A module that is not in the history yet can only be switched on.
 *
 * A mask edit (Roadmap_mask.md M1-M3) additionally carries [blend] (the instance's complete new
 * `dt_develop_blend_params_t`, 420 bytes at version 14) and, when the drawn forms change, [masks]:
 * the complete form list after the edit (the engine snapshots the whole list per mask write), in the
 * TLV wire format of [Masks.encodeForms]. [masks] = null means the drawn forms are unchanged
 * (a parametric-only edit); an empty list clears all forms and requires `blend.maskId == 0`.
 */
class SidecarEdit(
    val operation: String, params: ByteArray, val priority: Int, val enabled: Boolean = true,
    val name: String? = null,
    blend: ByteArray? = null,
    masks: List<MaskForm>? = null,
) {
    val params: ByteArray = params.copyOf()

    /** The new blend params (420 bytes, version 14); null = the opened blend state is preserved. */
    val blend: ByteArray? = blend?.copyOf()

    /** The complete form list after the edit; null = drawn forms unchanged. */
    val masks: List<MaskForm>? = masks?.map {
        MaskForm(it.num, it.formid, it.type, it.name, it.version, it.source.copyOf(), it.pointsBlob.copyOf(), it.nb)
    }

    init {
        require(operation in EDITABLE_OPERATIONS) { "unsupported edit operation: $operation" }
        require(params.isNotEmpty() && params.size <= XmpCanonical.MAX_PARAMETER_BYTES) { "invalid parameter size" }
        require(priority >= 0) { "negative instance priority" }
        require(name == null || name.length <= MAX_LABEL_LENGTH) { "instance label too long" }
        if (blend != null) {
            require(this.blend!!.size == BlendParams.SIZE) {
                "blend params must be ${BlendParams.SIZE} bytes at version ${BlendParams.VERSION}"
            }
        }
        if (masks != null) {
            require(this.blend != null) { "mask forms require blend params" }
            require(this.masks!!.all { it.version == MaskForm.VERSION }) { "unsupported mask form version" }
            require(Masks.encodeForms(this.masks!!).size <= Masks.MAX_TLV_BYTES) { "mask forms too large" }
            val b = BlendParams.parse(this.blend!!)
            if (this.masks!!.isEmpty()) {
                require(b.maskId == 0) { "clearing all forms requires mask_id 0" }
            } else if (b.maskId != 0) {
                require(this.masks!!.any { it.formid == b.maskId && it.shape == MaskType.GROUP }) {
                    "drawn mask requires its group form in the list"
                }
            }
        }
    }

    companion object {
        val EDITABLE_OPERATIONS = droidtable.engine.EngineProtocol.EDITABLE_OPERATIONS

        /** darktable's dt_iop_module_t.multi_name is char[128]; keep the same limit. */
        const val MAX_LABEL_LENGTH = 127
    }
}

enum class RejectReason {
    /** The staged sidecar is not a parseable darktable v5 sidecar. */
    MALFORMED_STAGED,

    /** The sidecar that was opened cannot serve as a baseline. */
    MALFORMED_OPENED,

    /** The edit cannot be expressed against the opened history. */
    INVALID_EDIT,

    /** The staged sidecar differs from the opened one beyond the approved edit. */
    UNAPPROVED_CHANGE,
}

sealed class SidecarValidation {
    object Accepted : SidecarValidation()

    /** [paths] are semantic locations only; no sidecar values are exposed. */
    data class Rejected(
        val reason: RejectReason,
        val detail: String,
        val paths: List<String> = emptyList(),
    ) : SidecarValidation()
}

/**
 * In-app save validator (Step 4c): decides whether a staged sidecar may be published. The
 * staged file must equal the opened snapshot semantically, plus exactly the approved edit.
 * Pure JVM logic; the Python comparator is only the test oracle for this behavior.
 *
 * `xmpMM:DerivedFrom` is the one value darktable derives from the environment: it is the file name of the
 * RAW it was handed. When [validate] is given the real RAW name, that property is expected to carry it
 * (desktop darktable rewrites it the same way after a rename); without a name it must stay unchanged.
 */
object SidecarValidator {
    private const val MAX_REPORTED_PATHS = 50

    fun validate(opened: ByteArray, staged: ByteArray, edit: SidecarEdit?, rawName: String? = null): SidecarValidation =
        validate(opened, staged, listOfNotNull(edit), rawName)

    /**
     * Issue #6: [staged] must equal [opened] with exactly [labels] set (rating and color labels, see
     * [SidecarLabels.expected], built independently of the text edit that produced [staged]) and must read back as
     * [labels]; nothing else may differ.
     */
    fun validateLabels(opened: ByteArray, staged: ByteArray, labels: PhotoLabels): SidecarValidation {
        val expected = try {
            SidecarLabels.expected(XmpCanonical.parse(opened), labels)
        } catch (e: XmpFormatException) {
            return SidecarValidation.Rejected(RejectReason.MALFORMED_OPENED, e.message ?: "invalid sidecar")
        }
        val stagedDocument = try {
            XmpCanonical.parse(staged)
        } catch (e: XmpFormatException) {
            return SidecarValidation.Rejected(RejectReason.MALFORMED_STAGED, e.message ?: "invalid sidecar")
        }
        if (SidecarLabels.read(stagedDocument) != labels) {
            return SidecarValidation.Rejected(RejectReason.INVALID_EDIT, "the staged sidecar does not carry the requested labels")
        }
        val paths = XmpCanonical.differences(XmpCanonical.canonical(expected), XmpCanonical.canonical(stagedDocument))
        return if (paths.isEmpty()) SidecarValidation.Accepted else SidecarValidation.Rejected(
            RejectReason.UNAPPROVED_CHANGE, "${paths.size} unapproved semantic difference(s)", paths.take(MAX_REPORTED_PATHS),
        )
    }

    /**
     * Issue #7: [staged] must equal [opened] with [source]'s history pasted onto it in [mode]
     * ([SidecarModules.pasteHistory], recomputed here as the independent expectation), nothing else may differ.
     */
    fun validatePaste(opened: ByteArray, staged: ByteArray, source: ByteArray, mode: PasteMode): SidecarValidation {
        val stagedDocument = try {
            XmpCanonical.parse(staged)
        } catch (e: XmpFormatException) {
            return SidecarValidation.Rejected(RejectReason.MALFORMED_STAGED, e.message ?: "invalid sidecar")
        }
        val expectedBytes = try {
            SidecarModules.pasteHistory(source, opened, mode)
        } catch (e: XmpFormatException) {
            return SidecarValidation.Rejected(RejectReason.MALFORMED_OPENED, e.message ?: "invalid sidecar")
        } ?: return SidecarValidation.Rejected(RejectReason.INVALID_EDIT, "no history to paste")
        val expected = try {
            XmpCanonical.parse(expectedBytes)
        } catch (e: XmpFormatException) {
            return SidecarValidation.Rejected(RejectReason.MALFORMED_STAGED, e.message ?: "invalid pasted sidecar")
        }
        val paths = XmpCanonical.differences(XmpCanonical.canonical(expected), XmpCanonical.canonical(stagedDocument))
        return if (paths.isEmpty()) SidecarValidation.Accepted else SidecarValidation.Rejected(
            RejectReason.UNAPPROVED_CHANGE, "${paths.size} unapproved semantic difference(s)", paths.take(MAX_REPORTED_PATHS),
        )
    }

    /**
     * [edits] in the order the engine applies them; empty means the staged file must equal the opened one.
     * [adoptStagedHash] allows a native current-hash update without edits; the save flow sets it when the opened
     * baseline itself was rewound to an older history step.
     */
    fun validate(
        opened: ByteArray,
        staged: ByteArray,
        edits: List<SidecarEdit>,
        rawName: String? = null,
        adoptStagedHash: Boolean = false,
    ): SidecarValidation {
        val openedDocument = try {
            XmpCanonical.parse(opened)
        } catch (e: XmpFormatException) {
            return SidecarValidation.Rejected(RejectReason.MALFORMED_OPENED, e.message ?: "invalid sidecar")
        }
        val stagedDocument = try {
            XmpCanonical.parse(staged)
        } catch (e: XmpFormatException) {
            return SidecarValidation.Rejected(RejectReason.MALFORMED_STAGED, e.message ?: "invalid sidecar")
        }
        try {
            val expected = when {
                edits.isNotEmpty() -> applyEdits(openedDocument, stagedDocument, edits)
                adoptStagedHash -> adoptStagedHash(openedDocument, stagedDocument)
                else -> openedDocument
            }
            if (rawName != null) alignDerivedFrom(expected, rawName)
            val paths = XmpCanonical.differences(
                XmpCanonical.canonical(expected), XmpCanonical.canonical(stagedDocument),
            )
            return if (paths.isEmpty()) {
                SidecarValidation.Accepted
            } else {
                SidecarValidation.Rejected(
                    RejectReason.UNAPPROVED_CHANGE,
                    "${paths.size} unapproved semantic difference(s)",
                    paths.take(MAX_REPORTED_PATHS),
                )
            }
        } catch (e: EditException) {
            return SidecarValidation.Rejected(RejectReason.INVALID_EDIT, e.message ?: "invalid edit")
        } catch (e: XmpFormatException) {
            // Only the staged file's native hash is read while building the expectation.
            return SidecarValidation.Rejected(RejectReason.MALFORMED_STAGED, e.message ?: "invalid sidecar")
        }
    }

    /**
     * A native write always recomputes the current-history hash, also when only the history was rewound (no edits):
     * adopt the staged one after checking its shape, like [applyEdits] does.
     */
    private fun adoptStagedHash(opened: org.w3c.dom.Document, staged: org.w3c.dom.Document): org.w3c.dom.Document {
        val dt = XmpCanonical.DT_NS
        val stagedHash = XmpCanonical.versionedDescription(staged).getAttributeNS(dt, "history_current_hash")
        if (stagedHash.isNotEmpty() && XmpCanonical.payloadSize(stagedHash) == 16) {
            XmpCanonical.versionedDescription(opened).setAttributeNS(dt, "darktable:history_current_hash", stagedHash)
        }
        return opened
    }

    private class EditException(message: String) : Exception(message)

    private const val XMP_MM_NS = "http://ns.adobe.com/xap/1.0/mm/"

    /** Sets xmpMM:DerivedFrom of the expected document to [rawName]; never adds the property. */
    private fun alignDerivedFrom(document: org.w3c.dom.Document, rawName: String) {
        val description = XmpCanonical.versionedDescription(document)
        description.getAttributeNodeNS(XMP_MM_NS, "DerivedFrom")?.value = rawName
        elements(description).filter { it.namespaceURI == XMP_MM_NS && it.localName == "DerivedFrom" }
            .forEach { it.textContent = rawName }
    }

    /**
     * Builds the independent expected document: the opened history plus, per edit and in order, one appended
     * item. An edit of an instance in the history appends a copy of its last item with the requested params; an edit
     * of a module the history does not contain (switched on by its first edit) appends a copy of the last history
     * item with that module's pinned defaults: enabled, no label, base instance, native default blend state. The new
     * current-history hash is native output, so only its shape (16 bytes) is checked and then adopted from the
     * staged file.
     */
    private fun applyEdits(
        opened: org.w3c.dom.Document,
        staged: org.w3c.dom.Document,
        edits: List<SidecarEdit>,
    ): org.w3c.dom.Document {
        val dt = XmpCanonical.DT_NS
        val description = XmpCanonical.versionedDescription(opened)
        val stagedDescription = XmpCanonical.versionedDescription(staged)
        val history = childElement(description, dt, "history")
            ?.let { childElement(it, XmpCanonical.RDF_NS, "Seq") }
            ?: throw EditException("edit requires a history")
        val historyEnd = description.getAttributeNS(dt, "history_end").toIntOrNull()
        if (historyEnd != elements(history).size) throw EditException("edit requires a complete active history")
        if (edits.map { it.operation to it.priority }.toSet().size != edits.size) {
            throw EditException("two edits of the same instance cannot be saved together")
        }
        if (edits.count { it.masks != null } > 1) {
            throw EditException("at most one edit with drawn mask forms can be saved together")
        }
        for (edit in edits) {
            val items = elements(history)
            val template = items.lastOrNull {
                it.getAttributeNS(dt, "operation") == edit.operation &&
                    it.getAttributeNS(dt, "multi_priority").toIntOrNull() == edit.priority
            }
            val appended: Element
            if (template != null) {
                if (edit.masks == null && template === items.last() &&
                    XmpCanonical.decodeBlob(template.getAttributeNS(dt, "params")).contentEquals(edit.params)
                ) {
                    // darktable folds an edit with equal params into the last item of the instance: it changes in
                    // place (switching a module on or off right after its last change) and nothing is appended.
                    // A drawn-mask edit never merges (include_masks forces a new item that snapshots the form
                    // set), so it falls through to the append below even with equal params.
                    template.setAttributeNS(dt, "darktable:enabled", if (edit.enabled) "1" else "0")
                    if (edit.name != null) {
                        template.setAttributeNS(dt, "darktable:multi_name", edit.name)
                        template.setAttributeNS(dt, "darktable:multi_name_hand_edited", if (edit.name.isEmpty()) "0" else "1")
                    }
                    if (edit.blend != null) {
                        template.setAttributeNS(dt, "darktable:blendop_version", BlendParams.VERSION.toString())
                        template.setAttributeNS(dt, "darktable:blendop_params", XmpCanonical.hex(edit.blend))
                    }
                    continue
                }
                appended = template.cloneNode(true) as Element
            } else if (items.any { it.getAttributeNS(dt, "operation") == edit.operation }) {
                // A further instance of a module already in the history (darktable's "multiple instances"):
                // clone that module's last item — blend state included — and retag the new priority.
                if (!edit.enabled) throw EditException("a new instance cannot be switched off")
                appended = items.last { it.getAttributeNS(dt, "operation") == edit.operation }.cloneNode(true) as Element
                appended.setAttributeNS(dt, "darktable:multi_priority", edit.priority.toString())
                appended.setAttributeNS(dt, "darktable:multi_name", edit.name ?: "")
                appended.setAttributeNS(dt, "darktable:multi_name_hand_edited", if (edit.name.isNullOrEmpty()) "0" else "1")
                // the native writer adds iop_order_list once the pipe has multiple instances; a new instance
                // is only valid with that list carrying its entry, anything else is an unknown instance
                val stagedList = stagedDescription.getAttributeNS(dt, "iop_order_list")
                if (stagedList.isEmpty() ||
                    !stagedList.split(',').chunked(2).any { it.size == 2 && it[0].trim() == edit.operation && it[1].trim() == edit.priority.toString() }
                ) {
                    throw EditException("edited instance is not present")
                }
                description.setAttributeNS(dt, "darktable:iop_order_list", stagedList)
            } else {
                // Only the base instance of a module with known defaults can be switched on, and in a custom order
                // only when the order list already holds its entry.
                if (edit.priority != 0 || !ModuleLayouts.canAddAbsent(edit.operation) ||
                    !SidecarModules.hasOrderSlot(description, edit.operation, edit.priority)
                ) {
                    throw EditException("edited instance is not present")
                }
                if (!edit.enabled) throw EditException("a module that is not in the history cannot be switched off")
                appended = (items.lastOrNull() ?: throw EditException("edit requires a history")).cloneNode(true) as Element
                appended.setAttributeNS(dt, "darktable:operation", edit.operation)
                appended.setAttributeNS(dt, "darktable:enabled", "1")
                appended.setAttributeNS(dt, "darktable:modversion", newModuleVersion(edit.operation).toString())
                appended.setAttributeNS(dt, "darktable:multi_name", "")
                appended.setAttributeNS(dt, "darktable:multi_name_hand_edited", "0")
                appended.setAttributeNS(dt, "darktable:multi_priority", "0")
                appended.setAttributeNS(dt, "darktable:blendop_version", ModuleLayouts.DEFAULT_BLEND_VERSION)
                appended.setAttributeNS(dt, "darktable:blendop_params", newModuleBlend(edit.operation, stagedDescription, items.size))
            }
            appended.setAttributeNS(dt, "darktable:num", items.size.toString())
            appended.setAttributeNS(dt, "darktable:enabled", if (edit.enabled) "1" else "0")
            appended.setAttributeNS(dt, "darktable:params", XmpCanonical.hex(edit.params))
            if (edit.name != null) {
                appended.setAttributeNS(dt, "darktable:multi_name", edit.name)
                appended.setAttributeNS(dt, "darktable:multi_name_hand_edited", if (edit.name.isEmpty()) "0" else "1")
            }
            if (edit.blend != null) {
                appended.setAttributeNS(dt, "darktable:blendop_version", BlendParams.VERSION.toString())
                appended.setAttributeNS(dt, "darktable:blendop_params", XmpCanonical.hex(edit.blend))
                if (edit.masks != null) appendMaskRows(description, edit.masks, items.size)
            }
            history.appendChild(appended)
        }
        description.setAttributeNS(dt, "darktable:history_end", elements(history).size.toString())
        val currentHash = stagedDescription.getAttributeNS(dt, "history_current_hash")
        if (currentHash.isEmpty() || XmpCanonical.payloadSize(currentHash) != 16) {
            throw EditException("edited sidecar must contain a native 16-byte current history hash")
        }
        description.setAttributeNS(dt, "darktable:history_current_hash", currentHash)
        return opened
    }

    /**
     * Appends the expected `masks_history` rows of a mask edit to [description]: one row per form in
     * [forms], all with [num] (the history item the native writer snapshots them with), in list order
     * (the XMP writer orders by num; within one num, insertion order). Blob attributes are set as plain
     * hex; the canonical comparison decodes them, so a gz-compressed staged file matches.
     */
    private fun appendMaskRows(description: Element, forms: List<MaskForm>, num: Int) {
        if (forms.isEmpty()) return
        val dt = XmpCanonical.DT_NS
        val rdf = XmpCanonical.RDF_NS
        var masks = childElement(description, dt, "masks_history")
        if (masks == null) {
            masks = description.ownerDocument.createElementNS(dt, "darktable:masks_history")
            description.appendChild(masks)
        }
        var seq = childElement(masks, rdf, "Seq")
        if (seq == null) {
            seq = description.ownerDocument.createElementNS(rdf, "rdf:Seq")
            masks.appendChild(seq)
        }
        for (form in forms) {
            val li = description.ownerDocument.createElementNS(rdf, "rdf:li")
            val src = java.nio.ByteBuffer.allocate(8).order(java.nio.ByteOrder.LITTLE_ENDIAN)
                .putFloat(form.source[0]).putFloat(form.source[1]).array()
            li.setAttributeNS(dt, "darktable:mask_num", num.toString())
            li.setAttributeNS(dt, "darktable:mask_id", form.formid.toString())
            li.setAttributeNS(dt, "darktable:mask_type", form.type.toString())
            li.setAttributeNS(dt, "darktable:mask_name", form.name)
            li.setAttributeNS(dt, "darktable:mask_version", form.version.toString())
            li.setAttributeNS(dt, "darktable:mask_points", XmpCanonical.hex(form.pointsBlob))
            li.setAttributeNS(dt, "darktable:mask_nb", form.nb.toString())
            li.setAttributeNS(dt, "darktable:mask_src", XmpCanonical.hex(src))
            seq.appendChild(li)
        }
    }

    private fun newModuleVersion(operation: String): Int =
        ModuleLayouts.ALL.first { it.operation == operation }.modversion

    /** The native writer verifies the actual workflow; here only its two exact RGB defaults are allowed. */
    private fun newModuleBlend(operation: String, stagedDescription: Element, index: Int): String {
        if (operation !in ModuleLayouts.RGB_BLEND_OPERATIONS) return ModuleLayouts.defaultBlendHex(operation)
        val history = childElement(stagedDescription, XmpCanonical.DT_NS, "history")
            ?.let { childElement(it, XmpCanonical.RDF_NS, "Seq") }
        val item = history?.let { elements(it).getOrNull(index) } ?: throw EditException("missing new module history item")
        val bytes = XmpCanonical.decodeBlob(item.getAttributeNS(XmpCanonical.DT_NS, "blendop_params"))
        if (bytes.size != 420) throw EditException("unexpected default RGB blend size")
        val cst = java.nio.ByteBuffer.wrap(bytes).order(java.nio.ByteOrder.LITTLE_ENDIAN).getInt(4)
        if (cst != 3 && cst != 4) throw EditException("unexpected default RGB blend colorspace")
        return ModuleLayouts.defaultBlendHex(operation, sceneReferred = cst == 4)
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

    private fun childElement(parent: Element, namespace: String, local: String): Element? =
        elements(parent).firstOrNull { it.namespaceURI == namespace && it.localName == local }
}
