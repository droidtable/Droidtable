// SPDX-License-Identifier: GPL-3.0-or-later
package droidtable.diagnostics

import android.app.ActivityManager
import android.app.Application
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.content.FileProvider
import droidtable.engine.AndroidAssetSource
import droidtable.ui.AboutLoader
import java.io.File

/**
 * The process-wide [DiagnosticsLog]. [init] runs in [DroidtableApplication]; until then (and in JVM tests) recording does nothing.
 * Compose and Android calls here cannot run as JVM tests; the log and the report they use are tested in DiagnosticsTest.
 */
object Diagnostics {
    @Volatile private var log: DiagnosticsLog? = null

    fun init(context: Context) {
        log = DiagnosticsLog(File(context.filesDir, "diagnostics/diagnostics.log"))
    }

    fun record(event: String, detail: String = "") {
        log?.add(event, detail)
    }

    /** Writes the report into the cache and offers it to the share sheet; the user decides where it goes. */
    fun share(context: Context) {
        val app = context.applicationContext
        val memory = ActivityManager.MemoryInfo().also { app.getSystemService(ActivityManager::class.java)?.getMemoryInfo(it) }
        val version = runCatching { app.packageManager.getPackageInfo(app.packageName, 0).versionName }.getOrNull() ?: ""
        val about = AboutLoader.load(AndroidAssetSource(app.assets), version)
        val text = DiagnosticsReport.build(
            DiagnosticsInfo(
                appVersion = version, engineVersion = about.engineVersion, darktableVersion = about.darktableVersion,
                androidRelease = Build.VERSION.RELEASE, sdk = Build.VERSION.SDK_INT,
                device = "${Build.MANUFACTURER} ${Build.MODEL}", totalRamBytes = memory.totalMem, availableRamBytes = memory.availMem,
            ),
            log?.tail() ?: "",
        )
        val file = File(app.cacheDir, "diagnostics/droidtable-diagnostics.txt").apply { parentFile?.mkdirs() }
        file.writeText(text)
        val uri = FileProvider.getUriForFile(app, "${app.packageName}.diagnostics", file)
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, "Droidtable diagnostics")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(Intent.createChooser(send, "Share diagnostics").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }
}

/** Starts the diagnostics log and records uncaught crashes of the UI process before the system ends it. */
class DroidtableApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        // The engine runs in its own process (:engine) and would write the same file.
        if (getProcessName() != packageName) return
        Diagnostics.init(this)
        Diagnostics.record("start", "Android ${Build.VERSION.RELEASE}")
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            Diagnostics.record("crash", "${thread.name}: ${error.stackTraceToString().take(1500)}")
            previous?.uncaughtException(thread, error)
        }
    }
}
