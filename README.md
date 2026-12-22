# Nexus IA

> **Tu inteligencia artificial, siempre contigo.**

Control remoto móvil seguro de **Google Antigravity** instalado en tu PC Windows 11 desde cualquier lugar por WiFi o datos móviles 4G/5G — **sin abrir puertos en el router**, **sin servidores de pago** y **sin instalar la app externa de Tailscale en el móvil** (modo *Standalone* con `tsnet` embebido).

## Componentes del repositorio

- **`android/`** — **Nexus IA Mobile** (Kotlin, Jetpack Compose, Material 3, Android Keystore, voz + TTS, explorador de solo lectura, continuidad Desktop ↔ móvil, lector QR sin permiso de cámara y motor `tsnet` embebido en `android/tsnet_go/`).
- **`server/`** — **Nexus IA Bridge** (Python, FastAPI, WebSockets, SQLite, `agy acp`, notificaciones Windows 11 y aplicación gráfica de escritorio con generador de código QR `desktop_gui.py`).
- **`installer/`** — Script oficial de **Inno Setup 6** y punto de entrada PyInstaller para generar `NexusIA-Setup-Windows.exe`.
- **`tests/`** — Pruebas automáticas de regresión y seguridad del servidor Bridge.
- **`docs/`** — Documentación completa en español (`docs/v1/`).

## Instalación rápida (desde GitHub Releases)

1. Descarga desde **[Releases](https://github.com/Prevenpyme/nexus-ia/releases/latest)**:
   - **`NexusIA-Setup-vX.Y.Z-Windows.exe`** en tu ordenador Windows 11 (con Google Antigravity y Tailscale).
   - **`nexus-ia-mobile-vX.Y.Z-release.apk`** en tu teléfono Android (ARM64).
2. En **Nexus IA para Windows**, elige tu carpeta de proyectos y pulsa **«Generar código QR de emparejamiento»**.
3. Abre **Nexus IA Mobile**, pulsa **«Escanear QR del PC»** y queda vinculado al instante.

## Seguridad

- Comunicaciones cifradas extremo a extremo (WireGuard + TLS 1.2+ estricto, sin `VpnService` ni proxies locales abiertos).
- Tokens y claves WireGuard cifrados en **Android Keystore (AES-256-GCM)** y excluidos de copias de seguridad.
- Políticas de aprobación en servidor (`manual` predeterminada), confinamiento de rutas y bloqueo de archivos sensibles (`.env`, claves privadas).

## Licencias

Consulta [`docs/fase11b_licencias_y_atribuciones.md`](docs/fase11b_licencias_y_atribuciones.md) para las atribuciones completas (`BSD-3-Clause`, `Apache-2.0`, `MIT`, `BSD-2-Clause`).
