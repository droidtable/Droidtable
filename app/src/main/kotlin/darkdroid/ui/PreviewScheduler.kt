// SPDX-License-Identifier: GPL-3.0-or-later
package darkdroid.ui

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Renders the preview automatically after edits. Changes are coalesced: the first change waits [delayMillis] so a
 * burst of slider events becomes one render, and changes made while a render runs cause exactly one more render of
 * the latest state when it finishes. A running render is never interrupted: cancelling an engine request ends the
 * engine process, which would also drop its open image.
 *
 * Not thread-safe: call [request] and [stop] from the thread of [scope] (the main thread in the app).
 */
class PreviewScheduler(
    private val scope: CoroutineScope,
    private val delayMillis: Long = DEFAULT_DELAY_MILLIS,
    private val render: suspend () -> Unit,
) {
    private var pending = false
    private var job: Job? = null

    /** True while a render is waiting or running. */
    val active: Boolean get() = job?.isActive == true

    fun request() {
        pending = true
        if (job?.isActive != true) job = scope.launch { drain() }
    }

    /** Drops pending work, for example when the photo is closed. */
    fun stop() {
        pending = false
        job?.cancel()
        job = null
    }

    private suspend fun drain() {
        while (pending) {
            delay(delayMillis)
            pending = false
            render()
        }
    }

    companion object {
        const val DEFAULT_DELAY_MILLIS = 80L
    }
}