# Manual de Instalación (Windows 11, Android y Activación Standalone)

---

## 1. Instalación y mantenimiento en Windows 11 (`Nexus IA Bridge`)

1. **Requisitos:** Windows 11, Python 3.12 (entorno virtual aislado `server\.venv`), Google Antigravity CLI (`agy`) autenticado con tu cuenta Google y **Tailscale** instalado en Windows (servicio del sistema en inicio automático).
2. **Entorno Python:**
   ```powershell
   python -m venv server\.venv
   server\.venv\Scripts\python.exe -m pip install -r server\requirements.txt
   ```
3. **Configuración segura (`server\config.tailscale.json`):**
   - `host`: `127.0.0.1`, `port`: `8765` (jamás `0.0.0.0`).
   - `allowed_client_ips`: únicamente las IPs Tailscale explícitamente autorizadas (`100.82.31.119` respaldo clásico y `100.84.16.82` Standalone).
   - `allowed_tailscale_users`: `["ecifuenteslloret@gmail.com"]`.
   - `authorized_roots`: `["C:/Users/emilio/Desktop/PROYECTOS"]`.
4. **Tailscale Serve privado (sin Funnel ni puertos en el router):**
   ```powershell
   tailscale serve --bg --https=443 http://127.0.0.1:8765
   tailscale serve status   # Debe indicar "tailnet only"
   ```
5. **Arranque automático (`NexusIABridge`):** tarea programada de usuario (`LogonType: Interactive`, `RunLevel: Limited`) al iniciar sesión en Windows 11.
   - **Nota sobre reinicios de Windows 11:** Tailscale arranca automáticamente antes del inicio de sesión, pero `NexusIABridge` requiere iniciar sesión en Windows 11 porque la autenticación oficial de `agy`/Google depende de **Windows DPAPI** (no se habilita autologin ni se guardan contraseñas en texto plano). Si reinicias el PC y todavía no has iniciado sesión, el móvil mostrará claramente que el ordenador responde por Tailscale y espera inicio de sesión en Windows 11 (`HTTP 502`).

---

## 2. Instalación / Actualización en Android (`Nexus IA Mobile v1.0.0-rc1`)

- **Archivo instalable Release R8 firmado:** `releases\nexus-ia-mobile-v1.0.0-rc1-release.apk`
- **Compatibilidad:** `applicationId = com.nexusia.mobile`, `versionCode = 10`, firmado con el mismo certificado SHA-256 (`3fec1886bf57f78596132990ee146fb6dba7ca9f96e862815bd096a505e4e03d`) que `v0.11.0-beta`, por lo que actualiza directamente encima conservando credenciales, identidad Standalone (`100.84.16.82`), historial y preferencias.
- **Instalación en Poco F6:** copia el APK a `Descargas` (o instálalo desde Descargas) y confirma «Actualizar».

---

## 3. Activación del Modo Standalone (en un teléfono nuevo)

1. Abre **Nexus IA → Ajustes → Modo Standalone (sin app Tailscale)**.
2. Pulsa **«1. Iniciar motor»** y después **«2. Autenticar nodo en navegador (Tailscale)»** con tu cuenta Google.
3. Anota la **IP privada `100.x.y.z`** mostrada en la tarjeta.
4. En Windows 11 añade únicamente esa IP a `allowed_client_ips` en `server\config.tailscale.json`, reinicia la tarea `NexusIABridge` y aprovisiona un **token individual de dispositivo** (`nxdev_...`).
5. Pega el token en el paso 3 de la tarjeta y pulsa **«4. Guardar y activar modo Standalone»**.
6. Apaga la app externa Tailscale y el WiFi; comprueba en **Inicio** el estado **`Conexión privada activa — Standalone`**.
