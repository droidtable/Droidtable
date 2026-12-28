// SPDX-License-Identifier: GPL-3.0-or-later
package droidtable.engine

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.IBinder
import android.os.Process
import android.os.RemoteException
import droidtable.diagnostics.Diagnostics
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

/**
 * UI-process side of the engine contract. Loads no native code. Every request gets exactly one
 * [EngineResult]: the engine's, or `worker-died` / `timeout` / `unavailable` made here when the
 * engine process dies, hangs or cannot be bound. After a death or a timeout the next request
 * starts a fresh engine process.
 */
class EngineClient(
    context: Context,
    guard: MemoryGuard? = null,
    memoryLimit: () -> MemoryLimit = { MemoryLimit.DEFAULT },
) {
    private val app = context.applicationContext
    private val memoryGuard = guard ?: MemoryGuard(::memorySnapshot, limit = memoryLimit)

    /**
     * Called with the user-facing text when the soft memory limit lets a request run with too little free memory
     * (once per low-memory episode, see [MemoryGuard]). Runs on the calling thread of the request.
     */
    @Volatile var onMemoryWarning: ((String) -> Unit)? = null
    private val lock = Any()
    private var service: IEngineService? = null
    private var bound = false
    @Volatile private var enginePid = 0
    private val pending = LinkedHashMap<String, CompletableFuture<EngineResult>>()
    private val waitingForConnection = ArrayList<(IEngineService) -> Unit>()
    private val timers = Executors.newSingleThreadScheduledExecutor { Thread(it, "engine-timeout").apply { isDaemon = true } }
    private val exitInfoLookups = Executors.newSingleThreadExecutor { Thread(it, "engine-exit-info").apply { isDaemon = true } }

    private val callback = object : IEngineCallback.Stub() {
        override fun onResult(result: EngineResult?) {
            val received = result ?: return
            val future = synchronized(lock) { pending.remove(received.requestId) }
            future?.complete(received)
        }
    }

    private val deathRecipient = IBinder.DeathRecipient { onEngineGone("The engine process died") }

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName, binder: IBinder) {
            val connected = IEngineService.Stub.asInterface(binder)
            val queued: List<(IEngineService) -> Unit>
            synchronized(lock) {
                try {
                    binder.linkToDeath(deathRecipient, 0)
                } catch (e: RemoteException) {
                    // The process is already gone; the death path below reports it.
                }
                enginePid = try {
                    connected.processId
                } catch (e: RemoteException) {
                    0
                }
                service = connected
                queued = ArrayList(waitingForConnection)
                waitingForConnection.clear()
            }
            queued.forEach { it(connected) }
        }

        override fun onServiceDisconnected(name: ComponentName) = onEngineGone("The engine process stopped")

        override fun onBindingDied(name: ComponentName) = onEngineGone("The engine binding died")

        override fun onNullBinding(name: ComponentName) = onEngineGone("The engine service refused the binding")
    }

    /**
     * Sends [request]. The descriptors in it must stay open until the returned future completes
     * (a request waiting for the engine process still holds them); close them afterwards.
     * A request that takes longer than [timeoutMillis] completes with `timeout` and the engine
     * process is ended, so a hung engine cannot block later requests.
     */
    fun render(request: RenderRequest, timeoutMillis: Long = DEFAULT_TIMEOUT_MILLIS): CompletableFuture<EngineResult> =
        submit("render", request.requestId, timeoutMillis, MemoryGuard.isGuarded("render", request.embeddedPreview)) {
            it.render(request, callback)
        }

    /**
     * Applies the request's edit in the engine and delivers the candidate sidecar into the request's
     * output descriptor. Same descriptor, timeout and death rules as [render]; the engine never touches
     * the original sidecar.
     */
    fun writeSidecar(request: SidecarRequest, timeoutMillis: Long = DEFAULT_TIMEOUT_MILLIS): CompletableFuture<EngineResult> =
        submit("writeSidecar", request.requestId, timeoutMillis) { it.writeSidecar(request, callback) }

    /**
     * Exports the request's RAW into its output descriptor; the result's `outputName` is the expanded file name.
     * Same descriptor, timeout and death rules as [render].
     */
    fun exportImage(request: ExportRequest, timeoutMillis: Long = DEFAULT_TIMEOUT_MILLIS): CompletableFuture<EngineResult> =
        submit("export", request.requestId, timeoutMillis) { it.exportImage(request, callback) }

    /**
     * Session info without an output file: the result's `lensFound`/`lensParams` carry the lens correction
     * defaults of the open image. Same descriptor, timeout and death rules as [render].
     */
    fun sessionInfo(request: InfoRequest, timeoutMillis: Long = DEFAULT_TIMEOUT_MILLIS): CompletableFuture<EngineResult> =
        submit("sessionInfo", request.requestId, timeoutMillis) { it.sessionInfo(request, callback) }

    private fun submit(
        kind: String,
        requestId: String,
        timeoutMillis: Long,
        guarded: Boolean = MemoryGuard.isGuarded(kind),
        call: (IEngineService) -> Unit,
    ): CompletableFuture<EngineResult> {
        val future = CompletableFuture<EngineResult>()
        val startedAt = System.nanoTime()
        // Only failures are logged; a successful request is routine and would bury them.
        future.whenComplete { result, _ ->
            if (result != null && result.outcome != EngineOutcome.SUCCESS && result.outcome != EngineOutcome.NO_CHANGES) {
                Diagnostics.record(
                    "request-failed",
                    "$kind ${result.outcome} after ${(System.nanoTime() - startedAt) / 1_000_000} ms " +
                        "status=${result.status} stage=${result.stage} code=${result.nativeCode} ${result.message}",
                )
            }
        }
        when (val decision = if (guarded) memoryGuard.decide() else MemoryDecision.Run) {
            is MemoryDecision.Refuse -> {
                future.complete(failure(requestId, EngineOutcome.LOW_MEMORY, decision.message))
                return future
            }
            is MemoryDecision.Warn -> {
                Diagnostics.record("memory-warning", "$kind ${decision.message}")
                onMemoryWarning?.invoke(decision.message)
            }
            MemoryDecision.Run -> Unit
        }
        val connected: IEngineService?
        val send: (IEngineService) -> Unit = { target ->
            try {
                call(target)
            } catch (e: RemoteException) {
                onEngineGone("The engine process is not reachable")
            }
        }
        synchronized(lock) {
            if (pending.containsKey(requestId)) {
                future.complete(failure(requestId, EngineOutcome.INVALID_REQUEST, "Request id is already active"))
                return future
            }
            pending[requestId] = future
            connected = service
            if (connected == null) {
                waitingForConnection += send
                if (!bound) {
                    bound = app.bindService(
                        Intent(app, EngineService::class.java), connection, Context.BIND_AUTO_CREATE,
                    )
                    if (!bound) {
                        failAll(EngineOutcome.UNAVAILABLE, "The engine service cannot be bound")
                    }
                }
            }
        }
        val timer: ScheduledFuture<*> = timers.schedule({ onTimeout(requestId, timeoutMillis) }, timeoutMillis, TimeUnit.MILLISECONDS)
        future.whenComplete { _, _ -> timer.cancel(false) }
        connected?.let { send(it) }
        return future
    }

    /** Releases the binding. Pending requests fail with `unavailable`. */
    fun close() {
        synchronized(lock) {
            failAll(EngineOutcome.UNAVAILABLE, "The engine client was closed")
            service?.asBinder()?.unlinkToDeath(deathRecipient, 0)
            service = null
            if (bound) app.unbindService(connection)
            bound = false
        }
        timers.shutdownNow()
        exitInfoLookups.shutdown()
    }

    /**
     * Gives up on the request: it completes with cancelled and the engine process is ended, because
     * a running native render cannot be interrupted. The next request starts a new engine process.
     * Does nothing if the request is already complete.
     */
    fun cancel(requestId: String) =
        endRequest(requestId, EngineOutcome.CANCELLED, "The request was cancelled and the engine was ended")

    private fun onTimeout(id: String, timeoutMillis: Long) =
        endRequest(id, EngineOutcome.TIMEOUT, "The engine did not answer within ${timeoutMillis / 1000} s and was ended")

    private fun endRequest(id: String, outcome: String, message: String) {
        val future = synchronized(lock) { pending.remove(id) } ?: return
        val pid = enginePid
        future.complete(failure(id, outcome, message))
        // Same uid, so the app may end its own engine process; the next request starts a new one.
        if (pid > 0) Process.killProcess(pid)
    }

    private fun onEngineGone(reason: String) {
        val pid = enginePid
        val failed = synchronized(lock) {
            service?.asBinder()?.unlinkToDeath(deathRecipient, 0)
            service = null
            takePending()
        }
        if (failed.isEmpty()) return
        // The system records why the process ended shortly after it died.
        exitInfoLookups.execute {
            val detail = exitDetail(pid)
            failed.forEach { it.value.complete(failure(it.key, EngineOutcome.WORKER_DIED, reason + detail)) }
        }
    }

    private fun exitDetail(pid: Int): String {
        if (pid <= 0) return ""
        val manager = app.getSystemService(ActivityManager::class.java) ?: return ""
        repeat(10) {
            val info = try {
                manager.getHistoricalProcessExitReasons(app.packageName, pid, 1).firstOrNull()
            } catch (_: Exception) {
                null
            }
            if (info != null) return " (" + describe(info) + ")"
            Thread.sleep(100)
        }
        return ""
    }

    private fun describe(info: ApplicationExitInfo): String {
        val reason = when (info.reason) {
            ApplicationExitInfo.REASON_EXIT_SELF -> "exited by itself with status ${info.status}"
            ApplicationExitInfo.REASON_SIGNALED -> "killed by signal ${info.status}"
            ApplicationExitInfo.REASON_LOW_MEMORY -> "killed by the system because memory was low"
            ApplicationExitInfo.REASON_CRASH_NATIVE -> "native crash, signal ${info.status}"
            ApplicationExitInfo.REASON_CRASH -> "Java crash"
            ApplicationExitInfo.REASON_ANR -> "not responding"
            ApplicationExitInfo.REASON_USER_REQUESTED -> "stopped by the user"
            else -> "exit reason ${info.reason}"
        }
        return if (info.description.isNullOrEmpty()) reason else "$reason: ${info.description}"
    }

    private fun takePending(): List<Map.Entry<String, CompletableFuture<EngineResult>>> = synchronized(lock) {
        val copy = ArrayList(pending.entries.map { java.util.AbstractMap.SimpleEntry(it.key, it.value) })
        pending.clear()
        waitingForConnection.clear()
        copy
    }

    private fun failAll(outcome: String, message: String) {
        takePending().forEach { it.value.complete(failure(it.key, outcome, message)) }
    }

    private fun memorySnapshot(): MemorySnapshot {
        val info = ActivityManager.MemoryInfo()
        app.getSystemService(ActivityManager::class.java)?.getMemoryInfo(info)
        return MemorySnapshot(info.availMem, info.threshold, residentBytes(enginePid))
    }

    private fun residentBytes(pid: Int): Long {
        if (pid <= 0) return 0
        return try {
            java.io.File("/proc/$pid/status").useLines { lines ->
                lines.firstOrNull { it.startsWith("VmRSS:") }?.filter { it.isDigit() }?.toLongOrNull()?.times(1024) ?: 0
            }
        } catch (_: java.io.IOException) {
            0
        }
    }

    private fun failure(id: String, outcome: String, message: String) = EngineResult().apply {
        protocolVersion = EngineProtocol.VERSION
        requestId = id
        this.outcome = outcome
        this.message = message
    }

    companion object {
        /** Preview and full-size renders take up to about two minutes on the slowest measured case. */
        const val DEFAULT_TIMEOUT_MILLIS = 5 * 60 * 1000L
    }
}
