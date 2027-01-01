// SPDX-License-Identifier: GPL-3.0-or-later
package droidtable.storage

import org.w3c.dom.Element

/**
 * The user-facing explanation when the engine refuses a sidecar because one history item's module or blend version is
 * not exactly the pinned darktable's (dd_status `DD_UNSUPPORTED_MODULE_VERSION` / `DD_UNSUPPORTED_BLEND_VERSION`,
 * native/host/droidtable_host.c) or its module is unknown (`DD_MISSING_MODULE`): the edit was saved by a newer
 * darktable, or by an older one whose history the engine cannot migrate. The engine's message names the item
 * ("History <i> (<op>): ..."); the item's version in the sidecar tells newer from older. Anything else keeps the
 * engine's own message.
 */
object SidecarVersions {
    /** The darktable version the engine is built from. */
    const val DARKTABLE = "darktable 5.6.2"

    /** dd_status values; keep in sync with droidtable_host.h. */
    const val STATUS_MISSING_MODULE = 6
    const val STATUS_MODULE_VERSION = 7
    const val STATUS_BLEND_VERSION = 8

    const val NEWER_MESSAGE =
        "This photo was edited with a newer darktable than Droidtable supports. Droidtable is based on $DARKTABLE, " +
            "which is too old to read this edit, so the photo is not opened to keep your edit safe. Continue editing " +
            "it in desktop darktable, or wait for a Droidtable update."

    const val OLDER_MESSAGE =
        "This photo was edited with an older darktable whose edits Droidtable cannot convert yet (Droidtable is " +
            "based on $DARKTABLE). The photo is not opened to keep your edit safe. Open and save it once in desktop " +
            "darktable 5.6, then try again."

    enum class Age { NEWER, OLDER }

    private val ITEM = Regex("""^History (\d+) \(""")
    private val MODULE_VERSION = Regex("""current module version (\d+)""")

    /** Whether [message] is one of the explanations [describe] returns. */
    fun isExplanation(message: String?): Boolean = message == NEWER_MESSAGE || message == OLDER_MESSAGE

    /** The explanation for the engine's [status] and [nativeMessage] on [sidecar], or null to keep the engine's message. */
    fun describe(status: Int, nativeMessage: String?, sidecar: ByteArray?): String? =
        when (age(status, nativeMessage, sidecar)) {
            Age.NEWER -> NEWER_MESSAGE
            Age.OLDER -> OLDER_MESSAGE
            null -> null
        }

    /** Whether the refused item was saved by a newer or an older darktable; null when it cannot be told. */
    fun age(status: Int, nativeMessage: String?, sidecar: ByteArray?): Age? {
        // darktable keeps every module it ever had (deprecated ones included), so a module the engine does not
        // know comes from a newer darktable
        if (status == STATUS_MISSING_MODULE) return if (nativeMessage?.contains(": missing module ") == true) Age.NEWER else null
        if (status != STATUS_MODULE_VERSION && status != STATUS_BLEND_VERSION) return null
        if (nativeMessage == null || sidecar == null) return null
        val index = ITEM.find(nativeMessage)?.groupValues?.get(1)?.toIntOrNull() ?: return null
        val supported = if (status == STATUS_BLEND_VERSION) BlendParams.VERSION
        else MODULE_VERSION.find(nativeMessage)?.groupValues?.get(1)?.toIntOrNull() ?: return null
        val item = try {
            historyItems(sidecar).getOrNull(index)
        } catch (e: XmpFormatException) {
            null
        } ?: return null
        val attribute = if (status == STATUS_BLEND_VERSION) "blendop_version" else "modversion"
        val found = item.getAttributeNS(XmpCanonical.DT_NS, attribute).toIntOrNull() ?: return null
        return when {
            found > supported -> Age.NEWER
            found < supported -> Age.OLDER
            else -> null
        }
    }

    /** The history items in file order, as the engine counts them. */
    private fun historyItems(sidecar: ByteArray): List<Element> {
        val description = XmpCanonical.versionedDescription(XmpCanonical.parse(sidecar))
        val seqs = description.getElementsByTagNameNS(XmpCanonical.RDF_NS, "Seq")
        val seq = (0 until seqs.length).map { seqs.item(it) as Element }.firstOrNull {
            (it.parentNode as? Element)?.let { p -> p.namespaceURI == XmpCanonical.DT_NS && p.localName == "history" } == true
        } ?: return emptyList()
        val out = mutableListOf<Element>()
        var node = seq.firstChild
        while (node != null) {
            if (node is Element) out += node
            node = node.nextSibling
        }
        return out
    }
}
