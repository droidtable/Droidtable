// SPDX-License-Identifier: GPL-3.0-or-later
package droidtable.storage

import java.io.ByteArrayOutputStream
import java.util.Base64
import java.util.zip.Deflater

/** Builds darktable-v5-shaped sidecars for the storage tests (synthetic, no private fixtures). */
object TestXmp {
    class Item(
        val operation: String,
        val priority: Int,
        val params: String,
        val name: String = "",
        val blend: String = "00",
        val modversion: Int = 1,
        val enabled: Boolean = true,
        val handEdited: Boolean = false,
    )

    /** One `darktable:masks_history` row with all attributes (Roadmap_mask.md M0 tests). */
    class MaskEntry(
        val num: Int,
        val id: Int,
        val type: Int,
        val name: String = "form",
        val version: Int = MaskForm.VERSION,
        val points: String = "0011",
        val nb: Int = 1,
        val src: String = "0000000000000000",
    )

    val exposureParams = "0000000000000000000000000000000000000000000000000000803f"
    val editedParams = "00000000000000000000003f0000000000000000000000000000803f"
    const val HASH_A = "00112233445566778899aabbccddeeff"
    const val HASH_B = "ffeeddccbbaa99887766554433221100"

    /** Extra Description attributes carrying xmpMM:DerivedFrom, as darktable writes it. */
    fun derivedFrom(name: String) =
        "xmlns:xmpMM=\"http://ns.adobe.com/xap/1.0/mm/\" xmpMM:DerivedFrom=\"$name\""

    fun items(): List<Item> = listOf(
        Item("exposure", 0, exposureParams),
        Item("bilat", 0, "0000803f0000803f0000803f0000803f0000803f", blend = "01"),
    )

    fun build(
        items: List<Item> = items(),
        historyEnd: Int = items.size,
        currentHash: String? = HASH_A,
        rights: List<String> = listOf("owner"),
        attributeOrderReversed: Boolean = false,
        indent: String = "  ",
        extraDescriptionAttributes: String = "",
        orderVersion: String? = "4",
        orderList: String? = null,
        masks: List<Pair<Int, Int>> = emptyList(),
        maskEntries: List<MaskEntry> = emptyList(),
    ): ByteArray {
        val lis = items.mapIndexed { index, item ->
            val a = listOf(
                "darktable:num=\"$index\"", "darktable:operation=\"${item.operation}\"",
                "darktable:enabled=\"${if (item.enabled) 1 else 0}\"", "darktable:modversion=\"${item.modversion}\"",
                "darktable:params=\"${item.params}\"", "darktable:multi_name=\"${item.name}\"",
                "darktable:multi_name_hand_edited=\"${if (item.handEdited) 1 else 0}\"", "darktable:multi_priority=\"${item.priority}\"",
                "darktable:blendop_version=\"14\"",
                "darktable:blendop_params=\"${item.blend}\"",
            )
            "$indent$indent$indent<rdf:li ${(if (attributeOrderReversed) a.reversed() else a).joinToString(" ")}/>"
        }.joinToString("\n")
        val rightsXml = rights.joinToString("\n") { "$indent$indent$indent<rdf:li xml:lang=\"x-default\">$it</rdf:li>" }
        val masksXml = if (masks.isEmpty() && maskEntries.isEmpty()) "" else buildString {
            append("$indent$indent<darktable:masks_history><rdf:Seq>\n")
            masks.forEach { (num, id) ->
                append("$indent$indent$indent<rdf:li darktable:mask_num=\"$num\" darktable:mask_id=\"$id\" darktable:mask_points=\"0011\"/>\n")
            }
            maskEntries.forEach { m ->
                append(
                    "$indent$indent$indent<rdf:li darktable:mask_num=\"${m.num}\" darktable:mask_id=\"${m.id}\" " +
                        "darktable:mask_type=\"${m.type}\" darktable:mask_name=\"${m.name}\" " +
                        "darktable:mask_version=\"${m.version}\" darktable:mask_points=\"${m.points}\" " +
                        "darktable:mask_nb=\"${m.nb}\" darktable:mask_src=\"${m.src}\"/>\n"
                )
            }
            append("$indent$indent</rdf:Seq></darktable:masks_history>\n")
        }
        val hash = currentHash?.let { "darktable:history_current_hash=\"$it\"" } ?: ""
        val order = orderVersion?.let { "darktable:iop_order_version=\"$it\"" } ?: ""
        val orderListAttr = orderList?.let { "darktable:iop_order_list=\"$it\"" } ?: ""
        val text = """<?xpacket begin="" id="W5M0MpCehiHzreSzNTczkc9d"?>
<x:xmpmeta xmlns:x="adobe:ns:meta/">
<rdf:RDF xmlns:rdf="http://www.w3.org/1999/02/22-rdf-syntax-ns#">
$indent<rdf:Description rdf:about="" xmlns:darktable="http://darktable.sf.net/" xmlns:dc="http://purl.org/dc/elements/1.1/"
$indent$indent darktable:xmp_version="5" darktable:history_end="$historyEnd" $hash $order $orderListAttr $extraDescriptionAttributes>
$indent$indent<dc:rights><rdf:Alt>
$rightsXml
$indent$indent</rdf:Alt></dc:rights>
$indent$indent<darktable:history><rdf:Seq>
$lis
$indent$indent</rdf:Seq></darktable:history>
$masksXml$indent</rdf:Description>
</rdf:RDF>
</x:xmpmeta>
<?xpacket end="w"?>
"""
        return text.toByteArray(Charsets.UTF_8)
    }

    fun withEdit(
        params: String = editedParams,
        operation: String = "exposure",
        priority: Int = 0,
        hash: String = HASH_B,
        base: List<Item> = items(),
    ): ByteArray = build(
        items = base + Item(operation, priority, params),
        currentHash = hash,
    )

    fun editOf(params: String = editedParams, operation: String = "exposure", priority: Int = 0) =
        SidecarEdit(operation, hex(params), priority)

    /** Little-endian float32 at [offset] of an otherwise zero blob, as lowercase hex. */
    fun floatBlob(size: Int, offset: Int, value: Float): String {
        val bytes = ByteArray(size)
        java.nio.ByteBuffer.wrap(bytes).order(java.nio.ByteOrder.LITTLE_ENDIAN).putFloat(offset, value)
        return bytes.joinToString("") { "%02x".format(it) }
    }

    /** Pinned 5.6.2 layouts: exposure v7 (28 bytes, EV at 8), bilat v3 (20 bytes, detail at 12). */
    fun exposureItem(ev: Float, priority: Int = 0, enabled: Boolean = true) =
        Item("exposure", priority, floatBlob(28, 8, ev), modversion = 7, enabled = enabled)

    /** A module switched on by its first edit: the item the engine appends for an instance the history lacked. */
    fun newInstanceItem(operation: String, params: ByteArray, modversion: Int) = Item(
        operation, 0, params.joinToString("") { "%02x".format(it) },
        blend = droidtable.storage.ModuleLayouts.defaultBlendHex(operation), modversion = modversion,
    )

    fun sharpenParams(radius: Float, amount: Float, threshold: Float): ByteArray =
        java.nio.ByteBuffer.allocate(12).order(java.nio.ByteOrder.LITTLE_ENDIAN)
            .putFloat(radius).putFloat(amount).putFloat(threshold).array()

    fun localContrastItem(detail: Float, priority: Int = 0) =
        Item("bilat", priority, floatBlob(20, 12, detail), modversion = 3)

    /** temperature v4 (20 bytes): red, green, blue, various, int preset. */
    fun whiteBalanceItem(r: Float = 2f, g: Float = 1f, b: Float = 1.5f, preset: Int = 4, enabled: Boolean = true): Item {
        val p = java.nio.ByteBuffer.allocate(20).order(java.nio.ByteOrder.LITTLE_ENDIAN)
            .putFloat(r).putFloat(g).putFloat(b).putFloat(0f).putInt(preset).array()
        return Item("temperature", 0, p.joinToString("") { "%02x".format(it) }, modversion = 4, enabled = enabled)
    }

    /** channelmixerrgb v3 (160 bytes) with identity R/G/B rows and the given CAT settings, gz-encoded like darktable. */
    fun colorCalibrationItem(
        illuminant: Int = 2, adaptation: Int = 1, x: Float = 0.32f, y: Float = 0.34f, temperature: Float = 6044f,
        fluo: Int = 2, led: Int = 4, enabled: Boolean = true, gzip: Boolean = true,
    ): Item {
        val p = java.nio.ByteBuffer.allocate(160).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        p.putFloat(0, 1f); p.putFloat(20, 1f); p.putFloat(40, 1f)
        p.putInt(120, illuminant).putInt(124, fluo).putInt(128, led).putInt(132, adaptation)
        p.putFloat(136, x).putFloat(140, y).putFloat(144, temperature).putFloat(148, 1f)
        p.putInt(152, 1).putInt(156, 2)
        val bytes = p.array()
        val params = if (gzip) gz(bytes) else bytes.joinToString("") { "%02x".format(it) }
        return Item("channelmixerrgb", 0, params, modversion = 3, enabled = enabled)
    }

    /** flip v2 (4 bytes): the int orientation, as darktable stores it in a sidecar. */
    fun flipItem(orientation: Int = -1, enabled: Boolean = true) = Item(
        "flip", 0, java.nio.ByteBuffer.allocate(4).order(java.nio.ByteOrder.LITTLE_ENDIAN).putInt(orientation).array()
            .joinToString("") { "%02x".format(it) },
        modversion = 2, enabled = enabled,
    )

    /** crop v3 (24 bytes): cx, cy, right cw, bottom ch, int ratio_n, int ratio_d. */
    fun cropItem(
        cx: Float = 0f, cy: Float = 0f, cw: Float = 1f, ch: Float = 1f, ratioN: Int = -1, ratioD: Int = -1,
        enabled: Boolean = true,
    ) = Item(
        "crop", 0, java.nio.ByteBuffer.allocate(24).order(java.nio.ByteOrder.LITTLE_ENDIAN)
            .putFloat(cx).putFloat(cy).putFloat(cw).putFloat(ch).putInt(ratioN).putInt(ratioD).array()
            .joinToString("") { "%02x".format(it) },
        modversion = 3, enabled = enabled,
    )

    /** highlights v4 (48 bytes): the RAW default (opposed, clip 1) with the given mode and clip. */
    fun highlightsItem(mode: Int = 5, clip: Float = 1f, enabled: Boolean = true) = Item(
        "highlights", 0, java.nio.ByteBuffer.allocate(48).order(java.nio.ByteOrder.LITTLE_ENDIAN)
            .putInt(0, mode).putFloat(4, 1f).putFloat(16, clip).putInt(24, 30).putInt(28, 6).putFloat(32, 0.4f)
            .putFloat(36, 2f).array().joinToString("") { "%02x".format(it) },
        modversion = 4, enabled = enabled,
    )

    /** lens v10 (356 bytes): the neutral Lensfun-method instance like docs/IMG_8136.CR2.xmp's, with camera/lens set. */
    fun lensItem(
        method: Int = 1, modflags: Int = 7, scale: Float = 1f, focal: Float = 24f, aperture: Float = 8f,
        distance: Float = 2.625f, targetGeom: Int = 1, tcaOverride: Int = 0, tcaR: Float = 1f, tcaB: Float = 1f,
        vStrength: Float = 0f, camera: String = "Canon EOS M5", lens: String = "Canon EF-M 15-45mm f/3.5-6.3 IS STM",
        enabled: Boolean = true,
    ): Item {
        val p = java.nio.ByteBuffer.allocate(356).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        p.putInt(0, method).putInt(4, modflags).putInt(8, 0)
        p.putFloat(12, scale).putFloat(16, 1.613f).putFloat(20, focal).putFloat(24, aperture).putFloat(28, distance)
        p.putInt(32, targetGeom)
        fun str(off: Int, s: String) {
            val b = s.toByteArray(Charsets.UTF_8).copyOf(128)
            System.arraycopy(b, 0, p.array(), off, 128)
        }
        str(36, camera); str(164, lens)
        p.putInt(292, tcaOverride).putFloat(296, tcaR).putFloat(300, tcaB)
        p.putFloat(304, 1f).putFloat(308, 1f).putFloat(312, 1f).putFloat(316, 1f).putFloat(320, 1f)
        p.putInt(324, 0).putFloat(328, 1f).putInt(332, 0)
        p.putFloat(336, vStrength).putFloat(340, 0.5f).putFloat(344, 0.5f)
        return Item("lens", 0, p.array().joinToString("") { "%02x".format(it) }, modversion = 10, enabled = enabled)
    }

    fun hex(s: String): ByteArray = ByteArray(s.length / 2) { s.substring(2 * it, 2 * it + 2).toInt(16).toByte() }

    /**
     * The always-on RAW modules as darktable 5.6.2 writes them for a Canon EOS R6 import: rawprepare v2 (black 512, white
     * 14008, crop 72/38), demosaic v6 (RCD), colorin v7 (standard color matrix, linear Rec2020 working profile) and
     * colorout v5 (sRGB).
     */
    fun rawModuleItems(): List<Item> {
        fun ints(size: Int, vararg values: Pair<Int, Int>): String {
            val b = java.nio.ByteBuffer.allocate(size).order(java.nio.ByteOrder.LITTLE_ENDIAN)
            values.forEach { (offset, v) -> b.putInt(offset, v) }
            return b.array().joinToString("") { "%02x".format(it) }
        }
        return listOf(
            Item("rawprepare", 0, "480000002600000000000000000000000002000200020002b836000000000000", modversion = 2),
            Item("demosaic", 0, "0000000000000000000000000500000001000000cdcc4c3e00000000713d8a3e00000000080000000000000000000000", modversion = 6),
            Item("colorin", 0, ints(1044, 0 to 11, 528 to 4), modversion = 7),
            Item("colorout", 0, ints(520, 0 to 1), modversion = 5),
        )
    }

    /** darktable's "gzNN" + base64 deflate encoding of a blob. */
    fun gz(bytes: ByteArray): String {
        val deflater = Deflater()
        deflater.setInput(bytes)
        deflater.finish()
        val out = ByteArrayOutputStream()
        val buf = ByteArray(1024)
        while (!deflater.finished()) out.write(buf, 0, deflater.deflate(buf))
        deflater.end()
        return "gz12" + Base64.getEncoder().encodeToString(out.toByteArray())
    }
}
