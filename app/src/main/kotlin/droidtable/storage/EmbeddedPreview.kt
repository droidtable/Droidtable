// SPDX-License-Identifier: GPL-3.0-or-later
package droidtable.storage

/** Random access to the bytes of a file; [read] returns exactly [size] bytes or `null` when that range is not readable. */
interface ByteSource {
    val length: Long

    fun read(offset: Long, size: Int): ByteArray?
}

class BytesSource(private val bytes: ByteArray) : ByteSource {
    override val length: Long get() = bytes.size.toLong()

    override fun read(offset: Long, size: Int): ByteArray? =
        if (offset < 0 || size < 0 || offset + size > bytes.size) null else bytes.copyOfRange(offset.toInt(), offset.toInt() + size)
}

/** A baseline or progressive JPEG stored inside a RAW file. [orientation] is the EXIF value (1 to 8) that applies to it. */
class EmbeddedJpeg(val offset: Long, val length: Int, val width: Int, val height: Int, val orientation: Int) {
    val longSide: Int get() = maxOf(width, height)
}

/**
 * Finds the preview JPEGs that RAW files carry (Step 5 Lighttable: thumbnails come from the image itself, no engine
 * render). TIFF-based RAWs (CR2, NEF, ARW, DNG, ORF, RW2, PEF, SRW and others) are walked through their IFDs; Fujifilm RAF
 * has the JPEG offset in its header. Other containers (for example CR3) yield no candidate; the caller then asks the
 * engine, whose exiv2 reads them as darktable does (ThumbnailLoader, protocol 22). Pure JVM logic; every offset is
 * bounds-checked because the file is untrusted input.
 */
object EmbeddedPreview {
    private const val MAX_JPEG_BYTES = 32 shl 20
    private const val MAX_IFDS = 16
    private const val MAX_ENTRIES = 512
    /** Phone DNGs commonly store one strip per row, so strip arrays can hold a whole image height. */
    internal const val MAX_VALUES = 16384
    private const val MAX_SEGMENTS = 256

    fun candidates(source: ByteSource): List<EmbeddedJpeg> {
        val head = source.read(0, minOf(source.length, 100L).toInt()) ?: return emptyList()
        return when {
            head.size >= 92 && String(head, 0, 15, Charsets.ISO_8859_1) == "FUJIFILMCCD-RAW" -> raf(source, head)
            else -> tiff(source)
        }
    }

    /**
     * The EXIF orientation (1 to 8) of the RAW itself, `null` for other containers (RAF, CR3, ...) or when no IFD
     * carries a readable Orientation tag. TIFF-based RAWs are searched from IFD0 through the Exif SubIFD, the
     * SubIFDs and the next-IFD chain, so phone DNGs that keep the raw image and its tags in a SubIFD are found too.
     * An out-of-range tag value (some phones write 9) is reported as 1, like darktable's orientation mapping does.
     */
    fun rawOrientation(source: ByteSource): Int? = Tiff.open(source, 0)?.orientation()

    /** Whether the file is TIFF-based (CR2, NEF, ARW, DNG, ORF, RW2, ...), so [rawOrientation] can read it at all. */
    fun isTiff(source: ByteSource): Boolean = Tiff.open(source, 0) != null

    /**
     * The rating the camera stored in the file, as darktable reads it on import (`dt_exif_read`, issue #6):
     * `Exif.Image.Rating` (IFD0 tag 0x4746), else `Exif.Image.RatingPercent` (0x4749, scaled to 0..5), mapped like
     * [PhotoLabels.ratingOf]. TIFF-based files and JPEGs (their Exif segment); `null` when there is no such tag or the
     * file is another container (darktable then gives the initial rating).
     */
    fun cameraRating(source: ByteSource): Int? {
        val tiff = Tiff.open(source, 0) ?: jpegExif(source) ?: return null
        val ifd0 = tiff.ifd(tiff.firstIfd) ?: return null
        tiff.values(ifd0[TAG_RATING]).firstOrNull()?.let { return PhotoLabels.ratingOf(signed16(it)) }
        tiff.values(ifd0[TAG_RATING_PERCENT]).firstOrNull()?.let { return PhotoLabels.ratingOf((signed16(it) * 5.0 / 100).toInt()) }
        return null
    }

    /** SHORT tag values are unsigned on disk; a camera's -1 (rejected) arrives as 65535. */
    private fun signed16(value: Long): Int = if (value in 0x8000..0xFFFF) (value - 0x10000).toInt() else value.toInt()

    /** The TIFF block of a JPEG's Exif segment (APP1 "Exif\0\0"), or null. */
    private fun jpegExif(source: ByteSource): Tiff? {
        if (source.read(0, 2)?.let { it[0] == 0xFF.toByte() && it[1] == 0xD8.toByte() } != true) return null
        var position = 2L
        repeat(MAX_SEGMENTS) {
            val marker = source.read(position, 4) ?: return null
            if (marker[0] != 0xFF.toByte()) return null
            val code = marker[1].toInt() and 0xFF
            if (code == 0xDA || code == 0xD9) return null
            val segment = u16(marker, 2, bigEndian = true)
            if (segment < 2) return null
            if (code == 0xE1) {
                val exif = source.read(position + 4, 6)
                if (exif != null && String(exif, Charsets.ISO_8859_1) == "Exif\u0000\u0000") return Tiff.open(source, position + 10)
            }
            position += 2 + segment
        }
        return null
    }

    /** The smallest candidate whose long side reaches [targetPx], else the largest one. */
    fun choose(candidates: List<EmbeddedJpeg>, targetPx: Int): EmbeddedJpeg? =
        candidates.filter { it.longSide >= targetPx }.minByOrNull { it.longSide } ?: candidates.maxByOrNull { it.longSide }

    /** The largest power-of-two sample size that keeps the long side at or above [targetPx]. */
    fun sampleSize(longSide: Int, targetPx: Int): Int {
        var size = 1
        while (targetPx > 0 && longSide / (size * 2) >= targetPx) size *= 2
        return size
    }

    private fun raf(source: ByteSource, head: ByteArray): List<EmbeddedJpeg> {
        val offset = u32(head, 84, bigEndian = true)
        val length = u32(head, 88, bigEndian = true)
        return listOfNotNull(jpegAt(source, offset, length, null))
    }

    private fun tiff(source: ByteSource): List<EmbeddedJpeg> {
        val tiff = Tiff.open(source, 0) ?: return emptyList()
        val orientation = tiff.orientation()
        val found = mutableListOf<EmbeddedJpeg>()
        val queue = ArrayDeque<Long>().apply { add(tiff.firstIfd) }
        val seen = mutableSetOf<Long>()
        while (queue.isNotEmpty() && seen.size < MAX_IFDS) {
            val offset = queue.removeFirst()
            if (!seen.add(offset)) continue
            val ifd = tiff.ifd(offset) ?: continue
            tiff.values(ifd[TAG_SUB_IFDS]).forEach(queue::add)
            ifd.next.takeIf { it > 0 }?.let(queue::add)
            val compression = tiff.values(ifd[TAG_COMPRESSION]).firstOrNull()
            val strips = tiff.values(ifd[TAG_STRIP_OFFSETS])
            val counts = tiff.values(ifd[TAG_STRIP_COUNTS])
            val pairs = buildList {
                val start = tiff.values(ifd[TAG_JPEG_OFFSET]).firstOrNull()
                val size = tiff.values(ifd[TAG_JPEG_LENGTH]).firstOrNull()
                if (start != null && size != null) add(start to size)
                if ((compression == 6L || compression == 7L) && strips.size == 1 && counts.size == 1) add(strips[0] to counts[0])
            }
            for ((start, size) in pairs) jpegAt(source, start, size, orientation)?.let(found::add)
        }
        return found
    }

    /** Reads the JPEG header at [offset]; `null` unless it is a decodable (not lossless) JPEG inside the file. */
    private fun jpegAt(source: ByteSource, offset: Long, length: Long, orientation: Int?): EmbeddedJpeg? {
        if (offset <= 0 || length < 4 || length > MAX_JPEG_BYTES || offset + length > source.length) return null
        if (source.read(offset, 2)?.let { it[0] == 0xFF.toByte() && it[1] == 0xD8.toByte() } != true) return null
        var position = offset + 2
        var exifOrientation: Int? = null
        repeat(MAX_SEGMENTS) {
            if (position + 4 > offset + length) return null
            val marker = source.read(position, 4) ?: return null
            if (marker[0] != 0xFF.toByte()) return null
            val code = marker[1].toInt() and 0xFF
            when {
                code == 0xFF -> position += 1
                code == 0x01 || code in 0xD0..0xD7 -> position += 2
                code == 0xD9 || code == 0xDA -> return null
                else -> {
                    val segment = u16(marker, 2, bigEndian = true)
                    if (segment < 2) return null
                    if (code in SOF_DECODABLE) {
                        val frame = source.read(position + 4, 5) ?: return null
                        val height = u16(frame, 1, bigEndian = true)
                        val width = u16(frame, 3, bigEndian = true)
                        if (width <= 0 || height <= 0) return null
                        return EmbeddedJpeg(offset, length.toInt(), width, height, orientation ?: exifOrientation ?: 1)
                    }
                    if (code in SOF_OTHER) return null
                    if (code == 0xE1 && segment >= 14) {
                        val exif = source.read(position + 4, 6)
                        if (exif != null && String(exif, Charsets.ISO_8859_1) == "Exif\u0000\u0000") {
                            exifOrientation = Tiff.open(source, position + 10)?.orientation()
                        }
                    }
                    position += 2 + segment
                }
            }
        }
        return null
    }

    private val SOF_DECODABLE = setOf(0xC0, 0xC1, 0xC2)
    private val SOF_OTHER = (0xC3..0xCF).toSet() - setOf(0xC4, 0xC8, 0xCC)

    private const val TAG_COMPRESSION = 0x103
    private const val TAG_ORIENTATION = 0x112
    private const val TAG_STRIP_OFFSETS = 0x111
    private const val TAG_STRIP_COUNTS = 0x117
    private const val TAG_SUB_IFDS = 0x14A
    private const val TAG_EXIF_IFD = 0x8769
    private const val TAG_JPEG_OFFSET = 0x201
    private const val TAG_JPEG_LENGTH = 0x202
    private const val TAG_RATING = 0x4746
    private const val TAG_RATING_PERCENT = 0x4749

    internal class Entry(val type: Int, val count: Long, val valueField: Long)

    internal class Ifd(val entries: Map<Int, Entry>, val next: Long) {
        operator fun get(tag: Int): Entry? = entries[tag]
    }

    /** A TIFF structure starting at [base] (the file start, or the TIFF block inside a JPEG's Exif segment). */
    internal class Tiff private constructor(
        private val source: ByteSource,
        private val base: Long,
        internal val big: Boolean,
        val firstIfd: Long,
    ) {
        /**
         * The EXIF orientation (1 to 8) of the image: IFD0's tag when it has one (CR2, most DNGs), otherwise the
         * first tag found in the Exif SubIFD, the SubIFDs or the next-IFD chain — some phone DNGs keep the raw
         * image and its tags in a SubIFD while IFD0 holds only a preview. A tag with a value outside 1..8 (some
         * phones write 9) counts as 1: darktable's `dt_image_orientation_to_flip_bits` maps every out-of-range
         * value to "no rotation" through its default branch, and the app must agree with the engine's "auto".
         * `null` when no IFD carries a readable tag at all.
         */
        fun orientation(): Int? {
            val queue = ArrayDeque<Long>().apply { add(firstIfd) }
            val seen = mutableSetOf<Long>()
            while (queue.isNotEmpty() && seen.size < MAX_IFDS) {
                val offset = queue.removeFirst()
                if (!seen.add(offset)) continue
                val ifd = ifd(offset) ?: continue
                ifd[TAG_ORIENTATION]?.let { values(it).firstOrNull() }?.toInt()?.let { return if (it in 1..8) it else 1 }
                values(ifd[TAG_EXIF_IFD]).forEach(queue::add)
                values(ifd[TAG_SUB_IFDS]).forEach(queue::add)
                ifd.next.takeIf { it > 0 }?.let(queue::add)
            }
            return null
        }

        fun ifd(offset: Long): Ifd? {
            if (offset < 8 || base + offset + 2 > source.length) return null
            val count = source.read(base + offset, 2)?.let { u16(it, 0, big) } ?: return null
            if (count > MAX_ENTRIES) return null
            val raw = source.read(base + offset + 2, count * 12 + 4) ?: return null
            val entries = HashMap<Int, Entry>()
            for (i in 0 until count) {
                val at = i * 12
                entries[u16(raw, at, big)] =
                    Entry(u16(raw, at + 2, big), u32(raw, at + 4, big), base + offset + 2 + at + 8)
            }
            return Ifd(entries, u32(raw, count * 12, big))
        }

        /** The SHORT or LONG values of an entry (at most [MAX_VALUES]); empty for other types or unreadable ranges. */
        fun values(entry: Entry?): List<Long> {
            if (entry == null || (entry.type != 3 && entry.type != 4) || entry.count <= 0 || entry.count > MAX_VALUES) return emptyList()
            val width = if (entry.type == 3) 2 else 4
            val total = entry.count.toInt() * width
            val raw = if (total <= 4) {
                source.read(entry.valueField, total)
            } else {
                val pointer = source.read(entry.valueField, 4)?.let { u32(it, 0, big) } ?: return emptyList()
                source.read(base + pointer, total)
            } ?: return emptyList()
            return List(entry.count.toInt()) { if (width == 2) u16(raw, it * 2, big).toLong() else u32(raw, it * 4, big) }
        }

        /** The RATIONAL (type 5) or SRATIONAL (type 10) values of an entry as doubles (0 for a zero denominator); empty for other types or unreadable ranges. */
        fun rationals(entry: Entry?): List<Double> {
            if (entry == null || (entry.type != 5 && entry.type != 10) || entry.count <= 0 || entry.count > MAX_VALUES) return emptyList()
            val total = entry.count.toInt() * 8
            val raw = if (total <= 4) {
                source.read(entry.valueField, total)
            } else {
                val pointer = source.read(entry.valueField, 4)?.let { u32(it, 0, big) } ?: return emptyList()
                source.read(base + pointer, total)
            } ?: return emptyList()
            return List(entry.count.toInt()) { i ->
                val numerator = u32(raw, i * 8, big).toInt()
                val denominator = u32(raw, i * 8 + 4, big).toInt()
                if (denominator == 0) 0.0 else numerator.toDouble() / denominator
            }
        }

        /** The BYTE (type 1), SBYTE (6) or UNDEFINED (7) values of an entry (at most [MAX_VALUES]); empty for other types or unreadable ranges. */
        fun bytes(entry: Entry?): List<Int> {
            if (entry == null || (entry.type != 1 && entry.type != 6 && entry.type != 7) || entry.count <= 0 || entry.count > MAX_VALUES) return emptyList()
            val total = entry.count.toInt()
            val raw = if (total <= 4) {
                source.read(entry.valueField, total)
            } else {
                val pointer = source.read(entry.valueField, 4)?.let { u32(it, 0, big) } ?: return emptyList()
                source.read(base + pointer, total)
            } ?: return emptyList()
            return List(total) { raw[it].toInt() and 0xFF }
        }

        companion object {
            fun open(source: ByteSource, base: Long): Tiff? {
                val head = source.read(base, 8) ?: return null
                val big = when {
                    head[0] == 'M'.code.toByte() && head[1] == 'M'.code.toByte() -> true
                    head[0] == 'I'.code.toByte() && head[1] == 'I'.code.toByte() -> false
                    else -> return null
                }
                // 42 is TIFF; Olympus (ORF) and Panasonic (RW2) use their own magic with the same IFD layout
                if (u16(head, 2, big) !in setOf(42, 0x4F52, 0x5352, 0x55)) return null
                return Tiff(source, base, big, u32(head, 4, big))
            }
        }
    }
}

internal fun u16(bytes: ByteArray, at: Int, bigEndian: Boolean): Int {
    val a = bytes[at].toInt() and 0xFF
    val b = bytes[at + 1].toInt() and 0xFF
    return if (bigEndian) (a shl 8) or b else (b shl 8) or a
}

internal fun u32(bytes: ByteArray, at: Int, bigEndian: Boolean): Long {
    var value = 0L
    for (i in 0 until 4) {
        val b = bytes[at + if (bigEndian) i else 3 - i].toLong() and 0xFF
        value = (value shl 8) or b
    }
    return value
}

/** How to turn an EXIF orientation (1 to 8) into a rotation, then an optional horizontal mirror. */
object ExifOrientation {
    fun degrees(orientation: Int): Int = when (orientation) {
        3, 4 -> 180
        6, 7 -> 90
        5, 8 -> 270
        else -> 0
    }

    fun mirrored(orientation: Int): Boolean = orientation == 2 || orientation == 4 || orientation == 5 || orientation == 7
}
