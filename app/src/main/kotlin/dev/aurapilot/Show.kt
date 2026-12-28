package dev.aurapilot

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.View
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.max
import kotlin.math.min

/** How large a picture [w] by [h] is drawn: as large as fits, but small ones are not blown up more than twice. */
fun fitted(w: Int, h: Int, wide: Int = 1_000, high: Int = 560): Pair<Int, Int> {
    val by = min(2f, min(wide / w.toFloat(), high / h.toFloat()))
    return max(1, (w * by).toInt()) to max(1, (h * by).toInt())
}

/**
 * A picture from the agent, in front of the wearer: it appears where they look and stays at that place in the room, until
 * its time is over or they press it. It is kept in memory only. Other apps are hidden meanwhile.
 */
class Show(private val service: AccessibilityService) : RoomGuest {
    private val main = Handler(Looper.getMainLooper())
    override var room: RoomActivity? = null
    override var wide = 0; private set
    override var high = 0; private set
    override var drawings = 0; private set
    private var picture: Bitmap? = null
    private var title = ""
    private var stay = 0L
    private var view: Picture? = null
    private var opened: CountDownLatch? = null
    @Volatile private var problem: String? = null
    private val over = Runnable { leave() }

    /** Shows it and returns once it is in view; what went wrong otherwise. Not for the main thread. */
    fun open(picture: Bitmap, title: String, stay: Long): String? {
        val latch = CountDownLatch(1)
        main.post {
            problem = "it did not appear in time"
            remove()
            this.picture = picture; this.title = title; this.stay = stay
            val (w, h) = fitted(picture.width, picture.height)
            wide = w + 2 * EDGE; high = h + EDGE + if (title.isEmpty()) EDGE else TITLE
            opened = latch
            try { RoomActivity.start(service, this) } catch (e: RuntimeException) { problem = "$e"; latch.countDown() }
        }
        val asking = !RoomActivity.allowed(service)
        if (!latch.await(if (asking) 45 else 8, TimeUnit.SECONDS)) main.post { if (opened === latch) remove() }
        return problem
    }

    override fun roomReady(room: RoomActivity): View? {
        val picture = picture
        if (this.room !== room || picture == null) return null
        main.postDelayed({ if (this.room === room) {
            room.pin(SystemClock.elapsedRealtimeNanos())
            // Who moves it wants to keep looking at it.
            room.free { held -> main.removeCallbacks(over); if (!held) main.postDelayed(over, max(stay, Look.KEEP_MS)) }
        } }, SETTLE_MS)
        main.postDelayed(over, stay + SETTLE_MS)
        problem = null; opened?.countDown()
        return Picture(room, picture, title).also { view = it; it.setOnClickListener { leave() } }
    }
    override fun roomFailed() { problem = "the wearer has not allowed the head position, which is needed to place it"; opened?.countDown(); room = null; remove() }
    override fun roomGone() { room = null; remove() }

    fun close() { main.post(::leave) }
    private fun leave() {
        val old = view ?: return remove()
        if (old.leaving == 0L) { old.leaving = SystemClock.uptimeMillis(); main.postDelayed({ if (view === old) remove() }, 350) }
    }
    private fun remove() {
        main.removeCallbacks(over)
        if (view != null) Log.i("AuraPilot", "picture over: drawn $drawings times")
        view = null; picture = null; opened = null; drawings = 0
        room?.finish(); room = null
    }

    private inner class Picture(context: Context, private val picture: Bitmap, private val title: String) : View(context) {
        var leaving = 0L
        private val art = ShowArt()
        private val begun = SystemClock.uptimeMillis()
        override fun onDraw(canvas: Canvas) {
            drawings++
            val now = SystemClock.uptimeMillis()
            canvas.scale(width / wide.toFloat(), height / high.toFloat())
            art.draw(canvas, wide.toFloat(), high.toFloat(), picture, title, now - begun, if (leaving == 0L) 1f else 1 - (now - leaving) / 300f)
            postInvalidateOnAnimation()
        }
    }

    companion object {
        const val EDGE = 34
        const val TITLE = 84
        private const val SETTLE_MS = 500L
        private const val LONGEST = 2_048

        /** Null when these are not the bytes of a picture. */
        fun decode(bytes: ByteArray): Bitmap? {
            val whole = BitmapFactory.Options().apply { inJustDecodeBounds = true }.also { BitmapFactory.decodeByteArray(bytes, 0, bytes.size, it) }
            if (whole.outWidth <= 0 || whole.outHeight <= 0) return null
            var by = 1; while (max(whole.outWidth, whole.outHeight) / by > LONGEST) by *= 2
            return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = by })
        }
    }
}

/** Draws the picture as it is built up line by line inside its frame. */
class ShowArt {
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val image = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL); textSize = 32f }
    private val path = Path()

    fun draw(c: Canvas, w: Float, h: Float, picture: Bitmap, title: String, age: Long, shown: Float) {
        val a = shown.coerceIn(0f, 1f)
        if (a <= 0) return
        val e = Show.EDGE.toFloat()
        val box = RectF(e, e, w - e, h - if (title.isEmpty()) e else Show.TITLE.toFloat())
        val open = ramp(age, 320).let { 1 - (1 - it) * (1 - it) }
        val frame = RectF(box).apply { inset((1 - open) * box.width() * 0.45f - 12, (1 - open) * box.height() * 0.45f - 12) }
        val built = ramp(age - 260, 900); val at = box.top + box.height() * built
        if (built > 0) {
            c.save(); c.clipRect(box.left, box.top, box.right, at)
            fill.color = Color.argb((a * 255).toInt(), 6, 19, 28); c.drawRect(box, fill) // see-through pictures stay readable
            image.alpha = (a * 255).toInt(); c.drawBitmap(picture, null, box, image)
            c.restore()
        }
        if (built > 0 && built < 1) {
            fill.shader = LinearGradient(0f, at - 90, 0f, at, shade(Hud.CYAN, 0f), shade(Hud.CYAN, 0.45f * a), Shader.TileMode.CLAMP)
            c.drawRect(box.left, max(box.top, at - 90), box.right, at, fill); fill.shader = null
            stroke(4f, Hud.WHITE, a); c.drawLine(box.left, at, box.right, at, line)
        }
        stroke(10f, Hud.CYAN, a * 0.22f); corners(c, frame); stroke(4f, Hud.WHITE, a); corners(c, frame)
        if (title.isNotEmpty()) {
            val b = a * ramp(age - 900, 300)
            val words = android.text.TextUtils.ellipsize(title, android.text.TextPaint(text), box.width() - 24, android.text.TextUtils.TruncateAt.END).toString()
            text.color = shade(Hud.WHITE, b); c.drawText(words, box.left + 4, box.bottom + 54, text)
        }
    }
    private fun corners(c: Canvas, r: RectF) {
        val arm = (min(r.width(), r.height()) * 0.16f).coerceIn(12f, 52f)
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
}
