"""Aplicación de escritorio de Nexus IA para Windows 11 (v1.6.0 — Centro de mando completo + Standalone).

Características principales:
1. Interfaz oscura moderna con CustomTkinter (estética idéntica a Nexus IA Mobile, 4 pestañas limpias:
   Inicio · Proyectos · Vincular · Actividad).
2. Monitor en vivo del trabajo móvil activo con botón «Cancelar» directo desde Windows.
3. Gestor visual de proyectos (activar/desactivar continuidad con Desktop y visibilidad móvil en 1 clic).
4. Gestión completa de dispositivos vinculados (nombre, última conexión y revocación en 1 clic) + QR con logo.
5. Tarjetas de Actividad móvil con botones «Abrir carpeta» y «Copiar resumen».
6. Interruptor real de inicio automático con Windows, comprobación automática y manual de actualizaciones
   con barra de seguimiento, diagnóstico en 1 clic y reinicio rápido de servicios.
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
import tempfile
import threading
import urllib.request
import webbrowser
from datetime import datetime, timedelta, timezone
from pathlib import Path
import tkinter as tk
from tkinter import filedialog, messagebox
from typing import Any

from . import __version__
from .continuity import CONTEXT_REL_PATH, ContinuityManager, RULE_REL_PATH
from .database import BridgeDatabase
from .project_discovery import SKIP_DISCOVERY_NAMES, is_reparse_or_symlink, slugify_project_id


GITHUB_LATEST_RELEASE_API = "https://api.github.com/repos/Prevenpyme/nexus-ia/releases/latest"
GITHUB_RELEASES_LATEST_URL = "https://github.com/Prevenpyme/nexus-ia/releases/latest"
_ASSET_SEMVER_RE = re.compile(r"[vV]?(\d+\.\d+\.\d+)")

# Paleta oficial Nexus IA (coincide con NexusColors de Android)
BG_DARK = "#080D1A"
SURFACE_CARD = "#11182C"
SURFACE_ELEVATED = "#17213B"
BORDER_SUBTLE = "#1E293B"
VIOLET_PRIMARY = "#7C3AED"
VIOLET_HOVER = "#6D28D9"
VIOLET_BRIGHT = "#A78BFA"
ELECTRIC_BLUE = "#38BDF8"
ELECTRIC_BLUE_HOVER = "#0284C7"
SUCCESS_GREEN = "#10B981"
SUCCESS_GREEN_HOVER = "#059669"
WARNING_AMBER = "#F59E0B"
WARNING_AMBER_HOVER = "#D97706"
DANGER_RED = "#EF4444"
DANGER_RED_HOVER = "#DC2626"
TEXT_PRIMARY = "#F8FAFC"
TEXT_MUTED = "#94A3B8"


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
    candidates.append(Path(sys.executable).parent / "_internal" / "tsnet-windows.exe")
    candidates.append(Path(__file__).resolve().parents[2] / "build_win" / "tsnet-windows.exe")
    for c in candidates:
        if c.exists():
            return c
    return None


def is_tsnet_windows_running() -> bool:
    """Comprueba si el proceso `tsnet-windows.exe` está realmente vivo en Windows."""
    try:
        proc = subprocess.run(
            ["tasklist", "/FI", "IMAGENAME eq tsnet-windows.exe", "/NH"],
            capture_output=True,
            text=True,
            timeout=4,
            creationflags=getattr(subprocess, "CREATE_NO_WINDOW", 0),
        )
        return "tsnet-windows.exe" in (proc.stdout or "").lower()
    except Exception:
        return False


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
    check_process: bool = False,
) -> dict[str, Any]:
    """Unifica el estado del túnel privado embebido (tsnet-windows.exe) y Tailscale externo si existe."""
    emb = read_embedded_tsnet_status(status_path)
    emb_alive = is_tsnet_windows_running() if check_process else True
    emb_dns = str(emb.get("dns_name") or "").rstrip(".")
    emb_connected = bool(emb.get("connected", False)) and bool(emb_dns) and emb_alive
    emb_auth_url = str(emb.get("auth_url") or "").strip() if emb_alive else ""
    emb_state = str(emb.get("state") or "").strip() if emb_alive else "Stopped"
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

    if emb_alive and (emb_auth_url or emb_state in ("NeedsLogin", "Starting")):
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


def is_autostart_enabled() -> bool:
    """Comprueba en Windows Task Scheduler si la tarea `NexusIABridge` está registrada."""
    try:
        proc = subprocess.run(
            ["schtasks", "/Query", "/TN", "NexusIABridge"],
            capture_output=True,
            text=True,
            timeout=5,
            creationflags=getattr(subprocess, "CREATE_NO_WINDOW", 0),
        )
        return proc.returncode == 0
    except Exception:
        return False


def set_autostart_enabled(enable: bool, cfg_path: Path) -> tuple[bool, str]:
    """Activa o desactiva la tarea programada de inicio automático con Windows 11."""
    try:
        if enable:
            if getattr(sys, "frozen", False):
                target = f'"{sys.executable}" --tray'
            else:
                target = f'"{sys.executable}" -m nexus_bridge.main "{cfg_path}"'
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
        else:
            cmd = ["schtasks", "/Delete", "/TN", "NexusIABridge", "/F"]
        proc = subprocess.run(
            cmd,
            capture_output=True,
            text=True,
            timeout=10,
            creationflags=getattr(subprocess, "CREATE_NO_WINDOW", 0),
        )
        if proc.returncode == 0:
            return True, "Inicio automático activado." if enable else "Inicio automático desactivado."
        return False, (proc.stderr or proc.stdout or "Error modificando tarea programada").strip()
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
    candidates.append(Path(sys.executable).parent / "_internal" / "nexus_ia.ico")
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
            with Image.open(ico) as raw_logo:
                logo = raw_logo.convert("RGBA")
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


def fetch_registered_devices(cfg_path: Path) -> list[dict[str, Any]]:
    """Lista los dispositivos móviles vinculados en `authorized_devices` (activos primero)."""
    try:
        cfg = load_json_config(cfg_path)
        db_path = resolve_db_path(cfg, cfg_path)
        if not db_path.exists():
            return []
        con = sqlite3.connect(f"file:{db_path}?mode=ro", uri=True, timeout=2.0)
        con.row_factory = sqlite3.Row
        try:
            tables = {r[0] for r in con.execute("SELECT name FROM sqlite_master WHERE type='table'").fetchall()}
            if "authorized_devices" not in tables:
                return []
            rows = con.execute(
                """
                SELECT id, name, transport, created_at, last_seen_at, revoked_at
                FROM authorized_devices
                ORDER BY (revoked_at IS NOT NULL) ASC, COALESCE(last_seen_at, created_at) DESC
                LIMIT 20
                """
            ).fetchall()
            return [
                {
                    "id": str(r["id"]),
                    "name": str(r["name"] or "Dispositivo"),
                    "transport": str(r["transport"] or ""),
                    "created_at": str(r["created_at"] or ""),
                    "last_seen_at": str(r["last_seen_at"] or ""),
                    "revoked_at": str(r["revoked_at"] or ""),
                    "active": not bool(r["revoked_at"]),
                }
                for r in rows
            ]
        finally:
            con.close()
    except Exception:
        return []


def revoke_registered_device(cfg_path: Path, device_id: str) -> bool:
    """Revoca inmediatamente un dispositivo vinculado en SQLite y registra auditoría."""
    cfg = load_json_config(cfg_path)
    db_path = resolve_db_path(cfg, cfg_path)

    async def _op() -> bool:
        db = BridgeDatabase(db_path)
        await db.initialize()
        try:
            res = await db.revoke_device(device_id)
            if res:
                await db.record_audit(
                    "device_revoked",
                    "ok",
                    actor="windows-desktop-gui",
                    resource_type="device",
                    resource_id=device_id,
                    details={"device_name": res.get("name", "")},
                )
            return res is not None
        finally:
            await db.close()

    return asyncio.run(_op())


def rename_registered_device(cfg_path: Path, device_id: str, new_name: str) -> bool:
    """Actualiza el nombre visible de un dispositivo vinculado en SQLite."""
    clean = new_name.strip()
    if not clean:
        return False
    cfg = load_json_config(cfg_path)
    db_path = resolve_db_path(cfg, cfg_path)
    if not db_path.exists():
        return False
    con = sqlite3.connect(db_path, timeout=3.0)
    try:
        cur = con.execute("UPDATE authorized_devices SET name = ? WHERE id = ?", (clean[:64], device_id))
        con.commit()
        return cur.rowcount > 0
    finally:
        con.close()


def delete_revoked_device(cfg_path: Path, device_id: str) -> bool:
    """Elimina de la lista un dispositivo ya revocado (nunca borra dispositivos activos)."""
    cfg = load_json_config(cfg_path)
    db_path = resolve_db_path(cfg, cfg_path)
    if not db_path.exists():
        return False
    con = sqlite3.connect(db_path, timeout=3.0)
    try:
        cur = con.execute("DELETE FROM authorized_devices WHERE id = ? AND revoked_at IS NOT NULL", (device_id,))
        con.commit()
        return cur.rowcount > 0
    finally:
        con.close()


def delete_mobile_activity_job(cfg_path: Path, job_id: str) -> bool:
    """Elimina un registro individual del historial de trabajos en la pestaña Actividad."""
    cfg = load_json_config(cfg_path)
    db_path = resolve_db_path(cfg, cfg_path)
    if not db_path.exists():
        return False
    con = sqlite3.connect(db_path, timeout=3.0)
    try:
        cur = con.execute("DELETE FROM jobs WHERE id = ?", (job_id,))
        con.commit()
        return cur.rowcount > 0
    finally:
        con.close()


def clean_markdown_to_plain_text(raw: str) -> str:
    """Limpia sintaxis Markdown (**, ###, backticks, enlaces file:///) para lectura humana natural."""
    if not raw:
        return ""
    text = raw
    # Enlaces Markdown [texto](url) -> texto
    text = re.sub(r"\[([^\]]+)\]\((?:file:///|https?://)[^)]+\)", r"\1", text)
    # Quitar encabezados ###
    text = re.sub(r"(?m)^\s*#{1,6}\s+", "", text)
    # Quitar negritas/cursivas **texto** o __texto__
    text = re.sub(r"\*\*([^*]+)\*\*", r"\1", text)
    text = re.sub(r"__([^_]+)__", r"\1", text)
    # Quitar backticks simples de código inline
    text = text.replace("`", "")
    # Normalizar viñetas "- " -> "• "
    text = re.sub(r"(?m)^\s*[-*]\s+", "• ", text)
    # Colapsar saltos de línea excesivos
    text = re.sub(r"\n{3,}", "\n\n", text)
    return text.strip()


def format_iso_to_local(iso_str: str) -> str:
    """Convierte una fecha ISO UTC (`...Z`) a hora local legible (`YYYY-MM-DD HH:MM`)."""
    raw = (iso_str or "").strip()
    if not raw:
        return "—"
    try:
        dt = datetime.fromisoformat(raw.replace("Z", "+00:00"))
        if dt.tzinfo is not None:
            dt = dt.astimezone()
        return dt.strftime("%Y-%m-%d %H:%M")
    except Exception:
        return raw.replace("T", " ").replace("Z", "")[:16]


def sort_mobile_peers_first(peers: list[dict[str, Any]]) -> list[dict[str, Any]]:
    """Prioriza dispositivos móviles (Android/iOS) en línea antes que otros nodos de la red."""
    def _rank(p: dict[str, Any]) -> tuple[int, int, str]:
        os_name = str(p.get("os") or "").lower()
        is_mobile = 0 if os_name in ("android", "ios") else 1
        is_online = 0 if p.get("online") else 1
        return (is_mobile, is_online, str(p.get("hostname") or "").lower())

    return sorted(peers, key=_rank)


def resolve_connection_visual_state(
    ts_info: dict[str, Any],
    bridge_running: bool,
    active_job: dict[str, Any] | None,
    registered_devices: list[dict[str, Any]] | None = None,
) -> tuple[str, str, str]:
    """Calcula el estado real del visor gráfico Móvil ↔ PC sin estados simulados."""
    peers = list(ts_info.get("peers") or [])
    mobile_peers = [p for p in peers if str(p.get("os") or "").lower() in ("android", "ios")]
    online_mobile = next((p for p in mobile_peers if p.get("online")), None)

    active_dev = next((d for d in (registered_devices or []) if d.get("active")), None)
    if active_dev and active_dev.get("name"):
        mobile_label = str(active_dev["name"])
    elif online_mobile and online_mobile.get("hostname"):
        mobile_label = str(online_mobile["hostname"])
    else:
        mobile_label = "Móvil"
    if len(mobile_label) > 16:
        mobile_label = mobile_label[:15] + "…"

    tunnel_ok = bool(ts_info.get("connected") and ts_info.get("dns_name"))
    if active_job is not None and bridge_running and tunnel_ok:
        proj = str(active_job.get("project_id") or "proyecto")
        return ("working", f"Trabajando en {proj}…", mobile_label)
    if tunnel_ok and bridge_running and online_mobile is not None:
        return ("connected", "Conexión privada cifrada activa", mobile_label)
    if tunnel_ok and bridge_running:
        return ("standby", "PC listo · Esperando al móvil", mobile_label)
    return ("disconnected", "Conexión interrumpida", mobile_label)


def fetch_active_mobile_job(cfg_path: Path) -> dict[str, Any] | None:
    """Devuelve el trabajo móvil actualmente en ejecución, en cola o esperando autorización."""
    try:
        cfg = load_json_config(cfg_path)
        db_path = resolve_db_path(cfg, cfg_path)
        if not db_path.exists():
            return None
        con = sqlite3.connect(f"file:{db_path}?mode=ro", uri=True, timeout=2.0)
        con.row_factory = sqlite3.Row
        try:
            tables = {r[0] for r in con.execute("SELECT name FROM sqlite_master WHERE type='table'").fetchall()}
            if "jobs" not in tables:
                return None
            row = con.execute(
                """
                SELECT id, project_id, status, instruction_text, created_at
                FROM jobs
                WHERE status IN ('running', 'waiting_approval', 'queued')
                ORDER BY created_at DESC
                LIMIT 1
                """
            ).fetchone()
            if row is None:
                return None
            return {
                "id": str(row["id"]),
                "project_id": str(row["project_id"] or "proyecto"),
                "status": str(row["status"] or "running"),
                "instruction_text": str(row["instruction_text"] or ""),
                "created_at": str(row["created_at"] or ""),
            }
        finally:
            con.close()
    except Exception:
        return None


def cancel_active_job_local(cfg_path: Path, job_id: str) -> tuple[bool, str]:
    """Solicita al Bridge local cancelar un trabajo en ejecución (usando el token maestro local)."""
    cfg = load_json_config(cfg_path)
    port = int(cfg.get("port") or 8765)
    token_file = Path(os.environ.get("NEXUS_IA_API_TOKEN_FILE") or (default_data_dir() / "bridge.token"))
    token = token_file.read_text(encoding="utf-8").strip() if token_file.exists() else ""
    if token:
        try:
            req = urllib.request.Request(
                f"http://127.0.0.1:{port}/api/v1/jobs/{job_id}/cancel",
                method="POST",
                headers={"Authorization": f"Bearer {token}", "Content-Type": "application/json"},
                data=b"{}",
            )
            with urllib.request.urlopen(req, timeout=5) as resp:
                if 200 <= resp.status < 300:
                    return True, "Solicitud de cancelación enviada al agente."
        except Exception as exc:
            return False, f"No se pudo cancelar en el Bridge: {exc}"
    return False, "No se encontró el token local del Bridge."


def discover_projects_for_gui(cfg_path: Path) -> list[dict[str, Any]]:
    """Lista los proyectos dentro de `authorized_roots` indicando continuidad y exclusión."""
    cfg = load_json_config(cfg_path)
    roots = cfg.get("authorized_roots") or []
    excluded_raw = {str(x).strip().lower() for x in (cfg.get("excluded_projects") or []) if str(x).strip()}
    seen: set[str] = set()
    projects: list[dict[str, Any]] = []

    for root_str in roots:
        root_path = Path(str(root_str))
        if not root_path.exists() or not root_path.is_dir():
            continue
        try:
            entries = sorted(root_path.iterdir(), key=lambda p: p.name.lower())
        except OSError:
            continue
        for entry in entries:
            if not entry.is_dir():
                continue
            if entry.name.startswith(".") or entry.name.lower() in SKIP_DISCOVERY_NAMES:
                continue
            if is_reparse_or_symlink(entry):
                continue
            canon = str(entry.resolve())
            if canon.lower() in seen:
                continue
            seen.add(canon.lower())
            slug = slugify_project_id(entry.name)
            is_excl = (
                entry.name.lower() in excluded_raw
                or slug.lower() in excluded_raw
                or canon.replace("\\", "/").lower() in excluded_raw
            )
            cont_ok = (entry / CONTEXT_REL_PATH).exists() and (entry / RULE_REL_PATH).exists()
            projects.append(
                {
                    "name": entry.name,
                    "slug": slug,
                    "path": canon,
                    "excluded": is_excl,
                    "continuity_enabled": cont_ok,
                }
            )
    return projects


def toggle_project_excluded(cfg_path: Path, project_name: str, exclude: bool) -> None:
    cfg = load_json_config(cfg_path)
    excl = [str(x) for x in (cfg.get("excluded_projects") or [])]
    slug = slugify_project_id(project_name)
    cleaned = [x for x in excl if x.lower() not in (project_name.lower(), slug.lower())]
    if exclude:
        cleaned.append(project_name)
    cfg["excluded_projects"] = cleaned
    save_json_config(cfg_path, cfg)


def toggle_project_continuity(project_path: Path, project_name: str, enable: bool) -> dict[str, Any]:
    """Activa o desactiva la continuidad oficial (.nexus/CONTEXTO.md + regla Desktop) en un proyecto."""

    async def _op() -> dict[str, Any]:
        mgr = ContinuityManager(server_token=None)
        if enable:
            return await mgr.activate(
                project_path,
                project_name=project_name,
                project_description=f"Proyecto {project_name} gestionado con Nexus IA.",
                install_workspace_hook=True,
            )
        return await mgr.deactivate(project_path, restore_backup=True, remove_context_files=False)

    return asyncio.run(_op())


def resolve_project_path_for_activity(cfg_path: Path, project_id: str) -> Path | None:
    """Resuelve la carpeta local en Windows de un proyecto a partir de su `project_id`."""
    target = project_id.strip().lower()
    if not target:
        return None
    for proj in discover_projects_for_gui(cfg_path):
        if proj["slug"].lower() == target or proj["name"].lower() == target:
            p = Path(proj["path"])
            if p.exists():
                return p
    cfg = load_json_config(cfg_path)
    for ap in cfg.get("allowed_projects") or []:
        if isinstance(ap, dict) and str(ap.get("id") or "").lower() == target:
            p = Path(str(ap.get("path") or ""))
            if p.exists():
                return p
    return None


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


def run_quick_diagnostics(cfg_path: Path) -> dict[str, Any]:
    """Ejecuta una comprobación rápida de salud sin exponer secretos."""
    cfg = load_json_config(cfg_path)
    port = int(cfg.get("port") or 8765)
    agy_ok, agy_ver = detect_agy_installed()
    bridge_ok = is_port_open("127.0.0.1", port)
    ts_info = detect_private_tunnel_info(check_process=True)
    db_path = resolve_db_path(cfg, cfg_path)
    return {
        "version": __version__,
        "agy_ok": agy_ok,
        "agy_ver": agy_ver,
        "bridge_ok": bridge_ok,
        "bridge_port": port,
        "tunnel_ok": bool(ts_info.get("connected")),
        "tunnel_mode": ts_info.get("mode", "none"),
        "tunnel_dns": ts_info.get("dns_name", ""),
        "db_exists": db_path.exists(),
        "autostart_enabled": is_autostart_enabled(),
    }


class NexusDesktopApp:
    """Interfaz moderna de Nexus IA para Windows 11 (CustomTkinter · 4 pestañas + System Tray)."""

    def __init__(self, start_minimized: bool = False) -> None:
        import customtkinter as ctk
        from PIL import Image

        self.ctk = ctk
        ctk.set_appearance_mode("dark")
        ctk.set_default_color_theme("blue")

        self.cfg_path = resolve_config_path()
        self.cfg = load_json_config(self.cfg_path)
        self.bridge_server_thread: threading.Thread | None = None
        self.embedded_tsnet_proc: subprocess.Popen[Any] | None = None
        self.ts_info: dict[str, Any] = {}
        self.agy_ok: bool = False
        self.agy_ver: str = ""
        self.bridge_running: bool = False
        self.autostart_on: bool = False
        self.active_job: dict[str, Any] | None = None
        self._opened_auth_url: str = ""
        self._current_view: str = "Inicio"
        self._wizard_step: int = 1
        self._tray_icon: Any = None
        self._last_seen_job_id: str = ""
        self._last_qr_payload_json: str = ""
        self._qr_ctk_img: Any = None
        self._qr_popup_ctk_img: Any = None
        self._logo_ctk_img: Any = None
        self._update_banner_visible: bool = False
        self._link_canvas: tk.Canvas | None = None
        self._link_anim_phase: float = 0.0
        self._link_anim_after_id: str | None = None
        self._registered_devices_cache: list[dict[str, Any]] = []

        self.root = ctk.CTk()
        self.root.title(f"Nexus IA para Windows v{__version__}")
        self.root.geometry("700x800")
        self.root.minsize(680, 740)
        self.root.configure(fg_color=BG_DARK)
        self._apply_window_icon()

        ico_path = _find_nexus_icon_path()
        if ico_path and ico_path.exists():
            try:
                with Image.open(ico_path) as raw_logo:
                    self._logo_ctk_img = ctk.CTkImage(light_image=raw_logo.convert("RGBA"), dark_image=raw_logo.convert("RGBA"), size=(34, 34))
            except Exception:
                self._logo_ctk_img = None

        self._build_shell()
        self._auto_heal_background_services()
        self._refresh_data()

        initial_jobs = fetch_recent_mobile_activity(self.cfg_path, limit=1)
        if initial_jobs:
            self._last_seen_job_id = initial_jobs[0]["id"]

        if not (self.cfg.get("allowed_client_ips") or []):
            self.show_wizard(1)
        else:
            self.show_tab("Inicio")

        self._start_tray_icon()
        if start_minimized:
            self.root.withdraw()

        # Comprobación automática de actualizaciones al iniciar (y cada 4 horas mientras siga en bandeja)
        self.check_updates_now(silent=True)
        self._schedule_periodic_update_check()
        self._schedule_poll()

    def _apply_window_icon(self) -> None:
        ico = _find_nexus_icon_path()
        if ico:
            try:
                self.root.iconbitmap(str(ico))
            except Exception:
                pass

    def _auto_heal_background_services(self) -> None:
        port = int(self.cfg.get("port") or 8765)
        if not is_port_open("127.0.0.1", port):
            self._start_bridge_silent()
        state_file = embedded_tsnet_state_dir() / "tailscaled.state"
        if state_file.exists() and not is_tsnet_windows_running():
            ext = detect_tailscale_info()
            if not (ext.get("installed") and ext.get("dns_name")):
                ok, _msg, proc = start_embedded_tsnet(port=port)
                if ok:
                    self.embedded_tsnet_proc = proc

    # ── Bandeja del sistema (System Tray) ───────────────────────────────────
    def _start_tray_icon(self) -> None:
        try:
            import pystray
            from PIL import Image

            ico_path = _find_nexus_icon_path()
            if ico_path and ico_path.exists():
                with Image.open(ico_path) as raw_img:
                    img = raw_img.convert("RGBA")
            else:
                img = Image.new("RGBA", (64, 64), (124, 58, 237, 255))

            menu = pystray.Menu(
                pystray.MenuItem("Abrir Nexus IA", lambda _i, _it: self.root.after(0, self._restore_from_tray), default=True),
                pystray.MenuItem("Actividad desde el móvil", lambda _i, _it: self.root.after(0, self._open_mobile_activity_from_tray)),
                pystray.MenuItem("Buscar actualizaciones", lambda _i, _it: self.root.after(0, self._check_updates_from_tray)),
                pystray.Menu.SEPARATOR,
                pystray.MenuItem("Salir", lambda _i, _it: self.root.after(0, self._quit_app)),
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
        if self._tray_icon is not None:
            try:
                self._tray_icon.title = f"Nexus IA v{__version__} · Activo"
            except Exception:
                pass
        self._restore_from_tray()
        self.show_tab("Actividad")

    def _check_updates_from_tray(self) -> None:
        self._restore_from_tray()
        self.check_updates_now(silent=False)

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

    # ── Shell principal moderno ─────────────────────────────────────────────
    def _build_shell(self) -> None:
        ctk = self.ctk
        self.container = ctk.CTkFrame(self.root, fg_color=BG_DARK)
        self.container.pack(fill="both", expand=True, padx=18, pady=16)

        header = ctk.CTkFrame(self.container, fg_color=SURFACE_CARD, corner_radius=16, border_width=1, border_color=BORDER_SUBTLE)
        header.pack(fill="x", pady=(0, 12))

        header_inner = ctk.CTkFrame(header, fg_color="transparent")
        header_inner.pack(fill="x", padx=14, pady=12)

        if self._logo_ctk_img is not None:
            ctk.CTkLabel(header_inner, text="", image=self._logo_ctk_img).pack(side="left", padx=(0, 10))

        title_col = ctk.CTkFrame(header_inner, fg_color="transparent")
        title_col.pack(side="left", fill="x", expand=True)
        ctk.CTkLabel(
            title_col,
            text="Nexus IA",
            font=ctk.CTkFont(family="Segoe UI", size=20, weight="bold"),
            text_color=TEXT_PRIMARY,
        ).pack(anchor="w")
        ctk.CTkLabel(
            title_col,
            text=f"Windows 11 · v{__version__} · Tu inteligencia artificial, siempre contigo.",
            font=ctk.CTkFont(family="Segoe UI", size=11),
            text_color=TEXT_MUTED,
        ).pack(anchor="w")

        self.pill_badge = ctk.CTkLabel(
            header_inner,
            text="● Comprobando…",
            font=ctk.CTkFont(family="Segoe UI", size=11, weight="bold"),
            fg_color=SURFACE_ELEVATED,
            text_color=ELECTRIC_BLUE,
            corner_radius=20,
            padx=12,
            pady=5,
        )
        self.pill_badge.pack(side="right", padx=(8, 0))

        # Tarjeta de actualización con barra de seguimiento
        self.update_card = ctk.CTkFrame(
            self.container,
            fg_color=SURFACE_ELEVATED,
            corner_radius=14,
            border_width=1,
            border_color=WARNING_AMBER,
        )
        update_top = ctk.CTkFrame(self.update_card, fg_color="transparent")
        update_top.pack(fill="x", padx=12, pady=(10, 6))
        self.update_title_lbl = ctk.CTkLabel(
            update_top,
            text="",
            font=ctk.CTkFont(family="Segoe UI", size=12, weight="bold"),
            text_color=TEXT_PRIMARY,
        )
        self.update_title_lbl.pack(side="left")
        self.update_action_btn = ctk.CTkButton(
            update_top,
            text="Actualizar ahora",
            fg_color=WARNING_AMBER,
            hover_color=WARNING_AMBER_HOVER,
            text_color=BG_DARK,
            font=ctk.CTkFont(family="Segoe UI", size=12, weight="bold"),
            corner_radius=10,
            height=30,
            width=130,
        )
        self.update_action_btn.pack(side="right")

        self.update_progress_bar = ctk.CTkProgressBar(
            self.update_card,
            progress_color=ELECTRIC_BLUE,
            fg_color=BG_DARK,
            height=8,
            corner_radius=6,
        )
        self.update_progress_bar.set(0.0)
        self.update_progress_lbl = ctk.CTkLabel(
            self.update_card,
            text="",
            font=ctk.CTkFont(family="Segoe UI", size=11),
            text_color=ELECTRIC_BLUE,
        )

        # Barra de navegación con 4 pestañas limpias + botón Asistente
        self.nav_row = ctk.CTkFrame(self.container, fg_color="transparent")
        self.nav_row.pack(fill="x", pady=(0, 12))

        self.nav_tabs = ctk.CTkSegmentedButton(
            self.nav_row,
            values=["Inicio", "Proyectos", "Vincular", "Actividad"],
            command=self.show_tab,
            fg_color=SURFACE_CARD,
            selected_color=VIOLET_PRIMARY,
            selected_hover_color=VIOLET_HOVER,
            unselected_color=SURFACE_CARD,
            unselected_hover_color=SURFACE_ELEVATED,
            text_color=TEXT_PRIMARY,
            font=ctk.CTkFont(family="Segoe UI", size=12, weight="bold"),
            height=36,
            corner_radius=12,
        )
        self.nav_tabs.pack(side="left", fill="x", expand=True)

        self.wizard_btn = ctk.CTkButton(
            self.nav_row,
            text="Asistente",
            width=86,
            height=36,
            corner_radius=12,
            fg_color=SURFACE_CARD,
            hover_color=SURFACE_ELEVATED,
            border_width=1,
            border_color=BORDER_SUBTLE,
            text_color=VIOLET_BRIGHT,
            font=ctk.CTkFont(family="Segoe UI", size=12, weight="bold"),
            command=lambda: self.show_wizard(1),
        )
        self.wizard_btn.pack(side="right", padx=(10, 0))

        self.content = ctk.CTkFrame(self.container, fg_color="transparent")
        self.content.pack(fill="both", expand=True)

        footer = ctk.CTkFrame(self.container, fg_color="transparent")
        footer.pack(fill="x", pady=(8, 0))
        self.status_bar = ctk.CTkLabel(
            footer,
            text="Listo · Al cerrar con la X se minimiza a la bandeja de Windows",
            font=ctk.CTkFont(family="Segoe UI", size=11),
            text_color=TEXT_MUTED,
        )
        self.status_bar.pack(side="left")

    def _clear_content(self) -> None:
        for w in self.content.winfo_children():
            w.destroy()

    def _refresh_data(self) -> None:
        self.cfg = load_json_config(self.cfg_path)
        self.agy_ok, self.agy_ver = detect_agy_installed()
        self.ts_info = detect_private_tunnel_info(check_process=True)
        u = self.ts_info.get("user_login") or ""
        if u and not self.cfg.get("allowed_tailscale_users"):
            self.cfg["allowed_tailscale_users"] = [u]
            save_json_config(self.cfg_path, self.cfg)
        port = int(self.cfg.get("port") or 8765)
        self.bridge_running = is_port_open("127.0.0.1", port)
        self.autostart_on = is_autostart_enabled()
        self.active_job = fetch_active_mobile_job(self.cfg_path)
        self._registered_devices_cache = fetch_registered_devices(self.cfg_path)

        auth_url = str(self.ts_info.get("auth_url") or "").strip()
        if auth_url and auth_url != self._opened_auth_url:
            self._opened_auth_url = auth_url
            webbrowser.open(auth_url)

        self._update_header_pill()

    def _update_header_pill(self) -> None:
        if self.active_job is not None:
            self.pill_badge.configure(
                text=f"⏳ Trabajando · {self.active_job['project_id']}",
                text_color=ELECTRIC_BLUE,
                fg_color="#0D223B",
            )
            if self._tray_icon is not None:
                try:
                    self._tray_icon.title = f"Nexus IA · Trabajando en {self.active_job['project_id']}…"
                except Exception:
                    pass
        elif self.ts_info.get("connected") and self.bridge_running:
            self.pill_badge.configure(text="● Conectado", text_color=SUCCESS_GREEN, fg_color="#0A2820")
        elif self.bridge_running:
            self.pill_badge.configure(text="● Túnel pendiente", text_color=WARNING_AMBER, fg_color="#2A1F0A")
        else:
            self.pill_badge.configure(text="● Bridge detenido", text_color=DANGER_RED, fg_color="#2A0F14")

    def _schedule_poll(self) -> None:
        def _tick() -> None:
            try:
                prev_conn = bool(self.ts_info.get("connected", False))
                prev_peers = len(self.ts_info.get("peers") or [])
                prev_bridge = self.bridge_running
                prev_active_id = self.active_job["id"] if self.active_job else ""
                prev_active_st = self.active_job["status"] if self.active_job else ""

                self._refresh_data()
                cur_active_id = self.active_job["id"] if self.active_job else ""
                cur_active_st = self.active_job["status"] if self.active_job else ""

                changed = (
                    bool(self.ts_info.get("connected", False)) != prev_conn
                    or len(self.ts_info.get("peers") or []) != prev_peers
                    or self.bridge_running != prev_bridge
                    or cur_active_id != prev_active_id
                    or cur_active_st != prev_active_st
                )
                if changed:
                    if self._current_view == "wizard":
                        self.show_wizard(self._wizard_step)
                    elif self._current_view in ("Inicio", "Vincular"):
                        self.show_tab(self._current_view)

                latest = fetch_recent_mobile_activity(self.cfg_path, limit=1)
                if latest:
                    top = latest[0]
                    if top["id"] != self._last_seen_job_id and top["status"] in ("completed", "failed", "cancelled"):
                        self._last_seen_job_id = top["id"]
                        if self._tray_icon is not None:
                            try:
                                self._tray_icon.title = f"Nexus IA · Nuevo resumen móvil ({top['project_id']})"
                            except Exception:
                                pass
                        self.status_bar.configure(
                            text=f"Nuevo trabajo finalizado desde el móvil en {top['project_id']} · Revisa «Actividad»",
                            text_color=SUCCESS_GREEN,
                        )
                        if self._current_view == "Actividad":
                            self.show_tab("Actividad")
            except Exception:
                pass
            self.root.after(2500, _tick)

        self.root.after(2500, _tick)

    # ── Actualizaciones automáticas al inicio y periódicas + barra de progreso ─
    def _schedule_periodic_update_check(self) -> None:
        # Comprobar automáticamente cada 4 horas mientras permanezca en la bandeja del sistema
        def _periodic() -> None:
            self.check_updates_now(silent=True)
            self.root.after(4 * 3600 * 1000, _periodic)

        self.root.after(4 * 3600 * 1000, _periodic)

    def check_updates_now(self, silent: bool = False) -> None:
        if not silent:
            self.status_bar.configure(text="Buscando actualizaciones de Nexus IA…", text_color=ELECTRIC_BLUE)

        def _worker() -> None:
            info = check_github_windows_update(__version__)
            if info:
                latest, url = info
                self.root.after(0, lambda: self._show_update_banner(latest, url))
            elif not silent:
                self.root.after(
                    0,
                    lambda: self.status_bar.configure(
                        text=f"Tienes la última versión disponible (v{__version__}).",
                        text_color=SUCCESS_GREEN,
                    ),
                )

        threading.Thread(target=_worker, daemon=True).start()

    def _show_update_banner(self, latest: str, url: str) -> None:
        self.update_title_lbl.configure(text=f"Nueva versión v{latest} disponible para Windows")
        self.update_action_btn.configure(
            text="Actualizar ahora",
            state="normal",
            command=lambda: self._download_and_install_update(latest, url),
        )
        if not self._update_banner_visible:
            self.update_card.pack(fill="x", pady=(0, 12), before=self.nav_row)
            self._update_banner_visible = True
        if self._tray_icon is not None:
            try:
                self._tray_icon.title = f"Nexus IA · Actualización v{latest} disponible"
            except Exception:
                pass

    def _download_and_install_update(self, latest: str, url: str) -> None:
        if not url.startswith("https://") or not url.lower().endswith(".exe"):
            webbrowser.open(url)
            return
        self.update_action_btn.configure(state="disabled", text="Descargando…")
        self.update_progress_bar.set(0.0)
        self.update_progress_bar.pack(fill="x", padx=12, pady=(2, 4))
        self.update_progress_lbl.configure(text=f"Iniciando descarga de Nexus IA v{latest}…")
        self.update_progress_lbl.pack(anchor="w", padx=12, pady=(0, 10))

        def _worker() -> None:
            try:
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
                            frac = min(1.0, done / total)
                            pct = int(frac * 100)
                            done_mb = done / (1024 * 1024)
                            tot_mb = total / (1024 * 1024)
                            self.root.after(
                                0,
                                lambda f=frac, p=pct, dm=done_mb, tm=tot_mb: self._update_download_progress(
                                    f, f"Descargando v{latest} · {p}% ({dm:.1f} / {tm:.1f} MB)"
                                ),
                            )
                self.root.after(0, lambda: self._update_download_progress(1.0, f"Descarga completa · Abriendo instalador v{latest}…"))
                subprocess.Popen([str(dest)])
                self.root.after(400, self._quit_app)
            except Exception as exc:
                self.root.after(0, lambda: self.update_action_btn.configure(state="normal", text="Reintentar"))
                self.root.after(0, lambda e=str(exc): self.update_progress_lbl.configure(text=f"Error descargando: {e}", text_color=DANGER_RED))

        threading.Thread(target=_worker, daemon=True).start()

    def _update_download_progress(self, fraction: float, text: str) -> None:
        self.update_progress_bar.set(fraction)
        self.update_progress_lbl.configure(text=text, text_color=ELECTRIC_BLUE)

    # ── Navegación por pestañas (Inicio · Proyectos · Vincular · Actividad) ─
    def show_tab(self, tab_name: str) -> None:
        self._current_view = tab_name
        self.nav_tabs.set(tab_name)
        self._clear_content()
        if tab_name == "Inicio":
            self._build_home_tab()
        elif tab_name == "Proyectos":
            self._build_projects_tab()
        elif tab_name == "Vincular":
            self._build_pair_tab()
        else:
            self._build_activity_tab()

    # ── 1. Pestaña Inicio (compacta y equilibrada, sin barra de scroll gris) ─
    def _build_home_tab(self) -> None:
        ctk = self.ctk
        body = ctk.CTkFrame(self.content, fg_color="transparent")
        body.pack(fill="both", expand=True)

        # Monitor en vivo si hay un trabajo móvil en marcha
        if self.active_job is not None:
            job = self.active_job
            live_card = ctk.CTkFrame(
                body,
                fg_color="#0D223B",
                corner_radius=16,
                border_width=1,
                border_color=ELECTRIC_BLUE,
            )
            live_card.pack(fill="x", pady=(0, 10))
            lrow = ctk.CTkFrame(live_card, fg_color="transparent")
            lrow.pack(fill="x", padx=14, pady=10)
            lcol = ctk.CTkFrame(lrow, fg_color="transparent")
            lcol.pack(side="left", fill="x", expand=True)
            st_lbl = {"running": "En ejecución", "waiting_approval": "Esperando autorización", "queued": "En cola"}.get(job["status"], job["status"])
            ctk.CTkLabel(
                lcol,
                text=f"⏳ Trabajo móvil activo · {job['project_id']} ({st_lbl})",
                font=ctk.CTkFont(family="Segoe UI", size=12, weight="bold"),
                text_color=ELECTRIC_BLUE,
            ).pack(anchor="w")
            instr = job["instruction_text"]
            if len(instr) > 110:
                instr = instr[:107] + "…"
            if instr:
                ctk.CTkLabel(
                    lcol,
                    text=instr,
                    font=ctk.CTkFont(family="Segoe UI", size=11),
                    text_color=TEXT_PRIMARY,
                    wraplength=470,
                    justify="left",
                ).pack(anchor="w", pady=(2, 0))
            ctk.CTkButton(
                lrow,
                text="Cancelar",
                width=88,
                height=32,
                corner_radius=10,
                fg_color=DANGER_RED,
                hover_color=DANGER_RED_HOVER,
                font=ctk.CTkFont(family="Segoe UI", size=11, weight="bold"),
                command=lambda jid=job["id"]: self._cancel_active_job(jid),
            ).pack(side="right", padx=(10, 0))

        # Tarjeta 1: Estado del sistema con píldoras de estado a la derecha
        card_sys = ctk.CTkFrame(body, fg_color=SURFACE_CARD, corner_radius=16, border_width=1, border_color=BORDER_SUBTLE)
        card_sys.pack(fill="x", pady=(0, 10))

        top_sys = ctk.CTkFrame(card_sys, fg_color="transparent")
        top_sys.pack(fill="x", padx=16, pady=(12, 6))
        ctk.CTkLabel(
            top_sys,
            text="Estado del sistema",
            font=ctk.CTkFont(family="Segoe UI", size=14, weight="bold"),
            text_color=VIOLET_BRIGHT,
        ).pack(side="left")

        sys_btns = ctk.CTkFrame(top_sys, fg_color="transparent")
        sys_btns.pack(side="right")
        ctk.CTkButton(
            sys_btns,
            text="Diagnóstico",
            width=92,
            height=28,
            corner_radius=10,
            fg_color=SURFACE_ELEVATED,
            hover_color="#233154",
            text_color=TEXT_PRIMARY,
            font=ctk.CTkFont(family="Segoe UI", size=11, weight="bold"),
            command=self._show_diagnostics_dialog,
        ).pack(side="left", padx=(0, 6))
        ctk.CTkButton(
            sys_btns,
            text="Actualizar",
            width=84,
            height=28,
            corner_radius=10,
            fg_color=SURFACE_ELEVATED,
            hover_color="#233154",
            text_color=ELECTRIC_BLUE,
            font=ctk.CTkFont(family="Segoe UI", size=11, weight="bold"),
            command=self.refresh_status,
        ).pack(side="left")

        agy_pill = f"v{self.agy_ver}" if (self.agy_ok and self.agy_ver and self.agy_ver[0].isdigit()) else ("OK" if self.agy_ok else "Pendiente")
        self._status_row(
            card_sys,
            ok=self.agy_ok,
            title="Google Antigravity",
            detail="Instalado en este PC" if self.agy_ok else "No encontrado en PATH",
            status_pill=agy_pill,
        )
        dns = self.ts_info.get("dns_name") or ""
        tunnel_ok = bool(self.ts_info.get("connected") and dns)
        self._status_row(
            card_sys,
            ok=tunnel_ok,
            title="Conexión privada",
            detail=dns if tunnel_ok else "Sin conectar (pulsa para activar sin VPN externa)",
            status_pill="Activa" if tunnel_ok else None,
            action_text=None if tunnel_ok else "Conectar",
            action_cmd=None if tunnel_ok else self.start_embedded_tunnel,
        )
        self._status_row(
            card_sys,
            ok=self.bridge_running,
            title="Puente Nexus IA",
            detail="Escuchando al móvil" if self.bridge_running else "Detenido",
            status_pill="Activo" if self.bridge_running else None,
            action_text=None if self.bridge_running else "Iniciar",
            action_cmd=None if self.bridge_running else self.start_bridge,
        )

        restart_row = ctk.CTkFrame(card_sys, fg_color="transparent")
        restart_row.pack(fill="x", padx=16, pady=(6, 12))
        ctk.CTkButton(
            restart_row,
            text="Reiniciar servicios",
            height=30,
            corner_radius=10,
            fg_color=SURFACE_ELEVATED,
            hover_color="#233154",
            text_color=WARNING_AMBER,
            font=ctk.CTkFont(family="Segoe UI", size=11, weight="bold"),
            command=self._restart_services_clicked,
        ).pack(side="left")
        ctk.CTkButton(
            restart_row,
            text="Buscar actualizaciones",
            height=30,
            corner_radius=10,
            fg_color=SURFACE_ELEVATED,
            hover_color="#233154",
            text_color=ELECTRIC_BLUE,
            font=ctk.CTkFont(family="Segoe UI", size=11, weight="bold"),
            command=lambda: self.check_updates_now(silent=False),
        ).pack(side="right")

        # Tarjeta 2: Carpeta de proyectos en una sola fila horizontal simétrica
        card_proj = ctk.CTkFrame(body, fg_color=SURFACE_CARD, corner_radius=16, border_width=1, border_color=BORDER_SUBTLE)
        card_proj.pack(fill="x", pady=(0, 10))
        prow = ctk.CTkFrame(card_proj, fg_color="transparent")
        prow.pack(fill="x", padx=16, pady=12)
        pcol = ctk.CTkFrame(prow, fg_color="transparent")
        pcol.pack(side="left", fill="x", expand=True)
        ctk.CTkLabel(
            pcol,
            text="Carpeta de proyectos",
            font=ctk.CTkFont(family="Segoe UI", size=13, weight="bold"),
            text_color=VIOLET_BRIGHT,
        ).pack(anchor="w")
        roots = self.cfg.get("authorized_roots") or []
        ctk.CTkLabel(
            pcol,
            text=" · ".join(roots) if roots else "Ninguna carpeta configurada",
            font=ctk.CTkFont(family="Segoe UI", size=11),
            text_color=TEXT_PRIMARY,
            justify="left",
            wraplength=430,
        ).pack(anchor="w", pady=(2, 0))
        ctk.CTkButton(
            prow,
            text="Cambiar carpeta…",
            height=32,
            corner_radius=10,
            fg_color=SURFACE_ELEVATED,
            hover_color="#233154",
            text_color=TEXT_PRIMARY,
            font=ctk.CTkFont(family="Segoe UI", size=11, weight="bold"),
            command=self.choose_project_root,
        ).pack(side="right", padx=(10, 0))

        # Tarjeta 3: Interruptor real de inicio automático + bandeja
        card_auto = ctk.CTkFrame(body, fg_color=SURFACE_CARD, corner_radius=16, border_width=1, border_color=BORDER_SUBTLE)
        card_auto.pack(fill="x")
        arow = ctk.CTkFrame(card_auto, fg_color="transparent")
        arow.pack(fill="x", padx=16, pady=12)
        self.autostart_var = ctk.BooleanVar(value=self.autostart_on)
        ctk.CTkSwitch(
            arow,
            text="Iniciar con Windows en la bandeja" + (" (Activado)" if self.autostart_on else " (Desactivado)"),
            variable=self.autostart_var,
            progress_color=SUCCESS_GREEN,
            font=ctk.CTkFont(family="Segoe UI", size=12, weight="bold"),
            text_color=SUCCESS_GREEN if self.autostart_on else TEXT_PRIMARY,
            command=self._toggle_autostart_switch,
        ).pack(side="left")
        ctk.CTkButton(
            arow,
            text="Minimizar a bandeja",
            height=32,
            corner_radius=10,
            fg_color=SURFACE_ELEVATED,
            hover_color="#233154",
            text_color=ELECTRIC_BLUE,
            font=ctk.CTkFont(family="Segoe UI", size=11, weight="bold"),
            command=self._minimize_to_tray,
        ).pack(side="right")

        # Tarjeta 4: Visor animado de enlace en vivo (Móvil ↔ PC / Antigravity)
        self._build_connection_visualizer(body)

    def _build_connection_visualizer(self, parent: Any) -> None:
        ctk = self.ctk
        if self._link_anim_after_id is not None:
            try:
                self.root.after_cancel(self._link_anim_after_id)
            except Exception:
                pass
            self._link_anim_after_id = None

        card = ctk.CTkFrame(parent, fg_color=SURFACE_CARD, corner_radius=16, border_width=1, border_color=BORDER_SUBTLE)
        card.pack(fill="both", expand=True, pady=(10, 0))

        canvas = tk.Canvas(card, height=118, bg=SURFACE_CARD, highlightthickness=0, bd=0)
        canvas.pack(fill="both", expand=True, padx=14, pady=8)
        self._link_canvas = canvas
        self._animate_connection_visualizer()

    def _animate_connection_visualizer(self) -> None:
        canvas = self._link_canvas
        if canvas is None or self._current_view != "Inicio":
            self._link_anim_after_id = None
            return
        try:
            if not canvas.winfo_exists():
                self._link_anim_after_id = None
                return
        except Exception:
            self._link_anim_after_id = None
            return

        # Pausar completamente el dibujado cuando la ventana está minimizada a la bandeja (0 % CPU)
        if not self.root.winfo_viewable():
            self._link_anim_after_id = self.root.after(600, self._animate_connection_visualizer)
            return

        w = max(560, canvas.winfo_width())
        h = max(110, canvas.winfo_height())
        cy = h // 2 - 6
        left_x = 76
        right_x = w - 82

        state_key, status_txt, mobile_lbl = resolve_connection_visual_state(
            self.ts_info,
            self.bridge_running,
            self.active_job,
            self._registered_devices_cache,
        )

        canvas.delete("all")

        # Colores según estado real
        if state_key == "connected":
            accent = SUCCESS_GREEN
            glow = "#34D399"
            rail = "#0E3A2D"
            speed = 0.022
        elif state_key == "working":
            accent = ELECTRIC_BLUE
            glow = "#7DD3FC"
            rail = "#143454"
            speed = 0.036
        elif state_key == "standby":
            accent = WARNING_AMBER
            glow = "#FCD34D"
            rail = "#3B2D12"
            speed = 0.0
        else:
            accent = DANGER_RED
            glow = "#FCA5A5"
            rail = "#3B151B"
            speed = 0.0

        # ── 1. Túnel central entre Móvil y PC ──
        tx1 = left_x + 34
        tx2 = right_x - 38
        if state_key in ("connected", "working"):
            # Raíl suave de fondo
            canvas.create_line(tx1, cy, tx2, cy, fill=rail, width=6, capstyle=tk.ROUND)
            canvas.create_line(tx1, cy, tx2, cy, fill=accent, width=2, capstyle=tk.ROUND)

            # Haz luminoso viajando de izquierda (móvil) a derecha (PC)
            span = tx2 - tx1
            px = tx1 + span * (self._link_anim_phase % 1.0)
            beam_len = 52
            bx1 = max(tx1, px - beam_len)
            bx2 = min(tx2, px + 8)
            if bx2 > bx1:
                canvas.create_line(bx1, cy, bx2, cy, fill=accent, width=5, capstyle=tk.ROUND)
                canvas.create_line(max(tx1, px - 22), cy, bx2, cy, fill=glow, width=3, capstyle=tk.ROUND)
            canvas.create_oval(px - 4, cy - 4, px + 4, cy + 4, fill="#FFFFFF", outline=glow, width=2)

            # Segundo pulso de vuelta (PC -> móvil) cuando hay trabajo activo
            if state_key == "working":
                rx = tx2 - span * ((self._link_anim_phase + 0.5) % 1.0)
                canvas.create_line(
                    max(tx1, rx - 6),
                    cy,
                    min(tx2, rx + 36),
                    cy,
                    fill=VIOLET_BRIGHT,
                    width=3,
                    capstyle=tk.ROUND,
                )
                canvas.create_oval(rx - 3, cy - 3, rx + 3, cy + 3, fill="#FFFFFF", outline=VIOLET_PRIMARY, width=2)
        elif state_key == "standby":
            canvas.create_line(tx1, cy, tx2, cy, fill=accent, width=2, dash=(6, 6))
        else:
            mid = (tx1 + tx2) // 2
            canvas.create_line(tx1, cy, mid - 14, cy, fill=accent, width=2, dash=(4, 4))
            canvas.create_line(mid + 14, cy, tx2, cy, fill=accent, width=2, dash=(4, 4))
            canvas.create_oval(mid - 11, cy - 11, mid + 11, cy + 11, fill=rail, outline=accent, width=2)
            canvas.create_text(mid, cy, text="✕", fill=glow, font=("Segoe UI", 9, "bold"))

        # Texto de estado centrado debajo del túnel
        canvas.create_text(
            (tx1 + tx2) // 2,
            cy + 26,
            text=status_txt,
            fill=accent if state_key != "standby" else TEXT_MUTED,
            font=("Segoe UI", 9, "bold"),
        )

        # ── 2. Icono izquierdo: Móvil ──
        m_border = accent if state_key in ("connected", "working") else TEXT_MUTED
        canvas.create_oval(left_x - 28, cy - 28, left_x + 28, cy + 28, fill=SURFACE_ELEVATED, outline=m_border, width=2)
        # Silueta de smartphone
        canvas.create_rectangle(left_x - 10, cy - 16, left_x + 10, cy + 16, fill=BG_DARK, outline=TEXT_PRIMARY, width=2)
        canvas.create_line(left_x - 4, cy + 12, left_x + 4, cy + 12, fill=m_border, width=2)
        canvas.create_oval(left_x + 16, cy - 22, left_x + 26, cy - 12, fill=m_border, outline=SURFACE_CARD, width=2)
        canvas.create_text(left_x, cy + 40, text=mobile_lbl, fill=TEXT_PRIMARY, font=("Segoe UI", 9, "bold"))

        # ── 3. Icono derecho: PC / Antigravity ──
        pc_border = VIOLET_BRIGHT if state_key in ("connected", "working", "standby") else DANGER_RED
        canvas.create_oval(right_x - 28, cy - 28, right_x + 28, cy + 28, fill=SURFACE_ELEVATED, outline=pc_border, width=2)
        # Silueta de monitor + base
        canvas.create_rectangle(right_x - 16, cy - 13, right_x + 16, cy + 8, fill=BG_DARK, outline=TEXT_PRIMARY, width=2)
        canvas.create_line(right_x, cy + 8, right_x, cy + 14, fill=TEXT_PRIMARY, width=2)
        canvas.create_line(right_x - 9, cy + 14, right_x + 9, cy + 14, fill=pc_border, width=2)
        # Punto luminoso dentro de pantalla (Antigravity)
        canvas.create_oval(right_x - 4, cy - 6, right_x + 4, cy + 2, fill=ELECTRIC_BLUE if state_key != "disconnected" else DANGER_RED, outline="")
        canvas.create_text(right_x, cy + 40, text="PC · Antigravity", fill=TEXT_PRIMARY, font=("Segoe UI", 9, "bold"))

        if speed > 0.0:
            self._link_anim_phase = (self._link_anim_phase + speed) % 1.0
            self._link_anim_after_id = self.root.after(45, self._animate_connection_visualizer)
        else:
            self._link_anim_after_id = self.root.after(800, self._animate_connection_visualizer)

    def _status_row(
        self,
        parent: Any,
        *,
        ok: bool,
        title: str,
        detail: str,
        status_pill: str | None = None,
        action_text: str | None = None,
        action_cmd: Any = None,
    ) -> None:
        ctk = self.ctk
        row = ctk.CTkFrame(parent, fg_color=SURFACE_ELEVATED, corner_radius=12)
        row.pack(fill="x", padx=14, pady=3)
        ctk.CTkLabel(
            row,
            text="●",
            font=ctk.CTkFont(size=13, weight="bold"),
            text_color=SUCCESS_GREEN if ok else WARNING_AMBER,
            width=20,
        ).pack(side="left", padx=(10, 4), pady=7)

        text_col = ctk.CTkFrame(row, fg_color="transparent")
        text_col.pack(side="left", fill="x", expand=True, pady=6)
        ctk.CTkLabel(text_col, text=title, font=ctk.CTkFont(family="Segoe UI", size=12, weight="bold"), text_color=TEXT_PRIMARY).pack(anchor="w")
        ctk.CTkLabel(text_col, text=detail, font=ctk.CTkFont(family="Segoe UI", size=11), text_color=TEXT_MUTED).pack(anchor="w")

        if action_text and action_cmd:
            ctk.CTkButton(
                row,
                text=action_text,
                height=28,
                width=100,
                corner_radius=10,
                fg_color=ELECTRIC_BLUE_HOVER,
                hover_color=ELECTRIC_BLUE,
                font=ctk.CTkFont(family="Segoe UI", size=11, weight="bold"),
                command=action_cmd,
            ).pack(side="right", padx=10)
        elif status_pill:
            ctk.CTkLabel(
                row,
                text=status_pill,
                font=ctk.CTkFont(family="Segoe UI", size=11, weight="bold"),
                fg_color="#0A2820" if ok else "#2A1F0A",
                text_color=SUCCESS_GREEN if ok else WARNING_AMBER,
                corner_radius=10,
                padx=10,
                pady=3,
            ).pack(side="right", padx=10)

    # ── 2. Pestaña Proyectos (Continuidad + Exclusiones en 1 clic) ──────────
    def _build_projects_tab(self) -> None:
        ctk = self.ctk
        top = ctk.CTkFrame(self.content, fg_color="transparent")
        top.pack(fill="x", pady=(0, 8))
        ctk.CTkLabel(
            top,
            text="Proyectos detectados · Memoria compartida y visibilidad móvil",
            font=ctk.CTkFont(family="Segoe UI", size=12, weight="bold"),
            text_color=ELECTRIC_BLUE,
        ).pack(side="left")
        ctk.CTkButton(
            top,
            text="Actualizar",
            width=84,
            height=28,
            corner_radius=10,
            fg_color=SURFACE_CARD,
            hover_color=SURFACE_ELEVATED,
            text_color=ELECTRIC_BLUE,
            font=ctk.CTkFont(family="Segoe UI", size=11, weight="bold"),
            command=lambda: self.show_tab("Proyectos"),
        ).pack(side="right")

        projects = discover_projects_for_gui(self.cfg_path)
        if not projects:
            empty = ctk.CTkFrame(self.content, fg_color=SURFACE_CARD, corner_radius=16, border_width=1, border_color=BORDER_SUBTLE)
            empty.pack(fill="x", pady=8)
            ctk.CTkLabel(
                empty,
                text="No se encontraron proyectos en las carpetas raíz autorizadas.",
                font=ctk.CTkFont(family="Segoe UI", size=12),
                text_color=TEXT_MUTED,
            ).pack(anchor="w", padx=16, pady=18)
            return

        scroll = ctk.CTkScrollableFrame(self.content, fg_color="transparent")
        scroll.pack(fill="both", expand=True)

        for proj in projects:
            card = ctk.CTkFrame(scroll, fg_color=SURFACE_CARD, corner_radius=14, border_width=1, border_color=BORDER_SUBTLE)
            card.pack(fill="x", pady=4)

            row1 = ctk.CTkFrame(card, fg_color="transparent")
            row1.pack(fill="x", padx=14, pady=(10, 4))
            ctk.CTkLabel(
                row1,
                text=proj["name"],
                font=ctk.CTkFont(family="Segoe UI", size=13, weight="bold"),
                text_color=TEXT_PRIMARY if not proj["excluded"] else TEXT_MUTED,
            ).pack(side="left")
            ctk.CTkButton(
                row1,
                text="Abrir carpeta",
                width=96,
                height=26,
                corner_radius=8,
                fg_color=SURFACE_ELEVATED,
                hover_color="#233154",
                text_color=ELECTRIC_BLUE,
                font=ctk.CTkFont(family="Segoe UI", size=11, weight="bold"),
                command=lambda p=proj["path"]: self._open_folder_in_explorer(Path(p)),
            ).pack(side="right")

            row2 = ctk.CTkFrame(card, fg_color="transparent")
            row2.pack(fill="x", padx=14, pady=(2, 10))

            cont_var = ctk.BooleanVar(value=proj["continuity_enabled"])
            ctk.CTkSwitch(
                row2,
                text="Memoria compartida",
                variable=cont_var,
                progress_color=VIOLET_PRIMARY,
                font=ctk.CTkFont(family="Segoe UI", size=11),
                command=lambda p=proj, v=cont_var: self._on_toggle_continuity(p, v.get()),
            ).pack(side="left", padx=(0, 18))

            vis_var = ctk.BooleanVar(value=not proj["excluded"])
            ctk.CTkSwitch(
                row2,
                text="Visible en móvil",
                variable=vis_var,
                progress_color=SUCCESS_GREEN,
                font=ctk.CTkFont(family="Segoe UI", size=11),
                command=lambda p=proj, v=vis_var: self._on_toggle_visible(p, v.get()),
            ).pack(side="left")

    # ── 3. Pestaña Vincular (QR + Dispositivos vinculados con Revocar) ──────
    def _build_pair_tab(self) -> None:
        ctk = self.ctk
        scroll = ctk.CTkScrollableFrame(self.content, fg_color="transparent")
        scroll.pack(fill="both", expand=True)

        card_qr = ctk.CTkFrame(scroll, fg_color=SURFACE_CARD, corner_radius=16, border_width=1, border_color=BORDER_SUBTLE)
        card_qr.pack(fill="x", pady=(0, 12))

        ctk.CTkLabel(
            card_qr,
            text="Vincular Nexus IA Mobile por código QR",
            font=ctk.CTkFont(family="Segoe UI", size=14, weight="bold"),
            text_color=VIOLET_BRIGHT,
        ).pack(anchor="w", padx=16, pady=(14, 2))
        ctk.CTkLabel(
            card_qr,
            text="Abre Nexus IA en tu móvil → Ajustes → Detalles → «Escanear código QR de Nexus IA Windows».",
            font=ctk.CTkFont(family="Segoe UI", size=11),
            text_color=TEXT_MUTED,
            wraplength=580,
        ).pack(anchor="w", padx=16, pady=(0, 10))

        qr_box = ctk.CTkFrame(card_qr, fg_color="#FFFFFF", corner_radius=16)
        qr_box.pack(pady=(2, 8))
        self.qr_label = ctk.CTkLabel(qr_box, text="Generando código QR…", text_color="#0F172A", padx=10, pady=10)
        self.qr_label.pack()

        qr_btns = ctk.CTkFrame(card_qr, fg_color="transparent")
        qr_btns.pack(pady=(0, 8))
        ctk.CTkButton(
            qr_btns,
            text="Regenerar QR (5 min)",
            height=34,
            corner_radius=10,
            fg_color=VIOLET_PRIMARY,
            hover_color=VIOLET_HOVER,
            font=ctk.CTkFont(family="Segoe UI", size=12, weight="bold"),
            command=lambda: self.generate_qr(silent=False),
        ).pack(side="left", padx=6)
        ctk.CTkButton(
            qr_btns,
            text="Ampliar QR",
            height=34,
            corner_radius=10,
            fg_color=SURFACE_ELEVATED,
            hover_color="#233154",
            text_color=ELECTRIC_BLUE,
            font=ctk.CTkFont(family="Segoe UI", size=12, weight="bold"),
            command=self.open_large_qr_popup,
        ).pack(side="left", padx=6)
        ctk.CTkButton(
            qr_btns,
            text="Descargar app móvil (QR)",
            height=34,
            corner_radius=10,
            fg_color=SURFACE_ELEVATED,
            hover_color="#233154",
            text_color=SUCCESS_GREEN,
            font=ctk.CTkFont(family="Segoe UI", size=12, weight="bold"),
            command=self.open_android_download_qr_popup,
        ).pack(side="left", padx=6)

        self.lbl_qr_info = ctk.CTkLabel(card_qr, text="", font=ctk.CTkFont(size=11), text_color=TEXT_MUTED)
        self.lbl_qr_info.pack(pady=(0, 12))

        # Dispositivos vinculados (con Renombrar, Revocar y Eliminar revocados + hora local)
        card_reg = ctk.CTkFrame(scroll, fg_color=SURFACE_CARD, corner_radius=16, border_width=1, border_color=BORDER_SUBTLE)
        card_reg.pack(fill="x", pady=(0, 12))
        ctk.CTkLabel(
            card_reg,
            text="Dispositivos vinculados",
            font=ctk.CTkFont(family="Segoe UI", size=14, weight="bold"),
            text_color=VIOLET_BRIGHT,
        ).pack(anchor="w", padx=16, pady=(14, 8))

        devices = fetch_registered_devices(self.cfg_path)
        if not devices:
            ctk.CTkLabel(
                card_reg,
                text="Aún no hay dispositivos vinculados por código QR.",
                font=ctk.CTkFont(family="Segoe UI", size=11),
                text_color=TEXT_MUTED,
            ).pack(anchor="w", padx=16, pady=(0, 12))
        else:
            for dev in devices[:8]:
                drow = ctk.CTkFrame(card_reg, fg_color=SURFACE_ELEVATED, corner_radius=10)
                drow.pack(fill="x", padx=14, pady=3)
                dcol = ctk.CTkFrame(drow, fg_color="transparent")
                dcol.pack(side="left", fill="x", expand=True, padx=10, pady=6)
                seen = format_iso_to_local(dev["last_seen_at"] or dev["created_at"])
                st_txt = "Activo" if dev["active"] else "Revocado"
                ctk.CTkLabel(
                    dcol,
                    text=f"{'●' if dev['active'] else '○'} {dev['name']} ({st_txt})",
                    font=ctk.CTkFont(family="Segoe UI", size=12, weight="bold"),
                    text_color=SUCCESS_GREEN if dev["active"] else TEXT_MUTED,
                ).pack(anchor="w")
                ctk.CTkLabel(
                    dcol,
                    text=f"Última actividad: {seen}",
                    font=ctk.CTkFont(family="Segoe UI", size=10),
                    text_color=TEXT_MUTED,
                ).pack(anchor="w")

                dbtn_box = ctk.CTkFrame(drow, fg_color="transparent")
                dbtn_box.pack(side="right", padx=8)
                ctk.CTkButton(
                    dbtn_box,
                    text="Renombrar",
                    width=78,
                    height=26,
                    corner_radius=8,
                    fg_color=SURFACE_CARD,
                    hover_color="#233154",
                    text_color=ELECTRIC_BLUE,
                    font=ctk.CTkFont(family="Segoe UI", size=10, weight="bold"),
                    command=lambda d=dev: self._rename_device_clicked(d),
                ).pack(side="left", padx=(0, 6))
                if dev["active"]:
                    ctk.CTkButton(
                        dbtn_box,
                        text="Revocar",
                        width=70,
                        height=26,
                        corner_radius=8,
                        fg_color=DANGER_RED,
                        hover_color=DANGER_RED_HOVER,
                        font=ctk.CTkFont(family="Segoe UI", size=10, weight="bold"),
                        command=lambda d=dev: self._revoke_device_clicked(d),
                    ).pack(side="left")
                else:
                    ctk.CTkButton(
                        dbtn_box,
                        text="Eliminar",
                        width=70,
                        height=26,
                        corner_radius=8,
                        fg_color=SURFACE_CARD,
                        hover_color=DANGER_RED,
                        text_color=TEXT_MUTED,
                        font=ctk.CTkFont(family="Segoe UI", size=10, weight="bold"),
                        command=lambda d=dev: self._delete_revoked_device_clicked(d),
                    ).pack(side="left")
            ctk.CTkFrame(card_reg, fg_color="transparent", height=8).pack()

        # Autorización de IPs de red privada (priorizando móviles Android/iOS en línea)
        card_ips = ctk.CTkFrame(scroll, fg_color=SURFACE_CARD, corner_radius=16, border_width=1, border_color=BORDER_SUBTLE)
        card_ips.pack(fill="x")
        ctk.CTkLabel(
            card_ips,
            text="Nodos móviles en tu red privada",
            font=ctk.CTkFont(family="Segoe UI", size=14, weight="bold"),
            text_color=VIOLET_BRIGHT,
        ).pack(anchor="w", padx=16, pady=(14, 4))
        ips = self.cfg.get("allowed_client_ips") or []
        ctk.CTkLabel(
            card_ips,
            text="IPs autorizadas: " + (", ".join(ips) if ips else "Ninguna todavía"),
            font=ctk.CTkFont(family="Segoe UI", size=11),
            text_color=SUCCESS_GREEN if ips else TEXT_MUTED,
        ).pack(anchor="w", padx=16, pady=(0, 8))

        peers = sort_mobile_peers_first(list(self.ts_info.get("peers") or []))
        peer_labels = [
            f"{p['ip']}  ({p['hostname']} · {p['os']}{' · en línea' if p['online'] else ''})"
            for p in peers
        ] or ["Sin nodos detectados todavía"]
        self.peer_var = ctk.StringVar(value=peer_labels[0])

        peer_row = ctk.CTkFrame(card_ips, fg_color="transparent")
        peer_row.pack(fill="x", padx=16, pady=(0, 14))
        ctk.CTkOptionMenu(
            peer_row,
            values=peer_labels,
            variable=self.peer_var,
            fg_color=SURFACE_ELEVATED,
            button_color=VIOLET_PRIMARY,
            button_hover_color=VIOLET_HOVER,
            dropdown_fg_color=SURFACE_CARD,
            corner_radius=10,
            height=34,
        ).pack(side="left", fill="x", expand=True, padx=(0, 10))
        ctk.CTkButton(
            peer_row,
            text="Autorizar IP",
            height=34,
            corner_radius=10,
            fg_color=SUCCESS_GREEN,
            hover_color=SUCCESS_GREEN_HOVER,
            text_color=BG_DARK,
            font=ctk.CTkFont(family="Segoe UI", size=12, weight="bold"),
            command=self.authorize_selected_peer,
        ).pack(side="right")

        self.generate_qr(silent=True)

    # ── 4. Pestaña Actividad móvil (con Abrir carpeta + Copiar resumen) ─────
    def _build_activity_tab(self) -> None:
        ctk = self.ctk
        top = ctk.CTkFrame(self.content, fg_color="transparent")
        top.pack(fill="x", pady=(0, 8))
        ctk.CTkLabel(
            top,
            text="Últimos trabajos realizados desde Nexus IA Mobile",
            font=ctk.CTkFont(family="Segoe UI", size=13, weight="bold"),
            text_color=ELECTRIC_BLUE,
        ).pack(side="left")
        ctk.CTkButton(
            top,
            text="Actualizar",
            width=84,
            height=28,
            corner_radius=10,
            fg_color=SURFACE_CARD,
            hover_color=SURFACE_ELEVATED,
            text_color=ELECTRIC_BLUE,
            font=ctk.CTkFont(family="Segoe UI", size=11, weight="bold"),
            command=lambda: self.show_tab("Actividad"),
        ).pack(side="right")

        items = fetch_recent_mobile_activity(self.cfg_path, limit=8)
        if not items:
            empty = ctk.CTkFrame(self.content, fg_color=SURFACE_CARD, corner_radius=16, border_width=1, border_color=BORDER_SUBTLE)
            empty.pack(fill="x", pady=8)
            ctk.CTkLabel(
                empty,
                text="Todavía no hay trabajos registrados desde el móvil.\nCuando envíes una instrucción desde Nexus IA Mobile, aquí verás el resumen al volver al PC.",
                font=ctk.CTkFont(family="Segoe UI", size=12),
                text_color=TEXT_MUTED,
                justify="left",
                wraplength=580,
            ).pack(anchor="w", padx=16, pady=18)
            return

        scroll = ctk.CTkScrollableFrame(self.content, fg_color="transparent")
        scroll.pack(fill="both", expand=True)

        for item in items:
            card = ctk.CTkFrame(scroll, fg_color=SURFACE_CARD, corner_radius=14, border_width=1, border_color=BORDER_SUBTLE)
            card.pack(fill="x", pady=5)

            st = item["status"]
            icon = "✓" if st == "completed" else ("✗" if st == "failed" else "⏳")
            col = SUCCESS_GREEN if st == "completed" else (DANGER_RED if st == "failed" else ELECTRIC_BLUE)
            when = format_iso_to_local(item["finished_at"] or item["created_at"])

            hrow = ctk.CTkFrame(card, fg_color="transparent")
            hrow.pack(fill="x", padx=14, pady=(10, 4))
            ctk.CTkLabel(
                hrow,
                text=f"{icon}  {item['project_id']}  ·  {when}",
                font=ctk.CTkFont(family="Segoe UI", size=12, weight="bold"),
                text_color=col,
            ).pack(side="left")

            btns = ctk.CTkFrame(hrow, fg_color="transparent")
            btns.pack(side="right")
            ctk.CTkButton(
                btns,
                text="Abrir carpeta",
                height=26,
                width=90,
                corner_radius=8,
                fg_color=SURFACE_ELEVATED,
                hover_color="#233154",
                text_color=ELECTRIC_BLUE,
                font=ctk.CTkFont(family="Segoe UI", size=11, weight="bold"),
                command=lambda pid=item["project_id"]: self._open_project_by_id(pid),
            ).pack(side="left", padx=(0, 5))
            ctk.CTkButton(
                btns,
                text="Copiar resumen",
                height=26,
                width=102,
                corner_radius=8,
                fg_color=SURFACE_ELEVATED,
                hover_color=VIOLET_PRIMARY,
                font=ctk.CTkFont(family="Segoe UI", size=11, weight="bold"),
                command=lambda it=item: self._copy_mobile_summary(it),
            ).pack(side="left", padx=(0, 5))
            ctk.CTkButton(
                btns,
                text="Eliminar",
                height=26,
                width=68,
                corner_radius=8,
                fg_color=SURFACE_ELEVATED,
                hover_color=DANGER_RED,
                text_color=TEXT_MUTED,
                font=ctk.CTkFont(family="Segoe UI", size=11, weight="bold"),
                command=lambda jid=item["id"]: self._delete_activity_item(jid),
            ).pack(side="left")

            if item["prompt"]:
                pr = item["prompt"] if len(item["prompt"]) <= 180 else item["prompt"][:177] + "…"
                ctk.CTkLabel(
                    card,
                    text=f"Pedido desde móvil: {pr}",
                    font=ctk.CTkFont(family="Segoe UI", size=12),
                    text_color=TEXT_PRIMARY,
                    justify="left",
                    wraplength=580,
                ).pack(anchor="w", padx=14, pady=(2, 2))

            sr = clean_markdown_to_plain_text(item["summary"] or item["error_message"]) or "(Sin resumen textual)"
            sp = sr if len(sr) <= 320 else sr[:317] + "…"
            ctk.CTkLabel(
                card,
                text=sp,
                font=ctk.CTkFont(family="Segoe UI", size=11),
                text_color=TEXT_MUTED,
                justify="left",
                wraplength=580,
            ).pack(anchor="w", padx=14, pady=(0, 12))

    # ── Asistente guiado de 4 pasos ─────────────────────────────────────────
    def show_wizard(self, step: int) -> None:
        ctk = self.ctk
        self._current_view = "wizard"
        self._wizard_step = max(1, min(4, step))
        self._clear_content()
        self._refresh_data()

        card = ctk.CTkFrame(self.content, fg_color=SURFACE_CARD, corner_radius=16, border_width=1, border_color=BORDER_SUBTLE)
        card.pack(fill="both", expand=True)

        pbar = ctk.CTkProgressBar(card, progress_color=VIOLET_PRIMARY, fg_color=BG_DARK, height=6, corner_radius=4)
        pbar.set(self._wizard_step / 4.0)
        pbar.pack(fill="x", padx=18, pady=(16, 8))

        ctk.CTkLabel(
            card,
            text=f"Asistente de configuración · Paso {self._wizard_step} de 4",
            font=ctk.CTkFont(family="Segoe UI", size=12, weight="bold"),
            text_color=ELECTRIC_BLUE,
        ).pack(anchor="w", padx=18, pady=(0, 8))

        if self._wizard_step == 1:
            ctk.CTkLabel(card, text="1. Preparar tu PC Windows 11", font=ctk.CTkFont(size=16, weight="bold"), text_color=TEXT_PRIMARY).pack(anchor="w", padx=18)
            ctk.CTkLabel(
                card,
                text="Sin VPN externa ni puertos abiertos: Nexus IA activa su propio túnel privado cifrado.",
                font=ctk.CTkFont(size=12),
                text_color=TEXT_MUTED,
            ).pack(anchor="w", padx=18, pady=(2, 12))
            self._status_row(card, ok=self.agy_ok, title="Google Antigravity", detail=self.agy_ver)
            dns = self.ts_info.get("dns_name") or ""
            t_ok = bool(self.ts_info.get("connected") and dns)
            self._status_row(
                card,
                ok=t_ok,
                title="Túnel privado embebido",
                detail=f"https://{dns}" if t_ok else "Pulsa para iniciar sesión una vez en el navegador",
                action_text=None if t_ok else "Conectar túnel",
                action_cmd=None if t_ok else self.start_embedded_tunnel,
            )
            self._status_row(
                card,
                ok=self.bridge_running,
                title="Nexus IA Bridge",
                detail="En ejecución" if self.bridge_running else "Detenido",
                action_text=None if self.bridge_running else "Iniciar",
                action_cmd=None if self.bridge_running else self.start_bridge,
            )
        elif self._wizard_step == 2:
            ctk.CTkLabel(card, text="2. Carpeta de proyectos", font=ctk.CTkFont(size=16, weight="bold"), text_color=TEXT_PRIMARY).pack(anchor="w", padx=18)
            roots = self.cfg.get("authorized_roots") or []
            ctk.CTkLabel(
                card,
                text="\n".join(roots) if roots else "Ninguna carpeta configurada",
                font=ctk.CTkFont(size=13, weight="bold"),
                text_color=SUCCESS_GREEN,
                wraplength=580,
            ).pack(anchor="w", padx=18, pady=14)
            ctk.CTkButton(
                card,
                text="Elegir carpeta de proyectos…",
                height=36,
                corner_radius=10,
                fg_color=SURFACE_ELEVATED,
                hover_color="#233154",
                command=self.choose_project_root,
            ).pack(anchor="w", padx=18)
        elif self._wizard_step == 3:
            ctk.CTkLabel(card, text="3. Instalar y vincular Nexus IA Mobile", font=ctk.CTkFont(size=16, weight="bold"), text_color=TEXT_PRIMARY).pack(anchor="w", padx=18)
            ctk.CTkLabel(
                card,
                text="Escanea este código desde Nexus IA Mobile (Inicio → Escanear QR del PC). Si aún no tienes la app móvil, pulsa el botón verde de abajo.",
                font=ctk.CTkFont(size=11),
                text_color=TEXT_MUTED,
                wraplength=580,
                justify="left",
            ).pack(anchor="w", padx=18, pady=(2, 6))
            qr_box = ctk.CTkFrame(card, fg_color="#FFFFFF", corner_radius=16)
            qr_box.pack(pady=6)
            self.qr_label = ctk.CTkLabel(qr_box, text="Generando QR…", text_color="#0F172A", padx=10, pady=10)
            self.qr_label.pack()
            self.lbl_qr_info = ctk.CTkLabel(card, text="", font=ctk.CTkFont(size=11), text_color=TEXT_MUTED)
            self.lbl_qr_info.pack()

            w3_btns = ctk.CTkFrame(card, fg_color="transparent")
            w3_btns.pack(pady=(6, 6))
            ctk.CTkButton(
                w3_btns,
                text="¿No tienes la app móvil? Descargar (QR)",
                height=32,
                corner_radius=10,
                fg_color=SURFACE_ELEVATED,
                hover_color="#233154",
                text_color=SUCCESS_GREEN,
                font=ctk.CTkFont(family="Segoe UI", size=11, weight="bold"),
                command=self.open_android_download_qr_popup,
            ).pack(side="left", padx=4)
            ctk.CTkButton(
                w3_btns,
                text="Regenerar QR",
                height=32,
                corner_radius=10,
                fg_color=SURFACE_ELEVATED,
                hover_color="#233154",
                text_color=ELECTRIC_BLUE,
                font=ctk.CTkFont(family="Segoe UI", size=11, weight="bold"),
                command=lambda: self.generate_qr(silent=False),
            ).pack(side="left", padx=4)

            peers = sort_mobile_peers_first(list(self.ts_info.get("peers") or []))
            peer_labels = [
                f"{p['ip']}  ({p['hostname']} · {p['os']}{' · en línea' if p['online'] else ''})"
                for p in peers
            ] or ["Cuando escanees el QR tu móvil aparecerá aquí"]
            self.peer_var = ctk.StringVar(value=peer_labels[0])
            w3_peer = ctk.CTkFrame(card, fg_color="transparent")
            w3_peer.pack(fill="x", padx=18, pady=(4, 0))
            ctk.CTkOptionMenu(
                w3_peer,
                values=peer_labels,
                variable=self.peer_var,
                fg_color=SURFACE_ELEVATED,
                button_color=VIOLET_PRIMARY,
                button_hover_color=VIOLET_HOVER,
                dropdown_fg_color=SURFACE_CARD,
                corner_radius=10,
                height=32,
            ).pack(side="left", fill="x", expand=True, padx=(0, 8))
            ctk.CTkButton(
                w3_peer,
                text="Autorizar móvil",
                height=32,
                corner_radius=10,
                fg_color=SUCCESS_GREEN,
                hover_color=SUCCESS_GREEN_HOVER,
                text_color=BG_DARK,
                font=ctk.CTkFont(family="Segoe UI", size=11, weight="bold"),
                command=self.authorize_selected_peer,
            ).pack(side="right")

            self.generate_qr(silent=True)
        else:
            ctk.CTkLabel(card, text="4. ¡Todo listo!", font=ctk.CTkFont(size=18, weight="bold"), text_color=SUCCESS_GREEN).pack(anchor="w", padx=18, pady=(6, 8))
            ctk.CTkLabel(
                card,
                text="Ya puedes cerrar esta ventana: Nexus IA seguirá activo en la bandeja del sistema (junto al reloj) listo para recibir tus instrucciones desde el móvil.",
                font=ctk.CTkFont(size=12),
                text_color=TEXT_PRIMARY,
                justify="left",
                wraplength=580,
            ).pack(anchor="w", padx=18, pady=(0, 14))
            ctk.CTkButton(
                card,
                text="Activar inicio automático Windows",
                height=36,
                corner_radius=10,
                fg_color=ELECTRIC_BLUE_HOVER,
                hover_color=ELECTRIC_BLUE,
                command=self.install_autostart,
            ).pack(anchor="w", padx=18)

        nav = ctk.CTkFrame(card, fg_color="transparent")
        nav.pack(side="bottom", fill="x", padx=18, pady=16)
        if self._wizard_step > 1:
            ctk.CTkButton(
                nav,
                text="← Atrás",
                width=100,
                height=36,
                corner_radius=10,
                fg_color=SURFACE_ELEVATED,
                hover_color="#233154",
                command=lambda: self.show_wizard(self._wizard_step - 1),
            ).pack(side="left")
        if self._wizard_step < 4:
            ctk.CTkButton(
                nav,
                text="Siguiente →",
                width=130,
                height=36,
                corner_radius=10,
                fg_color=VIOLET_PRIMARY,
                hover_color=VIOLET_HOVER,
                font=ctk.CTkFont(size=12, weight="bold"),
                command=lambda: self.show_wizard(self._wizard_step + 1),
            ).pack(side="right")
        else:
            ctk.CTkButton(
                nav,
                text="Ir al inicio",
                width=130,
                height=36,
                corner_radius=10,
                fg_color=SUCCESS_GREEN,
                hover_color=SUCCESS_GREEN_HOVER,
                text_color=BG_DARK,
                font=ctk.CTkFont(size=12, weight="bold"),
                command=lambda: self.show_tab("Inicio"),
            ).pack(side="right")

    # ── Acciones ────────────────────────────────────────────────────────────
    def refresh_status(self) -> None:
        self._refresh_data()
        if self._current_view == "wizard":
            self.show_wizard(self._wizard_step)
        else:
            self.show_tab(self._current_view)
        now = datetime.now().strftime("%H:%M:%S")
        self.status_bar.configure(text=f"Estado actualizado a las {now}", text_color=ELECTRIC_BLUE)

    def _cancel_active_job(self, job_id: str) -> None:
        if not messagebox.askyesno("Cancelar trabajo", "¿Quieres cancelar el trabajo móvil que está en ejecución?"):
            return
        ok, msg = cancel_active_job_local(self.cfg_path, job_id)
        self.status_bar.configure(text=msg, text_color=SUCCESS_GREEN if ok else DANGER_RED)
        self.root.after(1000, self.refresh_status)

    def _show_diagnostics_dialog(self) -> None:
        """Ventana modal oscura con barra animada y comprobación real paso a paso."""
        ctk = self.ctk
        win = ctk.CTkToplevel(self.root)
        win.title(f"Diagnóstico · Nexus IA v{__version__}")
        win.geometry("480x410")
        win.configure(fg_color=BG_DARK)
        win.resizable(False, False)
        win.attributes("-topmost", True)
        ico = _find_nexus_icon_path()
        if ico:
            try:
                win.after(150, lambda: win.iconbitmap(str(ico)))
            except Exception:
                pass

        head = ctk.CTkFrame(win, fg_color="transparent")
        head.pack(fill="x", padx=20, pady=(16, 8))
        ctk.CTkLabel(
            head,
            text="Diagnóstico del sistema",
            font=ctk.CTkFont(family="Segoe UI", size=16, weight="bold"),
            text_color=TEXT_PRIMARY,
        ).pack(anchor="w")
        status_lbl = ctk.CTkLabel(
            head,
            text="Comprobando todos los componentes en tiempo real…",
            font=ctk.CTkFont(family="Segoe UI", size=11),
            text_color=ELECTRIC_BLUE,
        )
        status_lbl.pack(anchor="w", pady=(2, 6))

        pbar = ctk.CTkProgressBar(
            head,
            mode="indeterminate",
            progress_color=ELECTRIC_BLUE,
            fg_color=SURFACE_CARD,
            height=8,
            corner_radius=6,
        )
        pbar.pack(fill="x")
        pbar.start()

        card = ctk.CTkFrame(win, fg_color=SURFACE_CARD, corner_radius=14, border_width=1, border_color=BORDER_SUBTLE)
        card.pack(fill="both", expand=True, padx=20, pady=8)

        check_names = [
            ("agy", "Google Antigravity"),
            ("bridge", "Puente Nexus IA"),
            ("tunnel", "Conexión privada"),
            ("db", "Base de datos SQLite"),
            ("autostart", "Inicio automático Windows"),
        ]
        row_widgets: dict[str, tuple[Any, Any]] = {}
        for key, label in check_names:
            r = ctk.CTkFrame(card, fg_color=SURFACE_ELEVATED, corner_radius=10)
            r.pack(fill="x", padx=12, pady=4)
            ctk.CTkLabel(
                r,
                text=label,
                font=ctk.CTkFont(family="Segoe UI", size=12, weight="bold"),
                text_color=TEXT_PRIMARY,
            ).pack(side="left", padx=10, pady=8)
            val_lbl = ctk.CTkLabel(
                r,
                text="⏳ Comprobando…",
                font=ctk.CTkFont(family="Segoe UI", size=11),
                text_color=TEXT_MUTED,
            )
            val_lbl.pack(side="right", padx=10, pady=8)
            row_widgets[key] = (r, val_lbl)

        report_lines: list[str] = [f"Nexus IA para Windows v{__version__}"]

        btns = ctk.CTkFrame(win, fg_color="transparent")
        btns.pack(fill="x", padx=20, pady=(6, 16))
        copy_btn = ctk.CTkButton(
            btns,
            text="Copiar informe",
            height=34,
            corner_radius=10,
            fg_color=SURFACE_ELEVATED,
            hover_color="#233154",
            text_color=ELECTRIC_BLUE,
            font=ctk.CTkFont(family="Segoe UI", size=12, weight="bold"),
            state="disabled",
            command=lambda: self._copy_diag_report("\n".join(report_lines)),
        )
        copy_btn.pack(side="left")
        ctk.CTkButton(
            btns,
            text="Cerrar",
            width=110,
            height=34,
            corner_radius=10,
            fg_color=VIOLET_PRIMARY,
            hover_color=VIOLET_HOVER,
            font=ctk.CTkFont(family="Segoe UI", size=12, weight="bold"),
            command=win.destroy,
        ).pack(side="right")

        def _set_row(key: str, ok: bool, txt: str) -> None:
            if not win.winfo_exists():
                return
            _r, lbl = row_widgets[key]
            lbl.configure(text=("✓ " if ok else "✗ ") + txt, text_color=SUCCESS_GREEN if ok else WARNING_AMBER)

        def _worker() -> None:
            import time

            cfg = load_json_config(self.cfg_path)
            port = int(cfg.get("port") or 8765)

            agy_ok, agy_ver = detect_agy_installed()
            report_lines.append(f"• Google Antigravity: {'OK (' + agy_ver + ')' if agy_ok else 'No encontrado'}")
            win.after(0, lambda: _set_row("agy", agy_ok, agy_ver if agy_ok else "No encontrado"))
            time.sleep(0.18)

            bridge_ok = is_port_open("127.0.0.1", port)
            report_lines.append(f"• Puente Nexus IA (127.0.0.1:{port}): {'Activo' if bridge_ok else 'Detenido'}")
            win.after(0, lambda: _set_row("bridge", bridge_ok, "Activo" if bridge_ok else "Detenido"))
            time.sleep(0.18)

            ts_info = detect_private_tunnel_info(check_process=True)
            t_ok = bool(ts_info.get("connected") and ts_info.get("dns_name"))
            t_txt = ts_info.get("dns_name", "") if t_ok else "Desconectada"
            report_lines.append(f"• Conexión privada: {'Activa (' + t_txt + ')' if t_ok else 'Desconectada'}")
            win.after(0, lambda: _set_row("tunnel", t_ok, "Activa" if t_ok else "Desconectada"))
            time.sleep(0.18)

            db_ok = resolve_db_path(cfg, self.cfg_path).exists()
            report_lines.append(f"• Base de datos SQLite: {'OK' if db_ok else 'Pendiente'}")
            win.after(0, lambda: _set_row("db", db_ok, "OK" if db_ok else "Pendiente"))
            time.sleep(0.18)

            auto_ok = is_autostart_enabled()
            report_lines.append(f"• Inicio automático Windows: {'Activado' if auto_ok else 'Desactivado'}")
            win.after(0, lambda: _set_row("autostart", auto_ok, "Activado" if auto_ok else "Desactivado"))

            all_ok = agy_ok and bridge_ok and t_ok and db_ok

            def _finish() -> None:
                if not win.winfo_exists():
                    return
                pbar.stop()
                pbar.configure(mode="determinate", progress_color=SUCCESS_GREEN if all_ok else WARNING_AMBER)
                pbar.set(1.0)
                status_lbl.configure(
                    text="Diagnóstico completado · Todo funciona correctamente" if all_ok else "Diagnóstico completado · Revisa los avisos",
                    text_color=SUCCESS_GREEN if all_ok else WARNING_AMBER,
                )
                copy_btn.configure(state="normal")

            win.after(0, _finish)

        threading.Thread(target=_worker, daemon=True).start()

    def _copy_diag_report(self, report: str) -> None:
        self.root.clipboard_clear()
        self.root.clipboard_append(report)
        self.status_bar.configure(text="Informe de diagnóstico copiado al portapapeles (sin secretos).", text_color=SUCCESS_GREEN)

    def _restart_services_clicked(self) -> None:
        self.status_bar.configure(text="Reiniciando túnel embebido y comprobando Bridge…", text_color=WARNING_AMBER)
        try:
            subprocess.run(
                ["taskkill", "/F", "/IM", "tsnet-windows.exe"],
                capture_output=True,
                timeout=5,
                creationflags=getattr(subprocess, "CREATE_NO_WINDOW", 0),
            )
        except Exception:
            pass
        port = int(self.cfg.get("port") or 8765)
        state_file = embedded_tsnet_state_dir() / "tailscaled.state"
        if state_file.exists():
            start_embedded_tsnet(port=port)
        if not is_port_open("127.0.0.1", port):
            self._start_bridge_silent()
        self.root.after(2200, self.refresh_status)

    def _toggle_autostart_switch(self) -> None:
        want = bool(self.autostart_var.get())
        ok, msg = set_autostart_enabled(want, self.cfg_path)
        self.status_bar.configure(text=msg, text_color=SUCCESS_GREEN if ok else DANGER_RED)
        self.refresh_status()

    def _on_toggle_continuity(self, proj: dict[str, Any], enable: bool) -> None:
        try:
            toggle_project_continuity(Path(proj["path"]), proj["name"], enable)
            verb = "activada" if enable else "desactivada"
            self.status_bar.configure(text=f"Memoria compartida {verb} en {proj['name']}.", text_color=SUCCESS_GREEN)
        except Exception as exc:
            messagebox.showerror("Memoria compartida", str(exc))
            self.show_tab("Proyectos")

    def _on_toggle_visible(self, proj: dict[str, Any], visible: bool) -> None:
        toggle_project_excluded(self.cfg_path, proj["name"], exclude=not visible)
        verb = "visible en el móvil" if visible else "ocultado del móvil"
        self.status_bar.configure(text=f"Proyecto {proj['name']} {verb}.", text_color=ELECTRIC_BLUE)

    def _revoke_device_clicked(self, dev: dict[str, Any]) -> None:
        if not messagebox.askyesno("Revocar dispositivo", f"¿Revocar el acceso de «{dev['name']}»?\nTendrá que volver a escanear un QR para conectarse."):
            return
        ok = revoke_registered_device(self.cfg_path, dev["id"])
        if ok:
            self.status_bar.configure(text=f"Acceso revocado para {dev['name']}.", text_color=WARNING_AMBER)
        self.show_tab("Vincular")

    def _rename_device_clicked(self, dev: dict[str, Any]) -> None:
        """Diálogo oscuro de Nexus IA para asignar un nombre humano a un dispositivo."""
        ctk = self.ctk
        win = ctk.CTkToplevel(self.root)
        win.title("Renombrar dispositivo · Nexus IA")
        win.geometry("400x190")
        win.configure(fg_color=BG_DARK)
        win.resizable(False, False)
        win.attributes("-topmost", True)
        ctk.CTkLabel(
            win,
            text="Nombre identificativo del dispositivo:",
            font=ctk.CTkFont(family="Segoe UI", size=13, weight="bold"),
            text_color=TEXT_PRIMARY,
        ).pack(anchor="w", padx=20, pady=(18, 6))
        entry = ctk.CTkEntry(
            win,
            height=36,
            corner_radius=10,
            fg_color=SURFACE_CARD,
            border_color=ELECTRIC_BLUE,
            text_color=TEXT_PRIMARY,
            placeholder_text="Ej. Poco F6 Emilio",
        )
        entry.insert(0, dev["name"])
        entry.pack(fill="x", padx=20, pady=(0, 14))
        entry.focus_set()

        def _save() -> None:
            new_name = entry.get().strip()
            if not new_name:
                return
            if rename_registered_device(self.cfg_path, dev["id"], new_name):
                self.status_bar.configure(text=f"Dispositivo renombrado a «{new_name}».", text_color=SUCCESS_GREEN)
            win.destroy()
            self.show_tab("Vincular")

        brow = ctk.CTkFrame(win, fg_color="transparent")
        brow.pack(fill="x", padx=20)
        ctk.CTkButton(brow, text="Cancelar", width=100, height=34, corner_radius=10, fg_color=SURFACE_ELEVATED, hover_color="#233154", command=win.destroy).pack(side="left")
        ctk.CTkButton(brow, text="Guardar", width=110, height=34, corner_radius=10, fg_color=VIOLET_PRIMARY, hover_color=VIOLET_HOVER, font=ctk.CTkFont(size=12, weight="bold"), command=_save).pack(side="right")

    def _delete_revoked_device_clicked(self, dev: dict[str, Any]) -> None:
        if delete_revoked_device(self.cfg_path, dev["id"]):
            self.status_bar.configure(text=f"Dispositivo revocado «{dev['name']}» eliminado de la lista.", text_color=TEXT_MUTED)
        self.show_tab("Vincular")

    def _delete_activity_item(self, job_id: str) -> None:
        if delete_mobile_activity_job(self.cfg_path, job_id):
            self.status_bar.configure(text="Resumen eliminado del historial de Actividad.", text_color=TEXT_MUTED)
        self.show_tab("Actividad")

    def _open_folder_in_explorer(self, path: Path) -> None:
        if path.exists():
            os.startfile(str(path))
        else:
            messagebox.showwarning("Carpeta no encontrada", f"No existe la ruta:\n{path}")

    def _open_project_by_id(self, project_id: str) -> None:
        p = resolve_project_path_for_activity(self.cfg_path, project_id)
        if p:
            self._open_folder_in_explorer(p)
        else:
            messagebox.showwarning("Proyecto", f"No se encontró la carpeta local para «{project_id}».")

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
        self.status_bar.configure(text="Iniciando túnel privado embebido…", text_color=ELECTRIC_BLUE)
        self.root.after(1800, self.refresh_status)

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
                uvicorn.run(app, host=bridge_cfg.host, port=bridge_cfg.port, log_level="warning", log_config=None)

            self.bridge_server_thread = threading.Thread(target=_run, daemon=True)
            self.bridge_server_thread.start()
        self.root.after(1800, self.refresh_status)

    def start_bridge(self) -> None:
        port = int(self.cfg.get("port") or 8765)
        if is_port_open("127.0.0.1", port):
            messagebox.showinfo("Nexus IA", "Nexus IA Bridge ya está en ejecución.")
            self.refresh_status()
            return
        self._start_bridge_silent()

    def install_autostart(self) -> None:
        ok, msg = set_autostart_enabled(True, self.cfg_path)
        if ok:
            messagebox.showinfo("Inicio automático", msg)
        else:
            messagebox.showwarning("Inicio automático", msg)
        self.refresh_status()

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
        sel = self.peer_var.get().strip() if hasattr(self, "peer_var") else ""
        if not sel or sel.startswith("Sin nodos"):
            messagebox.showwarning("Autorizar móvil", "No hay ningún nodo móvil seleccionado todavía.")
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
                messagebox.showwarning("Código QR", "Conecta primero el túnel privado en Inicio para generar el QR.")
            elif hasattr(self, "qr_label"):
                self.qr_label.configure(text="Conecta primero el túnel privado en Inicio.")
            return
        https_url = f"https://{dns}"
        try:
            payload = create_qr_pairing_payload(self.cfg_path, https_url)
            raw_json = json.dumps(payload, separators=(",", ":"))
            self._last_qr_payload_json = raw_json
            pil_img = build_qr_pil_image(raw_json, size_px=210)
            self._qr_ctk_img = self.ctk.CTkImage(light_image=pil_img, dark_image=pil_img, size=(210, 210))
            self.qr_label.configure(image=self._qr_ctk_img, text="")
            self.lbl_qr_info.configure(text="Válido 5 min · un solo uso · logo Nexus IA verificado")
        except Exception as exc:
            if not silent:
                messagebox.showerror("Error generando QR", str(exc))

    def open_android_download_qr_popup(self) -> None:
        """Muestra un QR público para descargar la APK de Nexus IA Mobile desde la cámara normal del teléfono."""
        ctk = self.ctk
        win = ctk.CTkToplevel(self.root)
        win.title("Descargar Nexus IA Mobile (Android)")
        win.configure(fg_color=BG_DARK)
        win.resizable(False, False)
        win.attributes("-topmost", True)
        pil_img = build_qr_pil_image(GITHUB_RELEASES_LATEST_URL, size_px=290)
        self._qr_popup_ctk_img = ctk.CTkImage(light_image=pil_img, dark_image=pil_img, size=(290, 290))
        ctk.CTkLabel(
            win,
            text="Descarga Nexus IA Mobile en tu teléfono Android",
            font=ctk.CTkFont(family="Segoe UI", size=14, weight="bold"),
            text_color=TEXT_PRIMARY,
        ).pack(padx=20, pady=(16, 4))
        ctk.CTkLabel(
            win,
            text="Escanea este código con la cámara normal de tu móvil para abrir la última versión e instalar el APK.",
            font=ctk.CTkFont(family="Segoe UI", size=11),
            text_color=TEXT_MUTED,
            wraplength=340,
            justify="center",
        ).pack(padx=20, pady=(0, 10))
        box = ctk.CTkFrame(win, fg_color="#FFFFFF", corner_radius=16)
        box.pack(padx=24, pady=4)
        ctk.CTkLabel(box, text="", image=self._qr_popup_ctk_img).pack(padx=12, pady=12)

        def _copy_link() -> None:
            self.root.clipboard_clear()
            self.root.clipboard_append(GITHUB_RELEASES_LATEST_URL)
            self.status_bar.configure(text="Enlace de descarga de Android copiado al portapapeles.", text_color=SUCCESS_GREEN)

        brow = ctk.CTkFrame(win, fg_color="transparent")
        brow.pack(fill="x", padx=24, pady=(12, 18))
        ctk.CTkButton(brow, text="Copiar enlace", height=34, corner_radius=10, fg_color=SURFACE_ELEVATED, hover_color="#233154", text_color=ELECTRIC_BLUE, command=_copy_link).pack(side="left")
        ctk.CTkButton(brow, text="Cerrar", width=110, height=34, corner_radius=10, fg_color=VIOLET_PRIMARY, hover_color=VIOLET_HOVER, command=win.destroy).pack(side="right")

    def open_large_qr_popup(self) -> None:
        if not self._last_qr_payload_json:
            self.generate_qr(silent=False)
        if not self._last_qr_payload_json:
            return
        ctk = self.ctk
        win = ctk.CTkToplevel(self.root)
        win.title("Código QR · Nexus IA")
        win.configure(fg_color=BG_DARK)
        win.resizable(False, False)
        win.attributes("-topmost", True)
        pil_img = build_qr_pil_image(self._last_qr_payload_json, size_px=340)
        self._qr_popup_ctk_img = ctk.CTkImage(light_image=pil_img, dark_image=pil_img, size=(340, 340))
        ctk.CTkLabel(
            win,
            text="Escanea desde Nexus IA Mobile → Ajustes → Detalles → Escanear QR",
            font=ctk.CTkFont(family="Segoe UI", size=12, weight="bold"),
            text_color=ELECTRIC_BLUE,
        ).pack(padx=20, pady=(16, 10))
        box = ctk.CTkFrame(win, fg_color="#FFFFFF", corner_radius=16)
        box.pack(padx=24, pady=6)
        ctk.CTkLabel(box, text="", image=self._qr_popup_ctk_img).pack(padx=12, pady=12)
        ctk.CTkButton(
            win,
            text="Cerrar",
            width=120,
            height=34,
            corner_radius=10,
            fg_color=VIOLET_PRIMARY,
            hover_color=VIOLET_HOVER,
            command=win.destroy,
        ).pack(pady=(12, 18))

    def _copy_mobile_summary(self, item: dict[str, Any]) -> None:
        text = format_mobile_summary_for_clipboard(item)
        self.root.clipboard_clear()
        self.root.clipboard_append(text)
        self.status_bar.configure(
            text=f"Resumen de {item['project_id']} copiado al portapapeles.",
            text_color=SUCCESS_GREEN,
        )

    def run(self) -> None:
        self.root.mainloop()


def launch_desktop_or_bridge(argv: list[str] | None = None) -> None:
    args = argv if argv is not None else sys.argv[1:]
    if "--bridge-only" in args:
        from .main import main as bridge_main

        cfg_path = resolve_config_path()
        cfg = load_json_config(cfg_path)
        port = int(cfg.get("port") or 8765)
        state_file = embedded_tsnet_state_dir() / "tailscaled.state"
        if state_file.exists() and not is_tsnet_windows_running():
            ext = detect_tailscale_info()
            if not (ext.get("installed") and ext.get("dns_name")):
                start_embedded_tsnet(port=port)

        os.environ.setdefault("NEXUS_CONFIG_PATH", str(cfg_path))
        os.environ.setdefault("NEXUS_IA_LOG_FILE", str(default_data_dir() / "logs" / "bridge.log"))
        sys.argv = [sys.argv[0], str(cfg_path)]
        bridge_main()
        return
    NexusDesktopApp(start_minimized=("--tray" in args)).run()


if __name__ == "__main__":
    launch_desktop_or_bridge()
