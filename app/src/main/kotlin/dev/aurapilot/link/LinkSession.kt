package dev.aurapilot.link

import java.io.IOException
import java.util.UUID
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import okio.ByteString.Companion.toByteString
import org.json.JSONObject

enum class Outcome { CLOSED, AUTH_REJECTED, FORBIDDEN, UNREACHABLE, UNPAIRED }

/** Splits the control stream into JSON messages, each behind its length as a little-endian u32. */
internal class MessageDecoder {
    private var buffer = ByteArray(0)

    fun feed(data: ByteArray): List<JSONObject> {
        buffer += data
        val messages = mutableListOf<JSONObject>()
        var at = 0
        while (buffer.size - at >= 4) {
            val length = (0..3).fold(0L) { n, i -> n or ((buffer[at + i].toLong() and 0xff) shl (8 * i)) }
            require(length <= MAX_INBOUND) { "inbound message is too large" }
            if (buffer.size - at - 4 < length) break
            val text = String(buffer, at + 4, length.toInt())
            at += 4 + length.toInt()
            if (length > 0) runCatching { JSONObject(text) }.getOrNull()?.let(messages::add) // empty is a keepalive
        }
        buffer = buffer.copyOfRange(at, buffer.size)
        return messages
    }

    companion object {
        private const val MAX_INBOUND = 4 * 1024 * 1024

        fun encode(message: JSONObject): ByteArray {
            val text = message.toString().toByteArray()
            return ByteArray(4) { (text.size ushr (8 * it)).toByte() } + text
        }
    }
}

/**
 * One connection to the user's Muse: the upgrade, the Noise handshake, then the control stream on which the Muse
 * invokes [run]. Commands run one at a time, so two of them never fight over the screen, and none starts after [close].
 */
internal class LinkSession(
    private val client: OkHttpClient,
    private val request: Request,
    private val register: JSONObject,
    private val run: (String, JSONObject) -> JSONObject,
    private val onRegistered: () -> Unit,
) : WebSocketListener() {
    val outcome = CompletableFuture<Outcome>()
    /** Why it ended, for the log; never holds anything secret. */
    @Volatile var reason = ""
        private set
    private val noise = NoiseInitiator()
    private val decoder = MessageDecoder()
    private val registerId = UUID.randomUUID().toString()
    private val commands = ThreadPoolExecutor(1, 1, 0, TimeUnit.SECONDS, ArrayBlockingQueue(MAX_WAITING))
    @Volatile private var transport: NoiseTransport? = null
    private var stream = 0L
    private val streams = ConcurrentHashMap<Long, HttpStream>()
    /** When a command last started or ended, on the monotonic clock. */
    @Volatile var lastCommandMs = Long.MIN_VALUE / 2
        private set
    private lateinit var socket: WebSocket

    fun start() = apply { synchronized(this) { socket = client.newWebSocket(request, this) } }

    fun close() = finish(Outcome.CLOSED)

    private fun finish(result: Outcome, why: String = "") {
        if (!outcome.isDone) reason = why
        if (!outcome.complete(result)) return
        commands.shutdownNow()
        synchronized(this) { socket.cancel() }
        streams.values.forEach { it.fail("the connection ended") }
    }

    override fun onOpen(webSocket: WebSocket, response: Response) {
        webSocket.send(noise.message1().toByteString())
    }

    override fun onMessage(webSocket: WebSocket, text: String) = finish(Outcome.CLOSED)

    override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
        try {
            val session = transport
            if (session == null) finishHandshake(webSocket, bytes.toByteArray())
            else session.receive(bytes.toByteArray())?.let { if (it.stream == stream) handle(it) else streams[it.stream]?.on(it) }
        } catch (e: Exception) {
            finish(Outcome.CLOSED, "$e")
        }
    }

    private fun finishHandshake(webSocket: WebSocket, message2: ByteArray) {
        noise.readMessage2(message2)
        val (message3, send, receive) = noise.message3()
        webSocket.send(message3.toByteString())
        val session = NoiseTransport(send, receive)
        val (id, frames) = session.open("POST", "/api/gadget/control", NoiseTransport.SERVICE_GADGET)
        stream = id
        frames.forEach { webSocket.send(it.toByteString()) }
        transport = session
        send(JSONObject().put("type", "req").put("id", registerId).put("method", "link.register").put("params", register))
    }

    private fun handle(frame: Frame) {
        if (frame.status != null && frame.status !in 200..299) {
            return finish(if (frame.status == 403) Outcome.FORBIDDEN else Outcome.CLOSED, "control stream HTTP ${frame.status}")
        }
        decoder.feed(frame.data).forEach(::handle)
        if (frame.end) finish(Outcome.CLOSED, if (frame.reset) "control stream reset" else "control stream ended")
    }

    private fun handle(message: JSONObject) {
        when {
            message.optString("id") == registerId && !message.has("method") ->
                if (message.has("error") && !message.isNull("error") || !message.optBoolean("ok", true)) finish(Outcome.FORBIDDEN, "register refused: ${message.opt("error").toString().take(300)}")
                else onRegistered()
            message.optString("event") in setOf("link.unpaired", "node.unpaired") -> finish(Outcome.UNPAIRED)
            message.optString("method") == "link.invoke" -> invoke(message)
        }
    }

    private fun invoke(message: JSONObject) {
        val id = message.optString("id").ifEmpty { return }
        val answer = { result: JSONObject ->
            result.put("method", "link.result").put("id", id)
            if (MessageDecoder.encode(result).size > MAX_OUTBOUND) reply(id, "the result is too large") else send(result)
        }
        try {
            commands.execute {
                if (outcome.isDone) return@execute
                lastCommandMs = System.nanoTime() / 1_000_000
                val result = try {
                    run(message.optString("command"), message.optJSONObject("params") ?: JSONObject())
                } catch (e: Exception) {
                    JSONObject().put("ok", false).put("error", "command failed")
                }
                lastCommandMs = System.nanoTime() / 1_000_000
                if (!outcome.isDone) answer(result)
            }
        } catch (e: RejectedExecutionException) {
            reply(id, "busy: too many commands are waiting")
        }
    }

    private fun reply(id: String, error: String) =
        send(JSONObject().put("method", "link.result").put("id", id).put("ok", false).put("error", error))

    /** Starts a request to the Muse itself, beside the control stream. The caller must [release] what it returns. */
    fun request(method: String, path: String, body: ByteArray, headers: List<Pair<String, String>>, maxAnswer: Int): HttpStream {
        val answer = HttpStream(maxAnswer)
        val all = headers + listOf("x-request-id" to UUID.randomUUID().toString(), "x-app-id" to "musegadget")
        val id = synchronized(this) {
            val session = transport ?: throw IOException("not connected")
            val (id, frames) = session.open(method, path, NoiseTransport.SERVICE_DAEMON, all, end = body.isEmpty())
            streams[id] = answer
            frames.forEach { socket.send(it.toByteString()) }
            id
        }
        if (outcome.isDone) answer.fail("the connection ended")
        // In pieces, so that a long recording does not hold up the control stream.
        for (from in body.indices step PIECE) {
            if (answer.ended) break
            val to = minOf(from + PIECE, body.size)
            synchronized(this) {
                transport!!.body(id, NoiseTransport.SERVICE_DAEMON, body.copyOfRange(from, to), end = to == body.size)
                    .forEach { socket.send(it.toByteString()) }
            }
        }
        return answer
    }

    /** Forgets [answer], cancelling it when it is still under way. */
    fun release(answer: HttpStream) {
        val id = streams.entries.firstOrNull { it.value === answer }?.key ?: return
        streams.remove(id)
        if (answer.ended || outcome.isDone) return
        synchronized(this) {
            transport!!.reset(id, NoiseTransport.SERVICE_DAEMON).forEach { socket.send(it.toByteString()) }
        }
    }

    /** Encrypting and queueing are one step: the receiver counts nonces in arrival order. */
    @Synchronized private fun send(message: JSONObject) {
        val session = transport ?: return
        session.body(stream, NoiseTransport.SERVICE_GADGET, MessageDecoder.encode(message))
            .forEach { socket.send(it.toByteString()) }
    }

    override fun onClosing(webSocket: WebSocket, code: Int, reason: String) = finish(Outcome.CLOSED, "socket closed $code $reason")

    override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) = finish(when (response?.code) {
        401 -> Outcome.AUTH_REJECTED
        403 -> Outcome.FORBIDDEN
        502, 503, 504 -> Outcome.UNREACHABLE
        else -> Outcome.CLOSED
    }, "socket HTTP ${response?.code}: $t")

    companion object {
        private const val MAX_WAITING = 8
        private const val MAX_OUTBOUND = 256 * 1024
        private const val PIECE = 16 * 1024
    }
}
