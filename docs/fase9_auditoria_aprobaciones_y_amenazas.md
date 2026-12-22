# Auditoría Prioritaria de Políticas de Aprobación y Análisis de Amenazas — Fase 9

**Fecha:** 2026-12-21  
**Alcance:** Revisión obligatoria previa a la habilitación del transporte Cloudflare Tunnel + Zero Trust Access.

---

## 1. Auditoría de políticas de aprobación (`Nexus IA Bridge v0.9.0`)

| Política | Estado en v0.9.0 | Herramientas autoaprobadas | Restricciones aplicadas en servidor |
| --- | --- | --- | --- |
| `manual` *(predeterminada)* | **Activa (por defecto)** | **Ninguna** | Toda herramienta requiere aprobación interactiva manual (`allow_once` o `reject`), con timeout a denegación segura. |
| `read_and_edit` | **Activa (endurecida)** | Únicamente `read_file`, `list_dir`, `find_by_name`, `grep_search`, `write_file`, `edit_file` | **Verificación estricta en servidor:** la ruta objetivo debe estar confinada dentro del proyecto autorizado del trabajo, sin symlinks/junctions, y **jamás** sobre archivos sensibles (`.env`, `*.key`, `*.pem`, `credentials*`, `.agents/hooks.json`, `bridge.token`, etc.). Si falta ruta verificable o es comando/borrado/MCP → **exige aprobación manual**. |
| `auto_all` | **DESHABILITADA en servidor y UI** | **Bloqueada (HTTP 403)** | Desactivada por seguridad antes de habilitar Cloudflare. Si existía guardada en SQLite desde Fase 8, al arrancar `v0.9.0` se degrada automáticamente a `manual` con registro en `audit_log`. Su reactivación requeriría autorización expresa futura. |

### Garantías adicionales aplicadas en el servidor
1. **Aplicación exclusiva en servidor:** un cliente modificado no puede activar `auto_all` ni eludir las comprobaciones de `read_and_edit`.
2. **Inmunidad frente al agente:** las herramientas de Antigravity ACP no tienen acceso a `PATCH /api/v1/settings/approval-policy` ni a `bridge_settings`.
3. **Auditoría completa:** todo cambio de política, intento rechazado de activar `auto_all` y cada autoaprobación en `read_and_edit` queda registrado en `audit_log`.

---

## 2. Análisis de amenazas específico (Cloudflare Tunnel + Zero Trust Access)

| Amenaza | Vector de ataque | Mitigación implementada en Nexus IA Bridge v0.9.0 |
| --- | --- | --- |
| **Acceso directo no autorizado al origen** | Conexión local o desde otra interfaz saltándose Cloudflare/Tailscale | Bridge escucha **exclusivamente en `127.0.0.1:8765`** (jamás `0.0.0.0`) y exige verificación de transporte (`Tailscale` o `Cloudflare JWT`) en middleware antes de las rutas protegidas. |
| **Suplantación de cabeceras Cloudflare (`Cf-Access-*`)** | Cliente local o proxy malicioso enviando `Cf-Access-Authenticated-User-Email` o un JWT falso | **Nunca** se confía en cabeceras de identidad sin verificar criptográficamente `Cf-Access-Jwt-Assertion` (firma **RS256** con claves públicas JWKS oficiales de Cloudflare, `iss`, `aud`, `exp`, `nbf`). |
| **Compromiso de un Service Token o pérdida del móvil** | Robo del teléfono o fuga de credenciales | Cada dispositivo tiene su propio **token individual revocable** en SQLite (almacenado solo como hash SHA-256) + Service Token individual en Cloudflare. Revocar en cualquiera de las dos capas corta el acceso al instante. |
| **Fuerza bruta de autenticación** | Intentos repetidos contra endpoints REST o WebSocket | **Rate limiting** deslizante en memoria por IP/dispositivo (bloqueo temporal HTTP `429` tras intentos fallidos repetidos + auditoría). |
| **Mezcla de políticas Tailscale vs Cloudflare** | Relajar las reglas de Tailscale al añadir Cloudflare | **Separación estricta de transportes:** las peticiones procedentes de Tailscale Serve siguen validando `allowed_client_ips` + `allowed_tailscale_users`; las de Cloudflare validan `Cf-Access-Jwt-Assertion` + `cloudflare_allowed_audiences` + `cloudflare_team_domain`. |
| **Fuga de credenciales en QR / logs / APK** | Captura de un QR de aprovisionamiento o inspección del APK | El aprovisionamiento genera un **código de un solo uso con caducidad de 5 minutos** que se canjea una sola vez por un token de dispositivo único; nunca hay secretos en el APK ni en logs. |
| **Abuso de descargas / path traversal / secretos** | Peticiones de archivos fuera de proyecto o `.env` | Se mantienen intactos el confinamiento canónico, bloqueo de symlinks/junctions, límite de 50 MB y defensa multicapa anti-secretos. |
