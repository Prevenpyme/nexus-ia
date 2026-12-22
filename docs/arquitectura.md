# Arquitectura de Nexus IA

## Visión general

**Nexus IA** está diseñado como una plataforma modular en capas, desacoplada de cualquier proveedor concreto de inteligencia artificial y preparada para crecer hacia múltiples clientes (móvil y reloj inteligente) sin reescribir el núcleo del servidor.

### Componentes oficiales

1. **Nexus IA Bridge (`server/`):** Servidor intermediario en Windows 11 escrito en Python con FastAPI, Asyncio, REST API, WebSockets y SQLite.
2. **Nexus IA Mobile (`android/` — Fase 5+):** Futura aplicación Android en Kotlin y Jetpack Compose con `Android SpeechRecognizer`.
3. **Nexus IA Watch (futuro):** Posible reloj inteligente basado en ESP32 conectado mediante Bluetooth BLE a **Nexus IA Mobile** (el reloj nunca habla directamente con Internet ni requiere cambios en el servidor Windows).

## Diagrama de arquitectura

```mermaid
flowchart LR
    subgraph Watch["Nexus IA Watch (Futuro - ESP32 BLE)"]
        WUI["Alertas breves / Aprobación rápida / Comandos cortos"]
    end

    subgraph Mobile["Nexus IA Mobile (Android - Fase 5+)"]
        MUI["Jetpack Compose + SpeechRecognizer"]
        BLE["Pasarela BLE futura"]
        MClient["Cliente REST + WebSocket"]
        WUI <-. "Bluetooth BLE" .-> BLE
        BLE -.-> MClient
        MUI --> MClient
    end

    subgraph VPN["Red Privada Cifrada (Fase 3)"]
        TS["Tailscale (WireGuard, sin puertos públicos)"]
    end

    subgraph Bridge["Nexus IA Bridge (Windows 11 - Python/FastAPI)"]
        API["API REST v1 + WebSocket Hub + Auth Bearer"]
        ORCH["BridgeOrchestrator (Jobs, Locks, Idempotencia, Aprobaciones)"]
        DB[("SQLite WAL (Historial, Eventos seq, Auditoría)")]
        IFACE["Interfaz abstracta AgentBackend"]
        ACP["AcpBackend (agy acp JSON-RPC 2.0)"]
        HL["HeadlessStreamBackend (agy stream-json)"]
        FUT["Futuros adaptadores (SDK, Ollama, otros proveedores)"]
        API --> ORCH
        ORCH --> DB
        ORCH --> IFACE
        IFACE --> ACP
        IFACE -.-> HL
        IFACE -.-> FUT
    end

    MClient <--> TS <--> API
```

## Principios de diseño

### 1. Independencia de proveedor (`AgentBackend`)
El orquestador (`orchestrator.py`), la base de datos (`database.py`) y la API (`app.py`) **no contienen ninguna dependencia específica de Google Antigravity**. Toda comunicación con un motor de IA pasa por el contrato abstracto `AgentBackend` (`server/nexus_bridge/backends/base.py`):

- `create_session()` / `resume_session()`
- `send_prompt(..., on_event, on_permission)`
- `cancel_turn()`
- `capabilities` (streaming, aprobaciones interactivas, cancelación, persistencia, selección de modelo, multimodalidad)

Incorporar otro proveedor (por ejemplo, modelos locales vía Ollama/LiteRT, Antigravity Python SDK u otro agente CLI/API) solo requiere implementar una nueva subclase de `AgentBackend`.

### 2. Desacoplamiento cliente ↔ trabajo y resiliencia ante cortes móviles
- Cada instrucción se ejecuta en una tarea `asyncio` independiente gestionada por `BridgeOrchestrator`.
- Si **Nexus IA Mobile** pierde cobertura móvil o cierra el WebSocket, el trabajo **continúa ejecutándose en Windows 11**.
- Todos los eventos se guardan en SQLite con número de secuencia monótono (`seq`). Al reconectar, el móvil envía `since_seq` (por WebSocket o `GET /api/v1/events?since_seq=...`) y recupera exactamente los eventos perdidos.
- La idempotencia mediante `client_request_id` (índice único en SQLite por `(conversation_id, client_request_id)`) evita ejecutar instrucciones duplicadas cuando el móvil reintenta una petición tras un corte de red.

### 3. Preparación para Nexus IA Watch (Bluetooth BLE)
Sin implementar aún ninguna funcionalidad específica del reloj, el protocolo de eventos y aprobaciones de **Nexus IA Bridge** ya incluye:
- `compact_summary`: texto corto (≤ 90 caracteres) optimizado para pantallas pequeñas y paquetes BLE.
- `requires_action`: bandera booleana que identifica eventos que requieren decisión del usuario (p. ej. `approval_requested`).
- `input_source`: admite `"text"`, `"voice"` y `"watch"` para trazabilidad de origen.
- Flujo de decisión puntual por `approval_id` (`allow_once` / `reject`) y cancelación por `job_id`.
