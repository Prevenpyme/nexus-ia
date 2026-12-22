# Nexus IA — Centro de Mando: Proyectos, Conversaciones, Cola y Voz (Fase 7)

## 1. Gestión avanzada de proyectos autorizados

- **Seguridad estricta:** Solo se muestran y gestionan los proyectos explícitamente declarados en `allowed_projects` de `config.tailscale.json` / `config.local.json`. La API rechaza cualquier `project_id` no autorizado con HTTP `403`.
- **Metadatos y estadísticas persistentes (`project_metadata`):** alias personalizado, favoritos, fecha de último acceso, contador de conversaciones activas, trabajos en ejecución, trabajos en cola, autorizaciones pendientes y última actividad real.
- **UI en Nexus IA Mobile (`v0.7.0-beta`):** buscador por nombre/alias/descripción, filtros (*Todos, Favoritos, Activos, Recientes*), acceso rápido al último proyecto usado desde **Inicio**, y selección por voz mediante alias.

---

## 2. Gestión avanzada de conversaciones (Nexus IA + Antigravity CLI/ACP)

- **Ciclo completo:** creación con modelo/modo/razonamiento, renombrado, favoritas, archivado/desarchivado, buscador por título y dentro de mensajes (`/api/v1/messages/search`), bifurcación oficial vía ACP `session/fork` (`POST /api/v1/conversations/{id}/fork`) y eliminación con confirmación explícita (`confirm=true`).
- **Descubrimiento de conversaciones CLI/ACP:** `POST /api/v1/projects/{id}/discover-acp-conversations` consulta `session/list` en `agy acp` para el directorio autorizado e importa sesiones previas marcadas como `source_origin="acp_cli"`.
- **Diferenciación honesta:** las conversaciones privadas de **Antigravity Desktop** no son accesibles mediante ACP y la interfaz lo informa explícitamente.

---

## 3. Cola persistente de trabajos y concurrencia segura

- **Secuencial por proyecto / rutas solapadas:** nunca se ejecutan dos agentes simultáneos sobre el mismo proyecto ni sobre carpetas padre/hijo solapadas (`paths_overlap`).
- **Paralelo entre proyectos independientes:** hasta `max_concurrent_jobs` (configurable entre `1` y `4`, valor por defecto `2`).
- **Gestión de cola:** añadir a la cola (`enqueue_if_busy=true`), listar (`/api/v1/queue`), reordenar antes de ejecutar (`POST /api/v1/queue/reorder`) y cancelar trabajos pendientes (`POST /api/v1/jobs/{id}/cancel`).
- **Recuperación segura tras reinicio:**
  - Los trabajos que estaban `running` / `waiting_approval` / `cancelling` al caer el servidor pasan a `interrupted` con `recovery_required=true` y **nunca se repiten automáticamente**.
  - Los trabajos `queued` que nunca llegaron a iniciarse pasan a `paused_after_restart` con `recovery_required=true` para que el usuario decida manualmente si reanudarlos o cancelarlos (`POST /api/v1/jobs/{id}/acknowledge-recovery`).

---

## 4. Control por voz (`Nexus, …`), diccionario personal y plantillas

- **Prefijo explícito `Nexus`:** únicamente se evalúa cuando el usuario pulsa manualmente el botón del micrófono (sin escucha permanente ni activación por palabra clave).
  - Comandos soportados: seleccionar/cambiar proyecto (con pantalla de desambiguación si hay varias coincidencias), abrir última conversación, crear conversación nueva, consultar trabajos activos, leer última respuesta, mostrar autorizaciones pendientes y abrir configuración.
  - **Límite de seguridad:** cualquier frase de voz que solicite autorizar, rechazar, cancelar o eliminar **nunca se ejecuta por voz**; abre la pantalla correspondiente para confirmación manual.
- **Diccionario de voz:** lista configurable de términos técnicos y alias de proyecto; alimenta `RecognizerIntent.EXTRA_BIASING_STRINGS` en Android 13+ (API 33+) y ofrece sugerencias visibles que el usuario acepta o ignora manualmente (nunca reescribe en silencio comandos sensibles).
- **Plantillas locales:** 7 plantillas preinstaladas en español (editables, favoritas, creación y borrado) que siempre se cargan en el campo editable antes de enviarse.

---

## 5. Procedimiento de copia de seguridad y restauración SQLite

Antes de aplicar las migraciones de la Fase 7 se generó una copia de seguridad en:
`%LOCALAPPDATA%\NexusIA\backups\pre_phase7_20261220_124648\`

### Restauración en caso necesario
1. Detener la tarea `NexusIABridge` (finalizar `pythonw.exe` que ejecuta `start_nexus_bridge.pyw`).
2. Copiar `nexus_bridge_remote.db` y `config.tailscale.json` desde la carpeta de backup hacia `server/data/nexus_bridge_remote.db` y `server/config.tailscale.json`.
3. Iniciar de nuevo la tarea programada `NexusIABridge` (`Start-ScheduledTask -TaskName "NexusIABridge"`).
