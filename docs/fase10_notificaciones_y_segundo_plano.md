# Documentación de Notificaciones y Segundo Plano — Fase 10

**Proyecto:** Nexus IA (`v0.10.0` Bridge / `v0.10.0-beta` Mobile)

---

## 1. Notificaciones nativas Android (4 canales oficiales)

| Canal | Importancia | Eventos | Privacidad en pantalla bloqueada |
| --- | --- | --- | --- |
| `nexus_approvals_high` | Alta (`IMPORTANCE_HIGH`) | `APPROVAL_PENDING`, `ACTIVITY_CONFLICT` | `VISIBILITY_PRIVATE` + sin botones de aprobación directa en pantalla bloqueada (obliga a desbloquear y abrir la app). |
| `nexus_jobs_default` | Normal (`IMPORTANCE_DEFAULT`) | `JOB_STARTED`, `JOB_COMPLETED`, `JOB_CANCELLED`, `JOB_FAILED`, `CONTEXT_UPDATED`, `JOB_QUEUED` | `VISIBILITY_PRIVATE` (configurable desde el Centro de Notificaciones). |
| `nexus_connection_low` | Baja (`IMPORTANCE_LOW`) | `CONNECTION_LOST`, `CONNECTION_RESTORED` | Sin sonido intrusivo. |
| `nexus_background_monitor` | Mínima (`IMPORTANCE_MIN`) | Servicio en primer plano `BridgeMonitorService` | Silenciosa y persistente mientras la monitorización está activa. |

- **Deduplicación:** cada notificación se indexa mediante `dedupKey` (`seq:<seq>:<eventType>`) y se persiste en `SharedPreferencesNotificationStore` (máximo 150 elementos).
- **Deep-linking:** pulsar cualquier notificación abre directamente la pantalla relacionada (`activity` para autorizaciones, `project_summary` para conflictos/contexto, `conversation` para trabajos).

---

## 2. Comportamiento real y honesto en segundo plano (Android / HyperOS)

| Escenario | Mecanismo oficial | Comportamiento real garantizado |
| --- | --- | --- |
| **App visible** | WebSocket `WSS` en tiempo real | Instantáneo (<1 s). |
| **App minimizada / pantalla apagada / bloqueada** | `BridgeMonitorService` (`ForegroundService` tipo `dataSync`, polling cada 20 s) | Recibe eventos en ~1–20 s mientras el servicio esté activo y Tailscale conectado. **Nunca activa el micrófono.** |
| **Servicio en primer plano desactivado / Doze** | `BridgeEventSyncWorker` (`WorkManager`, cada 15 min con red disponible) | Respaldo periódico sujeto a ventanas de mantenimiento de Android Doze (no instantáneo). |
| **Cambio WiFi ↔ 4G/5G o pérdida de cobertura** | `NetworkMonitor` + `since_seq` replay | Recupera todos los eventos perdidos al volver la red sin duplicar notificaciones ni instrucciones. |
| **Reinicio del teléfono** | `BootCompletedReceiver` (`BOOT_COMPLETED`) | Reprograma automáticamente `WorkManager`. |
| **Forzar detención (*Force Stop*) por el usuario** | Política estándar de Android | Android detiene **todos** los servicios, receivers y trabajos de `WorkManager` hasta que el usuario vuelve a abrir manualmente Nexus IA. No se elude esta restricción del sistema. |
| **Restricciones de batería en HyperOS (Poco F6)** | Ajuste manual del usuario | Se recomienda configurar Nexus IA y Tailscale en *Sin restricciones de batería* y activar *Inicio automático* en HyperOS para evitar suspensiones agresivas. |

---

## 3. Notificaciones nativas Windows 11 (`WindowsToastNotifier`)

- Implementadas en [windows_notifier.py](file:///C:/Users/emilio/Desktop/PROYECTOS/NEXUS%20IA/server/nexus_bridge/windows_notifier.py) usando el API oficial WinRT `Windows.UI.Notifications.ToastNotificationManager` sin abrir consolas (`CREATE_NO_WINDOW`).
- Se disparan al finalizar o fallar un trabajo iniciado desde el móvil, al actualizarse el contexto compartido y al detectarse un conflicto de actividad.
- Todo texto pasa por `redact_sensitive()` antes de mostrarse, evitando exponer tokens, contraseñas o contenido confidencial en la pantalla bloqueada de Windows.
