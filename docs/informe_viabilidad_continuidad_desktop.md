# Informe de Viabilidad y Replanificación Prioritaria — Nexus IA como Extensión Real de Antigravity Desktop

**Fecha:** 20 de diciembre de 2026  
**Alcance:** Revisión estratégica antes de realizar cambios arquitectónicos. Ningún componente del sistema actual (`Bridge v0.7.0` + `Mobile v0.7.0-beta`) ha sido modificado durante este análisis.

---

## 1. Resumen ejecutivo

Tu redefinición del objetivo es clave: **Nexus IA** no debe ser un entorno paralelo aislado, sino la **extensión móvil natural de tu trabajo en Antigravity Desktop (Windows 11)**.

Tras verificar las interfaces oficiales reales de Google Antigravity (`agy` v1.6.1, ACP JSON-RPC, documentación oficial de Antigravity App/IDE/CLI/SDK, `ConversationService`, `hooks`, `.agents/rules/` y `sidecars`), el diagnóstico es claro y honesto:

| Requisito prioritario | Viabilidad técnica oficial | Enfoque recomendado |
| :--- | :---: | :--- |
| **1. Detección automática de proyectos** | 🟢 **Alta** (por raíces autorizadas + sesiones ACP) · 🟡 **Parcial** (registro privado Desktop) | Raíces autorizadas (`authorized_roots`) con auto-descubrimiento + detección de sesiones ACP + hook oficial de presencia Desktop |
| **2. Explorador de proyectos (solo lectura + Git)** | 🟢 **100 % viable** | API de solo lectura confinada a cada proyecto + visor de código con sintaxis, imágenes, descargas, cambios recientes y `git status/diff/log` |
| **3. Continuar conversaciones GUI de Antigravity Desktop directamente** | 🔴 **No soportado por API oficial externa** | No existe API externa oficial para adjuntarse al chat GUI de Desktop ni supervisar sus turnos internos; **NO** debemos leer DBs privadas ni credenciales internas |
| **4. Continuidad real de desarrollo (PC ↔ Móvil)** | 🟢 **Alta (híbrida oficial)** | Doble capa: (A) continuidad directa en sesiones CLI/ACP + (B) **Contexto Persistente Compartido por Proyecto** (`.nexus/CONTEXTO.md` + `.agents/rules/` + Git + informes), diferenciado explícitamente de una conversación original |
| **5. Seguridad y concurrencia PC ↔ Móvil** | 🟢 **Alta** | `WorkspaceActivityGuard` (cambios recientes en disco, `.git/index.lock`, snapshot de working tree) + hook oficial opcional de presencia de Antigravity Desktop (`desktop_activity.json`) |
| **6. Independencia futura de Tailscale** | 🟢 **Viable** | **Cloudflare Tunnel + Zero Trust Access (Service Token + Bearer Token / mTLS opcional)** como alternativa principal sin app VPN externa (requiere dominio ~9 €/año; Cloudflare Free = \$0), manteniendo Tailscale como respaldo |

---

## 2. Análisis detallado por requisito

### 2.1 Detección automática de proyectos existentes

- **Qué SÍ es posible de forma 100 % segura y automática:**
  - Sustituir la lista rígida proyecto a proyecto por **carpetas raíz de desarrollo autorizadas** (`authorized_roots`, por ejemplo `C:\Users\emilio\Desktop\PROYECTOS`) más proyectos individuales opcionales y lista de exclusiones (`exclude_dirs`).
  - Nexus IA Bridge escaneará automáticamente subcarpetas reales (profundidad configurable `1–2`) identificando proyectos mediante marcadores estándar (`.git`, `.agents`, `AGENTS.md`, `package.json`, `pyproject.toml`, `build.gradle.kts`, `Cargo.toml`, `*.sln`, `README.md`), mostrando nombre, ruta canónica, fecha real de última modificación, rama Git y estado de cambios.
  - Al crear un nuevo proyecto dentro de una carpeta raíz autorizada en Windows 11, aparecerá automáticamente en Nexus IA Mobile al refrescar, **sin configuración manual** y **sin permitir acceso fuera de las raíces autorizadas** (protección estricta frente a `..`, rutas absolutas externas y *symlinks* que apunten fuera de la raíz).
- **Limitación real respecto al listado interno de Antigravity Desktop:**
  - La aplicación Antigravity Desktop (Electron) no expone una API pública externa para consultar su barra lateral de proyectos desde programas ajenos.
  - **Solución oficial complementaria:** combinar el escaneo de raíces autorizadas con:
    1. Rutas devueltas por `agy acp` (`session/list`) filtradas dentro de las raíces autorizadas.
    2. Un **hook oficial ligero** (`~/.gemini/config/hooks.json`, documentado en Antigravity) que registre el proyecto activo cuando trabajas en Antigravity Desktop dentro de un fichero local de estado de Nexus IA (`%LOCALAPPDATA%\NexusIA\desktop_presence.json`), **sin acceder jamás a credenciales ni bases de datos privadas de Desktop**.

---

### 2.2 Explorador de proyectos integrado (solo lectura)

Totalmente viable, muy seguro y de enorme utilidad práctica al trabajar fuera de casa:

- **Capacidades en Nexus IA Bridge (estrictamente solo lectura):**
  - **Árbol de carpetas y subcarpetas:** listado con tipo, tamaño y fecha de modificación, ocultando directorios ruidosos configurables (`.git`, `node_modules`, `.venv`, `build`, `.gradle`) y **bloqueando por política de seguridad** archivos sensibles (`.env`, `.env.*`, `*.pem`, `*.key`, `*.p12`, `*.jks`, `id_rsa`, `bridge.token`).
  - **Lectura de archivos de texto/código:** límite seguro de tamaño (p. ej. 512 KB–1 MB para vista previa) + detección de binario vs texto.
  - **Visualización de imágenes y descarga de archivos generados:** soporte seguro para `PNG/JPG/WebP/SVG` y descarga controlada (p. ej. informes Markdown/PDF, APKs, logs o artefactos generados) mediante streaming autenticado HTTPS.
  - **Cambios recientes y Git:** listado de últimos archivos modificados por `mtime` + integración segura con `git` (solo comandos de lectura: `git status --porcelain=v1 -b`, `git log -n 15`, `git diff --stat` y `git diff <archivo>`), con degradación limpia cuando una carpeta no es un repositorio Git.
- **Capacidades en Nexus IA Mobile:**
  - Navegación fluida con *breadcrumbs*, visor de código con **resaltado de sintaxis** nativo en Compose (Kotlin, Python, JS/TS, JSON, YAML, XML, Markdown, SQL, Shell), visor de imágenes, pestaña **Cambios / Git** con diff coloreado (verde/rojo) y botón **Descargar** para artefactos generados.
  - **Regla de seguridad:** el explorador no escribe ni borra archivos; cualquier modificación sigue pasando por instrucciones a Antigravity con sus autorizaciones manuales.

---

### 2.3 Continuidad entre Antigravity Desktop y Nexus IA Mobile (investigación oficial)

Se verificaron todas las superficies oficiales de Google Antigravity disponibles hoy:

1. **Antigravity ACP (`agy acp` v1.6.1):**
   - ✅ Soporta oficialmente `session/new`, `session/list`, `session/load`, `session/resume`, `session/fork`, streaming en vivo, cancelación y aprobaciones interactivas.
   - ⚠️ **Limitación verificada:** `session/list` y `session/load` operan sobre el almacén de conversaciones de **Antigravity CLI / ACP**, **NO** sobre las conversaciones privadas iniciadas en la interfaz gráfica de **Antigravity Desktop**.
2. **`ConversationService` local (`http://$ANTIGRAVITY_LS_ADDRESS/product.v1.ConversationService/*`):**
   - ✅ Es una API local oficial del Language Server (documentada en la skill `conversations`), con métodos `CreateConversation`, `ListConversations`, `GetConversation`, `UpdateConversation` y `DeleteConversation`.
   - ⚠️ **Limitación verificada:** su dirección y token CSRF (`ANTIGRAVITY_LS_ADDRESS`, `ANTIGRAVITY_CSRF_TOKEN`) solo se exponen dentro del shell de un agente ya en ejecución — no es una API abierta para que un demonio externo permanente se conecte desde fuera, ni ofrece streaming interactivo/aprobaciones para sustituir a ACP.
3. **Antigravity Remote Control (`agy remote-control`):**
   - ✅ Permite controlar sesiones locales desde el navegador oficial en `antigravity.google`.
   - ⚠️ **Limitación verificada:** es una interfaz web propietaria cerrada de Google, sin API pública para apps Android de terceros como Nexus IA Mobile (ni soporte para tu flujo de voz, diccionario, plantillas o futuro reloj BLE).
4. **Antigravity Python SDK (`google-antigravity`):**
   - ✅ Permite lanzar agentes programáticos desde Python.
   - ⚠️ **Limitación verificada:** requiere `GEMINI_API_KEY` o Vertex AI (facturación aparte) y ejecuta su propio runtime independiente; no comparte ni reanuda conversaciones de Antigravity Desktop.
5. **Customizations oficiales (`.agents/rules/`, `AGENTS.md`, `.agents/skills/`, `hooks.json`):**
   - ✅ **100 % compartidas** entre **Antigravity Desktop**, **Antigravity IDE** y **Antigravity CLI / ACP**!

> [!IMPORTANT]
> **Conclusión honesta:** Hoy no existe ninguna interfaz oficial abierta que permita a una app móvil externa continuar directamente un hilo de chat GUI abierto en Antigravity Desktop ni supervisar en vivo un agente interno de Desktop. Por seguridad y estabilidad, **no** debemos hacer ingeniería inversa ni leer bases de datos internas de Desktop.

---

### 2.4 Arquitectura recomendada de Continuidad Real (Alternativa oficial del punto 4)

Para que puedas salir de casa y seguir trabajando en cualquier proyecto **sin volver a explicarlo**, proponemos un **Sistema de Continuidad Compartida de Dos Capas**:

- **Capa 1 — Continuidad directa cuando el hilo es CLI/ACP:**
  - Las conversaciones iniciadas en Nexus IA o en `agy` CLI/ACP sí son 100 % compartidas y reanudables entre PC y móvil (`session/load` / `session/resume`).
- **Capa 2 — Continuidad real Desktop ↔ Nexus IA mediante Contexto Persistente del Proyecto:**
  - Un formato estructurado y legible tanto por humanos como por cualquier agente de Antigravity dentro de cada proyecto (por ejemplo `.nexus/CONTEXTO.md` + regla ligera en `.agents/rules/nexus-continuidad.md` para que Antigravity Desktop lo lea y lo mantenga al día automáticamente):
    - **Objetivo actual** del proyecto / sprint.
    - **Estado real del desarrollo** y últimos hitos completados.
    - **Tareas pendientes** priorizadas.
    - **Decisiones técnicas** vigentes (qué no romper).
    - **Informes de progreso** y archivos clave modificados recientemente.
  - **Enriquecimiento automático en tiempo real desde Nexus IA Bridge:** al abrir un proyecto desde el móvil o iniciar una sesión de continuidad, Bridge construye un **Paquete de Contexto Verificado** combinando:
    1. `.nexus/CONTEXTO.md` (y `AGENTS.md` / `README.md` si existen).
    2. Estado real de Git (`rama`, últimos commits, archivos modificados sin commit).
    3. Archivos modificados recientemente en el proyecto y últimos trabajos/informes de Nexus IA.
  - **Skill `/handoff` (o actualización guiada):** antes de salir de casa en Antigravity Desktop (o mediante una instrucción rápida), actualizas `.nexus/CONTEXTO.md` en segundos; al llegar al móvil, Nexus IA inyecta ese contexto de forma transparente al iniciar la continuación y muestra claramente en pantalla la etiqueta:
    - 🟢 **«Conversación original (CLI/ACP)»** vs 🟣 **«Continuidad por contexto de proyecto (Desktop → Nexus IA)»** (nunca haciéndolo pasar por la conversación GUI original).

---

### 2.5 Seguridad y prevención de conflictos concurrentes (Desktop vs Nexus IA)

Para evitar que Antigravity Desktop y Nexus IA modifiquen simultáneamente los mismos archivos sin coordinación:

1. **Bloqueo existente de Nexus IA Bridge (`paths_overlap`):** sigue impidiendo dos agentes de Nexus IA sobre el mismo proyecto o carpetas solapadas.
2. **Guardia de actividad local (`WorkspaceActivityGuard`) antes de cada trabajo:**
   - Detecta `.git/index.lock` (operación Git en curso en el PC).
   - Detecta archivos modificados recientemente en disco fuera de Nexus IA (ventana configurable, p. ej. últimos 90 segundos).
   - Compara un *snapshot* rápido del árbol de trabajo (`git status` + `mtime`) antes y después del turno para alertar inmediatamente si hubo ediciones concurrentes externas.
3. **Hook oficial opcional de presencia de Antigravity Desktop (`~/.gemini/config/hooks.json`):**
   - Registra de forma segura un *lease* temporal en `%LOCALAPPDATA%\NexusIA\desktop_activity.json` (ruta del proyecto, estado `active`/`idle`, marca de tiempo con caducidad automática de pocos minutos).
   - Si Desktop está ejecutando un turno sobre el proyecto X, Nexus IA Mobile lo muestra como **«Activo en Antigravity Desktop»**, bloquea modificaciones simultáneas por defecto (o permite solo modo consulta/`plan`) y exige confirmación explícita si el usuario decide continuar igualmente.

---

### 2.6 Independencia futura de Tailscale (sin app VPN externa)

Comparativa honesta frente a todos tus requisitos (cifrado, auth fuerte, sin puertos en router, sin exposición pública desprotegida, mínimo coste, reconexión automática en 4G/5G y conservación de Tailscale durante la transición):

| Alternativa | Sin app VPN externa | Sin abrir puertos | Protección antes de llegar al PC | Coste estimado | Complejidad / Estabilidad Android | Veredicto |
| :--- | :---: | :---: | :--- | :--- | :--- | :--- |
| **1. Cloudflare Tunnel + Zero Trust Access (Service Token + Bearer Token + mTLS opcional)** | ✅ Sí | ✅ Sí | ✅ Alta (borde Cloudflare bloquea tráfico no autenticado antes de tocar tu PC) | **\$0/mes** (plan Free hasta 50 usuarios/tokens) + **~8–10 €/año** dominio propio (si no tienes uno) | 🟢 Muy alta estabilidad; inmune a pausas VPN de HyperOS; OkHttp/WSS nativo | **Opción principal recomendada** |
| **2. Tailscale embebido en la app (`tsnet` + `gomobile` `.aar`)** | ✅ Sí (sin app VPN ni `VpnService`) | ✅ Sí | ✅ Red privada WireGuard | **\$0/año** (sin dominio) | 🟠 Media-baja: bugs conocidos en Android (`netlinkrib`), APK +25–30 MB, mantenimiento de toolchain Go/parches | Alternativa solo si el requisito estricto es **\$0 absoluto sin dominio** |
| **3. Relay propio en VPS gratuito (Oracle Cloud Always Free + túnel saliente mTLS)** | ✅ Sí | ✅ Sí | ✅ Control total | **\$0/mes** (sujeto a cuota Always Free) + dominio | 🟠 Requiere administrar y parchear servidor Linux 24/7 | Viable pero con carga operativa innecesaria |
| **4. Tailscale Serve actual (respaldo)** | ❌ Requiere app Tailscale | ✅ Sí | ✅ Tailnet privada | **\$0/año** | 🟢 Ya validado (solo ajustar batería en HyperOS) | **Mantener durante toda la transición** |

> [!TIP]
> **Estrategia recomendada:** Diseñar una capa de transporte desacoplada (`BridgeTransportProfile`) en Nexus IA Mobile que soporte **dos perfiles conmutables**:
> - **Perfil A (actual, operativo hoy):** Tailscale Serve privado.
> - **Perfil B (futuro, sin VPN externa):** **Cloudflare Tunnel + Zero Trust Access** (con `CF-Access-Client-Id` / `CF-Access-Client-Secret` protegidos en Android Keystore junto al Bearer Token de Nexus IA Bridge, y opcionalmente mTLS).  
> No se sustituye Tailscale hasta validar completamente el perfil alternativo en pruebas reales 4G/5G.

---

## 3. Propuesta de reorganización de fases pendientes

Conservamos intacto todo lo construido y probado hasta hoy (**64/64 pruebas automáticas en verde**, `Bridge v0.7.0` + `Mobile v0.7.0-beta` con voz, comandos `Nexus`, diccionario, plantillas y cola multi-proyecto), y reordenamos las siguientes fases priorizando tu flujo real PC ↔ Móvil:

```mermaid
flowchart TD
    A["Estado actual: Bridge v0.7.0 + Mobile v0.7.0-beta (64/64 tests)"] --> B["Fase 7B (Prioridad 1): Auto-descubrimiento de proyectos + Explorador solo lectura + Git"]
    B --> C["Fase 8 (Prioridad 2): Continuidad real Desktop ↔ Móvil (.nexus/CONTEXTO.md + Hooks + Guardia concurrencia)"]
    C --> D["Fase 9 (Prioridad 3): Transporte sin VPN externa (Cloudflare Tunnel + Access, Tailscale como respaldo)"]
    D --> E["Fase 10: Notificaciones en segundo plano, pulido UX y pruebas integrales"]
    E --> F["Fase futura: Nexus IA Watch (ESP32 + BLE)"]
```

### Detalle de cada fase propuesta

1. **Fase 7B — Proyectos reales automáticos y Explorador de solo lectura (Prioridad 1):**
   - Configuración de raíces de desarrollo autorizadas (`authorized_roots`, p. ej. `C:\Users\emilio\Desktop\PROYECTOS`) con detección automática de proyectos existentes y nuevos, manteniendo exclusiones de seguridad.
   - Explorador de archivos integrado en Nexus IA Mobile (solo lectura): navegación por carpetas, visor de código con resaltado de sintaxis, visor de imágenes, descarga de archivos generados, cambios recientes y panel de estado/diff/log de Git.
   - Validación real en Poco F6 con tus proyectos reales en modo lectura + pruebas de escritura exclusivamente en el sandbox aislado.
2. **Fase 8 — Continuidad real Desktop ↔ Nexus IA y Guardia de Concurrencia (Prioridad 2):**
   - Protocolo estructurado de continuidad por proyecto (`.nexus/CONTEXTO.md` + regla `.agents/rules/nexus-continuidad.md` + skill `/handoff` para Antigravity Desktop).
   - Paquete de contexto automático en Nexus IA Bridge (documento de contexto + Git + cambios recientes + últimos trabajos), diferenciado visualmente de conversaciones CLI/ACP originales.
   - `WorkspaceActivityGuard` (detección de `.git/index.lock`, ediciones recientes en PC, cambios concurrentes en working tree) + hook oficial opcional de presencia de Antigravity Desktop (`desktop_activity.json`).
3. **Fase 9 — Independencia de Tailscale (Prioridad 3):**
   - Implementación del transporte alternativo elegido (recomendado: **Cloudflare Tunnel + Zero Trust Access Service Token/mTLS**) manteniendo **Tailscale Serve** como respaldo seleccionable en Ajustes.
   - Pruebas comparativas reales en 4G/5G con la app de Tailscale apagada.
4. **Fase 10 — Notificaciones avanzadas, pulido de interfaz y pruebas completas.**
5. **Fase futura — Nexus IA Watch (ESP32 + Bluetooth BLE)** cuando autorices iniciarla.

---

## 4. Decisiones necesarias para continuar

Antes de modificar la arquitectura o tocar código, necesito tu confirmación sobre cuatro puntos concretos:

1. **¿Apruebas la reorganización de fases propuesta** (empezando por **Fase 7B: detección automática de proyectos + explorador de solo lectura + Git**)?
2. **¿Qué carpeta(s) raíz de desarrollo autorizas** para la detección automática de proyectos (por ejemplo `C:\Users\emilio\Desktop\PROYECTOS`)?
3. Para la **Fase 8 (continuidad y presencia Desktop)**, ¿autorizas usar un **hook oficial ligero** en `~/.gemini/config/hooks.json` para detectar cuándo Antigravity Desktop está activo en un proyecto y el formato compartido `.nexus/CONTEXTO.md` + `.agents/rules/`?
4. Para la **Fase 9 (independencia de Tailscale)**, ¿prefieres preparar **Cloudflare Tunnel + Zero Trust Access** (recomendado, requiere dominio propio ~9 €/año, Cloudflare Free = \$0) o explorar **`tsnet` embebido** (\$0 absoluto sin dominio, mayor complejidad técnica)?
