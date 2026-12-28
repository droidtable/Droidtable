// SPDX-License-Identifier: GPL-3.0-or-later
package droidtable.ui

import droidtable.storage.ColorLabel
import droidtable.storage.PhotoFolder
import droidtable.storage.PhotoItem
import droidtable.storage.PhotoLabels

enum class SidecarFilter(val label: String) {
    ALL("All images"),
    WITHOUT("Without sidecar (not yet processed)"),
    WITH("With sidecar"),
}

/** darktable's rating filter choices (`libs/filters/rating_range.c`), as rating ranges (issue #6). */
enum class RatingFilter(val label: String, private val range: IntRange?) {
    ALL("All images", null),
    NOT_REJECTED("All except rejected", 0..5),
    REJECTED("Rejected only", -1..-1),
    UNRATED("Not rated only", 0..0),
    ONE("★ and better", 1..5),
    TWO("★★ and better", 2..5),
    THREE("★★★ and better", 3..5),
    FOUR("★★★★ and better", 4..5),
    FIVE("★★★★★", 5..5),
    ;

    fun matches(rating: Int): Boolean = range == null || rating in range
}

/** The tile's rating badge (issue #6): darktable's reject cross, or one star per rating; no badge without stars. */
fun ratingBadge(rating: Int): String = when {
    rating == PhotoLabels.REJECTED -> "✕"
    rating <= 0 -> ""
    else -> "★".repeat(rating.coerceAtMost(5))
}

/** The filter dialog's chip text for [color] under [rule]: a check mark includes, a cross excludes. */
fun colorChipText(color: ColorLabel, rule: ColorFilter.Rule): String = when (rule) {
    ColorFilter.Rule.OFF -> color.xmpLabel
    ColorFilter.Rule.INCLUDE -> "✓ ${color.xmpLabel}"
    ColorFilter.Rule.EXCLUDE -> "✕ ${color.xmpLabel}"
}

/**
 * darktable's color label filter (`libs/filters/colors.c`, `collection.c`): each color is included, excluded or
 * ignored; [all] is its "and" operator, otherwise "or". Without any rule every photo matches.
 */
data class ColorFilter(
    val include: Set<ColorLabel> = emptySet(),
    val exclude: Set<ColorLabel> = emptySet(),
    val all: Boolean = false,
) {
    enum class Rule { OFF, INCLUDE, EXCLUDE }

    val active: Boolean get() = include.isNotEmpty() || exclude.isNotEmpty()

    fun ruleOf(color: ColorLabel): Rule = when (color) {
        in include -> Rule.INCLUDE
        in exclude -> Rule.EXCLUDE
        else -> Rule.OFF
    }

    /** One tap on [color]'s chip: off, then include, then exclude, then off again. */
    fun cycled(color: ColorLabel): ColorFilter = when (ruleOf(color)) {
        Rule.OFF -> copy(include = include + color)
        Rule.INCLUDE -> copy(include = include - color, exclude = exclude + color)
        Rule.EXCLUDE -> copy(exclude = exclude - color)
    }

    /** The SQL of darktable's `DT_COLLECTION_PROP_COLORLABEL` mask case, on the photo's [colors]. */
    fun matches(colors: Set<ColorLabel>): Boolean {
        val set = bits(include)
        val unset = bits(exclude)
        if (set == 0 && unset == 0) return true
        val mask = bits(colors)
        return if (all) {
            if (set != 0) (mask and set) == set && (mask and unset) == 0 else (mask and unset) == 0
        } else {
            if (unset == 0) (mask and set) != 0 else (mask and set) != 0 || (mask and unset) != unset
        }
    }

    private fun bits(colors: Set<ColorLabel>) = colors.fold(0) { acc, c -> acc or (1 shl c.code) }
}

/** Filters the full folder listing without changing it or the open Darkroom session. */
data class LighttableFilter(
    val showNonRaw: Boolean = false,
    val sidecars: SidecarFilter = SidecarFilter.ALL,
    val rating: RatingFilter = RatingFilter.ALL,
    val colors: ColorFilter = ColorFilter(),
) {
    /** [photos] that pass every rule; [labelsOf] gives a photo's rating and color labels (issue #6). */
    fun apply(photos: List<PhotoItem>, labelsOf: (PhotoItem) -> PhotoLabels = { PhotoLabels.DEFAULT }): List<PhotoItem> =
        photos.filter { photo ->
            passesFiles(photo) && labelsOf(photo).let { rating.matches(it.rating) && colors.matches(it.colors) }
        }

    /**
     * How many photos each rating choice would show with the other rules unchanged, like darktable's counts in its
     * rating filter.
     */
    fun ratingCounts(photos: List<PhotoItem>, labelsOf: (PhotoItem) -> PhotoLabels = { PhotoLabels.DEFAULT }): Map<RatingFilter, Int> {
        val ratings = photos.filter { passesFiles(it) }.map(labelsOf).filter { colors.matches(it.colors) }.map { it.rating }
        return RatingFilter.entries.associateWith { choice -> ratings.count(choice::matches) }
    }

    private fun passesFiles(photo: PhotoItem): Boolean =
        (showNonRaw || PhotoFolder.isRaw(photo.raw.name)) && when (sidecars) {
            SidecarFilter.ALL -> true
            SidecarFilter.WITHOUT -> photo.sidecar == null
            SidecarFilter.WITH -> photo.sidecar != null
        }

    /** A compact text form for the app settings; [decode] reads it back. */
    fun encode(): String = listOf(
        "v1", "nonraw=${if (showNonRaw) 1 else 0}", "sidecars=${sidecars.name}", "rating=${rating.name}",
        "include=${colors.include.sortedBy { it.code }.joinToString(",") { it.code.toString() }}",
        "exclude=${colors.exclude.sortedBy { it.code }.joinToString(",") { it.code.toString() }}",
        "all=${if (colors.all) 1 else 0}",
    ).joinToString(";")

    companion object {
        /** The filter [encode] wrote; an unknown, damaged or missing value gives the default filter. */
        fun decode(text: String?): LighttableFilter {
            val fields = text?.split(';')?.takeIf { it.firstOrNull() == "v1" }
                ?.mapNotNull { part -> part.split('=', limit = 2).takeIf { it.size == 2 }?.let { it[0] to it[1] } }?.toMap()
                ?: return LighttableFilter()
            fun colors(key: String) = fields[key].orEmpty().split(',').mapNotNull { it.toIntOrNull()?.let(ColorLabel::ofCode) }.toSet()
            val include = colors("include")
            return LighttableFilter(
                showNonRaw = fields["nonraw"] == "1",
                sidecars = SidecarFilter.entries.firstOrNull { it.name == fields["sidecars"] } ?: SidecarFilter.ALL,
                rating = RatingFilter.entries.firstOrNull { it.name == fields["rating"] } ?: RatingFilter.ALL,
                colors = ColorFilter(include, colors("exclude") - include, fields["all"] == "1"),
            )
        }
    }
}
