package com.nexusia.mobile

import com.nexusia.mobile.data.model.BridgeFailure
import com.nexusia.mobile.data.model.BridgeStatusDto
import com.nexusia.mobile.data.network.DiagnosticsReportBuilder
import com.nexusia.mobile.data.network.TsnetStatusSnapshot
import com.nexusia.mobile.data.network.WsConnectionState
import com.nexusia.mobile.data.network.mapHttpStatusFailure
import com.nexusia.mobile.data.security.BridgeTransportKind
import com.nexusia.mobile.notifications.BatteryMonitoringMode
import com.nexusia.mobile.notifications.NotificationPreferences
import com.nexusia.mobile.ui.viewmodel.NexusUiState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class Phase11CValidationTest {

    @Test
    fun `DiagnosticsReportBuilder diferencia estados confirmados de causas posibles y no filtra secretos`() {
        val state = NexusUiState(
            serverUrl = "https://desktop-j9dm6jh.tailfe2bd9.ts.net",
            hasStoredToken = true,
            isConfigured = true,
            isDeviceOnline = true,
            activeTransport = BridgeTransportKind.STANDALONE,
            wsState = WsConnectionState.Connected,
            tsnetStatus = TsnetStatusSnapshot(
                state = "Running",
                nodeName = "nexus-ia-mobile.tailfe2bd9.ts.net",
                tailscaleIp = "100.84.16.82",
                connected = true,
            ),
            bridgeStatus = BridgeStatusDto(
                service = "Nexus IA Bridge",
                version = "0.10.0",
                uptimeSeconds = 120.0,
                backendName = "acp",
                providerName = "google-antigravity",
                antigravityConnected = true,
                approvalPolicy = "manual",
            ),
            lastLatencyMs = 48L,
            lastSuccessfulConnectionAt = "2026-12-21T18:00:00Z",
        )

        val report = DiagnosticsReportBuilder.buildExportableReport(state, "1.0.0-rc1", 10)
        assertTrue(report.contains("[CONFIRMADO]"))
        assertTrue(report.contains("100.84.16.82"))
        assertTrue(report.contains("Mobile v1.0.0-rc1 (10)"))
        assertFalse(report.contains("nxdev_"))
        assertFalse(report.contains("Bearer "))
    }

    @Test
    fun `Error 502 indica claramente posible reinicio pendiente de inicio de sesion en Windows 11`() {
        val err = mapHttpStatusFailure(502, "")
        assertTrue(err is BridgeFailure.BridgeStoppedError)
        assertTrue(err.message?.contains("inicia sesión en Windows 11", ignoreCase = true) == true)
    }

    @Test
    fun `BatteryMonitoringMode define intervalos coherentes y modo equilibrado por defecto`() {
        val prefs = NotificationPreferences()
        assertEquals(BatteryMonitoringMode.BALANCED, prefs.monitoringMode)
        assertEquals(20_000L, BatteryMonitoringMode.ACTIVE.pollIntervalMs)
        assertEquals(60_000L, BatteryMonitoringMode.BALANCED.pollIntervalMs)
        assertEquals(0L, BatteryMonitoringMode.POWER_SAVER.pollIntervalMs)
    }
}
