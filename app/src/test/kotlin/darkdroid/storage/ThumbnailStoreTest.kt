// SPDX-License-Identifier: GPL-3.0-or-later
package darkdroid.storage

import android.graphics.Bitmap
import android.graphics.Color
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class ThumbnailStoreTest {

    @get:Rule
    val temp = TemporaryFolder()

    private lateinit var store: ThumbnailStore

    @Before
    fun setUp() {
        store = ThumbnailStore(temp.newFolder("thumbnails"))
    }

    private fun bitmap(width: Int, height: Int, color: Int): Bitmap =
        Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).apply { eraseColor(color) }

    @Test
    fun keyForIsAStableHexFingerprintOfTheUri() {
        val key = ThumbnailStore.keyFor("content://media/external/images/IMG_1.dng")
        assertEquals(key, ThumbnailStore.keyFor("content://media/external/images/IMG_1.dng"))
        assertEquals(64, key.length)
        assertTrue(key.all { it in '0'..'9' || it in 'a'..'f' })
        assertNotEquals(key, ThumbnailStore.keyFor("content://media/external/images/IMG_2.dng"))
    }

    @Test
    fun saveThenLoadRoundTripsTheBitmap() {
        assertTrue(store.save("uri-a", bitmap(300, 150, Color.RED))) // under the cap, stored as-is
        val loaded = store.load("uri-a", targetPx = 320)!!
        assertEquals(300, loaded.width)
        assertEquals(150, loaded.height)
        val pixel = loaded.getPixel(150, 75)
        assertTrue(Color.red(pixel) > 200)
        assertTrue(Color.green(pixel) < 60)
        assertTrue(Color.blue(pixel) < 60)
    }

    @Test
    fun saveCapsTheLongSideAtTheStoreMaximum() {
        assertTrue(store.save("uri-b", bitmap(2048, 1024, Color.GREEN)))
        val loaded = store.load("uri-b", targetPx = 320)!!
        assertEquals(ThumbnailStore.MAX_LONG_SIDE, loaded.width)
        assertEquals(ThumbnailStore.MAX_LONG_SIDE / 2, loaded.height)
    }

    @Test
    fun loadSamplesDownToTheTarget() {
        assertTrue(store.save("uri-c", bitmap(512, 256, Color.BLUE), maxLongSide = 512)) // stored larger on purpose
        val loaded = store.load("uri-c", targetPx = 100)!!
        assertEquals(128, loaded.width) // sample size 4 keeps the long side at or above 100
        assertEquals(64, loaded.height)
    }

    @Test
    fun missingOrCorruptEntriesGiveNothing() {
        assertNull(store.load("uri-none", targetPx = 320))
        assertFalse(store.has("uri-none"))
        assertTrue(store.saveBytes("uri-bad", byteArrayOf(1, 2, 3)))
        assertNull(store.load("uri-bad", targetPx = 320))
    }

    @Test
    fun saveBytesRoundTripsAndOverwritesAtomically() {
        val uri = "uri-bytes"
        assertTrue(store.saveBytes(uri, byteArrayOf(9, 8, 7)))
        assertEquals(3, store.loadBytes(uri)!!.size)
        assertTrue(store.saveBytes(uri, byteArrayOf(1)))
        assertEquals(byteArrayOf(1).toList(), store.loadBytes(uri)!!.toList())
        assertTrue(store.has(uri))
    }

    @Test
    fun deleteAndClearRemoveEntries() {
        store.saveBytes("uri-1", byteArrayOf(1))
        store.saveBytes("uri-2", byteArrayOf(2))
        assertTrue(store.delete("uri-1"))
        assertFalse(store.has("uri-1"))
        assertTrue(store.has("uri-2"))
        store.clear()
        assertFalse(store.has("uri-2"))
    }
}
