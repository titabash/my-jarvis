package dev.aurapilot

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.sqrt

const val SAMPLE_RATE = 16_000

/** Decides from the loudness of each short piece of sound when the user has finished speaking. */
class EndOfSpeech(private val startWaitMs: Int = START_WAIT_MS, private val minVoiceMs: Int = MIN_VOICE_MS) {
    enum class Verdict { GO_ON, FINISHED, NOTHING_SAID }
    private var quietest = Double.MAX_VALUE
    private var totalMs = 0
    private var voicedMs = 0
    private var silentMs = 0
    var loudness = 0.0
        private set
    val heard get() = voicedMs >= minVoiceMs

    fun add(samples: ShortArray, size: Int): Verdict {
        val ms = size * 1000 / SAMPLE_RATE
        loudness = sqrt((0 until size).sumOf { samples[it].toDouble() * samples[it] } / size.coerceAtLeast(1))
        quietest = minOf(quietest, loudness)
        totalMs += ms
        if (loudness > maxOf(MIN_LOUDNESS, quietest * 3)) { voicedMs += ms; silentMs = 0 }
        else { silentMs += ms; if (!heard && silentMs > 500) voicedMs = 0 } // a click is not speech
        return when {
            heard && (silentMs >= END_SILENCE_MS || totalMs >= MAX_MS) -> Verdict.FINISHED
            !heard && totalMs >= startWaitMs -> Verdict.NOTHING_SAID
            else -> Verdict.GO_ON
        }
    }

    companion object {
        const val MAX_MS = 40_000
        /** How long the user may take to go on after an answer. */
        const val FOLLOW_UP_MS = 20_000
        /** Enough for a single short word such as ストップ, of which little more than two vowels is loud. */
        const val OVERHEARD_MS = 150
        private const val MIN_LOUDNESS = 250.0
        private const val MIN_VOICE_MS = 200
        private const val END_SILENCE_MS = 1_400
        private const val START_WAIT_MS = 7_000
    }
}

/** 16-bit mono samples as a WAV file. */
fun wav(pcm: ByteArray): ByteArray = ByteBuffer.allocate(44 + pcm.size).order(ByteOrder.LITTLE_ENDIAN)
    .put("RIFF".toByteArray()).putInt(36 + pcm.size).put("WAVEfmt ".toByteArray()).putInt(16)
    .putShort(1).putShort(1).putInt(SAMPLE_RATE).putInt(SAMPLE_RATE * 2).putShort(2).putShort(16)
    .put("data".toByteArray()).putInt(pcm.size).put(pcm).array()

/** Why the Muse may not operate the glasses just now, or null. Times are since then, or null when it never happened. */
fun operatingBlocked(speaking: Boolean, sinceWordsMs: Long?, sinceStopMs: Long?): String? = when {
    speaking -> "the wearer is saying something new; stop here, wait for their message and do what it says"
    sinceStopMs != null && sinceStopMs < 60_000 -> "the wearer stopped this; do nothing more until they ask again"
    // Commands decided on before the Muse could read the new words.
    sinceWordsMs != null && sinceWordsMs < 1_500 -> "the wearer just said something new; read their latest message first and do what it says"
    else -> null
}
