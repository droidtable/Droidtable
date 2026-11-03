// SPDX-License-Identifier: GPL-3.0-or-later
package darkdroid.storage

import android.content.ContentResolver
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.graphics.ImageDecoder
import android.net.Uri
import android.util.LruCache
import java.io.FileInputStream
import java.io.IOException
import java.nio.ByteBuffer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext

/**
 * Lighttable thumbnails read from the RAW itself: the embedded preview JPEG that [EmbeddedPreview] finds, decoded at a
 * reduced size and rotated by its orientation. No engine render, so a folder of photos shows quickly. Decoded
 * thumbnails are kept in memory; a RAW without a usable preview is remembered and shows a placeholder.
 * Non-RAW images use Android's sampled, orientation-aware decoder; formats it cannot decode show a placeholder.
 * The JPEG selection and orientation rules are JVM-tested in EmbeddedPreviewTest; the Bitmap work is tested with
 * Robolectric in ThumbnailLoaderTest.
 */
class ThumbnailLoader(
    private val resolver: ContentResolver,
    private val targetPx: Int = 320,
    cacheBytes: Int = (Runtime.getRuntime().maxMemory() / 8).toInt().coerceAtMost(48 shl 20),
) {
    private val cache = object : LruCache<String, Bitmap>(cacheBytes) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount
    }
    private val withoutPreview = HashSet<String>()
    private val gate = Semaphore(2)

    /** The thumbnail at [uri], or `null` when the source cannot be decoded. */
    suspend fun load(uri: String, isRaw: Boolean = true): Bitmap? {
        cache.get(uri)?.let { return it }
        if (synchronized(withoutPreview) { uri in withoutPreview }) return null
        val decoded = withContext(Dispatchers.IO) { gate.withPermit { decode(Uri.parse(uri), isRaw) } }
        if (decoded != null) cache.put(uri, decoded) else synchronized(withoutPreview) { withoutPreview += uri }
        return decoded
    }

    internal fun decode(uri: Uri, isRaw: Boolean = true): Bitmap? = try {
        if (!isRaw) {
            ImageDecoder.decodeBitmap(ImageDecoder.createSource(resolver, uri)) { decoder, info, _ ->
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                decoder.setTargetSampleSize(EmbeddedPreview.sampleSize(maxOf(info.size.width, info.size.height), targetPx))
            }
        } else resolver.openFileDescriptor(uri, "r")?.use { descriptor ->
            FileInputStream(descriptor.fileDescriptor).use { stream ->
                val source = ChannelSource(stream.channel)
                val jpeg = EmbeddedPreview.choose(EmbeddedPreview.candidates(source), targetPx)
                jpeg?.let { decodeJpeg(source, it) }
            }
        }
    } catch (e: IOException) {
        null
    } catch (e: SecurityException) {
        null
    }

    /** The EXIF orientation of the RAW at [uri] (see [EmbeddedPreview.rawOrientation]); `null` when unreadable. */
    fun rawOrientation(uri: Uri): Int? = try {
        resolver.openFileDescriptor(uri, "r")?.use { descriptor ->
            FileInputStream(descriptor.fileDescriptor).use { stream -> EmbeddedPreview.rawOrientation(ChannelSource(stream.channel)) }
        }
    } catch (e: IOException) {
        null
    } catch (e: SecurityException) {
        null
    }

    private fun decodeJpeg(source: ByteSource, jpeg: EmbeddedJpeg): Bitmap? {
        val bytes = source.read(jpeg.offset, jpeg.length) ?: return null
        val options = BitmapFactory.Options().apply { inSampleSize = EmbeddedPreview.sampleSize(jpeg.longSide, targetPx) }
        val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options) ?: return null
        val degrees = ExifOrientation.degrees(jpeg.orientation)
        val mirrored = ExifOrientation.mirrored(jpeg.orientation)
        if (degrees == 0 && !mirrored) return bitmap
        val matrix = Matrix().apply {
            if (degrees != 0) postRotate(degrees.toFloat())
            if (mirrored) postScale(-1f, 1f)
        }
        return Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
    }

    private class ChannelSource(private val channel: java.nio.channels.FileChannel) : ByteSource {
        override val length: Long = channel.size()

        override fun read(offset: Long, size: Int): ByteArray? {
            if (offset < 0 || size < 0 || offset + size > length) return null
            val buffer = ByteBuffer.allocate(size)
            var position = offset
            while (buffer.hasRemaining()) {
                val n = try { channel.read(buffer, position) } catch (e: IOException) { return null }
                if (n <= 0) return null
                position += n
            }
            return buffer.array()
        }
    }
}