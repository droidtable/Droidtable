// SPDX-License-Identifier: GPL-3.0-or-later
package droidtable.ui

import droidtable.storage.ColorLabel
import droidtable.storage.FolderEntry
import droidtable.storage.PhotoFolder
import droidtable.storage.PhotoItem
import droidtable.storage.PhotoLabels
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class LighttableFilterTest {
    private fun file(name: String) = FolderEntry(name, "content://photos/$name")
    private val photos = PhotoFolder.items(
        listOf(file("a.CR2"), file("a.CR2.xmp"), file("b.NEF"), file("c.JPG"), file("c.JPG.xmp"), file("d.PNG")),
        includeNonRaw = true,
    )

    @Test
    fun defaultsToAllRawImages() {
        val filter = LighttableFilter()
        assertFalse(filter.showNonRaw)
        assertEquals(SidecarFilter.ALL, filter.sidecars)
        assertEquals(listOf("a.CR2", "b.NEF"), filter.apply(photos).map { it.raw.name })
    }

    @Test
    fun combinesEachSidecarChoiceWithTheNonRawCheckbox() {
        val expected = mapOf(
            SidecarFilter.ALL to listOf(listOf("a.CR2", "b.NEF"), listOf("a.CR2", "b.NEF", "c.JPG", "d.PNG")),
            SidecarFilter.WITHOUT to listOf(listOf("b.NEF"), listOf("b.NEF", "d.PNG")),
            SidecarFilter.WITH to listOf(listOf("a.CR2"), listOf("a.CR2", "c.JPG")),
        )
        for (sidecars in SidecarFilter.entries) {
            for ((index, nonRaw) in listOf(false, true).withIndex()) {
                assertEquals(expected.getValue(sidecars)[index], LighttableFilter(nonRaw, sidecars).apply(photos).map { it.raw.name })
            }
        }
    }

    @Test
    fun filteringDoesNotDiscardEntriesAndCanBeReversed() {
        val filtered = LighttableFilter(sidecars = SidecarFilter.WITH).apply(photos)
        assertEquals(listOf(photos[0]), filtered)
        assertEquals(4, photos.size)
        assertEquals(photos, LighttableFilter(showNonRaw = true).apply(photos))
        assertEquals(emptyList<Any>(), LighttableFilter().apply(emptyList()))
    }

    @Test
    fun anImageMovesBetweenSidecarFiltersWhenTheListingIsRefreshed() {
        val without = LighttableFilter(sidecars = SidecarFilter.WITHOUT)
        val with = LighttableFilter(sidecars = SidecarFilter.WITH)
        val before = PhotoFolder.items(listOf(file("a.CR2")))
        val after = PhotoFolder.items(listOf(file("a.CR2"), file("a.CR2.xmp")))
        assertEquals(before, without.apply(before))
        assertEquals(emptyList<Any>(), with.apply(before))
        assertEquals(emptyList<Any>(), without.apply(after))
        assertEquals(after, with.apply(after))
    }

    // ---- rating and color labels (issue #6) ------------------------------------------------------------------

    private val rated = PhotoFolder.items(listOf("r.CR2", "z.CR2", "one.CR2", "three.CR2", "five.CR2").map(::file))
    private val labels = mapOf(
        "r.CR2" to PhotoLabels(-1, setOf(ColorLabel.RED)),
        "z.CR2" to PhotoLabels(0),
        "one.CR2" to PhotoLabels(1, setOf(ColorLabel.RED, ColorLabel.GREEN)),
        "three.CR2" to PhotoLabels(3, setOf(ColorLabel.GREEN)),
        "five.CR2" to PhotoLabels(5, setOf(ColorLabel.BLUE)),
    )
    private val labelsOf: (PhotoItem) -> PhotoLabels = { labels.getValue(it.raw.name) }

    private fun names(filter: LighttableFilter) = filter.apply(rated, labelsOf).map { it.raw.name }.toSet()

    @Test
    fun ratingChoicesUseDarktablesRanges() {
        val expected = mapOf(
            RatingFilter.ALL to setOf("r.CR2", "z.CR2", "one.CR2", "three.CR2", "five.CR2"),
            RatingFilter.NOT_REJECTED to setOf("z.CR2", "one.CR2", "three.CR2", "five.CR2"),
            RatingFilter.REJECTED to setOf("r.CR2"),
            RatingFilter.UNRATED to setOf("z.CR2"),
            RatingFilter.ONE to setOf("one.CR2", "three.CR2", "five.CR2"),
            RatingFilter.TWO to setOf("three.CR2", "five.CR2"),
            RatingFilter.THREE to setOf("three.CR2", "five.CR2"),
            RatingFilter.FOUR to setOf("five.CR2"),
            RatingFilter.FIVE to setOf("five.CR2"),
        )
        for (choice in RatingFilter.entries) assertEquals(choice.name, expected.getValue(choice), names(LighttableFilter(rating = choice)))
    }

    @Test
    fun colorRulesFollowDarktablesCollectionQuery() {
        fun colors(include: Set<ColorLabel> = emptySet(), exclude: Set<ColorLabel> = emptySet(), all: Boolean = false) =
            names(LighttableFilter(colors = ColorFilter(include, exclude, all)))
        val red = setOf(ColorLabel.RED)
        val green = setOf(ColorLabel.GREEN)
        // or: any included color
        assertEquals(setOf("r.CR2", "one.CR2", "three.CR2"), colors(include = red + green))
        // and: every included color
        assertEquals(setOf("one.CR2"), colors(include = red + green, all = true))
        // exclusion alone: photos without the color
        assertEquals(setOf("z.CR2", "three.CR2", "five.CR2"), colors(exclude = red))
        assertEquals(setOf("z.CR2", "three.CR2", "five.CR2"), colors(exclude = red, all = true))
        // and with both: green but not red
        assertEquals(setOf("three.CR2"), colors(include = green, exclude = red, all = true))
        // or with both: green, or lacking red (darktable's "(mask&set)!=0 || (mask&unset)!=unset")
        assertEquals(setOf("z.CR2", "one.CR2", "three.CR2", "five.CR2"), colors(include = green, exclude = red))
    }

    @Test
    fun aColorChipCyclesThroughIncludeExcludeAndOff() {
        val start = ColorFilter()
        val included = start.cycled(ColorLabel.RED)
        assertEquals(ColorFilter.Rule.INCLUDE, included.ruleOf(ColorLabel.RED))
        val excluded = included.cycled(ColorLabel.RED)
        assertEquals(ColorFilter.Rule.EXCLUDE, excluded.ruleOf(ColorLabel.RED))
        assertEquals(start, excluded.cycled(ColorLabel.RED))
        assertEquals("✓ Red", colorChipText(ColorLabel.RED, ColorFilter.Rule.INCLUDE))
        assertEquals("✕ Blue", colorChipText(ColorLabel.BLUE, ColorFilter.Rule.EXCLUDE))
        assertEquals("Green", colorChipText(ColorLabel.GREEN, ColorFilter.Rule.OFF))
    }

    @Test
    fun ratingCountsKeepTheOtherRules() {
        val counts = LighttableFilter(rating = RatingFilter.FIVE, colors = ColorFilter(include = setOf(ColorLabel.GREEN, ColorLabel.BLUE)))
            .ratingCounts(rated, labelsOf)
        assertEquals(3, counts[RatingFilter.ALL])
        assertEquals(1, counts[RatingFilter.FIVE])
        assertEquals(3, counts[RatingFilter.ONE])
        assertEquals(0, counts[RatingFilter.REJECTED])
    }

    @Test
    fun photosWithoutKnownLabelsCountAsDarktablesDefault() {
        assertEquals(listOf("a.CR2", "b.NEF"), LighttableFilter(rating = RatingFilter.ONE).apply(photos).map { it.raw.name })
        assertEquals(emptyList<Any>(), LighttableFilter(rating = RatingFilter.TWO).apply(photos))
    }

    @Test
    fun theFilterSurvivesEncoding() {
        val filter = LighttableFilter(
            showNonRaw = true, sidecars = SidecarFilter.WITH, rating = RatingFilter.THREE,
            colors = ColorFilter(setOf(ColorLabel.PURPLE, ColorLabel.RED), setOf(ColorLabel.BLUE), all = true),
        )
        assertEquals(filter, LighttableFilter.decode(filter.encode()))
        assertEquals(LighttableFilter(), LighttableFilter.decode(LighttableFilter().encode()))
    }

    @Test
    fun aMissingOrDamagedEncodingGivesTheDefaults() {
        assertEquals(LighttableFilter(), LighttableFilter.decode(null))
        assertEquals(LighttableFilter(), LighttableFilter.decode("v9;rating=FIVE"))
        assertEquals(
            LighttableFilter(rating = RatingFilter.ALL, colors = ColorFilter(include = setOf(ColorLabel.RED))),
            LighttableFilter.decode("v1;rating=BOGUS;include=0,9,x;exclude=0"),
        )
    }

    @Test
    fun theRatingBadgeShowsStarsOrTheRejectMark() {
        assertEquals("✕", ratingBadge(-1))
        assertEquals("", ratingBadge(0))
        assertEquals("★★★", ratingBadge(3))
    }
}
