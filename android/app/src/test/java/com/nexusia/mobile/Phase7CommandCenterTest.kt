package com.nexusia.mobile

import com.nexusia.mobile.data.model.BridgeFailure
import com.nexusia.mobile.data.model.BridgeStatusDto
import com.nexusia.mobile.data.model.NetworkFailureKind
import com.nexusia.mobile.data.network.ConnectivityDiagnostics
import com.nexusia.mobile.data.network.ConnectivityIssueKind
import com.nexusia.mobile.data.network.DeviceNetworkSnapshot
import com.nexusia.mobile.data.network.WsConnectionState
import com.nexusia.mobile.data.security.CredentialStore
import com.nexusia.mobile.data.security.StoredSessionState
import com.nexusia.mobile.data.templates.InMemoryInstructionTemplateStore
import com.nexusia.mobile.ui.viewmodel.NexusViewModel
import com.nexusia.mobile.voice.AppVoiceCommand
import com.nexusia.mobile.voice.InMemoryVoiceDictionaryStore
import com.nexusia.mobile.voice.VoiceCommandParser
import com.nexusia.mobile.voice.VoiceDictionaryEngine
import com.nexusia.mobile.voice.VoiceDictionaryEntry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

private class EmptyCredStore : CredentialStore {
    private var state = StoredSessionState()
    override fun loadState(): StoredSessionState = state
    override fun readToken(): String? = null
    override fun saveServerAndToken(httpsUrl: String, rawToken: String?) = Unit
    override fun saveSelection(projectId: String?, conversationId: String?) = Unit
    override fun saveLastEventSeq(seq: Long) = Unit
    override fun savePendingInstruction(text: String, clientRequestId: String?) = Unit
    override fun clearPendingInstruction() = Unit
    override fun clearAllCredentials() = Unit
}

@OptIn(ExperimentalCoroutinesApi::class)
class Phase7CommandCenterTest {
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
    fun parsesNexusPrefixAppCommandsAndIgnoresNormalPrompts() {
        assertEquals(
            AppVoiceCommand.SelectProject("sandbox secundario"),
            VoiceCommandParser.parse("Nexus, selecciona el proyecto Sandbox Secundario"),
        )
        assertEquals(
            AppVoiceCommand.SelectProject("principal"),
            VoiceCommandParser.parse("Nexus cambia al proyecto principal"),
        )
        assertEquals(
            AppVoiceCommand.OpenLastConversation,
            VoiceCommandParser.parse("Nexus, abre la última conversación"),
        )
        assertTrue(VoiceCommandParser.parse("Nexus, crea una conversación nueva") is AppVoiceCommand.CreateNewConversation)
        assertEquals(
            AppVoiceCommand.ListActiveJobs,
            VoiceCommandParser.parse("Nexus, dime qué trabajos están activos"),
        )
        assertEquals(
            AppVoiceCommand.ReadLastResponse,
            VoiceCommandParser.parse("Nexus, lee la última respuesta"),
        )
        assertEquals(
            AppVoiceCommand.ShowPendingApprovals,
            VoiceCommandParser.parse("Nexus, muestra las autorizaciones pendientes"),
        )
        assertEquals(
            AppVoiceCommand.OpenSettings,
            VoiceCommandParser.parse("Nexus, abre la configuración"),
        )

        // Prompt normal destinado a Antigravity (sin prefijo Nexus) -> null
        assertNull(VoiceCommandParser.parse("Revisa los errores del proyecto y dime qué pasa"))
    }

    @Test
    fun destructiveOrSensitiveVoiceCommandsAlwaysRequireManualConfirmation() {
        val approve = VoiceCommandParser.parse("Nexus, autoriza el comando pendiente")
        assertTrue(approve is AppVoiceCommand.RequiresManualConfirmation)

        val cancel = VoiceCommandParser.parse("Nexus, cancela el trabajo actual")
        assertTrue(cancel is AppVoiceCommand.RequiresManualConfirmation)

        val delete = VoiceCommandParser.parse("Nexus, elimina esta conversación")
        assertTrue(delete is AppVoiceCommand.RequiresManualConfirmation)
    }

    @Test
    fun voiceDictionarySuggestsCorrectionsWithoutSilentModification() {
        val entries = listOf(
            VoiceDictionaryEntry(id = "1", spokenTerm = "room command", canonicalTerm = "run_command"),
            VoiceDictionaryEntry(id = "2", spokenTerm = "tail eskeil", canonicalTerm = "Tailscale"),
        )
        val sug = VoiceDictionaryEngine.buildSuggestion("ejecuta con room command y tail eskeil", entries)
        assertNotNull(sug)
        assertEquals("ejecuta con run_command y Tailscale", sug!!.suggestedText)
        assertTrue(sug.containsSensitiveTokens)
        assertEquals(2, sug.matchedRules.size)

        // Sin coincidencias -> null
        assertNull(VoiceDictionaryEngine.buildSuggestion("hola mundo", entries))
    }

    @Test
    fun connectivityDiagnosticsDistinguishesAllSixFailureStates() {
        // 1. Sin Internet
        val noNet = ConnectivityDiagnostics.diagnose(
            isConfigured = true,
            network = DeviceNetworkSnapshot(hasInternet = false, hasValidatedInternet = false, hasActiveVpn = false),
            wsState = WsConnectionState.Disconnected,
            bridgeStatus = null,
            lastError = null,
        )
        assertEquals(ConnectivityIssueKind.NO_INTERNET, noNet.kind)

        // 2. Tailscale desconectado (Internet OK, sin VPN / DNS falla)
        val noTs = ConnectivityDiagnostics.diagnose(
            isConfigured = true,
            network = DeviceNetworkSnapshot(hasInternet = true, hasValidatedInternet = true, hasActiveVpn = false),
            wsState = WsConnectionState.Reconnecting(attempt = 1, delaySeconds = 5),
            bridgeStatus = null,
            lastError = BridgeFailure.NetworkError("DNS", NetworkFailureKind.DNS_UNRESOLVED),
        )
        assertEquals(ConnectivityIssueKind.TAILSCALE_DISCONNECTED, noTs.kind)

        // 3. Windows inaccesible (VPN activa pero timeout)
        val winDown = ConnectivityDiagnostics.diagnose(
            isConfigured = true,
            network = DeviceNetworkSnapshot(hasInternet = true, hasValidatedInternet = true, hasActiveVpn = true),
            wsState = WsConnectionState.Reconnecting(attempt = 1, delaySeconds = 5),
            bridgeStatus = null,
            lastError = BridgeFailure.NetworkError("Timeout", NetworkFailureKind.TIMEOUT_OR_UNREACHABLE),
        )
        assertEquals(ConnectivityIssueKind.WINDOWS_UNREACHABLE, winDown.kind)

        // 4. Bridge detenido (HTTP 502)
        val bridgeDown = ConnectivityDiagnostics.diagnose(
            isConfigured = true,
            network = DeviceNetworkSnapshot(hasInternet = true, hasValidatedInternet = true, hasActiveVpn = true),
            wsState = WsConnectionState.Disconnected,
            bridgeStatus = null,
            lastError = BridgeFailure.BridgeStoppedError("502"),
        )
        assertEquals(ConnectivityIssueKind.BRIDGE_STOPPED, bridgeDown.kind)

        // 5. Antigravity no disponible
        val agyDown = ConnectivityDiagnostics.diagnose(
            isConfigured = true,
            network = DeviceNetworkSnapshot(hasInternet = true, hasValidatedInternet = true, hasActiveVpn = true),
            wsState = WsConnectionState.Connected,
            bridgeStatus = BridgeStatusDto(antigravityConnected = false, antigravityDetail = "Sin sesión"),
            lastError = null,
        )
        assertEquals(ConnectivityIssueKind.ANTIGRAVITY_UNAVAILABLE, agyDown.kind)

        // 6. Credenciales incorrectas
        val badAuth = ConnectivityDiagnostics.diagnose(
            isConfigured = true,
            network = DeviceNetworkSnapshot(hasInternet = true, hasValidatedInternet = true, hasActiveVpn = true),
            wsState = WsConnectionState.AuthFailed,
            bridgeStatus = null,
            lastError = BridgeFailure.AuthError("Token inválido"),
        )
        assertEquals(ConnectivityIssueKind.INVALID_CREDENTIALS, badAuth.kind)
    }

    @Test
    fun templatesAndDictionaryLoadIntoEditableDraftWithoutAutoSending() = runTest {
        val stt = FakeSpeechEngine()
        val dictStore = InMemoryVoiceDictionaryStore()
        val tplStore = InMemoryInstructionTemplateStore()
        val vm = NexusViewModel(
            credentialStore = EmptyCredStore(),
            speechEngine = stt,
            ttsEngine = FakeTtsEngine(),
            voiceSettingsStore = FakeVoiceSettingsStore(),
            dictionaryStore = dictStore,
            templateStore = tplStore,
        )
        advanceUntilIdle()

        // 7 plantillas preinstaladas en español
        assertEquals(7, vm.uiState.value.templates.size)

        // Aplicar una plantilla solo la carga en el editor (nunca auto-envía)
        val tpl = vm.uiState.value.templates.first()
        vm.applyTemplateToDraft(tpl)
        assertEquals(tpl.prompt, vm.uiState.value.instructionDraft)
        assertFalse(vm.uiState.value.isSendingInstruction)

        // Dictado con término del diccionario: conserva original y ofrece sugerencia explícita
        vm.updateMicPermission(true)
        vm.startVoiceInput()
        stt.activeCallbacks?.onFinalTranscript("Usa room command para listar")
        advanceUntilIdle()

        assertEquals("Usa room command para listar", vm.uiState.value.instructionDraft)
        assertNotNull(vm.uiState.value.pendingDictionarySuggestion)
        assertEquals("Usa run_command para listar", vm.uiState.value.pendingDictionarySuggestion!!.suggestedText)

        // El usuario acepta la sugerencia explícitamente
        vm.applyDictionarySuggestion()
        assertEquals("Usa run_command para listar", vm.uiState.value.instructionDraft)
        assertNull(vm.uiState.value.pendingDictionarySuggestion)

        // Añadir y eliminar término personalizado + plantilla personalizada
        val initialDictCount = vm.uiState.value.dictionaryEntries.size
        vm.addDictionaryEntry("nexos", "Nexus IA")
        assertEquals(initialDictCount + 1, vm.uiState.value.dictionaryEntries.size)

        vm.addTemplate("Mi plantilla", "Comprueba dependencias")
        assertEquals(8, vm.uiState.value.templates.size)
    }
}
