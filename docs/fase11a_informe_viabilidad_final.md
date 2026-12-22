# Informe Final de Viabilidad — Fase 11A: Nexus IA Standalone (PoC `tsnet` embebido)

**Fecha:** 2026-12-21  
**Dictamen:** VIABLE (10/10 criterios de aceptación superados; 20/20 pruebas físicas confirmadas en Poco F6 con Android 16 / HyperOS).

## 1. Resultados clave verificados
- `tailscale.com/tsnet` (`v1.106.7`) compilado con Go `1.27.5` + `gomobile` + Android NDK `28.2.13676358` (`arm64-v8a`, alineado a 16 KB) se ejecuta dentro del APK aislado `com.nexusia.standalone.poc` sin `VpnService` y sin la app oficial de Tailscale.
- Conexión privada directa por 5G (`nexus-ia-poc-f6` → `100.66.56.7`, con `poco-f6` `100.82.31.119` offline).
- HTTPS REST (`HTTP 200`, `Bridge v0.10.0`, `antigravity_connected: true`) y WSS en tiempo real (`15` eventos reales recibidos) validados con TLS 1.2+ estricto.
- Persistencia de identidad tras cierre/reapertura, recuperación tras cambios WiFi ↔ 5G / modo avión y pantalla bloqueada confirmados.
- Revocación de token individual (`dev-958043c05817`) confirmada con bloqueo `HTTP 401`.

## 2. Soluciones Android 16 / HyperOS implementadas
1. `netlinkrib: permission denied` resuelto mediante `AndroidNetworkProvider` (`ConnectivityManager`) registrado con `tailscale.com/net/netmon.RegisterInterfaceGetter`, `UpdateLastKnownDefaultRouteInterface` y `UpdateLastKnownDefaultGateway`.
2. `panic: no safe place found to store log state` resuelto fijando `TS_LOGS_DIR`, `TMPDIR`, `HOME`, `XDG_CONFIG_HOME`, `XDG_CACHE_HOME` en el directorio privado de la app y `TS_NO_LOGS_NO_SUPPORT=true`.

## 3. Métricas reales medidas
- `tsbridge.aar` (`arm64-v8a`, `-ldflags="-s -w"`): **`8,00 MB`** (`8.392.004 bytes`).
- `nexus-ia-standalone-poc.apk` (debug sin minificar): **`63,96 MB`** (`67.069.231 bytes`).
- Consumo de memoria en Poco F6 (`dumpsys meminfo`): **`135,6 MB` TOTAL PSS** (`Native Heap: 18,3 MB`, `Dalvik Heap: 4,1 MB`, `Graphics: 29,8 MB`).
- Coste adicional recurrente: **`0 €/mes`** (Tailscale Personal Free, licencias `BSD-3-Clause`).

## 4. Limpieza post-prueba
- Restaurado `server/config.tailscale.json` a `allowed_client_ips = ["100.82.31.119"]` y reiniciado `NexusIABridge`.
- Eliminados `%LOCALAPPDATA%\NexusIA\poc_test.token` y `poc_test.device_id`.
- `Nexus IA Mobile v0.10.0-beta` y su copia de seguridad en `%LOCALAPPDATA%\NexusIA\backups\pre_phase11a_20261221_120110\` permanecen intactos.

## 5. Siguiente etapa pendiente de autorización
Fase 11B: integración completa de `tsnet` embebido en `Nexus IA Mobile` (`com.nexusia.mobile`) manteniendo el transporte actual como respaldo opcional, añadiendo avisos `BSD-3-Clause` y conservando firma e historial.
