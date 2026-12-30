package dev.aurapilot

/** Pixel bounds on one logical display. */
data class Box(val left: Int, val top: Int, val right: Int, val bottom: Int) {
    val centerX get() = (left + right) / 2
    val centerY get() = (top + bottom) / 2
    val area get() = maxOf(0, right - left).toLong() * maxOf(0, bottom - top)
    fun contains(x: Int, y: Int) = x in left until right && y in top until bottom
}

data class UiText(val displayId: Int, val windowId: Int, val pkg: String, val text: String, val box: Box)

data class Swipe(val fromX: Int, val fromY: Int, val toX: Int, val toY: Int)

/** Where the content to show lies: DOWN shows what is further down, so the finger moves up. */
enum class Way { DOWN, UP, RIGHT, LEFT }

/** One window; Android XR stacks panels that look apart in the room on the same coordinates. */
data class Panel(val displayId: Int, val id: Int, val pkg: String, val active: Boolean, val box: Box)

/**
 * The apps to bring to the front, in order, so that the Aura carries [target] into the wearer's view: it does that when an open
 * app comes to the front from behind another one and is out of view. Empty when no other app is there to come from behind, null
 * when it is better left alone. [apps] are the packages that can be brought to the front.
 */
fun intoView(panels: List<Panel>, target: Panel, apps: Set<String>): List<String>? {
    if (target.pkg !in apps || panels.count { it.pkg == target.pkg } > 1) return null // which of its panels would come is open
    if (!target.active) return listOf(target.pkg)
    val other = panels.firstOrNull { it.pkg != target.pkg && it.pkg in apps } ?: return emptyList()
    return listOf(other.pkg, target.pkg)
}

/** Exact matches, or partial ones when nothing matches exactly. */
fun findTexts(nodes: List<UiText>, query: String): List<UiText> {
    if (query.isBlank()) return emptyList()
    val visible = nodes.filter { it.box.area > 0 }
    return visible.filter { it.text.equals(query, ignoreCase = true) }
        .ifEmpty { visible.filter { it.text.contains(query, ignoreCase = true) } }
}

data class App(val name: String, val pkg: String)

/** The apps a name can mean: a package or exact name first, else every name containing it. */
fun findApps(apps: List<App>, query: String): List<App> {
    val wanted = query.trim()
    if (wanted.isEmpty()) return emptyList()
    return apps.filter { it.pkg == wanted }
        .ifEmpty { apps.filter { it.name.equals(wanted, ignoreCase = true) } }
        .ifEmpty { apps.filter { it.name.contains(wanted, ignoreCase = true) } }
}

/**
 * Why a coordinate gesture must not be sent, or null. A gesture lands on whatever panel is in front, and Android
 * still reports success, so only the front panel may receive one.
 */
fun gestureBlocker(target: Panel?, x: Int, vararg ys: Int): String? = when {
    target == null -> "the panel is gone"
    !target.active -> "the panel is behind another one, so a gesture would hit the wrong app"
    ys.any { !target.box.contains(x, it) } -> "the point is outside the panel"
    else -> null
}

/** A finger's way across the middle half of a box that shows what lies [way]. */
fun swipeIn(box: Box, way: Way): Swipe {
    val width = box.right - box.left
    val height = box.bottom - box.top
    val (x, y) = box.centerX to box.centerY
    return when (way) {
        Way.DOWN -> Swipe(x, box.top + height * 3 / 4, x, box.top + height / 4)
        Way.UP -> Swipe(x, box.top + height / 4, x, box.top + height * 3 / 4)
        Way.RIGHT -> Swipe(box.left + width * 3 / 4, y, box.left + width / 4, y)
        Way.LEFT -> Swipe(box.left + width / 4, y, box.left + width * 3 / 4, y)
    }
}

/** Which windows a touch reaches first: the one with the input focus, or, when none has it, the one last touched. */
fun inFront(focused: Boolean, active: Boolean, anyFocused: Boolean) = if (anyFocused) focused else active

/** A place given in percent of a panel's width and height, as seen in its picture; always inside the panel. */
fun pointIn(box: Box, x: Double, y: Double): Pair<Int, Int> =
    (box.left + (box.right - box.left) * x / 100).toInt().coerceIn(box.left + 1, box.right - 2) to (box.top + (box.bottom - box.top) * y / 100).toInt().coerceIn(box.top + 1, box.bottom - 2)

/** What a press at ([x], [y]) concerns: the texts of the controls there, but not of whole areas of a panel. */
fun textsAt(nodes: List<UiText>, panel: Panel, x: Int, y: Int): List<String> =
    nodes.filter { it.windowId == panel.id && it.text.isNotBlank() && it.box.contains(x, y) && it.box.area * 3 < panel.box.area }.map { it.text }

/** A capture whose sampled pixels are all the same carries no picture. */
fun isBlank(sampledPixels: IntArray): Boolean = sampledPixels.all { it == sampledPixels[0] }
