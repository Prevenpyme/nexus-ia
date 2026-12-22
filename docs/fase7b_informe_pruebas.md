# Informe de Pruebas — Fase 7B (Auto-descubrimiento de Proyectos y Explorador Solo Lectura)

**Fecha:** 20 de diciembre de 2026  
**Versiones probadas:** `Nexus IA Bridge v0.7.5` · `Nexus IA Mobile v0.7.5-beta` (`versionCode = 4`)

---

## 1. Pruebas automáticas (**71 / 71** en verde, 0 fallos)

| Suite | Entorno | Ejecutadas | Fallos | Cobertura verificada |
| :--- | :--- | :---: | :---: | :--- |
| `test_acp_live.py` | Python `server/.venv` | 1 | 0 | Integración ACP en vivo, aprobaciones, cancelación y recuperación |
| `test_bridge_api_and_ws.py` | Python `server/.venv` | 6 | 0 | REST, WebSockets, idempotencia, replay, aprobaciones, conflictos |
| `test_headless_backend.py` | Python `server/.venv` | 3 | 0 | Adaptador alternativo seguro sin debilitar permisos |
| `test_remote_and_web_ui.py` | Python `server/.venv` | 6 | 0 | Tailscale anti-spoofing, IP allowlist, redacción logs, consola web |
| `test_security_and_config.py` | Python `server/.venv` | 8 | 0 | Fail-closed tokens, bind host, modos seguros, solapamiento rutas |
| `test_phase7_command_center.py` | Python `server/.venv` | 5 | 0 | Migraciones SQLite, proyectos, conversaciones, cola, concurrencia, ACP fork/list |
| **`test_phase7b_explorer_and_discovery.py`** | Python `server/.venv` | **4** | **0** | Auto-descubrimiento Git y no-Git, refresco en vivo, deduplicación, exclusiones, bloqueo traversal `..`, bloqueo **NTFS Junction** Windows, bloqueo `.env`/claves privadas disfrazadas en `.txt`, redacción de secretos en código y Git diffs, solo lectura |
| `BridgeRestClientTest` | Android JVM | 5 | 0 | Bearer, deduplicación, `input_source="voice"`, HTTP 401/403/409/502, `enqueue_if_busy` |
| `CodeBlockParserTest` | Android JVM | 2 | 0 | Bloques de código y texto |
| `NexusViewModelTest` | Android JVM | 4 | 0 | Validación HTTPS/token, Keystore wipe, voz confirmación + directo + `ON_STOP` |
| `ServerUrlAndPolicyTest` | Android JVM | 4 | 0 | HTTPS obligatorio, WSS, backoff exponencial |
| `SpeechTextSanitizerTest` | Android JVM | 5 | 0 | Omisión honesta de bloques de código y URLs |
| `VoiceInputControllerTest` | Android JVM | 10 | 0 | Permisos, estados, errores, cancelación, interlock STT/TTS, `AudioFocus`, persistencia, BLE trigger |
| `Phase7CommandCenterTest` | Android JVM | 5 | 0 | Comandos `Nexus`, confirmación manual obligatoria, diccionario, plantillas, diagnóstico 6 estados |
| **`Phase7bExplorerTest`** | Android JVM | **3** | **0** | Resaltado de sintaxis (Kotlin/diff), formato tamaños, cliente REST explorador/Git/descargas y clasificación HTTP 403 |
| **TOTAL** | **Bridge + Android** | **71** | **0** | **100 % superadas (64 previas + 7 nuevas de Fase 7B)** |

---

## 2. Verificación física en Poco F6 (datos móviles 4G/5G)

- **Confirmadas en vivo con evidencia en `nexus_bridge_remote.db` y `audit_log`:**
  - Actualización a `v0.7.5-beta` (`versionCode = 4`) conservando credenciales Android Keystore e historial.
  - Detección automática y visualización de los **16 proyectos reales** dentro de `C:\Users\emilio\Desktop\PROYECTOS` (con y sin Git) más los 2 sandboxes aislados (`18` en total).
  - Exploración de árbol de carpetas (`explorer_tree`: 4 consultas) y lectura de estado Git (`explorer_git_read`: 4 consultas) sobre proyectos reales (`NOVACAEWEB`, `GHOST AND GOBLINS`, `ANTIGRAVITY MOBILE`).
  - Envío y ejecución real por **voz** sobre proyecto real (`NOVACAEWEB`, job `6627b249`, `input_source="voice"`, estado `completed`).
  - Seguridad post-prueba: cero fugas de token en `bridge.log` (`LOG_LEAK=False`) y base de datos (`DB_LEAK=False`).
- **Pruebas físicas pospuestas por el usuario para una validación posterior** (*cubiertas ya por pruebas automáticas*): creación en vivo de carpeta nueva en Windows, apertura física de PDF/imagen, descarga física a `Descargas/NexusIA/` y comprobación manual de archivo `.env` bloqueado desde el teléfono.
