// SPDX-License-Identifier: GPL-3.0-or-later
package droidtable.storage

import java.io.File
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * Re-roots a path recorded in a fixture's command.json at the current `compatibility/local` tree. The
 * fixtures were recorded when the repo lived at another absolute location (pre-rename), so the recorded
 * paths are stale; only the part from `compatibility/local` onward is meaningful. Paths outside the
 * tree (engine install dirs) are returned unchanged.
 */
internal fun fixturePath(local: File, recorded: String): File {
    val norm = recorded.replace('/', '\\')
    val marker = "\\compatibility\\local\\"
    val idx = norm.indexOf(marker, ignoreCase = true)
    if (idx < 0) return File(recorded)
    return File(local, norm.substring(idx + marker.length).replace('\\', File.separatorChar))
}

/**
 * The Kotlin module reader and parameter layouts against the private fixtures: for the six 4b edit
 * cases the instance read from the opened sidecar must equal the original params of the
 * native probe, and the session's edit must equal the probe except for the one edited float.
 * Skipped when the git-ignored `compatibility/local` tree is absent.
 */
class EditSessionFixtureParityTest {
    private val local = generateSequence(File("").absoluteFile) { it.parentFile }
        .map { File(it, "compatibility/local") }.firstOrNull { it.isDirectory }

    private val cases = listOf(
        "exposure-native-edit-append", "local-contrast-native-edit-append",
        "canon-cr2-masks-7894-exposure-1", "canon-cr2-masks-7894-exposure-2",
        "canon-cr2-masks-8136-exposure-1", "canon-cr2-masks-8136-exposure-3",
    )

    @Test
    fun sessionsReproduceTheNativeProbesOnRealSidecars() {
        assumeTrue("private fixtures not present", local != null)
        val root = local!!
        val run = File(root, "host-adapter").listFiles { f -> f.isDirectory && File(f, "result.json").isFile }
            ?.maxByOrNull { it.name }
        assumeTrue("no host-adapter run", run != null)
        for (name in cases) {
            val args = JSONObject(File(run, "$name/command.json").readText().trimStart('\uFEFF')).getJSONArray("arguments")
            val operation = args.getString(11)
            val priority = args.getString(13).toInt()
            val probe = fixturePath(root, args.getString(12)).readBytes()
            val original = fixturePath(root, args.getString(12) + ".original").readBytes()
            val xmp = fixturePath(root, args.getString(4)).readBytes()

            val instance = SidecarModules.activeInstance(xmp, operation, priority)!!
            assertArrayEquals(name, original, instance.params)

            val session = EditSession(openedOf(xmp))
            val outcome = if (operation == "exposure") session.adjustExposure(0.5f, priority)
            else session.adjustLocalContrastDetail(0.2f, priority)
            assertEquals(name, EditOutcome.APPLIED, outcome)
            val edit = session.edit!!
            assertEquals(probe.size, edit.params.size)
            val field = if (operation == "exposure") ModuleLayouts.EXPOSURE else ModuleLayouts.LOCAL_CONTRAST_DETAIL
            for (i in probe.indices) {
                if (i in field.offset until field.offset + 4) continue
                assertEquals("$name byte $i", probe[i], edit.params[i])
            }
            assertEquals(name, ModuleLayouts.read(field, probe), ModuleLayouts.read(field, edit.params), 1e-6f)
            assertTrue(name, !edit.params.contentEquals(original))
        }
    }
}