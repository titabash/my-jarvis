package dev.aurapilot.link

import org.json.JSONArray
import org.json.JSONObject

/**
 * The Muse's answer to one message of ours, read from its chat events. Follows the rules of Meta's muse_turn.py for a
 * shared chat: a message that names another request as its parent is not ours.
 */
internal class Turn(messageId: String, private val session: String?, private var changedMs: Long) {
    class Reply(val id: String) { var text = ""; var done = false }
    private val asked = hashSetOf(bare(messageId))
    /** Messages sent while the Muse worked that it has not answered yet. */
    private val open = HashSet<String>()
    private val byId = LinkedHashMap<String, Reply>()
    private val foreign = HashSet<String>()
    private var busy = false
    private var finished = false
    val replies: Collection<Reply> get() = byId.values

    fun feed(event: JSONObject, nowMs: Long) {
        val payload = event.optJSONObject("payload") ?: return
        if (event.optString("type") != "event") return
        val chat = payload.text("session_id") ?: event.text("session_id")
        if (chat != null && session != null && chat != session) return
        val name = event.optString("event")
        val parent = payload.text("reply_to_message_id") ?: payload.text("parent_message_id")
        when (name) {
            "agent.status", "task.status" -> if (parent == null || ours(parent)) {
                status(name, payload); changedMs = nowMs
                if (finished && parent != null) open -= bare(parent)
            }
            "delta.message_start", "delta.text_append", "delta.message_done", "message.assistant" -> {
                val id = payload.text("message_id") ?: event.text("message_id") ?: payload.text("id") ?: return
                if (message(name, id, parent, payload)) changedMs = nowMs
            }
        }
    }

    /** One more message of ours joins the turn; the Muse may answer it by itself or together with the earlier ones. */
    fun join(id: String, nowMs: Long) { asked += bare(id); open += bare(id); finished = false; changedMs = nowMs }

    private fun ours(parent: String) = bare(parent) in asked || bare(parent) in byId

    private fun status(name: String, payload: JSONObject) {
        val status = payload.text("status")
        val activity = payload.opt("activity_code") as? String
        if (name == "task.status" && status != null) finished = status in TERMINAL
        if (activity != null) busy = activity !in IDLE && activity !in TERMINAL
        else if (status != null) busy = status != "idle" && status !in TERMINAL
        if (name == "task.status" && finished) busy = false
    }

    private fun message(name: String, id: String, parent: String?, payload: JSONObject): Boolean {
        val key = bare(id)
        if (key.isEmpty() || payload.optString("role") == "user") return false
        val named = parent?.takeIf { bare(it) != key }
        if (named == null && parent != null && key !in byId) return false
        if (named != null && !ours(named)) { if (key !in byId) foreign += key; return false }
        if (key in foreign) return false
        val reply = byId.getOrPut(key) { Reply(id) }
        if (name == "delta.text_append" && !reply.done) reply.text += payload.text("text").orEmpty()
        if (name == "message.assistant" || name == "delta.message_done" && !reply.done) {
            val ready = name == "delta.message_done" || payload.opt("display_text_ready") != false
            finalText(payload, key)?.let { if (ready || it.isNotEmpty() && !reply.done) reply.text = it }
            if (ready) { reply.done = true; if (named != null) open -= bare(named) }
        }
        require(reply.text.length <= MAX_TEXT && byId.size <= MAX_REPLIES) { "the answer is too large" }
        return true
    }

    /** [commandMs] is when the Muse last operated the glasses: it is not done while it does. */
    fun complete(nowMs: Long, commandMs: Long): Boolean {
        if (busy || byId.values.any { !it.done }) return false
        val quiet = nowMs - maxOf(changedMs, commandMs)
        if (open.isNotEmpty() && quiet < OPEN_MS) return false
        return quiet >= if (finished) FINISHED_QUIET_MS else if (byId.values.any { it.text.isNotBlank() }) QUIET_MS else SILENT_MS
    }

    companion object {
        private val TERMINAL = setOf("completed", "failed", "errored", "cancelled", "canceled")
        private val IDLE = setOf("", "online", "idle")
        private const val MAX_TEXT = 64 * 1024
        private const val MAX_REPLIES = 32
        private const val FINISHED_QUIET_MS = 1_500L
        private const val QUIET_MS = 3_500L // Meta's client waits 8 s; here the user is waiting to go on
        private const val OPEN_MS = 30_000L // as in Meta's client
        private const val SILENT_MS = 60_000L

        private fun bare(id: String) = id.removePrefix("assistant-msg-")
        private fun JSONObject.text(key: String) = (opt(key) as? String)?.takeIf { it.isNotEmpty() }

        private fun finalText(payload: JSONObject, key: String): String? {
            (payload.opt("display_text") as? String)?.let { return it }
            when (val transcript = payload.opt("transcript")) {
                is String -> return transcript
                is JSONObject -> {
                    val rows = (transcript.opt("messages") as? JSONArray)?.objects().orEmpty()
                    val row = rows.lastOrNull { it.opt("role") == "assistant" && bare(it.optString("id")) == key }
                    (row?.opt("content") as? JSONArray)?.let { content ->
                        return content.objects().filter {
                            it.opt("type") == "text" && (it.opt("recipient") as? String)?.trim()?.lowercase() != "commentary"
                        }.mapNotNull { it.text("text") }.joinToString("\n")
                    }
                }
            }
            return payload.text("content")
        }

        private fun JSONArray.objects() = (0 until length()).mapNotNull(::optJSONObject)
    }
}
