// SPDX-License-Identifier: GPL-3.0-or-later
package darkdroid.ui

import androidx.compose.material3.IconToggleButtonColors
import androidx.compose.ui.graphics.Color
import org.junit.Assert.assertEquals
import org.junit.Test

class ToggleButtonColorsTest {
    private val base = IconToggleButtonColors(
        containerColor = Color.Red,
        contentColor = Color.Green,
        disabledContainerColor = Color.Blue,
        disabledContentColor = Color.Yellow,
        checkedContainerColor = Color.Magenta,
        checkedContentColor = Color.Cyan,
    )

    @Test
    fun uncheckedContainerBecomesTransparent() {
        assertEquals(Color.Transparent, base.withTransparentUncheckedContainer().containerColor)
    }

    @Test
    fun checkedAndOtherStatesStayUntouched() {
        val out = base.withTransparentUncheckedContainer()
        assertEquals(Color.Magenta, out.checkedContainerColor)
        assertEquals(Color.Cyan, out.checkedContentColor)
        assertEquals(Color.Green, out.contentColor)
        assertEquals(Color.Blue, out.disabledContainerColor)
        assertEquals(Color.Yellow, out.disabledContentColor)
    }
}
