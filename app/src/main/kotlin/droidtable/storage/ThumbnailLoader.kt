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

/** A Lighttable tile's image and whether the engine still has to render the photo for it (issue #5). */
class LoadedThumbnail(val bitmap: Bitmap?, val needsRender: Boolean)

/**
 * Lighttable thumbnails, chosen like darktable's mipmap cache (`_init_8`): an unaltered photo ([EditState.altered]
 * false) shows its source image — the embedded preview JPEG that [EmbeddedPreview] finds in a RAW, decoded at a
 * reduced size and rotated by its orientation, or a non-RAW file through Android's sampled, orientation-aware
 * decoder — so a folder of photos shows quickly. An altered photo shows an engine render of its edit, stored in
 * [store] together with the sidecar version it was rendered from; until a current render exists (none yet, or the
 * sidecar changed since) the tile shows the source image and [LoadedThumbnail.needsRender] asks for a render. An
 * unaltered RAW without a usable preview uses a stored render as well (the engine renders its defaults). A RAW with
 * no embedded JPEG but an uncompressed CFA image (many phone DNGs) is demosaiced directly by [CfaPreview] and stored
 * under its own source key, tagged [CFA_VERSION]. Decoded thumbnails are kept in memory per version.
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
     * The tile image of the photo stored under [key] whose image file is [source] (it defaults to [key] — a
     * duplicate's key is its sidecar, its source the shared RAW) in edit state [edit]: see the class comment.
     */
    suspend fun load(key: String, isRaw: Boolean = true, source: String = key, edit: EditState = EditState.UNEDITED): LoadedThumbnail {
        cache.get(renderKey(key, edit.version))?.let { return LoadedThumbnail(it, needsRender = false) }
        if (edit.altered) {
            stored(key, edit.version)?.let { return LoadedThumbnail(it, needsRender = false) }
            return LoadedThumbnail(sourceImage(source, isRaw), needsRender = true)
        }
        sourceImage(source, isRaw)?.let { return LoadedThumbnail(it, needsRender = false) }
        val stored = stored(key, edit.version)
        return LoadedThumbnail(stored, needsRender = stored == null)
    }

    /** The current stored render of [key] for [version], cached in memory; `null` when missing or stale. */
    private suspend fun stored(key: String, version: String): Bitmap? {
        val store = store ?: return null
        val bitmap = withContext(Dispatchers.IO) { gate.withPermit { store.loadCurrent(key, targetPx, version) } } ?: return null
        cache.put(renderKey(key, version), bitmap)
        return bitmap
    }

    /** The image file's own thumbnail (embedded preview, CFA demosaic or Android decode), cached; `null` when none. */
    private suspend fun sourceImage(source: String, isRaw: Boolean): Bitmap? {
        val cacheKey = SOURCE_PREFIX + source
        cache.get(cacheKey)?.let { return it }
        if (synchronized(withoutPreview) { source in withoutPreview }) return null
        val decoded = withContext(Dispatchers.IO) { gate.withPermit { decode(Uri.parse(source), isRaw) } }
        if (decoded != null) cache.put(cacheKey, decoded) else synchronized(withoutPreview) { withoutPreview += source }
        return decoded
    }

    /**
     * Persists [bitmap] as [uri]'s thumbnail rendered from [version] (the darkroom's save and the Lighttable's
     * engine renders) and makes the next [load] with that version return it. False when there is no [store].
     */
    fun save(uri: String, bitmap: Bitmap, version: String): Boolean {
        // store at the size the lighttable decodes anyway; larger would only cost storage
        val stored = store?.save(uri, bitmap, version, maxLongSide = targetPx) ?: return false
        if (!stored) return false
        store.load(uri, targetPx)?.let { cache.put(renderKey(uri, version), it) }
        return true
    }

    /**
     * Drops [uri]'s thumbnail from the memory cache and the store, so the next [load] decodes the source again —
     * used when the sidecar holding the saved edit is deleted. True when a stored file was actually removed.
     */
    fun invalidate(uri: String): Boolean {
        forget(uri)
        return store?.delete(uri) ?: false
    }

    fun hasStored(key: String): Boolean = store?.has(key) ?: false

    /**
     * Gives [to] a copy of [from]'s stored thumbnail and its version (a new duplicate that copies the sidecar byte
     * for byte has the same version, so the copy is current at once); false when [from] has none.
     */
    fun copy(from: String, to: String): Boolean {
        val bytes = store?.loadBytes(from) ?: return false
        if (!store.saveBytes(to, bytes, store.version(from))) return false
        forget(to)
        return true
    }

    private fun forget(key: String) {
        val prefix = renderKey(key, "")
        cache.snapshot().keys.filter { it.startsWith(prefix) }.forEach { cache.remove(it) }
    }

    private fun renderKey(key: String, version: String) = "$key\u0000$version"

    internal fun decode(uri: Uri, isRaw: Boolean = true): Bitmap? = try {
        // a stored CFA demosaic exists only for a RAW without an embedded JPEG: reuse it without parsing the file
        val cfaKey = CFA_PREFIX + uri
        if (!isRaw) {
            ImageDecoder.decodeBitmap(ImageDecoder.createSource(resolver, uri)) { decoder, info, _ ->
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                decoder.setTargetSampleSize(EmbeddedPreview.sampleSize(maxOf(info.size.width, info.size.height), targetPx))
            }
        } else store?.loadCurrent(cfaKey, targetPx, CFA_VERSION) ?: resolver.openFileDescriptor(uri, "r")?.use { descriptor ->
            FileInputStream(descriptor.fileDescriptor).use { stream ->
                val source = ChannelSource(stream.channel)
                val jpeg = EmbeddedPreview.choose(EmbeddedPreview.candidates(source), targetPx)
                if (jpeg != null) {
                    decodeJpeg(source, jpeg)
                } else {
                    // no embedded JPEG (some phone DNGs): demosaic the uncompressed CFA raw itself and keep the
                    // result in the store under the image's own CFA key (it depends only on the file, not on edits)
                    CfaPreview.thumbnail(source, targetPx)?.let { image ->
                        val bitmap = cfaBitmap(image)
                        store?.save(cfaKey, bitmap, CFA_VERSION, maxLongSide = targetPx)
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

    companion object {
        /** The version tag of a stored CFA demosaic: it depends only on the image file, never on its edits. */
        const val CFA_VERSION = "source:cfa"
        private const val CFA_PREFIX = "cfa:"
        private const val SOURCE_PREFIX = "source\u0000"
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