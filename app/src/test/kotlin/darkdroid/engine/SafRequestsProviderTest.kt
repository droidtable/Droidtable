// SPDX-License-Identifier: GPL-3.0-or-later
package darkdroid.engine

import android.content.Context
import android.net.Uri
import android.os.ParcelFileDescriptor
import androidx.test.core.app.ApplicationProvider
import darkdroid.storage.FakeDocumentProvider
import darkdroid.storage.SidecarEdit
import java.io.File
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SafRequestsProviderTest {
    @get:Rule
    val temp = TemporaryFolder()

    private lateinit var provider: FakeDocumentProvider
    private val resolver get() = ApplicationProvider.getApplicationContext<Context>().contentResolver

    @Before
    fun setUp() {
        provider = Robolectric.setupContentProvider(FakeDocumentProvider::class.java, FakeDocumentProvider.AUTHORITY)
        provider.root = temp.newFolder("documents")
        provider.add("IMG_1.CR2", byteArrayOf(1, 2, 3))
        provider.add("IMG_1.CR2.xmp", byteArrayOf(4, 5))
    }

    private fun read(descriptor: ParcelFileDescriptor) =
        ParcelFileDescriptor.AutoCloseInputStream(descriptor).use { it.readBytes() }

    @Test
    fun rendersGetReadOnlyInputsAWritableOutputAndTheEdits() {
        val output = File(temp.root, "out.png").apply { writeBytes(ByteArray(10)) }
        val edit = SidecarEdit("exposure", byteArrayOf(9, 8), 1)
        val request = SafRequests.create(
            resolver, provider.uri("IMG_1.CR2"), provider.uri("IMG_1.CR2.xmp"), Uri.fromFile(output), 2048, listOf(edit),
        )
        try {
            assertEquals(EngineProtocol.VERSION, request.protocolVersion)
            assertTrue(EngineProtocol.REQUEST_ID.matches(request.requestId))
            assertEquals("CR2", request.rawExtension)
            assertEquals("IMG_1.CR2", request.rawName)
            assertEquals(2048, request.maxDimension)
            assertEquals(1, request.edits.size)
            assertEquals("exposure", request.edits[0].operation)
            assertEquals(1, request.edits[0].priority)
            assertArrayEquals(byteArrayOf(9, 8), request.edits[0].params)
            assertEquals(0, output.length()) // "wt" truncated the previous content
            assertArrayEquals(byteArrayOf(1, 2, 3), read(request.raw.dup()))
        } finally {
            SafRequests.close(request)
        }
    }

    @Test
    fun aMissingInputClosesWhatWasOpenedAndFails() {
        try {
            SafRequests.create(resolver, provider.uri("IMG_1.CR2"), provider.uri("missing.xmp"), Uri.fromFile(File(temp.root, "o")), 1)
            throw AssertionError("expected an exception")
        } catch (expected: Exception) {
        }
    }

    @Test
    fun sidecarWritesCarryTheOpenedCopyAndAnEmptyStagingFile() {
        val opened = File(temp.root, "opened.xmp").apply { writeBytes(byteArrayOf(7, 7, 7)) }
        val staging = File(temp.root, "staged.xmp").apply { writeBytes(byteArrayOf(1)) }
        val edit = SidecarEdit("bilat", byteArrayOf(5), 0)
        val request = SafRequests.createSidecarWrite(resolver, provider.uri("IMG_1.CR2"), opened, staging, listOf(edit))
        try {
            assertEquals(EngineProtocol.VERSION, request.protocolVersion)
            assertEquals("CR2", request.rawExtension)
            assertEquals("IMG_1.CR2", request.rawName)
            assertArrayEquals(byteArrayOf(7, 7, 7), read(request.sidecar.dup()))
            assertEquals(0, staging.length())
            ParcelFileDescriptor.AutoCloseOutputStream(request.output.dup()).use { it.write(byteArrayOf(3, 3)) }
            assertArrayEquals(byteArrayOf(3, 3), staging.readBytes())
            assertEquals("bilat", request.edits.single().operation)
        } finally {
            SafRequests.close(request)
        }
        assertArrayEquals(byteArrayOf(1, 2, 3), provider.bytes("IMG_1.CR2"))
    }

    @Test
    fun aRenderWithoutSidecarCarriesNone() {
        val output = File(temp.root, "o.png")
        val request = SafRequests.create(resolver, provider.uri("IMG_1.CR2"), null, Uri.fromFile(output), 512)
        try {
            assertEquals(null, request.sidecar)
            assertEquals("IMG_1.CR2", request.rawName)
        } finally {
            SafRequests.close(request)
        }
    }

    @Test
    fun theDefaultSidecarRequestHasNeitherOpenedSidecarNorEdit() {
        val staging = File(temp.root, "staged.xmp")
        val request = SafRequests.createSidecarWrite(resolver, provider.uri("IMG_1.CR2"), null, staging, emptyList())
        try {
            assertEquals(null, request.sidecar)
            assertEquals(0, request.edits.size)
            assertEquals("CR2", request.rawExtension)
        } finally {
            SafRequests.close(request)
        }
    }
}
