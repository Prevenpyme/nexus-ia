package com.nexusia.mobile.data.network

import com.nexusia.mobile.data.model.BridgeFailure
import com.nexusia.mobile.data.security.BridgeTransportKind
import com.nexusia.mobile.ui.viewmodel.NexusUiState

data class DiagnosticItem(
    val label: String,
    val value: String,
    val confirmed: Boolean,
)

/**
 * Construye el diagnóstico técnico y un informe exportable libre de secretos, tokens
 * ni contenido privado de proyectos (Fase 11C).
 */
object DiagnosticsReportBuilder {

    fun buildItems(state: NexusUiState, appVersion: String, versionCode: Int): List<DiagnosticItem> {
        val ts = state.tsnetStatus
        val bridge = state.bridgeStatus
        val isStandalone = state.activeTransport == BridgeTransportKind.STANDALONE
        val authRevoked = state.wsState is WsConnectionState.AuthFailed || state.lastError is BridgeFailure.AuthError
        val deviceDenied = state.wsState is WsConnectionState.DeviceDenied || state.lastError is BridgeFailure.AuthorizationError
        val pcNeedsLogin = state.lastError is BridgeFailure.BridgeStoppedError

        return listOf(
            DiagnosticItem(
                label = "Versiones",
                value = "Mobile v$appVersion ($versionCode) · Bridge ${bridge?.version?.let { "v$it" } ?: "sin respuesta"}",
                confirmed = true,
            ),
            DiagnosticItem(
                label = "Transporte activo",
                value = "${state.activeTransport.labelEs} · Modo batería: ${state.notificationPreferences.monitoringMode.labelEs}",
                confirmed = true,
            ),
            DiagnosticItem(
                label = "Internet del teléfono",
                value = if (state.isDeviceOnline) {
                    "Conectado (${if (state.networkSnapshot.hasValidatedInternet) "Internet validado" else "red activa"}${if (state.networkSnapshot.hasActiveVpn) " · VPN externa" else " · sin VPN externa"})"
                } else {
                    "Sin conexión a Internet"
                },
                confirmed = true,
            ),
            DiagnosticItem(
                label = "Motor tsnet (Standalone)",
                value = if (isStandalone) {
                    "${ts.state}${if (ts.tailscaleIp.isNotBlank()) " · ${ts.tailscaleIp}" else ""}"
                } else {
                    "En espera (transporte clásico activo)"
                },
                confirmed = true,
            ),
            DiagnosticItem(
                label = "Nodo Tailscale",
                value = when {
                    ts.nodeName.isNotBlank() -> ts.nodeName
                    ts.authUrl.isNotBlank() -> "Pendiente de autenticación en navegador"
                    isStandalone -> "Sin nodo autenticado todavía"
                    else -> "Gestionado por app Tailscale externa"
                },
                confirmed = ts.nodeName.isNotBlank() || ts.authUrl.isNotBlank(),
            ),
            DiagnosticItem(
                label = "Ordenador Windows 11",
                value = when {
                    bridge != null -> "Encendido y accesible"
                    pcNeedsLogin -> "Encendido en Tailscale (posible espera de inicio de sesión en Windows 11)"
                    !state.isDeviceOnline -> "No comprobable sin Internet"
                    else -> "No responde (posible equipo apagado, suspendido o sin ruta)"
                },
                confirmed = bridge != null,
            ),
            DiagnosticItem(
                label = "Nexus IA Bridge",
                value = when {
                    bridge != null -> "Operativo (backend ${bridge.backendName}, seq ${state.lastEventSeq})"
                    pcNeedsLogin -> "Detenido o pendiente de inicio de sesión en Windows 11"
                    else -> "Sin respuesta confirmada"
                },
                confirmed = bridge != null || pcNeedsLogin,
            ),
            DiagnosticItem(
                label = "Google Antigravity",
                value = when {
                    bridge == null -> "Sin verificar (Bridge inaccesible)"
                    bridge.antigravityConnected -> "Disponible y autenticado"
                    else -> "No disponible en el PC (revisa sesión agy)"
                },
                confirmed = bridge != null,
            ),
            DiagnosticItem(
                label = "Credenciales y dispositivo",
                value = when {
                    authRevoked -> "Token inválido, caducado o revocado (HTTP 401)"
                    deviceDenied -> "Dispositivo no autorizado en Bridge (HTTP 403)"
                    !state.hasStoredToken -> "Sin token guardado en Android Keystore"
                    else -> "Guardadas en Android Keystore (sin secretos expuestos)"
                },
                confirmed = true,
            ),
            DiagnosticItem(
                label = "Última conexión y latencia",
                value = "${state.lastSuccessfulConnectionAt ?: "Ninguna"} · ${state.lastLatencyMs?.let { "${it} ms" } ?: "—"}",
                confirmed = true,
            ),
        )
    }

    /**
     * Genera un informe de texto plano sin secretos (sin tokens, cabeceras, URLs con credenciales
     * ni contenido de proyectos/conversaciones).
     */
    fun buildExportableReport(state: NexusUiState, appVersion: String, versionCode: Int): String {
        val items = buildItems(state, appVersion, versionCode)
        val sb = StringBuilder()
        sb.appendLine("=== INFORME DE DIAGNÓSTICO NEXUS IA (SIN SECRETOS) ===")
        sb.appendLine("Estados [CONFIRMADO] = verificados directamente · [CAUSA POSIBLE] = inferencia ante falta de respuesta.")
        sb.appendLine()
        for (it in items) {
            val tag = if (it.confirmed) "[CONFIRMADO]" else "[CAUSA POSIBLE]"
            sb.appendLine("$tag ${it.label}: ${it.value}")
        }
        sb.appendLine()
        sb.appendLine("Estado WebSocket: ${state.wsState.javaClass.simpleName}")
        sb.appendLine("Política de aprobaciones Bridge: ${state.bridgeStatus?.approvalPolicy ?: "desconocida"}")
        sb.appendLine("Notificaciones pendientes: ${state.unreadNotificationsCount}")
        sb.appendLine("Nota de privacidad: este informe omite tokens, claves privadas, nombres de archivos y conversaciones.")
        return sb.toString()
    }
}
