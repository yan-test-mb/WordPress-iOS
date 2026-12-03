package org.wordpress.android.port

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.io.IOException
import java.security.GeneralSecurityException
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

internal class WordPressComSessionStore(context: Context) {
    private val preferences = context.getSharedPreferences("wordpress_com_session", Context.MODE_PRIVATE)

    fun hasToken(): Boolean = preferences.contains("token")

    fun readToken(): String? {
        val encoded = preferences.getString("token", null) ?: return null
        return try {
            val encrypted = Base64.decode(encoded, Base64.NO_WRAP)
            require(encrypted.size > IV_BYTES)
            val key = keyStore().getKey(KEY_ALIAS, null) as? SecretKey ?: throw GeneralSecurityException()
            val cipher = Cipher.getInstance(CIPHER)
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, encrypted.copyOf(IV_BYTES)))
            cipher.doFinal(encrypted, IV_BYTES, encrypted.size - IV_BYTES).toString(Charsets.UTF_8)
        } catch (_: GeneralSecurityException) {
            clearToken()
            null
        } catch (_: IllegalArgumentException) {
            clearToken()
            null
        }
    }

    fun saveToken(token: String) {
        val key = keyStore().getKey(KEY_ALIAS, null) as? SecretKey ?: KeyGenerator
            .getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
                init(KeyGenParameterSpec.Builder(KEY_ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .build())
                generateKey()
            }
        val cipher = Cipher.getInstance(CIPHER)
        cipher.init(Cipher.ENCRYPT_MODE, key)
        check(cipher.iv.size == IV_BYTES)
        val encrypted = cipher.iv + cipher.doFinal(token.toByteArray())
        val encoded = Base64.encodeToString(encrypted, Base64.NO_WRAP)
        if (!preferences.edit().putString("token", encoded).commit()) throw IOException("Couldn't save sign-in")
    }

    fun clearToken() {
        if (!preferences.edit().remove("token").commit()) throw IOException("Couldn't clear sign-in")
    }

    fun pendingState(now: Long = System.currentTimeMillis()): String? {
        val age = now - preferences.getLong("started", 0)
        return if (age in 0..15 * 60 * 1000L) preferences.getString("state", null) else null
    }

    fun startSignIn(state: String) {
        preferences.edit().putString("state", state).putLong("started", System.currentTimeMillis()).apply()
    }

    fun clearPending() {
        preferences.edit().remove("state").remove("started").apply()
    }

    private fun keyStore() = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }

    private companion object {
        const val CIPHER = "AES/GCM/NoPadding"
        const val KEY_ALIAS = "wordpress_com_oauth"
        const val IV_BYTES = 12
    }
}
