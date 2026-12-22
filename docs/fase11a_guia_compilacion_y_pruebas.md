# Compilación Reproducible y Guía de Pruebas Físicas — Fase 11A (PoC `tsnet`)

**Fecha:** 2026-12-21  
**Identificador aislado:** `com.nexusia.standalone.poc` (no modifica `com.nexusia.mobile` v0.10.0-beta)

---

## 1. Versiones exactas verificadas y métricas de compilación

| Componente | Versión / Medición real |
| --- | --- |
| **Go** | `go1.27.5 windows/amd64` |
| **`gomobile` / `gobind`** | `golang.org/x/mobile v0.0.0-20261210021432-8278c22f72ca` (BSD-3-Clause) |
| **Tailscale `tsnet`** | `tailscale.com v1.106.7` (BSD-3-Clause) |
| **gVisor netstack** | `gvisor.dev/gvisor v0.0.0-20261117040555-0303b2605d5e` |
| **WireGuard Go** | `github.com/tailscale/wireguard-go v0.0.0-20261204003109-5d2f71d36889` |
| **WebSocket Go** | `github.com/gorilla/websocket v1.5.4-0.20250319132907-e064f32e3674` |
| **Android NDK** | `28.2.13676358` (alineación automática de páginas de **16 KB** para Android 15/16) |
| **ABI compilada** | `arm64-v8a` (exclusiva) |
| **Tamaño `tsbridge.aar`** | **15,21 MB** (`15.211.522 bytes`) |
| **Tamaño `nexus-ia-standalone-poc.apk`** | **44,70 MB** (`44.700.427 bytes`, debug sin R8/minify) |

---

## 2. Comando de compilación reproducible

```powershell
$env:JAVA_HOME = "C:\Program Files\Android\Android Studio\jbr"
$env:PATH = "$env:JAVA_HOME\bin;C:\Program Files\Go\bin;$env:USERPROFILE\go\bin;$env:PATH"
$env:ANDROID_HOME = "$env:LOCALAPPDATA\Android\Sdk"
$env:ANDROID_NDK_HOME = "$env:LOCALAPPDATA\Android\Sdk\ndk\28.2.13676358"

Set-Location "C:\Users\emilio\Desktop\PROYECTOS\NEXUS IA\poc_standalone\tsnet_go"
gomobile bind -target=android/arm64 -androidapi=29 -o "..\android_poc\app\libs\tsbridge.aar" .

Set-Location "C:\Users\emilio\Desktop\PROYECTOS\NEXUS IA\poc_standalone\android_poc"
.\gradlew.bat assembleDebug --no-daemon
```
