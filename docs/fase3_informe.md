# Informe Final — Fase 3: Comunicación Remota Segura mediante Tailscale

**Proyecto:** Nexus IA (`Nexus IA Bridge` v0.3.0 · Consola web provisional)  
**Repositorio:** `C:/Users/emilio/Desktop/PROYECTOS/NEXUS IA`  
**Fecha:** 20 de diciembre de 2026  
**Estado:** **Fase 3 completada y verificada** — 15/15 pruebas remotas reales desde Poco F6 en datos móviles 4G/5G confirmadas por el usuario y **23/23 pruebas automáticas aprobadas** (`OK`).

---

## 1. Resumen ejecutivo

Se ha demostrado de extremo a extremo que **Nexus IA** controla Google Antigravity (`agy acp v1.6.1`) instalado en Windows 11 desde un teléfono Android (**Poco F6**) conectado **exclusivamente mediante datos móviles 4G/5G** (WiFi desactivada), sin abrir puertos en el router, sin exponer el servidor a Internet pública, sin Tailscale Funnel y sin privilegios de administrador para ejecutar el servidor.

---

## 2. Configuración de red, seguridad y disponibilidad aplicada

| Componente | Configuración verificada |
| :--- | :--- |
| **Tailscale (Windows 11)** | Instalado desde fuente oficial (`winget` → `Tailscale.Tailscale v1.106.6`, plan gratuito Personal). Host `desktop-j9dm6jh` · IP privada **`100.120.112.46`** · Interfaz `Tailscale` (`Connected`). |
| **Tailscale (Android)** | App oficial en `poco-f6` (misma cuenta). IP privada **`100.82.31.119`**. Conectividad verificada por DERP Madrid (`~94 ms`). |
| **Enlace exclusivo de Nexus IA Bridge** | Configurado en `server/config.tailscale.json` (ignorado por Git) escuchando únicamente en **`100.120.112.46:8765`** (`netstat`: sin `0.0.0.0`, sin LAN, sin puertos en router). Configuración local independiente preservada en `server/config.local.json` (`127.0.0.1:8765`). |
| **Firewall de Windows (mínimo privilegio)** | Regla `Nexus IA Bridge (Tailscale Only)`: `Inbound Allow`, `TCP 8765`, `InterfaceAlias: Tailscale`, `LocalAddress: 100.120.112.46`, `RemoteAddress: 100.82.31.119`. |
| **Restricción de dispositivo en aplicación** | `allowed_client_ips: ["100.82.31.119"]` aplicado en middleware HTTP y WebSocket. Cualquier otra IP recibe `403 Forbidden` / cierre `4403` y queda registrada en `audit_log` (`client_ip_denied`). |
| **Autenticación y secreto fuera del repo** | Token criptográfico de 64 caracteres almacenado en `%LOCALAPPDATA%\NexusIA\bridge.token` con ACL NTFS exclusiva para `DESKTOP-J9DM6JH\emilio:(R,W)`. Cero credenciales en código, HTML, URLs o logs (`TOKEN_IN_LOG: False`, `TOKEN_IN_AUDIT: False`). |
| **Arranque automático sin administrador** | Tarea programada `NexusIABridge` (`AtLogOn`, usuario `emilio`, **`RunLevel=Limited`**, sin privilegios de administrador) ejecutando `pythonw.exe` + `%LOCALAPPDATA%\NexusIA\start_nexus_bridge.pyw`, conservando la autenticación Google OAuth de Antigravity, con espera automática de hasta 60 s a la interfaz Tailscale y sin ventanas de consola (`CREATE_NO_WINDOW`). |
| **Suspensión de Windows 11 (solo lectura)** | Comprobado mediante `powercfg` sin modificar nada: plan `Equilibrado`, `STANDBYIDLE = 0` y `HIBERNATEIDLE = 0` (suspensión e hibernación automáticas ya desactivadas en CA y CC). |
| **Valoración HTTPS (`tailscale serve`)** | Documentada en [docs/fase3_tailscale_y_remoto.md](file:///C:/Users/emilio/Desktop/PROYECTOS/NEXUS%20IA/docs/fase3_tailscale_y_remoto.md): actualmente el tráfico ya viaja cifrado E2E con WireGuard y el enlace directo a `100.120.112.46:8765` permite validar la IP real del Poco F6 tanto en Firewall como en `allowed_client_ips`. Si se desea TLS adicional para el navegador móvil en el futuro, `tailscale serve --bg --https=443` (nunca `funnel`) puede activarse de forma gratuita habilitando *MagicDNS* y *HTTPS Certificates* en el panel de Tailscale junto con Tailscale ACLs. |

---

## 3. Cambios realizados en el repositorio

- [server/nexus_bridge/config.py](file:///C:/Users/emilio/Desktop/PROYECTOS/NEXUS%20IA/server/nexus_bridge/config.py): Soporte y validación estricta de `allowed_client_ips` (rechaza comodines e IPs públicas) y `enable_web_ui`.
- [server/nexus_bridge/app.py](file:///C:/Users/emilio/Desktop/PROYECTOS/NEXUS%20IA/server/nexus_bridge/app.py): Middleware de restricción por IP cliente + cabeceras de seguridad (`X-Frame-Options: DENY`, `X-Content-Type-Options: nosniff`, `Referrer-Policy: no-referrer`, `Cache-Control: no-store`, `Content-Security-Policy`) y rutas `/` y `/ui` para la interfaz web provisional.
- [server/nexus_bridge/web_ui.py](file:///C:/Users/emilio/Desktop/PROYECTOS/NEXUS%20IA/server/nexus_bridge/web_ui.py): Interfaz web provisional autocontenida adaptable a móvil (indicadores Windows y Antigravity, selector de proyecto y conversaciones, streaming en tiempo real, tarjetas de autorización con **Autorizar**/**Rechazar**, **Cancelar**, historial, idempotencia y reconexión automática con `since_seq`).
- [server/nexus_bridge/backends/acp_backend.py](file:///C:/Users/emilio/Desktop/PROYECTOS/NEXUS%20IA/server/nexus_bridge/backends/acp_backend.py) y [headless_backend.py](file:///C:/Users/emilio/Desktop/PROYECTOS/NEXUS%20IA/server/nexus_bridge/backends/headless_backend.py): Comprobación de salud de Antigravity (`check_health()` con caché de 20 s) y flag `subprocess.CREATE_NO_WINDOW` en Windows para evitar ventanas de consola en segundo plano.
- [server/nexus_bridge/main.py](file:///C:/Users/emilio/Desktop/PROYECTOS/NEXUS%20IA/server/nexus_bridge/main.py): Logging redactado a fichero (`NEXUS_IA_LOG_FILE`) compatible con `pythonw.exe` y espera limpia de disponibilidad de interfaz de red al iniciar Windows (`_wait_for_bind_address`).
- [server/nexus_bridge/security.py](file:///C:/Users/emilio/Desktop/PROYECTOS/NEXUS%20IA/server/nexus_bridge/security.py): Mantiene redacción estricta de secretos excluyendo métricas numéricas de conteo de tokens (`inputTokens`, `outputTokens`, etc.).
- [scripts/setup_secret_token.py](file:///C:/Users/emilio/Desktop/PROYECTOS/NEXUS%20IA/scripts/setup_secret_token.py), [scripts/manage_autostart.py](file:///C:/Users/emilio/Desktop/PROYECTOS/NEXUS%20IA/scripts/manage_autostart.py) y [scripts/configure_firewall_tailscale.ps1](file:///C:/Users/emilio/Desktop/PROYECTOS/NEXUS%20IA/scripts/configure_firewall_tailscale.ps1).
- [tests/test_remote_and_web_ui.py](file:///C:/Users/emilio/Desktop/PROYECTOS/NEXUS%20IA/tests/test_remote_and_web_ui.py) y [docs/fase3_tailscale_y_remoto.md](file:///C:/Users/emilio/Desktop/PROYECTOS/NEXUS%20IA/docs/fase3_tailscale_y_remoto.md).
- Directorio aislado de pruebas `sandbox_pruebas/` (ignorado por Git; cero proyectos existentes modificados).

---

## 4. Resultados de las pruebas obligatorias desde Android (4G/5G, WiFi desactivada)

| # | Prueba obligatoria | Estado | Evidencia real verificada |
| :---: | :--- | :---: | :--- |
| 1 | Conexión por datos móviles 4G/5G | ✅ Superada | Confirmado por el usuario en Poco F6 (`100.82.31.119`, WiFi apagada) y `tailscale ping` vía DERP Madrid. |
| 2 | Acceso a la interfaz web privada | ✅ Superada | Carga correcta de `http://100.120.112.46:8765/` en Chrome móvil; token fuera de HTML/URL/logs. |
| 3 | Verificar estado del servidor | ✅ Superada | Indicadores en verde: Windows conectado (WS) + Antigravity conectado (`1.6.1`). |
| 4 | Seleccionar proyecto de prueba aislado | ✅ Superada | Conversación creada en `sandbox-pruebas` (`Sandbox de Pruebas (Aislado)`). |
| 5 | Enviar instrucción a Antigravity | ✅ Superada | Job `2bdad180`: resumen de `README.txt` completado (`335` caracteres). |
| 6 | Recibir respuesta en tiempo real | ✅ Superada | Streaming WebSocket confirmado en el móvil y persistido en SQLite. |
| 7 | Operación que requiere autorización | ✅ Superada | `run_command` (`echo NEXUS_REMOTO_OK`) pausó en `waiting_approval`. |
| 8 | Autorizar y rechazar desde el teléfono | ✅ Superada | Rechazo (`b6ef1a1c`, `rejected`), timeout seguro (`ef9290a5`, `expired_denied`) y aprobación puntual (`995be10e`, `approved` → devolvió `NEXUS_REMOTO_OK`). |
| 9 | Cancelar un trabajo en ejecución | ✅ Superada | Job `7e371a82` (lista 1..400) cancelado en vuelo (`status: cancelled`, `stop_reason: cancelled`). |
| 10 | Desactivar datos móviles durante trabajo | ✅ Superada | Corte 4G/5G de ~15–20 s durante Job `dd773ed2` (explicación WireGuard). |
| 11 | Recuperar conexión y verificar continuidad | ✅ Superada | El trabajo continuó sin interrupción en Windows y finalizó (`completed`, `4.522` caracteres). |
| 12 | Recuperar mensajes sin duplicar | ✅ Superada | Reconexión automática con historial completo y deduplicación por `client_request_id`. |
| 13 | Dispositivo no autorizado bloqueado | ✅ Superada | Probado en vivo (IP `100.120.112.46` → `403 Forbidden`, auditado como `client_ip_denied`) y en test automático HTTP `403` + WS `4403`. |
| 14 | Inaccesible desde la red pública | ✅ Superada | `netstat` confirma escucha exclusiva en `100.120.112.46:8765`; 0 puertos en router; sin Tailscale Funnel. |
| 15 | Funcionamiento tras reiniciar Windows | ✅ Superada | Tras reinicio completo de Windows 11, `NexusIABridge` arrancó automáticamente (`RUN_LEVEL=Limited`), el Poco F6 reconectó por 4G/5G (`GET /status 200`, `GET /history 200`, `WS accepted`) y se corrigieron las ventanas emergentes de consola con `CREATE_NO_WINDOW`. |

---

## 5. Pruebas automáticas de regresión y Fase 3 (23/23 OK)

Ejecutado tras el último ajuste (`CREATE_NO_WINDOW` + espera de arranque):
```powershell
$env:PYTHONPATH = "C:\Users\emilio\Desktop\PROYECTOS\NEXUS IA\server"
$env:NEXUS_IA_RUN_LIVE_ACP_TESTS = "1"
python -m unittest discover -s tests -p "test_*.py" -v
```
- **Resultado:** **`Ran 23 tests in 49.429s — OK`** (18/18 de regresión Fase 2 incluida prueba real con `agy acp v1.6.1` + 5/5 nuevas pruebas de Fase 3).

---

## 6. Incidencias encontradas en pruebas reales y resueltas

1. **Cierre accidental del servidor al usar consola `cmd.exe`:** El primer lanzador abría una ventana negra que al cerrarse enviaba `^C`. **Resuelto:** migrado a lanzador silencioso `.pyw` con `pythonw.exe` y logs a fichero redactados.
2. **Tarjeta de autorización no visible tras un reintento rápido en 4G/5G:** `refreshStatus()` avanzaba `lastSeq` sin descargar aprobaciones pendientes y `loadHistory()` podía limpiar `state.approvals`. **Resuelto:** `lastSeq` solo avanza con eventos procesados, sincronización periódica REST de aprobaciones pendientes mientras hay actividad y desplazamiento automático a la tarjeta.
3. **Contadores numéricos de tokens redactados (`inputTokens`):** La regla genérica sobre la subcadena `token` redactaba métricas numéricas de uso. **Resuelto:** lista explícita de claves métricas no sensibles manteniendo redacción estricta para cualquier token/secreto real.
4. **Ventanas de consola parpadeando tras reiniciar Windows bajo `pythonw.exe`:** `agy.EXE` abría consolas al ejecutarse desde un padre sin consola. **Resuelto:** añadido `creationflags=subprocess.CREATE_NO_WINDOW` en `acp_backend.py` y `headless_backend.py`.
5. **Carrera potencial al arrancar Windows antes de que Tailscale levante la IP:** **Resuelto:** `_wait_for_bind_address()` espera limpiamente hasta 60 s a que `100.120.112.46` esté disponible.

---

## 7. Limitaciones pendientes y revisión de dependencias

1. **Dependencias Python preinstaladas (sin modificar sin tu autorización):**
   - `starlette 0.36.3` (CVE-2024-47874 en `multipart/form-data`, mitigado porque no usamos endpoints `multipart`), `h11 0.14.0` (CVE-2025-43859, mitigado al no existir exposición pública/proxies) y `certifi 2023.11.17`. Se recomienda actualizarlas en una futura ventana de mantenimiento autorizada.
2. **Sesión de usuario Windows requerida tras reinicio:** Como el servidor corre sin privilegios de administrador para preservar la autenticación Google OAuth de Antigravity en tu perfil `emilio`, tras un reinicio de Windows es necesario iniciar sesión en el equipo para que la tarea `AtLogOn` arranque.
3. **Interfaz web provisional:** Es únicamente un banco de pruebas; carece de reconocimiento de voz nativo (`Android SpeechRecognizer`), notificaciones push nativas en segundo plano y diseño nativo Android (que corresponden a **Nexus IA Mobile** en las fases siguientes).
4. **HTTPS opcional:** Actualmente el acceso usa `http://100.120.112.46:8765/` (cifrado por WireGuard). Para HTTPS nativo sin avisos de navegador o uso en Android moderno sin `cleartextTrafficPermitted`, se puede activar `tailscale serve` (privado) cuando decidas hacerlo.

---

## 8. Siguiente paso (pendiente de tu autorización)

La **Fase 3** (y la prueba remota de extremo a extremo de la **Fase 4** mediante la consola provisional) ha quedado validada. Quedo a la espera de tu autorización para iniciar la siguiente fase:

- **Opción recomendada:** Pasar a la **Fase 5 — Desarrollar Nexus IA Mobile (aplicación Android básica en Kotlin y Jetpack Compose)** conectada a tu **Nexus IA Bridge** por Tailscale *(indicando si deseas mantener el enlace directo Tailscale o activar además HTTPS privado con `tailscale serve`, y si autorizas actualizar `fastapi`/`starlette`/`h11`/`certifi` antes de empezar)*.
