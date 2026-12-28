// SPDX-License-Identifier: GPL-3.0-or-later
package droidtable.settings

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import droidtable.engine.MemoryLimit
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Settings > "Memory limit": the stored choice, its default and damaged values. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class MemoryLimitSettingTest {
    private val preferences = ApplicationProvider.getApplicationContext<Context>()
        .getSharedPreferences("memory-test", Context.MODE_PRIVATE)
    private val store = PreferencesAppSettingsStore(preferences)

    @Test
    fun theHardLimitIsTheDefaultAndTheChoiceIsRemembered() {
        assertEquals(MemoryLimit.HARD, store.memoryLimit)
        store.memoryLimit = MemoryLimit.SOFT
        assertEquals(MemoryLimit.SOFT, PreferencesAppSettingsStore(preferences).memoryLimit)
    }

    @Test
    fun aDamagedValueFallsBackToTheHardLimit() {
        preferences.edit().putString("memoryLimit", "nonsense").commit()
        assertEquals(MemoryLimit.HARD, store.memoryLimit)
        preferences.edit().putInt("memoryLimit", 1).commit()
        assertEquals(MemoryLimit.HARD, store.memoryLimit)
    }
}