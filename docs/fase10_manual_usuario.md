# Manual de Usuario — Nexus IA (`v0.10.0`)

**Eslogan:** *Tu inteligencia artificial, siempre contigo.*

---

## 1. Pantallas principales

1. **Inicio (Centro de Control):**
   - Muestra estado real de conexión (Bridge, Antigravity, red), acceso rápido de 1 toque a **Continuar desarrollo**, chips de proyectos favoritos, aviso de última notificación pendiente, botón central de **micrófono** y campo de instrucciones con plantillas.
   - El icono de **campana** arriba a la derecha abre el **Centro de Notificaciones**.
2. **Proyectos (con selector superior `Proyectos / Conversaciones`):**
   - Lista todos los proyectos detectados en `C:\Users\emilio\Desktop\PROYECTOS` más sandboxes autorizados.
   - Cada tarjeta incluye **Resumen** (continuidad Desktop ↔ móvil), **Explorar** (solo lectura + Git + descargas), favoritos y alias de voz.
3. **Chat (Conversación):**
   - Historial en tiempo real, bloques de código, botón de lectura por voz (TTS), cancelación de trabajo y distintivo visual del origen (`Original CLI/ACP`, `Continuidad Desktop`, `Nueva sin contexto`).
4. **Actividad:**
   - Trabajos activos, en cola, completados, cancelados, con error y tarjetas de **Autorización pendiente** (*Autorizar una vez* / *Rechazar*).
5. **Centro de Notificaciones:**
   - Historial persistente, contador de no leídas, filtros por proyecto y tipo de evento, marcar como leído/eliminar, preferencias por tipo, interruptor de monitorización en segundo plano y privacidad en pantalla bloqueada.
6. **Ajustes:**
   - Perfiles de transporte (`Tailscale` operativo / `Cloudflare` preparado), aprovisionamiento por código único, política de aprobaciones (`Manual`, `Lectura y edición segura`, `Totalmente automática`), configuración de voz/TTS, diccionario personal y plantillas.

---

## 2. Comandos de voz internos (prefijo `Nexus`)

Pulsa el botón central de micrófono (nunca hay escucha permanente) y di:
- *"Nexus, selecciona el proyecto CALCULADORA"*
- *"Nexus, abre la última conversación"* / *"Nexus, crea una conversación nueva"*
- *"Nexus, dime qué trabajos están activos"*
- *"Nexus, muestra las autorizaciones pendientes"*
- *"Nexus, abre notificaciones"* / *"Nexus, lee mis notificaciones"*
- *"Nexus, lee la última respuesta"*
- *"Nexus, abre la configuración"*

> **Seguridad:** Ninguna orden de voz puede aprobar, rechazar ni eliminar operaciones sensibles; esas acciones exigen confirmación manual en pantalla.
