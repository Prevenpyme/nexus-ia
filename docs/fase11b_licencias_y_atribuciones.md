# Informe de Licencias, Atribuciones y Dependencias Externas — Fase 11B (Nexus IA Mobile v0.11.0-beta)

**Fecha:** 2026-12-21  
**Ámbito:** Biblioteca nativa `tsbridge.aar`, módulo Go `android/tsnet_go/`, aplicación Android `com.nexusia.mobile` y servidor `Nexus IA Bridge`.

---

## 1. Licencias de código abierto integradas (incluidas en la app en *Ajustes → Acerca de / Licencias*)

| Componente | Versión fijada | Licencia | Obligación principal |
|---|---|---|---|
| **Tailscale (`tailscale.com/tsnet`)** | `v1.106.7` | **BSD-3-Clause** | Conservar aviso de copyright y texto de licencia en distribuciones binarias. |
| **Go Standard Library & Runtime** | `go1.27.5` | **BSD-3-Clause** | Conservar aviso de copyright de *The Go Authors*. |
| **`golang.org/x/mobile` (`gomobile`/`gobind`) y `golang.org/x/*`** | `v0.0.0-20261210` / `go.mod` | **BSD-3-Clause** | Conservar aviso de copyright. |
| **`gVisor` (`gvisor.dev/gvisor` netstack)** | `v0.0.0-20261117` | **Apache License 2.0** | Aviso de licencia Apache 2.0 e indicación si hay modificaciones (ninguna realizada). |
| **`wireguard-go` (`github.com/tailscale/wireguard-go`)** | `v0.0.0-20261204` | **MIT License** | Conservar aviso de copyright y permiso MIT. |
| **`gorilla/websocket`** | `v1.5.4-0.20250319` | **BSD-2-Clause** | Conservar aviso de copyright BSD-2-Clause. |
| **`filippo.io/edwards25519` / `go4.org/*` / `klauspost/compress`** | Fijadas en `android/tsnet_go/go.mod` | **BSD-3-Clause / Apache-2.0 / MIT** | Compatibles con distribución privada y comercial sin copyleft fuerte. |
| **Kotlin, Jetpack Compose, AndroidX, Material 3, OkHttp, Coroutines, Serialization** | `android/gradle/libs.versions.toml` | **Apache License 2.0** | Compatibles con distribución binaria con atribución. |
| **FastAPI, Starlette, Pydantic, httpx** (Windows Bridge) | `server/requirements.txt` | **MIT / BSD-3-Clause** | Uso libre en Windows 11. |
| **Uvicorn** (Windows Bridge) | `server/requirements.txt` | **BSD-3-Clause** | Uso libre en Windows 11. |

> Ninguna dependencia crítica utiliza GPL/AGPL copyleft fuerte que impida distribuir `Nexus IA Mobile` como aplicación privada.

---

## 2. Verificación del plan gratuito y dependencias externas que conserva Nexus IA

- **Coste recurrente:** **`0 €/mes`** bajo el plan **Tailscale Personal Free** (uso personal, hasta 3 usuarios / 100 dispositivos en la tailnet, MagicDNS y certificados HTTPS `*.ts.net` incluidos).
- **Dependencias externas reales que conserva Nexus IA Standalone:**
  1. **Plano de control de Tailscale (`controlplane.tailscale.com`):** coordina intercambio de claves públicas WireGuard, identidad del nodo e inicio de sesión OAuth con tu cuenta de Google. No descifra el tráfico entre el móvil y tu PC.
  2. **Relays DERP de Tailscale (solo cuando NAT/CGNAT móvil impide UDP directo):** reenvían paquetes WireGuard ya cifrados de extremo a extremo.
  3. **Google Antigravity / cuenta Google en Windows 11:** backend oficial de IA mediante `agy acp`.
- **Telemetría desactivada:** `tsbridge.go` fija `TS_NO_LOGS_NO_SUPPORT=true` para evitar subir registros de diagnóstico a los servidores de logs de Tailscale.
