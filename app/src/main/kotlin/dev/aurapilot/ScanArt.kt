package dev.aurapilot

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** A found thing on the display. [age] and [gone] are milliseconds since it was first and last seen. */
class Mark(val id: Int, val label: String, val score: Float, val box: RectF, val age: Long, val gone: Long)

/** All that one moment of the scan shows. */
class ScanMoment(val age: Long, val left: Long, val whole: Long, val count: Int, /** Whether a found thing is straight ahead. */ val aimed: Boolean, /** Degrees to the right of where it began. */ val heading: Float?, val clock: String, val battery: Int)

/** Draws the scan over the room. The display adds light to what is behind it, so everything is thin bright line, and black is clear. */
class ScanArt {
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL) }
    private val path = Path()
    private val labels = mutableListOf<RectF>()
    private val chosen = HashMap<Int, Int>() // where each name was put, so that it stays there

    /** What goes along with the head: time, direction and how many things were found. */
    fun draw(c: Canvas, w: Float, h: Float, m: ScanMoment) {
        val shown = min(ramp(m.age, 350), ramp(m.left, 350))
        if (shown <= 0) return
        frame(c, w, h, shown)
        m.heading?.let { compass(c, w / 2, 34f, it, shown) }
        status(c, w, h, m, shown)
        if (!m.aimed) reticle(c, w / 2, h / 2, shown)
        if (m.age < SWEEP_MS) sweep(c, w, h, m.age / SWEEP_MS.toFloat())
    }

    /** One found thing with its name, by itself in a drawing [w] by [h]. [others] are the frames around it, which the name keeps clear of. */
    fun one(c: Canvas, w: Float, h: Float, mark: Mark, looked: Boolean, shown: Float, others: List<RectF>) { labels.clear(); target(c, w, h, mark, looked, shown, others) }

    private fun frame(c: Canvas, w: Float, h: Float, a: Float) {
        val open = 1 - (1 - a) * (1 - a)
        val x = w / 2 - (w / 2 - 10) * open; val y = h / 2 - (h / 2 - 10) * open
        corners(c, RectF(x, y, w - x, h - y), 46f, 2.5f, Hud.CYAN, a * 0.55f)
    }

    private fun sweep(c: Canvas, w: Float, h: Float, t: Float) {
        val x = w * t; val a = 1 - t * t * t
        fill.shader = LinearGradient(x - 220, 0f, x, 0f, shade(Hud.CYAN, 0f), shade(Hud.CYAN, 0.38f * a), Shader.TileMode.CLAMP)
        c.drawRect(max(0f, x - 220), 12f, x, h - 12, fill)
        fill.shader = null
        stroke(3f, Hud.WHITE, a); c.drawLine(x, 12f, x, h - 12, line)
    }

    private fun compass(c: Canvas, x: Float, y: Float, heading: Float, a: Float) {
        val reach = 32f; val step = 6.4f
        for (degree in (Math.ceil((heading - reach) / 5.0).toInt() * 5)..(heading + reach).toInt() step 5) {
            val at = x + (degree - heading) * step
            val fade = a * (1 - abs(degree - heading) / reach)
            val name = if (degree == 0) "0" else null
            stroke(if (name != null) 3f else 2f, Hud.CYAN, fade)
            c.drawLine(at, y, at, y + if (degree % 15 == 0) 14 else 8, line)
            if (name != null) say(c, name, at, y + 38, 22f, Hud.WHITE, fade, Paint.Align.CENTER)
            else if (degree % 15 == 0) say(c, (if (degree > 0) "R" else "L") + abs(degree), at, y + 36, 17f, Hud.CYAN, fade * 0.8f, Paint.Align.CENTER)
        }
        fill.color = shade(Hud.GOLD, a)
        path.rewind(); path.moveTo(x, y - 3); path.lineTo(x - 7, y - 14); path.lineTo(x + 7, y - 14); path.close()
        c.drawPath(path, fill)
    }

    private fun status(c: Canvas, w: Float, h: Float, m: ScanMoment, a: Float) {
        val y = h - 34
        say(c, m.clock, 40f, y, 34f, Hud.WHITE, a)
        val x = 40 + text.measureText(m.clock) + 26
        stroke(2f, Hud.CYAN, a * 0.8f); c.drawRoundRect(x, y - 21, x + 40, y - 2, 4f, 4f, line)
        fill.color = shade(if (m.battery < 20) Hud.GOLD else Hud.CYAN, a * 0.9f)
        c.drawRect(x + 4, y - 17, x + 4 + 32 * m.battery.coerceIn(0, 100) / 100f, y - 6, fill)
        say(c, "${m.battery}%", x + 50, y - 3, 21f, Hud.CYAN, a)
        val count = m.count
        say(c, if (count == 0) "SCANNING" else "TARGETS  %02d".format(count), w - 40, y - 12, 24f, if (count == 0) Hud.CYAN else Hud.WHITE, a, Paint.Align.RIGHT)
        stroke(2f, Hud.CYAN, a * 0.3f); c.drawLine(w - 240, y, w - 40, y, line)
        stroke(3f, Hud.CYAN, a); c.drawLine(w - 40 - 200f * m.left.coerceIn(0, m.whole) / m.whole, y, w - 40, y, line)
    }

    private fun reticle(c: Canvas, x: Float, y: Float, a: Float) {
        stroke(2f, Hud.CYAN, a * 0.5f)
        for (i in 0..3) { c.save(); c.rotate(i * 90f, x, y); c.drawLine(x + 12, y, x + 24, y, line); c.restore() }
    }

    private fun target(c: Canvas, w: Float, h: Float, mark: Mark, looked: Boolean, shown: Float, others: List<RectF>) {
        val a = shown * ramp(mark.age, 120) * (1 - ramp(mark.gone - 200, 300))
        if (a <= 0) return
        val lock = 1 - ramp(mark.age, 320); val apart = 46 * lock * lock
        val box = RectF(mark.box).apply { inset(-apart, -apart) }
        box.set(max(24f, box.left), max(24f, box.top), min(w - 24, box.right), min(h - 24, box.bottom))
        if (box.width() < 24 || box.height() < 24) return
        val color = if (looked) Hud.WHITE else Hud.CYAN
        val arm = (min(box.width(), box.height()) * 0.24f).coerceIn(12f, 44f)
        stroke(9f, Hud.CYAN, a * 0.22f); corners(c, box, arm)
        corners(c, box, arm, if (looked) 4f else 3f, color, a)
        if (lock in 0.001f..0.5f) { fill.color = shade(Hud.CYAN, a * lock * 0.35f); c.drawRect(box, fill) }
        if (looked) {
            val r = 20f; val turn = mark.age * 0.12f % 360
            stroke(2.5f, Hud.WHITE, a * 0.9f)
            for (i in 0..2) c.drawArc(box.centerX() - r, box.centerY() - r, box.centerX() + r, box.centerY() + r, turn + i * 120, 70f, false, line)
            fill.color = shade(Hud.WHITE, a); c.drawCircle(box.centerX(), box.centerY(), 3f, fill)
        }
        label(c, w, h, mark, box, looked, a, others)
    }

    /** A line leads from the frame to the name, on whichever side has room. */
    private fun label(c: Canvas, w: Float, h: Float, mark: Mark, box: RectF, looked: Boolean, a: Float, others: List<RectF>) {
        val name = mark.label.uppercase(); val local = JAPANESE[mark.label]
        val size = if (looked) 30f else 24f
        text.textSize = size
        val wide = max(text.measureText(name) + 74, 150f); val high = size + 34
        val places = listOf(box.right + 34 to box.top - 8, box.left - 34 - wide to box.top - 8, box.right + 34 to box.bottom - high, box.left - 34 - wide to box.bottom - high,
            box.left to box.bottom + 10, box.left to box.top - high - 6, box.left + 14 to box.top + 14)
        val free = places.mapIndexed { i, (x, y) -> i to RectF(x, y, x + wide, y + high) }.filter { (_, r) -> r.left >= 20 && r.right <= w - 20 && r.top >= 80 && r.bottom <= h - 76 && labels.none { RectF.intersects(it, r) } }
        fun hidden(r: RectF) = others.sumOf { (max(0f, min(it.right, r.right) - max(it.left, r.left)) * max(0f, min(it.bottom, r.bottom) - max(it.top, r.top))).toDouble() }
        val usual = free.firstOrNull { it.first == chosen[mark.id] && hidden(it.second) < 0.4 * wide * high }
        val (place, at) = usual ?: free.minByOrNull { hidden(it.second) } ?: return
        chosen[mark.id] = place
        labels += at
        val grow = ramp(mark.age - 180, 220)
        if (grow <= 0) return
        val y = at.top + size + 6
        val right = at.left >= box.right; val outside = right || at.right <= box.left
        val from = if (right) at.left else at.right; val to = if (right) at.right else at.left
        stroke(2f, Hud.CYAN, a * 0.9f)
        if (outside) c.drawLine(if (right) box.right else box.left, y.coerceIn(box.top, box.bottom), from, y, line)
        c.drawLine(from, y, from + (to - from) * grow, y, line)
        val type = a * ramp(mark.age - 260, 160)
        say(c, name, at.left + 4, y - 7, size, Hud.WHITE, type)
        say(c, "${(mark.score * 100).toInt()}%", at.right, y - 7, size * 0.72f, Hud.CYAN, type, Paint.Align.RIGHT)
        if (local != null) say(c, local, at.left + 4, y + 22, 19f, Hud.CYAN, type)
    }

    private fun corners(c: Canvas, r: RectF, arm: Float, width: Float, color: Int, a: Float) { stroke(width, color, a); corners(c, r, arm) }
    private fun corners(c: Canvas, r: RectF, arm: Float) {
        path.rewind()
        path.moveTo(r.left, r.top + arm); path.lineTo(r.left, r.top); path.lineTo(r.left + arm, r.top)
        path.moveTo(r.right - arm, r.top); path.lineTo(r.right, r.top); path.lineTo(r.right, r.top + arm)
        path.moveTo(r.right, r.bottom - arm); path.lineTo(r.right, r.bottom); path.lineTo(r.right - arm, r.bottom)
        path.moveTo(r.left + arm, r.bottom); path.lineTo(r.left, r.bottom); path.lineTo(r.left, r.bottom - arm)
        c.drawPath(path, line)
    }

    private fun say(c: Canvas, words: String, x: Float, y: Float, size: Float, color: Int, a: Float, align: Paint.Align = Paint.Align.LEFT) {
        text.textSize = size; text.color = shade(color, a); text.textAlign = align
        c.drawText(words, x, y, text)
        text.textAlign = Paint.Align.LEFT
    }
    private fun stroke(width: Float, color: Int, a: Float) { line.strokeWidth = width; line.color = shade(color, a) }
    private fun ramp(ms: Long, over: Int) = (ms / over.toFloat()).coerceIn(0f, 1f)
    private fun shade(color: Int, a: Float) = Color.argb((a.coerceIn(0f, 1f) * 255).toInt(), Color.red(color), Color.green(color), Color.blue(color))

    companion object {
        private const val SWEEP_MS = 1_000L
        /** The names the model knows. */
        val JAPANESE = ("person=人,bicycle=自転車,car=車,motorcycle=バイク,airplane=飛行機,bus=バス,train=電車,truck=トラック,boat=船,traffic light=信号機," +
            "fire hydrant=消火栓,stop sign=停止標識,parking meter=パーキングメーター,bench=ベンチ,bird=鳥,cat=猫,dog=犬,horse=馬,sheep=羊,cow=牛,elephant=ゾウ," +
            "bear=クマ,zebra=シマウマ,giraffe=キリン,backpack=リュック,umbrella=傘,handbag=バッグ,tie=ネクタイ,suitcase=スーツケース,frisbee=フリスビー,skis=スキー板," +
            "snowboard=スノーボード,sports ball=ボール,kite=凧,baseball bat=バット,baseball glove=グローブ,skateboard=スケートボード,surfboard=サーフボード," +
            "tennis racket=ラケット,bottle=ボトル,wine glass=ワイングラス,cup=カップ,fork=フォーク,knife=ナイフ,spoon=スプーン,bowl=ボウル,banana=バナナ,apple=リンゴ," +
            "sandwich=サンドイッチ,orange=オレンジ,broccoli=ブロッコリー,carrot=ニンジン,hot dog=ホットドッグ,pizza=ピザ,donut=ドーナツ,cake=ケーキ,chair=椅子,couch=ソファ," +
            "potted plant=観葉植物,bed=ベッド,dining table=テーブル,toilet=トイレ,tv=モニター,laptop=ノートパソコン,mouse=マウス,remote=リモコン,keyboard=キーボード," +
            "cell phone=スマホ,microwave=電子レンジ,oven=オーブン,toaster=トースター,sink=シンク,refrigerator=冷蔵庫,book=本,clock=時計,vase=花瓶,scissors=はさみ," +
            "teddy bear=ぬいぐるみ,hair drier=ドライヤー,toothbrush=歯ブラシ").split(",").associate { it.substringBefore("=") to it.substringAfter("=") }
    }
}
