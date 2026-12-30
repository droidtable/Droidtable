package droidtable.storage

import java.io.File
import kotlin.system.exitProcess

/**
 * Host entry point for tools/Test-HostPasteHistory.ps1 (issue #7): applies [SidecarModules.pasteHistory] to two
 * sidecar files on the JVM, so the host can prove that desktop darktable loads the pasted sidecar pixel-identically.
 * Run via the `runPasteHistoryHost` Gradle task:
 *
 *   ./gradlew :app:runPasteHistoryHost -PpSource=a.xmp -PpDest=b.xmp -PpMode=OVERWRITE -PpOut=out.xmp
 *
 * Exit code 2 with "NULL" means the source had no history to paste (the app shows an error instead).
 */
fun main(args: Array<String>) {
    require(args.size == 4) { "usage: <source.xmp> <dest.xmp> <OVERWRITE|APPEND> <out.xmp>" }
    val source = File(args[0]).readBytes()
    val dest = File(args[1]).readBytes()
    val mode = PasteMode.valueOf(args[2].uppercase())
    val out = SidecarModules.pasteHistory(source, dest, mode) ?: run {
        println("NULL")
        exitProcess(2)
    }
    File(args[3]).writeBytes(out)
    println("OK ${out.size}")
}
