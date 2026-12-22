# Guía de Comunicación Remota Segura (Fase 3) — Tailscale y Nexus IA Bridge

## 1. Arquitectura de red privada

- **Sin apertura de puertos en el router.**
- **Sin exposición pública a Internet** (no se usa `0.0.0.0`, ni port-forwarding, ni Tailscale Funnel).
- **Cuatro capas de defensa en profundidad:**
  1. **Tailscale (WireGuard E2E):** Red privada cifrada entre tu PC Windows 11 y tu teléfono Android (plan gratuito Personal).
  2. **Firewall de Windows (mínimo privilegio):** Regla entrante en el puerto TCP `8765` limitada exclusivamente a la interfaz `Tailscale`, a la IP Tailscale del PC y a la IP Tailscale concreta de tu Android.
  3. **Lista blanca de IPs en aplicación (`allowed_client_ips`):** Nexus IA Bridge rechaza con HTTP `403` / WebSocket `4403` cualquier dispositivo cuya IP no esté autorizada expresamente y lo registra en `audit_log`.
  4. **Autenticación Bearer por token criptográfico:** Token de 48 bytes guardado fuera del repositorio (`%LOCALAPPDATA%\NexusIA\bridge.token`) con ACL NTFS exclusiva para tu usuario, enviado solo en cabeceras HTTP o primer frame JSON de WebSocket (nunca en HTML, URL ni logs).

---

## 2. Instalación de Tailscale (modalidad gratuita Personal)

### En Windows 11 (fuente oficial)
Se instala mediante `winget` oficial (`Tailscale.Tailscale`, editor `Tailscale Inc.`):
```powershell
winget install --id Tailscale.Tailscale --exact --accept-package-agreements --accept-source-agreements
```
Tras aceptar el aviso de Administrador (UAC), abre Tailscale en la bandeja del sistema e inicia sesión con tu cuenta (Google / Microsoft / GitHub) en el plan gratuito Personal.

### En tu teléfono Android (paso a paso)
1. Abre **Google Play Store** en tu teléfono Android.
2. Busca **Tailscale** (editor oficial: **Tailscale Inc.**) e instálala (gratuita).
3. Abre la app **Tailscale** y pulsa **Sign in** usando **exactamente la misma cuenta** con la que iniciaste sesión en Windows 11.
4. Acepta la solicitud de Android para crear la conexión VPN local de Tailscale.
5. Activa el interruptor principal de Tailscale.
6. Verás aparecer dos dispositivos en la lista:
   - Tu PC Windows 11 (`100.x.y.z`)
   - Tu teléfono Android (`100.a.b.c`)
7. Anota la dirección IP `100.a.b.c` de tu teléfono Android (pulsando sobre tu dispositivo en la app) para restringir el firewall y `allowed_client_ips` exclusivamente a ese teléfono.

---

## 3. Valoración técnica de HTTPS mediante Tailscale Serve

| Aspecto | Acceso directo `http://100.x.y.z:8765` | Con `tailscale serve` (`https://<pc>.<tailnet>.ts.net`) |
| :--- | :--- | :--- |
| **Cifrado en tránsito** | Ya cifrado E2E por el túnel **WireGuard** de Tailscale. | Doble cifrado: WireGuard + TLS válido emitido por Let's Encrypt solo para tu tailnet. |
| **Exposición pública** | Ninguna. | **Ninguna** (siempre que se use `tailscale serve` y **NUNCA** `tailscale funnel`). |
| **Ventaja en Android** | Funciona de inmediato sin habilitar certificados DNS en la consola de Tailscale. | Permite usar `https://` y `wss://` (necesario si en el navegador móvil usas APIs web que exigen contexto seguro como `crypto.randomUUID()` o futura voz web; en Chrome Android funciona sin avisos de "No seguro"). |
| **Coste** | Gratuito. | Gratuito (requiere activar *MagicDNS* y *HTTPS Certificates* en `https://login.tailscale.com/admin/dns`). |
| **Restricción por IP** | El servidor ve directamente la IP Tailscale real del teléfono (`100.a.b.c`). | Como `tailscale serve` hace proxy local desde `127.0.0.1`, la restricción por dispositivo se aplica mediante **Tailscale ACLs** (en la consola de Tailscale) + token Bearer propio. |

**Recomendación práctica:**
1. Enlazar **Nexus IA Bridge** directamente a la IP privada de Tailscale (`100.x.y.z:8765`) con firewall de Windows + `allowed_client_ips` restringido a tu teléfono Android (`100.a.b.c`) para cumplir estrictamente el principio de mínimo privilegio a nivel de red, firewall y aplicación.
2. Si deseas además HTTPS nativo en el navegador móvil (`https://<equipo>.<tailnet>.ts.net`), se puede activar `tailscale serve --bg --https=443 http://100.x.y.z:8765` (nunca `funnel`) tras habilitar *HTTPS Certificates* en el panel de Tailscale.

---

## 4. Arranque automático sin privilegios de administrador y energía

### Arranque automático con tu cuenta de usuario
1. Generar el token seguro fuera del repositorio (`%LOCALAPPDATA%\NexusIA\bridge.token`, ACL NTFS solo para tu usuario):
   ```powershell
   python scripts/setup_secret_token.py
   ```
2. Registrar la Tarea Programada `NexusIABridge` (`AtLogOn`, usuario `DESKTOP-J9DM6JH\emilio`, **`RunLevel Limited`**, sin privilegios de administrador, conservando tu sesión OAuth de Google Antigravity):
   ```powershell
   python scripts/manage_autostart.py install --config server/config.tailscale.json
   python scripts/manage_autostart.py status
   ```
3. Para pruebas locales independientes en `127.0.0.1:8765`, sigue disponible `server/config.local.json` (sin modificar la configuración remota `server/config.tailscale.json`).

### Configuración de suspensión de Windows 11 (solo lectura — no modificada)
Estado actual comprobado con `powercfg` (sin realizar cambios):
- **Plan activo:** `Equilibrado`.
- **Suspender tras (`STANDBYIDLE`):** `0` segundos tanto conectado a corriente (CA) como en batería (CC) → **la suspensión automática ya está desactivada**.
- **Nota operativa:** Si el ordenador se suspende o hiberna manualmente, o si Windows cierra la sesión sin iniciar sesión de usuario tras un reinicio, el acceso remoto no estará disponible hasta que el equipo esté encendido y con sesión iniciada (ya que la autenticación OAuth de Antigravity vive en el perfil de tu usuario). Recomendación: mantener desactivada la suspensión automática mientras uses acceso remoto y configurar el monitor para apagarse normalmente sin suspender el sistema.

---

## 5. Revisión de seguridad de dependencias Python (Fase 3)

Auditoría sobre las versiones exactas presentes en el entorno (`Python 3.12`, sin instalar paquetes nuevos sin autorización):

| Paquete | Versión instalada | Evaluación de seguridad y mitigación actual |
| :--- | :--- | :--- |
| `fastapi` / `starlette` | `0.110.0` / `0.36.3` | `starlette 0.36.3` tiene CVE-2024-47874 (DoS en formularios `multipart/form-data`). **Mitigado actualmente:** Nexus IA Bridge no expone ningún endpoint `multipart` (solo JSON, HTML estático y WebSockets) y está aislado tras Tailscale + allowlist de IP + Bearer token. *Recomendación futura:* actualizar `fastapi`/`starlette` en una ventana de mantenimiento autorizada. |
| `h11` | `0.14.0` | CVE-2025-43859 (request smuggling con cuerpos chunked malformados tras proxies). **Mitigado actualmente:** sin exposición pública y tráfico restringido a dispositivos autorizados. *Recomendación futura:* actualizar a `h11>=0.16.0`. |
| `uvicorn` / `pydantic` / `websockets` / `httpx` | `0.51.0` / `2.13.4` / `16.1` / `0.28.1` | Versiones modernas y actualizadas. |
| `certifi` | `2023.11.17` | Almacén de CAs antiguo (solo afecta a clientes HTTPS salientes). *Recomendación futura:* actualizar cuando se realice mantenimiento de dependencias. |

---

## 6. Lista de las 15 pruebas obligatorias desde Android (WiFi desactivada, solo 4G/5G)

Antes de empezar, desactiva la **WiFi** en tu teléfono Android y verifica que está conectado por **4G/5G** con **Tailscale activado**.

1. **Conexión por datos móviles:** Abrir Tailscale en Android y verificar que el PC Windows 11 aparece conectado.
2. **Acceso a la interfaz web privada:** Abrir en Chrome del móvil `http://<IP_TAILSCALE_WINDOWS>:8765/` e introducir el token seguro (no aparece en la URL).
3. **Verificar estado del servidor:** Comprobar los dos indicadores superiores en verde: `Windows: Conectado (WS)` y `Antigravity: Conectado (1.6.1)`.
4. **Seleccionar proyecto de prueba aislado:** Elegir `Sandbox de Pruebas (Aislado)` y pulsar **Nueva** conversación.
5. **Enviar instrucción a Antigravity:** Escribir *"Resume el archivo README.txt de este proyecto"* y pulsar **Enviar**.
6. **Recibir respuesta en tiempo real:** Confirmar que la respuesta aparece en vivo y queda en el historial.
7. **Operación que requiere autorización:** Enviar *"Usa run_command para ejecutar exactamente: echo NEXUS_REMOTO_OK"*. Confirmar que aparece la tarjeta **Autorización requerida** y el estado cambia a `Esperando autorización`.
8. **Autorizar y rechazar desde el teléfono:**
   - Pulsar **Rechazar** en un primer intento y comprobar que NO se ejecuta.
   - Repetir la instrucción y pulsar **Autorizar** (1 vez), comprobando que devuelve `NEXUS_REMOTO_OK`.
9. **Cancelar un trabajo en ejecución:** Enviar *"Escribe una lista detallada del 1 al 400 con tres frases por número"*, esperar a que empiece a generar texto y pulsar **Cancelar**. Comprobar que pasa a `Cancelado`.
10. **Desactivar datos móviles durante un trabajo:** Enviar una instrucción que tarde unos segundos (p. ej. *"Explícame paso a paso cómo funciona WireGuard en 10 puntos"*) y, nada más empezar, **activar modo avión / desactivar datos móviles** durante 15 segundos.
11. **Recuperar conexión y comprobar continuidad:** Reactivar datos móviles 4G/5G (con Tailscale activo) y comprobar que el indicador reconecta y el trabajo continuó y finalizó en Windows sin cancelarse.
12. **Recuperar mensajes pendientes sin duplicar:** Confirmar que aparecen los mensajes completos en el historial y que si se reintenta una petición con el mismo `client_request_id` no se duplica.
13. **Dispositivo no autorizado bloqueado:** Intentar acceder desde otro dispositivo/IP no incluida en `allowed_client_ips` (o verificar mediante prueba local simulada) y confirmar HTTP `403` + registro `client_ip_denied` en auditoría.
14. **Inaccesible desde red pública:** Confirmar que el servidor solo escucha en la IP privada `100.x.y.z:8765` (`netstat`), no hay puertos abiertos en el router y no existe acceso desde la IP pública de Internet.
15. **Persistencia tras reiniciar Windows:** Reiniciar Windows 11, iniciar sesión con tu usuario (sin abrir terminales manualmente), esperar 15 segundos y comprobar desde Android (4G/5G) que **Nexus IA Bridge** arrancó automáticamente, conserva la autenticación de Antigravity y recupera el historial guardado en SQLite.
