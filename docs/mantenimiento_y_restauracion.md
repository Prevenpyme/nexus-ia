# Mantenimiento, Entorno Virtual y Procedimiento de Restauración — Nexus IA Bridge

## 1. Aislamiento mediante entorno virtual exclusivo

**Nexus IA Bridge** ejecuta sus dependencias dentro de `server/.venv` (ignorado por Git), manteniendo intacto el entorno Python global del equipo.

- **Creación / reconstrucción limpia del entorno virtual:**
  ```powershell
  python -m venv "C:\Users\emilio\Desktop\PROYECTOS\NEXUS IA\server\.venv"
  & "C:\Users\emilio\Desktop\PROYECTOS\NEXUS IA\server\.venv\Scripts\python.exe" -m pip install -r "C:\Users\emilio\Desktop\PROYECTOS\NEXUS IA\server\requirements.lock.txt"
  ```
- **Verificación de pruebas dentro del entorno virtual:**
  ```powershell
  $env:PYTHONPATH = "C:\Users\emilio\Desktop\PROYECTOS\NEXUS IA\server"
  & "C:\Users\emilio\Desktop\PROYECTOS\NEXUS IA\server\.venv\Scripts\python.exe" -m unittest discover -s tests -p "test_*.py" -v
  ```

## 2. Copias de seguridad locales

Antes del mantenimiento de la Fase 5 se guardó una copia de seguridad completa fuera del repositorio en:
- `%LOCALAPPDATA%\NexusIA\backups\pre_phase5_20261220_103819\`
  - `config.local.json`, `config.tailscale.json`
  - `data/` (base de datos SQLite completa)
  - `start_nexus_bridge.pyw`
  - `requirements.txt` y `global_pip_freeze_before.txt`

El token seguro (`%LOCALAPPDATA%\NexusIA\bridge.token`) permanece fuera del repositorio con ACL NTFS restringida exclusivamente al usuario actual.

## 3. Procedimiento de restauración completa (Rollback)

Si tras una actualización o cambio de configuración HTTPS necesitases volver al estado funcional de la Fase 3:

1. **Detener la tarea programada y cualquier proceso `pythonw.exe` del puente:**
   ```powershell
   Stop-ScheduledTask -TaskName 'NexusIABridge' -ErrorAction SilentlyContinue
   Get-CimInstance Win32_Process -Filter "Name='pythonw.exe'" | Where-Object { $_.CommandLine -match "start_nexus_bridge" } | ForEach-Object { Stop-Process -Id $_.ProcessId -Force }
   ```
2. **Desactivar Tailscale Serve (si estaba activo):**
   ```powershell
   & "C:\Program Files\Tailscale\tailscale.exe" serve reset
   ```
3. **Restaurar configuraciones y base de datos desde la copia de seguridad:**
   ```powershell
   $b = "$env:LOCALAPPDATA\NexusIA\backups\pre_phase5_20261220_103819"
   Copy-Item "$b\config.tailscale.json" "C:\Users\emilio\Desktop\PROYECTOS\NEXUS IA\server\config.tailscale.json" -Force
   Copy-Item "$b\config.local.json" "C:\Users\emilio\Desktop\PROYECTOS\NEXUS IA\server\config.local.json" -Force
   Copy-Item "$b\data\*" "C:\Users\emilio\Desktop\PROYECTOS\NEXUS IA\server\data\" -Force
   Copy-Item "$b\start_nexus_bridge.pyw" "$env:LOCALAPPDATA\NexusIA\start_nexus_bridge.pyw" -Force
   ```
4. **Si deseas volver al Python global anterior en la tarea programada:**
   Renombra o elimina temporalmente `server\.venv` y ejecuta:
   ```powershell
   python "C:\Users\emilio\Desktop\PROYECTOS\NEXUS IA\scripts\manage_autostart.py" install --config server/config.tailscale.json
   Start-ScheduledTask -TaskName 'NexusIABridge'
   ```
5. **Verificar estado:**
   ```powershell
   python "C:\Users\emilio\Desktop\PROYECTOS\NEXUS IA\scripts\manage_autostart.py" status
   netstat -ano | Select-String ":8765"
   ```

## 4. Mejora futura registrada (sin implementar todavía)

- **Arranque tras reinicio sin iniciar sesión de usuario en Windows:** Actualmente la tarea `NexusIABridge` se ejecuta en `AtLogOn` con `RunLevel=Limited` para heredar de forma segura las credenciales Google OAuth de Antigravity del perfil `emilio` sin privilegios elevados. En una fase futura se evaluará cómo habilitar arranque sin inicio de sesión interactivo (p. ej. tarea/servicio con credenciales seguras o cuenta de servicio dedicada) **sin debilitar la seguridad del equipo ni exponer credenciales OAuth**.
