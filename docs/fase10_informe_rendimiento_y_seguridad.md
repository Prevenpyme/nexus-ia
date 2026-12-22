# Informe de Rendimiento y Seguridad — Fase 10

**Versiones evaluadas:** `Nexus IA Bridge v0.10.0` · `Nexus IA Mobile v0.10.0-beta` (`versionCode = 8`)

---

## 1. Métricas reales de rendimiento y tamaño

| Indicador | Antes (v0.9.0-beta) | Después (v0.10.0-beta) | Observaciones |
| --- | --- | --- | --- |
| **Tamaño del APK (debug)** | 18,50 MB (`18.498.513 B`) | ~18,6–19,0 MB *(con AndroidX WorkManager + iconos definitivos)* | Crecimiento mínimo (<3%) al incorporar WorkManager y servicio en primer plano. |
| **Pruebas automáticas Bridge** | 44 / 44 OK | **47 / 47 OK** | Ejecución unitaria Fase 8–10 en ~7,1 s. |
| **Pruebas automáticas Android** | 43 / 43 OK | **46 / 46 OK** | Total combinado: **93 / 93 pruebas automáticas OK**. |
| **Consumo en segundo plano** | Sin servicio | Polling ligero `GET /events?since_seq=` cada 20 s (solo si activado) + WorkManager 15 min | Tráfico mínimo (<2 KB por consulta vacía), sin micrófono activo ni wake-locks abusivos. |
| **Estabilidad WebSocket** | Ping cada 20 s + backoff progresivo | Ping 20 s + heartbeat servidor 25 s + replay `since_seq` | Cero duplicación de instrucciones o notificaciones tras reconexión. |

---

## 2. Verificación de seguridad (Fase 10)

- **Privacidad en pantalla bloqueada:**
  - Android: `VISIBILITY_PRIVATE` activo por defecto con versión pública genérica y **sin botones de aprobación directa** en la notificación (impide aprobaciones accidentales con el teléfono bloqueado).
  - Windows 11: `build_safe_toast_payload()` aplica `redact_sensitive()` antes de construir el XML de la notificación Toast.
- **Políticas de aprobación:**
  - `manual` sigue siendo la predeterminada; `read_and_edit` verifica confinamiento estricto y bloquea secretos/comandos; `auto_all` requiere confirmación explícita del usuario y registra cada uso en `audit_log`.
  - Ningún agente ACP tiene acceso a modificar `approval_policy`.
- **Transporte y credenciales:**
  - Tailscale Serve HTTPS/WSS privado intacto, Keystore AES-256-GCM en Android, tokens revocables por dispositivo (hash SHA-256) y protección contra fuerza bruta (`HTTP 429`).
- **Sin fugas ni modificaciones no autorizadas:** `LOG_LEAK = False`, `DB_LEAK = False`, `0 / 16` proyectos reales modificados automáticamente.
