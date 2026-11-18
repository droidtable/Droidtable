// SPDX-License-Identifier: GPL-3.0-or-later
package darkdroid.storage

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Persisted lighttable thumbnails: the rendered darkroom preview of a photo, stored as a small JPEG in the app's
 * private storage, keyed by the photo's content URI. A saved edit can change the image completely, so the
 * lighttable shows this stored thumbnail instead of the RAW's factory-embedded preview; it is also the only
 * thumbnail a RAW without an embedded preview (some phone DNGs) ever gets. Derived data: losing it falls back to
 * the embedded preview (or the placeholder), never to a broken tile.
 *
 * The byte-level storage ([saveBytes], [loadBytes], [keyFor]) is pure JVM and unit-tested; the Bitmap layer is a
 * thin compress/decode on top, covered by Robolectric tests.
 */
class ThumbnailStore(private val directory: File) {

    init {
        directory.mkdirs()
    }

    /** The file [uri]'s thumbnail lives in. */
    fun fileFor(uri: String): File = File(directory, keyFor(uri) + ".jpg")

    /** Writes [bytes] for [uri], replacing any previous thumbnail (partial file + rename, so a crash never leaves a half-written one). */
    fun saveBytes(uri: String, bytes: ByteArray): Boolean = try {
        val target = fileFor(uri)
        val partial = File(directory, target.name + ".partial")
        partial.writeBytes(bytes)
        target.delete() // File.renameTo does not overwrite on every platform
        if (partial.renameTo(target)) true else {
            partial.delete()
            false
        }
    } catch (e: IOException) {
        false
    }

    /** The stored bytes for [uri], or `null` when there are none or they cannot be read. */
    fun loadBytes(uri: String): ByteArray? = try {
        fileFor(uri).takeIf { it.isFile }?.readBytes()
    } catch (e: IOException) {
        null
    }

    fun has(uri: String): Boolean = fileFor(uri).isFile

    fun delete(uri: String): Boolean = fileFor(uri).let { if (it.isFile) it.delete() else false }

    /** Drops every stored thumbnail. */
    fun clear() {
        directory.listFiles()?.forEach { it.delete() }
    }

    /**
     * Compresses [bitmap] as JPEG (capped at [maxLongSide] on the long side, so a 1024 px darkroom preview does not
     * store more than a lighttable tile can show) and stores it for [uri]. Returns false when nothing was written.
     */
    fun save(uri: String, bitmap: Bitmap, maxLongSide: Int = MAX_LONG_SIDE, quality: Int = JPEG_QUALITY): Boolean {
        val longSide = max(bitmap.width, bitmap.height)
        val scaled = if (longSide > maxLongSide) {
            val factor = maxLongSide.toFloat() / longSide
            Bitmap.createScaledBitmap(bitmap, (bitmap.width * factor).roundToInt(), (bitmap.height * factor).roundToInt(), true)
        } else bitmap
        val bytes = ByteArrayOutputStream().also { out ->
            if (!scaled.compress(Bitmap.CompressFormat.JPEG, quality, out)) return false
        }.toByteArray()
        if (scaled !== bitmap) scaled.recycle()
        return saveBytes(uri, bytes)
    }

    /** The stored thumbnail of [uri] decoded at about [targetPx] on the long side, or `null` when there is none. */
    fun load(uri: String, targetPx: Int): Bitmap? {
        val bytes = loadBytes(uri) ?: return null
        if (bytes.size < 4) return null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        // a bounds-only decode returns null by contract; the dimensions (or -1 on failure) are the result
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        val options = BitmapFactory.Options().apply {
            inSampleSize = EmbeddedPreview.sampleSize(max(bounds.outWidth, bounds.outHeight), targetPx)
        }
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
    }

    companion object {

        /** Default cap on the stored long side: one lighttable tile is ~112–160 dp, i.e. about 320 px. */
        const val MAX_LONG_SIDE = 320
        const val JPEG_QUALITY = 88

        /** Stable, file-name-safe key for a photo URI: SHA-256 of the URI string, hex-encoded. */
        fun keyFor(uri: String): String =
            MessageDigest.getInstance("SHA-256").digest(uri.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
    }
}
