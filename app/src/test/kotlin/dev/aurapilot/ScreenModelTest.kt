package dev.aurapilot

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ScreenModelTest {
    @Test fun `showing what is on the right moves the finger left, inside the box`() {
        val box = Box(100, 50, 900, 450)
        val s = swipeIn(box, Way.RIGHT)
        assertTrue(s.toX < s.fromX && s.fromY == s.toY)
        for (way in Way.entries) swipeIn(box, way).let { assertTrue(box.contains(it.fromX, it.fromY) && box.contains(it.toX, it.toY)) }
        assertEquals(s.fromX, swipeIn(box, Way.LEFT).toX)
    }
    @Test fun `a system panel touched last is not in front of the focused app`() {
        assertEquals(false, inFront(focused = false, active = true, anyFocused = true))
        assertTrue(inFront(focused = true, active = false, anyFocused = true))
        assertTrue(inFront(focused = false, active = true, anyFocused = false))
    }
    @Test fun `a place in percent lies in the panel, also at its edges`() {
        val box = Box(0, 32, 1_000, 832)
        assertEquals(500 to 432, pointIn(box, 50.0, 50.0))
        for ((x, y) in listOf(pointIn(box, 0.0, 0.0), pointIn(box, 100.0, 100.0), pointIn(box, -5.0, 300.0))) assertTrue(box.contains(x, y))
    }
    @Test fun `what lies at a place is known by its texts, not by those of the whole panel`() {
        val panel = Panel(0, 7, "a", true, Box(0, 0, 1_000, 800))
        val nodes = listOf(UiText(0, 7, "a", "Slide to pay", Box(100, 100, 500, 200)), UiText(0, 7, "a", "Everything", Box(0, 0, 1_000, 800)), UiText(0, 8, "b", "Other panel", Box(100, 100, 500, 200)))
        assertEquals(listOf("Slide to pay"), textsAt(nodes, panel, 150, 150))
        assertEquals(emptyList<String>(), textsAt(nodes, panel, 900, 700))
    }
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
        val s = swipeIn(box, Way.DOWN)
        assertEquals(300, s.fromX)
        assertTrue(s.fromY > s.toY)
        assertTrue(s.fromY in 201..1199 && s.toY in 201..1199)
        assertEquals(s.fromY, swipeIn(box, Way.UP).toY)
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

    @Test fun theOperatedPanelComesIntoViewFromBehindAnother() {
        fun panel(id: Int, pkg: String, front: Boolean = false) = Panel(0, id, pkg, front, Box(0, 0, 100, 100))
        val apps = setOf("web", "video")
        val web = panel(1, "web"); val video = panel(2, "video", front = true)
        assertEquals(listOf("web"), intoView(listOf(web, video), web, apps))
        assertEquals(listOf("web", "video"), intoView(listOf(web, video), video, apps))
        assertEquals(emptyList<String>(), intoView(listOf(video, panel(3, "system")), video, apps))
        assertEquals(null, intoView(listOf(web, panel(4, "web"), video), web, apps))
        assertEquals(null, intoView(listOf(panel(3, "system"), web), panel(3, "system"), apps))
    }
}
