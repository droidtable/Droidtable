// SPDX-License-Identifier: GPL-3.0-or-later
package droidtable.storage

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
 * Lighttable thumbnails. A thumbnail saved through [save] (the darkroom's Save writes the rendered preview into
 * [store]) wins over everything: saved edits can change the image completely, and a RAW without an embedded
 * preview only ever gets a thumbnail this way. Otherwise RAW files are read from the embedded preview JPEG that
 * [EmbeddedPreview] finds, decoded at a reduced size and rotated by its orientation — no engine render, so a
 * folder of photos shows quickly. A RAW with no embedded JPEG but an uncompressed CFA image (many phone DNGs)
 * is demosaiced directly by [CfaPreview] and stored, so it shows up like any other photo. Decoded thumbnails are
 * kept in memory; a RAW with no usable preview is remembered and shows a placeholder. Non-RAW images use
 * Android's sampled, orientation-aware decoder; formats it cannot decode show a placeholder.
 * The JPEG selection and orientation rules are JVM-tested in EmbeddedPreviewTest; the Bitmap work is tested with
 * Robolectric in ThumbnailLoaderTest.
 */
class ThumbnailLoader(
    private val resolver: ContentResolver,
    private val targetPx: Int = 320,
    cacheBytes: Int = (Runtime.getRuntime().maxMemory() / 8).toInt().coerceAtMost(48 shl 20),
    private val store: ThumbnailStore? = null,
) {
    private val cache = object : LruCache<String, Bitmap>(cacheBytes) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount
    }
    private val withoutPreview = HashSet<String>()
    private val gate = Semaphore(2)

    /**
     * The thumbnail stored under [key] when there is one, else the source's own (decoded from [source], the image
     * file; it defaults to [key] — a duplicate's key is its sidecar, its source the shared RAW) — or `null` when
     * neither decodes.
     */
    suspend fun load(key: String, isRaw: Boolean = true, source: String = key): Bitmap? {
        cache.get(key)?.let { return it }
        if (synchronized(withoutPreview) { key in withoutPreview }) return null
        val decoded = withContext(Dispatchers.IO) { gate.withPermit { store?.load(key, targetPx) ?: decode(Uri.parse(source), isRaw) } }
        if (decoded != null) cache.put(key, decoded) else synchronized(withoutPreview) { withoutPreview += key }
        return decoded
    }

    /**
     * Persists [bitmap] as [uri]'s thumbnail (called when the darkroom saves the photo, so the lighttable shows the
     * edited image, not the factory preview) and makes the next [load] return it. False when there is no [store].
     */
    fun save(uri: String, bitmap: Bitmap): Boolean {
        // store at the size the lighttable decodes anyway; larger would only cost storage
        val stored = store?.save(uri, bitmap, maxLongSide = targetPx) ?: return false
        synchronized(withoutPreview) { withoutPreview -= uri }
        store.load(uri, targetPx)?.let { cache.put(uri, it) }
        return true
    }

    /**
     * Drops [uri]'s thumbnail from the memory cache and the store, so the next [load] decodes the source again —
     * used when the sidecar holding the saved edit is deleted. True when a stored file was actually removed.
     */
    fun invalidate(uri: String): Boolean {
        cache.remove(uri)
        synchronized(withoutPreview) { withoutPreview -= uri }
        return store?.delete(uri) ?: false
    }

    fun hasStored(key: String): Boolean = store?.has(key) ?: false

    /**
     * Gives [to] a copy of [from]'s stored thumbnail (a new duplicate that copies the edits starts with their look);
     * false when [from] has none.
     */
    fun copy(from: String, to: String): Boolean {
        val bytes = store?.loadBytes(from) ?: return false
        if (!store.saveBytes(to, bytes)) return false
        cache.remove(to)
        synchronized(withoutPreview) { withoutPreview -= to }
        return true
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
                if (jpeg != null) {
                    decodeJpeg(source, jpeg)
                } else {
                    // no embedded JPEG (some phone DNGs): demosaic the uncompressed CFA raw itself and keep
                    // the result in the store, so this RAW gets a thumbnail like any other photo
                    CfaPreview.thumbnail(source, targetPx)?.let { image ->
                        val bitmap = cfaBitmap(image)
                        store?.save(uri.toString(), bitmap, maxLongSide = targetPx)
                        bitmap
                    }
                }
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
        return rotate(bitmap, jpeg.orientation)
    }

    private fun cfaBitmap(image: CfaImage): Bitmap {
        val bitmap = Bitmap.createBitmap(image.width, image.height, Bitmap.Config.ARGB_8888)
        bitmap.setPixels(image.pixels, 0, image.width, 0, 0, image.width, image.height)
        return rotate(bitmap, image.orientation)
    }

    private fun rotate(bitmap: Bitmap, orientation: Int): Bitmap {
        val degrees = ExifOrientation.degrees(orientation)
        val mirrored = ExifOrientation.mirrored(orientation)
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