# Informe de Pruebas — Fase 11B: Nexus IA Mobile Standalone (`v0.11.0-beta`)

**Fecha:** 2026-12-21  
**Entorno:** Windows 11 (`Nexus IA Bridge v0.10.0` + Tailscale Serve privado) + Poco F6 (`Android 16 / HyperOS 3.0`, `com.nexusia.mobile`, `versionCode = 9`).

---

## 1. Pruebas automáticas (99 / 99 superadas · 0 fallos)

| Suite | Tipo | Resultado | Cobertura |
|---|---|---|---|
| **Nexus IA Bridge (Python `unittest`)** | Regresión API/WSS/Seguridad/Continuidad/Notificaciones | **46 / 46 OK** (1 live-ACP omitida por configuración por defecto) | Autenticación, `allowed_client_ips`, revocación, explorador, `.env`, continuidad, cola, notificaciones Windows. |
| **Módulo Go `android/tsnet_go` (`go test`)** | Unitarias nativas Go | **3 / 3 PASS** (`0,327 s`) | `androidStateStoreAdapter` (lectura/escritura/borrado), rechazo de `http://`/`ws://`/credenciales en URL, estado `NOT_STARTED`. |
| **Nexus IA Mobile (Android JVM `testDebugUnitTest`)** | Unitarias / Simuladas JVM | **50 / 50 OK** (`0` fallos) | 46 pruebas previas + 4 pruebas nuevas de Fase 11B (`TsnetTransportClient` REST/TLS/401, descargas binarias y streaming, `BridgeWebSocketManager` sobre `tsnet` con `since_seq` y corte en `401`, `RoutingBridgeTransportClient` + `NexusViewModel` cambio `STANDALONE` ↔ `TAILSCALE` sin duplicar ni perder estado). |

> **Diferenciación explícita:** Las 50 pruebas JVM validan los contratos de `BridgeTransportClient`, `TsnetTransportClient`, `BridgeWebSocketManager` y `NexusViewModel` mediante un `FakeTsnetGateway` determinista; la ejecución nativa ARM64 del motor `tsnet` (`tsbridge.aar`) se validó directamente en hardware real (Poco F6 con Android 16).

---

## 2. Pruebas físicas en Poco F6 (Android 16 / HyperOS, 5G sin app Tailscale ni WiFi)

| Área validada físicamente en Poco F6 | Estado | Evidencia |
|---|---|---|
| Actualización sobre `v0.10.0-beta` conservando datos y firma | **Confirmada por el usuario** | Instalado `nexus-ia-mobile-v0.11.0-beta.apk` (`versionCode = 9`); conservados avisos, modo de voz, plantillas y perfil clásico. |
| Activación Standalone y autenticación oficial de nodo | **Confirmada** | Nodo `nexus-ia-mobile` (`100.84.16.82`) activo en `tailscale status` con `poco-f6` (`100.82.31.119`) `offline`. |
| Autorización estricta y token individual nuevo | **Confirmada** | Añadida únicamente `100.84.16.82` en `config.tailscale.json` y aprovisionado `dev-8158edf1d333`. |
| Integración funcional completa en Standalone (5G sin VPN externa) | **Confirmada por el usuario** («ok, todo funciona perfectamente») | Proyectos, explorador, voz/TTS, streaming, continuidad y cambio de transporte operativos en 5G. |
| Pruebas prolongadas de batería / estabilidad extendida (24 h) y revocación adicional en dispositivo de prueba dedicado | **Programadas para Fase 11C** | La revocación de dispositivo (`HTTP 401`) ya fue probada en vivo en 11A (`dev-958043c05817`) y en unitarias 11B; la validación prolongada de 24 h / batería se consolidará en la Fase 11C previa a `v1.0`. |
