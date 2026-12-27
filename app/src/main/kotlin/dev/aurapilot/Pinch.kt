package dev.aurapilot

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.xr.arcore.Hand
import androidx.xr.arcore.HandJointType
import androidx.xr.arcore.TrackingState
import androidx.xr.runtime.Config
import androidx.xr.runtime.HandTrackingMode
import androidx.xr.runtime.Session
import androidx.xr.runtime.SessionCreateSuccess
import androidx.xr.runtime.math.Vector3
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** One pinch of thumb and middle finger, told apart from the index finger pinch that Android XR clicks with. */
class PinchDetector {
    private var since = -1L
    private var fired = false

    /** Distances in meters; true once per pinch, after it was held for a moment. */
    fun pinched(middle: Float, index: Float, now: Long): Boolean {
        if (middle > OPEN) { since = -1; fired = false; return false }
        if (middle > CLOSED || index < middle + APART) { if (!fired) since = -1; return false }
        if (since < 0) since = now
        if (fired || now - since < HOLD_MS) return false
        fired = true
        return true
    }

    companion object {
        const val CLOSED = 0.018f
        const val OPEN = 0.035f
        const val APART = 0.012f
        const val HOLD_MS = 120L
    }
}

/** Watches both hands while Android lets this app see them. Joint positions are never kept or sent. */
class Pinch(private val context: Context, private val heard: () -> Unit) : LifecycleOwner {
    override val lifecycle = LifecycleRegistry(this)
    private val main = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    @Volatile private var frames = 0

    fun open() {
        lifecycle.currentState = Lifecycle.State.RESUMED
        scope.launch {
            try {
                val session = when (val made = Session.create(context, Dispatchers.Default, this@Pinch)) {
                    is SessionCreateSuccess -> made.session
                    else -> { Log.w(TAG, "no hand tracking: ${made::class.simpleName}"); return@launch }
                }
                val answer = withContext(Dispatchers.Main) { session.configure(Config.Builder(session.config).setHandTracking(HandTrackingMode.BOTH).build()) }
                Log.i(TAG, "hand tracking: ${answer::class.simpleName}")
                watch(Hand.left(session)); watch(Hand.right(session))
                while (true) { kotlinx.coroutines.delay(5_000); Log.i(TAG, "hand frames in 5 s: $frames"); frames = 0 }
            } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Throwable) { Log.w(TAG, "hand tracking failed: $e") }
        }
    }

    private fun CoroutineScope.watch(hand: Hand): Job = launch {
        val detector = PinchDetector()
        hand.state.collect { state ->
            if (state.trackingState != TrackingState.TRACKING) return@collect
            frames++
            val joints = state.handJoints
            fun tip(joint: HandJointType) = joints[joint]?.translation
            val thumb = tip(HandJointType.THUMB_TIP) ?: return@collect
            val middle = tip(HandJointType.MIDDLE_TIP) ?: return@collect
            val index = tip(HandJointType.INDEX_TIP) ?: return@collect
            if (detector.pinched(Vector3.distance(thumb, middle), Vector3.distance(thumb, index), SystemClock.uptimeMillis())) {
                Log.i(TAG, "middle finger pinch")
                main.post(heard)
            }
        }
    }

    fun close() { scope.cancel(); lifecycle.currentState = Lifecycle.State.DESTROYED }

    private companion object { const val TAG = "AuraPilot" }
}
