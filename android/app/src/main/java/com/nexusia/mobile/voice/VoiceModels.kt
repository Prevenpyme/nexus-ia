package com.nexusia.mobile.voice

enum class VoiceSendMode(val storageKey: String, val labelEs: String) {
    CONFIRMATION("confirmation", "Confirmación antes de enviar"),
    DIRECT_SEND("direct_send", "Envío directo al terminar de hablar");

    companion object {
        fun fromKey(key: String?): VoiceSendMode =
            entries.firstOrNull { it.storageKey == key } ?: CONFIRMATION
    }
}

enum class OfflineRecognitionStatus(val labelEs: String, val usesExternalProvider: Boolean) {
    AVAILABLE_ON_DEVICE("Reconocimiento local sin conexión disponible", false),
    CLOUD_OR_EXTERNAL_PROVIDER("Motor del sistema (puede usar servicios externos)", true),
    UNAVAILABLE("Reconocimiento de voz no disponible en este dispositivo", false),
    UNKNOWN("Comprobando motor de voz…", false),
}

/** Estados reales y explícitos del ciclo completo de interacción por voz. */
enum class VoiceInteractionPhase(val labelEs: String) {
    READY("Preparado"),
    LISTENING("Escuchando…"),
    PROCESSING_SPEECH("Procesando voz…"),
    RECOGNIZED("Instrucción reconocida"),
    SENDING("Enviando…"),
    AGENT_WORKING("Antigravity trabajando…"),
    WAITING_APPROVAL("Esperando autorización"),
    COMPLETED("Trabajo completado"),
    SPEAKING("Reproduciendo respuesta…"),
    ERROR("Error"),
}

data class VoiceSettings(
    val languageTag: String = "es-ES",
    val sendMode: VoiceSendMode = VoiceSendMode.CONFIRMATION,
    val autoSpeakResponses: Boolean = false,
    val selectedVoiceName: String? = null,
    val speechRate: Float = 1.0f,
    val speechPitch: Float = 1.0f,
    val hapticEnabled: Boolean = true,
    val soundFeedbackEnabled: Boolean = true,
)

data class TtsVoiceInfo(
    val name: String,
    val localeTag: String,
    val isNetworkRequired: Boolean,
) {
    val displayLabel: String
        get() {
            val shortName = name.substringAfterLast("#").ifBlank { name }
            val modeTag = if (isNetworkRequired) "red" else "local"
            return "$shortName ($localeTag · $modeTag)"
        }
}

data class VoiceUiState(
    val phase: VoiceInteractionPhase = VoiceInteractionPhase.READY,
    val hasMicPermission: Boolean = false,
    val permissionDeniedMessage: String? = null,
    val offlineStatus: OfflineRecognitionStatus = OfflineRecognitionStatus.UNKNOWN,
    val partialTranscript: String = "",
    val finalTranscript: String = "",
    val lastRecognizedTranscript: String = "",
    val micTestResult: String? = null,
    val isMicTestActive: Boolean = false,
    val isListening: Boolean = false,
    val isSpeaking: Boolean = false,
    val speakingMessageId: Long? = null,
    val rmsDb: Float = 0f,
    val availableVoices: List<TtsVoiceInfo> = emptyList(),
    val ttsReady: Boolean = false,
    val voiceError: String? = null,
    val settings: VoiceSettings = VoiceSettings(),
) {
    val usesExternalProvider: Boolean
        get() = offlineStatus.usesExternalProvider
}
