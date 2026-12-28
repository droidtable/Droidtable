// SPDX-License-Identifier: GPL-3.0-or-later
package droidtable.storage

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** darktable's `dt_image_altered` rule as the Lighttable applies it (issue #5). */
class EditStateTest {
    private val hashA = TestXmp.HASH_A
    private val hashB = TestXmp.HASH_B

    private fun withHashes(current: String?, basic: String? = null, auto: String? = null): ByteArray = TestXmp.build(
        currentHash = current,
        extraDescriptionAttributes = listOfNotNull(
            basic?.let { "darktable:history_basic_hash=\"$it\"" },
            auto?.let { "darktable:history_auto_hash=\"$it\"" },
        ).joinToString(" "),
    )

    private fun withoutHashes(items: List<TestXmp.Item>, historyEnd: Int = items.size) =
        TestXmp.build(items = items, historyEnd = historyEnd, currentHash = null)

    @Test
    fun aPhotoWithoutASidecarIsUnedited() {
        assertSame(EditState.UNEDITED, EditState.of(null))
        assertFalse(EditState.UNEDITED.altered)
        assertEquals(EditState.NO_SIDECAR, EditState.UNEDITED.version)
    }

    @Test
    fun theCurrentHashDecidesWhenTheSidecarHasHashes() {
        assertTrue(EditState.altered(withHashes(current = hashA, auto = hashB)))
        assertTrue(EditState.altered(withHashes(current = hashA))) // no basic or auto hash to match
        assertFalse(EditState.altered(withHashes(current = hashA, auto = hashA))) // only auto-applied presets
        assertFalse(EditState.altered(withHashes(current = hashA, basic = hashA, auto = hashB))) // the basic history
        assertFalse(EditState.altered(withHashes(current = null, basic = hashA, auto = hashB))) // no current hash
    }

    @Test
    fun withoutHashesAnyEnabledNonDefaultModuleCounts() {
        val defaults = listOf(TestXmp.Item("temperature", 0, "00"), TestXmp.Item("highlights", 0, "00"), TestXmp.Item("flip", 0, "00"))
        assertFalse(EditState.altered(withoutHashes(defaults)))
        assertTrue(EditState.altered(withoutHashes(defaults + TestXmp.Item("exposure", 0, TestXmp.exposureParams))))
        // switched off, or above history_end: not part of the active history
        assertFalse(EditState.altered(withoutHashes(defaults + TestXmp.Item("exposure", 0, TestXmp.exposureParams, enabled = false))))
        assertFalse(EditState.altered(withoutHashes(defaults + TestXmp.Item("exposure", 0, TestXmp.exposureParams), historyEnd = 3)))
    }

    @Test
    fun basecurveIsADefaultOnlyInTheDisplayReferredWorkflow() {
        val sidecar = withoutHashes(listOf(TestXmp.Item("basecurve", 0, "00")))
        assertTrue(EditState.altered(sidecar, displayReferred = false))
        assertFalse(EditState.altered(sidecar, displayReferred = true))
    }

    @Test
    fun anUnreadableSidecarIsNotAltered() {
        assertFalse(EditState.altered("not xml".toByteArray()))
        assertFalse(EditState.of("not xml".toByteArray()).altered)
    }

    @Test
    fun theVersionIdentifiesTheSidecarContent() {
        val first = withHashes(current = hashA)
        assertEquals(EditState.of(first).version, EditState.of(first.copyOf()).version)
        assertNotEquals(EditState.of(first).version, EditState.of(withHashes(current = hashB)).version)
        assertEquals(64, EditState.of(first).version.length)
    }

    @Test
    fun ratingAndColorLabelsAreReadButKeepTheVersion() {
        val first = withHashes(current = hashA)
        val labels = PhotoLabels(4, setOf(ColorLabel.BLUE))
        val labelled = EditState.of(SidecarLabels.write(first, labels))
        assertEquals(labels, labelled.labels)
        assertEquals(EditState.of(first).version, labelled.version)
        assertEquals(EditState.of(first).altered, labelled.altered)
    }
}
