package dev.aurapilot

import dev.aurapilot.EndOfSpeech.Verdict
import org.junit.Assert.assertEquals
import org.junit.Test

class SpeechTest {
    private val piece = SAMPLE_RATE / 20 // 50 ms
    private fun EndOfSpeech.hear(loudness: Int, ms: Int): Verdict {
        repeat(ms / 50) { add(ShortArray(piece) { i -> (if (i % 2 == 0) loudness else -loudness).toShort() }, piece).let { v -> if (v != Verdict.GO_ON) return v } }
        return Verdict.GO_ON
    }

    @Test fun endsAfterThePauseButNotWithinASentence() {
        val speech = EndOfSpeech()
        assertEquals(Verdict.GO_ON, speech.hear(60, 1_000))
        assertEquals(Verdict.GO_ON, speech.hear(3_000, 800))
        assertEquals(Verdict.GO_ON, speech.hear(60, 900))
        assertEquals(Verdict.GO_ON, speech.hear(3_000, 500))
        assertEquals(Verdict.FINISHED, speech.hear(60, 1_500))
    }

    @Test fun noiseAndClicksAreNotSpeech() {
        assertEquals(Verdict.NOTHING_SAID, EndOfSpeech().hear(600, 8_000)) // a steady fan
        val clicks = EndOfSpeech()
        repeat(4) { clicks.hear(60, 900); clicks.hear(5_000, 100) }
        assertEquals(Verdict.NOTHING_SAID, clicks.hear(60, 8_000))
    }

    @Test fun neverRecordsForever() {
        val speech = EndOfSpeech()
        speech.hear(60, 100)
        assertEquals(Verdict.FINISHED, speech.hear(3_000, EndOfSpeech.MAX_MS))
    }
}
