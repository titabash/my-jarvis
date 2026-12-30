package dev.aurapilot

import android.content.Context
import android.content.Intent
import android.media.AudioFormat
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.util.Log
import java.text.Normalizer
import java.util.Locale
import java.util.concurrent.CompletableFuture
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/** Finds the agent's name in what the glasses' own speech recognition wrote down. */
object NameCall {
    /** Spellings of the default name; for any other, the user says it once and what was heard is kept. */
    private val KNOWN = mapOf("jarvis" to listOf("ジャービス", "ジャーヴィス", "ジャビス"))
    private val STOP = listOf("ストップ", "止めて", "とめて", "止まって", "とまって", "やめて", "中止", "キャンセル", "待って", "まって", "stop", "cancel").map(::plain)

    private val POLITE = setOf("", "ください", "下さい", "くれ", "くれる", "よ", "ね", "して", "please", "it", "now")

    fun spellings(name: String, learned: Collection<String>) = (listOf(name) + KNOWN[plain(name)].orEmpty() + learned).distinct()

    /** Without case, width, long marks, spaces, and the difference between the two kana. */
    fun plain(text: String): String = Normalizer.normalize(text, Normalizer.Form.NFKC).lowercase(Locale.ROOT)
        .replace("ヴィ", "ビ").replace("ヴ", "ブ").filter { it.isLetterOrDigit() && it != 'ー' }
        .map { if (it in 'ァ'..'ヶ') it - 0x60 else it }.joinToString("")

    /** What follows the name in the first of [heard] that has it, or null when none does. One wrong letter in four or more is let pass. */
    fun after(heard: List<String>, names: List<String>): String? {
        val wanted = names.map(::plain).filter { it.length >= 2 }
        for (text in heard.map(::plain)) for (name in wanted) {
            text.indexOf(name).takeIf { it >= 0 }?.let { return text.substring(it + name.length) }
            if (name.length >= 4) for (length in name.length downTo name.length - 1) for (at in 0..text.length - length)
                if (distance(text.substring(at, at + length), name) <= 1) return text.substring(at + length)
        }
        return null
    }

    /** A plain wish to stop, as opposed to "stop the music" or "stop that and do this". */
    fun isStop(rest: String) = STOP.any { rest.startsWith(it) && rest.removePrefix(it) in POLITE || rest == it + it }

    private fun distance(a: String, b: String): Int {
        var row = IntArray(b.length + 1) { it }
        for (i in a.indices) {
            val next = IntArray(b.length + 1); next[0] = i + 1
            for (j in b.indices) next[j + 1] = minOf(row[j + 1] + 1, next[j] + 1, row[j] + if (a[i] == b[j]) 0 else 1)
            row = next
        }
        return row[b.length]
    }
}

/**
 * One utterance written down by Android's recognizer on the glasses; the sound does not leave them. [words] are told to it
 * beforehand, so that it prefers them to words that sound alike.
 */
class Dictation(context: Context, words: List<String>) : AutoCloseable {
    private val main = Handler(Looper.getMainLooper())
    private val sound = LinkedBlockingQueue<ShortArray>()
    private val done = CompletableFuture<List<String>>()
    private var recognizer: SpeechRecognizer? = null
    private val language = language(context) ?: Locale.getDefault().toLanguageTag()
    /** What it heard so far, the likeliest first. */
    @Volatile var heard = emptyList<String>()
        private set

    init {
        val (read, write) = ParcelFileDescriptor.createPipe()
        thread(name = "dictation", isDaemon = true) {
            try {
                ParcelFileDescriptor.AutoCloseOutputStream(write).use { out ->
                    while (true) {
                        val piece = sound.take()
                        if (piece.isEmpty()) break
                        val bytes = java.nio.ByteBuffer.allocate(piece.size * 2).order(java.nio.ByteOrder.LITTLE_ENDIAN)
                        bytes.asShortBuffer().put(piece)
                        out.write(bytes.array())
                    }
                }
            } catch (_: java.io.IOException) { } // it stopped reading
        }
        main.post {
            try {
                recognizer = create(context).also {
                    it.setRecognitionListener(listener)
                    it.startListening(intent(words, language).putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE, read)
                        .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_CHANNEL_COUNT, 1)
                        .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_ENCODING, AudioFormat.ENCODING_PCM_16BIT)
                        .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_SAMPLING_RATE, SAMPLE_RATE))
                }
            } catch (e: RuntimeException) { Log.w("AuraPilot", "no recognition: $e"); done.complete(emptyList()) }
            main.postDelayed({ read.close() }, 1_000) // the recognizer has its own copy by then
        }
    }

    fun feed(piece: ShortArray) { sound += piece }

    /** Ends the sound and gives what was heard. */
    fun finish(): List<String> {
        sound += ShortArray(0)
        return runCatching { done.get(FINISH_MS, TimeUnit.MILLISECONDS) }.getOrNull()?.ifEmpty { null } ?: heard
    }

    override fun close() { sound += ShortArray(0); main.post { recognizer?.destroy(); recognizer = null } }

    private val listener get() = object : RecognitionListener {
        private fun texts(results: Bundle?) = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION).orEmpty().filter { it.isNotBlank() }
        override fun onPartialResults(partial: Bundle?) { texts(partial).ifEmpty { null }?.let { heard = it } }
        override fun onResults(results: Bundle?) { texts(results).ifEmpty { null }?.let { heard = it }; done.complete(heard) }
        override fun onError(error: Int) {
            if (error == SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED || error == SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE) lacking += language
            if (error != SpeechRecognizer.ERROR_NO_MATCH && error != SpeechRecognizer.ERROR_SPEECH_TIMEOUT) Log.w("AuraPilot", "recognition error $error")
            done.complete(heard)
        }
        override fun onReadyForSpeech(params: Bundle?) = Unit
        override fun onBeginningOfSpeech() = Unit
        override fun onRmsChanged(rms: Float) = Unit
        override fun onBufferReceived(buffer: ByteArray?) = Unit
        override fun onEndOfSpeech() = Unit
        override fun onEvent(type: Int, params: Bundle?) = Unit
    }

    companion object {
        private const val FINISH_MS = 2_500L
        /** Google's speech services, whose recognizer is on the Aura; the one its system names as on-device is not installed. */
        private val GOOGLE = android.content.ComponentName("com.google.android.tts", "com.google.android.apps.speech.tts.googletts.service.GoogleTTSRecognitionService")

        fun available(context: Context) = context.packageManager.queryIntentServices(Intent(android.speech.RecognitionService.SERVICE_INTERFACE), 0)
            .any { it.serviceInfo.packageName == GOOGLE.packageName && it.serviceInfo.name == GOOGLE.className }

        fun create(context: Context): SpeechRecognizer = SpeechRecognizer.createSpeechRecognizer(context, GOOGLE)

        /** Languages the glasses turned out to have no speech data for. */
        private val lacking = java.util.concurrent.CopyOnWriteArraySet<String>()
        /** The app's language, or else the glasses' own, whichever has speech data; null when neither does. */
        private fun language(context: Context): String? {
            val own = context.getSystemService(android.app.LocaleManager::class.java).systemLocales
            return (listOf(Locale.getDefault()) + (0 until own.size()).map(own::get)).map(Locale::toLanguageTag).firstOrNull { it !in lacking }
        }

        /** Whether it can hear in one of those languages now; asks the recognizer, so not on the main thread. */
        fun works(context: Context): Boolean {
            lacking.clear()
            repeat(4) {
                val asked = language(context) ?: return false
                Dictation(context, emptyList()).use { it.finish() }
                if (asked !in lacking) return true
            }
            return false
        }

        fun intent(words: List<String>, language: String = Locale.getDefault().toLanguageTag()): Intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE, language)
            .putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true).putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true).putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 5)
            .putStringArrayListExtra(RecognizerIntent.EXTRA_BIASING_STRINGS, ArrayList(words))
    }
}
