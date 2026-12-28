package dev.aurapilot

import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/** Directions in the room as an angle to the right and one down, in radians, so that things found there can be compared like places in a picture. */
object Bearing {
    fun of(x: Float, y: Float, z: Float): Pair<Float, Float> {
        val n = sqrt(x * x + y * y + z * z)
        return atan2(x, -z) to -asin((y / n).coerceIn(-1f, 1f))
    }
    /** The direction again: right, up and back. */
    fun toward(right: Float, down: Float) = floatArrayOf(sin(right) * cos(down), -sin(down), -cos(right) * cos(down))

    /** The same direction, turned by whole circles until it is the one nearest to [near]. */
    fun near(right: Float, near: Float): Float { val whole = (2 * Math.PI).toFloat(); return right - whole * Math.round((right - near) / whole) }

    /** Right, up and back of a place in a picture, for a camera that sees [wide] across at one step away. */
    fun ray(x: Float, y: Float, wide: Float, ratio: Float, dx: Float = 0f, dy: Float = 0f) = floatArrayOf((x - 0.5f) * wide + dx, -((y - 0.5f) * wide * ratio + dy), -1f)

    /** Whether the direction ([x], [y], [z]), as seen by the camera, lies well inside its picture. */
    fun inside(x: Float, y: Float, z: Float, wide: Float, ratio: Float) = z < -0.1f && abs(x / z) < wide * 0.42f && abs(y / z) < wide * ratio * 0.42f
}
