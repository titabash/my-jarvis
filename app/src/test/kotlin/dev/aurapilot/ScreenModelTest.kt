package dev.aurapilot

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ScreenModelTest {
    private fun node(text: String, display: Int = 0, box: Box = Box(0, 0, 100, 40)) = UiText(display, 1, "app", text, box)

    @Test fun exactMatchWinsOverPartial() {
        val nodes = listOf(node("Battery saver"), node("battery"))
        assertEquals("battery", findTexts(nodes, "Battery").single().text)
    }

    @Test fun partialMatchIsUsedWhenNoExactMatch() =
        assertEquals("Battery saver", findTexts(listOf(node("Battery saver")), "battery").single().text)

    @Test fun emptyBoxesAndBlankQueriesNeverMatch() {
        assertTrue(findTexts(listOf(node("Battery", box = Box(5, 5, 5, 5))), "Battery").isEmpty())
        assertTrue(findTexts(listOf(node("Battery")), " ").isEmpty())
    }

    @Test fun matchKeepsItsDisplay() =
        assertEquals(7, findTexts(listOf(node("Other"), node("Battery", display = 7)), "Battery").single().displayId)

    @Test fun swipeDownTheListMovesTheFingerUpInsideTheBox() {
        val box = Box(100, 200, 500, 1200)
        val s = swipeIn(box, forward = true)
        assertEquals(300, s.x)
        assertTrue(s.fromY > s.toY)
        assertTrue(s.fromY in 201..1199 && s.toY in 201..1199)
        assertEquals(s.fromY, swipeIn(box, forward = false).toY)
    }

    @Test fun uniformPixelsAreReportedAsBlank() {
        assertTrue(isBlank(intArrayOf(-1, -1, -1)))
        assertTrue(!isBlank(intArrayOf(-1, 0, -1)))
        assertTrue(isBlank(intArrayOf()))
    }

    @Test fun everyEquallyGoodMatchIsReturnedSoTheCallerCanRefuseToGuess() =
        assertEquals(2, findTexts(listOf(node("Delete"), node("Delete"), node("Delete all")), "delete").size)

    private val front = Panel(0, 1, "app", active = true, box = Box(0, 32, 1363, 884))

    @Test fun gestureIsAllowedOnlyInsideTheFrontPanel() {
        assertNull(gestureBlocker(front, 600, 700, 200))
        assertNotNull(gestureBlocker(front.copy(active = false), 600, 700, 200))
        assertNotNull(gestureBlocker(front, 600, 700, 900))
        assertNotNull(gestureBlocker(front, 1363, 700))
        assertNotNull(gestureBlocker(null, 600, 700))
    }

    @Test fun appsAreFoundByIdThenNameThenPartOfTheName() {
        val apps = listOf(App("YouTube", "a.yt"), App("YouTube Music", "a.music"), App("設定", "a.settings"))
        assertEquals(listOf("a.yt"), findApps(apps, "youtube").map { it.pkg })
        assertEquals(listOf("a.music"), findApps(apps, "a.music").map { it.pkg })
        assertEquals(2, findApps(apps, "tube").size)
        assertTrue(findApps(apps, " ").isEmpty())
    }
}
