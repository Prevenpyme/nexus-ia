package com.nexusia.mobile.data.network

import com.nexusia.mobile.data.model.ApprovalDto
import com.nexusia.mobile.data.model.BridgeEventDto
import com.nexusia.mobile.data.model.JobDto
import com.nexusia.mobile.data.model.WsFrameDto
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import kotlin.math.min

sealed class WsConnectionState {
    data object Disconnected : WsConnectionState()
    data object Connecting : WsConnectionState()
    data object Connected : WsConnectionState()
    data class Reconnecting(val attempt: Int, val delaySeconds: Int) : WsConnectionState()
    data object AuthFailed : WsConnectionState()
    data object DeviceDenied : WsConnectionState()
}

sealed class WsSignal {
    data class Ready(
        val latestEventSeq: Long,
        val activeJobs: List<JobDto>,
        val pendingApprovals: List<ApprovalDto>,
    ) : WsSignal()

    data class Event(val event: BridgeEventDto) : WsSignal()
}

/** Política de espera progresiva (exponential backoff) para reconexión WebSocket. */
object ReconnectBackoffPolicy {
    private val STEPS_SECONDS = intArrayOf(1, 2, 4, 8, 15)

    fun delaySecondsForAttempt(attempt: Int): Int {
        if (attempt <= 1) return STEPS_SECONDS[0]
        val idx = min(attempt - 1, STEPS_SECONDS.lastIndex)
        return STEPS_SECONDS[idx]
    }
}

/**
 * Gestor WebSocket seguro (WSS) desacoplado sobre BridgeTransportClient
 * (soporta TsnetTransportClient embebido y OkHttpTransportClient clásico)
 * con reconexión progresiva y replay de eventos mediante since_seq.
 * Una desconexión del teléfono jamás cancela trabajos en Windows 11.
 */
class BridgeWebSocketManager(
    private val scope: CoroutineScope,
    private val transport: BridgeTransportClient = OkHttpTransportClient(BridgeRestClient.defaultOkHttpClient()),
) {
    constructor(
        scope: CoroutineScope,
        okHttpClient: OkHttpClient,
    ) : this(scope, OkHttpTransportClient(okHttpClient))

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        coerceInputValues = true
    }

    private val _connectionState = MutableStateFlow<WsConnectionState>(WsConnectionState.Disconnected)
    val connectionState: StateFlow<WsConnectionState> = _connectionState.asStateFlow()

    private val _signals = MutableSharedFlow<WsSignal>(extraBufferCapacity = 128)
    val signals: SharedFlow<WsSignal> = _signals.asSharedFlow()

    private var activeSocket: BridgeWsHandle? = null
    private var reconnectJob: Job? = null
    private var currentBaseUrl: String = ""
    private var currentToken: String = ""
    private var currentExtraHeaders: Map<String, String> = emptyMap()
    private var lastSeqProvider: () -> Long = { 0L }
    private var activeConvProvider: () -> String? = { null }
    private var attemptCount: Int = 0
    private var shouldStayConnected: Boolean = false

    fun connect(
        baseUrl: String,
        token: String,
        lastSeqProvider: () -> Long,
        activeConvProvider: () -> String?,
        extraHeaders: Map<String, String> = emptyMap(),
    ) {
        this.currentBaseUrl = baseUrl.trimEnd('/')
        this.currentToken = token
        this.currentExtraHeaders = extraHeaders
        this.lastSeqProvider = lastSeqProvider
        this.activeConvProvider = activeConvProvider
        this.shouldStayConnected = true
        this.attemptCount = 0
        reconnectJob?.cancel()
        openSocketNow()
    }

    fun onNetworkRestored() {
        if (!shouldStayConnected || currentBaseUrl.isBlank() || currentToken.isBlank()) return
        if (_connectionState.value is WsConnectionState.Connected) return
        attemptCount = 0
        reconnectJob?.cancel()
        openSocketNow()
    }

    fun updateSubscription(sinceSeq: Long, conversationId: String?) {
        val ws = activeSocket ?: return
        val frame = buildJsonObject {
            put("type", "subscribe")
            put("since_seq", sinceSeq)
            if (!conversationId.isNullOrBlank()) {
                put("conversation_id", conversationId)
            }
        }
        ws.send(frame.toString())
    }

    fun disconnect() {
        shouldStayConnected = false
        reconnectJob?.cancel()
        activeSocket?.close(1000, "Cierre solicitado por el cliente")
        activeSocket = null
        _connectionState.value = WsConnectionState.Disconnected
    }

    private fun openSocketNow() {
        activeSocket?.cancel()
        activeSocket = null

        val wsUrl = toWssUrl(currentBaseUrl)
        _connectionState.value = WsConnectionState.Connecting

        val headers = buildMap {
            // Autenticación en cabecera Authorization (nunca en la URL)
            put("Authorization", "Bearer $currentToken")
            currentExtraHeaders.forEach { (k, v) ->
                if (k.isNotBlank() && v.isNotBlank()) put(k, v)
            }
        }

        try {
            activeSocket = transport.openWebSocket(
                wssUrl = wsUrl,
                headers = headers,
                callbacks = object : BridgeWsCallbacks {
                    override fun onOpen(handle: BridgeWsHandle) {
                        attemptCount = 0
                        val sinceSeq = lastSeqProvider()
                        val convId = activeConvProvider()
                        val subscribeMsg = buildJsonObject {
                            put("type", "subscribe")
                            put("since_seq", sinceSeq)
                            if (!convId.isNullOrBlank()) {
                                put("conversation_id", convId)
                            }
                        }
                        handle.send(subscribeMsg.toString())
                    }

                    override fun onMessage(text: String) {
                        val frame = try {
                            json.decodeFromString<WsFrameDto>(text)
                        } catch (_: Exception) {
                            return
                        }
                        when (frame.type) {
                            "ready" -> {
                                _connectionState.value = WsConnectionState.Connected
                                _signals.tryEmit(
                                    WsSignal.Ready(
                                        latestEventSeq = frame.latestEventSeq ?: 0L,
                                        activeJobs = frame.activeJobs,
                                        pendingApprovals = frame.pendingApprovals,
                                    )
                                )
                            }
                            "event" -> {
                                frame.event?.let { ev ->
                                    _signals.tryEmit(WsSignal.Event(ev))
                                }
                            }
                        }
                    }

                    override fun onClosed(code: Int, reason: String) {
                        handleTermination(code)
                    }

                    override fun onFailure(httpStatusCode: Int?, detail: String) {
                        when (httpStatusCode) {
                            401 -> {
                                shouldStayConnected = false
                                _connectionState.value = WsConnectionState.AuthFailed
                            }
                            403 -> {
                                shouldStayConnected = false
                                _connectionState.value = WsConnectionState.DeviceDenied
                            }
                            else -> scheduleReconnect()
                        }
                    }
                },
            )
        } catch (_: Exception) {
            scheduleReconnect()
        }
    }

    private fun handleTermination(code: Int) {
        when (code) {
            4401 -> {
                shouldStayConnected = false
                _connectionState.value = WsConnectionState.AuthFailed
            }
            4403 -> {
                shouldStayConnected = false
                _connectionState.value = WsConnectionState.DeviceDenied
            }
            else -> scheduleReconnect()
        }
    }

    private fun scheduleReconnect() {
        if (!shouldStayConnected) {
            _connectionState.value = WsConnectionState.Disconnected
            return
        }
        attemptCount += 1
        val delaySec = ReconnectBackoffPolicy.delaySecondsForAttempt(attemptCount)
        _connectionState.value = WsConnectionState.Reconnecting(attemptCount, delaySec)
        reconnectJob?.cancel()
        reconnectJob = scope.launch {
            delay(delaySec * 1000L)
            if (shouldStayConnected) {
                openSocketNow()
            }
        }
    }

    companion object {
        fun toWssUrl(httpsBaseUrl: String): String {
            val clean = httpsBaseUrl.trimEnd('/')
            return when {
                clean.startsWith("https://", ignoreCase = true) ->
                    "wss://" + clean.substring(8) + "/api/v1/ws"
                else -> throw IllegalArgumentException("Solo se permiten conexiones WebSocket seguras (WSS).")
            }
        }
    }
}
