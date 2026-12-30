package dev.aurapilot

import org.junit.Assert.assertEquals
import org.junit.Test

class LookTest {
    @Test fun `the frame lies where the thing is in the picture`() {
        val m = spot(270f, 130f, 370f, 230f, 640f, 360f, 1_280f)
        assertEquals(0f, m.x, 0.01f); assertEquals(0f, m.y, 0.01f); assertEquals(216f, m.w, 0.01f); assertEquals(216f, m.h, 0.01f)
        val s = spot(0f, 0f, 320f, 180f, 640f, 360f, 1_280f)
        assertEquals(-320f, s.x, 0.01f); assertEquals(-180f, s.y, 0.01f)
    }
    @Test fun `the bubble stays in view beside the thing`() {
        assertEquals(366f, beside(850f, 1_050f, 950f, 430f, 54f), 0.01f) // left of it
        assertEquals(814f, beside(560f, 760f, 950f, 430f, 54f), 0.01f) // no room on the left
        assertEquals(340f, beside(600f, 1_350f, 950f, 430f, 54f), 0.01f) // too large: over its edge
    }
    @Test fun `the thing in the middle is meant and the others keep their names`() {
        val cup = "カップ" to Spot(10f, 0f, 120f, 120f); val screen = "画面" to Spot(0f, 0f, 700f, 400f)
        val book = "本" to Spot(400f, 100f, 100f, 60f); val again = "ノート" to Spot(402f, 101f, 104f, 60f)
        assertEquals(Finds(cup.second, listOf(screen, book)), sorted(listOf(screen, cup, book, again)))
        assertEquals(Finds(null, listOf(book)), sorted(listOf(book)))
    }
    @Test fun `a short first sentence is the title`() = assertEquals("モンステラ" to "葉が大きい植物です。", titled("モンステラです。葉が大きい植物です。"))
    @Test fun `a long first sentence is not`() = "これは熱帯アメリカ原産で葉に切れ込みがある大きな観葉植物です。".let { assertEquals(null to it, titled(it)) }
    @Test fun `a name alone is all title`() = assertEquals("マグカップ" to "", titled("マグカップ"))
    @Test fun `English answers get a title too`() {
        assertEquals("Monstera" to "It has large leaves.", titled("This is a Monstera. It has large leaves."))
        assertEquals("Mug" to "", titled("It’s a mug."))
        assertEquals("Python 3.14 book" to "Good for beginners.", titled("Python 3.14 book. Good for beginners."))
    }
}
