package dev.aurapilot

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ThingsTest {
    private fun s(label: String, score: Float, l: Float, t: Float, r: Float, b: Float) = Sighting(label, score, l, t, r, b)

    @Test fun `a place in a part becomes one in the picture`() {
        val p = Things.part(floatArrayOf(0.28f, 0.42f, 0.72f, 1f), s("cup", 0.5f, 0.5f, 0.5f, 0.75f, 0.75f))!!
        assertArrayEquals(floatArrayOf(0.5f, 0.71f, 0.61f, 0.855f), floatArrayOf(p.left, p.top, p.right, p.bottom), 1e-4f)
    }
    @Test fun `what a part cuts off is left to the others, but not at the picture's own edge`() {
        assertNull(Things.part(floatArrayOf(0.28f, 0f, 0.72f, 0.58f), s("cup", 0.5f, 0f, 0.2f, 0.3f, 0.4f)))
        assertEquals(0f, Things.part(floatArrayOf(0f, 0f, 0.44f, 0.58f), s("cup", 0.5f, 0f, 0.2f, 0.3f, 0.4f))!!.left)
    }
    @Test fun `each thing is kept once, and things without a sure name too`() {
        val cup = s("cup", 0.8f, 0.4f, 0.4f, 0.5f, 0.6f); val twice = s("bowl", 0.5f, 0.41f, 0.41f, 0.51f, 0.6f)
        val unknown = s("mouse", 0.2f, 0.7f, 0.4f, 0.8f, 0.5f); val part = s("clock", 0.2f, 0.42f, 0.45f, 0.45f, 0.5f)
        val wall = s("tv", 0.25f, 0f, 0f, 0.9f, 0.9f); val speck = s("ball", 0.3f, 0.1f, 0.1f, 0.12f, 0.12f)
        assertEquals(listOf(cup, unknown), Things.merged(listOf(unknown, twice, cup, part, wall, speck)))
    }
    @Test fun `the camera's empty space is cut off after the end mark`() {
        val jpeg = byteArrayOf(-1, -40, 1, 2, -1, -39)
        assertArrayEquals(jpeg, trimmed(jpeg + ByteArray(500)))
        assertArrayEquals(jpeg, trimmed(jpeg + byteArrayOf(7, 0, 9) + ByteArray(20)))
        assertArrayEquals(jpeg, trimmed(jpeg))
        assertArrayEquals(byteArrayOf(1, 2, 0), trimmed(byteArrayOf(1, 2, 0)))
    }
}
