package com.nexusia.mobile.data.security

import android.content.Context
import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.net.URI
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

enum class BridgeTransportKind(val labelEs: String) {
    STANDALONE("Standalone (embebido)"),
    TAILSCALE("Tailscale clásico (respaldo)"),
    CLOUDFLARE("Cloudflare"),
}

data class BridgeTransportProfile(
    val kind: BridgeTransportKind,
    val serverUrl: String = "",
    val hasToken: Boolean = false,
    val cfAccessClientId: String = "",
    val hasCfAccessSecret: Boolean = false,
) {
    val isConfigured: Boolean
        get() = serverUrl.isNotBlank() && hasToken
}

data class StoredSessionState(
    val serverUrl: String = "",
    val hasToken: Boolean = false,
    val selectedProjectId: String? = null,
    val activeConversationId: String? = null,
    val lastEventSeq: Long = 0L,
    val pendingInstructionText: String = "",
    val pendingClientRequestId: String? = null,
    val activeTransport: BridgeTransportKind = BridgeTransportKind.TAILSCALE,
    val standaloneProfile: BridgeTransportProfile = BridgeTransportProfile(BridgeTransportKind.STANDALONE),
    val cloudflareProfile: BridgeTransportProfile = BridgeTransportProfile(BridgeTransportKind.CLOUDFLARE),
    val tailscaleProfile: BridgeTransportProfile = BridgeTransportProfile(BridgeTransportKind.TAILSCALE),
)

/** Contrato desacoplado de almacenamiento seguro para facilitar pruebas y futuras ampliaciones. */
interface CredentialStore {
    fun loadState(): StoredSessionState
    fun readToken(): String?
    fun saveServerAndToken(httpsUrl: String, rawToken: String?)
    fun saveSelection(projectId: String?, conversationId: String?)
    fun saveLastEventSeq(seq: Long)
    fun savePendingInstruction(text: String, clientRequestId: String?)
    fun clearPendingInstruction()
    fun clearAllCredentials()

    // Extensiones Fase 9 (con implementación por defecto para compatibilidad con tests previos)
    fun setActiveTransport(kind: BridgeTransportKind) = Unit
    fun saveTransportProfile(
        kind: BridgeTransportKind,
        httpsUrl: String,
        rawToken: String?,
        cfClientId: String? = null,
        cfClientSecret: String? = null,
    ) {
        saveServerAndToken(httpsUrl, rawToken)
    }

    fun readTokenFor(kind: BridgeTransportKind): String? = readToken()
    fun readCfAccessHeadersFor(kind: BridgeTransportKind): Pair<String, String>? = null
}

object ServerUrlValidator {
    /**
     * Valida y normaliza una URL HTTPS segura.
     * Rechaza estrictamente HTTP en claro, credenciales embebidas en URL y esquemas no válidos.
     */
    fun normalizeHttpsUrl(raw: String): Result<String> {
        val trimmed = raw.trim().trimEnd('/')
        if (trimmed.isEmpty()) {
            return Result.failure(IllegalArgumentException("Introduce la dirección HTTPS del servidor."))
        }
        val uri = try {
            URI(trimmed)
        } catch (_: Exception) {
            return Result.failure(IllegalArgumentException("Formato de dirección URL no válido."))
        }
        if (!uri.scheme.equals("https", ignoreCase = true)) {
            return Result.failure(
                IllegalArgumentException("Por seguridad solo se permite conexión cifrada HTTPS (https://...).")
            )
        }
        if (uri.host.isNullOrBlank()) {
            return Result.failure(IllegalArgumentException("La dirección HTTPS debe incluir un nombre de host válido."))
        }
        if (!uri.userInfo.isNullOrBlank()) {
            return Result.failure(IllegalArgumentException("No incluyas credenciales dentro de la URL."))
        }
        val portPart = if (uri.port != -1 && uri.port != 443) ":${uri.port}" else ""
        return Result.success("https://${uri.host}$portPart")
    }
}

/**
 * Almacenamiento de credenciales protegido por Android Keystore (AES-256-GCM).
 * Nunca escribe tokens en claro en disco ni en logs.
 */
class AndroidKeystoreCredentialStore(context: Context) : CredentialStore {
    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    override fun loadState(): StoredSessionState {
        val activeName = prefs.getString(KEY_ACTIVE_TRANSPORT, BridgeTransportKind.TAILSCALE.name)
        val activeKind = runCatching { BridgeTransportKind.valueOf(activeName ?: "") }
            .getOrDefault(BridgeTransportKind.TAILSCALE)

        val legacyUrl = prefs.getString(KEY_SERVER_URL, "") ?: ""
        val legacyHasToken = !prefs.getString(KEY_TOKEN_CIPHER, null).isNullOrBlank()

        val tsUrl = prefs.getString(KEY_TS_URL, null) ?: legacyUrl
        val tsHasToken = !prefs.getString(KEY_TS_TOKEN_CIPHER, null).isNullOrBlank() || legacyHasToken
        val tsProfile = BridgeTransportProfile(
            kind = BridgeTransportKind.TAILSCALE,
            serverUrl = tsUrl,
            hasToken = tsHasToken,
        )

        val cfUrl = prefs.getString(KEY_CF_URL, "") ?: ""
        val cfHasToken = !prefs.getString(KEY_CF_TOKEN_CIPHER, null).isNullOrBlank()
        val cfClientId = prefs.getString(KEY_CF_CLIENT_ID, "") ?: ""
        val cfHasSecret = !prefs.getString(KEY_CF_SECRET_CIPHER, null).isNullOrBlank()
        val cfProfile = BridgeTransportProfile(
            kind = BridgeTransportKind.CLOUDFLARE,
            serverUrl = cfUrl,
            hasToken = cfHasToken,
            cfAccessClientId = cfClientId,
            hasCfAccessSecret = cfHasSecret,
        )

        val stUrl = prefs.getString(KEY_ST_URL, null) ?: tsUrl
        val stHasToken = !prefs.getString(KEY_ST_TOKEN_CIPHER, null).isNullOrBlank()
        val stProfile = BridgeTransportProfile(
            kind = BridgeTransportKind.STANDALONE,
            serverUrl = stUrl,
            hasToken = stHasToken,
        )

        val activeProfile = when (activeKind) {
            BridgeTransportKind.STANDALONE -> stProfile
            BridgeTransportKind.CLOUDFLARE -> cfProfile
            BridgeTransportKind.TAILSCALE -> tsProfile
        }
        return StoredSessionState(
            serverUrl = activeProfile.serverUrl.ifBlank { legacyUrl },
            hasToken = activeProfile.hasToken || (activeKind == BridgeTransportKind.TAILSCALE && legacyHasToken),
            selectedProjectId = prefs.getString(KEY_PROJECT_ID, null),
            activeConversationId = prefs.getString(KEY_CONVERSATION_ID, null),
            lastEventSeq = prefs.getLong(KEY_LAST_SEQ, 0L),
            pendingInstructionText = prefs.getString(KEY_PENDING_TEXT, "") ?: "",
            pendingClientRequestId = prefs.getString(KEY_PENDING_REQ_ID, null),
            activeTransport = activeKind,
            standaloneProfile = stProfile,
            cloudflareProfile = cfProfile,
            tailscaleProfile = tsProfile,
        )
    }

    private fun encryptField(plain: String): Pair<String, String> {
        val secretKey = getOrCreateSecretKey()
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, secretKey)
        val iv = cipher.iv
        val encrypted = cipher.doFinal(plain.trim().toByteArray(Charsets.UTF_8))
        return Base64.encodeToString(encrypted, Base64.NO_WRAP) to Base64.encodeToString(iv, Base64.NO_WRAP)
    }

    private fun decryptField(cipherKey: String, ivKey: String): String? {
        val encodedCipher = prefs.getString(cipherKey, null) ?: return null
        val encodedIv = prefs.getString(ivKey, null) ?: return null
        return try {
            val secretKey = getOrCreateSecretKey()
            val cipher = Cipher.getInstance(TRANSFORMATION)
            val iv = Base64.decode(encodedIv, Base64.NO_WRAP)
            val cipherBytes = Base64.decode(encodedCipher, Base64.NO_WRAP)
            cipher.init(Cipher.DECRYPT_MODE, secretKey, GCMParameterSpec(GCM_TAG_BITS, iv))
            String(cipher.doFinal(cipherBytes), Charsets.UTF_8)
        } catch (_: Exception) {
            null
        }
    }

    override fun readToken(): String? {
        val state = loadState()
        return readTokenFor(state.activeTransport) ?: decryptField(KEY_TOKEN_CIPHER, KEY_TOKEN_IV)
    }

    override fun readTokenFor(kind: BridgeTransportKind): String? {
        return when (kind) {
            BridgeTransportKind.STANDALONE -> decryptField(KEY_ST_TOKEN_CIPHER, KEY_ST_TOKEN_IV)
            BridgeTransportKind.CLOUDFLARE -> decryptField(KEY_CF_TOKEN_CIPHER, KEY_CF_TOKEN_IV)
            BridgeTransportKind.TAILSCALE ->
                decryptField(KEY_TS_TOKEN_CIPHER, KEY_TS_TOKEN_IV) ?: decryptField(KEY_TOKEN_CIPHER, KEY_TOKEN_IV)
        }
    }

    override fun readCfAccessHeadersFor(kind: BridgeTransportKind): Pair<String, String>? {
        if (kind != BridgeTransportKind.CLOUDFLARE) return null
        val clientId = prefs.getString(KEY_CF_CLIENT_ID, "")?.trim().orEmpty()
        val secret = decryptField(KEY_CF_SECRET_CIPHER, KEY_CF_SECRET_IV)?.trim().orEmpty()
        if (clientId.isBlank() || secret.isBlank()) return null
        return clientId to secret
    }

    override fun setActiveTransport(kind: BridgeTransportKind) {
        prefs.edit().putString(KEY_ACTIVE_TRANSPORT, kind.name).apply()
    }

    override fun saveTransportProfile(
        kind: BridgeTransportKind,
        httpsUrl: String,
        rawToken: String?,
        cfClientId: String?,
        cfClientSecret: String?,
    ) {
        val editor = prefs.edit().putString(KEY_ACTIVE_TRANSPORT, kind.name)
        when (kind) {
            BridgeTransportKind.STANDALONE -> {
                editor.putString(KEY_ST_URL, httpsUrl)
                if (!rawToken.isNullOrBlank()) {
                    val (c, iv) = encryptField(rawToken)
                    editor.putString(KEY_ST_TOKEN_CIPHER, c).putString(KEY_ST_TOKEN_IV, iv)
                }
            }
            BridgeTransportKind.CLOUDFLARE -> {
                editor.putString(KEY_CF_URL, httpsUrl)
                if (!rawToken.isNullOrBlank()) {
                    val (c, iv) = encryptField(rawToken)
                    editor.putString(KEY_CF_TOKEN_CIPHER, c).putString(KEY_CF_TOKEN_IV, iv)
                }
                if (cfClientId != null) {
                    editor.putString(KEY_CF_CLIENT_ID, cfClientId.trim())
                }
                if (!cfClientSecret.isNullOrBlank()) {
                    val (c, iv) = encryptField(cfClientSecret)
                    editor.putString(KEY_CF_SECRET_CIPHER, c).putString(KEY_CF_SECRET_IV, iv)
                }
            }
            BridgeTransportKind.TAILSCALE -> {
                editor.putString(KEY_TS_URL, httpsUrl)
                editor.putString(KEY_SERVER_URL, httpsUrl)
                if (!rawToken.isNullOrBlank()) {
                    val (c, iv) = encryptField(rawToken)
                    editor.putString(KEY_TS_TOKEN_CIPHER, c).putString(KEY_TS_TOKEN_IV, iv)
                    editor.putString(KEY_TOKEN_CIPHER, c).putString(KEY_TOKEN_IV, iv)
                }
            }
        }
        editor.apply()
    }

    override fun saveServerAndToken(httpsUrl: String, rawToken: String?) {
        val kind = loadState().activeTransport
        saveTransportProfile(kind, httpsUrl, rawToken)
    }

    override fun saveSelection(projectId: String?, conversationId: String?) {
        prefs.edit()
            .putString(KEY_PROJECT_ID, projectId)
            .putString(KEY_CONVERSATION_ID, conversationId)
            .apply()
    }

    override fun saveLastEventSeq(seq: Long) {
        if (seq > prefs.getLong(KEY_LAST_SEQ, 0L)) {
            prefs.edit().putLong(KEY_LAST_SEQ, seq).apply()
        }
    }

    override fun savePendingInstruction(text: String, clientRequestId: String?) {
        prefs.edit()
            .putString(KEY_PENDING_TEXT, text)
            .putString(KEY_PENDING_REQ_ID, clientRequestId)
            .apply()
    }

    override fun clearPendingInstruction() {
        prefs.edit()
            .remove(KEY_PENDING_TEXT)
            .remove(KEY_PENDING_REQ_ID)
            .apply()
    }

    override fun clearAllCredentials() {
        prefs.edit().clear().apply()
        try {
            val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
            if (keyStore.containsAlias(KEY_ALIAS)) {
                keyStore.deleteEntry(KEY_ALIAS)
            }
        } catch (_: Exception) {
            // Limpieza segura aunque la clave no exista todavía
        }
    }

    private fun getOrCreateSecretKey(): SecretKey {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        val existing = keyStore.getKey(KEY_ALIAS, null) as? SecretKey
        if (existing != null) return existing

        val keyGenerator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        val spec = KeyGenParameterSpec.Builder(
            KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build()
        keyGenerator.init(spec)
        return keyGenerator.generateKey()
    }

    companion object {
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val KEY_ALIAS = "nexus_ia_mobile_bridge_token_v1"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val GCM_TAG_BITS = 128

        private const val PREFS_NAME = "nexus_ia_secure_prefs"
        private const val KEY_SERVER_URL = "server_url"
        private const val KEY_TOKEN_CIPHER = "token_cipher"
        private const val KEY_TOKEN_IV = "token_iv"
        private const val KEY_PROJECT_ID = "selected_project_id"
        private const val KEY_CONVERSATION_ID = "active_conversation_id"
        private const val KEY_LAST_SEQ = "last_event_seq"
        private const val KEY_PENDING_TEXT = "pending_instruction_text"
        private const val KEY_PENDING_REQ_ID = "pending_client_req_id"
        private const val KEY_ACTIVE_TRANSPORT = "active_transport_kind"
        private const val KEY_ST_URL = "st_server_url"
        private const val KEY_ST_TOKEN_CIPHER = "st_token_cipher"
        private const val KEY_ST_TOKEN_IV = "st_token_iv"
        private const val KEY_TS_URL = "ts_server_url"
        private const val KEY_TS_TOKEN_CIPHER = "ts_token_cipher"
        private const val KEY_TS_TOKEN_IV = "ts_token_iv"
        private const val KEY_CF_URL = "cf_server_url"
        private const val KEY_CF_TOKEN_CIPHER = "cf_token_cipher"
        private const val KEY_CF_TOKEN_IV = "cf_token_iv"
        private const val KEY_CF_CLIENT_ID = "cf_access_client_id"
        private const val KEY_CF_SECRET_CIPHER = "cf_access_secret_cipher"
        private const val KEY_CF_SECRET_IV = "cf_access_secret_iv"
    }
}
