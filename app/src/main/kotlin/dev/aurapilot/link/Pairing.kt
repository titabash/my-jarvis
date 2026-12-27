package dev.aurapilot.link

import java.math.BigInteger
import java.security.AlgorithmParameters
import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.SecureRandom
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec
import java.security.spec.ECParameterSpec
import java.security.spec.ECPoint
import java.security.spec.ECPublicKeySpec
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyAgreement
import org.json.JSONObject

internal fun b64(data: ByteArray): String = Base64.getUrlEncoder().withoutPadding().encodeToString(data)
internal fun unb64(text: String): ByteArray = Base64.getUrlDecoder().decode(text)

/** How this device names itself. The MAC is random, never the real hardware address. */
data class Identity(val mac: String) {
    private val suffix = mac.replace(":", "").takeLast(6)
    val nodeId = "gadget-$suffix"
    val deviceId = "hatch-link:$mac"
    val bleName = "MuseGadget-${suffix.uppercase()}"

    companion object {
        fun random(): Identity {
            val bytes = ByteArray(6).also(SecureRandom()::nextBytes)
            bytes[0] = (bytes[0].toInt() and 0xfc or 0x02).toByte() // unicast, locally administered
            return Identity(bytes.joinToString(":") { "%02x".format(it) })
        }
    }
}

internal object P256 {
    private val parameters: ECParameterSpec = AlgorithmParameters.getInstance("EC")
        .apply { init(ECGenParameterSpec("secp256r1")) }.getParameterSpec(ECParameterSpec::class.java)

    fun generate(): KeyPair = KeyPairGenerator.getInstance("EC")
        .apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()

    fun encode(key: ECPublicKey) = byteArrayOf(4) + fixed(key.w.affineX) + fixed(key.w.affineY)

    fun decode(point: ByteArray): ECPublicKey {
        require(point.size == 65 && point[0] == 4.toByte()) { "invalid P-256 point" }
        val x = BigInteger(1, point.copyOfRange(1, 33))
        val y = BigInteger(1, point.copyOfRange(33, 65))
        val p = (parameters.curve.field as java.security.spec.ECFieldFp).p
        val curve = parameters.curve
        require(x < p && y < p && (y * y - (x * x * x + curve.a * x + curve.b)).mod(p).signum() == 0) { "point is off the curve" }
        return KeyFactory.getInstance("EC").generatePublic(ECPublicKeySpec(ECPoint(x, y), parameters)) as ECPublicKey
    }

    fun agree(own: KeyPair, peer: ECPublicKey): ByteArray =
        KeyAgreement.getInstance("ECDH").run { init(own.private); doPhase(peer, true); generateSecret() }

    private fun fixed(value: BigInteger): ByteArray {
        val raw = value.toByteArray()
        return if (raw.size >= 32) raw.copyOfRange(raw.size - 32, raw.size) else ByteArray(32 - raw.size) + raw
    }
}

internal class SessionKeys(val fromPhone: ByteArray, val toPhone: ByteArray, val id: String)

internal fun sessionKeys(ecdh: ByteArray, phoneNonce: ByteArray, ownNonce: ByteArray, transcript: ByteArray): SessionKeys {
    val secret = hkdfExpand32(hmac(sha256(phoneNonce, ownNonce, transcript), ecdh), RECORD_LABEL.toByteArray())
    return SessionKeys(
        hkdfExpand32(secret, "mobile->device".toByteArray()),
        hkdfExpand32(secret, "device->mobile".toByteArray()),
        b64(sha256("hatch-link session id v1".toByteArray(), transcript, ecdh).copyOf(16)),
    )
}

/** Seals or opens one pairing record; [direction] is 0 from the phone and 1 to it. */
internal fun record(mode: Int, key: ByteArray, sessionId: String, direction: Int, counter: Long, data: ByteArray) =
    aesGcm(mode, key, byteArrayOf(direction.toByte(), 0, 0, 0) + bigEndian(counter),
        "$RECORD_LABEL|$sessionId|${if (direction == 0) "m2d" else "d2m"}|$counter".toByteArray(), data)

private const val RECORD_LABEL = "hatch-link ble setup v1"

class PairingException(val status: String) : Exception(status)

/**
 * Device side of community pairing v5 under "confirm_app". It keeps the credentials from passive listeners but, as
 * Meta's documents say, does not prove who the other side is, so the pairing window is opened by hand and is short.
 */
internal class PairingSession(
    private val identity: Identity,
    private val version: String,
    private val sdkToken: String?,
    private val newKey: () -> KeyPair = P256::generate,
    private val clock: () -> Long = { System.nanoTime() / 1_000_000 },
) {
    private var keys: SessionKeys? = null
    private var received = 0L
    private var sent = 0L
    private var deadline = 0L
    var confirmed = false
        private set

    fun info(online: Boolean): JSONObject = common(JSONObject().put("type", "device_info"))
        .put("version", version).put("pairing_protocol", 5).put("build_sha", "").put("network_ready", online)

    fun reset() { keys = null; received = 0; sent = 0; confirmed = false }

    fun hello(message: JSONObject): JSONObject {
        reset()
        try {
            require(message.optDouble("version") == 5.0 && message.optString("pairing_auth") == "none" &&
                message.optString("pairing_policy") == POLICY)
            val phonePublic = unb64(message.getString("mobile_pub"))
            val phoneNonce = unb64(message.getString("mobile_nonce"))
            require(phoneNonce.size == 16)
            val peer = P256.decode(phonePublic)
            val own = newKey()
            val ownPublic = P256.encode(own.public as ECPublicKey)
            val ownNonce = ByteArray(16).also(SecureRandom()::nextBytes)
            val transcript = sha256(transcript(identity, version, POLICY, 0,
                b64(phonePublic), b64(ownPublic), b64(phoneNonce), b64(ownNonce)).toByteArray())
            val session = sessionKeys(P256.agree(own, peer), phoneNonce, ownNonce, transcript)
            keys = session
            deadline = clock() + 60_000
            return common(JSONObject().put("type", "pairing_ready")).put("version", 5)
                .put("firmware_version", version).put("device_pub", b64(ownPublic)).put("device_nonce", b64(ownNonce))
                .put("transcript_hash", b64(transcript)).put("session_id", session.id)
        } catch (e: Exception) {
            reset()
            throw PairingException("error_pairing_invalid_hello")
        }
    }

    /** Opens the next record. A wrong session, order or tag, or a late one, ends the session. */
    fun open(envelope: JSONObject): JSONObject = try {
        val session = checkNotNull(live())
        check(envelope.getString("session_id") == session.id && envelope.getString("counter") == received.toString())
        val sealed = unb64(envelope.getString("ciphertext")) + unb64(envelope.getString("tag")).also { check(it.size == TAG_BYTES) }
        val message = JSONObject(String(record(Cipher.DECRYPT_MODE, session.fromPhone, session.id, 0, received, sealed)))
        received++
        if (!confirmed) {
            check(received == 1L && message.length() == 1 && message.getString("action") == "pairing_client_finished")
            confirmed = true
        }
        deadline = clock() + 120_000
        message
    } catch (e: Exception) {
        reset()
        throw PairingException("error_pairing_decrypt")
    }

    /** Null when there is no session to send in. */
    fun seal(message: JSONObject): JSONObject? {
        val session = live() ?: return null
        val sealed = record(Cipher.ENCRYPT_MODE, session.toPhone, session.id, 1, sent, message.toString().toByteArray())
        return JSONObject().put("type", "pairing_encrypted").put("session_id", session.id)
            .put("counter", sent++.toString())
            .put("ciphertext", b64(sealed.copyOf(sealed.size - TAG_BYTES)))
            .put("tag", b64(sealed.copyOfRange(sealed.size - TAG_BYTES, sealed.size)))
    }

    fun status(status: String): JSONObject? = seal(JSONObject().put("type", "status").put("status", status).apply {
        if (status == "pairing_confirmed" && sdkToken != null) put("sdk_token", sdkToken)
    })

    private fun live() = keys?.takeIf { clock() <= deadline }

    private fun common(json: JSONObject) = json.put("node_id", identity.nodeId).put("device_id", identity.deviceId)
        .put("mac", identity.mac).put("model", "hatch_link").put("pairing_auth", "none")
        .put("pairing_auth_epoch", 0).put("pairing_policy", POLICY)

    companion object {
        const val POLICY = "confirm_app"

        fun transcript(id: Identity, version: String, policy: String, confirmSeconds: Int, phonePublic: String,
                       ownPublic: String, phoneNonce: String, ownNonce: String, nodeId: String = id.nodeId) = listOf(
            "hatch-link-pairing-v5", "version=5", "initiator_role=mobile", "responder_role=link",
            "device_id=${id.deviceId}", "node_id=$nodeId", "mac=${id.mac}", "model=hatch_link",
            "firmware_version=$version", "selected_cipher_suite=p256-hkdf-sha256-aes-gcm-v1", "pairing_auth=none",
            "pairing_auth_epoch=0", "pairing_policy=$policy", "confirm_timeout_seconds=$confirmSeconds",
            "mobile_pub=$phonePublic", "device_pub=$ownPublic", "mobile_nonce=$phoneNonce", "device_nonce=$ownNonce",
        ).joinToString("\n")
    }
}
