package dev.aurapilot.link

import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.spec.X509EncodedKeySpec
import javax.crypto.Cipher
import javax.crypto.KeyAgreement
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

internal const val TAG_BYTES = 16

internal fun sha256(vararg parts: ByteArray): ByteArray =
    MessageDigest.getInstance("SHA-256").run { parts.forEach(::update); digest() }

internal fun hmac(key: ByteArray, vararg parts: ByteArray): ByteArray =
    Mac.getInstance("HmacSHA256").run { init(SecretKeySpec(key, "HmacSHA256")); parts.forEach(::update); doFinal() }

/** One block of HKDF-Expand, which is all these protocols ask for. */
internal fun hkdfExpand32(prk: ByteArray, info: ByteArray): ByteArray = hmac(prk, info, byteArrayOf(1))

internal fun aesGcm(mode: Int, key: ByteArray, nonce: ByteArray, aad: ByteArray, data: ByteArray): ByteArray =
    Cipher.getInstance("AES/GCM/NoPadding").run {
        init(mode, SecretKeySpec(key, "AES"), GCMParameterSpec(TAG_BYTES * 8, nonce))
        updateAAD(aad)
        doFinal(data)
    }

internal fun bigEndian(value: Long) = ByteArray(8) { (value ushr (56 - 8 * it)).toByte() }

internal object X25519 {
    private val X509_PREFIX = byteArrayOf(0x30, 0x2a, 0x30, 0x05, 0x06, 0x03, 0x2b, 0x65, 0x6e, 0x03, 0x21, 0x00)

    fun generate(): KeyPair = KeyPairGenerator.getInstance("XDH").generateKeyPair()

    fun publicBytes(pair: KeyPair): ByteArray {
        val encoded = pair.public.encoded
        check(encoded.size == X509_PREFIX.size + 32) { "unexpected X25519 key encoding" }
        return encoded.copyOfRange(X509_PREFIX.size, encoded.size)
    }

    fun agree(pair: KeyPair, peer: ByteArray): ByteArray {
        require(peer.size == 32) { "invalid X25519 key" }
        val key = KeyFactory.getInstance("XDH").generatePublic(X509EncodedKeySpec(X509_PREFIX + peer))
        val shared = KeyAgreement.getInstance("XDH").run { init(pair.private); doPhase(key, true); generateSecret() }
        check(shared.any { it != 0.toByte() }) { "rejected low-order X25519 key" }
        return shared
    }
}
