// SPDX-License-Identifier: GPL-3.0-or-later
package darkdroid.storage

import darkdroid.storage.TestXmp.HASH_A
import darkdroid.storage.TestXmp.HASH_B
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SidecarValidatorTest {
    private val opened = TestXmp.build()

    private fun rejected(v: SidecarValidation): SidecarValidation.Rejected {
        assertTrue("expected rejection but was $v", v is SidecarValidation.Rejected)
        return v as SidecarValidation.Rejected
    }

    @Test
    fun noOpAcceptsSemanticallyEqualReserialization() {
        val reserialized = TestXmp.build(attributeOrderReversed = true, indent = "\t")
        assertEquals(SidecarValidation.Accepted, SidecarValidator.validate(opened, reserialized, null))
    }

    @Test
    fun noOpComparesBlobsByDecodedBytesNotEncoding() {
        val raw = TestXmp.hex("0102030405060708090a0b0c0d0e0f10")
        val hexForm = TestXmp.build(items = listOf(TestXmp.Item("exposure", 0, TestXmp.exposureParams, blend = "0102")))
        val compressed = TestXmp.build(
            items = listOf(TestXmp.Item("exposure", 0, TestXmp.exposureParams, blend = TestXmp.gz(TestXmp.hex("0102")))),
        )
        assertEquals(SidecarValidation.Accepted, SidecarValidator.validate(hexForm, compressed, null))
        assertEquals(16, raw.size)
    }

    @Test
    fun noOpRejectsChangedParams() {
        val changed = TestXmp.build(
            items = listOf(TestXmp.Item("exposure", 0, TestXmp.editedParams), TestXmp.items()[1]),
        )
        val r = rejected(SidecarValidator.validate(opened, changed, null))
        assertEquals(RejectReason.UNAPPROVED_CHANGE, r.reason)
        assertTrue(r.paths.isNotEmpty())
    }

    @Test
    fun allowedEditIsAccepted() {
        val staged = TestXmp.withEdit()
        assertEquals(SidecarValidation.Accepted, SidecarValidator.validate(opened, staged, TestXmp.editOf()))
    }

    @Test
    fun allowedEditOnSecondModuleAndReserializationIsAccepted() {
        val params = "0000803f0000803f0000803f3e4ccccd0000803f"
        val staged = TestXmp.build(
            items = TestXmp.items() + TestXmp.Item("bilat", 0, params, blend = "01"),
            currentHash = HASH_B,
            attributeOrderReversed = true,
        )
        assertEquals(
            SidecarValidation.Accepted,
            SidecarValidator.validate(opened, staged, TestXmp.editOf(params, "bilat")),
        )
    }

    @Test
    fun editWithDifferentParamsThanRequestedIsRejected() {
        val staged = TestXmp.withEdit(params = "00000000000000000000803f0000000000000000000000000000803f")
        val r = rejected(SidecarValidator.validate(opened, staged, TestXmp.editOf()))
        assertEquals(RejectReason.UNAPPROVED_CHANGE, r.reason)
    }

    @Test
    fun editThatAppendsTwoHistoryItemsIsRejected() {
        val staged = TestXmp.build(
            items = TestXmp.items() + TestXmp.Item("exposure", 0, TestXmp.editedParams) +
                TestXmp.Item("exposure", 0, TestXmp.editedParams),
            currentHash = HASH_B,
        )
        assertEquals(RejectReason.UNAPPROVED_CHANGE, rejected(SidecarValidator.validate(opened, staged, TestXmp.editOf())).reason)
    }

    @Test
    fun editThatAlsoChangesMetadataIsRejected() {
        val staged = TestXmp.build(
            items = TestXmp.items() + TestXmp.Item("exposure", 0, TestXmp.editedParams),
            currentHash = HASH_B,
            rights = listOf("someone else"),
        )
        val r = rejected(SidecarValidator.validate(opened, staged, TestXmp.editOf()))
        assertEquals(RejectReason.UNAPPROVED_CHANGE, r.reason)
    }

    @Test
    fun lossyChangeDroppingAlternativeIsRejected() {
        val lossyOpened = TestXmp.build(rights = listOf("owner", "proprietaire"))
        val staged = TestXmp.build(rights = listOf("owner"))
        assertEquals(RejectReason.UNAPPROVED_CHANGE, rejected(SidecarValidator.validate(lossyOpened, staged, null)).reason)
    }

    @Test
    fun lossyChangeDroppingHistoryItemIsRejected() {
        val staged = TestXmp.build(items = TestXmp.items().take(1), historyEnd = 1)
        assertEquals(RejectReason.UNAPPROVED_CHANGE, rejected(SidecarValidator.validate(opened, staged, null)).reason)
    }

    @Test
    fun editedInstanceMustExist() {
        val r = rejected(SidecarValidator.validate(opened, TestXmp.withEdit(), TestXmp.editOf(priority = 3)))
        assertEquals(RejectReason.INVALID_EDIT, r.reason)
    }

    @Test
    fun editRequiresACompleteActiveHistory() {
        val partial = TestXmp.build(historyEnd = 1)
        val r = rejected(SidecarValidator.validate(partial, TestXmp.withEdit(), TestXmp.editOf()))
        assertEquals(RejectReason.INVALID_EDIT, r.reason)
    }

    @Test
    fun editedSidecarNeedsNativeSixteenByteHash() {
        val missing = TestXmp.build(items = TestXmp.items() + TestXmp.Item("exposure", 0, TestXmp.editedParams), currentHash = null)
        val short = TestXmp.withEdit(hash = "00112233")
        assertEquals(RejectReason.INVALID_EDIT, rejected(SidecarValidator.validate(opened, missing, TestXmp.editOf())).reason)
        assertEquals(RejectReason.INVALID_EDIT, rejected(SidecarValidator.validate(opened, short, TestXmp.editOf())).reason)
    }

    @Test
    fun editedSidecarWithUndecodableHashIsMalformed() {
        val bad = TestXmp.withEdit(hash = "zz")
        assertEquals(RejectReason.MALFORMED_STAGED, rejected(SidecarValidator.validate(opened, bad, TestXmp.editOf())).reason)
    }

    @Test
    fun malformedStagedFilesAreRejected() {
        val cases = mapOf(
            "empty" to ByteArray(0),
            "not xml" to "not xml".toByteArray(),
            "truncated" to opened.copyOf(opened.size / 2),
            "doctype" to ("<!DOCTYPE x [<!ENTITY e \"x\">]>".toByteArray() + opened),
            "wrong version" to String(opened).replace("xmp_version=\"5\"", "xmp_version=\"4\"").toByteArray(),
            "odd hex" to String(opened).replace(TestXmp.exposureParams, "abc").toByteArray(),
            "bad base64" to String(opened).replace("blendop_params=\"01\"", "blendop_params=\"gz12!!!!\"").toByteArray(),
            "truncated gz" to String(opened).replace("blendop_params=\"01\"", "blendop_params=\"gz12eJwA\"").toByteArray(),
            "oversize" to ByteArray(XmpCanonical.MAX_SIDECAR_BYTES + 1) { ' '.code.toByte() },
        )
        for ((label, staged) in cases) {
            assertEquals(label, RejectReason.MALFORMED_STAGED, rejected(SidecarValidator.validate(opened, staged, null)).reason)
        }
    }

    @Test
    fun malformedOpenedBaselineIsReported() {
        val r = rejected(SidecarValidator.validate("nope".toByteArray(), opened, null))
        assertEquals(RejectReason.MALFORMED_OPENED, r.reason)
    }

    @Test
    fun reportsPathsWithoutValues() {
        val staged = TestXmp.build(rights = listOf("secret-value"))
        val r = rejected(SidecarValidator.validate(opened, staged, null))
        assertTrue(r.paths.none { it.contains("secret-value") } && !r.detail.contains("secret-value"))
    }

    private fun withDerived(name: String?, edited: Boolean) = TestXmp.build(
        items = TestXmp.items() + if (edited) listOf(TestXmp.Item("exposure", 0, TestXmp.editedParams)) else emptyList(),
        currentHash = if (edited) HASH_B else HASH_A,
        extraDescriptionAttributes = name?.let { TestXmp.derivedFrom(it) } ?: "",
    )

    @Test
    fun derivedFromFollowsTheRawNameTheEngineWasGiven() {
        val desktop = withDerived("sample1.cr2", edited = false)
        val staged = withDerived("IMG_0001.CR2", edited = true)
        assertEquals(
            SidecarValidation.Accepted,
            SidecarValidator.validate(desktop, staged, TestXmp.editOf(), rawName = "IMG_0001.CR2"),
        )
        // Without the raw name the difference is unapproved, and so is a name the engine did not use.
        assertEquals(RejectReason.UNAPPROVED_CHANGE, rejected(SidecarValidator.validate(desktop, staged, TestXmp.editOf())).reason)
        assertEquals(
            RejectReason.UNAPPROVED_CHANGE,
            rejected(SidecarValidator.validate(desktop, staged, TestXmp.editOf(), rawName = "other.CR2")).reason,
        )
    }

    @Test
    fun derivedFromIsAcceptedUnchangedWhenTheNamesAgreeAndNeverAdded() {
        val same = withDerived("a.cr2", edited = false)
        assertEquals(SidecarValidation.Accepted, SidecarValidator.validate(same, withDerived("a.cr2", edited = true), TestXmp.editOf(), "a.cr2"))
        val none = withDerived(null, edited = false)
        assertEquals(SidecarValidation.Accepted, SidecarValidator.validate(none, withDerived(null, edited = true), TestXmp.editOf(), "a.cr2"))
        assertEquals(
            RejectReason.UNAPPROVED_CHANGE,
            rejected(SidecarValidator.validate(none, withDerived("a.cr2", edited = true), TestXmp.editOf(), "a.cr2")).reason,
        )
    }

    @Test(expected = IllegalArgumentException::class)
    fun editRejectsUnsupportedOperation() {
        SidecarEdit("sharpen", byteArrayOf(1), 0)
    }

    @Test
    fun hashesAreNotInterpreted() {
        // Changing only the current hash without an edit is still a semantic change.
        val staged = TestXmp.build(currentHash = HASH_B)
        assertEquals(HASH_A.length, HASH_B.length)
        assertEquals(RejectReason.UNAPPROVED_CHANGE, rejected(SidecarValidator.validate(opened, staged, null)).reason)
    }
}
