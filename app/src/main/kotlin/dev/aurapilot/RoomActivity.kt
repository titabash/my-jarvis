package dev.aurapilot

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.SystemClock
import android.util.Log
import android.view.View
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.xr.arcore.ArDevice
import androidx.xr.arcore.TrackingState
import androidx.xr.runtime.Config
import androidx.xr.runtime.DeviceTrackingMode
import androidx.xr.runtime.HandTrackingMode
import androidx.xr.runtime.Session
import androidx.xr.runtime.SessionConfigureSuccess
import androidx.xr.runtime.SessionCreateSuccess
import androidx.xr.runtime.math.IntSize2d
import androidx.xr.runtime.math.Pose
import androidx.xr.runtime.math.Quaternion
import androidx.xr.runtime.math.Vector3
import androidx.xr.scenecore.Entity
import androidx.xr.scenecore.EntityMoveListener
import androidx.xr.scenecore.MovableComponent
import androidx.xr.scenecore.PanelEntity
import androidx.xr.scenecore.scene
import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/** Facing along ([x], [y], [z]) without leaning to a side, as the x, y, z and w of a quaternion. */
fun upright(x: Float, y: Float, z: Float): FloatArray {
    val yaw = atan2(-x, -z) / 2; val pitch = asin(y.coerceIn(-1f, 1f)) / 2
    return floatArrayOf(cos(yaw) * sin(pitch), sin(yaw) * cos(pitch), -sin(yaw) * sin(pitch), cos(yaw) * cos(pitch))
}

/** What uses the room: its view stays ahead of the head until it is pinned. */
interface RoomGuest {
    var room: RoomActivity?
    val wide: Int
    val high: Int
    val drawings: Int
    fun roomReady(room: RoomActivity): View?
    fun roomMoved(head: Pose) = Unit
    fun roomFailed()
    fun roomGone()
}

/**
 * Holds the aim and the bubble at one place in the room, with Android XR's own tracking of position and direction.
 * Android offers that only in Full Space, so other apps are hidden while it is open.
 */
class RoomActivity : Activity(), LifecycleOwner {
    override val lifecycle = LifecycleRegistry(this)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val past = ArrayDeque<Pair<Long, Pose>>()
    private var panel: PanelEntity? = null
    private var session: Session? = null
    private var pinned = false
    private var placed: Pose? = null
    private var guest: RoomGuest? = null

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        val guest = host ?: return finish()
        this.guest = guest
        guest.room = this
        lifecycle.currentState = Lifecycle.State.CREATED
        if (allowed(this)) open() else requestPermissions(arrayOf(HEAD_TRACKING), 1)
    }
    override fun onRequestPermissionsResult(code: Int, permissions: Array<String>, results: IntArray) {
        if (allowed(this)) open() else { guest?.roomFailed(); finish() }
    }
    override fun onStart() { super.onStart(); lifecycle.currentState = Lifecycle.State.STARTED }
    override fun onResume() { super.onResume(); lifecycle.currentState = Lifecycle.State.RESUMED }
    override fun onPause() { lifecycle.currentState = Lifecycle.State.STARTED; super.onPause() }
    override fun onStop() {
        lifecycle.currentState = Lifecycle.State.CREATED
        super.onStop()
        if (panel != null) finish() // the wearer went elsewhere
    }
    override fun onDestroy() {
        scope.cancel()
        lifecycle.currentState = Lifecycle.State.DESTROYED
        guest?.let { if (it.room === this) it.roomGone() }
        super.onDestroy()
    }

    private fun open() { scope.launch {
        try {
            val session = when (val made = Session.create(this@RoomActivity, Dispatchers.Default, this@RoomActivity)) {
                is SessionCreateSuccess -> made.session
                else -> error("no session: ${made::class.simpleName}")
            }
            val set = session.configure(Config.Builder(session.config).setDeviceTracking(DeviceTrackingMode.SPATIAL)
                .apply { if (Muse.get(this@RoomActivity).pinchWanted) setHandTracking(HandTrackingMode.BOTH) }.build())
            if (set !is SessionConfigureSuccess) error("no head position: ${set::class.simpleName}")
            this@RoomActivity.session = session
            session.scene.mainPanelEntity.setEnabled(false) // this activity's own empty window
            session.scene.spatialEnvironment.preferredPassthroughOpacity = 1f
            ArDevice.getInstance(session).state.collect { if (it.trackingState == TrackingState.TRACKING) moved(it.devicePose) }
        } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Throwable) {
            Log.w("AuraPilot", "nothing can be fixed in the room: $e")
            guest?.roomFailed(); finish()
        }
    } }

    private fun moved(head: Pose) {
        past += SystemClock.elapsedRealtimeNanos() to head
        while (past.size > 300) past.removeFirst()
        if (panel == null) {
            val guest = guest ?: return finish()
            val view = guest.roomReady(this) ?: return finish()
            panel = PanelEntity.create(session!!, view, IntSize2d(guest.wide, guest.high), "look", place(head).also { placed = it },
                session!!.scene.activitySpace) // without a parent it exists but is not shown
                .apply { setScale(guest.wide * METERS / size.width) }
            Log.i("AuraPilot", "fixed in the room: ${state(head)}")
        } else if (!pinned) panel?.setPose(place(head).also { placed = it })
        guest?.roomMoved(head)
    }

    /** Where the head was at [time], on the clock of SystemClock.elapsedRealtimeNanos. */
    fun at(time: Long): Pose? = past.minByOrNull { abs(it.first - time) }?.second

    /** A further drawing at one place in the room, which stays there. [size] is how much larger than usual it is shown. */
    inner class Plate(view: View, private val wide: Int, high: Int, val spot: Vector3, from: Vector3, size: Float) {
        private val entity = PanelEntity.create(session!!, view, IntSize2d(wide, high), "thing", turned(spot, from), session!!.scene.activitySpace)
        private val whole = entity.size.width
        init { move(spot, from, size) }
        fun move(spot: Vector3, from: Vector3, size: Float) { entity.setPose(turned(spot, from)); entity.setScale(wide * METERS / whole * size) }
        fun remove() { entity.setEnabled(false); entity.parent = null } // it is freed once nothing refers to it
    }
    /** The wearer can take hold of the whole drawing and put it elsewhere. [held]: true when they take it, false when they let go. */
    fun free(held: (Boolean) -> Unit) { panel?.let { movable(it, held) } }
    private fun movable(entity: PanelEntity, held: (Boolean) -> Unit) {
        // The system's own way of moving a panel, with its handle.
        val moves = MovableComponent.createSystemMovable(session!!)
        moves.addMoveListener(mainExecutor, object : EntityMoveListener {
            override fun onMoveStart(entity: Entity, initialInputRay: androidx.xr.runtime.math.Ray, initialPose: Pose, initialScale: Float, initialParent: Entity) { held(true) }
            override fun onMoveEnd(entity: Entity, finalInputRay: androidx.xr.runtime.math.Ray, finalPose: Pose, finalScale: Float, updatedParent: Entity?) { Log.i("AuraPilot", "panel moved"); held(false) }
        })
        if (!entity.addComponent(moves)) Log.w("AuraPilot", "the panel cannot be moved")
    }

    /** A panel of its own, just in front of the drawing, that the wearer can move. Places are pixels of the drawing. */
    inner class Note(view: View, private var wide: Int, private var high: Int, x: Float, y: Float, held: (Boolean) -> Unit) {
        private val entity = PanelEntity.create(session!!, view, IntSize2d(wide, high), "note", over(x, y), session!!.scene.activitySpace)
        init { entity.setScale(wide * METERS / entity.size.width); movable(entity, held) }
        fun put(wide: Int, high: Int, x: Float, y: Float) {
            if (wide != this.wide || high != this.high) { entity.sizeInPixels = IntSize2d(wide, high); this.wide = wide; this.high = high }
            entity.setPose(over(x, y))
        }
        fun grow(high: Int) { if (high != this.high) { entity.sizeInPixels = IntSize2d(wide, high); this.high = high } }
        private fun over(x: Float, y: Float): Pose {
            val base = placed ?: Pose.Identity; val guest = guest!!
            return Pose(base.translation + base.rotation * Vector3((x - guest.wide / 2f) * METERS, (guest.high / 2f - y) * METERS, 0.03f), base.rotation)
        }
    }

    private fun turned(spot: Vector3, from: Vector3): Pose {
        val d = (spot - from).toNormalized(); val q = upright(d.x, d.y, d.z)
        val scene = session!!.scene
        return scene.perceptionSpace.transformPoseTo(Pose(spot, Quaternion(q[0], q[1], q[2], q[3])), scene.activitySpace)
    }

    /** Leaves it where the head pointed at [time], on the clock of SystemClock.elapsedRealtimeNanos. */
    fun pin(time: Long) {
        pinned = true
        past.minByOrNull { abs(it.first - time.coerceAtMost(SystemClock.elapsedRealtimeNanos())) }?.let { panel?.setPose(place(it.second).also { p -> placed = p }); Log.i("AuraPilot", "left in its place: ${state(it.second)}") }
    }

    /** Whether it is really there, for the log: how far in front of the head, and how much is drawn. */
    private fun state(head: Pose): String {
        val panel = panel ?: return "none"
        val scene = session!!.scene
        val seen = panel.transformPoseTo(Pose.Identity, scene.perceptionSpace.getScenePoseFromPerceptionPose(head)).translation
        return "enabled ${panel.isEnabled()}, in the scene ${panel.parent != null}, from the head right ${seen.x} up ${seen.y} back ${seen.z}, ${panel.size}, ${panel.sizeInPixels}, drawn ${guest?.drawings}"
    }

    private fun place(head: Pose): Pose {
        val ahead = head.rotation * Vector3(0f, 0f, -1f)
        val q = upright(ahead.x, ahead.y, ahead.z)
        val scene = session!!.scene
        return scene.perceptionSpace.transformPoseTo(Pose(head.translation + ahead * AWAY, Quaternion(q[0], q[1], q[2], q[3])), scene.activitySpace)
    }

    companion object {
        const val HEAD_TRACKING = "android.permission.HEAD_TRACKING"
        /** How far away it is put, in meters. The camera alone does not tell how far the thing is. */
        const val AWAY = 1.5f
        /** One pixel of the drawing, so that it looks as large as on the usual display. */
        const val METERS = AWAY / DISPLAY_FOCAL
        private var host: RoomGuest? = null
        fun allowed(context: Context) = context.checkSelfPermission(HEAD_TRACKING) == PackageManager.PERMISSION_GRANTED
        fun start(context: Context, guest: RoomGuest) {
            host?.takeIf { it !== guest }?.room?.finish() // there is one room, for whoever came last
            host = guest
            context.startActivity(Intent(context, RoomActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION))
        }
    }
}
