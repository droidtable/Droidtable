// SPDX-License-Identifier: GPL-3.0-or-later
package com.michaeljakubec.darkdroid.engine

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.IBinder
import android.os.RemoteException
import java.util.concurrent.CompletableFuture

/**
 * UI-process side of the engine contract. Loads no native code. Every request gets exactly one
 * [EngineResult]: the engine's, or `worker-died` / `unavailable` made here when the engine
 * process dies or cannot be bound. After a death the next request starts a fresh process.
 */
class EngineClient(context: Context) {
    private val app = context.applicationContext
    private val lock = Any()
    private var service: IEngineService? = null
    private var bound = false
    private val pending = LinkedHashMap<String, CompletableFuture<EngineResult>>()
    private val waitingForConnection = ArrayList<RenderRequest>()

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
            val queued: List<RenderRequest>
            synchronized(lock) {
                try {
                    binder.linkToDeath(deathRecipient, 0)
                } catch (e: RemoteException) {
                    // The process is already gone; the death path below reports it.
                }
                service = connected
                queued = ArrayList(waitingForConnection)
                waitingForConnection.clear()
            }
            queued.forEach { send(connected, it) }
        }

        override fun onServiceDisconnected(name: ComponentName) = onEngineGone("The engine process stopped")

        override fun onBindingDied(name: ComponentName) = onEngineGone("The engine binding died")

        override fun onNullBinding(name: ComponentName) = onEngineGone("The engine service refused the binding")
    }

    /**
     * Sends [request]. The descriptors in it must stay open until the returned future completes
     * (a request waiting for the engine process still holds them); close them afterwards.
     */
    fun render(request: RenderRequest): CompletableFuture<EngineResult> {
        val future = CompletableFuture<EngineResult>()
        val connected: IEngineService?
        synchronized(lock) {
            if (pending.containsKey(request.requestId)) {
                future.complete(failure(request.requestId, EngineOutcome.INVALID_REQUEST, "Request id is already active"))
                return future
            }
            pending[request.requestId] = future
            connected = service
            if (connected == null) {
                waitingForConnection += request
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
        connected?.let { send(it, request) }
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
    }

    private fun send(target: IEngineService, request: RenderRequest) {
        try {
            target.render(request, callback)
        } catch (e: RemoteException) {
            onEngineGone("The engine process is not reachable")
        }
    }

    private fun onEngineGone(reason: String) {
        synchronized(lock) {
            service?.asBinder()?.unlinkToDeath(deathRecipient, 0)
            service = null
            failAll(EngineOutcome.WORKER_DIED, reason)
        }
    }

    private fun failAll(outcome: String, message: String) {
        val failed = synchronized(lock) {
            val copy = ArrayList(pending.entries)
            pending.clear()
            waitingForConnection.clear()
            copy
        }
        failed.forEach { it.value.complete(failure(it.key, outcome, message)) }
    }

    private fun failure(id: String, outcome: String, message: String) = EngineResult().apply {
        protocolVersion = EngineProtocol.VERSION
        requestId = id
        this.outcome = outcome
        this.message = message
    }
}
