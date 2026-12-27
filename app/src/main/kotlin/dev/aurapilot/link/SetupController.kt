package dev.aurapilot.link

import java.util.concurrent.Executors
import org.json.JSONException
import org.json.JSONObject

/** Setup commands from the Muse app, one phone at a time. Bluetooth itself is in PairingServer. */
internal class SetupController(
    private val session: PairingSession,
    private val nodeId: String,
    private val online: () -> Boolean,
    /** Checks and saves the credentials; returns an error status, or null once they are saved. */
    private val provision: (Credentials) -> String?,
    private val send: (ByteArray) -> Unit,
    private val disconnect: () -> Unit,
    private val done: () -> Unit,
) {
    private val worker = Executors.newSingleThreadExecutor()
    private val assembler = BleFraming.Assembler()
    private var secured = false

    fun onWrite(packet: ByteArray) = submit { assembler.feed(packet)?.let(::handle) }
    fun onDisconnect() = submit { session.reset(); secured = false }
    fun close() { worker.shutdownNow() }

    private fun submit(task: () -> Unit) {
        if (!worker.isShutdown) worker.execute { runCatching(task) }
    }

    private fun handle(raw: ByteArray) {
        val message = try { JSONObject(String(raw)) } catch (e: JSONException) { return }
        when (message.optString("action")) {
            "get_device_info" -> send(session.info(online()))
            "pairing_client_hello" -> try {
                val ready = session.hello(message)
                secured = true
                send(ready)
            } catch (e: PairingException) { sendPlain(e.status) }
            "pairing_encrypted" -> try {
                command(session.open(message))
            } catch (e: PairingException) { sendPlain(e.status); disconnect() }
            else -> if (!secured) sendPlain("error_encryption_required")
        }
    }

    private fun command(message: JSONObject) {
        when (message.optString("action")) {
            "pairing_client_finished" -> status("pairing_confirmed")
            "get_device_info" -> send(session.info(online()))
            "wifi_scan" -> session.seal(JSONObject().put("type", "wifi_scan_result").put("networks", networks()))?.let(::send)
            "provision_v2" -> provision(message)
            else -> status("error_unknown_action")
        }
    }

    /** The glasses are online already, so the app is offered that connection and its Wi-Fi password is ignored. */
    private fun networks() = org.json.JSONArray().apply {
        if (online()) put(JSONObject().put("ssid", "Current connection").put("rssi", -40).put("secure", false))
    }

    private fun provision(message: JSONObject) {
        fun text(key: String) = message.opt(key) as? String ?: ""
        if (text("access_token").isEmpty() || text("refresh_token").isEmpty() || text("token_type") != "device") {
            return status("error_missing_credentials")
        }
        if (!MuseApi.hostAllowed(text("api_url")) || !MuseApi.hostAllowed(text("api_url_v2")) ||
            !MuseApi.noiseAllowed(text("noise_host"))) return status("error_invalid_host")
        status("wifi_connecting")
        if (!online()) return status("wifi_failed")
        status("wifi_connected")
        val error = provision(Credentials(nodeId, text("access_token"), text("refresh_token"),
            System.currentTimeMillis(), text("preferred_vm_id").take(64)))
        status(error ?: "auth_ok")
        if (error == null) done() else disconnect()
    }

    private fun status(status: String) { session.status(status)?.let(::send) }
    private fun send(json: JSONObject) = send(json.toString().toByteArray())
    /** Once a session is encrypted, nothing goes out in the clear. */
    private fun sendPlain(status: String) { if (!secured) send(status.toByteArray()) }
}
