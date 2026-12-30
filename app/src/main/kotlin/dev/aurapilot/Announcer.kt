package dev.aurapilot

import android.content.Context
import android.speech.tts.TextToSpeech
import android.util.Log
import java.util.Locale

/** Says one sentence with the glasses' own voice; it needs no connection. All calls on the main thread. */
class Announcer(private val context: Context) {
    private var engine: TextToSpeech? = null

    fun say(text: String) {
        stop()
        lateinit var mine: TextToSpeech
        mine = TextToSpeech(context) { status ->
            if (engine !== mine) return@TextToSpeech // stopped meanwhile
            val ready = status == TextToSpeech.SUCCESS && mine.setLanguage(Locale.forLanguageTag(context.getString(R.string.language))) >= TextToSpeech.LANG_AVAILABLE
            if (!ready || mine.speak(text, TextToSpeech.QUEUE_FLUSH, null, "notice") != TextToSpeech.SUCCESS) Log.w("AuraPilot", "no voice for the notice: $status")
        }
        engine = mine
    }

    fun stop() { engine?.shutdown(); engine = null }
}
