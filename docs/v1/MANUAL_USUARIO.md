# Manual de Usuario — Nexus IA (`v1.0.0-rc1` Standalone)

**Eslogan:** *Tu inteligencia artificial, siempre contigo.*

---

## 1. Qué es Nexus IA
Nexus IA es la extensión móvil de tu entorno de desarrollo **Google Antigravity** en Windows 11. Permite consultar tus proyectos reales del PC, leer código/imágenes/PDF, enviar instrucciones por voz o texto, autorizar operaciones y continuar desarrollos entre **Antigravity Desktop** y tu teléfono **Poco F6** mediante **datos móviles 4G/5G o WiFi**, sin abrir puertos en el router y sin depender de la app oficial de Tailscale en el móvil.

## 2. Pantallas principales

### Inicio (Centro de control)
- **Estado de conexión:** muestra el indicador **`Conexión privada activa — Standalone`**, el estado del Bridge y de Antigravity.
- **Botón central de micrófono:** pulsa para dictar en español (`es-ES`). Soporta **Modo confirmación** (predeterminado: revisas y editas antes de enviar) y **Modo envío directo** (opcional en Ajustes). El micrófono **nunca** escucha en segundo plano.
- **Comandos internos de voz (prefijo «Nexus»):** por ejemplo *«Nexus, selecciona el proyecto X»*, *«Nexus, abre la última conversación»*, *«Nexus, dime qué trabajos están activos»*, *«Nexus, lee la última respuesta»* o *«Nexus, abre la configuración»*.
- **Acceso rápido:** botón *Continuar desarrollo*, chips de proyectos favoritos, plantillas reutilizables y avisos recientes.

### Proyectos y Conversaciones
- **Selector superior `Proyectos / Conversaciones`:** cambia al instante sin desplazarte por toda la lista.
- **Detección automática:** todos los proyectos dentro de tus carpetas raíz autorizadas (`C:\Users\emilio\Desktop\PROYECTOS`) aparecen automáticamente con buscador, favoritos, alias y última actividad.
- **Resumen de continuidad (Desktop ↔ Móvil):** pulsa sobre un proyecto para ver objetivo actual, tareas completadas/pendientes, estado Git, detección de actividad concurrente de Desktop y el botón **Activar continuidad** (voluntario por proyecto, muestra vista previa de archivos antes de crear nada y es reversible).
- **Explorador de solo lectura:** navega carpetas, lee código con resaltado de sintaxis, visualiza Markdown, imágenes y PDF, descarga archivos generados (APK, informes) y consulta estado/diffs de Git. Los archivos sensibles (`.env`, claves privadas, tokens) permanecen bloqueados en servidor.

### Chat (Conversación)
- Historial persistente con respuestas en *streaming* en tiempo real, bloques de código formateados y lectura opcional por voz (**TTS**) que omite bloques extensos de código y URLs.

### Actividad
- Supervisa trabajos activos, en cola, completados, cancelados o con error.
- Permite reordenar/cancelar trabajos y gestionar **Autorizaciones pendientes** (*Autorizar una vez*, *Rechazar*, *Cancelar*).

### Notificaciones (icono de campana en Inicio)
- Historial persistente con filtros por proyecto/tipo, contador de pendientes y acceso directo al trabajo o autorización al pulsar la notificación.

### Ajustes
- **Modo Standalone (sin app Tailscale):** estado del motor `tsnet`, nodo e IP privada, autenticación oficial en navegador, reconexión, cambio rápido al respaldo **Tailscale clásico** y revocación de identidad local.
- **Políticas de aprobación:** *Manual* (predeterminada y recomendada), *Lectura y edición segura* (`read_and_edit`) y *Totalmente automática* (`auto_all`, bajo confirmación explícita y auditoría). Ningún agente puede modificar su propia política.
- **Batería y monitorización:** *Monitorización activa* (20 s), *Modo equilibrado* (60 s, recomendado) y *Ahorro de batería* (solo WorkManager ~15 min y al abrir la app).
- **Voz, diccionario técnico y plantillas:** idioma, velocidad/tono TTS, términos técnicos personalizados y plantillas rápidas.
- **Diagnóstico y mantenimiento:** lista estados confirmados frente a causas posibles y permite **Exportar informe de diagnóstico (sin secretos)**.
- **Acerca de / Licencias:** versión, plan Tailscale Free y atribuciones de código abierto.
