// SPDX-License-Identifier: GPL-3.0-or-later
package darkdroid.storage

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class FolderMemoryTest {
    private val tree = "content://com.android.externalstorage.documents/tree/primary%3ADocuments%2FDarkdroid"

    @Test
    fun aRememberedFolderIsRestoredOnlyWhileTheGrantExists() {
        assertEquals(tree, FolderMemory.restorable(tree, listOf("content://other/tree/x", tree)))
        assertNull(FolderMemory.restorable(tree, listOf("content://other/tree/x")))
        assertNull(FolderMemory.restorable(tree, emptyList()))
        assertNull(FolderMemory.restorable(null, listOf(tree)))
    }

    @Test
    fun theFolderSurvivesANewStoreInstanceLikeAnAppRestart() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val first = PrefsFolderStore(context)
        first.tree = null
        assertNull(PrefsFolderStore(context).tree)
        first.tree = tree
        assertEquals(tree, PrefsFolderStore(context).tree)
        first.tree = null
        assertNull(PrefsFolderStore(context).tree)
    }

    @Test
    fun withoutPersistedGrantsNoFolderIsGranted() {
        val resolver = ApplicationProvider.getApplicationContext<Context>().contentResolver
        assertEquals(emptyList<String>(), FolderMemory.grantedTrees(resolver))
    }
}