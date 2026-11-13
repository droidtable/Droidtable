// SPDX-License-Identifier: GPL-3.0-or-later
package darkdroid.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LayoutModeTest {
    @Test
    fun followsTheMaterialWindowWidthBreakpoints() {
        assertEquals(LayoutMode.COMPACT, LayoutMode.forWidth(360))
        assertEquals(LayoutMode.COMPACT, LayoutMode.forWidth(599))
        assertEquals(LayoutMode.MEDIUM, LayoutMode.forWidth(600))
        assertEquals(LayoutMode.MEDIUM, LayoutMode.forWidth(839))
        assertEquals(LayoutMode.EXPANDED, LayoutMode.forWidth(840))
        assertEquals(LayoutMode.EXPANDED, LayoutMode.forWidth(1280))
    }

    @Test
    fun aPhoneInLandscapeIsMediumAndATabletIsExpanded() {
        // Fairphone 6 landscape is about 800 dp wide, a Pixel Tablet about 1280 dp
        assertEquals(LayoutMode.MEDIUM, LayoutMode.forWidth(800))
        assertEquals(LayoutMode.EXPANDED, LayoutMode.forWidth(1280))
    }

    @Test
    fun theSideColumnHoldingModulesHistoryAndScopesIsNarrowerOnMediumThanOnExpanded() {
        assertEquals(320, LayoutMode.controlColumnWidthDp(LayoutMode.COMPACT))
        assertEquals(320, LayoutMode.controlColumnWidthDp(LayoutMode.MEDIUM))
        assertEquals(380, LayoutMode.controlColumnWidthDp(LayoutMode.EXPANDED))
    }

    @Test
    fun theLandscapeMenuBarFitsOneIconButtonColumn() {
        // a 48 dp icon button plus padding: narrow enough to leave room for the modules column
        assertEquals(56, LayoutMode.MENU_BAR_DP)
        assertTrue(LayoutMode.MENU_BAR_DP < LayoutMode.MEDIUM_COLUMN_DP)
    }
}