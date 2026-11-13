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
    fun lensEditIsAcceptedLikeTheOtherModules() {
        val base = TestXmp.items() + TestXmp.lensItem()
        val openedLens = TestXmp.build(items = base)
        val edited = TestXmp.lensItem(scale = 1.5f)
        val staged = TestXmp.build(items = base + edited, currentHash = HASH_B)
        val edit = SidecarEdit("lens", TestXmp.hex(edited.params), 0)
        assertEquals(SidecarValidation.Accepted, SidecarValidator.validate(openedLens, staged, edit))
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
        SidecarEdit("denoiseprofile", byteArrayOf(1), 0)
    }

    @Test
    fun hashesAreNotInterpreted() {
        // Changing only the current hash without an edit is still a semantic change.
        val staged = TestXmp.build(currentHash = HASH_B)
        assertEquals(HASH_A.length, HASH_B.length)
        assertEquals(RejectReason.UNAPPROVED_CHANGE, rejected(SidecarValidator.validate(opened, staged, null)).reason)
    }

    private val baseItems = listOf(TestXmp.exposureItem(0f))
    private val defaultOpened = TestXmp.build(items = baseItems)
    private val sharpenParams = TestXmp.sharpenParams(2f, 0.8f, 0.5f)
    private val sharpenEdit = SidecarEdit("sharpen", sharpenParams, 0)

    private fun withSharpen(blend: String = ModuleLayouts.DEFAULT_BLEND_HEX, order: String = "4", modversion: Int = 1) = TestXmp.build(
        items = baseItems + TestXmp.Item("sharpen", 0, sharpenParams.joinToString("") { "%02x".format(it) }, blend = blend, modversion = modversion),
        currentHash = HASH_B, orderVersion = order,
    )

    @Test
    fun aModuleSwitchedOnByItsFirstEditIsAccepted() {
        assertEquals(SidecarValidation.Accepted, SidecarValidator.validate(defaultOpened, withSharpen(), sharpenEdit))
    }

    @Test
    fun aSwitchedOnModuleMustCarryTheNativeDefaultsAndTheRequestedParams() {
        assertEquals(RejectReason.UNAPPROVED_CHANGE, rejected(SidecarValidator.validate(defaultOpened, withSharpen(blend = "01"), sharpenEdit)).reason)
        assertEquals(RejectReason.UNAPPROVED_CHANGE, rejected(SidecarValidator.validate(defaultOpened, withSharpen(modversion = 2), sharpenEdit)).reason)
        val other = SidecarEdit("sharpen", TestXmp.sharpenParams(2f, 1.5f, 0.5f), 0)
        assertEquals(RejectReason.UNAPPROVED_CHANGE, rejected(SidecarValidator.validate(defaultOpened, withSharpen(), other)).reason)
    }

    @Test
    fun onlyTheBaseInstanceOfAStandardOrderCanBeSwitchedOn() {
        val customOpened = TestXmp.build(items = baseItems, orderVersion = "0")
        assertEquals(RejectReason.INVALID_EDIT, rejected(SidecarValidator.validate(customOpened, withSharpen(order = "0"), sharpenEdit)).reason)
        val second = SidecarEdit("sharpen", sharpenParams, 1)
        assertEquals(RejectReason.INVALID_EDIT, rejected(SidecarValidator.validate(defaultOpened, withSharpen(), second)).reason)
        // exposure has no known defaults: it cannot be added
        assertEquals(RejectReason.INVALID_EDIT, rejected(SidecarValidator.validate(TestXmp.build(items = listOf(TestXmp.localContrastItem(0.5f))), withSharpen(), TestXmp.editOf(priority = 0))).reason)
    }

    @Test
    fun switchingAModuleOffOrOnIsAnEditOfItsEnabledState() {
        val params = TestXmp.floatBlob(20, 12, 0.5f)
        fun bilat(enabled: Boolean) = TestXmp.Item("bilat", 0, params, modversion = 3, enabled = enabled)
        val other = TestXmp.exposureItem(0.1f, priority = 1) // a later item of another instance
        val on = TestXmp.build(items = baseItems + bilat(true) + other)
        val off = TestXmp.build(items = baseItems + bilat(true) + other + bilat(false), currentHash = HASH_B)
        val bytes = TestXmp.hex(params)
        assertEquals(SidecarValidation.Accepted, SidecarValidator.validate(on, off, SidecarEdit("bilat", bytes, 0, enabled = false)))
        // the same staged file is not what an edit that keeps the module on would produce
        assertEquals(RejectReason.UNAPPROVED_CHANGE, rejected(SidecarValidator.validate(on, off, SidecarEdit("bilat", bytes, 0, enabled = true))).reason)
        // and back on from a history that has it off
        val offOpened = TestXmp.build(items = baseItems + bilat(false) + other)
        val backOn = TestXmp.build(items = baseItems + bilat(false) + other + bilat(true), currentHash = HASH_B)
        assertEquals(SidecarValidation.Accepted, SidecarValidator.validate(offOpened, backOn, SidecarEdit("bilat", bytes, 0, enabled = true)))
    }

    @Test
    fun equalParamsOnTheLastItemOfTheInstanceChangeThatItemInPlace() {
        val params = TestXmp.floatBlob(20, 12, 0.5f)
        val bytes = TestXmp.hex(params)
        val opened = TestXmp.build(items = baseItems + TestXmp.Item("bilat", 0, params, modversion = 3, enabled = true))
        val inPlace = TestXmp.build(items = baseItems + TestXmp.Item("bilat", 0, params, modversion = 3, enabled = false), currentHash = HASH_B)
        val appended = TestXmp.build(
            items = baseItems + TestXmp.Item("bilat", 0, params, modversion = 3, enabled = true) +
                TestXmp.Item("bilat", 0, params, modversion = 3, enabled = false),
            currentHash = HASH_B,
        )
        val off = SidecarEdit("bilat", bytes, 0, enabled = false)
        // this is what darktable writes: it folds the edit into the last item (no new item)
        assertEquals(SidecarValidation.Accepted, SidecarValidator.validate(opened, inPlace, off))
        assertEquals(RejectReason.UNAPPROVED_CHANGE, rejected(SidecarValidator.validate(opened, appended, off)).reason)
        // different params are a new item again
        val moved = SidecarEdit("bilat", TestXmp.hex(TestXmp.floatBlob(20, 12, 0.9f)), 0, enabled = true)
        val movedStaged = TestXmp.build(
            items = baseItems + TestXmp.Item("bilat", 0, params, modversion = 3, enabled = true) +
                TestXmp.Item("bilat", 0, TestXmp.floatBlob(20, 12, 0.9f), modversion = 3, enabled = true),
            currentHash = HASH_B,
        )
        assertEquals(SidecarValidation.Accepted, SidecarValidator.validate(opened, movedStaged, moved))
    }

    @Test
    fun aModuleThatIsNotInTheHistoryCannotBeSwitchedOff() {
        val off = SidecarEdit("sharpen", sharpenParams, 0, enabled = false)
        assertEquals(RejectReason.INVALID_EDIT, rejected(SidecarValidator.validate(defaultOpened, withSharpen(), off)).reason)
    }

    @Test
    fun aCustomOrderAcceptsAModuleItsListAlreadyHoldsAndNothingElse() {
        val list = "darktable:iop_order_list=\"exposure,0,sharpen,0\""
        val customOpened = TestXmp.build(items = baseItems, orderVersion = "0", extraDescriptionAttributes = list)
        val staged = TestXmp.build(
            items = baseItems + TestXmp.Item("sharpen", 0, sharpenParams.joinToString("") { "%02x".format(it) }, blend = ModuleLayouts.DEFAULT_BLEND_HEX, modversion = 1),
            currentHash = HASH_B, orderVersion = "0", extraDescriptionAttributes = list,
        )
        assertEquals(SidecarValidation.Accepted, SidecarValidator.validate(customOpened, staged, sharpenEdit))
        val noSlot = TestXmp.build(items = baseItems, orderVersion = "0", extraDescriptionAttributes = "darktable:iop_order_list=\"exposure,0\"")
        assertEquals(RejectReason.INVALID_EDIT, rejected(SidecarValidator.validate(noSlot, staged, sharpenEdit)).reason)
    }

    @Test
    fun severalEditsAreCheckedInOrderAndMustBeDistinct() {
        val exposure = TestXmp.editOf(TestXmp.floatBlob(28, 8, 0.5f), "exposure")
        val staged = TestXmp.build(
            items = baseItems + TestXmp.Item("exposure", 0, TestXmp.floatBlob(28, 8, 0.5f), modversion = 7) +
                TestXmp.Item("sharpen", 0, sharpenParams.joinToString("") { "%02x".format(it) }, blend = ModuleLayouts.DEFAULT_BLEND_HEX, modversion = 1),
            currentHash = HASH_B,
        )
        assertEquals(SidecarValidation.Accepted, SidecarValidator.validate(defaultOpened, staged, listOf(exposure, sharpenEdit)))
        // the engine appends in the given order, so a different order is a different history
        assertEquals(RejectReason.UNAPPROVED_CHANGE, rejected(SidecarValidator.validate(defaultOpened, staged, listOf(sharpenEdit, exposure))).reason)
        assertEquals(RejectReason.INVALID_EDIT, rejected(SidecarValidator.validate(defaultOpened, staged, listOf(exposure, exposure))).reason)
        assertEquals(RejectReason.UNAPPROVED_CHANGE, rejected(SidecarValidator.validate(defaultOpened, staged, listOf(exposure))).reason)
    }

    @Test
    fun aRewoundHistoryWithoutEditsAcceptsTheNativeHashUpdateOnly() {
        val items = listOf(TestXmp.exposureItem(0f), TestXmp.localContrastItem(0.5f))
        val original = TestXmp.build(items = items)
        // the app rewinds the opened baseline to step 1; the engine rewrites it with a fresh current-hash
        val rewound = SidecarModules.truncateHistory(original, 1)!!
        val staged = TestXmp.build(items = items.take(1), currentHash = HASH_B)
        assertEquals(SidecarValidation.Accepted, SidecarValidator.validate(rewound, staged, emptyList(), adoptStagedHash = true))
        // without the rewound-baseline flag, a hash-only change is still unapproved
        assertEquals(RejectReason.UNAPPROVED_CHANGE, rejected(SidecarValidator.validate(rewound, staged, emptyList())).reason)
        // and any other change on top of the rewind is still unapproved
        val tampered = TestXmp.build(items = items.take(1) + TestXmp.localContrastItem(0.9f), currentHash = HASH_B)
        val r = rejected(SidecarValidator.validate(rewound, tampered, emptyList(), adoptStagedHash = true))
        assertEquals(RejectReason.UNAPPROVED_CHANGE, r.reason)
    }

    @Test
    fun newInstanceOfAnExistingModuleIsAccepted() {
        val base = TestXmp.items()
        val staged = TestXmp.build(
            items = base + TestXmp.Item("exposure", 1, TestXmp.editedParams),
            currentHash = HASH_B,
            orderList = "exposure,0,bilat,0,exposure,1",
        )
        val edit = TestXmp.editOf(params = TestXmp.editedParams, priority = 1)
        assertEquals(SidecarValidation.Accepted, SidecarValidator.validate(TestXmp.build(items = base), staged, edit))
    }

    @Test
    fun newInstanceMissingFromTheStagedOrderListIsRejected() {
        val base = TestXmp.items()
        val staged = TestXmp.build(
            items = base + TestXmp.Item("exposure", 1, TestXmp.editedParams),
            currentHash = HASH_B,
            orderList = "exposure,0,bilat,0",
        )
        val r = rejected(SidecarValidator.validate(TestXmp.build(items = base), staged, TestXmp.editOf(priority = 1)))
        assertEquals(RejectReason.INVALID_EDIT, r.reason)
    }

    @Test
    fun newInstanceCannotBeSwitchedOff() {
        val base = TestXmp.items()
        val staged = TestXmp.build(
            items = base + TestXmp.Item("exposure", 1, TestXmp.editedParams, enabled = false),
            currentHash = HASH_B,
            orderList = "exposure,0,bilat,0,exposure,1",
        )
        val edit = SidecarEdit("exposure", TestXmp.hex(TestXmp.editedParams), 1, false)
        val r = rejected(SidecarValidator.validate(TestXmp.build(items = base), staged, edit))
        assertEquals(RejectReason.INVALID_EDIT, r.reason)
    }

    @Test
    fun aLabelEditIsAccepted() {
        // an edit whose params equal the instance's last item appends a copy carrying the new multi_name
        val staged = TestXmp.build(
            items = TestXmp.items() + TestXmp.Item("exposure", 0, TestXmp.exposureParams, name = "renamed base", handEdited = true),
            currentHash = HASH_B,
        )
        val edit = SidecarEdit("exposure", TestXmp.hex(TestXmp.exposureParams), 0, true, "renamed base")
        assertEquals(SidecarValidation.Accepted, SidecarValidator.validate(opened, staged, edit))
    }

    @Test
    fun aLabelEditWithADifferentStagedNameIsRejected() {
        val staged = TestXmp.build(
            items = TestXmp.items() + TestXmp.Item("exposure", 0, TestXmp.exposureParams, name = "other name", handEdited = true),
            currentHash = HASH_B,
        )
        val edit = SidecarEdit("exposure", TestXmp.hex(TestXmp.exposureParams), 0, true, "renamed base")
        val r = rejected(SidecarValidator.validate(opened, staged, edit))
        assertEquals(RejectReason.UNAPPROVED_CHANGE, r.reason)
    }

    @Test
    fun aNewInstanceCanCarryALabel() {
        val base = TestXmp.items()
        val staged = TestXmp.build(
            items = base + TestXmp.Item("exposure", 1, TestXmp.editedParams, name = "second instance", handEdited = true),
            currentHash = HASH_B,
            orderList = "exposure,0,bilat,0,exposure,1",
        )
        val edit = SidecarEdit("exposure", TestXmp.hex(TestXmp.editedParams), 1, true, "second instance")
        assertEquals(SidecarValidation.Accepted, SidecarValidator.validate(TestXmp.build(items = base), staged, edit))
    }
}
