package dev.aurapilot

import kotlin.math.tan
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class HeadTurnTest {
    /** The display's axes are right, up and back; turning right is a negative turn around up. */
    private fun rightBy(degrees: Double) = Turn.around(0f, -Math.toRadians(degrees).toFloat(), 0f)
    private fun upBy(degrees: Double) = Turn.around(Math.toRadians(degrees).toFloat(), 0f, 0f)

    @Test fun `a thing slides left when the head turns right`() {
        val (x, y) = turned(Turn.NONE, rightBy(10.0), 0f, 0f)!!
        assertEquals(-tan(Math.toRadians(10.0)).toFloat() * DISPLAY_FOCAL, x, 0.5f); assertEquals(0f, y, 0.01f)
    }
    @Test fun `a thing slides down when the head turns up`() = assertEquals(tan(Math.toRadians(5.0)).toFloat() * DISPLAY_FOCAL, turned(Turn.NONE, upBy(5.0), 0f, 0f)!!.second, 0.5f)
    @Test fun `nothing moves while the head is still`() {
        val (x, y) = turned(rightBy(33.0), rightBy(33.0), 120f, -80f)!!
        assertEquals(120f, x, 0.01f); assertEquals(-80f, y, 0.01f)
    }
    @Test fun `a thing behind is nowhere`() = assertNull(turned(Turn.NONE, rightBy(120.0), 0f, 0f))
    @Test fun `what was learned about the sensor can be stored`() = assertEquals(Mounting.AURA, Mounting.of(Mounting.AURA.words()))
}
