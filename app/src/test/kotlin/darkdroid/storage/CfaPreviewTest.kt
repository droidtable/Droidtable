// SPDX-License-Identifier: GPL-3.0-or-later
package darkdroid.storage

import java.io.ByteArrayOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Builds small synthetic TIFF/DNG files whose single IFD is an uncompressed 16-bit CFA image (one strip per row,
 * RGGB pattern), like the Fairphone phone DNGs.
 */
class CfaPreviewTest {

    private class Writer(val big: Boolean) {
        val out = ByteArrayOutputStream()
        fun u16(v: Int) {
            if (big) { out.write(v shr 8); out.write(v and 0xFF) } else { out.write(v and 0xFF); out.write(v shr 8) }
        }
        fun u32(v: Long) {
            if (big) for (i in 3 downTo 0) out.write(((v shr (8 * i)) and 0xFF).toInt())
            else for (i in 0..3) out.write(((v shr (8 * i)) and 0xFF).toInt())
        }
        fun raw(bytes: ByteArray) = out.write(bytes)
        fun short(v: Int): ByteArray = ByteArray(2).also {
            if (big) { it[0] = (v shr 8).toByte(); it[1] = v.toByte() } else { it[0] = v.toByte(); it[1] = (v shr 8).toByte() }
        }
    }

    /** [pixel] gives the raw sample at (x, y); the default is RGGB with R=1000, G=500, B=0 on a 1023 white level. */
    private fun cfaDng(
        width: Int,
        height: Int,
        big: Boolean = false,
        bits: Int = 16,
        compression: Long = 1,
        photometric: Long = 32803,
        orientation: Int = 1,
        blackNumerator: Long = 0,
        white: Long = 1023,
        pixel: (Int, Int) -> Int = { x, y -> when ((y % 2) * 2 + x % 2) { 0 -> 1000; 3 -> 0; else -> 500 } },
        truncate: Int = 0,
    ): ByteArray {
        val sampleBytes = bits / 8
        val rowBytes = width * sampleBytes
        val entryCount = 15
        val ifdAt = 8
        val dataAt = ifdAt + 2 + entryCount * 12 + 4
        val offsetsAt = dataAt
        val countsAt = offsetsAt + height * 4
        val blackAt = countsAt + height * 4
        val stripsAt = blackAt + 8
        val w = Writer(big)
        w.raw(if (big) "MM".toByteArray() else "II".toByteArray())
        w.u16(42)
        w.u32(ifdAt.toLong())
        w.u16(entryCount)
        fun entry(tag: Int, type: Int, count: Long, value: Long) { w.u16(tag); w.u16(type); w.u32(count); w.u32(value) }
        fun inline(tag: Int, type: Int, count: Long, bytes: ByteArray) {
            w.u16(tag); w.u16(type); w.u32(count); w.raw(bytes); if (bytes.size < 4) w.raw(ByteArray(4 - bytes.size))
        }
        entry(0x100, 4, 1, width.toLong())
        entry(0x101, 4, 1, height.toLong())
        inline(0x102, 3, 1, w.short(bits))
        inline(0x103, 3, 1, w.short(compression.toInt()))
        inline(0x106, 3, 1, w.short(photometric.toInt()))
        entry(0x111, 4, height.toLong(), offsetsAt.toLong())
        inline(0x112, 3, 1, w.short(orientation))
        inline(0x115, 3, 1, w.short(1))
        entry(0x116, 4, 1, 1)
        entry(0x117, 4, height.toLong(), countsAt.toLong())
        inline(0x11C, 3, 1, w.short(1))
        inline(0x828D, 3, 2, w.short(2) + w.short(2))
        inline(0x828E, 1, 4, byteArrayOf(0, 1, 1, 2))
        entry(0xC61A, 5, 1, blackAt.toLong())
        entry(0xC61D, 4, 1, white)
        w.u32(0) // next IFD
        for (i in 0 until height) w.u32((stripsAt + i * rowBytes).toLong())
        for (i in 0 until height) w.u32(rowBytes.toLong())
        w.u32(blackNumerator)
        w.u32(1)
        for (y in 0 until height) for (x in 0 until width) {
            if (sampleBytes == 2) w.u16(pixel(x, y)) else w.raw(byteArrayOf(pixel(x, y).toByte()))
        }
        val bytes = w.out.toByteArray()
        return if (truncate > 0) bytes.copyOf(bytes.size - truncate) else bytes
    }

    private fun source(bytes: ByteArray) = BytesSource(bytes)

    private fun channels(pixel: Int) = Triple((pixel shr 16) and 0xFF, (pixel shr 8) and 0xFF, pixel and 0xFF)

    @Test
    fun demosaicsAnUncompressedCfaDng() {
        val image = CfaPreview.thumbnail(source(cfaDng(64, 48)), targetPx = 16)!!
        assertEquals(16, image.width)
        assertEquals(12, image.height)
        assertEquals(1, image.orientation)
        // top-left 2x2 block is R=1000, G=500, G=500, B=0 on a 1023 white level, gamma 2.2
        val (r, g, b) = channels(image.pixels[0])
        assertTrue("red $r", r in 245..255)
        assertTrue("green $g", g in 175..195)
        assertTrue("blue $b", b in 0..5)
    }

    @Test
    fun readsBigEndianFilesToo() {
        val image = CfaPreview.thumbnail(source(cfaDng(32, 32, big = true)), targetPx = 8)!!
        assertEquals(8, image.width)
        assertEquals(8, image.height)
        val (r, g, b) = channels(image.pixels[0])
        assertTrue(r in 245..255)
        assertTrue(g in 175..195)
        assertTrue(b in 0..5)
    }

    @Test
    fun carriesTheOrientationOfTheRaw() {
        val image = CfaPreview.thumbnail(source(cfaDng(16, 16, orientation = 6)), targetPx = 8)
        assertNotNull(image)
        assertEquals(6, image!!.orientation)
    }

    @Test
    fun theBlackLevelShiftsTheOutput() {
        val plain = CfaPreview.thumbnail(source(cfaDng(16, 16)), targetPx = 8)!!.pixels[0]
        val lifted = CfaPreview.thumbnail(source(cfaDng(16, 16, blackNumerator = 900)), targetPx = 8)!!.pixels[0]
        val (rPlain, _, _) = channels(plain)
        val (rLifted, _, _) = channels(lifted)
        assertTrue(rPlain > rLifted)
        assertTrue("lifted $rLifted", rLifted in 220..245)
    }

    @Test
    fun rejectsWhatItCannotDemosaic() {
        assertNull(CfaPreview.thumbnail(source(cfaDng(16, 16, compression = 7)), targetPx = 8)) // compressed raw
        assertNull(CfaPreview.thumbnail(source(cfaDng(16, 16, photometric = 2)), targetPx = 8)) // not CFA
        assertNull(CfaPreview.thumbnail(source(cfaDng(16, 16, bits = 12)), targetPx = 8)) // unsupported depth
        assertNull(CfaPreview.thumbnail(source(cfaDng(16, 16, white = 0)), targetPx = 8)) // white <= black
        assertNull(CfaPreview.thumbnail(source(cfaDng(16, 16, truncate = 40)), targetPx = 8)) // truncated strips
        assertNull(CfaPreview.thumbnail(source(ByteArray(2000) { 7 }), targetPx = 8)) // not a TIFF at all
    }
}
