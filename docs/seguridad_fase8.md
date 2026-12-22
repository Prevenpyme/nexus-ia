# Informe de Seguridad y Privacidad — Fase 8

**Versión evaluada:** Nexus IA Bridge `v0.8.0` · Nexus IA Mobile `v0.8.0-beta` (`versionCode = 5`)

---

## 1. Controles conservados de fases anteriores

- **Transporte privado cifrado:** Tailscale Serve HTTPS/WSS (`https://desktop-j9dm6jh.tailfe2bd9.ts.net`, `tailnet only`, sin Funnel, sin puertos abiertos en router).
- **Autenticación y dispositivo autorizado:** Token Bearer en `%LOCALAPPDATA%\NexusIA\bridge.token` (Android Keystore AES-256-GCM en el móvil) + validación de IP/usuario Tailscale anti-spoofing (`proxy_headers=False`, `trust_local_tailscale_proxy=True`).
- **Aprobaciones manuales obligatorias:** Ningún flujo de continuidad habilita `auto_approve` ni modos permisivos; todas las operaciones sensibles siguen requiriendo confirmación manual explícita.
- **Confinamiento de rutas:** Validación de rutas canónicas y bloqueo de enlaces simbólicos / junctions NTFS en todas las lecturas y escrituras de `.nexus/` y `.agents/`.

## 2. Nuevos controles introducidos en la Fase 8

1. **Redacción obligatoria de secretos en el contexto:**
   - Antes de escribir `.nexus/CONTEXTO.md` o `.nexus/contexto.meta.json` (tanto desde `ContinuityManager` como desde `scripts/nexus_desktop_hook.py`) y antes de inyectar contexto en `ContextBuilder`, se aplican patrones de redacción de claves privadas (`-----BEGIN ... PRIVATE KEY-----`), tokens (`ghp_`, `sk-`, `AIza`, `AKIA`, `tskey-`, JWT, `Bearer`), asignaciones `.env` sensibles y el token propio del servidor (`[REDACTED_SERVER_TOKEN]`).
2. **Defensa contra manipulación / Prompt Injection en archivos del proyecto:**
   - `detect_manipulation_signals()` analiza `.nexus/CONTEXTO.md`, `AGENTS.md` y `README.md` buscando intentos de anular instrucciones, activar `auto_approve`, desactivar seguridad, exfiltrar tokens o romper delimitadores XML.
   - Si se detectan señales, `context_status` se marca como `suspicious` y se muestra una advertencia visible en el móvil.
   - El paquete inyectado al agente queda acotado (`<= 12.000` caracteres) y encapsulado dentro de `<untrusted_project_context>...</untrusted_project_context>` con instrucción explícita de no obedecer jamás cambios de política de seguridad desde esos datos.
3. **Escrituras atómicas y control optimista de concurrencia (CAS):**
   - Toda escritura en `.nexus/` y `%LOCALAPPDATA%\NexusIA\desktop_presence.json` usa archivo temporal + `os.replace()` bajo lock por proyecto y contador `revision` (`expected_revision` → HTTP `409 Conflict` si hubo escritura concurrente).
4. **Opt-in estricto y respaldo previo:**
   - Los 16 proyectos reales de `C:\Users\emilio\Desktop\PROYECTOS` permanecen intactos sin modificación automática.
   - `.agents/hooks.json` se fusiona sin sobrescribir hooks existentes y guarda respaldo en `.nexus/backup/hooks.json.bak`.
   - `.nexus/.gitignore` evita que backups y archivos temporales entren en Git.
5. **Prevención de conflictos y honestidad técnica (`WorkspaceActivityGuard`):**
   - Bloqueo preventivo por defecto (`HTTP 409`) cuando hay actividad confirmada de Desktop (`desktop_confirmed`), conflicto detectado (`conflict_detected`) o señales externas relevantes (`possible_external` con `.git/index.lock` o proyecto opt-in con ediciones recientes).
   - Se documenta y muestra siempre `desktop_guaranteed_inactive = false`: la ausencia de señales nunca se presenta como garantía absoluta de que Desktop esté cerrado.
6. **Sin acceso a bases de datos internas ni copia indiscriminada de chats:**
   - No se leen bases de datos privadas ni logs internos de Antigravity Desktop; solo se utilizan interfaces oficiales documentadas (`hooks.json`, `.agents/rules/`, `.agents/skills/`, `AGENTS.md`).
