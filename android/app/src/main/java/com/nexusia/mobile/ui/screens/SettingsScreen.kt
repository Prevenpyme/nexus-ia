package com.nexusia.mobile.ui.screens

import android.content.Intent
import android.net.Uri
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Star
import androidx.compose.material.icons.outlined.StarBorder
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nexusia.mobile.BuildConfig
import com.nexusia.mobile.data.network.DiagnosticsReportBuilder
import com.nexusia.mobile.data.security.BridgeTransportKind
import com.nexusia.mobile.data.templates.InstructionTemplate
import com.nexusia.mobile.notifications.BatteryMonitoringMode
import com.nexusia.mobile.ui.components.ConnectionIndicatorsRow
import com.nexusia.mobile.ui.components.StatusPill
import com.nexusia.mobile.ui.theme.NexusColors
import com.nexusia.mobile.ui.viewmodel.NexusUiState
import com.nexusia.mobile.voice.OfflineRecognitionStatus
import com.nexusia.mobile.voice.VoiceSendMode
import com.nexusia.mobile.voice.VoiceSettings
import java.util.Locale

private val SUPPORTED_LANGUAGES = listOf(
    "es-ES" to "Español (España)",
    "es-MX" to "Español (México)",
    "es-AR" to "Español (Argentina)",
    "en-US" to "Inglés (EE. UU.)",
)

@Composable
fun SettingsScreen(
    state: NexusUiState,
    onSaveAndTest: (url: String, token: String) -> Unit,
    onTestExisting: () -> Unit,
    onClearCredentials: () -> Unit,
    onSelectAgentConfig: (model: String?, mode: String, reasoningEffort: String?) -> Unit,
    onUpdateApprovalPolicy: (policy: String) -> Unit,
    onSwitchTransport: (BridgeTransportKind) -> Unit,
    onSaveTransportProfile: (kind: BridgeTransportKind, url: String, token: String, cfClientId: String, cfClientSecret: String) -> Unit,
    onProvisionDevice: (kind: BridgeTransportKind, url: String, code: String, cfClientId: String, cfClientSecret: String, deviceName: String) -> Unit,
    onStartStandalone: () -> Unit = {},
    onReconnectStandalone: () -> Unit = {},
    onStopStandalone: () -> Unit = {},
    onResetStandaloneIdentity: () -> Unit = {},
    onScanPairingQr: () -> Unit = {},
    onUpdateMonitoringMode: (BatteryMonitoringMode) -> Unit = {},
    onUpdateVoiceSettings: ((VoiceSettings) -> VoiceSettings) -> Unit,
    onStartMicTest: () -> Unit,
    onCancelMicTest: () -> Unit,
    onTestTts: () -> Unit,
    onStopTts: () -> Unit,
    onAddDictionaryEntry: (spoken: String, canonical: String) -> Unit,
    onDeleteDictionaryEntry: (id: String) -> Unit,
    onAddTemplate: (title: String, prompt: String) -> Unit,
    onDeleteTemplate: (id: String) -> Unit,
    onToggleTemplateFavorite: (id: String) -> Unit,
) {
    var urlInput by remember { mutableStateOf(state.serverUrl) }
    var tokenInput by remember { mutableStateOf("") }
    var showDeleteDialog by remember { mutableStateOf(false) }
    var showResetStandaloneDialog by remember { mutableStateOf(false) }
    var showLicensesDialog by remember { mutableStateOf(false) }
    var standaloneUrlInput by remember(state.standaloneProfile.serverUrl) {
        mutableStateOf(state.standaloneProfile.serverUrl.ifBlank { state.tailscaleProfile.serverUrl })
    }
    var standaloneTokenInput by remember { mutableStateOf("") }
    val androidContext = LocalContext.current
    var showAutoAllConfirmDialog by remember { mutableStateOf(false) }
    var langMenuOpen by remember { mutableStateOf(false) }
    var cfUrlInput by remember(state.cloudflareProfile.serverUrl) { mutableStateOf(state.cloudflareProfile.serverUrl) }
    var cfTokenInput by remember { mutableStateOf("") }
    var cfClientIdInput by remember(state.cloudflareProfile.cfAccessClientId) { mutableStateOf(state.cloudflareProfile.cfAccessClientId) }
    var cfClientSecretInput by remember { mutableStateOf("") }
    var showProvisionDialog by remember { mutableStateOf(false) }
    var provisionCodeInput by remember { mutableStateOf("") }
    var provisionDeviceNameInput by remember { mutableStateOf("Poco F6") }
    var voiceMenuOpen by remember { mutableStateOf(false) }
    var modelMenuOpen by remember { mutableStateOf(false) }
    var effortMenuOpen by remember { mutableStateOf(false) }

    var showAddDictDialog by remember { mutableStateOf(false) }
    var dictSpokenInput by remember { mutableStateOf("") }
    var dictCanonicalInput by remember { mutableStateOf("") }

    var showAddTemplateDialog by remember { mutableStateOf(false) }
    var tplTitleInput by remember { mutableStateOf("") }
    var tplPromptInput by remember { mutableStateOf("") }

    val vState = state.voiceState
    val vSettings = vState.settings
    val caps = state.capabilities
    val diagnosis = state.connectivityDiagnosis

    LaunchedEffect(state.serverUrl) {
        if (urlInput.isBlank() && state.serverUrl.isNotBlank()) {
            urlInput = state.serverUrl
        }
    }

    if (showDeleteDialog) {
        AlertDialog(
            onDismissRequest = { showDeleteDialog = false },
            containerColor = NexusColors.SurfaceDark,
            title = { Text("Eliminar credenciales") },
            text = {
                Text(
                    "Se borrarán la dirección del servidor, el token cifrado y la clave asociada en Android Keystore. ¿Deseas continuar?"
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showDeleteDialog = false
                        urlInput = ""
                        tokenInput = ""
                        onClearCredentials()
                    }
                ) {
                    Text("Eliminar", color = NexusColors.DangerRed, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { showDeleteDialog = false }) { Text("Cancelar") }
            },
        )
    }

    if (showAddDictDialog) {
        AlertDialog(
            onDismissRequest = { showAddDictDialog = false },
            containerColor = NexusColors.SurfaceDark,
            title = { Text("Añadir término al diccionario") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = dictSpokenInput,
                        onValueChange = { dictSpokenInput = it },
                        singleLine = true,
                        label = { Text("Como lo transcribe el micrófono") },
                        placeholder = { Text("ej. room command") },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = dictCanonicalInput,
                        onValueChange = { dictCanonicalInput = it },
                        singleLine = true,
                        label = { Text("Término técnico correcto") },
                        placeholder = { Text("ej. run_command") },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    onAddDictionaryEntry(dictSpokenInput, dictCanonicalInput)
                    dictSpokenInput = ""
                    dictCanonicalInput = ""
                    showAddDictDialog = false
                }) { Text("Guardar", color = NexusColors.ElectricBlue) }
            },
            dismissButton = {
                TextButton(onClick = { showAddDictDialog = false }) { Text("Cancelar") }
            },
        )
    }

    if (showAddTemplateDialog) {
        AlertDialog(
            onDismissRequest = { showAddTemplateDialog = false },
            containerColor = NexusColors.SurfaceDark,
            title = { Text("Nueva plantilla local") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = tplTitleInput,
                        onValueChange = { tplTitleInput = it },
                        singleLine = true,
                        label = { Text("Nombre corto") },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = tplPromptInput,
                        onValueChange = { tplPromptInput = it },
                        minLines = 3,
                        label = { Text("Instrucción reutilizable") },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    onAddTemplate(tplTitleInput, tplPromptInput)
                    tplTitleInput = ""
                    tplPromptInput = ""
                    showAddTemplateDialog = false
                }) { Text("Guardar", color = NexusColors.ElectricBlue) }
            },
            dismissButton = {
                TextButton(onClick = { showAddTemplateDialog = false }) { Text("Cancelar") }
            },
        )
    }

    if (showResetStandaloneDialog) {
        AlertDialog(
            onDismissRequest = { showResetStandaloneDialog = false },
            containerColor = NexusColors.SurfaceDark,
            title = { Text("Eliminar identidad local Standalone") },
            text = {
                Text(
                    "Se eliminarán la clave WireGuard cifrada en Android Keystore y el estado local del nodo Standalone. Tu perfil de Tailscale clásico no se verá afectado."
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    showResetStandaloneDialog = false
                    onResetStandaloneIdentity()
                }) {
                    Text("Eliminar identidad", color = NexusColors.DangerRed, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { showResetStandaloneDialog = false }) { Text("Cancelar") }
            },
        )
    }

    if (showLicensesDialog) {
        AlertDialog(
            onDismissRequest = { showLicensesDialog = false },
            containerColor = NexusColors.SurfaceDark,
            title = { Text("Acerca de y licencias de código abierto") },
            text = {
                Column(
                    modifier = Modifier
                        .heightIn(max = 380.dp)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        "Nexus IA Mobile v${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})",
                        fontWeight = FontWeight.Bold,
                        color = NexusColors.ElectricBlue,
                    )
                    Text(
                        "Plan de red: Tailscale Personal Free (0 €/mes). El plano de control y relays DERP son servicios externos gratuitos de Tailscale; todo el tráfico va cifrado de extremo a extremo con WireGuard y TLS 1.2+.",
                        style = MaterialTheme.typography.labelMedium,
                    )
                    Text("Bibliotecas principales:", fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                    Text("• Tailscale / tsnet (v1.106.7) — BSD-3-Clause\n  Copyright (c) Tailscale Inc & AUTHORS", style = MaterialTheme.typography.labelMedium)
                    Text("• Go Standard Library (go1.27.5) — BSD-3-Clause\n  Copyright (c) The Go Authors", style = MaterialTheme.typography.labelMedium)
                    Text("• golang.org/x/mobile (gomobile/gobind) y golang.org/x/* — BSD-3-Clause", style = MaterialTheme.typography.labelMedium)
                    Text("• gVisor (gvisor.dev/gvisor netstack) — Apache License 2.0", style = MaterialTheme.typography.labelMedium)
                    Text("• wireguard-go (github.com/tailscale/wireguard-go) — MIT License", style = MaterialTheme.typography.labelMedium)
                    Text("• gorilla/websocket — BSD-2-Clause", style = MaterialTheme.typography.labelMedium)
                    Text("• Kotlin, Jetpack Compose, AndroidX, Material 3, OkHttp, Coroutines — Apache License 2.0", style = MaterialTheme.typography.labelMedium)
                    Text("• Nexus IA Bridge: FastAPI, Starlette, Pydantic (MIT) · Uvicorn (BSD-3-Clause)", style = MaterialTheme.typography.labelMedium)
                }
            },
            confirmButton = {
                TextButton(onClick = { showLicensesDialog = false }) { Text("Cerrar", color = NexusColors.ElectricBlue) }
            },
        )
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Text("Configuración", style = MaterialTheme.typography.headlineSmall)

        // 0. Conexión (divulgación progresiva: compacta si ya funciona, desplegable con detalles técnicos)
        val ts = state.tsnetStatus
        val isStandaloneActive = state.activeTransport == BridgeTransportKind.STANDALONE
        val isHealthyConnection = state.isConfigured && (state.bridgeStatus != null || (isStandaloneActive && ts.connected))
        var showConnectionDetails by remember { mutableStateOf(!isHealthyConnection) }
        var showDiagnosticsDetails by remember { mutableStateOf(false) }

        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(18.dp),
            colors = CardDefaults.cardColors(containerColor = NexusColors.SurfaceDark),
            border = BorderStroke(
                1.5.dp,
                if (isHealthyConnection) NexusColors.SuccessGreen else NexusColors.VioletPrimary,
            ),
        ) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { showConnectionDetails = !showConnectionDetails },
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Conexión", style = MaterialTheme.typography.titleMedium)
                        Text(
                            text = if (isHealthyConnection) {
                                "Conexión privada activa — ${state.activeTransport.labelEs}"
                            } else {
                                "Configurar o reconectar (${state.activeTransport.labelEs})"
                            },
                            style = MaterialTheme.typography.labelMedium,
                            color = if (isHealthyConnection) NexusColors.SuccessGreen else NexusColors.ElectricBlue,
                        )
                    }
                    Text(
                        text = if (showConnectionDetails) "Ocultar ▴" else "Detalles ▾",
                        fontSize = 12.sp,
                        color = NexusColors.ElectricBlue,
                        fontWeight = FontWeight.SemiBold,
                    )
                }

                AnimatedVisibility(visible = showConnectionDetails) {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text(
                            text = "Motor tsnet: ${ts.state} · Autenticación: ${if (ts.connected) "Autenticado" else if (ts.authUrl.isNotBlank()) "Pendiente en navegador" else "Sin iniciar"} · IP: ${ts.tailscaleIp.ifBlank { "—" }}",
                            style = MaterialTheme.typography.labelMedium,
                        )
                        if (ts.nodeName.isNotBlank()) {
                            Text(text = "Nodo: ${ts.nodeName}", style = MaterialTheme.typography.labelMedium)
                        }
                        Text(
                            text = "PC / Bridge: ${if (state.bridgeStatus != null) "Disponible" else "Sin verificar"} · Antigravity: ${if (state.bridgeStatus?.antigravityConnected == true) "Conectado" else "Sin verificar"} · Latencia: ${state.lastLatencyMs?.let { "${it} ms" } ?: "—"}",
                            style = MaterialTheme.typography.labelMedium,
                        )
                Text(
                    text = "Última conexión: ${state.lastSuccessfulConnectionAt ?: "—"} · Credenciales Standalone: ${if (state.standaloneProfile.hasToken) "Guardadas en Keystore" else "Pendientes"}",
                    style = MaterialTheme.typography.labelMedium,
                )
                if (ts.lastError.isNotBlank()) {
                    Text(text = "Aviso motor: ${ts.lastError}", fontSize = 12.sp, color = Color(0xFFFCA5A5))
                }

                Button(
                    onClick = onScanPairingQr,
                    modifier = Modifier.fillMaxWidth(),
                    colors = ButtonDefaults.buttonColors(containerColor = NexusColors.ElectricBlue),
                    shape = RoundedCornerShape(12.dp),
                ) {
                    Text("Escanear código QR de Nexus IA Windows", color = Color.Black, fontWeight = FontWeight.Bold)
                }

                // Paso 1 y 2: iniciar motor y autenticar en navegador oficial
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    Button(
                        onClick = onStartStandalone,
                        modifier = Modifier.weight(1f),
                        colors = ButtonDefaults.buttonColors(containerColor = NexusColors.VioletPrimary),
                        shape = RoundedCornerShape(12.dp),
                    ) {
                        Text(if (ts.connected) "Motor activo" else "1. Iniciar motor", fontSize = 12.sp)
                    }
                    OutlinedButton(
                        onClick = onReconnectStandalone,
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(12.dp),
                    ) {
                        Text("Reconectar", fontSize = 12.sp, color = NexusColors.ElectricBlue)
                    }
                }

                if (ts.authUrl.isNotBlank()) {
                    Button(
                        onClick = {
                            runCatching {
                                androidContext.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(ts.authUrl)))
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                        colors = ButtonDefaults.buttonColors(containerColor = NexusColors.ElectricBlue),
                        shape = RoundedCornerShape(12.dp),
                    ) {
                        Text("2. Autenticar nodo en navegador (Tailscale)", color = Color.Black, fontWeight = FontWeight.Bold)
                    }
                }

                // Paso 3 y 4: URL + token individual de dispositivo y activación Standalone
                OutlinedTextField(
                    value = standaloneUrlInput,
                    onValueChange = { standaloneUrlInput = it },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    label = { Text("URL HTTPS Bridge (MagicDNS *.ts.net)") },
                    shape = RoundedCornerShape(12.dp),
                )
                OutlinedTextField(
                    value = standaloneTokenInput,
                    onValueChange = { standaloneTokenInput = it },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    label = {
                        Text(
                            if (state.standaloneProfile.hasToken) "Token dispositivo Standalone (en Keystore)"
                            else "3. Token individual de dispositivo Standalone"
                        )
                    },
                    shape = RoundedCornerShape(12.dp),
                )

                Button(
                    onClick = {
                        onSaveTransportProfile(
                            BridgeTransportKind.STANDALONE,
                            standaloneUrlInput,
                            standaloneTokenInput,
                            "",
                            "",
                        )
                        standaloneTokenInput = ""
                    },
                    modifier = Modifier.fillMaxWidth(),
                    colors = ButtonDefaults.buttonColors(containerColor = NexusColors.VioletPrimary),
                    shape = RoundedCornerShape(12.dp),
                ) {
                    Text("4. Guardar y activar modo Standalone", fontWeight = FontWeight.Bold)
                }

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    OutlinedButton(
                        onClick = { onSwitchTransport(BridgeTransportKind.TAILSCALE) },
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(12.dp),
                    ) {
                        Text("Usar Tailscale clásico", fontSize = 11.sp, color = NexusColors.ElectricBlue)
                    }
                    OutlinedButton(
                        onClick = { showResetStandaloneDialog = true },
                        modifier = Modifier.weight(1f),
                        border = BorderStroke(1.dp, NexusColors.DangerRed),
                        shape = RoundedCornerShape(12.dp),
                    ) {
                        Text("Revocar identidad", fontSize = 11.sp, color = Color(0xFFFCA5A5))
                    }
                }
                    }
                }
            }
        }

        // 1. Conexión manual HTTPS / WSS (solo visible cuando se despliegan los detalles de conexión)
        AnimatedVisibility(visible = showConnectionDetails) {
        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(18.dp),
            colors = CardDefaults.cardColors(containerColor = NexusColors.SurfaceDark),
            border = BorderStroke(1.dp, NexusColors.BorderSubtle),
        ) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("Conexión segura (HTTPS / WSS)", style = MaterialTheme.typography.titleMedium)
                Text(
                    text = "Diagnóstico actual: ${diagnosis.kind.labelEs}. ${diagnosis.detailEs}",
                    style = MaterialTheme.typography.labelMedium,
                    color = NexusColors.ElectricBlue,
                )

                OutlinedTextField(
                    value = urlInput,
                    onValueChange = { urlInput = it },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    label = { Text("Dirección HTTPS del servidor") },
                    placeholder = { Text("https://tu-equipo.tailnet.ts.net", color = NexusColors.TextMuted) },
                    shape = RoundedCornerShape(12.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = NexusColors.ElectricBlue,
                        unfocusedBorderColor = NexusColors.BorderSubtle,
                        focusedContainerColor = NexusColors.SurfaceElevated,
                        unfocusedContainerColor = NexusColors.SurfaceElevated,
                    ),
                )

                OutlinedTextField(
                    value = tokenInput,
                    onValueChange = { tokenInput = it },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    label = {
                        Text(
                            if (state.hasStoredToken) "Token (guardado en Keystore; pega otro para rotar)"
                            else "Token de Nexus IA Bridge"
                        )
                    },
                    placeholder = { Text("Pega tu token seguro…", color = NexusColors.TextMuted) },
                    shape = RoundedCornerShape(12.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = NexusColors.ElectricBlue,
                        unfocusedBorderColor = NexusColors.BorderSubtle,
                        focusedContainerColor = NexusColors.SurfaceElevated,
                        unfocusedContainerColor = NexusColors.SurfaceElevated,
                    ),
                )

                Button(
                    onClick = {
                        onSaveAndTest(urlInput, tokenInput)
                        tokenInput = ""
                    },
                    enabled = !state.isTestingConnection,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(50.dp),
                    shape = RoundedCornerShape(14.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = NexusColors.VioletPrimary),
                ) {
                    Text(
                        text = if (state.isTestingConnection) "Verificando TLS y token…" else "Guardar y probar conexión",
                        fontWeight = FontWeight.Bold,
                    )
                }

                if (state.isConfigured) {
                    OutlinedButton(
                        onClick = onTestExisting,
                        enabled = !state.isTestingConnection,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(46.dp),
                        shape = RoundedCornerShape(12.dp),
                        border = BorderStroke(1.dp, NexusColors.ElectricBlue),
                    ) {
                        Text("Probar conexión actual", color = NexusColors.ElectricBlue)
                    }
                }

                Text(
                    text = "Consejo Poco F6 (HyperOS): pon la app Tailscale en «Sin restricciones» de batería para evitar pausas al cambiar de WiFi a 4G/5G.",
                    style = MaterialTheme.typography.labelMedium,
                )

                if (!state.settingsFeedback.isNullOrBlank()) {
                    Text(text = state.settingsFeedback, fontSize = 13.sp, color = NexusColors.ElectricBlue)
                }
            }
        }
        }

        // 2. Configuración dinámica de Antigravity (ACP v1.6.1 — sin modelos inventados ni modos inseguros)
        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(18.dp),
            colors = CardDefaults.cardColors(containerColor = NexusColors.SurfaceDark),
            border = BorderStroke(1.dp, NexusColors.BorderSubtle),
        ) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Antigravity (capacidades dinámicas ACP)", style = MaterialTheme.typography.titleMedium)
                if (caps == null) {
                    Text(
                        text = "Conecta con Nexus IA Bridge para consultar dinámicamente modelos, modos seguros y cuotas oficiales.",
                        style = MaterialTheme.typography.labelMedium,
                    )
                } else {
                    Text(
                        text = "Agente: ${caps.provider} · ACP v${caps.agentVersion ?: "?"}${caps.tierName?.let { " · $it" } ?: ""}",
                        style = MaterialTheme.typography.labelMedium,
                        color = NexusColors.ElectricBlue,
                    )

                    // Selector dinámico de modelo
                    if (caps.models.isNotEmpty()) {
                        Box(modifier = Modifier.fillMaxWidth()) {
                            val currentModelName = caps.models.firstOrNull { it.value == state.selectedModel }?.name
                                ?: state.selectedModel
                                ?: "Predeterminado del agente"
                            OutlinedButton(
                                onClick = { modelMenuOpen = true },
                                modifier = Modifier.fillMaxWidth(),
                                shape = RoundedCornerShape(12.dp),
                            ) {
                                Text("Modelo: $currentModelName", color = NexusColors.TextPrimary)
                            }
                            DropdownMenu(expanded = modelMenuOpen, onDismissRequest = { modelMenuOpen = false }) {
                                caps.models.forEach { opt ->
                                    DropdownMenuItem(
                                        text = { Text(opt.name) },
                                        onClick = {
                                            modelMenuOpen = false
                                            onSelectAgentConfig(opt.value, state.selectedMode, state.selectedReasoningEffort)
                                        },
                                    )
                                }
                            }
                        }
                    }

                    // Selector dinámico de nivel de razonamiento
                    if (caps.reasoningEfforts.isNotEmpty()) {
                        Box(modifier = Modifier.fillMaxWidth()) {
                            val currentEffortName = caps.reasoningEfforts.firstOrNull { it.value == state.selectedReasoningEffort }?.name
                                ?: state.selectedReasoningEffort
                                ?: "Predeterminado"
                            OutlinedButton(
                                onClick = { effortMenuOpen = true },
                                modifier = Modifier.fillMaxWidth(),
                                shape = RoundedCornerShape(12.dp),
                            ) {
                                Text("Nivel de razonamiento: $currentEffortName", color = NexusColors.TextPrimary)
                            }
                            DropdownMenu(expanded = effortMenuOpen, onDismissRequest = { effortMenuOpen = false }) {
                                caps.reasoningEfforts.forEach { opt ->
                                    DropdownMenuItem(
                                        text = { Text(opt.name) },
                                        onClick = {
                                            effortMenuOpen = false
                                            onSelectAgentConfig(state.selectedModel, state.selectedMode, opt.value)
                                        },
                                    )
                                }
                            }
                        }
                    }

                    // Solo modos seguros verificados (default / plan)
                    Text("Modo de operación (autorizaciones siempre activas)", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(
                            selected = state.selectedMode == "default",
                            onClick = { onSelectAgentConfig(state.selectedModel, "default", state.selectedReasoningEffort) },
                            label = { Text("Ejecución con autorizaciones") },
                        )
                        FilterChip(
                            selected = state.selectedMode == "plan",
                            onClick = { onSelectAgentConfig(state.selectedModel, "plan", state.selectedReasoningEffort) },
                            label = { Text("Planificación") },
                        )
                    }

                    // Política de aprobaciones elegible (manual por defecto / read_and_edit endurecida / auto_all con confirmación)
                    val currentPolicy = state.bridgeStatus?.approvalPolicy ?: "manual"
                    if (showAutoAllConfirmDialog) {
                        AlertDialog(
                            onDismissRequest = { showAutoAllConfirmDialog = false },
                            containerColor = NexusColors.SurfaceDark,
                            title = { Text("Activar modo totalmente automático") },
                            text = {
                                Text(
                                    "En este modo Antigravity ejecutará lecturas, ediciones y comandos sin pedirte " +
                                        "confirmación en el móvil (manteniendo proyectos autorizados, autenticación y auditoría). " +
                                        "¿Quieres activarlo?"
                                )
                            },
                            confirmButton = {
                                TextButton(onClick = {
                                    showAutoAllConfirmDialog = false
                                    onUpdateApprovalPolicy("auto_all")
                                }) {
                                    Text("Sí, activar automático", color = NexusColors.WarningAmber, fontWeight = FontWeight.Bold)
                                }
                            },
                            dismissButton = {
                                TextButton(onClick = { showAutoAllConfirmDialog = false }) { Text("Cancelar") }
                            },
                        )
                    }
                    Spacer(modifier = Modifier.height(6.dp))
                    Text("Política de aprobaciones de herramientas", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        listOf(
                            Triple("manual", "Manual (predeterminada · máxima seguridad)", "Pregunta antes de cada lectura, edición o comando."),
                            Triple("read_and_edit", "Lectura y edición segura", "Aprueba leer/editar archivos no sensibles dentro del proyecto; pregunta en comandos."),
                            Triple("auto_all", "Totalmente automática", "Ejecuta todas las herramientas sin preguntar (registrado en auditoría)."),
                        ).forEach { (policyKey, title, desc) ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        if (policyKey == "auto_all" && currentPolicy != "auto_all") {
                                            showAutoAllConfirmDialog = true
                                        } else {
                                            onUpdateApprovalPolicy(policyKey)
                                        }
                                    }
                                    .padding(vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                RadioButton(
                                    selected = currentPolicy == policyKey,
                                    onClick = {
                                        if (policyKey == "auto_all" && currentPolicy != "auto_all") {
                                            showAutoAllConfirmDialog = true
                                        } else {
                                            onUpdateApprovalPolicy(policyKey)
                                        }
                                    },
                                )
                                Column {
                                    Text(title, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                                    Text(desc, fontSize = 11.sp, color = NexusColors.TextMuted)
                                }
                            }
                        }
                    }

                    // Sección Conexión y Perfiles de Transporte (Fase 9: Cloudflare + Tailscale respaldo)
                    Spacer(modifier = Modifier.height(10.dp))
                    Text("Conexión remota y transporte (Cloudflare / Tailscale)", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = NexusColors.ElectricBlue)
                    Text(
                        text = "Transporte activo: ${state.activeTransport.labelEs}" +
                            (state.bridgeStatus?.transportDetected?.let { " · Verificado por servidor: $it" } ?: "") +
                            (state.lastLatencyMs?.let { " · Latencia: ${it} ms" } ?: ""),
                        fontSize = 11.5.sp,
                        color = NexusColors.TextPrimary,
                    )
                    Text(
                        text = "Última conexión correcta: ${state.lastSuccessfulConnectionAt ?: "Sin verificar"} · " +
                            "Credenciales: ${if (state.hasStoredToken) "Protegidas en Keystore" else "Sin configurar"}",
                        fontSize = 11.sp,
                        color = NexusColors.TextMuted,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(
                            selected = state.activeTransport == BridgeTransportKind.CLOUDFLARE,
                            onClick = { onSwitchTransport(BridgeTransportKind.CLOUDFLARE) },
                            label = { Text("Cloudflare") },
                        )
                        FilterChip(
                            selected = state.activeTransport == BridgeTransportKind.TAILSCALE,
                            onClick = { onSwitchTransport(BridgeTransportKind.TAILSCALE) },
                            label = { Text("Tailscale (respaldo)") },
                        )
                    }
                    OutlinedTextField(
                        value = cfUrlInput,
                        onValueChange = { cfUrlInput = it },
                        label = { Text("URL HTTPS Cloudflare Tunnel (ej. https://nexus.tudominio.com)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = cfClientIdInput,
                        onValueChange = { cfClientIdInput = it },
                        label = { Text("CF-Access-Client-Id (Service Token individual)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = cfClientSecretInput,
                        onValueChange = { cfClientSecretInput = it },
                        label = { Text(if (state.cloudflareProfile.hasCfAccessSecret) "CF-Access-Client-Secret (guardado · dejar vacío para mantener)" else "CF-Access-Client-Secret") },
                        visualTransformation = PasswordVisualTransformation(),
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = cfTokenInput,
                        onValueChange = { cfTokenInput = it },
                        label = { Text(if (state.cloudflareProfile.hasToken) "Token de dispositivo Bridge (guardado)" else "Token de dispositivo Bridge") },
                        visualTransformation = PasswordVisualTransformation(),
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = {
                                onSaveTransportProfile(
                                    BridgeTransportKind.CLOUDFLARE,
                                    cfUrlInput,
                                    cfTokenInput,
                                    cfClientIdInput,
                                    cfClientSecretInput,
                                )
                                cfTokenInput = ""
                                cfClientSecretInput = ""
                            },
                            colors = ButtonDefaults.buttonColors(containerColor = NexusColors.VioletPrimary),
                            shape = RoundedCornerShape(10.dp),
                        ) { Text("Guardar Cloudflare", fontSize = 12.sp) }
                        OutlinedButton(
                            onClick = { showProvisionDialog = true },
                            shape = RoundedCornerShape(10.dp),
                        ) { Text("Aprovisionar dispositivo", fontSize = 12.sp) }
                    }

                    if (showProvisionDialog) {
                        AlertDialog(
                            onDismissRequest = { showProvisionDialog = false },
                            containerColor = NexusColors.SurfaceDark,
                            title = { Text("Aprovisionar dispositivo (código único)") },
                            text = {
                                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Text(
                                        "Pega el código de un solo uso (caduca en 5 min) generado por Nexus IA Bridge para obtener un token revocable individual.",
                                        fontSize = 12.sp,
                                        color = NexusColors.TextMuted,
                                    )
                                    OutlinedTextField(
                                        value = provisionDeviceNameInput,
                                        onValueChange = { provisionDeviceNameInput = it },
                                        label = { Text("Nombre del dispositivo") },
                                        singleLine = true,
                                        modifier = Modifier.fillMaxWidth(),
                                    )
                                    OutlinedTextField(
                                        value = provisionCodeInput,
                                        onValueChange = { provisionCodeInput = it },
                                        label = { Text("Código de aprovisionamiento") },
                                        singleLine = true,
                                        modifier = Modifier.fillMaxWidth(),
                                    )
                                }
                            },
                            confirmButton = {
                                TextButton(onClick = {
                                    val targetUrl = if (state.activeTransport == BridgeTransportKind.CLOUDFLARE) {
                                        cfUrlInput.ifBlank { state.serverUrl }
                                    } else {
                                        state.serverUrl
                                    }
                                    onProvisionDevice(
                                        state.activeTransport,
                                        targetUrl,
                                        provisionCodeInput,
                                        cfClientIdInput,
                                        cfClientSecretInput,
                                        provisionDeviceNameInput,
                                    )
                                    provisionCodeInput = ""
                                    showProvisionDialog = false
                                }) {
                                    Text("Canjear código", color = NexusColors.ElectricBlue, fontWeight = FontWeight.Bold)
                                }
                            },
                            dismissButton = {
                                TextButton(onClick = { showProvisionDialog = false }) { Text("Cancelar") }
                            },
                        )
                    }

                    // Cuotas oficiales reportadas por `agy usage`
                    if (caps.quotaSupported && caps.quotas.isNotEmpty()) {
                        Spacer(modifier = Modifier.height(4.dp))
                        Text("Cuotas oficiales de cuenta (agy usage)", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                        caps.quotas.forEach { q ->
                            Text(
                                text = "• ${q.group} · ${q.window}: ${q.remainingPercent} restante",
                                style = MaterialTheme.typography.labelMedium,
                                color = NexusColors.TextPrimary,
                            )
                        }
                    }
                }
            }
        }

        // 3. Sección Voz y audio (Fase 6)
        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(18.dp),
            colors = CardDefaults.cardColors(containerColor = NexusColors.SurfaceDark),
            border = BorderStroke(1.dp, NexusColors.BorderSubtle),
        ) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("Voz y audio", style = MaterialTheme.typography.titleMedium)

                val offlineDot = when (vState.offlineStatus) {
                    OfflineRecognitionStatus.AVAILABLE_ON_DEVICE -> NexusColors.SuccessGreen
                    OfflineRecognitionStatus.CLOUD_OR_EXTERNAL_PROVIDER -> NexusColors.WarningAmber
                    OfflineRecognitionStatus.UNAVAILABLE -> NexusColors.DangerRed
                    OfflineRecognitionStatus.UNKNOWN -> NexusColors.TextMuted
                }
                StatusPill(label = vState.offlineStatus.labelEs, dotColor = offlineDot)
                Text(
                    text = "Privacidad: sin escucha permanente; el audio nunca se guarda ni se envía a Nexus IA Bridge.",
                    style = MaterialTheme.typography.labelMedium,
                )

                Box(modifier = Modifier.fillMaxWidth()) {
                    val currentLangLabel = SUPPORTED_LANGUAGES.firstOrNull { it.first == vSettings.languageTag }?.second
                        ?: vSettings.languageTag
                    OutlinedButton(
                        onClick = { langMenuOpen = true },
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(12.dp),
                        border = BorderStroke(1.dp, NexusColors.BorderSubtle),
                    ) {
                        Text("Idioma de reconocimiento: $currentLangLabel", color = NexusColors.TextPrimary)
                    }
                    DropdownMenu(expanded = langMenuOpen, onDismissRequest = { langMenuOpen = false }) {
                        SUPPORTED_LANGUAGES.forEach { (tag, label) ->
                            DropdownMenuItem(
                                text = { Text("$label ($tag)") },
                                onClick = {
                                    langMenuOpen = false
                                    onUpdateVoiceSettings { it.copy(languageTag = tag) }
                                },
                            )
                        }
                    }
                }

                Text("Modo de envío de instrucciones habladas", fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                VoiceSendMode.entries.forEach { mode ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onUpdateVoiceSettings { it.copy(sendMode = mode) } }
                            .padding(vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(
                            selected = vSettings.sendMode == mode,
                            onClick = { onUpdateVoiceSettings { it.copy(sendMode = mode) } },
                        )
                        Column {
                            Text(mode.labelEs, fontSize = 14.sp)
                            Text(
                                text = if (mode == VoiceSendMode.CONFIRMATION) {
                                    "Predeterminado: revisa y edita antes de enviar."
                                } else {
                                    "Opcional: envía al terminar de hablar. Las autorizaciones sensibles siguen siendo manuales."
                                },
                                style = MaterialTheme.typography.labelMedium,
                            )
                        }
                    }
                }

                SettingSwitchRow(
                    title = "Lectura automática de respuestas",
                    subtitle = "Reproduce por voz las respuestas completadas omitiendo código largo y URLs.",
                    checked = vSettings.autoSpeakResponses,
                    onCheckedChange = { enabled -> onUpdateVoiceSettings { it.copy(autoSpeakResponses = enabled) } },
                )

                Box(modifier = Modifier.fillMaxWidth()) {
                    val selectedVoiceLabel = vState.availableVoices
                        .firstOrNull { it.name == vSettings.selectedVoiceName }?.displayLabel
                        ?: "Voz predeterminada de Android (${vSettings.languageTag})"
                    OutlinedButton(
                        onClick = { voiceMenuOpen = true },
                        enabled = vState.availableVoices.isNotEmpty(),
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(12.dp),
                        border = BorderStroke(1.dp, NexusColors.BorderSubtle),
                    ) {
                        Text("Voz TTS: $selectedVoiceLabel", color = NexusColors.TextPrimary, maxLines = 1)
                    }
                    DropdownMenu(expanded = voiceMenuOpen, onDismissRequest = { voiceMenuOpen = false }) {
                        DropdownMenuItem(
                            text = { Text("Predeterminada del sistema") },
                            onClick = {
                                voiceMenuOpen = false
                                onUpdateVoiceSettings { it.copy(selectedVoiceName = null) }
                            },
                        )
                        vState.availableVoices.forEach { voice ->
                            DropdownMenuItem(
                                text = { Text(voice.displayLabel) },
                                onClick = {
                                    voiceMenuOpen = false
                                    onUpdateVoiceSettings { it.copy(selectedVoiceName = voice.name) }
                                },
                            )
                        }
                    }
                }

                Column {
                    Text("Velocidad de lectura: ${String.format(Locale.US, "%.2fx", vSettings.speechRate)}", fontSize = 13.sp)
                    Slider(
                        value = vSettings.speechRate,
                        onValueChange = { rate -> onUpdateVoiceSettings { it.copy(speechRate = rate) } },
                        valueRange = 0.6f..1.8f,
                        colors = SliderDefaults.colors(
                            thumbColor = NexusColors.ElectricBlue,
                            activeTrackColor = NexusColors.VioletPrimary,
                        ),
                    )
                }

                Column {
                    Text("Tono de voz: ${String.format(Locale.US, "%.2f", vSettings.speechPitch)}", fontSize = 13.sp)
                    Slider(
                        value = vSettings.speechPitch,
                        onValueChange = { pitch -> onUpdateVoiceSettings { it.copy(speechPitch = pitch) } },
                        valueRange = 0.7f..1.5f,
                        colors = SliderDefaults.colors(
                            thumbColor = NexusColors.ElectricBlue,
                            activeTrackColor = NexusColors.VioletPrimary,
                        ),
                    )
                }

                SettingSwitchRow(
                    title = "Vibración háptica",
                    subtitle = "Respuesta táctil discreta al iniciar y terminar el dictado.",
                    checked = vSettings.hapticEnabled,
                    onCheckedChange = { enabled -> onUpdateVoiceSettings { it.copy(hapticEnabled = enabled) } },
                )

                SettingSwitchRow(
                    title = "Sonidos de inicio y finalización",
                    subtitle = "Tono suave al abrir y cerrar el reconocimiento de voz.",
                    checked = vSettings.soundFeedbackEnabled,
                    onCheckedChange = { enabled -> onUpdateVoiceSettings { it.copy(soundFeedbackEnabled = enabled) } },
                )

                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        onClick = { if (vState.isMicTestActive) onCancelMicTest() else onStartMicTest() },
                        modifier = Modifier.weight(1f).height(46.dp),
                        shape = RoundedCornerShape(12.dp),
                        border = BorderStroke(1.dp, NexusColors.ElectricBlue),
                    ) {
                        Text(
                            text = if (vState.isMicTestActive) "Cancelar mic" else "Probar micrófono",
                            color = NexusColors.ElectricBlue,
                            fontSize = 13.sp,
                        )
                    }
                    OutlinedButton(
                        onClick = { if (vState.isSpeaking) onStopTts() else onTestTts() },
                        modifier = Modifier.weight(1f).height(46.dp),
                        shape = RoundedCornerShape(12.dp),
                        border = BorderStroke(1.dp, NexusColors.VioletBright),
                    ) {
                        Text(
                            text = if (vState.isSpeaking) "Detener voz" else "Probar voz",
                            color = NexusColors.VioletBright,
                            fontSize = 13.sp,
                        )
                    }
                }

                if (vState.isMicTestActive) {
                    Text(
                        text = if (vState.partialTranscript.isNotBlank()) "Escuchando: “${vState.partialTranscript}”" else "Escuchando prueba local…",
                        color = NexusColors.ElectricBlue,
                        fontSize = 13.sp,
                    )
                } else if (!vState.micTestResult.isNullOrBlank()) {
                    Text("Resultado prueba micrófono: “${vState.micTestResult}”", color = NexusColors.SuccessGreen, fontSize = 13.sp)
                }
            }
        }

        // 4. Diccionario personal de voz (Fase 7)
        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(18.dp),
            colors = CardDefaults.cardColors(containerColor = NexusColors.SurfaceDark),
            border = BorderStroke(1.dp, NexusColors.BorderSubtle),
        ) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("Diccionario de voz (${state.dictionaryEntries.size})", style = MaterialTheme.typography.titleMedium)
                    IconButton(onClick = { showAddDictDialog = true }) {
                        Icon(Icons.Outlined.Add, contentDescription = "Añadir término", tint = NexusColors.ElectricBlue)
                    }
                }
                Text(
                    text = "Sugiere correcciones de términos técnicos y mejora el reconocimiento local; nunca modifica en silencio comandos sensibles.",
                    style = MaterialTheme.typography.labelMedium,
                )
                state.dictionaryEntries.forEach { entry ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "«${entry.spokenTerm}» → ${entry.canonicalTerm}",
                            modifier = Modifier.weight(1f),
                            fontSize = 13.sp,
                        )
                        IconButton(onClick = { onDeleteDictionaryEntry(entry.id) }, modifier = Modifier.size(30.dp)) {
                            Icon(Icons.Outlined.DeleteOutline, contentDescription = "Eliminar", tint = Color(0xFFFCA5A5), modifier = Modifier.size(18.dp))
                        }
                    }
                }
            }
        }

        // 5. Biblioteca local de plantillas de instrucciones (Fase 7)
        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(18.dp),
            colors = CardDefaults.cardColors(containerColor = NexusColors.SurfaceDark),
            border = BorderStroke(1.dp, NexusColors.BorderSubtle),
        ) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("Plantillas de instrucciones (${state.templates.size})", style = MaterialTheme.typography.titleMedium)
                    IconButton(onClick = { showAddTemplateDialog = true }) {
                        Icon(Icons.Outlined.Add, contentDescription = "Añadir plantilla", tint = NexusColors.ElectricBlue)
                    }
                }
                state.templates.forEach { tpl ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(tpl.title, fontWeight = FontWeight.Medium, fontSize = 13.sp)
                            Text(tpl.prompt, style = MaterialTheme.typography.labelMedium, maxLines = 1)
                        }
                        IconButton(onClick = { onToggleTemplateFavorite(tpl.id) }, modifier = Modifier.size(30.dp)) {
                            Icon(
                                imageVector = if (tpl.favorite) Icons.Outlined.Star else Icons.Outlined.StarBorder,
                                contentDescription = "Favorita",
                                tint = if (tpl.favorite) NexusColors.WarningAmber else NexusColors.TextMuted,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                        IconButton(onClick = { onDeleteTemplate(tpl.id) }, modifier = Modifier.size(30.dp)) {
                            Icon(Icons.Outlined.DeleteOutline, contentDescription = "Eliminar", tint = Color(0xFFFCA5A5), modifier = Modifier.size(18.dp))
                        }
                    }
                }
            }
        }

        // 6. Modo de batería / monitorización y Diagnóstico exportable (Fase 11C)
        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(18.dp),
            colors = CardDefaults.cardColors(containerColor = NexusColors.SurfaceDark),
            border = BorderStroke(1.dp, NexusColors.BorderSubtle),
        ) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Batería y monitorización en segundo plano", style = MaterialTheme.typography.titleMedium)
                val currentMode = state.notificationPreferences.monitoringMode
                BatteryMonitoringMode.entries.forEach { mode ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onUpdateMonitoringMode(mode) }
                            .padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(
                            selected = currentMode == mode,
                            onClick = { onUpdateMonitoringMode(mode) },
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(mode.labelEs, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                            Text(mode.impactEs, style = MaterialTheme.typography.labelMedium)
                        }
                    }
                }
            }
        }

        val diagItems = remember(state) {
            DiagnosticsReportBuilder.buildItems(state, BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE)
        }
        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(18.dp),
            colors = CardDefaults.cardColors(containerColor = NexusColors.SurfaceDark),
            border = BorderStroke(1.dp, NexusColors.BorderSubtle),
        ) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { showDiagnosticsDetails = !showDiagnosticsDetails },
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Diagnóstico y mantenimiento", style = MaterialTheme.typography.titleMedium)
                        Text(
                            text = "Estados confirmados e informe exportable sin secretos.",
                            style = MaterialTheme.typography.labelMedium,
                        )
                    }
                    Text(
                        text = if (showDiagnosticsDetails) "Ocultar ▴" else "Abrir ▾",
                        fontSize = 12.sp,
                        color = NexusColors.ElectricBlue,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
                AnimatedVisibility(visible = showDiagnosticsDetails) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        diagItems.forEach { item ->
                            val prefix = if (item.confirmed) "✓" else "?"
                            Text(
                                text = "$prefix ${item.label}: ${item.value}",
                                fontSize = 12.sp,
                                color = if (item.confirmed) NexusColors.TextPrimary else NexusColors.WarningAmber,
                            )
                        }
                        OutlinedButton(
                            onClick = {
                                val report = DiagnosticsReportBuilder.buildExportableReport(
                                    state = state,
                                    appVersion = BuildConfig.VERSION_NAME,
                                    versionCode = BuildConfig.VERSION_CODE,
                                )
                                val share = Intent(Intent.ACTION_SEND).apply {
                                    type = "text/plain"
                                    putExtra(Intent.EXTRA_SUBJECT, "Diagnóstico Nexus IA (sin secretos)")
                                    putExtra(Intent.EXTRA_TEXT, report)
                                }
                                runCatching {
                                    androidContext.startActivity(Intent.createChooser(share, "Exportar informe de diagnóstico"))
                                }
                            },
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(46.dp),
                            border = BorderStroke(1.dp, NexusColors.ElectricBlue),
                            shape = RoundedCornerShape(12.dp),
                        ) {
                            Text("Exportar informe de diagnóstico (sin secretos)", color = NexusColors.ElectricBlue)
                        }
                    }
                }
            }
        }

        // 7. Estado real del servicio y seguridad
        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(18.dp),
            colors = CardDefaults.cardColors(containerColor = NexusColors.SurfaceDark),
            border = BorderStroke(1.dp, NexusColors.BorderSubtle),
        ) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Aplicación y seguridad", style = MaterialTheme.typography.titleMedium)
                Text(
                    text = "Nexus IA Mobile v${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE}) · com.nexusia.mobile",
                    style = MaterialTheme.typography.labelMedium,
                )
                state.bridgeStatus?.let { st ->
                    Text(
                        text = "Bridge v${st.version} · Backend ${st.backendName} · seq ${state.lastEventSeq}",
                        style = MaterialTheme.typography.labelMedium,
                    )
                }
                OutlinedButton(
                    onClick = { showLicensesDialog = true },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(46.dp),
                    border = BorderStroke(1.dp, NexusColors.ElectricBlue),
                    shape = RoundedCornerShape(12.dp),
                ) {
                    Text("Acerca de / Licencias de código abierto", color = NexusColors.ElectricBlue)
                }
                OutlinedButton(
                    onClick = { showDeleteDialog = true },
                    enabled = state.hasStoredToken || state.serverUrl.isNotBlank(),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp),
                    border = BorderStroke(1.5.dp, NexusColors.DangerRed),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = Color(0xFFFCA5A5)),
                    shape = RoundedCornerShape(12.dp),
                ) {
                    Text("Eliminar credenciales almacenadas", fontWeight = FontWeight.Bold)
                }
            }
        }
    }
}

@Composable
private fun SettingSwitchRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 10.dp)) {
            Text(title, fontSize = 14.sp, fontWeight = FontWeight.Medium)
            Text(subtitle, style = MaterialTheme.typography.labelMedium)
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}
