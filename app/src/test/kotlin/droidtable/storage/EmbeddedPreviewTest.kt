// SPDX-License-Identifier: GPL-3.0-or-later
package droidtable.storage

import java.io.ByteArrayOutputStream
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

class EmbeddedPreviewTest {
    private sealed interface V {
        class Lit(val value: Long) : V
        class JpegOffset(val index: Int) : V
        class JpegLength(val index: Int) : V
        class IfdOffset(val index: Int) : V
        class Array(val values: List<V>) : V
    }

    private class E(val tag: Int, val type: Int, val value: V) {
        constructor(tag: Int, type: Int, value: Long) : this(tag, type, V.Lit(value))
    }

    private fun jpeg(width: Int, height: Int, sof: Int = 0xC0, exifOrientation: Int? = null, little: Boolean = true): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(byteArrayOf(0xFF.toByte(), 0xD8.toByte()))
        if (exifOrientation != null) {
            val tiff = tiffBytes(little, listOf(listOf(E(0x112, 3, exifOrientation.toLong()))), emptyList())
            val body = "Exif\u0000\u0000".toByteArray(Charsets.ISO_8859_1) + tiff
            out.write(byteArrayOf(0xFF.toByte(), 0xE1.toByte(), ((body.size + 2) shr 8).toByte(), (body.size + 2).toByte()))
            out.write(body)
        }
        out.write(byteArrayOf(0xFF.toByte(), 0xE0.toByte(), 0, 4, 1, 2))
        out.write(byteArrayOf(0xFF.toByte(), sof.toByte(), 0, 11, 8, (height shr 8).toByte(), height.toByte(), (width shr 8).toByte(), width.toByte(), 1, 1, 0x11, 0))
        out.write(byteArrayOf(0xFF.toByte(), 0xDA.toByte(), 0, 4, 9, 9, 7, 7, 7, 0xFF.toByte(), 0xD9.toByte()))
        return out.toByteArray()
    }

    /** A TIFF file: [ifds] laid out back to back from offset 8, then the JPEGs, then array values. */
    private fun tiffBytes(little: Boolean, ifds: List<List<E>>, jpegs: List<ByteArray>, magic: Int = 42): ByteArray {
        val ifdOffsets = ArrayList<Int>()
        var position = 8
        for (ifd in ifds) { ifdOffsets += position; position += 2 + 12 * ifd.size + 4 }
        val jpegOffsets = ArrayList<Int>()
        for (j in jpegs) { jpegOffsets += position; position += j.size }
        var arrayPosition = position
        val arrays = ByteArrayOutputStream()
        val out = ByteArrayOutputStream()
        fun u16(v: Int) { if (little) { out.write(v and 0xFF); out.write((v shr 8) and 0xFF) } else { out.write((v shr 8) and 0xFF); out.write(v and 0xFF) } }
        fun u32(v: Long) { if (little) for (i in 0..3) out.write(((v shr (8 * i)) and 0xFF).toInt()) else for (i in 3 downTo 0) out.write(((v shr (8 * i)) and 0xFF).toInt()) }
        fun resolve(v: V): Long = when (v) {
            is V.Lit -> v.value
            is V.JpegOffset -> jpegOffsets[v.index].toLong()
            is V.JpegLength -> jpegs[v.index].size.toLong()
            is V.IfdOffset -> ifdOffsets[v.index].toLong()
            is V.Array -> error("arrays are resolved by the entry")
        }
        out.write(if (little) "II".toByteArray() else "MM".toByteArray())
        u16(magic); u32(8)
        for ((index, ifd) in ifds.withIndex()) {
            u16(ifd.size)
            for (e in ifd.sortedBy { it.tag }) {
                u16(e.tag); u16(e.type)
                val v = e.value
                if (v is V.Array) {
                    u32(v.values.size.toLong())
                    val width = if (e.type == 3) 2 else 4
                    u32(arrayPosition.toLong() + arrays.size())
                    for (item in v.values) {
                        val n = resolve(item)
                        for (b in 0 until width) arrays.write(((if (little) n shr (8 * b) else n shr (8 * (width - 1 - b))) and 0xFF).toInt())
                    }
                } else {
                    u32(1)
                    if (e.type == 3) { u16(resolve(v).toInt()); u16(0) } else u32(resolve(v))
                }
            }
            u32(if (index + 1 < ifds.size) 0 else 0)
        }
        for (j in jpegs) out.write(j)
        out.write(arrays.toByteArray())
        return out.toByteArray()
    }

    private fun cr2Like(little: Boolean = true): ByteArray {
        val ifds = listOf(
            listOf(E(0x112, 3, 6), E(0x103, 3, 6), E(0x111, 4, V.JpegOffset(0)), E(0x117, 4, V.JpegLength(0)), E(0x14A, 4, V.IfdOffset(2))),
            listOf(E(0x103, 3, 6), E(0x201, 4, V.JpegOffset(1)), E(0x202, 4, V.JpegLength(1))),
            listOf(E(0x103, 3, 7), E(0x111, 4, V.JpegOffset(2)), E(0x117, 4, V.JpegLength(2))),
        )
        val jpegs = listOf(jpeg(1620, 1080, little = little), jpeg(160, 120, little = little), jpeg(5184, 3456, sof = 0xC3, little = little))
        val bytes = tiffBytes(little, ifds, jpegs)
        // chain IFD1 behind IFD0 like CR2 does
        val ifd0Next = 8 + 2 + 12 * ifds[0].size
        val ifd1 = 8 + (2 + 12 * ifds[0].size + 4)
        for (i in 0..3) bytes[ifd0Next + (if (little) i else 3 - i)] = ((ifd1 shr (8 * i)) and 0xFF).toByte()
        return bytes
    }

    @Test
    fun findsTheDecodablePreviewsOfACr2LikeFileAndSkipsTheLosslessRaw() {
        val found = EmbeddedPreview.candidates(BytesSource(cr2Like()))
        assertEquals(listOf(1620 to 1080, 160 to 120), found.map { it.width to it.height }.sortedByDescending { it.first })
        assertTrue(found.all { it.orientation == 6 })
    }

    @Test
    fun readsBigEndianFilesToo() {
        val found = EmbeddedPreview.candidates(BytesSource(cr2Like(little = false)))
        assertEquals(setOf(1620, 160), found.map { it.width }.toSet())
        assertTrue(found.all { it.orientation == 6 })
    }

    @Test
    fun readsTheOrientationOfTheRawItselfOnlyForTiffBasedFiles() {
        assertEquals(6, EmbeddedPreview.rawOrientation(BytesSource(cr2Like())))
        assertEquals(6, EmbeddedPreview.rawOrientation(BytesSource(cr2Like(little = false))))
        assertNull(EmbeddedPreview.rawOrientation(BytesSource(ByteArray(200))))
        assertNull(EmbeddedPreview.rawOrientation(BytesSource(ByteArray(3))))
        val noTag = tiffBytes(true, listOf(listOf(E(0x103, 3, 6))), emptyList())
        assertNull(EmbeddedPreview.rawOrientation(BytesSource(noTag)))
    }

    @Test
    fun readsTheCameraRatingLikeDarktablesImport() {
        fun tiff(vararg entries: E, little: Boolean = true) = BytesSource(tiffBytes(little, listOf(entries.toList()), emptyList()))
        assertEquals(4, EmbeddedPreview.cameraRating(tiff(E(0x4746, 3, 4))))
        assertEquals(4, EmbeddedPreview.cameraRating(tiff(E(0x4746, 3, 4), little = false)))
        // a signed SHORT -1 (0xFFFF) is darktable's reject
        assertEquals(PhotoLabels.REJECTED, EmbeddedPreview.cameraRating(tiff(E(0x4746, 3, 0xFFFF))))
        // RatingPercent only without Rating: 75 % * 5 / 100 = 3.75, truncated like darktable's int conversion
        assertEquals(3, EmbeddedPreview.cameraRating(tiff(E(0x4749, 3, 75))))
        assertEquals(2, EmbeddedPreview.cameraRating(tiff(E(0x4746, 3, 2), E(0x4749, 3, 100))))
        assertNull(EmbeddedPreview.cameraRating(tiff(E(0x103, 3, 6))))
        assertNull(EmbeddedPreview.cameraRating(BytesSource(ByteArray(64))))
    }

    @Test
    fun readsTheCameraRatingOfAJpegFromItsExifSegment() {
        val tiff = tiffBytes(true, listOf(listOf(E(0x4746, 3, 5))), emptyList())
        val body = "Exif\u0000\u0000".toByteArray(Charsets.ISO_8859_1) + tiff
        val out = ByteArrayOutputStream()
        out.write(byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 0, 4, 1, 2))
        out.write(byteArrayOf(0xFF.toByte(), 0xE1.toByte(), ((body.size + 2) shr 8).toByte(), (body.size + 2).toByte()))
        out.write(body)
        out.write(byteArrayOf(0xFF.toByte(), 0xDA.toByte(), 0, 2, 0xFF.toByte(), 0xD9.toByte()))
        assertEquals(5, EmbeddedPreview.cameraRating(BytesSource(out.toByteArray())))
        assertNull(EmbeddedPreview.cameraRating(BytesSource(jpeg(10, 10, exifOrientation = 6))))
    }

    @Test
    fun readsTheOrientationFromASubIfdWhenIfd0HasNone() {
        // phone-DNG-like: IFD0 holds only a preview, the raw SubIFD carries the Orientation tag
        val ifds = listOf(
            listOf(E(0x103, 3, 6), E(0x14A, 4, V.IfdOffset(1))),
            listOf(E(0x103, 3, 1), E(0x112, 3, 6)),
        )
        assertEquals(6, EmbeddedPreview.rawOrientation(BytesSource(tiffBytes(true, ifds, emptyList()))))
        assertEquals(6, EmbeddedPreview.rawOrientation(BytesSource(tiffBytes(false, ifds, emptyList()))))
    }

    @Test
    fun readsTheOrientationFromTheExifSubIfdWhenIfd0HasNone() {
        val ifds = listOf(
            listOf(E(0x8769, 4, V.IfdOffset(1))),
            listOf(E(0x112, 3, 8)),
        )
        assertEquals(8, EmbeddedPreview.rawOrientation(BytesSource(tiffBytes(true, ifds, emptyList()))))
    }

    @Test
    fun ifd0WinsOverASubIfdOrientation() {
        val ifds = listOf(
            listOf(E(0x112, 3, 1), E(0x14A, 4, V.IfdOffset(1))),
            listOf(E(0x112, 3, 6)),
        )
        assertEquals(1, EmbeddedPreview.rawOrientation(BytesSource(tiffBytes(true, ifds, emptyList()))))
    }

    @Test
    fun anOutOfRangeOrientationTagCountsAsNormalLikeDarktable() {
        // some phones write 9 into the tag: darktable's dt_image_orientation_to_flip_bits maps any out-of-range
        // value to "no rotation" (EXIF 1) through its default branch, so the app must read it as 1, not as unknown
        val nine = listOf(listOf(E(0x103, 3, 1), E(0x112, 3, 9)))
        assertEquals(1, EmbeddedPreview.rawOrientation(BytesSource(tiffBytes(true, nine, emptyList()))))
        val zero = listOf(listOf(E(0x112, 3, 0)))
        assertEquals(1, EmbeddedPreview.rawOrientation(BytesSource(tiffBytes(false, zero, emptyList()))))
    }

    @Test
    fun survivesOrientationSearchLoops() {
        // the SubIFD points back to IFD0 and IFD0 has no tag: the walk must terminate
        val ifds = listOf(
            listOf(E(0x14A, 4, V.IfdOffset(1))),
            listOf(E(0x14A, 4, V.IfdOffset(0))),
        )
        assertNull(EmbeddedPreview.rawOrientation(BytesSource(tiffBytes(true, ifds, emptyList()))))
    }

    @Test
    fun choosesTheSmallestPreviewThatIsBigEnough() {
        val found = EmbeddedPreview.candidates(BytesSource(cr2Like()))
        assertEquals(160, EmbeddedPreview.choose(found, 100)!!.width)
        assertEquals(1620, EmbeddedPreview.choose(found, 320)!!.width)
        assertEquals(1620, EmbeddedPreview.choose(found, 5000)!!.width)
        assertNull(EmbeddedPreview.choose(emptyList(), 320))
    }

    @Test
    fun theCandidateOffsetsPointAtTheJpegs() {
        val bytes = cr2Like()
        for (c in EmbeddedPreview.candidates(BytesSource(bytes))) {
            assertEquals(0xFF.toByte(), bytes[c.offset.toInt()])
            assertEquals(0xD8.toByte(), bytes[c.offset.toInt() + 1])
            assertTrue(c.offset + c.length <= bytes.size)
        }
    }

    @Test
    fun followsSubIfdArraysThroughTheirPointer() {
        val ifds = listOf(
            listOf(E(0x14A, 4, V.Array(listOf(V.IfdOffset(1), V.IfdOffset(2))))),
            listOf(E(0x103, 3, 7), E(0x111, 4, V.JpegOffset(0)), E(0x117, 4, V.JpegLength(0))),
            listOf(E(0x103, 3, 7), E(0x111, 4, V.JpegOffset(1)), E(0x117, 4, V.JpegLength(1))),
        )
        val found = EmbeddedPreview.candidates(BytesSource(tiffBytes(false, ifds, listOf(jpeg(256, 171), jpeg(1024, 683)))))
        assertEquals(setOf(256, 1024), found.map { it.width }.toSet())
    }

    @Test
    fun takesTheOrientationFromTheJpegsExifWhenTheContainerHasNone() {
        val ifds = listOf(listOf(E(0x201, 4, V.JpegOffset(0)), E(0x202, 4, V.JpegLength(0))))
        val found = EmbeddedPreview.candidates(BytesSource(tiffBytes(true, ifds, listOf(jpeg(640, 480, exifOrientation = 8)))))
        assertEquals(8, found.single().orientation)
    }

    @Test
    fun readsTheJpegOffsetOfAFujifilmRafHeader() {
        val jpegBytes = jpeg(1280, 856, exifOrientation = 6, little = false)
        val header = ByteArray(160)
        "FUJIFILMCCD-RAW ".toByteArray().copyInto(header)
        fun be(at: Int, v: Int) { for (i in 0..3) header[at + i] = (v shr (8 * (3 - i))).toByte() }
        be(84, 160); be(88, jpegBytes.size)
        val found = EmbeddedPreview.candidates(BytesSource(header + jpegBytes))
        assertEquals(1280, found.single().width)
        assertEquals(6, found.single().orientation)
    }

    @Test
    fun rejectsInputThatIsNotAUsableRaw() {
        assertTrue(EmbeddedPreview.candidates(BytesSource(ByteArray(0))).isEmpty())
        assertTrue(EmbeddedPreview.candidates(BytesSource(ByteArray(64) { it.toByte() })).isEmpty())
        assertTrue(EmbeddedPreview.candidates(BytesSource("II*\u0000".toByteArray() + ByteArray(4))).isEmpty())
        // CR3 is an ISO BMFF container: no candidate, so the Lighttable shows a placeholder
        val cr3 = ByteArray(40).also { "ftypcrx ".toByteArray().copyInto(it, 4) }
        assertTrue(EmbeddedPreview.candidates(BytesSource(cr3)).isEmpty())
    }

    @Test
    fun survivesLoopsOutOfRangeOffsetsAndTruncation() {
        // the IFD points to itself as next IFD and as SubIFD
        val loop = tiffBytes(true, listOf(listOf(E(0x14A, 4, V.IfdOffset(0)))), emptyList())
        for (i in 0..3) loop[8 + 2 + 12 + i] = (if (i == 0) 8 else 0).toByte()
        assertTrue(EmbeddedPreview.candidates(BytesSource(loop)).isEmpty())
        // a JPEG that claims to be longer than the file
        val ifds = listOf(listOf(E(0x201, 4, V.JpegOffset(0)), E(0x202, 4, 1_000_000)))
        assertTrue(EmbeddedPreview.candidates(BytesSource(tiffBytes(true, ifds, listOf(jpeg(10, 10))))).isEmpty())
        // a file cut inside the JPEG header
        val whole = cr2Like()
        for (cut in listOf(7, 12, 100, whole.size / 2)) {
            EmbeddedPreview.candidates(BytesSource(whole.copyOf(cut))) // must not throw
        }
        // an entry count that would run past the end
        val big = tiffBytes(true, listOf(listOf(E(0x112, 3, 1))), emptyList())
        big[8] = 0xFF.toByte(); big[9] = 0x7F
        assertTrue(EmbeddedPreview.candidates(BytesSource(big)).isEmpty())
    }

    @Test
    fun sampleSizeKeepsTheLongSideAtOrAboveTheTarget() {
        assertEquals(1, EmbeddedPreview.sampleSize(160, 320))
        assertEquals(1, EmbeddedPreview.sampleSize(639, 320))
        assertEquals(2, EmbeddedPreview.sampleSize(640, 320))
        assertEquals(4, EmbeddedPreview.sampleSize(1620, 320))
        assertEquals(16, EmbeddedPreview.sampleSize(5184, 320))
        assertEquals(1, EmbeddedPreview.sampleSize(5184, 0))
    }

    @Test
    fun orientationMapsToRotationAndMirror() {
        val expected = mapOf(1 to (0 to false), 2 to (0 to true), 3 to (180 to false), 4 to (180 to true),
            5 to (270 to true), 6 to (90 to false), 7 to (90 to true), 8 to (270 to false))
        for ((o, want) in expected) assertEquals("orientation $o", want, ExifOrientation.degrees(o) to ExifOrientation.mirrored(o))
        assertEquals(0 to false, ExifOrientation.degrees(0) to ExifOrientation.mirrored(0))
    }

    @Test
    fun readsThePreviewsOfARealCanonFixtureWhenItIsPresent() {
        // private fixtures are not in the repository; this runs on the owner's machine only
        val root = generateSequence(File("").absoluteFile) { it.parentFile }.firstOrNull { File(it, "compatibility/local/inputs").isDirectory }
        val raws = root?.let { File(it, "compatibility/local/inputs").walkTopDown().filter { f -> f.isFile && f.extension.equals("cr2", true) }.toList() }.orEmpty()
        assumeTrue(raws.isNotEmpty())
        for (raw in raws) {
            val bytes = RandomAccessSource(raw)
            val found = EmbeddedPreview.candidates(bytes)
            assertTrue("${raw.name}: ${found.size} candidates", found.isNotEmpty())
            val chosen = EmbeddedPreview.choose(found, 320)
            assertNotNull(chosen)
            assertTrue("${raw.name}: ${found.map { it.longSide }}", chosen!!.longSide >= 320)
            assertTrue(chosen.orientation in 1..8)
            // Canon stores the full-size JPEG in IFD0 and a 160 x 120 thumbnail in IFD1; the lossless RAW is not offered
            assertTrue(found.any { it.width == 160 && it.height == 120 })
            assertTrue(found.all { it.length < 16 shl 20 })
        }
    }

    private class RandomAccessSource(file: File) : ByteSource {
        private val access = java.io.RandomAccessFile(file, "r")
        override val length: Long = access.length()
        override fun read(offset: Long, size: Int): ByteArray? {
            if (offset < 0 || offset + size > length) return null
            access.seek(offset)
            return ByteArray(size).also { access.readFully(it) }
        }
    }
}