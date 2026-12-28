// SPDX-License-Identifier: GPL-3.0-or-later
package droidtable.storage

import java.security.MessageDigest
import org.w3c.dom.Document
import org.w3c.dom.Element

/** darktable's five color labels, in its numbering (`dt_colorlabels_enum`, `darktable:colorlabels` values). */
enum class ColorLabel(val code: Int, val xmpLabel: String) {
    RED(0, "Red"), YELLOW(1, "Yellow"), GREEN(2, "Green"), BLUE(3, "Blue"), PURPLE(4, "Purple");

    companion object {
        fun ofCode(code: Int): ColorLabel? = entries.firstOrNull { it.code == code }
    }
}

/**
 * A photo's rating and color labels as darktable keeps them (issue #6): [rating] -1 rejected, 0 no stars, 1..5 stars.
 */
data class PhotoLabels(val rating: Int, val colors: Set<ColorLabel> = emptySet()) {
    init {
        require(rating in REJECTED..5) { "rating must be -1..5" }
    }

    val rejected: Boolean get() = rating == REJECTED

    /**
     * The rating after tapping [tapped] (-1 reject, 1..5 stars) on this photo, as darktable's `_ratings_effective`
     * decides for one image: reject on a rejected photo un-rejects it (to 0 stars, which is what the XMP's -1 keeps),
     * one star on a one-star photo clears it (darktable's default `rating_one_double_tap` off), anything else is set.
     */
    fun tapRating(tapped: Int): PhotoLabels = copy(
        rating = when {
            tapped == REJECTED && rating == REJECTED -> 0
            tapped == 1 && rating == 1 -> 0
            else -> tapped
        },
    )

    /** These labels with [color] switched on or off, like darktable's color label toggle. */
    fun toggleColor(color: ColorLabel): PhotoLabels = copy(colors = if (color in colors) colors - color else colors + color)

    companion object {
        const val REJECTED = -1

        /** darktable's `ui_last/import_initial_rating` default: what a fresh import without a camera rating gets. */
        const val INITIAL_RATING = 1

        val DEFAULT = PhotoLabels(INITIAL_RATING)

        /**
         * darktable's `dt_image_set_xmp_rating` clamps nothing: -1 rejects, -2 means "use the initial rating", any
         * other value keeps only its star bits (`DT_VIEW_RATINGS_MASK` = 7, so -5 gives 3); above 5 we show 5 stars.
         */
        fun ratingOf(value: Int): Int? = when (value) {
            REJECTED -> REJECTED
            -2 -> null
            else -> (value and 7).coerceAtMost(5)
        }
    }
}

/**
 * Reads and writes rating and color labels in a darktable sidecar exactly as darktable does (issue #6):
 * `xmp:Rating` (-1..5; absent = darktable's initial rating), the colors from `xmp:Label` when another application set
 * one, else from `darktable:colorlabels` (an `rdf:Seq` of label numbers), as `dt_exif_xmp_read` decides.
 *
 * [write] changes only those properties in the file's text, so everything else stays byte for byte as darktable
 * wrote it; a sidecar whose prefixes it cannot rely on is rewritten through the DOM instead. A color change also drops
 * a foreign `xmp:Label`, because darktable would keep reading it instead of the new labels. [expected] builds the same
 * result independently on the parsed document, for the save check. Pure JVM logic.
 */
object SidecarLabels {
    const val XMP_NS = "http://ns.adobe.com/xap/1.0/"

    fun read(sidecar: ByteArray): PhotoLabels = read(XmpCanonical.parse(sidecar))

    fun read(document: Document): PhotoLabels {
        val description = XmpCanonical.versionedDescription(document)
        val rating = property(description, XMP_NS, "Rating")?.trim()?.toIntOrNull()?.let(PhotoLabels::ratingOf)
            ?: PhotoLabels.INITIAL_RATING
        val label = property(description, XMP_NS, "Label")
        val colors = if (label != null) {
            listOfNotNull(ColorLabel.entries.firstOrNull { it.xmpLabel == label }).toSet()
        } else {
            seqValues(description, XmpCanonical.DT_NS, "colorlabels").mapNotNull { it.trim().toIntOrNull()?.let(ColorLabel::ofCode) }.toSet()
        }
        return PhotoLabels(rating, colors)
    }

    /** [sidecar] with [labels] applied; every other byte unchanged where the text allows it. */
    fun write(sidecar: ByteArray, labels: PhotoLabels): ByteArray =
        writeText(String(sidecar, Charsets.UTF_8), labels)?.toByteArray(Charsets.UTF_8)
            ?: XmpCanonical.serialize(expected(XmpCanonical.parse(sidecar), labels))

    /**
     * The sidecar's content without rating and color labels: what a Lighttable render depends on, so a star or color
     * change never makes a stored render stale (issue #5). Falls back to all bytes when the text cannot be edited.
     */
    fun fingerprint(sidecar: ByteArray): String {
        val text = String(sidecar, Charsets.UTF_8)
        val stripped = stripText(text) ?: text
        return MessageDigest.getInstance("SHA-256").digest(stripped.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
    }

    /** [document] (modified in place) with [labels] set the DOM way: the independent expectation for the save check. */
    fun expected(document: Document, labels: PhotoLabels): Document {
        val description = XmpCanonical.versionedDescription(document)
        val current = read(document)
        description.removeAttributeNS(XMP_NS, "Rating")
        childElements(description, XMP_NS, "Rating").forEach { description.removeChild(it) }
        description.setAttributeNS(XMP_NS, "xmp:Rating", labels.rating.toString())
        if (labels.colors != current.colors) {
            description.removeAttributeNS(XMP_NS, "Label")
            childElements(description, XMP_NS, "Label").forEach { description.removeChild(it) }
            childElements(description, XmpCanonical.DT_NS, "colorlabels").forEach { description.removeChild(it) }
            if (labels.colors.isNotEmpty()) {
                val owner = description.ownerDocument
                val element = owner.createElementNS(XmpCanonical.DT_NS, "darktable:colorlabels")
                val seq = owner.createElementNS(XmpCanonical.RDF_NS, "rdf:Seq")
                for (color in labels.colors.sortedBy { it.code }) {
                    seq.appendChild(owner.createElementNS(XmpCanonical.RDF_NS, "rdf:li").apply { textContent = color.code.toString() })
                }
                element.appendChild(seq)
                description.appendChild(element)
            }
        }
        return document
    }

    // ---- text editing -------------------------------------------------------------------------------------------

    private val descriptionStart = Regex("<rdf:Description\\b[^>]*\\bdarktable:xmp_version=\"5\"[^>]*>")
    private val ratingAttribute = Regex("\\s+xmp:Rating=\"[^\"]*\"")
    private val labelAttribute = Regex("\\s+xmp:Label=\"[^\"]*\"")
    private val xmpNamespace = Regex("\\s+xmlns:xmp=\"${Regex.escape(XMP_NS)}\"")
    private val colorlabelsElement = Regex("[ \\t]*<darktable:colorlabels>.*?</darktable:colorlabels>[ \\t]*\\r?\\n?", RegexOption.DOT_MATCHES_ALL)
    private val elementForms = listOf(
        Regex("<xmp:Rating\\b"), Regex("<xmp:Label\\b"), Regex("<darktable:colorlabels\\s*/>"),
    )

    /** The sidecar text with [labels] applied, or null when its shape is not the one darktable writes. */
    private fun writeText(text: String, labels: PhotoLabels): String? {
        val start = usableStart(text) ?: return null
        val current = try {
            read(XmpCanonical.parse(text.toByteArray(Charsets.UTF_8)))
        } catch (e: XmpFormatException) {
            return null
        }
        var tag = text.substring(start.range)
        tag = if (ratingAttribute.containsMatchIn(tag)) {
            ratingAttribute.replace(tag) { m -> m.value.substringBefore("xmp:Rating") + "xmp:Rating=\"${labels.rating}\"" }
        } else {
            // right after the last attribute, so stripping " xmp:Rating=…" gives back the original tag
            val at = tag.lastIndexOf('"') + 1
            tag.substring(0, at) + " xmp:Rating=\"${labels.rating}\"" + tag.substring(at)
        }
        val colorsChange = labels.colors != current.colors
        if (colorsChange) tag = labelAttribute.replace(tag, "")
        var body = text.substring(start.range.last + 1)
        val head = text.substring(0, start.range.first)
        if (colorsChange) {
            val end = body.indexOf("</rdf:Description>")
            if (end < 0) return null
            var inner = colorlabelsElement.replace(body.substring(0, end), "")
            if (labels.colors.isNotEmpty()) {
                val nl = if (text.contains("\r\n")) "\r\n" else "\n"
                val indent = Regex("\\n([ \\t]*)<").find(inner)?.groupValues?.get(1) ?: "   "
                val items = labels.colors.sortedBy { it.code }.joinToString("") { "$indent  <rdf:li>${it.code}</rdf:li>$nl" }
                val block = "$indent<darktable:colorlabels>$nl$indent <rdf:Seq>$nl$items$indent </rdf:Seq>$nl$indent</darktable:colorlabels>$nl"
                inner = if (inner.startsWith(nl)) nl + block + inner.substring(nl.length) else nl + block + inner
            }
            body = inner + body.substring(end)
        }
        if (!tag.contains("xmlns:xmp=\"$XMP_NS\"")) {
            tag = tag.replaceFirst("<rdf:Description", "<rdf:Description xmlns:xmp=\"$XMP_NS\"")
        }
        return head + tag + body
    }

    /** The text without rating and color labels, or null when its shape is not the one darktable writes. */
    private fun stripText(text: String): String? {
        val start = usableStart(text) ?: return null
        // the xmp namespace declaration goes too: [writeText] adds it to a file that had no rating
        val tag = xmpNamespace.replace(labelAttribute.replace(ratingAttribute.replace(text.substring(start.range), ""), ""), "")
        val body = text.substring(start.range.last + 1)
        val end = body.indexOf("</rdf:Description>")
        if (end < 0) return null
        return text.substring(0, start.range.first) + tag + colorlabelsElement.replace(body.substring(0, end), "") + body.substring(end)
    }

    /** The versioned description's start tag when the file uses darktable's prefixes and attribute forms. */
    private fun usableStart(text: String): MatchResult? {
        val starts = descriptionStart.findAll(text).toList()
        if (starts.size != 1) return null
        if (!text.contains("xmlns:rdf=\"${XmpCanonical.RDF_NS}\"") || !text.contains("xmlns:darktable=\"${XmpCanonical.DT_NS}\"")) return null
        if (Regex("xmlns:xmp=\"(?!${Regex.escape(XMP_NS)}\")").containsMatchIn(text)) return null
        if (elementForms.any { it.containsMatchIn(text) }) return null
        if (Regex("<darktable:colorlabels>").findAll(text).count() > 1) return null
        return starts[0]
    }

    // ---- DOM helpers ----------------------------------------------------------------------------------------------

    private fun property(description: Element, namespace: String, local: String): String? =
        description.getAttributeNodeNS(namespace, local)?.value
            ?: childElements(description, namespace, local).firstOrNull()?.textContent?.trim()

    private fun seqValues(description: Element, namespace: String, local: String): List<String> =
        childElements(description, namespace, local).flatMap { property ->
            childElements(property, XmpCanonical.RDF_NS, "Seq").flatMap { seq ->
                childElements(seq, XmpCanonical.RDF_NS, "li").map { it.textContent }
            }
        }

    private fun childElements(parent: Element, namespace: String, local: String): List<Element> {
        val out = mutableListOf<Element>()
        var node = parent.firstChild
        while (node != null) {
            if (node is Element && node.namespaceURI == namespace && node.localName == local) out += node
            node = node.nextSibling
        }
        return out
    }
}
