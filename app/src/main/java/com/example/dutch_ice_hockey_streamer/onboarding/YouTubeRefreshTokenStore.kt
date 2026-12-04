package com.example.dutch_ice_hockey_streamer.onboarding

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

class YouTubeRefreshTokenStore(context: Context) {
    private val file = AtomicFile(File(context.noBackupFilesDir, "youtube_refresh_token"))
    private val lock = Any()

    suspend fun save(refreshToken: String) = withContext(Dispatchers.IO) {
        require(refreshToken.isNotBlank()) { "YouTube refresh token is blank" }
        synchronized(lock) {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, key(create = true))
            val plain = refreshToken.toByteArray(Charsets.UTF_8)
            val encrypted = cipher.doFinal(plain)
            val output = file.startWrite()
            try {
                output.write(cipher.iv.size)
                output.write(cipher.iv)
                output.write(encrypted)
                file.finishWrite(output)
            } catch (exception: Exception) {
                file.failWrite(output)
                throw exception
            } finally {
                plain.fill(0)
            }
        }
    }

    suspend fun load(): String? = withContext(Dispatchers.IO) {
        synchronized(lock) {
            if (!file.baseFile.exists()) return@synchronized null
            val bytes = file.readFully()
            require(bytes.isNotEmpty()) { "Invalid YouTube token data" }
            val ivLength = bytes[0].toInt() and 0xff
            require(ivLength == 12 && bytes.size > 1 + ivLength + 16) {
                "Invalid YouTube token data"
            }
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(
                Cipher.DECRYPT_MODE,
                key(create = false),
                GCMParameterSpec(128, bytes.copyOfRange(1, 1 + ivLength))
            )
            val plain = cipher.doFinal(bytes, 1 + ivLength, bytes.size - 1 - ivLength)
            try {
                plain.toString(Charsets.UTF_8)
            } finally {
                plain.fill(0)
            }
        }
    }

    suspend fun clear() = withContext(Dispatchers.IO) {
        synchronized(lock) {
            file.baseFile.delete()
        }
    }

    private fun key(create: Boolean): SecretKey {
        val keyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        val existing = keyStore.getKey(ALIAS, null)
        if (existing != null) return existing as SecretKey
        check(create) { "YouTube token encryption key is unavailable" }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
            init(
                KeyGenParameterSpec.Builder(
                    ALIAS,
                    KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
                )
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .build()
            )
            generateKey()
        }
    }

    private companion object {
        const val ALIAS = "youtube_oauth_refresh_token_v1"
    }
}
