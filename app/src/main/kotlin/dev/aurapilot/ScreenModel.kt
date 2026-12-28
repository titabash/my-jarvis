package dev.aurapilot

/** Pixel bounds on one logical display. */
data class Box(val left: Int, val top: Int, val right: Int, val bottom: Int) {
    val centerX get() = (left + right) / 2
    val centerY get() = (top + bottom) / 2
    val area get() = maxOf(0, right - left).toLong() * maxOf(0, bottom - top)
    fun contains(x: Int, y: Int) = x in left until right && y in top until bottom
}

data class UiText(val displayId: Int, val windowId: Int, val pkg: String, val text: String, val box: Box)

data class Swipe(val x: Int, val fromY: Int, val toY: Int)

/** One window; Android XR stacks panels that look apart in the room on the same coordinates. */
data class Panel(val displayId: Int, val id: Int, val pkg: String, val active: Boolean, val box: Box)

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

/** [forward] shows later content, so the finger moves up. */
fun swipeIn(box: Box, forward: Boolean): Swipe {
    val height = box.bottom - box.top
    val low = box.top + height * 3 / 4
    val high = box.top + height / 4
    return if (forward) Swipe(box.centerX, low, high) else Swipe(box.centerX, high, low)
}

/** A place given in percent of a panel's width and height, as seen in its picture; always inside the panel. */
fun pointIn(box: Box, x: Double, y: Double): Pair<Int, Int> =
    (box.left + (box.right - box.left) * x / 100).toInt().coerceIn(box.left + 1, box.right - 2) to (box.top + (box.bottom - box.top) * y / 100).toInt().coerceIn(box.top + 1, box.bottom - 2)

/** What a press at ([x], [y]) concerns: the texts of the controls there, but not of whole areas of a panel. */
fun textsAt(nodes: List<UiText>, panel: Panel, x: Int, y: Int): List<String> =
    nodes.filter { it.windowId == panel.id && it.text.isNotBlank() && it.box.contains(x, y) && it.box.area * 3 < panel.box.area }.map { it.text }

/** A capture whose sampled pixels are all the same carries no picture. */
fun isBlank(sampledPixels: IntArray): Boolean = sampledPixels.all { it == sampledPixels[0] }
