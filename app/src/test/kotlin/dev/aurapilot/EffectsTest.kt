package dev.aurapilot

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class EffectsTest {
    @Test fun aimsHaveRoomButStaySmall() {
        for (box in listOf(Box(0, 0, 4, 4), Box(10, 10, 300, 80), Box(0, 0, 1900, 1100)))
            assertTrue(effectMargin(Effects.Kind.PRESS, box) in 48..120)
    }
    @Test fun wholePanelsStayWithinTheirEdges() = listOf(Effects.Kind.READ, Effects.Kind.OPEN, Effects.Kind.SHOT, Effects.Kind.SCROLL)
        .forEach { assertEquals(0, effectMargin(it, Box(0, 0, 1900, 1100))) }
    /** Every press waits for it, so it has to stay short, and be over the control before the press. */
    @Test fun theWaitIsShort() = Effects.Kind.entries.forEach { assertTrue(it.lead <= 350 && it.lead < it.ms) }
}
