package com.nexusia.mobile

import com.nexusia.mobile.data.model.BridgeFailure
import com.nexusia.mobile.data.network.BridgeRestClient
import com.nexusia.mobile.data.security.CredentialStore
import com.nexusia.mobile.data.security.StoredSessionState
import com.nexusia.mobile.ui.viewmodel.NexusViewModel
import com.nexusia.mobile.voice.VoiceInteractionPhase
import com.nexusia.mobile.voice.VoiceSendMode
import com.nexusia.mobile.voice.VoiceSettings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

private class InMemoryCredentialStore(
    private var state: StoredSessionState = StoredSessionState(),
    private var token: String? = null,
) : CredentialStore {
    override fun loadState(): StoredSessionState = state
    override fun readToken(): String? = token
    override fun saveServerAndToken(httpsUrl: String, rawToken: String?) {
        if (!rawToken.isNullOrBlank()) token = rawToken
        state = state.copy(serverUrl = httpsUrl, hasToken = !token.isNullOrBlank())
    }
    override fun saveSelection(projectId: String?, conversationId: String?) {
        state = state.copy(selectedProjectId = projectId, activeConversationId = conversationId)
    }
    override fun saveLastEventSeq(seq: Long) {
        if (seq > state.lastEventSeq) state = state.copy(lastEventSeq = seq)
    }
    override fun savePendingInstruction(text: String, clientRequestId: String?) {
        state = state.copy(pendingInstructionText = text, pendingClientRequestId = clientRequestId)
    }
    override fun clearPendingInstruction() {
        state = state.copy(pendingInstructionText = "", pendingClientRequestId = null)
    }
    override fun clearAllCredentials() {
        state = StoredSessionState()
        token = null
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
class NexusViewModelTest {
    private val dispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun awaitCondition(timeoutMs: Long = 3000L, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            dispatcher.scheduler.runCurrent()
            if (condition()) return
            Thread.sleep(10)
        }
        dispatcher.scheduler.runCurrent()
    }

    @Test
    fun rejectsHttpUrlAndShortTokenInSettings() = runTest {
        val store = InMemoryCredentialStore()
        val vm = NexusViewModel(credentialStore = store)

        vm.saveAndTestSettings("http://100.120.112.46:8765", "token_muy_largo_de_prueba_123456789012")
        advanceUntilIdle()
        assertTrue(vm.uiState.value.lastError is BridgeFailure.ConfigurationError)
        assertFalse(vm.uiState.value.isConfigured)

        vm.saveAndTestSettings("https://desktop.tailnet.ts.net", "corto")
        advanceUntilIdle()
        assertTrue(vm.uiState.value.lastError is BridgeFailure.ConfigurationError)
    }

    @Test
    fun clearCredentialsWipesAllSessionAndStopsActiveVoice() = runTest {
        val stt = FakeSpeechEngine()
        val tts = FakeTtsEngine()
        val store = InMemoryCredentialStore(
            state = StoredSessionState(
                serverUrl = "https://desktop.tailnet.ts.net",
                hasToken = true,
                selectedProjectId = "sandbox-pruebas",
                activeConversationId = "conv-1",
                lastEventSeq = 42L,
            ),
            token = null, // Sin token -> no conecta automáticamente en init
        )
        val vm = NexusViewModel(
            credentialStore = store,
            speechEngine = stt,
            ttsEngine = tts,
            voiceSettingsStore = FakeVoiceSettingsStore(),
        )
        assertEquals(42L, vm.uiState.value.lastEventSeq)

        vm.updateMicPermission(true)
        vm.startVoiceInput()
        advanceUntilIdle()
        assertTrue(vm.uiState.value.voiceState.isListening)

        vm.clearCredentials()
        advanceUntilIdle()
        assertEquals("", vm.uiState.value.serverUrl)
        assertFalse(vm.uiState.value.hasStoredToken)
        assertNull(vm.uiState.value.selectedProjectId)
        assertEquals(0L, vm.uiState.value.lastEventSeq)
        assertFalse(vm.uiState.value.voiceState.isListening)
        assertEquals(1, stt.cancelCount)
    }

    @Test
    fun voiceConfirmationModeSendsVoiceSourceAndReusesClientRequestIdOnRetry() = runTest {
        val server = MockWebServer()
        server.start()
        try {
            val baseUrl = server.url("").toString().trimEnd('/')
            val stt = FakeSpeechEngine()
            val tts = FakeTtsEngine()
            val store = InMemoryCredentialStore(
                state = StoredSessionState(
                    serverUrl = baseUrl,
                    hasToken = true,
                    selectedProjectId = "sandbox-pruebas",
                    activeConversationId = "conv-voice-1",
                ),
                token = null, // Se asigna después de init para evitar llamadas automáticas de connectAndSync
            )
            val vm = NexusViewModel(
                credentialStore = store,
                restClient = BridgeRestClient(),
                speechEngine = stt,
                ttsEngine = tts,
                voiceSettingsStore = FakeVoiceSettingsStore(VoiceSettings(sendMode = VoiceSendMode.CONFIRMATION)),
            )
            store.saveServerAndToken(baseUrl, "nexus_mobile_unit_test_token_0123456789abcdef")

            // 1. Dictado en modo confirmación: rellena borrador con input_source="voice" sin enviar aún
            vm.updateMicPermission(true)
            vm.startVoiceInput()
            stt.activeCallbacks?.onFinalTranscript("Comprueba los archivos del sandbox")
            advanceUntilIdle()

            assertEquals("Comprueba los archivos del sandbox", vm.uiState.value.instructionDraft)
            assertEquals("voice", vm.uiState.value.instructionInputSource)
            assertEquals(VoiceInteractionPhase.RECOGNIZED, vm.uiState.value.voiceState.phase)
            assertEquals(0, server.requestCount)

            // 2. El usuario edita ligeramente el texto y envía -> primer intento falla con 500
            vm.onInstructionDraftChanged("Comprueba los archivos del sandbox ahora")
            server.enqueue(MockResponse().setResponseCode(500).setBody("""{"detail":"Error temporal"}"""))
            vm.sendInstruction()
            dispatcher.scheduler.runCurrent()
            val firstReq = server.takeRequest()
            awaitCondition { !vm.uiState.value.isSendingInstruction && vm.uiState.value.lastError != null }

            val firstBody = firstReq.body.readUtf8()
            assertTrue(firstBody.contains("\"input_source\":\"voice\""))
            val savedRequestId = vm.uiState.value.pendingClientRequestId
            assertNotNull(savedRequestId)
            assertTrue(firstBody.contains(savedRequestId!!))

            // 3. Reintento sin duplicar: reutiliza exactamente el mismo client_request_id
            server.enqueue(
                MockResponse().setResponseCode(202).setBody(
                    """{"job":{"id":"job-v1","conversation_id":"conv-voice-1","project_id":"sandbox-pruebas","status":"queued","instruction_text":"Comprueba los archivos del sandbox ahora"},"deduplicated":true}"""
                )
            )
            server.enqueue(MockResponse().setResponseCode(200).setBody("""[]"""))
            server.enqueue(MockResponse().setResponseCode(200).setBody("""{"max_concurrent_jobs":2,"active_jobs_count":0,"queued_jobs":[]}"""))
            server.enqueue(
                MockResponse().setResponseCode(200).setBody(
                    """{"conversation":{"id":"conv-voice-1","project_id":"sandbox-pruebas","title":"Voz"},"messages":[],"pending_approvals":[],"latest_event_seq":1}"""
                )
            )

            vm.sendInstruction()
            dispatcher.scheduler.runCurrent()
            val retryReq = server.takeRequest()
            awaitCondition {
                !vm.uiState.value.isSendingInstruction &&
                    vm.uiState.value.pendingClientRequestId == null &&
                    server.requestCount >= 5
            }
            dispatcher.scheduler.runCurrent()

            val retryBody = retryReq.body.readUtf8()
            assertTrue(retryBody.contains(savedRequestId))
            assertTrue(retryBody.contains("\"input_source\":\"voice\""))
            assertNull(vm.uiState.value.pendingClientRequestId)
            assertEquals("", vm.uiState.value.instructionDraft)
            assertEquals("text", vm.uiState.value.instructionInputSource)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun directSendModeSendsImmediatelyWithVoiceSourceAndBackgroundStopsMic() = runTest {
        val server = MockWebServer()
        server.start()
        try {
            val baseUrl = server.url("").toString().trimEnd('/')
            val stt = FakeSpeechEngine()
            val tts = FakeTtsEngine()
            val store = InMemoryCredentialStore(
                state = StoredSessionState(
                    serverUrl = baseUrl,
                    hasToken = true,
                    selectedProjectId = "sandbox-pruebas",
                    activeConversationId = "conv-direct-1",
                ),
                token = null,
            )
            val vm = NexusViewModel(
                credentialStore = store,
                restClient = BridgeRestClient(),
                speechEngine = stt,
                ttsEngine = tts,
                voiceSettingsStore = FakeVoiceSettingsStore(VoiceSettings(sendMode = VoiceSendMode.DIRECT_SEND)),
            )
            store.saveServerAndToken(baseUrl, "nexus_mobile_unit_test_token_0123456789abcdef")

            server.enqueue(
                MockResponse().setResponseCode(202).setBody(
                    """{"job":{"id":"job-d1","conversation_id":"conv-direct-1","project_id":"sandbox-pruebas","status":"queued","instruction_text":"Hola Antigravity"},"deduplicated":false}"""
                )
            )
            server.enqueue(MockResponse().setResponseCode(200).setBody("""[]"""))
            server.enqueue(MockResponse().setResponseCode(200).setBody("""{"max_concurrent_jobs":2,"active_jobs_count":0,"queued_jobs":[]}"""))
            server.enqueue(
                MockResponse().setResponseCode(200).setBody(
                    """{"conversation":{"id":"conv-direct-1","project_id":"sandbox-pruebas","title":"Directo"},"messages":[],"pending_approvals":[],"latest_event_seq":2}"""
                )
            )

            vm.updateMicPermission(true)
            vm.startVoiceInput()
            stt.activeCallbacks?.onFinalTranscript("Hola Antigravity")
            dispatcher.scheduler.runCurrent()
            val req = server.takeRequest()
            awaitCondition {
                !vm.uiState.value.isSendingInstruction &&
                    vm.uiState.value.instructionDraft.isEmpty() &&
                    server.requestCount >= 4
            }
            dispatcher.scheduler.runCurrent()

            val body = req.body.readUtf8()
            assertTrue(body.contains("\"input_source\":\"voice\""))
            assertTrue(body.contains("Hola Antigravity"))
            assertEquals("", vm.uiState.value.instructionDraft)

            // Verificar que pasar la app a segundo plano detiene inmediatamente un dictado activo
            vm.startVoiceInput()
            advanceUntilIdle()
            assertTrue(vm.uiState.value.voiceState.isListening)
            vm.onAppBackgrounded()
            advanceUntilIdle()
            assertFalse(vm.uiState.value.voiceState.isListening)
        } finally {
            server.shutdown()
        }
    }
}
