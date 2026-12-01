// SPDX-License-Identifier: GPL-3.0-or-later
package droidtable

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.lifecycle.ViewModelProvider
import droidtable.ui.DroidtableApp
import droidtable.ui.DarkroomViewModel

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        // the same instance the composable viewModel() in setContent returns (same store and default key)
        val model = ViewModelProvider(this)[DarkroomViewModel::class.java]
        setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                DroidtableApp(model)
            }
        }
        handleViewIntent(intent, model)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleViewIntent(intent, ViewModelProvider(this)[DarkroomViewModel::class.java])
    }

    /** "Open with" (Step 5): a RAW handed over by another app opens straight in the Darkroom. */
    private fun handleViewIntent(intent: Intent?, model: DarkroomViewModel) {
        if (intent?.action == Intent.ACTION_VIEW) {
            intent.data?.let { model.openExternal(it) }
        }
    }
}
