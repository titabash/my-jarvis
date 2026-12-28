package dev.aurapilot

import android.content.Context
import android.graphics.Bitmap
import com.google.mediapipe.framework.image.BitmapImageBuilder
import com.google.mediapipe.framework.image.ByteBufferExtractor
import com.google.mediapipe.tasks.components.containers.NormalizedKeypoint
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.vision.interactivesegmenter.InteractiveSegmenter
import com.google.mediapipe.tasks.vision.interactivesegmenter.InteractiveSegmenterOptions
import com.google.mediapipe.tasks.vision.interactivesegmenter.Stroke
import kotlin.math.abs

/** The shape of one thing in a picture. */
object Outline {
    /** The shapes in one picture, as x, y, x, y… from 0 to 1 across it. Works on the glasses only. */
    class Shapes(context: Context, picture: Bitmap) : AutoCloseable {
        private val model = InteractiveSegmenter.createFromOptions(context, InteractiveSegmenterOptions.builder()
            .setBaseOptions(BaseOptions.builder().setModelAssetPath("interactive_segmentation.task").build()).build())
        init { try { model.setImage(BitmapImageBuilder(picture).build()) } catch (e: Throwable) { model.close(); throw e } }
        /** What lies at ([x], [y]); null when nothing stands out there. */
        fun at(x: Float, y: Float) = marked(listOf(Stroke.BrushMode.POSITIVE to listOf(x to y)), x, y)

        /** The whole of the thing that takes up the place [s], not just the part in its middle; null when no shape fits it. */
        fun of(s: Sighting): FloatArray? {
            val x = (s.left + s.right) / 2; val y = (s.top + s.bottom) / 2; val w = s.right - s.left; val h = s.bottom - s.top
            val ring = (0..24).map { val t = it / 24.0 * 2 * Math.PI; (x + w * 0.52f * Math.cos(t).toFloat()).coerceIn(0f, 1f) to (y + h * 0.52f * Math.sin(t).toFloat()).coerceIn(0f, 1f) }
            val across = (-3..3).map { x + w * 0.11f * it to y } + (-3..3).map { x to y + h * 0.11f * it }
            var best: FloatArray? = null; var fit = FITS
            val round = Stroke.BrushMode.LASSO to ring; val cross = Stroke.BrushMode.POSITIVE to across; val tap = Stroke.BrushMode.POSITIVE to listOf(x to y)
            for (marks in listOf(listOf(round), listOf(round, cross), listOf(cross), listOf(tap))) {
                val line = marked(marks, x, y) ?: continue
                val now = Things.bounds(line).overlap(s) * (0.6f + 0.4f * tidy(line))
                android.util.Log.d("AuraPilot", "shape by ${marks.map { it.first }} fits %.2f".format(now))
                if (now > fit) { fit = now; best = line }
                if (fit > 0.85f) break
            }
            return best
        }

        /** What is straight ahead when nothing is known about it: the tidiest of several tries. */
        fun ahead(): FloatArray? {
            val small = (-2..2).map { 0.5f + 0.02f * it to 0.5f } + (-2..2).map { 0.5f to 0.5f + 0.03f * it }
            fun ring(r: Float) = (0..24).map { val t = it / 24.0 * 2 * Math.PI; 0.5f + r * 0.6f * Math.cos(t).toFloat() to 0.5f + r * Math.sin(t).toFloat() }
            var best: FloatArray? = null; var most = 0.35f
            for (mark in listOf(Stroke.BrushMode.POSITIVE to listOf(0.5f to 0.5f), Stroke.BrushMode.POSITIVE to small, Stroke.BrushMode.LASSO to ring(0.2f), Stroke.BrushMode.LASSO to ring(0.36f))) {
                val line = marked(listOf(mark), 0.5f, 0.5f) ?: continue
                val now = tidy(line)
                android.util.Log.d("AuraPilot", "shape ahead by ${mark.first} is tidy to %.2f".format(now))
                if (now > most) { most = now; best = line }
                if (most > 0.85f) break
            }
            return best
        }

        private fun marked(marks: List<Pair<Stroke.BrushMode, List<Pair<Float, Float>>>>, x: Float, y: Float): FloatArray? {
            val strokes = marks.map { (mode, points) -> Stroke.builder().setBrushMode(mode).setPoints(points.map { NormalizedKeypoint.create(it.first, it.second) }).setCompleted(true).build() }
            return model.segment(strokes).use { mask ->
                val sure = ByteBufferExtractor.extract(mask).asFloatBuffer()
                val step = maxOf(1, mask.width / 320); val w = mask.width / step; val h = mask.height / step
                around(BooleanArray(w * h) { sure.get(it / w * step * mask.width + it % w * step) > 0.5f }, w, h, (x * w).toInt(), (y * h).toInt())
            }
        }
        override fun close() = model.close()
    }

    /** How well a shape has to fill the place the thing takes up. */
    private const val FITS = 0.4f

    /** Whether a line looks like the outline of one thing. */
    fun clean(line: FloatArray) = tidy(line) > 0.72f

    /** From 0 to 1: how much a line looks like the outline of one thing, not running off the picture and without deep bays. */
    fun tidy(line: FloatArray): Float {
        val b = Things.bounds(line); val e = 0.012f
        val cut = listOf(b.left, b.top, 1 - b.right, 1 - b.bottom).count { it < e }
        if (cut > 2) return 0f
        val points = (0 until line.size / 2).map { line[it * 2] to line[it * 2 + 1] }
        fun area(p: List<Pair<Float, Float>>) = abs(p.indices.sumOf { i -> val a = p[i]; val c = p[(i + 1) % p.size]; (a.first * c.second - c.first * a.second).toDouble() }) / 2
        fun turn(o: Pair<Float, Float>, a: Pair<Float, Float>, c: Pair<Float, Float>) = (a.first - o.first) * (c.second - o.second) - (a.second - o.second) * (c.first - o.first)
        fun half(p: List<Pair<Float, Float>>) = mutableListOf<Pair<Float, Float>>().also { h -> for (q in p) { while (h.size > 1 && turn(h[h.size - 2], h[h.size - 1], q) <= 0) h.removeAt(h.size - 1); h += q } }.dropLast(1)
        val sorted = points.sortedWith(compareBy({ it.first }, { it.second }))
        val band = area(half(sorted) + half(sorted.reversed())) // as a rubber band around it
        return if (band <= 0) 0f else (area(points) / band).toFloat() * if (cut == 2) 0.7f else 1f
    }

    /** The outer line around the connected area at or next to ([x], [y]) in a grid. */
    fun around(inside: BooleanArray, w: Int, h: Int, x: Int, y: Int): FloatArray? {
        val near = w / 16
        val start = inside.indices.filter { inside[it] && abs(it % w - x) <= near && abs(it / w - y) <= near }
            .minByOrNull { val dx = it % w - x; val dy = it / w - y; dx * dx + dy * dy } ?: return null
        val area = BooleanArray(w * h); val todo = ArrayDeque(listOf(start)); area[start] = true; var count = 0
        while (todo.isNotEmpty()) {
            val at = todo.removeLast(); count++
            fun go(ok: Boolean, to: Int) { if (ok && inside[to] && !area[to]) { area[to] = true; todo += to } }
            go(at % w > 0, at - 1); go(at % w < w - 1, at + 1); go(at >= w, at - w); go(at < w * (h - 1), at + w)
        }
        // A speck says nothing, and nearly everything is the background.
        if (count < w * h / 700 || count > w * h * 0.65f) return null
        // The sides of cells that border on the outside, each leading on to the next, clockwise.
        val next = HashMap<Int, MutableList<Int>>(); val n = w + 1
        fun side(from: Int, to: Int) { next.getOrPut(from) { mutableListOf() } += to }
        for (at in area.indices) if (area[at]) {
            val cx = at % w; val cy = at / w; val p = cy * n + cx
            if (cy == 0 || !area[at - w]) side(p, p + 1)
            if (cx == w - 1 || !area[at + 1]) side(p + 1, p + 1 + n)
            if (cy == h - 1 || !area[at + w]) side(p + 1 + n, p + n)
            if (cx == 0 || !area[at - 1]) side(p + n, p)
        }
        var longest = emptyList<Int>()
        while (next.isNotEmpty()) {
            val first = next.keys.first(); val loop = mutableListOf<Int>(); var at = first
            do { loop += at; val on = next[at] ?: break; val to = on.removeAt(on.size - 1); if (on.isEmpty()) next.remove(at); at = to } while (at != first)
            if (loop.size > longest.size) longest = loop
        }
        if (longest.size < 12) return null
        // Steps between cells become a smooth line.
        val reach = 6; val size = longest.size
        val points = (0 until size step 3).map { i ->
            var sx = 0f; var sy = 0f
            for (k in -reach..reach) { val p = longest[Math.floorMod(i + k, size)]; sx += p % n; sy += p / n }
            sx / (2 * reach + 1) / w to sy / (2 * reach + 1) / h
        }
        return FloatArray(points.size * 2) { if (it % 2 == 0) points[it / 2].first else points[it / 2].second }
    }
}
