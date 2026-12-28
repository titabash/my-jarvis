package dev.aurapilot

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.ImageFormat
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.TotalCaptureResult
import android.hardware.camera2.params.OutputConfiguration
import android.hardware.camera2.params.SessionConfiguration
import android.media.ImageReader
import android.media.MediaActionSound
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import java.io.IOException
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/** The picture without the empty space some cameras leave behind it: everything up to the last end mark. */
fun trimmed(jpeg: ByteArray): ByteArray {
    var end = jpeg.size
    while (end > 0 && jpeg[end - 1] == 0.toByte()) end--
    for (i in end downTo 2) if (jpeg[i - 2] == 0xFF.toByte() && jpeg[i - 1] == 0xD9.toByte()) return if (i == jpeg.size) jpeg else jpeg.copyOf(i)
    return jpeg // no end mark: leave it alone
}

/** One still of what the wearer sees. The camera is on for that picture only, and the picture is never stored on the glasses. */
class RoomCamera(private val context: Context) {
    /** When the picture was taken, on the clock of SystemClock.elapsedRealtimeNanos. */
    @Volatile var takenAt = Long.MAX_VALUE
        private set

    /** [notBefore]: the camera gets ready at once, but takes nothing earlier than that, on the clock of SystemClock.uptimeMillis. */
    @SuppressLint("MissingPermission") // the caller checks
    fun take(notBefore: Long = 0): ByteArray {
        val manager = context.getSystemService(CameraManager::class.java)
        val id = manager.cameraIdList.firstOrNull { manager.getCameraCharacteristics(it).get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_BACK }
            ?: throw IOException("no camera")
        val facts = manager.getCameraCharacteristics(id)
        val sizes = facts.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP) ?: throw IOException("no camera")
        val still = sizes.getOutputSizes(ImageFormat.JPEG).let { all -> all.filter { it.width <= LONGEST && it.height <= LONGEST }.maxByOrNull { it.width * it.height } ?: all.minBy { it.width * it.height } }
        val small = sizes.getOutputSizes(ImageFormat.YUV_420_888).filter { it.width >= 320 }.minBy { it.width * it.height }

        val thread = HandlerThread("camera").apply { start() }
        val handler = Handler(thread.looper)
        val jpeg = ImageReader.newInstance(still.width, still.height, ImageFormat.JPEG, 1)
        val preview = ImageReader.newInstance(small.width, small.height, ImageFormat.YUV_420_888, 2)
        val sound = MediaActionSound().apply { load(MediaActionSound.SHUTTER_CLICK) }
        val done = CompletableFuture<ByteArray>()
        var camera: CameraDevice? = null
        try {
            preview.setOnImageAvailableListener({ it.acquireLatestImage()?.close() }, handler) // only lets the exposure settle
            jpeg.setOnImageAvailableListener({ reader ->
                reader.acquireLatestImage()?.use { image -> image.planes[0].buffer.let { done.complete(ByteArray(it.remaining()).also(it::get)) } }
            }, handler)
            manager.openCamera(id, object : CameraDevice.StateCallback() {
                override fun onOpened(device: CameraDevice) {
                    camera = device
                    guard { device.createCaptureSession(SessionConfiguration(SessionConfiguration.SESSION_REGULAR,
                        listOf(OutputConfiguration(preview.surface), OutputConfiguration(jpeg.surface)), handler::post, session(device))) }
                }
                override fun onDisconnected(device: CameraDevice) { camera = device; done.completeExceptionally(IOException("another app took the camera")) }
                override fun onError(device: CameraDevice, error: Int) { camera = device; done.completeExceptionally(IOException("camera error $error")) }

                private fun guard(step: () -> Unit) { try { step() } catch (e: Exception) { done.completeExceptionally(e) } }

                private fun session(device: CameraDevice) = object : CameraCaptureSession.StateCallback() {
                    override fun onConfigureFailed(session: CameraCaptureSession) { done.completeExceptionally(IOException("the camera refused the picture size")) }
                    override fun onConfigured(session: CameraCaptureSession) {
                        val since = SystemClock.uptimeMillis()
                        var frames = 0
                        var taken = false
                        val request = device.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply { addTarget(preview.surface) }.build()
                        guard { session.setRepeatingRequest(request, object : CameraCaptureSession.CaptureCallback() {
                            override fun onCaptureCompleted(session: CameraCaptureSession, request: CaptureRequest, result: TotalCaptureResult) {
                                val exposure = result.get(CaptureResult.CONTROL_AE_STATE)
                                val settled = ++frames >= 8 && exposure != CaptureResult.CONTROL_AE_STATE_SEARCHING && exposure != CaptureResult.CONTROL_AE_STATE_PRECAPTURE
                                val now = SystemClock.uptimeMillis()
                                if (taken || now < notBefore || !settled && now - since < SETTLE_MS) return
                                taken = true
                                takenAt = SystemClock.elapsedRealtimeNanos()
                                guard {
                                    session.capture(device.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE).apply {
                                        addTarget(jpeg.surface)
                                        set(CaptureRequest.JPEG_QUALITY, 85.toByte())
                                        set(CaptureRequest.JPEG_ORIENTATION, facts.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 0)
                                    }.build(), null, handler)
                                    sound.play(MediaActionSound.SHUTTER_CLICK)
                                }
                            }
                        }, handler) }
                    }
                }
            }, handler)
            return trimmed(done.get(TIMEOUT_MS, TimeUnit.MILLISECONDS))
        } catch (e: ExecutionException) { throw IOException(e.cause?.message ?: "camera failed", e)
        } catch (e: TimeoutException) { throw IOException("the camera gave no picture in time", e)
        } finally {
            handler.post { camera?.close(); jpeg.close(); preview.close(); thread.quitSafely() }
            Handler(context.mainLooper).postDelayed(sound::release, 1_000)
        }
    }

    private companion object {
        const val LONGEST = 2_048
        const val SETTLE_MS = 1_500L
        const val TIMEOUT_MS = 8_000L
    }
}
