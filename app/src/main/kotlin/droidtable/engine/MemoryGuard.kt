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
 * Refuses an engine request when the phone cannot hold a decode. The engine peaks at 1.4 to 2.4 GiB
 * per photo (docs/native-engine.md, step 2i), reached while decoding; if the system runs out the
 * low-memory killer ends the engine without a message. The engine's own resident memory counts as
 * available, because a running engine releases it when it opens the next image.
 */
class MemoryGuard(private val probe: MemoryProbe, private val requiredBytes: Long = REQUIRED_BYTES) {

    /** Null when the request may run, otherwise the user-facing reason. */
    fun refusal(): String? {
        val now = probe.snapshot()
        val headroom = now.availableBytes - now.lowThresholdBytes + now.engineResidentBytes
        if (headroom >= requiredBytes) return null
        return "Not enough free memory for this photo: about ${gib(maxOf(headroom, 0))} available, " +
            "${gib(requiredBytes)} needed. Close other apps and try again."
    }

    private fun gib(bytes: Long) = String.format(java.util.Locale.ROOT, "%.1f GB", bytes / BYTES_PER_GIB)

    companion object {
        private const val BYTES_PER_GIB = 1024.0 * 1024.0 * 1024.0

        /** The highest measured peak (2.36 GiB, IMG_8136) plus a margin of about 6 percent. */
        const val REQUIRED_BYTES = 2_700_000_000L
    }
}
