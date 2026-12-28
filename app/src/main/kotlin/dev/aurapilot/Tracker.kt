package dev.aurapilot

/** One thing found in one picture. Places are fractions of the picture. */
data class Sighting(val label: String, val score: Float, val left: Float, val top: Float, val right: Float, val bottom: Float) {
    private val area get() = maxOf(0f, right - left) * maxOf(0f, bottom - top)
    fun overlap(other: Sighting): Float {
        val both = maxOf(0f, minOf(right, other.right) - maxOf(left, other.left)) * maxOf(0f, minOf(bottom, other.bottom) - maxOf(top, other.top))
        return if (both <= 0) 0f else both / (area + other.area - both)
    }
    fun near(other: Sighting): Boolean {
        val dx = (left + right - other.left - other.right) / 2; val dy = (top + bottom - other.top - other.bottom) / 2
        return kotlin.math.abs(dx) < (right - left + other.right - other.left) / 3 && kotlin.math.abs(dy) < (bottom - top + other.bottom - other.top) / 3
    }
}

/** A thing seen over several pictures. [since] is when it was first shown. */
data class Track(val id: Int, val sighting: Sighting, val since: Long, val seen: Long, val hits: Int)

/** Turns the finds of single pictures, which flicker, into things that stay. */
class Tracker(private val most: Int = MOST) {
    private var tracks = emptyList<Track>()
    private var next = 1

    /** What to show after the picture taken at [now]. What the picture could not show, by [visible], stays as it is. */
    fun update(found: List<Sighting>, now: Long, visible: (Sighting) -> Boolean = { true }): List<Track> {
        val left = tracks.toMutableList()
        val result = mutableListOf<Track>()
        val kept = mutableListOf<Sighting>()
        // A name already shown wins over a new one for the same place, so names do not alternate.
        fun known(s: Sighting) = tracks.filter { it.sighting.label == s.label && it.sighting.near(s) }.maxByOrNull { it.sighting.overlap(s) }
        for (sighting in found.sortedByDescending { it.score + if (known(it) != null) KNOWN_BONUS else 0f }) {
            if (kept.any { it.overlap(sighting) > SAME_PLACE }) continue
            kept += sighting
            val old = left.filter { it.sighting.label == sighting.label && it.sighting.near(sighting) }.maxByOrNull { it.sighting.overlap(sighting) }
            if (old == null) result += Track(next++, sighting, now, now, 1)
            else {
                left -= old
                val hits = old.hits + 1
                result += old.copy(sighting = blend(old.sighting, sighting), seen = now, hits = hits, since = if (hits == SHOWN_AFTER) now else old.since)
            }
        }
        result += left.filter { it.hits >= SHOWN_AFTER }.map { if (visible(it.sighting)) it else it.copy(seen = now) }.filter { now - it.seen < KEEP_MS }
        tracks = result
        return result.filter { it.hits >= SHOWN_AFTER }.sortedByDescending { it.sighting.score }.take(most).sortedBy { it.id }
    }

    private fun blend(a: Sighting, b: Sighting): Sighting {
        fun mix(x: Float, y: Float) = x + (y - x) * 0.6f
        return Sighting(b.label, a.score + (b.score - a.score) * 0.3f, mix(a.left, b.left), mix(a.top, b.top), mix(a.right, b.right), mix(a.bottom, b.bottom))
    }

    companion object {
        const val SHOWN_AFTER = 2
        const val KEEP_MS = 500L
        const val MOST = 6
        private const val SAME_PLACE = 0.6f
        private const val KNOWN_BONUS = 0.15f
    }
}

/**
 * Where the camera's picture lies on the display: [span] display pixels for its full width, and a shift.
 * XREAL publishes no calibration, so the default is worked out from the lens data and is corrected by eye.
 */
data class ScanFit(val span: Float = DISPLAY_FOCAL / 0.74f, val dx: Float = 0f, val dy: Float = 0f)
