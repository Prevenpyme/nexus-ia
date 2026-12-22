package com.nexusia.mobile.data.network

import android.content.Context
import android.content.SharedPreferences
import android.net.ConnectivityManager
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.json.JSONArray
import org.json.JSONObject
import tsbridge.AndroidNetworkProvider
import tsbridge.AndroidStateStore
import tsbridge.Engine
import tsbridge.Tsbridge
import tsbridge.WsEventListener
import java.io.File
import java.net.Inet4Address
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

@Serializable
data class TsnetStatusSnapshot(
    val state: String = "Stopped",
    @SerialName("auth_url") val authUrl: String = "",
    @SerialName("node_name") val nodeName: String = "",
    @SerialName("tailscale_ip") val tailscaleIp: String = "",
    val connected: Boolean = false,
    @SerialName("last_error") val lastError: String = "",
)

/**
 * Interfaz desacoplada del motor nativo tsnet (permite pruebas JVM deterministas sin cargar .so ARM64).
 */
interface TsnetEngineGateway {
    val status: StateFlow<TsnetStatusSnapshot>
    fun currentStatus(): TsnetStatusSnapshot = status.value
    fun start()
    fun reconnect()
    fun stop()
    fun resetIdentity()

    fun httpRequest(
        method: String,
        url: String,
        headersJson: String,
        bodyText: String,
        timeoutSeconds: Int,
    ): String

    fun httpGetBytes(
        url: String,
        headersJson: String,
        maxBytes: Long,
        timeoutSeconds: Int,
    ): ByteArray

    fun downloadToFile(
        url: String,
        headersJson: String,
        destPath: String,
        maxBytes: Long,
        timeoutSeconds: Int,
    ): String

    fun startWebSocket(
        wssUrl: String,
        headersJson: String,
        onOpen: () -> Unit,
        onMessage: (String) -> Unit,
        onClosed: (Int, String) -> Unit,
        onFailure: (Int, String) -> Unit,
    )

    fun sendWebSocket(text: String): Boolean
    fun stopWebSocket()
}

/**
 * Almacén criptográfico seguro para el estado de tsnet (clave privada WireGuard y machine key)
 * cifrado en reposo mediante Android Keystore AES-256-GCM (alias independiente del token del Bridge).
 */
class AndroidKeystoreTsnetStateStore(context: Context) : AndroidStateStore {
    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    @Synchronized
    override fun readState(id: String?): ByteArray {
        val key = id?.trim().orEmpty()
        if (key.isEmpty()) throw IllegalStateException("NOT_FOUND")
        val cipherB64 = prefs.getString("c_$key", null) ?: throw IllegalStateException("NOT_FOUND")
        val ivB64 = prefs.getString("iv_$key", null) ?: throw IllegalStateException("NOT_FOUND")
        return try {
            val secretKey = getOrCreateKey()
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(
                Cipher.DECRYPT_MODE,
                secretKey,
                GCMParameterSpec(GCM_TAG_BITS, Base64.decode(ivB64, Base64.NO_WRAP)),
            )
            cipher.doFinal(Base64.decode(cipherB64, Base64.NO_WRAP))
        } catch (_: Exception) {
            throw IllegalStateException("NOT_FOUND")
        }
    }

    @Synchronized
    override fun writeState(id: String?, data: ByteArray?) {
        val key = id?.trim().orEmpty()
        if (key.isEmpty()) return
        if (data == null || data.isEmpty()) {
            prefs.edit().remove("c_$key").remove("iv_$key").apply()
            return
        }
        val secretKey = getOrCreateKey()
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, secretKey)
        val encrypted = cipher.doFinal(data)
        prefs.edit()
            .putString("c_$key", Base64.encodeToString(encrypted, Base64.NO_WRAP))
            .putString("iv_$key", Base64.encodeToString(cipher.iv, Base64.NO_WRAP))
            .commit()
    }

    @Synchronized
    fun clearAll() {
        prefs.edit().clear().commit()
        runCatching {
            val ks = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
            if (ks.containsAlias(KEY_ALIAS)) ks.deleteEntry(KEY_ALIAS)
        }
    }

    private fun getOrCreateKey(): SecretKey {
        val ks = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        val existing = ks.getKey(KEY_ALIAS, null) as? SecretKey
        if (existing != null) return existing
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        gen.init(
            KeyGenParameterSpec.Builder(
                KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
        )
        return gen.generateKey()
    }

    companion object {
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val KEY_ALIAS = "nexus_ia_tsnet_state_v1"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val GCM_TAG_BITS = 128
        private const val PREFS_NAME = "nexus_ia_tsnet_secure_state"
    }
}

/**
 * Proveedor oficial de interfaces de red basado en ConnectivityManager para Android 11–16
 * (evita netlinkrib: permission denied sin root ni VpnService).
 */
private class AndroidConnectivityNetworkProvider(
    private val appContext: Context,
) : AndroidNetworkProvider {
    @Suppress("DEPRECATION")
    override fun getInterfacesJSON(): String {
        val cm = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return "[]"
        val arr = JSONArray()
        val seen = mutableSetOf<String>()
        val activeNet = cm.activeNetwork
        val networks = buildList {
            if (activeNet != null) add(activeNet)
            runCatching { cm.allNetworks }.getOrNull()?.forEach { n ->
                if (n != activeNet) add(n)
            }
        }
        var idx = 1
        for (net in networks) {
            val lp = runCatching { cm.getLinkProperties(net) }.getOrNull() ?: continue
            val ifName = lp.interfaceName ?: continue
            if (!seen.add(ifName)) continue
            val addrs = JSONArray()
            for (la in lp.linkAddresses) {
                val host = la.address?.hostAddress?.substringBefore('%') ?: continue
                addrs.put("$host/${la.prefixLength}")
            }
            var gateway = ""
            for (route in lp.routes) {
                if (route.isDefaultRoute && route.gateway != null) {
                    val gw = route.gateway?.hostAddress?.substringBefore('%').orEmpty()
                    if (route.gateway is Inet4Address || gateway.isEmpty()) {
                        gateway = gw
                    }
                }
            }
            val obj = JSONObject()
                .put("name", ifName)
                .put("index", idx++)
                .put("mtu", if (lp.mtu > 0) lp.mtu else 1500)
                .put("up", true)
                .put("loopback", false)
                .put("is_default", net == activeNet)
                .put("gateway", gateway)
                .put("addrs", addrs)
            arr.put(obj)
        }
        arr.put(
            JSONObject()
                .put("name", "lo")
                .put("index", idx)
                .put("mtu", 65536)
                .put("up", true)
                .put("loopback", true)
                .put("is_default", false)
                .put("gateway", "")
                .put("addrs", JSONArray().put("127.0.0.1/8").put("::1/128"))
        )
        return arr.toString()
    }
}

/**
 * Gestor singleton del motor tsnet único por proceso.
 * Compartido por la UI (NexusViewModel), BridgeMonitorService y BridgeEventSyncWorker.
 */
class TsnetEngineManager private constructor(
    private val appContext: Context,
) : TsnetEngineGateway {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private val stateStore = AndroidKeystoreTsnetStateStore(appContext)
    private val stateDir: File = File(appContext.filesDir, "tsnet_state")
    private val engineLock = Any()

    @Volatile
    private var engine: Engine? = null
    private var pollJob: Job? = null

    private val _status = MutableStateFlow(TsnetStatusSnapshot())
    override val status: StateFlow<TsnetStatusSnapshot> = _status.asStateFlow()

    val transportClient: TsnetTransportClient by lazy {
        TsnetTransportClient(
            gateway = this,
            tempDirProvider = { appContext.cacheDir },
        )
    }

    init {
        Tsbridge.registerAndroidNetworkProvider(AndroidConnectivityNetworkProvider(appContext))
    }

    private fun getOrCreateEngine(): Engine {
        synchronized(engineLock) {
            engine?.let { return it }
            val created = Tsbridge.newEngine(stateDir.absolutePath, "nexus-ia-mobile", stateStore)
            engine = created
            return created
        }
    }

    override fun start() {
        scope.launch {
            try {
                val eng = getOrCreateEngine()
                val cur = parseSnapshot(eng.statusJSON)
                if (!cur.connected && cur.state != "Starting" && cur.state != "NeedsLogin") {
                    eng.start()
                }
                refreshStatusNow()
                ensurePolling()
            } catch (e: Exception) {
                _status.value = _status.value.copy(
                    state = "Error",
                    connected = false,
                    lastError = e.message ?: "Error al iniciar motor Standalone.",
                )
            }
        }
    }

    /** Inicia de forma bloqueante (usado desde servicios/workers en hilo IO). */
    fun ensureStartedBlocking(maxWaitMs: Long = 12_000L): Boolean {
        return try {
            val eng = getOrCreateEngine()
            val cur = parseSnapshot(eng.statusJSON)
            if (cur.connected) {
                _status.value = cur
                return true
            }
            if (cur.state == "Stopped" || cur.state == "Error") {
                eng.start()
            }
            ensurePolling()
            val deadline = System.currentTimeMillis() + maxWaitMs
            while (System.currentTimeMillis() < deadline) {
                val snap = parseSnapshot(eng.statusJSON)
                _status.value = snap
                if (snap.connected) return true
                if (snap.authUrl.isNotBlank()) return false
                Thread.sleep(400L)
            }
            _status.value.connected
        } catch (_: Exception) {
            false
        }
    }

    override fun reconnect() {
        scope.launch {
            try {
                val eng = getOrCreateEngine()
                eng.reconnect()
                refreshStatusNow()
                ensurePolling()
            } catch (e: Exception) {
                _status.value = _status.value.copy(
                    state = "Error",
                    connected = false,
                    lastError = e.message ?: "Error al reconectar Standalone.",
                )
            }
        }
    }

    override fun stop() {
        pollJob?.cancel()
        pollJob = null
        scope.launch {
            synchronized(engineLock) {
                runCatching { engine?.close() }
            }
            _status.value = TsnetStatusSnapshot(state = "Stopped", connected = false)
        }
    }

    override fun resetIdentity() {
        pollJob?.cancel()
        pollJob = null
        scope.launch {
            synchronized(engineLock) {
                runCatching { engine?.resetIdentity() }
                engine = null
            }
            stateStore.clearAll()
            runCatching { stateDir.deleteRecursively() }
            _status.value = TsnetStatusSnapshot(state = "Stopped", connected = false)
        }
    }

    override fun httpRequest(
        method: String,
        url: String,
        headersJson: String,
        bodyText: String,
        timeoutSeconds: Int,
    ): String {
        val eng = engine ?: return """{"status_code":0,"error":"Motor tsnet no iniciado","error_kind":"NOT_STARTED"}"""
        return eng.httpRequest(method, url, headersJson, bodyText, timeoutSeconds.toLong())
    }

    override fun httpGetBytes(
        url: String,
        headersJson: String,
        maxBytes: Long,
        timeoutSeconds: Int,
    ): ByteArray {
        val eng = engine ?: throw IllegalStateException("NOT_STARTED: motor tsnet no iniciado")
        return eng.httpGetBytes(url, headersJson, maxBytes, timeoutSeconds.toLong())
    }

    override fun downloadToFile(
        url: String,
        headersJson: String,
        destPath: String,
        maxBytes: Long,
        timeoutSeconds: Int,
    ): String {
        val eng = engine ?: return """{"ok":false,"error":"Motor tsnet no iniciado","error_kind":"NOT_STARTED"}"""
        return eng.downloadToFile(url, headersJson, destPath, maxBytes, timeoutSeconds.toLong())
    }

    override fun startWebSocket(
        wssUrl: String,
        headersJson: String,
        onOpen: () -> Unit,
        onMessage: (String) -> Unit,
        onClosed: (Int, String) -> Unit,
        onFailure: (Int, String) -> Unit,
    ) {
        val eng = engine ?: run {
            onFailure(0, "Motor tsnet no iniciado")
            return
        }
        eng.startWebSocket(
            wssUrl,
            headersJson,
            object : WsEventListener {
                override fun onOpen() = onOpen()
                override fun onMessage(text: String?) {
                    if (text != null) onMessage(text)
                }
                override fun onClosed(code: Long, reason: String?) {
                    onClosed(code.toInt(), reason.orEmpty())
                }
                override fun onFailure(httpStatusCode: Long, detail: String?) {
                    onFailure(httpStatusCode.toInt(), detail.orEmpty())
                }
            },
        )
    }

    override fun sendWebSocket(text: String): Boolean {
        val eng = engine ?: return false
        return runCatching {
            eng.sendWebSocket(text)
            true
        }.getOrDefault(false)
    }

    override fun stopWebSocket() {
        runCatching { engine?.stopWebSocket() }
    }

    private fun ensurePolling() {
        if (pollJob?.isActive == true) return
        pollJob = scope.launch {
            while (isActive) {
                refreshStatusNow()
                delay(1_200L)
            }
        }
    }

    private fun refreshStatusNow() {
        val eng = engine ?: return
        runCatching {
            val snap = parseSnapshot(eng.statusJSON)
            _status.value = snap
        }
    }

    private fun parseSnapshot(raw: String): TsnetStatusSnapshot {
        return runCatching { json.decodeFromString<TsnetStatusSnapshot>(raw) }
            .getOrDefault(TsnetStatusSnapshot(state = "Error", lastError = "Estado ilegible"))
    }

    companion object {
        @Volatile
        private var instance: TsnetEngineManager? = null

        fun getInstance(context: Context): TsnetEngineManager {
            return instance ?: synchronized(this) {
                instance ?: TsnetEngineManager(context.applicationContext).also { instance = it }
            }
        }
    }
}
