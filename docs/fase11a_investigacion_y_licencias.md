# Investigación Técnica Previa, Licencias, Costes y Compatibilidad Android 16 — Fase 11A

**Proyecto:** Nexus IA Standalone (PoC `com.nexusia.standalone.poc`)  
**Fecha:** 2026-12-21  
**Copia de seguridad previa:** `%LOCALAPPDATA%\NexusIA\backups\pre_phase11a_20261221_120110\` (incluye `nexus-ia-mobile-v0.10.0-beta.apk`, `nexus_bridge_remote.db`, `config.tailscale.json` y `config.local.json`).

---

## 1. Auditoría real del entorno en Windows 11

| Herramienta | Estado en Windows 11 | Notas |
| --- | --- | --- |
| **Android NDK** | ✅ **Ya instalado** (`27.0.12077973` y **`28.2.13676358`**) | **NDK r28** compila nativamente alineado a páginas de **16 KB** (requisito Android 15/16). |
| **JDK / Gradle / SDK** | ✅ **Ya instalados** (Android Studio JBR + `sdkmanager` + Gradle 8.12) | Sin cambios necesarios. |
| **Go (`go`)** | ❌ **No instalado** | Necesario para compilar `tailscale.com/tsnet`. Se requiere autorización del usuario para instalar Go oficial (`GoLang.Go`). |
| **`gomobile` / `gobind`** | ❌ **No instalados** | Herramientas oficiales de Go (`golang.org/x/mobile`) para generar el archivo `.aar` ARM64. |

---

## 2. Licencias y costes reales (verificados)

- **`tailscale.com/tsnet` y `golang.org/x/mobile` (`gomobile`):** licencia **BSD-3-Clause**. Compatible con Nexus IA; únicamente exige conservar el aviso de copyright y licencia BSD-3-Clause en la documentación/distribución.
- **Plan Personal Free de Tailscale:**
  - **Coste:** **\$0/mes** (uso personal no comercial).
  - **Límites vigentes:** hasta **6 usuarios**, **dispositivos de usuario ilimitados** (nodos propios autenticados) y hasta **50 recursos etiquetados**.
  - **MagicDNS y certificados TLS HTTPS (`*.ts.net`):** incluidos gratuitamente.
  - **Caducidad de claves:** 180 días por defecto, renovable por navegador o desactivable por nodo desde el panel de Tailscale.
  - **Gastos adicionales obligatorios:** **0 €** (sin dominio ni servidor externo).

---

## 3. Compatibilidad real con Android 16 / HyperOS y arquitectura de red

1. **Sin `VpnService` ni app oficial Tailscale:** `tsnet` ejecuta WireGuard + `gVisor` (`netstack`) completamente en *userspace* dentro del proceso de la app Android.
2. **Integración segura con HTTPS/WSS:**
   - **No** se abrirá ningún proxy local accesible a otras apps.
   - Se evaluará la conexión privada directamente en Go (`tsnet.Server.HTTPClient()` / `Dial` en memoria para REST + WebSocket o puente `SocketFactory` in-process hacia OkHttp), manteniendo validación estricta de certificados TLS (`*.ts.net`) sin desactivar verificación de certificados.
3. **Autenticación oficial por navegador:** `tsnet` expone la URL interactiva de login de Tailscale (`AuthURL`) cuando el nodo es nuevo, permitiendo autenticar el nodo en el navegador sin embeber Auth Keys permanentes en el APK.
4. **Restricciones reales de Android 15 / 16 e HyperOS (documentadas honestamente):**
   - **Límite de `ForegroundService` tipo `dataSync`:** en Android 15/16 está limitado a **6 horas acumuladas cada 24 horas** en segundo plano; al dispararse `Service.onTimeout()`, el servicio **debe** llamar a `stopSelf()` inmediatamente para evitar `RemoteServiceException`.
   - **Sandbox `netlinkrib` en Android 11+:** las llamadas directas de Go a `net.Interfaces()` pueden devolver `permission denied`; se comprobará expresamente en el Poco F6 durante la PoC.
   - **Alineación de páginas de memoria de 16 KB:** resuelta compilando con **Android NDK r28 (`28.2.13676358`)**.
