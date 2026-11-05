// SPDX-License-Identifier: GPL-3.0-or-later
package darkdroid.settings

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import darkdroid.engine.EngineProtocol
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class WorkflowTest {
    private val preferences = ApplicationProvider.getApplicationContext<Context>()
        .getSharedPreferences("settings-test", Context.MODE_PRIVATE)
    private val store = PreferencesAppSettingsStore(preferences)

    @Test
    fun theWorkflowsAreDarktablesInItsOrderAndTheEngineAcceptsThem() {
        assertEquals(EngineProtocol.WORKFLOWS, Workflow.entries.map { it.value })
        assertEquals(EngineProtocol.DEFAULT_WORKFLOW, Workflow.DEFAULT.value)
        assertEquals("scene-referred (sigmoid)", Workflow.DEFAULT.value)
    }

    @Test
    fun valuesAndShortNamesResolve() {
        Workflow.entries.forEach {
            assertEquals(it, Workflow.ofValue(it.value))
            assertEquals(it, Workflow.ofShortName(it.shortName))
        }
        assertNull(Workflow.ofValue("scene-referred"))
        assertNull(Workflow.ofValue(null))
        assertNull(Workflow.ofShortName("Filmic"))
    }

    @Test
    fun anEmptyStoreUsesDarktablesDefault() {
        assertEquals(Workflow.SIGMOID, store.workflow)
    }

    @Test
    fun theChosenWorkflowIsRemembered() {
        store.workflow = Workflow.DISPLAY_REFERRED
        assertEquals(Workflow.DISPLAY_REFERRED, PreferencesAppSettingsStore(preferences).workflow)
        store.workflow = Workflow.NONE
        assertEquals(Workflow.NONE, store.workflow)
    }

    @Test
    fun aDamagedValueFallsBackToTheDefault() {
        preferences.edit().putString("workflow", "scene-referred (bogus)").commit()
        assertEquals(Workflow.SIGMOID, store.workflow)
        preferences.edit().putInt("workflow", 3).commit()
        assertEquals(Workflow.SIGMOID, store.workflow)
    }

    @Test
    fun theModuleGroupIsRememberedAndADamagedValueIsForgotten() {
        assertNull(store.moduleGroup)
        store.moduleGroup = "correct"
        assertEquals("correct", PreferencesAppSettingsStore(preferences).moduleGroup)
        preferences.edit().putInt("moduleGroup", 2).commit()
        assertNull(store.moduleGroup)
    }
}