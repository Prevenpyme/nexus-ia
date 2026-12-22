package com.nexusia.mobile.data.network

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import com.nexusia.mobile.data.model.BridgeFailure
import com.nexusia.mobile.data.model.BridgeStatusDto
import com.nexusia.mobile.data.model.NetworkFailureKind
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class DeviceNetworkSnapshot(
    val hasInternet: Boolean = true,
    val hasValidatedInternet: Boolean = true,
    val hasActiveVpn: Boolean = true,
)

enum class ConnectivityIssueKind(val labelEs: String, val guidanceEs: String) {
    HEALTHY("Conectado", "Comunicación HTTPS/WSS y Antigravity operativos."),
    NOT_CONFIGURED("Sin configurar", "Introduce la URL HTTPS de Tailscale Serve y tu token en Ajustes."),
    NO_INTERNET("Sin Internet", "El teléfono no tiene conexión a Internet. Comprueba cobertura 4G/5G o modo avión."),
    TAILSCALE_DISCONNECTED(
        "Tailscale desconectado",
        "Hay Internet pero no se detecta VPN activa o no resuelve MagicDNS. Abre Tailscale y conéctalo (en HyperOS desactiva restricciones de batería para Tailscale).",
    ),
    WINDOWS_UNREACHABLE(
        "Windows inaccesible",
        "Tailscale está activo, pero Windows 11 no responde. Comprueba que el ordenador esté encendido y no suspendido.",
    ),
    BRIDGE_STOPPED(
        "Nexus IA Bridge detenido",
        "Windows y Tailscale Serve responden, pero el servidor local Nexus IA Bridge está detenido (HTTP 502/503).",
    ),
    ANTIGRAVITY_UNAVAILABLE(
        "Antigravity no disponible",
        "Nexus IA Bridge funciona, pero Antigravity CLI/ACP no está autenticado o disponible en Windows 11.",
    ),
    INVALID_CREDENTIALS(
        "Credenciales o dispositivo rechazados",
        "El token Bearer es incorrecto o este dispositivo no está autorizado en Nexus IA Bridge.",
    ),
    RECONNECTING("Reconectando…", "Restableciendo conexión segura con Nexus IA Bridge…"),
}

data class ConnectivityDiagnosis(
    val kind: ConnectivityIssueKind,
    val detailEs: String,
)

object ConnectivityDiagnostics {
    fun diagnose(
        isConfigured: Boolean,
        network: DeviceNetworkSnapshot,
        wsState: WsConnectionState,
        bridgeStatus: BridgeStatusDto?,
        lastError: BridgeFailure?,
    ): ConnectivityDiagnosis {
        if (!isConfigured) {
            return ConnectivityDiagnosis(ConnectivityIssueKind.NOT_CONFIGURED, ConnectivityIssueKind.NOT_CONFIGURED.guidanceEs)
        }
        if (!network.hasInternet || !network.hasValidatedInternet) {
            return ConnectivityDiagnosis(ConnectivityIssueKind.NO_INTERNET, ConnectivityIssueKind.NO_INTERNET.guidanceEs)
        }
        if (lastError is BridgeFailure.AuthError || lastError is BridgeFailure.AuthorizationError ||
            wsState == WsConnectionState.AuthFailed || wsState == WsConnectionState.DeviceDenied
        ) {
            return ConnectivityDiagnosis(
                ConnectivityIssueKind.INVALID_CREDENTIALS,
                lastError?.userMessage ?: ConnectivityIssueKind.INVALID_CREDENTIALS.guidanceEs,
            )
        }
        if (lastError is BridgeFailure.BridgeStoppedError) {
            return ConnectivityDiagnosis(ConnectivityIssueKind.BRIDGE_STOPPED, lastError.userMessage)
        }
        if (lastError is BridgeFailure.NetworkError) {
            return when (lastError.kind) {
                NetworkFailureKind.DNS_UNRESOLVED -> {
                    val kind = if (!network.hasActiveVpn) {
                        ConnectivityIssueKind.TAILSCALE_DISCONNECTED
                    } else {
                        ConnectivityIssueKind.TAILSCALE_DISCONNECTED
                    }
                    ConnectivityDiagnosis(kind, kind.guidanceEs)
                }
                NetworkFailureKind.TIMEOUT_OR_UNREACHABLE -> {
                    val kind = if (!network.hasActiveVpn) {
                        ConnectivityIssueKind.TAILSCALE_DISCONNECTED
                    } else {
                        ConnectivityIssueKind.WINDOWS_UNREACHABLE
                    }
                    ConnectivityDiagnosis(kind, kind.guidanceEs)
                }
                else -> ConnectivityDiagnosis(
                    if (!network.hasActiveVpn) ConnectivityIssueKind.TAILSCALE_DISCONNECTED else ConnectivityIssueKind.WINDOWS_UNREACHABLE,
                    lastError.userMessage,
                )
            }
        }
        if (bridgeStatus != null && !bridgeStatus.antigravityConnected) {
            return ConnectivityDiagnosis(
                ConnectivityIssueKind.ANTIGRAVITY_UNAVAILABLE,
                bridgeStatus.antigravityDetail.ifBlank { ConnectivityIssueKind.ANTIGRAVITY_UNAVAILABLE.guidanceEs },
            )
        }
        if (wsState is WsConnectionState.Connected && bridgeStatus?.antigravityConnected == true) {
            return ConnectivityDiagnosis(ConnectivityIssueKind.HEALTHY, ConnectivityIssueKind.HEALTHY.guidanceEs)
        }
        if (!network.hasActiveVpn && wsState !is WsConnectionState.Connected) {
            return ConnectivityDiagnosis(
                ConnectivityIssueKind.TAILSCALE_DISCONNECTED,
                ConnectivityIssueKind.TAILSCALE_DISCONNECTED.guidanceEs,
            )
        }
        return ConnectivityDiagnosis(ConnectivityIssueKind.RECONNECTING, ConnectivityIssueKind.RECONNECTING.guidanceEs)
    }
}

/** Supervisa cambios reales de conectividad (Internet, validación y transporte VPN/Tailscale). */
class NetworkMonitor(context: Context) {
    private val cm = context.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager

    private val _snapshot = MutableStateFlow(readSnapshot())
    val snapshot: StateFlow<DeviceNetworkSnapshot> = _snapshot.asStateFlow()

    private val _isOnline = MutableStateFlow(_snapshot.value.hasInternet)
    val isOnline: StateFlow<Boolean> = _isOnline.asStateFlow()

    private val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) = refresh()
        override fun onLost(network: Network) = refresh()
        override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) = refresh()
    }

    private fun refresh() {
        val snap = readSnapshot()
        _snapshot.value = snap
        _isOnline.value = snap.hasInternet
    }

    fun start() {
        try {
            val request = NetworkRequest.Builder()
                .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .build()
            cm.registerNetworkCallback(request, callback)
            refresh()
        } catch (_: Exception) {
        }
    }

    fun stop() {
        try {
            cm.unregisterNetworkCallback(callback)
        } catch (_: Exception) {
        }
    }

    @Suppress("DEPRECATION")
    private fun readSnapshot(): DeviceNetworkSnapshot {
        return try {
            val active = cm.activeNetwork
            val activeCaps = if (active != null) cm.getNetworkCapabilities(active) else null
            val hasInternet = activeCaps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
            val validated = activeCaps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true
            var vpn = activeCaps?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true
            if (!vpn) {
                for (net in cm.allNetworks) {
                    val c = cm.getNetworkCapabilities(net)
                    if (c != null && c.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) {
                        vpn = true
                        break
                    }
                }
            }
            DeviceNetworkSnapshot(
                hasInternet = hasInternet,
                hasValidatedInternet = validated || hasInternet,
                hasActiveVpn = vpn,
            )
        } catch (_: Exception) {
            DeviceNetworkSnapshot(hasInternet = true, hasValidatedInternet = true, hasActiveVpn = true)
        }
    }
}
