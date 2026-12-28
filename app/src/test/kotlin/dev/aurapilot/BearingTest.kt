package dev.aurapilot

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BearingTest {
    @Test fun `a direction survives being turned into angles`() {
        for (v in listOf(floatArrayOf(0f, 0f, -1f), floatArrayOf(0.6f, 0f, -0.8f), floatArrayOf(0f, 0.6f, -0.8f), floatArrayOf(-0.48f, -0.6f, 0.64f))) {
            val (right, down) = Bearing.of(v[0], v[1], v[2])
            assertArrayEquals(v, Bearing.toward(right, down), 1e-5f)
        }
    }
    @Test fun `right and down are positive`() {
        val (right, down) = Bearing.of(0.1f, -0.1f, -1f)
        assertTrue(right > 0); assertTrue(down > 0)
        val ray = Bearing.ray(0.75f, 0.75f, 1.4f, 0.5625f)
        assertTrue(ray[0] > 0); assertTrue(ray[1] < 0)
    }
    @Test fun `there is no jump behind the wearer`() = assertEquals(3.2f, Bearing.near(3.2f - 2 * Math.PI.toFloat(), 3.1f), 1e-4f)
    @Test fun `only what the camera should see counts as in view`() {
        assertTrue(Bearing.inside(0.2f, 0.1f, -1f, 1.4f, 0.5625f))
        assertFalse(Bearing.inside(0.65f, 0f, -1f, 1.4f, 0.5625f)); assertFalse(Bearing.inside(0f, 0f, 1f, 1.4f, 0.5625f))
    }
}
