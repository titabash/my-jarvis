package dev.aurapilot

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.StaticLayout
import android.text.TextPaint
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

private val OPENING = Regex("""^(this|that|it)( is|['’]s)( an?| the)? """, RegexOption.IGNORE_CASE)

/** The answer's first words as a title, when they are short enough to be one, and the rest. */
fun titled(answer: String): Pair<String?, String> {
    val text = answer.trim()
    val end = text.indices.firstOrNull { text[it] in "\n。！:：" || text[it] in ".!" && (it == text.lastIndex || text[it + 1].isWhitespace()) } ?: -1
    val first = if (end < 0) text else text.substring(0, end).trim()
    val name = first.removeSuffix("ですね").removeSuffix("です").replace(OPENING, "").replaceFirstChar { it.uppercase() }.ifEmpty { first }
    val longest = if (first.all { it.code < 0x2000 }) 40 else 22 // Latin letters are half as wide
    return if (first.length in 1..longest) name to (if (end < 0) "" else text.substring(end + 1).trim()) else null to text
}

/** Where the thing lies in the drawing, from the middle, and how large it is. */
data class Spot(val x: Float, val y: Float, val w: Float, val h: Float)

/** The frame for a thing found at [left]..[right], [top]..[bottom] in a picture [w] by [h]; [span] is the picture's width in the drawing. */
fun spot(left: Float, top: Float, right: Float, bottom: Float, w: Float, h: Float, span: Float): Spot {
    val by = span / w
    return Spot(((left + right) / 2 - w / 2) * by, ((top + bottom) / 2 - h / 2) * by, (right - left) * by * 1.08f, (bottom - top) * by * 1.08f)
}

/** What was found in the picture: the thing that is meant, and the others around it with their names. */
data class Finds(val meant: Spot?, val others: List<Pair<String, Spot>>)

/** The one in the middle is meant, the smallest if several are; of the same thing found twice, only the first is kept. */
fun sorted(all: List<Pair<String, Spot>>, most: Int = 6): Finds {
    val meant = all.filter { (_, s) -> abs(s.x) < s.w / 2 + 60 && abs(s.y) < s.h / 2 + 50 }.minByOrNull { (_, s) -> s.w * s.h }
    val others = mutableListOf<Pair<String, Spot>>()
    for (one in all) if (one !== meant && others.size < most && (listOfNotNull(meant) + others).none { same(it.second, one.second) }) others += one
    return Finds(meant?.second, others)
}
internal fun same(a: Spot, b: Spot): Boolean {
    val w = min(a.x + a.w / 2, b.x + b.w / 2) - max(a.x - a.w / 2, b.x - b.w / 2); val h = min(a.y + a.h / 2, b.y + b.h / 2) - max(a.y - a.h / 2, b.y - b.h / 2)
    return w > 0 && h > 0 && w * h > 0.6f * (a.w * a.h + b.w * b.h - w * h)
}

/** Left edge of the bubble: beside the frame where there is room in view, otherwise over the frame's edge. */
fun beside(left: Float, right: Float, middle: Float, wide: Float, reach: Float): Float {
    val from = middle - VIEW; val to = middle + VIEW - wide
    return when { left - reach - wide >= from -> left - reach - wide; right + reach <= to -> right + reach; else -> from }
}
private const val VIEW = 610f

/**
 * "What is this?": aims at what is straight ahead while its picture is taken, stays on it while the head turns, and
 * writes the answer beside it in a bubble. The wearer aims with their head, so it needs no match of camera and display.
 */
class Look(private val service: AccessibilityService) : RoomGuest {
    override val wide get() = ROOM_WIDE
    override val high get() = ROOM_HIGH
    enum class Stage { AIM, READ, TELL }
    private val muse = Muse.get(service)
    private val main = Handler(Looper.getMainLooper())
    private val windows = service.getSystemService(WindowManager::class.java)
    private val head = HeadTurn(service, main)
    private var view: Bubble? = null
    private val giveUp = Runnable { end() }
    private val follow: () -> Unit = { main.post(::sync) }
    val isOn get() = view != null

    /** Open while it is fixed in the room; otherwise it is drawn over the display and only follows turns of the head. */
    override var room: RoomActivity? = null
    /** How often the current one was drawn. */
    override var drawings = 0; private set
    @Volatile private var opened: CountDownLatch? = null

    /** Before the picture is taken. Waits until the aim is in view, so not for the main thread. [ask]: also ask for the permission. */
    fun aim(ask: Boolean = false) {
        val latch = CountDownLatch(1)
        main.post {
            remove()
            opened = latch
            if (ask || RoomActivity.allowed(service)) try { RoomActivity.start(service, this) } catch (e: RuntimeException) { Log.w("AuraPilot", "no room: $e"); overlay() } else overlay()
        }
        if (!latch.await(if (ask && !RoomActivity.allowed(service)) 45 else 5, TimeUnit.SECONDS)) main.post { if (view == null) { Log.w("AuraPilot", "the room took too long"); room?.finish(); room = null; overlay() } }
    }
    override fun roomReady(room: RoomActivity): View? {
        if (this.room !== room) return null
        drawings = 0
        return Bubble(room).also { view = it; shown() }
    }
    override fun roomFailed() { room = null; if (view == null) overlay() }
    override fun roomGone() { room = null; remove() }
    private fun shown() { opened?.countDown(); again(WAIT_MS) }

    private fun overlay() {
        head.open()
        val new = Bubble(service)
        try {
            windows.addView(new, WindowManager.LayoutParams(Scan.WIDTH, Scan.HEIGHT, WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED, PixelFormat.TRANSLUCENT)
                .apply { gravity = Gravity.TOP or Gravity.END; title = "Agent look" })
        } catch (e: RuntimeException) { Log.w("AuraPilot", "no bubble: $e"); head.close(); opened?.countDown(); return }
        view = new
        shown()
    }

    /** The picture was taken: the thing stays marked where it is. */
    fun taken(jpeg: ByteArray, time: Long) {
        pin(time)
        main.post { muse.watchers += follow }
        thread(name = "look", isDaemon = true) {
            try { study(jpeg) } catch (e: Exception) { Log.w("AuraPilot", "no frame: $e") } catch (e: LinkageError) { Log.w("AuraPilot", "no frame: $e") }
        }
    }

    /** What is in the picture, for the frames, and the shape of what is meant. */
    private fun study(jpeg: ByteArray) {
        val began = SystemClock.uptimeMillis()
        val whole = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size) ?: return
        examine(service, whole, Scan.fit(service).span) { seen ->
            Log.i("AuraPilot", "seen: $seen after ${SystemClock.uptimeMillis() - began} ms")
            main.post { view?.show(seen) }
            view != null
        }
        whole.recycle()
    }
    private fun pin(time: Long) {
        val facing = head.at(time)
        main.post { room?.pin(time) ?: run { view?.from = facing }; view?.to(Stage.READ) }
    }
    fun failed() { main.post { end() } }

    /** Shows the bubble with [text] for a while, without the camera, to try it. */
    fun preview(text: String) { thread(name = "look preview", isDaemon = true) {
        aim(ask = true); Thread.sleep(1_200)
        pin(SystemClock.elapsedRealtimeNanos()); Thread.sleep(1_600)
        // A made-up shape, so that the shining line can be seen too.
        main.post { view?.shape(FloatArray(96) { val t = it / 2 / 48.0 * 2 * Math.PI; val r = 120 + 22 * Math.sin(3 * t); (r * if (it % 2 == 0) Math.cos(t) else Math.sin(t)).toFloat() }) }
        Thread.sleep(1_400)
        val before = drawings; val from = SystemClock.uptimeMillis()
        main.post { view?.tell(text) }; Thread.sleep(16_000)
        Log.i("AuraPilot", "sample: ${(drawings - before) * 1_000L / (SystemClock.uptimeMillis() - from)} drawings a second")
        main.post { end() }
    } }

    private fun sync() {
        val view = view ?: return
        when (muse.voice.state) {
                        // The answer has been spoken, or the wearer goes on talking: leave time to read.
            Voice.State.LISTENING, Voice.State.IDLE -> if (view.stage == Stage.TELL) again(READ_MS) else end()
            Voice.State.THINKING, Voice.State.SPEAKING -> if (view.stage != Stage.AIM && muse.voice.answered) { view.tell(muse.voice.message); again(WAIT_MS) }
            else -> Unit
        }
    }
    private var keep = 0L
    private fun again(ms: Long) { main.removeCallbacks(giveUp); main.postDelayed(giveUp, max(ms, keep - SystemClock.uptimeMillis())) }
    /** Who moves the bubble wants to keep reading it. */
    private fun held(now: Boolean) { keep = SystemClock.uptimeMillis() + if (now) WAIT_MS else KEEP_MS; view?.moved(); again(0) }
    private fun end() { muse.watchers -= follow; view?.leave() }
    private fun remove() { keep = 0; main.removeCallbacks(giveUp); muse.watchers -= follow; head.close(); view?.let { if (it.context === service) runCatching { windows.removeView(it) } }; view = null; room?.finish(); room = null }
    fun close() { main.post(::remove) }

    /** Another thing beside the one that is meant; [name] is empty when it is not known. */
    private data class Around(val name: String, val spot: Spot, val since: Long = SystemClock.uptimeMillis())

    private inner class Bubble(context: Context) : View(context) {
        var stage = Stage.AIM; private set
        var from: FloatArray? = null
        var goal = Spot(0f, 0f, 230f, 230f)
        var others = emptyList<Around>()
        /** A panel in the room may be larger than the view. */
        private val wide = if (context === service) Scan.WIDTH.toFloat() else ROOM_WIDE.toFloat()
        private val high = if (context === service) Scan.HEIGHT.toFloat() else ROOM_HIGH.toFloat()
        private var cx = 0f
        private var cy = 0f
        private var since = SystemClock.uptimeMillis()
        private val begun = since
        private var text = ""
        private var leaving = 0L
        private var w = 230f
        private var h = 230f
        private var drawn = since
        private val art = LookArt().apply { apart = context !== service }
        private var note: RoomActivity.Note? = null
        private var paper: Paper? = null

        init { importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO }
        /** The line around the thing, from the middle. It takes the place of the frame. */
        fun shape(line: FloatArray) {
            goal = around(line)
            others = others.filterNot { same(it.spot, goal) }
            art.shape(line)
        }
        fun show(seen: Seen) {
            seen.goal?.let { goal = it }
            seen.others.forEach { (name, spot) -> if (others.none { same(it.spot, spot) }) others += Around(name, spot) }
            seen.line?.let(::shape)
        }
        fun to(next: Stage) { stage = next; since = SystemClock.uptimeMillis() }
        fun tell(words: String) { if (words.isBlank() || words == text) return; text = words; leaving = 0; to(Stage.TELL) }
        fun leave() { if (leaving == 0L) { leaving = SystemClock.uptimeMillis(); main.postDelayed({ if (view === this && leaving > 0) remove() }, 350) } }

        fun moved() { art.moved = true }
        /** The bubble is a panel of its own, so that it can be moved while the line stays around the thing. */
        private fun note() {
            val room = room ?: return
            if (view !== this || stage != Stage.TELL || art.place.isEmpty) return
            val r = art.place; val wide = r.width().toInt() + 2 * RIM; val high = r.height().toInt() + 2 * RIM
            val old = note
            if (old == null) note = room.Note(Paper(room).also { paper = it }, wide, high, r.centerX(), r.centerY(), ::held)
            else if (art.moved) old.grow(high) else old.put(wide, high, r.centerX(), r.centerY())
        }
        private var noted = RectF()
        private inner class Paper(context: Context) : View(context) {
            override fun onDraw(canvas: Canvas) {
                val now = SystemClock.uptimeMillis(); val r = art.place
                canvas.scale(width / (r.width() + 2 * RIM), height / (r.height() + 2 * RIM)); canvas.translate(RIM - r.left, RIM - r.top)
                art.note(canvas, now - since, if (leaving == 0L) 1f else 1 - (now - leaving) / 300f)
                postInvalidateOnAnimation()
            }
        }

        override fun onDraw(canvas: Canvas) {
            drawings++
            val now = SystemClock.uptimeMillis(); val ease = 1 - kotlin.math.exp(-(now - drawn) / 120f); drawn = now
            w += (goal.w.coerceIn(80f, 1_700f) - w) * ease; h += (goal.h.coerceIn(80f, 900f) - h) * ease
            cx += (goal.x - cx) * ease; cy += (goal.y - cy) * ease
            val turn = from?.let { a -> head.at()?.let { b -> turned(a, b, 0f, 0f) } } ?: (0f to 0f)
            // It stays with the thing, also out of view.
            val x = wide / 2 + cx + turn.first; val y = high / 2 + cy + turn.second
            canvas.scale(width / wide, height / high) // a panel in the room has its own density
            val fade = if (leaving == 0L) 1f else 1 - (now - leaving) / 300f
            others.forEachIndexed { i, (name, s, from) -> art.other(canvas, RectF(wide / 2 + s.x + turn.first - s.w / 2, high / 2 + s.y + turn.second - s.h / 2, wide / 2 + s.x + turn.first + s.w / 2, high / 2 + s.y + turn.second + s.h / 2), name, now - from - if (name.isEmpty()) 0 else 120L * i, fade) }
            art.glow(canvas, wide / 2 + turn.first, high / 2 + turn.second, now, fade)
            art.draw(canvas, wide, high, RectF(x - w / 2, y - h / 2, x + w / 2, y + h / 2), stage, now - begun, now - since, text, if (leaving == 0L) 1f else 1 - (now - leaving) / 300f)
            if (art.apart && stage == Stage.TELL && noted != art.place) { noted = RectF(art.place); main.post(::note) }
            postInvalidateOnAnimation()
        }
    }

    companion object {
        private const val WAIT_MS = 60_000L
        /** How long a panel stays after the wearer moved it. */
        const val KEEP_MS = 20_000L
        private const val RIM = 6
        private const val READ_MS = 7_000L
        const val MOST_UNSURE = 7

        /** What a picture shows, in places of the drawing: the thing that is meant, the line around it, and the others with their names. */
        class Seen(val goal: Spot?, val line: FloatArray?, val others: List<Pair<String, Spot>>) {
            override fun toString() = "${goal?.let { "%.0f,%.0f %.0fx%.0f".format(it.x, it.y, it.w, it.h) } ?: "nothing known in the middle"}, line ${line?.let { it.size / 2 } ?: "none"}, others ${others.map { it.first.ifEmpty { "?" } }}"
        }

        /** Works out what is in [whole], on the glasses only, and passes on what is known so far while [go] wants more. */
        fun examine(context: Context, whole: android.graphics.Bitmap, span: Float, go: (Seen) -> Boolean) {
            val w = whole.width.toFloat(); val h = whole.height.toFloat()
            fun place(s: Sighting) = spot(s.left * w, s.top * h, s.right * w, s.bottom * h, w, h, span)
            val (named, unsure) = Things.find(context, whole).partition { it.score >= Things.SURE }
            val names = Things.names(context)
            val finds = sorted(named.map { (names[it.label] ?: it.label) to place(it) })
            // Without a name there may still be something in the middle that takes up a place of its own.
            val meant = named.firstOrNull { place(it) == finds.meant } ?: with(Things) { unsure.filter { 0.5f in it.left..it.right && 0.5f in it.top..it.bottom }.minByOrNull { it.size() } }
            fun part(s: Sighting, of: Sighting) = with(Things) { s.within(of) > 0.5f }
            fun beside(core: Sighting?) = finds.others.filter { (_, spot) -> core == null || named.none { place(it) == spot && part(it, core) } }
            if (!go(Seen(meant?.let(::place), null, beside(meant)))) return
            val picture = android.graphics.Bitmap.createScaledBitmap(whole, 640, (640 * h / w).toInt(), true)
            Outline.Shapes(context, picture).use { shapes ->
                val line = if (meant != null) shapes.of(meant) else shapes.ahead()
                val core = line?.let(Things::bounds) ?: meant
                val drawn = line?.let { l -> FloatArray(l.size) { if (it % 2 == 0) (l[it] - 0.5f) * span else (l[it] - 0.5f) * span * h / w } }
                if (!go(Seen(core?.let(::place), drawn, emptyList()))) return
                // Things without a sure name get a frame when their shape shows that something is there, but not the parts of the one that is meant.
                val real = unsure.filterNot { it === meant || core != null && (part(it, core) || same(place(it), place(core))) }.take(MOST_UNSURE)
                    .mapNotNull { Things.real(shapes, it) }.filterNot { core != null && part(it, core) }
                go(Seen(null, null, real.map { "" to place(it) }))
            }
            if (picture !== whole) picture.recycle()
        }

        /** All of it over a picture as the wearer sees it, to check the drawing. */
        fun rendered(context: Context, whole: android.graphics.Bitmap, answer: String): android.graphics.Bitmap {
            val span = Scan.fit(context).span; val high = span * whole.height / whole.width
            val sheet = android.graphics.Bitmap.createBitmap(span.toInt(), high.toInt(), android.graphics.Bitmap.Config.ARGB_8888)
            val canvas = Canvas(sheet).apply { drawBitmap(whole, null, RectF(0f, 0f, span, high), Paint(Paint.FILTER_BITMAP_FLAG)) }
            var goal = Spot(0f, 0f, 230f, 230f); val others = mutableListOf<Pair<String, Spot>>(); val art = LookArt()
            examine(context, whole, span) { seen ->
                seen.goal?.let { goal = it }
                others += seen.others.filter { o -> others.none { same(it.second, o.second) } }
                seen.line?.let { l -> goal = around(l); others.removeAll { same(it.second, goal) }; art.shape(l, 1_000) }
                true
            }
            canvas.translate(span / 2 - ROOM_WIDE / 2f, high / 2 - ROOM_HIGH / 2f)
            val x = ROOM_WIDE / 2f; val y = ROOM_HIGH / 2f
            fun box(s: Spot) = RectF(x + s.x - s.w / 2, y + s.y - s.h / 2, x + s.x + s.w / 2, y + s.y + s.h / 2)
            val main = box(Spot(goal.x, goal.y, goal.w.coerceIn(80f, 1_700f), goal.h.coerceIn(80f, 900f)))
            art.draw(Canvas(android.graphics.Bitmap.createBitmap(1, 1, android.graphics.Bitmap.Config.ARGB_8888)), ROOM_WIDE.toFloat(), ROOM_HIGH.toFloat(), main, Stage.TELL, 6_000, 4_000, answer, 1f)
            others.forEach { (name, s) -> art.other(canvas, box(s), name, 5_000, 1f) }
            art.glow(canvas, x, y, 3_400, 1f)
            art.draw(canvas, ROOM_WIDE.toFloat(), ROOM_HIGH.toFloat(), main, Stage.TELL, 6_000, 4_000, answer, 1f)
            return sheet
        }
        private fun around(line: FloatArray): Spot = Things.bounds(line).let { Spot((it.left + it.right) / 2, (it.top + it.bottom) / 2, it.right - it.left, it.bottom - it.top) }
        const val ROOM_WIDE = 1_900
        const val ROOM_HIGH = 1_000
    }
}

/** Draws the aim, the reading and the bubble. */
class LookArt {
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val big = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL); textSize = 36f }
    private val body = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 27f }
    private val path = Path()
    private var laid: String? = null
    private var title: StaticLayout? = null
    private var words: StaticLayout? = null
    private var laidWide = 0f
    /** The bubble is drawn elsewhere, with [note]; and the wearer has moved it. */
    var apart = false
    var moved = false
    /** Where the bubble belongs. */
    val place = RectF()
    private var room = 0f
    private var onRight = true
    /** Where the bubble lies, empty before there is one. */
    private val covered = RectF()

    fun draw(c: Canvas, w: Float, h: Float, box: RectF, stage: Look.Stage, age: Long, since: Long, text: String, shown: Float) {
        val a = shown.coerceIn(0f, 1f) * ramp(age, 200)
        if (a <= 0) return
        if (!RectF.intersects(box, RectF(20f, 20f, w - 20, h - 20))) {
            // With nothing left of it in view, a small arrow shows the way back. The bubble may still be.
            if (stage != Look.Stage.TELL || !bubble(c, w, h, box, since, text, a)) arrow(c, w, h, box, age, a)
            return
        }
        val apart = 90 * (1 - ramp(age, 420)).let { it * it * it }
        val frame = RectF(box).apply { inset(-apart, -apart) }
        val arm = (min(box.width(), box.height()) * 0.22f).coerceIn(22f, 56f)
        if (shaped == 0L) {
            stroke(10f, Hud.CYAN, a * 0.22f); corners(c, frame, arm)
            stroke(4f, Hud.WHITE, a); corners(c, frame, arm)
        }
        val x = box.centerX(); val y = box.centerY()
        if (stage != Look.Stage.TELL && shaped == 0L) {
            stroke(2.5f, Hud.CYAN, a * 0.9f)
            val r = 26f; val turn = age * 0.16f % 360
            for (i in 0..2) c.drawArc(x - r, y - r, x + r, y + r, turn + i * 120, 74f, false, line)
            fill.color = shade(Hud.WHITE, a); c.drawCircle(x, y, 3.5f, fill)
        }
        if (stage == Look.Stage.READ) {
            val t = since % 1_400 / 1_400f; val at = box.top + box.height() * (if (t < 0.5f) t * 2 else 2 - t * 2)
            val back = if (t < 0.5f) -46f else 46f
            fill.shader = LinearGradient(0f, at + back, 0f, at, shade(Hud.CYAN, 0f), shade(Hud.CYAN, 0.4f * a), Shader.TileMode.CLAMP)
            c.save(); if (shaped > 0L) { piece.set(shape); piece.offset(origin[0], origin[1]); c.clipPath(piece) }
            c.drawRect(box.left + 6, max(box.top, min(at, at + back)), box.right - 6, min(box.bottom, max(at, at + back)), fill); fill.shader = null
            stroke(3f, Hud.WHITE, a); c.drawLine(box.left + 6, at, box.right - 6, at, line); c.restore()
            body.color = shade(Hud.CYAN, a); val dots = ".".repeat((since / 350 % 4).toInt())
            c.drawText("ANALYZING$dots", box.left, box.bottom + 36, body)
        }
        if (stage == Look.Stage.TELL) bubble(c, w, h, box, since, text, a)
    }

    private fun arrow(c: Canvas, w: Float, h: Float, box: RectF, age: Long, a: Float) {
        val x = box.centerX() - w / 2; val y = box.centerY() - h / 2
        val by = min((w / 2 - 50) / max(1f, kotlin.math.abs(x)), (h / 2 - 50) / max(1f, kotlin.math.abs(y)))
        c.save(); c.translate(w / 2 + x * by, h / 2 + y * by); c.rotate(Math.toDegrees(kotlin.math.atan2(y, x).toDouble()).toFloat())
        path.rewind(); path.moveTo(-10f, -20f); path.lineTo(10f, 0f); path.lineTo(-10f, 20f)
        stroke(5f, Hud.WHITE, a * (0.65f + 0.35f * kotlin.math.sin(age / 220f))); c.drawPath(path, line); c.restore()
    }

    private val shape = Path()
    private val piece = Path()
    private val measure = android.graphics.PathMeasure()
    private var shaped = 0L
    private val origin = FloatArray(2)

    fun shape(points: FloatArray, now: Long = SystemClock.uptimeMillis()) {
        shape.rewind()
        // Through the middles between the points, so that the line has no corners.
        val n = points.size / 2
        fun x(i: Int) = points[i % n * 2]
        fun y(i: Int) = points[i % n * 2 + 1]
        shape.moveTo((x(0) + x(1)) / 2, (y(0) + y(1)) / 2)
        for (i in 1..n) shape.quadTo(x(i), y(i), (x(i) + x(i + 1)) / 2, (y(i) + y(i + 1)) / 2)
        shape.close(); measure.setPath(shape, false); shaped = now
    }

    /** The shape, shining: it is drawn around the thing once, and then a light keeps running along it. */
    fun glow(c: Canvas, x: Float, y: Float, now: Long, shown: Float) {
        val a = shown.coerceIn(0f, 1f)
        if (shaped == 0L || a <= 0) return
        val age = now - shaped; val done = ramp(age, 700).let { 1 - (1 - it) * (1 - it) }; val length = measure.length
        origin[0] = x; origin[1] = y
        c.save(); c.translate(x, y)
        fill.color = shade(Hud.CYAN, a * (0.07f + 0.16f * (1 - ramp(age - 600, 600)) * ramp(age, 600))); c.drawPath(shape, fill)
        piece.rewind()
        if (done >= 1f) piece.addPath(shape) else measure.getSegment(0f, length * done, piece, true)
        val beat = 0.85f + 0.15f * kotlin.math.sin(now / 420f)
        for ((width, strength) in GLOW) { stroke(width, Hud.CYAN, a * strength * beat); c.drawPath(piece, line) }
        stroke(4f, Hud.WHITE, a); c.drawPath(piece, line)
        if (done >= 1f) {
            val at = (age % 2_600) / 2_600f * length; val run = length * 0.14f
            piece.rewind(); measure.getSegment(at, min(at + run, length), piece, true)
            if (at + run > length) measure.getSegment(0f, at + run - length, piece, true)
            stroke(16f, Hud.CYAN, a * 0.5f); c.drawPath(piece, line); stroke(7f, Hud.WHITE, a); c.drawPath(piece, line)
        }
        c.restore()
    }

    /** One of the other things around: a thinner frame and its name, no bubble. */
    fun other(c: Canvas, box: RectF, name: String, age: Long, shown: Float) {
        val a = shown.coerceIn(0f, 1f) * ramp(age, 260) * if (name.isEmpty()) 0.6f else 1f
        if (RectF.intersects(RectF(box).apply { inset(-10f, -10f); bottom += if (name.isEmpty()) 0f else 48f }, covered)) return // the bubble lies there
        if (a <= 0) return
        val apart = 40 * (1 - ramp(age, 320)).let { it * it }
        val frame = RectF(box).apply { inset(-apart, -apart) }
        stroke(3f, Hud.CYAN, a * 0.85f); corners(c, frame, (min(box.width(), box.height()) * 0.18f).coerceIn(12f, 34f))
        if (name.isEmpty()) return
        val wide = body.measureText(name) + 24
        fill.color = shade(0xFF06131C.toInt(), a * 0.8f); c.drawRoundRect(frame.left, frame.bottom + 8, frame.left + wide, frame.bottom + 48, 8f, 8f, fill)
        body.color = shade(Hud.WHITE, a); c.drawText(name, frame.left + 12, frame.bottom + 38, body)
    }

    /** Beside the thing, and always the same place beside it. Returns whether any of it is in view. */
    private fun bubble(c: Canvas, w: Float, h: Float, box: RectF, since: Long, text: String, a: Float): Boolean {
        // Beside a thing that fills the view there is no room: then the answer goes below, as a wide strip, and leaves the thing free.
        val side = beside(box.left, box.right, w / 2, WIDE, REACH).let { if (w > Scan.WIDTH) it else box.left - REACH - WIDE }
        val below = w > Scan.WIDTH && side < box.right && side + WIDE > box.left
        val wide = if (below) STRIP else WIDE
        if (laid != text || laidWide != wide) {
            laid = text; laidWide = wide
            val (head, rest) = titled(text)
            title = head?.let { layout(it, big, wide) }; words = rest.ifEmpty { null }?.let { layout(it, body, wide) }
        }
        val top = title?.height ?: 0; val gap = if (title != null && words != null) 12 else 0
        room = (if (below) STRIP_HIGH else h - 48) - 2 * PAD - top - gap
        val high = top + gap + min(words?.height?.toFloat() ?: 0f, room) + 2 * PAD
        val left = if (below) w / 2 - wide / 2 else side
        onRight = below || left > box.centerX()
        val y = if (below) h / 2 + Scan.HEIGHT / 2 - 20 - high else box.centerY() - high / 2
        if (left + wide < 20 || left > w || y > h - 20 || y + high < 20) return false
        place.set(left, y, left + wide, y + high)
        if (moved) covered.setEmpty() else covered.set(place)
        val edge = if (onRight) left else left + wide; val from = if (onRight) box.right else box.left
        if (!apart) note(c, since, a)
        // The tail runs to the frame, so it is clear what is meant.
        val at = box.centerY().coerceIn(place.top + 26, place.bottom - 26)
        stroke(2.5f, Hud.CYAN, a)
        if (!moved && !below && (onRight || edge < from)) { c.drawLine(from, at, edge, at, line); fill.color = shade(Hud.WHITE, a); c.drawCircle(from, at, 6f, fill) }
        return true
    }

    /** The bubble itself, at its [place]. */
    fun note(c: Canvas, since: Long, a: Float) {
        if (place.isEmpty || a <= 0) return
        val open = ramp(since, 260).let { 1 - (1 - it) * (1 - it) }; val left = place.left; val wide = place.width()
        val edge = if (onRight) left else left + wide; val far = if (onRight) left + wide * open else left + wide * (1 - open)
        val r = RectF(min(edge, far), place.top, max(edge, far), place.bottom); val gap = 12
        fill.color = shade(0xFF06131C.toInt(), a * 0.86f); c.drawRoundRect(r, 18f, 18f, fill)
        stroke(2.5f, Hud.CYAN, a); c.drawRoundRect(r, 18f, 18f, line)
        if (open < 1) return
        val written = since - 260
        c.save(); c.clipRect(r.left + 4, r.top + PAD - 6, r.right - 4, r.bottom - PAD + 8)
        big.color = shade(Hud.WHITE, a); body.color = shade(0xFFD4F1FB.toInt(), a)
        var row = r.top + PAD
        title?.let { write(c, it, left + PAD, row, written / 28); row += it.height + gap }
        words?.let {
            val count = (written - 28L * (title?.text?.length ?: 0)) / 45
            // A long answer moves up as it is written.
            val line = it.getLineForOffset(count.coerceIn(0, it.text.length.toLong()).toInt())
            c.clipRect(r.left + 4, row, r.right - 4, r.bottom - PAD + 8)
            write(c, it, left + PAD, row - max(0f, it.getLineBottom(line) - room), count)
        }
        c.restore()
    }

    private fun layout(text: String, paint: TextPaint, wide: Float) = StaticLayout.Builder.obtain(text, 0, text.length, paint, (wide - 2 * PAD).toInt()).setLineSpacing(4f, 1f).setBreakStrategy(android.graphics.text.LineBreaker.BREAK_STRATEGY_HIGH_QUALITY).build()
    private fun write(c: Canvas, layout: StaticLayout, x: Float, y: Float, count: Long) {
        for (i in 0 until layout.lineCount) {
            val start = layout.getLineStart(i); val end = min(layout.getLineEnd(i).toLong(), count).toInt()
            if (end <= start) return
            c.drawText(layout.text.subSequence(start, end).toString().trimEnd('\n'), x, y + layout.getLineBaseline(i), layout.paint)
        }
    }
    private fun corners(c: Canvas, r: RectF, arm: Float) {
        path.rewind()
        path.moveTo(r.left, r.top + arm); path.lineTo(r.left, r.top); path.lineTo(r.left + arm, r.top)
        path.moveTo(r.right - arm, r.top); path.lineTo(r.right, r.top); path.lineTo(r.right, r.top + arm)
        path.moveTo(r.right, r.bottom - arm); path.lineTo(r.right, r.bottom); path.lineTo(r.right - arm, r.bottom)
        path.moveTo(r.left + arm, r.bottom); path.lineTo(r.left, r.bottom); path.lineTo(r.left, r.bottom - arm)
        c.drawPath(path, line)
    }
    private fun stroke(width: Float, color: Int, a: Float) { line.strokeWidth = width; line.color = shade(color, a) }
    private fun ramp(ms: Long, over: Int) = (ms / over.toFloat()).coerceIn(0f, 1f)
    private fun shade(color: Int, a: Float) = Color.argb((a.coerceIn(0f, 1f) * 255).toInt(), Color.red(color), Color.green(color), Color.blue(color))

    private companion object { val GLOW = listOf(30f to 0.10f, 18f to 0.18f, 9f to 0.35f); const val STRIP = 1_000f; const val STRIP_HIGH = 230f; const val PAD = 24f; const val WIDE = 430f; const val REACH = 54f }
}
