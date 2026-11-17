// SPDX-License-Identifier: GPL-3.0-or-later
package darkdroid.engine

import org.junit.Assert.assertArrayEquals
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

    @Test
    fun convertsAMaskEditToBlendAndTlvInTheBinderParcelable() {
        val circle = darkdroid.storage.MaskForm(
            0, 42, darkdroid.storage.MaskType.CIRCLE, "circle", darkdroid.storage.MaskForm.VERSION,
            floatArrayOf(0f, 0f),
            darkdroid.storage.MaskPoints.encode(listOf(darkdroid.storage.CirclePoint(0.5f, 0.5f, 0.2f, 0.01f))), 1,
        )
        val group = darkdroid.storage.MaskForm(
            0, 43, darkdroid.storage.MaskType.GROUP or darkdroid.storage.MaskType.CLONE, "group", darkdroid.storage.MaskForm.VERSION,
            floatArrayOf(0f, 0f),
            darkdroid.storage.MaskPoints.encode(listOf(darkdroid.storage.GroupPoint(42, 43, 3, 1f))), 1,
        )
        val forms = listOf(circle, group)
        val blend = darkdroid.storage.BlendParams.parse(ByteArray(darkdroid.storage.BlendParams.SIZE) { 3 })
            .apply { maskId = 43 }.toByteArray()
        val edit = darkdroid.storage.SidecarEdit("exposure", byteArrayOf(1), 0, blend = blend, masks = forms)
        val converted = SafRequests.toEngineEdit(edit)
        assertArrayEquals(blend, converted.blend)
        assertArrayEquals(darkdroid.storage.Masks.encodeForms(forms), converted.masks)
    }

    @Test
    fun aParametricOnlyEditCarriesBlendButNoMaskTlv() {
        val edit = darkdroid.storage.SidecarEdit("exposure", byteArrayOf(1), 0, blend = ByteArray(darkdroid.storage.BlendParams.SIZE))
        val converted = SafRequests.toEngineEdit(edit)
        assertEquals(darkdroid.storage.BlendParams.SIZE, converted.blend!!.size)
        assertTrue(converted.masks == null)
    }

    @Test
    fun aPlainEditCarriesNeitherBlendNorMasks() {
        val converted = SafRequests.toEngineEdit(darkdroid.storage.SidecarEdit("bilat", byteArrayOf(1), 0))
        assertTrue(converted.blend == null)
        assertTrue(converted.masks == null)
    }
}