package com.nexusia.mobile

import com.nexusia.mobile.voice.OfflineRecognitionStatus
import com.nexusia.mobile.voice.SpeechRecognitionCallbacks
import com.nexusia.mobile.voice.SpeechRecognitionEngine
import com.nexusia.mobile.voice.TextToSpeechEngine
import com.nexusia.mobile.voice.TtsCallbacks
import com.nexusia.mobile.voice.TtsVoiceInfo
import com.nexusia.mobile.voice.VoiceFeedbackPerformer
import com.nexusia.mobile.voice.VoiceInputController
import com.nexusia.mobile.voice.VoiceInteractionPhase
import com.nexusia.mobile.voice.VoiceSendMode
import com.nexusia.mobile.voice.VoiceSettings
import com.nexusia.mobile.voice.VoiceSettingsStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FakeSpeechEngine(
    var offlineStatus: OfflineRecognitionStatus = OfflineRecognitionStatus.AVAILABLE_ON_DEVICE,
) : SpeechRecognitionEngine {
    var activeCallbacks: SpeechRecognitionCallbacks? = null
    var lastLanguageTag: String? = null
    var lastPreferOffline: Boolean? = null
    var startCount: Int = 0
    var stopCount: Int = 0
    var cancelCount: Int = 0
    var destroyCount: Int = 0

    var lastBiasingStrings: List<String> = emptyList()

    override fun checkOfflineAvailability(): OfflineRecognitionStatus = offlineStatus

    override fun startListening(
        languageTag: String,
        preferOffline: Boolean,
        callbacks: SpeechRecognitionCallbacks,
        biasingStrings: List<String>,
    ) {
        startCount += 1
        lastLanguageTag = languageTag
        lastPreferOffline = preferOffline
        lastBiasingStrings = biasingStrings
        activeCallbacks = callbacks
        callbacks.onReadyForSpeech()
    }

    override fun stopListening() {
        stopCount += 1
    }

    override fun cancel() {
        cancelCount += 1
        activeCallbacks = null
    }

    override fun destroy() {
        destroyCount += 1
        activeCallbacks = null
    }
}

class FakeTtsEngine : TextToSpeechEngine {
    var callbacks: TtsCallbacks? = null
    var spokenTexts = mutableListOf<Pair<String, Long?>>()
    var lastAppliedSettings: VoiceSettings? = null
    var stopCount: Int = 0
    var shutdownCount: Int = 0

    override fun initialize(callbacks: TtsCallbacks) {
        this.callbacks = callbacks
        callbacks.onInitialized(
            ready = true,
            voices = listOf(
                TtsVoiceInfo("es-es-x-eed-local", "es-ES", isNetworkRequired = false),
            ),
        )
    }

    override fun applySettings(settings: VoiceSettings) {
        lastAppliedSettings = settings
    }

    override fun speak(text: String, settings: VoiceSettings, messageId: Long?) {
        spokenTexts.add(text to messageId)
        callbacks?.onSpeakStarted(messageId)
    }

    override fun stop() {
        stopCount += 1
    }

    override fun shutdown() {
        shutdownCount += 1
    }
}

class FakeVoiceSettingsStore(
    private var stored: VoiceSettings = VoiceSettings(),
) : VoiceSettingsStore {
    var saveCount: Int = 0
    override fun load(): VoiceSettings = stored
    override fun save(settings: VoiceSettings) {
        stored = settings
        saveCount += 1
    }
}

class RecordingFeedbackPerformer : VoiceFeedbackPerformer {
    var startFeedbackCount: Int = 0
    var stopFeedbackCount: Int = 0
    override fun onStartListening(settings: VoiceSettings) {
        startFeedbackCount += 1
    }

    override fun onStopListening(settings: VoiceSettings) {
        stopFeedbackCount += 1
    }
}

class VoiceInputControllerTest {

    @Test
    fun deniedMicPermissionBlocksStartAndSetsErrorState() {
        val stt = FakeSpeechEngine()
        val tts = FakeTtsEngine()
        val store = FakeVoiceSettingsStore()
        val controller = VoiceInputController(
            speechEngine = stt,
            ttsEngine = tts,
            settingsStore = store,
            onRecognizedForConfirmation = {},
            onDirectSendRequested = {},
        )

        // Permiso no concedido todavía
        controller.startVoiceInput()
        assertEquals(0, stt.startCount)
        assertEquals(VoiceInteractionPhase.ERROR, controller.state.value.phase)
        assertTrue(controller.state.value.permissionDeniedMessage.orEmpty().contains("RECORD_AUDIO"))

        // Denegación explícita del usuario
        controller.updateMicPermission(false, "Permiso denegado por el usuario.")
        assertFalse(controller.state.value.hasMicPermission)
        assertEquals("Permiso denegado por el usuario.", controller.state.value.permissionDeniedMessage)
    }

    @Test
    fun confirmationModePopulatesTranscriptWithoutAutoSendingAndSupportsRepeat() {
        val stt = FakeSpeechEngine()
        val tts = FakeTtsEngine()
        val store = FakeVoiceSettingsStore()
        val feedback = RecordingFeedbackPerformer()
        val confirmed = mutableListOf<String>()
        val directSent = mutableListOf<String>()

        val controller = VoiceInputController(
            speechEngine = stt,
            ttsEngine = tts,
            settingsStore = store,
            feedback = feedback,
            onRecognizedForConfirmation = { confirmed.add(it) },
            onDirectSendRequested = { directSent.add(it) },
        )
        controller.updateMicPermission(true)

        assertEquals(VoiceSendMode.CONFIRMATION, controller.state.value.settings.sendMode)
        controller.startVoiceInput()
        assertEquals(VoiceInteractionPhase.LISTENING, controller.state.value.phase)
        assertEquals("es-ES", stt.lastLanguageTag)
        assertEquals(true, stt.lastPreferOffline)
        assertEquals(1, feedback.startFeedbackCount)

        stt.activeCallbacks?.onPartialTranscript("revisa el estado")
        assertEquals("revisa el estado", controller.state.value.partialTranscript)

        stt.activeCallbacks?.onEndOfSpeech()
        assertEquals(VoiceInteractionPhase.PROCESSING_SPEECH, controller.state.value.phase)
        assertEquals(1, feedback.stopFeedbackCount)

        stt.activeCallbacks?.onFinalTranscript("Revisa el estado del servidor")
        assertEquals(VoiceInteractionPhase.RECOGNIZED, controller.state.value.phase)
        assertEquals(listOf("Revisa el estado del servidor"), confirmed)
        assertTrue(directSent.isEmpty())

        // Repetir última instrucción
        controller.clearRecognizedState()
        assertEquals(VoiceInteractionPhase.READY, controller.state.value.phase)
        val repeated = controller.repeatLastInstruction()
        assertEquals("Revisa el estado del servidor", repeated)
        assertEquals(2, confirmed.size)
        assertEquals(VoiceInteractionPhase.RECOGNIZED, controller.state.value.phase)
    }

    @Test
    fun directSendModeTriggersDirectCallbackOnlyWhenExplicitlyEnabled() {
        val stt = FakeSpeechEngine()
        val tts = FakeTtsEngine()
        val store = FakeVoiceSettingsStore()
        val confirmed = mutableListOf<String>()
        val directSent = mutableListOf<String>()

        val controller = VoiceInputController(
            speechEngine = stt,
            ttsEngine = tts,
            settingsStore = store,
            onRecognizedForConfirmation = { confirmed.add(it) },
            onDirectSendRequested = { directSent.add(it) },
        )
        controller.updateMicPermission(true)
        controller.updateSettings { it.copy(sendMode = VoiceSendMode.DIRECT_SEND) }

        controller.startVoiceInput()
        stt.activeCallbacks?.onFinalTranscript("Lista los archivos del sandbox")

        assertEquals(VoiceInteractionPhase.SENDING, controller.state.value.phase)
        assertEquals(listOf("Lista los archivos del sandbox"), directSent)
        assertTrue(confirmed.isEmpty())
    }

    @Test
    fun emptyTranscriptDoesNotSendAndShowsError() {
        val stt = FakeSpeechEngine()
        val tts = FakeTtsEngine()
        val store = FakeVoiceSettingsStore()
        var sendCalled = false

        val controller = VoiceInputController(
            speechEngine = stt,
            ttsEngine = tts,
            settingsStore = store,
            onRecognizedForConfirmation = { sendCalled = true },
            onDirectSendRequested = { sendCalled = true },
        )
        controller.updateMicPermission(true)
        controller.updateSettings { it.copy(sendMode = VoiceSendMode.DIRECT_SEND) }

        controller.startVoiceInput()
        stt.activeCallbacks?.onFinalTranscript("   ")

        assertFalse(sendCalled)
        assertEquals(VoiceInteractionPhase.ERROR, controller.state.value.phase)
        assertTrue(controller.state.value.voiceError.orEmpty().contains("vacía"))
    }

    @Test
    fun cancellationAndSpeechErrorResetListeningSafely() {
        val stt = FakeSpeechEngine()
        val tts = FakeTtsEngine()
        val store = FakeVoiceSettingsStore()
        val controller = VoiceInputController(
            speechEngine = stt,
            ttsEngine = tts,
            settingsStore = store,
            onRecognizedForConfirmation = {},
            onDirectSendRequested = {},
        )
        controller.updateMicPermission(true)

        // Cancelación manual durante dictado
        controller.startVoiceInput()
        stt.activeCallbacks?.onPartialTranscript("hola")
        controller.cancelListening()
        assertEquals(1, stt.cancelCount)
        assertFalse(controller.state.value.isListening)
        assertEquals("", controller.state.value.partialTranscript)
        assertEquals(VoiceInteractionPhase.READY, controller.state.value.phase)

        // Error del motor de reconocimiento
        controller.startVoiceInput()
        stt.activeCallbacks?.onError(2, "Sin conexión para el motor de voz externo.")
        assertFalse(controller.state.value.isListening)
        assertEquals(VoiceInteractionPhase.ERROR, controller.state.value.phase)
        assertEquals("Sin conexión para el motor de voz externo.", controller.state.value.voiceError)
    }

    @Test
    fun antiFeedbackInterlockStopsTtsBeforeMicAndSuppressesAutoTtsWhileListening() {
        val stt = FakeSpeechEngine()
        val tts = FakeTtsEngine()
        val store = FakeVoiceSettingsStore(VoiceSettings(autoSpeakResponses = true))
        val controller = VoiceInputController(
            speechEngine = stt,
            ttsEngine = tts,
            settingsStore = store,
            onRecognizedForConfirmation = {},
            onDirectSendRequested = {},
        )
        controller.updateMicPermission(true)

        // 1. Iniciar TTS y luego pulsar micrófono -> TTS debe detenerse antes de abrir el micro
        controller.speakMessage("Respuesta larga de Antigravity", messageId = 10L)
        assertTrue(controller.state.value.isSpeaking)
        assertEquals(VoiceInteractionPhase.SPEAKING, controller.state.value.phase)

        controller.startVoiceInput()
        assertEquals(1, tts.stopCount)
        assertFalse(controller.state.value.isSpeaking)
        assertTrue(controller.state.value.isListening)

        // 2. Mientras el micro escucha, autoSpeakResponses NO debe dispararse
        val countBefore = tts.spokenTexts.size
        controller.speakResponseIfAutoEnabled("Otra respuesta mientras hablo", messageId = 11L)
        assertEquals(countBefore, tts.spokenTexts.size)
    }

    @Test
    fun audioInterruptionStopsSpeakingStateCleanly() {
        val stt = FakeSpeechEngine()
        val tts = FakeTtsEngine()
        val store = FakeVoiceSettingsStore()
        val controller = VoiceInputController(
            speechEngine = stt,
            ttsEngine = tts,
            settingsStore = store,
            onRecognizedForConfirmation = {},
            onDirectSendRequested = {},
        )

        controller.speakMessage("Leyendo informe", messageId = 5L)
        assertTrue(controller.state.value.isSpeaking)
        assertEquals(VoiceInteractionPhase.SPEAKING, controller.state.value.phase)

        // Simular pérdida de AudioFocus (llamada entrante o cambio de audio)
        tts.callbacks?.onAudioInterrupted()
        assertFalse(controller.state.value.isSpeaking)
        assertNull(controller.state.value.speakingMessageId)
        assertEquals(VoiceInteractionPhase.READY, controller.state.value.phase)
    }

    @Test
    fun settingsPersistAcrossControllerRestarts() {
        val store = FakeVoiceSettingsStore()
        val c1 = VoiceInputController(
            speechEngine = FakeSpeechEngine(OfflineRecognitionStatus.CLOUD_OR_EXTERNAL_PROVIDER),
            ttsEngine = FakeTtsEngine(),
            settingsStore = store,
            onRecognizedForConfirmation = {},
            onDirectSendRequested = {},
        )
        c1.updateSettings {
            it.copy(
                languageTag = "es-MX",
                sendMode = VoiceSendMode.DIRECT_SEND,
                autoSpeakResponses = true,
                selectedVoiceName = "es-es-x-eed-local",
                speechRate = 1.25f,
                speechPitch = 0.9f,
                hapticEnabled = false,
                soundFeedbackEnabled = false,
            )
        }
        assertTrue(c1.state.value.usesExternalProvider)

        // Reinicio simulado de la app cargando el mismo store
        val c2 = VoiceInputController(
            speechEngine = FakeSpeechEngine(OfflineRecognitionStatus.AVAILABLE_ON_DEVICE),
            ttsEngine = FakeTtsEngine(),
            settingsStore = store,
            onRecognizedForConfirmation = {},
            onDirectSendRequested = {},
        )
        val restored = c2.state.value.settings
        assertEquals("es-MX", restored.languageTag)
        assertEquals(VoiceSendMode.DIRECT_SEND, restored.sendMode)
        assertTrue(restored.autoSpeakResponses)
        assertEquals("es-es-x-eed-local", restored.selectedVoiceName)
        assertEquals(1.25f, restored.speechRate, 0.001f)
        assertEquals(0.9f, restored.speechPitch, 0.001f)
        assertFalse(restored.hapticEnabled)
        assertFalse(restored.soundFeedbackEnabled)
        assertFalse(c2.state.value.usesExternalProvider)
    }

    @Test
    fun lifecycleBackgroundCancelsMicAndDestroyReleasesBothEngines() {
        val stt = FakeSpeechEngine()
        val tts = FakeTtsEngine()
        val store = FakeVoiceSettingsStore()
        val controller = VoiceInputController(
            speechEngine = stt,
            ttsEngine = tts,
            settingsStore = store,
            onRecognizedForConfirmation = {},
            onDirectSendRequested = {},
        )
        controller.updateMicPermission(true)
        controller.startVoiceInput()
        assertTrue(controller.state.value.isListening)

        // Al pasar a segundo plano debe liberar el micrófono inmediatamente
        controller.onAppBackgrounded()
        assertEquals(1, stt.cancelCount)
        assertFalse(controller.state.value.isListening)

        // Preparación para futuro botón BLE de Nexus IA Watch
        controller.onExternalTriggerActivated()
        assertTrue(controller.state.value.isListening)
        controller.onExternalTriggerActivated()
        assertEquals(1, stt.stopCount)

        // Liberación total al destruir el ViewModel
        controller.destroy()
        assertEquals(1, stt.destroyCount)
        assertEquals(1, tts.shutdownCount)
    }

    @Test
    fun bridgeWorkPhaseSynchronizesAllRemoteStatesWithoutOverridingActiveMic() {
        val stt = FakeSpeechEngine()
        val tts = FakeTtsEngine()
        val store = FakeVoiceSettingsStore()
        val controller = VoiceInputController(
            speechEngine = stt,
            ttsEngine = tts,
            settingsStore = store,
            onRecognizedForConfirmation = {},
            onDirectSendRequested = {},
        )
        controller.updateMicPermission(true)

        controller.syncBridgeWorkPhase(isSending = true, activeJobStatus = null, hasPendingApprovals = false, recentlyCompleted = false, hasError = false)
        assertEquals(VoiceInteractionPhase.SENDING, controller.state.value.phase)

        controller.syncBridgeWorkPhase(isSending = false, activeJobStatus = "running", hasPendingApprovals = false, recentlyCompleted = false, hasError = false)
        assertEquals(VoiceInteractionPhase.AGENT_WORKING, controller.state.value.phase)

        controller.syncBridgeWorkPhase(isSending = false, activeJobStatus = "waiting_approval", hasPendingApprovals = true, recentlyCompleted = false, hasError = false)
        assertEquals(VoiceInteractionPhase.WAITING_APPROVAL, controller.state.value.phase)

        controller.syncBridgeWorkPhase(isSending = false, activeJobStatus = null, hasPendingApprovals = false, recentlyCompleted = true, hasError = false)
        assertEquals(VoiceInteractionPhase.COMPLETED, controller.state.value.phase)

        // Si el micrófono está activo, syncBridgeWorkPhase no debe pisarlo
        controller.startVoiceInput()
        controller.syncBridgeWorkPhase(isSending = false, activeJobStatus = "running", hasPendingApprovals = false, recentlyCompleted = false, hasError = false)
        assertEquals(VoiceInteractionPhase.LISTENING, controller.state.value.phase)
    }
}
