package dev.aurapilot.link

import java.math.BigInteger
import java.security.KeyFactory
import java.security.KeyPair
import java.security.interfaces.ECPublicKey
import java.security.spec.ECPrivateKeySpec
import javax.crypto.Cipher
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class ProtocolTest {
    private fun hex(s: String) = ByteArray(s.length / 2) { s.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
    private val vector = JSONObject(javaClass.getResource("/link_pairing_v5.json")!!.readText())
        .getJSONArray("vectors").getJSONObject(0)
    private fun v(key: String): String = vector.getString(key)

    @Test fun pairingKeysMatchMetasPublishedVector() {
        val phone = P256.decode(unb64(v("mobile_pub")))
        val own = KeyPair(P256.decode(unb64(v("device_pub"))), KeyFactory.getInstance("EC")
            .generatePrivate(ECPrivateKeySpec(BigInteger(v("device_private_scalar_hex"), 16), phone.params)))
        assertEquals(v("device_pub"), b64(P256.encode(own.public as ECPublicKey)))
        val ecdh = P256.agree(own, phone)
        assertArrayEquals(hex(v("ecdh_secret_hex")), ecdh)
        val transcript = PairingSession.transcript(Identity(v("mac")), v("firmware_version"), "confirm_press", 60,
            v("mobile_pub"), v("device_pub"), v("mobile_nonce"), v("device_nonce"), v("node_id"))
        assertEquals(v("transcript"), transcript)
        val hash = sha256(transcript.toByteArray())
        assertEquals(v("transcript_hash"), b64(hash))
        val keys = sessionKeys(ecdh, unb64(v("mobile_nonce")), unb64(v("device_nonce")), hash)
        assertArrayEquals(hex(v("mobile_tx_key_hex")), keys.fromPhone)
        assertArrayEquals(hex(v("mobile_rx_key_hex")), keys.toPhone)
        assertEquals(v("session_id"), keys.id)
        val sealed = unb64(v("client_finished_ciphertext")) + unb64(v("client_finished_tag"))
        assertEquals(v("client_finished_plaintext"), String(record(Cipher.DECRYPT_MODE, keys.fromPhone, keys.id, 0, 0, sealed)))
    }

    /** The phone's half, for exercising a whole session. */
    private class Phone(val session: PairingSession) {
        private val pair = P256.generate()
        private val nonce = ByteArray(16) { it.toByte() }
        lateinit var keys: SessionKeys
        private var counter = 0L
        fun hello() {
            val ready = session.hello(JSONObject().put("version", 5).put("pairing_auth", "none")
                .put("pairing_policy", "confirm_app").put("mobile_pub", b64(P256.encode(pair.public as ECPublicKey)))
                .put("mobile_nonce", b64(nonce)))
            keys = sessionKeys(P256.agree(pair, P256.decode(unb64(ready.getString("device_pub")))), nonce,
                unb64(ready.getString("device_nonce")), unb64(ready.getString("transcript_hash")))
            assertEquals(ready.getString("session_id"), keys.id)
        }
        fun seal(message: String): JSONObject {
            val sealed = record(Cipher.ENCRYPT_MODE, keys.fromPhone, keys.id, 0, counter, message.toByteArray())
            return JSONObject().put("session_id", keys.id).put("counter", counter++.toString())
                .put("ciphertext", b64(sealed.copyOf(sealed.size - 16)))
                .put("tag", b64(sealed.copyOfRange(sealed.size - 16, sealed.size)))
        }
        fun open(e: JSONObject) = JSONObject(String(record(Cipher.DECRYPT_MODE, keys.toPhone, keys.id, 1,
            e.getString("counter").toLong(), unb64(e.getString("ciphertext")) + unb64(e.getString("tag")))))
    }

    private var now = 0L
    private fun session() = PairingSession(Identity("02:00:00:ab:cd:ef"), "0.2.0", "token", clock = { now })
    private val finished = """{"action":"pairing_client_finished"}"""

    @Test fun phoneAndDeviceTalkOnlyAfterConfirmation() {
        val phone = Phone(session()).apply { hello() }
        phone.session.open(phone.seal(finished))
        assertTrue(phone.session.confirmed)
        assertEquals("token", phone.open(phone.session.status("pairing_confirmed")!!).getString("sdk_token"))
        assertTrue(!phone.open(phone.session.status("auth_ok")!!).has("sdk_token"))
        assertEquals("wifi_scan", phone.session.open(phone.seal("""{"action":"wifi_scan"}""")).getString("action"))
    }

    @Test fun commandsBeforeConfirmationReplaysAndLateRecordsEndTheSession() {
        val early = Phone(session()).apply { hello() }
        assertThrows(PairingException::class.java) { early.session.open(early.seal("""{"action":"provision_v2"}""")) }
        assertNull(early.session.status("x"))

        val replay = Phone(session()).apply { hello() }
        val record = replay.seal(finished)
        replay.session.open(record)
        assertThrows(PairingException::class.java) { replay.session.open(record) }

        val late = Phone(session()).apply { hello() }
        now += 61_000
        assertThrows(PairingException::class.java) { late.session.open(late.seal(finished)) }
    }

    @Test fun pointsOffTheCurveAreRefused() {
        val point = P256.encode(P256.generate().public as ECPublicKey).also { it[64] = (it[64] + 1).toByte() }
        assertThrows(IllegalArgumentException::class.java) { P256.decode(point) }
    }

    @Test fun bluetoothPartsAreRejoinedAndDisorderIsDropped() {
        val data = ByteArray(1000) { it.toByte() }
        val parts = BleFraming.split(data, 100)
        assertTrue(parts.all { it.size <= 97 })
        val assembler = BleFraming.Assembler()
        assertNull(assembler.feed(parts[0]))
        assertNull(assembler.feed(parts[2]))
        val results = parts.map(assembler::feed)
        assertArrayEquals(data, results.last())
        assertTrue(results.dropLast(1).all { it == null })
        assertArrayEquals("{}".toByteArray(), assembler.feed("{}".toByteArray()))
    }

    @Test fun protobufRoundTripsIncludingNegativeIds() {
        val r = ProtoReader(ProtoWriter().varint(1, -5).varint(3, 300).bytes(4, byteArrayOf(1, 2)).build())
        assertEquals(-5L, r.number(1)); assertEquals(300L, r.number(3)); assertArrayEquals(byteArrayOf(1, 2), r.bytes(4))
        assertThrows(IllegalArgumentException::class.java) { ProtoReader(byteArrayOf(0x22, 0x7f, 1)) }
    }
}
