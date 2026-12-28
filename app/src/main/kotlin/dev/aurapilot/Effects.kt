package dev.aurapilot

import android.accessibilityservice.AccessibilityService
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.PorterDuff
import android.graphics.RectF
import android.graphics.Shader
import android.os.SystemClock
import android.util.Log
import android.view.Surface
import android.view.SurfaceControl
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import kotlin.math.PI
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * Light on the panel that is being operated: what is read, pressed or typed into. It is attached to that panel, so it
 * adds nothing to the room and moves along, and it is only a picture: it cannot take a touch.
 */
class Effects(private val service: AccessibilityService) {
    enum class Kind(val ms: Long, val lead: Long = 0) {
        /** The lead is how long the effect runs before the action itself. */
        PRESS(620, 340), HOLD(900, 340), TYPE(800, 260), ASK(1_100), SCROLL(520), READ(900), OPEN(800), SHOT(450),
    }

    /** One picture layer, used again and again: Android keeps dropped ones for a while, with all their pixels. */
    private class Layer(val control: SurfaceControl, val width: Int, val height: Int) { val surface = Surface(control) }

    private val worker = Executors.newSingleThreadScheduledExecutor { Thread(it, "effects").apply { isDaemon = true } }
    @Volatile private var running: Future<*>? = null
    @Volatile private var stop = false
    private var layer: Layer? = null // only on the worker
    private var leaving: Future<*>? = null
    private var readAt = 0L

    /** Shows [kind] over [target], in the panel's own pixels, and returns when the action may follow. */
    @Synchronized fun show(kind: Kind, panel: Panel, target: Box, down: Boolean = true) {
        if (!Muse.get(service).effectsWanted || target.area <= 0 || panel.box.area <= 0) return
        val now = SystemClock.uptimeMillis()
        if (kind == Kind.READ) { if (now - readAt < READ_EVERY_MS) return; readAt = now }
        clear()
        stop = false
        if (kind != Kind.READ && kind != Kind.SCROLL) Muse.get(service).voice.tick()
        running = worker.submit { try { play(kind, panel, target, down) } catch (e: Exception) { Log.w("AuraPilot", "no effect: $e"); drop() } }
        SystemClock.sleep(kind.lead)
    }

    /** Stops what is showing. */
    fun clear() { stop = true; runCatching { running?.get() }; running = null }
    fun close() { stop = true; runCatching { worker.execute(::drop) }; worker.shutdown() }

    private fun play(kind: Kind, panel: Panel, target: Box, down: Boolean) {
        leaving?.cancel(false)
        val layer = layerFor(panel.box.right - panel.box.left, panel.box.bottom - panel.box.top)
        val box = RectF(target.left.toFloat(), target.top.toFloat(), target.right.toFloat(), target.bottom.toFloat())
        val margin = effectMargin(kind, target).toFloat()
        draw(layer) {}
        service.attachAccessibilityOverlayToWindow(panel.id, layer.control)
        SurfaceControl.Transaction().use { it.setLayer(layer.control, 1).setVisibility(layer.control, true).apply() }
        val start = SystemClock.uptimeMillis()
        while (!stop) {
            val t = (SystemClock.uptimeMillis() - start) / kind.ms.toFloat()
            if (t >= 1) break
            draw(layer) { EffectArt.draw(it, kind, t, box, margin, down) }
            SystemClock.sleep(8)
        }
        SurfaceControl.Transaction().use { it.setVisibility(layer.control, false).apply() }
        leaving = worker.schedule(::drop, KEEP_MS, TimeUnit.MILLISECONDS)
    }

    private fun draw(layer: Layer, art: (Canvas) -> Unit) {
        val canvas = layer.surface.lockHardwareCanvas()
        try { canvas.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR); art(canvas) } finally { layer.surface.unlockCanvasAndPost(canvas) }
    }

    private fun layerFor(width: Int, height: Int): Layer {
        layer?.let { if (it.width == width && it.height == height) return it }
        drop()
        val control = SurfaceControl.Builder().setName("Agent effect").setBufferSize(width, height).setFormat(PixelFormat.RGBA_8888).build()
        return Layer(control, width, height).also { layer = it }
    }

    private fun drop() {
        val old = layer ?: return
        layer = null
        SurfaceControl.Transaction().use { it.reparent(old.control, null).apply() }
        old.surface.release()
        old.control.release()
    }

    private companion object { const val READ_EVERY_MS = 4_000L; const val KEEP_MS = 10_000L }
}

/** Room around the target for what closes in on it. Whole panels are drawn within their own edges. */
internal fun effectMargin(kind: Effects.Kind, target: Box): Int = when (kind) {
    Effects.Kind.PRESS, Effects.Kind.HOLD, Effects.Kind.TYPE, Effects.Kind.ASK -> max(48, min(target.right - target.left, target.bottom - target.top) / 2).coerceAtMost(120)
    else -> 0
}

/** The drawings; [draw] is a pure function of time, so single frames can be checked. */
internal object EffectArt {
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)

    fun draw(canvas: Canvas, kind: Effects.Kind, t: Float, box: RectF, margin: Float, down: Boolean) {
        val out = min(1f, (1 - t) / 0.3f)
        when (kind) {
            Effects.Kind.PRESS -> aim(canvas, box, margin, t, out, Hud.CYAN, landsAt = 0.5f)
            Effects.Kind.ASK -> aim(canvas, box, margin, t, out * (0.65f + 0.35f * sin(t * 6 * PI.toFloat())), Hud.GOLD, landsAt = 0.3f, flash = false)
            Effects.Kind.HOLD -> {
                aim(canvas, box, margin, t, out, Hud.CYAN, landsAt = 0.35f, flash = false)
                val r = min(margin * 0.9f, 60f)
                stroke(Hud.WHITE, out, 6f)
                canvas.drawArc(box.centerX() - r, box.centerY() - r, box.centerX() + r, box.centerY() + r, -90f, 360 * ((t - 0.35f) / 0.5f).coerceIn(0f, 1f), false, line)
            }
            Effects.Kind.TYPE -> {
                aim(canvas, box, margin, t, out, Hud.CYAN, landsAt = 0.3f, flash = false)
                stroke(Hud.WHITE, out, 5f)
                canvas.drawLine(box.left, box.bottom + 8, box.left + box.width() * ease((t - 0.25f) / 0.5f), box.bottom + 8, line)
            }
            Effects.Kind.SCROLL -> chevrons(canvas, box, t, down)
            Effects.Kind.READ -> scan(canvas, box, t)
            Effects.Kind.OPEN -> {
                val s = ease(t / 0.55f)
                corners(canvas, inset(box, 10f + (1 - s) * min(box.width(), box.height()) * 0.35f), 0.05f + 0.13f * s, Hud.CYAN, out, 7f)
                glow(canvas, box, Hud.CYAN, 0.16f * (1 - t))
            }
            Effects.Kind.SHOT -> { glow(canvas, box, Hud.WHITE, 0.45f * (1 - t) * (1 - t)); corners(canvas, inset(box, 14f), 0.12f, Hud.WHITE, out, 7f) }
        }
    }

    /** Corners close in on a control, then a flash runs outward from it. */
    private fun aim(canvas: Canvas, box: RectF, margin: Float, t: Float, alpha: Float, color: Int, landsAt: Float, flash: Boolean = true) {
        val near = ease(t / landsAt)
        val gap = 8f + (margin - 14f) * (1 - near)
        corners(canvas, inset(box, -gap), 0.28f, color, alpha * min(1f, t / 0.1f), 6f)
        if (!flash || t < landsAt) return
        val x = (t - landsAt) / (1 - landsAt)
        glow(canvas, box, color, 0.4f * (1 - x))
        stroke(Hud.WHITE, (1 - x), 4f)
        val ring = inset(box, -(margin - 6f) * x)
        canvas.drawRoundRect(ring, 18f, 18f, line)
    }

    private fun corners(canvas: Canvas, r: RectF, share: Float, color: Int, alpha: Float, width: Float) {
        val len = (min(r.width(), r.height()) * share).coerceIn(14f, 90f)
        fun all() { for ((x, sx) in listOf(r.left to 1, r.right to -1)) for ((y, sy) in listOf(r.top to 1, r.bottom to -1)) {
            canvas.drawLine(x, y, x + sx * len, y, line); canvas.drawLine(x, y, x, y + sy * len, line)
        } }
        stroke(color, alpha * 0.3f, width * 2.6f); all()
        stroke(color, alpha, width); all()
    }

    private fun scan(canvas: Canvas, box: RectF, t: Float) {
        val y = box.top + box.height() * ease(t / 0.9f)
        val alpha = sin(min(1f, t) * PI.toFloat())
        val tail = box.height() * 0.22f
        fill.shader = LinearGradient(0f, y - tail, 0f, y, 0, shade(Hud.CYAN, 0.6f * alpha), Shader.TileMode.CLAMP)
        canvas.drawRect(box.left, max(box.top, y - tail), box.right, y, fill)
        fill.shader = null
        stroke(Hud.WHITE, alpha, 4f)
        canvas.drawLine(box.left, y, box.right, y, line)
        corners(canvas, inset(box, 10f), 0.08f, Hud.CYAN, alpha, 5f)
    }

    private fun chevrons(canvas: Canvas, box: RectF, t: Float, down: Boolean) {
        val size = (min(box.width(), box.height()) * 0.07f).coerceIn(18f, 46f)
        repeat(3) { i ->
            val x = (t * 1.5f - i * 0.18f).coerceIn(0f, 1f)
            stroke(Hud.CYAN, sin(x * PI.toFloat()), 8f)
            val sign = if (down) 1 else -1
            val y = box.centerY() + sign * (x - 0.5f) * box.height() * 0.5f
            canvas.drawLine(box.centerX() - size, y - sign * size / 2, box.centerX(), y + sign * size / 2, line)
            canvas.drawLine(box.centerX() + size, y - sign * size / 2, box.centerX(), y + sign * size / 2, line)
        }
    }

    private fun glow(canvas: Canvas, box: RectF, color: Int, alpha: Float) { fill.color = shade(color, alpha); canvas.drawRoundRect(box, 18f, 18f, fill) }
    private fun stroke(color: Int, alpha: Float, width: Float) { line.color = shade(color, alpha); line.strokeWidth = width }
    private fun shade(color: Int, alpha: Float) = Color.argb((alpha.coerceIn(0f, 1f) * 255).toInt(), Color.red(color), Color.green(color), Color.blue(color))
    private fun inset(r: RectF, by: Float) = RectF(r).apply { inset(by, by) }
    private fun ease(x: Float): Float { val c = 1 - x.coerceIn(0f, 1f); return 1 - c * c * c }
}
