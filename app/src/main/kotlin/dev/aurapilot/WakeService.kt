package dev.aurapilot

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.util.Log
import dev.aurapilot.link.LinkState
import kotlin.concurrent.thread

/**
 * Waits for "Hey Muse" with the microphone on, showing a notification all the while. The sound is only compared with
 * the wake word on the glasses and then dropped; what follows the wake word goes to the Muse. Off until the user
 * turns it on, and whenever the connection is off.
 */
class WakeService : Service() {
    @Volatile private var stopped = false
    private var worker: Thread? = null

    override fun onBind(intent: Intent?) = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(CHANNEL, "呼びかけの待ち受け", NotificationManager.IMPORTANCE_LOW))
        val off = PendingIntent.getBroadcast(this, 1, Intent(this, WakeOffReceiver::class.java), PendingIntent.FLAG_IMMUTABLE)
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val notification = Notification.Builder(this, CHANNEL).setSmallIcon(R.drawable.ic_agent)
            .setContentTitle("呼びかけを待っています").setContentText("マイクはオンです。呼ばれるまで音は送りません").setOngoing(true)
            .setContentIntent(open).addAction(Notification.Action.Builder(null, "オフにする", off).build()).build()
        try { startForeground(NOTIFICATION, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE) } catch (e: SecurityException) {
            Log.w("AuraPilot", "wake word needs the screen: ${e.message}")
            stopSelf()
            return START_NOT_STICKY
        }
        if (worker == null) {
            isOn = true
            worker = thread(name = "wake-word", isDaemon = true) {
                while (!stopped) try { listen() } catch (e: Exception) { // another app may have the microphone
                    Log.w("AuraPilot", "wake word paused: ${e.message}")
                    Thread.sleep(3_000)
                }
            }
            Muse.get(this).changed()
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        stopped = true
        isOn = false
        Muse.get(this).changed()
        super.onDestroy()
    }

    /** Listens until the wake word, or until the Muse is busy or gone. */
    private fun listen() {
        val muse = Muse.get(this)
        val power = getSystemService(android.os.PowerManager::class.java)
        // Not while the glasses are off the head.
        fun ready() = !stopped && power.isInteractive && muse.state == LinkState.ONLINE && muse.voice.state == Voice.State.IDLE
        if (!ready()) return Thread.sleep(150)
        val recorder = Voice.recorder()
        var mine = true
        try {
            recorder.startRecording()
            val piece = ShortArray(SAMPLE_RATE / 50)
            var loudest = 0; var closest = 0f; var pieces = 0
            WakeWord(muse.sensitivity).use { detector ->
                while (ready()) {
                    val got = recorder.read(piece, 0, piece.size)
                    check(got > 0) { "no microphone" }
                    // The same recorder goes on, so a request said in one breath with the wake word is not cut.
                    val woken = detector.heard(piece, got)
                    // Two numbers, never the sound: they tell a missed call from a microphone that hears nothing.
                    for (i in 0 until got) loudest = maxOf(loudest, kotlin.math.abs(piece[i].toInt()))
                    closest = maxOf(closest, detector.score)
                    if (woken || ++pieces == 100) {
                        if (woken || closest > 0.03f || loudest > 2_000) Log.i("AuraPilot", "wake word: loudness $loudest, score $closest")
                        loudest = 0; closest = 0f; pieces = 0
                    }
                    if (woken && muse.talk(recorder)) { mine = false; return }
                }
            }
        } finally { if (mine) recorder.release() }
    }

    companion object {
        private const val CHANNEL = "wake"
        private const val NOTIFICATION = 2
        @Volatile var isOn = false
            private set
        /** Only from the visible screen: Android gives the microphone to nothing else. */
        fun start(context: Context) { context.startForegroundService(Intent(context, WakeService::class.java)) }
        fun stop(context: Context) { context.stopService(Intent(context, WakeService::class.java)) }
    }
}

class WakeOffReceiver : android.content.BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) = WakeService.stop(context)
}
