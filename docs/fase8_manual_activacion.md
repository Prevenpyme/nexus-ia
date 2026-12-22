# Manual de Activación Progresiva por Proyecto — Fase 8

**Regla fundamental:** Nexus IA **nunca modifica automáticamente** tus 16 proyectos reales en `C:\Users\emilio\Desktop\PROYECTOS`. La continuidad se activa proyecto a proyecto tras revisar exactamente qué archivos se crearán o integrarán.

---

## 1. Activar continuidad desde Nexus IA Mobile

1. Abre la pestaña **Proyectos** y pulsa **Resumen** en el proyecto deseado (o toca la barra superior `Activo: <proyecto> · Ver resumen →`).
2. Si el proyecto aún no tiene continuidad, pulsa **Activar continuidad del proyecto**.
3. Revisa el diálogo de **vista previa de archivos**:
   - `CREAR`: archivos nuevos que añadirá Nexus IA (`.nexus/CONTEXTO.md`, `.nexus/contexto.meta.json`, `.nexus/.gitignore`, `.agents/rules/nexus-continuidad.md`, `.agents/skills/handoff/SKILL.md`, `.agents/hooks.json`).
   - `FUSIONAR (con backup)`: si ya tenías `.agents/hooks.json`, Nexus IA crea una copia en `.nexus/backup/hooks.json.bak` y añade únicamente la clave `nexus-ia-continuidad` sin tocar tus otros hooks.
   - `CONSERVAR`: si un archivo ya existe, se respeta sin sobrescribir.
4. Pulsa **Autorizar y activar**.

## 2. Requisitos en Antigravity Desktop (Workspace Trust)

- Al abrir el proyecto en **Antigravity Desktop**, asegúrate de marcar la carpeta como **de confianza** (*Trust Folder* / *Workspace Trust*) para que Antigravity cargue `.agents/hooks.json`.
- Las reglas `.agents/rules/nexus-continuidad.md` y la skill `/handoff` se cargan automáticamente en proyectos de confianza.

## 3. Desactivar y restaurar un proyecto

1. Entra en **Resumen** del proyecto en Nexus IA Mobile.
2. Pulsa **Desactivar continuidad**.
3. Nexus IA:
   - Restaura `.agents/hooks.json` desde `.nexus/backup/hooks.json.bak` (o elimina únicamente la entrada `nexus-ia-continuidad`).
   - Elimina `.agents/rules/nexus-continuidad.md` y `.agents/skills/handoff/SKILL.md` solo si contienen el marcador gestionado por Nexus IA.
   - Marca `.nexus/contexto.meta.json` como `enabled: false` (conservando tu historial en `.nexus/CONTEXTO.md` salvo que pidas borrarlo).

## 4. Restauración de copia de seguridad global (Pre-Fase 8)

Antes de desplegar la Fase 8 se creó una copia de seguridad automática en:
`%LOCALAPPDATA%\NexusIA\backups\pre_phase8_20261220_170715\`

Para restaurar en caso necesario:
1. Detener la tarea programada `NexusIABridge`.
2. Copiar `nexus_bridge_remote.db`, `config.tailscale.json` y `config.local.json` de vuelta a `server\data\` y `server\`.
3. Iniciar nuevamente `NexusIABridge`.
