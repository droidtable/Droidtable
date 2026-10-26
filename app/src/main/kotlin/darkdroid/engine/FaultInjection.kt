// SPDX-License-Identifier: GPL-3.0-or-later
package darkdroid.engine

import android.os.Process
import java.io.File

/**
 * Debug-only: a file `<engine root>/fault.txt` containing `<stage>:<kind>` makes the engine process
 * misbehave once at that stage. Stages: initialize, stage, open, edit, render (or write for a sidecar request), deliver. Kinds: `kill`
 * (SIGKILL, like the low-memory killer or a native crash), `exit` (exit status 1, like darktable's
 * fatal exits) and `hang` (never returns, to exercise the client timeout). The file is deleted before the
 * fault fires, so the restarted engine process works normally. Only used when the app is debuggable.
 */
class FileFaultInjector(private val file: File) : FaultInjector {
    override fun at(stage: String) {
        val text = try {
            file.readText().trim()
        } catch (_: Exception) {
            return
        }
        val parts = text.split(':')
        if (parts.firstOrNull() != stage) return
        file.delete()
        when (parts.getOrElse(1) { "kill" }) {
            "exit" -> Runtime.getRuntime().halt(1)
            "hang" -> Thread.sleep(Long.MAX_VALUE)
            else -> Process.killProcess(Process.myPid())
        }
    }
}
