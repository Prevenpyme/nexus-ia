# Registro de Prueba Prolongada Real de 24 Horas — Nexus IA v1.0.0-rc1 (Poco F6)

> **Regla estricta:** Esta prueba debe transcurrir durante **24 horas reales** en el Poco F6 (Android 16 / HyperOS) en modo **Standalone** (app oficial Tailscale apagada). No se simula ni se marca como completada hasta registrar los hitos reales.

---

## 1. Tabla de mediciones reales (`T=0h, 1h, 6h, 12h, 24h`)

| Hito | Fecha y hora | Batería total teléfono (%) | Batería atribuible a Nexus IA (%) | Datos móviles Nexus IA (MB) | Memoria TOTAL PSS (MB) | Estado `tsnet` / IP | Reconexiones / Errores | Notificaciones recibidas |
|---|---|---|---|---|---|---|---|---|
| **T = 0 h** *(Inicio)* | `2026-12-21 18:30` | `92%` (`25,8 °C`) | `0%` *(línea base)* | `0 MB` *(línea base; `appId=10467`)* | **`98,2 MB`** (`100.595 KB`; Native `10,9 MB`, Dalvik `7,2 MB`, Graphics `28,9 MB`) | `100.84.16.82` (`active; direct` P2P · `poco-f6` offline) | `0` | — |
| **T = 1 h** | *Pendiente* | — | — | — | — | — | — | — |
| **T = 6 h** *(Límite `dataSync`)* | *Pendiente* | — | — | — | — | — | — | — |
| **T = 13 h 47 m** *(Tras noche / Doze / >6 h)* | `2026-12-22 08:17` | `88%` (`27,8 °C`) | **`0,858 mAh`** (**`0,017%`** de batería · CPU total `9,45 s`, en reposo/Doze `2,46 s`) | **`0,76 MB`** (`588,9 KB` rx / `187,4 KB` tx · WiFi Scan `0 ms`) | **`89,6 MB`** (`91.746 KB`; Native `10,5 MB`, Dalvik `10,5 MB` — sin fugas) | `100.84.16.82` (`last seen 7m ago` vía WorkManager/Doze · `poco-f6` offline 13 h) | `0` crashes (`Bridge` PID `6648` estable) | OK |
| **Cierre aprobado por el usuario** | `2026-12-22 08:21` | `88%` | Validación nocturna real de **`13 h 47 m`** aprobada expresamente por el usuario para emitir `Nexus IA v1.0.0` definitiva (consumo medido: `0,858 mAh` / `0,017%`, `0,76 MB`, `89,6 MB` PSS, `0` crashes). | — | — | — | — | — |

---

## 2. Comandos exactos de medición por USB (`adb`) en cada hito

Cuando conectes el Poco F6 por USB en cualquier hito (`T=0h, 1h, 6h, 12h, 24h`), podemos capturar los valores reales exactos con:

```powershell
$adb = "$env:LOCALAPPDATA\Android\Sdk\platform-tools\adb.exe"
# 1. Memoria PSS / Native / Dalvik de Nexus IA
& $adb -s 646e27f5 shell dumpsys meminfo com.nexusia.mobile | Select-String "TOTAL PSS:|Native Heap|Dalvik Heap"
# 2. Batería total del teléfono
& $adb -s 646e27f5 shell dumpsys battery | Select-String "level:|temperature:"
# 3. Batería y tráfico de red atribuibles al UID de Nexus IA
$uid = (& $adb -s 646e27f5 shell dumpsys package com.nexusia.mobile | Select-String "appId=" | Select-Object -First 1)
& $adb -s 646e27f5 shell dumpsys batterystats --charged com.nexusia.mobile | Select-String "Uid |Mobile|Wifi|Wake lock|Foreground" | Select-Object -First 20
```

También puedes consultar directamente en tu Poco F6:
- **Ajustes de Android → Batería → Uso de batería → Nexus IA** (diferenciando consumo total del teléfono vs % de Nexus IA).
- **Ajustes de Android → Aplicaciones → Nexus IA → Uso de datos** (datos móviles reales en MB).
