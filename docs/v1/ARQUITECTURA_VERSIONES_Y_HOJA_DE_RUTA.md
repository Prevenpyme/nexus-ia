# Arquitectura Definitiva, Licencias, Versiones, Limitaciones y Hoja de Ruta — Nexus IA

---

## 1. Arquitectura definitiva (Nexus IA v1.0 Standalone)

```mermaid
flowchart LR
    M["Nexus IA Mobile (Android 16 · Kotlin + Compose)"] --> T{"BridgeTransportClient"}
    T -->|"Standalone (Principal)"| TS["TsnetEngineManager (tsbridge.aar · ARM64 · Keystore StateStore)"]
    T -->|"Respaldo (Opcional)"| OK["OkHttp (App Tailscale / Cloudflare)"]
    TS -->|"WireGuard + TLS 1.2+ (en memoria)"| S["Tailscale Serve (HTTPS 443 · tailnet only)"]
    OK --> S
    S --> B["Nexus IA Bridge (Windows 11 · FastAPI · 127.0.0.1:8765)"]
    B --> DB["SQLite (historial, cola, dispositivos, auditoría)"]
    B --> ACP["Google Antigravity CLI (agy acp · JSON-RPC)"]
    B --> FS["Proyectos autorizados + .nexus/CONTEXTO.md"]
    D["Antigravity Desktop (PC)"] <--> FS
```

---

## 2. Inventario de dependencias y licencias

- **Motor embebido Go (`android/tsnet_go/go.mod`):** `tailscale.com v1.106.7` (BSD-3-Clause), Go `1.27.5` (BSD-3-Clause), `golang.org/x/mobile` y `golang.org/x/*` (BSD-3-Clause), `gvisor.dev/gvisor` (Apache-2.0), `github.com/tailscale/wireguard-go` (MIT), `github.com/gorilla/websocket` (BSD-2-Clause).
- **Android (`android/gradle/libs.versions.toml`):** Kotlin, Jetpack Compose, Material 3, AndroidX Core/Lifecycle/Navigation/WorkManager, Coroutines, Serialization, OkHttp (Apache-2.0).
- **Windows Bridge (`server/requirements.txt`):** FastAPI `0.168.3`, Starlette `1.11.2`, Pydantic `2.14.4` (MIT), Uvicorn `0.58.0`, httpx `0.29.0`, h11 `0.16.0`, certifi `2026.11.20`, websockets `17.4` (BSD-3-Clause / MIT / MPL-2.0).
- **Servicios externos gratuitos:** Tailscale Personal Free (`0 €/mes`: plano de control y relays DERP cifrados extremo a extremo) y Google Antigravity CLI oficial.

---

## 3. Historial de versiones

| Versión | Fase | Hito principal |
|---|---|---|
| `v0.1.0` – `v0.2.0` | Fases 1–2 | Validación oficial de `agy acp` y creación de `Nexus IA Bridge` (FastAPI + SQLite + seguridad). |
| `v0.3.0` – `v0.4.0` | Fases 3–4 | Comunicación remota privada por Tailscale + consola web provisional y pruebas en 4G/5G. |
| `v0.5.0-beta` | Fase 5 | Primera app nativa Android (`Kotlin + Jetpack Compose + Android Keystore`) + HTTPS privado (Tailscale Serve). |
| `v0.6.0-beta` | Fase 6 | Comunicación completa por voz (`SpeechRecognizer` + `TextToSpeech` + modos confirmación/directo). |
| `v0.7.0-beta` | Fase 7 | Centro de mando: cola de trabajos, comandos de voz «Nexus», diccionario técnico, plantillas y diagnóstico. |
| `v0.7.5-beta` | Fase 7B | Detección automática de proyectos del PC + Explorador de solo lectura (código, Markdown, imágenes, PDF, Git, descargas). |
| `v0.8.0-beta` | Fase 8 | Continuidad bidireccional Desktop ↔ móvil (`.nexus/CONTEXTO.md`, hooks oficiales Desktop, `WorkspaceActivityGuard`). |
| `v0.9.0-beta` | Fase 9 | Perfiles de transporte, aprovisionamiento/revocación por dispositivo y auditoría de políticas de aprobación. |
| `v0.10.0-beta` | Fase 10 | Notificaciones nativas Android y Windows 11, Centro de notificaciones, servicio en segundo plano e icono definitivo. |
| `v0.11.0-beta` | Fases 11A–11B | Prueba de concepto y luego integración completa de `tsnet` embebido (`tsbridge.aar`) en Nexus IA Standalone. |
| `v1.0.0-rc1` | Fase 11C | Candidata a lanzamiento: Release R8 firmado (`23,09 MB`), modos de batería, diagnóstico exportable sin secretos y prueba nocturna real (`13 h 47 m`: `0,017%` batería, `0,76 MB` datos, `89,6 MB` PSS). |
| **`v1.0.0`** | **Lanzamiento** | **Versión definitiva Nexus IA Standalone (Mobile `v1.0.0` `versionCode=11` + Bridge `v1.0.0`), aprobada tras validación física y nocturna en Poco F6.** |

---

## 4. Limitaciones conocidas (documentadas con transparencia)

1. **Reinicio de Windows 11:** Tailscale arranca antes del inicio de sesión, pero `NexusIABridge` y `agy` requieren iniciar sesión interactivamente en Windows 11 por protección DPAPI de credenciales.
2. **Segundo plano en Android 15/16 e HyperOS:** los servicios en primer plano `dataSync` tienen un límite oficial de 6 h cada 24 h (`onTimeout()` detiene limpiamente el servicio). Tras 6 h, cierre forzado o Doze profundo, las notificaciones pueden retrasarse hasta que se ejecute `WorkManager` (~15 min) o se abra Nexus IA.
3. **Conversaciones internas de Antigravity Desktop:** Desktop no expone una API oficial para listar o inyectar mensajes directamente en sus hilos locales; la continuidad bidireccional se apoya en el protocolo oficial verificado `.nexus/CONTEXTO.md` + `.agents/hooks.json` + `.agents/rules/nexus-continuidad.md`.

---

## 5. Hoja de ruta futura (fuera del alcance de v1.0)

- **Nexus IA Watch (ESP32 + Bluetooth BLE):** activación por botón físico BLE conectada a `VoiceInputController` (arquitectura ya preparada).
- **Soporte multi-proveedor en `AgentBackend`:** incorporación opcional de otros agentes/modelos manteniendo el mismo Bridge.
- **Migración opcional a keystore de tienda:** si en el futuro se distribuye en Google Play, seguir procedimiento de migración con Play App Signing.
