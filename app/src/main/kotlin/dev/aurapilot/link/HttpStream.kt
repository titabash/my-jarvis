package dev.aurapilot.link

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.concurrent.CompletableFuture
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/** One response inside a [LinkSession], filled by its reader and read by one other thread. */
internal class HttpStream(private val maxBuffered: Int) {
    private class Item(val data: ByteArray?, val error: IOException?)
    private val status = CompletableFuture<Int>()
    private val items = LinkedBlockingQueue<Item>()
    private val buffered = AtomicInteger()
    private var line = ByteArrayOutputStream()
    private var rest = ByteArray(0)
    @Volatile var ended = false
        private set

    fun on(frame: Frame) {
        if (ended) return
        if (frame.reset) return fail("the Muse ended the answer")
        frame.status?.let(status::complete)
        if (!status.isDone) return fail("an answer without a status")
        if (buffered.addAndGet(frame.data.size) > maxBuffered) return fail("the answer is too large")
        if (frame.data.isNotEmpty()) items += Item(frame.data, null)
        if (frame.end) { ended = true; items += Item(null, null) }
    }

    fun fail(reason: String) {
        if (ended) return
        ended = true
        val error = IOException(reason)
        status.completeExceptionally(error)
        items += Item(null, error)
    }

    fun status(): Int = try {
        status.get(ANSWER_S, TimeUnit.SECONDS)
    } catch (e: Exception) { throw IOException("no answer", e) }

    /** The next bytes; empty after [timeoutMs] without any, null at the end. */
    private fun read(timeoutMs: Long): ByteArray? {
        val item = items.poll(timeoutMs, TimeUnit.MILLISECONDS) ?: return ByteArray(0)
        if (item.data == null) items += item // stays at its end
        item.error?.let { throw it }
        item.data?.let { buffered.addAndGet(-it.size) }
        return item.data
    }

    fun readAll(cancelled: () -> Boolean = { false }): ByteArray {
        val all = ByteArrayOutputStream()
        var quietSince = System.nanoTime()
        while (!cancelled()) {
            val data = read(TICK_MS) ?: return all.toByteArray()
            if (data.isNotEmpty()) quietSince = System.nanoTime()
            else if (System.nanoTime() - quietSince > ANSWER_S * 1_000_000_000L) throw IOException("the answer stopped")
            all.write(data)
            if (all.size() > maxBuffered) throw IOException("the answer is too large")
        }
        throw IOException("cancelled")
    }

    /** The next line; null after about [timeoutMs] without a whole one. Throws when the stream is over. */
    fun readLine(timeoutMs: Long): String? {
        val until = System.nanoTime() + timeoutMs * 1_000_000
        while (true) {
            val newline = rest.indexOf('\n'.code.toByte())
            if (newline >= 0) {
                line.write(rest, 0, newline)
                rest = rest.copyOfRange(newline + 1, rest.size)
                return line.toByteArray().toString(Charsets.UTF_8).also { line = ByteArrayOutputStream() }
            }
            line.write(rest)
            rest = ByteArray(0)
            if (line.size() > maxBuffered) throw IOException("a line is too large")
            val left = (until - System.nanoTime()) / 1_000_000
            if (left <= 0) return null
            rest = read(left) ?: throw IOException("the event stream ended")
        }
    }

    companion object {
        private const val ANSWER_S = 60L
        private const val TICK_MS = 200L
    }
}
