// SPDX-License-Identifier: GPL-3.0-or-later
package droidtable.storage

import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * M3 (Roadmap_mask.md): [EditSession.setMask] — the pending mask edit of one instance coalesces
 * (latest wins), equals-the-baseline removes it again, the wire edit carries blend + complete form
 * list, non-blending modules are refused with [EditOutcome.NOT_MASKABLE], a second drawn-mask edit
 * with [EditOutcome.MASK_SAVE_LIMIT], and the form-list rules fail closed with `require`.
 */
class EditSessionMaskTest {

    // ---- fixture helpers (same shape as MaskValidatorTest) ----------------------

    private fun blendBytes(block: BlendParams.() -> Unit = {}): ByteArray {
        val b = BlendParams.parse(XmpCanonical.decodeBlob(ModuleLayouts.DEFAULT_BLEND_HEX))
        b.blendCst = BlendColorspace.RGB_SCENE
        b.apply(block)
        return b.toByteArray()
    }

    private fun srcHex(source: FloatArray) =
        XmpCanonical.hex(ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN)
            .putFloat(source[0]).putFloat(source[1]).array())

    private fun circleForm(id: Int, cx: Float, cy: Float, r: Float, num: Int = 0) = MaskForm(
        num, id, MaskType.CIRCLE, "circle #$id", MaskForm.VERSION, floatArrayOf(0f, 0f),
        MaskPoints.encode(listOf(CirclePoint(cx, cy, r, 0.02f))), 1,
    )

    private fun groupForm(id: Int, children: List<Pair<Int, Int>>, num: Int = 0) = MaskForm(
        num, id, MaskType.GROUP or MaskType.CLONE, "group `exposure'", MaskForm.VERSION, floatArrayOf(0f, 0f),
        MaskPoints.encode(children.map { (fid, state) -> GroupPoint(fid, id, state, 1f) }), children.size,
    )

    private fun entryOf(form: MaskForm) = TestXmp.MaskEntry(
        form.num, form.formid, form.type, form.name, form.version,
        XmpCanonical.hex(form.pointsBlob), form.nb, srcHex(form.source),
    )

    private fun MaskForm.at(num: Int) = MaskForm(num, formid, type, name, version, source, pointsBlob, nb)

    private val circle50 = circleForm(50, 0.5f, 0.5f, 0.1f)
    private val group100 = groupForm(100, listOf(50 to (MaskStateBits.USE or MaskStateBits.SHOW)))

    private val maskBlend get() = blendBytes { maskMode = MaskMode.ENABLED or MaskMode.MASK; maskId = 100 }

    /** Opened sidecar: bilat first, exposure last, with a drawn mask on exposure (num 1). */
    private fun opened(maskEntries: List<TestXmp.MaskEntry> = listOf(entryOf(circle50.at(1)), entryOf(group100.at(1)))) =
        TestXmp.build(
            items = listOf(
                TestXmp.Item("bilat", 0, TestXmp.floatBlob(20, 12, 0.25f), blend = XmpCanonical.hex(maskBlend), modversion = 3),
                TestXmp.Item("exposure", 0, TestXmp.exposureParams, blend = XmpCanonical.hex(maskBlend), modversion = 7),
            ),
            maskEntries = maskEntries,
        )

    private fun session() = EditSession(openedOf(opened()))

    // ---- acceptance and coalescing ----------------------------------------------

    @Test
    fun setMaskAppliesAndTheWireEditCarriesBlendAndCompleteForms() {
        val s = session()
        val moved = circleForm(50, 0.6f, 0.6f, 0.2f)
        val forms = listOf(moved, group100)
        assertEquals(EditOutcome.APPLIED, s.setMask("exposure", 0, maskBlend, forms))
        val edit = s.edit
        assertNotNull(edit)
        assertEquals("exposure", edit!!.operation)
        assertNotNull(edit.blend)
        assertArrayEquals(maskBlend, edit.blend)
        assertTrue(Masks.formsEqual(forms, edit.masks))
        // the pending edit is what the darkroom reads back
        val pending = s.pendingEdit("exposure", 0)
        assertTrue(Masks.formsEqual(forms, pending!!.masks))
    }

    @Test
    fun setMaskCoalescesPerInstanceLatestWins() {
        val s = session()
        val formsA = listOf(circleForm(50, 0.1f, 0.1f, 0.05f), group100)
        val formsB = listOf(circleForm(50, 0.9f, 0.9f, 0.2f), group100)
        assertEquals(EditOutcome.APPLIED, s.setMask("exposure", 0, maskBlend, formsA))
        assertEquals(EditOutcome.APPLIED, s.setMask("exposure", 0, maskBlend, formsB))
        assertTrue(Masks.formsEqual(formsB, s.pendingEdit("exposure", 0)!!.masks))
        assertEquals(1, s.edits.size)
    }

    @Test
    fun maskPreviewEditBuildsTheWireEditWithoutApplyingIt() {
        val s = session()
        val moved = circleForm(50, 0.6f, 0.6f, 0.2f)
        val forms = listOf(moved, group100)
        // nothing pending yet: the preview edit carries the new blend + forms
        val preview = s.maskPreviewEdit("exposure", 0, maskBlend, forms)
        assertNotNull(preview)
        assertEquals("exposure", preview!!.operation)
        assertArrayEquals(maskBlend, preview.blend)
        assertTrue(Masks.formsEqual(forms, preview.masks))
        // but the session is untouched
        assertNull(s.edit)
        assertNull(s.pendingEdit("exposure", 0))
        // equal to baseline: no mask edit needed for the preview
        assertNull(s.maskPreviewEdit("exposure", 0, maskBlend, listOf(circle50, group100)))
        // a non-blending module or an unknown instance gives null
        assertNull(s.maskPreviewEdit("flip", 0, maskBlend, forms))
        // after setMask the preview edit equals the pending one
        assertEquals(EditOutcome.APPLIED, s.setMask("exposure", 0, maskBlend, forms))
        val after = s.maskPreviewEdit("exposure", 0, maskBlend, forms)
        assertNotNull(after)
        assertTrue(Masks.formsEqual(after!!.masks, s.pendingEdit("exposure", 0)!!.masks))
    }

    @Test
    fun setMaskEqualToBaselineRemovesTheEditAgain() {
        val s = session()
        // baseline: blend = maskBlend, forms = circle50 + group100 (the effective snapshot)
        assertEquals(EditOutcome.APPLIED, s.setMask("exposure", 0, maskBlend, listOf(circle50, group100)))
        assertNull(s.edit)
        assertNull(s.pendingEdit("exposure", 0))
    }

    @Test
    fun parametricOnlyMaskEditKeepsTheFormsUntouched() {
        val s = session()
        val blend = blendBytes { maskMode = MaskMode.ENABLED or MaskMode.MASK or MaskMode.CONDITIONAL; maskId = 100; blendif = 0x400 }
        assertEquals(EditOutcome.APPLIED, s.setMask("exposure", 0, blend, null))
        val edit = s.edit
        assertNotNull(edit)
        assertNull(edit!!.masks)
        assertArrayEquals(blend, edit.blend)
    }

    @Test
    fun discardDropsThePendingMaskEdit() {
        val s = session()
        assertEquals(EditOutcome.APPLIED, s.setMask("exposure", 0, maskBlend, listOf(circleForm(50, 0.6f, 0.6f, 0.2f), group100)))
        s.discard("exposure", 0)
        assertNull(s.pendingEdit("exposure", 0))
        assertNull(s.edit)
    }

    // ---- guards ------------------------------------------------------------------

    @Test
    fun nonBlendingModuleIsNotMaskable() {
        val s = session()
        assertEquals(EditOutcome.NOT_MASKABLE, s.setMask("flip", 0, maskBlend, listOf(circle50, group100)))
        assertEquals(EditOutcome.NOT_MASKABLE, s.setMask("crop", 0, maskBlend, null))
    }

    @Test
    fun blendingModuleWithoutAnInstanceIsNoSuchInstance() {
        val s = session()
        assertEquals(EditOutcome.NO_SUCH_INSTANCE, s.setMask("vignette", 0, maskBlend, listOf(circle50, group100)))
    }

    @Test
    fun aSecondDrawnMaskEditInOneSaveIsRefused() {
        val s = session()
        val forms = listOf(circleForm(50, 0.6f, 0.6f, 0.2f), group100)
        assertEquals(EditOutcome.APPLIED, s.setMask("exposure", 0, maskBlend, forms))
        // bilat is blending-capable and has an instance with a valid blend in this fixture
        assertEquals(EditOutcome.MASK_SAVE_LIMIT, s.setMask("bilat", 0, maskBlend, forms))
        // ...but a parametric-only edit on bilat is still fine
        assertEquals(EditOutcome.APPLIED, s.setMask("bilat", 0, blendBytes { maskId = 0 }, null))
    }

    @Test
    fun invalidFormListsFailClosed() {
        val s = session()
        // wrong form version
        try {
            s.setMask("exposure", 0, maskBlend, listOf(circle50.copy().let { MaskForm(it.num, it.formid, it.type, it.name, 99, it.source, it.pointsBlob, it.nb) }, group100))
            fail("wrong form version must throw")
        } catch (e: IllegalArgumentException) { }
        // duplicate ids
        try {
            s.setMask("exposure", 0, maskBlend, listOf(circle50, circle50, group100))
            fail("duplicate form ids must throw")
        } catch (e: IllegalArgumentException) { }
        // mask_id without a group form in the list
        try {
            s.setMask("exposure", 0, maskBlend, listOf(circle50))
            fail("mask_id without group must throw")
        } catch (e: IllegalArgumentException) { }
        // clearing all forms requires mask_id 0
        try {
            s.setMask("exposure", 0, maskBlend, emptyList())
            fail("empty form list with mask_id set must throw")
        } catch (e: IllegalArgumentException) { }
        // wrong blend size
        try {
            s.setMask("exposure", 0, ByteArray(419), null)
            fail("wrong blend size must throw")
        } catch (e: IllegalArgumentException) { }
        // nothing became pending
        assertNull(s.edit)
    }

    @Test
    fun wrongSizedBlendIsRejectedBeforeTheOperationCheck() {
        val s = session()
        try {
            s.setMask("flip", 0, ByteArray(10), null)
            fail("blend size is validated first")
        } catch (e: IllegalArgumentException) { }
    }

    @Test
    fun deprecatedModulesAreNeverMaskableEvenInTheEnginesBlendingSet() {
        val s = session()
        // even if the engine's real IOP_FLAGS_SUPPORTS_BLENDING set includes a deprecated module (e.g. levels)
        s.maskableOperations = setOf("levels", "exposure")
        assertEquals(EditOutcome.NOT_MASKABLE, s.setMask("levels", 0, maskBlend, listOf(circle50, group100)))
        assertNull(s.maskPreviewEdit("levels", 0, maskBlend, listOf(circle50, group100)))
    }

    // ---- turn-on case: a module the opened history lacks ----------------

    /** Opened sidecar without grain; grain is blending-capable and has image-independent defaults. */
    private fun grainAbsent() = EditSession(openedOf(TestXmp.build(items = listOf(TestXmp.exposureItem(0f)))))

    @Test
    fun setMaskOnAnAbsentModuleIsRefusedUntilItIsTurnedOn() {
        val s = grainAbsent()
        assertEquals(EditOutcome.NO_SUCH_INSTANCE, s.setMask("grain", 0, maskBlend, listOf(circle50, group100)))
        assertNull(s.maskPreviewEdit("grain", 0, maskBlend, listOf(circle50, group100)))
        // a second instance cannot be created by a mask edit
        assertEquals(EditOutcome.APPLIED, s.setEnabled("grain", true))
        assertEquals(EditOutcome.NO_SUCH_INSTANCE, s.setMask("grain", 1, maskBlend, listOf(circle50, group100)))
    }

    @Test
    fun setMaskOnATurnedOnAbsentModuleCoalescesIntoItsOneEdit() {
        val s = grainAbsent()
        assertEquals(EditOutcome.APPLIED, s.setEnabled("grain", true))
        assertEquals(EditOutcome.APPLIED, s.setMask("grain", 0, maskBlend, listOf(circle50, group100)))
        // one wire edit of the new instance: switched on, with blend and the complete form list
        val edit = s.edit!!
        assertEquals("grain", edit.operation)
        assertTrue(edit.enabled)
        assertArrayEquals(maskBlend, edit.blend)
        assertTrue(Masks.formsEqual(listOf(circle50, group100), edit.masks))
        // the live preview edit of the not-yet-saved instance works the same way
        val preview = s.maskPreviewEdit("grain", 0, maskBlend, listOf(circle50, group100))
        assertNotNull(preview)
        assertArrayEquals(maskBlend, preview!!.blend)
        assertTrue(Masks.formsEqual(listOf(circle50, group100), preview.masks))
    }

    // ---- in-history instance without a blendop row (a mask not yet added) ----

    /** Opened sidecar whose instances carry no blendop_params (an empty attribute reads as absent). */
    private fun openedWithoutBlend() = EditSession(openedOf(TestXmp.build(
        items = listOf(
            TestXmp.Item("bilat", 0, TestXmp.floatBlob(20, 12, 0.25f), blend = "", modversion = 3),
            TestXmp.Item("exposure", 0, TestXmp.exposureParams, blend = "", modversion = 7),
        ),
    )))

    @Test
    fun drawnMaskEditOnAnInHistoryInstanceWithoutABlendopRow() {
        val s = openedWithoutBlend()
        // the instance is active in the history, only its blend blob is missing
        assertNotNull(s.maskState("exposure", 0))
        assertNull(s.maskState("exposure", 0)!!.blend)
        // a drawn-mask edit is accepted; the wire edit carries the new blend + complete forms
        val forms = listOf(circle50, group100)
        assertEquals(EditOutcome.APPLIED, s.setMask("exposure", 0, maskBlend, forms))
        val edit = s.edit
        assertNotNull(edit)
        assertEquals("exposure", edit!!.operation)
        assertArrayEquals(maskBlend, edit.blend)
        assertTrue(Masks.formsEqual(forms, edit.masks))
        // the live mask preview (the eye button) gets its wire edit too
        val preview = s.maskPreviewEdit("exposure", 0, maskBlend, forms)
        assertNotNull(preview)
        assertArrayEquals(maskBlend, preview!!.blend)
        assertTrue(Masks.formsEqual(forms, preview.masks))
    }

    @Test
    fun parametricOnlyMaskEditOnAnInHistoryInstanceWithoutABlendopRow() {
        val s = openedWithoutBlend()
        val blend = blendBytes { maskMode = MaskMode.ENABLED or MaskMode.CONDITIONAL; blendif = 0x400 }
        assertEquals(EditOutcome.APPLIED, s.setMask("exposure", 0, blend, null))
        val edit = s.edit
        assertNotNull(edit)
        assertNull(edit!!.masks)
        assertArrayEquals(blend, edit.blend)
        val preview = s.maskPreviewEdit("exposure", 0, blend, null)
        assertNotNull(preview)
        assertArrayEquals(blend, preview!!.blend)
    }
}
