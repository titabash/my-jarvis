package dev.aurapilot

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import dev.aurapilot.Hud.ask
import dev.aurapilot.Hud.dp
import dev.aurapilot.Hud.label
import dev.aurapilot.Hud.lit
import dev.aurapilot.Hud.pill
import dev.aurapilot.link.LinkState

/** The core and what the Muse says. Tapping the core does the next sensible thing: connect, talk, send or hush. */
class MainActivity : Activity() {
    private val muse by lazy { Muse.get(this) }
    private lateinit var core: CoreView
    private lateinit var link: TextView
    private lateinit var title: TextView
    private lateinit var caption: TextView
    private lateinit var answer: TextView
    private lateinit var connect: Button
    private var inFront = false
    private val refresh: () -> Unit = { runOnUiThread { show(); connectByItself() } }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        core = CoreView(this).apply { level = { muse.voice.level }; isClickable = true; setOnClickListener { tapped() } }
        link = label(14f, spacing = 0.12f)
        title = label(18f, Hud.WHITE, 0.3f)
        if (!muse.welcomed && savedInstanceState == null) startActivity(Intent(this, WelcomeActivity::class.java))
        caption = label(20f, Hud.CYAN, 0.08f).apply { gravity = Gravity.CENTER }
        answer = label(26f, Hud.WHITE).apply { gravity = Gravity.CENTER; setLineSpacing(0f, 1.2f) }
        connect = pill("") { if (isLinkOn()) muse.stopForUser() else connect() }
        val setup = pill(getString(R.string.settings)) { startActivity(Intent(this, SetupActivity::class.java)) }

        fun row(vararg views: View) = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            views.forEach { addView(it, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = dp(12) }) }
        }
        setContentView(FrameLayout(this).apply {
            fitsSystemWindows = true
            setPadding(dp(28), dp(20), dp(28), dp(20))
            addView(LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                addView(core, LinearLayout.LayoutParams(-1, 0, 1f))
                addView(caption, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6) })
                addView(ScrollView(context).apply { isFillViewport = true; addView(answer) },
                    LinearLayout.LayoutParams(dp(760), dp(112)).apply { topMargin = dp(8) })
                addView(row(connect, setup), LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(12) })
            }, FrameLayout.LayoutParams(-1, -1))
            addView(LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                addView(title)
                addView(link)
            }, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.START))
        })
    }

    override fun onStart() { super.onStart(); muse.listeners += refresh; show() }

    override fun onResume() {
        super.onResume()
        if (!muse.welcomed) return // the first start comes first; its questions one at a time
        inFront = true
        if (!muse.isPairing) PairingServer.restoreName(this)
        if (muse.pinchWanted && !askedHands && !granted(PilotService.HAND_TRACKING)) {
            askedHands = true
            requestPermissions(arrayOf(PilotService.HAND_TRACKING), ASK_HANDS)
        }
        if (muse.cameraWanted && !muse.cameraAsked && granted(PilotService.HAND_TRACKING) && !granted(Manifest.permission.CAMERA)) {
            muse.cameraAsked = true
            ask(R.string.camera_title, R.string.camera_consent, R.string.camera_on) { requestPermissions(arrayOf(Manifest.permission.CAMERA), ASK_CAMERA) }
        }
        connectByItself()
    }

    override fun onPause() { inFront = false; super.onPause() }

    /** Opening the app connects; the first time it asks. */
    private fun connectByItself() {
        if (!inFront || !muse.wantsConnection) return
        if (muse.consented) started() else if (!asked) { asked = true; connect() }
    }
    private var asked = false
    private var askedHands = false

    /** Unless this is the assistant, the microphone is never on behind a hidden screen. */
    override fun onStop() { muse.voice.cancelListening(); muse.listeners -= refresh; super.onStop() }

    private fun isLinkOn() = muse.isLinkOn

    private fun show() {
        val voice = muse.voice
        val paired = muse.store.credentials() != null
        val ready = paired && PilotService.current != null
        core.mood = muse.mood
        caption.text = when (core.mood) {
            CoreView.Mood.LISTENING -> getString(R.string.listening)
            CoreView.Mood.SENDING -> getString(R.string.sending)
            CoreView.Mood.LOOKING -> getString(R.string.looking)
            CoreView.Mood.THINKING -> getString(R.string.thinking)
            CoreView.Mood.SPEAKING -> getString(R.string.tap_to_silence)
            CoreView.Mood.STANDBY -> getString(R.string.tap_to_talk)
            CoreView.Mood.CONNECTING -> getString(R.string.connecting)
            CoreView.Mood.OFFLINE -> when {
                muse.state == LinkState.ASLEEP -> getString(R.string.open_muse)
                PilotService.current == null -> getString(R.string.service_off)
                !paired -> getString(R.string.tap_to_pair)
                else -> getString(R.string.tap_to_connect)
            }
        }
        caption.setTextColor(if (core.mood == CoreView.Mood.THINKING) Hud.GOLD else Hud.CYAN)
        core.contentDescription = caption.text
        answer.text = voice.message
        link.text = getString(Muse.label(muse.state))
        title.text = muse.agentName.uppercase()
        connect.text = getString(if (isLinkOn()) R.string.disconnect else R.string.connect)
        connect.isEnabled = isLinkOn() || ready && !muse.isPairing
        connect.lit(isLinkOn())
    }

    private fun tapped() {
        when {
            muse.voice.state != Voice.State.IDLE || muse.state == LinkState.ONLINE -> withMicrophone(ASK_TALK) { muse.talk() }
            isLinkOn() -> Unit
            PilotService.current == null -> Unit
            muse.store.credentials() == null -> startActivity(Intent(this, SetupActivity::class.java))
            else -> connect()
        }
    }

    private fun connect() {
        val start = {
            muse.consented = true
            if (granted(Manifest.permission.POST_NOTIFICATIONS)) started()
            else requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), ASK_NOTIFY)
        }
        if (muse.consented) start() else ask(R.string.consent_title, R.string.consent, R.string.connect, start)
    }

    private fun started() = muse.start()

    private fun withMicrophone(code: Int, action: () -> Unit) =
        if (granted(Manifest.permission.RECORD_AUDIO)) action() else requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), code)

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<String>, results: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, results)
        when {
            requestCode == ASK_HANDS -> { if (!granted(PilotService.HAND_TRACKING)) muse.pinchWanted = false; muse.changed() }
            requestCode == ASK_CAMERA -> Unit // without it the Muse is told that it cannot look
            requestCode == ASK_NOTIFY -> started() // works without the notification too; this screen can also stop it
            !granted(Manifest.permission.RECORD_AUDIO) -> Unit
            requestCode == ASK_TALK -> muse.talk()
        }
    }

    private fun granted(permission: String) = checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED

    companion object {
        private const val ASK_NOTIFY = 1
        private const val ASK_TALK = 2
        private const val ASK_HANDS = 4
        private const val ASK_CAMERA = 5
    }
}
