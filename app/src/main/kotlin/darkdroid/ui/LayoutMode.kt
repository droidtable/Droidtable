// SPDX-License-Identifier: GPL-3.0-or-later
package darkdroid.ui

/**
 * How much room the window has (Step 5.0: smartphone first, tablet mode from the start). Derived from the window width
 * only, with the Material window size class breakpoints, so rotation, foldables and split-screen follow automatically.
 */
enum class LayoutMode {
    /** Phones in portrait: one pane; the Lighttable and the Darkroom are separate screens. */
    COMPACT,

    /** Large phones in landscape, small tablets: the Darkroom puts its controls beside the image. */
    MEDIUM,

    /** Tablets: the Lighttable stays visible beside the Darkroom. */
    EXPANDED;

    companion object {
        const val MEDIUM_MIN_DP = 600
        const val EXPANDED_MIN_DP = 840

        /** The darkroom's right-hand column (modules/history/scopes) width in dp, by layout mode. */
        const val MEDIUM_COLUMN_DP = 320
        const val EXPANDED_COLUMN_DP = 380

        /** The landscape darkroom's vertical menu bar on the right edge, in dp. */
        const val MENU_BAR_DP = 56

        fun forWidth(widthDp: Int): LayoutMode = when {
            widthDp >= EXPANDED_MIN_DP -> EXPANDED
            widthDp >= MEDIUM_MIN_DP -> MEDIUM
            else -> COMPACT
        }

        fun controlColumnWidthDp(mode: LayoutMode): Int =
            if (mode == EXPANDED) EXPANDED_COLUMN_DP else MEDIUM_COLUMN_DP
    }
}