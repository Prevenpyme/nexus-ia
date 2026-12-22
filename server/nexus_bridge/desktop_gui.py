"""Aplicación de escritorio de Nexus IA para Windows 11 (v1.4.0 — Standalone + Asistente 4 pasos).

Ofrece una interfaz gráfica guiada en español sin necesidad de instalar Tailscale externo:
1. Túnel HTTPS/WSS privado embebido (tsnet-windows.exe) o compatibilidad automática con Tailscale existente.
2. Asistente guiado de 4 pasos para primera configuración (con generación automática de código QR en el Paso 3).
3. Panel avanzado para gestionar Bridge, carpeta de proyectos, inicio automático y nodos autorizados.
4. Actualización automática nativa desde GitHub Releases sin abrir el navegador.
"""

from __future__ import annotations

import asyncio
import hashlib
import json
import os
import re
import secrets
import shutil
import socket
import sqlite3
import subprocess
import sys
import threading
import tkinter as tk
import urllib.request
import webbrowser
from datetime import datetime, timedelta, timezone
from pathlib import Path
from tkinter import filedialog, messagebox, ttk
from typing import Any

from . import __version__
from .database import BridgeDatabase


GITHUB_LATEST_RELEASE_API = "https://api.github.com/repos/Prevenpyme/nexus-ia/releases/latest"


_ASSET_SEMVER_RE = re.compile(r"[vV]?(\d+\.\d+\.\d+)")


def _parse_semver(raw: str) -> tuple[int, int, int]:
    clean = raw.strip().lstrip("vV").split("-", 1)[0]
    parts = clean.split(".")
    nums = [int(p) if p.isdigit() else 0 for p in parts[:3]]
    while len(nums) < 3:
        nums.append(0)
    return (nums[0], nums[1], nums[2])


def _extract_asset_semver(asset_name: str) -> str | None:
    m = _ASSET_SEMVER_RE.search(asset_name)
    return m.group(1) if m else None


def resolve_windows_update_from_release(
    data: dict[str, Any],
    current_version: str = __version__,
) -> tuple[str, str] | None:
    """Resuelve si una release de GitHub contiene un instalador `.exe` más reciente que `current_version`."""
    download_url = ""
    asset_name = ""
    for asset in data.get("assets") or []:
        name = str(asset.get("name") or "")
        url = str(asset.get("browser_download_url") or "")
        if name.lower().endswith(".exe") and url.startswith("https://"):
            asset_name = name
            download_url = url
            break
    if not download_url:
        return None
    tag_ver = str(data.get("tag_name") or "").strip().lstrip("vV")
    effective_ver = _extract_asset_semver(asset_name) or tag_ver
    if not effective_ver or _parse_semver(effective_ver) <= _parse_semver(current_version):
        return None
    return (effective_ver, download_url)


def check_github_windows_update(current_version: str = __version__) -> tuple[str, str] | None:
    """Comprueba en GitHub Releases si existe una versión superior para Windows (sin enviar datos privados)."""
    try:
        req = urllib.request.Request(
            GITHUB_LATEST_RELEASE_API,
            headers={
                "Accept": "application/vnd.github+json",
                "User-Agent": f"NexusIA-Windows/{current_version}",
            },
        )
        with urllib.request.urlopen(req, timeout=6) as resp:
            data = json.loads(resp.read().decode("utf-8"))
        return resolve_windows_update_from_release(data, current_version)
    except Exception:
        return None


def default_data_dir() -> Path:
    local_app = os.environ.get("LOCALAPPDATA") or str(Path.home())
    d = Path(local_app) / "NexusIA"
    d.mkdir(parents=True, exist_ok=True)
    return d


def embedded_tsnet_state_dir() -> Path:
    d = default_data_dir() / "tsnet_win_state"
    d.mkdir(parents=True, exist_ok=True)
    return d


def embedded_tsnet_status_path() -> Path:
    return default_data_dir() / "tsnet_win_status.json"


def find_tsnet_windows_exe() -> Path | None:
    candidates: list[Path] = []
    meipass = getattr(sys, "_MEIPASS", None)
    if meipass:
        candidates.append(Path(meipass) / "tsnet-windows.exe")
    candidates.append(Path(sys.executable).parent / "tsnet-windows.exe")
    candidates.append(Path(__file__).resolve().parents[2] / "build_win" / "tsnet-windows.exe")
    for c in candidates:
        if c.exists():
            return c
    return None


def read_embedded_tsnet_status(status_path: Path | None = None) -> dict[str, Any]:
    path = status_path or embedded_tsnet_status_path()
    if not path.exists():
        return {}
    try:
        data = json.loads(path.read_text(encoding="utf-8-sig"))
        return data if isinstance(data, dict) else {}
    except Exception:
        return {}


def start_embedded_tsnet(
    port: int = 8765,
    hostname: str = "nexus-ia-pc",
    state_dir: Path | None = None,
    status_path: Path | None = None,
) -> tuple[bool, str, subprocess.Popen[Any] | None]:
    exe = find_tsnet_windows_exe()
    if not exe:
        return False, "No se encontró el motor embebido tsnet-windows.exe.", None
    st_dir = state_dir or embedded_tsnet_state_dir()
    st_file = status_path or embedded_tsnet_status_path()
    try:
        proc = subprocess.Popen(
            [
                str(exe),
                "-state-dir",
                str(st_dir),
                "-hostname",
                hostname,
                "-target",
                f"http://127.0.0.1:{port}",
                "-status-file",
                str(st_file),
            ],
            creationflags=getattr(subprocess, "CREATE_NO_WINDOW", 0),
        )
        return True, "Motor de túnel privado embebido iniciado.", proc
    except Exception as exc:
        return False, str(exc), None


def resolve_config_path() -> Path:
    env_cfg = os.environ.get("NEXUS_CONFIG_PATH")
    if env_cfg and Path(env_cfg).exists():
        return Path(env_cfg)
    repo_cfg = Path(__file__).resolve().parents[1] / "config.tailscale.json"
    if repo_cfg.exists():
        return repo_cfg
    user_cfg = default_data_dir() / "config.tailscale.json"
    if not user_cfg.exists():
        default_projects = Path.home() / "Desktop" / "PROYECTOS"
        if not default_projects.exists():
            default_projects = Path.home() / "Documents"
        default_payload = {
            "host": "127.0.0.1",
            "port": 8765,
            "backend": "acp",
            "database_path": str(default_data_dir() / "nexus_bridge_remote.db"),
            "approval_timeout_seconds": 120,
            "default_agent_mode": "default",
            "agy_executable": "agy",
            "enable_web_ui": True,
            "allowed_client_ips": [],
            "trust_local_tailscale_proxy": True,
            "allowed_tailscale_users": [],
            "max_concurrent_jobs": 2,
            "authorized_roots": [str(default_projects).replace("\\", "/")],
            "excluded_projects": [],
            "allowed_projects": [],
        }
        user_cfg.write_text(json.dumps(default_payload, indent=2, ensure_ascii=False), encoding="utf-8")
    return user_cfg


def resolve_db_path(cfg: dict[str, Any], cfg_path: Path) -> Path:
    raw = str(cfg.get("database_path") or "").strip()
    if not raw:
        return default_data_dir() / "nexus_bridge_remote.db"
    p = Path(raw)
    if p.is_absolute():
        return p
    repo_root = cfg_path.parent.parent
    candidate = repo_root / p
    if candidate.parent.exists():
        return candidate
    return default_data_dir() / p.name


def load_json_config(cfg_path: Path) -> dict[str, Any]:
    return json.loads(cfg_path.read_text(encoding="utf-8-sig"))


def save_json_config(cfg_path: Path, data: dict[str, Any]) -> None:
    tmp = cfg_path.with_suffix(".tmp")
    tmp.write_text(json.dumps(data, indent=2, ensure_ascii=False), encoding="utf-8")
    tmp.replace(cfg_path)


def is_port_open(host: str = "127.0.0.1", port: int = 8765) -> bool:
    try:
        with socket.create_connection((host, port), timeout=0.6):
            return True
    except OSError:
        return False


def detect_agy_installed() -> tuple[bool, str]:
    exe = shutil.which("agy")
    if not exe:
        return False, "No encontrado en PATH"
    try:
        proc = subprocess.run(
            [exe, "--version"],
            capture_output=True,
            text=True,
            timeout=5,
            creationflags=getattr(subprocess, "CREATE_NO_WINDOW", 0),
        )
        ver = (proc.stdout or proc.stderr or "").strip().splitlines()
        return True, ver[0] if ver else "Instalado"
    except Exception:
        return True, "Instalado"


def detect_tailscale_info() -> dict[str, Any]:
    """Consulta `tailscale status --json` externo si está instalado (sin ventanas de consola)."""
    exe = shutil.which("tailscale")
    if not exe:
        return {"installed": False, "dns_name": "", "self_ip": "", "user_login": "", "peers": []}
    try:
        proc = subprocess.run(
            [exe, "status", "--json"],
            capture_output=True,
            text=True,
            timeout=6,
            creationflags=getattr(subprocess, "CREATE_NO_WINDOW", 0),
        )
        if proc.returncode != 0:
            return {"installed": True, "dns_name": "", "self_ip": "", "user_login": "", "peers": []}
        data = json.loads(proc.stdout)
        self_node = data.get("Self") or {}
        dns_name = str(self_node.get("DNSName") or "").rstrip(".")
        self_ips = self_node.get("TailscaleIPs") or []
        self_ip = next((ip for ip in self_ips if "." in ip), "")
        user_id = self_node.get("UserID")
        users = data.get("User") or {}
        user_login = ""
        if user_id is not None:
            uinfo = users.get(str(user_id)) or {}
            user_login = str(uinfo.get("LoginName") or "")

        peers: list[dict[str, Any]] = []
        for peer in (data.get("Peer") or {}).values():
            ips = peer.get("TailscaleIPs") or []
            ipv4 = next((ip for ip in ips if "." in ip), "")
            if not ipv4:
                continue
            peers.append(
                {
                    "hostname": str(peer.get("HostName") or ""),
                    "os": str(peer.get("OS") or ""),
                    "ip": ipv4,
                    "online": bool(peer.get("Online", False)),
                }
            )
        return {
            "installed": True,
            "dns_name": dns_name,
            "self_ip": self_ip,
            "user_login": user_login,
            "peers": peers,
        }
    except Exception:
        return {"installed": True, "dns_name": "", "self_ip": "", "user_login": "", "peers": []}


def detect_private_tunnel_info(
    status_path: Path | None = None,
    external_info: dict[str, Any] | None = None,
) -> dict[str, Any]:
    """Unifica el estado del túnel privado embebido (tsnet-windows.exe) y Tailscale externo si existe."""
    emb = read_embedded_tsnet_status(status_path)
    emb_dns = str(emb.get("dns_name") or "").rstrip(".")
    emb_connected = bool(emb.get("connected", False)) and bool(emb_dns)
    emb_auth_url = str(emb.get("auth_url") or "").strip()
    emb_state = str(emb.get("state") or "").strip()
    emb_err = str(emb.get("last_error") or "").strip()

    if emb_connected:
        return {
            "mode": "embedded",
            "connected": True,
            "installed": True,
            "embedded_available": True,
            "dns_name": emb_dns,
            "self_ip": str(emb.get("self_ip") or ""),
            "user_login": str(emb.get("user_login") or ""),
            "auth_url": "",
            "state": emb_state or "Running",
            "last_error": emb_err,
            "peers": list(emb.get("peers") or []),
        }

    ext = external_info if external_info is not None else detect_tailscale_info()
    ext_dns = str(ext.get("dns_name") or "").rstrip(".")
    if ext.get("installed") and ext_dns:
        return {
            "mode": "external",
            "connected": True,
            "installed": True,
            "embedded_available": find_tsnet_windows_exe() is not None,
            "dns_name": ext_dns,
            "self_ip": str(ext.get("self_ip") or ""),
            "user_login": str(ext.get("user_login") or ""),
            "auth_url": "",
            "state": "Running",
            "last_error": "",
            "peers": list(ext.get("peers") or []),
        }

    if emb_auth_url or emb_state in ("NeedsLogin", "Starting"):
        return {
            "mode": "embedded",
            "connected": False,
            "installed": True,
            "embedded_available": True,
            "dns_name": emb_dns,
            "self_ip": str(emb.get("self_ip") or ""),
            "user_login": str(emb.get("user_login") or ""),
            "auth_url": emb_auth_url,
            "state": emb_state or "Starting",
            "last_error": emb_err,
            "peers": list(emb.get("peers") or []),
        }

    return {
        "mode": "none",
        "connected": False,
        "installed": bool(ext.get("installed", False)),
        "embedded_available": find_tsnet_windows_exe() is not None,
        "dns_name": "",
        "self_ip": "",
        "user_login": "",
        "auth_url": "",
        "state": "Stopped",
        "last_error": emb_err,
        "peers": [],
    }


def ensure_tailscale_serve_configured(port: int = 8765) -> tuple[bool, str]:
    exe = shutil.which("tailscale")
    if not exe:
        return False, "Tailscale externo no está instalado. Usa el túnel privado embebido."
    try:
        proc = subprocess.run(
            [exe, "serve", "--bg", "--https=443", f"http://127.0.0.1:{port}"],
            capture_output=True,
            text=True,
            timeout=10,
            creationflags=getattr(subprocess, "CREATE_NO_WINDOW", 0),
        )
        if proc.returncode == 0:
            return True, "Tailscale Serve HTTPS (privado) activado."
        return False, (proc.stderr or proc.stdout or "Error configurando Tailscale Serve").strip()
    except Exception as exc:
        return False, str(exc)


def create_qr_pairing_payload(
    cfg_path: Path,
    https_url: str,
    device_name: str = "Nexus IA Mobile",
    ttl_seconds: int = 300,
) -> dict[str, Any]:
    """Crea un código de aprovisionamiento de un solo uso (5 min) en SQLite y devuelve el payload QR."""
    cfg = load_json_config(cfg_path)
    db_path = resolve_db_path(cfg, cfg_path)
    raw_code = secrets.token_urlsafe(32)
    code_hash = hashlib.sha256(raw_code.encode("utf-8")).hexdigest()
    expires_at = (
        (datetime.now(timezone.utc) + timedelta(seconds=ttl_seconds))
        .isoformat(timespec="seconds")
        .replace("+00:00", "Z")
    )

    async def _store() -> None:
        db = BridgeDatabase(db_path)
        await db.initialize()
        await db.create_provisioning_code(
            code_hash=code_hash,
            device_name=device_name,
            allowed_transport="tailscale",
            expires_at=expires_at,
        )
        await db.record_audit(
            "device_provisioning_code_created",
            "ok",
            actor="windows-desktop-gui",
            resource_type="device",
            details={"device_name": device_name, "expires_at": expires_at, "via": "qr"},
        )
        await db.close()

    asyncio.run(_store())
    return {
        "v": 1,
        "url": https_url.rstrip("/"),
        "code": raw_code,
        "transport": "standalone",
        "expires_at": expires_at,
    }


def _find_nexus_icon_path() -> Path | None:
    candidates: list[Path] = []
    meipass = getattr(sys, "_MEIPASS", None)
    if meipass:
        candidates.append(Path(meipass) / "nexus_ia.ico")
    candidates.append(Path(sys.executable).parent / "nexus_ia.ico")
    candidates.append(Path(__file__).resolve().parents[2] / "installer" / "nexus_ia.ico")
    for ico in candidates:
        if ico.exists():
            return ico
    return None


def build_qr_pil_image(payload_text: str, size_px: int = 210, logo_path: Path | None = None) -> Any:
    """Genera una imagen PIL cuadrada del QR con corrección de error H (30%) y logo Nexus IA centrado."""
    import qrcode
    from PIL import Image, ImageDraw

    qr = qrcode.QRCode(
        version=None,
        error_correction=qrcode.constants.ERROR_CORRECT_H,
        box_size=8,
        border=3,
    )
    qr.add_data(payload_text)
    qr.make(fit=True)
    img = qr.make_image(fill_color="#0F172A", back_color="#FFFFFF").convert("RGBA")
    img = img.resize((size_px, size_px), Image.Resampling.NEAREST)

    ico = logo_path or _find_nexus_icon_path()
    if ico and ico.exists():
        try:
            logo = Image.open(ico).convert("RGBA")
            logo_side = max(24, int(size_px * 0.20))
            pad_side = int(logo_side * 1.24)
            logo = logo.resize((logo_side, logo_side), Image.Resampling.LANCZOS)

            pad_x0 = (size_px - pad_side) // 2
            pad_y0 = (size_px - pad_side) // 2
            draw = ImageDraw.Draw(img)
            draw.rounded_rectangle(
                [pad_x0, pad_y0, pad_x0 + pad_side, pad_y0 + pad_side],
                radius=max(6, pad_side // 5),
                fill=(255, 255, 255, 255),
            )
            lx = (size_px - logo_side) // 2
            ly = (size_px - logo_side) // 2
            img.alpha_composite(logo, (lx, ly))
        except Exception:
            pass

    return img.convert("RGB")


def build_qr_photo_image(payload_text: str, size_px: int = 210) -> Any:
    from PIL import ImageTk

    return ImageTk.PhotoImage(build_qr_pil_image(payload_text, size_px=size_px))


def fetch_recent_mobile_activity(cfg_path: Path, limit: int = 8) -> list[dict[str, Any]]:
    """Lee en modo seguro los últimos trabajos realizados desde Nexus IA Mobile y su resumen final."""
    try:
        cfg = load_json_config(cfg_path)
        db_path = resolve_db_path(cfg, cfg_path)
        if not db_path.exists():
            return []
        con = sqlite3.connect(f"file:{db_path}?mode=ro", uri=True, timeout=2.0)
        con.row_factory = sqlite3.Row
        try:
            tables = {r[0] for r in con.execute("SELECT name FROM sqlite_master WHERE type='table'").fetchall()}
            if "jobs" not in tables:
                return []
            rows = con.execute(
                """
                SELECT j.id, j.project_id, j.conversation_id, j.status, j.created_at, j.finished_at,
                       j.error_message, c.title AS conv_title
                FROM jobs j
                LEFT JOIN conversations c ON c.id = j.conversation_id
                ORDER BY j.created_at DESC
                LIMIT ?
                """,
                (limit,),
            ).fetchall()
            items: list[dict[str, Any]] = []
            has_messages = "messages" in tables
            for r in rows:
                conv_id = r["conversation_id"]
                prompt_text = ""
                summary_text = ""
                if has_messages and conv_id:
                    u_row = con.execute(
                        "SELECT content FROM messages WHERE conversation_id = ? AND role = 'user' ORDER BY id DESC LIMIT 1",
                        (conv_id,),
                    ).fetchone()
                    a_row = con.execute(
                        "SELECT content FROM messages WHERE conversation_id = ? AND role = 'assistant' ORDER BY id DESC LIMIT 1",
                        (conv_id,),
                    ).fetchone()
                    if u_row and u_row["content"]:
                        prompt_text = str(u_row["content"]).strip()
                    if a_row and a_row["content"]:
                        summary_text = str(a_row["content"]).strip()
                items.append(
                    {
                        "id": str(r["id"]),
                        "project_id": str(r["project_id"] or "proyecto"),
                        "conv_title": str(r["conv_title"] or ""),
                        "status": str(r["status"] or ""),
                        "created_at": str(r["created_at"] or ""),
                        "finished_at": str(r["finished_at"] or ""),
                        "error_message": str(r["error_message"] or ""),
                        "prompt": prompt_text,
                        "summary": summary_text,
                    }
                )
            return items
        finally:
            con.close()
    except Exception:
        return []


def format_mobile_summary_for_clipboard(item: dict[str, Any]) -> str:
    """Genera un resumen limpio listo para pegar en Antigravity Desktop."""
    proj = item.get("project_id") or "Proyecto"
    when = item.get("finished_at") or item.get("created_at") or ""
    status = item.get("status") or ""
    prompt = (item.get("prompt") or "").strip()
    summary = (item.get("summary") or item.get("error_message") or "").strip()
    if len(summary) > 1200:
        summary = summary[:1197].rstrip() + "…"
    lines = [
        f"Resumen del último trabajo realizado desde Nexus IA Mobile ({proj} · {status} · {when}):",
    ]
    if prompt:
        lines.append(f"- Instrucción enviada: {prompt}")
    if summary:
        lines.append(f"- Resultado:\n{summary}")
    return "\n".join(lines)


class NexusDesktopApp:
    """Interfaz gráfica principal de Nexus IA para Windows 11 (Asistente 4 pasos + Panel avanzado)."""

    def __init__(self, start_minimized: bool = False) -> None:
        self.cfg_path = resolve_config_path()
        self.cfg = load_json_config(self.cfg_path)
        self.bridge_server_thread: threading.Thread | None = None
        self.embedded_tsnet_proc: subprocess.Popen[Any] | None = None
        self.qr_photo_ref: Any = None
        self.ts_info: dict[str, Any] = {}
        self.agy_ok: bool = False
        self.agy_ver: str = ""
        self.bridge_running: bool = False
        self._opened_auth_url: str = ""
        self._current_view: str = "wizard"
        self._wizard_step: int = 1
        self._poll_job: str | None = None
        self._tray_icon: Any = None
        self._last_seen_job_id: str = ""
        self._has_unread_mobile_job: bool = False

        self.root = tk.Tk()
        self.root.title(f"Nexus IA para Windows v{__version__}")
        self.root.geometry("680x840")
        self.root.minsize(680, 780)
        self.root.configure(bg="#0B1020")
        self.root.resizable(False, True)
        self._last_qr_payload_json: str = ""
        self._qr_popup_photo_ref: Any = None
        self._apply_window_icon()

        self._configure_styles()
        self._build_shell()
        self._refresh_data()
        initial_jobs = fetch_recent_mobile_activity(self.cfg_path, limit=1)
        if initial_jobs:
            self._last_seen_job_id = initial_jobs[0]["id"]

        # Si aún no hay ningún móvil autorizado, abrir directamente el asistente guiado de 4 pasos
        if not (self.cfg.get("allowed_client_ips") or []):
            self.show_wizard(1)
        else:
            self.show_advanced_panel()

        self._start_tray_icon()
        if start_minimized:
            if not self.bridge_running:
                self._start_bridge_silent()
            self.root.withdraw()

        threading.Thread(target=self._check_updates_async, daemon=True).start()
        self._schedule_poll()

    def _find_icon_path(self) -> Path | None:
        return _find_nexus_icon_path()

    def _apply_window_icon(self) -> None:
        ico = self._find_icon_path()
        if ico:
            try:
                self.root.iconbitmap(str(ico))
            except Exception:
                pass

    def _start_tray_icon(self) -> None:
        """Inicia el icono persistente en la bandeja del sistema de Windows (junto al reloj)."""
        try:
            import pystray
            from PIL import Image

            ico_path = self._find_icon_path()
            if ico_path and ico_path.exists():
                img = Image.open(ico_path).convert("RGBA")
            else:
                img = Image.new("RGBA", (64, 64), (124, 58, 237, 255))

            menu = pystray.Menu(
                pystray.MenuItem("Abrir Nexus IA", lambda _icon, _item: self.root.after(0, self._restore_from_tray), default=True),
                pystray.MenuItem("Actividad desde el móvil", lambda _icon, _item: self.root.after(0, self._open_mobile_activity_from_tray)),
                pystray.Menu.SEPARATOR,
                pystray.MenuItem("Salir", lambda _icon, _item: self.root.after(0, self._quit_app)),
            )
            self._tray_icon = pystray.Icon("NexusIA", img, f"Nexus IA v{__version__} · Activo", menu)
            self.root.protocol("WM_DELETE_WINDOW", self._minimize_to_tray)
            threading.Thread(target=self._tray_icon.run, daemon=True).start()
        except Exception:
            self._tray_icon = None

    def _minimize_to_tray(self) -> None:
        if self._tray_icon is not None:
            self.root.withdraw()
        else:
            self._quit_app()

    def _restore_from_tray(self) -> None:
        self.root.deiconify()
        self.root.lift()
        self.root.focus_force()

    def _open_mobile_activity_from_tray(self) -> None:
        self._has_unread_mobile_job = False
        if self._tray_icon is not None:
            try:
                self._tray_icon.title = f"Nexus IA v{__version__} · Activo"
            except Exception:
                pass
        self._restore_from_tray()
        self.show_mobile_activity_panel()

    def _quit_app(self) -> None:
        if self._tray_icon is not None:
            try:
                self._tray_icon.stop()
            except Exception:
                pass
            self._tray_icon = None
        try:
            self.root.destroy()
        except Exception:
            pass

    def _configure_styles(self) -> None:
        style = ttk.Style()
        style.theme_use("clam")
        style.configure("Dark.TFrame", background="#0B1020")
        style.configure("Card.TFrame", background="#131B31")
        style.configure("Title.TLabel", background="#0B1020", foreground="#F8FAFC", font=("Segoe UI", 16, "bold"))
        style.configure("Sub.TLabel", background="#0B1020", foreground="#38BDF8", font=("Segoe UI", 10))
        style.configure("Step.TLabel", background="#131B31", foreground="#38BDF8", font=("Segoe UI", 10, "bold"))
        style.configure("CardTitle.TLabel", background="#131B31", foreground="#C4B5FD", font=("Segoe UI", 11, "bold"))
        style.configure("Body.TLabel", background="#131B31", foreground="#E2E8F0", font=("Segoe UI", 9))
        style.configure("Muted.TLabel", background="#131B31", foreground="#94A3B8", font=("Segoe UI", 9))
        style.configure("Ok.TLabel", background="#131B31", foreground="#34D399", font=("Segoe UI", 10, "bold"))

    def _build_shell(self) -> None:
        self.main = ttk.Frame(self.root, style="Dark.TFrame", padding=16)
        self.main.pack(fill=tk.BOTH, expand=True)

        header = ttk.Frame(self.main, style="Dark.TFrame")
        header.pack(fill=tk.X)
        left_h = ttk.Frame(header, style="Dark.TFrame")
        left_h.pack(side=tk.LEFT, fill=tk.X, expand=True)
        ttk.Label(left_h, text=f"Nexus IA · Windows 11 (v{__version__})", style="Title.TLabel").pack(anchor="w")
        ttk.Label(left_h, text="Tu inteligencia artificial, siempre contigo.", style="Sub.TLabel").pack(anchor="w", pady=(0, 8))

        header_btns = ttk.Frame(header, style="Dark.TFrame")
        header_btns.pack(side=tk.RIGHT, anchor="ne", pady=4)

        self.activity_btn = tk.Button(
            header_btns,
            text="Actividad móvil",
            bg="#1E293B",
            fg="#38BDF8",
            font=("Segoe UI", 9, "bold"),
            relief="flat",
            padx=10,
            pady=5,
            command=self.show_mobile_activity_panel,
        )
        self.activity_btn.pack(side=tk.LEFT, padx=(0, 6))

        self.mode_switch_btn = tk.Button(
            header_btns,
            text="Asistente paso a paso",
            bg="#1E293B",
            fg="#C4B5FD",
            font=("Segoe UI", 9, "bold"),
            relief="flat",
            padx=10,
            pady=5,
            command=self._toggle_view_mode,
        )
        self.mode_switch_btn.pack(side=tk.LEFT)

        self.update_btn = tk.Button(
            self.main,
            bg="#F59E0B",
            fg="#0B1020",
            font=("Segoe UI", 9, "bold"),
            relief="flat",
            padx=10,
            pady=6,
        )

        self.content = ttk.Frame(self.main, style="Dark.TFrame")
        self.content.pack(fill=tk.BOTH, expand=True)

        self.status_bar = ttk.Label(self.main, text="", style="Sub.TLabel")
        self.status_bar.pack(anchor="w", pady=(6, 0))

    def _toggle_view_mode(self) -> None:
        if self._current_view in ("wizard", "activity"):
            self.show_advanced_panel()
        else:
            self.show_wizard(1)

    def _clear_content(self) -> None:
        for w in self.content.winfo_children():
            w.destroy()

    def _refresh_data(self) -> None:
        self.cfg = load_json_config(self.cfg_path)
        self.agy_ok, self.agy_ver = detect_agy_installed()
        self.ts_info = detect_private_tunnel_info()
        u = self.ts_info.get("user_login") or ""
        if u and not self.cfg.get("allowed_tailscale_users"):
            self.cfg["allowed_tailscale_users"] = [u]
            save_json_config(self.cfg_path, self.cfg)
        port = int(self.cfg.get("port") or 8765)
        self.bridge_running = is_port_open("127.0.0.1", port)

        auth_url = str(self.ts_info.get("auth_url") or "").strip()
        if auth_url and auth_url != self._opened_auth_url:
            self._opened_auth_url = auth_url
            webbrowser.open(auth_url)

    def _schedule_poll(self) -> None:
        def _tick() -> None:
            try:
                prev_conn = bool(self.ts_info.get("connected", False))
                prev_peers = len(self.ts_info.get("peers") or [])
                prev_bridge = self.bridge_running
                self._refresh_data()
                changed = (
                    bool(self.ts_info.get("connected", False)) != prev_conn
                    or len(self.ts_info.get("peers") or []) != prev_peers
                    or self.bridge_running != prev_bridge
                )
                if changed:
                    if self._current_view == "wizard":
                        self._update_wizard_labels()
                    elif self._current_view == "advanced":
                        self._update_advanced_labels()

                # Detectar nuevos trabajos finalizados desde Nexus IA Mobile
                latest = fetch_recent_mobile_activity(self.cfg_path, limit=1)
                if latest:
                    top = latest[0]
                    if top["id"] != self._last_seen_job_id and top["status"] in ("completed", "failed", "cancelled"):
                        self._last_seen_job_id = top["id"]
                        self._has_unread_mobile_job = True
                        if self._tray_icon is not None:
                            try:
                                self._tray_icon.title = f"Nexus IA · Nuevo resumen móvil ({top['project_id']})"
                            except Exception:
                                pass
                        self.activity_btn.configure(text="● Actividad móvil", fg="#34D399")
                        if self._current_view == "activity":
                            self.show_mobile_activity_panel()
            except Exception:
                pass
            self._poll_job = self.root.after(2500, _tick)

        self._poll_job = self.root.after(2500, _tick)

    # ── Actualizaciones automáticas nativas ─────────────────────────────────
    def _check_updates_async(self) -> None:
        info = check_github_windows_update(__version__)
        if info:
            latest, url = info
            self.root.after(0, lambda: self._show_update_banner(latest, url))

    def _show_update_banner(self, latest: str, url: str) -> None:
        self.update_btn.configure(
            text=f"Nueva versión v{latest} disponible · Actualizar ahora",
            command=lambda: self._download_and_install_update(latest, url),
        )
        self.update_btn.pack(fill=tk.X, pady=(0, 8), before=self.content)

    def _download_and_install_update(self, latest: str, url: str) -> None:
        if not url.startswith("https://") or not url.lower().endswith(".exe"):
            webbrowser.open(url)
            return
        self.update_btn.configure(state=tk.DISABLED, text=f"Descargando Nexus IA v{latest}…")

        def _worker() -> None:
            try:
                import tempfile

                dest = Path(tempfile.gettempdir()) / f"NexusIA-Setup-v{latest}-Windows.exe"
                req = urllib.request.Request(url, headers={"User-Agent": f"NexusIA-Windows/{__version__}"})
                with urllib.request.urlopen(req, timeout=60) as resp, dest.open("wb") as out:
                    total = int(resp.headers.get("Content-Length") or 0)
                    done = 0
                    while True:
                        chunk = resp.read(32768)
                        if not chunk:
                            break
                        out.write(chunk)
                        done += len(chunk)
                        if total > 0:
                            pct = min(100, int(done * 100 / total))
                            self.root.after(0, lambda p=pct: self.update_btn.configure(text=f"Descargando v{latest} ({p}%)…"))
                subprocess.Popen([str(dest)])
                self.root.after(0, self.root.destroy)
            except Exception as exc:
                self.root.after(0, lambda: self.update_btn.configure(state=tk.NORMAL, text=f"Reintentar actualización v{latest}"))
                self.root.after(0, lambda e=str(exc): messagebox.showerror("Actualización", f"No se pudo descargar: {e}"))

        threading.Thread(target=_worker, daemon=True).start()

    # ── Asistente guiado de 4 pasos ─────────────────────────────────────────
    def show_wizard(self, step: int) -> None:
        self._current_view = "wizard"
        self._wizard_step = max(1, min(4, step))
        self.mode_switch_btn.configure(text="Abrir panel avanzado")
        self._clear_content()
        self._refresh_data()

        card = ttk.Frame(self.content, style="Card.TFrame", padding=18)
        card.pack(fill=tk.BOTH, expand=True, pady=6)

        ttk.Label(card, text=f"Asistente de configuración · Paso {self._wizard_step} de 4", style="Step.TLabel").pack(anchor="w")

        if self._wizard_step == 1:
            self._build_wizard_step_1(card)
        elif self._wizard_step == 2:
            self._build_wizard_step_2(card)
        elif self._wizard_step == 3:
            self._build_wizard_step_3(card)
        else:
            self._build_wizard_step_4(card)

    def _tunnel_status_text(self) -> str:
        dns = self.ts_info.get("dns_name") or ""
        mode = self.ts_info.get("mode") or "none"
        if self.ts_info.get("connected") and dns:
            label = "túnel privado embebido" if mode == "embedded" else "Tailscale detectado"
            return f"Túnel HTTPS privado ({label}): ✓ https://{dns}"
        if self.ts_info.get("auth_url"):
            return "Túnel privado embebido: Esperando inicio de sesión en el navegador…"
        if mode == "embedded":
            return f"Túnel privado embebido: {self.ts_info.get('state') or 'Iniciando…'}"
        return "Túnel HTTPS privado: Sin conectar (pulsa «Conectar túnel privado»)"

    def _build_wizard_step_1(self, card: ttk.Frame) -> None:
        ttk.Label(card, text="1. Preparar tu ordenador Windows 11", style="CardTitle.TLabel").pack(anchor="w", pady=(6, 4))
        ttk.Label(
            card,
            text="No necesitas instalar ninguna VPN ni abrir puertos del router. Nexus IA incluye su propio túnel cifrado privado.",
            style="Muted.TLabel",
            wraplength=600,
        ).pack(anchor="w", pady=(0, 12))

        self.w_lbl_agy = ttk.Label(card, text="", style="Body.TLabel")
        self.w_lbl_agy.pack(anchor="w", pady=4)
        self.w_lbl_ts = ttk.Label(card, text="", style="Body.TLabel", wraplength=600)
        self.w_lbl_ts.pack(anchor="w", pady=4)
        self.w_lbl_bridge = ttk.Label(card, text="", style="Body.TLabel")
        self.w_lbl_bridge.pack(anchor="w", pady=4)

        actions = ttk.Frame(card, style="Card.TFrame")
        actions.pack(fill=tk.X, pady=(16, 8))
        tk.Button(
            actions,
            text="Conectar túnel privado embebido",
            bg="#0284C7",
            fg="white",
            font=("Segoe UI", 9, "bold"),
            relief="flat",
            padx=12,
            pady=7,
            command=self.start_embedded_tunnel,
        ).pack(side=tk.LEFT, padx=(0, 8))
        tk.Button(
            actions,
            text="Iniciar Bridge",
            bg="#7C3AED",
            fg="white",
            font=("Segoe UI", 9, "bold"),
            relief="flat",
            padx=12,
            pady=7,
            command=self.start_bridge,
        ).pack(side=tk.LEFT, padx=(0, 8))
        tk.Button(
            actions,
            text="Comprobar",
            bg="#1E293B",
            fg="#38BDF8",
            relief="flat",
            padx=10,
            pady=7,
            command=self.refresh_status,
        ).pack(side=tk.RIGHT)

        # Arrancar Bridge automáticamente en el Paso 1 si no está corriendo
        if not self.bridge_running:
            self._start_bridge_silent()

        self._update_wizard_labels()

        nav = ttk.Frame(card, style="Card.TFrame")
        nav.pack(side=tk.BOTTOM, fill=tk.X, pady=(16, 0))
        tk.Button(
            nav,
            text="Siguiente: carpeta de proyectos →",
            bg="#7C3AED",
            fg="white",
            font=("Segoe UI", 10, "bold"),
            relief="flat",
            padx=14,
            pady=8,
            command=lambda: self.show_wizard(2),
        ).pack(side=tk.RIGHT)

    def _build_wizard_step_2(self, card: ttk.Frame) -> None:
        ttk.Label(card, text="2. Elegir carpeta de proyectos", style="CardTitle.TLabel").pack(anchor="w", pady=(6, 4))
        ttk.Label(
            card,
            text="Nexus IA detectará automáticamente todos los proyectos dentro de esta carpeta. Ningún archivo sale fuera de tu red privada.",
            style="Muted.TLabel",
            wraplength=600,
        ).pack(anchor="w", pady=(0, 12))

        self.w_lbl_roots = ttk.Label(card, text="", style="Ok.TLabel", wraplength=600)
        self.w_lbl_roots.pack(anchor="w", pady=8)

        tk.Button(
            card,
            text="Elegir o añadir carpeta de proyectos…",
            bg="#334155",
            fg="white",
            font=("Segoe UI", 9, "bold"),
            relief="flat",
            padx=12,
            pady=7,
            command=self.choose_project_root,
        ).pack(anchor="w", pady=8)

        self._update_wizard_labels()

        nav = ttk.Frame(card, style="Card.TFrame")
        nav.pack(side=tk.BOTTOM, fill=tk.X, pady=(16, 0))
        tk.Button(
            nav,
            text="← Atrás",
            bg="#1E293B",
            fg="#E2E8F0",
            relief="flat",
            padx=12,
            pady=8,
            command=lambda: self.show_wizard(1),
        ).pack(side=tk.LEFT)
        tk.Button(
            nav,
            text="Siguiente: vincular móvil (QR) →",
            bg="#7C3AED",
            fg="white",
            font=("Segoe UI", 10, "bold"),
            relief="flat",
            padx=14,
            pady=8,
            command=lambda: self.show_wizard(3),
        ).pack(side=tk.RIGHT)

    def _build_wizard_step_3(self, card: ttk.Frame) -> None:
        ttk.Label(card, text="3. Vincular tu móvil Android (QR automático)", style="CardTitle.TLabel").pack(anchor="w", pady=(6, 4))
        ttk.Label(
            card,
            text="1. Abre Nexus IA en tu móvil → Ajustes → Escanear código QR.\n2. Selecciona tu móvil en la lista de abajo y pulsa «Autorizar móvil».",
            style="Muted.TLabel",
            wraplength=600,
        ).pack(anchor="w", pady=(0, 8))

        self.lbl_qr_info = ttk.Label(card, text="", style="Body.TLabel")
        self.lbl_qr_info.pack(anchor="w")

        self.qr_label = tk.Label(card, bg="#131B31", fg="#94A3B8", text="Generando código QR…")
        self.qr_label.pack(pady=8)

        self.lbl_ips = ttk.Label(card, text="", style="Body.TLabel")
        self.lbl_ips.pack(anchor="w", pady=(4, 4))

        peer_row = ttk.Frame(card, style="Card.TFrame")
        peer_row.pack(fill=tk.X, pady=4)
        self.peer_var = tk.StringVar(value="")
        self.peer_combo = ttk.Combobox(peer_row, textvariable=self.peer_var, state="readonly", width=44)
        self.peer_combo.pack(side=tk.LEFT, padx=(0, 8))
        tk.Button(
            peer_row,
            text="Autorizar móvil",
            bg="#059669",
            fg="white",
            font=("Segoe UI", 9, "bold"),
            relief="flat",
            padx=10,
            pady=5,
            command=self.authorize_selected_peer,
        ).pack(side=tk.LEFT, padx=(0, 6))
        tk.Button(
            peer_row,
            text="Regenerar QR",
            bg="#1E293B",
            fg="#38BDF8",
            relief="flat",
            padx=8,
            pady=5,
            command=lambda: self.generate_qr(silent=False),
        ).pack(side=tk.LEFT)

        self._update_wizard_labels()
        # Generar QR automáticamente al entrar al Paso 3
        self.generate_qr(silent=True)

        nav = ttk.Frame(card, style="Card.TFrame")
        nav.pack(side=tk.BOTTOM, fill=tk.X, pady=(10, 0))
        tk.Button(
            nav,
            text="← Atrás",
            bg="#1E293B",
            fg="#E2E8F0",
            relief="flat",
            padx=12,
            pady=8,
            command=lambda: self.show_wizard(2),
        ).pack(side=tk.LEFT)
        tk.Button(
            nav,
            text="Finalizar →",
            bg="#059669",
            fg="white",
            font=("Segoe UI", 10, "bold"),
            relief="flat",
            padx=14,
            pady=8,
            command=lambda: self.show_wizard(4),
        ).pack(side=tk.RIGHT)

    def _build_wizard_step_4(self, card: ttk.Frame) -> None:
        ttk.Label(card, text="4. ¡Todo listo para usar Nexus IA!", style="Ok.TLabel").pack(anchor="w", pady=(8, 6))
        dns = self.ts_info.get("dns_name") or "Sin detectar"
        ips = ", ".join(self.cfg.get("allowed_client_ips") or []) or "Ninguna todavía"
        roots = ", ".join(self.cfg.get("authorized_roots") or []) or "Ninguna"
        summary = (
            f"• Dirección privada HTTPS: https://{dns}\n"
            f"• Nexus IA Bridge: {'En ejecución' if self.bridge_running else 'Detenido'}\n"
            f"• Carpeta de proyectos: {roots}\n"
            f"• Móviles autorizados: {ips}\n\n"
            "Ya puedes controlar tus proyectos de Google Antigravity desde tu móvil por texto o por voz."
        )
        ttk.Label(card, text=summary, style="Body.TLabel", wraplength=600, justify=tk.LEFT).pack(anchor="w", pady=10)

        tk.Button(
            card,
            text="Activar inicio automático al encender Windows",
            bg="#0284C7",
            fg="white",
            font=("Segoe UI", 9, "bold"),
            relief="flat",
            padx=12,
            pady=7,
            command=self.install_autostart,
        ).pack(anchor="w", pady=8)

        nav = ttk.Frame(card, style="Card.TFrame")
        nav.pack(side=tk.BOTTOM, fill=tk.X, pady=(16, 0))
        tk.Button(
            nav,
            text="Abrir panel avanzado",
            bg="#1E293B",
            fg="#C4B5FD",
            relief="flat",
            padx=12,
            pady=8,
            command=self.show_advanced_panel,
        ).pack(side=tk.LEFT)
        tk.Button(
            nav,
            text="Cerrar ventana",
            bg="#7C3AED",
            fg="white",
            font=("Segoe UI", 10, "bold"),
            relief="flat",
            padx=14,
            pady=8,
            command=self.root.destroy,
        ).pack(side=tk.RIGHT)

    def _update_wizard_labels(self) -> None:
        if self._wizard_step == 1 and hasattr(self, "w_lbl_agy"):
            self.w_lbl_agy.configure(text=f"Google Antigravity: {'✓ ' + self.agy_ver if self.agy_ok else '✗ ' + self.agy_ver}")
            self.w_lbl_ts.configure(text=self._tunnel_status_text())
            port = int(self.cfg.get("port") or 8765)
            self.w_lbl_bridge.configure(
                text=f"Nexus IA Bridge (127.0.0.1:{port}): {'✓ En ejecución' if self.bridge_running else 'Detenido'}"
            )
        elif self._wizard_step == 2 and hasattr(self, "w_lbl_roots"):
            roots = self.cfg.get("authorized_roots") or []
            self.w_lbl_roots.configure(text="\n".join(roots) if roots else "Ninguna carpeta configurada")
        elif self._wizard_step == 3 and hasattr(self, "lbl_ips"):
            self._populate_peers_and_ips()

    # ── Panel avanzado ──────────────────────────────────────────────────────
    def show_advanced_panel(self) -> None:
        self._current_view = "advanced"
        self.mode_switch_btn.configure(text="Asistente paso a paso")
        self._clear_content()
        self._refresh_data()

        # 1. Tarjeta de estado
        card_status = ttk.Frame(self.content, style="Card.TFrame", padding=12)
        card_status.pack(fill=tk.X, pady=6)
        ttk.Label(card_status, text="1. Estado del sistema", style="CardTitle.TLabel").pack(anchor="w")
        self.lbl_agy = ttk.Label(card_status, text="", style="Body.TLabel")
        self.lbl_agy.pack(anchor="w", pady=2)
        self.lbl_ts = ttk.Label(card_status, text="", style="Body.TLabel", wraplength=600)
        self.lbl_ts.pack(anchor="w", pady=2)
        self.lbl_bridge = ttk.Label(card_status, text="", style="Body.TLabel")
        self.lbl_bridge.pack(anchor="w", pady=2)

        btn_row = ttk.Frame(card_status, style="Card.TFrame")
        btn_row.pack(fill=tk.X, pady=(8, 0))
        tk.Button(btn_row, text="Iniciar Bridge", bg="#7C3AED", fg="white", relief="flat", padx=10, pady=5, command=self.start_bridge).pack(side=tk.LEFT, padx=(0, 6))
        tk.Button(btn_row, text="Conectar túnel embebido", bg="#0284C7", fg="white", relief="flat", padx=10, pady=5, command=self.start_embedded_tunnel).pack(side=tk.LEFT, padx=(0, 6))
        tk.Button(btn_row, text="Inicio automático Windows", bg="#1E293B", fg="#E2E8F0", relief="flat", padx=10, pady=5, command=self.install_autostart).pack(side=tk.LEFT, padx=(0, 6))
        tk.Button(btn_row, text="Actualizar", bg="#1E293B", fg="#38BDF8", relief="flat", padx=10, pady=5, command=self.refresh_status).pack(side=tk.RIGHT)

        # 2. Carpeta de proyectos
        card_proj = ttk.Frame(self.content, style="Card.TFrame", padding=12)
        card_proj.pack(fill=tk.X, pady=6)
        ttk.Label(card_proj, text="2. Carpeta de proyectos autorizada", style="CardTitle.TLabel").pack(anchor="w")
        self.lbl_roots = ttk.Label(card_proj, text="—", style="Body.TLabel", wraplength=600)
        self.lbl_roots.pack(anchor="w", pady=4)
        tk.Button(card_proj, text="Elegir carpeta de proyectos…", bg="#334155", fg="white", relief="flat", padx=10, pady=5, command=self.choose_project_root).pack(anchor="w")

        # 3. Vincular móvil por QR y autorizar nodo
        card_pair = ttk.Frame(self.content, style="Card.TFrame", padding=12)
        card_pair.pack(fill=tk.BOTH, expand=True, pady=6)
        ttk.Label(card_pair, text="3. Vincular Nexus IA Mobile (Código QR · 5 min)", style="CardTitle.TLabel").pack(anchor="w")
        self.lbl_ips = ttk.Label(card_pair, text="IPs móviles autorizadas: —", style="Body.TLabel")
        self.lbl_ips.pack(anchor="w", pady=2)

        peer_row = ttk.Frame(card_pair, style="Card.TFrame")
        peer_row.pack(fill=tk.X, pady=4)
        self.peer_var = tk.StringVar(value="")
        self.peer_combo = ttk.Combobox(peer_row, textvariable=self.peer_var, state="readonly", width=46)
        self.peer_combo.pack(side=tk.LEFT, padx=(0, 8))
        tk.Button(peer_row, text="Autorizar móvil", bg="#059669", fg="white", relief="flat", padx=10, pady=4, command=self.authorize_selected_peer).pack(side=tk.LEFT)

        qr_actions = ttk.Frame(card_pair, style="Card.TFrame")
        qr_actions.pack(fill=tk.X, pady=(6, 6))
        tk.Button(qr_actions, text="Generar código QR de emparejamiento", bg="#7C3AED", fg="white", font=("Segoe UI", 9, "bold"), relief="flat", padx=12, pady=6, command=lambda: self.generate_qr(silent=False)).pack(side=tk.LEFT)
        tk.Button(qr_actions, text="Ampliar QR", bg="#1E293B", fg="#38BDF8", font=("Segoe UI", 9, "bold"), relief="flat", padx=10, pady=6, command=self.open_large_qr_popup).pack(side=tk.LEFT, padx=(8, 0))
        self.lbl_qr_info = ttk.Label(qr_actions, text="", style="Body.TLabel")
        self.lbl_qr_info.pack(side=tk.LEFT, padx=10)

        self.qr_label = tk.Label(card_pair, bg="#131B31", fg="#94A3B8", text="Pulsa «Generar código QR» y escanéalo desde Nexus IA Mobile.", cursor="hand2")
        self.qr_label.pack(pady=6)
        self.qr_label.bind("<Button-1>", lambda _e: self.open_large_qr_popup())

        self._update_advanced_labels()

    # ── Panel de actividad reciente desde Nexus IA Mobile ───────────────────
    def show_mobile_activity_panel(self) -> None:
        self._current_view = "activity"
        self._has_unread_mobile_job = False
        self.activity_btn.configure(text="Actividad móvil", fg="#38BDF8")
        self.mode_switch_btn.configure(text="Panel principal")
        if self._tray_icon is not None:
            try:
                self._tray_icon.title = f"Nexus IA v{__version__} · Activo"
            except Exception:
                pass
        self._clear_content()

        top_bar = ttk.Frame(self.content, style="Dark.TFrame")
        top_bar.pack(fill=tk.X, pady=(4, 8))
        ttk.Label(
            top_bar,
            text="Últimos trabajos realizados desde Nexus IA Mobile",
            style="Step.TLabel",
        ).pack(side=tk.LEFT)
        tk.Button(
            top_bar,
            text="Actualizar lista",
            bg="#1E293B",
            fg="#38BDF8",
            relief="flat",
            padx=10,
            pady=4,
            command=self.show_mobile_activity_panel,
        ).pack(side=tk.RIGHT)

        items = fetch_recent_mobile_activity(self.cfg_path, limit=8)
        if not items:
            empty_card = ttk.Frame(self.content, style="Card.TFrame", padding=18)
            empty_card.pack(fill=tk.X, pady=8)
            ttk.Label(
                empty_card,
                text="Todavía no hay trabajos registrados desde Nexus IA Mobile.\nCuando envíes una instrucción desde tu teléfono, aquí verás el resumen al volver al PC.",
                style="Muted.TLabel",
                wraplength=600,
            ).pack(anchor="w")
            return

        canvas = tk.Canvas(self.content, bg="#0B1020", highlightthickness=0)
        scrollbar = ttk.Scrollbar(self.content, orient="vertical", command=canvas.yview)
        scroll_frame = ttk.Frame(canvas, style="Dark.TFrame")
        scroll_frame.bind("<Configure>", lambda _e: canvas.configure(scrollregion=canvas.bbox("all")))
        canvas.create_window((0, 0), window=scroll_frame, anchor="nw", width=626)
        canvas.configure(yscrollcommand=scrollbar.set)
        canvas.pack(side=tk.LEFT, fill=tk.BOTH, expand=True)
        scrollbar.pack(side=tk.RIGHT, fill=tk.Y)

        for item in items:
            card = ttk.Frame(scroll_frame, style="Card.TFrame", padding=12)
            card.pack(fill=tk.X, pady=5)

            status_raw = item["status"]
            status_icon = "✓" if status_raw == "completed" else ("✗" if status_raw == "failed" else "⏳")
            when = (item["finished_at"] or item["created_at"] or "").replace("T", " ").replace("Z", "")
            header_row = ttk.Frame(card, style="Card.TFrame")
            header_row.pack(fill=tk.X)
            ttk.Label(
                header_row,
                text=f"{status_icon} {item['project_id']}  ·  {when}",
                style="CardTitle.TLabel",
            ).pack(side=tk.LEFT)
            tk.Button(
                header_row,
                text="Copiar resumen",
                bg="#334155",
                fg="white",
                font=("Segoe UI", 8, "bold"),
                relief="flat",
                padx=8,
                pady=3,
                command=lambda it=item: self._copy_mobile_summary(it),
            ).pack(side=tk.RIGHT)

            if item["prompt"]:
                prompt_preview = item["prompt"] if len(item["prompt"]) <= 180 else item["prompt"][:177] + "…"
                ttk.Label(
                    card,
                    text=f"Pedido desde móvil: {prompt_preview}",
                    style="Body.TLabel",
                    wraplength=590,
                ).pack(anchor="w", pady=(6, 2))

            summary_raw = item["summary"] or item["error_message"] or "(Sin resumen textual)"
            summary_preview = summary_raw if len(summary_raw) <= 360 else summary_raw[:357] + "…"
            ttk.Label(
                card,
                text=summary_preview,
                style="Muted.TLabel",
                wraplength=590,
                justify=tk.LEFT,
            ).pack(anchor="w", pady=(2, 0))

    def _copy_mobile_summary(self, item: dict[str, Any]) -> None:
        text = format_mobile_summary_for_clipboard(item)
        self.root.clipboard_clear()
        self.root.clipboard_append(text)
        self.status_bar.configure(text=f"Resumen de {item['project_id']} copiado al portapapeles (listo para pegar en Antigravity Desktop).")

    def _populate_peers_and_ips(self) -> None:
        ips = self.cfg.get("allowed_client_ips") or []
        self.lbl_ips.configure(text="IPs móviles autorizadas: " + (", ".join(ips) if ips else "Ninguna todavía"))
        peers = self.ts_info.get("peers") or []
        peer_labels = [
            f"{p['ip']}  ({p['hostname']} · {p['os']}{' · online' if p['online'] else ''})"
            for p in peers
        ]
        self.peer_combo["values"] = peer_labels
        if peer_labels and not self.peer_var.get():
            self.peer_var.set(peer_labels[0])

    def _update_advanced_labels(self) -> None:
        if not hasattr(self, "lbl_agy"):
            return
        self.lbl_agy.configure(text=f"Google Antigravity: {'✓ ' + self.agy_ver if self.agy_ok else '✗ ' + self.agy_ver}")
        self.lbl_ts.configure(text=self._tunnel_status_text())
        port = int(self.cfg.get("port") or 8765)
        self.lbl_bridge.configure(
            text=f"Nexus IA Bridge (127.0.0.1:{port}): {'✓ En ejecución' if self.bridge_running else 'Detenido'}"
        )
        roots = self.cfg.get("authorized_roots") or []
        self.lbl_roots.configure(text=", ".join(roots) if roots else "Ninguna carpeta configurada")
        self._populate_peers_and_ips()

    # ── Acciones comunes ────────────────────────────────────────────────────
    def refresh_status(self) -> None:
        self._refresh_data()
        if self._current_view == "wizard":
            self._update_wizard_labels()
        elif self._current_view == "activity":
            self.show_mobile_activity_panel()
        else:
            self._update_advanced_labels()
        now = datetime.now().strftime("%H:%M:%S")
        self.status_bar.configure(text=f"Estado actualizado a las {now}")

    def start_embedded_tunnel(self) -> None:
        if self.ts_info.get("connected"):
            messagebox.showinfo("Túnel privado", f"El túnel HTTPS ya está activo:\nhttps://{self.ts_info.get('dns_name')}")
            return
        port = int(self.cfg.get("port") or 8765)
        ok, msg, proc = start_embedded_tsnet(port=port)
        if not ok:
            messagebox.showwarning("Túnel privado embebido", msg)
            return
        self.embedded_tsnet_proc = proc
        self.status_bar.configure(text="Iniciando túnel privado embebido… Se abrirá el navegador si necesitas iniciar sesión.")
        self.root.after(1500, self.refresh_status)

    def _start_bridge_silent(self) -> None:
        port = int(self.cfg.get("port") or 8765)
        if is_port_open("127.0.0.1", port):
            return
        if getattr(sys, "frozen", False):
            subprocess.Popen(
                [sys.executable, "--bridge-only"],
                creationflags=getattr(subprocess, "CREATE_NO_WINDOW", 0),
            )
        else:
            def _run() -> None:
                import uvicorn
                from .app import create_app
                from .config import load_config

                os.environ["NEXUS_CONFIG_PATH"] = str(self.cfg_path)
                bridge_cfg = load_config(self.cfg_path)
                app = create_app(bridge_cfg)
                uvicorn.run(app, host=bridge_cfg.host, port=bridge_cfg.port, log_level="warning")

            self.bridge_server_thread = threading.Thread(target=_run, daemon=True)
            self.bridge_server_thread.start()
        self.root.after(1500, self.refresh_status)

    def start_bridge(self) -> None:
        port = int(self.cfg.get("port") or 8765)
        if is_port_open("127.0.0.1", port):
            messagebox.showinfo("Nexus IA", "Nexus IA Bridge ya está en ejecución.")
            self.refresh_status()
            return
        self._start_bridge_silent()

    def activate_serve(self) -> None:
        port = int(self.cfg.get("port") or 8765)
        ok, msg = ensure_tailscale_serve_configured(port)
        if ok:
            messagebox.showinfo("Tailscale Serve", msg)
        else:
            messagebox.showwarning("Tailscale Serve", msg)
        self.refresh_status()

    def install_autostart(self) -> None:
        try:
            if getattr(sys, "frozen", False):
                target = f'"{sys.executable}" --tray'
            else:
                target = f'"{sys.executable}" -m nexus_bridge.main --config "{self.cfg_path}"'
            cmd = [
                "schtasks",
                "/Create",
                "/TN",
                "NexusIABridge",
                "/TR",
                target,
                "/SC",
                "ONLOGON",
                "/RL",
                "LIMITED",
                "/F",
            ]
            proc = subprocess.run(cmd, capture_output=True, text=True, timeout=10, creationflags=getattr(subprocess, "CREATE_NO_WINDOW", 0))
            if proc.returncode == 0:
                messagebox.showinfo("Inicio automático", "Tarea NexusIABridge configurada al iniciar sesión en Windows 11.")
            else:
                messagebox.showwarning("Inicio automático", proc.stderr or proc.stdout)
        except Exception as exc:
            messagebox.showerror("Inicio automático", str(exc))

    def choose_project_root(self) -> None:
        folder = filedialog.askdirectory(title="Selecciona tu carpeta principal de proyectos")
        if not folder:
            return
        norm = folder.replace("\\", "/")
        roots = list(self.cfg.get("authorized_roots") or [])
        if norm not in roots:
            roots.append(norm)
        self.cfg["authorized_roots"] = roots
        save_json_config(self.cfg_path, self.cfg)
        self.refresh_status()
        messagebox.showinfo("Carpeta autorizada", f"Carpeta añadida:\n{norm}")

    def authorize_selected_peer(self) -> None:
        sel = self.peer_var.get().strip()
        if not sel:
            messagebox.showwarning("Autorizar móvil", "No hay ningún nodo móvil seleccionado. Escanea primero el QR desde Nexus IA Mobile y espera unos segundos.")
            return
        ip = sel.split()[0].strip()
        ips = list(self.cfg.get("allowed_client_ips") or [])
        if ip not in ips:
            ips.append(ip)
            self.cfg["allowed_client_ips"] = ips
            save_json_config(self.cfg_path, self.cfg)
            self.refresh_status()
            messagebox.showinfo("Móvil autorizado", f"IP {ip} autorizada en Nexus IA Bridge.")
        else:
            messagebox.showinfo("Móvil autorizado", f"La IP {ip} ya estaba autorizada.")

    def generate_qr(self, silent: bool = False) -> None:
        dns = self.ts_info.get("dns_name") or ""
        if not dns:
            if not silent:
                messagebox.showwarning("Código QR", "Conecta primero el túnel privado embebido en el Paso 1 para obtener tu URL HTTPS privada.")
            elif hasattr(self, "qr_label"):
                self.qr_label.configure(text="Conecta primero el túnel privado en el Paso 1 para generar el QR automáticamente.")
            return
        https_url = f"https://{dns}"
        try:
            payload = create_qr_pairing_payload(self.cfg_path, https_url)
            raw_json = json.dumps(payload, separators=(",", ":"))
            self._last_qr_payload_json = raw_json
            size_px = 230 if self._current_view == "wizard" else 200
            photo = build_qr_photo_image(raw_json, size_px=size_px)
            self.qr_photo_ref = photo
            self.qr_label.configure(image=photo, text="")
            self.lbl_qr_info.configure(text="Válido 5 min · un solo uso (pulsa el QR para ampliar)")
        except Exception as exc:
            if not silent:
                messagebox.showerror("Error generando QR", str(exc))

    def open_large_qr_popup(self) -> None:
        if not self._last_qr_payload_json:
            self.generate_qr(silent=False)
        if not self._last_qr_payload_json:
            return
        win = tk.Toplevel(self.root)
        win.title("Código QR de emparejamiento · Nexus IA")
        win.configure(bg="#0B1020")
        win.resizable(False, False)
        ico = self._find_icon_path()
        if ico:
            try:
                win.iconbitmap(str(ico))
            except Exception:
                pass
        photo = build_qr_photo_image(self._last_qr_payload_json, size_px=340)
        self._qr_popup_photo_ref = photo
        tk.Label(win, text="Escanea desde Nexus IA Mobile → Ajustes → Escanear QR", bg="#0B1020", fg="#38BDF8", font=("Segoe UI", 10, "bold"), pady=10, padx=16).pack()
        tk.Label(win, image=photo, bg="#FFFFFF", padx=10, pady=10).pack(padx=20, pady=6)
        tk.Button(win, text="Cerrar", bg="#7C3AED", fg="white", font=("Segoe UI", 9, "bold"), relief="flat", padx=16, pady=6, command=win.destroy).pack(pady=(8, 14))

    def run(self) -> None:
        self.root.mainloop()


def launch_desktop_or_bridge(argv: list[str] | None = None) -> None:
    args = argv if argv is not None else sys.argv[1:]
    if "--bridge-only" in args:
        from .main import main as bridge_main

        cfg_path = resolve_config_path()
        cfg = load_json_config(cfg_path)
        port = int(cfg.get("port") or 8765)
        # Si el usuario utiliza el túnel embebido en Windows (sin Tailscale externo activo), arrancarlo también al iniciar sesión
        state_file = embedded_tsnet_state_dir() / "tailscaled.state"
        ext = detect_tailscale_info()
        if state_file.exists() and not (ext.get("installed") and ext.get("dns_name")):
            start_embedded_tsnet(port=port)

        os.environ.setdefault("NEXUS_CONFIG_PATH", str(cfg_path))
        sys.argv = [sys.argv[0], "--config", str(cfg_path)]
        bridge_main()
        return
    NexusDesktopApp(start_minimized=("--tray" in args)).run()


if __name__ == "__main__":
    launch_desktop_or_bridge()
