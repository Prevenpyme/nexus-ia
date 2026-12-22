# Informe de Viabilidad — Fase 1: Proyecto Nexus IA

**Fecha:** 20 de diciembre de 2026  
**Entorno verificado:** Windows 11 · Python 3.12 · `agy.EXE` v1.1.27 (última oficial: v1.5.30) · `google-antigravity` SDK v0.1.6 (última PyPI: v0.1.24)  
**Alcance:** Exclusivamente Fase 1 — Investigación y verificación documental y empírica de las interfaces oficiales para controlar Google Antigravity mediante programación.

---

## 1. Resumen ejecutivo

El proyecto **Nexus IA** (compuesto por **Nexus IA Mobile**, **Nexus IA Bridge** y un futuro **Nexus IA Watch**) **es técnicamente viable al 100% utilizando únicamente interfaces oficiales y documentadas de Google Antigravity**, sin recurrir a ingeniería inversa, automatización frágil de interfaz gráfica ni APIs internas no soportadas.

Tras revisar la documentación oficial actualizada (`antigravity.google`) y ejecutar pruebas reales en este equipo Windows 11, existen **tres interfaces programáticas oficiales** (más un servicio gestionado no programable). La solución más estable y alineada con todos los requisitos (gratuidad/uso de tu cuenta actual, autorizaciones interactivas, cancelación de trabajos, streaming en tiempo real y preparación modular para un futuro reloj ESP32 por BLE) es:

> [!IMPORTANT]
> **Recomendación principal:** Utilizar **`agy acp` (Agent Client Protocol v1 sobre JSON-RPC 2.0 stdio)** como motor principal detrás de **Nexus IA Bridge** (servidor FastAPI en Windows 11), encapsulado tras una interfaz modular `AgentBackend` que permita conectar opcionalmente el **Python SDK (`google-antigravity`)** o el modo **Headless (`stream-json`)** como adaptadores secundarios.
>
> **Prerrequisito detectado en tu PC:** Actualmente tienes instalado `agy v1.1.27`, que aún no incluye los subcomandos `agy acp` ni `agy conversations`. Actualizar la CLI oficial a la última versión (`v1.5.30` mediante `agy update`) habilita el protocolo ACP completo y la gestión de conversaciones.

---

## 2. Inventario de interfaces oficiales analizadas

### 2.1. Antigravity CLI — Servidor ACP (`agy acp`) *(Recomendada)*

- **Documentación oficial:** `https://antigravity.google/docs/ide/extensions/acp.md` y `https://antigravity.google/docs/cli/acp.md`.
- **Naturaleza:** Servidor oficial que implementa el estándar abierto **Agent Client Protocol (ACP) v1** mediante **JSON-RPC 2.0 sobre `stdin`/`stdout`**. Está diseñado precisamente para que clientes externos (Android Studio, JetBrains, Zed u otros clientes personalizados) lancen `agy acp` como subproceso y controlen el agente de forma bidireccional.
- **Autenticación y coste:** Reutiliza directamente las credenciales OAuth cacheadas de `agy` (`oauth-personal`, tu cuenta personal/suscripción de Google Antigravity sin coste adicional de API). También admite `gemini-api-key` y `agent-platform`.
- **Métodos y capacidades verificadas:**
  - **Gestión de sesiones:** `session/new`, `session/list`, `session/load`, `session/resume`, `session/fork`, `session/close`.
  - **Ejecución y streaming en tiempo real:** `session/prompt` (Cliente → Agente) y notificaciones `session/update` (Agente → Cliente) con fragmentos de texto (`agent_message_chunk`), razonamiento (`agent_thought_chunk`), llamadas a herramientas, diffs de archivos y títulos automáticos.
  - **Autorización interactiva de permisos:** `session/request_permission` (Agente → Cliente) pausa la ejecución del turno hasta que el cliente responda aprobar/rechazar (`allow_once`, `allow_always`, `reject`).
  - **Preguntas interactivas:** Soporte de formularios *elicitation* cuando el agente pide aclaraciones.
  - **Cancelación nativa:** `session/cancel` aborta el turno en curso, cierra herramientas abiertas y descarta permisos pendientes **sin destruir la sesión**.
  - **Redirección en vuelo (*steering*):** Enviar un prompt mientras corre un turno redirige al agente.
  - **Configuración dinámica:** Selección de modelo (`model`), nivel de razonamiento (`thought_level`) y modo de ejecución (`mode`: `default`, `accept-edits`, `auto`, `plan`).
  - **Aislamiento y proyectos:** `--process-per-session` aísla cada conversación en su propio proceso trabajador; soporta `cwd` y múltiples carpetas (`--add-dir`), además de respetar `hooks.json`, skills, reglas y MCP del workspace.

### 2.2. Antigravity CLI — Modo Headless / Streaming NDJSON (`agy -p` y `stream-json`)

- **Documentación oficial:** `https://antigravity.google/docs/cli/headless.md`.
- **Naturaleza:** Ejecución no interactiva por subproceso en modo de un solo disparo (`agy -p "..." --output-format json`) o sesión persistente multiturno por tuberías (`agy --input-format stream-json --output-format stream-json`) intercambiando eventos NDJSON (`init`, `step_update`, `result`).
- **Autenticación y coste:** Reutiliza las credenciales OAuth locales de `agy` (gratuito con tu cuenta actual).
- **Ventajas verificadas:** Muy sencillo de parsear; disponible **ya mismo** en `v1.1.27`; soporta `--conversation <id>`, `--continue`, `--project <id|name>`, `--model`, `--effort`, `--mode`, `--sandbox` y `--json-schema`.
- **Limitaciones críticas verificadas (documental y empíricamente):**
  - **Sin aprobaciones interactivas:** Al no existir diálogo interactivo, cualquier herramienta que requiera confirmación (por ejemplo `run_command` en modo `request-review`) es **auto-denegada**.
  - **Cancelación menos granular:** Requiere enviar `SIGINT`/terminar el subproceso.
  - **Sin multimedia en `stream-json` de entrada:** Solo acepta bloques de tipo `text`.
  - *(Nota técnica)*: Podría simularse una compuerta de aprobación externa mediante un hook síncrono `PreToolUse` en `hooks.json` llamando a FastAPI, pero queda acoplado a scripts de shell y a timeouts síncronos de hook, resultando claramente inferior a `session/request_permission` de ACP.

### 2.3. Antigravity Python SDK (`google-antigravity`)

- **Documentación oficial:** `https://antigravity.google/docs/sdk/overview.md`, `authentication.md`, `policies.md`, `sessions.md`, `streaming.md`.
- **Naturaleza:** Biblioteca Python oficial open-source (Apache-2.0) en PyPI con **wheels nativos para Windows** (`win_amd64` y `win_arm64`, versión `0.1.24`), que incluye el binario `localharness` en Go comunicado por WebSocket local.
- **Ventajas técnicas:**
  - Integración `asyncio` nativa directa dentro de FastAPI (sin parsear stdout).
  - Streaming completo (`response.chunks`, `thoughts`, `tool_calls`), cancelación limpia (`await response.cancel()`), persistencia en disco (`save_dir` + `conversation_id`), subagentes, workflows, sandbox, presupuestos (`BudgetConfig`) y multimodalidad.
  - **Autorización nativa en Python async:** `policy.ask_user(..., handler=async_fn)` y `policy.auto(handler=async_fn)` permiten suspender la corrutina de una herramienta hasta recibir la decisión desde Android por WebSocket.
- **Limitaciones críticas verificadas:**
  - **No soporta login OAuth de cuenta personal de Antigravity:** Exige `GEMINI_API_KEY` (Google AI Studio — cuota gratuita restringida o pago por uso), Google Cloud / Vertex AI (ADC), o modelos locales offline (`LiteRT` / `Ollama`).
  - **Estado Alpha (`0.1.x`)** y sesiones completamente separadas de las conversaciones de Antigravity CLI y Antigravity App.

### 2.4. Interfaces descartadas como motor programático principal

| Interfaz | Estado oficial | Por qué se descarta para el núcleo de Nexus IA |
| :--- | :--- | :--- |
| **Antigravity Remote Control** (`agy remote-control` / App) | Oficial y gratuito (`https://antigravity.google.com`) | Es un túnel cerrado hacia la PWA web de Google. **No expone ninguna API REST/WebSocket local ni pública** para conectar **Nexus IA Mobile**, usar `SpeechRecognizer` propio, operar en tu red Tailscale o enlazar un futuro **Nexus IA Watch** por BLE. |
| **Antigravity App Desktop (Electron)** y `ConversationService` interno | App de escritorio / RPC interno para agentes | La app de escritorio **no expone una API pública externa**. Su servicio interno `product.v1.ConversationService` (Connect HTTP+JSON) solo recibe dirección efímera y token CSRF dentro de shells lanzadas por un agente y únicamente documenta `Create`/`List`/`Get`/`Update`/`Delete`, **sin** envío de turnos posteriores (`SendMessage`), streaming en vivo, cancelación ni aprobación de permisos. |
| **Hooks (`hooks.json`) y MCP** | Oficiales (complementarios) | Son reactivos (se ejecutan *durante* un turno), no inician instrucciones desde fuera. Sin embargo, son excelentes **complementos** para auditoría, notificaciones (`Stop` hook) y futuras herramientas MCP (p. ej. enviar alertas al reloj ESP32). |

---

## 3. Resultados de pruebas reales en este Windows 11

Se ejecutaron pruebas reales de solo lectura y de ejecución controlada sobre tu entorno local sin modificar configuraciones ni instalar software todavía:

| Prueba | Comando / Verificación | Resultado real obtenido | Conclusión |
| :--- | :--- | :--- | :--- |
| **Entorno local** | `agy --version`, `pip show google-antigravity`, comprobación de Tailscale y `GEMINI_API_KEY` | `agy.EXE` **v1.1.27** instalada y autenticada; SDK **v0.1.6** instalada (PyPI: **v0.1.24** con wheels `win_amd64`); `GEMINI_API_KEY`: **no configurada**; Tailscale: **no instalado aún**; carpeta `~/.gemini/config/projects/` **presente** con proyectos JSON reales. | El equipo ya tiene cuenta activa en `agy`, proyectos compartidos en disco y Python 3.12 operativo. |
| **Subcomandos modernos en CLI local** | `agy acp --help` y `agy conversations --help` | En `v1.1.27` ambos subcomandos aún no existen (muestra la ayuda general). `releases.json` confirma que la última versión oficial es **`v1.5.30`**. | Se requiere ejecutar `agy update` antes de usar ACP (se hará tras tu autorización). |
| **Test 1 — Prompt único JSON** | `agy -p "Responde exactamente con la palabra: HOLA_PRUEBA_1" --output-format json` | **Éxito (`exit 0`, 2,24 s).** Devolvió JSON válido con `conversation_id: 537e65e0-6ef9-420e-aa99-bc7c78147c06`, `status: SUCCESS`, `response: "HOLA_PRUEBA_1\n"` y métricas de tokens. | Comunicación externa → Antigravity → respuesta estructurada **100% operativa hoy**. |
| **Test A — Streaming NDJSON multiturno** | Subproceso Python con `agy --input-format stream-json --output-format stream-json` (2 turnos consecutivos) | **Éxito (`exit 0`).** Evento `init` con 57 herramientas y `permission_mode: request-review`. Turno 1 (`2,23 s`) respondió `PRUEBA_STREAM_OK`; Turno 2 (`2,19 s` incremental, `cache_read_tokens: 35842`) recordó la palabra exacta en el mismo proceso. | Sesión persistente multiturno con bajo overhead y caché de contexto verificada. |
| **Test B — Reanudación por ID** | `agy -p "..." --conversation 537e65e0-... --output-format json` | **Éxito (`exit 0`, `num_turns: 2`).** Recordó `HOLA_PRUEBA_1` de la invocación anterior. | Reanudación de conversaciones por ID verificada. |
| **Test C — Permisos en modo Headless** | `agy -p "Ejecuta 'echo TEST_PERMISO_OK'..." --output-format stream-json` | `run_command` pasó a `ACTIVE` → `ERROR`. `stderr`: *"a tool required the 'command' permission that headless mode cannot prompt for, so it was auto-denied."* | **Confirmado empíricamente:** el modo Headless puro no resuelve la autorización interactiva de operaciones. |

---

## 4. Matriz comparativa frente a las 8 funcionalidades del proyecto

| Funcionalidad requerida | `agy acp` (JSON-RPC) | CLI Headless (`stream-json`) | Python SDK (`google-antigravity`) |
| :--- | :---: | :---: | :---: |
| **1. Instrucciones por voz y texto** | ✅ Completo (+ adjuntos) | ✅ Solo texto en stream | ✅ Completo (+ multimodal) |
| **2. Seleccionar proyectos** | ✅ `cwd`, `--add-dir` + catálogo `~/.gemini/config/projects/*.json` | ✅ `--project <id>` + `cwd` | ⚠️ Por ruta de `workspaces=[...]` |
| **3. Iniciar y continuar conversaciones** | ✅ `session/new`, `list`, `load`, `resume`, `fork` | ✅ `--conversation <id>`, `--continue` | ✅ `save_dir` + `conversation_id` |
| **4. Supervisar agentes y trabajos** | ✅ `session/update` (thoughts, tools, diffs, estado) | ✅ `step_update` (`tool_info`, `subagent_info`) | ✅ `response.chunks`, `conversation.history` |
| **5. Recibir resultados y notificaciones** | ✅ Streaming + push vía FastAPI/WS | ✅ Streaming + push vía FastAPI/WS | ✅ Streaming + push vía FastAPI/WS |
| **6. Autorizar o rechazar operaciones** | ✅ **Nativo** (`session/request_permission`) | ❌ Auto-denegado (requiere workaround con hooks) | ✅ **Nativo** (`policy.ask_user` async) |
| **7. Cancelar trabajos** | ✅ **Nativo** (`session/cancel`, mantiene sesión) | ⚠️ Matar/interrumpir subproceso | ✅ **Nativo** (`await response.cancel()`) |
| **8. Consultar el historial** | ✅ SQLite propio + `session/list` / `agy conversations list` | ⚠️ SQLite propio (CLI no tiene listado JSON en v1.1.27) | ✅ SQLite propio + `save_dir` |
| **Usa suscripción Google actual (gratis)** | ✅ **Sí (OAuth CLI)** | ✅ **Sí (OAuth CLI)** | ❌ **No** (requiere API Key / Vertex / local) |
| **Estabilidad oficial** | ✅ Alta (estándar usado por Android Studio, JetBrains, Zed) | ✅ Alta (diseñado para CI/scripts) | ⚠️ Alpha (`0.1.x`) |

---

## 5. Limitaciones y riesgos identificados

1. **Separación respecto a la ventana de Antigravity App Desktop:**
   Ninguna interfaz oficial (ni ACP, ni Headless, ni el SDK) permite inyectar mensajes ni abrir conversaciones creadas dentro de la **Antigravity App de escritorio** (ACP devuelve código `-32002` si se intenta cargar una sesión de la App Desktop). Sin embargo, **Antigravity CLI/ACP y Antigravity App comparten**:
   - la misma cuenta OAuth y cuota,
   - los mismos proyectos locales (carpetas y archivos en disco y `~/.gemini/config/projects/`),
   - las mismas reglas, skills, plugins, MCP y hooks.
   - *Implicación:* Las conversaciones gestionadas desde **Nexus IA** vivirán en el ámbito de **Antigravity CLI / ACP** y en la base de datos SQLite de **Nexus IA Bridge** (y serán visibles/reanudables en terminal con `agy --conversation <id>`).

2. **Versión local de `agy` desactualizada (`v1.1.27` vs `v1.5.30`):**
   Es obligatorio actualizar la CLI con `agy update` para desbloquear `agy acp`, `agy conversations`, `agy usage --json` y `--mode auto`.

3. **Disponibilidad del equipo Windows 11:**
   El ordenador debe permanecer encendido, con conexión a Internet y sin suspensión activa mientras se controle de forma remota (el servidor Windows puede ejecutarse como servicio o tarea programada con Tailscale activo).

4. **Notificaciones push fuera de la red local:**
   Con Tailscale y WebSockets, las notificaciones llegan al instante mientras la conexión esté activa. Para notificaciones con la app Android en segundo plano o pantalla apagada sin abrir puertos públicos, en la Fase 8 habrá que decidir entre:
   - un **Foreground Service** ligero en Android sobre el WebSocket por Tailscale (100% gratuito, sin servidores de terceros, ligero consumo de batería), o
   - un servicio gratuito de push (p. ej. Firebase Cloud Messaging o ntfy), manteniendo siempre los datos sensibles sobre Tailscale.

5. **Seguridad y credenciales:**
   Tailscale cifra el tráfico de extremo a extremo con WireGuard y evita abrir puertos en el router, pero igualmente el servidor FastAPI añadirá **autenticación propia mediante token Bearer / intercambio de clave** almacenada en variables de entorno o Windows Credential Manager / Android EncryptedSharedPreferences (nunca en el código fuente).

---

## 6. Propuesta de solución técnica más estable

Se propone una **arquitectura desacoplada por adaptadores** donde **Nexus IA Bridge** expone una API unificada (REST + WebSockets) para **Nexus IA Mobile** (y en el futuro para un puente BLE hacia **Nexus IA Watch**), aislando completamente el protocolo de comunicación con Antigravity:

```mermaid
flowchart LR
    subgraph Mobile["Nexus IA Mobile (Kotlin + Jetpack Compose)"]
        UI["UI + SpeechRecognizer"]
        BLE["Módulo BLE futuro (Nexus IA Watch / ESP32)"]
        Client["Cliente REST + WebSocket"]
        BLE -. "Comandos cortos / Aprobaciones" .-> Client
        UI --> Client
    end

    subgraph Net["Red Privada Cifrada (Sin puertos públicos)"]
        TS["Tailscale (WireGuard VPN)"]
    end

    subgraph Win["Nexus IA Bridge (Windows 11 - Python + FastAPI)"]
        API["REST API + WebSocket Hub + Auth Bearer"]
        DB[("SQLite (Historial, Proyectos, Auditoría)")]
        Orch["Gestor de Sesiones y Aprobaciones"]
        Adapter["Interfaz AgentBackend"]
        ACP["Adaptador Principal: agy acp (JSON-RPC 2.0)"]
        FB["Adaptadores Opcionales: stream-json / Python SDK"]
        API --> Orch
        Orch --> DB
        Orch --> Adapter
        Adapter --> ACP
        Adapter -.-> FB
    end

    subgraph AG["Google Antigravity Local"]
        Proj["Proyectos y Workspaces (~/.gemini/config/projects)"]
        Core["Motor Antigravity CLI (OAuth Google)"]
        ACP --> Core
        Core --> Proj
    end

    Client <--> TS <--> API
```

### Decisiones arquitectónicas clave

1. **Adaptador principal `AcpBackend` (`agy acp --process-per-session`):**
   - Cada conversación activa tiene un proceso trabajador aislado gestionado con `asyncio.create_subprocess_exec`.
   - El servidor traduce las notificaciones ACP (`session/update`) a eventos WebSocket estandarizados hacia Android (`text_delta`, `thought_delta`, `tool_start`, `tool_end`, `turn_done`, `error`).
   - Cuando `agy acp` envía `session/request_permission`, el servidor registra una solicitud pendiente en SQLite con un `approval_id`, notifica a Android en tiempo real y queda esperando (`asyncio.Future` con timeout seguro configurable) la respuesta del usuario (`allow_once`, `allow_always`, `reject`).
   - Cuando el usuario pulsa *Cancelar* en Android, el servidor envía `session/cancel` por JSON-RPC sin destruir la sesión.

2. **Preparación limpia para el futuro Nexus IA Watch (Bluetooth BLE):**
   - El protocolo de eventos y comandos del servidor usará mensajes cortos y semánticos (`prompt_short`, `status_summary`, `approval_request` con título breve + `approval_id`, `approval_decision`, `cancel_job`).
   - Así, en una fase futura, **Nexus IA Mobile** actuará como **pasarela BLE ↔ Tailscale** hacia **Nexus IA Watch** sin cambiar **Nexus IA Bridge** ni tocar el núcleo de Antigravity.

3. **Almacenamiento en SQLite (Nexus IA Bridge):**
   - Tablas previstas: `projects_cache`, `conversations`, `messages`, `tool_executions`, `approval_requests`, `audit_log`.
   - Permite consultar el historial de forma instantánea desde Android incluso si no hay ningún proceso `agy` corriendo en ese momento.

4. **Plan B integrado (sin riesgo de bloqueo):**
   - Si tras ejecutar `agy update` existiera cualquier incidencia puntual con `agy acp` en Windows, la interfaz `AgentBackend` permite activar el adaptador `HeadlessStreamBackend` (ya verificado funcionando hoy) o `SdkBackend` (si se aportara una `GEMINI_API_KEY`) sin alterar ni la API REST/WS ni la app Android.

---

## 7. Puntos a confirmar antes de pasar a la Fase 2

Para avanzar a la **Fase 2 (Crear el servidor intermediario en Windows 11)**, necesito tu confirmación sobre:

1. **Aprobación del enfoque técnico:** ¿Confirmas usar **`agy acp` (actualizando `agy` de `v1.1.27` a `v1.5.30`)** como motor principal con tu cuenta Google actual (sin coste de API), manteniendo la arquitectura modular `AgentBackend`?
2. **Ubicación del código del proyecto:** ¿Creamos la estructura del repositorio (`server/`, `android/`, `docs/`) dentro del workspace actual (`c:\Users\emilio\Desktop\PROYECTOS\NEXUS IA`) o en una subcarpeta `ag-control/`?
3. **Actualización de `agy`:** ¿Autorizas ejecutar `agy update` al inicio de la siguiente fase para verificar en directo el handshake real de `agy acp` en este equipo?
