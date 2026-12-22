"""Configuración tipada y segura (fail-closed) para Nexus IA Bridge."""

from __future__ import annotations

import ipaddress
import json
import os
from dataclasses import dataclass, field
from pathlib import Path
from typing import Any, Literal

from .security import canonicalize_directory

MIN_TOKEN_LENGTH = 24
ALLOWED_AGENT_MODES = ("default", "plan")
ALLOWED_BACKENDS = ("acp", "headless")


@dataclass(frozen=True)
class AuthorizedProject:
    """Proyecto autorizado explícitamente en el servidor."""

    id: str
    name: str
    path: Path
    description: str = ""

    def to_public_dict(self) -> dict[str, Any]:
        return {
            "id": self.id,
            "name": self.name,
            "path": str(self.path),
            "description": self.description,
        }


@dataclass(frozen=True)
class BridgeConfig:
    """Configuración inmutable de Nexus IA Bridge. Nunca guarda secretos en disco/código."""

    api_token: str = field(repr=False)
    host: str = "127.0.0.1"
    port: int = 8765
    backend: Literal["acp", "headless"] = "acp"
    database_path: Path = Path("server/data/nexus_bridge.db")
    approval_timeout_seconds: int = 120
    default_agent_mode: Literal["default", "plan"] = "default"
    agy_executable: str = "agy"
    use_sandbox: bool = False
    allow_non_loopback: bool = False
    enable_web_ui: bool = True
    allowed_client_ips: tuple[str, ...] = ()
    trust_local_tailscale_proxy: bool = False
    allowed_tailscale_users: tuple[str, ...] = ()
    cloudflare_enabled: bool = False
    cloudflare_team_domain: str = ""
    cloudflare_allowed_audiences: tuple[str, ...] = ()
    cloudflare_allowed_emails: tuple[str, ...] = ()
    cloudflare_allowed_service_token_ids: tuple[str, ...] = ()
    cloudflare_jwks_url: str = ""
    cloudflare_static_jwks: dict[str, Any] | None = None
    max_concurrent_jobs: int = 2
    authorized_roots: tuple[Path, ...] = ()
    excluded_projects: tuple[str, ...] = ()
    allowed_projects: dict[str, AuthorizedProject] = field(default_factory=dict)

    def __post_init__(self) -> None:
        if not self.api_token or len(self.api_token.strip()) < MIN_TOKEN_LENGTH:
            raise ValueError(
                f"Seguridad obligatoria: NEXUS_IA_API_TOKEN debe configurarse por variable de "
                f"entorno o fichero externo con al menos {MIN_TOKEN_LENGTH} caracteres."
            )

        if self.backend not in ALLOWED_BACKENDS:
            raise ValueError(f"Backend no soportado: {self.backend!r}. Válidos: {ALLOWED_BACKENDS}")

        if self.default_agent_mode not in ALLOWED_AGENT_MODES:
            raise ValueError(
                f"Modo de agente no permitido por seguridad: {self.default_agent_mode!r}. "
                f"Solo se permiten modos con autorización interactiva: {ALLOWED_AGENT_MODES}"
            )

        if not (5 <= self.approval_timeout_seconds <= 900):
            raise ValueError("approval_timeout_seconds debe estar entre 5 y 900 segundos.")

        if not (1 <= self.port <= 65535):
            raise ValueError("port debe estar entre 1 y 65535.")

        if not (1 <= self.max_concurrent_jobs <= 4):
            raise ValueError("max_concurrent_jobs debe estar entre 1 y 4.")

        self._validate_bind_host()
        self._validate_allowed_client_ips()
        self._validate_authorized_roots()

    def _validate_authorized_roots(self) -> None:
        """Impide autorizar la raíz completa del disco (C:\\ o /) como carpeta de proyectos."""
        for root in self.authorized_roots:
            resolved = root.resolve()
            if resolved == resolved.parent:
                raise ValueError(
                    f"Seguridad obligatoria: no se permite autorizar la raíz del sistema de archivos ({resolved})."
                )

    def _validate_allowed_client_ips(self) -> None:
        """Valida que cada IP cliente autorizada sea una dirección IP válida y no comodín."""
        for raw_ip in self.allowed_client_ips:
            s = raw_ip.strip()
            if s in ("0.0.0.0", "::", "*"):
                raise ValueError(
                    "Seguridad obligatoria: allowed_client_ips no puede contener comodines (0.0.0.0 / :: / *)."
                )
            try:
                ip = ipaddress.ip_address(s)
            except ValueError as exc:
                raise ValueError(f"IP cliente autorizada inválida: {raw_ip!r}") from exc
            if not (ip.is_loopback or ip.is_private or ip in ipaddress.ip_network("100.64.0.0/10")):
                raise ValueError(
                    f"Seguridad obligatoria: no se permiten IPs públicas en allowed_client_ips ({raw_ip!r})."
                )

    def _validate_bind_host(self) -> None:
        """Impide exponer el servidor en interfaces públicas o comodín sin autorización explícita."""
        host = self.host.strip()
        if host in ("0.0.0.0", "::", "*"):
            raise ValueError(
                "Seguridad obligatoria: no se permite enlazar en direcciones comodín (0.0.0.0 / ::). "
                "Usa 127.0.0.1 en local o la IP concreta de Tailscale en la Fase 3."
            )
        if host.lower() == "localhost":
            return
        try:
            ip = ipaddress.ip_address(host)
        except ValueError as exc:
            raise ValueError(f"Dirección host inválida: {host!r}") from exc

        if ip.is_loopback:
            return
        if not self.allow_non_loopback:
            raise ValueError(
                f"Seguridad obligatoria: el host {host!r} no es loopback. "
                "En la Fase 2 solo se permite 127.0.0.1 (para Tailscale en Fase 3, habilita "
                "NEXUS_IA_ALLOW_NON_LOOPBACK=1 con la IP privada de Tailscale)."
            )
        if not (ip.is_private or ip in ipaddress.ip_network("100.64.0.0/10")):
            raise ValueError(
                f"Seguridad obligatoria: no se permite enlazar en una IP pública ({host!r})."
            )

    def get_authorized_project(self, project_id: str) -> AuthorizedProject:
        project = self.allowed_projects.get(project_id)
        if project is None:
            raise KeyError(f"Proyecto no autorizado o inexistente: {project_id!r}")
        return project


def _load_token_from_env() -> str:
    token = os.environ.get("NEXUS_IA_API_TOKEN", "").strip()
    if token:
        return token
    token_file = os.environ.get("NEXUS_IA_API_TOKEN_FILE", "").strip()
    if token_file:
        path = Path(token_file).expanduser().resolve()
        if not path.is_file():
            raise ValueError(f"NEXUS_IA_API_TOKEN_FILE no existe: {path}")
        return path.read_text(encoding="utf-8").strip()
    return ""


def _parse_projects(raw_projects: list[dict[str, Any]]) -> dict[str, AuthorizedProject]:
    projects: dict[str, AuthorizedProject] = {}
    for entry in raw_projects:
        pid = str(entry.get("id", "")).strip()
        name = str(entry.get("name", pid)).strip()
        raw_path = str(entry.get("path", "")).strip()
        desc = str(entry.get("description", "")).strip()
        if not pid or not raw_path:
            raise ValueError("Cada proyecto autorizado requiere 'id' y 'path'.")
        canonical = canonicalize_directory(raw_path)
        projects[pid] = AuthorizedProject(id=pid, name=name or pid, path=canonical, description=desc)
    return projects


def load_config(config_file: str | Path | None = None) -> BridgeConfig:
    """Carga BridgeConfig desde archivo JSON (sin secretos) + variables de entorno."""
    raw: dict[str, Any] = {}
    cfg_path_env = os.environ.get("NEXUS_IA_CONFIG", "").strip()
    chosen_path = Path(config_file) if config_file else (Path(cfg_path_env) if cfg_path_env else None)

    if chosen_path is not None:
        if not chosen_path.is_file():
            raise FileNotFoundError(f"Archivo de configuración no encontrado: {chosen_path}")
        raw = json.loads(chosen_path.read_text(encoding="utf-8"))
        if "api_token" in raw or "token" in raw:
            raise ValueError(
                "Seguridad obligatoria: no almacenes tokens en el archivo de configuración JSON. "
                "Usa la variable de entorno NEXUS_IA_API_TOKEN o NEXUS_IA_API_TOKEN_FILE."
            )

    token = _load_token_from_env()
    host = os.environ.get("NEXUS_IA_HOST", str(raw.get("host", "127.0.0.1"))).strip()
    port = int(os.environ.get("NEXUS_IA_PORT", raw.get("port", 8765)))
    backend = os.environ.get("NEXUS_IA_BACKEND", str(raw.get("backend", "acp"))).strip().lower()
    db_path = Path(os.environ.get("NEXUS_IA_DB_PATH", str(raw.get("database_path", "server/data/nexus_bridge.db"))))
    timeout = int(
        os.environ.get("NEXUS_IA_APPROVAL_TIMEOUT", raw.get("approval_timeout_seconds", 120))
    )
    default_mode = os.environ.get(
        "NEXUS_IA_DEFAULT_MODE", str(raw.get("default_agent_mode", "default"))
    ).strip().lower()
    agy_exec = os.environ.get("NEXUS_IA_AGY_BIN", str(raw.get("agy_executable", "agy"))).strip()
    use_sandbox = os.environ.get("NEXUS_IA_SANDBOX", str(raw.get("use_sandbox", "false"))).lower() in (
        "1",
        "true",
        "yes",
    )
    allow_non_loopback = os.environ.get("NEXUS_IA_ALLOW_NON_LOOPBACK", "0").lower() in ("1", "true", "yes")
    enable_web_ui = os.environ.get(
        "NEXUS_IA_ENABLE_WEB_UI", str(raw.get("enable_web_ui", "true"))
    ).lower() in ("1", "true", "yes")

    raw_client_ips = raw.get("allowed_client_ips", [])
    env_client_ips = os.environ.get("NEXUS_IA_ALLOWED_CLIENT_IPS", "").strip()
    if env_client_ips:
        raw_client_ips = [item.strip() for item in env_client_ips.split(",") if item.strip()]
    allowed_client_ips = tuple(str(ip).strip() for ip in raw_client_ips if str(ip).strip())

    trust_local_ts_proxy = os.environ.get(
        "NEXUS_IA_TRUST_LOCAL_TAILSCALE_PROXY", str(raw.get("trust_local_tailscale_proxy", "false"))
    ).lower() in ("1", "true", "yes")

    raw_ts_users = raw.get("allowed_tailscale_users", [])
    env_ts_users = os.environ.get("NEXUS_IA_ALLOWED_TAILSCALE_USERS", "").strip()
    if env_ts_users:
        raw_ts_users = [item.strip() for item in env_ts_users.split(",") if item.strip()]
    allowed_ts_users = tuple(str(u).strip().lower() for u in raw_ts_users if str(u).strip())

    cf_enabled = os.environ.get(
        "NEXUS_IA_CLOUDFLARE_ENABLED", str(raw.get("cloudflare_enabled", "false"))
    ).lower() in ("1", "true", "yes")
    cf_team_domain = os.environ.get(
        "NEXUS_IA_CLOUDFLARE_TEAM_DOMAIN", str(raw.get("cloudflare_team_domain", ""))
    ).strip()
    raw_cf_aud = raw.get("cloudflare_allowed_audiences", [])
    env_cf_aud = os.environ.get("NEXUS_IA_CLOUDFLARE_AUDIENCES", "").strip()
    if env_cf_aud:
        raw_cf_aud = [item.strip() for item in env_cf_aud.split(",") if item.strip()]
    cf_audiences = tuple(str(a).strip() for a in raw_cf_aud if str(a).strip())

    raw_cf_emails = raw.get("cloudflare_allowed_emails", [])
    env_cf_emails = os.environ.get("NEXUS_IA_CLOUDFLARE_EMAILS", "").strip()
    if env_cf_emails:
        raw_cf_emails = [item.strip() for item in env_cf_emails.split(",") if item.strip()]
    cf_emails = tuple(str(e).strip().lower() for e in raw_cf_emails if str(e).strip())

    raw_cf_st = raw.get("cloudflare_allowed_service_token_ids", [])
    env_cf_st = os.environ.get("NEXUS_IA_CLOUDFLARE_SERVICE_TOKENS", "").strip()
    if env_cf_st:
        raw_cf_st = [item.strip() for item in env_cf_st.split(",") if item.strip()]
    cf_service_tokens = tuple(str(s).strip() for s in raw_cf_st if str(s).strip())

    cf_jwks_url = os.environ.get(
        "NEXUS_IA_CLOUDFLARE_JWKS_URL", str(raw.get("cloudflare_jwks_url", ""))
    ).strip()

    max_concurrent_jobs = int(
        os.environ.get("NEXUS_IA_MAX_CONCURRENT_JOBS", raw.get("max_concurrent_jobs", 2))
    )

    raw_roots = raw.get("authorized_roots", [])
    env_roots = os.environ.get("NEXUS_IA_AUTHORIZED_ROOTS", "").strip()
    if env_roots:
        raw_roots = [item.strip() for item in env_roots.split(";") if item.strip()]
    authorized_roots = tuple(canonicalize_directory(str(r)) for r in raw_roots if str(r).strip())

    raw_excluded = raw.get("excluded_projects", [])
    env_excluded = os.environ.get("NEXUS_IA_EXCLUDED_PROJECTS", "").strip()
    if env_excluded:
        raw_excluded = [item.strip() for item in env_excluded.split(",") if item.strip()]
    excluded_projects = tuple(str(e).strip() for e in raw_excluded if str(e).strip())

    raw_projects = raw.get("allowed_projects", [])
    env_projects = os.environ.get("NEXUS_IA_ALLOWED_PROJECTS", "").strip()
    if env_projects:
        raw_projects = json.loads(env_projects)

    projects = _parse_projects(raw_projects)

    return BridgeConfig(
        api_token=token,
        host=host,
        port=port,
        backend=backend,  # type: ignore[arg-type]
        database_path=db_path,
        approval_timeout_seconds=timeout,
        default_agent_mode=default_mode,  # type: ignore[arg-type]
        agy_executable=agy_exec,
        use_sandbox=use_sandbox,
        allow_non_loopback=allow_non_loopback,
        enable_web_ui=enable_web_ui,
        allowed_client_ips=allowed_client_ips,
        trust_local_tailscale_proxy=trust_local_ts_proxy,
        allowed_tailscale_users=allowed_ts_users,
        cloudflare_enabled=cf_enabled,
        cloudflare_team_domain=cf_team_domain,
        cloudflare_allowed_audiences=cf_audiences,
        cloudflare_allowed_emails=cf_emails,
        cloudflare_allowed_service_token_ids=cf_service_tokens,
        cloudflare_jwks_url=cf_jwks_url,
        max_concurrent_jobs=max_concurrent_jobs,
        authorized_roots=authorized_roots,
        excluded_projects=excluded_projects,
        allowed_projects=projects,
    )
