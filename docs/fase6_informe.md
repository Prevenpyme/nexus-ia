# Informe Final — Fase 6: Comunicación mediante Voz en Nexus IA Mobile

**Fecha:** 20 de diciembre de 2026  
**Versión entregada:** Nexus IA Mobile `v0.6.0-beta` (`versionCode = 2`, `com.nexusia.mobile`)  
**Estado:** Completada y verificada en pruebas automáticas (**53/53**) y pruebas reales en **Poco F6** con datos móviles 4G/5G (WiFi desactivado).

---

## 1. Resumen ejecutivo

La Fase 6 ha convertido **Nexus IA Mobile** en una aplicación capaz de recibir instrucciones habladas en español (`es-ES`), enviarlas de forma segura a **Google Antigravity** a través de **Nexus IA Bridge** (HTTPS/WSS privado sobre Tailscale Serve) y reproducir opcionalmente las respuestas mediante síntesis de voz nativa (`Android TextToSpeech`), conservando intactas todas las funcionalidades, controles de seguridad y restricciones de acceso de las fases 2 a 5.

> [!IMPORTANT]
> En las pruebas reales sobre el **Poco F6**, el sistema detectó y utilizó **reconocimiento de voz local sin conexión (`AVAILABLE_ON_DEVICE`)**, evitando el envío de audio a servidores externos. Además, en ningún caso se almacena ni se transmite audio a Nexus IA Bridge: únicamente viaja la transcripción de texto con `input_source="voice"`.

---

## 2. Arquitectura y entregables implementados

### 2.1 Paquete modular de voz (`com.nexusia.mobile.voice`)

Totalmente desacoplado de las pantallas Jetpack Compose:

- [`VoiceModels.kt`](file:///c:/Users/emilio/Desktop/PROYECTOS/NEXUS%20IA/android/app/src/main/java/com/nexusia/mobile/voice/VoiceModels.kt): estados reales (`VoiceInteractionPhase` con 10 fases explícitas: *Preparado, Escuchando, Procesando voz, Instrucción reconocida, Enviando, Antigravity trabajando, Esperando autorización, Trabajo completado, Reproduciendo respuesta, Error*), `VoiceSendMode`, `OfflineRecognitionStatus`, `VoiceSettings`, `TtsVoiceInfo`, `VoiceUiState`.
- [`SpeechRecognitionManager.kt`](file:///c:/Users/emilio/Desktop/PROYECTOS/NEXUS%20IA/android/app/src/main/java/com/nexusia/mobile/voice/SpeechRecognitionManager.kt): abstracción `SpeechRecognitionEngine` + `AndroidSpeechRecognitionManager` con prioridad para reconocimiento local (`isOnDeviceRecognitionAvailable` / `createOnDeviceSpeechRecognizer` en API 31+ y `EXTRA_PREFER_OFFLINE`), transcripción parcial en tiempo real, mapeo de errores en español y liberación limpia del recurso.
- [`TextToSpeechManager.kt`](file:///c:/Users/emilio/Desktop/PROYECTOS/NEXUS%20IA/android/app/src/main/java/com/nexusia/mobile/voice/TextToSpeechManager.kt): abstracción `TextToSpeechEngine` + `AndroidTextToSpeechManager` con `es-ES` por defecto, `AudioFocusRequest` (`USAGE_ASSISTANT` + `CONTENT_TYPE_SPEECH`) para auriculares Bluetooth e interrupciones de audio, selección de voces instaladas, velocidad y tono.
- [`SpeechTextSanitizer.kt`](file:///c:/Users/emilio/Desktop/PROYECTOS/NEXUS%20IA/android/app/src/main/java/com/nexusia/mobile/voice/SpeechTextSanitizer.kt): omisión honesta de bloques de código (` ```...``` `), URLs y rutas técnicas largas indicando que están disponibles en pantalla, sin inventar resúmenes.
- [`VoiceSettingsStore.kt`](file:///c:/Users/emilio/Desktop/PROYECTOS/NEXUS%20IA/android/app/src/main/java/com/nexusia/mobile/voice/VoiceSettingsStore.kt): persistencia local de todas las preferencias de voz entre reinicios.
- [`VoiceInputController.kt`](file:///c:/Users/emilio/Desktop/PROYECTOS/NEXUS%20IA/android/app/src/main/java/com/nexusia/mobile/voice/VoiceInputController.kt): coordinación STT/TTS, interlock anti-retroalimentación (detiene TTS antes de abrir el micrófono y suprime la lectura automática durante el dictado), modos **Confirmación** (predeterminado) y **Envío directo** (opcional), feedback háptico/sonoro discreto (`AndroidVoiceFeedbackPerformer`), parada inmediata en `ON_STOP` y punto de entrada `onExternalTriggerActivated()` preparado para un futuro botón físico BLE de **Nexus IA Watch** (sin código Bluetooth todavía).

### 2.2 Integración UI, ViewModel y red

- [`BridgeRestClient.kt`](file:///c:/Users/emilio/Desktop/PROYECTOS/NEXUS%20IA/android/app/src/main/java/com/nexusia/mobile/data/network/BridgeRestClient.kt): envío de `input_source="voice"` conservando `client_request_id`, deduplicación y cabeceras Bearer sobre HTTPS.
- [`NexusViewModel.kt`](file:///c:/Users/emilio/Desktop/PROYECTOS/NEXUS%20IA/android/app/src/main/java/com/nexusia/mobile/ui/viewmodel/NexusViewModel.kt): integración con `VoiceInputController`, lectura automática deduplicada por `job_id`, sincronización honesta del estado de trabajo y liberación completa en `onCleared()`.
- [`HomeScreen.kt`](file:///c:/Users/emilio/Desktop/PROYECTOS/NEXUS%20IA/android/app/src/main/java/com/nexusia/mobile/ui/screens/HomeScreen.kt): botón central de micrófono con animación discreta, los 10 estados reales, transcripción parcial en vivo, tarjeta editable de confirmación, botones **Cancelar**, **Detener voz** y **Repetir última**.
- [`ConversationScreen.kt`](file:///c:/Users/emilio/Desktop/PROYECTOS/NEXUS%20IA/android/app/src/main/java/com/nexusia/mobile/ui/screens/ConversationScreen.kt): botones **Escuchar / Detener** por respuesta, etiqueta `voz` en mensajes dictados y acceso rápido al micrófono.
- [`SettingsScreen.kt`](file:///c:/Users/emilio/Desktop/PROYECTOS/NEXUS%20IA/android/app/src/main/java/com/nexusia/mobile/ui/screens/SettingsScreen.kt): sección completa **Voz y audio** (idioma, modo de envío con aviso explícito sobre aprobaciones manuales, lectura automática, selector de voz, velocidad, tono, vibración, sonidos, prueba de micrófono, prueba TTS y estado sin conexión).
- [`MainActivity.kt`](file:///c:/Users/emilio/Desktop/PROYECTOS/NEXUS%20IA/android/app/src/main/java/com/nexusia/mobile/MainActivity.kt) y [`AndroidManifest.xml`](file:///c:/Users/emilio/Desktop/PROYECTOS/NEXUS%20IA/android/app/src/main/AndroidManifest.xml): permiso `RECORD_AUDIO` solicitado únicamente al pulsar el micrófono y cierre inmediato del micrófono al pasar la app a segundo plano (`ON_STOP`).
- Documentación técnica y privacidad: [`fase6_voz.md`](file:///c:/Users/emilio/Desktop/PROYECTOS/NEXUS%20IA/docs/fase6_voz.md) y [`android/README.md`](file:///c:/Users/emilio/Desktop/PROYECTOS/NEXUS%20IA/android/README.md).
- APK compilado: [`app-debug.apk`](file:///c:/Users/emilio/Desktop/PROYECTOS/NEXUS%20IA/android/app/build/outputs/apk/debug/app-debug.apk) (`16,86 MB`, `v0.6.0-beta`, `versionCode = 2`).

---

## 3. Resultados de pruebas automáticas (**53 / 53** aprobadas)

| Conjunto de pruebas | Entorno | Ejecutadas | Fallos | Cobertura clave |
| :--- | :--- | :---: | :---: | :--- |
| **Nexus IA Bridge (regresión completa + ACP en vivo)** | Python `server/.venv` | 24 | 0 | Auth, anti-spoofing Tailscale, proyectos, streaming, aprobaciones, cancelación, replay, redacción |
| `BridgeRestClientTest` | Android JVM | 4 | 0 | Bearer, deduplicación, clasificación HTTP 401/403/409, `input_source="voice"` |
| `CodeBlockParserTest` | Android JVM | 2 | 0 | Renderizado de bloques de código y texto |
| `ServerUrlAndPolicyTest` | Android JVM | 4 | 0 | HTTPS obligatorio, WSS, backoff exponencial |
| `SpeechTextSanitizerTest` | Android JVM | 5 | 0 | Omisión honesta de bloques de código, URLs, rutas largas, respuestas vacías |
| `VoiceInputControllerTest` | Android JVM | 10 | 0 | Permiso denegado, estados reales, errores, cancelación, transcripción vacía, confirmación vs envío directo, interlock STT/TTS, interrupción `AudioFocus`, persistencia, `ON_STOP` / `destroy`, trigger BLE |
| `NexusViewModelTest` | Android JVM | 4 | 0 | Validación HTTPS/token, borrado de credenciales, confirmación por voz + reintento deduplicado (`client_request_id`), envío directo + parada en segundo plano |
| **TOTAL** | **Bridge + Android** | **53** | **0** | **100 % en verde (35 previas + 18 nuevas de Fase 6)** |

---

## 4. Resultados de pruebas reales en Poco F6 (4G/5G, WiFi desactivado)

Confirmadas físicamente por el usuario y contrastadas en la base de datos real [`nexus_bridge_remote.db`](file:///c:/Users/emilio/Desktop/PROYECTOS/NEXUS%20IA/server/data/nexus_bridge_remote.db):

| Prueba física | Resultado | Evidencia verificada |
| :--- | :---: | :--- |
| Instalación actualización `v0.6.0-beta` conservando credenciales Keystore | ✅ Superada | Conexión HTTPS/WSS directa a `desktop-j9dm6jh.tailfe2bd9.ts.net` |
| Permiso `RECORD_AUDIO` + prueba micrófono + estado local sin conexión | ✅ Superada | Poco F6 detectó `AVAILABLE_ON_DEVICE` (reconocimiento local sin conexión) |
| Prueba TTS y lectura manual/automática con omisión de código | ✅ Superada | Job `1e04404e` (`input_source="voice"`, `completed`) |
| Modo confirmación (dictado en vivo, edición, envío) + etiqueta `voz` | ✅ Superada | Job `4af3ec23` (`input_source="voice"`, `completed`) |
| Cancelación de grabación y **Repetir última** instrucción | ✅ Superada | Job `ed58e82e` (`input_source="voice"`, `completed`) |
| Anti-retroalimentación STT/TTS (pulsar micro detiene TTS) | ✅ Superada | Verificado por usuario y prueba unitaria |
| Modo envío directo + **mantenimiento obligatorio de aprobación manual** | ✅ Superada | Job `a21c8622` (`input_source="voice"`, `completed`) requirió aprobación manual `bf2a2818` (`run_command`, `allow_once`) |
| Cierre del micrófono en segundo plano y persistencia de ajustes de voz | ✅ Superada | Verificado tras reinicio de la app |

---

## 5. Seguridad, privacidad e incidencias observadas

- **Cero fugas de credenciales:** verificación automática tras las pruebas reales en `bridge.log` (`LOG_LEAK=False`) y `nexus_bridge_remote.db` (`DB_LEAK=False`).
- **Red privada intacta:** `tailscale serve status` sigue estrictamente en `tailnet only` (sin Funnel ni puertos en el router) y el servidor continúa bloqueando peticiones no autorizadas (`403`).
- **Sin escucha permanente ni transmisión de audio:** el micrófono solo se abre por acción del usuario, se cierra en `ON_STOP` y nunca envía audio al servidor.
- **Incidencias / observaciones reales anotadas:**
  1. **Pausa de Tailscale al cambiar de WiFi a 4G/5G en Xiaomi/HyperOS:** al apagar el WiFi, HyperOS dejó brevemente la VPN de Tailscale en estado `offline`; reactivar Tailscale en el teléfono restableció la conexión de inmediato. Recomendación práctica para uso diario: configurar Tailscale sin restricciones de batería en HyperOS.
  2. **Términos técnicos en inglés dictados en `es-ES`:** el motor local en español transcribió *"echo NEXUS_VOZ_OK con run_command"* como *"hecho Nexus voz ok con room command"*. Aunque Antigravity comprendió la intención y pidió autorización manual correctamente, confirma el acierto de mantener **Modo confirmación (editable)** como predeterminado para dictados técnicos.

---

## 6. Estado del proyecto y siguiente paso

Quedan completadas y verificadas las **Fases 1 a 6**. No se han añadido funciones de Bluetooth/reloj ni servicios de pago, y la consola web provisional sigue disponible como alternativa de diagnóstico.

Quedo a la espera de tu autorización explícita para iniciar la **Fase 7** (gestión avanzada de proyectos, agentes y conversaciones según las interfaces disponibles).
