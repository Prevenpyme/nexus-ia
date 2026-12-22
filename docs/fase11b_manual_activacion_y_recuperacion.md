# Manual de Activación Standalone y Recuperación — Nexus IA Mobile v0.11.0-beta (Fase 11B)

## 1. Requisitos previos
- **Nexus IA Bridge** operativo en Windows 11 (`127.0.0.1:8765`) con **Tailscale Serve** privado activo (`https://desktop-j9dm6jh.tailfe2bd9.ts.net`, `tailnet only`, sin Funnel).
- **Nexus IA Mobile v0.11.0-beta** (`versionCode = 9`, `com.nexusia.mobile`, misma firma que `v0.10.0-beta`) instalado encima de la versión anterior conservando todos los datos.

## 2. Activación paso a paso del modo Standalone (sin app Tailscale)
1. Abre **Nexus IA** → pestaña **Ajustes** → tarjeta superior **«Modo Standalone (sin app Tailscale)»**.
2. Pulsa **«1. Iniciar motor»**: se inicializa el motor `tsnet` embebido en *userspace* (clave privada WireGuard cifrada en Android Keystore `nexus_ia_tsnet_state_v1`).
3. Cuando aparezca el botón azul **«2. Autenticar nodo en navegador (Tailscale)»**, púlsalo e inicia sesión con tu cuenta de Google (`ecifuenteslloret@gmail.com`) para autorizar el nodo `nexus-ia-mobile`.
4. Al volver a Nexus IA verás la nueva **IP Tailscale privada** (`100.x.y.z`) asignada al nodo Standalone.
5. En Windows 11, autoriza **exclusivamente esa IP** en `server/config.tailscale.json` (`allowed_client_ips`), reinicia `NexusIABridge` y aprovisiona un **token individual de dispositivo** (`nxdev_...`) exclusivo para Standalone (nunca reutilices el token revocado de la PoC).
6. Pega el token en el campo **«3. Token individual de dispositivo Standalone»** (la URL HTTPS MagicDNS ya viene pre-rellena) y pulsa **«4. Guardar y activar modo Standalone»**.
7. Comprueba en la pantalla **Inicio** el indicador **`Conexión privada activa — Standalone`** y desconecta la app oficial de Tailscale y el WiFi para trabajar directamente en 4G/5G.

## 3. Procedimiento de restauración (vuelta atrás segura)
- **Cambio inmediato de transporte desde la app:** en **Ajustes → Modo Standalone**, pulsa **«Usar Tailscale clásico»**; el perfil clásico y su token en Android Keystore se conservan intactos.
- **Restauración completa a `v0.10.0-beta`:** la copia de seguridad íntegra previa a la Fase 11B se encuentra en:
  `%LOCALAPPDATA%\NexusIA\backups\pre_phase11b_20261221_135405\`
  (contiene `nexus-ia-mobile-v0.10.0-beta.apk`, `nexus_bridge_remote.db`, `config.tailscale.json` y `config.local.json`).

## 4. Seguridad y límites oficiales de Android 16 / HyperOS
- **Cifrado de identidad:** tanto los tokens del Bridge (`nexus_ia_mobile_bridge_token_v1`) como el estado criptográfico de `tsnet` (`nexus_ia_tsnet_state_v1`) se cifran con **Android Keystore AES-256-GCM** y están excluidos de copias en la nube y transferencias entre dispositivos (`android:allowBackup="false"`, `data_extraction_rules.xml`).
- **Revocación independiente:** puedes revocar el token del dispositivo en el Bridge y/o eliminar el nodo `nexus-ia-mobile` en Tailscale o pulsar **«Revocar identidad»** en Ajustes sin afectar al perfil clásico.
- **Segundo plano (Android 15/16 `dataSync`):** `BridgeMonitorService` implementa `onTimeout(startId, fgsType)` deteniéndose limpiamente al alcanzar el límite oficial de 6 h / 24 h de Android; `WorkManager` actúa como respaldo periódico cuando el sistema permite su ejecución. Tras un cierre forzado manual o en Doze profundo de HyperOS, Android puede diferir notificaciones hasta reabrir la app o salir de Doze.
