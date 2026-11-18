// SPDX-License-Identifier: GPL-3.0-or-later
package darkdroid.storage

import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt

/** A thumbnail decoded from a raw CFA image: [pixels] is ARGB, row-major, [width] x [height]; [orientation] is the EXIF value (1 to 8). */
class CfaImage(val width: Int, val height: Int, val pixels: IntArray, val orientation: Int)

/**
 * Tier-1 thumbnail for RAW files without an embedded JPEG (many phone DNGs, like the Fairphone 6's): when the raw
 * image itself is an uncompressed CFA IFD (Compression 1, one sample per pixel, 8 or 16 bits), a small thumbnail
 * is demosaiced directly from the strips — no engine render, well under a second even for a 25 MB file. The 2x2
 * CFA block becomes one RGB pixel (G averaged), the sampled rows keep the long side at about [targetPx], and the
 * black/white levels with a 2.2 gamma give a viewable image. Anything else (compressed raw, tiled, missing tags,
 * truncated strips) yields `null` and the caller falls back to the engine render or a placeholder.
 *
 * Pure JVM logic on a [ByteSource], like [EmbeddedPreview]; every offset is bounds-checked because the file is
 * untrusted input. Tested in CfaPreviewTest.
 */
object CfaPreview {

    private const val TAG_WIDTH = 0x100
    private const val TAG_HEIGHT = 0x101
    private const val TAG_BITS = 0x102
    private const val TAG_COMPRESSION = 0x103
    private const val TAG_PHOTOMETRIC = 0x106
    private const val TAG_STRIP_OFFSETS = 0x111
    private const val TAG_SPP = 0x115
    private const val TAG_ROWS_PER_STRIP = 0x116
    private const val TAG_PLANAR = 0x11C
    private const val TAG_SUB_IFDS = 0x14A
    private const val TAG_CFA_REPEAT = 0x828D
    private const val TAG_CFA_PATTERN = 0x828E
    private const val TAG_BLACK_LEVEL = 0xC61A
    private const val TAG_WHITE_LEVEL = 0xC61D

    private const val PHOTOMETRIC_CFA = 32803L
    private const val MAX_IFDS = 16
    private const val MAX_DIMENSION = 100_000
    private const val GAMMA = 2.2

    /** The thumbnail of the uncompressed CFA raw in [source], or `null` when it is not one / not readable. */
    fun thumbnail(source: ByteSource, targetPx: Int): CfaImage? {
        val tiff = EmbeddedPreview.Tiff.open(source, 0) ?: return null
        val ifd = findRawIfd(tiff) ?: return null
        val width = tiff.values(ifd[TAG_WIDTH]).firstOrNull()?.toInt() ?: return null
        val height = tiff.values(ifd[TAG_HEIGHT]).firstOrNull()?.toInt() ?: return null
        if (width < 2 || height < 2 || width > MAX_DIMENSION || height > MAX_DIMENSION) return null
        val bits = tiff.values(ifd[TAG_BITS]).firstOrNull()?.toInt() ?: return null
        if (bits != 8 && bits != 16) return null
        if (tiff.values(ifd[TAG_COMPRESSION]).firstOrNull() != 1L) return null
        if (tiff.values(ifd[TAG_SPP]).firstOrNull() != 1L) return null
        if ((tiff.values(ifd[TAG_PLANAR]).firstOrNull() ?: 1L) != 1L) return null
        val rowsPerStrip = tiff.values(ifd[TAG_ROWS_PER_STRIP]).firstOrNull()?.toInt()?.coerceAtLeast(1) ?: return null
        val offsets = tiff.values(ifd[TAG_STRIP_OFFSETS])
        if (offsets.isEmpty() || offsets.size.toLong() * rowsPerStrip < height) return null
        val sampleBytes = bits / 8
        val rowBytes = width.toLong() * sampleBytes
        if (rowBytes > Int.MAX_VALUE) return null

        // only the classic 2x2 CFA layout is demosaiced here; the pattern indexes the plane colors (0=R, 1=G, 2=B)
        val repeat = tiff.values(ifd[TAG_CFA_REPEAT])
        if (repeat.size >= 2 && (repeat[0] != 2L || repeat[1] != 2L)) return null
        val pattern = tiff.bytes(ifd[TAG_CFA_PATTERN]).takeIf { it.size >= 4 } ?: listOf(0, 1, 1, 2)
        if (pattern.any { it !in 0..2 }) return null

        val black = tiff.rationals(ifd[TAG_BLACK_LEVEL]).firstOrNull()
            ?: tiff.values(ifd[TAG_BLACK_LEVEL]).firstOrNull()?.toDouble() ?: 0.0
        val white = tiff.values(ifd[TAG_WHITE_LEVEL]).firstOrNull()?.toDouble()
            ?: tiff.rationals(ifd[TAG_WHITE_LEVEL]).firstOrNull()
            ?: ((1L shl bits) - 1).toDouble()
        if (white <= black) return null

        val longSide = max(width, height)
        val outW = min(max(1, (width.toLong() * targetPx / longSide).toInt()), width / 2)
        val outH = min(max(1, (height.toLong() * targetPx / longSide).toInt()), height / 2)
        val stepX = max(1, (width / 2) / outW)
        val stepY = max(1, (height / 2) / outH)
        val pixels = IntArray(outW * outH)
        val rowCache = HashMap<Int, IntArray>()

        fun rowSamples(row: Int): IntArray? {
            rowCache[row]?.let { return it }
            val strip = row / rowsPerStrip
            if (strip >= offsets.size) return null
            val offset = offsets[strip] + (row - strip * rowsPerStrip).toLong() * rowBytes
            if (offset < 0 || offset + rowBytes > source.length) return null
            val raw = source.read(offset, rowBytes.toInt()) ?: return null
            val samples = IntArray(width) { column ->
                if (sampleBytes == 2) u16(raw, column * 2, tiff.big) else raw[column].toInt() and 0xFF
            }
            if (rowCache.size > 4) rowCache.clear()
            rowCache[row] = samples
            return samples
        }

        val invGamma = 1.0 / GAMMA
        for (oy in 0 until outH) {
            val blockY = min(oy * stepY, height / 2 - 1)
            val top = rowSamples(blockY * 2) ?: return null
            val bottom = if (blockY * 2 + 1 < height) rowSamples(blockY * 2 + 1) ?: return null else top
            for (ox in 0 until outW) {
                val blockX = min(ox * stepX, width / 2 - 1)
                val left = blockX * 2
                val right = min(left + 1, width - 1)
                val block = intArrayOf(top[left], top[right], bottom[left], bottom[right])
                var red = 0
                var blue = 0
                var greenSum = 0
                var greens = 0
                for (i in 0..3) when (pattern[i]) {
                    0 -> red = block[i]
                    2 -> blue = block[i]
                    else -> { greenSum += block[i]; greens++ }
                }
                val green = if (greens > 0) greenSum / greens else (red + blue) / 2
                pixels[oy * outW + ox] = pack(to255(red, black, white, invGamma), to255(green, black, white, invGamma), to255(blue, black, white, invGamma))
            }
        }
        return CfaImage(outW, outH, pixels, tiff.orientation() ?: 1)
    }

    /** The IFD holding the CFA raw image (IFD0 itself or a SubIFD), or `null` when there is none. */
    private fun findRawIfd(tiff: EmbeddedPreview.Tiff): EmbeddedPreview.Ifd? {
        val queue = ArrayDeque<Long>().apply { add(tiff.firstIfd) }
        val seen = mutableSetOf<Long>()
        while (queue.isNotEmpty() && seen.size < MAX_IFDS) {
            val offset = queue.removeFirst()
            if (!seen.add(offset)) continue
            val ifd = tiff.ifd(offset) ?: continue
            tiff.values(ifd[TAG_SUB_IFDS]).forEach(queue::add)
            ifd.next.takeIf { it > 0 }?.let(queue::add)
            if (tiff.values(ifd[TAG_PHOTOMETRIC]).firstOrNull() == PHOTOMETRIC_CFA) return ifd
        }
        return null
    }

    private fun to255(value: Int, black: Double, white: Double, invGamma: Double): Int {
        val normalized = ((value - black) / (white - black)).coerceIn(0.0, 1.0)
        return (255.0 * normalized.pow(invGamma)).roundToInt()
    }

    private fun pack(red: Int, green: Int, blue: Int): Int =
        (0xFF shl 24) or (red shl 16) or (green shl 8) or blue
}
