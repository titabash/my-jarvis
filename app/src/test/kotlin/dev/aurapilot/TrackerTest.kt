package dev.aurapilot

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TrackerTest {
    private fun cup(x: Float = 0.4f, score: Float = 0.8f, label: String = "cup") = Sighting(label, score, x, 0.4f, x + 0.1f, 0.6f)

    @Test fun `shows a thing only when it was seen twice`() {
        val tracker = Tracker()
        assertTrue(tracker.update(listOf(cup()), 0).isEmpty())
        assertEquals(listOf("cup"), tracker.update(listOf(cup()), 60).map { it.sighting.label })
    }

    @Test fun `follows a moving thing and drops it a moment after it is gone`() {
        val tracker = Tracker()
        val ids = (0..5).flatMap { tracker.update(listOf(cup(0.4f + it * 0.02f)), it * 60L) }.map { it.id }.toSet()
        assertEquals(1, ids.size)
        assertEquals(1, tracker.update(emptyList(), 400).size)
        assertTrue(tracker.update(emptyList(), 300 + Tracker.KEEP_MS).isEmpty())
    }

    @Test fun `keeps the first name when a similar one scores a little higher`() {
        val tracker = Tracker()
        tracker.update(listOf(cup()), 0); tracker.update(listOf(cup()), 60)
        assertEquals(listOf("cup"), tracker.update(listOf(cup(label = "bowl", score = 0.85f), cup(score = 0.8f)), 120).map { it.sighting.label })
    }

    @Test fun `two of the same kind stay two`() {
        val tracker = Tracker()
        tracker.update(listOf(cup(0.1f), cup(0.7f)), 0)
        assertEquals(2, tracker.update(listOf(cup(0.7f), cup(0.1f)), 60).map { it.id }.toSet().size)
    }

    @Test fun `what is out of view stays, and goes when it is missing in view`() {
        val tracker = Tracker()
        tracker.update(listOf(cup()), 0); tracker.update(listOf(cup()), 60)
        assertEquals(1, tracker.update(emptyList(), 9_000) { false }.size)
        assertEquals(1, tracker.update(emptyList(), 9_100).size)
        assertTrue(tracker.update(emptyList(), 9_100 + Tracker.KEEP_MS).isEmpty())
    }
}
