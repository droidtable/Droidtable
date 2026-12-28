// SPDX-License-Identifier: GPL-3.0-or-later
package droidtable.storage

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Rating and color labels in darktable sidecars (issue #6). */
class PhotoLabelsTest {
    private val xmpNs = "xmlns:xmp=\"http://ns.adobe.com/xap/1.0/\""

    /** A sidecar shaped like darktable writes it: rating attribute, optional colorlabels sequence. */
    private fun sidecar(rating: String? = "3", colors: List<Int> = emptyList(), label: String? = null): String {
        val attributes = listOfNotNull(xmpNs, rating?.let { "xmp:Rating=\"$it\"" }, label?.let { "xmp:Label=\"$it\"" })
        var text = String(TestXmp.build(extraDescriptionAttributes = attributes.joinToString(" ")), Charsets.UTF_8)
        if (colors.isNotEmpty()) {
            val items = colors.joinToString("") { "     <rdf:li>$it</rdf:li>\n" }
            text = text.replaceFirst("    <dc:rights>", "    <darktable:colorlabels>\n     <rdf:Seq>\n$items     </rdf:Seq>\n    </darktable:colorlabels>\n    <dc:rights>")
        }
        return text
    }

    private fun read(text: String) = SidecarLabels.read(text.toByteArray(Charsets.UTF_8))
    private fun write(text: String, labels: PhotoLabels) = String(SidecarLabels.write(text.toByteArray(Charsets.UTF_8), labels), Charsets.UTF_8)
    private fun fingerprint(text: String) = SidecarLabels.fingerprint(text.toByteArray(Charsets.UTF_8))

    @Test
    fun readsRatingAndColorLabelsLikeDarktable() {
        assertEquals(PhotoLabels(3, setOf(ColorLabel.RED, ColorLabel.BLUE)), read(sidecar("3", listOf(0, 3))))
        assertEquals(PhotoLabels(PhotoLabels.REJECTED), read(sidecar("-1")))
        // no rating: darktable's initial import rating
        assertEquals(PhotoLabels.DEFAULT, read(sidecar(null)))
        // xmp:Label set by another application wins over darktable's own labels
        assertEquals(PhotoLabels(3, setOf(ColorLabel.GREEN)), read(sidecar("3", listOf(0), label = "Green")))
    }

    @Test
    fun outOfRangeRatingsFollowDarktable() {
        assertEquals(1, PhotoLabels.ratingOf(9)) // only the star bits are kept
        assertEquals(5, PhotoLabels.ratingOf(7))
        assertEquals(null, PhotoLabels.ratingOf(-2))
        assertEquals(PhotoLabels(3), read(sidecar("-5")))
        assertEquals(PhotoLabels.DEFAULT, read(sidecar("-2")))
    }

    @Test
    fun aRatingChangeTouchesOnlyTheRatingValue() {
        val original = sidecar("3", listOf(1))
        assertEquals(original.replace("xmp:Rating=\"3\"", "xmp:Rating=\"5\""), write(original, PhotoLabels(5, setOf(ColorLabel.YELLOW))))
    }

    @Test
    fun aFileWithoutRatingGetsOneAndTheXmpNamespace() {
        val original = String(TestXmp.build(), Charsets.UTF_8)
        val written = write(original, PhotoLabels(2))
        assertEquals(PhotoLabels(2), read(written))
        assertTrue(written.contains(xmpNs))
        assertEquals(fingerprint(original), fingerprint(written))
    }

    @Test
    fun colorLabelsAreAddedSortedAndRemovedWithoutTraces() {
        val original = sidecar("1")
        val colored = write(original, PhotoLabels(1, setOf(ColorLabel.PURPLE, ColorLabel.RED)))
        assertEquals(PhotoLabels(1, setOf(ColorLabel.RED, ColorLabel.PURPLE)), read(colored))
        assertTrue(colored.indexOf("<rdf:li>0</rdf:li>") < colored.indexOf("<rdf:li>4</rdf:li>"))
        assertEquals(original, write(colored, PhotoLabels(1)))
    }

    @Test
    fun aColorChangeDropsAForeignLabelButARatingChangeKeepsIt() {
        val original = sidecar("3", label = "Red")
        assertTrue(write(original, PhotoLabels(4, setOf(ColorLabel.RED))).contains("xmp:Label=\"Red\""))
        val changed = write(original, PhotoLabels(3, setOf(ColorLabel.BLUE)))
        assertFalse(changed.contains("xmp:Label"))
        assertEquals(PhotoLabels(3, setOf(ColorLabel.BLUE)), read(changed))
    }

    @Test
    fun crlfFilesKeepTheirLineEndings() {
        val original = sidecar("3").replace("\n", "\r\n")
        val written = write(original, PhotoLabels(3, setOf(ColorLabel.GREEN, ColorLabel.BLUE)))
        assertEquals(PhotoLabels(3, setOf(ColorLabel.GREEN, ColorLabel.BLUE)), read(written))
        assertFalse(Regex("(?<!\r)\n").containsMatchIn(written))
    }

    @Test
    fun theFingerprintIgnoresLabelsButNotTheEdit() {
        val original = sidecar("3", listOf(2))
        assertEquals(fingerprint(original), fingerprint(write(original, PhotoLabels(-1, setOf(ColorLabel.RED, ColorLabel.BLUE)))))
        assertEquals(fingerprint(original), fingerprint(write(original, PhotoLabels(5))))
        val edited = String(TestXmp.withEdit(), Charsets.UTF_8)
        assertNotEquals(fingerprint(String(TestXmp.build(), Charsets.UTF_8)), fingerprint(edited))
    }

    @Test
    fun unusualShapesAreWrittenThroughTheDom() {
        // the rating as an element instead of darktable's attribute form
        val original = String(TestXmp.build(extraDescriptionAttributes = xmpNs), Charsets.UTF_8)
            .replaceFirst("    <dc:rights>", "    <xmp:Rating>2</xmp:Rating>\n    <dc:rights>")
        assertEquals(PhotoLabels(2), read(original))
        val written = SidecarLabels.write(original.toByteArray(Charsets.UTF_8), PhotoLabels(4, setOf(ColorLabel.RED)))
        assertEquals(PhotoLabels(4, setOf(ColorLabel.RED)), SidecarLabels.read(written))
        assertTrue(SidecarValidator.validateLabels(original.toByteArray(), written, PhotoLabels(4, setOf(ColorLabel.RED))) is SidecarValidation.Accepted)
    }

    @Test
    fun tapsFollowDarktablesToggleRules() {
        assertEquals(0, PhotoLabels(1).tapRating(1).rating)
        assertEquals(1, PhotoLabels(0).tapRating(1).rating)
        assertEquals(3, PhotoLabels(3).tapRating(3).rating)
        assertEquals(PhotoLabels.REJECTED, PhotoLabels(4).tapRating(PhotoLabels.REJECTED).rating)
        assertEquals(0, PhotoLabels(PhotoLabels.REJECTED).tapRating(PhotoLabels.REJECTED).rating)
        assertEquals(2, PhotoLabels(PhotoLabels.REJECTED).tapRating(2).rating)
        val red = PhotoLabels(2).toggleColor(ColorLabel.RED)
        assertEquals(setOf(ColorLabel.RED), red.colors)
        assertEquals(emptySet<ColorLabel>(), red.toggleColor(ColorLabel.RED).colors)
    }

    // ---- save path ----------------------------------------------------------------------------------------------

    private val store = SidecarStore(FakePrivateBackups(), clock = { 0L })

    @Test
    fun saveLabelsPublishesAndVerifies() {
        val original = sidecar("3").toByteArray()
        val location = FakeLocation(original)
        val opened = (store.open(location) as OpenResult.Opened).sidecar
        val labels = PhotoLabels(5, setOf(ColorLabel.GREEN))
        val result = store.saveLabels(location, opened, SidecarLabels.write(original, labels), labels)
        assertTrue(result is SaveResult.Published)
        assertEquals(labels, SidecarLabels.read(location.content!!))
    }

    @Test
    fun saveLabelsRejectsAnyOtherChange() {
        val original = sidecar("3").toByteArray()
        val location = FakeLocation(original)
        val opened = (store.open(location) as OpenResult.Opened).sidecar
        val labels = PhotoLabels(4)
        val sneaky = SidecarLabels.write(TestXmp.withEdit(), labels)
        assertTrue(store.saveLabels(location, opened, sneaky, labels) is SaveResult.Rejected)
        // the requested labels must be the staged ones
        assertTrue(store.saveLabels(location, opened, SidecarLabels.write(original, PhotoLabels(2)), labels) is SaveResult.Rejected)
        assertArrayEquals(original, location.content)
    }

    @Test
    fun saveLabelsCreatesAFirstSidecarFromTheDefault() {
        val default = TestXmp.build()
        val location = FakeLocation(null)
        val opened = (store.adoptDefault(default) as OpenResult.Opened).sidecar
        val labels = PhotoLabels(PhotoLabels.REJECTED, setOf(ColorLabel.YELLOW))
        assertTrue(store.saveLabels(location, opened, SidecarLabels.write(default, labels), labels) is SaveResult.Published)
        assertEquals(labels, SidecarLabels.read(location.content!!))
        assertEquals(1, location.createCalls)
    }

    @Test
    fun saveLabelsDetectsAConcurrentChange() {
        val original = sidecar("3").toByteArray()
        val location = FakeLocation(original)
        val opened = (store.open(location) as OpenResult.Opened).sidecar
        location.content = sidecar("4").toByteArray()
        location.modified++
        val labels = PhotoLabels(5)
        assertTrue(store.saveLabels(location, opened, SidecarLabels.write(original, labels), labels) is SaveResult.Conflict)
    }
}
