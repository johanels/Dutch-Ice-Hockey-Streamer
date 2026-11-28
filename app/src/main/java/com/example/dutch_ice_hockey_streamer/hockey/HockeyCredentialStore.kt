package com.example.dutch_ice_hockey_streamer.hockey

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Encrypted credentials are stored outside Android backup and never included in settings exports. */
class HockeyCredentialStore(context: Context) {
    private val file = AtomicFile(File(context.noBackupFilesDir, "hockey_credentials"))
    private val lock = Any()

    suspend fun save(credentials: HockeyCredentials) = withContext(Dispatchers.IO) {
        synchronized(lock) {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, key(create = true))
            val plain = JSONObject().put("apiKey", credentials.apiKey)
                .put("referer", credentials.referer).toString().toByteArray(Charsets.UTF_8)
            val ciphertext = cipher.doFinal(plain)
            val output = file.startWrite()
            try {
                output.write(cipher.iv.size)
                output.write(cipher.iv)
                output.write(ciphertext)
                file.finishWrite(output)
            } catch (e: Exception) {
                file.failWrite(output)
                throw e
            } finally {
                plain.fill(0)
            }
        }
    }

    suspend fun load(): HockeyCredentials? = withContext(Dispatchers.IO) {
        synchronized(lock) {
            if (!file.baseFile.exists()) return@synchronized null
            val bytes = file.readFully()
            require(bytes.isNotEmpty()) { "Invalid encrypted hockey credentials" }
            val ivLength = bytes[0].toInt() and 0xff
            require(ivLength == 12 && bytes.size > 1 + ivLength + 16) {
                "Invalid encrypted hockey credentials"
            }
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key(create = false),
                GCMParameterSpec(128, bytes.copyOfRange(1, 1 + ivLength)))
            val plain = cipher.doFinal(bytes, 1 + ivLength, bytes.size - 1 - ivLength)
            try {
                val json = JSONObject(plain.toString(Charsets.UTF_8))
                HockeyCredentials(json.getString("apiKey"), json.getString("referer"))
            } finally {
                plain.fill(0)
            }
        }
    }

    private fun key(create: Boolean): SecretKey {
        val keyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        val existing = keyStore.getKey(ALIAS, null)
        if (existing != null) return existing as SecretKey
        check(create) { "Hockey credential encryption key is unavailable" }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
            init(KeyGenParameterSpec.Builder(ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .build())
            generateKey()
        }
    }

    private companion object {
        const val ALIAS = "hockey_data_credentials_v1"
    }
}
