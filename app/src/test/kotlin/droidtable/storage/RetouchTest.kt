// SPDX-License-Identifier: GPL-3.0-or-later
package droidtable.storage

import droidtable.engine.EngineProtocol
import droidtable.settings.BrushPressure
import droidtable.settings.BrushSmoothing
import droidtable.ui.RetouchEditor
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class RetouchTest {

    private fun blob(builder: ByteBuffer.() -> Unit = {}): ByteArray =
        ByteBuffer.allocate(ModuleLayouts.RETOUCH_SIZE).order(ByteOrder.LITTLE_ENDIAN).apply(builder).array()

    private fun intAt(params: ByteArray, offset: Int) =
        ByteBuffer.wrap(params).order(ByteOrder.LITTLE_ENDIAN).getInt(offset)

    private fun floatAt(params: ByteArray, offset: Int) =
        ByteBuffer.wrap(params).order(ByteOrder.LITTLE_ENDIAN).getFloat(offset)

    @Test
    fun layoutMatchesTheV3Struct() {
        // darktable 5.6.2 retouch.c dt_iop_retouch_params_t (v3, 13260 bytes, op "retouch"): rt_forms[300] x 44
        // bytes at offset 0 (coded by RetouchForms, not fields), then the scalars. Display order as in the
        // desktop's gui_init: algorithm, wavelet bar, then blur/fill sections.
        val fields = ModuleLayouts.RETOUCH
        assertEquals(
            listOf(13200, 13204, 13208, 13212, 13228, 13232, 13236, 13240, 13244, 13248, 13252),
            fields.map { it.offset },
        )
        assertEquals(ModuleLayouts.RETOUCH_SIZE, fields.first().size)
        assertEquals(13260, ModuleLayouts.RETOUCH_SIZE)
        assertEquals(3, fields.first().modversion)
        assertEquals("retouch", fields.first().operation)
        // the module-level algorithm is the default for newly drawn forms; 0 (unused) is not selectable
        assertEquals(listOf("unused", "clone", "heal", "blur", "fill"), ModuleLayouts.RT_ALGORITHM.choices)
        assertTrue(ModuleLayouts.RT_ALGORITHM.unselectable.contains(ModuleLayouts.RT_ALGORITHM_NONE))
        assertEquals(ModuleLayouts.RT_ALGORITHM_HEAL.toFloat(), ModuleLayouts.RT_ALGORITHM.neutral, 0f)
        // the wavelet bar: integer sliders, 0..15 scales, current/merge up to num_scales+1 (residual)
        listOf(ModuleLayouts.RT_NUM_SCALES, ModuleLayouts.RT_CURR_SCALE, ModuleLayouts.RT_MERGE_FROM).forEach {
            assertTrue(it.integer)
        }
        assertEquals(ModuleLayouts.RETOUCH_MAX_SCALES.toFloat(), ModuleLayouts.RT_NUM_SCALES.max, 0f)
        assertEquals((ModuleLayouts.RETOUCH_MAX_SCALES + 1).toFloat(), ModuleLayouts.RT_CURR_SCALE.max, 0f)
        // blur and fill controls only show in their algorithm mode, like bilat's
        assertEquals(ModuleLayouts.RT_ALGORITHM_BLUR, ModuleLayouts.RT_BLUR_TYPE.mode)
        assertEquals(ModuleLayouts.RT_ALGORITHM_BLUR, ModuleLayouts.RT_BLUR_RADIUS.mode)
        assertEquals(ModuleLayouts.RT_ALGORITHM_FILL, ModuleLayouts.RT_FILL_MODE.mode)
        assertEquals(ModuleLayouts.RT_ALGORITHM_FILL, ModuleLayouts.RT_FILL_BRIGHTNESS.mode)
        ModuleLayouts.RT_FILL_COLOR.forEach { assertEquals(ModuleLayouts.RT_ALGORITHM_FILL, it.mode) }
        assertEquals(0.1f, ModuleLayouts.RT_BLUR_RADIUS.min, 0f)
        assertEquals(200f, ModuleLayouts.RT_BLUR_RADIUS.max, 0f)
        assertEquals(10f, ModuleLayouts.RT_BLUR_RADIUS.neutral, 0f)
        // scalar fields read and write inside the 13260-byte blob
        var params = ModuleLayouts.defaultParams("retouch")!!
        assertEquals(13260, params.size)
        params = ModuleLayouts.write(ModuleLayouts.RT_NUM_SCALES, params, 5f)
        assertEquals(5f, ModuleLayouts.read(ModuleLayouts.RT_NUM_SCALES, params), 0f)
        assertEquals(5, intAt(params, 13204))
    }

    @Test
    fun defaultParamsMatchTheDesktopDefaults() {
        // no forms (rt_forms zeroed), algorithm heal (darktableconfig default_algo 2), no wavelet scales,
        // gaussian blur radius 10, fill erase black, max_heal_iter 2000
        val params = ModuleLayouts.defaultParams("retouch")!!
        assertEquals(13260, params.size)
        assertTrue(RetouchForms.all(params).isEmpty())
        assertEquals(ModuleLayouts.RT_ALGORITHM_HEAL, intAt(params, 13200))
        assertEquals(0, intAt(params, 13204))
        // retouch.c init(): the preview levels RETOUCH_PREVIEW_LVL_MIN, 0, RETOUCH_PREVIEW_LVL_MAX
        assertEquals(listOf(-3f, 0f, 3f), (0..2).map { floatAt(params, 13216 + 4 * it) })
        assertEquals(0, intAt(params, 13228))
        assertEquals(10f, floatAt(params, 13232), 0f)
        assertEquals(0, intAt(params, 13236))
        assertEquals(0f, floatAt(params, 13252), 0f)
        assertEquals(2000, intAt(params, 13256))
    }

    @Test
    fun formsRoundTripThroughTheArray() {
        var params = ModuleLayouts.defaultParams("retouch")!!
        val form = RetouchForm(
            42, 3, ModuleLayouts.RT_ALGORITHM_CLONE, 1, 25.5f, 1, floatArrayOf(0.1f, 0.2f, 0.3f), -0.4f, 2,
        )
        params = RetouchForms.put(params, form)
        val read = RetouchForms.get(params, 42)
        assertNotNull(read)
        assertEquals(42, read!!.formId)
        assertEquals(3, read.scale)
        assertEquals(ModuleLayouts.RT_ALGORITHM_CLONE, read.algorithm)
        assertEquals(1, read.blurType)
        assertEquals(25.5f, read.blurRadius, 0f)
        assertEquals(1, read.fillMode)
        assertArrayEquals(floatArrayOf(0.1f, 0.2f, 0.3f), read.fillColor, 0f)
        assertEquals(-0.4f, read.fillBrightness, 0f)
        assertEquals(2, read.distortMode)
        // a second form lands in the next free slot; all() lists both in array order
        params = RetouchForms.put(params, form.with(formId = 7, algorithm = ModuleLayouts.RT_ALGORITHM_HEAL))
        assertEquals(listOf(42, 7), RetouchForms.all(params).map { it.formId })
        // put again overwrites the same slot instead of taking a new one
        params = RetouchForms.put(params, RetouchForms.get(params, 7)!!.with(scale = 9))
        assertEquals(listOf(42, 7), RetouchForms.all(params).map { it.formId })
        assertEquals(9, RetouchForms.get(params, 7)!!.scale)
        // remove frees the slot (formid 0)
        params = RetouchForms.remove(params, 42)
        assertNull(RetouchForms.get(params, 42))
        assertEquals(listOf(7), RetouchForms.all(params).map { it.formId })
        // the wrong blob size is rejected fail-closed
        try {
            RetouchForms.get(ByteArray(100), 1)
            fail("expected IllegalArgumentException")
        } catch (e: IllegalArgumentException) {
            assertTrue(e.message!!.contains("parameter size"))
        }
    }

    @Test
    fun syncAssignsDefaultsToNewFormsAndFreesRemovedOnes() {
        var params = blob {
            putInt(13200, ModuleLayouts.RT_ALGORITHM_BLUR)
            putInt(13208, 4)
            putInt(13228, 1)
            putFloat(13232, 30f)
        }
        params = RetouchForms.put(params, RetouchForm(5, 1, ModuleLayouts.RT_ALGORITHM_HEAL, 0, 10f, 0, floatArrayOf(), 0f, 2))
        // group children 5 (existing entry keeps its settings) and 9 (new: gets the module's current ones)
        params = RetouchForms.sync(params, listOf(5, 9)) { id ->
            RetouchForm(id, 4, ModuleLayouts.RT_ALGORITHM_BLUR, 1, 30f, 0, floatArrayOf(), 0f, 2)
        }
        val five = RetouchForms.get(params, 5)!!
        assertEquals(1, five.scale)
        assertEquals(ModuleLayouts.RT_ALGORITHM_HEAL, five.algorithm)
        val nine = RetouchForms.get(params, 9)!!
        assertEquals(4, nine.scale)
        assertEquals(ModuleLayouts.RT_ALGORITHM_BLUR, nine.algorithm)
        assertEquals(1, nine.blurType)
        assertEquals(30f, nine.blurRadius, 0f)
        assertEquals(2, nine.distortMode)
        // dropping 5 frees its entry again
        params = RetouchForms.sync(params, listOf(9)) { RetouchForm(it, 0, 2, 0, 10f, 0, floatArrayOf(), 0f, 2) }
        assertNull(RetouchForms.get(params, 5))
        assertEquals(listOf(9), RetouchForms.all(params).map { it.formId })
    }

    @Test
    fun retouchIsEditableBlendableAndAddable() {
        assertTrue(EngineProtocol.EDITABLE_OPERATIONS.contains("retouch"))
        assertTrue(ModuleLayouts.RGB_BLEND_OPERATIONS.contains("retouch"))
        assertTrue(Masks.BLENDING_OPERATIONS.contains("retouch"))
        assertFalse(ModuleLayouts.DEPRECATED_OPERATIONS.contains("retouch"))
        assertTrue(ModuleLayouts.canAddAbsent("retouch"))
        // RGB module: default blend colorspace is scene (4) or display (3) RGB by workflow
        fun colorspace(sceneReferred: Boolean) = intAt(
            XmpCanonical.decodeBlob(ModuleLayouts.defaultBlendHex("retouch", sceneReferred = sceneReferred)), 4,
        )
        assertEquals(4, colorspace(sceneReferred = true))
        assertEquals(3, colorspace(sceneReferred = false))
    }

    @Test
    fun sessionAcceptsTheWholeParamsBlobAsOneEdit() {
        val session = EditSession(openedOf(TestXmp.build()))
        var params = ModuleLayouts.defaultParams("retouch")!!
        params = RetouchForms.put(params, RetouchForm(11, 2, ModuleLayouts.RT_ALGORITHM_HEAL, 0, 10f, 0, floatArrayOf(), 0f, 2))
        assertEquals(EditOutcome.APPLIED, session.setParams("retouch", 0, params))
        assertArrayEquals(params, session.paramsOf("retouch", 0))
        assertEquals(listOf("retouch"), session.edits.map { it.operation })
        // a second setParams on the same instance coalesces into the same edit
        val changed = ModuleLayouts.write(ModuleLayouts.RT_NUM_SCALES, params, 6f)
        assertEquals(EditOutcome.APPLIED, session.setParams("retouch", 0, changed))
        assertEquals(listOf("retouch"), session.edits.map { it.operation })
        assertArrayEquals(changed, session.paramsOf("retouch", 0))
        // a wrong-sized blob is rejected before anything is pending
        try {
            session.setParams("retouch", 0, ByteArray(100))
            fail("expected IllegalArgumentException")
        } catch (e: IllegalArgumentException) {
            assertTrue(e.message!!.contains("parameter size"))
        }
        assertArrayEquals(changed, session.paramsOf("retouch", 0))
    }

    @Test
    fun editorSyncsTheParamsArrayWithTheDrawnForms() {
        val blend = XmpCanonical.decodeBlob(ModuleLayouts.defaultBlendHex("retouch"))
        val editor = RetouchEditor("retouch", 0, blend, emptyList(), ModuleLayouts.defaultParams("retouch")!!)
        assertEquals(ModuleLayouts.RT_ALGORITHM_HEAL, editor.algorithm())
        assertEquals(0, editor.currScale())
        assertEquals(0, editor.numScales())
        // a freshly drawn form gets no rt_forms entry until params() syncs the group
        val id = editor.mask.addShapeFromDrag(MaskType.CIRCLE, 0.2f, 0.2f, 0.5f, 0.5f)
        assertNull(editor.retouchFormOf(id))
        val params = editor.params()
        val form = RetouchForms.get(params, id)
        assertNotNull(form)
        assertEquals(id, form!!.formId)
        assertEquals(ModuleLayouts.RT_ALGORITHM_HEAL, form.algorithm) // the module's current algorithm
        assertEquals(0, form.scale) // the module's current scale
        assertEquals(2, form.distortMode)
        assertEquals(10f, form.blurRadius, 0f)
        // per-form overrides stick through the next sync
        editor.setFormAlgorithm(id, ModuleLayouts.RT_ALGORITHM_CLONE)
        editor.setFormScale(id, 3)
        editor.setFormBlur(id, 1, 42f)
        editor.setFormFill(id, 1, floatArrayOf(0.5f, 0.6f, 0.7f), 0.25f)
        val synced = RetouchForms.get(editor.params(), id)!!
        assertEquals(ModuleLayouts.RT_ALGORITHM_CLONE, synced.algorithm)
        assertEquals(3, synced.scale)
        assertEquals(1, synced.blurType)
        assertEquals(42f, synced.blurRadius, 0f)
        assertEquals(1, synced.fillMode)
        assertArrayEquals(floatArrayOf(0.5f, 0.6f, 0.7f), synced.fillColor, 0f)
        assertEquals(0.25f, synced.fillBrightness, 0f)
        // the clone/heal source point round-trips through the form list
        assertNull(editor.sourceOf(id))
        editor.setSource(id, 0.7f, 0.8f)
        assertArrayEquals(floatArrayOf(0.7f, 0.8f), editor.sourceOf(id), 0f)
        // deleting the shape frees its rt_forms entry on the next params()
        editor.mask.deleteForm(id)
        assertTrue(RetouchForms.all(editor.params()).isEmpty())
    }

    @Test
    fun cloneHealFormsGetAnAutomaticSourceAtDesktopOffsets() {
        val blend = XmpCanonical.decodeBlob(ModuleLayouts.defaultBlendHex("retouch"))
        val editor = RetouchEditor("retouch", 0, blend, emptyList(), ModuleLayouts.defaultParams("retouch")!!)
        assertEquals(ModuleLayouts.RT_ALGORITHM_HEAL, editor.algorithm()) // the module default: heal

        // per-shape offsets are darktable's initial_source_pos defaults in normalized units (brush.c, path.c,
        // circle.c, ellipse.c + darktableconfig.xml.in): path (0.02, 0.02), circle (0.02, -0.02),
        // ellipse (0.02, -0.01414), brush/gradient fallback (0.01, 0.01)
        assertEquals(0.02f, editor.defaultSourceOffset(MaskType.PATH).first, 0f)
        assertEquals(0.02f, editor.defaultSourceOffset(MaskType.PATH).second, 0f)
        assertEquals(0.02f, editor.defaultSourceOffset(MaskType.CIRCLE).first, 0f)
        assertEquals(-0.02f, editor.defaultSourceOffset(MaskType.CIRCLE).second, 0f)
        assertEquals(0.02f, editor.defaultSourceOffset(MaskType.ELLIPSE).first, 0f)
        assertEquals(-0.01414f, editor.defaultSourceOffset(MaskType.ELLIPSE).second, 0f)
        assertEquals(0.01f, editor.defaultSourceOffset(MaskType.BRUSH).first, 0f)
        assertEquals(0.01f, editor.defaultSourceOffset(MaskType.BRUSH).second, 0f)
        assertEquals(0.01f, editor.defaultSourceOffset(MaskType.GRADIENT).first, 0f)

        // a drawn circle (module algorithm heal) needs a source and gets anchor + (0.02, -0.02)
        val circle = editor.mask.addShapeFromDrag(MaskType.CIRCLE, 0.2f, 0.2f, 0.5f, 0.5f)
        val anchor = editor.anchorOf(circle)!!
        assertEquals(0.2f, anchor.first, 1e-6f)
        assertEquals(0.2f, anchor.second, 1e-6f)
        assertTrue(editor.needsSource(circle))
        val def = editor.defaultSource(circle)!!
        assertEquals(0.22f, def.first, 1e-6f)
        assertEquals(0.18f, def.second, 1e-6f)
        assertTrue(editor.ensureSource(circle))
        assertArrayEquals(floatArrayOf(0.22f, 0.18f), editor.sourceOf(circle), 1e-6f)
        assertFalse(editor.ensureSource(circle)) // already placed: no-op

        // a drawn path gets anchor + (0.02, 0.02); the per-form algorithm falls back to the module's while
        // the form has no rt_forms entry yet
        val path = editor.mask.addShapeFromDrag(MaskType.PATH, 0.6f, 0.6f, 0.8f, 0.8f)
        assertEquals(ModuleLayouts.RT_ALGORITHM_HEAL, editor.formAlgorithm(path))
        assertTrue(editor.ensureSource(path))
        assertArrayEquals(floatArrayOf(0.62f, 0.62f), editor.sourceOf(path), 1e-6f)

        // blur/fill forms never get a source
        val blur = editor.mask.addShapeFromDrag(MaskType.CIRCLE, 0.1f, 0.1f, 0.15f, 0.15f)
        editor.setFormAlgorithm(blur, ModuleLayouts.RT_ALGORITHM_BLUR)
        assertFalse(editor.needsSource(blur))
        assertFalse(editor.ensureSource(blur))
        assertNull(editor.sourceOf(blur))

        // switching a source-less form to clone places the default; switching away keeps the source
        editor.setFormAlgorithm(blur, ModuleLayouts.RT_ALGORITHM_CLONE)
        assertTrue(editor.needsSource(blur))
        assertTrue(editor.ensureSource(blur))
        assertArrayEquals(floatArrayOf(0.12f, 0.08f), editor.sourceOf(blur), 1e-6f)
        editor.setFormAlgorithm(blur, ModuleLayouts.RT_ALGORITHM_FILL)
        assertFalse(editor.needsSource(blur))
        assertArrayEquals(floatArrayOf(0.12f, 0.08f), editor.sourceOf(blur), 1e-6f)

        // an explicit (0, 0) source counts as unset again and is re-placed
        editor.setSource(circle, 0f, 0f)
        assertTrue(editor.needsSource(circle))
        assertTrue(editor.ensureSource(circle))
        assertArrayEquals(floatArrayOf(0.22f, 0.18f), editor.sourceOf(circle), 1e-6f)

        // duplicating a form keeps its source, like desktop's mask duplicate
        val dup = editor.mask.duplicateForm(circle)
        assertArrayEquals(floatArrayOf(0.22f, 0.18f), editor.sourceOf(dup), 1e-6f)
    }

    @Test
    fun theSourceCopyIsTheShapeShiftedOntoItsSource() {
        val blend = XmpCanonical.decodeBlob(ModuleLayouts.defaultBlendHex("retouch"))
        val editor = RetouchEditor("retouch", 0, blend, emptyList(), ModuleLayouts.defaultParams("retouch")!!)
        val circle = editor.mask.addShapeFromDrag(MaskType.CIRCLE, 0.2f, 0.2f, 0.5f, 0.5f)
        assertNull(editor.sourceForm(circle)) // no source yet
        editor.setSource(circle, 0.6f, 0.3f)
        val c = editor.sourceForm(circle)!!.points.single() as CirclePoint
        val orig = editor.mask.forms().single { it.formid == circle }.points.single() as CirclePoint
        assertEquals(0.6f, c.centerX, 1e-6f)
        assertEquals(0.3f, c.centerY, 1e-6f)
        assertEquals(orig.radius, c.radius, 0f)
        assertEquals(orig.border, c.border, 0f)

        // a brush: every node and control moves by source - first corner
        editor.mask.beginStroke(0.1f, 0.1f, 1f)
        editor.mask.addStrokeSample(0.3f, 0.2f, 1f)
        val brush = editor.mask.finishStroke(BrushPressure.OFF, BrushSmoothing.MEDIUM)
        val nodes = editor.mask.forms().single { it.formid == brush }.points.filterIsInstance<BrushPoint>()
        editor.setSource(brush, nodes[0].cornerX + 0.1f, nodes[0].cornerY - 0.05f)
        val moved = editor.sourceForm(brush)!!.points.filterIsInstance<BrushPoint>()
        assertEquals(nodes.size, moved.size)
        nodes.zip(moved).forEach { (a, b) ->
            assertEquals(a.cornerX + 0.1f, b.cornerX, 1e-6f); assertEquals(a.cornerY - 0.05f, b.cornerY, 1e-6f)
            assertEquals(a.ctrl2X + 0.1f, b.ctrl2X, 1e-6f); assertEquals(a.borderX, b.borderX, 0f)
        }

        // blur/fill forms copy nothing
        editor.setFormAlgorithm(circle, ModuleLayouts.RT_ALGORITHM_BLUR)
        assertNull(editor.sourceForm(circle))
    }

    @Test
    fun retouchPreviewEditCarriesParamsBlendAndFormsWithoutApplyingThem() {
        // the retouch editor's preview toggle renders through session.retouchPreviewEdit: the wire edit must
        // carry the in-progress params (rt_forms synced), blend and forms — source point included — switched
        // on, without touching the pending edits
        val session = EditSession(openedOf(TestXmp.build()))
        val blend = XmpCanonical.decodeBlob(ModuleLayouts.defaultBlendHex("retouch"))
        val editor = RetouchEditor("retouch", 0, blend, emptyList(), ModuleLayouts.defaultParams("retouch")!!)
        val id = editor.mask.addShapeFromDrag(MaskType.CIRCLE, 0.2f, 0.2f, 0.5f, 0.5f)
        editor.ensureSource(id)
        // a switched-off absent instance is turned on first, like openRetouchEditor does
        assertEquals(EditOutcome.APPLIED, session.setEnabled("retouch", true, 0))
        val before = session.edits.map { it.operation to it.priority }
        val params = editor.params()
        val preview = session.retouchPreviewEdit("retouch", 0, params, editor.blendBytes(), editor.forms())
        assertNotNull(preview)
        assertEquals("retouch", preview!!.operation)
        assertEquals(0, preview.priority)
        assertTrue(preview.enabled) // the preview renders the module on, like the accept does
        assertArrayEquals(params, preview.params) // rt_forms synced into the previewed params
        assertNotNull(RetouchForms.get(preview.params, id))
        assertArrayEquals(editor.blendBytes(), preview.blend)
        assertNotNull(preview.masks)
        val form = preview.masks!!.first { it.formid == id }
        assertArrayEquals(floatArrayOf(0.22f, 0.18f), form.source, 1e-6f) // the auto-placed source is previewed too
        // nothing was applied: the pending edit list is unchanged
        assertEquals(before, session.edits.map { it.operation to it.priority })
        // an unresolvable instance yields no preview edit
        assertNull(session.retouchPreviewEdit("retouch", 7, params, editor.blendBytes(), editor.forms()))
    }

    @Test
    fun formsCarryDesktopCloneFlagsSoDesktopSeesSourcesNotMasks() {
        // desktop's retouch flags its forms in mask_type at creation (retouch.c:1068-1071): the group is
        // GROUP|CLONE (mask_type 12, cf. the fixtures) and clone/heal children get CLONE (type 72 for a brush),
        // blur/fill children NON_CLONE. Without the bits desktop lists the shapes as ordinary masks
        // (libs/masks.c:1325, masks.c:1658) and ignores their mask_src (masks.c:490, masks.c:203).
        val blend = XmpCanonical.decodeBlob(ModuleLayouts.defaultBlendHex("retouch"))
        // another module's forms in the same image list must pass through unchanged
        val foreignGroup = MaskForm(0, 50, MaskType.GROUP, "group `exposure'", MaskForm.VERSION, floatArrayOf(0f, 0f), ByteArray(0), 0)
        val foreignBrush = MaskForm(
            0, 51, MaskType.BRUSH, "brush #1", MaskForm.VERSION, floatArrayOf(0f, 0f),
            MaskPoints.encode(listOf(BrushPoint(0.1f, 0.1f, 0.1f, 0.1f, 0.1f, 0.1f, 0.01f, 0.01f, 1f, 1f, 1))), 1,
        )
        val editor = RetouchEditor(
            "retouch", 0, blend, listOf(foreignGroup, foreignBrush), ModuleLayouts.defaultParams("retouch")!!,
        )
        // the module default algorithm is heal: the drawn brush and the new group get the CLONE flag
        val id = editor.mask.addShapeFromDrag(MaskType.BRUSH, 0.2f, 0.2f, 0.5f, 0.5f)
        val gid = editor.mask.group!!.formid
        var out = editor.forms()
        assertEquals(MaskType.GROUP or MaskType.CLONE, out.first { it.formid == gid }.type)
        assertEquals(MaskType.BRUSH or MaskType.CLONE, out.first { it.formid == id }.type)
        // foreign forms are not reclassified
        assertEquals(MaskType.GROUP, out.first { it.formid == 50 }.type)
        assertEquals(MaskType.BRUSH, out.first { it.formid == 51 }.type)
        // switching the form's algorithm flips the flag on the next forms() (desktop sets it from the
        // algorithm at creation; a switched form must still be flagged consistently)
        editor.setFormAlgorithm(id, ModuleLayouts.RT_ALGORITHM_BLUR)
        assertEquals(MaskType.BRUSH or MaskType.NON_CLONE, editor.forms().first { it.formid == id }.type)
        editor.setFormAlgorithm(id, ModuleLayouts.RT_ALGORITHM_FILL)
        assertEquals(MaskType.BRUSH or MaskType.NON_CLONE, editor.forms().first { it.formid == id }.type)
        editor.setFormAlgorithm(id, ModuleLayouts.RT_ALGORITHM_CLONE)
        assertEquals(MaskType.BRUSH or MaskType.CLONE, editor.forms().first { it.formid == id }.type)
        // the editor's internal state keeps the drawn types; only the output list is flagged
        assertEquals(MaskType.BRUSH, editor.mask.forms().first { it.formid == id }.type)
        assertEquals(MaskType.GROUP, editor.mask.forms().first { it.formid == gid }.type)
        // the flags survive the TLV wire format the engine receives on save/preview
        val decoded = Masks.decodeForms(Masks.encodeForms(editor.forms()))
        assertTrue(Masks.formsEqual(decoded, editor.forms()))
        assertEquals(MaskType.GROUP or MaskType.CLONE, decoded.first { it.formid == gid }.type)
        assertEquals(MaskType.BRUSH or MaskType.CLONE, decoded.first { it.formid == id }.type)
        // the accepted edit carries the flagged forms into the session (what the engine snapshots on save)
        val session = EditSession(openedOf(TestXmp.build()))
        assertEquals(EditOutcome.APPLIED, session.setEnabled("retouch", true, 0))
        assertEquals(EditOutcome.APPLIED, session.setMask("retouch", 0, editor.blendBytes(), editor.forms()))
        val pending = session.pendingEdit("retouch", 0)!!
        assertEquals(MaskType.GROUP or MaskType.CLONE, pending.masks!!.first { it.formid == gid }.type)
        assertEquals(MaskType.BRUSH or MaskType.CLONE, pending.masks!!.first { it.formid == id }.type)
    }

    @Test
    fun formsAreIdempotentOnDesktopWrittenFlaggedForms() {
        // a desktop-written sidecar (fixtures: retouch group mask_type 12, brushes 72) re-saved through the
        // editor keeps exactly its flags; a heal form stays CLONE, a blur form NON_CLONE
        val blend = XmpCanonical.decodeBlob(ModuleLayouts.defaultBlendHex("retouch"))
        blend.let { ByteBuffer.wrap(it).order(ByteOrder.LITTLE_ENDIAN).putInt(24, 90) } // blend.maskId = 90
        val group = MaskForm(0, 90, MaskType.GROUP or MaskType.CLONE, "group `retouch'", MaskForm.VERSION, floatArrayOf(0f, 0f),
            MaskPoints.encode(listOf(GroupPoint(91, 90, MaskStateBits.USE or MaskStateBits.SHOW, 1f), GroupPoint(92, 90, MaskStateBits.USE or MaskStateBits.SHOW, 1f))), 2)
        val cloneBrush = MaskForm(0, 91, MaskType.BRUSH or MaskType.CLONE, "brush #1", MaskForm.VERSION, floatArrayOf(0.3f, 0.3f),
            MaskPoints.encode(listOf(BrushPoint(0.2f, 0.2f, 0.2f, 0.2f, 0.2f, 0.2f, 0.01f, 0.01f, 1f, 1f, 1))), 1)
        val blurBrush = MaskForm(0, 92, MaskType.BRUSH or MaskType.NON_CLONE, "brush #2", MaskForm.VERSION, floatArrayOf(0f, 0f),
            MaskPoints.encode(listOf(BrushPoint(0.6f, 0.6f, 0.6f, 0.6f, 0.6f, 0.6f, 0.01f, 0.01f, 1f, 1f, 1))), 1)
        var params = ModuleLayouts.defaultParams("retouch")!!
        params = RetouchForms.put(params, RetouchForm(91, 0, ModuleLayouts.RT_ALGORITHM_HEAL, 0, 10f, 0, floatArrayOf(), 0f, 2))
        params = RetouchForms.put(params, RetouchForm(92, 0, ModuleLayouts.RT_ALGORITHM_BLUR, 1, 25f, 0, floatArrayOf(), 0f, 2))
        val editor = RetouchEditor("retouch", 0, blend, listOf(group, cloneBrush, blurBrush), params)
        val out = editor.forms()
        assertEquals(MaskType.GROUP or MaskType.CLONE, out.first { it.formid == 90 }.type)
        assertEquals(MaskType.BRUSH or MaskType.CLONE, out.first { it.formid == 91 }.type) // heal -> CLONE
        assertEquals(MaskType.BRUSH or MaskType.NON_CLONE, out.first { it.formid == 92 }.type) // blur -> NON_CLONE
        assertTrue(Masks.formsEqual(out, listOf(group, cloneBrush, blurBrush)))
    }

    @Test
    fun theDecomposeBarSetsTheScalesAndShowsOnlyTheCurrentScalesShapes() {
        val blend = XmpCanonical.decodeBlob(ModuleLayouts.defaultBlendHex("retouch"))
        val editor = droidtable.ui.RetouchEditor("retouch", 0, blend, emptyList(), ModuleLayouts.defaultParams("retouch")!!)
        // number of scales (bottom slider) and merge from (top slider), clamped like rt_*_update
        editor.setNumScales(5)
        editor.setMergeFrom(9)
        assertEquals(5, editor.numScales())
        assertEquals(5, editor.mergeFrom())
        editor.setNumScales(3) // merge from follows down
        assertEquals(3, editor.mergeFrom())
        editor.setNumScales(40)
        assertEquals(15, editor.numScales())
        editor.setNumScales(5)
        // a shape drawn on scale 0 stays there when the current scale changes, and is hidden on scale 2
        val onOriginal = editor.mask.addShapeFromDrag(MaskType.CIRCLE, 0.2f, 0.2f, 0.3f, 0.2f)
        editor.setCurrScale(2)
        assertEquals(2, editor.currScale())
        assertEquals(0, editor.formScale(onOriginal))
        assertNull(editor.mask.selectedId) // the selected shape is not on scale 2
        assertTrue(editor.mask.shownChildren.isEmpty())
        val onTwo = editor.mask.addShapeFromDrag(MaskType.CIRCLE, 0.6f, 0.6f, 0.7f, 0.6f)
        assertEquals(listOf(onTwo), editor.mask.shownChildren.map { it.first.formId })
        assertEquals(setOf(0, 2), editor.scalesWithShapes())
        assertEquals(2, editor.mask.children.size) // the hidden shape is kept
        // the saved params carry each shape's scale and the bar's values
        val params = editor.params()
        assertEquals(0, RetouchForms.get(params, onOriginal)!!.scale)
        assertEquals(2, RetouchForms.get(params, onTwo)!!.scale)
        assertEquals(5, intAt(params, ModuleLayouts.RT_NUM_SCALES.offset))
        assertEquals(2, intAt(params, ModuleLayouts.RT_CURR_SCALE.offset))
        assertEquals(3, intAt(params, ModuleLayouts.RT_MERGE_FROM.offset))
        editor.setCurrScale(99)
        assertEquals(16, editor.currScale())
    }

    @Test
    fun cutAndPasteMoveTheShapesOfOneScaleToAnother() {
        val blend = XmpCanonical.decodeBlob(ModuleLayouts.defaultBlendHex("retouch"))
        val editor = droidtable.ui.RetouchEditor("retouch", 0, blend, emptyList(), ModuleLayouts.defaultParams("retouch")!!)
        editor.setNumScales(4)
        editor.setCurrScale(1)
        val a = editor.mask.addShapeFromDrag(MaskType.CIRCLE, 0.2f, 0.2f, 0.3f, 0.2f)
        val b = editor.mask.addShapeFromDrag(MaskType.CIRCLE, 0.6f, 0.6f, 0.7f, 0.6f)
        editor.setCurrScale(3)
        editor.cut() // nothing on scale 3: no cut
        assertEquals(-1, editor.cutScale)
        editor.setCurrScale(1)
        editor.cut()
        assertEquals(1, editor.cutScale)
        editor.cut() // again: cancelled
        assertEquals(-1, editor.cutScale)
        editor.cut()
        editor.setCurrScale(3)
        editor.paste()
        assertEquals(-1, editor.cutScale)
        assertEquals(3, editor.formScale(a))
        assertEquals(3, editor.formScale(b))
        assertEquals(setOf(a, b), editor.mask.shownChildren.map { it.first.formId }.toSet())
        assertEquals(setOf(3), editor.scalesWithShapes())
    }

    @Test
    fun thePreviewLevelsAreStoredAndAutoLevelsRunOnceOnTheFirstDetailScaleDisplay() {
        val blend = XmpCanonical.decodeBlob(ModuleLayouts.defaultBlendHex("retouch"))
        val editor = droidtable.ui.RetouchEditor("retouch", 0, blend, emptyList(), ModuleLayouts.defaultParams("retouch")!!)
        assertArrayEquals(floatArrayOf(-3f, 0f, 3f), editor.previewLevels(), 0f)
        // the original scale: no automatic auto levels
        assertFalse(editor.takeFirstDisplayAutoLevels())
        editor.setNumScales(4)
        editor.setCurrScale(2)
        assertTrue(editor.takeFirstDisplayAutoLevels())
        assertFalse(editor.takeFirstDisplayAutoLevels()) // once per editor, like desktop's displayed_wavelet_scale
        editor.setPreviewLevels(floatArrayOf(-0.5f, 0.1f, 0.9f))
        assertArrayEquals(floatArrayOf(-0.5f, 0.1f, 0.9f), editor.previewLevels(), 0f)
        val params = editor.params()
        assertEquals(listOf(-0.5f, 0.1f, 0.9f), (0..2).map { floatAt(params, 13216 + 4 * it) })
        // stored levels other than the defaults never trigger it in a new editor either
        val again = droidtable.ui.RetouchEditor("retouch", 0, blend, emptyList(), params)
        assertFalse(again.takeFirstDisplayAutoLevels())
    }}
