package dev.aurapilot

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Path
import android.graphics.Rect
import android.hardware.display.DisplayManager
import android.os.SystemClock
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import java.io.File
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import org.json.JSONArray
import org.json.JSONObject

/**
 * Reads and operates every logical display, because Android XR may not put app panels on the default one.
 * Commands block; call them from a worker thread.
 */
class PilotService : AccessibilityService() {
    private class Node(val ui: UiText, val info: AccessibilityNodeInfo)

    override fun onServiceConnected() {
        // The node cache is only refreshed by events this service does not subscribe to, so reads would go stale.
        setCacheEnabled(false)
        current = this
        // Android starts this service after a restart or an update, so everything the user left on comes back with it.
        Muse.get(this).resume()
        registerReceiver(screenOn, android.content.IntentFilter(Intent.ACTION_SCREEN_ON).apply { addAction(Intent.ACTION_SCREEN_OFF) })
        badge = Badge(this).also { it.open() }
        Muse.get(this).watchers += senses
        senses()
        accessibilityButtonController.registerAccessibilityButtonCallback(shortcut)
    }
    /** Android's own accessibility shortcut, volume up and down held together, once the user has given it to this app. */
    private val shortcut = object : android.accessibilityservice.AccessibilityButtonController.AccessibilityButtonCallback() {
        override fun onClicked(controller: android.accessibilityservice.AccessibilityButtonController) {
            Muse.get(this@PilotService).called("shortcut")
        }
    }
    private val screenOn = object : android.content.BroadcastReceiver() {
        override fun onReceive(context: android.content.Context, intent: Intent) {
            if (intent.action == Intent.ACTION_SCREEN_ON) Muse.get(context).nudge() else kotlin.concurrent.thread(name = "scan-end") { scan.stop(); look.close(); show.close() }
        }
    }
    private var badge: Badge? = null
    val effects by lazy { Effects(this) }
    val scan by lazy { Scan(this) }
    val look by lazy { Look(this) }
    val show by lazy { Show(this) }
    /** A short line below the core. */
    fun caption(text: String) { badge?.caption(text) }
    private var pinch: Pinch? = null
    private val senses: () -> Unit = { mainExecutor.execute(::syncPinch) }
    private fun syncPinch() {
        val muse = Muse.get(this)
        val wanted = current === this && muse.pinchWanted && checkSelfPermission(HAND_TRACKING) == android.content.pm.PackageManager.PERMISSION_GRANTED
        if (wanted && pinch == null) pinch = Pinch(this) { muse.pinched() }.also { it.open() }
        if (!wanted) { pinch?.close(); pinch = null }
    }
    override fun onAccessibilityEvent(event: AccessibilityEvent) = Unit
    override fun onInterrupt() = Unit
    override fun onDestroy() {
        if (current === this) { current = null; Muse.get(this).stop() }
        Muse.get(this).watchers -= senses
        accessibilityButtonController.unregisterAccessibilityButtonCallback(shortcut)
        runCatching { unregisterReceiver(screenOn) }
        badge?.close()
        effects.close()
        look.close()
        show.close()
        kotlin.concurrent.thread(name = "scan-end") { scan.stop() }
        pinch?.close()
        pinch = null
        super.onDestroy()
    }

    /** Windows are listed even when they expose no nodes: that is how an unreadable XR scene shows up. */
    fun read(): JSONObject {
        val windows = JSONArray()
        val all = windowsOnAllDisplays
        for (i in 0 until all.size()) for (window in all.valueAt(i)) {
            val root = window.root
            val texts = JSONArray()
            root?.let { collect(all.keyAt(i), window.id, it) }.orEmpty()
                .filter { it.ui.text.isNotBlank() }
                .forEach { texts.put(JSONObject().put("text", it.ui.text).put("box", it.ui.box.json())) }
            windows.put(JSONObject()
                .put("display", all.keyAt(i)).put("window", window.id).put("type", window.type)
                .put("active", window.isActive).put("title", window.title?.toString())
                .put("package", root?.packageName?.toString()).put("readable", root != null)
                .put("box", Rect().also(window::getBoundsInScreen).box().json()).put("texts", texts))
        }
        val displays = JSONArray()
        getSystemService(DisplayManager::class.java).displays.forEach {
            displays.put(JSONObject().put("id", it.displayId).put("name", it.name)
                .put("width", it.mode.physicalWidth).put("height", it.mode.physicalHeight))
        }
        return JSONObject().put("ok", windows.length() > 0).put("displays", displays).put("windows", windows)
    }

    /**
     * Presses the control showing [query]. Several different controls with the same text are refused unless [index]
     * picks one, and [veto] can refuse the control found, from every text on it.
     */
    fun tap(
        query: String, pkg: String?, gesture: Boolean, panel: Int? = null, index: Int? = null,
        veto: (List<String>) -> String? = { null },
    ): JSONObject {
        val nodes = nodes(pkg, panel)
        val byUi = nodes.associateBy { it.ui }
        val targets = findTexts(nodes.map { it.ui }, query).map { byUi.getValue(it) }
            .distinctBy { it.ui.windowId to (clickable(it.info) ?: it.info) }
        if (targets.isEmpty()) return failure("text not found: $query")
        if (index == null && targets.size > 1) return failure("${targets.size} controls match; pass index")
            .put("matches", JSONArray(targets.map { JSONObject().put("text", it.ui.text).put("box", it.ui.box.json()) }))
        val target = targets.getOrNull(index ?: 0) ?: return failure("index is out of range")
        val control = clickable(target.info)
        val texts = collect(target.ui.displayId, target.ui.windowId, control ?: target.info).map { it.ui.text }
        veto(texts + target.ui.text)?.let { spotlight(Effects.Kind.ASK, target, control); return failure(it) }
        spotlight(Effects.Kind.PRESS, target, control)
        val box = target.ui.box
        return withChange(target.ui.windowId) {
            if (gesture) gesture(target.ui, Swipe(box.centerX, box.centerY, box.centerX, box.centerY), 60)
            else control?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true
        }.put("target", target.ui.text).put("panel", target.ui.windowId).put("box", box.json())
    }

    fun longPress(query: String, panel: Int): JSONObject {
        val nodes = nodes(null, panel)
        val byUi = nodes.associateBy { it.ui }
        val target = findTexts(nodes.map { it.ui }, query).firstOrNull()?.let { byUi.getValue(it) } ?: return failure("text not found: $query")
        spotlight(Effects.Kind.HOLD, target, null)
        return withChange(panel) {
            generateSequence(target.info) { it.parent }.firstOrNull { it.isLongClickable }
                ?.performAction(AccessibilityNodeInfo.ACTION_LONG_CLICK) == true
        }.put("target", target.ui.text)
    }

    /** The places to type into, by panel id: what each is called, and what it holds. */
    fun fields(): Map<Int, List<String>> = nodes(null).filter { it.info.isEditable }.groupBy({ it.ui.windowId }, { fieldName(it.info) })

    private fun fieldName(info: AccessibilityNodeInfo) =
        listOf(info.hintText, info.contentDescription, info.text.takeUnless { info.isPassword }).firstOrNull { !it.isNullOrBlank() }?.toString().orEmpty()

    /** Replaces what a field holds; [field] picks one by name, else the focused or only one. */
    fun type(text: String, field: String, panel: Int, submit: Boolean): JSONObject {
        fun find() = nodes(null, panel).filter { it.info.isEditable }.let { all ->
            if (field.isNotBlank()) all.firstOrNull { fieldName(it.info).contains(field, ignoreCase = true) || it.ui.text.contains(field, ignoreCase = true) }
            else all.firstOrNull { it.info.isFocused } ?: all.singleOrNull()
        }?.info
        val info = find() ?: return failure("no such field; press the place to type first, then read the screen for its fields")
        if (info.isPassword) return failure("this is a password; the user types it")
        panels().firstOrNull { it.id == panel }?.let { effects.show(Effects.Kind.TYPE, it, Rect().also(info::getBoundsInWindow).box()) }
        info.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        val value = android.os.Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text) }
        if (!info.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, value)) return failure("the field does not take text")
        SystemClock.sleep(300)
        val now = nodes(null, panel).firstOrNull { it.info.isEditable && it.info.text?.toString() == text }?.info
            ?: return failure("the field did not keep the text")
        if (!submit) return JSONObject().put("ok", true).put("typed", true)
        return withChange(panel) { now.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id) }.put("typed", true)
    }

    fun key(name: String): Boolean {
        return performGlobalAction(when (name) {
        "back" -> GLOBAL_ACTION_BACK
        "home" -> GLOBAL_ACTION_HOME
        "recents" -> GLOBAL_ACTION_RECENTS
        "notifications" -> GLOBAL_ACTION_NOTIFICATIONS
        "quick_settings" -> GLOBAL_ACTION_QUICK_SETTINGS
        // On Android XR these are panels of their own: the usual dismiss action fails, and Back closes the front one.
        "close_shade" -> if (shadeIsOpen()) GLOBAL_ACTION_BACK else return true
        "lock" -> GLOBAL_ACTION_LOCK_SCREEN
        "all_apps" -> systemAction(ALL_APPS) ?: return false
        "environment" -> systemAction(ENVIRONMENT) ?: return false
        else -> return false
        })
    }

    /** What Android offers accessibility services as system actions on this device: id to label. */
    fun systemActionLabels(): Map<Int, String> = systemActions.associate { it.id to it.label?.toString().orEmpty() }

    private fun systemAction(labels: Set<String>) = systemActionLabels().entries.firstOrNull { it.value in labels }?.key

    /** Turns the room to where the wearer looks, with the Aura's own system action. */
    fun recenter(): JSONObject {
        val id = systemAction(RECENTER) ?: return failure("these glasses offer no recentering")
        return if (performGlobalAction(id)) JSONObject().put("ok", true) else failure("the glasses did not recenter")
    }

    /** Lines the app panels up in front of the wearer, with the button in the Aura's own app tray. */
    fun tidyUp(): JSONObject {
        val all = windowsOnAllDisplays
        for (i in 0 until all.size()) for (window in all.valueAt(i)) {
            val root = window.root?.takeIf { it.packageName?.toString() == "com.android.systemui" } ?: continue
            val queue = ArrayDeque(listOf(root))
            while (queue.isNotEmpty()) {
                val info = queue.removeFirst()
                if (info.isClickable && info.contentDescription?.toString() in TIDY_UP)
                    return if (info.performAction(AccessibilityNodeInfo.ACTION_CLICK)) JSONObject().put("ok", true) else failure("the glasses did not take it")
                for (n in 0 until info.childCount) info.getChild(n)?.let(queue::addLast)
            }
        }
        return failure("the tidy-up button was not found")
    }

    private fun shadeIsOpen() = nodes(null).any { Policy.isSystem(it.ui.pkg) && it.ui.text in SHADE_TITLES }

    /** Opens an app at a size, and tells the size it really got: Android decides. */
    fun resize(app: App, width: Int, height: Int, reopen: Boolean): JSONObject {
        fun size() = panels().filter { it.pkg == app.pkg }.maxByOrNull { it.box.area }?.box?.let { it.right - it.left to it.bottom - it.top }
        val before = size()
        if (before != null) { // Android applies a size only when an app starts
            if (!reopen) return failure("${app.name} is open, and its size can only change by closing and reopening it, which can lose unsaved work; ask the user, then repeat with reopen true")
            close(app).let { if (!it.optBoolean("ok")) return it }
        }
        open(app, Rect(0, 0, width, height)) ?: return failure("${app.name} did not show a panel")
        SystemClock.sleep(1_000)
        val after = size() ?: return failure("the panel is gone")
        return JSONObject().put("ok", true).put("width", after.first).put("height", after.second)
    }

    /** Closes an app from the recent apps, as the wearer would. */
    fun close(app: App): JSONObject {
        performGlobalAction(GLOBAL_ACTION_RECENTS)
        val until = SystemClock.uptimeMillis() + OPEN_MS
        while (SystemClock.uptimeMillis() < until) {
            SystemClock.sleep(300)
            val card = nodes(null).firstOrNull { Policy.isSystem(it.ui.pkg) && it.ui.text.startsWith(app.name) && dismissal(it.info) != null } ?: continue
            val done = card.info.performAction(dismissal(card.info)!!)
            SystemClock.sleep(800)
            performGlobalAction(GLOBAL_ACTION_BACK)
            SystemClock.sleep(500)
            return if (done && panels().none { it.pkg == app.pkg }) JSONObject().put("ok", true) else failure("${app.name} is still open")
        }
        performGlobalAction(GLOBAL_ACTION_BACK)
        return failure("${app.name} is not among the recent apps")
    }

    /** The recent apps' own "close app" action, in the languages used here. */
    private fun dismissal(info: AccessibilityNodeInfo) =
        info.actionList.firstOrNull { it.label?.contains(Regex("閉じる|close|dismiss", RegexOption.IGNORE_CASE)) == true }?.id

    /** Everything a window exposes, for finding out what can be operated. */
    fun nodeDump(pkg: String?): JSONObject {
        val all = windowsOnAllDisplays
        val result = JSONArray()
        for (i in 0 until all.size()) for (window in all.valueAt(i)) {
            val root = window.root ?: continue
            if (pkg != null && root.packageName?.toString() != pkg) continue
            val queue = ArrayDeque(listOf(root))
            while (queue.isNotEmpty() && result.length() < MAX_NODES) {
                val info = queue.removeFirst()
                val box = Rect().also(info::getBoundsInScreen).box()
                if (info.isClickable || info.isLongClickable || info.contentDescription != null || info.text != null || info.actionList.any { it.label != null })
                    result.put("${window.id} ${window.title} | ${info.className} ${info.viewIdResourceName} ${box.json()} visible=${info.isVisibleToUser} " +
                        "text=${info.text} desc=${info.contentDescription} actions=${info.actionList.map { it.label ?: it.id }}")
                for (n in 0 until info.childCount) info.getChild(n)?.let(queue::addLast)
            }
        }
        return JSONObject().put("ok", true).put("nodes", result)
    }

    /**
     * Shows what lies [way] in a panel: in the list that holds [within], else in the largest one that can. Repeats
     * [times] steps, or until [until] can be seen; both stop at the end of the list.
     */
    fun scroll(way: Way, pkg: String?, gesture: Boolean, panel: Int? = null, times: Int = 1, until: String = "", within: String = ""): JSONObject {
        fun seen() = until.isNotEmpty() && findTexts(nodes(pkg, panel).map { it.ui }, until).isNotEmpty()
        if (seen()) return JSONObject().put("ok", true).put("steps", 0).put("found", true)
        var steps = 0
        var last = JSONObject()
        while (steps < times.coerceIn(1, MAX_SCROLLS)) {
            val all = nodes(pkg, panel)
            val held = if (within.isEmpty()) null else findTexts(all.map { it.ui }, within).firstOrNull() ?: return failure("text not found: $within")
            val node = all.filter { n -> (held == null || n.ui.windowId == held.windowId && n.ui.box.contains(held.box.centerX, held.box.centerY)) && (if (gesture) n.info.isScrollable else stepper(n.info, way) != null) }
                .let { found -> if (held == null) found.maxByOrNull { it.ui.box.area } else found.minByOrNull { it.ui.box.area } }
            if (node == null) {
                if (steps > 0) return JSONObject().put("ok", until.isEmpty()).put("steps", steps).put("end", true).apply { if (until.isNotEmpty()) put("error", "reached the end without finding $until") }
                if (until.isEmpty() && times >= MAX_SCROLLS && all.any { it.info.isScrollable }) return JSONObject().put("ok", true).put("steps", 0).put("end", true)
                return failure("nothing here scrolls ${way.name.lowercase()}, or it is at its end; for maps and pages without lists use screen.drag")
            }
            if (steps == 0) panels().firstOrNull { it.id == node.ui.windowId }?.let { effects.show(Effects.Kind.SCROLL, it, Rect().also(node.info::getBoundsInWindow).box(), way == Way.DOWN || way == Way.RIGHT) }
            last = withChange(node.ui.windowId) {
                if (gesture) gesture(node.ui, swipeIn(node.ui.box, way), 400) else node.info.performAction(stepper(node.info, way)!!)
            }
            if (!last.optBoolean("ok")) break
            steps++
            Muse.get(this).voice.operatingBlocked()?.let { return failure("$it (scrolled $steps steps)") }
            if (seen()) return last.put("steps", steps).put("found", true)
        }
        if (steps == 0) return last
        if (until.isNotEmpty()) return failure("scrolled $steps steps without finding $until")
        return JSONObject().put("ok", true).put("steps", steps).put("end", steps < times)
    }

    /** The action that shows what lies [way], or null. Lists that only know "forward" and "back" are taken to run downwards, unless they are wide pagers. */
    private fun stepper(info: AccessibilityNodeInfo, way: Way): Int? {
        val offered = info.actionList.map { it.id }.toSet()
        val exact = when (way) {
            Way.DOWN -> AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_DOWN
            Way.UP -> AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_UP
            Way.RIGHT -> AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_RIGHT
            Way.LEFT -> AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_LEFT
        }.id
        if (exact in offered) return exact
        val directions = listOf(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_DOWN, AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_UP,
            AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_RIGHT, AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_LEFT)
        if (directions.any { it.id in offered }) return null // it says which ways it goes, and this is not one
        val sideways = info.className?.contains(Regex("Horizontal|Pager")) == true || (info.collectionInfo?.let { it.rowCount == 1 && it.columnCount > 1 } == true)
        if (sideways != (way == Way.RIGHT || way == Way.LEFT)) return null
        val id = if (way == Way.DOWN || way == Way.RIGHT) AccessibilityNodeInfo.ACTION_SCROLL_FORWARD else AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
        return id.takeIf { it in offered }
    }

    enum class Touch { TAP, DOUBLE, HOLD, ZOOM_IN, ZOOM_OUT }

    /** Touches a place in percent of the front panel, for what has no text: maps, pictures, drawings, icons. */
    fun touch(panel: Panel, how: Touch, x: Double, y: Double, veto: (List<String>) -> String?): JSONObject {
        val (px, py) = pointIn(panel.box, x, y)
        val all = nodes(null, panel.id)
        if (how != Touch.ZOOM_IN && how != Touch.ZOOM_OUT) {
            val nameless = all.any { it.info.isClickable && it.ui.box.contains(px, py) && it.ui.box.area * 3 < panel.box.area } && textsAt(all.map { it.ui }, panel, px, py).isEmpty()
            veto(textsAt(all.map { it.ui }, panel, px, py) + if (nameless) listOf(NAMELESS) else emptyList())?.let { return failure(it) }
        }
        val now = panels().firstOrNull { it.id == panel.id && it.displayId == panel.displayId }
        gestureBlocker(now, px, py)?.let { return failure("$it; app.open brings it to the front") }
        effects.show(if (how == Touch.HOLD) Effects.Kind.HOLD else Effects.Kind.PRESS, panel, Box(px - 40 - panel.box.left, py - 40 - panel.box.top, px + 40 - panel.box.left, py + 40 - panel.box.top))
        val gesture = GestureDescription.Builder().setDisplayId(panel.displayId)
        fun line(fromX: Int, toX: Int) = Path().apply { moveTo(fromX.toFloat(), py.toFloat()); if (fromX != toX) lineTo(toX.toFloat(), py.toFloat()) }
        when (how) {
            Touch.TAP -> gesture.addStroke(GestureDescription.StrokeDescription(line(px, px), 0, 60))
            Touch.DOUBLE -> { gesture.addStroke(GestureDescription.StrokeDescription(line(px, px), 0, 50)); gesture.addStroke(GestureDescription.StrokeDescription(line(px, px), 150, 50)) }
            Touch.HOLD -> gesture.addStroke(GestureDescription.StrokeDescription(line(px, px), 0, HOLD_MS + 200))
            Touch.ZOOM_IN, Touch.ZOOM_OUT -> {
                val reach = minOf(px - panel.box.left, panel.box.right - px) * 3 / 4
                if (reach < 120) return failure("too close to the side of the panel for two fingers")
                val (from, to) = if (how == Touch.ZOOM_IN) 40 to reach else reach to 40
                for (side in listOf(-1, 1)) gesture.addStroke(GestureDescription.StrokeDescription(line(px + side * from, px + side * to), 0, 500))
            }
        }
        val result = withChange(panel.id) { send(gesture.build()) }
        if (result.optBoolean("accepted") && !result.optBoolean("ok")) result.put("ok", true).put("note", "no text on the panel changed; look at a picture of it to see what happened")
        return result
    }

    /** Does what a control offers besides pressing, by its name (archive, expand, move up), as assistive tools see it. */
    fun act(panel: Int, text: String, name: String, veto: (List<String>) -> String?): JSONObject {
        val all = nodes(null, panel)
        val byUi = all.associateBy { it.ui }
        val target = findTexts(all.map { it.ui }, text).firstOrNull()?.let(byUi::getValue) ?: return failure("text not found: $text")
        fun named(info: AccessibilityNodeInfo) = info.actionList.mapNotNull { a -> (a.label?.toString()?.takeIf(String::isNotBlank) ?: STANDARD[a.id])?.let { it to a.id } }
        val offered = generateSequence(target.info) { it.parent }.take(4).flatMap { info -> named(info).map { Triple(it.first, it.second, info) } }.distinctBy { it.first }.toList()
        val (label, id, info) = offered.firstOrNull { it.first.equals(name, ignoreCase = true) }
            ?: return failure("no such action here").put("matches", JSONArray(offered.map { it.first }))
        veto(listOf(label, target.ui.text))?.let { spotlight(Effects.Kind.ASK, target, info); return failure(it) }
        spotlight(Effects.Kind.PRESS, target, info)
        return withChange(panel) { info.performAction(id) }.put("action", label)
    }

    /** Works on the text of a field as the wearer could: selecting, copying, pasting, adding, emptying. */
    fun edit(panel: Int, field: String, what: String, text: String): JSONObject {
        val info = nodes(null, panel).filter { it.info.isEditable }.let { all ->
            if (field.isNotBlank()) all.firstOrNull { fieldName(it.info).contains(field, ignoreCase = true) } else all.firstOrNull { it.info.isFocused } ?: all.singleOrNull()
        }?.info ?: return failure("no such field; press the place to type first, then read the screen for its fields")
        if (info.isPassword) return failure("this is a password; the user handles it")
        info.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        val held = if (info.isShowingHintText) "" else info.text?.toString().orEmpty()
        fun set(value: String) = info.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, android.os.Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, value) })
        fun selectAll() = info.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, android.os.Bundle().apply {
            putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, 0); putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, held.length) })
        val done = when (what) {
            "append" -> set(held + text)
            "clear" -> set("")
            "select_all" -> selectAll()
            "copy" -> selectAll() && info.performAction(AccessibilityNodeInfo.ACTION_COPY)
            "cut" -> selectAll() && info.performAction(AccessibilityNodeInfo.ACTION_CUT)
            "paste" -> info.performAction(AccessibilityNodeInfo.ACTION_PASTE)
            else -> return failure("do is append, clear, select_all, copy, cut or paste")
        }
        return if (done) JSONObject().put("ok", true) else failure("the field did not take it")
    }

    /** One end of a drag: the middle of the control showing a text, or a place in percent of the panel. */
    data class End(val text: String, val x: Double, val y: Double)

    /** Drags from one place in a panel to another. [hold] picks the thing up with a long press first. [veto] sees the texts at both ends. */
    fun drag(panel: Panel, from: End, to: End, hold: Boolean, veto: (List<String>) -> String?): JSONObject {
        val all = nodes(null, panel.id).map { it.ui }
        fun place(end: End): Pair<Int, Int>? {
            if (end.text.isEmpty()) return pointIn(panel.box, end.x, end.y)
            val found = findTexts(all, end.text).distinctBy { it.box }
            return found.singleOrNull()?.box?.let { it.centerX to it.centerY }
        }
        val a = place(from) ?: return failure("not exactly one control shows ${from.text}; give the place in percent instead")
        val b = place(to) ?: return failure("not exactly one control shows ${to.text}; give the place in percent instead")
        if (a == b) return failure("both ends are the same place")
        veto(textsAt(all, panel, a.first, a.second) + textsAt(all, panel, b.first, b.second) + listOf(from.text, to.text).filter { it.isNotEmpty() })?.let { return failure(it) }
        val now = panels().firstOrNull { it.id == panel.id && it.displayId == panel.displayId }
        (gestureBlocker(now, a.first, a.second) ?: gestureBlocker(now, b.first, b.second))?.let { return failure("$it; app.open brings it to the front") }
        effects.show(Effects.Kind.PRESS, panel, Box(a.first - 40, a.second - 40, a.first + 40, a.second + 40).let { Box(it.left - panel.box.left, it.top - panel.box.top, it.right - panel.box.left, it.bottom - panel.box.top) })
        val result = withChange(panel.id) { dispatchDrag(panel.displayId, a, b, hold) }
        // A map or a drawing moves without any text changing, so that is no failure.
        if (result.optBoolean("accepted") && !result.optBoolean("ok")) result.put("ok", true).put("note", "no text on the panel changed; look at a picture of it to see whether it moved")
        return result
    }

    private fun dispatchDrag(displayId: Int, a: Pair<Int, Int>, b: Pair<Int, Int>, hold: Boolean): Boolean {
        fun at(p: Pair<Int, Int>) = Path().apply { moveTo(p.first.toFloat(), p.second.toFloat()) }
        val parts = listOf(at(a) to if (hold) HOLD_MS else 60L, at(a).apply { lineTo(b.first.toFloat(), b.second.toFloat()) } to 600L, at(b) to 200L) // it rests at the end, so nothing is flung
        var stroke: GestureDescription.StrokeDescription? = null
        parts.forEachIndexed { i, (path, ms) ->
            val on = i < parts.size - 1
            val next = stroke?.continueStroke(path, 0, ms, on) ?: GestureDescription.StrokeDescription(path, 0, ms, on)
            stroke = next
            if (!send(GestureDescription.Builder().setDisplayId(displayId).addStroke(next).build())) return false
        }
        return true
    }

    /** Sets a slider to a part of its range, without a gesture, so also on a panel behind others. */
    fun slide(panel: Panel, text: String, percent: Double, veto: (List<String>) -> String?): JSONObject {
        val sliders = nodes(null, panel.id).filter { n -> n.info.rangeInfo != null && n.info.actionList.any { it.id == AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_PROGRESS.id } }
        if (sliders.isEmpty()) return failure("no slider here can be set; use screen.drag")
        val names = JSONArray(sliders.map { it.ui.text })
        val slider = (if (text.isEmpty()) sliders else findTexts(sliders.map { it.ui }, text).map { t -> sliders.first { it.ui === t } }).singleOrNull()
            ?: return failure("pass the text of exactly one slider").put("matches", names)
        veto(listOf(slider.ui.text))?.let { return failure(it) }
        spotlight(Effects.Kind.PRESS, slider, slider.info)
        val range = slider.info.rangeInfo
        val value = range.min + (range.max - range.min) * percent.coerceIn(0.0, 100.0).toFloat() / 100
        val done = slider.info.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_PROGRESS.id,
            android.os.Bundle().apply { putFloat(AccessibilityNodeInfo.ACTION_ARGUMENT_PROGRESS_VALUE, value) })
        if (!done) return failure("the slider did not take the value; use screen.drag")
        SystemClock.sleep(300)
        slider.info.refresh()
        return JSONObject().put("ok", true).put("slider", slider.ui.text).put("percent", slider.info.rangeInfo?.let { if (it.max > it.min) Math.round((it.current - it.min) * 100 / (it.max - it.min)) else null })
    }

    /** On the whole control, or only on its text when the control is most of the panel. */
    private fun spotlight(kind: Effects.Kind, target: Node, control: AccessibilityNodeInfo?) {
        val panel = panels().firstOrNull { it.id == target.ui.windowId } ?: return
        val box = Rect().also((control ?: target.info)::getBoundsInWindow).box().takeIf { it.area * 3 < panel.box.area }
            ?: Rect().also(target.info::getBoundsInWindow).box()
        effects.show(kind, panel, box)
    }

    /** Over a whole panel. */
    fun spotlight(kind: Effects.Kind, panel: Panel) =
        effects.show(kind, panel, Box(0, 0, panel.box.right - panel.box.left, panel.box.bottom - panel.box.top))

    private fun clickable(info: AccessibilityNodeInfo) =
        generateSequence(info) { it.parent }.firstOrNull { it.isClickable }

    fun panels(): List<Panel> {
        val all = windowsOnAllDisplays
        return (0 until all.size()).flatMap { i ->
            val anyFocused = all.valueAt(i).any { it.isFocused }
            all.valueAt(i).map {
                Panel(all.keyAt(i), it.id, it.root?.packageName?.toString().orEmpty(), inFront(it.isFocused, it.isActive, anyFocused),
                    Rect().also(it::getBoundsInScreen).box())
            }
        }
    }

    /** Looks at the panels again right before sending: they may have moved since the nodes were read. */
    private fun gesture(target: UiText, swipe: Swipe, durationMs: Long): Boolean {
        val panel = panels().firstOrNull { it.id == target.windowId && it.displayId == target.displayId }
        (gestureBlocker(panel, swipe.fromX, swipe.fromY) ?: gestureBlocker(panel, swipe.toX, swipe.toY))?.let { throw Refused(it) }
        val path = Path().apply {
            moveTo(swipe.fromX.toFloat(), swipe.fromY.toFloat())
            if (swipe.fromX != swipe.toX || swipe.fromY != swipe.toY) lineTo(swipe.toX.toFloat(), swipe.toY.toFloat())
        }
        return send(GestureDescription.Builder().setDisplayId(target.displayId).addStroke(GestureDescription.StrokeDescription(path, 0, durationMs)).build())
    }

    private class Refused(reason: String) : Exception(reason)

    /** The apps in the launcher. */
    fun apps(): List<App> = packageManager
        .queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
        .map { App(it.loadLabel(packageManager).toString(), it.activityInfo.packageName) }
        .distinctBy { it.pkg }.sortedBy { it.name.lowercase() }

    /** Opens an app, or brings it to the front, and waits for its panel. Returns the panel id, or null. */
    fun open(app: App, size: Rect? = null): Int? {
        val intent = packageManager.getLaunchIntentForPackage(app.pkg)?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) ?: return null
        startActivity(intent, size?.let { android.app.ActivityOptions.makeBasic().setLaunchBounds(it).toBundle() })
        val until = SystemClock.uptimeMillis() + OPEN_MS
        while (SystemClock.uptimeMillis() < until) {
            SystemClock.sleep(200)
            panels().firstOrNull { it.pkg == app.pkg && it.active }?.let { return it.id }
        }
        return panels().firstOrNull { it.pkg == app.pkg }?.id
    }

    private var presented = emptySet<String>()
    private var presentedFor = -1L
    private var presentedAt = 0L

    /** Has the Aura bring the panel into the wearer's view before it is operated: once for each request, and never while one of our own views is open. */
    @Synchronized fun present(panel: Panel) {
        val now = SystemClock.uptimeMillis()
        val request = Muse.get(this).voice.asked
        if (request != presentedFor || now - presentedAt > PRESENTED_MS) presented = emptySet()
        presentedFor = request; presentedAt = now
        if (panel.pkg in presented) return
        val all = panels()
        if (all.any { it.pkg == packageName && it.active }) return
        val order = intoView(all, panel, all.map { it.pkg }.filter { it != packageName && !Policy.isSystem(it) && packageManager.getLaunchIntentForPackage(it) != null }.toSet()) ?: return
        presented = presented + panel.pkg
        android.util.Log.i("AuraPilot", "into view: ${if (order.isEmpty()) "tidy up" else "${order.size} to the front"}")
        if (order.isEmpty()) tidyUp()
        for (pkg in order) {
            startActivity(packageManager.getLaunchIntentForPackage(pkg)!!.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            val until = SystemClock.uptimeMillis() + FRONT_MS
            while (SystemClock.uptimeMillis() < until && panels().none { it.pkg == pkg && it.active }) SystemClock.sleep(50)
        }
        SystemClock.sleep(CARRIED_MS) // it fades out, moves and fades in
    }

    /** Non-empty texts by panel id. */
    fun texts(): Map<Int, List<UiText>> =
        nodes(null).map { it.ui }.filter { it.text.isNotBlank() }.groupBy { it.windowId }

    /** Whether [panel] is in a language in which the app does not know the buttons that need a yes. */
    fun isForeign(panel: Panel): Boolean {
        val text = texts()[panel.id].orEmpty().joinToString("\n") { it.text }.take(4_000)
        return Policy.foreign(text, language(text))
    }

    /** Android's own guess of a text's language, made on the glasses, and how sure it is. */
    fun language(text: String): Pair<String, Float>? = if (text.isBlank()) null else runCatching {
        val guess = getSystemService(android.view.textclassifier.TextClassificationManager::class.java).textClassifier
            .detectLanguage(android.view.textclassifier.TextLanguage.Request.Builder(text).build())
        if (guess.localeHypothesisCount == 0) null else guess.getLocale(0).let { it.language to guess.getConfidenceScore(it) }
    }.getOrNull()

    /** One panel as a JPEG of at most [maxBytes], with its width and height, or null. */
    fun jpeg(panel: Int, maxBytes: Int): Triple<ByteArray, Int, Int>? {
        var bitmap = grab(panel).first ?: return null
        while (true) {
            for (quality in intArrayOf(80, 60, 40)) {
                val bytes = java.io.ByteArrayOutputStream()
                    .also { bitmap.compress(Bitmap.CompressFormat.JPEG, quality, it) }.toByteArray()
                if (bytes.size <= maxBytes) return Triple(bytes, bitmap.width, bitmap.height)
            }
            if (bitmap.width < 200) return null
            bitmap = Bitmap.createScaledBitmap(bitmap, bitmap.width * 3 / 4, bitmap.height * 3 / 4, true)
        }
    }

    /** Captures windows only: on Aura a whole-display capture also shows the room through the camera. */
    fun screenshot(pkg: String?): JSONObject {
        val dir = File(filesDir, "shots").apply { deleteRecursively(); mkdirs() }
        val shots = JSONArray()
        nodes(pkg).map { it.ui.windowId }.distinct().take(MAX_WINDOW_SHOTS).forEach { id ->
            shots.put(capture(id, File(dir, "window-$id.png")))
        }
        val ok = (0 until shots.length()).any { shots.getJSONObject(it).getBoolean("ok") }
        return JSONObject().put("ok", ok).put("shots", shots)
    }

    private fun nodes(pkg: String?, panel: Int? = null): List<Node> {
        val all = windowsOnAllDisplays
        return (0 until all.size()).flatMap { i ->
            all.valueAt(i).filter { panel == null || it.id == panel }.sortedByDescending { it.isActive }.mapNotNull { w ->
                w.root?.takeIf { pkg == null || it.packageName?.toString() == pkg }
                    ?.let { collect(all.keyAt(i), w.id, it) }
            }.flatten()
        }
    }

    private fun collect(displayId: Int, windowId: Int, root: AccessibilityNodeInfo): List<Node> {
        val found = mutableListOf<Node>()
        val queue = ArrayDeque(listOf(root))
        while (queue.isNotEmpty() && found.size < MAX_NODES) {
            val info = queue.removeFirst()
            if (info.isVisibleToUser) {
                val text = if (info.isPassword) "" else (info.text ?: info.contentDescription)?.toString().orEmpty()
                val box = Rect().also(info::getBoundsInScreen).box()
                found += Node(UiText(displayId, windowId, info.packageName?.toString().orEmpty(), text, box), info)
            } else if (scrolledAway(info)) continue
            for (i in 0 until info.childCount) info.getChild(i)?.let(queue::addLast)
        }
        return found
    }

    /** A part of a web page above or below what is shown, with all it holds. Long pages have thousands, which took many seconds. */
    private fun scrolledAway(info: AccessibilityNodeInfo): Boolean {
        val top = info.extras.getInt("$UNCLIPPED.unclippedTop", NOWHERE); val high = info.extras.getInt("$UNCLIPPED.unclippedHeight", 0)
        if (top == NOWHERE || high <= 0) return false
        val shown = Rect().also(info::getBoundsInScreen) // cut to the page's edge
        return top > shown.bottom || top + high < shown.top
    }

    /**
     * "accepted" is what Android answered; "changed" is whether the target panel itself reacted, or panels opened or
     * closed. "others_changed" reports a different panel reacting while the target did not.
     */
    private fun withChange(windowId: Int, action: () -> Boolean): JSONObject {
        fun state() = nodes(null).groupBy({ it.ui.windowId }, { it.ui })
        val before = state()
        val accepted = try { action() } catch (e: Refused) { return failure(e.message!!) }
        val until = SystemClock.uptimeMillis() + SETTLE_MS
        var after = before
        var changed = false
        while (accepted && !changed && SystemClock.uptimeMillis() < until) {
            SystemClock.sleep(100)
            after = state()
            changed = after[windowId] != before[windowId] || after.keys != before.keys
        }
        val others = !changed && after.any { (id, nodes) -> id != windowId && nodes != before[id] }
        return JSONObject().put("ok", accepted && changed).put("accepted", accepted).put("changed", changed)
            .put("others_changed", others)
    }

    private fun send(gesture: GestureDescription): Boolean {
        val done = CompletableFuture<Boolean>()
        val sent = dispatchGesture(gesture, object : GestureResultCallback() {
            override fun onCompleted(description: GestureDescription) { done.complete(true) }
            override fun onCancelled(description: GestureDescription) { done.complete(false) }
        }, null)
        return sent && done.completeOnTimeout(false, 3, TimeUnit.SECONDS).get()
    }

    private fun capture(panel: Int, file: File): JSONObject {
        val (bitmap, error) = grab(panel)
        return (bitmap?.let { save(it, file) } ?: failure(error!!)).put("file", file.name)
    }

    /** A picture, or why there is none. */
    private fun grab(panel: Int): Pair<Bitmap?, String?> {
        SystemClock.sleep(SHOT_INTERVAL_MS) // Android refuses captures that follow each other too closely
        val done = CompletableFuture<Pair<Bitmap?, String?>>()
        takeScreenshotOfWindow(panel, mainExecutor, object : TakeScreenshotCallback {
            override fun onSuccess(screenshot: ScreenshotResult) {
                val bitmap = screenshot.hardwareBuffer.use {
                    Bitmap.wrapHardwareBuffer(it, screenshot.colorSpace)?.copy(Bitmap.Config.ARGB_8888, false)
                }
                done.complete(bitmap to "buffer could not be read")
            }
            override fun onFailure(errorCode: Int) { done.complete(null to "screenshot error $errorCode") }
        })
        return done.completeOnTimeout(null to "screenshot timed out", 4, TimeUnit.SECONDS).get()
    }

    private fun save(bitmap: Bitmap, file: File): JSONObject {
        file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        val samples = IntArray(SAMPLES * SAMPLES) {
            bitmap.getPixel(it % SAMPLES * bitmap.width / SAMPLES, it / SAMPLES * bitmap.height / SAMPLES)
        }
        val blank = isBlank(samples)
        return JSONObject().put("ok", !blank).put("blank", blank)
            .put("width", bitmap.width).put("height", bitmap.height)
    }

    private fun Rect.box() = Box(left, top, right, bottom)
    private fun Box.json() = JSONArray(listOf(left, top, right, bottom))

    companion object {
        const val HAND_TRACKING = "android.permission.HAND_TRACKING"
        private val RECENTER = setOf("中心を再設定", "Recenter")
        private val ALL_APPS = setOf("すべてのアプリ", "All apps", "All Apps")
        private val ENVIRONMENT = setOf("環境", "Environment")
        private const val PRESENTED_MS = 60_000L
        private const val FRONT_MS = 1_500L
        private const val CARRIED_MS = 600L
        private const val MAX_SCROLLS = 30
        private val TIDY_UP = setOf("整理", "Tidy Up")
        private val SHADE_TITLES = setOf("クイック設定", "通知", "Quick settings", "Notifications")
        private const val MAX_NODES = 3_000
        /** Where Chrome tells the places of what is scrolled away. */
        private const val UNCLIPPED = "AccessibilityNodeInfo"
        private const val NOWHERE = Int.MIN_VALUE
        private const val MAX_WINDOW_SHOTS = 4
        /** Stands for a control without a name, which the wearer has to agree to. */
        const val NAMELESS = "a button without a name"
        private val STANDARD = mapOf(AccessibilityNodeInfo.ACTION_EXPAND to "expand", AccessibilityNodeInfo.ACTION_COLLAPSE to "collapse",
            AccessibilityNodeInfo.ACTION_DISMISS to "dismiss", AccessibilityNodeInfo.ACTION_LONG_CLICK to "long press")
        private const val HOLD_MS = 700L
        private const val OPEN_MS = 8_000L
        private const val SETTLE_MS = 2_000L
        private const val SHOT_INTERVAL_MS = 1_100L
        private const val SAMPLES = 40

        @Volatile var current: PilotService? = null
            private set

        fun failure(reason: String): JSONObject = JSONObject().put("ok", false).put("error", reason)
    }
}
