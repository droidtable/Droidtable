// SPDX-License-Identifier: GPL-3.0-or-later
package com.michaeljakubec.darkdroid.engine

import org.junit.Assert.assertEquals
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
}
