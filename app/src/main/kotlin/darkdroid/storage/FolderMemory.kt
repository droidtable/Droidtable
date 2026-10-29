// SPDX-License-Identifier: GPL-3.0-or-later
package darkdroid.storage

import android.content.ContentResolver
import android.content.Context

/** Where the chosen photo folder is remembered between app starts. */
interface FolderStore {
    var tree: String?
}

class PrefsFolderStore(context: Context) : FolderStore {
    private val prefs = context.getSharedPreferences("darkdroid-lighttable", Context.MODE_PRIVATE)

    override var tree: String?
        get() = prefs.getString(KEY, null)
        set(value) {
            prefs.edit().apply { if (value == null) remove(KEY) else putString(KEY, value) }.apply()
        }

    private companion object {
        const val KEY = "photoFolderTree"
    }
}

/** Decides whether the remembered photo folder can be opened again without asking the user. */
object FolderMemory {
    /** The remembered tree URI if the system still holds a read and write grant for it, else `null`. */
    fun restorable(saved: String?, grantedTrees: Collection<String>): String? = saved?.takeIf { it in grantedTrees }

    /** The tree URIs the app holds a persisted read and write grant for. */
    fun grantedTrees(resolver: ContentResolver): List<String> =
        resolver.persistedUriPermissions.filter { it.isReadPermission && it.isWritePermission }.map { it.uri.toString() }
}