// SPDX-License-Identifier: GPL-3.0-or-later
package darkdroid.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SafRequestsTest {
    @Test
    fun takesTheRawExtensionFromTheDisplayName() {
        assertEquals("CR2", SafRequests.extensionOf("IMG_7894.CR2"))
        assertEquals("nef", SafRequests.extensionOf("a.b.nef"))
    }

    @Test
    fun fallsBackWhenThereIsNoUsableExtension() {
        assertEquals("raw", SafRequests.extensionOf(null))
        assertEquals("raw", SafRequests.extensionOf("noextension"))
        assertEquals("raw", SafRequests.extensionOf("photo."))
        assertEquals("raw", SafRequests.extensionOf("photo.toolongextension"))
        assertEquals("raw", SafRequests.extensionOf("photo.c/r2"))
    }

    @Test
    fun convertsAnEditToTheBinderParcelable() {
        val edit = darkdroid.storage.SidecarEdit("bilat", byteArrayOf(1, 2, 3), 2)
        val converted = SafRequests.toEngineEdit(edit)
        assertEquals("bilat", converted.operation)
        assertEquals(2, converted.priority)
        assertTrue(converted.enabled)
        assertFalse(SafRequests.toEngineEdit(darkdroid.storage.SidecarEdit("bilat", byteArrayOf(1), 0, enabled = false)).enabled)
        assertEquals(listOf<Byte>(1, 2, 3), converted.params.toList())
    }
}