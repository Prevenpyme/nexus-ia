# Informe de Seguridad — Fase 5 (Nexus IA Bridge + HTTPS Privado + Nexus IA Mobile)

## 1. Remediación de dependencias Python (`server/.venv`)

Se aisló el servidor en un entorno virtual exclusivo (`server/.venv`) sin alterar el Python global, actualizando todas las dependencias directas y transitivas con versiones fijadas en `server/requirements.lock.txt` (`pip check`: sin conflictos):

| Paquete | Antes (Fase 3) | Después (`server/.venv`) | Resultado |
| :--- | :--- | :--- | :--- |
| `fastapi` | `0.110.0` | `0.168.3` | Actualizado |
| `starlette` | `0.36.3` | `1.11.2` | CVE-2024-47874 resuelto |
| `h11` | `0.14.0` | `0.16.0` | CVE-2025-43859 resuelto |
| `certifi` | `2023.11.17` | `2026.11.20` | Almacén CA actualizado |
| `uvicorn` | `0.51.0` | `0.58.0` | Actualizado + `proxy_headers=False` |
| `pydantic` / `pydantic_core` | `2.13.4` / `2.46.4` | `2.14.4` / `2.50.5` | Actualizado |
| `httpx` / `httpcore` | `0.28.1` / `1.0.2` | `0.29.0` / `1.0.9` | Actualizado |
| `websockets` | `16.1` | `17.4` | Actualizado |

## 2. Protección anti-spoofing detrás de Tailscale Serve

- **Hallazgo crítico corregido durante las pruebas:** Uvicorn habilita `proxy_headers=True` por defecto para `127.0.0.1`, lo que permitía que una cabecera `X-Forwarded-For` reescribiera `request.client.host` antes del middleware.
- **Solución implementada y verificada por prueba automática (`test_tailscale_proxy_headers_anti_spoofing`):**
  - `proxy_headers=False` explícito en `uvicorn.run` y en el entorno de pruebas.
  - Cuando `trust_local_tailscale_proxy=False`, las cabeceras `X-Forwarded-For` y `Tailscale-User-Login` se ignoran al 100%.
  - Cuando `trust_local_tailscale_proxy=True`, solo se aceptan si el socket TCP real proviene de loopback local (`127.0.0.1` / `::1`), validando **simultáneamente**:
    1. `Tailscale-User-Login` ∈ `allowed_tailscale_users`
    2. La **última** (más a la derecha) IP de `X-Forwarded-For` añadida por `tailscaled` ∈ `allowed_client_ips` (`100.82.31.119`).
  - Sin Tailscale Funnel y sin puertos abiertos en el router.

## 3. Seguridad de Nexus IA Mobile (`com.nexusia.mobile`)

- **Transporte:** `android:usesCleartextTraffic="false"` y `network_security_config.xml` con `cleartextTrafficPermitted="false"` y validación estricta de CAs del sistema. `ServerUrlValidator` rechaza cualquier URL que no sea `https://` y `BridgeWebSocketManager` exige `wss://`.
- **Credenciales:** Cero tokens en código fuente, cero credenciales en el APK, `android:allowBackup="false"`, token cifrado en reposo mediante **Android Keystore AES-256-GCM** con borrado completo de clave y preferencias desde **Ajustes**.
- **Permisos mínimos:** Solo `INTERNET` y `ACCESS_NETWORK_STATE` (sin micrófono ni Bluetooth en Fase 5).
- **Aprobaciones interactivas:** Solo se envían decisiones `allow_once` o `reject` (prohibida cualquier autoaprobación global).
- **Registros:** Ni `BridgeRestClient` ni `BridgeWebSocketManager` registran cabeceras `Authorization`, tokens ni secretos.
