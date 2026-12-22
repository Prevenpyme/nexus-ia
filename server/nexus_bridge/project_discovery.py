"""Descubrimiento dinámico y seguro de proyectos dentro de carpetas raíz autorizadas.

Protecciones obligatorias:
- Solo explora directorios contenidos en `authorized_roots` (y proyectos explícitos en `allowed_projects`).
- Bloquea enlaces simbólicos y junctions NTFS de Windows (`FILE_ATTRIBUTE_REPARSE_POINT`).
- Deduplica proyectos por ruta canónica real.
- Detecta tanto proyectos con Git como proyectos sin Git.
- Permite excluir proyectos concretos por nombre, slug o ruta canónica.
"""

from __future__ import annotations

import os
import re
import stat
from dataclasses import dataclass
from datetime import datetime, timezone
from pathlib import Path
from typing import Any

from .config import AuthorizedProject

SKIP_DISCOVERY_NAMES = {
    ".git",
    ".svn",
    ".hg",
    ".venv",
    "venv",
    "__pycache__",
    "node_modules",
    ".idea",
    ".vscode",
    ".gradle",
    "build",
    "dist",
    "target",
    "$recycle.bin",
    "system volume information",
}

PROJECT_MARKER_DESCRIPTIONS: list[tuple[str, str]] = [
    (".agents", "Antigravity"),
    ("AGENTS.md", "Antigravity"),
    ("build.gradle.kts", "Android / Gradle"),
    ("build.gradle", "Android / Gradle"),
    ("pyproject.toml", "Python"),
    ("requirements.txt", "Python"),
    ("package.json", "Node / Web"),
    ("Cargo.toml", "Rust"),
    ("go.mod", "Go"),
    ("pom.xml", "Java / Maven"),
    ("CMakeLists.txt", "C / C++"),
]


def is_reparse_or_symlink(path: Path) -> bool:
    """Detecta enlaces simbólicos POSIX/Windows y junctions NTFS (`FILE_ATTRIBUTE_REPARSE_POINT`)."""
    try:
        if os.path.islink(path):
            return True
        st = os.lstat(path)
        attrs = getattr(st, "st_file_attributes", 0)
        reparse_flag = getattr(stat, "FILE_ATTRIBUTE_REPARSE_POINT", 0x0400)
        if attrs & reparse_flag:
            return True
        if stat.S_ISLNK(st.st_mode):
            return True
    except OSError:
        return True
    return False


def slugify_project_id(name: str) -> str:
    s = name.strip().lower()
    s = re.sub(r"[^a-z0-9]+", "-", s).strip("-")
    return s or "proyecto"


def _iso_from_mtime(mtime: float) -> str:
    return datetime.fromtimestamp(mtime, tz=timezone.utc).isoformat(timespec="seconds").replace("+00:00", "Z")


def compute_project_last_modified(project_path: Path) -> str | None:
    """Calcula la última fecha de modificación relevante del proyecto (escaneo superficial rápido)."""
    latest = 0.0
    try:
        latest = max(latest, project_path.stat().st_mtime)
        # Escaneo acotado (nivel 1 y 2) ignorando directorios pesados
        with os.scandir(project_path) as it1:
            for e1 in it1:
                if e1.name.lower() in SKIP_DISCOVERY_NAMES or e1.name.startswith("."):
                    continue
                p1 = Path(e1.path)
                if is_reparse_or_symlink(p1):
                    continue
                try:
                    st1 = e1.stat(follow_symlinks=False)
                    latest = max(latest, st1.st_mtime)
                    if e1.is_dir(follow_symlinks=False):
                        with os.scandir(e1.path) as it2:
                            count = 0
                            for e2 in it2:
                                if count > 120:
                                    break
                                count += 1
                                if e2.name.lower() in SKIP_DISCOVERY_NAMES:
                                    continue
                                try:
                                    latest = max(latest, e2.stat(follow_symlinks=False).st_mtime)
                                except OSError:
                                    pass
                except OSError:
                    pass
    except OSError:
        return None
    return _iso_from_mtime(latest) if latest > 0 else None


def detect_project_summary(project_path: Path) -> tuple[bool, str]:
    """Detecta si el proyecto usa Git y genera una descripción honesta de tecnologías detectadas."""
    has_git = (project_path / ".git").exists() and not is_reparse_or_symlink(project_path / ".git")
    tags: list[str] = []
    if has_git:
        tags.append("Git")
    for marker, label in PROJECT_MARKER_DESCRIPTIONS:
        if (project_path / marker).exists() and label not in tags:
            tags.append(label)
    if not tags:
        return has_git, "Carpeta de proyecto (sin Git)"
    return has_git, " · ".join(tags)


@dataclass(frozen=True)
class ResolvedProject:
    project: AuthorizedProject
    source_kind: str  # "configured" | "discovered"
    has_git: bool
    last_modified_at: str | None


class ProjectDiscoveryService:
    """Resuelve el catálogo dinámico y seguro de proyectos combinando raíces autorizadas y proyectos explícitos."""

    def __init__(
        self,
        *,
        explicit_projects: dict[str, AuthorizedProject],
        authorized_roots: tuple[Path, ...],
        excluded_projects: tuple[str, ...] = (),
    ) -> None:
        self._explicit = dict(explicit_projects)
        self._roots = tuple(authorized_roots)
        self._excluded_norm = {e.strip().lower() for e in excluded_projects if e.strip()}
        self._excluded_paths: set[str] = set()
        for e in excluded_projects:
            try:
                p = Path(e)
                if p.is_absolute():
                    self._excluded_paths.add(os.path.normcase(os.path.realpath(str(p))))
            except Exception:
                pass

    def _is_excluded(self, name: str, pid: str, canonical_path: Path) -> bool:
        if name.strip().lower() in self._excluded_norm:
            return True
        if pid.strip().lower() in self._excluded_norm:
            return True
        norm_p = os.path.normcase(str(canonical_path))
        if norm_p in self._excluded_paths:
            return True
        return False

    def discover_all(self) -> dict[str, ResolvedProject]:
        """Devuelve un diccionario deduplicado por ruta canónica de todos los proyectos autorizados."""
        by_id: dict[str, ResolvedProject] = {}
        seen_paths: set[str] = set()

        # 1. Proyectos explícitos configurados (ej. sandboxes aislados) tienen prioridad de ID/descripción
        for pid, proj in self._explicit.items():
            try:
                if not proj.path.is_dir() or is_reparse_or_symlink(proj.path):
                    continue
                real_p = Path(os.path.realpath(str(proj.path)))
            except OSError:
                continue
            if self._is_excluded(proj.name, pid, real_p):
                continue
            norm_key = os.path.normcase(str(real_p))
            if norm_key in seen_paths:
                continue
            seen_paths.add(norm_key)
            has_git, auto_desc = detect_project_summary(real_p)
            clean_proj = AuthorizedProject(
                id=pid,
                name=proj.name,
                path=real_p,
                description=proj.description or auto_desc,
            )
            by_id[pid] = ResolvedProject(
                project=clean_proj,
                source_kind="configured",
                has_git=has_git,
                last_modified_at=compute_project_last_modified(real_p),
            )

        # 2. Auto-descubrimiento en carpetas raíz autorizadas (con Git o sin Git)
        for root in self._roots:
            try:
                if not root.is_dir() or is_reparse_or_symlink(root):
                    continue
                root_real = Path(os.path.realpath(str(root)))
            except OSError:
                continue

            try:
                entries = sorted(os.scandir(root_real), key=lambda e: e.name.lower())
            except OSError:
                continue

            for entry in entries:
                name = entry.name
                if name.startswith(".") or name.lower() in SKIP_DISCOVERY_NAMES:
                    continue
                candidate = Path(entry.path)
                # Protección estricta contra symlinks y junctions NTFS de Windows
                if is_reparse_or_symlink(candidate):
                    continue
                if not entry.is_dir(follow_symlinks=False):
                    continue
                try:
                    real_p = Path(os.path.realpath(str(candidate)))
                    if not real_p.is_relative_to(root_real):
                        continue
                except (OSError, ValueError):
                    continue

                norm_key = os.path.normcase(str(real_p))
                if norm_key in seen_paths:
                    continue

                base_slug = slugify_project_id(name)
                pid = base_slug
                suffix = 2
                while pid in by_id:
                    pid = f"{base_slug}-{suffix}"
                    suffix += 1

                if self._is_excluded(name, pid, real_p):
                    continue

                seen_paths.add(norm_key)
                has_git, auto_desc = detect_project_summary(real_p)
                discovered = AuthorizedProject(
                    id=pid,
                    name=name,
                    path=real_p,
                    description=auto_desc,
                )
                by_id[pid] = ResolvedProject(
                    project=discovered,
                    source_kind="discovered",
                    has_git=has_git,
                    last_modified_at=compute_project_last_modified(real_p),
                )

        return by_id
