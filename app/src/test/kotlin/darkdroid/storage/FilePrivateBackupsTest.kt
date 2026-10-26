// SPDX-License-Identifier: GPL-3.0-or-later
package darkdroid.storage

import java.io.File
import java.io.IOException
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class FilePrivateBackupsTest {
    @get:Rule
    val temp = TemporaryFolder()

    private val directory get() = File(temp.root, "backups")
    private val backups get() = FilePrivateBackups(directory)

    @Test
    fun writesTheBackupAndLeavesNoPartialFile() {
        val reference = backups.write("IMG_1.CR2.xmp.darkdroid-bak-20260101T000000000Z", byteArrayOf(1, 2, 3))
        assertArrayEquals(byteArrayOf(1, 2, 3), File(reference).readBytes())
        assertEquals(listOf(File(reference).name), directory.list()!!.toList())
    }

    @Test
    fun sanitizesProviderControlledNames() {
        val reference = backups.write("../evil/na me?.xmp", byteArrayOf(1))
        assertEquals(directory.canonicalFile, File(reference).parentFile.canonicalFile)
        assertTrue(File(reference).name.matches(Regex("[A-Za-z0-9._-]+")))
    }

    @Test
    fun neverOverwritesAnExistingBackup() {
        backups.write("a.xmp", byteArrayOf(1))
        try {
            backups.write("a.xmp", byteArrayOf(2))
            throw AssertionError("expected IOException")
        } catch (expected: IOException) {
        }
        assertArrayEquals(byteArrayOf(1), File(directory, "a.xmp").readBytes())
    }

    @Test
    fun deletesOnlyInsideItsOwnDirectory() {
        val reference = backups.write("a.xmp", byteArrayOf(1))
        val outside = temp.newFile("outside.xmp")
        assertFalse(backups.delete(outside.path))
        assertTrue(outside.exists())
        assertTrue(backups.delete(reference))
        assertFalse(File(reference).exists())
        assertFalse(backups.delete(reference))
    }
}