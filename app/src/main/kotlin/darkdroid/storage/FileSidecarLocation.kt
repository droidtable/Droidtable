// SPDX-License-Identifier: GPL-3.0-or-later
package darkdroid.storage

import java.io.File
import java.io.FileOutputStream
import java.io.IOException

/**
 * [SidecarLocation] on a plain file, for app-owned directories and the debug harness. Like the
 * provider-backed location it publishes with a truncating write and never relies on rename.
 */
class FileSidecarLocation(private val file: File) : SidecarLocation {
    override val name: String get() = file.name

    override fun stat(): SidecarStat? = if (file.isFile) SidecarStat(file.length(), file.lastModified()) else null

    override fun read(): ByteArray = file.readBytes()

    override fun overwrite(data: ByteArray) {
        FileOutputStream(file, false).use {
            it.write(data)
            it.flush()
            it.fd.sync()
        }
    }

    override fun create(data: ByteArray) {
        if (!file.createNewFile()) throw IOException("${file.name} already exists")
        FileOutputStream(file).use {
            it.write(data)
            it.fd.sync()
        }
    }

    override fun delete(): Boolean = file.delete()

    override fun createSibling(siblingName: String, data: ByteArray) {
        val sibling = File(file.parentFile, siblingName)
        if (sibling.exists()) throw IOException("$siblingName already exists")
        FileOutputStream(sibling).use {
            it.write(data)
            it.fd.sync()
        }
    }

    override fun deleteSibling(siblingName: String): Boolean = File(file.parentFile, siblingName).delete()
}