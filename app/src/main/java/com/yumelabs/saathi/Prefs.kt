package com.yumelabs.saathi

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** What the user sets: the Gemini API key, which model to talk to, and whether captions show. */
class Prefs(context: Context) {
    private val store = context.applicationContext.getSharedPreferences("saathi", Context.MODE_PRIVATE)

    /** Stored encrypted. Empty when none is saved or it can no longer be decrypted. */
    var apiKey: String
        get() = store.getString(KEY_API, null)?.let { Vault.open(it) }.orEmpty()
        set(value) {
            val trimmed = value.trim()
            val editor = store.edit()
            val sealed = if (trimmed.isEmpty()) null else Vault.seal(trimmed)
            if (sealed == null) editor.remove(KEY_API) else editor.putString(KEY_API, sealed)
            editor.apply()
        }

    var model: String
        get() = store.getString(KEY_MODEL, null)?.takeIf { it.isNotBlank() } ?: DEFAULT_MODEL
        set(value) {
            store.edit().putString(KEY_MODEL, value.trim()).apply()
        }

    /** Whether the strip of live text is drawn over other apps during a session. */
    var captions: Boolean
        get() = store.getBoolean(KEY_CAPTIONS, true)
        set(value) {
            store.edit().putBoolean(KEY_CAPTIONS, value).apply()
        }

    companion object {
        const val DEFAULT_MODEL = "gemini-4-live"
        private const val KEY_CAPTIONS = "captions"
        private const val KEY_API = "api_key"
        private const val KEY_MODEL = "model"
    }
}

/**
 * Encrypts small strings with an AES key that lives in the phone's hardware-backed keystore,
 * so the API key on disk is useless when copied off the phone.
 */
private object Vault {
    private const val ALIAS = "saathi_api_key"
    private const val IV_BYTES = 12

    private fun key(): SecretKey {
        val keyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (keyStore.getEntry(ALIAS, null) as? KeyStore.SecretKeyEntry)?.let { return it.secretKey }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        generator.init(
            KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .build()
        )
        return generator.generateKey()
    }

    fun seal(plain: String): String? = runCatching {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key())
        Base64.encodeToString(cipher.iv + cipher.doFinal(plain.toByteArray(Charsets.UTF_8)), Base64.NO_WRAP)
    }.getOrNull()

    fun open(sealed: String): String? = runCatching {
        val raw = Base64.decode(sealed, Base64.NO_WRAP)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, raw, 0, IV_BYTES))
        String(cipher.doFinal(raw, IV_BYTES, raw.size - IV_BYTES), Charsets.UTF_8)
    }.getOrNull()
}
