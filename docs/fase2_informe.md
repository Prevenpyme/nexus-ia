# Informe de Fase 2 — Nexus IA Bridge

**Proyecto:** Nexus IA (`Nexus IA Bridge`, `Nexus IA Mobile`, `Nexus IA Watch`)  
**Ubicación del repositorio:** `C:/Users/emilio/Desktop/PROYECTOS/NEXUS IA`  
**Fecha:** 20 de diciembre de 2026  
**Estado:** **Fase 2 completada y verificada (18/18 pruebas aprobadas, incluida integración real extremo a extremo con `agy acp v1.6.1`).**

---

## 1. Resumen de entregables

1. **Nomenclatura oficial actualizada** en toda la documentación y código (`Nexus IA`, `Nexus IA Bridge`, `Nexus IA Mobile`, `Nexus IA Watch`), conservando el informe de Fase 1 actualizado en [fase1_viabilidad.md](file:///C:/Users/emilio/Desktop/PROYECTOS/NEXUS%20IA/docs/fase1_viabilidad.md).
2. **Validación real previa de `agy acp`** completada con éxito en entorno temporal aislado tras actualizar la CLI oficial (`1.1.27` → `1.6.1`).
3. **Nexus IA Bridge implementado** directamente en `C:/Users/emilio/Desktop/PROYECTOS/NEXUS IA` con la estructura acordada (`server/`, `android/`, `docs/`, `tests/`, `scripts/`), sin iniciar todavía el desarrollo de Android ni código específico de reloj.
4. **Cero programas adicionales ni paquetes nuevos instalados** y cero servicios de pago contratados: se utilizaron únicamente paquetes ya presentes en Python 3.12 (`fastapi 0.110.0`, `uvicorn 0.51.0`, `pydantic 2.13.4`, `httpx 0.28.1`, `websockets 16.1`) más `sqlite3` y `unittest` de la biblioteca estándar.

---

## 2. Validación inicial obligatoria de `agy acp`

Registro exacto (detallado también en [fase2_validacion_acp.md](file:///C:/Users/emilio/Desktop/PROYECTOS/NEXUS%20IA/docs/fase2_validacion_acp.md)):

| Verificación | Resultado | Evidencia |
| :--- | :---: | :--- |
| Versión inicial de `agy` | ✅ | `1.1.27` |
| Actualización oficial (`agy update`) | ✅ | `1.1.27` → **`1.6.1`** |
| Autenticación cuenta Google (`agy login --status`) | ✅ | `Signed in (Google OAuth).` (`exit 0`) |
| Disponibilidad `agy acp` y `agy conversations` | ✅ | Flags `--process-per-session`, `--sandbox`, `--stdio` activos |
| Handshake JSON-RPC `initialize` | ✅ | `Antigravity ACP Server v1.6.1`, `protocolVersion: 1` |
| Creación de sesión (`session/new`) | ✅ | Sesión aislada en modo `default`, catálogo de modelos completo |
| Instrucción + streaming `session/update` | ✅ | Streaming en tiempo real (`agent_message_chunk`, `usage_update`, `session_info_update`) en 3,48 s |
| Autorización interactiva (`session/request_permission`) | ✅ | Probado **rechazo** (`deny` → no ejecuta) y **aprobación puntual** (`allow_once` → ejecuta `echo NEXUS_ALLOW_OK`) |
| Cancelación en vuelo (`session/cancel`) | ✅ | Devolvió `stopReason: cancelled` y el turno siguiente en la misma sesión respondió `SESION_VIVA` |
| Persistencia y recuperación en nuevo proceso | ✅ | Nuevo `agy acp` listó (`session/list`), reanudó (`session/resume`) y recordó la clave `NEXUS_TEST_742` |

---

## 3. Estructura y arquitectura implementada

### Módulos principales de `server/nexus_bridge/`

- [config.py](file:///C:/Users/emilio/Desktop/PROYECTOS/NEXUS%20IA/server/nexus_bridge/config.py): Configuración tipada *fail-closed* (exige `NEXUS_IA_API_TOKEN` o `NEXUS_IA_API_TOKEN_FILE` ≥ 24 caracteres; prohíbe tokens en JSON; bloquea `0.0.0.0`/`::`/IPs públicas; permite solo modos seguros `default` y `plan`).
- [security.py](file:///C:/Users/emilio/Desktop/PROYECTOS/NEXUS%20IA/server/nexus_bridge/security.py): Verificación en tiempo constante (`hmac.compare_digest`), redacción recursiva de credenciales/tokens (`redact_sensitive`), canonicalización de carpetas autorizadas y detección de solapamiento padre/hijo (`paths_overlap`).
- [models.py](file:///C:/Users/emilio/Desktop/PROYECTOS/NEXUS%20IA/server/nexus_bridge/models.py): Esquemas Pydantic REST/WS, incluyendo metadatos compactos (`compact_summary`, `requires_action`, `input_source: text|voice|watch`) listos para **Nexus IA Mobile** y un futuro **Nexus IA Watch** por BLE.
- [database.py](file:///C:/Users/emilio/Desktop/PROYECTOS/NEXUS%20IA/server/nexus_bridge/database.py): Persistencia SQLite en modo WAL (`conversations`, `jobs`, `messages`, `events` con `seq` autoincremental, `approval_requests`, `audit_log`), índice único de idempotencia `(conversation_id, client_request_id)` y limpieza segura de registros huérfanos al reiniciar.
- [backends/base.py](file:///C:/Users/emilio/Desktop/PROYECTOS/NEXUS%20IA/server/nexus_bridge/backends/base.py): Interfaz abstracta **`AgentBackend`** completamente independiente de Google Antigravity para incorporar futuros proveedores de IA.
- [backends/acp_backend.py](file:///C:/Users/emilio/Desktop/PROYECTOS/NEXUS%20IA/server/nexus_bridge/backends/acp_backend.py): Adaptador principal **`AcpBackend`** sobre `agy acp --process-per-session` con manejo asíncrono no bloqueante de `session/request_permission`, cancelación `session/cancel` y reanudación automática `session/resume`/`session/load`.
- [backends/headless_backend.py](file:///C:/Users/emilio/Desktop/PROYECTOS/NEXUS%20IA/server/nexus_bridge/backends/headless_backend.py): Adaptador alternativo **`HeadlessStreamBackend`** sobre `agy -p --output-format stream-json`, garantizando que nunca añade `--dangerously-skip-permissions` ni debilita permisos.
- [orchestrator.py](file:///C:/Users/emilio/Desktop/PROYECTOS/NEXUS%20IA/server/nexus_bridge/orchestrator.py): Orquestador de trabajos desacoplados del WebSocket (desconectar el móvil no cancela el trabajo), bloqueo de workspaces solapados (`409 Conflict`), deduplicación por `client_request_id`, aprobaciones con **denegación segura automática por timeout** y hub de difusión con replay por `seq`.
- [app.py](file:///C:/Users/emilio/Desktop/PROYECTOS/NEXUS%20IA/server/nexus_bridge/app.py) y [main.py](file:///C:/Users/emilio/Desktop/PROYECTOS/NEXUS%20IA/server/nexus_bridge/main.py): API REST `/api/v1/*`, WebSocket autenticado `/api/v1/ws` (sin tokens en URL y sin Swagger público sin auth) y filtro de redacción en logs.

### Documentación y scripts entregados

- [README.md](file:///C:/Users/emilio/Desktop/PROYECTOS/NEXUS%20IA/README.md) y [android/README.md](file:///C:/Users/emilio/Desktop/PROYECTOS/NEXUS%20IA/android/README.md)
- [docs/arquitectura.md](file:///C:/Users/emilio/Desktop/PROYECTOS/NEXUS%20IA/docs/arquitectura.md)
- [docs/seguridad.md](file:///C:/Users/emilio/Desktop/PROYECTOS/NEXUS%20IA/docs/seguridad.md)
- [docs/nexus_ia_bridge.md](file:///C:/Users/emilio/Desktop/PROYECTOS/NEXUS%20IA/docs/nexus_ia_bridge.md)
- [docs/fase1_viabilidad.md](file:///C:/Users/emilio/Desktop/PROYECTOS/NEXUS%20IA/docs/fase1_viabilidad.md) y [docs/fase2_validacion_acp.md](file:///C:/Users/emilio/Desktop/PROYECTOS/NEXUS%20IA/docs/fase2_validacion_acp.md)
- [server/config.example.json](file:///C:/Users/emilio/Desktop/PROYECTOS/NEXUS%20IA/server/config.example.json) y [server/requirements.txt](file:///C:/Users/emilio/Desktop/PROYECTOS/NEXUS%20IA/server/requirements.txt)
- [scripts/generate_token.ps1](file:///C:/Users/emilio/Desktop/PROYECTOS/NEXUS%20IA/scripts/generate_token.ps1), [scripts/run_bridge.ps1](file:///C:/Users/emilio/Desktop/PROYECTOS/NEXUS%20IA/scripts/run_bridge.ps1), [scripts/run_tests.ps1](file:///C:/Users/emilio/Desktop/PROYECTOS/NEXUS%20IA/scripts/run_tests.ps1)

---

## 4. Resultados de las pruebas locales (18/18 OK)

Comando ejecutado:
```powershell
$env:PYTHONPATH = "C:\Users\emilio\Desktop\PROYECTOS\NEXUS IA\server"
$env:NEXUS_IA_RUN_LIVE_ACP_TESTS = "1"
python -m unittest discover -s tests -p "test_*.py" -v
```

**Resultado:** `Ran 18 tests in 40.372s — OK` (0 errores, 0 fallos, 0 omitidas).

| Suite | Pruebas | Cobertura verificada |
| :--- | :---: | :--- |
| [test_security_and_config.py](file:///C:/Users/emilio/Desktop/PROYECTOS/NEXUS%20IA/tests/test_security_and_config.py) | 8/8 OK | Token *fail-closed*, rechazo de `0.0.0.0`/IP pública, rechazo de modos inseguros, prohibición de tokens en JSON, redacción recursiva de secretos, verificación tiempo constante y solapamiento de rutas padre/hijo. |
| [test_headless_backend.py](file:///C:/Users/emilio/Desktop/PROYECTOS/NEXUS%20IA/tests/test_headless_backend.py) | 3/3 OK | Capacidades honestas (`interactive_approvals=False`), imposibilidad de añadir `--dangerously-skip-permissions` o modos inseguros. |
| [test_bridge_api_and_ws.py](file:///C:/Users/emilio/Desktop/PROYECTOS/NEXUS%20IA/tests/test_bridge_api_and_ws.py) | 6/6 OK | Autenticación HTTP y WS, proyectos autorizados (`403` en no autorizados), streaming WS, idempotencia (`deduplicated=True`), aprobaciones `allow_once`/`reject` (rechazo `422` a `allow_always`), timeout con **denegación segura (`expired_denied`)**, bloqueo de concurrencia en subcarpetas (`409`), cancelación, **desconexión móvil sin cancelar trabajo + replay por `since_seq`**, y auditoría sin fuga de tokens. |
| [test_acp_live.py](file:///C:/Users/emilio/Desktop/PROYECTOS/NEXUS%20IA/tests/test_acp_live.py) | 1/1 OK | **Integración real extremo a extremo** sobre Uvicorn + FastAPI + `AcpBackend` + `agy acp v1.6.1` en workspace temporal aislado: creación de sesión, streaming WebSocket real, autorización interactiva real de `run_command` (`echo NEXUS_LIVE_APPROVAL_OK`), cancelación real en vuelo y **reinicio completo de Nexus IA Bridge con recuperación automática de la sesión ACP y del contexto (`NEXUS_BRIDGE_909`)**. |

---

## 5. Incidencias menores detectadas y resueltas

1. **`starlette.testclient.TestClient` frente a `httpx 0.28.1` preinstalado:** En el entorno Python del equipo, `starlette 0.36.3` no es compatible con `TestClient` sobre `httpx 0.28.1`. En vez de modificar paquetes sin autorización, las pruebas levantan un servidor **Uvicorn real en `127.0.0.1`** con clientes `httpx.AsyncClient` y `websockets` reales (mayor realismo de red y cero instalaciones adicionales).
2. **Política de ejecución de scripts PowerShell (`ExecutionPolicy`):** El sistema restringe la ejecución directa de scripts `.ps1` sin firmar. No se modificó ninguna política de seguridad del sistema; se documentó la ejecución directa mediante `python` en [docs/nexus_ia_bridge.md](file:///C:/Users/emilio/Desktop/PROYECTOS/NEXUS%20IA/docs/nexus_ia_bridge.md).

---

## 6. Siguiente paso (pendiente de tu autorización)

**Fase 3 — Comunicación remota segura mediante Tailscale:**
- Instalar y configurar Tailscale en Windows 11 y en el teléfono Android (requerirá tu autorización para instalar Tailscale, ya que actualmente no está instalado en Windows 11).
- Enlazar **Nexus IA Bridge** exclusivamente a la IP privada de Tailscale (`100.x.y.z`, nunca `0.0.0.0` ni puertos en el router).
- Configurar firewall de Windows para permitir el puerto únicamente en la interfaz Tailscale y verificar conectividad segura desde datos móviles fuera de la red local.
