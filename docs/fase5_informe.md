# Informe Final — Fase 5: Nexus IA Mobile, HTTPS Privado y Mantenimiento de Seguridad

**Proyecto:** Nexus IA (`Nexus IA Bridge` v0.3.0 · `Nexus IA Mobile` v0.5.0-beta / `com.nexusia.mobile`)  
**Repositorio:** `C:/Users/emilio/Desktop/PROYECTOS/NEXUS IA`  
**Fecha:** 20 de diciembre de 2026  
**Estado:** **Fase 5 completada y verificada** — 24/24 pruebas de Bridge + 11/11 pruebas unitarias Android + pruebas reales confirmadas en Poco F6 sobre 4G/5G con HTTPS/WSS.

---

## 1. Mantenimiento previo de Nexus IA Bridge (`server/.venv`)

- **Copia de seguridad previa creada:** `%LOCALAPPDATA%\NexusIA\backups\pre_phase5_20261220_103819\` (configs, SQLite completa, lanzador `.pyw` y snapshot `global_pip_freeze_before.txt`).
- **Entorno virtual exclusivo:** Creado en `server/.venv` (sin modificar el entorno Python global), con dependencias directas y transitivas verificadas (`pip check: No broken requirements found`) y fijadas en [server/requirements.lock.txt](file:///C:/Users/emilio/Desktop/PROYECTOS/NEXUS%20IA/server/requirements.lock.txt) y [server/requirements.txt](file:///C:/Users/emilio/Desktop/PROYECTOS/NEXUS%20IA/server/requirements.txt):
  - `fastapi 0.168.3`, `starlette 1.11.2` (resuelve CVE-2024-47874), `h11 0.16.0` (resuelve CVE-2025-43859), `certifi 2026.11.20`, `uvicorn 0.58.0`, `pydantic 2.14.4`, `httpx 0.29.0`, `websockets 17.4`.
- **Arranque automático actualizado:** `NexusIABridge` (`RunLevel=Limited`, sin administrador, sin consola) migrado a `server\.venv\Scripts\pythonw.exe`.
- **Procedimiento de restauración (rollback):** Documentado en [docs/mantenimiento_y_restauracion.md](file:///C:/Users/emilio/Desktop/PROYECTOS/NEXUS%20IA/docs/mantenimiento_y_restauracion.md).

---

## 2. Configuración HTTPS privada mediante Tailscale Serve

- **Dominio privado MagicDNS + Let's Encrypt:** `https://desktop-j9dm6jh.tailfe2bd9.ts.net` (`tailnet only`).
- **Exposición pública nula:** `tailscale funnel status` confirma que **no hay Funnel público** y no hay puertos abiertos en el router.
- **Sin puertos HTTP en claro en red:** `Nexus IA Bridge` escucha exclusivamente en `127.0.0.1:8765`, detrás de `tailscale serve --bg --https=443 http://127.0.0.1:8765`.
- **Protección anti-spoofing verificada:**
  - `proxy_headers=False` explícito en Uvicorn (hallazgo crítico detectado y corregido con prueba automática `test_tailscale_proxy_headers_anti_spoofing`).
  - Solo se inspeccionan `Tailscale-User-Login` (`ecifuenteslloret@gmail.com`) y la **última IP** de `X-Forwarded-For` (`100.82.31.119`) cuando el socket TCP real proviene de loopback `127.0.0.1`.
  - Verificado en vivo (y en captura del usuario desde Chrome de Windows `100.120.112.46`): un dispositivo no autorizado recibe **`403 Forbidden`** por HTTPS y cierre **`4403`** por WSS, aun teniendo certificado TLS válido.

---

## 3. Aplicación Android nativa: Nexus IA Mobile (`android/`)

- **Identificador:** `com.nexusia.mobile` · **Versión:** `0.5.0-beta` (`versionCode = 1`).
- **Herramientas verificadas en Windows 11 (sin instalar herramientas adicionales):** OpenJDK `21.0.6` (Android Studio JBR), Android SDK `compileSdk 35 / minSdk 26`, Gradle Wrapper `8.12` (Kotlin DSL).
- **Identidad visual:** **Nexus IA** · *"Tu inteligencia artificial, siempre contigo."* · Tema oscuro, violeta y azul eléctrico, iconografía minimalista, icono adaptativo provisional ([ic_launcher_foreground.xml](file:///C:/Users/emilio/Desktop/PROYECTOS/NEXUS%20IA/android/app/src/main/res/drawable/ic_launcher_foreground.xml)), 100% en español, botones grandes para uso con una mano optimizados para Poco F6.
- **Arquitectura MVVM implementada:**
  - [BridgeModels.kt](file:///C:/Users/emilio/Desktop/PROYECTOS/NEXUS%20IA/android/app/src/main/java/com/nexusia/mobile/data/model/BridgeModels.kt): Contratos REST/WSS y errores tipados (`NetworkError`, `AuthError`, `AuthorizationError`, `ConflictError`, `ExecutionError`, `ConfigurationError`).
  - [SecureCredentialStore.kt](file:///C:/Users/emilio/Desktop/PROYECTOS/NEXUS%20IA/android/app/src/main/java/com/nexusia/mobile/data/security/SecureCredentialStore.kt): Cifrado **Android Keystore AES-256-GCM**, validación estricta `https://` y borrado completo de clave y preferencias.
  - [BridgeRestClient.kt](file:///C:/Users/emilio/Desktop/PROYECTOS/NEXUS%20IA/android/app/src/main/java/com/nexusia/mobile/data/network/BridgeRestClient.kt) y [BridgeWebSocketManager.kt](file:///C:/Users/emilio/Desktop/PROYECTOS/NEXUS%20IA/android/app/src/main/java/com/nexusia/mobile/data/network/BridgeWebSocketManager.kt): OkHttp con TLS estricto del sistema, WSS con backoff exponencial (`1s → 2s → 4s → 8s → 15s`), replay por `since_seq` y deduplicación por `client_request_id`.
  - [NetworkMonitor.kt](file:///C:/Users/emilio/Desktop/PROYECTOS/NEXUS%20IA/android/app/src/main/java/com/nexusia/mobile/data/network/NetworkMonitor.kt) y [CodeBlockParser.kt](file:///C:/Users/emilio/Desktop/PROYECTOS/NEXUS%20IA/android/app/src/main/java/com/nexusia/mobile/data/parser/CodeBlockParser.kt).
  - [NexusViewModel.kt](file:///C:/Users/emilio/Desktop/PROYECTOS/NEXUS%20IA/android/app/src/main/java/com/nexusia/mobile/ui/viewmodel/NexusViewModel.kt) + las 5 pantallas Compose: [HomeScreen.kt](file:///C:/Users/emilio/Desktop/PROYECTOS/NEXUS%20IA/android/app/src/main/java/com/nexusia/mobile/ui/screens/HomeScreen.kt) (con botón central de micrófono preparado para Fase 6), [ProjectsScreen.kt](file:///C:/Users/emilio/Desktop/PROYECTOS/NEXUS%20IA/android/app/src/main/java/com/nexusia/mobile/ui/screens/ProjectsScreen.kt), [ConversationScreen.kt](file:///C:/Users/emilio/Desktop/PROYECTOS/NEXUS%20IA/android/app/src/main/java/com/nexusia/mobile/ui/screens/ConversationScreen.kt), [ActivityScreen.kt](file:///C:/Users/emilio/Desktop/PROYECTOS/NEXUS%20IA/android/app/src/main/java/com/nexusia/mobile/ui/screens/ActivityScreen.kt) y [SettingsScreen.kt](file:///C:/Users/emilio/Desktop/PROYECTOS/NEXUS%20IA/android/app/src/main/java/com/nexusia/mobile/ui/screens/SettingsScreen.kt).
- **APK instalable:** [app-debug.apk](file:///C:/Users/emilio/Desktop/PROYECTOS/NEXUS%20IA/android/app/build/outputs/apk/debug/app-debug.apk) (17,6 MB).
- **Seguridad Android:** `usesCleartextTraffic="false"`, `network_security_config.xml` estricto, `allowBackup="false"`, permisos mínimos (`INTERNET` y `ACCESS_NETWORK_STATE`), cero credenciales en código/APK y cero aprobaciones automáticas globales. Detalle completo en [docs/seguridad_fase5.md](file:///C:/Users/emilio/Desktop/PROYECTOS/NEXUS%20IA/docs/seguridad_fase5.md) y [docs/nexus_ia_mobile.md](file:///C:/Users/emilio/Desktop/PROYECTOS/NEXUS%20IA/docs/nexus_ia_mobile.md).

---

## 4. Resultados de pruebas automáticas y pruebas reales

### Pruebas automáticas (35/35 OK)
- **Nexus IA Bridge (`server/.venv`):** **24/24 OK** (las 23 anteriores incluida integración real `agy acp v1.6.1` + `test_tailscale_proxy_headers_anti_spoofing`).
- **Nexus IA Mobile (`gradlew.bat testDebugUnitTest`):** **11/11 OK** (`BridgeRestClientTest`: 3, `CodeBlockParserTest`: 2, `NexusViewModelTest`: 2, `ServerUrlAndPolicyTest`: 4).

### Pruebas reales en Poco F6 (4G/5G, WiFi desactivada) — Confirmadas por el usuario
- Instalación de `nexus-ia-mobile.apk` en Poco F6 (enviado por `adb push` tras cambio de cable debido a la restricción `INSTALL_FAILED_USER_RESTRICTED` de HyperOS en `adb install`).
- Conexión segura HTTPS/WSS contra `https://desktop-j9dm6jh.tailfe2bd9.ts.net` verificada.
- Selección de proyecto `Sandbox de Pruebas (Aislado)` y creación de conversación (`59584484`, *Resumen De README.TXT Y Kotlin*).
- Envío de instrucciones, streaming en tiempo real y renderizado de bloques de código (`a42783b3`, 729 caracteres).
- Flujo de autorización y cancelación de trabajo (`52069cac`, aprobación `258bf486` gestionada y cancelada limpiamente).
- Pérdida temporal de cobertura 4G/5G durante `1c4604d1` (1.542 caracteres sobre Android Keystore): el trabajo continuó en Windows, la app reconectó automáticamente y recuperó el historial sin duplicar la instrucción.
- Persistencia completa de URL HTTPS, token en Android Keystore, proyecto, conversación e historial al cerrar y volver a abrir la app.
- Dispositivo no autorizado bloqueado en vivo: acceso a `https://desktop-j9dm6jh.tailfe2bd9.ts.net` desde Chrome de Windows (`100.120.112.46`) devuelto con **`403 Forbidden: Acceso denegado: dispositivo no autorizado`**.
- **Auditoría final:** `TOKEN_IN_LOG: False`, `TOKEN_IN_AUDIT: False` (48 registros limpios en SQLite).

---

## 5. Mejoras futuras registradas (fuera del alcance de la Fase 5)

- **Arranque tras reinicio de Windows sin inicio de sesión interactivo:** Registrado en [docs/mantenimiento_y_restauracion.md](file:///C:/Users/emilio/Desktop/PROYECTOS/NEXUS%20IA/docs/mantenimiento_y_restauracion.md) para estudio futuro sin comprometer la seguridad ni las credenciales OAuth de Antigravity.
- **Fase 6 (siguiente paso autorizado solo bajo tu confirmación):** Reconocimiento de voz con `Android SpeechRecognizer` conectado al botón central de micrófono ya preparado en **Inicio**.
- **Fases posteriores:** Notificaciones avanzadas en segundo plano, gestión avanzada de múltiples proyectos/agentes y futura pasarela BLE para **Nexus IA Watch** (ESP32).
