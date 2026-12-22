package com.nexusia.mobile.voice

import android.content.Context
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/** Feedback táctil y sonoro discreto opcional al iniciar/finalizar el dictado. */
interface VoiceFeedbackPerformer {
    fun onStartListening(settings: VoiceSettings)
    fun onStopListening(settings: VoiceSettings)
}

class NoOpVoiceFeedbackPerformer : VoiceFeedbackPerformer {
    override fun onStartListening(settings: VoiceSettings) = Unit
    override fun onStopListening(settings: VoiceSettings) = Unit
}

class AndroidVoiceFeedbackPerformer(context: Context) : VoiceFeedbackPerformer {
    private val appContext = context.applicationContext

    override fun onStartListening(settings: VoiceSettings) {
        if (settings.hapticEnabled) vibrate(35L)
        if (settings.soundFeedbackEnabled) playTone(ToneGenerator.TONE_PROP_BEEP, 90)
    }

    override fun onStopListening(settings: VoiceSettings) {
        if (settings.hapticEnabled) vibrate(25L)
        if (settings.soundFeedbackEnabled) playTone(ToneGenerator.TONE_PROP_ACK, 80)
    }

    @Suppress("DEPRECATION")
    private fun vibrate(durationMs: Long) {
        try {
            val vibrator = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val vm = appContext.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager
                vm?.defaultVibrator
            } else {
                appContext.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
            }
            vibrator?.vibrate(VibrationEffect.createOneShot(durationMs, VibrationEffect.DEFAULT_AMPLITUDE))
        } catch (_: Exception) {
        }
    }

    private fun playTone(tone: Int, durationMs: Int) {
        try {
            val tg = ToneGenerator(AudioManager.STREAM_NOTIFICATION, 45)
            tg.startTone(tone, durationMs)
            // Liberar ligeramente después sin bloquear el hilo principal
            android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
                runCatching { tg.release() }
            }, (durationMs + 120).toLong())
        } catch (_: Exception) {
        }
    }
}

/**
 * Controlador modular de entrada y salida por voz, independiente de Compose.
 *
 * Responsabilidades:
 * - Gestionar modos Confirmación (predeterminado) y Envío directo (opcional).
 * - Impedir que el micrófono capture la propia síntesis de voz (interlock STT/TTS).
 * - Persistir preferencias de voz y comprobar disponibilidad sin conexión.
 * - Exponer `onExternalTriggerActivated()` para que un futuro botón físico BLE
 *   (Nexus IA Watch) pueda disparar el dictado sin acoplar Bluetooth a la UI.
 */
class VoiceInputController(
    private val speechEngine: SpeechRecognitionEngine,
    private val ttsEngine: TextToSpeechEngine,
    private val settingsStore: VoiceSettingsStore,
    private val feedback: VoiceFeedbackPerformer = NoOpVoiceFeedbackPerformer(),
    private val onRecognizedForConfirmation: (String) -> Unit,
    private val onDirectSendRequested: (String) -> Unit,
    private val onAppCommandDetected: ((AppVoiceCommand) -> Unit)? = null,
    private val biasingStringsProvider: () -> List<String> = { emptyList() },
) {
    private val _state = MutableStateFlow(
        VoiceUiState(
            settings = settingsStore.load(),
            offlineStatus = speechEngine.checkOfflineAvailability(),
        )
    )
    val state: StateFlow<VoiceUiState> = _state.asStateFlow()

    init {
        ttsEngine.initialize(object : TtsCallbacks {
            override fun onInitialized(ready: Boolean, voices: List<TtsVoiceInfo>) {
                _state.update { it.copy(ttsReady = ready, availableVoices = voices) }
                if (ready) {
                    ttsEngine.applySettings(_state.value.settings)
                }
            }

            override fun onSpeakStarted(messageId: Long?) {
                _state.update {
                    it.copy(
                        isSpeaking = true,
                        speakingMessageId = messageId,
                        phase = VoiceInteractionPhase.SPEAKING,
                        voiceError = null,
                    )
                }
            }

            override fun onSpeakFinished(messageId: Long?) {
                _state.update { current ->
                    val nextPhase = if (current.phase == VoiceInteractionPhase.SPEAKING) {
                        VoiceInteractionPhase.READY
                    } else {
                        current.phase
                    }
                    current.copy(
                        isSpeaking = false,
                        speakingMessageId = null,
                        phase = nextPhase,
                    )
                }
            }

            override fun onSpeakError(messageEs: String) {
                _state.update {
                    it.copy(
                        isSpeaking = false,
                        speakingMessageId = null,
                        phase = VoiceInteractionPhase.ERROR,
                        voiceError = messageEs,
                    )
                }
            }

            override fun onAudioInterrupted() {
                _state.update { current ->
                    val nextPhase = if (current.phase == VoiceInteractionPhase.SPEAKING) {
                        VoiceInteractionPhase.READY
                    } else {
                        current.phase
                    }
                    current.copy(
                        isSpeaking = false,
                        speakingMessageId = null,
                        phase = nextPhase,
                    )
                }
            }
        })
    }

    fun updateMicPermission(granted: Boolean, deniedMessage: String? = null) {
        _state.update {
            it.copy(
                hasMicPermission = granted,
                permissionDeniedMessage = if (granted) null else deniedMessage,
                voiceError = if (granted) it.voiceError else (deniedMessage ?: it.voiceError),
                phase = if (!granted && deniedMessage != null) VoiceInteractionPhase.ERROR else it.phase,
            )
        }
    }

    fun refreshOfflineAvailability() {
        _state.update { it.copy(offlineStatus = speechEngine.checkOfflineAvailability()) }
    }

    /** Punto de entrada preparado para un futuro botón físico BLE de Nexus IA Watch. */
    fun onExternalTriggerActivated() {
        if (_state.value.isListening) {
            stopListening()
        } else {
            startVoiceInput(isMicTest = false)
        }
    }

    fun startVoiceInput(isMicTest: Boolean = false) {
        if (!_state.value.hasMicPermission) {
            _state.update {
                it.copy(
                    phase = VoiceInteractionPhase.ERROR,
                    permissionDeniedMessage = "Concede el permiso de micrófono (RECORD_AUDIO) para dictar instrucciones.",
                    voiceError = "Permiso de micrófono no concedido.",
                )
            }
            return
        }

        // Seguridad anti-retroalimentación: detener siempre la síntesis de voz antes de abrir el micrófono
        if (_state.value.isSpeaking) {
            ttsEngine.stop()
        }

        val currentSettings = _state.value.settings
        val offlineStatus = speechEngine.checkOfflineAvailability()
        _state.update {
            it.copy(
                offlineStatus = offlineStatus,
                phase = VoiceInteractionPhase.LISTENING,
                isListening = true,
                isSpeaking = false,
                speakingMessageId = null,
                isMicTestActive = isMicTest,
                micTestResult = if (isMicTest) null else it.micTestResult,
                partialTranscript = "",
                finalTranscript = "",
                voiceError = null,
                permissionDeniedMessage = null,
                rmsDb = 0f,
            )
        }
        feedback.onStartListening(currentSettings)

        speechEngine.startListening(
            languageTag = currentSettings.languageTag,
            preferOffline = true,
            biasingStrings = biasingStringsProvider(),
            callbacks = object : SpeechRecognitionCallbacks {
                override fun onReadyForSpeech() {
                    _state.update { it.copy(phase = VoiceInteractionPhase.LISTENING, isListening = true) }
                }

                override fun onBeginningOfSpeech() {
                    _state.update { it.copy(phase = VoiceInteractionPhase.LISTENING, isListening = true) }
                }

                override fun onRmsChanged(rmsDb: Float) {
                    _state.update { it.copy(rmsDb = rmsDb.coerceIn(-2f, 12f)) }
                }

                override fun onEndOfSpeech() {
                    feedback.onStopListening(_state.value.settings)
                    _state.update {
                        it.copy(
                            phase = VoiceInteractionPhase.PROCESSING_SPEECH,
                            isListening = false,
                            rmsDb = 0f,
                        )
                    }
                }

                override fun onPartialTranscript(text: String) {
                    _state.update { it.copy(partialTranscript = text) }
                }

                override fun onFinalTranscript(text: String) {
                    handleFinalTranscript(text, isMicTest = isMicTest)
                }

                override fun onError(errorCode: Int, messageEs: String) {
                    feedback.onStopListening(_state.value.settings)
                    _state.update {
                        it.copy(
                            phase = VoiceInteractionPhase.ERROR,
                            isListening = false,
                            isMicTestActive = false,
                            rmsDb = 0f,
                            voiceError = messageEs,
                        )
                    }
                }
            },
        )
    }

    private fun handleFinalTranscript(rawText: String, isMicTest: Boolean) {
        val cleaned = rawText.trim()
        if (cleaned.isEmpty()) {
            _state.update {
                it.copy(
                    phase = VoiceInteractionPhase.ERROR,
                    isListening = false,
                    isMicTestActive = false,
                    rmsDb = 0f,
                    voiceError = "La transcripción llegó vacía. Pulsa el micrófono e inténtalo de nuevo.",
                )
            }
            return
        }

        if (isMicTest) {
            _state.update {
                it.copy(
                    phase = VoiceInteractionPhase.READY,
                    isListening = false,
                    isMicTestActive = false,
                    partialTranscript = "",
                    micTestResult = cleaned,
                    voiceError = null,
                    rmsDb = 0f,
                )
            }
            return
        }

        // Detectar comandos internos de la app ("Nexus, ...") antes de enviar a Antigravity
        val appCmd = VoiceCommandParser.parse(cleaned)
        if (appCmd != null && onAppCommandDetected != null) {
            _state.update {
                it.copy(
                    phase = VoiceInteractionPhase.READY,
                    isListening = false,
                    partialTranscript = "",
                    finalTranscript = cleaned,
                    voiceError = null,
                    rmsDb = 0f,
                )
            }
            onAppCommandDetected.invoke(appCmd)
            return
        }

        val mode = _state.value.settings.sendMode
        _state.update {
            it.copy(
                phase = if (mode == VoiceSendMode.DIRECT_SEND) {
                    VoiceInteractionPhase.SENDING
                } else {
                    VoiceInteractionPhase.RECOGNIZED
                },
                isListening = false,
                partialTranscript = "",
                finalTranscript = cleaned,
                lastRecognizedTranscript = cleaned,
                voiceError = null,
                rmsDb = 0f,
            )
        }

        if (mode == VoiceSendMode.DIRECT_SEND) {
            onDirectSendRequested(cleaned)
        } else {
            onRecognizedForConfirmation(cleaned)
        }
    }

    fun stopListening() {
        if (!_state.value.isListening) return
        speechEngine.stopListening()
        _state.update { it.copy(phase = VoiceInteractionPhase.PROCESSING_SPEECH, isListening = false, rmsDb = 0f) }
    }

    fun cancelListening() {
        speechEngine.cancel()
        _state.update {
            it.copy(
                phase = VoiceInteractionPhase.READY,
                isListening = false,
                isMicTestActive = false,
                partialTranscript = "",
                rmsDb = 0f,
                voiceError = null,
            )
        }
    }

    fun repeatLastInstruction(): String? {
        val last = _state.value.lastRecognizedTranscript.trim()
        if (last.isEmpty()) return null
        _state.update {
            it.copy(
                phase = VoiceInteractionPhase.RECOGNIZED,
                finalTranscript = last,
                voiceError = null,
            )
        }
        onRecognizedForConfirmation(last)
        return last
    }

    fun clearRecognizedState() {
        _state.update {
            it.copy(
                phase = VoiceInteractionPhase.READY,
                partialTranscript = "",
                finalTranscript = "",
                voiceError = null,
            )
        }
    }

    fun speakMessage(text: String, messageId: Long? = null) {
        // Nunca reproducir TTS mientras el micrófono esté escuchando
        if (_state.value.isListening) {
            cancelListening()
        }
        ttsEngine.speak(text, _state.value.settings, messageId = messageId)
    }

    fun speakResponseIfAutoEnabled(text: String, messageId: Long? = null) {
        if (!_state.value.settings.autoSpeakResponses) return
        if (_state.value.isListening) return
        if (text.isBlank()) return
        ttsEngine.speak(text, _state.value.settings, messageId = messageId)
    }

    fun testTextToSpeech() {
        val sample = "Hola, soy Nexus IA. Tu inteligencia artificial, siempre contigo."
        speakMessage(sample, messageId = -1L)
    }

    fun stopSpeaking() {
        ttsEngine.stop()
        _state.update { current ->
            val nextPhase = if (current.phase == VoiceInteractionPhase.SPEAKING) {
                VoiceInteractionPhase.READY
            } else {
                current.phase
            }
            current.copy(isSpeaking = false, speakingMessageId = null, phase = nextPhase)
        }
    }

    fun updateSettings(transform: (VoiceSettings) -> VoiceSettings) {
        val updated = transform(_state.value.settings)
        settingsStore.save(updated)
        ttsEngine.applySettings(updated)
        _state.update { it.copy(settings = updated) }
    }

    fun dismissVoiceError() {
        _state.update { current ->
            current.copy(
                voiceError = null,
                phase = if (current.phase == VoiceInteractionPhase.ERROR) VoiceInteractionPhase.READY else current.phase,
            )
        }
    }

    /** Sincroniza el ciclo de vida del trabajo remoto con el estado visual unificado de Inicio. */
    fun syncBridgeWorkPhase(
        isSending: Boolean,
        activeJobStatus: String?,
        hasPendingApprovals: Boolean,
        recentlyCompleted: Boolean,
        hasError: Boolean,
    ) {
        _state.update { current ->
            // No pisar estados activos locales de micrófono o reproducción
            if (current.isListening || current.phase == VoiceInteractionPhase.PROCESSING_SPEECH || current.isSpeaking) {
                return@update current
            }
            val derived = when {
                hasPendingApprovals || activeJobStatus == "waiting_approval" -> VoiceInteractionPhase.WAITING_APPROVAL
                isSending -> VoiceInteractionPhase.SENDING
                activeJobStatus in setOf("queued", "running", "cancelling") -> VoiceInteractionPhase.AGENT_WORKING
                hasError -> VoiceInteractionPhase.ERROR
                recentlyCompleted -> VoiceInteractionPhase.COMPLETED
                current.phase == VoiceInteractionPhase.RECOGNIZED -> VoiceInteractionPhase.RECOGNIZED
                else -> VoiceInteractionPhase.READY
            }
            current.copy(phase = derived)
        }
    }

    /** Liberar el micrófono inmediatamente si la app pasa a segundo plano (no escuchar en background). */
    fun onAppBackgrounded() {
        if (_state.value.isListening) {
            cancelListening()
        }
    }

    fun destroy() {
        speechEngine.destroy()
        ttsEngine.shutdown()
    }
}
