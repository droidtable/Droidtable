// SPDX-License-Identifier: GPL-3.0-or-later
package droidtable.storage

import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * Desktop interop for issue #6: sidecars written by [SidecarLabels] are read by darktable 5.6.2's own darktable-cli,
 * which names its export by darktable's `$(STARS)` and `$(LABELS)` variables. Needs the owner's local darktable build
 * (`droidtable-build\install`, or `DROIDTABLE_BUILD`) and the private fixture `docs/IMG_8136.CR2`; skipped elsewhere.
 */
class DesktopLabelsInteropTest {
    private val repo = generateSequence(File("").absoluteFile) { it.parentFile }.firstOrNull { File(it, "docs/IMG_8136.CR2.xmp").isFile }
    private val build = System.getenv("DROIDTABLE_BUILD")?.let(::File) ?: repo?.parentFile?.parentFile?.let { File(it, "droidtable-build") }
    private val cli = build?.let { File(it, "install/bin/darktable-cli.exe") }

    /** darktable-cli's reading of [sidecar] as "stars_labels". */
    private fun desktopReads(sidecar: ByteArray): String {
        val work = Files.createTempDirectory("ddlabels").toFile()
        try {
            File(repo, "docs/IMG_8136.CR2").copyTo(File(work, "IMG.CR2"))
            File(work, "in.xmp").writeBytes(sidecar)
            val process = ProcessBuilder(
                cli!!.path, "IMG.CR2", "in.xmp", "out/\$(STARS)_\$(LABELS)", "--out-ext", "jpg", "--width", "64", "--height", "64",
                "--apply-custom-presets", "false", "--core", "--disable-opencl", "--library", ":memory:", "--configdir", "cfg",
                "--cachedir", "cache", "--tmpdir", "tmp", "--conf", "opencl=false", "--conf", "write_sidecar_files=never",
            ).directory(work).redirectErrorStream(true).redirectOutput(File(work, "cli.log"))
            val path = "${File(build, "install/bin")};${File(build, "msys64/ucrt64/bin")};${System.getenv("PATH")}"
            process.environment()["PATH"] = path
            assertEquals(0, process.start().waitFor())
            val outputs = File(work, "out").listFiles().orEmpty().map { it.nameWithoutExtension }
            assertEquals(1, outputs.size)
            return outputs[0]
        } finally {
            work.deleteRecursively()
        }
    }

    @Test
    fun darktableReadsTheWrittenRatingAndColorLabels() {
        assumeTrue(repo != null && cli?.isFile == true && File(repo, "docs/IMG_8136.CR2").isFile)
        val original = File(repo, "docs/IMG_8136.CR2.xmp").readBytes()
        val colored = SidecarLabels.write(original, PhotoLabels(4, setOf(ColorLabel.PURPLE, ColorLabel.GREEN)))
        assertEquals("4_green,purple", desktopReads(colored))
        assertEquals("-1_", desktopReads(SidecarLabels.write(colored, PhotoLabels(PhotoLabels.REJECTED))))
        // a foreign xmp:Label (another application's) is replaced by a color change, so darktable sees the new labels
        val foreign = String(original, Charsets.UTF_8).replaceFirst("xmp:Rating=", "xmp:Label=\"Yellow\" xmp:Rating=").toByteArray()
        assertEquals("0_yellow", desktopReads(foreign))
        assertEquals("2_blue", desktopReads(SidecarLabels.write(foreign, PhotoLabels(2, setOf(ColorLabel.BLUE)))))
    }
}
