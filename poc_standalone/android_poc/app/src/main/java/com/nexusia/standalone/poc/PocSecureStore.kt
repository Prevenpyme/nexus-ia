package com.nexusia.standalone.poc

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

class PocSecureStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("nexus_poc_prefs", Context.MODE_PRIVATE)

    fun loadBridgeUrl(): String =
        prefs.getString(KEY_URL, "https://desktop-j9dm6jh.tailfe2bd9.ts.net") ?: ""

    fun saveBridgeUrl(url: String) {
        prefs.edit().putString(KEY_URL, url.trim().trimEnd('/')).apply()
    }

    fun hasToken(): Boolean = !prefs.getString(KEY_TOK_C, null).isNullOrBlank()

    fun saveToken(rawToken: String) {
        if (rawToken.isBlank()) return
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
        val enc = cipher.doFinal(rawToken.trim().toByteArray(Charsets.UTF_8))
        prefs.edit()
            .putString(KEY_TOK_C, Base64.encodeToString(enc, Base64.NO_WRAP))
            .putString(KEY_TOK_IV, Base64.encodeToString(cipher.iv, Base64.NO_WRAP))
            .apply()
    }

    fun readToken(): String {
        val c = prefs.getString(KEY_TOK_C, null) ?: return ""
        val iv = prefs.getString(KEY_TOK_IV, null) ?: return ""
        return runCatching {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), GCMParameterSpec(128, Base64.decode(iv, Base64.NO_WRAP)))
            String(cipher.doFinal(Base64.decode(c, Base64.NO_WRAP)), Charsets.UTF_8)
        }.getOrDefault("")
    }

    fun clearAll() {
        prefs.edit().clear().apply()
    }

    private fun getOrCreateKey(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        gen.init(
            KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
        )
        return gen.generateKey()
    }

    companion object {
        private const val ALIAS = "nexus_poc_keystore_v1"
        private const val KEY_URL = "bridge_url"
        private const val KEY_TOK_C = "bridge_tok_c"
        private const val KEY_TOK_IV = "bridge_tok_iv"
    }
}
