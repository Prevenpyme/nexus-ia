# Diagnóstico de Conectividad y Guía Xiaomi HyperOS (Poco F6 + Tailscale)

## 1. Causa de la pausa temporal de Tailscale en Poco F6 (HyperOS)

Durante las pruebas de la Fase 6 en el **Poco F6 (Android 16 / Xiaomi HyperOS)**, al desactivar el WiFi para pasar a datos móviles 4G/5G, la app de Tailscale pasó brevemente a estado `offline` en la red privada (*tailnet*), provocando que el teléfono no pudiera resolver el nombre MagicDNS `desktop-j9dm6jh.tailfe2bd9.ts.net`.

Esto se debe al gestor agresivo de energía y red de **HyperOS (MIUI PowerKeeper)**:
- Al cambiar de interfaz (WiFi → 4G/5G), HyperOS puede restringir temporalmente los sockets en segundo plano de aplicaciones VPN que no tienen exención de batería o inicio automático habilitado.
- Nexus IA Mobile **no** intenta eludir ni modificar automáticamente ajustes de seguridad del sistema Android; en su lugar, detecta el problema con precisión y guía al usuario.

---

## 2. Ajustes recomendados en el Poco F6 (una sola vez)

Para que Tailscale mantenga la conexión privada estable al cambiar entre WiFi y 4G/5G:

1. **Sin restricciones de batería para Tailscale:**
   - *Ajustes → Aplicaciones → Administrar aplicaciones → Tailscale → Ahorro de batería* → seleccionar **Sin restricciones**.
2. **Inicio automático en segundo plano:**
   - En la misma ficha de *Tailscale*, activar **Inicio automático en segundo plano** (si aparece disponible en tu versión de HyperOS).
3. **Bloquear Tailscale en recientes (opcional):**
   - Abrir el selector de apps recientes, mantener pulsada la tarjeta de **Tailscale** y pulsar el icono de **candado** para evitar que HyperOS cierre el servicio al limpiar memoria.
4. **VPN siempre activa (opcional):**
   - *Ajustes → Más opciones de conectividad → VPN → Tailscale (icono de engranaje)* → activar **VPN siempre activa**. *(No activar «Bloquear conexiones sin VPN» si quieres seguir navegando aunque apagues Tailscale manualmente.)*

---

## 3. Diagnóstico diferenciado en Nexus IA Mobile (`v0.7.0-beta`)

`ConnectivityDiagnostics` inspecciona las capacidades reales de red reportadas por Android (`ConnectivityManager`: `NET_CAPABILITY_INTERNET`, `NET_CAPABILITY_VALIDATED`, `TRANSPORT_VPN`) junto con el código real de error de transporte/HTTP para diferenciar con claridad y sin estados simulados:

| Diagnóstico mostrado | Condición real detectada | Acción sugerida al usuario |
| :--- | :--- | :--- |
| **Sin Internet** | Sin red validada en Android (`!hasValidatedInternet`) | Comprobar cobertura 4G/5G o modo avión |
| **Tailscale desconectado** | Internet activo, pero sin transporte VPN activo (`!hasActiveVpn`) y fallo DNS (`UnknownHostException`) | Abrir Tailscale en el Poco F6 y reconectar la VPN |
| **Windows inaccesible** | VPN activa, pero timeout TCP / host inalcanzable (`SocketTimeoutException` / `ConnectException` / `NoRouteToHostException`) | Comprobar que el PC Windows 11 esté encendido y despierto |
| **Nexus IA Bridge detenido** | Tailscale Serve responde HTTP `502 Bad Gateway` / `503 Service Unavailable` | Reiniciar la tarea `NexusIABridge` en Windows 11 |
| **Antigravity no disponible** | Bridge responde `200 OK`, pero `antigravity_connected == false` | Verificar sesión Google de `agy login --status` en Windows 11 |
| **Credenciales incorrectas / Dispositivo denegado** | Bridge responde HTTP `401` o `403` | Revisar el token en Ajustes o confirmar que la IP del dispositivo está autorizada |
