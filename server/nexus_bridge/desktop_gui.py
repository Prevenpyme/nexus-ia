"""Aplicación de escritorio de Nexus IA para Windows 11 (Fase 12A).

Ofrece una interfaz gráfica sencilla en español para que cualquier usuario pueda:
1. Ver el estado de Google Antigravity, Tailscale Serve y Nexus IA Bridge.
2. Arrancar o detener Nexus IA Bridge (y activar el arranque automático con Windows).
3. Elegir la carpeta raíz de proyectos sin editar archivos JSON.
4. Autorizar con un clic el nodo móvil Android detectado en su red Tailscale.
5. Generar un código QR de un solo uso (caducidad 5 min) para emparejar Nexus IA Mobile.
"""

from __future__ import annotations

import asyncio
import hashlib
import json
import os
import secrets
import shutil
import socket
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


def _parse_semver(raw: str) -> tuple[int, int, int]:
    clean = raw.strip().lstrip("vV").split("-", 1)[0]
    parts = clean.split(".")
    nums = [int(p) if p.isdigit() else 0 for p in parts[:3]]
    while len(nums) < 3:
        nums.append(0)
    return (nums[0], nums[1], nums[2])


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
        latest = str(data.get("tag_name") or "").strip().lstrip("vV")
        if not latest or _parse_semver(latest) <= _parse_semver(current_version):
            return None
        download_url = ""
        for asset in data.get("assets") or []:
            name = str(asset.get("name") or "")
            url = str(asset.get("browser_download_url") or "")
            if name.lower().endswith(".exe") and url.startswith("https://"):
                download_url = url
                break
        if not download_url:
            html_url = str(data.get("html_url") or "")
            if html_url.startswith("https://"):
                download_url = html_url
        return (latest, download_url) if download_url else None
    except Exception:
        return None


def default_data_dir() -> Path:
    local_app = os.environ.get("LOCALAPPDATA") or str(Path.home())
    d = Path(local_app) / "NexusIA"
    d.mkdir(parents=True, exist_ok=True)
    return d


def resolve_config_path() -> Path:
    env_cfg = os.environ.get("NEXUS_CONFIG_PATH")
    if env_cfg and Path(env_cfg).exists():
        return Path(env_cfg)
    # 1. Si estamos en el repositorio de desarrollo, usar server/config.tailscale.json
    repo_cfg = Path(__file__).resolve().parents[1] / "config.tailscale.json"
    if repo_cfg.exists():
        return repo_cfg
    # 2. En instalación independiente (NexusIA-Setup.exe), usar %LOCALAPPDATA%\NexusIA\config.tailscale.json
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
    # En modo repo, relativo a la raíz del proyecto (padre de server/)
    repo_root = cfg_path.parent.parent
    candidate = repo_root / p
    if candidate.parent.exists():
        return candidate
    return default_data_dir() / p.name


def load_json_config(cfg_path: Path) -> dict[str, Any]:
    return json.loads(cfg_path.read_text(encoding="utf-8"))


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
    """Consulta `tailscale status --json` de forma segura (sin ventanas de consola)."""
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


def ensure_tailscale_serve_configured(port: int = 8765) -> tuple[bool, str]:
    exe = shutil.which("tailscale")
    if not exe:
        return False, "Tailscale no está instalado en Windows."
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


def build_qr_photo_image(payload_text: str) -> Any:
    import qrcode
    from PIL import ImageTk

    qr = qrcode.QRCode(version=None, box_size=6, border=2)
    qr.add_data(payload_text)
    qr.make(fit=True)
    img = qr.make_image(fill_color="#0F172A", back_color="#FFFFFF").convert("RGB")
    return ImageTk.PhotoImage(img)


class NexusDesktopApp:
    """Interfaz gráfica principal de Nexus IA para Windows 11."""

    def __init__(self) -> None:
        self.cfg_path = resolve_config_path()
        self.cfg = load_json_config(self.cfg_path)
        self.bridge_server_thread: threading.Thread | None = None
        self.qr_photo_ref: Any = None
        self.ts_info: dict[str, Any] = {}

        self.root = tk.Tk()
        self.root.title(f"Nexus IA para Windows v{__version__}")
        self.root.geometry("640x740")
        self.root.configure(bg="#0B1020")
        self.root.resizable(False, False)
        self._apply_window_icon()

        self._build_ui()
        self.refresh_status()
        threading.Thread(target=self._check_updates_async, daemon=True).start()

    def _apply_window_icon(self) -> None:
        candidates = []
        meipass = getattr(sys, "_MEIPASS", None)
        if meipass:
            candidates.append(Path(meipass) / "nexus_ia.ico")
        candidates.append(Path(sys.executable).parent / "nexus_ia.ico")
        candidates.append(Path(__file__).resolve().parents[2] / "installer" / "nexus_ia.ico")
        for ico in candidates:
            if ico.exists():
                try:
                    self.root.iconbitmap(str(ico))
                    break
                except Exception:
                    pass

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
        self.update_btn.pack(fill=tk.X, pady=(0, 8))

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

    def _build_ui(self) -> None:
        style = ttk.Style()
        style.theme_use("clam")
        style.configure("Dark.TFrame", background="#0B1020")
        style.configure("Card.TFrame", background="#131B31")
        style.configure("Title.TLabel", background="#0B1020", foreground="#F8FAFC", font=("Segoe UI", 16, "bold"))
        style.configure("Sub.TLabel", background="#0B1020", foreground="#38BDF8", font=("Segoe UI", 10))
        style.configure("CardTitle.TLabel", background="#131B31", foreground="#C4B5FD", font=("Segoe UI", 11, "bold"))
        style.configure("Body.TLabel", background="#131B31", foreground="#E2E8F0", font=("Segoe UI", 9))

        main = ttk.Frame(self.root, style="Dark.TFrame", padding=16)
        main.pack(fill=tk.BOTH, expand=True)

        ttk.Label(main, text=f"Nexus IA · Windows 11 (v{__version__})", style="Title.TLabel").pack(anchor="w")
        ttk.Label(main, text="Tu inteligencia artificial, siempre contigo.", style="Sub.TLabel").pack(anchor="w", pady=(0, 12))
        self.update_btn = tk.Button(main, bg="#F59E0B", fg="#0B1020", font=("Segoe UI", 9, "bold"), relief="flat", padx=10, pady=6)

        # 1. Tarjeta de estado
        card_status = ttk.Frame(main, style="Card.TFrame", padding=12)
        card_status.pack(fill=tk.X, pady=6)
        ttk.Label(card_status, text="1. Estado del sistema", style="CardTitle.TLabel").pack(anchor="w")
        self.lbl_agy = ttk.Label(card_status, text="Google Antigravity: comprobando…", style="Body.TLabel")
        self.lbl_agy.pack(anchor="w", pady=2)
        self.lbl_ts = ttk.Label(card_status, text="Tailscale HTTPS privado: comprobando…", style="Body.TLabel")
        self.lbl_ts.pack(anchor="w", pady=2)
        self.lbl_bridge = ttk.Label(card_status, text="Nexus IA Bridge: comprobando…", style="Body.TLabel")
        self.lbl_bridge.pack(anchor="w", pady=2)

        btn_row = ttk.Frame(card_status, style="Card.TFrame")
        btn_row.pack(fill=tk.X, pady=(8, 0))
        tk.Button(btn_row, text="Iniciar Bridge", bg="#7C3AED", fg="white", relief="flat", padx=10, pady=5, command=self.start_bridge).pack(side=tk.LEFT, padx=(0, 6))
        tk.Button(btn_row, text="Activar Tailscale Serve", bg="#0284C7", fg="white", relief="flat", padx=10, pady=5, command=self.activate_serve).pack(side=tk.LEFT, padx=(0, 6))
        tk.Button(btn_row, text="Inicio automático Windows", bg="#1E293B", fg="#E2E8F0", relief="flat", padx=10, pady=5, command=self.install_autostart).pack(side=tk.LEFT, padx=(0, 6))
        tk.Button(btn_row, text="Actualizar", bg="#1E293B", fg="#38BDF8", relief="flat", padx=10, pady=5, command=self.refresh_status).pack(side=tk.RIGHT)

        # 2. Carpeta de proyectos
        card_proj = ttk.Frame(main, style="Card.TFrame", padding=12)
        card_proj.pack(fill=tk.X, pady=6)
        ttk.Label(card_proj, text="2. Carpeta de proyectos autorizada", style="CardTitle.TLabel").pack(anchor="w")
        self.lbl_roots = ttk.Label(card_proj, text="—", style="Body.TLabel", wraplength=580)
        self.lbl_roots.pack(anchor="w", pady=4)
        tk.Button(card_proj, text="Elegir carpeta de proyectos…", bg="#334155", fg="white", relief="flat", padx=10, pady=5, command=self.choose_project_root).pack(anchor="w")

        # 3. Vincular móvil por QR y autorizar nodo
        card_pair = ttk.Frame(main, style="Card.TFrame", padding=12)
        card_pair.pack(fill=tk.BOTH, expand=True, pady=6)
        ttk.Label(card_pair, text="3. Vincular Nexus IA Mobile (Código QR · 5 min)", style="CardTitle.TLabel").pack(anchor="w")
        self.lbl_ips = ttk.Label(card_pair, text="IPs móviles autorizadas: —", style="Body.TLabel")
        self.lbl_ips.pack(anchor="w", pady=2)

        peer_row = ttk.Frame(card_pair, style="Card.TFrame")
        peer_row.pack(fill=tk.X, pady=4)
        self.peer_var = tk.StringVar(value="")
        self.peer_combo = ttk.Combobox(peer_row, textvariable=self.peer_var, state="readonly", width=44)
        self.peer_combo.pack(side=tk.LEFT, padx=(0, 8))
        tk.Button(peer_row, text="Autorizar móvil", bg="#059669", fg="white", relief="flat", padx=10, pady=4, command=self.authorize_selected_peer).pack(side=tk.LEFT)

        qr_actions = ttk.Frame(card_pair, style="Card.TFrame")
        qr_actions.pack(fill=tk.X, pady=(6, 6))
        tk.Button(qr_actions, text="Generar código QR de emparejamiento", bg="#7C3AED", fg="white", font=("Segoe UI", 9, "bold"), relief="flat", padx=12, pady=6, command=self.generate_qr).pack(side=tk.LEFT)
        self.lbl_qr_info = ttk.Label(qr_actions, text="", style="Body.TLabel")
        self.lbl_qr_info.pack(side=tk.LEFT, padx=10)

        self.qr_label = tk.Label(card_pair, bg="#131B31", fg="#94A3B8", text="Pulsa «Generar código QR» y escanéalo desde Nexus IA Mobile.")
        self.qr_label.pack(pady=8)

    def refresh_status(self) -> None:
        self.cfg = load_json_config(self.cfg_path)
        agy_ok, agy_ver = detect_agy_installed()
        self.lbl_agy.configure(text=f"Google Antigravity: {'✓ ' + agy_ver if agy_ok else '✗ ' + agy_ver}")

        self.ts_info = detect_tailscale_info()
        dns = self.ts_info.get("dns_name") or ""
        if self.ts_info.get("installed") and dns:
            self.lbl_ts.configure(text=f"Tailscale HTTPS privado: ✓ https://{dns}")
            # Garantizar usuario Tailscale en config si está vacío
            u = self.ts_info.get("user_login") or ""
            if u and not self.cfg.get("allowed_tailscale_users"):
                self.cfg["allowed_tailscale_users"] = [u]
                save_json_config(self.cfg_path, self.cfg)
        elif self.ts_info.get("installed"):
            self.lbl_ts.configure(text="Tailscale instalado, inicia sesión en Tailscale para obtener tu URL *.ts.net.")
        else:
            self.lbl_ts.configure(text="✗ Tailscale no detectado. Instálalo gratis desde tailscale.com/download.")

        port = int(self.cfg.get("port") or 8765)
        running = is_port_open("127.0.0.1", port)
        self.lbl_bridge.configure(text=f"Nexus IA Bridge (127.0.0.1:{port}): {'✓ En ejecución' if running else 'Detenido'}")

        roots = self.cfg.get("authorized_roots") or []
        self.lbl_roots.configure(text=", ".join(roots) if roots else "Ninguna carpeta configurada")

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

    def start_bridge(self) -> None:
        port = int(self.cfg.get("port") or 8765)
        if is_port_open("127.0.0.1", port):
            messagebox.showinfo("Nexus IA", "Nexus IA Bridge ya está en ejecución.")
            self.refresh_status()
            return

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
                target = f'"{sys.executable}" --bridge-only'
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
        messagebox.showinfo("Carpeta autorizada", f"Carpeta añadida:\n{norm}\nReinicia el Bridge si estaba activo.")

    def authorize_selected_peer(self) -> None:
        sel = self.peer_var.get().strip()
        if not sel:
            messagebox.showwarning("Autorizar móvil", "No hay ningún nodo móvil seleccionado. Autentica primero el móvil en Standalone y pulsa Actualizar.")
            return
        ip = sel.split()[0].strip()
        ips = list(self.cfg.get("allowed_client_ips") or [])
        if ip not in ips:
            ips.append(ip)
            self.cfg["allowed_client_ips"] = ips
            save_json_config(self.cfg_path, self.cfg)
            self.refresh_status()
            messagebox.showinfo("Móvil autorizado", f"IP {ip} autorizada en Nexus IA Bridge.\nReinicia el Bridge para aplicar el cambio.")
        else:
            messagebox.showinfo("Móvil autorizado", f"La IP {ip} ya estaba autorizada.")

    def generate_qr(self) -> None:
        dns = self.ts_info.get("dns_name") or ""
        if not dns:
            messagebox.showwarning("Código QR", "No se detectó tu dirección Tailscale (*.ts.net). Comprueba que Tailscale esté conectado.")
            return
        https_url = f"https://{dns}"
        try:
            payload = create_qr_pairing_payload(self.cfg_path, https_url)
            raw_json = json.dumps(payload, separators=(",", ":"))
            photo = build_qr_photo_image(raw_json)
            self.qr_photo_ref = photo
            self.qr_label.configure(image=photo, text="")
            self.lbl_qr_info.configure(text="Válido 5 min · un solo uso")
        except Exception as exc:
            messagebox.showerror("Error generando QR", str(exc))

    def run(self) -> None:
        self.root.mainloop()


def launch_desktop_or_bridge(argv: list[str] | None = None) -> None:
    args = argv if argv is not None else sys.argv[1:]
    if "--bridge-only" in args:
        from .main import main as bridge_main

        cfg_path = resolve_config_path()
        os.environ.setdefault("NEXUS_CONFIG_PATH", str(cfg_path))
        sys.argv = [sys.argv[0], "--config", str(cfg_path)]
        bridge_main()
        return
    NexusDesktopApp().run()


if __name__ == "__main__":
    launch_desktop_or_bridge()
