// SPDX-License-Identifier: GPL-3.0-or-later
package darkdroid.storage

import java.io.File
import java.io.IOException

/** [PrivateBackups] in an app-private directory; used when the provider refuses a sibling file. */
class FilePrivateBackups(private val directory: File) : PrivateBackups {
    override fun write(backupName: String, data: ByteArray): String {
        // Names come from the sidecar's display name, which a provider controls.
        val safe = backupName.replace(Regex("[^A-Za-z0-9._-]"), "_").take(180)
        if (!directory.isDirectory && !directory.mkdirs()) throw IOException("Cannot create backup directory $directory")
        val target = File(directory, safe)
        if (target.exists()) throw IOException("Backup $target already exists")
        val partial = File(directory, "$safe.partial")
        try {
            partial.outputStream().use { it.write(data); it.fd.sync() }
            if (!partial.renameTo(target)) throw IOException("Cannot finish backup $target")
        } finally {
            partial.delete()
        }
        return target.path
    }

    override fun delete(reference: String): Boolean {
        val file = File(reference)
        return file.parentFile?.canonicalFile == directory.canonicalFile && file.delete()
    }
}