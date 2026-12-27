package dev.aurapilot.link

import java.security.KeyPair
import javax.crypto.Cipher

/** One direction of a Noise session. A failure ends it for good: a nonce must never be reused. */
internal class CipherState(private val key: ByteArray) {
    private var nonce = 0L
    private var dead = false

    fun encrypt(ad: ByteArray, data: ByteArray) = run(Cipher.ENCRYPT_MODE, ad, data)
    fun decrypt(ad: ByteArray, data: ByteArray) = run(Cipher.DECRYPT_MODE, ad, data)

    @Synchronized private fun run(mode: Int, ad: ByteArray, data: ByteArray): ByteArray {
        check(!dead) { "cipher is dead after a failure" }
        dead = true
        val out = aesGcm(mode, key, ByteArray(4) + bigEndian(nonce++), ad, data)
        dead = false
        return out
    }
}

/** Initiator of Noise_XX_25519_AESGCM_SHA256 with empty payloads: the bearer already authenticated the device. */
internal class NoiseInitiator {
    private var hash = "Noise_XX_25519_AESGCM_SHA256".toByteArray().copyOf(32)
    private var chain = hash
    private var cipher: CipherState? = null
    private val ephemeral = X25519.generate()
    private lateinit var remoteEphemeral: ByteArray

    init { mixHash(ByteArray(0)) }

    fun message1(): ByteArray {
        val public = X25519.publicBytes(ephemeral)
        mixHash(public)
        mixHash(ByteArray(0))
        return public
    }

    fun readMessage2(message: ByteArray) {
        require(message.size >= 32 + 32 + TAG_BYTES + TAG_BYTES) { "Noise message 2 is too short" }
        remoteEphemeral = message.copyOfRange(0, 32)
        mixHash(remoteEphemeral)
        mixKey(ephemeral, remoteEphemeral)
        val remoteStatic = open(message.copyOfRange(32, 80))
        mixKey(ephemeral, remoteStatic)
        open(message.copyOfRange(80, message.size))
    }

    /** Message 3 and the (send, receive) ciphers of the finished session. */
    fun message3(): Triple<ByteArray, CipherState, CipherState> {
        val static = X25519.generate()
        val sealedStatic = seal(X25519.publicBytes(static))
        mixKey(static, remoteEphemeral)
        val message = sealedStatic + seal(ByteArray(0))
        val prk = hmac(chain)
        val first = hmac(prk, byteArrayOf(1))
        return Triple(message, CipherState(first), CipherState(hmac(prk, first, byteArrayOf(2))))
    }

    private fun mixHash(data: ByteArray) { hash = sha256(hash, data) }

    private fun mixKey(own: KeyPair, peer: ByteArray) {
        val prk = hmac(chain, X25519.agree(own, peer))
        chain = hmac(prk, byteArrayOf(1))
        cipher = CipherState(hmac(prk, chain, byteArrayOf(2)))
    }

    private fun seal(plain: ByteArray) = cipher!!.encrypt(hash, plain).also(::mixHash)
    private fun open(sealed: ByteArray) = cipher!!.decrypt(hash, sealed).also { mixHash(sealed) }
}
