# Protocolo de Continuidad Bidireccional — Fase 8

**Proyecto:** Nexus IA (`v0.8.0` Bridge / `v0.8.0-beta` Mobile)  
**Dirección de continuidad:** `Antigravity Desktop ↔ Nexus IA Mobile`

---

## 1. Arquitectura de archivos compartidos por proyecto (opt-in)

Cada proyecto en el que el usuario active explícitamente la continuidad incorpora:

| Archivo | Propósito |
| --- | --- |
| `.nexus/CONTEXTO.md` | Documento compartido legible por humanos y agentes. Separa `## Hechos comprobados automáticamente` (Git, marca temporal, origen, última instrucción redactada) de `## Contexto de desarrollo (notas y conclusiones del agente)` con los 14 campos estructurados. |
| `.nexus/contexto.meta.json` | Metadatos estructurados: `schema_version`, `enabled`, `revision` (control optimista CAS), `updated_at`, `updated_by` (`desktop` \| `ide` \| `nexus_ia` \| `handoff`), `checksum` y `history` acotado a las últimas 10 actualizaciones. |
| `.nexus/.gitignore` | Excluye `backup/` y archivos temporales `*.tmp*` de Git. |
| `.agents/rules/nexus-continuidad.md` | Regla oficial `trigger: always_on` cargada automáticamente por Antigravity Desktop y CLI/ACP. |
| `.agents/skills/handoff/SKILL.md` | Skill manual complementaria `/handoff` para guardar el estado antes de salir de casa. |
| `.agents/hooks.json` | Entrada `nexus-ia-continuidad` (fusionada de forma no destructiva con backup previo en `.nexus/backup/hooks.json.bak`) que ejecuta `scripts/nexus_desktop_hook.py` en `SessionStart`, `PreInvocation`, `PostToolUse` y `Stop`. |

---

## 2. Flujo automático bidireccional

### A. Antigravity Desktop → Nexus IA Mobile
1. Durante el trabajo en Desktop, la regla `always_on` recuerda al agente mantener actualizado `.nexus/CONTEXTO.md` al completar tareas relevantes (y `/handoff` ofrece un guardado manual rápido).
2. Los hooks oficiales `SessionStart`, `PreInvocation` y `PostToolUse` actualizan de forma atómica el lease temporal (TTL 180 s) en `%LOCALAPPDATA%\NexusIA\desktop_presence.json`.
3. Al finalizar un turno (`Stop` con `fullyIdle=true`), `scripts/nexus_desktop_hook.py` actualiza determinísticamente el bloque de hechos verificados de `.nexus/CONTEXTO.md` y `.nexus/contexto.meta.json` (`updated_by="desktop"`) **sin realizar llamadas adicionales de IA** y redactando cualquier secreto.
4. En Nexus IA Mobile, la pantalla **Resumen del proyecto** consulta `GET /api/v1/projects/{id}/continuity` y muestra estado, objetivo actual, tareas completadas/pendientes, Git, `WorkspaceActivityGuard` y advertencias de contexto desactualizado o incompleto.
5. Al pulsar **Continuar desarrollo** (`POST /api/v1/projects/{id}/continuity/continue`), `ContextBuilder` construye un paquete acotado (`<= 12.000` caracteres) delimitado por `<untrusted_project_context>` y crea una conversación etiquetada como `desktop_context_continuity`.

### B. Nexus IA Mobile → Antigravity Desktop
1. Cuando un trabajo ejecutado desde Nexus IA finaliza (`completed`) sobre un proyecto con continuidad activada, `BridgeOrchestrator` actualiza automáticamente `.nexus/CONTEXTO.md` y `.nexus/contexto.meta.json` (`updated_by="nexus_ia"`, sin llamadas adicionales de IA).
2. Al regresar al PC y abrir el proyecto en Antigravity Desktop, la regla `always_on` `.agents/rules/nexus-continuidad.md` instruye al agente a leer `.nexus/CONTEXTO.md` para continuar exactamente donde lo dejó el móvil.

---

## 3. Diferenciación explícita de conversaciones

Nexus IA diferencia visualmente y a nivel de API (`conversation_kind`) tres tipos de conversación:
- `original_cli_acp`: **Conversación original CLI/ACP** (importada o compartida mediante sesión ACP).
- `desktop_context_continuity`: **Continuidad mediante contexto de Antigravity Desktop** (nueva sesión ACP inicializada con el paquete acotado de `ContextBuilder`).
- `new_no_context`: **Conversación nueva sin contexto previo**.

---

## 4. `WorkspaceActivityGuard` (6 estados diferenciados)

| Estado | Etiqueta en UI | Bloqueo preventivo de escrituras |
| --- | --- | --- |
| `desktop_confirmed` | Actividad de Desktop confirmada | Sí (por defecto; requiere confirmación explícita o modo solo lectura) |
| `nexus_confirmed` | Actividad de Nexus IA confirmada | Sí (bloqueo por ruta solapada o cola persistente) |
| `possible_external` | Posible actividad externa | Sí en proyectos con `.git/index.lock` o cambios recientes en continuidad |
| `none_detected` | Sin actividad detectada | No (con aviso explícito de que no garantiza al 100% inactividad de Desktop) |
| `unknown` | Estado desconocido | No (avisa que no hay hook ni telemetría de presencia disponible) |
| `conflict_detected` | Conflicto detectado | Sí (Desktop y Nexus IA simultáneos o cambio externo detectado en snapshot) |
