package dev.aurapilot

import kotlin.math.sqrt
import org.junit.Assert.assertArrayEquals
import org.junit.Test

class RoomTest {
    private fun turn(q: FloatArray, v: FloatArray): FloatArray {
        val (x, y, z, w) = q.toList()
        fun cross(a: FloatArray, b: FloatArray) = floatArrayOf(a[1] * b[2] - a[2] * b[1], a[2] * b[0] - a[0] * b[2], a[0] * b[1] - a[1] * b[0])
        val u = floatArrayOf(x, y, z); val t = cross(u, v).map { it * 2 }.toFloatArray(); val c = cross(u, t)
        return FloatArray(3) { v[it] + w * t[it] + c[it] }
    }
    @Test fun `it faces along the gaze and stays level`() {
        for (d in listOf(floatArrayOf(0f, 0f, -1f), floatArrayOf(1f, 0f, 0f), floatArrayOf(0.3f, 0.5f, 0.6f), floatArrayOf(-0.7f, -0.4f, -0.2f))) {
            val n = sqrt(d.map { it * it }.sum()); val f = FloatArray(3) { d[it] / n }
            val q = upright(f[0], f[1], f[2])
            assertArrayEquals(f, turn(q, floatArrayOf(0f, 0f, -1f)), 1e-5f)
            assertArrayEquals(floatArrayOf(0f), floatArrayOf(turn(q, floatArrayOf(1f, 0f, 0f))[1]), 1e-5f)
        }
    }
}
