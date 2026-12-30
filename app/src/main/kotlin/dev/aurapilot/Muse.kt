package dev.aurapilot

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import dev.aurapilot.link.Chat
import dev.aurapilot.link.Credentials
import dev.aurapilot.link.LinkRunner
import dev.aurapilot.link.LinkState
import dev.aurapilot.link.MuseApi
import org.json.JSONObject

/**
 * The connection to the user's Muse. It lives with the accessibility service, starts when the user opens the app unless
 * they switched it off, and shows a notification with a stop button for as long as it is on.
 */
class Muse private constructor(private val context: Context) {
    val store = SecretStore(context)
    private val api = MuseApi()
    private val runner = LinkRunner(store, api, ::register, ScreenCommands::run, ::onState, log = { android.util.Log.i("AuraPilot", it) },
        worn = { context.getSystemService(android.os.PowerManager::class.java).isInteractive })
    private var pairing: PairingServer? = null

    private val choices = context.getSharedPreferences("choices", Context.MODE_PRIVATE)
    private fun choice(name: String, default: Boolean = false) = object : kotlin.properties.ReadWriteProperty<Any?, Boolean> {
        override fun getValue(thisRef: Any?, property: kotlin.reflect.KProperty<*>) = choices.getBoolean(name, default)
        override fun setValue(thisRef: Any?, property: kotlin.reflect.KProperty<*>, value: Boolean) = choices.edit().putBoolean(name, value).apply()
    }
    /** The first start has been gone through. */
    var welcomed by choice("welcomed")
    /** What the user calls the agent. */
    var agentName: String
        get() = choices.getString("agent", null)?.let(AgentName::clean) ?: AgentName.DEFAULT
        set(value) { choices.edit().putString("agent", value).apply(); changed() }
    /** The user has read what a connection sends. */
    var consented by choice("consented")
    /** The user switched the connection off, so it stays off until they switch it on. */
    private var stoppedByUser by choice("stopped")
    /** Whether opening the app should connect. */
    val wantsConnection get() = state == LinkState.OFF && !stoppedByUser && !isPairing && PilotService.current != null && store.credentials() != null
    /** "Hey Muse" was on; it comes back when the user connects again. */
    var wakeWanted by choice("wake")
    /** Thumb and middle finger start talking. */
    var pinchWanted by choice("pinch", default = true)
    /** The Muse may have one picture of what the wearer sees, when they ask about it. */
    var cameraWanted by choice("camera", default = true)
    var cameraAsked by choice("camera-asked")
    /** Light on the panel being operated, and a line below the core saying what is done. */
    var effectsWanted by choice("effects", default = true)
    /** Hears more, and is wrong more often. */
    var sensitivity: Int
        get() = choices.getInt("sensitivity", 1)
        set(value) = choices.edit().putInt("sensitivity", value).apply()

    @Volatile var state = LinkState.OFF
        private set
    @Volatile var pairingMessage: String? = null
        private set
    val isPairing get() = pairing != null
    /** The visible screens; called on any thread. */
    val listeners = java.util.concurrent.CopyOnWriteArraySet<() -> Unit>()
    /** Told of the same changes, but no sign of a visible screen. */
    val watchers = java.util.concurrent.CopyOnWriteArraySet<() -> Unit>()
    fun changed() { listeners.forEach { it() }; watchers.forEach { it() } }
    val isLinkOn get() = state in setOf(LinkState.CONNECTING, LinkState.ONLINE, LinkState.WAITING, LinkState.ASLEEP)
    val mood get() = when {
        voice.looking -> CoreView.Mood.LOOKING
        waking -> CoreView.Mood.CONNECTING
        voice.interrupting || voice.state == Voice.State.LISTENING -> CoreView.Mood.LISTENING
        voice.state == Voice.State.SENDING -> CoreView.Mood.SENDING
        voice.state == Voice.State.THINKING -> CoreView.Mood.THINKING
        voice.state == Voice.State.SPEAKING -> CoreView.Mood.SPEAKING
        state == LinkState.ONLINE -> CoreView.Mood.STANDBY
        isLinkOn && state != LinkState.ASLEEP -> CoreView.Mood.CONNECTING
        else -> CoreView.Mood.OFFLINE
    }

    fun start() { stoppedByUser = false; if (PilotService.current != null) runner.start() }
    /** Brings back what the user left on, without a screen. */
    fun resume() {
        if (consented && wantsConnection) start()
        if (WakeWord.available && wakeWanted && isLinkWanted && !WakeService.isOn && context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            try { WakeService.start(context) } catch (e: RuntimeException) { android.util.Log.w("AuraPilot", "wake word needs the screen: ${e.message}") }
        }
        changed()
    }
    private val isLinkWanted get() = consented && !stoppedByUser && store.credentials() != null
    fun nudge() = runner.nudge()
    fun tryWake() = runner.tryWake()
    fun stopForUser() { stoppedByUser = true; stop() }
    fun stop() { WakeService.stop(context); voice.cancel(); if (waking) stopWaking(); runner.stop() }

    internal val voice = Voice(context, ::changed) { WakeService.isOn || Assistant.isOn || listeners.isNotEmpty() }
    /** The user's button: talk to the Muse over the connection that is on. */
    fun talk() = voice.press(::chat)
    /** The same by hand, away from any screen: a chime says that it listens. */
    fun pinched() = voice.press(::chat, cue = true)
    /** The microphone is taking the user's words, as opposed to waiting for the wake word. */
    /** From the first word until the last answer has been spoken. */
    val isTalking get() = voice.state != Voice.State.IDLE
    /** Called from a button outside our screens, where nobody looks at us: a low tone says that the Muse cannot be reached. */
    fun called(from: String) {
        val idle = voice.state == Voice.State.IDLE
        android.util.Log.i("AuraPilot", "talk $from")
        pinched()
        if (!idle || voice.state != Voice.State.IDLE) return
        if (waking) stopWaking() // a second call gives up
        else if (isLinkWanted && PilotService.current != null) return wakeThenTalk()
        refuse()
    }

    /** The user called while the Muse is out of reach; listening starts as soon as it is there. */
    @Volatile var waking = false
        private set
    /** Only the user can wake it, with the Muse app, and is being told so. */
    @Volatile var askingForApp = false
        private set
    private val main = android.os.Handler(context.mainLooper)
    private val announcer = Announcer(context)

    private fun wakeThenTalk() {
        waking = true
        changed()
        resume()
        var until = android.os.SystemClock.elapsedRealtime() + 30_000
        var tried = false // what is known about a sleeping Muse may be old, so one new attempt comes first
        val step = object : Runnable {
            override fun run() {
                if (!waking) return
                val late = android.os.SystemClock.elapsedRealtime() > until
                if (state != LinkState.ONLINE && !late) {
                    if (tried && !askingForApp && state == LinkState.ASLEEP && runner.wakeRefused) {
                        until = android.os.SystemClock.elapsedRealtime() + 90_000 // to get the phone out
                        askForApp()
                    }
                    tried = true
                    runner.nudge()
                    main.postDelayed(this, 3_000)
                    return
                }
                stopWaking()
                if (late) refuse() else pinched()
            }
        }
        main.post(step)
    }

    private fun askForApp() {
        android.util.Log.i("AuraPilot", "asking the user to open the Muse app")
        askingForApp = true
        announcer.say(context.getString(R.string.open_muse_spoken))
        changed()
    }

    private fun stopWaking() {
        waking = false
        askingForApp = false
        main.post(announcer::stop)
        changed()
    }

    private fun refuse() {
        val tone = runCatching { android.media.ToneGenerator(android.media.AudioManager.STREAM_MUSIC, 80) }.getOrNull() ?: return
        tone.startTone(android.media.ToneGenerator.TONE_PROP_NACK, 300)
        main.postDelayed(tone::release, 600)
    }
    /** The wake word was heard; true when [recorder] was taken over. */
    fun talk(recorder: android.media.AudioRecord) = voice.wake(recorder, chat())
    private fun chat() = if (state == LinkState.ONLINE) runner.current()?.let { (session, node) -> Chat(session, node) } else null

    /** Saves a picture for the Muse to open, replacing the one before, and returns where; null when that did not work. */
    fun hand(name: String, jpeg: ByteArray): String? = runner.current()?.let { (session, _) ->
        try { dev.aurapilot.link.Files(session).save("workspace/devices/aura-pilot/$name.jpg", jpeg) }
        catch (e: java.io.IOException) { android.util.Log.w("AuraPilot", "picture not saved: ${e.message}"); null }
    }

    /** A file of the Muse's, for example a picture it made. */
    fun fetch(path: String, limit: Int): ByteArray = (runner.current() ?: throw java.io.IOException("not connected")).let { (session, _) -> dev.aurapilot.link.Files(session).read(path, limit) }

    fun openPairing() {
        if (pairing != null) return
        stop()
        val identity = store.identity()
        pairingMessage = "スマホの Muse アプリで ${identity.bleName} を選んでください (5分間)"
        pairing = PairingServer(context, identity, store.sdkToken(), ::online, ::verify) { paired, error ->
            pairing = null
            pairingMessage = if (paired) "ペアリングできました" else error
            changed()
        }.also { it.open() }
        changed()
    }

    fun closePairing() { pairing?.close(false, "ペアリングを中止しました") }

    /** Forgets the tokens here. The device's entry in the Muse app is the user's to remove. */
    fun forget() { stop(); store.save(null); changed() }

    private fun verify(credentials: Credentials): String? = try {
        if (api.vms(credentials.accessToken).first.isEmpty()) "auth_failed"
        else { store.save(credentials); null }
    } catch (e: java.io.IOException) { "auth_failed" }

    private fun online(): Boolean {
        val manager = context.getSystemService(ConnectivityManager::class.java)
        return manager.getNetworkCapabilities(manager.activeNetwork)
            ?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true
    }

    private fun register(credentials: Credentials) = JSONObject()
        .put("node_id", credentials.nodeId).put("display_name", context.getString(R.string.app_name)).put("platform", "android")
        .put("version", BuildConfig.VERSION_NAME).put("device_family", "gadget").put("model_id", "aura-pilot")
        .put("metadata", JSONObject().put("model_name", "${context.getString(R.string.app_name)} on XREAL Aura"))
        .put("is_wakeup_supported", false).put("commands_v2", ScreenCommands.specs)

    private fun onState(new: LinkState) {
        state = new
        val manager = context.getSystemService(NotificationManager::class.java)
        if (new == LinkState.OFF || new == LinkState.NOT_PAIRED) manager.cancel(NOTIFICATION)
        else if (context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) {
            manager.createNotificationChannel(NotificationChannel(CHANNEL, "接続", NotificationManager.IMPORTANCE_LOW))
            val stop = PendingIntent.getBroadcast(context, 0, Intent(context, StopReceiver::class.java), PendingIntent.FLAG_IMMUTABLE)
            val open = PendingIntent.getActivity(context, 0, Intent(context, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
            manager.notify(NOTIFICATION, Notification.Builder(context, CHANNEL)
                .setSmallIcon(R.drawable.ic_agent).setContentTitle(label(new))
                .setContentText("画面を読み、操作できます").setOngoing(true).setOnlyAlertOnce(true).setContentIntent(open)
                .addAction(Notification.Action.Builder(null, "停止", stop).build()).build())
        }
        changed()
    }

    companion object {
        private const val CHANNEL = "muse"
        private const val NOTIFICATION = 1
        @Volatile private var instance: Muse? = null
        fun get(context: Context) = instance ?: synchronized(this) {
            instance ?: Muse(context.applicationContext).also { instance = it }
        }
        fun label(state: LinkState) = when (state) {
            LinkState.OFF -> "停止中"
            LinkState.CONNECTING -> "接続しています…"
            LinkState.ONLINE -> "接続中"
            LinkState.WAITING -> "再接続を待っています"
            LinkState.ASLEEP -> "接続先が眠っています"
            LinkState.NOT_PAIRED -> "ペアリングが必要です"
        }
    }
}

class StopReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) = Muse.get(context).stopForUser()
}
