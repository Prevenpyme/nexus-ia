# Informe de Validación Real de `agy acp` — Fase 2

**Fecha:** 20 de diciembre de 2026  
**Entorno:** Windows 11 · Python 3.12 · Directorio temporal completamente aislado (sin modificar otros proyectos).

## 1. Registro de actualización de la CLI oficial

| Comprobación | Resultado real |
| :--- | :--- |
| Versión previa de `agy` | **`1.1.27`** |
| Actualización ejecutada (`agy update`) | Exitosa (`✓ Verification successful`, `✓ Update successful`) |
| Nueva versión instalada (`agy --version`) | **`1.6.1`** |
| Autenticación cuenta Google (`agy login --status`) | **`Signed in (Google OAuth).`** (`exit 0`) |
| Disponibilidad de `agy acp --help` | **Disponible** (`Start the Agent Client Protocol (ACP) stdio server`, soporta `--process-per-session`, `--sandbox`, `--stdio`, `--add-dir`, `--agent`) |
| Disponibilidad de `agy conversations --help` | **Disponible** (`list`, `clean`, `compact`) |

## 2. Validación directa del protocolo JSON-RPC (`agy acp --process-per-session`)

Todas las pruebas se ejecutaron en un directorio temporal aislado (`%TEMP%\nexus_ia_acp_test_*`) posteriormente eliminado:

| Prueba | Método / Protocolo | Resultado real verificado |
| :--- | :--- | :--- |
| **1. Handshake JSON-RPC** | `initialize` (`protocolVersion: 1`) | **OK** — `Antigravity ACP Server v1.6.1`; capacidades verificadas: `loadSession`, `resume`, `close`, `load`, `list`, `fork`, `additionalDirectories`, `promptCapabilities: {image, audio, embeddedContext}`. |
| **2. Creación de sesión** | `session/new` | **OK** — `sessionId: 07e2bb50-88a7-4ee8-91cf-deda18ba1f5f`, modos disponibles: `default`, `accept-edits`, `auto`, `plan` (modo activo: `default`), catálogo completo de modelos (`gemini-4-neon-*`, `carbon`, `helium`, `hydrogen`, `orchestrator`, `claude-*`). |
| **3. Instrucción y streaming** | `session/prompt` + `session/update` | **OK** (3,48 s) — Eventos en tiempo real (`available_commands_update`, `usage_update`, `session_info_update`, `agent_message_chunk`), texto recibido: `Entendido: NEXUS_TEST_742.`, `stopReason: end_turn`. |
| **4A. Autorización interactiva (Rechazo)** | `session/request_permission` → `optionId: "deny"` | **OK** — El agente pausó `run_command` (`echo NEXUS_DENY_TEST`), ofreció opciones `allow` (`allow_once`) y `deny` (`reject_once`), y respetó el rechazo sin ejecutar el comando. |
| **4B. Autorización interactiva (Aprobación puntual)** | `session/request_permission` → `optionId: "allow"` | **OK** — Al responder `allow_once`, el comando `echo NEXUS_ALLOW_OK` se ejecutó y el agente devolvió la salida `NEXUS_ALLOW_OK`. |
| **5. Cancelación en vuelo** | `session/cancel` | **OK** — El turno largo terminó inmediatamente con `stopReason: "cancelled"` y el turno posterior en la **misma sesión** respondió `SESION_VIVA` (sesión intacta). |
| **6. Persistencia y recuperación en nuevo proceso** | Nuevo `agy acp` + `session/list` + `session/resume` | **OK** — El segundo proceso listó la sesión con título autogenerado `"Remember Secret Key NEXUS_TEST_742"`, la reanudó con `session/resume` y recordó exactamente `NEXUS_TEST_742`. |

## 3. Hallazgos operativos documentados durante la Fase 2

1. **Incompatibilidad de `starlette.testclient.TestClient` en el entorno preinstalado:** El entorno Python 3.12 tenía preinstalados `starlette 0.36.3` y `httpx 0.28.1` (donde `httpx` eliminó el argumento `app=`). En lugar de instalar/modificar paquetes sin autorización, la batería de pruebas levanta un servidor **Uvicorn real en `127.0.0.1:<puerto_libre>`** y verifica la pila TCP/HTTP/WebSocket real con `httpx.AsyncClient` y `websockets`, lo que ofrece incluso mayor fidelidad de prueba.
2. **Política de ejecución de PowerShell (`ExecutionPolicy`):** El sistema Windows bloquea la ejecución directa de archivos `.ps1` sin firmar. Todos los comandos de arranque y pruebas están documentados y probados directamente con `python`, sin alterar ninguna política de seguridad del sistema.
