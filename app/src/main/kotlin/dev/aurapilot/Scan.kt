package dev.aurapilot

import android.Manifest
import android.accessibilityservice.AccessibilityService
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ImageFormat
import android.graphics.RectF
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.params.OutputConfiguration
import android.hardware.camera2.params.SessionConfiguration
import android.media.Image
import android.media.ImageReader
import android.os.BatteryManager
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import android.view.View
import androidx.xr.runtime.math.Pose
import androidx.xr.runtime.math.Vector3
import com.google.mediapipe.framework.image.BitmapImageBuilder
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.vision.core.RunningMode
import com.google.mediapipe.tasks.vision.objectdetector.ObjectDetector
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.exp

/**
 * Names the things in view for a short while. Each frame is put at its thing's place in the room and stays there, with
 * Android XR's own tracking, so other apps are hidden meanwhile. Each picture is looked at on the glasses and dropped;
 * none is stored or sent, and neither is what was found. The camera is on only until [WHOLE_MS] have passed.
 */
class Scan(private val service: AccessibilityService) {
    private val muse = Muse.get(service)
    private val main = Handler(Looper.getMainLooper())
    @Volatile private var run: Run? = null
    val isOn get() = run != null

    /** Why it cannot start, or null once it is starting. */
    @Synchronized fun start(): String? {
        if (!muse.cameraWanted || service.checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) return NOT_ALLOWED
        if (!service.getSystemService(PowerManager::class.java).isInteractive) return "the glasses are not being worn"
        if (run == null) run = Run().also { it.begin() }
        muse.changed()
        return null
    }

    /** Ends it, and returns once the camera is free. */
    fun stop() {
        val old = synchronized(this) { run.also { run = null } } ?: return
        old.end()
        muse.changed()
    }

    private inner class Run : RoomGuest {
        override var room: RoomActivity? = null
        override val wide get() = WIDTH
        override val high get() = HEIGHT
        override var drawings = 0
        private val thread = HandlerThread("scan").apply { start() }
        private val handler = Handler(thread.looper)
        private val tracker = Tracker(MOST)
        private val fit = fit(service)
        /** How much the camera sees across, one step away. */
        private val across = fit.span / DISPLAY_FOCAL
        private var camera: CameraDevice? = null
        private var reader: ImageReader? = null
        private var detector: ObjectDetector? = null
        private var frames = 0
        private var spent = 0L
        private var pixels = IntArray(0)
        private var picture: Bitmap? = null
        private var last = 0L
        private var known = 0
        private val things = LinkedHashMap<Int, Thing>()
        private var begun = 0L
        private var forward = floatArrayOf(0f, 0f, -1f)
        private var heading: Float? = null
        private var started: Float? = null
        private var moves = 0
        @Volatile private var over = false
        private val finish = Runnable { if (run === this) kotlin.concurrent.thread(name = "scan-end") { stop() } }

        fun begin() = main.post {
            if (over) return@post
            try { RoomActivity.start(service, this) } catch (e: RuntimeException) { fail(e.toString()); return@post }
            main.postDelayed(late, if (RoomActivity.allowed(service)) 8_000 else 45_000)
        }
        private val late = Runnable { if (begun == 0L) fail("the room took too long") }

        override fun roomReady(room: RoomActivity): View? {
            if (over || this.room !== room) return null
            begun = SystemClock.uptimeMillis()
            main.removeCallbacks(late); main.postDelayed(finish, WHOLE_MS)
            handler.post { attempt { open() } }
            return Display(room)
        }
        override fun roomFailed() { room = null; fail("nothing can be fixed in the room") }
        override fun roomGone() { room = null; main.post(finish) }
        override fun roomMoved(head: Pose) {
            val d = head.rotation * Vector3(0f, 0f, -1f)
            forward = floatArrayOf(d.x, d.y, d.z)
            val right = Bearing.of(d.x, d.y, d.z).first; val from = started ?: right.also { started = it }
            heading = Bearing.near(right - from, 0f) * 57.2958f
            for (thing in things.values) thing.ease(head.translation)
        }

        fun end() {
            over = true
            main.removeCallbacks(finish); main.removeCallbacks(late)
            main.post { things.values.forEach { it.remove() }; things.clear(); room?.finish(); room = null }
            val closed = CountDownLatch(1)
            handler.post {
                runCatching { camera?.close() }; runCatching { reader?.close() }; runCatching { detector?.close() }
                picture?.recycle(); picture = null; pixels = IntArray(0)
                Log.i("AuraPilot", "scan over: $frames pictures, ${if (frames > 0) spent / frames else 0} ms each, $known things, moved $moves times")
                closed.countDown(); thread.quitSafely()
            }
            closed.await(2, TimeUnit.SECONDS)
        }

        private fun attempt(step: () -> Unit) { try { step() } catch (e: Exception) { fail(e.toString()) } catch (e: LinkageError) { fail(e.toString()) } }
        private fun fail(why: String) {
            if (over) return
            Log.w("AuraPilot", "no scan: $why")
            PilotService.current?.caption(service.getString(R.string.scan_failed))
            main.post(finish)
        }

        @SuppressLint("MissingPermission") // start() checks
        private fun open() {
            detector = detector(service)
            val manager = service.getSystemService(CameraManager::class.java)
            val id = manager.cameraIdList.first { manager.getCameraCharacteristics(it).get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_BACK }
            val sizes = manager.getCameraCharacteristics(id).get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)!!.getOutputSizes(ImageFormat.YUV_420_888)
            // The whole width of the lens: the wide shape, as small as it comes.
            val size = sizes.filter { it.width >= 640 && it.width * 9 == it.height * 16 }.minByOrNull { it.width } ?: sizes.filter { it.width >= 640 }.minBy { it.width }
            val reader = ImageReader.newInstance(size.width, size.height, ImageFormat.YUV_420_888, 2).also { reader = it }
            reader.setOnImageAvailableListener({ from -> from.acquireLatestImage()?.use { image -> if (!over) attempt { look(image) } } }, handler)
            manager.openCamera(id, object : CameraDevice.StateCallback() {
                override fun onOpened(device: CameraDevice) {
                    camera = device
                    if (over) return device.close()
                    attempt { device.createCaptureSession(SessionConfiguration(SessionConfiguration.SESSION_REGULAR, listOf(OutputConfiguration(reader.surface)), handler::post,
                        object : CameraCaptureSession.StateCallback() {
                            override fun onConfigured(session: CameraCaptureSession) = attempt {
                                session.setRepeatingRequest(device.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply { addTarget(reader.surface) }.build(), null, handler)
                            }
                            override fun onConfigureFailed(session: CameraCaptureSession) = fail("the camera refused the picture size")
                        })) }
                }
                override fun onDisconnected(device: CameraDevice) { device.close(); fail("another app took the camera") }
                override fun onError(device: CameraDevice, error: Int) { device.close(); fail("camera error $error") }
            }, handler)
        }

        private fun look(image: Image) {
            val started = SystemClock.uptimeMillis()
            // The camera stamps pictures with one of two clocks; the wrong one would be far off.
            val clock = SystemClock.elapsedRealtimeNanos()
            val taken = if (clock - image.timestamp in 0..400_000_000L) image.timestamp else clock - USUAL_DELAY
            val width = image.width / 2; val height = image.height / 2
            if (pixels.size != width * height) { pixels = IntArray(width * height); picture = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888) }
            halve(image, pixels)
            val bitmap = picture ?: return
            bitmap.setPixels(pixels, 0, width, 0, 0, width, height)
            last = maxOf(last + 1, started) // the detector wants rising times
            val found = detector?.detectForVideo(BitmapImageBuilder(bitmap).build(), last)?.detections().orEmpty().mapNotNull { thing ->
                val name = thing.categories().maxByOrNull { it.score() } ?: return@mapNotNull null
                val box = thing.boundingBox()
                Sighting(name.categoryName(), name.score(), box.left / width, box.top / height, box.right / width, box.bottom / height)
            }
            frames++; spent += SystemClock.uptimeMillis() - started
            main.post { if (!over) place(found, taken, height / width.toFloat()) }
        }

        /** From places in the picture to directions in the room, by where the head was when it was taken. */
        private fun place(found: List<Sighting>, taken: Long, ratio: Float) {
            val room = room ?: return; val head = room.at(taken) ?: return
            val ahead = head.rotation * Vector3(0f, 0f, -1f); val middle = Bearing.of(ahead.x, ahead.y, ahead.z).first
            val back = head.rotation.inverse
            val there = found.map { s ->
                val ray = Bearing.ray((s.left + s.right) / 2, (s.top + s.bottom) / 2, across, ratio, fit.dx / DISPLAY_FOCAL, fit.dy / DISPLAY_FOCAL)
                val d = head.rotation * Vector3(ray[0], ray[1], ray[2])
                val (right, down) = Bearing.of(d.x, d.y, d.z).let { Bearing.near(it.first, middle) to it.second }
                val w = (s.right - s.left) * across / 2; val h = (s.bottom - s.top) * across * ratio / 2
                Sighting(s.label, s.score, right - w, down - h, right + w, down + h)
            }
            val tracks = tracker.update(there, SystemClock.uptimeMillis()) { s ->
                val d = Bearing.toward((s.left + s.right) / 2, (s.top + s.bottom) / 2); val seen = back * Vector3(d[0], d[1], d[2])
                Bearing.inside(seen.x, seen.y, seen.z, across, ratio)
            }
            things.keys.minus(tracks.map { it.id }.toSet()).forEach { things.remove(it)?.remove() }
            for (track in tracks) things.getOrPut(track.id) { Thing(room, track, head.translation) }.update(track, head.translation)
            val now = tracks.map { it to box(it.sighting) }
            for ((track, box) in now) things[track.id]?.others = now.filter { it.first !== track }.map { (_, o) -> RectF(o).apply { offset(-box.centerX(), -box.centerY()) } }
            tracks.maxOfOrNull { it.id }?.let { if (it > known) { known = it; muse.voice.blip() } }
        }
        private fun box(s: Sighting) = RectF(s.left * DISPLAY_FOCAL, s.top * DISPLAY_FOCAL, s.right * DISPLAY_FOCAL, s.bottom * DISPLAY_FOCAL)

        /** One found thing, with a drawing of its own at its place in the room. */
        private inner class Thing(room: RoomActivity, track: Track, from: Vector3) {
            private var goal = spot(track.sighting, from)
            private var spot = goal
            private var size = size(track.sighting)
            private val view = Frame(room, track)
            private val plate = room.Plate(view, PLATE_WIDE, PLATE_HIGH, spot, from, size)
            var others: List<RectF> by view::others
            val track get() = view.track

            private fun spot(s: Sighting, from: Vector3) = Bearing.toward((s.left + s.right) / 2, (s.top + s.bottom) / 2).let { from + Vector3(it[0], it[1], it[2]) * RoomActivity.AWAY }
            /** Large things get a larger drawing rather than one with more pixels. */
            private fun size(s: Sighting) = maxOf(1f, (s.right - s.left) * DISPLAY_FOCAL / (PLATE_WIDE - 520), (s.bottom - s.top) * DISPLAY_FOCAL / (PLATE_HIGH - 240))
            fun update(track: Track, from: Vector3) {
                view.track = track
                val wanted = size(track.sighting); if (kotlin.math.abs(wanted / size - 1) > 0.1f) size = wanted
                view.scale = size
                // The finds of single pictures tremble a little; the frame only moves when it is really elsewhere.
                val new = spot(track.sighting, from)
                if (((goal - from).toNormalized() - (new - from).toNormalized()).length > STILL) { goal = new; moves++ }
            }
            fun ease(from: Vector3) { if ((goal - spot).length > 0.001f) spot += (goal - spot) * 0.25f; plate.move(spot, from, size) }
            fun remove() = plate.remove()
        }

        /** The frame and name of one thing. */
        private inner class Frame(context: Context, var track: Track) : View(context) {
            var others: List<RectF> = emptyList()
            var scale = 1f
            private val art = ScanArt(Things.names(service))
            private var w = 0f
            private var h = 0f
            private var drawn = SystemClock.uptimeMillis()
            override fun onDraw(canvas: Canvas) {
                val now = SystemClock.uptimeMillis(); val s = track.sighting; val ease = 1 - exp(-(now - drawn) / 90f); drawn = now
                val wide = (s.right - s.left) * DISPLAY_FOCAL / scale; val high = (s.bottom - s.top) * DISPLAY_FOCAL / scale
                if (w == 0f) { w = wide; h = high }
                w += (wide - w) * ease; h += (high - h) * ease
                val x = PLATE_WIDE / 2f; val y = PLATE_HIGH / 2f
                canvas.scale(width / PLATE_WIDE.toFloat(), height / PLATE_HIGH.toFloat())
                val around = others.map { RectF(x + it.left / scale, y + it.top / scale, x + it.right / scale, y + it.bottom / scale) }
                val mark = Mark(track.id, s.label, s.score, RectF(x - w / 2, y - h / 2, x + w / 2, y + h / 2), now - track.since, now - track.seen)
                art.one(canvas, PLATE_WIDE.toFloat(), PLATE_HIGH.toFloat(), mark, aimed() === track, shown(now), around)
                postInvalidateOnAnimation()
            }
        }
        private fun shown(now: Long) = ((begun + WHOLE_MS - now) / 350f).coerceIn(0f, 1f)
        /** The thing straight ahead, the smallest if several are. */
        private fun aimed(): Track? {
            val (right, down) = Bearing.of(forward[0], forward[1], forward[2])
            return things.values.map { it.track }.filter { val s = it.sighting; val r = Bearing.near(right, (s.left + s.right) / 2); r in s.left..s.right && down in s.top..s.bottom }
                .minByOrNull { (it.sighting.right - it.sighting.left) * (it.sighting.bottom - it.sighting.top) }
        }

        /** Time, direction and count, which go along with the head. */
        private inner class Display(context: Context) : View(context) {
            private val art = ScanArt(Things.names(service))
            private val battery = context.getSystemService(BatteryManager::class.java).getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
            private val time = java.time.format.DateTimeFormatter.ofPattern("HH:mm")
            override fun onDraw(canvas: Canvas) {
                drawings++
                val age = SystemClock.uptimeMillis() - begun
                canvas.scale(width / WIDTH.toFloat(), height / HEIGHT.toFloat())
                art.draw(canvas, WIDTH.toFloat(), HEIGHT.toFloat(), ScanMoment(age, WHOLE_MS - age, WHOLE_MS, things.size, aimed() != null, heading, java.time.LocalTime.now().format(time), battery))
                postInvalidateOnAnimation()
            }
        }
    }

    companion object {
        const val WHOLE_MS = 20_000L
        const val NOT_ALLOWED = "the wearer has not allowed the camera; they can switch it on in this app's settings"
        /** The part of the display that is comfortable to look at. */
        const val WIDTH = 1_240
        const val HEIGHT = 660
        /** The drawing of one found thing: its frame in the middle, and room for the name. */
        const val PLATE_WIDE = 1_000
        const val PLATE_HIGH = 640
        private const val MOST = 10
        private const val STILL = 0.015f
        private const val USUAL_DELAY = 60_000_000L

        fun detector(context: Context, from: Float = 0.42f, live: Boolean = true): ObjectDetector = ObjectDetector.createFromOptions(context, ObjectDetector.ObjectDetectorOptions.builder()
            .setBaseOptions(BaseOptions.builder().setModelAssetPath("efficientdet_lite0.tflite").build())
            .setRunningMode(if (live) RunningMode.VIDEO else RunningMode.IMAGE).setMaxResults(10).setScoreThreshold(from)
            .setCategoryDenylist(listOf("dining table", "???")).build()) // a table fills the view and says little

        private fun store(context: Context) = context.getSharedPreferences("scan", Context.MODE_PRIVATE)
        fun fit(context: Context) = store(context).let { val usual = ScanFit(); ScanFit(it.getFloat("span", usual.span), it.getFloat("dx", 0f), it.getFloat("dy", 0f)) }
        fun fit(context: Context, fit: ScanFit) = store(context).edit().putFloat("span", fit.span).putFloat("dx", fit.dx).putFloat("dy", fit.dy).apply()

        /** The camera's YUV picture as colours, at half the size. */
        private fun halve(image: Image, out: IntArray) {
            val (yp, up, vp) = image.planes
            val y = yp.buffer; val u = up.buffer; val v = vp.buffer
            val width = image.width / 2; var i = 0
            for (row in 0 until image.height / 2) {
                val ys = row * 2 * yp.rowStride; val cs = row * up.rowStride; val vs = row * vp.rowStride
                for (x in 0 until width) {
                    val l = (y.get(ys + x * 2 * yp.pixelStride).toInt() and 255) shl 10
                    val b = (u.get(cs + x * up.pixelStride).toInt() and 255) - 128; val r = (v.get(vs + x * vp.pixelStride).toInt() and 255) - 128
                    out[i++] = (255 shl 24) or (byte((l + 1436 * r) shr 10) shl 16) or (byte((l - 352 * b - 731 * r) shr 10) shl 8) or byte((l + 1815 * b) shr 10)
                }
            }
        }
        private fun byte(v: Int) = if (v < 0) 0 else if (v > 255) 255 else v
    }
}
