// SPDX-License-Identifier: GPL-3.0-or-later
package darkdroid.storage

import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.w3c.dom.Element

/** The final active history item of one module instance. */
class ModuleInstance(val operation: String, val priority: Int, val modversion: Int, params: ByteArray) {
    val params: ByteArray = params.copyOf()
}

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
    fun instanceState(sidecar: ByteArray, operation: String, priority: Int): InstanceState {
        val document = XmpCanonical.parse(sidecar)
        val dt = XmpCanonical.DT_NS
        val description = XmpCanonical.versionedDescription(document)
        val history = description.getElementsByTagNameNS(XmpCanonical.RDF_NS, "Seq").let { seqs ->
            (0 until seqs.length).map { seqs.item(it) as Element }
                .firstOrNull { (it.parentNode as? Element)?.let { p -> p.namespaceURI == dt && p.localName == "history" } == true }
        } ?: return InstanceState.Absent
        val end = description.getAttributeNS(dt, "history_end").toIntOrNull() ?: return InstanceState.Absent
        val items = mutableListOf<Element>()
        var node = history.firstChild
        while (node != null) {
            if (node is Element) items += node
            node = node.nextSibling
        }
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
     * Whether the sidecar's module order has a place for instance [priority] of [operation], so that the module can be
     * switched on without changing the order: always in a standard order (iop_order_version 1 to 5), and in a custom
     * one (0) when its `iop_order_list` already holds the entry (darktable lists every module there).
     */
    fun hasOrderSlot(sidecar: ByteArray, operation: String, priority: Int): Boolean =
        hasOrderSlot(XmpCanonical.versionedDescription(XmpCanonical.parse(sidecar)), operation, priority)

    fun hasOrderSlot(description: Element, operation: String, priority: Int): Boolean {
        val version = description.getAttributeNS(XmpCanonical.DT_NS, "iop_order_version").toIntOrNull() ?: return false
        if (version != 0) return true
        return description.getAttributeNS(XmpCanonical.DT_NS, "iop_order_list").split(',').chunked(2)
            .any { it.size == 2 && it[0] == operation && it[1].toIntOrNull() == priority }
    }
}

/**
 * Float parameters of the editable modules at the pinned darktable 5.6.2 layouts (introspected, little-endian):
 * exposure v7 (28 bytes), bilat v3 (20 bytes), sharpen v1 (12 bytes). Anything else is not editable.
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
    )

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

    val ALL = listOf(
        EXPOSURE, EXPOSURE_BLACK, EXPOSURE_COMPENSATE_BIAS, EXPOSURE_COMPENSATE_HILITE) + LOCAL_CONTRAST +
        listOf(SHARPEN_RADIUS, SHARPEN_AMOUNT, SHARPEN_THRESHOLD)

    /**
     * Default params of modules the default history does not contain (the engine switches them on with their first
     * edit): bilat mode 1, sigma 0.5/0.5, detail 0.25, midtone 0.5; sharpen 2.0/0.5/0.5. 
ull for others.
     */
    fun defaultParams(operation: String): ByteArray? = when (operation) {
        "bilat" -> ByteBuffer.allocate(20).order(ByteOrder.LITTLE_ENDIAN)
            .putInt(1).putFloat(0.5f).putFloat(0.5f).putFloat(0.25f).putFloat(0.5f).array()
        "sharpen" -> ByteBuffer.allocate(12).order(ByteOrder.LITTLE_ENDIAN).putFloat(2f).putFloat(0.5f).putFloat(0.5f).array()
        else -> null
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

    fun supports(field: Field, instance: ModuleInstance) =
        instance.operation == field.operation && instance.modversion == field.modversion && instance.params.size == field.size

    fun read(field: Field, params: ByteArray): Float =
        ByteBuffer.wrap(params).order(ByteOrder.LITTLE_ENDIAN).let {
            when {
                field.toggle -> if (it.getInt(field.offset) != 0) 1f else 0f
                field.choices != null -> it.getInt(field.offset).toFloat()
                else -> it.getFloat(field.offset)
            }
        }

    fun write(field: Field, params: ByteArray, value: Float): ByteArray {
        require(params.size == field.size) { "unexpected parameter size" }
        val copy = params.copyOf()
        ByteBuffer.wrap(copy).order(ByteOrder.LITTLE_ENDIAN).let {
            when {
                field.toggle -> it.putInt(field.offset, if (value >= 0.5f) 1 else 0)
                field.choices != null -> it.putInt(field.offset, Math.round(value).coerceIn(0, field.choices.size - 1))
                else -> it.putFloat(field.offset, value)
            }
        }
        return copy
    }
}