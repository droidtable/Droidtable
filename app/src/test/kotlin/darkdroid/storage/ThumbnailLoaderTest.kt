// SPDX-License-Identifier: GPL-3.0-or-later
package darkdroid.storage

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
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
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

    @Before
    fun setUp() {
        provider = Robolectric.setupContentProvider(FakeDocumentProvider::class.java, FakeDocumentProvider.AUTHORITY)
        provider.root = temp.newFolder("photos")
        loader = ThumbnailLoader(ApplicationProvider.getApplicationContext<Context>().contentResolver, targetPx = 320)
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
        val bitmap = runBlocking { loader.load(uri("IMG_1.CR2")) }
        assertNotNull(bitmap)
        assertEquals(200, bitmap!!.width)
        assertEquals(400, bitmap.height)
    }

    @Test
    fun keepsAnUprightPreviewAsIs() {
        provider.add("IMG_2.CR2", raw(jpeg(400, 200), orientation = 1))
        val bitmap = runBlocking { loader.load(uri("IMG_2.CR2")) }!!
        assertEquals(400, bitmap.width)
        assertEquals(200, bitmap.height)
    }

    @Test
    fun readsLargePreviewsAtReducedSize() {
        provider.add("IMG_3.CR2", raw(jpeg(1600, 800), orientation = 1))
        val bitmap = runBlocking { loader.load(uri("IMG_3.CR2")) }!!
        assertEquals(400, bitmap.width) // sample size 4 keeps the long side at or above 320
        assertEquals(200, bitmap.height)
    }

    @Test
    fun theSecondLoadComesFromTheCache() {
        provider.add("IMG_4.CR2", raw(jpeg(400, 200), orientation = 1))
        val first = runBlocking { loader.load(uri("IMG_4.CR2")) }
        provider.root.resolve("IMG_4.CR2").delete()
        assertSame(first, runBlocking { loader.load(uri("IMG_4.CR2")) })
    }

    @Test
    fun filesWithoutAUsablePreviewGiveNothing() {
        provider.add("notes.CR2", ByteArray(2000) { 7 })
        provider.add("cr3.CR3", ByteArray(64).also { "ftypcrx ".toByteArray().copyInto(it, 4) })
        assertNull(runBlocking { loader.load(uri("notes.CR2")) })
        assertNull(runBlocking { loader.load(uri("cr3.CR3")) })
        assertNull(runBlocking { loader.load(uri("missing.CR2")) })
    }

    @Test
    fun decodesNonRawJpegAtReducedSizeAndCachesIt() {
        provider.add("photo.jpg", jpeg(1600, 800))
        val bitmap = runBlocking { loader.load(uri("photo.jpg"), isRaw = false) }!!
        assertEquals(400, bitmap.width)
        assertEquals(200, bitmap.height)
        provider.root.resolve("photo.jpg").delete()
        assertSame(bitmap, runBlocking { loader.load(uri("photo.jpg"), isRaw = false) })
    }

    @Test
    fun decodesNonRawPngAndKeepsItsColors() {
        val source = Bitmap.createBitmap(400, 200, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.BLUE) }
        val bytes = ByteArrayOutputStream().also { source.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
        provider.add("photo.png", bytes)
        val bitmap = runBlocking { loader.load(uri("photo.png"), isRaw = false) }!!
        assertEquals(400, bitmap.width)
        assertEquals(200, bitmap.height)
        assertEquals(Color.BLUE, bitmap.getPixel(0, 0))
    }

    @Test
    fun unreadableNonRawImagesGiveAPlaceholder() {
        provider.add("bad.png", byteArrayOf(1, 2, 3))
        assertNull(runBlocking { loader.load(uri("bad.png"), isRaw = false) })
        assertNull(runBlocking { loader.load(uri("missing.jpg"), isRaw = false) })
    }
}