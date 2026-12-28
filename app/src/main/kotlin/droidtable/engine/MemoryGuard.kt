// SPDX-License-Identifier: GPL-3.0-or-later
package droidtable.engine

/** Memory numbers of the moment, in bytes. */
data class MemorySnapshot(
    /** Memory the system can hand out without killing apps (ActivityManager.MemoryInfo.availMem). */
    val availableBytes: Long,
    /** Level below which the system counts memory as low (MemoryInfo.threshold). */
    val lowThresholdBytes: Long,
    /** Resident memory of the running engine process, 0 when none runs. */
    val engineResidentBytes: Long,
)

/** Reads the current [MemorySnapshot]; the Android implementation is in [EngineClient]. */
fun interface MemoryProbe {
    fun snapshot(): MemorySnapshot
}

/**
 * What the app does when free memory is below what the largest measured render needs (Settings > "Memory limit").
 * [HARD] refuses the request; [SOFT] runs it and only tells the user, accepting that the system may stop the engine
 * (the request then fails with the system's reason; no file is changed).
 */
enum class MemoryLimit(val value: String, val label: String, val description: String) {
    HARD("hard", "Refuse when memory is low", "Safe: a photo is not processed until enough memory is free."),
    SOFT(
        "soft", "Only warn when memory is low",
        "Processing runs anyway. If memory runs out, Android may stop the engine and that render fails; " +
            "no file is changed.",
    ),
    ;

    companion object {
        val DEFAULT = HARD

        fun ofValue(value: String?): MemoryLimit? = entries.firstOrNull { it.value == value }
    }
}

/** The guard's answer for one engine request. */
sealed interface MemoryDecision {
    data object Run : MemoryDecision

    /** Soft limit: run, and show [message] (once per low-memory episode). */
    data class Warn(val message: String) : MemoryDecision

    /** Hard limit: do not run; [message] is the user-facing reason. */
    data class Refuse(val message: String) : MemoryDecision
}

/**
 * Checks an engine request against free memory. A render peaks at 1.4 to 2.4 GiB per photo (docs/native-engine.md,
 * step 2i), reached while decoding and processing; if the system runs out, the low-memory killer ends the engine
 * without a message. The engine's own resident memory counts as available, because a running engine releases it when
 * it opens the next image. With [limit] [MemoryLimit.HARD] a short request is refused; with [MemoryLimit.SOFT] it runs
 * and the first short request of a low-memory episode carries a warning (later ones run silently until enough memory
 * was free again), so the many preview renders of an edit do not repeat it. Thread-safe.
 */
class MemoryGuard(
    private val probe: MemoryProbe,
    private val requiredBytes: Long = REQUIRED_BYTES,
    private val limit: () -> MemoryLimit = { MemoryLimit.DEFAULT },
) {
    private var warned = false

    @Synchronized
    fun decide(): MemoryDecision {
        val now = probe.snapshot()
        val headroom = now.availableBytes - now.lowThresholdBytes + now.engineResidentBytes
        if (headroom >= requiredBytes) {
            warned = false
            return MemoryDecision.Run
        }
        val available = gib(maxOf(headroom, 0))
        return when (limit()) {
            MemoryLimit.HARD -> MemoryDecision.Refuse(
                "Not enough free memory for this photo: about $available available, ${gib(requiredBytes)} needed. " +
                    "Close other apps and try again, or switch the memory limit to \"warn only\" in the settings.",
            )
            MemoryLimit.SOFT -> if (warned) MemoryDecision.Run else {
                warned = true
                MemoryDecision.Warn(
                    "Low memory: about $available free, ${gib(requiredBytes)} recommended. Processing continues; " +
                        "if memory runs out, Android may stop the engine and the render fails. Closing other apps helps.",
                )
            }
        }
    }

    private fun gib(bytes: Long) = String.format(java.util.Locale.ROOT, "%.1f GB", bytes / BYTES_PER_GIB)

    companion object {
        private const val BYTES_PER_GIB = 1024.0 * 1024.0 * 1024.0

        /** The highest measured peak (2.36 GiB, IMG_8136) plus a margin of about 6 percent. */
        const val REQUIRED_BYTES = 2_700_000_000L

        /**
         * Whether a request of [kind] (EngineClient's request kinds) needs the guard. Requests that never run the
         * pixel pipeline skip it: the embedded preview reads only the file's own JPEG, and a sidecar write imports the
         * RAW and writes XMP (default sidecar of IMG_8136, the largest render peak: 0.29 GiB, Fairphone 6, 2026-12-28).
         */
        fun isGuarded(kind: String, embeddedPreview: Boolean = false): Boolean = when (kind) {
            "writeSidecar" -> false
            "render" -> !embeddedPreview
            else -> true
        }
    }
}