package com.nexusia.mobile.voice

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer

interface SpeechRecognitionCallbacks {
    fun onReadyForSpeech()
    fun onBeginningOfSpeech()
    fun onRmsChanged(rmsDb: Float)
    fun onEndOfSpeech()
    fun onPartialTranscript(text: String)
    fun onFinalTranscript(text: String)
    fun onError(errorCode: Int, messageEs: String)
}

/** Abstracción desacoplada del motor de reconocimiento de voz para pruebas y mantenimiento. */
interface SpeechRecognitionEngine {
    fun checkOfflineAvailability(): OfflineRecognitionStatus
    fun startListening(
        languageTag: String,
        preferOffline: Boolean,
        callbacks: SpeechRecognitionCallbacks,
        biasingStrings: List<String> = emptyList(),
    )
    fun stopListening()
    fun cancel()
    fun destroy()
}

/**
 * Implementación oficial basada en Android SpeechRecognizer.
 * - Prioriza reconocimiento local sin conexión cuando el sistema lo soporta (API 31+).
 * - No almacena grabaciones de audio ni mantiene el micrófono permanentemente activo.
 */
class AndroidSpeechRecognitionManager(
    context: Context,
) : SpeechRecognitionEngine {
    private val appContext = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())
    private var recognizer: SpeechRecognizer? = null
    private var currentCallbacks: SpeechRecognitionCallbacks? = null

    override fun checkOfflineAvailability(): OfflineRecognitionStatus {
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                SpeechRecognizer.isOnDeviceRecognitionAvailable(appContext)
            ) {
                OfflineRecognitionStatus.AVAILABLE_ON_DEVICE
            } else if (SpeechRecognizer.isRecognitionAvailable(appContext)) {
                OfflineRecognitionStatus.CLOUD_OR_EXTERNAL_PROVIDER
            } else {
                OfflineRecognitionStatus.UNAVAILABLE
            }
        } catch (_: Exception) {
            OfflineRecognitionStatus.UNAVAILABLE
        }
    }

    override fun startListening(
        languageTag: String,
        preferOffline: Boolean,
        callbacks: SpeechRecognitionCallbacks,
        biasingStrings: List<String>,
    ) {
        runOnMain {
            destroyInternal()
            val status = checkOfflineAvailability()
            if (status == OfflineRecognitionStatus.UNAVAILABLE) {
                callbacks.onError(
                    SpeechRecognizer.ERROR_CLIENT,
                    "No hay ningún motor de reconocimiento de voz disponible en este dispositivo.",
                )
                return@runOnMain
            }

            currentCallbacks = callbacks
            val sr = try {
                if (preferOffline &&
                    Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                    SpeechRecognizer.isOnDeviceRecognitionAvailable(appContext)
                ) {
                    SpeechRecognizer.createOnDeviceSpeechRecognizer(appContext)
                } else {
                    SpeechRecognizer.createSpeechRecognizer(appContext)
                }
            } catch (_: Exception) {
                SpeechRecognizer.createSpeechRecognizer(appContext)
            }
            recognizer = sr

            sr.setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) {
                    currentCallbacks?.onReadyForSpeech()
                }

                override fun onBeginningOfSpeech() {
                    currentCallbacks?.onBeginningOfSpeech()
                }

                override fun onRmsChanged(rmsdB: Float) {
                    currentCallbacks?.onRmsChanged(rmsdB)
                }

                override fun onBufferReceived(buffer: ByteArray?) = Unit

                override fun onEndOfSpeech() {
                    currentCallbacks?.onEndOfSpeech()
                }

                override fun onError(error: Int) {
                    val cb = currentCallbacks
                    destroyInternal()
                    cb?.onError(error, mapAndroidSpeechError(error))
                }

                override fun onResults(results: Bundle?) {
                    val matches = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    val best = matches?.firstOrNull().orEmpty().trim()
                    val cb = currentCallbacks
                    destroyInternal()
                    cb?.onFinalTranscript(best)
                }

                override fun onPartialResults(partialResults: Bundle?) {
                    val matches = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    val partial = matches?.firstOrNull().orEmpty().trim()
                    if (partial.isNotEmpty()) {
                        currentCallbacks?.onPartialTranscript(partial)
                    }
                }

                override fun onEvent(eventType: Int, params: Bundle?) = Unit
            })

            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, languageTag)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, languageTag)
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
                putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, preferOffline)
                putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, appContext.packageName)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && biasingStrings.isNotEmpty()) {
                    putStringArrayListExtra(
                        RecognizerIntent.EXTRA_BIASING_STRINGS,
                        ArrayList(biasingStrings.distinct().take(60)),
                    )
                }
            }
            sr.startListening(intent)
        }
    }

    override fun stopListening() {
        runOnMain {
            try {
                recognizer?.stopListening()
            } catch (_: Exception) {
            }
        }
    }

    override fun cancel() {
        runOnMain {
            currentCallbacks = null
            try {
                recognizer?.cancel()
            } catch (_: Exception) {
            }
            destroyInternal()
        }
    }

    override fun destroy() {
        runOnMain {
            currentCallbacks = null
            destroyInternal()
        }
    }

    private fun destroyInternal() {
        val sr = recognizer ?: return
        recognizer = null
        try {
            sr.setRecognitionListener(null)
            sr.cancel()
            sr.destroy()
        } catch (_: Exception) {
        }
    }

    private fun runOnMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            block()
        } else {
            mainHandler.post(block)
        }
    }

    companion object {
        fun mapAndroidSpeechError(errorCode: Int): String = when (errorCode) {
            SpeechRecognizer.ERROR_AUDIO -> "Error al capturar audio del micrófono."
            SpeechRecognizer.ERROR_CLIENT -> "Error interno del motor de voz."
            SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "Permiso de micrófono (RECORD_AUDIO) requerido."
            SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT ->
                "Sin conexión para el motor de voz externo. Comprueba tu cobertura o instala el paquete de idioma sin conexión."
            SpeechRecognizer.ERROR_NO_MATCH -> "No se reconoció ninguna instrucción clara. Inténtalo de nuevo."
            SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> "El motor de reconocimiento de voz está ocupado. Espera un instante."
            SpeechRecognizer.ERROR_SERVER -> "El servicio de reconocimiento de voz devolvió un error temporal."
            SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "No se detectó voz a tiempo. Pulsa el micrófono para repetir."
            12 -> "El idioma seleccionado no está disponible en el motor de voz local."
            13 -> "El idioma seleccionado necesita descargarse en los ajustes de voz de Android."
            else -> "No se pudo completar el reconocimiento de voz (código $errorCode)."
        }
    }
}
