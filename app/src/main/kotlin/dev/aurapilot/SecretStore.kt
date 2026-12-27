package dev.aurapilot

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import dev.aurapilot.link.Credentials
import dev.aurapilot.link.Identity
import dev.aurapilot.link.PairingStore
import java.io.File
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import org.json.JSONObject

/** Tokens on disk, encrypted with a key that never leaves the Android Keystore. */
class SecretStore(context: Context) : PairingStore {
    private val dir = context.noBackupFilesDir
    private val dropped = File(context.filesDir, "sdk_token.txt")

    override fun credentials() = read("pairing")?.let { Credentials.from(JSONObject(it)) }
    override fun save(credentials: Credentials?) = write("pairing", credentials?.json()?.toString())

    /** scripts/set-token.sh leaves the token in a plain file; it is encrypted and removed on first use. */
    override fun sdkToken(): String? = synchronized(lock) {
        if (dropped.exists()) {
            val token = dropped.readText().trim()
            if (validToken(token)) write("sdk_token", token)
            dropped.delete()
        }
        read("sdk_token")
    }

    fun saveSdkToken(token: String) = write("sdk_token", token)

    fun identity(): Identity = synchronized(lock) {
        read("identity")?.let(::Identity) ?: Identity.random().also { write("identity", it.mac) }
    }

    private fun read(name: String): String? = synchronized(lock) {
        val file = AtomicFile(File(dir, name))
        if (!file.baseFile.exists()) return null
        val data = file.readFully()
        // A file this key cannot open (the key was lost) counts as absent, so the user can set it up again.
        runCatching { String(cipher(Cipher.DECRYPT_MODE, data.copyOf(12)).doFinal(data, 12, data.size - 12)) }.getOrNull()
    }

    private fun write(name: String, value: String?): Unit = synchronized(lock) {
        val file = AtomicFile(File(dir, name))
        if (value == null) return file.delete()
        val cipher = cipher(Cipher.ENCRYPT_MODE, null)
        val data = cipher.iv + cipher.doFinal(value.toByteArray())
        val out = file.startWrite()
        try { out.write(data); file.finishWrite(out) } catch (e: Exception) { file.failWrite(out); throw e }
    }

    private fun cipher(mode: Int, iv: ByteArray?) = Cipher.getInstance("AES/GCM/NoPadding").apply {
        if (iv == null) init(mode, key()) else init(mode, key(), GCMParameterSpec(128, iv))
    }

    private fun key(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
            init(KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .build())
        }.generateKey()
    }

    companion object {
        private const val ALIAS = "aura-pilot"
        private val lock = Any()
        fun validToken(token: String) = token.matches(Regex("mgst_[A-Za-z0-9_-]{42}[AEIMQUYcgkosw048]"))
    }
}
