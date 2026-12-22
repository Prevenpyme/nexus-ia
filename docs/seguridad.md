# Modelo de Seguridad — Nexus IA Bridge

## Principios aplicados desde la Fase 2

1. **Sin exposición pública ni apertura de puertos en el router:**
   - El servidor se enlaza exclusivamente a `127.0.0.1` por defecto.
   - `BridgeConfig` bloquea direcciones comodín (`0.0.0.0`, `::`, `*`) y cualquier IP pública.
   - En la Fase 3 (Tailscale), solo se permitirá enlazar a la IP privada concreta de la interfaz Tailscale (`100.64.0.0/10`) mediante habilitación explícita (`NEXUS_IA_ALLOW_NON_LOOPBACK=1`).

2. **Autenticación obligatoria fail-closed sin credenciales en código:**
   - El token Bearer debe proporcionarse exclusivamente por variable de entorno (`NEXUS_IA_API_TOKEN`) o mediante un fichero externo fuera del repositorio (`NEXUS_IA_API_TOKEN_FILE`).
   - El servidor rechaza arrancar si el token falta o tiene menos de 24 caracteres.
   - `load_config()` rechaza explícitamente archivos JSON que contengan claves `api_token` o `token`.
   - Verificación en tiempo constante mediante `hmac.compare_digest`.
   - En WebSockets, el token se envía por cabecera `Authorization: Bearer` o en el primer frame JSON (`{"type": "auth", "token": "..."}`), evitando exponer credenciales en la URL o logs de acceso.
   - La documentación interactiva pública de FastAPI (`/docs`, `/redoc`, `/openapi.json`) permanece deshabilitada para reducir la superficie expuesta sin autenticación.

3. **Restricción estricta de proyectos y ausencia de ejecución arbitraria:**
   - Solo se puede operar sobre proyectos declarados explícitamente en `allowed_projects`, validados y canonicalizados (`Path.resolve(strict=True)`).
   - No existe ningún endpoint para ejecutar comandos del sistema ni leer/escribir rutas arbitrarias desde la API.
   - Los intentos de acceso a proyectos no autorizados devuelven HTTP `403` y se registran en auditoría.

4. **Autorizaciones interactivas preservadas y denegación segura:**
   - `AcpBackend` arranca `agy acp --process-per-session` en modo `default` (o `plan`), **sin** `--dangerously-skip-permissions` ni autoaprobación global.
   - `POST /api/v1/approvals/{approval_id}/decision` solo acepta `allow_once` o `reject` (rechaza con HTTP `422` cualquier intento de `allow_always`).
   - Cada solicitud pendiente expira tras `approval_timeout_seconds` (por defecto 120 s) aplicando **denegación segura automática (`reject` / `expired_denied`)**.
   - Si el trabajo se cancela o el servidor se reinicia mientras hay una solicitud pendiente, se marca como `cancelled_denied` / `expired_denied` y se deniega.
   - `HeadlessStreamBackend` mantiene estrictamente la política de seguridad y nunca debilita permisos al cambiar de adaptador.

5. **Coordinación de concurrencia en workspaces:**
   - Antes de lanzar un trabajo, `BridgeOrchestrator` comprueba mediante `paths_overlap()` (`os.path.commonpath`) si existe otro trabajo activo sobre la misma carpeta o sobre una carpeta padre/hija solapada.
   - Si existe conflicto, bloquea la ejecución con HTTP `409 Conflict` y registra `workspace_conflict_blocked` en auditoría.

6. **Auditoría y redacción de información sensible:**
   - Todas las operaciones relevantes (`server_startup`, `auth_failed`, `ws_auth_failed`, `project_access_denied`, `conversation_created`, `instruction_submitted`, `instruction_deduplicated`, `workspace_conflict_blocked`, `approval_requested`, `approval_decision`, `approval_timeout_denied`, `job_cancel_requested`, `job_completed`, `job_failed`) se persisten en la tabla `audit_log` de SQLite.
   - `redact_sensitive()` y el filtro de logging eliminan automáticamente tokens Bearer, claves de API (`AIza...`, `sk-...`, `ya29...`, `ghp_...`), contraseñas y claves sensibles antes de escribir en base de datos o consola.
