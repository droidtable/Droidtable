// SPDX-License-Identifier: GPL-3.0-or-later
package droidtable.storage

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.provider.DocumentsContract
import androidx.test.core.app.ApplicationProvider
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class ThumbnailLoaderTest {
    @get:Rule
    val temp = TemporaryFolder()

    private lateinit var provider: FakeDocumentProvider
    private lateinit var loader: ThumbnailLoader
    private lateinit var store: ThumbnailStore
    private lateinit var storeLoader: ThumbnailLoader

    @Before
    fun setUp() {
        provider = Robolectric.setupContentProvider(FakeDocumentProvider::class.java, FakeDocumentProvider.AUTHORITY)
        provider.root = temp.newFolder("photos")
        store = ThumbnailStore(temp.newFolder("thumbnails"))
        loader = ThumbnailLoader(ApplicationProvider.getApplicationContext<Context>().contentResolver, targetPx = 320)
        storeLoader = ThumbnailLoader(ApplicationProvider.getApplicationContext<Context>().contentResolver, targetPx = 320, store = store)
    }

    private fun uri(name: String) = DocumentsContract.buildDocumentUri(FakeDocumentProvider.AUTHORITY, name).toString()

    private fun jpeg(width: Int, height: Int): ByteArray {
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(Color.RED)
        return ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.JPEG, 90, it) }.toByteArray()
    }

    /** A little-endian TIFF whose IFD0 carries the orientation and a JPEG (JPEGInterchangeFormat). */
    private fun raw(jpeg: ByteArray, orientation: Int): ByteArray {
        val jpegAt = 8 + 2 + 3 * 12 + 4
        val buffer = ByteBuffer.allocate(jpegAt + jpeg.size).order(ByteOrder.LITTLE_ENDIAN)
        buffer.put("II".toByteArray()).putShort(42).putInt(8).putShort(3)
        buffer.putShort(0x112).putShort(3).putInt(1).putShort(orientation.toShort()).putShort(0)
        buffer.putShort(0x201).putShort(4).putInt(1).putInt(jpegAt)
        buffer.putShort(0x202).putShort(4).putInt(1).putInt(jpeg.size)
        buffer.putInt(0).put(jpeg)
        return buffer.array()
    }

    @Test
    fun decodesTheEmbeddedPreviewAndRotatesItByItsOrientation() {
        provider.add("IMG_1.CR2", raw(jpeg(400, 200), orientation = 6))
        val bitmap = runBlocking { loader.load(uri("IMG_1.CR2")).bitmap }
        assertNotNull(bitmap)
        assertEquals(200, bitmap!!.width)
        assertEquals(400, bitmap.height)
    }

    @Test
    fun keepsAnUprightPreviewAsIs() {
        provider.add("IMG_2.CR2", raw(jpeg(400, 200), orientation = 1))
        val bitmap = runBlocking { loader.load(uri("IMG_2.CR2")).bitmap }!!
        assertEquals(400, bitmap.width)
        assertEquals(200, bitmap.height)
    }

    @Test
    fun readsLargePreviewsAtReducedSize() {
        provider.add("IMG_3.CR2", raw(jpeg(1600, 800), orientation = 1))
        val bitmap = runBlocking { loader.load(uri("IMG_3.CR2")).bitmap }!!
        assertEquals(400, bitmap.width) // sample size 4 keeps the long side at or above 320
        assertEquals(200, bitmap.height)
    }

    private fun altered(version: String) = EditState(altered = true, version = version)

    @Test
    fun readsTheCameraRatingThroughTheProvider() {
        val rated = ByteBuffer.allocate(8 + 2 + 12 + 4).order(ByteOrder.LITTLE_ENDIAN)
            .put("II".toByteArray()).putShort(42).putInt(8).putShort(1)
            .putShort(0x4746).putShort(3).putInt(1).putShort(4).putShort(0).putInt(0).array()
        provider.add("IMG_R.CR2", rated)
        assertEquals(4, loader.cameraRating(android.net.Uri.parse(uri("IMG_R.CR2"))))
        assertNull(loader.cameraRating(android.net.Uri.parse(uri("IMG_1.CR2")))) // missing file
        provider.add("IMG_N.CR2", raw(jpeg(40, 20), orientation = 1))
        assertNull(loader.cameraRating(android.net.Uri.parse(uri("IMG_N.CR2"))))
    }

    @Test
    fun versionsOfOneImageKeepTheirOwnRendersAndShowTheSharedImageUntilRendered() {
        provider.add("IMG_5.CR2", raw(jpeg(400, 200), orientation = 1))
        val image = uri("IMG_5.CR2")
        val duplicate = uri("IMG_5_01.CR2.xmp")
        // the primary's render of its edit
        val edited = Bitmap.createBitmap(300, 150, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.BLUE) }
        assertTrue(storeLoader.save(image, edited, "primary"))
        // an edited duplicate without its own render shows the image's embedded preview and asks for a render
        val pending = runBlocking { storeLoader.load(duplicate, source = image, edit = altered("dup")) }
        assertEquals(400, pending.bitmap!!.width)
        assertTrue(pending.needsRender)
        // its own render then wins, and the primary keeps its thumbnail
        val dupEdit = Bitmap.createBitmap(200, 200, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.GREEN) }
        assertTrue(storeLoader.save(duplicate, dupEdit, "dup"))
        assertEquals(200, runBlocking { storeLoader.load(duplicate, source = image, edit = altered("dup")).bitmap }!!.width)
        assertEquals(300, runBlocking { storeLoader.load(image, edit = altered("primary")).bitmap }!!.width)
        // a new duplicate with a byte-identical sidecar starts with the source's render and its version
        val second = uri("IMG_5_02.CR2.xmp")
        assertTrue(storeLoader.copy(image, second))
        val copied = runBlocking { storeLoader.load(second, source = image, edit = altered("primary")) }
        assertEquals(300, copied.bitmap!!.width)
        assertFalse(copied.needsRender)
        assertFalse(storeLoader.copy(uri("none.CR2"), uri("x.xmp")))
        assertTrue(storeLoader.invalidate(second))
        assertEquals(400, runBlocking { storeLoader.load(second, source = image, edit = altered("primary")).bitmap }!!.width)
    }

    @Test
    fun theSecondLoadComesFromTheCache() {
        provider.add("IMG_4.CR2", raw(jpeg(400, 200), orientation = 1))
        val first = runBlocking { loader.load(uri("IMG_4.CR2")).bitmap }
        provider.root.resolve("IMG_4.CR2").delete()
        assertSame(first, runBlocking { loader.load(uri("IMG_4.CR2")).bitmap })
    }

    @Test
    fun filesWithoutAUsablePreviewGiveNothing() {
        provider.add("notes.CR2", ByteArray(2000) { 7 })
        provider.add("cr3.CR3", ByteArray(64).also { "ftypcrx ".toByteArray().copyInto(it, 4) })
        assertNull(runBlocking { loader.load(uri("notes.CR2")).bitmap })
        assertNull(runBlocking { loader.load(uri("cr3.CR3")).bitmap })
        assertNull(runBlocking { loader.load(uri("missing.CR2")).bitmap })
    }

    @Test
    fun decodesNonRawJpegAtReducedSizeAndCachesIt() {
        provider.add("photo.jpg", jpeg(1600, 800))
        val bitmap = runBlocking { loader.load(uri("photo.jpg"), isRaw = false).bitmap }!!
        assertEquals(400, bitmap.width)
        assertEquals(200, bitmap.height)
        provider.root.resolve("photo.jpg").delete()
        assertSame(bitmap, runBlocking { loader.load(uri("photo.jpg"), isRaw = false).bitmap })
    }

    @Test
    fun decodesNonRawPngAndKeepsItsColors() {
        val source = Bitmap.createBitmap(400, 200, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.BLUE) }
        val bytes = ByteArrayOutputStream().also { source.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
        provider.add("photo.png", bytes)
        val bitmap = runBlocking { loader.load(uri("photo.png"), isRaw = false).bitmap }!!
        assertEquals(400, bitmap.width)
        assertEquals(200, bitmap.height)
        assertEquals(Color.BLUE, bitmap.getPixel(0, 0))
    }

    @Test
    fun unreadableNonRawImagesGiveAPlaceholder() {
        provider.add("bad.png", byteArrayOf(1, 2, 3))
        assertNull(runBlocking { loader.load(uri("bad.png"), isRaw = false).bitmap })
        assertNull(runBlocking { loader.load(uri("missing.jpg"), isRaw = false).bitmap })
    }

    @Test
    fun anAlteredPhotoShowsItsCurrentRender() {
        provider.add("IMG_5.CR2", raw(jpeg(400, 200), orientation = 1)) // embedded preview is red
        val uri = uri("IMG_5.CR2")
        val edited = Bitmap.createBitmap(120, 80, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.BLUE) }
        assertTrue(storeLoader.save(uri, edited, "edit-1"))
        val loaded = runBlocking { storeLoader.load(uri, edit = altered("edit-1")) }
        assertFalse(loaded.needsRender)
        assertEquals(120, loaded.bitmap!!.width)
        assertEquals(80, loaded.bitmap!!.height)
        val pixel = loaded.bitmap!!.getPixel(60, 40)
        assertTrue(Color.blue(pixel) > 200)
        assertTrue(Color.red(pixel) < 60)
    }

    @Test
    fun aRenderOfAnOlderSidecarIsStaleAndAsksForANewOne() {
        provider.add("IMG_9.CR2", raw(jpeg(400, 200), orientation = 1))
        val uri = uri("IMG_9.CR2")
        val edited = Bitmap.createBitmap(120, 80, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.BLUE) }
        assertTrue(storeLoader.save(uri, edited, "edit-1"))
        // desktop darktable changed the sidecar since: the embedded preview shows until the new render is stored
        val stale = runBlocking { storeLoader.load(uri, edit = altered("edit-2")) }
        assertEquals(400, stale.bitmap!!.width)
        assertTrue(stale.needsRender)
        assertTrue(storeLoader.save(uri, edited, "edit-2"))
        assertFalse(runBlocking { storeLoader.load(uri, edit = altered("edit-2")) }.needsRender)
    }

    @Test
    fun anUnalteredPhotoShowsTheEmbeddedPreviewLikeDarktable() {
        provider.add("IMG_10.CR2", raw(jpeg(400, 200), orientation = 1))
        val uri = uri("IMG_10.CR2")
        // a render stored while the photo was edited; the edit was reset since (only the auto-applied history)
        val edited = Bitmap.createBitmap(120, 80, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.BLUE) }
        assertTrue(storeLoader.save(uri, edited, "edit-1"))
        val loaded = runBlocking { storeLoader.load(uri, edit = EditState(altered = false, version = "reset")) }
        assertEquals(400, loaded.bitmap!!.width)
        assertFalse(loaded.needsRender)
    }

    @Test
    fun anEditedJpegAsksForARenderAndShowsTheFileMeanwhile() {
        provider.add("photo.jpg", jpeg(400, 200))
        val loaded = runBlocking { storeLoader.load(uri("photo.jpg"), isRaw = false, edit = altered("jpeg-edit")) }
        assertEquals(400, loaded.bitmap!!.width)
        assertTrue(loaded.needsRender)
    }

    @Test
    fun invalidateDropsTheStoredThumbnailSoTheSourceIsDecodedAgain() {
        provider.add("IMG_8.CR2", raw(jpeg(400, 200), orientation = 1)) // embedded preview is red
        val uri = uri("IMG_8.CR2")
        val edited = Bitmap.createBitmap(120, 80, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.BLUE) }
        assertTrue(storeLoader.save(uri, edited, "edit-1"))
        assertEquals(120, runBlocking { storeLoader.load(uri, edit = altered("edit-1")).bitmap }!!.width) // the render wins
        assertTrue(storeLoader.invalidate(uri))
        assertFalse(store.has(uri))
        val loaded = runBlocking { storeLoader.load(uri, edit = altered("edit-1")) }
        assertEquals(400, loaded.bitmap!!.width) // back to the embedded preview, and a render is wanted again
        assertEquals(200, loaded.bitmap!!.height)
        assertTrue(loaded.needsRender)
        assertTrue(Color.red(loaded.bitmap!!.getPixel(200, 100)) > 200)
        assertFalse(storeLoader.invalidate(uri)) // nothing stored anymore
    }

    @Test
    fun aRawWithoutAnEmbeddedPreviewGetsItsThumbnailFromARender() {
        provider.add("phone.DNG", ByteArray(2000) { 7 }) // no JPEG inside and no CFA data, like a CR3 today
        val uri = uri("phone.DNG")
        val first = runBlocking { storeLoader.load(uri) }
        assertNull(first.bitmap) // placeholder until the engine render is stored
        assertTrue(first.needsRender)
        val rendered = Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.GREEN) }
        assertTrue(storeLoader.save(uri, rendered, EditState.NO_SIDECAR))
        val loaded = runBlocking { storeLoader.load(uri) }
        assertFalse(loaded.needsRender)
        assertEquals(100, loaded.bitmap!!.width)
        assertEquals(Color.GREEN and 0xF8F8F8, loaded.bitmap!!.getPixel(50, 50) and 0xF8F8F8) // JPEG is lossy
    }

    @Test
    fun savePutsTheThumbnailIntoTheMemoryCache() {
        provider.add("IMG_6.CR2", raw(jpeg(400, 200), orientation = 1))
        val uri = uri("IMG_6.CR2")
        val edited = Bitmap.createBitmap(90, 60, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.RED) }
        assertTrue(storeLoader.save(uri, edited, "edit-1"))
        provider.root.resolve("IMG_6.CR2").delete() // even with the source gone, the stored thumbnail loads
        val loaded = runBlocking { storeLoader.load(uri, edit = altered("edit-1")).bitmap }!!
        assertEquals(90, loaded.width)
        assertEquals(60, loaded.height)
    }

    @Test
    fun withoutAStoredThumbnailTheEmbeddedPreviewIsStillUsed() {
        provider.add("IMG_7.CR2", raw(jpeg(400, 200), orientation = 1))
        val bitmap = runBlocking { storeLoader.load(uri("IMG_7.CR2")).bitmap }!!
        assertEquals(400, bitmap.width)
        assertEquals(200, bitmap.height)
    }

    /** A little-endian TIFF whose IFD0 is an uncompressed 16-bit CFA image (RGGB, one strip per row), like a phone DNG. */
    private fun cfaRaw(width: Int, height: Int, embeddedJpeg: ByteArray? = null): ByteArray {
        val rowBytes = width * 2
        val entryCount = if (embeddedJpeg == null) 15 else 17
        val ifdAt = 8
        val dataAt = ifdAt + 2 + entryCount * 12 + 4
        val offsetsAt = dataAt
        val countsAt = offsetsAt + height * 4
        val blackAt = countsAt + height * 4
        val stripsAt = blackAt + 8
        val jpegAt = stripsAt + height * rowBytes
        val out = ByteArrayOutputStream()
        fun u16(v: Int) { out.write(v and 0xFF); out.write(v shr 8) }
        fun u32(v: Long) { for (i in 0..3) out.write(((v shr (8 * i)) and 0xFF).toInt()) }
        fun entry(tag: Int, type: Int, count: Long, value: Long) { u16(tag); u16(type); u32(count); u32(value) }
        fun inline(tag: Int, type: Int, count: Long, bytes: ByteArray) {
            u16(tag); u16(type); u32(count); out.write(bytes); if (bytes.size < 4) out.write(ByteArray(4 - bytes.size))
        }
        fun short(v: Int) = byteArrayOf(v.toByte(), (v shr 8).toByte())
        out.write("II".toByteArray()); u16(42); u32(ifdAt.toLong()); u16(entryCount)
        entry(0x100, 4, 1, width.toLong())
        entry(0x101, 4, 1, height.toLong())
        inline(0x102, 3, 1, short(16))
        inline(0x103, 3, 1, short(1))
        inline(0x106, 3, 1, short(32803))
        entry(0x111, 4, height.toLong(), offsetsAt.toLong())
        inline(0x112, 3, 1, short(1))
        inline(0x115, 3, 1, short(1))
        entry(0x116, 4, 1, 1)
        entry(0x117, 4, height.toLong(), countsAt.toLong())
        inline(0x11C, 3, 1, short(1))
        inline(0x828D, 3, 2, byteArrayOf(2, 0, 2, 0))
        inline(0x828E, 1, 4, byteArrayOf(0, 1, 1, 2))
        entry(0xC61A, 5, 1, blackAt.toLong())
        entry(0xC61D, 4, 1, 1023)
        if (embeddedJpeg != null) {
            entry(0x201, 4, 1, jpegAt.toLong())
            entry(0x202, 4, 1, embeddedJpeg.size.toLong())
        }
        u32(0)
        for (i in 0 until height) u32((stripsAt + i * rowBytes).toLong())
        for (i in 0 until height) u32(rowBytes.toLong())
        u32(0); u32(1)
        for (y in 0 until height) for (x in 0 until width) {
            u16(when ((y % 2) * 2 + x % 2) { 0 -> 1000; 3 -> 0; else -> 500 })
        }
        if (embeddedJpeg != null) out.write(embeddedJpeg)
        return out.toByteArray()
    }

    @Test
    fun aRawWithoutAnEmbeddedJpegIsDemosaicedFromItsCfaAndStored() {
        provider.add("phone.DNG", cfaRaw(16, 12))
        val uri = uri("phone.DNG")
        val bitmap = runBlocking { storeLoader.load(uri).bitmap }!!
        assertEquals(8, bitmap.width) // capped at half the raw size
        assertEquals(6, bitmap.height)
        // a render of the photo's edit lives under the photo's key; the demosaic must not overwrite it
        val edited = Bitmap.createBitmap(30, 20, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.BLUE) }
        assertTrue(storeLoader.save(uri, edited, "edit-1"))
        provider.root.resolve("phone.DNG").delete()
        // a new loader (empty memory cache) still gets both from the store
        val fresh = ThumbnailLoader(ApplicationProvider.getApplicationContext<Context>().contentResolver, targetPx = 320, store = store)
        assertNotNull(runBlocking { fresh.load(uri).bitmap })
        assertEquals(30, runBlocking { fresh.load(uri, edit = altered("edit-1")).bitmap }!!.width)
    }

    @Test
    fun aCfaRawDecodesEvenWithoutAStore() {
        provider.add("plain.DNG", cfaRaw(16, 12))
        assertNotNull(runBlocking { loader.load(uri("plain.DNG")).bitmap })
    }

    @Test
    fun theEmbeddedPreviewStillWinsOverTheCfaFallback() {
        provider.add("both.CR2", cfaRaw(16, 12, embeddedJpeg = jpeg(400, 200)))
        val bitmap = runBlocking { storeLoader.load(uri("both.CR2")).bitmap }!!
        assertEquals(400, bitmap.width)
        assertEquals(200, bitmap.height)
    }

    /** A CR3-like file the app's own reader finds nothing in (ISO BMFF, not TIFF). */
    private fun cr3() = ByteArray(64).also { "ftypcrx ".toByteArray().copyInto(it, 4) }

    @Test
    fun aFileTheAppCannotReadGetsTheEnginePreviewRotatedAndStored() {
        provider.add("IMG_1.CR3", cr3())
        val uri = uri("IMG_1.CR3")
        val asked = mutableListOf<String>()
        val engine = { raw: android.net.Uri -> asked += raw.toString(); EnginePreview(jpeg(400, 200), orientation = 6) }
        val withEngine = ThumbnailLoader(ApplicationProvider.getApplicationContext<Context>().contentResolver, targetPx = 320, store = store, enginePreview = engine)
        val loaded = runBlocking { withEngine.load(uri) }
        assertEquals(200, loaded.bitmap!!.width) // rotated by orientation 6
        assertEquals(400, loaded.bitmap!!.height)
        assertFalse(loaded.needsRender)
        assertEquals(6, withEngine.rawOrientation(android.net.Uri.parse(uri))) // the rotate/flip buttons know it too
        assertEquals(listOf(uri), asked)
        // the next run reuses the stored preview and orientation without asking the engine again
        val again = ThumbnailLoader(ApplicationProvider.getApplicationContext<Context>().contentResolver, targetPx = 320, store = store, enginePreview = engine)
        assertEquals(160, runBlocking { again.load(uri).bitmap }!!.width) // stored at the tile size (320 px long side)
        assertEquals(6, again.rawOrientation(android.net.Uri.parse(uri)))
        assertEquals(1, asked.size)
    }

    @Test
    fun withoutAnEnginePreviewAFileTheAppCannotReadAsksForARender() {
        provider.add("IMG_2.CR3", cr3())
        val none = ThumbnailLoader(ApplicationProvider.getApplicationContext<Context>().contentResolver, targetPx = 320, store = store, enginePreview = { null })
        val loaded = runBlocking { none.load(uri("IMG_2.CR3")) }
        assertNull(loaded.bitmap)
        assertTrue(loaded.needsRender)
        assertNull(none.rawOrientation(android.net.Uri.parse(uri("IMG_2.CR3"))))
    }

    @Test
    fun aTiffRawWithoutOrientationTagNeverAsksTheEngine() {
        provider.add("IMG_3.CR2", raw(jpeg(400, 200), orientation = 1))
        var asked = 0
        val withEngine = ThumbnailLoader(ApplicationProvider.getApplicationContext<Context>().contentResolver, targetPx = 320, store = store,
            enginePreview = { asked++; EnginePreview(jpeg(10, 10), 3) })
        assertEquals(400, runBlocking { withEngine.load(uri("IMG_3.CR2")).bitmap }!!.width)
        assertEquals(1, withEngine.rawOrientation(android.net.Uri.parse(uri("IMG_3.CR2"))))
        assertEquals(0, asked)
    }
}