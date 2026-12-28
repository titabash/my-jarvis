package dev.aurapilot

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Handler
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/** How many display pixels lie between straight ahead and 45 degrees aside, from the panel's size and distance. */
const val DISPLAY_FOCAL = 1_566f

/** Where a thing drawn at ([x], [y]) from the middle belongs once the head has turned from [from] to [to]; null when behind. Columns are the display's right, up and back. */
fun turned(from: FloatArray, to: FloatArray, x: Float, y: Float): Pair<Float, Float>? {
    val now = Turn.back(to, Turn.apply(from, floatArrayOf(x / DISPLAY_FOCAL, -y / DISPLAY_FOCAL, -1f)))
    if (now[2] > -0.2f) return null
    return now[0] / -now[2] * DISPLAY_FOCAL to -now[1] / -now[2] * DISPLAY_FOCAL
}

/** 3x3 rotations, row by row. */
object Turn {
    val NONE get() = floatArrayOf(1f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 1f)
    fun apply(m: FloatArray, v: FloatArray) = FloatArray(3) { m[it * 3] * v[0] + m[it * 3 + 1] * v[1] + m[it * 3 + 2] * v[2] }
    fun back(m: FloatArray, v: FloatArray) = FloatArray(3) { m[it] * v[0] + m[3 + it] * v[1] + m[6 + it] * v[2] }
    fun times(a: FloatArray, b: FloatArray) = FloatArray(9) { i -> val r = i / 3 * 3; val c = i % 3; a[r] * b[c] + a[r + 1] * b[3 + c] + a[r + 2] * b[6 + c] }
    fun flip(m: FloatArray) = floatArrayOf(m[0], m[3], m[6], m[1], m[4], m[7], m[2], m[5], m[8])

    /** Turning by the length of the vector, in radians, around it. */
    fun around(x: Float, y: Float, z: Float): FloatArray {
        val angle = sqrt(x * x + y * y + z * z)
        if (angle < 1e-9f) return NONE
        val a = x / angle; val b = y / angle; val c = z / angle; val s = sin(angle); val k = cos(angle); val t = 1 - k
        return floatArrayOf(t * a * a + k, t * a * b - s * c, t * a * c + s * b, t * a * b + s * c, t * b * b + k, t * b * c - s * a, t * a * c - s * b, t * b * c + s * a, t * c * c + k)
    }
    /** The small turn that leads from [a] to [b], as seen by what turns. */
    fun between(a: FloatArray, b: FloatArray): FloatArray { val d = times(flip(a), b); return floatArrayOf((d[7] - d[5]) / 2, (d[2] - d[6]) / 2, (d[3] - d[1]) / 2) }
}

/** What was learned about these glasses: how their motion sensor sits ([axes]: display right, up, back in its own axes), how wide the camera sees, and how late its pictures are. */
data class Mounting(val axes: List<Float>, val focal: Float, val lagMs: Int) {
    fun words() = (axes + focal + lagMs.toFloat()).joinToString(",")
    companion object {
        /** Measured on an XREAL Aura; all of them are built alike. */
        val AURA = Mounting(listOf(0.9850f, -0.1033f, 0.1382f, 0.0497f, 0.9370f, 0.3458f, -0.1652f, -0.3338f, 0.9281f), 0.74f, 0)
        fun of(words: String?) = words?.split(",")?.mapNotNull { it.toFloatOrNull() }?.takeIf { it.size == 11 }?.let { Mounting(it.take(9), it[9], it[10].toInt()) }
    }
}

/**
 * Which way the head turned, from the motion sensor in the glasses. Android's usual rotation sensors are the ones of the
 * computing unit in the pocket. It only knows turns, not places, and drifts slowly, which is fine for a minute.
 */
class HeadTurn(private val context: Context, private val handler: Handler) : SensorEventListener {
    private val sensors = context.getSystemService(SensorManager::class.java)
    private val past = ArrayList<Pair<Long, FloatArray>>()
    private var now = Turn.NONE
    private var last = 0L
    private var bias: FloatArray? = null
    @Volatile var mounting: Mounting? = load(context)

    /** False when these glasses offer no such sensor. */
    fun open(): Boolean {
        val glasses = (sensors.getDynamicSensorList(Sensor.TYPE_GYROSCOPE_UNCALIBRATED) + sensors.getSensorList(Sensor.TYPE_GYROSCOPE_UNCALIBRATED).filter { it.isDynamicSensor }).firstOrNull()
        if (glasses == null) { android.util.Log.w("AuraPilot", "no motion sensor in the glasses"); return false }
        return sensors.registerListener(this, glasses, 8_000, handler)
    }
    fun close() = sensors.unregisterListener(this)

    override fun onAccuracyChanged(sensor: Sensor, accuracy: Int) = Unit
    override fun onSensorChanged(event: SensorEvent) = add(event.timestamp, event.values)
    fun add(time: Long, rate: FloatArray) {
        val still = bias ?: FloatArray(3) { 0f }.also { bias = it }
        val v = FloatArray(3) { rate[it] - still[it] }
        // At rest the sensor still reports a little; learn that little.
        if (v.all { abs(it) < 0.03f }) for (i in 0..2) still[i] += v[i] * 0.01f
        val dt = if (last == 0L) 0f else ((time - last) / 1e9f).coerceIn(0f, 0.1f)
        last = time
        synchronized(past) {
            now = Turn.times(now, Turn.around(v[0] * dt, v[1] * dt, v[2] * dt))
            past += time to now
            if (past.size > 6_000) past.subList(0, 2_000).clear()
        }
    }

    /** The sensor's own turn at a time on the clock of SystemClock.elapsedRealtimeNanos. */
    fun raw(nanos: Long = Long.MAX_VALUE): FloatArray? = synchronized(past) {
        if (past.isEmpty()) return null
        val at = past.binarySearchBy(nanos) { it.first }.let { if (it < 0) -it - 2 else it }
        past.getOrNull(at)?.second
    }
    /** For [turned]; null until it is known how the sensor sits. */
    fun at(nanos: Long = Long.MAX_VALUE): FloatArray? = mounting?.let { m -> raw(nanos)?.let { Turn.times(it, m.axes.toFloatArray()) } }

    companion object {
        private fun store(context: Context) = context.getSharedPreferences("scan", Context.MODE_PRIVATE)
        fun load(context: Context) = Mounting.of(store(context).getString("mounting", null)) ?: Mounting.AURA
    }
}
