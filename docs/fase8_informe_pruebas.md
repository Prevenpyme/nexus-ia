# Informe de Pruebas — Fase 8 (Continuidad Real Desktop ↔ Nexus IA)

**Fecha:** 2026-12-21  
**Versiones evaluadas:** `Nexus IA Bridge v0.8.0` · `Nexus IA Mobile v0.8.1-beta` (`versionCode = 6`)

---

## 1. Resumen de pruebas automáticas (81 / 81 SUPERADAS)

| Suite | Pruebas previas | Nuevas Fase 8 | Total | Resultado |
| --- | --- | --- | --- | --- |
| Nexus IA Bridge (`unittest` + ACP en vivo) | 33 | 7 (`test_phase8_continuity_and_guard.py`) | **40** | **40 / 40 OK** |
| Nexus IA Mobile (JVM `testDebugUnitTest`) | 38 | 3 (`Phase8ContinuityTest.kt`) | **41** | **41 / 41 OK** |
| **Total combinado** | **71** | **10** | **81** | **81 / 81 OK** |

---

## 2. Pruebas físicas confirmadas por el usuario (Poco F6 4G/5G ↔ Antigravity Desktop)

- **Autodescubrimiento en vivo de nuevo proyecto:** confirmado al crear `C:\Users\emilio\Desktop\PROYECTOS\CALCULADORA` y verlo aparecer automáticamente en Nexus IA Mobile.
- **Activación opt-in por proyecto:** confirmada sobre `CALCULADORA` (preservando `.nexus/CONTEXTO.md` previo e instalando `.agents/hooks.json`, regla y `/handoff`; 0 de los 16 proyectos reales anteriores modificados automáticamente).
- **Continuidad Desktop → Nexus IA Mobile por voz (datos móviles 4G/5G):** confirmada — el móvil identificó las tareas pendientes (`restar(a, b)` y pruebas), modificó `calculadora.py`, creó `test_calculadora.py` (8/8 pruebas OK) y añadió después `multiplicar(a, b)`.
- **Continuidad Nexus IA Mobile → Antigravity Desktop:** confirmada — Antigravity Desktop recuperó los cambios hechos desde el móvil leyendo `.nexus/CONTEXTO.md` y los archivos reales.
- **Ejecución real de `.agents/hooks.json` en Antigravity Desktop:** confirmada en vivo (`%LOCALAPPDATA%\NexusIA\desktop_presence.json` creado con `origin: "desktop"` y `hook_event: "Stop"`), junto con la inyección automática única (`injectSteps` en `PreInvocation`/`SessionStart`) tras cambios del móvil.
- **Mejora de navegación y política de aprobaciones:** selector superior `Proyectos / Conversaciones`, pantalla `Resumen del proyecto` y política de aprobaciones elegible (`Manual` / `Lectura y edición` / `Automática total`) desplegados en `v0.8.1-beta`.
- **Seguridad verificada en producción:** `LOG_LEAK = False`, `DB_LEAK = False` (9 tablas comprobadas).

---

## 3. Pruebas físicas diferidas que permanecen registradas como pendientes

- **Pruebas físicas complementarias de la Fase 7B** (registradas para validación posterior):
  1. Abrir una imagen y un documento PDF físicamente desde el explorador en el Poco F6.
  2. Descargar un archivo generado (APK/informe) en `Downloads/NexusIA/`.
  3. Comprobar manualmente desde el teléfono el bloqueo de un archivo `.env` de prueba.
  *(Nota: el punto de crear un proyecto nuevo en Windows y verlo aparecer automáticamente ya quedó confirmado hoy con `CALCULADORA`.)*
- **Mejoras futuras registradas:**
  - Notificación nativa persistente de Windows 11 (Toast) al completar un trabajo desde el móvil.
  - Arranque de `Nexus IA Bridge` tras reinicio de Windows sin necesidad de iniciar sesión (registrado desde Fase 5).
