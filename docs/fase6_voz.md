# Nexus IA Mobile — Comunicación por Voz y Audio (Fase 6)

## 1. Arquitectura modular de voz

El subsistema de voz de **Nexus IA Mobile** (`v0.6.0-beta`) está aislado en el paquete `com.nexusia.mobile.voice`, totalmente desacoplado de las pantallas Jetpack Compose para facilitar mantenimiento, pruebas unitarias deterministas y futuras ampliaciones:

- **`VoiceModels.kt`**: modelos inmutables de estado (`VoiceUiState`, `VoiceSettings`, `VoiceSendMode`, `OfflineRecognitionStatus`, `VoiceInteractionPhase`, `TtsVoiceInfo`).
- **`SpeechRecognitionManager.kt`** (`SpeechRecognitionEngine` + `AndroidSpeechRecognitionManager`): integración oficial con `android.speech.SpeechRecognizer` y `RecognizerIntent`.
- **`TextToSpeechManager.kt`** (`TextToSpeechEngine` + `AndroidTextToSpeechManager`): integración oficial con `android.speech.tts.TextToSpeech` y gestión de foco de audio (`AudioFocusRequest` con `USAGE_ASSISTANT` + `CONTENT_TYPE_SPEECH`).
- **`SpeechTextSanitizer.kt`**: limpieza honesta de respuestas técnicas (bloques de código, URLs, rutas largas) para lectura natural sin inventar resúmenes.
- **`VoiceSettingsStore.kt`**: persistencia local de preferencias de voz entre reinicios de la aplicación.
- **`VoiceInputController.kt`**: orquestación del ciclo completo de dictado y reproducción, prevención de retroalimentación acústica (interlock STT/TTS) y sincronización con los trabajos reales de Nexus IA Bridge.

### Preparación para Nexus IA Watch (futuro)

`VoiceInputController.onExternalTriggerActivated()` ofrece un punto de entrada desacoplado para que en fases posteriores un botón físico Bluetooth BLE de **Nexus IA Watch** pueda activar o detener el dictado sin acoplar lógica BLE a la interfaz móvil. En la Fase 6 **no** se incluye todavía código Bluetooth ni firmware del reloj.

---

## 2. Reconocimiento de voz (`Android SpeechRecognizer`)

- **Idioma predeterminado:** Español de España (`es-ES`), configurable en **Ajustes → Voz y audio**.
- **Reconocimiento local sin conexión prioritario:** en Android 12+ (API 31+), `AndroidSpeechRecognitionManager` comprueba `SpeechRecognizer.isOnDeviceRecognitionAvailable(context)`. Si está disponible, crea el reconocedor local mediante `SpeechRecognizer.createOnDeviceSpeechRecognizer(context)` y solicita `RecognizerIntent.EXTRA_PREFER_OFFLINE = true`.
- **Transparencia sobre proveedores externos:** si el dispositivo no dispone de modelo local instalado y delega en el servicio de reconocimiento del sistema (p. ej. Servicios de voz de Google), el estado `OfflineRecognitionStatus.CLOUD_OR_EXTERNAL_PROVIDER` lo muestra de forma explícita tanto en **Inicio** como en **Ajustes → Voz y audio**.
- **Sin APIs de pago ni grabaciones:** no se utilizan servicios externos de pago, no se graban ficheros de audio en el teléfono y **nunca** se transmite audio a Nexus IA Bridge — únicamente se envía la transcripción de texto dentro del flujo normal HTTPS/WSS (`input_source="voice"`, `client_request_id` para deduplicación).

---

## 3. Modos de envío y seguridad operativa

1. **Modo confirmación (predeterminado):**
   - Pulsar el micrófono → dictar → transcripción parcial en vivo → al finalizar, el texto se carga en el campo editable de **Inicio** → el usuario revisa/edita y pulsa **Enviar** (o descarta/repite).
2. **Modo envío directo (opcional, activación explícita en Ajustes):**
   - Pulsar el micrófono → dictar → al detectar el fin del discurso y recibir una transcripción no vacía, la instrucción se envía automáticamente a la conversación activa con `input_source="voice"`.
   - **Límite de seguridad inalterable:** el envío directo de instrucciones **nunca** aprueba operaciones sensibles de Antigravity. Cualquier solicitud de herramienta que requiera confirmación sigue mostrando las tarjetas manuales **Autorizar una vez** / **Rechazar** y nunca activa aprobaciones automáticas globales.

---

## 4. Síntesis de voz (`Android TextToSpeech`) y audio

- **Lectura manual y automática opcional:** cada respuesta del asistente en **Chat** incluye un botón **Escuchar / Detener**; la lectura automática al completar un trabajo se activa opcionalmente en **Ajustes → Voz y audio**.
- **Higiene del texto hablado (`SpeechTextSanitizer`):**
  - Los bloques de código (` ```...``` `) se sustituyen por *"Se ha omitido un bloque de código, disponible en pantalla."* (nunca se inventan resúmenes).
  - Las URLs extensas y rutas técnicas largas se reemplazan por referencias breves indicando que están disponibles en pantalla.
- **Anti-retroalimentación acústica:**
  - Al pulsar el micrófono mientras Nexus IA está hablando, la síntesis se detiene antes de abrir el micrófono.
  - Mientras el micrófono está escuchando, la lectura automática queda bloqueada para evitar que el reconocedor capture la propia voz de la app.
- **Compatibilidad Bluetooth e interrupciones:** utiliza `AudioAttributes.USAGE_ASSISTANT` + `CONTENT_TYPE_SPEECH` y `AudioFocusRequest`. Ante una llamada entrante u otra app que reclame el foco de audio, la lectura se detiene de forma limpia y libera el foco.

---

## 5. Seguridad, privacidad y ciclo de vida Android

- **Permisos estrictamente mínimos:** `INTERNET`, `ACCESS_NETWORK_STATE` y `RECORD_AUDIO` (solicitado en tiempo de ejecución solo cuando el usuario pulsa el micrófono).
- **Sin escucha pasiva ni en segundo plano:** el micrófono solo se abre tras una acción explícita del usuario y se cancela inmediatamente en `Lifecycle.Event.ON_STOP` (`MainActivity` → `viewModel.onAppBackgrounded()`).
- **Liberación de recursos:** `NexusViewModel.onCleared()` invoca `voiceController.destroy()`, liberando tanto `SpeechRecognizer` como `TextToSpeech` y el foco de audio.
- **Transporte y credenciales intactos:** se mantienen HTTPS/WSS exclusivos mediante Tailscale Serve privado (sin Funnel), `usesCleartextTraffic="false"`, `allowBackup="false"`, validación estricta de certificados TLS, cifrado del token en Android Keystore AES-256-GCM y registros sin fugas de secretos.
