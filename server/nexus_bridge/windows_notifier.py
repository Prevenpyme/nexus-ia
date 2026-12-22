"""Notificaciones nativas de Windows 11 (Toast WinRT oficiales) para Nexus IA Bridge (Fase 10).

Garantías de seguridad y diseño:
- Usa exclusivamente el API oficial de Windows 11 (`Windows.UI.Notifications.ToastNotificationManager`)
  invocado de forma asíncrona sin abrir ventanas de consola (`CREATE_NO_WINDOW`) y sin dependencias de pago.
- Nunca muestra secretos, tokens, rutas sensibles ni fragmentos de código confidencial en la notificación
  (apto para pantalla bloqueada).
- Se desactiva automáticamente en entornos de prueba (`NEXUS_IA_DISABLE_WINDOWS_TOASTS=1`) o sistemas no Windows.
"""

from __future__ import annotations

import asyncio
import logging
import os
import subprocess
import sys
import xml.sax.saxutils as xml_escape
from typing import Any

from .security import redact_sensitive, truncate_compact

logger = logging.getLogger(__name__)

_SUBPROCESS_KWARGS: dict[str, Any] = (
    {"creationflags": subprocess.CREATE_NO_WINDOW} if hasattr(subprocess, "CREATE_NO_WINDOW") else {}
)


def build_safe_toast_payload(
    *,
    title: str,
    body: str,
    project_name: str = "",
) -> tuple[str, str]:
    """Redacta cualquier secreto y acota el texto para que sea seguro incluso en pantalla bloqueada."""
    safe_title = str(redact_sensitive(title)).replace("\r", " ").replace("\n", " ").strip()
    safe_body = str(redact_sensitive(body)).replace("\r", " ").replace("\n", " ").strip()
    if project_name and project_name.lower() not in safe_title.lower():
        safe_title = f"Nexus IA · {project_name}: {safe_title}"
    elif not safe_title.lower().startswith("nexus ia"):
        safe_title = f"Nexus IA · {safe_title}"
    return truncate_compact(safe_title, 90), truncate_compact(safe_body, 160)


def _powershell_toast_script(title: str, body: str) -> str:
    esc_title = xml_escape.escape(title).replace("'", "''")
    esc_body = xml_escape.escape(body).replace("'", "''")
    return (
        "$ErrorActionPreference = 'SilentlyContinue'; "
        "[Windows.UI.Notifications.ToastNotificationManager, Windows.UI.Notifications, ContentType = WindowsRuntime] | Out-Null; "
        "[Windows.Data.Xml.Dom.XmlDocument, Windows.Data.Xml.Dom.XmlDocument, ContentType = WindowsRuntime] | Out-Null; "
        f"$xmlStr = '<toast><visual><binding template=\"ToastGeneric\"><text>{esc_title}</text><text>{esc_body}</text></binding></visual></toast>'; "
        "$xml = New-Object Windows.Data.Xml.Dom.XmlDocument; "
        "$xml.LoadXml($xmlStr); "
        "$toast = [Windows.UI.Notifications.ToastNotification]::new($xml); "
        "$reg = 'HKCU:\\Software\\Classes\\AppUserModelId\\NexusIA.Bridge'; "
        "if (-not (Test-Path $reg)) { New-Item -Path $reg -Force | Out-Null; Set-ItemProperty -Path $reg -Name 'DisplayName' -Value 'Nexus IA' }; "
        "[Windows.UI.Notifications.ToastNotificationManager]::CreateToastNotifier('NexusIA.Bridge').Show($toast);"
    )


class WindowsToastNotifier:
    """Despachador asíncrono y tolerante a fallos de notificaciones nativas Windows 11."""

    def __init__(self, *, enabled: bool = True) -> None:
        self.enabled = enabled
        self.sent_count = 0

    def is_active(self) -> bool:
        if not self.enabled:
            return False
        if sys.platform != "win32":
            return False
        if os.environ.get("NEXUS_IA_DISABLE_WINDOWS_TOASTS", "").strip() in ("1", "true", "yes"):
            return False
        return True

    async def notify(self, *, title: str, body: str, project_name: str = "") -> bool:
        safe_title, safe_body = build_safe_toast_payload(title=title, body=body, project_name=project_name)
        if not self.is_active():
            return False
        script = _powershell_toast_script(safe_title, safe_body)
        try:
            proc = await asyncio.create_subprocess_exec(
                "powershell.exe",
                "-NoProfile",
                "-NonInteractive",
                "-WindowStyle",
                "Hidden",
                "-Command",
                script,
                stdout=asyncio.subprocess.DEVNULL,
                stderr=asyncio.subprocess.DEVNULL,
                **_SUBPROCESS_KWARGS,
            )
            await asyncio.wait_for(proc.wait(), timeout=8.0)
            self.sent_count += 1
            return proc.returncode == 0
        except Exception as exc:
            logger.debug("No se pudo mostrar notificación Windows 11: %s", exc)
            return False
