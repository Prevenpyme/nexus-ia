# Manual de Configuración Cloudflare Tunnel, Aprovisionamiento y Revocación — Fase 9

**Proyecto:** Nexus IA (`v0.9.0` Bridge / `v0.9.0-beta` Mobile)

---

## 1. Arquitectura de doble capa

```text
Poco F6 (4G/5G o WiFi, SIN Tailscale)
   │  HTTPS / WSS
   │  Cabeceras: CF-Access-Client-Id + CF-Access-Client-Secret + Authorization: Bearer <token_dispositivo>
   ▼
Cloudflare Zero Trust Access (Edge)
   │  Valida Service Token individual -> firma y añade Cf-Access-Jwt-Assertion (RS256)
   ▼
cloudflared en Windows 11 (túnel saliente, 0 puertos abiertos en router)
   │  http://127.0.0.1:8765 (solo loopback)
   ▼
Nexus IA Bridge v0.9.0
   ├─ Capa 1: Verifica firma RS256 (JWKS), iss, aud, exp, nbf y common_name del JWT de Cloudflare
   ├─ Capa 2: Verifica token individual revocable del dispositivo (hash SHA-256 en SQLite) + Rate Limit (HTTP 429)
   └─ Capa 3: Políticas de aprobación endurecidas (`manual` por defecto, `auto_all` deshabilitado)
```

*(Tailscale Serve sigue activo en paralelo como transporte de respaldo mediante su propia ruta de validación separada.)*

---

## 2. Pasos de configuración en Cloudflare (tras elegir dominio)

1. Añadir el dominio elegido al panel de **Cloudflare** (plan Free).
2. En **Zero Trust → Networks → Tunnels**, crear un túnel nombrado (ej. `nexus-ia-windows`) y añadir una ruta de hostname público:
   - Subdominio privado: `nexus.<tu-dominio>`
   - Servicio destino: `http://127.0.0.1:8765`
3. En **Zero Trust → Access → Service Auth → Service Tokens**, crear un Service Token individual para el Poco F6 (`nexus-poco-f6`). Guardar `CF-Access-Client-Id` y `CF-Access-Client-Secret`.
4. En **Zero Trust → Access → Applications**, crear una aplicación *Self-hosted* para `nexus.<tu-dominio>`:
   - Política *Service Auth* que permita únicamente el Service Token `nexus-poco-f6`.
   - Copiar el **Application Audience (AUD) Tag** y tu **Team Domain** (`<equipo>.cloudflareaccess.com`).
5. Instalar `cloudflared` oficial en Windows 11 y registrar el servicio oficial con el token del túnel (`cloudflared service install <TUNNEL_TOKEN>`).
6. Añadir en `server/config.tailscale.json` (sin guardar secretos en el JSON):
   ```json
   "cloudflare_enabled": true,
   "cloudflare_team_domain": "<tu-equipo>.cloudflareaccess.com",
   "cloudflare_allowed_audiences": ["<AUD_TAG>"],
   "cloudflare_allowed_service_token_ids": ["<CF_ACCESS_CLIENT_ID>"]
   ```
7. Reiniciar `NexusIABridge`.

---

## 3. Aprovisionamiento de un dispositivo nuevo (código de un solo uso)

1. Desde un cliente ya autorizado (o consola local), llamar a `POST /api/v1/devices/provisioning-code` indicando `device_name` y `ttl_seconds` (por defecto 300 s, un solo uso).
2. En **Nexus IA Mobile → Ajustes → Conexión remota → Aprovisionar dispositivo**, pegar el código y pulsar **Canjear código**.
3. El móvil recibe un **token individual revocable** (`nxdev_...`) y lo cifra automáticamente con **Android Keystore (AES-256-GCM)**.

---

## 4. Revocación inmediata ante pérdida o robo del móvil

1. **Capa Bridge (inmediata):** ejecutar `POST /api/v1/devices/{device_id}/revoke` → cualquier petición REST o WebSocket con ese token recibe `HTTP 401` al instante.
2. **Capa Cloudflare Zero Trust (perimetral):** en **Access → Service Auth → Service Tokens**, pulsar **Revoke** en el Service Token de ese dispositivo.

---

## 5. Restauración de copia de seguridad Pre-Fase 9

Copia de seguridad guardada en: `%LOCALAPPDATA%\NexusIA\backups\pre_phase9_20261221_094335\`.
Para restaurar: detener `NexusIABridge`, copiar `nexus_bridge_remote.db` y `config.tailscale.json` de vuelta a `server\data\` y `server\`, y reiniciar `NexusIABridge`.
