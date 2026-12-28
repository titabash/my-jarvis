package dev.aurapilot

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OutlineTest {
    private val w = 160; private val h = 90
    private fun disc(x: Int, y: Int, r: Int) = BooleanArray(w * h) { val dx = it % w - x; val dy = it / w - y; dx * dx + dy * dy <= r * r }
    private fun or(a: BooleanArray, b: BooleanArray) = BooleanArray(a.size) { a[it] || b[it] }
    private fun xs(p: FloatArray) = p.filterIndexed { i, _ -> i % 2 == 0 }

    @Test fun `it goes around the thing that is meant only`() {
        val p = Outline.around(or(disc(80, 45, 20), disc(140, 45, 10)), w, h, 80, 45)!!
        assertEquals(60f / w, xs(p).min(), 0.015f); assertEquals(101f / w, xs(p).max(), 0.015f)
    }
    @Test fun `a hole does not matter`() {
        val hole = disc(80, 45, 10); val ring = disc(80, 45, 25).mapIndexed { i, b -> b && !hole[i] }.toBooleanArray()
        assertEquals(55f / w, xs(Outline.around(ring, w, h, 80, 34)!!).min(), 0.015f)
    }
    @Test fun `a thing at the picture's edge has a line too`() = assertNotNull(Outline.around(disc(0, 45, 20), w, h, 3, 45))
    @Test fun `specks, the background and nothing have none`() {
        assertNull(Outline.around(disc(80, 45, 1), w, h, 80, 45))
        assertNull(Outline.around(BooleanArray(w * h) { true }, w, h, 80, 45))
        assertNull(Outline.around(disc(20, 20, 8), w, h, 120, 70))
    }
    @Test fun `a compact shape is clean, one with deep bays or cut off on two sides is not`() {
        assertTrue(Outline.clean(Outline.around(disc(80, 45, 20), w, h, 80, 45)!!))
        assertTrue(Outline.clean(Outline.around(disc(2, 45, 20), w, h, 3, 45)!!))
        assertFalse(Outline.clean(Outline.around(disc(0, 0, 40), w, h, 5, 5)!!))
        val star = or(BooleanArray(w * h) { it % w in 40..120 && it / w in 40..50 }, BooleanArray(w * h) { it % w in 75..85 && it / w in 10..80 })
        assertFalse(Outline.clean(Outline.around(star, w, h, 80, 45)!!))
        assertTrue(Outline.tidy(Outline.around(disc(80, 45, 20), w, h, 80, 45)!!) > Outline.tidy(Outline.around(star, w, h, 80, 45)!!))
        assertTrue(Outline.tidy(Outline.around(star, w, h, 80, 45)!!) > 0f)
    }
}
