# Informe de Rendimiento y Optimización — Fase 11B (`v0.11.0-beta`)

**Fecha:** 2026-12-21  
**Dispositivo medido:** Poco F6 (`peridot`, ARM64, Android 16 / HyperOS 3.0)  
> Todas las cifras de este informe son **mediciones reales** obtenidas mediante Gradle, `adb shell dumpsys meminfo` y `adb shell ls -lh`. No se incluyen estimaciones como si fueran mediciones.

---

## 1. Comparativa de tamaño (Antes vs Después de integrar `tsnet`)

| Artefacto | Antes (`v0.10.0-beta`, sin `tsnet`) | Después (`v0.11.0-beta`, con `tsnet`) | Diferencia real |
|---|---|---|---|
| Biblioteca nativa `tsbridge.aar` (`arm64-v8a`, `-ldflags="-s -w"`) | — | **`8,01 MB`** (`8.394.665 B`) | `+8,01 MB` (comprimido) |
| APK Debug instalable (`nexus-ia-mobile-v0.11.0-beta.apk`) | `17,82 MB` (`18.681.819 B`) | **`39,20 MB`** (`41.107.124 B`) | `+21,38 MB` (en *debug* `libgojni.so` va sin comprimir y alineado a 16 KB) |
| APK instalado en Poco F6 (`/data/app/.../base.apk`, debug) | `18 MB` | **`39 MB`** | `+21 MB` |
| **APK Release optimizado con R8 + `shrinkResources`** (`app-release-unsigned.apk`) | — | **`23,09 MB`** (`24.208.368 B`) | **`-16,11 MB`** frente al APK debug (reglas R8 + `gomobile` verificadas sin errores) |

---

## 2. Memoria real medida en Poco F6 (`adb shell dumpsys meminfo com.nexusia.mobile`)

Medición capturada con **Nexus IA Mobile v0.11.0-beta** en uso real, modo **Standalone activo** (`100.84.16.82`), túnel WireGuard + `gVisor netstack` + WSS + Jetpack Compose activos:

| Métrica de memoria | Valor real medido |
|---|---|
| **TOTAL PSS** | **`256,0 MB`** (`262.190 KB`) |
| **TOTAL RSS** | `400,8 MB` (`410.424 KB`) |
| **Native Heap** | `21,4 MB` (`21.923 KB`) |
| **Dalvik Heap** | `32,8 MB` (`33.617 KB`) |
| **Graphics (Compose / Vulkan)** | `71,6 MB` (`73.268 KB`) |
| **TOTAL SWAP PSS** | `38 KB` (presión de intercambio prácticamente nula) |

---

## 3. Métricas pendientes de validación prolongada (Fase 11C)

- Consumo acumulado de batería en ciclo prolongado de **24 horas** (incluyendo reposo nocturno con pantalla bloqueada y Doze de HyperOS).
- Consumo acumulado de datos móviles en reposo (`heartbeat` WSS + `tsnet` keepalives) durante 24 h.
- Benchmark repetido de tiempo de arranque en frío, latencia p50/p95 en peticiones posteriores y velocidad sostenida de descargas grandes (APK/PDF) sobre 5G.
