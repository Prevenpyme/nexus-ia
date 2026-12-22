# Verificación Previa de Cloudflare, Límites, Privacidad y Costes Reales — Fase 9

**Proyecto:** Nexus IA  
**Fecha:** 2026-12-21  
**Estado:** Verificado contra documentación oficial de Cloudflare (sin contrataciones ni instalaciones todavía).

---

## 1. Compatibilidad y límites reales del plan gratuito de Cloudflare

| Capacidad | Plan gratuito (Free) | Impacto en Nexus IA |
| --- | --- | --- |
| **Cloudflare Tunnel (`cloudflared`)** | Incluido (\$0/mes), túneles persistentes ilimitados salientes sin abrir puertos en el router | Perfecto: `Nexus IA Bridge` sigue escuchando exclusivamente en `127.0.0.1:8765`. |
| **Cloudflare Zero Trust Access** | Incluido hasta **50 usuarios**, **500 aplicaciones** y **1.000 Service Tokens** | Permite 1 Service Token individual y revocable por cada dispositivo autorizado. |
| **Android nativo (`OkHttp`)** | 100% compatible enviando cabeceras `CF-Access-Client-Id` y `CF-Access-Client-Secret` (almacenadas en Android Keystore) | No requiere navegador ni app VPN externa en el móvil. |
| **WebSockets (`WSS`)** | Soportado en plan Free. **Inactividad máxima ~100 segundos** sin tráfico | Se configurará `pingInterval(25s)` en OkHttp y heartbeat periódico en Bridge para evitar cortes por inactividad. |
| **Streaming prolongado y duración HTTP** | HTTP 524 si el origen tarda >100 s en enviar cabeceras iniciales | Nexus IA devuelve `HTTP 202 Accepted` inmediato y emite el progreso por WebSocket, por lo que no se ve afectado por el timeout de 100 s. |
| **Subidas (Request Body)** | Máximo **100 MB** por petición HTTP (HTTP 413 si se supera) | Sobrado: las instrucciones JSON ocupan pocos KB. |
| **Descargas (APK, PDF, informes)** | Sin límite fijo de tamaño en streaming desde el origen | Compatible con el límite seguro de 50 MB de nuestro explorador. |
| **mTLS (Certificados de cliente Access)** | Requiere normalmente plan **Pay-as-you-go / Enterprise** | No se usa en el plan gratuito; se sustituye por **Service Tokens individuales + validación JWT RS256 (JWKS) + token revocable por dispositivo en Bridge**. |
| **Caducidad, renovación y revocación** | Service Tokens configurables (ej. 1 año o rotables manualmente), revocación inmediata desde Cloudflare Zero Trust **y** desde Nexus IA Bridge | Doble revocación independiente (capa perimetral Cloudflare + capa de origen Bridge). |

---

## 2. Tratamiento de datos por parte de Cloudflare

- **Qué ve Cloudflare:** al actuar como proxy inverso con terminación TLS en el borde (para validar Zero Trust Access y proteger frente a ataques), Cloudflare descifra temporalmente la conexión HTTPS/WSS del móvil en su red perimetral y la vuelve a cifrar a través del túnel `cloudflared` hacia tu Windows 11.
- **Qué NO hace:** Cloudflare no tiene acceso libre a tu disco ni indexa tus proyectos; únicamente transitan las respuestas HTTP/WebSocket que tú solicitas explícitamente desde el móvil.
- **Privacidad adicional en Nexus IA:** el explorador sigue bloqueando `.env`, claves privadas y secretos antes de salir del PC, y la autenticación propia de Bridge nunca depende únicamente de cabeceras sin verificar.

---

## 3. Opciones de dominio y costes reales (sin contratar nada sin tu autorización)

Cloudflare Tunnel con Zero Trust Access permanente requiere un dominio gestionado en Cloudflare DNS (gratuito). **No se utilizarán túneles temporales públicos (`trycloudflare.com`) sin autenticación para tus proyectos reales.**

| Opción | Coste inicial | Renovación anual | Notas |
| --- | --- | --- | --- |
| **A. Usar un dominio que ya tengas** *(Recomendada si ya tienes uno)* | **\$0** | **\$0 adicionales** (mantienes tu registrador) | Solo requiere apuntar los nameservers DNS a Cloudflare Free y crear un subdominio privado (ej. `nexus.tudominio.com`). |
| **B. Registrar `.com` en Cloudflare Registrar** | **~\$11,17 / año** | **~\$11,17 / año** | Precio de coste (sin margen comercial), incluye privacidad WHOIS y DNSSEC gratis. |
| **C. Registrar `.net` en Cloudflare Registrar** | **~\$11,86 / año** | **~\$11,86 / año** | Precio de coste, privacidad WHOIS gratis. |
| **D. Registrar `.dev` en Cloudflare Registrar** | **~\$8,20 primer año** | **~\$12,20 / año** | Obliga HTTPS por diseño (HSTS preload). |
| **E. Dominio `.es` en registrador externo + DNS Cloudflare Free** | **~6–10 € / año** | **~6–10 € / año** | Cloudflare Registrar no vende `.es`, pero Cloudflare DNS sí admite `.es` gratis. |

---

## 4. Persistencia y arranque automático en Windows 11 (Investigación)

- **`cloudflared`:** dispone de servicio oficial de Windows (`cloudflared service install <token>`) que arranca automáticamente al encender el equipo **sin necesidad de iniciar sesión interactiva**.
- **`Nexus IA Bridge` (`NexusIABridge`):** actualmente se ejecuta con `LogonType = Interactive` y privilegios mínimos (`Limited`), lo que garantiza el acceso a las credenciales de usuario de Google Antigravity (`~/.gemini` / DPAPI de Windows).
- **Limitación técnica honesta de Windows 11 + Antigravity:**
  - Ejecutar una tarea con `Run whether user is logged on or not` (`S4U` / sin contraseña almacenada) en Windows 11 **impide acceder a DPAPI / almacén de credenciales de usuario y a sesiones interactivas de Google** si Antigravity depende del perfil cifrado del usuario.
  - Por política de seguridad de la Fase 9, **NO** se habilitará autologon de Windows ni se guardarán contraseñas de Windows en texto plano.
  - Por tanto: `cloudflared` puede arrancar como servicio desde el arranque del PC, mientras que `Nexus IA Bridge` conserva su tarea segura al iniciar sesión del usuario (documentando claramente esta limitación oficial de Windows/DPAPI).
