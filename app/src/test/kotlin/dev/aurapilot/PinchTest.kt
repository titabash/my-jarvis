package dev.aurapilot

import org.junit.Assert.assertEquals
import org.junit.Test

class PinchTest {
    private fun count(vararg frames: Triple<Long, Float, Float>) = PinchDetector().let { d -> frames.count { (t, m, i) -> d.pinched(m, i, t) } }

    @Test fun aHeldPinchCountsOnce() =
        assertEquals(1, count(Triple(0L, 0.08f, 0.08f), Triple(100L, 0.01f, 0.05f), Triple(250L, 0.01f, 0.05f), Triple(900L, 0.012f, 0.05f)))
    @Test fun openingTheFingersAllowsTheNext() =
        assertEquals(2, count(Triple(0L, 0.01f, 0.05f), Triple(200L, 0.01f, 0.05f), Triple(300L, 0.06f, 0.07f), Triple(400L, 0.01f, 0.05f), Triple(600L, 0.01f, 0.05f)))
    @Test fun theSystemsIndexPinchAndAFistDoNothing() =
        assertEquals(0, count(Triple(0L, 0.05f, 0.005f), Triple(300L, 0.05f, 0.005f), Triple(600L, 0.012f, 0.013f), Triple(900L, 0.012f, 0.013f)))
    @Test fun aBriefTouchDoesNothing() =
        assertEquals(0, count(Triple(0L, 0.01f, 0.05f), Triple(50L, 0.01f, 0.05f), Triple(90L, 0.05f, 0.06f)))
}
