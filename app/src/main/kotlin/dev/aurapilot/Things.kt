package dev.aurapilot

import android.content.Context
import android.graphics.Bitmap
import com.google.mediapipe.framework.image.BitmapImageBuilder

/** The things in one picture, also those the detector has no name for. Works on the glasses only. */
object Things {
    /** The things' names in the user's language, by the model's English ones; none for English. */
    fun names(context: Context) = context.getString(R.string.thing_names).split(",").filter { "=" in it }.associate { it.substringBefore("=") to it.substringAfter("=") }

    /** From this score on a name is believed; below it, only that there may be something. */
    const val SURE = 0.5f
    private const val MAYBE = 0.18f

    /** The whole picture and, for the smaller things, six overlapping parts of it: left, top, right, bottom. */
    val PARTS = listOf(floatArrayOf(0f, 0f, 1f, 1f)) + listOf(0f, 0.42f).flatMap { y -> listOf(0f, 0.28f, 0.56f).map { x -> floatArrayOf(x, y, x + 0.44f, y + 0.58f) } }

    fun find(context: Context, picture: Bitmap): List<Sighting> = Scan.detector(context, MAYBE, live = false).use { detector ->
        merged(PARTS.flatMap { p ->
            val x = (p[0] * picture.width).toInt(); val y = (p[1] * picture.height).toInt()
            val w = ((p[2] - p[0]) * picture.width).toInt(); val h = ((p[3] - p[1]) * picture.height).toInt()
            val part = Bitmap.createBitmap(picture, x, y, w, h)
            detector.detect(BitmapImageBuilder(part).build()).detections().map { found ->
                val box = found.boundingBox(); val name = found.categories()[0]
                part(p, Sighting(name.categoryName(), name.score(), box.left / w, box.top / h, box.right / w, box.bottom / h))
            }.also { if (part !== picture) part.recycle() }
        }.filterNotNull())
    }

    /** From a place in the part [p] to one in the picture; null when the part's edge cuts the thing off. */
    fun part(p: FloatArray, s: Sighting): Sighting? {
        val e = 0.015f
        if (s.left < e && p[0] > 0 || s.top < e && p[1] > 0 || s.right > 1 - e && p[2] < 0.99f || s.bottom > 1 - e && p[3] < 0.99f) return null
        val w = p[2] - p[0]; val h = p[3] - p[1]
        return s.copy(left = p[0] + s.left * w, top = p[1] + s.top * h, right = p[0] + s.right * w, bottom = p[1] + s.bottom * h)
    }

    /** Each thing once, the surest first. */
    fun merged(all: List<Sighting>): List<Sighting> {
        val kept = mutableListOf<Sighting>()
        for (s in all.sortedByDescending { it.score }) {
            val size = s.size()
            if (s.score < SURE && (size > 0.3f || size < 0.0015f)) continue // the background, or a speck
            if (kept.none { it.overlap(s) > 0.45f || it.size() < 0.4f && s.within(it) > 0.8f && (s.score < SURE || s.label == it.label) }) kept += s
        }
        return kept
    }
    internal fun Sighting.size() = (right - left) * (bottom - top)
    internal fun Sighting.within(other: Sighting): Float =
        maxOf(0f, minOf(right, other.right) - maxOf(left, other.left)) * maxOf(0f, minOf(bottom, other.bottom) - maxOf(top, other.top)) / maxOf(1e-6f, size())

    /** What the outline spans, to compare it with where the thing was thought to be. */
    fun bounds(line: FloatArray): Sighting {
        val xs = line.filterIndexed { i, _ -> i % 2 == 0 }; val ys = line.filterIndexed { i, _ -> i % 2 == 1 }
        return Sighting("", 0f, xs.min(), ys.min(), xs.max(), ys.max())
    }
    /** The place of a thing without a name, when something really stands out there. */
    fun real(shapes: Outline.Shapes, s: Sighting): Sighting? =
        shapes.at((s.left + s.right) / 2, (s.top + s.bottom) / 2)?.takeIf(Outline::clean)?.let(::bounds)?.takeIf { it.overlap(s) > 0.5f }
}
