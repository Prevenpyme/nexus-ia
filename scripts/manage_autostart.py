"""Gestiona el arranque automático de Nexus IA Bridge en Windows 11 SIN privilegios de administrador.

Crea una Tarea Programada (Scheduled Task) en el contexto del usuario actual al iniciar sesión
(RunLevel Limited), conservando las credenciales Google OAuth de Antigravity y leyendo el token
desde %LOCALAPPDATA%\\NexusIA\\bridge.token.

Uso:
  python scripts/manage_autostart.py install   [--config server/config.tailscale.json]
  python scripts/manage_autostart.py status
  python scripts/manage_autostart.py uninstall
"""

from __future__ import annotations

import os
import subprocess
import sys
from pathlib import Path

TASK_NAME = "NexusIABridge"
REPO_ROOT = Path(__file__).resolve().parent.parent


def _launcher_dir() -> Path:
    base = Path(os.environ["LOCALAPPDATA"]) / "NexusIA"
    base.mkdir(parents=True, exist_ok=True)
    (base / "logs").mkdir(parents=True, exist_ok=True)
    return base


def _resolve_pythonw() -> Path:
    """Usa el entorno virtual exclusivo server/.venv si existe; si no, el Python actual."""
    venv_pythonw = (REPO_ROOT / "server" / ".venv" / "Scripts" / "pythonw.exe").resolve()
    if venv_pythonw.is_file():
        return venv_pythonw
    venv_python = (REPO_ROOT / "server" / ".venv" / "Scripts" / "python.exe").resolve()
    if venv_python.is_file():
        return venv_python
    python_exe = Path(sys.executable).resolve()
    pythonw_exe = python_exe.with_name("pythonw.exe")
    return pythonw_exe if pythonw_exe.is_file() else python_exe


def _write_launcher_pyw(config_path: Path, token_file: Path) -> tuple[Path, Path]:
    """Genera un lanzador .pyw silencioso (sin ventana negra de consola) fuera del repositorio."""
    launcher_dir = _launcher_dir()
    pyw_path = launcher_dir / "start_nexus_bridge.pyw"
    log_path = launcher_dir / "logs" / "bridge.log"
    pythonw_exe = _resolve_pythonw()
    server_dir = (REPO_ROOT / "server").resolve()

    content = (
        '"""Lanzador silencioso en segundo plano para Nexus IA Bridge (sin privilegios de administrador)."""\n'
        "import os\n"
        "import sys\n"
        f"os.chdir({str(REPO_ROOT)!r})\n"
        f"sys.path.insert(0, {str(server_dir)!r})\n"
        f"os.environ['NEXUS_IA_API_TOKEN_FILE'] = {str(token_file)!r}\n"
        "os.environ['NEXUS_IA_ALLOW_NON_LOOPBACK'] = '1'\n"
        f"os.environ['NEXUS_IA_LOG_FILE'] = {str(log_path)!r}\n"
        f"sys.argv = ['nexus_bridge.main', {str(config_path)!r}]\n"
        "from nexus_bridge.main import main\n"
        "raise SystemExit(main())\n"
    )
    pyw_path.write_text(content, encoding="utf-8")
    return pythonw_exe, pyw_path


def install(config_arg: str) -> int:
    config_path = (REPO_ROOT / config_arg).resolve() if not Path(config_arg).is_absolute() else Path(config_arg).resolve()
    if not config_path.is_file():
        print(f"ERROR: No existe el archivo de configuración: {config_path}", file=sys.stderr)
        return 1

    token_file = _launcher_dir() / "bridge.token"
    if not token_file.is_file():
        print(f"ERROR: No existe el token seguro en {token_file}. Ejecuta antes scripts/setup_secret_token.py", file=sys.stderr)
        return 1

    pythonw_exe, pyw_path = _write_launcher_pyw(config_path, token_file)

    # Registrar tarea programada al iniciar sesión del usuario actual con privilegio LIMITED (NO admin)
    ps_script = f"""
$action = New-ScheduledTaskAction -Execute '{pythonw_exe}' -Argument '"{pyw_path}"'
$trigger = New-ScheduledTaskTrigger -AtLogOn -User "$env:USERDOMAIN\\$env:USERNAME"
$settings = New-ScheduledTaskSettingsSet -AllowStartIfOnBatteries -DontStopIfGoingOnBatteries -StartWhenAvailable -RestartCount 3 -RestartInterval (New-TimeSpan -Minutes 1) -ExecutionTimeLimit (New-TimeSpan -Seconds 0)
$principal = New-ScheduledTaskPrincipal -UserId "$env:USERDOMAIN\\$env:USERNAME" -LogonType Interactive -RunLevel Limited
Register-ScheduledTask -TaskName '{TASK_NAME}' -Action $action -Trigger $trigger -Settings $settings -Principal $principal -Force | Out-Null
Write-Output 'OK'
"""
    res = subprocess.run(
        ["powershell", "-NoProfile", "-Command", ps_script],
        capture_output=True,
        text=True,
    )
    if res.returncode != 0:
        print("ERROR registrando la tarea programada:", res.stderr or res.stdout, file=sys.stderr)
        return res.returncode

    print(f"Tarea programada '{TASK_NAME}' registrada correctamente (RunLevel=Limited, sin consola, sin admin).")
    print(f"Ejecutable: {pythonw_exe}")
    print(f"Lanzador: {pyw_path}")
    print(f"Configuración: {config_path}")
    print(f"Logs redactados: {_launcher_dir() / 'logs' / 'bridge.log'}")
    return 0


def status() -> int:
    ps_script = f"""
$t = Get-ScheduledTask -TaskName '{TASK_NAME}' -ErrorAction SilentlyContinue
if (-not $t) {{
    Write-Output 'NOT_REGISTERED'
}} else {{
    $info = Get-ScheduledTaskInfo -TaskName '{TASK_NAME}'
    Write-Output ("STATE=" + $t.State)
    Write-Output ("RUN_LEVEL=" + $t.Principal.RunLevel)
    Write-Output ("USER=" + $t.Principal.UserId)
    Write-Output ("LAST_RUN=" + $info.LastRunTime)
    Write-Output ("LAST_RESULT=" + $info.LastTaskResult)
}}
"""
    res = subprocess.run(["powershell", "-NoProfile", "-Command", ps_script], capture_output=True, text=True)
    print(res.stdout.strip())
    if res.stderr.strip():
        print(res.stderr.strip(), file=sys.stderr)
    return res.returncode


def uninstall() -> int:
    ps_script = f"""
Unregister-ScheduledTask -TaskName '{TASK_NAME}' -Confirm:$false -ErrorAction SilentlyContinue
Write-Output 'UNREGISTERED'
"""
    res = subprocess.run(["powershell", "-NoProfile", "-Command", ps_script], capture_output=True, text=True)
    print(res.stdout.strip())
    return res.returncode


def main() -> int:
    if len(sys.argv) < 2 or sys.argv[1] not in ("install", "status", "uninstall"):
        print("Uso: python scripts/manage_autostart.py <install|status|uninstall> [--config <ruta>]")
        return 2
    action = sys.argv[1]
    if action == "install":
        cfg = "server/config.tailscale.json"
        if "--config" in sys.argv:
            idx = sys.argv.index("--config")
            if idx + 1 < len(sys.argv):
                cfg = sys.argv[idx + 1]
        return install(cfg)
    if action == "status":
        return status()
    return uninstall()


if __name__ == "__main__":
    raise SystemExit(main())
