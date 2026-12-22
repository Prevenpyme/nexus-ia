# Guía de Nexus IA Mobile y HTTPS Privado (Fase 5)

## 1. Activación de HTTPS privado con Tailscale Serve (sin Tailscale Funnel)

Tailscale proporciona certificados TLS válidos de Let's Encrypt **exclusivamente dentro de tu red privada Tailscale** (plan gratuito Personal):

1. Abre la consola de administración de Tailscale en tu navegador:
   `https://login.tailscale.com/admin/dns`
2. Verifica que **MagicDNS** está activado (ya activo: `desktop-j9dm6jh.tailfe2bd9.ts.net`).
3. En la sección **HTTPS Certificates**, pulsa **Enable HTTPS** (gratuito).
4. En **Access Controls (ACLs)** (`https://login.tailscale.com/admin/acls`), aplica una política de mínimo privilegio que permita solo a tu cuenta / dispositivos autorizados acceder al puerto `443` del PC Windows 11.
5. En Windows 11, activar Tailscale Serve privado (nunca `funnel`):
   ```powershell
   & "C:\Program Files\Tailscale\tailscale.exe" serve --bg --https=443 http://100.120.112.46:8765
   ```
   *(O contra `http://127.0.0.1:8765` cuando se configure `trust_local_tailscale_proxy: true` y `allowed_tailscale_users` + `allowed_client_ips` en `config.tailscale.json`).*
6. Comprobar que **NO** existe ningún Funnel público:
   ```powershell
   & "C:\Program Files\Tailscale\tailscale.exe" funnel status
   ```

## 2. Arquitectura de Nexus IA Mobile

- **Identificador:** `com.nexusia.mobile`
- **Patrón:** MVVM (`NexusViewModel` + `StateFlow<NexusUiState>`) con capas separadas:
  - `data/security/SecureCredentialStore.kt`: Cifrado AES-256-GCM en Android Keystore + validación estricta HTTPS.
  - `data/network/BridgeRestClient.kt`: Cliente REST OkHttp con clasificación de errores (`NetworkError`, `AuthError`, `AuthorizationError`, `ConflictError`, `ExecutionError`, `ConfigurationError`).
  - `data/network/BridgeWebSocketManager.kt`: Cliente WSS con reconexión progresiva (`1s → 2s → 4s → 8s → 15s`) y replay por `since_seq`.
  - `data/network/NetworkMonitor.kt`: Detección en tiempo real de pérdida y recuperación de 4G/5G (`ConnectivityManager`).
  - `data/parser/CodeBlockParser.kt`: Renderizado de bloques de código con botón de copia.
- **Pantallas:**
  1. **Inicio:** Identidad **Nexus IA**, indicadores reales de Bridge y Antigravity, proyecto y conversación activos, compositor rápido y botón central de micrófono preparado para la Fase 6.
  2. **Proyectos:** Listado de proyectos autorizados, conversaciones asociadas y botón **Nueva**.
  3. **Chat (Conversación):** Historial completo, respuestas en streaming, bloques de código, indicador indeterminado de actividad real, botón **Cancelar** y continuación de sesiones ACP existentes.
  4. **Actividad:** Autorizaciones pendientes (**Autorizar una vez** / **Rechazar**, sin autoaprobación global) y trabajos agrupados en ejecución, errores, cancelados y completados.
  5. **Ajustes (Configuración):** Dirección HTTPS, token en Keystore, prueba de conexión, estado del servicio, versión y borrado seguro de credenciales.

## 3. Lista de pruebas reales obligatorias en Poco F6 (WiFi desactivada, solo 4G/5G)

1. **Conexión segura HTTPS/WSS:** Abrir **Nexus IA** → pestaña **Ajustes** → introducir `https://desktop-j9dm6jh.tailfe2bd9.ts.net` y el token seguro → pulsar **Guardar y probar conexión** → confirmar TLS válido e indicadores en verde.
2. **Selección de proyectos:** Ir a **Proyectos** y seleccionar `Sandbox de Pruebas (Aislado)`.
3. **Creación de conversaciones:** Pulsar **Nueva** y comprobar que se abre la pantalla **Chat** lista para interactuar (y también comprobar que puedes abrir y continuar una conversación ACP anterior).
4. **Envío de instrucciones y streaming en tiempo real:** Enviar *"Resume README.txt y muéstrame un bloque de código Kotlin de ejemplo"* → verificar respuesta en vivo y renderizado del bloque de código.
5. **Autorización y rechazo de operaciones:** Enviar *"Usa run_command para ejecutar exactamente: echo NEXUS_MOBILE_OK"* → comprobar badge en **Actividad** → probar primero **Rechazar** y en un segundo envío **Autorizar una vez**.
6. **Cancelación de trabajos:** Enviar *"Escribe una lista detallada del 1 al 400 con tres frases por número"* → pulsar **Cancelar** y verificar estado `Cancelado` en **Actividad**.
7. **Recuperación tras perder cobertura:** Enviar una instrucción larga, desactivar datos móviles (o modo avión) 15–20 s durante la ejecución, volver a activar 4G/5G y comprobar que la app reconecta sola, el trabajo continuó en Windows y se recuperan los mensajes sin duplicados.
8. **Recuperación del historial:** Comprobar que todos los mensajes y estados de trabajos aparecen completos tras reconectar.
9. **Persistencia al reiniciar la aplicación:** Cerrar completamente **Nexus IA** desde apps recientes, volver a abrirla y comprobar que conserva servidor HTTPS, token en Keystore, proyecto, conversación e historial sin volver a pedir credenciales.
10. **Borrado seguro (opcional al final o en prueba dedicada):** Comprobar que el botón **Eliminar credenciales almacenadas** solicita confirmación y borra la sesión.
