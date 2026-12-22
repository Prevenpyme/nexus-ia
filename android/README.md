# Nexus IA Mobile (`com.nexusia.mobile`)

Aplicación Android nativa desarrollada con **Kotlin**, **Jetpack Compose**, **Material Design 3**, **MVVM**, **Coroutines/StateFlow**, **OkHttp (REST + WSS)** y **Android Keystore (AES-256-GCM)**.

**Eslogan:** *Tu inteligencia artificial, siempre contigo.*

## Requisitos de compilación (ya disponibles en Windows 11)

- **JDK:** OpenJDK 21 (`C:\Program Files\Android\Android Studio\jbr`)
- **Android SDK:** `compileSdk 35`, `targetSdk 35`, `minSdk 26` (`%LOCALAPPDATA%\Android\Sdk`)
- **Gradle:** Wrapper oficial `8.12` (Gradle Kotlin DSL)

## Compilar y ejecutar pruebas desde terminal

```powershell
$env:JAVA_HOME = "C:\Program Files\Android\Android Studio\jbr"
$env:ANDROID_HOME = "$env:LOCALAPPDATA\Android\Sdk"
Set-Location "C:\Users\emilio\Desktop\PROYECTOS\NEXUS IA\android"

# Ejecutar pruebas unitarias JVM
.\gradlew.bat testDebugUnitTest --no-daemon

# Compilar APK de pruebas instalable
.\gradlew.bat assembleDebug --no-daemon
```

El APK generado queda en:
`android/app/build/outputs/apk/debug/app-debug.apk`

## Instalación en Poco F6

- **Opción A (Taildrop de Tailscale — sin cables):** Enviar `app-debug.apk` a `poco-f6` con `tailscale file cp`, abrir el archivo desde Descargas en el Poco F6 y autorizar la instalación desde fuentes desconocidas para el gestor de archivos.
- **Opción B (Cable USB + ADB):** Con Depuración USB activa en el Poco F6 (en dispositivos Xiaomi/HyperOS, usar `adb push` a `/sdcard/Download/` e instalar desde el gestor de archivos si `adb install` devuelve `INSTALL_FAILED_USER_RESTRICTED`):
  ```powershell
  & "$env:LOCALAPPDATA\Android\Sdk\platform-tools\adb.exe" push "C:\Users\emilio\Desktop\PROYECTOS\NEXUS IA\android\app\build\outputs\apk\debug\app-debug.apk" "/sdcard/Download/nexus-ia-mobile-v0.6.0-beta.apk"
  ```

## Seguridad aplicada en la app

- Sin credenciales ni URLs hardcodeadas en el código fuente ni en el APK.
- `android:usesCleartextTraffic="false"` y `network_security_config.xml` con validación estricta de certificados TLS del sistema.
- `android:allowBackup="false"`.
- Token cifrado mediante **Android Keystore (`AES/GCM/NoPadding`, 256 bits)**.
- Permisos estrictamente mínimos: `INTERNET`, `ACCESS_NETWORK_STATE` y `RECORD_AUDIO` (solicitado únicamente cuando el usuario pulsa el micrófono; nunca escucha en segundo plano ni almacena/transmite audio).
- Comunicación por voz (`v0.6.0-beta`): Android `SpeechRecognizer` (prioridad local sin conexión cuando el sistema lo soporta) y Android `TextToSpeech` con `AudioFocusRequest`. Ver `docs/fase6_voz.md`.
