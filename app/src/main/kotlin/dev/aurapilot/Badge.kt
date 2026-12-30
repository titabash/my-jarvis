package dev.aurapilot

import android.accessibilityservice.AccessibilityService
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.TextView

/** The core at the top right, over any app, from talking to it until its answer has been spoken. It takes no touches. */
class Badge(private val service: AccessibilityService) {
    private val muse = Muse.get(service)
    private val main = Handler(Looper.getMainLooper())
    private val windows = service.getSystemService(WindowManager::class.java)
    private var core: CoreView? = null
    private var corner: View? = null
    private var notice: TextView? = null
    private val refresh: () -> Unit = { main.post(::sync) }

    fun open() { muse.watchers += refresh; refresh() }
    fun close() { muse.watchers -= refresh; main.post { remove() } }

    private fun sync() {
        val preview = previewUntil - SystemClock.elapsedRealtime()
        if (PilotService.current !== service) return remove()
        if (preview > 0) main.postDelayed(::sync, preview)
        val scanning = (service as? PilotService)?.scan?.isOn == true
        if (!muse.isTalking && !muse.waking && !scanning && preview <= 0) { showNotice(null); core?.present = false; return }
        val view = core ?: CoreView(service).also { view ->
            view.small = true
            view.level = { muse.voice.level }
            view.presence = 0f
            view.onGone = ::remove
            // Android XR cuts one panel to the size of everything drawn here and keeps its middle in front of the eyes.
            // So an empty dot in the opposite corner keeps the core away from the middle. It must stay a dot: a sheet over
            // the whole size stopped the hands' rays on their way to the apps behind it, though it was set to take no touches.
            val corner = View(service).apply { importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO }
            try {
                windows.addView(corner, layout(DOT, DOT).apply { title = "Agent corner"; x = WIDTH - DOT; y = HEIGHT - DOT })
                this.corner = corner
                windows.addView(view, layout(CORE, CORE).apply { title = "Agent core" })
                core = view
            } catch (e: RuntimeException) { Log.w("AuraPilot", "no core: $e"); return remove() }
        }
        view.present = true
        showNotice(when {
            muse.askingForApp || preview > 0 && previewMood == CoreView.Mood.OFFLINE -> service.getString(R.string.open_muse)
            SystemClock.elapsedRealtime() < doingUntil && view.mood != CoreView.Mood.LISTENING -> doing
            else -> null
        })
        view.mood = if (muse.isTalking || muse.waking) muse.mood else if (scanning) CoreView.Mood.LOOKING else previewMood
        view.contentDescription = when (view.mood) {
            CoreView.Mood.LISTENING -> service.getString(R.string.badge_listening)
            CoreView.Mood.SENDING -> service.getString(R.string.badge_sending)
            CoreView.Mood.SPEAKING -> service.getString(R.string.badge_speaking)
            CoreView.Mood.LOOKING -> if (scanning) service.getString(R.string.scanning) else service.getString(R.string.badge_photo)
            CoreView.Mood.CONNECTING -> service.getString(R.string.badge_connecting)
            else -> service.getString(R.string.badge_thinking)
        }
    }

    /** Says what is being done, for a moment. */
    fun caption(text: String) { main.post { if (muse.effectsWanted) { doing = text; doingUntil = SystemClock.elapsedRealtime() + CAPTION_MS; sync(); main.postDelayed(::sync, CAPTION_MS) } } }
    private var doing = ""
    private var doingUntil = 0L

    /** Below the core: that the user has to open the Muse app, or what is being done. */
    private fun showNotice(text: String?) {
        if (text == null) { notice?.let { runCatching { windows.removeView(it) } }; notice = null; return }
        notice?.let { if (it.text.toString() != text) it.text = text; return }
        val view = TextView(service).apply {
            this.text = text
            setTextColor(Hud.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_PX, 34f)
            setPadding(28, 20, 28, 20)
            maxWidth = WIDTH * 2 / 3
            background = GradientDrawable().apply { setColor(0xE6061018.toInt()); cornerRadius = 24f; setStroke(2, Hud.CYAN) }
        }
        val size = WindowManager.LayoutParams.WRAP_CONTENT
        try { windows.addView(view, layout(size, size).apply { title = "Agent notice"; y = CORE + 8 }); notice = view }
        catch (e: RuntimeException) { Log.w("AuraPilot", "no notice: $e") }
    }

    private fun layout(width: Int, height: Int) = WindowManager.LayoutParams(width, height,
        WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN, PixelFormat.TRANSLUCENT)
        .apply { gravity = Gravity.TOP or Gravity.END }

    private fun remove() {
        showNotice(null)
        listOfNotNull(core, corner).forEach { runCatching { windows.removeView(it) } }
        core = null
        corner = null
    }

    internal companion object {
        /** Until then the core shows without any recording, to check it. */
        @Volatile var previewUntil = 0L
        @Volatile var previewMood = CoreView.Mood.LISTENING
        /** Pixels; about 0.38 mm each, a little over half a meter away. The wearer saw the core well with these. */
        private const val WIDTH = 1_240
        private const val HEIGHT = 660
        private const val CORE = 160
        private const val DOT = 2
        private const val CAPTION_MS = 2_600L
    }
}
