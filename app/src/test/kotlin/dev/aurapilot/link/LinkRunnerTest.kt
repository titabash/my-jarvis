package dev.aurapilot.link

import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LinkRunnerTest {
    private val calls = CopyOnWriteArrayList<String>()
    private var answer: (String) -> Pair<Int, String> = { 500 to "" }
    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        createContext("/") { x ->
            val path = x.requestURI.path
            calls += path + " " + x.requestHeaders.getFirst("Authorization")
            val (status, body) = answer(path)
            x.sendResponseHeaders(status, body.length.toLong().let { if (it == 0L) -1 else it })
            x.responseBody.use { it.write(body.toByteArray()) }
        }
        start()
    }
    private val api = MuseApi("http://127.0.0.1:${server.address.port}".toHttpUrl())

    private class Store(@Volatile var saved: Credentials?) : PairingStore {
        val history = CopyOnWriteArrayList<Credentials?>()
        override fun credentials() = saved
        override fun save(credentials: Credentials?) { saved = credentials; history += credentials }
        override fun sdkToken(): String? = null
    }
    private val old = Credentials("gadget-abcdef", "a1", "hatch_refresh:r1", savedAtMs = 0)

    private fun runUntil(store: Store, wanted: LinkState) {
        val reached = CountDownLatch(1)
        val runner = LinkRunner(store, api, { JSONObject() }, { _, _ -> JSONObject() }, { if (it == wanted) reached.countDown() }, 10)
        runner.start()
        assertTrue("never $wanted", reached.await(10, TimeUnit.SECONDS))
        runner.stop()
    }

    @After fun close() = server.stop(0)

    @Test fun anOldTokenIsReplacedOnceAndSavedBeforeUse() {
        answer = { if (it.endsWith("refresh")) 200 to """{"access_token":"a2","refresh_token":"r2"}""" else 200 to """{"vm_list":[]}""" }
        val store = Store(old)
        runUntil(store, LinkState.WAITING)
        assertEquals("/device_token/refresh Bearer hatch_refresh:r1", calls[0])
        assertEquals("/fetch_vms Bearer a2", calls[1])
        assertTrue(store.history[0]!!.refreshPending)
        assertEquals("r2" to false, store.saved!!.refreshToken to store.saved!!.refreshPending)
    }

    @Test fun aRevokedPairingIsForgotten() {
        answer = { 401 to "" }
        val store = Store(old)
        runUntil(store, LinkState.NOT_PAIRED)
        assertNull(store.saved)
    }

    @Test fun anUnansweredRefreshKeepsThePairingMarked() {
        answer = { 504 to "" }
        val store = Store(old)
        runUntil(store, LinkState.WAITING)
        assertEquals("hatch_refresh:r1" to true, store.saved!!.refreshToken to store.saved!!.refreshPending)
    }

    @Test fun aPairingMadeDuringARefreshSurvives() {
        val fresh = Credentials("gadget-abcdef", "new", "newer", System.currentTimeMillis())
        val store = Store(old)
        answer = { if (it.endsWith("refresh")) { store.saved = fresh; 200 to """{"access_token":"a2","refresh_token":"r2"}""" } else 200 to "{}" }
        runUntil(store, LinkState.WAITING)
        assertEquals(fresh, store.saved)
    }

    @Test fun theMachineChosenIsPreferredThenDefaultThenFirst() {
        val vms = listOf(Vm("a", "", false), Vm("b", "", true), Vm("c", "", false))
        assertEquals("c", MuseApi.choose(vms, "c")?.id)
        assertEquals("b", MuseApi.choose(vms, "gone")?.id)
        assertEquals("a", MuseApi.choose(vms.take(1), "")?.id)
        assertNull(MuseApi.choose(emptyList(), ""))
    }
}
