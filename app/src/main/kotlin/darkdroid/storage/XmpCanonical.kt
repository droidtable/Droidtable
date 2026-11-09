// SPDX-License-Identifier: GPL-3.0-or-later
package darkdroid.storage

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.security.MessageDigest
import java.util.Base64
import java.util.zip.DataFormatException
import java.util.zip.Inflater
import javax.xml.parsers.DocumentBuilderFactory
import javax.xml.transform.OutputKeys
import javax.xml.transform.TransformerFactory
import javax.xml.transform.dom.DOMSource
import javax.xml.transform.stream.StreamResult
import org.w3c.dom.CDATASection
import org.w3c.dom.Document
import org.w3c.dom.Element
import org.w3c.dom.Node
import org.w3c.dom.Text
import org.xml.sax.ErrorHandler
import org.xml.sax.SAXException
import org.xml.sax.SAXParseException

/** The sidecar cannot be parsed or its native payloads are invalid. */
class XmpFormatException(message: String, cause: Throwable? = null) : Exception(message, cause)

/**
 * Canonical semantic model of a darktable XMP sidecar (docs/compatibility.md, "XMP semantic
 * preservation model"). Port of the 4a.2 test oracle `tools/compare_xmp_semantics.py`: values
 * are compared by RDF/XMP meaning, native blobs by decoded bytes, not by serialized text.
 */
internal object XmpCanonical {
    const val DT_NS = "http://darktable.sf.net/"
    const val RDF_NS = "http://www.w3.org/1999/02/22-rdf-syntax-ns#"
    const val MAX_SIDECAR_BYTES = 4 * 1024 * 1024
    const val MAX_PARAMETER_BYTES = 16 * 1024 * 1024
    private const val XML_NS = "http://www.w3.org/XML/1998/namespace"
    private const val XMLNS_NS = "http://www.w3.org/2000/xmlns/"

    private val controlAttributes = setOf("{$RDF_NS}about", "{$RDF_NS}nodeID", "{$RDF_NS}ID")
    private val containers = setOf("{$RDF_NS}Alt", "{$RDF_NS}Bag", "{$RDF_NS}Description", "{$RDF_NS}Seq")
    private val parameterProperties = setOf(
        "params", "blendop_params", "mask_points", "mask_src",
        "history_basic_hash", "history_auto_hash", "history_current_hash",
    )
    private val dtdDeclaration = Regex("<!\\s*(?:DOCTYPE|ENTITY)\\b")

    fun parse(data: ByteArray): Document {
        if (data.isEmpty() || data.size > MAX_SIDECAR_BYTES) {
            throw XmpFormatException("sidecar must be nonempty and at most $MAX_SIDECAR_BYTES bytes")
        }
        if (dtdDeclaration.containsMatchIn(String(data, Charsets.ISO_8859_1))) {
            throw XmpFormatException("DTD and entity declarations are not supported")
        }
        val factory = DocumentBuilderFactory.newInstance()
        factory.isNamespaceAware = true
        factory.isExpandEntityReferences = false
        // Not every XML provider supports these; the doctype check below is the hard gate.
        runCatching { factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true) }
        runCatching { factory.isXIncludeAware = false }
        val document = try {
            val builder = factory.newDocumentBuilder()
            builder.setErrorHandler(object : ErrorHandler {
                override fun warning(e: SAXParseException) = Unit
                override fun error(e: SAXParseException) = throw e
                override fun fatalError(e: SAXParseException) = throw e
            })
            builder.parse(ByteArrayInputStream(data))
        } catch (e: SAXException) {
            throw XmpFormatException("invalid XML: ${e.message}", e)
        } catch (e: IOException) {
            throw XmpFormatException("invalid XML: ${e.message}", e)
        }
        if (document.doctype != null) throw XmpFormatException("DTD declarations are not supported")
        versionedDescription(document)
        return document
    }

    /** Serializes [document] back to XMP bytes (used to rewind the history stack of an opened sidecar). */
    fun serialize(document: Document): ByteArray {
        val transformer = TransformerFactory.newInstance().newTransformer()
        transformer.setOutputProperty(OutputKeys.OMIT_XML_DECLARATION, "no")
        transformer.setOutputProperty(OutputKeys.ENCODING, "UTF-8")
        val out = ByteArrayOutputStream()
        transformer.transform(DOMSource(document), StreamResult(out))
        return out.toByteArray()
    }

    /** The single `rdf:Description` carrying `darktable:xmp_version="5"`. */
    fun versionedDescription(document: Document): Element {
        val matches = document.getElementsByTagNameNS(RDF_NS, "Description").let { list ->
            (0 until list.length).map { list.item(it) as Element }
                .filter { it.hasAttributeNS(DT_NS, "xmp_version") }
        }
        if (matches.size != 1 || matches[0].getAttributeNS(DT_NS, "xmp_version") != "5") {
            throw XmpFormatException("expected exactly one darktable xmp_version=5 description")
        }
        return matches[0]
    }

    fun canonical(document: Document): Map<String, Any?> = element(document.documentElement, null)

    /** Decoded-byte identity of a native blob attribute; also validates its encoding. */
    fun payload(value: String): Map<String, Any?> {
        val bytes = decodePayload(value)
        return mapOf("\$bytes" to bytes.size, "sha256" to hex(MessageDigest.getInstance("SHA-256").digest(bytes)))
    }

    fun payloadSize(value: String): Int = decodePayload(value).size

    fun decodeBlob(value: String): ByteArray = decodePayload(value)

    /** Semantic paths that differ; values are never included. */
    fun differences(left: Any?, right: Any?, path: String = ""): List<String> {
        val out = mutableListOf<String>()
        collect(left, right, path, out)
        return out
    }

    private fun collect(left: Any?, right: Any?, path: String, out: MutableList<String>) {
        when {
            left is Map<*, *> && right is Map<*, *> -> {
                for (key in (left.keys + right.keys).map { it as String }.toSortedSet()) {
                    val child = "$path/${key.replace("~", "~0").replace("/", "~1")}"
                    if (!left.containsKey(key) || !right.containsKey(key)) out += child
                    else collect(left[key], right[key], child, out)
                }
            }
            left is List<*> && right is List<*> -> {
                if (left.size != right.size) out += "$path/length"
                for (i in 0 until minOf(left.size, right.size)) collect(left[i], right[i], "$path/$i", out)
            }
            left is Map<*, *> || right is Map<*, *> || left is List<*> || right is List<*> -> out += path.ifEmpty { "/" }
            left != right -> out += path.ifEmpty { "/" }
        }
    }

    private fun decodePayload(value: String): ByteArray = try {
        if (value.startsWith("gz")) {
            if (value.length < 5 || !value[2].isAsciiDigit() || !value[3].isAsciiDigit() || value.substring(2, 4) == "00") {
                throw XmpFormatException("invalid compressed native parameter encoding")
            }
            inflate(Base64.getDecoder().decode(value.substring(4)))
        } else {
            unhex(value)
        }
    } catch (e: IllegalArgumentException) {
        throw XmpFormatException("invalid native parameter payload", e)
    } catch (e: DataFormatException) {
        throw XmpFormatException("invalid native parameter payload", e)
    }

    private fun Char.isAsciiDigit() = this in '0'..'9'

    private fun inflate(compressed: ByteArray): ByteArray {
        val inflater = Inflater()
        try {
            inflater.setInput(compressed)
            val out = ByteArrayOutputStream()
            val buffer = ByteArray(8192)
            while (!inflater.finished()) {
                val n = inflater.inflate(buffer)
                if (n == 0 && (inflater.needsInput() || inflater.needsDictionary())) {
                    throw XmpFormatException("compressed native parameter payload is incomplete")
                }
                out.write(buffer, 0, n)
                if (out.size() > MAX_PARAMETER_BYTES) {
                    throw XmpFormatException("compressed native parameter payload exceeds limits")
                }
            }
            if (inflater.remaining != 0) throw XmpFormatException("trailing data after compressed native parameters")
            return out.toByteArray()
        } finally {
            inflater.end()
        }
    }

    private fun unhex(value: String): ByteArray {
        if (value.length % 2 != 0) throw XmpFormatException("odd-length hexadecimal native parameters")
        return ByteArray(value.length / 2) { i ->
            val hi = Character.digit(value[2 * i], 16)
            val lo = Character.digit(value[2 * i + 1], 16)
            if (hi < 0 || lo < 0) throw XmpFormatException("invalid native parameter payload")
            ((hi shl 4) or lo).toByte()
        }
    }

    fun hex(bytes: ByteArray): String = buildString(bytes.size * 2) {
        for (b in bytes) append("0123456789abcdef"[(b.toInt() shr 4) and 15]).append("0123456789abcdef"[b.toInt() and 15])
    }

    private fun name(node: Node): String = node.namespaceURI?.let { "{$it}${node.localName}" } ?: node.nodeName

    private fun value(name: String, value: String): Any {
        if (name.startsWith("{$DT_NS}") && name.substring(DT_NS.length + 2) in parameterProperties) return payload(value)
        return value
    }

    private fun attributes(e: Element): List<Pair<String, String>> {
        val map = e.attributes
        return (0 until map.length).map { map.item(it) }
            .filter { it.namespaceURI != XMLNS_NS }
            .map { name(it) to it.nodeValue }
    }

    private class Children(val text: String?, val elements: List<Pair<Element, String?>>)

    private fun children(e: Element): Children {
        var text: StringBuilder? = null
        val elements = mutableListOf<Pair<Element, StringBuilder?>>()
        var node = e.firstChild
        while (node != null) {
            when (node) {
                is Element -> elements += node to null
                is Text, is CDATASection -> {
                    val data = node.nodeValue
                    if (elements.isEmpty()) {
                        text = (text ?: StringBuilder()).append(data)
                    } else {
                        val last = elements.removeAt(elements.size - 1)
                        elements += last.first to (last.second ?: StringBuilder()).append(data)
                    }
                }
            }
            node = node.nextSibling
        }
        return Children(text?.toString(), elements.map { it.first to it.second?.toString() })
    }

    private fun blank(text: String?) = text != null && text.isBlank()

    private fun propertyValue(e: Element, tail: String?): Any {
        val kids = children(e)
        if (attributes(e).isEmpty() && kids.elements.isEmpty() && name(e) !in containers) {
            return value(name(e), kids.text ?: "")
        }
        return element(e, tail)
    }

    private fun element(e: Element, tail: String?): Map<String, Any?> {
        val tag = name(e)
        val kids = children(e)
        if (tag == "{$RDF_NS}Description") {
            val subject = sortedMapOf<String, Any?>()
            val properties = sortedMapOf<String, MutableList<Any?>>()
            for ((key, v) in attributes(e)) {
                if (key in controlAttributes || key == "{$XML_NS}lang") subject[key] = value(key, v)
                else properties.getOrPut(key) { mutableListOf() }.add(value(key, v))
            }
            for ((child, childTail) in kids.elements) {
                properties.getOrPut(name(child)) { mutableListOf() }.add(propertyValue(child, childTail))
            }
            for (list in properties.values) list.sortBy { key(it) }
            return mapOf("name" to tag, "subject" to subject, "properties" to properties)
        }
        var childModels = kids.elements.map { (child, childTail) -> element(child, childTail) }
        if (tag == "{$RDF_NS}RDF" || tag == "{$RDF_NS}Bag" || tag == "{$RDF_NS}Alt") {
            childModels = childModels.sortedBy { key(it) }
        }
        var text = kids.text
        if (childModels.isNotEmpty() && blank(text)) text = null
        val modelText = text?.let { value(tag, it) }
        return mapOf(
            "name" to tag,
            "attributes" to attributes(e).associate { (k, v) -> k to value(k, v) },
            "text" to modelText,
            "children" to childModels,
            "tail" to tail.takeUnless { blank(it) },
        )
    }

    /** Deterministic string used only to order unordered RDF members. */
    private fun key(v: Any?): String = when (v) {
        null -> "null"
        is String -> '"' + v.replace("\\", "\\\\").replace("\"", "\\\"") + '"'
        is Map<*, *> -> v.entries.sortedBy { it.key as String }
            .joinToString(",", "{", "}") { key(it.key) + ":" + key(it.value) }
        is List<*> -> v.joinToString(",", "[", "]") { key(it) }
        else -> v.toString()
    }
}
