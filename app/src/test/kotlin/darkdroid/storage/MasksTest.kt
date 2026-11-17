// SPDX-License-Identifier: GPL-3.0-or-later
package darkdroid.storage

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * The M0 mask model (Roadmap_mask.md): point codecs, `masks_history` parsing and per-instance mask
 * state. Synthetic sidecars via [TestXmp]; the real masked fixtures under `docs/` (git-ignored,
 * skipped when absent) pin the exact layouts against darktable 5.6.2.
 */
class MasksTest {
    private val docs = generateSequence(File("").absoluteFile) { it.parentFile }
        .map { File(it, "docs") }.firstOrNull { File(it, "IMG_7894.CR2.xmp").isFile }

    private fun fixture(name: String): ByteArray = File(docs, name).readBytes()

    // ---- point codecs -------------------------------------------------------

    @Test
    fun pointStructSizesMatchDarktable() {
        assertEquals(16, MaskType.pointStructSize(MaskType.CIRCLE))
        assertEquals(36, MaskType.pointStructSize(MaskType.PATH))
        assertEquals(16, MaskType.pointStructSize(MaskType.GROUP))
        assertEquals(28, MaskType.pointStructSize(MaskType.GRADIENT))
        assertEquals(28, MaskType.pointStructSize(MaskType.ELLIPSE))
        assertEquals(44, MaskType.pointStructSize(MaskType.BRUSH))
        assertEquals(0, MaskType.pointStructSize(MaskType.NONE))
    }

    @Test
    fun shapeBitsStripTheCloneFlags() {
        assertEquals(MaskType.BRUSH, MaskType.shapeOf(72)) // brush | CLONE, as in IMG_7894
        assertEquals(MaskType.GROUP, MaskType.shapeOf(12)) // group | CLONE
        assertEquals(MaskType.BRUSH, MaskType.shapeOf(64))
        assertTrue(MaskType.isClone(72))
        assertFalse(MaskType.isClone(64))
        assertTrue(MaskType.isNonClone(192)) // brush | NON_CLONE
    }

    @Test
    fun pointCodecsRoundTripByteExactly() {
        val points: List<MaskPoint> = listOf(
            CirclePoint(0.25f, 0.5f, 0.1f, 0.02f),
            EllipsePoint(0.5f, 0.5f, 0.2f, 0.1f, 0.3f, 0.05f, 1),
            PathPoint(0.1f, 0.2f, 0.15f, 0.25f, 0.2f, 0.15f, 0.03f, 0.03f, MaskPointState.USER),
            BrushPoint(0.6f, 0.7f, 0.62f, 0.72f, 0.58f, 0.68f, 0.04f, 0.04f, 1f, 0.6f, MaskPointState.NORMAL),
            GradientPoint(0.5f, 0.1f, 0f, 0.5f, 1f, 0f, 1),
            GroupPoint(1792269877, 1792269889, MaskStateBits.USE or MaskStateBits.SHOW, 1f),
        )
        val blob = MaskPoints.encode(points)
        assertEquals(16 + 28 + 36 + 44 + 28 + 16, blob.size)
        val decoded = points.map { MaskPoints.decode(it.shape, it.encode(), 1).single() }
        assertArrayEquals(blob, MaskPoints.encode(decoded))
        val circle = decoded[0] as CirclePoint
        assertEquals(0.25f, circle.centerX, 0f)
        assertEquals(0.1f, circle.radius, 0f)
        val group = decoded[5] as GroupPoint
        assertEquals(1792269877, group.formId)
        assertEquals(MaskStateBits.USE or MaskStateBits.SHOW, group.state)
        assertEquals(1f, group.opacity, 0f)
    }

    @Test(expected = XmpFormatException::class)
    fun pointBlobSizeMismatchIsRejected() {
        MaskPoints.decode(MaskType.CIRCLE, ByteArray(15), 1)
    }

    // ---- synthetic sidecars -------------------------------------------------

    private fun circleBlob(cx: Float, cy: Float, r: Float, border: Float): String {
        val b = ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN)
            .putFloat(cx).putFloat(cy).putFloat(r).putFloat(border).array()
        return b.joinToString("") { "%02x".format(it) }
    }

    private fun groupBlob(formId: Int, parentId: Int, state: Int, opacity: Float): String {
        val b = ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN)
            .putInt(formId).putInt(parentId).putInt(state).putFloat(opacity).array()
        return b.joinToString("") { "%02x".format(it) }
    }

    private fun blendBlob(maskMode: Int, maskId: Int): String {
        val b = ByteArray(BlendParams.SIZE)
        val buf = ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN)
        buf.putInt(0, maskMode).putInt(4, BlendColorspace.RGB_SCENE).putFloat(16, 100f).putInt(24, maskId)
        return b.joinToString("") { "%02x".format(it) }
    }

    private fun maskedXmp(historyEnd: Int = 2): ByteArray = TestXmp.build(
        items = listOf(
            TestXmp.exposureItem(0f),
            TestXmp.Item("exposure", 0, TestXmp.exposureParams, blend = blendBlob(MaskMode.ENABLED or MaskMode.MASK, 100), modversion = 7),
        ),
        historyEnd = historyEnd,
        maskEntries = listOf(
            TestXmp.MaskEntry(0, 50, MaskType.CIRCLE, "circle #1", points = circleBlob(0.5f, 0.5f, 0.1f, 0.02f), nb = 1),
            TestXmp.MaskEntry(1, 100, MaskType.GROUP or MaskType.CLONE, "group `exposure'", points = groupBlob(50, 100, 3, 1f), nb = 1),
            TestXmp.MaskEntry(1, 50, MaskType.CIRCLE, "circle #1", points = circleBlob(0.6f, 0.6f, 0.2f, 0.02f), nb = 1),
        ),
    )

    @Test
    fun entriesAreReadInFileOrder() {
        val forms = Masks.entries(XmpCanonical.parse(maskedXmp()))
        assertEquals(listOf(50, 100, 50), forms.map { it.formid })
        assertEquals(listOf(0, 1, 1), forms.map { it.num })
        assertEquals("circle #1", forms[0].name)
        assertEquals(MaskForm.VERSION, forms[0].version)
        assertEquals(2, forms[0].source.size)
    }

    @Test
    fun onlyTheLastSnapshotBelowHistoryEndIsEffective() {
        val doc = XmpCanonical.parse(maskedXmp(historyEnd = 2))
        val effective = Masks.effectiveForms(doc)
        // num 1 is the highest mask_num < history_end 2: the group and the rewritten circle
        assertEquals(listOf(100, 50), effective.map { it.formid })
        val circle = effective[1].points.single() as CirclePoint
        assertEquals(0.6f, circle.centerX, 0f)
        assertEquals(0.2f, circle.radius, 0f)
        // with history_end 1 the num-0 snapshot wins
        val older = Masks.effectiveForms(XmpCanonical.parse(maskedXmp(historyEnd = 1)))
        assertEquals(listOf(50), older.map { it.formid })
        assertEquals(0.5f, (older[0].points.single() as CirclePoint).centerX, 0f)
    }

    @Test
    fun maskStateResolvesTheGroupAndItsChildren() {
        val state = Masks.maskState(maskedXmp(), "exposure", 0)!!
        assertEquals(MaskMode.ENABLED or MaskMode.MASK, state.blend!!.maskMode)
        assertEquals(100, state.blend!!.maskId)
        assertEquals(100, state.group!!.formid)
        assertTrue(state.drawn)
        assertFalse(state.parametric)
        assertEquals(1, state.children.size)
        assertEquals(50, state.children[0].point.formId)
        assertEquals("circle #1", state.children[0].form!!.name)
        assertEquals(0.6f, (state.children[0].form!!.points.single() as CirclePoint).centerX, 0f)
    }

    @Test
    fun maskStateIsNullForAnAbsentInstanceAndBlendlessWithoutBlob() {
        val xmp = maskedXmp()
        assertNull(Masks.maskState(xmp, "bilat", 0))
        // an empty blendop_params attribute means no blend state at all
        val noBlend = TestXmp.build(items = listOf(TestXmp.Item("exposure", 0, TestXmp.exposureParams, blend = "", modversion = 7)))
        val state = Masks.maskState(noBlend, "exposure", 0)!!
        assertNull(state.blend)
        assertNull(state.group)
        assertTrue(state.children.isEmpty())
        assertFalse(state.drawn)
    }

    // ---- TLV wire format (shared with the M2 native adapter) ------------------

    @Test
    fun tlvRoundTripsFormsByteExactly() {
        val forms = listOf(
            CirclePoint(0.25f, 0.5f, 0.1f, 0.02f).let { MaskForm(7, 101, MaskType.CIRCLE, "circle #1", MaskForm.VERSION, floatArrayOf(0.1f, 0.2f), MaskPoints.encode(listOf(it)), 1) },
            MaskForm(3, 102, MaskType.GROUP or MaskType.CLONE, "group `exposure'", MaskForm.VERSION, floatArrayOf(0f, 0f),
                MaskPoints.encode(listOf(GroupPoint(101, 102, 3, 1f), GroupPoint(103, 102, 3 or MaskStateBits.UNION, 0.5f))), 2),
            MaskForm(9, 103, MaskType.BRUSH, "brush #1", MaskForm.VERSION, floatArrayOf(0f, 0f),
                MaskPoints.encode(listOf(BrushPoint(0.1f, 0.2f, 0.15f, 0.25f, 0.2f, 0.15f, 0.03f, 0.03f, 1f, 0.6f, 1))), 1),
        )
        val tlv = Masks.encodeForms(forms)
        val decoded = Masks.decodeForms(tlv)
        assertEquals(3, decoded.size)
        for ((orig, dec) in forms.zip(decoded)) {
            assertEquals(-1, dec.num) // the num is assigned by the engine, not part of the TLV
            assertEquals(orig.formid, dec.formid)
            assertEquals(orig.type, dec.type)
            assertEquals(orig.name, dec.name)
            assertEquals(orig.version, dec.version)
            assertArrayEquals(orig.source, dec.source, 0f)
            assertArrayEquals(orig.pointsBlob, dec.pointsBlob)
            assertEquals(orig.nb, dec.nb)
            assertArrayEquals(orig.pointsBlob, MaskPoints.encode(dec.points))
        }
        assertEquals(tlv.size, Masks.encodeForms(decoded).size)
        assertArrayEquals(tlv, Masks.encodeForms(decoded))
    }

    @Test
    fun tlvDecodesTheFixtureForms() {
        assumeTrue("docs/ fixtures not present", docs != null)
        for (name in listOf("IMG_7894.CR2.xmp", "IMG_8136.CR2.xmp", "sample1.cr2.xmp")) {
            // the edit TLV carries the resulting form set (unique ids), i.e. the effective snapshot
            val forms = Masks.effectiveForms(XmpCanonical.parse(fixture(name)))
            val decoded = Masks.decodeForms(Masks.encodeForms(forms))
            assertEquals(forms.size, decoded.size)
            for ((orig, dec) in forms.zip(decoded)) {
                assertEquals(orig.formid, dec.formid)
                assertArrayEquals(orig.pointsBlob, dec.pointsBlob)
            }
        }
    }

    @Test
    fun tlvRejectsTruncationTrailingBytesBadVersionAndDuplicateIds() {
        val forms = listOf(
            MaskForm(0, 101, MaskType.CIRCLE, "a", MaskForm.VERSION, floatArrayOf(0f, 0f),
                MaskPoints.encode(listOf(CirclePoint(0.5f, 0.5f, 0.1f, 0.02f))), 1),
            MaskForm(0, 102, MaskType.CIRCLE, "b", MaskForm.VERSION, floatArrayOf(0f, 0f),
                MaskPoints.encode(listOf(CirclePoint(0.6f, 0.6f, 0.1f, 0.02f))), 1),
        )
        val tlv = Masks.encodeForms(forms)
        try { Masks.decodeForms(tlv.copyOf(tlv.size - 1)); fail("truncated TLV must be rejected") } catch (e: XmpFormatException) { }
        try { Masks.decodeForms(tlv + 0x00); fail("trailing bytes must be rejected") } catch (e: XmpFormatException) { }
        val badVersion = tlv.copyOf(); ByteBuffer.wrap(badVersion).order(ByteOrder.LITTLE_ENDIAN).putInt(0, 2)
        try { Masks.decodeForms(badVersion); fail("bad version must be rejected") } catch (e: XmpFormatException) { }
        try { Masks.decodeForms(Masks.encodeForms(listOf(forms[0], forms[0]))); fail("duplicate ids must be rejected") } catch (e: XmpFormatException) { }
        val zeroId = forms[0].let { MaskForm(0, 0, it.type, it.name, it.version, it.source, it.pointsBlob, it.nb) }
        try { Masks.decodeForms(Masks.encodeForms(listOf(zeroId))); fail("form id 0 must be rejected") } catch (e: XmpFormatException) { }
    }

    // ---- real fixtures (skipped without the git-ignored docs/ sidecars) -------

    @Test
    fun fixturePointBlobsMatchTheDarktableLayoutsExactly() {
        assumeTrue("docs/ fixtures not present", docs != null)
        for (name in listOf("IMG_7894.CR2.xmp", "IMG_8136.CR2.xmp")) {
            val doc = XmpCanonical.parse(fixture(name))
            for (form in Masks.entries(doc)) {
                val size = MaskType.pointStructSize(form.shape)
                if (size == 0) continue
                assertEquals("$name form ${form.formid}", form.nb * size, form.pointsBlob.size)
                // typed decode must re-encode to the identical bytes
                assertArrayEquals("$name form ${form.formid}", form.pointsBlob, MaskPoints.encode(form.points))
                assertEquals("$name form ${form.formid}", MaskForm.VERSION, form.version)
            }
        }
    }

    @Test
    fun img7894MaskHistoryAndStates() {
        assumeTrue("docs/ fixtures not present", docs != null)
        val xmp = fixture("IMG_7894.CR2.xmp")
        val doc = XmpCanonical.parse(xmp)
        // 21 rows over the history nums 11, 15, 17, 19; history_end 22, so the num-19 snapshot (8 forms) is current
        assertEquals(21, Masks.entries(doc).size)
        val effective = Masks.effectiveForms(doc)
        assertEquals(8, effective.size)
        assertTrue(effective.all { it.num == 19 })

        // retouch (num 11) points at group 1792269889 with the three brushes
        val retouch = Masks.maskState(doc, "retouch", 0)!!
        assertEquals(1792269889, retouch.group!!.formid)
        assertEquals("group `retouch'", retouch.group!!.name)
        assertEquals(listOf(1792269877, 1792269911, 1792591727), retouch.children.map { it.point.formId })
        assertTrue(retouch.children.all { it.form != null && it.form!!.shape == MaskType.BRUSH })
        assertEquals(24, retouch.children[0].form!!.points.size) // brush #1: 24 points x 44 bytes
        val brush = retouch.children[0].form!!.points[0] as BrushPoint
        assertEquals(0.9368f, brush.cornerX, 1e-4f)
        assertEquals(0.61425f, brush.hardness, 1e-4f)
        assertEquals(MaskStateBits.USE or MaskStateBits.SHOW, retouch.children[0].point.state)

        // exposure instance 1 (num 18): drawn + parametric, group `exposure • darken hair' with brush #4
        val exposure1 = Masks.maskState(doc, "exposure", 1)!!
        assertEquals(MaskMode.ENABLED or MaskMode.MASK or MaskMode.CONDITIONAL, exposure1.blend!!.maskMode)
        assertEquals(1, exposure1.blend!!.blendif)
        assertEquals(1792591814, exposure1.blend!!.maskId)
        assertTrue(exposure1.drawn)
        assertTrue(exposure1.parametric)
        assertEquals(1, exposure1.children.size)
        assertEquals(1792591798, exposure1.children[0].form!!.formid)

        // exposure instance 2 (num 19): drawn only
        val exposure2 = Masks.maskState(doc, "exposure", 2)!!
        assertEquals(MaskMode.ENABLED or MaskMode.MASK, exposure2.blend!!.maskMode)
        assertEquals(1792592367, exposure2.group!!.formid)
        assertFalse(exposure2.parametric)

        // the base exposure instance has no mask
        val exposure0 = Masks.maskState(doc, "exposure", 0)!!
        assertEquals(0, exposure0.blend!!.maskMode)
        assertNull(exposure0.group)
        assertFalse(exposure0.drawn)
    }

    @Test
    fun img8136MultiShapeSnapshotAndExposureInstances() {
        assumeTrue("docs/ fixtures not present", docs != null)
        val doc = XmpCanonical.parse(fixture("IMG_8136.CR2.xmp"))
        // history_end 31; the num-28 snapshot (15 forms: brushes, ellipses, circles, a gradient, groups) is current
        val effective = Masks.effectiveForms(doc)
        assertEquals(15, effective.size)
        assertTrue(effective.all { it.num == 28 })
        assertEquals(
            setOf(MaskType.BRUSH, MaskType.GROUP, MaskType.ELLIPSE, MaskType.CIRCLE, MaskType.GRADIENT),
            effective.map { it.shape }.toSet(),
        )

        // retouch (num 14/18) points at group 1792588127 with five children
        val retouch = Masks.maskState(doc, "retouch", 0)!!
        assertEquals(1792588127, retouch.group!!.formid)
        assertEquals(5, retouch.children.size)

        // exposure instance 1 -> group `exposure • Heads' (1792589427): ellipse #1 + one more form
        val exposure1 = Masks.maskState(doc, "exposure", 1)!!
        assertEquals(MaskMode.ENABLED or MaskMode.MASK, exposure1.blend!!.maskMode)
        assertEquals(1792589427, exposure1.group!!.formid)
        assertEquals(2, exposure1.children.size)
        val ellipse = exposure1.children[0].form!!.points.single() as EllipsePoint
        assertEquals(1792589423, exposure1.children[0].form!!.formid)
        assertEquals(0.72744f, ellipse.centerX, 1e-4f)
        assertEquals(0.4611f, ellipse.centerY, 1e-4f)
        assertEquals(0.034941f, ellipse.radiusX, 1e-4f)
        assertEquals(0.028477f, ellipse.radiusY, 1e-4f)
        assertEquals(219.98f, ellipse.rotation, 1e-2f) // degrees, as darktable stores them
        assertEquals(7.0364f, ellipse.border, 1e-3f)
        assertEquals(1, ellipse.flags) // DT_MASKS_ELLIPSE_PROPORTIONAL: the feather scales the radii

        // exposure instance 3 -> group `exposure • 3' (1792589820) with gradient #1
        val exposure3 = Masks.maskState(doc, "exposure", 3)!!
        assertEquals(1792589820, exposure3.group!!.formid)
        val gradient = exposure3.children[0].form!!.points.single() as GradientPoint
        assertEquals(1792589817, exposure3.children[0].form!!.formid)
        assertEquals(0.42784f, gradient.anchorX, 1e-4f)
        assertEquals(270f, gradient.rotation, 1e-3f)
    }

    @Test
    fun sample1ParametricOnlyAndDrawnParametricInstances() {
        assumeTrue("docs/ fixtures not present", docs != null)
        val doc = XmpCanonical.parse(fixture("sample1.cr2.xmp"))
        // history_end 32; the num-22 snapshot holds circle, tone equalizer group, path, exposure group
        val effective = Masks.effectiveForms(doc)
        assertEquals(4, effective.size)
        assertTrue(effective.all { it.num == 22 })

        // tone equalizer (num 19): drawn + parametric, group with the circle child
        val toneEqual = Masks.maskState(doc, "toneequal", 0)!!
        assertEquals(MaskMode.ENABLED or MaskMode.MASK or MaskMode.CONDITIONAL, toneEqual.blend!!.maskMode)
        assertEquals(1794407226, toneEqual.group!!.formid)
        val circle = toneEqual.children.single().form!!.points.single() as CirclePoint
        assertEquals(1794407222, toneEqual.children.single().form!!.formid)
        assertEquals(0.42092f, circle.centerX, 1e-4f)
        assertEquals(0.44576f, circle.centerY, 1e-4f)
        assertEquals(0.076589f, circle.radius, 1e-4f)
        assertEquals(0.05f, circle.border, 1e-4f)

        // exposure instance 1 (num 21): parametric only — MASK bit set but mask_id 0, blendif 0x400
        val exposure1 = Masks.maskState(doc, "exposure", 1)!!
        assertEquals(0, exposure1.blend!!.maskId)
        assertEquals(0x400, exposure1.blend!!.blendif)
        assertNull(exposure1.group)
        assertFalse(exposure1.drawn)
        assertTrue(exposure1.parametric)

        // exposure instance 2 (num 22): drawn + parametric with the path child
        val exposure2 = Masks.maskState(doc, "exposure", 2)!!
        assertEquals(1794408454, exposure2.group!!.formid)
        assertEquals(0x600, exposure2.blend!!.blendif)
        assertEquals(MaskType.PATH, exposure2.children.single().form!!.shape)
        assertEquals(14, exposure2.children.single().form!!.points.size) // path #1: 14 corners x 36 bytes
        assertTrue(exposure2.drawn)
        assertTrue(exposure2.parametric)
    }
}
