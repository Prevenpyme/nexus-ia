package com.nexusia.mobile

import androidx.lifecycle.ViewModelStore
import com.nexusia.mobile.data.model.BridgeFailure
import com.nexusia.mobile.data.model.NetworkFailureKind
import com.nexusia.mobile.data.network.BridgeRestClient
import com.nexusia.mobile.data.network.BridgeWebSocketManager
import com.nexusia.mobile.data.network.RoutingBridgeTransportClient
import com.nexusia.mobile.data.network.TsnetEngineGateway
import com.nexusia.mobile.data.network.TsnetStatusSnapshot
import com.nexusia.mobile.data.network.TsnetTransportClient
import com.nexusia.mobile.data.network.WsConnectionState
import com.nexusia.mobile.data.network.WsSignal
import com.nexusia.mobile.data.security.BridgeTransportKind
import com.nexusia.mobile.data.security.BridgeTransportProfile
import com.nexusia.mobile.data.security.CredentialStore
import com.nexusia.mobile.data.security.StoredSessionState
import com.nexusia.mobile.ui.viewmodel.NexusViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files

private class FakeTsnetGateway : TsnetEngineGateway {
    private val _status = MutableStateFlow(TsnetStatusSnapshot(state = "Stopped", connected = false))
    override val status: StateFlow<TsnetStatusSnapshot> = _status.asStateFlow()

    var startCalls = 0
    var reconnectCalls = 0
    var stopCalls = 0
    var resetCalls = 0
    var nextHttpResponse: String = """{"status_code":200,"body":"{\"service\":\"Nexus IA Bridge\",\"version\":\"0.10.0\",\"uptime_seconds\":10.0,\"backend_name\":\"acp\",\"provider_name\":\"google-antigravity\",\"antigravity_connected\":true}","latency_ms":42}"""
    var nextBytes: ByteArray = "PDF_BYTES".toByteArray()
    var nextDownloadPayload: ByteArray = "STREAMED_APK_PAYLOAD".toByteArray()
    var lastWsSent: String? = null
    var wsFailureCode: Int? = null
    var lastMethod: String? = null

    fun setConnected(ip: String = "100.66.56.7") {
        _status.value = TsnetStatusSnapshot(
            state = "Running",
            nodeName = "nexus-ia-mobile.tail.ts.net",
            tailscaleIp = ip,
            connected = true,
        )
    }

    override fun start() {
        startCalls++
        setConnected()
    }

    override fun reconnect() {
        reconnectCalls++
        setConnected()
    }

    override fun stop() {
        stopCalls++
        _status.value = TsnetStatusSnapshot(state = "Stopped", connected = false)
    }

    override fun resetIdentity() {
        resetCalls++
        _status.value = TsnetStatusSnapshot(state = "Stopped", connected = false)
    }

    override fun httpRequest(
        method: String,
        url: String,
        headersJson: String,
        bodyText: String,
        timeoutSeconds: Int,
    ): String {
        lastMethod = method
        return nextHttpResponse
    }

    override fun httpGetBytes(url: String, headersJson: String, maxBytes: Long, timeoutSeconds: Int): ByteArray {
        if (nextBytes.size.toLong() > maxBytes) throw IllegalStateException("TOO_LARGE: excede límite")
        return nextBytes
    }

    override fun downloadToFile(
        url: String,
        headersJson: String,
        destPath: String,
        maxBytes: Long,
        timeoutSeconds: Int,
    ): String {
        File(destPath).writeBytes(nextDownloadPayload)
        return """{"ok":true,"status_code":200,"bytes_written":${nextDownloadPayload.size}}"""
    }

    override fun startWebSocket(
        wssUrl: String,
        headersJson: String,
        onOpen: () -> Unit,
        onMessage: (String) -> Unit,
        onClosed: (Int, String) -> Unit,
        onFailure: (Int, String) -> Unit,
    ) {
        wsFailureCode?.let { code ->
            onFailure(code, "HTTP $code")
            return
        }
        onOpen()
        onMessage("""{"type":"ready","latest_event_seq":42,"active_jobs":[],"pending_approvals":[]}""")
    }

    override fun sendWebSocket(text: String): Boolean {
        lastWsSent = text
        return true
    }

    override fun stopWebSocket() = Unit
}

private class StandaloneFakeCredentialStore : CredentialStore {
    var active: BridgeTransportKind = BridgeTransportKind.TAILSCALE
    var stUrl: String = "https://desktop.tail.ts.net"
    var stToken: String? = "nxdev_standalone_token"
    var tsUrl: String = "https://desktop.tail.ts.net"
    var tsToken: String? = "nxdev_classic_token"
    var seq: Long = 15L
    var pendingText: String = "revisa pruebas"
    var pendingReqId: String? = "req-123"

    override fun loadState(): StoredSessionState {
        val stP = BridgeTransportProfile(BridgeTransportKind.STANDALONE, stUrl, !stToken.isNullOrBlank())
        val tsP = BridgeTransportProfile(BridgeTransportKind.TAILSCALE, tsUrl, !tsToken.isNullOrBlank())
        val activeP = if (active == BridgeTransportKind.STANDALONE) stP else tsP
        return StoredSessionState(
            serverUrl = activeP.serverUrl,
            hasToken = activeP.hasToken,
            lastEventSeq = seq,
            pendingInstructionText = pendingText,
            pendingClientRequestId = pendingReqId,
            activeTransport = active,
            standaloneProfile = stP,
            tailscaleProfile = tsP,
        )
    }

    override fun readToken(): String? = readTokenFor(active)
    override fun readTokenFor(kind: BridgeTransportKind): String? =
        if (kind == BridgeTransportKind.STANDALONE) stToken else tsToken

    override fun setActiveTransport(kind: BridgeTransportKind) {
        active = kind
    }

    override fun saveTransportProfile(
        kind: BridgeTransportKind,
        httpsUrl: String,
        rawToken: String?,
        cfClientId: String?,
        cfClientSecret: String?,
    ) {
        active = kind
        if (kind == BridgeTransportKind.STANDALONE) {
            stUrl = httpsUrl
            if (!rawToken.isNullOrBlank()) stToken = rawToken
        } else {
            tsUrl = httpsUrl
            if (!rawToken.isNullOrBlank()) tsToken = rawToken
        }
    }

    override fun saveServerAndToken(httpsUrl: String, rawToken: String?) =
        saveTransportProfile(active, httpsUrl, rawToken)

    override fun saveSelection(projectId: String?, conversationId: String?) = Unit
    override fun saveLastEventSeq(seq: Long) {
        if (seq > this.seq) this.seq = seq
    }

    override fun savePendingInstruction(text: String, clientRequestId: String?) {
        pendingText = text
        pendingReqId = clientRequestId
    }

    override fun clearPendingInstruction() {
        pendingText = ""
        pendingReqId = null
    }

    override fun clearAllCredentials() {
        stToken = null
        tsToken = null
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
class StandaloneTransportAndLifecycleTest {
    private val dispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `TsnetTransportClient ejecuta REST HTTPS y clasifica errores TLS y revocacion 401`() = runTest(dispatcher) {
        val gw = FakeTsnetGateway()
        val tmpDir = Files.createTempDirectory("tsnet_test").toFile()
        val transport = TsnetTransportClient(gw) { tmpDir }
        val client = BridgeRestClient(transport)

        // Motor detenido -> NetworkError controlado
        var caughtStopped = false
        try {
            client.getStatus("https://desktop.tail.ts.net", "tok")
        } catch (e: BridgeFailure.NetworkError) {
            caughtStopped = true
            assertEquals(NetworkFailureKind.TIMEOUT_OR_UNREACHABLE, e.kind)
        }
        assertTrue(caughtStopped)

        // Motor conectado -> HTTP 200 real
        gw.setConnected()
        val st = client.getStatus("https://desktop.tail.ts.net", "tok")
        assertEquals("0.10.0", st.version)
        assertEquals("GET", gw.lastMethod)

        // Token revocado -> AuthError (HTTP 401)
        gw.nextHttpResponse = """{"status_code":401,"body":"{\"detail\":\"Token revocado\"}","latency_ms":15}"""
        var caughtAuth = false
        try {
            client.getStatus("https://desktop.tail.ts.net", "revoked_tok")
        } catch (e: BridgeFailure.AuthError) {
            caughtAuth = true
            assertTrue(e.message?.contains("revocado", ignoreCase = true) == true)
        }
        assertTrue(caughtAuth)

        // Error TLS -> TLS_ERROR
        gw.nextHttpResponse = """{"status_code":0,"body":"","error":"x509: certificate expired","error_kind":"TLS_ERROR"}"""
        var caughtTls = false
        try {
            client.getStatus("https://desktop.tail.ts.net", "tok")
        } catch (e: BridgeFailure.NetworkError) {
            caughtTls = true
            assertEquals(NetworkFailureKind.TLS_ERROR, e.kind)
        }
        assertTrue(caughtTls)
        tmpDir.deleteRecursively()
    }

    @Test
    fun `TsnetTransportClient soporta descargas binarias y streaming con limite de seguridad`() = runTest(dispatcher) {
        val gw = FakeTsnetGateway().apply { setConnected() }
        val tmpDir = Files.createTempDirectory("tsnet_dl_test").toFile()
        val client = BridgeRestClient(TsnetTransportClient(gw) { tmpDir })

        val bytes = client.downloadProjectFileBytes("https://desktop.tail.ts.net", "tok", "p1", "doc.pdf", maxBytes = 1024)
        assertEquals("PDF_BYTES", String(bytes))

        val out = ByteArrayOutputStream()
        val written = client.downloadProjectFileToStream("https://desktop.tail.ts.net", "tok", "p1", "app.apk", out)
        assertEquals(gw.nextDownloadPayload.size.toLong(), written)
        assertEquals("STREAMED_APK_PAYLOAD", out.toString())
        tmpDir.deleteRecursively()
    }

    @Test
    fun `BridgeWebSocketManager sobre TsnetTransportClient envia since_seq y detiene reconexion en 401`() = runTest(dispatcher) {
        val gw = FakeTsnetGateway().apply { setConnected() }
        val tmpDir = Files.createTempDirectory("tsnet_ws_test").toFile()
        val ws = BridgeWebSocketManager(backgroundScope, TsnetTransportClient(gw) { tmpDir })

        val received = mutableListOf<WsSignal>()
        val collectJob = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            ws.signals.collect { received.add(it) }
        }

        ws.connect(
            baseUrl = "https://desktop.tail.ts.net",
            token = "nxdev_ok",
            lastSeqProvider = { 15L },
            activeConvProvider = { "conv-1" },
        )
        runCurrent()

        assertTrue(gw.lastWsSent?.contains("\"since_seq\":15") == true)
        assertEquals(WsConnectionState.Connected, ws.connectionState.value)
        assertTrue(received.any { it is WsSignal.Ready && it.latestEventSeq == 42L })

        // Revocación 401 en WSS detiene reconexión y marca AuthFailed
        gw.wsFailureCode = 401
        ws.connect("https://desktop.tail.ts.net", "revoked", { 15L }, { null })
        runCurrent()
        assertEquals(WsConnectionState.AuthFailed, ws.connectionState.value)

        collectJob.cancel()
        tmpDir.deleteRecursively()
    }

    @Test
    fun `RoutingBridgeTransportClient y NexusViewModel cambian entre Standalone y Clasico sin duplicar ni perder estado`() = runTest(dispatcher) {
        val gw = FakeTsnetGateway()
        val store = StandaloneFakeCredentialStore()
        val tmpDir = Files.createTempDirectory("tsnet_vm_test").toFile()
        val tsnetTransport = TsnetTransportClient(gw) { tmpDir }
        val routing = RoutingBridgeTransportClient { tsnetTransport }

        val vmStore = ViewModelStore()
        val vm = androidx.lifecycle.ViewModelProvider(
            vmStore,
            object : androidx.lifecycle.ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : androidx.lifecycle.ViewModel> create(modelClass: Class<T>): T {
                    return NexusViewModel(
                        credentialStore = store,
                        restClient = BridgeRestClient(routing),
                        wsManagerFactory = { BridgeWebSocketManager(it, routing) },
                        tsnetGateway = gw,
                    ) as T
                }
            },
        )[NexusViewModel::class.java]
        runCurrent()

        assertEquals(BridgeTransportKind.TAILSCALE, vm.uiState.value.activeTransport)
        assertEquals("req-123", vm.uiState.value.pendingClientRequestId)
        assertEquals(15L, vm.uiState.value.lastEventSeq)

        // Activar Standalone inicia el motor y conserva pendingClientRequestId y lastEventSeq
        vm.switchTransport(BridgeTransportKind.STANDALONE)
        runCurrent()
        assertEquals(BridgeTransportKind.STANDALONE, vm.uiState.value.activeTransport)
        assertTrue(gw.startCalls >= 1)
        assertEquals("req-123", vm.uiState.value.pendingClientRequestId)
        assertEquals(15L, vm.uiState.value.lastEventSeq)

        // Resetear identidad local Standalone llama al gateway sin borrar el token de Tailscale clásico
        vm.resetStandaloneIdentity()
        runCurrent()
        assertEquals(1, gw.resetCalls)
        assertFalse(store.tsToken.isNullOrBlank())

        // Limpieza ordenada de viewModelScope antes de resetMain()
        vm.clearCredentials()
        vmStore.clear()
        runCurrent()
        tmpDir.deleteRecursively()
    }
}
