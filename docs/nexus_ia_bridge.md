# Guía Técnica de Nexus IA Bridge

## 1. Requisitos e instalación

- **Sistema operativo:** Windows 11.
- **Python:** 3.12+ (paquetes verificados en `server/requirements.txt`: `fastapi`, `uvicorn`, `pydantic`, `websockets`, `httpx`; SQLite usa `sqlite3` de la biblioteca estándar).
- **Google Antigravity CLI:** `agy` v1.6.1+ autenticado con Google OAuth (`agy login --status`).

## 2. Configuración local segura (sin secretos en código)

1. Copia `server/config.example.json` a `server/config.local.json` (ignorado por `.gitignore`) y declara tus proyectos autorizados en `allowed_projects`.
2. Genera un token seguro (al menos 24 caracteres):
   ```powershell
   python -c "import secrets; print(secrets.token_urlsafe(36))"
   ```
3. Configura el token en la sesión actual (o en un archivo externo protegido con permisos NTFS mediante `NEXUS_IA_API_TOKEN_FILE`):
   ```powershell
   $env:NEXUS_IA_API_TOKEN = "<tu_token_generado>"
   ```
4. Arranca el servidor en modo local (`127.0.0.1:8765`):
   ```powershell
   $env:PYTHONPATH = "C:\Users\emilio\Desktop\PROYECTOS\NEXUS IA\server"
   python -m nexus_bridge.main server/config.local.json
   ```

> **Nota sobre PowerShell ExecutionPolicy:** Si Windows restringe la ejecución de scripts `.ps1` sin firmar, utiliza los comandos `python` anteriores directamente.

## 3. Referencia de la API REST v1

Todas las rutas `/api/v1/*` exigen cabecera `Authorization: Bearer <NEXUS_IA_API_TOKEN>`.

| Método | Ruta | Descripción |
| :--- | :--- | :--- |
| `GET` | `/health` | Comprobación mínima de vida (sin auth, sin datos sensibles). |
| `GET` | `/api/v1/status` | Estado del servidor, adaptador activo, capacidades, trabajos activos, aprobaciones pendientes y último `seq`. |
| `GET` | `/api/v1/projects` | Lista de proyectos autorizados y si su workspace está ocupado (`busy`, `active_job_id`). |
| `POST` | `/api/v1/conversations` | Crea una conversación en un proyecto autorizado (`project_id`, `title?`, `model?`, `mode?`). |
| `GET` | `/api/v1/conversations` | Lista conversaciones (opcionalmente filtradas por `project_id`). |
| `GET` | `/api/v1/conversations/{id}` | Detalle de una conversación. |
| `GET` | `/api/v1/conversations/{id}/history` | Historial completo: conversación, mensajes, trabajos, aprobaciones pendientes y `latest_event_seq`. |
| `POST` | `/api/v1/conversations/{id}/instructions` | Envía una instrucción (`text`, `client_request_id?`, `input_source`, `model?`, `mode?`). Devuelve `202 Accepted` con `{job, deduplicated}`. |
| `GET` | `/api/v1/jobs` | Lista trabajos (`active_only=true/false`, `conversation_id?`). |
| `GET` | `/api/v1/jobs/{job_id}` | Estado y resultado de un trabajo concreto. |
| `POST` | `/api/v1/jobs/{job_id}/cancel` | Solicita cancelación limpia del trabajo activo (`session/cancel` en ACP) y deniega aprobaciones pendientes. |
| `GET` | `/api/v1/approvals` | Lista solicitudes de autorización (`pending_only=true/false`, `conversation_id?`). |
| `POST` | `/api/v1/approvals/{approval_id}/decision` | Resuelve una autorización pendiente con `{"decision": "allow_once" | "reject", "reason": "..."}`. |
| `GET` | `/api/v1/events` | Recuperación REST de eventos (`since_seq`, `conversation_id?`, `limit`). |
| `GET` | `/api/v1/audit` | Historial de auditoría con datos sensibles redactados. |

## 4. Protocolo WebSocket (`/api/v1/ws`)

1. **Autenticación:**
   - Opción A (recomendada para OkHttp/Android): cabecera `Authorization: Bearer <token>` en el handshake HTTP Upgrade.
   - Opción B: enviar como primer mensaje JSON (en menos de 10 s):
     ```json
     {"type": "auth", "token": "<token>", "since_seq": 0, "conversation_id": null}
     ```
2. **Mensaje inicial del servidor (`ready`):**
   ```json
   {
     "type": "ready",
     "latest_event_seq": 42,
     "active_jobs": [...],
     "pending_approvals": [...]
   }
   ```
3. **Eventos en tiempo real y replay:**
   Cada evento tiene estructura uniforme:
   ```json
   {
     "type": "event",
     "event": {
       "seq": 43,
       "event_type": "text_delta | thought_delta | tool_update | approval_requested | approval_resolved | job_started | job_completed | job_cancelled | job_failed",
       "conversation_id": "...",
       "job_id": "...",
       "payload": {},
       "compact_summary": "Resumen corto <= 90 chars",
       "requires_action": false,
       "created_at": "2026-12-20T08:00:00Z"
     }
   }
   ```
4. **Comandos de cliente admitidos:**
   - `{"type": "ping"}` → responde `{"type": "pong"}`.
   - `{"type": "subscribe", "since_seq": 40, "conversation_id": "..."}` → filtra y reenvía eventos perdidos.

## 5. Ejecución de pruebas locales

```powershell
$env:PYTHONPATH = "C:\Users\emilio\Desktop\PROYECTOS\NEXUS IA\server"
# Pruebas unitarias e integración (rápidas y deterministas):
python -m unittest discover -s tests -p "test_*.py" -v

# Incluyendo prueba real extremo a extremo contra agy acp (en carpeta temporal aislada):
$env:NEXUS_IA_RUN_LIVE_ACP_TESTS = "1"
python -m unittest discover -s tests -p "test_*.py" -v
```
