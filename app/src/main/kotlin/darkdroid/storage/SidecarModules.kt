// SPDX-License-Identifier: GPL-3.0-or-later
package darkdroid.storage

import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.w3c.dom.Element

/** The final active history item of one module instance. */
class ModuleInstance(val operation: String, val priority: Int, val modversion: Int, params: ByteArray) {
    val params: ByteArray = params.copyOf()
}

/**
 * Reads module instances out of a sidecar the same way darktable resolves the active history:
 * the last item per (operation, multi_priority) within `history_end` wins, and it must be enabled.
 * Port of `tools/prepare_host_edit_params.py`.
 */
object SidecarModules {
    fun activeInstance(sidecar: ByteArray, operation: String, priority: Int): ModuleInstance? {
        val document = XmpCanonical.parse(sidecar)
        val dt = XmpCanonical.DT_NS
        val description = XmpCanonical.versionedDescription(document)
        val history = description.getElementsByTagNameNS(XmpCanonical.RDF_NS, "Seq").let { seqs ->
            (0 until seqs.length).map { seqs.item(it) as Element }
                .firstOrNull { (it.parentNode as? Element)?.let { p -> p.namespaceURI == dt && p.localName == "history" } == true }
        } ?: return null
        val end = description.getAttributeNS(dt, "history_end").toIntOrNull() ?: return null
        val items = mutableListOf<Element>()
        var node = history.firstChild
        while (node != null) {
            if (node is Element) items += node
            node = node.nextSibling
        }
        val last = items.take(end).lastOrNull {
            it.getAttributeNS(dt, "operation") == operation && it.getAttributeNS(dt, "multi_priority").toIntOrNull() == priority
        } ?: return null
        if (last.getAttributeNS(dt, "enabled") != "1") return null
        val modversion = last.getAttributeNS(dt, "modversion").toIntOrNull() ?: return null
        return ModuleInstance(operation, priority, modversion, XmpCanonical.decodeBlob(last.getAttributeNS(dt, "params")))
    }
}

/**
 * Float parameters of the editable modules at the pinned darktable 5.6.2 layouts (introspected:
 * exposure v7 is 28 bytes, bilat v3 is 20 bytes; little-endian). Anything else is not editable.
 */
object ModuleLayouts {
    class Field(val operation: String, val modversion: Int, val size: Int, val offset: Int)

    val EXPOSURE = Field("exposure", modversion = 7, size = 28, offset = 8)

    /** Local contrast `detail`. */
    val LOCAL_CONTRAST_DETAIL = Field("bilat", modversion = 3, size = 20, offset = 12)

    fun supports(field: Field, instance: ModuleInstance) =
        instance.operation == field.operation && instance.modversion == field.modversion && instance.params.size == field.size

    fun read(field: Field, params: ByteArray): Float =
        ByteBuffer.wrap(params).order(ByteOrder.LITTLE_ENDIAN).getFloat(field.offset)

    fun write(field: Field, params: ByteArray, value: Float): ByteArray {
        require(params.size == field.size) { "unexpected parameter size" }
        val copy = params.copyOf()
        ByteBuffer.wrap(copy).order(ByteOrder.LITTLE_ENDIAN).putFloat(field.offset, value)
        return copy
    }
}
