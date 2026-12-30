package dev.aurapilot

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaDataSource
import android.media.MediaPlayer
import android.media.MediaRecorder
import android.media.audiofx.Visualizer
import android.util.Log
import dev.aurapilot.link.Chat
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * Talking with the Muse. The microphone is on from the user's press until they stop speaking, and again for
 * a few seconds after each answer so that they can go on. While the Muse works it waits for the agent's name, so that they
 * can stop it or say something new; nothing else said then is sent. Recordings are kept in memory only.
 */
internal class Voice(private val context: Context, private val changed: () -> Unit, private val names: () -> List<String>, private val mayListen: () -> Boolean) {
    enum class State { IDLE, LISTENING, SENDING, THINKING, SPEAKING }

    private inner class Talk {
        @Volatile var cancelled = false
        /** What the user just said may be answered with one picture, if it needs one. */
        @Volatile var pictureLeft = false
        @Volatile var sendNow = false
        /** Said while the Muse worked, to be sent. */
        val more = java.util.concurrent.ConcurrentLinkedQueue<ByteArray>()
        @Volatile var interruptions = 0
    }
    /** The user is speaking while the Muse works, until their words are sent. */
    @Volatile var interrupting = false
        private set
    @Volatile private var wordsAt = 0L
    @Volatile private var stoppedAt = 0L
    /** Why the Muse must not operate anything now, or null. */
    fun operatingBlocked() = android.os.SystemClock.uptimeMillis().let { now ->
        operatingBlocked(interrupting, if (wordsAt > 0) now - wordsAt else null, if (stoppedAt > 0) now - stoppedAt else null)
    }
    @Volatile private var talk: Talk? = null
    @Volatile var state = State.IDLE
        private set
    /** What the Muse said, or what went wrong. */
    @Volatile var message = ""
        private set

    /** The one button: start talking, send what was said, or silence the answer. */
    @Synchronized fun press(chat: () -> Chat?, cue: Boolean = false) {
        val current = talk
        when {
            current == null -> begin(chat() ?: return show(State.IDLE, context.getString(R.string.connect_first)), cue)
            state == State.LISTENING -> current.sendNow = true
            else -> { stoppedAt = android.os.SystemClock.uptimeMillis(); cancel() }
        }
    }

    private fun begin(chat: Chat, cue: Boolean) {
        val new = Talk()
        talk = new
        show(State.LISTENING, "")
        thread(name = "voice", isDaemon = true) { if (cue) chime(); run(new, chat) }
    }

    /** Nothing more is recorded, sent or spoken. What the Muse was already asked to do is not undone. */
    @Synchronized fun cancel() {
        talk?.cancelled = true
        talk = null
        interrupting = false
        if (state != State.IDLE) show(State.IDLE, message)
    }

    /** For when the screen goes away. As the assistant, the user is not looking at it anyway. */
    fun cancelListening() { if (state == State.LISTENING && !Assistant.isOn) cancel() }

    /** The camera is being used for the user's question. */
    @Volatile var looking = false
        private set

    /**
     * Runs [take] when the user has just asked something and no picture was taken for it yet; null otherwise. [take]
     * gets a check whether the user is still waiting for the answer.
     */
    fun <T> picture(take: (wanted: () -> Boolean) -> T): T? {
        val asked = synchronized(this) {
            talk?.takeIf { it.pictureLeft && (state == State.SENDING || state == State.THINKING || state == State.SPEAKING) }?.also { it.pictureLeft = false; looking = true }
        } ?: return null
        changed()
        try { return take { talk === asked && !asked.cancelled } } finally { answered = false; looking = false; changed() }
    }

    private fun show(new: State, text: String) { state = new; message = text; changed() }
    private fun show(talk: Talk, new: State, text: String = message) = synchronized(this) { if (this.talk === talk) show(new, text) }

    /** How loud the user or the answer is, 0 to 1, for the screen; less than 0 when unknown. */
    @Volatile var level = 0f
        private set


    private fun run(talk: Talk, chat: Chat) {
        val audio = context.getSystemService(AudioManager::class.java)
        val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT).setAudioAttributes(ASSISTANT).build()
        audio.requestAudioFocus(focus) // so that music is neither recorded nor talked over
        var end: String? = null
        try {
            for (turn in 0 until MAX_TURNS) {
                val recording = record(talk, first = turn == 0)
                if (talk.cancelled) return
                if (recording == null) { if (turn == 0) end = context.getString(R.string.not_heard); return }
                talk.pictureLeft = true
                answered = false
                asked = android.os.SystemClock.uptimeMillis()
                stoppedAt = 0
                show(talk, State.SENDING, context.getString(R.string.sending_words))
                answer(talk, chat, recording)
                talk.pictureLeft = false
                if (talk.cancelled || !mayListen()) return
                show(talk, State.LISTENING)
                chime()
            }
        } catch (e: Exception) {
            Log.w("AuraPilot", "voice failed: ${e.message}")
            end = context.getString(R.string.went_wrong, e.message)
        } finally {
            audio.abandonAudioFocusRequest(focus)
            synchronized(this) { if (this.talk === talk) { this.talk = null; show(State.IDLE, end ?: message) } }
        }
    }

    @Volatile var asked = 0L
        private set
    /** [message] is an answer, given with everything at hand: the picture too, if one was taken. */
    @Volatile var answered = false
        private set
    /** Notes in the log how long after the wearer stopped speaking something happened; never what was said. */
    fun mark(what: String) { if (asked > 0) Log.i("AuraPilot", "+${android.os.SystemClock.uptimeMillis() - asked} ms: $what") }

    /** Sends the recording and returns when every answer to it has been spoken. */
    private fun answer(talk: Talk, chat: Chat, recording: ByteArray) {
        val speaker = Executors.newSingleThreadExecutor()
        val unread = java.util.concurrent.atomic.AtomicInteger() // answers still to be spoken
        var working = true
        val ears = thread(name = "ears", isDaemon = true) { overhear(talk) { working && !talk.cancelled } }
        try {
            chat.ask(recording, { talk.cancelled }, {
                mark("words sent, ${recording.size / 1024} KB")
                show(talk, State.THINKING, context.getString(R.string.thinking_words))
                speaker.execute { if (!talk.cancelled) chime(SENT) } // in line before the answer, so they never overlap
            }, more = talk.more::poll, onMore = { sent ->
                mark(if (sent) "more words sent" else "more words not sent")
                if (sent) { talk.pictureLeft = true; answered = false }
                wordsAt = android.os.SystemClock.uptimeMillis()
                synchronized(this) { if (this.talk === talk) { interrupting = false; show(State.THINKING, if (sent) context.getString(R.string.thinking_words) else context.getString(R.string.not_sent)) } }
                if (sent) thread(name = "sent", isDaemon = true) { chime(SENT) }
            }, speaking = { interrupting || unread.get() > 0 }) { id, text ->
                mark("answer, ${text.length} letters")
                answered = true
                show(talk, State.THINKING, text)
                val before = talk.interruptions
                unread.incrementAndGet()
                speaker.execute { try { speak(talk, chat, id, text) { talk.cancelled || talk.interruptions != before } } finally { unread.decrementAndGet() } }
            }
        } finally {
            working = false
            ears.join(1_000) // the microphone is free again before the next recording
            speaker.shutdown()
            speaker.awaitTermination(5, TimeUnit.MINUTES)
        }
    }

    /**
     * Waits for the agent's name while the Muse works and speaks, so that the user can stop it or say something new. What is
     * said without the name is dropped on the glasses. Their own sound hardly reaches their microphones: 62 at most, where
     * [EndOfSpeech] takes 250 for a voice.
     */
    private fun overhear(talk: Talk, live: () -> Boolean) {
        if (!Dictation.available(context)) return // holding Home still stops it
        fun may() = (state == State.THINKING || state == State.SPEAKING) && !looking && mayListen()
        try {
            while (live() && talk.interruptions < MAX_INTERRUPTIONS) {
                Thread.sleep(200)
                if (interrupting || !may()) continue
                val recorder = recorder()
                var words: ByteArray? = null
                try {
                    recorder.startRecording()
                    words = call(talk, recorder) { live() && (interrupting || may()) }
                } finally {
                    recorder.release()
                    level = 0f
                    if (words == null && interrupting) { interrupting = false; changed() }
                }
                words?.let { talk.more += it }
            }
        } catch (e: Exception) { Log.w("AuraPilot", "not listening while working: ${e.message}") }
    }

    /** What was said with the agent's name, or after it, as WAV. */
    private fun call(talk: Talk, recorder: AudioRecord, go: () -> Boolean): ByteArray? {
        val names = names()
        val piece = ShortArray(SAMPLE_RATE / 20)
        val kept = java.util.ArrayDeque<ShortArray>()
        fun waiting() = EndOfSpeech(EndOfSpeech.FOLLOW_UP_MS, EndOfSpeech.OVERHEARD_MS)
        var speech = waiting()
        var dictation: Dictation? = null
        var named = false // said alone, so what comes next is meant for the agent
        try {
            while (go()) {
                val got = recorder.read(piece, 0, piece.size)
                if (got <= 0) throw IOException(context.getString(R.string.no_microphone))
                val copy = piece.copyOf(got)
                kept += copy
                val verdict = speech.add(piece, got)
                if (!speech.heard) while (kept.size > LEAD_PIECES) kept.removeFirst()
                else dictation?.feed(copy) ?: Dictation(context, names).also { new -> dictation = new; kept.forEach(new::feed) }
                if (!interrupting && dictation?.let { NameCall.after(it.heard, names) } != null && !breakIn(talk)) return null
                if (interrupting) level = (speech.loudness / 4_000).toFloat().coerceIn(0f, 1f)
                if (verdict == EndOfSpeech.Verdict.NOTHING_SAID) { if (named) return null; speech = waiting() }
                if (verdict != EndOfSpeech.Verdict.FINISHED) continue
                val heard = dictation?.use { it.finish() }.orEmpty()
                dictation = null
                val rest = NameCall.after(heard, names) ?: if (named) heard.firstOrNull()?.let(NameCall::plain).orEmpty() else null
                if (rest != null && !interrupting && !breakIn(talk)) return null
                if (rest != null && (rest.isNotEmpty() || named)) {
                    val stop = NameCall.isStop(rest)
                    mark(if (stop) "stopped by voice" else "called with new words")
                    stoppedAt = if (stop) android.os.SystemClock.uptimeMillis() else 0
                    val bytes = ByteBuffer.allocate(kept.sumOf { it.size } * 2).order(ByteOrder.LITTLE_ENDIAN)
                    kept.forEach { bytes.asShortBuffer().put(it); bytes.position(bytes.position() + it.size * 2) }
                    return wav(bytes.array())
                }
                if (interrupting) named = true
                kept.clear()
                speech = if (named) EndOfSpeech(minVoiceMs = EndOfSpeech.OVERHEARD_MS) else waiting()
            }
        } finally { dictation?.close() }
        return null
    }

    /** The agent was called: nothing more is operated or read out until the user has finished. */
    private fun breakIn(talk: Talk): Boolean = synchronized(this) {
        if (this.talk !== talk || talk.cancelled) return false
        talk.interruptions++; interrupting = true; mark("called by name"); changed()
        thread(name = "called", isDaemon = true) { chime() }
        true
    }

    /** How the name sounds to the glasses' recognizer, said by this user now; null when nothing was understood. */
    fun learnName(): String? {
        val recorder = recorder()
        try {
            recorder.startRecording()
            val speech = EndOfSpeech(minVoiceMs = EndOfSpeech.OVERHEARD_MS)
            val piece = ShortArray(SAMPLE_RATE / 20)
            Dictation(context, names()).use { dictation ->
                while (true) {
                    val got = recorder.read(piece, 0, piece.size)
                    if (got <= 0) throw IOException(context.getString(R.string.no_microphone))
                    dictation.feed(piece.copyOf(got))
                    when (speech.add(piece, got)) {
                        EndOfSpeech.Verdict.NOTHING_SAID -> return null
                        EndOfSpeech.Verdict.FINISHED -> return dictation.finish().firstOrNull()?.trim()?.takeIf { NameCall.plain(it).length in 2..20 }
                        else -> Unit
                    }
                }
            }
        } finally { recorder.release() }
    }

    /** The user's words as WAV, or null when nothing was said. */
    private fun record(talk: Talk, first: Boolean): ByteArray? {
        val recorder = recorder()
        talk.sendNow = false
        try {
            recorder.startRecording()
            val pcm = ByteArrayOutputStream()
            val piece = ShortArray(SAMPLE_RATE / 20)
            val bytes = ByteBuffer.allocate(piece.size * 2).order(ByteOrder.LITTLE_ENDIAN)
            val speech = if (first) EndOfSpeech() else EndOfSpeech(EndOfSpeech.FOLLOW_UP_MS)
            while (!talk.cancelled) {
                val got = recorder.read(piece, 0, piece.size)
                if (got <= 0) throw IOException(context.getString(R.string.no_microphone))
                bytes.asShortBuffer().put(piece, 0, got)
                pcm.write(bytes.array(), 0, got * 2)
                val verdict = speech.add(piece, got)
                level = (speech.loudness / 4_000).toFloat().coerceIn(0f, 1f)
                if (verdict == EndOfSpeech.Verdict.NOTHING_SAID) return null
                if (talk.sendNow && !speech.heard) return null
                if (verdict == EndOfSpeech.Verdict.FINISHED || talk.sendNow) return wav(pcm.toByteArray())
            }
            return null
        } finally { recorder.release(); level = 0f }
    }

    /** Speaks an answer unless and until it is [unwanted]. */
    private fun speak(talk: Talk, chat: Chat, id: String, text: String, unwanted: () -> Boolean) {
        if (unwanted()) return
        try {
            val mp3 = chat.speech(id, unwanted)
            if (unwanted()) return
            mark("speech ready")
            show(talk, State.SPEAKING, text)
            play(mp3, unwanted)
            show(talk, State.THINKING, text)
        } catch (e: Exception) {
            if (unwanted()) return
            Log.w("AuraPilot", "speech failed: ${e.message}")
            show(talk, State.THINKING, context.getString(R.string.not_spoken, text, e.message))
        }
    }

    /** Two short soft notes, too short to be taken for speech: rising when it listens, falling once the words were sent. */
    private fun chime(notes: Pair<Int, Int> = LISTENING) = runCatching {
        val size = SAMPLE_RATE * 13 / 100
        val samples = ShortArray(size) { i ->
            val t = i.toDouble() / SAMPLE_RATE
            (kotlin.math.sin(2 * Math.PI * (if (i < size / 2) notes.first else notes.second) * t) * kotlin.math.sin(Math.PI * i / size) * 5_000).toInt().toShort()
        }
        val track = android.media.AudioTrack.Builder().setAudioAttributes(ASSISTANT).setTransferMode(android.media.AudioTrack.MODE_STATIC)
            .setAudioFormat(AudioFormat.Builder().setSampleRate(SAMPLE_RATE).setEncoding(ENCODING).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
            .setBufferSizeInBytes(size * 2).build()
        try { track.write(samples, 0, size); track.play(); Thread.sleep(180) } finally { track.release() }
    }

    /** Marks something being operated, while nothing is being said or recorded. */
    fun tick() { if (state == State.THINKING && !interrupting) thread(name = "tick", isDaemon = true) { chime(TICK) } }

    /** Something came into view during a scan. Never while recording, which would hear it. */
    fun blip() { if (state != State.LISTENING) thread(name = "blip", isDaemon = true) { chime(TICK) } }
    /** The user spoke within the last [ms], also when the answer to it is already over. */
    fun askedWithin(ms: Long) = asked > 0 && android.os.SystemClock.uptimeMillis() - asked < ms
    /** The user has just asked something, so the agent may do things in the room for them. */
    val isAnswering get() = state == State.SENDING || state == State.THINKING || state == State.SPEAKING

    private fun play(mp3: ByteArray, unwanted: () -> Boolean) {
        val done = CompletableFuture<Boolean>()
        val player = MediaPlayer()
        try {
            player.setAudioAttributes(ASSISTANT)
            player.setDataSource(Memory(mp3))
            player.setOnCompletionListener { done.complete(true) }
            player.setOnErrorListener { _, _, _ -> done.complete(false) }
            player.prepare()
            val meter = runCatching { Visualizer(player.audioSessionId).apply { measurementMode = Visualizer.MEASUREMENT_MODE_PEAK_RMS; enabled = true } }.getOrNull()
            try {
                player.start()
                while (!unwanted() && !done.isDone) { if (!interrupting) level = loudness(meter); Thread.sleep(50) }
            } finally { meter?.release(); level = 0f }
            if (done.isDone && !done.get()) throw IOException(context.getString(R.string.no_playback))
        } finally { player.release() }
    }

    private fun loudness(meter: Visualizer?): Float {
        val measured = Visualizer.MeasurementPeakRms()
        if (meter == null || meter.getMeasurementPeakRms(measured) != Visualizer.SUCCESS) return -1f
        return ((measured.mRms + 4_000) / 3_000f).coerceIn(0f, 1f) // from -40 to -10 dB
    }

    private class Memory(private val data: ByteArray) : MediaDataSource() {
        override fun getSize() = data.size.toLong()
        override fun close() = Unit
        override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int {
            if (position >= data.size) return -1
            val count = minOf(size, data.size - position.toInt())
            data.copyInto(buffer, offset, position.toInt(), position.toInt() + count)
            return count
        }
    }

    /** A microphone that is not recording yet. */
    @SuppressLint("MissingPermission") // the screen asks for it first
    private fun recorder(): AudioRecord {
        val size = maxOf(AudioRecord.getMinBufferSize(SAMPLE_RATE, CHANNEL, ENCODING), SAMPLE_RATE * 2)
        val recorder = AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, SAMPLE_RATE, CHANNEL, ENCODING, size)
        if (recorder.state != AudioRecord.STATE_INITIALIZED) { recorder.release(); throw IOException(context.getString(R.string.no_microphone)) }
        return recorder
    }

    companion object {
        private val LISTENING = 880 to 1320
        private val SENT = 1320 to 880
        private val TICK = 1_760 to 2_640
        private const val MAX_INTERRUPTIONS = 20 // for each request
        private const val LEAD_PIECES = 20 // one second before the words
        private const val MAX_TURNS = 10 // so that a television cannot keep a conversation going
        private const val CHANNEL = AudioFormat.CHANNEL_IN_MONO
        private const val ENCODING = AudioFormat.ENCODING_PCM_16BIT
        private val ASSISTANT = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANT)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()
    }
}
