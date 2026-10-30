// SPDX-License-Identifier: GPL-3.0-or-later
package darkdroid.export

import darkdroid.engine.ExportOptions
import java.io.File
import java.io.IOException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PhotoExporterTest {
    @get:Rule
    val temp = TemporaryFolder()

    private class Stored(val bytes: ByteArray, val name: String, val format: ExportFormat, val mode: ConflictMode, val changedAt: Long)

    private var options: ExportOptions? = null
    private var stored: Stored? = null
    private var staging: File? = null

    private fun exporter(
        engine: suspend (File, ExportOptions) -> EngineExport = { file, given ->
            options = given
            staging = file
            file.writeBytes(byteArrayOf(1, 2, 3))
            EngineExport.Done("darktable_exported/IMG_1.tif")
        },
        target: ExportTarget = ExportTarget { file, name, format, mode, changedAt ->
            stored = Stored(file.readBytes(), name, format, mode, changedAt)
            ExportOutcome.Written(name, replaced = false)
        },
    ) = PhotoExporter(File(temp.root, "staging"), engine, target)

    @Test
    fun theEngineOutputIsStoredUnderTheExpandedName() = runTest {
        val settings = ExportSettings(format = ExportFormat.TIFF, conflict = ConflictMode.SKIP, maxWidth = 640)
        assertEquals("Exported to darktable_exported/IMG_1.tif", exporter().export(settings, changedAt = 42))
        assertEquals(settings.toOptions(), options)
        val written = stored!!
        assertEquals(listOf<Byte>(1, 2, 3), written.bytes.toList())
        assertEquals("darktable_exported/IMG_1.tif", written.name)
        assertEquals(ExportFormat.TIFF, written.format)
        assertEquals(ConflictMode.SKIP, written.mode)
        assertEquals(42L, written.changedAt)
        assertTrue(File(temp.root, "staging").list()!!.isEmpty())
    }

    @Test
    fun anEngineFailureStoresNothing() = runTest {
        val message = exporter(engine = { _, _ -> EngineExport.Failed("ENGINE_FAILED: no pixels") })
            .export(ExportSettings(), 0)
        assertEquals("Export failed: ENGINE_FAILED: no pixels", message)
        assertNull(stored)
        assertTrue(File(temp.root, "staging").list()!!.isEmpty())
    }

    @Test
    fun invalidSettingsNeverReachTheEngine() = runTest {
        val message = exporter(engine = { _, _ -> error("must not run") }).export(ExportSettings(pattern = ""), 0)
        assertEquals("The file name pattern is empty", message)
    }

    @Test
    fun aStorageFailureIsReportedAndTheStagingFileRemoved() = runTest {
        val message = exporter(target = { _, _, _, _, _ -> throw IOException("disk full") }).export(ExportSettings(), 0)
        assertEquals("Export failed: disk full", message)
        assertTrue(File(temp.root, "staging").list()!!.isEmpty())
    }

    @Test
    fun outcomesExplainThemselves() {
        assertEquals("Exported to a/IMG_1.jpg", ExportOutcome.Written("a/IMG_1.jpg", false).message)
        assertEquals("Exported to a/IMG_1.jpg (replaced)", ExportOutcome.Written("a/IMG_1.jpg", true).message)
        assertEquals("Skipped a/IMG_1.jpg: already exists", ExportOutcome.Skipped("a/IMG_1.jpg", "already exists").message)
    }
}
