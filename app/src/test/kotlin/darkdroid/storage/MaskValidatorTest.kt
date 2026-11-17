// SPDX-License-Identifier: GPL-3.0-or-later
package darkdroid.storage

import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * M1 (Roadmap_mask.md): [SidecarEdit] mask payloads and the [SidecarValidator] rules that accept
 * exactly what the native mask writer produces — one history item (appended, or folded into the
 * last one when the params are unchanged) carrying the new blendop blob, plus one `masks_history`
 * row per form of the edit's complete form list, all with that item's num.
 */
class MaskValidatorTest {
    private val dt = XmpCanonical.DT_NS

    // ---- helpers ------------------------------------------------------------

    private fun blendHex(block: BlendParams.() -> Unit = {}): String {
        val b = BlendParams.parse(XmpCanonical.decodeBlob(ModuleLayouts.DEFAULT_BLEND_HEX))
        b.blendCst = BlendColorspace.RGB_SCENE
        b.apply(block)
        return XmpCanonical.hex(b.toByteArray())
    }

    private fun srcHex(source: FloatArray) =
        XmpCanonical.hex(ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN)
            .putFloat(source[0]).putFloat(source[1]).array())

    private fun circleForm(id: Int, cx: Float, cy: Float, r: Float, border: Float, num: Int = 0) = MaskForm(
        num, id, MaskType.CIRCLE, "circle #$id", MaskForm.VERSION, floatArrayOf(0f, 0f),
        MaskPoints.encode(listOf(CirclePoint(cx, cy, r, border))), 1,
    )

    private fun ellipseForm(id: Int, num: Int = 0) = MaskForm(
        num, id, MaskType.ELLIPSE, "ellipse #$id", MaskForm.VERSION, floatArrayOf(0f, 0f),
        MaskPoints.encode(listOf(EllipsePoint(0.5f, 0.5f, 0.1f, 0.05f, 30f, 0.02f, 0))), 1,
    )

    private fun groupForm(id: Int, children: List<Pair<Int, Int>>, num: Int = 0) = MaskForm(
        num, id, MaskType.GROUP or MaskType.CLONE, "group `exposure'", MaskForm.VERSION, floatArrayOf(0f, 0f),
        MaskPoints.encode(children.map { (fid, state) -> GroupPoint(fid, id, state, 1f) }), children.size,
    )

    /** The same form registered at another history num (MaskForm is immutable, so rebuild it). */
    private fun MaskForm.at(num: Int) = MaskForm(num, formid, type, name, version, source, pointsBlob, nb)

    private fun entryOf(form: MaskForm) = TestXmp.MaskEntry(
        form.num, form.formid, form.type, form.name, form.version,
        XmpCanonical.hex(form.pointsBlob), form.nb, srcHex(form.source),
    )

    private val circle50 = circleForm(50, 0.5f, 0.5f, 0.1f, 0.02f)
    private val group100 = groupForm(100, listOf(50 to (MaskStateBits.USE or MaskStateBits.SHOW)))

    /** Opened sidecar: bilat first, exposure last, with an existing drawn mask on exposure (num 1). */
    private val openedMasks = listOf(entryOf(circle50.at(1)), entryOf(group100.at(1)))

    private fun opened(blend: String = blendHex { maskMode = MaskMode.ENABLED or MaskMode.MASK; maskId = 100 }) = TestXmp.build(
        items = listOf(
            TestXmp.Item("bilat", 0, TestXmp.floatBlob(20, 12, 0.25f), blend = "01", modversion = 3),
            TestXmp.Item("exposure", 0, TestXmp.exposureParams, blend = blend, modversion = 7),
        ),
        maskEntries = openedMasks,
    )

    private val exposureParams get() = TestXmp.hex(TestXmp.exposureParams)

    // ---- SidecarEdit payload rules ------------------------------------------

    @Test
    fun maskEditRequiresBlendAndAConsistentGroup() {
        val blend = blendHex { maskMode = MaskMode.ENABLED or MaskMode.MASK; maskId = 100 }
        // masks without blend are rejected
        try {
            SidecarEdit("exposure", exposureParams, 0, masks = listOf(group100))
            fail("masks without blend must be rejected")
        } catch (e: IllegalArgumentException) { }
        // drawn mask id without its group form is rejected
        try {
            SidecarEdit("exposure", exposureParams, 0, blend = TestXmp.hex(blend), masks = listOf(circle50))
            fail("missing group form must be rejected")
        } catch (e: IllegalArgumentException) { }
        // clearing all forms with a stale mask id is rejected
        try {
            SidecarEdit("exposure", exposureParams, 0, blend = TestXmp.hex(blend), masks = emptyList())
            fail("empty form list with mask_id set must be rejected")
        } catch (e: IllegalArgumentException) { }
        // wrong blend size is rejected
        try {
            SidecarEdit("exposure", exposureParams, 0, blend = ByteArray(419), masks = null)
            fail("wrong blend size must be rejected")
        } catch (e: IllegalArgumentException) { }
        // a consistent edit is accepted
        val edit = SidecarEdit(
            "exposure", exposureParams, 0,
            blend = TestXmp.hex(blend), masks = listOf(circle50, group100),
        )
        assertNotNull(edit.blend)
        assertEquals(2, edit.masks!!.size)
    }

    // ---- validator: merged (in-place) mask edit ------------------------------

    @Test
    fun maskEditOnTheLastInstanceIsFoldedInPlaceWithMaskRowsAtItsNum() {
        val blend = blendHex {
            maskMode = MaskMode.ENABLED or MaskMode.MASK or MaskMode.CONDITIONAL
            maskId = 100
            blendif = 0x400
        }
        val movedCircle = circleForm(50, 0.6f, 0.6f, 0.2f, 0.02f)
        val newGroup = groupForm(100, listOf(50 to 3, 60 to (3 or MaskStateBits.UNION)))
        val ellipse = ellipseForm(60)
        val forms = listOf(movedCircle, ellipse, newGroup)
        val edit = SidecarEdit("exposure", exposureParams, 0, blend = TestXmp.hex(blend), masks = forms)

        // the native writer folds the edit into the last item (params unchanged): blend replaced in
        // place, history_end unchanged, and one masks_history row per form with num 1
        val staged = TestXmp.build(
            items = listOf(
                TestXmp.Item("bilat", 0, TestXmp.floatBlob(20, 12, 0.25f), blend = "01", modversion = 3),
                TestXmp.Item("exposure", 0, TestXmp.exposureParams, blend = blend, modversion = 7),
            ),
            maskEntries = openedMasks + forms.map { entryOf(it.at(1)) },
            currentHash = TestXmp.HASH_B,
        )
        assertEquals(SidecarValidation.Accepted, SidecarValidator.validate(opened(), staged, edit))
    }

    @Test
    fun maskEditOnAnEarlierInstanceAppendsAnItemAndMaskRowsAtTheNewNum() {
        val blend = blendHex { maskMode = MaskMode.ENABLED or MaskMode.MASK; maskId = 200; blendCst = BlendColorspace.LAB }
        val forms = listOf(circleForm(150, 0.3f, 0.3f, 0.05f, 0.01f), groupForm(200, listOf(150 to 3)))
        val edit = SidecarEdit(
            "bilat", TestXmp.hex(TestXmp.floatBlob(20, 12, 0.9f)), 0,
            blend = TestXmp.hex(blend), masks = forms,
        )
        val staged = TestXmp.build(
            items = listOf(
                TestXmp.Item("bilat", 0, TestXmp.floatBlob(20, 12, 0.25f), blend = "01", modversion = 3),
                TestXmp.Item("exposure", 0, TestXmp.exposureParams,
                    blend = blendHex { maskMode = MaskMode.ENABLED or MaskMode.MASK; maskId = 100 }, modversion = 7),
                TestXmp.Item("bilat", 0, TestXmp.floatBlob(20, 12, 0.9f), blend = blend, modversion = 3),
            ),
            maskEntries = openedMasks + forms.map { entryOf(it.at(2)) },
            currentHash = TestXmp.HASH_B,
        )
        assertEquals(SidecarValidation.Accepted, SidecarValidator.validate(opened(), staged, edit))
    }

    @Test
    fun parametricOnlyEditChangesNoMaskRows() {
        val blend = blendHex {
            maskMode = MaskMode.ENABLED or MaskMode.MASK or MaskMode.CONDITIONAL
            maskId = 100
            blendif = 0x600
        }
        val edit = SidecarEdit("exposure", exposureParams, 0, blend = TestXmp.hex(blend))
        val staged = TestXmp.build(
            items = listOf(
                TestXmp.Item("bilat", 0, TestXmp.floatBlob(20, 12, 0.25f), blend = "01", modversion = 3),
                TestXmp.Item("exposure", 0, TestXmp.exposureParams, blend = blend, modversion = 7),
            ),
            maskEntries = openedMasks, // unchanged
            currentHash = TestXmp.HASH_B,
        )
        assertEquals(SidecarValidation.Accepted, SidecarValidator.validate(opened(), staged, edit))

        // but a staged file that also adds mask rows is rejected for a parametric-only edit
        val withRows = TestXmp.build(
            items = listOf(
                TestXmp.Item("bilat", 0, TestXmp.floatBlob(20, 12, 0.25f), blend = "01", modversion = 3),
                TestXmp.Item("exposure", 0, TestXmp.exposureParams, blend = blend, modversion = 7),
            ),
            maskEntries = openedMasks + listOf(entryOf(group100.at(1))),
            currentHash = TestXmp.HASH_B,
        )
        val r = SidecarValidator.validate(opened(), withRows, edit)
        assertEquals(RejectReason.UNAPPROVED_CHANGE, (r as SidecarValidation.Rejected).reason)
    }

    // ---- validator: rejections ------------------------------------------------

    @Test
    fun maskEditWithWrongStagedBlendOrRowsIsRejected() {
        val blend = blendHex { maskMode = MaskMode.ENABLED or MaskMode.MASK; maskId = 100 }
        val forms = listOf(circleForm(50, 0.6f, 0.6f, 0.2f, 0.02f), group100)
        val edit = SidecarEdit("exposure", exposureParams, 0, blend = TestXmp.hex(blend), masks = forms)
        val baseItems = listOf(
            TestXmp.Item("bilat", 0, TestXmp.floatBlob(20, 12, 0.25f), blend = "01", modversion = 3),
            TestXmp.Item("exposure", 0, TestXmp.exposureParams, blend = blend, modversion = 7),
        )

        fun staged(maskEntries: List<TestXmp.MaskEntry>, itemBlend: String = blend) = TestXmp.build(
            items = baseItems.map { if (it.operation == "exposure") TestXmp.Item(it.operation, it.priority, it.params, it.name, itemBlend, it.modversion, it.enabled, it.handEdited) else it },
            maskEntries = maskEntries, currentHash = TestXmp.HASH_B,
        )

        // correct rows but different blend bytes in the staged item
        val wrongBlend = staged(openedMasks + forms.map { entryOf(it.at(1)) },
            itemBlend = blendHex { maskMode = MaskMode.ENABLED or MaskMode.MASK; maskId = 100; opacity = 80f })
        assertEquals(RejectReason.UNAPPROVED_CHANGE,
            (SidecarValidator.validate(opened(), wrongBlend, edit) as SidecarValidation.Rejected).reason)

        // a missing form row
        val missingRow = staged(openedMasks + listOf(entryOf(forms[0].at(1))))
        assertEquals(RejectReason.UNAPPROVED_CHANGE,
            (SidecarValidator.validate(opened(), missingRow, edit) as SidecarValidation.Rejected).reason)

        // rows with the wrong num
        val wrongNum = staged(openedMasks + forms.map { entryOf(it.at(0)) })
        assertEquals(RejectReason.UNAPPROVED_CHANGE,
            (SidecarValidator.validate(opened(), wrongNum, edit) as SidecarValidation.Rejected).reason)

        // an extra row
        val extraRow = staged(openedMasks + forms.map { entryOf(it.at(1)) } + entryOf(ellipseForm(60, num = 1)))
        assertEquals(RejectReason.UNAPPROVED_CHANGE,
            (SidecarValidator.validate(opened(), extraRow, edit) as SidecarValidation.Rejected).reason)

        // changed point bytes in a row
        val changedPoints = staged(openedMasks + listOf(
            entryOf(circleForm(50, 0.61f, 0.6f, 0.2f, 0.02f, num = 1)), entryOf(group100.at(1))))
        assertEquals(RejectReason.UNAPPROVED_CHANGE,
            (SidecarValidator.validate(opened(), changedPoints, edit) as SidecarValidation.Rejected).reason)
    }

    @Test
    fun twoMaskEditsInOneSaveAreRejected() {
        val blend = blendHex { maskMode = MaskMode.ENABLED or MaskMode.MASK; maskId = 100 }
        val edit = SidecarEdit("exposure", exposureParams, 0, blend = TestXmp.hex(blend), masks = listOf(circle50, group100))
        val edit2 = SidecarEdit("bilat", TestXmp.hex(TestXmp.floatBlob(20, 12, 0.9f)), 0,
            blend = TestXmp.hex(blend), masks = listOf(circle50, group100))
        val r = SidecarValidator.validate(opened(), opened(), listOf(edit, edit2))
        assertEquals(RejectReason.INVALID_EDIT, (r as SidecarValidation.Rejected).reason)
        assertTrue(r.detail.contains("mask"))
    }

    @Test
    fun maskEditOnASidecarWithoutMasksHistoryCreatesTheElement() {
        // opened has no masks_history at all; the edit adds circle+group, the staged file gains the element
        val plainOpened = TestXmp.build(items = listOf(
            TestXmp.Item("exposure", 0, TestXmp.exposureParams, blend = ModuleLayouts.DEFAULT_BLEND_HEX, modversion = 7),
        ))
        val blend = blendHex { maskMode = MaskMode.ENABLED or MaskMode.MASK; maskId = 100 }
        val forms = listOf(circle50, group100)
        val edit = SidecarEdit("exposure", exposureParams, 0, blend = TestXmp.hex(blend), masks = forms)
        val staged = TestXmp.build(
            items = listOf(TestXmp.Item("exposure", 0, TestXmp.exposureParams, blend = blend, modversion = 7)),
            maskEntries = forms.map { entryOf(it.at(0)) },
            currentHash = TestXmp.HASH_B,
        )
        assertEquals(SidecarValidation.Accepted, SidecarValidator.validate(plainOpened, staged, edit))
    }

    @Test
    fun maskEditOnAnAbsentModuleAppendsANewHistoryItemWithTheMaskRows() {
        // the turn-on case: grain is not in the opened history; the save appends it as a new history item
        // carrying the edit's blend blob and one masks_history row per form at the new item's num
        val blend = blendHex { maskMode = MaskMode.ENABLED or MaskMode.MASK; maskId = 100 }
        val forms = listOf(circle50, group100)
        val list = "darktable:iop_order_list=\"exposure,0,grain,0\""
        val base = listOf(TestXmp.Item("exposure", 0, TestXmp.exposureParams, modversion = 7))
        val opened = TestXmp.build(items = base, orderVersion = "0", extraDescriptionAttributes = list)
        val edit = SidecarEdit("grain", ByteArray(16), 0, blend = TestXmp.hex(blend), masks = forms)
        val staged = TestXmp.build(
            items = base + TestXmp.Item("grain", 0, "00".repeat(16), blend = blend, modversion = 2),
            maskEntries = forms.map { entryOf(it.at(1)) },
            currentHash = TestXmp.HASH_B, orderVersion = "0", extraDescriptionAttributes = list,
        )
        assertEquals(SidecarValidation.Accepted, SidecarValidator.validate(opened, staged, edit))
    }
}
