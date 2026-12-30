package dev.aurapilot.link

import java.io.IOException
import java.net.URLEncoder
import java.util.Base64
import org.json.JSONObject

/** Spoken messages to the user's main chat with the Muse, and the Muse's spoken answers. */
internal class Chat(private val session: LinkSession, private val nodeId: String) {
    /**
     * Sends [wav] and returns when the Muse is done answering. [onReply] gets each finished reply once, in order; the
     * Muse can say something, operate the glasses, then say more. [more] gives recordings to add while it works, and
     * [onMore] tells whether one arrived; the turn does not end while [speaking].
     */
    fun ask(wav: ByteArray, cancelled: () -> Boolean, onSent: () -> Unit = {}, more: () -> ByteArray? = { null },
            onMore: (sent: Boolean) -> Unit = {}, speaking: () -> Boolean = { false }, onReply: (id: String, text: String) -> Unit) {
        // Listening starts first, so that no answer is missed. Events wait in the stream until the message has its id.
        val events = session.request("POST", "/chat/subscribe", "{}".toByteArray(),
            listOf("Content-Type" to JSON, "Accept" to "application/x-ndjson"), MAX_EVENTS)
        try {
            check(events.status())
            val turn = Turn(send(wav, cancelled), null, now())
            onSent()
            val told = HashSet<String>()
            var until = now() + LONGEST_MS
            while (!cancelled() && now() < until) {
                // Events wait in the stream meanwhile, so none can name the new message before it is known here.
                more()?.let { wav ->
                    val id = try { send(wav, cancelled) } catch (e: IOException) { null }
                    if (id != null) { turn.join(id, now()); until = now() + LONGEST_MS }
                    onMore(id != null)
                }
                events.readLine(TICK_MS)?.takeIf { it.isNotBlank() }
                    ?.let { runCatching { JSONObject(it) }.getOrNull() }?.let { turn.feed(it, now()) }
                turn.replies.filter { it.done && it.text.isNotBlank() && told.add(it.id) }.forEach { onReply(it.id, it.text) }
                if (!speaking() && turn.complete(now(), session.lastCommandMs)) {
                    if (told.isEmpty()) throw IOException("no reply")
                    return
                }
            }
            if (!cancelled()) throw IOException("the answer took too long")
        } finally { session.release(events) }
    }

    private fun send(wav: ByteArray, cancelled: () -> Boolean): String {
        require(wav.size <= MAX_VOICE) { "the recording is too long" }
        val voice = JSONObject().put("type", "file").put("mime_type", "audio/wav").put("filename", "voice_note.wav")
            .put("data_base64", Base64.getEncoder().encodeToString(wav))
        // "mcu-wearable" asks for short plain sentences; only a voice reply can be turned into speech.
        val body = JSONObject().put("message", "").put("device_id", nodeId).put("items", org.json.JSONArray().put(voice))
            .put("output_modality", "voice").put("device", "mcu-wearable")
        if (cancelled()) throw IOException("cancelled")
        val answer = session.request("POST", "/chat/stream", body.toString().toByteArray(), listOf("Content-Type" to JSON), MAX_ACK)
        try {
            check(answer.status())
            val json = JSONObject(answer.readAll().toString(Charsets.UTF_8))
            val result = json.optJSONObject("result") ?: json
            return result.optString("message_id").ifEmpty { result.optString("reply_to_message_id") }
                .ifEmpty { throw IOException("the Muse did not confirm the message") }
        } catch (e: org.json.JSONException) {
            throw IOException("the Muse did not confirm the message", e)
        } finally { session.release(answer) }
    }

    /** A reply as MP3. */
    fun speech(replyId: String, cancelled: () -> Boolean): ByteArray {
        val id = URLEncoder.encode(replyId, "UTF-8").replace("+", "%20")
        for (path in listOf("/api/voice/tts-stream", "/voice/tts-stream")) {
            val stream = session.request("GET", "$path?message_id=$id", ByteArray(0), listOf("Accept" to "audio/mpeg"), MAX_SPEECH)
            try {
                val status = stream.status()
                if (status == 404) continue
                check(status)
                return stream.readAll(cancelled)
            } finally { session.release(stream) }
        }
        throw IOException("HTTP 404")
    }

    private fun check(status: Int) { if (status !in 200..299) throw IOException("HTTP $status") }
    private fun now() = System.nanoTime() / 1_000_000

    companion object {
        private const val JSON = "application/json"
        private const val MAX_VOICE = 2 * 1024 * 1024
        private const val MAX_EVENTS = 1024 * 1024
        private const val MAX_ACK = 1024 * 1024
        private const val MAX_SPEECH = 8 * 1024 * 1024
        private const val LONGEST_MS = 300_000L
        private const val TICK_MS = 200L
    }
}
