package com.nexusia.mobile.voice

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import java.util.Locale
import java.util.UUID

interface TtsCallbacks {
    fun onInitialized(ready: Boolean, voices: List<TtsVoiceInfo>)
    fun onSpeakStarted(messageId: Long?)
    fun onSpeakFinished(messageId: Long?)
    fun onSpeakError(messageEs: String)
    fun onAudioInterrupted()
}

interface TextToSpeechEngine {
    fun initialize(callbacks: TtsCallbacks)
    fun applySettings(settings: VoiceSettings)
    fun speak(text: String, settings: VoiceSettings, messageId: Long? = null)
    fun stop()
    fun shutdown()
}

/**
 * Implementación oficial basada en Android TextToSpeech + AudioFocusRequest.
 * - Idioma español por defecto (es-ES).
 * - Compatible con auriculares Bluetooth mediante USAGE_ASSISTANT + CONTENT_TYPE_SPEECH.
 * - Gestiona interrupciones de audio (llamadas, otras apps) deteniendo la lectura limpiamente.
 */
class AndroidTextToSpeechManager(
    context: Context,
) : TextToSpeechEngine {
    private val appContext = context.applicationContext
    private val audioManager = appContext.getSystemService(Context.AUDIO_SERVICE) as AudioManager

    private var tts: TextToSpeech? = null
    private var callbacks: TtsCallbacks? = null
    private var isReady: Boolean = false
    private var currentMessageId: Long? = null
    private var audioFocusRequest: AudioFocusRequest? = null

    private val speechAudioAttributes: AudioAttributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_ASSISTANT)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
        .build()

    private val focusChangeListener = AudioManager.OnAudioFocusChangeListener { change ->
        when (change) {
            AudioManager.AUDIOFOCUS_LOSS,
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT,
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> {
                stopInternal(notifyInterrupted = true)
            }
        }
    }

    override fun initialize(callbacks: TtsCallbacks) {
        this.callbacks = callbacks
        shutdown()
        this.callbacks = callbacks

        tts = TextToSpeech(appContext) { status ->
            if (status == TextToSpeech.SUCCESS) {
                isReady = true
                val engine = tts
                engine?.setAudioAttributes(speechAudioAttributes)
                engine?.language = Locale.forLanguageTag("es-ES")
                engine?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(utteranceId: String?) {
                        this@AndroidTextToSpeechManager.callbacks?.onSpeakStarted(currentMessageId)
                    }

                    override fun onDone(utteranceId: String?) {
                        val finishedId = currentMessageId
                        currentMessageId = null
                        abandonAudioFocus()
                        this@AndroidTextToSpeechManager.callbacks?.onSpeakFinished(finishedId)
                    }

                    @Deprecated("Deprecated in Java")
                    override fun onError(utteranceId: String?) {
                        currentMessageId = null
                        abandonAudioFocus()
                        this@AndroidTextToSpeechManager.callbacks?.onSpeakError(
                            "Error al reproducir la respuesta por voz."
                        )
                    }

                    override fun onError(utteranceId: String?, errorCode: Int) {
                        currentMessageId = null
                        abandonAudioFocus()
                        this@AndroidTextToSpeechManager.callbacks?.onSpeakError(
                            "Error de síntesis de voz (código $errorCode)."
                        )
                    }
                })
                val voices = collectAvailableVoices(engine)
                this.callbacks?.onInitialized(true, voices)
            } else {
                isReady = false
                this.callbacks?.onInitialized(false, emptyList())
            }
        }
    }

    override fun applySettings(settings: VoiceSettings) {
        val engine = tts ?: return
        if (!isReady) return
        val locale = Locale.forLanguageTag(settings.languageTag)
        engine.language = locale
        engine.setSpeechRate(settings.speechRate.coerceIn(0.6f, 1.8f))
        engine.setPitch(settings.speechPitch.coerceIn(0.7f, 1.5f))

        val desiredVoice = settings.selectedVoiceName
        if (!desiredVoice.isNullOrBlank()) {
            val match = runCatching {
                engine.voices?.firstOrNull { it.name == desiredVoice }
            }.getOrNull()
            if (match != null) {
                engine.voice = match
            }
        }
    }

    override fun speak(text: String, settings: VoiceSettings, messageId: Long?) {
        val engine = tts
        if (engine == null || !isReady) {
            callbacks?.onSpeakError("El motor de síntesis de voz aún no está disponible.")
            return
        }
        val clean = SpeechTextSanitizer.sanitizeForSpeech(text)
        if (clean.isBlank()) {
            callbacks?.onSpeakError("No hay contenido hablado para reproducir.")
            return
        }

        if (!requestAudioFocus()) {
            callbacks?.onAudioInterrupted()
            return
        }

        applySettings(settings)
        currentMessageId = messageId
        val params = Bundle().apply {
            putString(TextToSpeech.Engine.KEY_PARAM_UTTERANCE_ID, UUID.randomUUID().toString())
        }
        val rc = engine.speak(clean, TextToSpeech.QUEUE_FLUSH, params, params.getString(TextToSpeech.Engine.KEY_PARAM_UTTERANCE_ID))
        if (rc != TextToSpeech.SUCCESS) {
            currentMessageId = null
            abandonAudioFocus()
            callbacks?.onSpeakError("No se pudo iniciar la reproducción de voz.")
        }
    }

    override fun stop() {
        stopInternal(notifyInterrupted = false)
    }

    override fun shutdown() {
        stopInternal(notifyInterrupted = false)
        isReady = false
        try {
            tts?.shutdown()
        } catch (_: Exception) {
        }
        tts = null
        callbacks = null
    }

    private fun stopInternal(notifyInterrupted: Boolean) {
        val wasMessageId = currentMessageId
        currentMessageId = null
        try {
            tts?.stop()
        } catch (_: Exception) {
        }
        abandonAudioFocus()
        if (notifyInterrupted) {
            callbacks?.onAudioInterrupted()
        } else if (wasMessageId != null) {
            callbacks?.onSpeakFinished(wasMessageId)
        }
    }

    private fun requestAudioFocus(): Boolean {
        return try {
            val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
                .setAudioAttributes(speechAudioAttributes)
                .setOnAudioFocusChangeListener(focusChangeListener)
                .build()
            audioFocusRequest = req
            audioManager.requestAudioFocus(req) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        } catch (_: Exception) {
            true
        }
    }

    private fun abandonAudioFocus() {
        val req = audioFocusRequest ?: return
        audioFocusRequest = null
        try {
            audioManager.abandonAudioFocusRequest(req)
        } catch (_: Exception) {
        }
    }

    private fun collectAvailableVoices(engine: TextToSpeech?): List<TtsVoiceInfo> {
        if (engine == null) return emptyList()
        return runCatching {
            engine.voices.orEmpty()
                .filter { v ->
                    val lang = v.locale?.language.orEmpty()
                    lang.equals("es", ignoreCase = true) || lang.equals("en", ignoreCase = true)
                }
                .sortedWith(
                    compareByDescending<android.speech.tts.Voice> {
                        it.locale?.toLanguageTag().equals("es-ES", ignoreCase = true)
                    }.thenByDescending {
                        it.locale?.language.equals("es", ignoreCase = true)
                    }.thenBy {
                        it.isNetworkConnectionRequired
                    }.thenBy { it.name }
                )
                .take(25)
                .map { v ->
                    TtsVoiceInfo(
                        name = v.name,
                        localeTag = v.locale?.toLanguageTag() ?: "es-ES",
                        isNetworkRequired = v.isNetworkConnectionRequired,
                    )
                }
        }.getOrDefault(emptyList())
    }
}
