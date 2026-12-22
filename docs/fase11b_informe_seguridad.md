# Informe de Seguridad — Fase 11B: Nexus IA Standalone (`v0.11.0-beta`)

**Fecha:** 2026-12-21  
**Alcance:** Integración de `tsnet` embebido (`tsbridge.aar`) en `com.nexusia.mobile`, almacenamiento de identidad criptográfica, aislamiento de red, revocación y límites de Android 16 / HyperOS.

---

## 1. Protección independiente de identidad y credenciales

| Secreto / Estado | Mecanismo de protección | Alias / Ubicación | Excluido de copias Android |
|---|---|---|---|
| **Token Nexus IA Bridge (Standalone)** | Cifrado AES-256-GCM en Android Keystore | `nexus_ia_mobile_bridge_token_v1` (`nexus_ia_secure_prefs`) | Sí (`allowBackup="false"` + `data_extraction_rules.xml`) |
| **Token Nexus IA Bridge (Tailscale clásico / Cloudflare)** | Cifrado AES-256-GCM independiente | `nexus_ia_mobile_bridge_token_v1` (claves separadas `ts_*` / `cf_*`) | Sí |
| **Identidad criptográfica `tsnet` (clave privada WireGuard + machine key)** | `AndroidKeystoreTsnetStateStore` (`ipn.StateStore` cifrado AES-256-GCM) | `nexus_ia_tsnet_state_v1` (`nexus_ia_tsnet_secure_state`) | Sí (`cloud-backup` y `device-transfer` excluidos) |
| **Directorio auxiliar `tsnet_state/` (`logs/`, `tmp/`)** | Almacenamiento interno `MODE_PRIVATE` (`0700`) sin claves en claro | `filesDir/tsnet_state/` | Sí (`<exclude domain="file" path="tsnet_state" />`) |

- **Sin claves embebidas en el APK ni en el código fuente:** el alta del nodo Standalone usa exclusivamente el flujo oficial `BrowseToURL` de Tailscale en el navegador del dispositivo.
- **Sin copiar credenciales de la app oficial Tailscale:** `nexus-ia-mobile` genera su propia identidad criptográfica independiente.
- **Sin reutilizar el token revocado de la PoC:** el dispositivo PoC (`dev-958043c05817`) quedó revocado en SQLite y su IP temporal `100.66.56.7` fue eliminada de `config.tailscale.json`.

---

## 2. Seguridad de transporte y red

- **Cero proxies locales abiertos:** todo el tráfico REST, descargas en streaming y WebSockets sobre Standalone viaja en memoria a través de `tsnet.Server.Dial` (WireGuard + gVisor `netstack`). Ninguna otra app instalada en Android puede usar el túnel.
- **Validación TLS 1.2+ estricta:** `tsbridge.go` fuerza `tls.VersionTLS12` sin `InsecureSkipVerify`. `android:usesCleartextTraffic="false"` y `ServerUrlValidator` rechazan `http://`, `ws://` y credenciales en URL.
- **Sin `VpnService` ni `root`:** la lectura de interfaces de red en Android 16 usa `ConnectivityManager` oficial inyectado en `tailscale.com/net/netmon.RegisterInterfaceGetter`.
- **Restricciones en el servidor intactas:** `allowed_client_ips`, `allowed_tailscale_users`, protección anti-fuerza bruta, auditoría SQLite, políticas de aprobación (manual por defecto, sin modificación autónoma por el agente) y bloqueo de archivos sensibles (`.env`, claves, etc.) siguen aplicándose íntegramente en `Nexus IA Bridge`.
- **Revocación inmediata:** revocar el token de dispositivo en SQLite devuelve `HTTP 401` (REST) y detiene la reconexión WSS (`WsConnectionState.AuthFailed`). Revocar el nodo en Tailscale o pulsar «Revocar identidad» en Ajustes destruye la clave local en Keystore y cierra los sockets activos.
