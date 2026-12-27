package dev.aurapilot

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.view.View
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/** The glowing core: its color, speed and pulse say what the Muse is doing. */
class CoreView(context: Context) : View(context) {
    enum class Mood(val color: Int, val speed: Float, val glow: Float) {
        OFFLINE(0xFF3E5C6E.toInt(), 0.12f, 0.12f),
        CONNECTING(0xFF4FD8FF.toInt(), 1.6f, 0.25f),
        STANDBY(0xFF4FD8FF.toInt(), 0.35f, 0.45f),
        LISTENING(0xFF8CF3FF.toInt(), 0.8f, 0.8f),
        SENDING(0xFFFFFFFF.toInt(), 5f, 1f),
        THINKING(0xFFFFB547.toInt(), 2.4f, 0.6f),
        LOOKING(0xFFE8FBFF.toInt(), 0.2f, 1f),
        SPEAKING(0xFF4FD8FF.toInt(), 0.9f, 0.9f),
    }

    var mood = Mood.OFFLINE
        set(value) {
            if (value == field) return
            // The words may be delivered before a frame shows them being sent, so leaving the listening is what counts.
            if (field == Mood.LISTENING && (value == Mood.SENDING || value == Mood.THINKING)) sentAt = time
            if (value == Mood.SPEAKING) answeredAt = time
            if (value == Mood.LOOKING) lookedAt = time
            if (field == Mood.LOOKING) flashedAt = time
            field = value
            invalidate()
        }
    /** Unfolds the core, or folds it away and then calls [onGone]. */
    var present = true
        set(value) { field = value; invalidate() }
    var onGone: () -> Unit = {}
    /** 0 is folded away, 1 is open. */
    var presence = 1f
    /** For drawing single frames. */
    var clock: () -> Long = System::nanoTime
    /** The same drawing with thicker, brighter lines: on see-through glasses thin or dark ones vanish at a small size. */
    var small = false
    /** 0 to 1, or less than 0 when unknown; read on every frame. */
    var level: () -> Float = { 0f }

    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val box = RectF()
    private val block = Path()
    private var last = 0L
    private var time = 0f
    private var sentAt = LONG_AGO
    private var answeredAt = LONG_AGO
    private var lookedAt = LONG_AGO
    private var flashedAt = LONG_AGO
    private var loud = 0f
    private var turn = 0f
    private var speed = mood.speed
    private var glow = mood.glow
    private var pulse = 0f
    private val shown = floatArrayOf(red(mood), green(mood), blue(mood))

    private fun shade(m: Mood) = if (small && m == Mood.OFFLINE) SMALL_OFFLINE else m.color
    private fun red(m: Mood) = Color.red(shade(m)).toFloat()
    private fun green(m: Mood) = Color.green(shade(m)).toFloat()
    private fun blue(m: Mood) = Color.blue(shade(m)).toFloat()
    private fun color(alpha: Float) =
        Color.argb(((if (small && alpha > 0) 0.35f + 0.65f * alpha else alpha).coerceIn(0f, 1f) * 255).toInt(), shown[0].toInt(), shown[1].toInt(), shown[2].toInt())

    override fun onDraw(canvas: Canvas) {
        advance()
        val cx = width / 2f
        val cy = height / 2f
        val edge = min(cx, cy) * 0.97f
        val r = edge * (if (small) BODY else 0.97f) * unfolding() * kick()
        if (r <= 0) return done()
        val layer = if (presence < 1) canvas.saveLayerAlpha(0f, 0f, width.toFloat(), height.toFloat(), (presence * 255).toInt()) else -1
        waves(canvas, cx, cy, r, edge)
        val halo = r * (0.62f + 0.3f * pulse)
        fill.shader = RadialGradient(cx, cy, halo, intArrayOf(color(glow * 0.55f), color(glow * 0.18f), color(0f)),
            floatArrayOf(0f, 0.5f, 1f), Shader.TileMode.CLAMP)
        canvas.drawCircle(cx, cy, halo, fill)
        fill.shader = null

        ring(canvas, cx, cy, r, 0.003f, 0.35f)
        ticks(canvas, cx, cy, r * 0.965f, turn * 0.25f)
        arcs(canvas, cx, cy, r * 0.875f, 0.022f, turn, 3, 62f, 0.85f)
        arcs(canvas, cx, cy, r * 0.815f, 0.008f, -turn * 1.7f, 4, 38f, 0.55f)
        bars(canvas, cx, cy, r * 0.62f, r * 0.15f)
        ring(canvas, cx, cy, r * 0.56f, 0.004f, 0.6f)
        reactor(canvas, cx, cy, r * 0.5f, r * 0.36f)
        ring(canvas, cx, cy, r * 0.3f, 0.006f, 0.9f)
        val heart = r * (0.17f + 0.07f * pulse)
        fill.shader = RadialGradient(cx, cy, heart * 1.5f, intArrayOf(Color.argb((255 * (0.35f + glow * 0.65f)).toInt(), 255, 255, 255),
            color(0.35f + glow * 0.6f), color(0f)), floatArrayOf(0f, 0.45f, 1f), Shader.TileMode.CLAMP)
        canvas.drawCircle(cx, cy, heart * 1.5f, fill)
        fill.shader = null
        if (mood == Mood.LOOKING) finder(canvas, cx, cy, r, edge)
        val flash = 1 - (time - flashedAt) / 0.35f
        if (flash in 0f..1f) { fill.color = Color.argb((flash * 230).toInt(), 255, 255, 255); canvas.drawCircle(cx, cy, r, fill) }
        if (mood == Mood.THINKING || mood == Mood.CONNECTING) repeat(2) { comet(canvas, cx, cy, r * 0.94f, time * 230f + it * 180f) }
        if (layer >= 0) canvas.restoreToCount(layer)
        done()
    }

    private fun done() {
        if (!present && presence <= 0f) post { if (!present) onGone() } else postInvalidateOnAnimation()
    }

    /** Opens a little too far and settles; closes without a bounce. */
    private fun unfolding(): Float {
        if (!present) return 0.4f + 0.6f * presence * presence
        val x = presence - 1
        return 0.3f + 0.7f * (1 + 2.7f * x * x * x + 1.7f * x * x)
    }

    /** Draws itself in and springs back when the words leave, and swells when the answer comes. */
    private fun kick(): Float {
        val sent = time - sentAt
        val answered = time - answeredAt
        return when {
            sent < DRAWN -> 1 - 0.3f * sin(sent / DRAWN * PI.toFloat() / 2)
            sent < SPRUNG -> 1 - 0.3f * cos((sent - DRAWN) * 13f) * (1 - (sent - DRAWN) / (SPRUNG - DRAWN))
            answered < 0.45f -> 1 + 0.14f * sin(answered / 0.45f * PI.toFloat())
            else -> 1f
        }
    }

    /** Rings of sound: into the core while it listens, out of it when the words leave and while it speaks. */
    private fun waves(canvas: Canvas, cx: Float, cy: Float, r: Float, edge: Float) {
        repeat(2) { i ->
            val x = (time - sentAt - DRAWN - i * 0.14f) / 0.6f
            if (x in 0f..1f) wave(canvas, cx, cy, r * 0.3f + (edge - r * 0.3f) * (1 - (1 - x) * (1 - x)), 1 - x, 0.05f)
        }
        val inward = mood == Mood.LISTENING
        if (inward || mood == Mood.SPEAKING) repeat(2) { i ->
            val x = (time * (if (inward) 0.7f else 1.1f) + i / 2f) % 1f
            val at = if (inward) 1 - x else x
            wave(canvas, cx, cy, r * 0.6f + (edge - r * 0.6f) * at, sin(x * PI.toFloat()) * (0.3f + 0.7f * loud), 0.03f)
        }
    }

    /** The corners of a viewfinder, closing in on the core. */
    private fun finder(canvas: Canvas, cx: Float, cy: Float, r: Float, edge: Float) {
        val x = min(1f, (time - lookedAt) / 0.3f)
        val half = edge * 0.98f - (edge * 0.98f - r * 0.9f) * (1 - (1 - x) * (1 - x)) * (0.85f + 0.15f * sin(time * 8f))
        stroke.color = faint(x); stroke.strokeWidth = line(edge * 0.045f)
        for (sx in intArrayOf(-1, 1)) for (sy in intArrayOf(-1, 1)) {
            canvas.drawLine(cx + sx * half, cy + sy * half, cx + sx * half * 0.6f, cy + sy * half, stroke)
            canvas.drawLine(cx + sx * half, cy + sy * half, cx + sx * half, cy + sy * half * 0.6f, stroke)
        }
    }

    private fun wave(canvas: Canvas, cx: Float, cy: Float, radius: Float, alpha: Float, width: Float) {
        stroke.color = faint(alpha); stroke.strokeWidth = line(radius * width)
        canvas.drawCircle(cx, cy, radius - stroke.strokeWidth / 2, stroke)
    }

    /** A point of light with a tail. */
    private fun comet(canvas: Canvas, cx: Float, cy: Float, radius: Float, degrees: Float) {
        box.set(cx - radius, cy - radius, cx + radius, cy + radius)
        stroke.strokeWidth = line(radius * 0.05f)
        repeat(8) { i -> stroke.color = faint((1 - i / 8f) * (1 - i / 8f)); canvas.drawArc(box, degrees - (i + 1) * 9f, 9.5f, false, stroke) }
        val a = degrees * PI.toFloat() / 180
        fill.color = Color.WHITE
        canvas.drawCircle(cx + cos(a) * radius, cy + sin(a) * radius, maxOf(2f, radius * 0.055f), fill)
    }

    /** Every value glides to where the mood wants it. */
    private fun advance() {
        val now = clock()
        val dt = if (last == 0L) 0f else ((now - last) / 1e9f).coerceAtMost(0.1f)
        last = now
        time += dt
        presence = (presence + if (present) dt / 0.45f else -dt / 0.35f).coerceIn(0f, 1f)
        val heard = level()
        loud += ((if (heard >= 0) heard else 0.5f + 0.3f * sin(time * 9f) + 0.2f * sin(time * 14.3f)).coerceIn(0f, 1f) - loud) * min(1f, dt * 14)
        val ease = min(1f, dt * 5)
        speed += (mood.speed - speed) * ease
        glow += (mood.glow - glow) * ease
        listOf(red(mood), green(mood), blue(mood)).forEachIndexed { i, v -> shown[i] += (v - shown[i]) * ease }
        turn = (turn + speed * dt * 60f) % 36_000f
        val wanted = when (mood) {
            Mood.LISTENING -> 0.1f + loud
            Mood.SENDING -> 1f
            Mood.LOOKING -> 0.7f
            Mood.SPEAKING -> 0.15f + 0.85f * loud
            Mood.THINKING -> 0.3f + 0.2f * sin(time * 5f)
            Mood.OFFLINE -> 0f
            else -> 0.12f + 0.1f * sin(time * 1.6f)
        }
        pulse += (wanted.coerceIn(0f, 1f) - pulse) * min(1f, dt * 12)
    }

    /** Fades to nothing, unlike [color], which keeps small lines visible. */
    private fun faint(alpha: Float) = Color.argb((alpha.coerceIn(0f, 1f) * 255).toInt(), shown[0].toInt(), shown[1].toInt(), shown[2].toInt())

    private fun line(width: Float) = maxOf(if (small) 1.6f else 1f, width)

    private fun ring(canvas: Canvas, cx: Float, cy: Float, radius: Float, width: Float, alpha: Float) {
        stroke.color = color(alpha); stroke.strokeWidth = line(radius * width)
        canvas.drawCircle(cx, cy, radius, stroke)
    }

    private fun ticks(canvas: Canvas, cx: Float, cy: Float, radius: Float, from: Float) = repeat(if (small) 24 else 120) { n ->
        val i = if (small) n * 5 else n
        val long = i % 10 == 0
        stroke.color = color(if (long) 0.8f else 0.3f); stroke.strokeWidth = line(radius * if (long) 0.007f else 0.004f)
        spoke(canvas, cx, cy, radius * if (long) 0.95f else 0.975f, radius, from + i * 3f)
    }

    private fun arcs(canvas: Canvas, cx: Float, cy: Float, radius: Float, width: Float, from: Float, count: Int, sweep: Float, alpha: Float) {
        stroke.color = color(alpha); stroke.strokeWidth = line(radius * width * if (small) 1.8f else 1f)
        box.set(cx - radius, cy - radius, cx + radius, cy + radius)
        repeat(count) { canvas.drawArc(box, from + it * 360f / count, sweep, false, stroke) }
    }

    /** Sound around the core: flat when idle. */
    private fun bars(canvas: Canvas, cx: Float, cy: Float, radius: Float, height: Float) = repeat(if (small) BARS / 3 else BARS) { i ->
        val shape = 0.5f + 0.3f * sin(i * 0.9f + time * 7f) + 0.2f * sin(i * 2.3f - time * 11f)
        val length = height * (0.05f + pulse * shape * if (mood == Mood.STANDBY || mood == Mood.OFFLINE) 0.3f else 1f)
        stroke.color = color(0.35f + 0.55f * pulse); stroke.strokeWidth = line(radius * 0.016f)
        spoke(canvas, cx, cy, radius, radius + length, i * 360f / if (small) BARS / 3 else BARS)
    }

    private fun spoke(canvas: Canvas, cx: Float, cy: Float, from: Float, to: Float, degrees: Float) {
        val a = degrees * PI.toFloat() / 180
        canvas.drawLine(cx + cos(a) * from, cy + sin(a) * from, cx + cos(a) * to, cy + sin(a) * to, stroke)
    }

    /** The ring of ten blocks. */
    private fun reactor(canvas: Canvas, cx: Float, cy: Float, outer: Float, inner: Float) = repeat(BLOCKS) { i ->
        val middle = 360f / BLOCKS * i - 90 - turn * 0.1f
        block.rewind()
        box.set(cx - outer, cy - outer, cx + outer, cy + outer)
        block.arcTo(box, middle - 13f, 26f, true)
        box.set(cx - inner, cy - inner, cx + inner, cy + inner)
        block.arcTo(box, middle + 10f, -20f)
        block.close()
        val lit = if (mood == Mood.THINKING || mood == Mood.CONNECTING) 0.15f + 0.6f * maxOf(0f, sin(time * 6f - i * 2 * PI.toFloat() / BLOCKS))
            else 0.12f + 0.55f * glow * (0.5f + 0.5f * pulse)
        fill.color = color(lit); canvas.drawPath(block, fill)
        stroke.color = color(0.7f); stroke.strokeWidth = line(outer * 0.008f); canvas.drawPath(block, stroke)
    }

    companion object {
        private const val SMALL_OFFLINE = 0xFFB4C8D6.toInt()
        /** How much of the small drawing the core itself takes; the rest is room for the waves around it. */
        private const val BODY = 0.73f
        /** Seconds after sending at which the core is drawn in, and at which it has sprung back. */
        private const val DRAWN = 0.14f
        private const val SPRUNG = 0.8f
        private const val LONG_AGO = -100f
        private const val BARS = 90
        private const val BLOCKS = 10
    }
}
