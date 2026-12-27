package dev.aurapilot

/** Meta's "Hey Muse" detector (scripts/build-wakeword.sh). It runs on the glasses only; one at a time, on one thread. */
class WakeWord(sensitivity: Int) : AutoCloseable {
    private val cutoff = CUTOFFS[sensitivity.coerceIn(CUTOFFS.indices)]
    private var handle = if (available) create(2) else 0L
    init { check(handle != 0L) { "the detector did not start" } }
    /** How much the last sound was like the wake word, 0 to 1. */
    var score = 0f
        private set

    /** True when the wake word just ended. Takes 16 kHz mono, at most 1600 samples a call. */
    fun heard(pcm: ShortArray, size: Int): Boolean {
        check(feed(handle, pcm, size) >= 0) { "the detector failed" }
        score = best()
        return score > cutoff
    }

    override fun close() { if (handle != 0L) destroy(handle); handle = 0 }

    private external fun create(sensitivity: Int): Long
    private external fun feed(handle: Long, pcm: ShortArray, size: Int): Int
    private external fun best(): Float
    private external fun destroy(handle: Long)

    companion object {
        /** Normal and high are Meta's; the last one wakes on much less, and more often by mistake. */
        val CUTOFFS = listOf(0.22f, 0.13f, 0.05f)
        /** The detector is not part of the source; without it the app works, only not by calling it. */
        val available = try { System.loadLibrary("muse_wakeword"); true } catch (_: UnsatisfiedLinkError) { false }
    }
}
