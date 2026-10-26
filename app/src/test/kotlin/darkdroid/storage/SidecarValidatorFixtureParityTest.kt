// SPDX-License-Identifier: GPL-3.0-or-later
package darkdroid.storage

import java.io.File
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * Parity with the native writer on the private fixtures: the sidecars darktable itself
 * serialized in the latest host-adapter run (Step 4b) must pass this validator. Skipped when
 * the git-ignored `compatibility/local` tree is absent (CI, fresh clones).
 */
class SidecarValidatorFixtureParityTest {
    private val local = generateSequence(File("").absoluteFile) { it.parentFile }
        .map { File(it, "compatibility/local") }.firstOrNull { it.isDirectory }

    private fun latestRun(): File? = File(local, "host-adapter").listFiles { f ->
        f.isDirectory && File(f, "result.json").isFile
    }?.maxByOrNull { it.name }

    private val editCases = listOf(
        "exposure-native-edit-append", "local-contrast-native-edit-append",
        "canon-cr2-masks-7894-exposure-1", "canon-cr2-masks-7894-exposure-2",
        "canon-cr2-masks-8136-exposure-1", "canon-cr2-masks-8136-exposure-3",
    )

    private class Case(val opened: ByteArray, val staged: ByteArray, val initialized: ByteArray, val edit: SidecarEdit)

    private fun load(run: File, name: String): Case {
        val dir = File(run, name)
        val args = JSONObject(File(dir, "command.json").readText().trimStart('\uFEFF')).getJSONArray("arguments")
        val edit = SidecarEdit(
            args.getString(11), File(args.getString(12)).readBytes(), args.getString(13).toInt(),
        )
        return Case(
            File(args.getString(4)).readBytes(),
            File(dir, "sidecar-1.xmp").readBytes(),
            File(dir, "initialized-1.xmp").readBytes(),
            edit,
        )
    }

    private fun runOrSkip(): File {
        assumeTrue("private fixtures not present", local != null)
        return latestRun().also { assumeTrue("no host-adapter run", it != null) }!!
    }

    @Test
    fun nativeSavedEditsAreAccepted() {
        val run = runOrSkip()
        for (name in editCases) {
            val c = load(run, name)
            assertEquals(name, SidecarValidation.Accepted, SidecarValidator.validate(c.opened, c.staged, c.edit))
        }
    }

    @Test
    fun nativeInitializationSnapshotsAreAcceptedAsNoOps() {
        val run = runOrSkip()
        for (name in editCases) {
            val c = load(run, name)
            assertEquals(name, SidecarValidation.Accepted, SidecarValidator.validate(c.opened, c.initialized, null))
        }
    }

    @Test
    fun nativeSavedEditsAreRejectedWithoutOrWithTheWrongEdit() {
        val run = runOrSkip()
        for (name in editCases) {
            val c = load(run, name)
            assertTrue(name, SidecarValidator.validate(c.opened, c.staged, null) is SidecarValidation.Rejected)
            val wrong = SidecarEdit(c.edit.operation, ByteArray(c.edit.params.size) { 1 }, c.edit.priority)
            assertTrue(name, SidecarValidator.validate(c.opened, c.staged, wrong) is SidecarValidation.Rejected)
        }
    }
}
