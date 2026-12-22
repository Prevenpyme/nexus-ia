"""Explorador de proyectos de SOLO LECTURA y defensa multicapa anti-secretos para Nexus IA Bridge.

Garantías obligatorias:
- Solo lectura: no implementa escritura, borrado, renombrado ni ejecución arbitraria.
- Confinamiento estricto por ruta canónica + bloqueo de symlinks y junctions NTFS en cada segmento.
- Protección anti-secretos en dos capas (no solo por extensión):
  1) Bloqueo por rutas/nombres/patrones de credenciales y claves.
  2) Escaneo de contenido: bloquea claves privadas o el token propio del servidor incluso con
     extensión inocua (`.txt`), y redacta valores secretos detectados en vistas previas, logs y diffs Git.
- Límites estrictos de tamaño para vista previa (512 KB) y descarga (50 MB).
"""

from __future__ import annotations

import asyncio
import fnmatch
import mimetypes
import os
import re
import subprocess
from datetime import datetime, timezone
from pathlib import Path
from typing import Any

from .project_discovery import is_reparse_or_symlink

MAX_TEXT_PREVIEW_BYTES = 512 * 1024  # 512 KB
MAX_IMAGE_PREVIEW_BYTES = 10 * 1024 * 1024  # 10 MB
MAX_DOWNLOAD_BYTES = 50 * 1024 * 1024  # 50 MB
MAX_GIT_DIFF_BYTES = 512 * 1024  # 512 KB

_SUBPROCESS_KWARGS: dict[str, Any] = (
    {"creationflags": subprocess.CREATE_NO_WINDOW} if hasattr(subprocess, "CREATE_NO_WINDOW") else {}
)

BLOCKED_DIR_NAMES = {
    ".git",
    ".ssh",
    ".gnupg",
    ".aws",
    ".azure",
    ".kube",
    ".terraform",
    "secrets",
    "credentials",
    "private_keys",
}

NOISY_TREE_DIRS = {
    "node_modules",
    ".venv",
    "venv",
    "__pycache__",
    ".gradle",
    ".idea",
}

BLOCKED_FILENAME_PATTERNS = (
    ".env",
    ".env.*",
    "*.env",
    "*.pem",
    "*.key",
    "*.p12",
    "*.pfx",
    "*.jks",
    "*.keystore",
    "*.kdbx",
    "*.ppk",
    "*.ovpn",
    "*.token",
    "bridge.token",
    ".netrc",
    ".npmrc",
    ".pypirc",
    ".htpasswd",
    "id_rsa",
    "id_rsa.*",
    "id_ed25519",
    "id_ed25519.*",
    "id_ecdsa",
    "id_ecdsa.*",
    "credentials.json",
    "client_secret*.json",
    "*service-account*.json",
    "*firebase-adminsdk*.json",
    "secrets.json",
    "secrets.yaml",
    "secrets.yml",
    "secrets.toml",
    "secret.txt",
    "tokens.json",
)

IMAGE_EXTENSIONS = {".png", ".jpg", ".jpeg", ".webp", ".gif"}
PDF_EXTENSIONS = {".pdf"}
MARKDOWN_EXTENSIONS = {".md", ".markdown"}

LANGUAGE_BY_EXT = {
    ".kt": "kotlin",
    ".kts": "kotlin",
    ".java": "java",
    ".py": "python",
    ".pyw": "python",
    ".js": "javascript",
    ".mjs": "javascript",
    ".jsx": "javascript",
    ".ts": "typescript",
    ".tsx": "typescript",
    ".json": "json",
    ".yaml": "yaml",
    ".yml": "yaml",
    ".toml": "toml",
    ".xml": "xml",
    ".html": "html",
    ".htm": "html",
    ".css": "css",
    ".sql": "sql",
    ".sh": "shell",
    ".ps1": "powershell",
    ".bat": "batch",
    ".md": "markdown",
    ".markdown": "markdown",
    ".txt": "text",
    ".ini": "ini",
    ".cfg": "ini",
    ".properties": "properties",
    ".c": "c",
    ".h": "c",
    ".cpp": "cpp",
    ".cs": "csharp",
    ".go": "go",
    ".rs": "rust",
    ".dart": "dart",
    ".gradle": "groovy",
    ".gitignore": "text",
}

PRIVATE_KEY_HEADER_RE = re.compile(
    r"-----BEGIN\s+(?:RSA\s+|EC\s+|DSA\s+|OPENSSH\s+|PGP\s+|ENCRYPTED\s+)?PRIVATE\s+KEY-----",
    re.IGNORECASE,
)

# Patrones de secretos reales de alta precisión (capa de contenido, independiente de extensión)
SECRET_VALUE_PATTERNS: list[tuple[re.Pattern[str], str]] = [
    (re.compile(r"\bAIza[0-9A-Za-z_-]{35}\b"), "[REDACTED_SECRET]"),
    (re.compile(r"\bgh[pousr]_[0-9A-Za-z]{28,}\b"), "[REDACTED_SECRET]"),
    (re.compile(r"\bgithub_pat_[0-9A-Za-z_]{30,}\b"), "[REDACTED_SECRET]"),
    (re.compile(r"\b(?:sk|rk)_(?:live|test)_[0-9A-Za-z]{20,}\b"), "[REDACTED_SECRET]"),
    (re.compile(r"\bsk-[A-Za-z0-9_-]{24,}\b"), "[REDACTED_SECRET]"),
    (re.compile(r"\bAKIA[0-9A-Z]{16}\b"), "[REDACTED_SECRET]"),
    (re.compile(r"\bxox[baprs]-[0-9A-Za-z-]{12,}\b"), "[REDACTED_SECRET]"),
    (re.compile(r"\btskey-[A-Za-z0-9_-]{16,}\b"), "[REDACTED_SECRET]"),
    (re.compile(r"\beyJ[A-Za-z0-9_-]{12,}\.eyJ[A-Za-z0-9_-]{12,}\.[A-Za-z0-9_-]{12,}\b"), "[REDACTED_SECRET]"),
    (re.compile(r"(?i)(Bearer\s+)[A-Za-z0-9._~+/=-]{20,}"), r"\1[REDACTED_SECRET]"),
    (
        re.compile(
            r"(?im)^(\s*['\"]?(?:api[_-]?key|api[_-]?token|secret[_-]?key|client[_-]?secret|access[_-]?token|refresh[_-]?token|private[_-]?key|db[_-]?password|password|passwd|auth[_-]?token|bearer[_-]?token)['\"]?\s*[:=]\s*['\"]?)([^'\"\s#]{12,})(['\"]?)"
        ),
        r"\1[REDACTED_SECRET]\3",
    ),
]

ENV_SECRET_LINE_RE = re.compile(
    r"(?im)^\s*(?:[A-Z0-9_]*(?:SECRET|TOKEN|PASSWORD|PASSWD|API_KEY|PRIVATE_KEY)[A-Z0-9_]*)\s*=\s*\S{8,}\s*$"
)


class ExplorerError(Exception):
    status_code: int = 400


class ExplorerAccessDeniedError(ExplorerError):
    status_code: int = 403


class ExplorerNotFoundError(ExplorerError):
    status_code: int = 404


class ExplorerTooLargeError(ExplorerError):
    status_code: int = 413


def _iso_from_mtime(mtime: float) -> str:
    return datetime.fromtimestamp(mtime, tz=timezone.utc).isoformat(timespec="seconds").replace("+00:00", "Z")


def is_sensitive_filename(name: str) -> bool:
    low = name.strip().lower()
    if not low:
        return False
    for pat in BLOCKED_FILENAME_PATTERNS:
        if fnmatch.fnmatch(low, pat):
            return True
    return False


def is_sensitive_rel_parts(parts: tuple[str, ...]) -> bool:
    for idx, part in enumerate(parts):
        low = part.lower()
        if low in BLOCKED_DIR_NAMES:
            return True
        if idx == len(parts) - 1 and is_sensitive_filename(part):
            return True
    return False


def resolve_confined_path(project_root: Path, rel_path: str = "") -> tuple[Path, str]:
    """Valida y resuelve una ruta relativa dentro de `project_root`.

    Rechaza `..`, bytes nulos, rutas absolutas, enlaces simbólicos, junctions NTFS
    y cualquier ruta o archivo sensible.
    """
    if "\x00" in rel_path:
        raise ExplorerAccessDeniedError("Ruta inválida.")

    cleaned = rel_path.strip().replace("\\", "/").strip("/")
    root_real = Path(os.path.realpath(str(project_root)))
    if not root_real.is_dir():
        raise ExplorerNotFoundError("Directorio del proyecto no disponible en disco.")

    if not cleaned:
        return root_real, ""

    # Rechazar unidades Windows (C:), rutas UNC o escapes
    if ":" in cleaned or cleaned.startswith("//"):
        raise ExplorerAccessDeniedError("Acceso denegado: ruta absoluta o fuera del proyecto.")

    raw_parts = [p for p in cleaned.split("/") if p]
    for part in raw_parts:
        if part in (".", "..") or "\x00" in part:
            raise ExplorerAccessDeniedError("Acceso denegado: recorrido relativo no permitido.")

    if is_sensitive_rel_parts(tuple(raw_parts)):
        raise ExplorerAccessDeniedError("Acceso denegado: archivo o directorio protegido por política anti-secretos.")

    # Verificar segmento a segmento que no exista ningún symlink ni junction NTFS
    current = root_real
    for part in raw_parts:
        current = current / part
        if is_reparse_or_symlink(current):
            raise ExplorerAccessDeniedError("Acceso denegado: enlaces simbólicos y junctions bloqueados por seguridad.")

    if not current.exists():
        raise ExplorerNotFoundError(f"Ruta no encontrada dentro del proyecto: {cleaned}")

    real_target = Path(os.path.realpath(str(current)))
    try:
        if not real_target.is_relative_to(root_real):
            raise ExplorerAccessDeniedError("Acceso denegado: la ruta escapa del proyecto autorizado.")
    except ValueError as exc:
        raise ExplorerAccessDeniedError("Acceso denegado: ruta fuera de la unidad del proyecto.") from exc

    normalized_rel = "/".join(raw_parts)
    return real_target, normalized_rel


def inspect_and_sanitize_text(text: str, *, server_token: str = "") -> tuple[str, int]:
    """Escanea texto en busca de claves privadas (bloqueo total 403) y redacta secretos embebidos."""
    if PRIVATE_KEY_HEADER_RE.search(text):
        raise ExplorerAccessDeniedError(
            "Acceso bloqueado por seguridad: el contenido incluye una clave privada."
        )
    if server_token and server_token in text:
        raise ExplorerAccessDeniedError(
            "Acceso bloqueado por seguridad: contenido protegido del servidor detectado."
        )

    # Si un archivo con extensión inocua (p. ej. .txt) es en realidad un volcado tipo .env de secretos
    non_empty_lines = [ln for ln in text.splitlines() if ln.strip() and not ln.strip().startswith("#")]
    if non_empty_lines:
        env_secret_hits = sum(1 for ln in non_empty_lines if ENV_SECRET_LINE_RE.match(ln))
        if env_secret_hits >= 2 and (env_secret_hits / len(non_empty_lines)) >= 0.4:
            raise ExplorerAccessDeniedError(
                "Acceso bloqueado por seguridad: el archivo contiene un volcado de variables secretas."
            )

    redacted = text
    count = 0
    for pattern, repl in SECRET_VALUE_PATTERNS:
        redacted, n = pattern.subn(repl, redacted)
        count += n
    return redacted, count


def verify_download_allowed(file_path: Path, *, server_token: str = "") -> tuple[int, str]:
    """Verifica límites de tamaño y seguridad de contenido antes de permitir la descarga de un archivo."""
    if not file_path.is_file():
        raise ExplorerNotFoundError("El elemento solicitado no es un archivo descargable.")
    size = file_path.stat().st_size
    if size > MAX_DOWNLOAD_BYTES:
        raise ExplorerTooLargeError(
            f"El archivo supera el límite máximo de descarga segura ({MAX_DOWNLOAD_BYTES // (1024 * 1024)} MB)."
        )

    # Inspección de cabecera (primeros 64 KB) para bloquear claves privadas o secretos incluso renombrados
    head = b""
    try:
        with file_path.open("rb") as fh:
            head = fh.read(65536)
    except OSError as exc:
        raise ExplorerError(f"No se pudo leer el archivo: {exc}") from exc

    if server_token and server_token.encode("utf-8") in head:
        raise ExplorerAccessDeniedError("Descarga bloqueada por seguridad: secreto del servidor detectado.")

    if b"PRIVATE KEY-----" in head:
        raise ExplorerAccessDeniedError("Descarga bloqueada por seguridad: clave privada detectada en el archivo.")

    # Si parece archivo de texto plano, pasar también el detector de volcado .env
    if b"\x00" not in head:
        decoded_head = head.decode("utf-8", errors="ignore")
        non_empty = [ln for ln in decoded_head.splitlines() if ln.strip() and not ln.strip().startswith("#")]
        if non_empty:
            env_hits = sum(1 for ln in non_empty if ENV_SECRET_LINE_RE.match(ln))
            if env_hits >= 2 and (env_hits / len(non_empty)) >= 0.4:
                raise ExplorerAccessDeniedError(
                    "Descarga bloqueada por seguridad: posible archivo de credenciales o variables secretas."
                )

    mime, _ = mimetypes.guess_type(str(file_path))
    return size, mime or "application/octet-stream"


def list_directory_tree(
    project_root: Path,
    rel_path: str = "",
    *,
    include_hidden: bool = False,
) -> dict[str, Any]:
    target, norm_rel = resolve_confined_path(project_root, rel_path)
    if not target.is_dir():
        raise ExplorerError("La ruta indicada no es una carpeta.")

    entries: list[dict[str, Any]] = []
    hidden_sensitive_count = 0

    try:
        raw_items = list(os.scandir(target))
    except OSError as exc:
        raise ExplorerError(f"No se pudo listar la carpeta: {exc}") from exc

    for item in raw_items:
        name = item.name
        low = name.lower()
        item_path = Path(item.path)

        # Nunca exponer enlaces simbólicos/junctions ni directorios/archivos sensibles
        if is_reparse_or_symlink(item_path):
            continue
        if low in BLOCKED_DIR_NAMES or is_sensitive_filename(name):
            hidden_sensitive_count += 1
            continue
        if not include_hidden and name.startswith(".") and low not in (".agents", ".nexus"):
            continue

        is_dir = item.is_dir(follow_symlinks=False)
        try:
            st = item.stat(follow_symlinks=False)
            size = 0 if is_dir else st.st_size
            mtime = _iso_from_mtime(st.st_mtime)
        except OSError:
            continue

        child_rel = f"{norm_rel}/{name}" if norm_rel else name
        ext = Path(name).suffix.lower()
        entries.append(
            {
                "name": name,
                "path": child_rel,
                "is_dir": is_dir,
                "size_bytes": size,
                "modified_at": mtime,
                "language": "" if is_dir else LANGUAGE_BY_EXT.get(ext, ""),
                "is_image": (not is_dir) and (ext in IMAGE_EXTENSIONS),
                "is_pdf": (not is_dir) and (ext in PDF_EXTENSIONS),
                "is_markdown": (not is_dir) and (ext in MARKDOWN_EXTENSIONS),
            }
        )

    entries.sort(key=lambda e: (not e["is_dir"], e["name"].lower()))
    parent_path = "/".join(norm_rel.split("/")[:-1]) if "/" in norm_rel else ("" if norm_rel else None)
    return {
        "current_path": norm_rel,
        "parent_path": parent_path,
        "entries": entries,
        "hidden_sensitive_count": hidden_sensitive_count,
    }


def read_file_preview(
    project_root: Path,
    rel_path: str,
    *,
    server_token: str = "",
) -> dict[str, Any]:
    target, norm_rel = resolve_confined_path(project_root, rel_path)
    if not target.is_file():
        raise ExplorerNotFoundError("El archivo solicitado no existe.")

    st = target.stat()
    size = st.st_size
    mtime = _iso_from_mtime(st.st_mtime)
    ext = target.suffix.lower()
    mime, _ = mimetypes.guess_type(str(target))
    mime = mime or "application/octet-stream"
    language = LANGUAGE_BY_EXT.get(ext, "")

    if ext in IMAGE_EXTENSIONS:
        verify_download_allowed(target, server_token=server_token)
        return {
            "path": norm_rel,
            "name": target.name,
            "size_bytes": size,
            "modified_at": mtime,
            "mime_type": mime,
            "language": "",
            "content_kind": "image" if size <= MAX_IMAGE_PREVIEW_BYTES else "too_large",
            "content": None,
            "redacted_secrets_count": 0,
            "downloadable": size <= MAX_DOWNLOAD_BYTES,
        }

    if ext in PDF_EXTENSIONS:
        verify_download_allowed(target, server_token=server_token)
        return {
            "path": norm_rel,
            "name": target.name,
            "size_bytes": size,
            "modified_at": mtime,
            "mime_type": "application/pdf",
            "language": "",
            "content_kind": "pdf",
            "content": None,
            "redacted_secrets_count": 0,
            "downloadable": size <= MAX_DOWNLOAD_BYTES,
        }

    if size > MAX_TEXT_PREVIEW_BYTES:
        verify_download_allowed(target, server_token=server_token)
        return {
            "path": norm_rel,
            "name": target.name,
            "size_bytes": size,
            "modified_at": mtime,
            "mime_type": mime,
            "language": language,
            "content_kind": "too_large",
            "content": None,
            "redacted_secrets_count": 0,
            "downloadable": size <= MAX_DOWNLOAD_BYTES,
        }

    raw = target.read_bytes()
    # Comprobar si es binario
    if b"\x00" in raw[:8192]:
        verify_download_allowed(target, server_token=server_token)
        return {
            "path": norm_rel,
            "name": target.name,
            "size_bytes": size,
            "modified_at": mtime,
            "mime_type": mime,
            "language": "",
            "content_kind": "binary",
            "content": None,
            "redacted_secrets_count": 0,
            "downloadable": size <= MAX_DOWNLOAD_BYTES,
        }

    text = raw.decode("utf-8", errors="replace")
    sanitized, redacted_count = inspect_and_sanitize_text(text, server_token=server_token)
    kind = "markdown" if ext in MARKDOWN_EXTENSIONS else "text"
    return {
        "path": norm_rel,
        "name": target.name,
        "size_bytes": size,
        "modified_at": mtime,
        "mime_type": mime,
        "language": language or "text",
        "content_kind": kind,
        "content": sanitized,
        "redacted_secrets_count": redacted_count,
        "downloadable": True,
    }


def list_recent_files(project_root: Path, *, limit: int = 25) -> list[dict[str, Any]]:
    """Lista los archivos modificados más recientemente dentro del proyecto (excluyendo secretos y ruido)."""
    root_real = Path(os.path.realpath(str(project_root)))
    collected: list[tuple[float, dict[str, Any]]] = []
    scanned = 0
    max_scan = 4000

    stack: list[tuple[Path, str, int]] = [(root_real, "", 0)]
    while stack and scanned < max_scan:
        cur_dir, rel_prefix, depth = stack.pop()
        if depth > 6:
            continue
        try:
            with os.scandir(cur_dir) as it:
                for entry in it:
                    if scanned >= max_scan:
                        break
                    scanned += 1
                    name = entry.name
                    low = name.lower()
                    p = Path(entry.path)
                    if is_reparse_or_symlink(p):
                        continue
                    if low in BLOCKED_DIR_NAMES or low in NOISY_TREE_DIRS or is_sensitive_filename(name):
                        continue
                    rel = f"{rel_prefix}/{name}" if rel_prefix else name
                    if entry.is_dir(follow_symlinks=False):
                        if name.startswith(".") and low not in (".agents", ".nexus"):
                            continue
                        stack.append((p, rel, depth + 1))
                    else:
                        try:
                            st = entry.stat(follow_symlinks=False)
                        except OSError:
                            continue
                        ext = Path(name).suffix.lower()
                        collected.append(
                            (
                                st.st_mtime,
                                {
                                    "name": name,
                                    "path": rel,
                                    "is_dir": False,
                                    "size_bytes": st.st_size,
                                    "modified_at": _iso_from_mtime(st.st_mtime),
                                    "language": LANGUAGE_BY_EXT.get(ext, ""),
                                    "is_image": ext in IMAGE_EXTENSIONS,
                                    "is_pdf": ext in PDF_EXTENSIONS,
                                    "is_markdown": ext in MARKDOWN_EXTENSIONS,
                                },
                            )
                        )
        except OSError:
            continue

    collected.sort(key=lambda item: item[0], reverse=True)
    return [item[1] for item in collected[:limit]]


async def _run_git_readonly(project_root: Path, args: list[str], *, timeout: float = 10.0) -> tuple[int, str]:
    """Ejecuta un subcomando Git estrictamente de solo lectura sin shell."""
    proc = await asyncio.create_subprocess_exec(
        "git",
        "--no-pager",
        *args,
        cwd=str(project_root),
        stdout=asyncio.subprocess.PIPE,
        stderr=asyncio.subprocess.PIPE,
        **_SUBPROCESS_KWARGS,
    )
    try:
        out, err = await asyncio.wait_for(proc.communicate(), timeout=timeout)
    except asyncio.TimeoutError:
        proc.kill()
        return -1, "Timeout ejecutando git"
    text = (out or err).decode("utf-8", errors="replace")
    return proc.returncode or 0, text


def _sanitize_git_output(raw: str, *, server_token: str = "") -> tuple[str, int]:
    """Redacta cualquier secreto o clave privada en salidas de Git (diffs, commits)."""
    count = 0
    out = raw
    if server_token and server_token in out:
        out = out.replace(server_token, "[REDACTED_SECRET]")
        count += 1
    if PRIVATE_KEY_HEADER_RE.search(out):
        out = re.sub(
            r"-----BEGIN[^-]+PRIVATE KEY-----[\s\S]*?-----END[^-]+PRIVATE KEY-----",
            "[REDACTED_PRIVATE_KEY]",
            out,
            flags=re.IGNORECASE,
        )
        count += 1
    for pattern, repl in SECRET_VALUE_PATTERNS:
        out, n = pattern.subn(repl, out)
        count += n
    return out, count


async def get_git_info(project_root: Path, *, server_token: str = "") -> dict[str, Any]:
    """Consulta estado de Git, ramas, archivos modificados y últimos commits (solo lectura)."""
    if not (project_root / ".git").exists() or is_reparse_or_symlink(project_root / ".git"):
        return {
            "is_git_repo": False,
            "branch": "",
            "branches": [],
            "changed_files": [],
            "recent_commits": [],
            "summary": "Este proyecto no tiene repositorio Git inicializado.",
        }

    rc_st, out_st = await _run_git_readonly(project_root, ["status", "--porcelain=v1", "-b"])
    if rc_st != 0:
        return {
            "is_git_repo": False,
            "branch": "",
            "branches": [],
            "changed_files": [],
            "recent_commits": [],
            "summary": "Git no disponible o repositorio inaccesible.",
        }

    branch = ""
    changed_files: list[dict[str, str]] = []
    for line in out_st.splitlines():
        if line.startswith("## "):
            branch = line[3:].split("...")[0].strip()
        elif len(line) >= 4:
            status_code = line[:2].strip() or "M"
            file_rel = line[3:].strip().strip('"')
            if " -> " in file_rel:
                file_rel = file_rel.split(" -> ")[-1].strip()
            parts = tuple(p for p in file_rel.replace("\\", "/").split("/") if p)
            if is_sensitive_rel_parts(parts):
                continue
            changed_files.append({"status": status_code, "path": file_rel})

    rc_br, out_br = await _run_git_readonly(project_root, ["branch", "--format=%(refname:short)"])
    branches = [b.strip() for b in out_br.splitlines() if b.strip()] if rc_br == 0 else ([branch] if branch else [])

    rc_log, out_log = await _run_git_readonly(
        project_root,
        ["log", "-n", "12", "--pretty=format:%H%x1f%h%x1f%an%x1f%cI%x1f%s"],
    )
    commits: list[dict[str, str]] = []
    if rc_log == 0:
        safe_log, _ = _sanitize_git_output(out_log, server_token=server_token)
        for ln in safe_log.splitlines():
            parts = ln.split("\x1f")
            if len(parts) == 5:
                commits.append(
                    {
                        "hash": parts[0],
                        "short_hash": parts[1],
                        "author": parts[2],
                        "date": parts[3],
                        "subject": parts[4],
                    }
                )

    summary = f"Rama {branch or 'HEAD'} · {len(changed_files)} cambios sin confirmar"
    return {
        "is_git_repo": True,
        "branch": branch,
        "branches": branches[:20],
        "changed_files": changed_files[:100],
        "recent_commits": commits,
        "summary": summary,
    }


async def get_git_diff(
    project_root: Path,
    rel_path: str | None = None,
    *,
    server_token: str = "",
) -> dict[str, Any]:
    """Devuelve diff unificado sanitizado de un archivo concreto o del repositorio (solo lectura)."""
    if not (project_root / ".git").exists():
        return {"path": rel_path or "", "diff": "", "truncated": False, "redacted_secrets_count": 0}

    norm_rel = ""
    args = ["diff", "HEAD"]
    if rel_path and rel_path.strip():
        _, norm_rel = resolve_confined_path(project_root, rel_path)
        args.extend(["--", norm_rel])

    rc, out = await _run_git_readonly(project_root, args)
    if rc != 0:
        # Fallback si aún no existe HEAD (repo sin primer commit)
        args_fallback = ["diff"] + (["--", norm_rel] if norm_rel else [])
        _, out = await _run_git_readonly(project_root, args_fallback)

    # Si es archivo nuevo sin trackear, intentar mostrar vista previa como diff añadido
    if not out.strip() and norm_rel:
        preview = read_file_preview(project_root, norm_rel, server_token=server_token)
        if preview["content_kind"] in ("text", "markdown") and preview["content"]:
            added_lines = "\n".join(f"+{ln}" for ln in preview["content"].splitlines()[:300])
            out = f"--- /dev/null\n+++ b/{norm_rel}\n{added_lines}"

    truncated = False
    if len(out.encode("utf-8")) > MAX_GIT_DIFF_BYTES:
        out = out[:MAX_GIT_DIFF_BYTES] + "\n... [diff truncado por límite de seguridad de 512 KB]"
        truncated = True

    safe_diff, redacted_count = _sanitize_git_output(out, server_token=server_token)
    return {
        "path": norm_rel,
        "diff": safe_diff,
        "truncated": truncated,
        "redacted_secrets_count": redacted_count,
    }
