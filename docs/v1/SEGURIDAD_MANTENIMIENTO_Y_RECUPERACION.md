# Seguridad, Mantenimiento, Recuperación y Solución de Problemas — Nexus IA v1.0

---

## 1. Auditoría Final de Seguridad (Fase 11C)

| Control de seguridad | Estado verificado | Detalle técnico |
|---|---|---|
| **Cifrado de transporte** | **Verificado** | WireGuard extremo a extremo (`tsnet`) + HTTPS/WSS con TLS 1.2+ estricto (`usesCleartextTraffic=false`, sin `InsecureSkipVerify`, sin proxies locales abiertos). |
| **Identidad `tsnet` en reposo** | **Verificado** | `AndroidKeystoreTsnetStateStore` cifra las claves WireGuard y machine key con AES-256-GCM (alias `nexus_ia_tsnet_state_v1`). |
| **Tokens de dispositivo** | **Verificado** | Cifrados en Android Keystore (alias `nexus_ia_mobile_bridge_token_v1`), almacenados solo como hash SHA-256 en SQLite del servidor, revocables individualmente (`HTTP 401` + corte WSS). |
| **Exclusión de copias Android** | **Verificado** | `android:allowBackup="false"`, `fullBackupContent="false"` y `data_extraction_rules.xml` excluyendo `sharedpref` y `tsnet_state`. |
| **Restricciones de red** | **Verificado** | Bridge ligado a `127.0.0.1:8765`, Tailscale Serve `tailnet only` (sin Funnel ni puertos en router), `allowed_client_ips` y `allowed_tailscale_users` verificados en servidor, anti-fuerza bruta activo. |
| **Confinamiento y secretos** | **Verificado** | Resolución canónica contra `authorized_roots` bloqueando escapes, symlinks y junctions NTFS; bloqueo de `.env`, claves privadas y patrones de secretos en explorador, descargas y diffs Git; 0 secretos reales en código fuente ni en informes de diagnóstico exportados. |
| **Políticas de aprobación** | **Verificado** | `manual` por defecto; `read_and_edit` endurecida; `auto_all` solo bajo confirmación explícita y auditoría; el agente no tiene ninguna interfaz ni herramienta para modificar su propia política; las autorizaciones sensibles no se aprueban solo por voz. |
| **Compilación Release R8** | **Verificado** | `isDebuggable = false`, `isMinifyEnabled = true`, `isShrinkResources = true`, `lintVitalRelease` sin errores, reglas ProGuard para `tsbridge`/`gomobile`. |

---

## 2. Copias de seguridad y procedimientos de recuperación

### Ubicación de copias de seguridad locales (fuera del repositorio)
- **Copia previa a Fase 11C:** `%LOCALAPPDATA%\NexusIA\backups\pre_phase11c_20261221_180621\`
- **Copia de la clave de firma Android:** `%LOCALAPPDATA%\NexusIA\keystore_backup\nexus_ia_signing_keystore_backup.keystore` (conservar siempre fuera de Git y en almacenamiento cifrado/privado).

### Procedimientos operativos
1. **Reinstalar Nexus IA Bridge:** restaurar la carpeta `NEXUS IA\server`, recrear `.venv` desde `server\requirements.txt`, verificar `server\config.tailscale.json` y ejecutar `tailscale serve --bg --https=443 http://127.0.0.1:8765`.
2. **Restaurar SQLite y conversaciones:** detener la tarea `NexusIABridge`, copiar `nexus_bridge_remote.db` desde la carpeta de backup a `server\data\nexus_bridge_remote.db` y volver a iniciar `NexusIABridge`.
3. **Configurar un teléfono nuevo:** instalar el APK Release firmado, activar Standalone (Ajustes), autorizar la nueva IP `100.x.y.z` en `config.tailscale.json` y aprovisionar un nuevo token individual de dispositivo.
4. **Revocar un teléfono perdido o robado (en < 1 minuto):**
   - Eliminar el nodo en el panel web de Tailscale (`Machines → Remove`).
   - Retirar su IP de `allowed_client_ips` en `server\config.tailscale.json` y reiniciar `NexusIABridge`.
   - Revocar su `device_id` en SQLite (`POST /api/v1/devices/{id}/revoke` o script local).
5. **Recuperar tras una actualización fallida:** reinstalar el APK anterior desde `%LOCALAPPDATA%\NexusIA\backups\` o cambiar temporalmente a **«Usar Tailscale clásico»** en Ajustes.

---

## 3. Guía rápida de solución de problemas

| Síntoma en Nexus IA Mobile | Causa más probable | Solución |
|---|---|---|
| `HTTP 502` (*PC encendido, Bridge detenido*) | Windows 11 reiniciado y pendiente de iniciar sesión | Inicia sesión en Windows 11; la tarea `NexusIABridge` arranca automáticamente. |
| `HTTP 401` (*Token inválido o revocado*) | Dispositivo revocado o token incorrecto | Aprovisiona un nuevo token individual y guárdalo en Ajustes. |
| `HTTP 403` (*Dispositivo no autorizado*) | IP Tailscale del nodo no está en `allowed_client_ips` | Verifica la IP `100.x.y.z` en Ajustes → Diagnóstico y autorízala en `config.tailscale.json`. |
| Notificaciones retrasadas tras varias horas con pantalla apagada | Límite oficial de 6 h de `ForegroundService` (`dataSync`) en Android 16 o Doze de HyperOS | Abre Nexus IA para sincronizar de inmediato (`since_seq` recupera todo sin duplicar) o pon Nexus IA en «Sin restricciones» de batería en HyperOS. |
| Cambio brusco de WiFi a 5G sin respuesta inmediata | Renegociación del túnel WireGuard/DERP | Espera unos segundos o pulsa **Reconectar** en Ajustes → Modo Standalone. |
