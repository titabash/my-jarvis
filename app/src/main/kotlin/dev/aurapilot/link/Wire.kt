package dev.aurapilot.link

import java.io.ByteArrayOutputStream
import java.security.SecureRandom

/** The few protobuf features the Noise envelopes use. */
internal class ProtoWriter {
    private val out = ByteArrayOutputStream()
    fun varint(field: Int, value: Long) = apply { if (value != 0L) { raw(field.toLong() shl 3); raw(value) } }
    fun bytes(field: Int, value: ByteArray, always: Boolean = false) = apply {
        if (value.isNotEmpty() || always) { raw(field.toLong() shl 3 or 2); raw(value.size.toLong()); out.write(value) }
    }
    fun build(): ByteArray = out.toByteArray()
    private fun raw(value: Long) {
        var v = value
        while (v and 0x7fL.inv() != 0L) { out.write((v and 0x7f or 0x80).toInt()); v = v ushr 7 }
        out.write(v.toInt())
    }
}

/** Fields by number, the last one winning; repeated fields are not needed. */
internal class ProtoReader(private val data: ByteArray) {
    private val numbers = mutableMapOf<Int, Long>()
    private val chunks = mutableMapOf<Int, ByteArray>()
    private var at = 0

    init {
        while (at < data.size) {
            val key = varint()
            val field = (key ushr 3).toInt()
            when ((key and 7).toInt()) {
                0 -> numbers[field] = varint()
                1 -> skip(8)
                2 -> { val size = varint(); val from = at; skip(size); chunks[field] = data.copyOfRange(from, at) }
                5 -> skip(4)
                else -> throw IllegalArgumentException("invalid wire type")
            }
        }
    }

    fun number(field: Int) = numbers[field] ?: 0L
    fun bytes(field: Int) = chunks[field]

    private fun skip(size: Long) {
        require(size in 0..(data.size - at).toLong()) { "truncated field" }
        at += size.toInt()
    }
    private fun varint(): Long {
        var value = 0L
        for (shift in 0 until 70 step 7) {
            require(at < data.size) { "truncated varint" }
            val byte = data[at++].toLong()
            value = value or (byte and 0x7f shl shift)
            if (byte and 0x80 == 0L) return value
        }
        throw IllegalArgumentException("malformed varint")
    }
}

/** A frame from the Muse: the response head ([status] set), more of its body, or a reset. */
internal class Frame(val stream: Long, val status: Int?, val data: ByteArray, val end: Boolean, val reset: Boolean)

/** HTTP-like streams inside the Noise session. Callers must send what this returns in the order it was made. */
internal class NoiseTransport(private val send: CipherState, private val receive: CipherState) {
    private class Assembly(val parts: Array<ByteArray?>, val since: Long) { var bytes = 0 }
    private var nextStream = 1L
    private val pending = HashMap<Long, Assembly>()
    private val random = SecureRandom()

    /** Opens a request; without [end] its body stays open. */
    fun open(method: String, path: String, service: Int, headers: List<Pair<String, String>> = emptyList(),
             end: Boolean = false): Pair<Long, List<ByteArray>> {
        val stream = nextStream++
        val request = ProtoWriter().bytes(1, method.toByteArray()).bytes(2, path.toByteArray()).apply {
            headers.forEach { (k, v) -> bytes(3, ProtoWriter().bytes(1, k.toByteArray()).bytes(2, v.toByteArray()).build()) }
        }.varint(5, if (end) 1 else 0).build()
        return stream to seal(service, ProtoWriter().varint(1, stream).bytes(2, request, always = true).build())
    }

    fun body(stream: Long, service: Int, data: ByteArray, end: Boolean = false): List<ByteArray> =
        seal(service, ProtoWriter().varint(1, stream)
            .bytes(4, ProtoWriter().bytes(1, data).varint(2, if (end) 1 else 0).build(), always = true).build())

    fun reset(stream: Long, service: Int): List<ByteArray> =
        seal(service, ProtoWriter().varint(1, stream).bytes(5, ProtoWriter().varint(1, RESET_CANCELLED).build(), always = true).build())

    private fun seal(service: Int, frame: ByteArray): List<ByteArray> {
        val request = ProtoWriter().varint(1, service.toLong()).bytes(2, frame).build()
        val total = (request.size + MAX_CHUNK - 1) / MAX_CHUNK
        require(total in 1..MAX_CHUNKS) { "message is too large" }
        val id = random.nextLong()
        return (0 until total).map { i ->
            val part = request.copyOfRange(i * MAX_CHUNK, minOf(request.size, (i + 1) * MAX_CHUNK))
            send.encrypt(ByteArray(0),
                ProtoWriter().varint(1, id).varint(2, i.toLong()).varint(3, total.toLong()).bytes(4, part).build())
        }
    }

    /** Null while a chunked message is incomplete. */
    fun receive(message: ByteArray): Frame? {
        val whole = assemble(ProtoReader(receive.decrypt(ByteArray(0), message))) ?: return null
        val frame = ProtoReader(requireNotNull(ProtoReader(whole).bytes(1)) { "empty response" })
        val stream = frame.number(1)
        frame.bytes(3)?.let(::ProtoReader)?.let {
            return Frame(stream, it.number(1).toInt(), it.bytes(3) ?: ByteArray(0), it.number(4) != 0L, false)
        }
        frame.bytes(4)?.let(::ProtoReader)?.let {
            return Frame(stream, null, it.bytes(1) ?: ByteArray(0), it.number(2) != 0L, false)
        }
        return if (frame.bytes(5) != null) Frame(stream, null, ByteArray(0), true, true) else null
    }

    private fun assemble(chunk: ProtoReader): ByteArray? {
        val total = chunk.number(3).let { if (it == 0L) 1 else it }
        val index = chunk.number(2)
        val part = chunk.bytes(4) ?: ByteArray(0)
        require(total in 1..MAX_CHUNKS && index in 0 until total && part.size <= MAX_CHUNK) { "invalid chunk" }
        if (total == 1L) return part
        val now = System.nanoTime()
        pending.values.removeIf { now - it.since > ASSEMBLY_TTL_NS }
        val id = chunk.number(1)
        val assembly = pending.getOrPut(id) {
            require(pending.size < MAX_PENDING) { "too many incomplete messages" }
            Assembly(arrayOfNulls(total.toInt()), now)
        }
        require(assembly.parts.size == total.toInt() && assembly.parts[index.toInt()] == null) { "inconsistent chunk" }
        assembly.parts[index.toInt()] = part
        assembly.bytes += part.size
        require(assembly.bytes <= MAX_MESSAGE) { "message is too large" }
        if (assembly.parts.any { it == null }) return null
        pending.remove(id)
        return ByteArrayOutputStream(assembly.bytes).apply { assembly.parts.forEach { write(it!!) } }.toByteArray()
    }

    companion object {
        const val SERVICE_DAEMON = 0
        const val SERVICE_GADGET = 6
        private const val RESET_CANCELLED = 1L
        private const val MAX_CHUNK = 65_489
        private const val MAX_CHUNKS = 256
        private const val MAX_PENDING = 16
        private const val MAX_MESSAGE = 16 * 1024 * 1024
        private const val ASSEMBLY_TTL_NS = 60_000_000_000L
    }
}
