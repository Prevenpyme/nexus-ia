# Informe de Compatibilidad Real de Hooks, Reglas y Skills — Fase 8

**Proyecto:** Nexus IA  
**Fecha:** 2026-12-20  
**Versión de CLI verificada:** `agy` v1.6.1 (Windows 11)  
**Fuentes oficiales consultadas:**
- `https://antigravity.google/docs/hooks.md`
- `https://antigravity.google/docs/rules.md`
- Skill interna `agy-customizations` (`SKILL.md`)

---

## 1. Resumen ejecutivo

Antigravity ofrece tres mecanismos oficiales y documentados para compartir contexto y detectar actividad entre **Antigravity Desktop (App)** y **Antigravity CLI / ACP (Nexus IA Bridge)** sin acceder a bases de datos internas, credenciales privadas ni interfaces no documentadas:

1. **Reglas de proyecto (`.agents/rules/*.md` y `AGENTS.md`)**: soportadas oficialmente en Antigravity App (Desktop), Antigravity CLI/ACP y Antigravity IDE.
2. **Skills de proyecto (`.agents/skills/<nombre>/SKILL.md`)**: soportadas oficialmente en Desktop y CLI/ACP (usadas para `/handoff`).
3. **Hooks oficiales (`.agents/hooks.json` y `~/.gemini/config/hooks.json`)**: soportados oficialmente en Antigravity App (Desktop), Antigravity CLI/ACP y Antigravity IDE.

---

## 2. Matriz de verificación real (Documentado vs. Probado)

| Capacidad | Antigravity CLI / ACP (`agy` v1.6.1) | Antigravity App (Desktop) | Notas y evidencia |
| --- | --- | --- | --- |
| `.agents/rules/*.md` (`trigger: always_on`) | Oficial y soportado | Oficial y soportado | Límite de 24 KB por archivo y presupuesto agregado de 20.000 tokens. Requiere frontmatter YAML válido (`trigger: always_on`). |
| `AGENTS.md` / `GEMINI.md` | Oficial y soportado | Oficial y soportado | Siempre activo en el workspace sin frontmatter obligatorio. |
| `.agents/skills/handoff/SKILL.md` (`/handoff`) | Oficial y soportado | Oficial y soportado | Flujo manual complementario para guardar estado antes de cambiar de dispositivo. |
| `.agents/hooks.json` (`SessionStart`, `PreInvocation`, `PostToolUse`, `Stop`) | **Verificado en vivo** en Windows 11 (`3` eventos capturados: `SessionStart`, `PreInvocation`, `Stop`) | **Documentado oficialmente** (pendiente de confirmación física en Paso 7 sobre `sandbox-pruebas`) | En Antigravity Desktop, `.agents/hooks.json` permanece bloqueado en *Restricted Mode* hasta que el usuario confía en la carpeta (*Workspace Trust*). |
| Identificación de origen (`Desktop` vs `CLI/ACP`) | **Verificado en vivo**: `transcriptPath` contiene `\.gemini\antigravity-cli\` | **Documentado oficialmente**: `transcriptPath` contiene `\.gemini\antigravity\` (y `\.gemini\antigravity-ide\` en IDE) | Permite distinguir inequívocamente si el hook lo disparó Desktop o Nexus IA (CLI/ACP) sin tocar bases de datos internas. |
| Ejecución de hooks en Windows | **Verificado en vivo** mediante `cmd.exe` ejecutando `server\.venv\Scripts\python.exe` | **Documentado oficialmente** (`cmd.exe` en Windows) | Se recomienda invocar explícitamente el intérprete Python del entorno virtual de Nexus IA con comillas absolutas. |
| Acceso directo a conversaciones privadas de Desktop | **No disponible** por interfaz oficial | **No disponible** para clientes externos | Se respeta estrictamente: no se accede a bases de datos internas ni a logs privados. La continuidad usa `.nexus/CONTEXTO.md`. |
| Exclusión mutua estricta (lock kernel/IDE) con Desktop | **No disponible** | **No disponible** | Los hooks son *fail-open* ante errores/timeout y Desktop puede editar archivos sin disparar hooks si la carpeta no es de confianza o si el usuario edita manualmente. |

---

## 3. Evidencia real capturada en `agy` v1.6.1 (entorno temporal aislado)

Prueba ejecutada sobre un directorio temporal `%TEMP%\nexus_hook_probe_*` con `.agents/hooks.json` registrando `SessionStart`, `PreInvocation` y `Stop` hacia un script Python aislado:

- **Código de salida de `agy -p`:** `0` (`PROBE_OK`).
- **Eventos recibidos por `stdin` en formato JSON:** `3` eventos reales:
  1. `SessionStart` — campos: `artifactDirectoryPath`, `conversationId`, `cwd`, `hookEventName`, `lastUserInput`, `modelName`, `rootConversationId`, `transcriptPath`, `workspacePaths`.
  2. `PreInvocation` — campos adicionales: `initialNumSteps`, `invocationNum`.
  3. `Stop` — campos adicionales: `continuationActive`, `error`, `executionNum`, `fullyIdle`, `terminationReason`.
- **Prefijo observado en `transcriptPath`:** `C:\Users\emilio\.gemini\antigravity-cli\brain\...`

---

## 4. Eventos oficiales disponibles y uso en Nexus IA

| Evento | Cuándo se dispara | Uso en Nexus IA (`scripts/nexus_desktop_hook.py`) |
| --- | --- | --- |
| `SessionStart` | Al iniciar una conversación nueva | Registra presencia activa (lease con TTL de 180s) en `%LOCALAPPDATA%\NexusIA\desktop_presence.json` si el origen es Desktop. |
| `PreInvocation` | Antes de cada llamada al modelo | Renueva el lease de presencia activa de Desktop (TTL 180s). No inyecta pasos ni añade llamadas de IA. |
| `PostToolUse` | Tras completar `write_file`, `edit_file` o `run_command` | Renueva presencia activa y registra (sin contenido ni secretos) qué herramienta se ejecutó y sobre qué ruta relativa. |
| `Stop` | Al terminar el bucle de ejecución (`fullyIdle=true`) | Actualiza presencia a estado `idle` (con marca temporal) y realiza actualización determinista del bloque de hechos verificados en `.nexus/CONTEXTO.md` y `.nexus/contexto.meta.json` (sin llamadas adicionales de IA y con redacción de secretos). |

### Limitaciones documentadas honestamente

1. **Workspace Trust en Antigravity Desktop:** si una carpeta no está marcada como de confianza, Antigravity Desktop bloquea `.agents/hooks.json`. En ese caso, `WorkspaceActivityGuard` pasa a depender de heurísticas complementarias (cambios recientes de archivos, `.git/index.lock`, snapshots) y nunca afirma que Desktop esté garantizadamente inactivo.
2. **Edición manual en editor o terminal:** editar archivos manualmente fuera del agente no dispara hooks de Antigravity. Por ello `WorkspaceActivityGuard` combina múltiples señales y diferencia explícitamente `possible_external`, `none_detected`, `unknown` y `conflict_detected`.
3. **Hooks de usuario/workspace son *fail-open*:** un fallo del script nunca bloquea a Antigravity. El script de Nexus IA nunca devuelve decisiones que alteren las aprobaciones de seguridad de Antigravity.
4. **Eventos no disponibles:** Antigravity no expone un evento oficial de "cambio de proyecto en la ventana de Desktop" (`onProjectSwitch`). La actualización se apoya en `Stop` (fin de turno), la regla `always_on` `.agents/rules/nexus-continuidad.md`, la actualización automática de Bridge tras cada trabajo de Nexus IA y el comando manual complementario `/handoff`.
