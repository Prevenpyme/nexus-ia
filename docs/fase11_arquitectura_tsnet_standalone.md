# Arquitectura Prevista — Fase 11: Nexus IA Standalone con `tsnet` Embebido

**Objetivo futuro:** permitir que `Nexus IA Mobile` se conecte directamente a `Nexus IA Bridge` en Windows 11 con **coste 0 €/año** y **sin instalar ni abrir la app externa de Tailscale**, ejecutando un nodo Tailscale en *userspace* (`tsnet`) dentro del propio proceso de la app Android.

> [!IMPORTANT]
> **Criterio de honestidad técnica:** Esta arquitectura **NO se da por viable definitivamente** hasta ejecutar una prueba de concepto (PoC) real en el Poco F6 (Android 16 / HyperOS) que verifique arranque, DNS, cambio WiFi ↔ 4G/5G y ausencia de fallos de sandbox `netlinkrib`.

---

## 1. Arquitectura propuesta

```text
Nexus IA Mobile (Kotlin / Jetpack Compose)
   │  OkHttpClient con SocketFactory + Dns personalizados
   ▼
Módulo nativo `tsbridge.aar` (Go + tailscale.com/tsnet + gVisor netstack, compilado vía gomobile)
   │  Almacenamiento de identidad cifrado en filesDir + AuthKey protegida en Android Keystore
   │  Túnel WireGuard UDP/DERP directo (sin VpnService de Android, sin ocupar ranura VPN)
   ▼
Tailscale en Windows 11 (desktop-j9dm6jh · 100.120.112.46)
   ▼
Nexus IA Bridge (127.0.0.1:8765)
```

---

## 2. Dependencias, licencias y requisitos de compilación

| Componente | Licencia | Requisitos en Windows 11 |
| --- | --- | --- |
| `tailscale.com/tsnet` (Go) | **BSD-3-Clause** (compatible y gratuita) | Go 1.23+ |
| `golang.org/x/mobile/cmd/gomobile` | **BSD-3-Clause** | Android NDK (r27+) + SDK API 29+ |
| ABI objetivo | — | `arm64-v8a` (Poco F6 y móviles Android modernos; evita hinchar APK con ABIs heredadas) |

---

## 3. Autenticación y almacenamiento seguro de identidad

- **Primera vinculación:** el usuario introduce (o escanea) una **Tailscale Auth Key** (preferiblemente *pre-authorized*, de un solo uso y caducidad corta) o completa login OAuth interactivo de Tailscale la primera vez.
- **Persistencia:** el estado criptográfico del nodo (`tsnet.Server.Dir`) se almacena exclusivamente en `context.filesDir/tsnet_state` (directorio privado de la app con `allowBackup="false"`), y las credenciales auxiliares se cifran con **Android Keystore (AES-256-GCM)**.
- **Revocación:** revocar el nodo `nexus-ia-poco-f6-embedded` en el panel de Tailscale **y/o** revocar el token individual en `Nexus IA Bridge`.

---

## 4. Limitaciones y riesgos que debe validar la PoC antes de implementar

1. **Restricción `netlinkrib: permission denied` en Android 11+:** Go `net.Interfaces()` falla en el sandbox de Android sin `VpnService`; hay que validar que la integración de `netmon` / `ConnectivityManager` funciona sin crashes en Android 16 (HyperOS).
2. **Tamaño del APK:** incorporar el runtime de Go + `tsnet` + `gVisor` añade aproximadamente **+15 a +25 MB** incluso compilando solo para `arm64-v8a`.
3. **Latencia de arranque en frío:** levantar el nodo WireGuard/DERP al abrir la app puede requerir **1–3 segundos**.
4. **Cambio de red WiFi ↔ 4G/5G y Doze:** verificar que `tsnet` re-negocia DERP/WireGuard limpiamente al cambiar de interfaz sin colgar sockets OkHttp.
5. **Política de transición:** conservar siempre el perfil `Tailscale externo` como respaldo en `BridgeTransportProfile` hasta que `tsnet` supere todas las pruebas físicas.
