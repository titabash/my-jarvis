package dev.aurapilot.link

import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import okhttp3.Request
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Needs the stand-in Muse of scripts/interop.sh; skipped without it. */
class LinkInteropTest {
    @Test fun talksToMetasOwnImplementation() {
        val port = System.getenv("FAKE_MUSE_PORT")
        assumeTrue("run scripts/interop.sh", !port.isNullOrBlank())
        val ran = Collections.synchronizedList(mutableListOf<String>())
        val registered = CountDownLatch(1)
        val voice = CountDownLatch(1)
        val request = Request.Builder().url("http://127.0.0.1:$port/v1/noise?vm_id=vm-1")
            .header("Authorization", "Bearer vm-token").build()
        val session = LinkSession(MuseApi().client, request, JSONObject().put("node_id", "gadget-abcdef"), { command, params ->
            ran += command
            when (command) {
                "echo" -> ok(JSONObject().put("text", params.getString("text").take(100)))
                "big" -> ok(JSONObject().put("data", "a".repeat(200_000)))
                "too_big" -> ok(JSONObject().put("data", "a".repeat(300_000)))
                "voice" -> { voice.countDown(); ok(JSONObject()) }
                "slow" -> { Thread.sleep(1_000); ok(JSONObject()) }
                else -> error("boom")
            }
        }, registered::countDown).start()
        assertTrue(voice.await(20, TimeUnit.SECONDS))
        val chat = Chat(session, "gadget-abcdef")
        val said = mutableListOf<String>()
        chat.ask(dev.aurapilot.wav(ByteArray(96_000)), { false }) { id, text -> said += text + "/" + String(chat.speech(id) { false }) }
        assertEquals(listOf("時計を開きます/mp3-data"), said)
        assertEquals(Outcome.UNPAIRED, session.outcome.get(30, TimeUnit.SECONDS))
        assertTrue(registered.await(1, TimeUnit.SECONDS))
        Thread.sleep(1_200)
        assertEquals(listOf("echo", "big", "too_big", "crash", "echo", "voice", "slow"), ran)
    }

    private fun ok(payload: JSONObject) = JSONObject().put("ok", true).put("payload", payload)
}
