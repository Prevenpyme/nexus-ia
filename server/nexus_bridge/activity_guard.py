"""WorkspaceActivityGuard — Detección de actividad concurrente y prevención de conflictos (Fase 8).

Diferencia de forma explícita y honesta los 6 estados obligatorios:
1. `desktop_confirmed`   — Actividad de Antigravity Desktop confirmada mediante hook oficial con lease vigente.
2. `nexus_confirmed`     — Actividad de Nexus IA confirmada (trabajo activo en este workspace o ruta solapada).
3. `possible_external`   — Posible actividad externa (`.git/index.lock` o modificaciones recientes fuera de Nexus IA).
4. `none_detected`       — Sin actividad detectada (AVISO: no garantiza al 100% que Desktop esté inactivo).
5. `unknown`             — Estado desconocido (sin hook instalado o sin poder leer el estado de presencia/disco).
6. `conflict_detected`   — Conflicto detectado (Desktop y Nexus IA activos simultáneamente o modificación externa
                           detectada durante un turno de Nexus IA mediante snapshot del árbol de trabajo).

Política de seguridad:
- Jamás trata la ausencia de cambios recientes o de `.git/index.lock` como prueba definitiva de inactividad de Desktop.
- Bloquea por defecto operaciones de modificación (`mode="default"`) cuando existe `desktop_confirmed`,
  `conflict_detected`, `possible_external` o `nexus_confirmed`, salvo confirmación explícita del usuario.
- Permite siempre consultas de solo lectura (explorador, Git, resumen de continuidad) con advertencia clara.
"""

from __future__ import annotations

import hashlib
import json
import os
from datetime import datetime, timezone
from pathlib import Path
from typing import Any, Literal

from .explorer import NOISY_TREE_DIRS
from .project_discovery import is_reparse_or_symlink
from .security import paths_overlap

ActivityState = Literal[
    "desktop_confirmed",
    "nexus_confirmed",
    "possible_external",
    "none_detected",
    "unknown",
    "conflict_detected",
]

STATE_LABELS_ES: dict[str, str] = {
    "desktop_confirmed": "Actividad de Desktop confirmada",
    "nexus_confirmed": "Actividad de Nexus IA confirmada",
    "possible_external": "Posible actividad externa",
    "none_detected": "Sin actividad detectada",
    "unknown": "Estado desconocido",
    "conflict_detected": "Conflicto detectado",
}

RECENT_EXTERNAL_WINDOW_SECONDS = 120
DEFAULT_PRESENCE_FILE_ENV = "NEXUS_IA_PRESENCE_FILE"
MUTUAL_EXCLUSION_LIMITATION_NOTICE = (
    "Limitación técnica real: Antigravity Desktop no ofrece un bloqueo exclusivo del sistema de archivos "
    "para clientes externos. La ausencia de señales recientes o de `.git/index.lock` NO garantiza al 100% "
    "que Desktop esté inactivo."
)


def _utc_now() -> datetime:
    return datetime.now(timezone.utc)


def _parse_iso(ts: str | None) -> datetime | None:
    if not ts:
        return None
    try:
        return datetime.fromisoformat(ts.replace("Z", "+00:00"))
    except Exception:
        return None


def default_presence_file() -> Path:
    override = os.environ.get(DEFAULT_PRESENCE_FILE_ENV, "").strip()
    if override:
        return Path(override)
    base = Path(os.environ.get("LOCALAPPDATA") or (Path.home() / ".local" / "share"))
    return base / "NexusIA" / "desktop_presence.json"


def capture_workspace_snapshot(project_root: Path, *, max_files: int = 400) -> dict[str, Any]:
    """Captura un snapshot ligero del árbol de trabajo (rutas + mtime_ns + tamaño) para detectar cambios concurrentes."""
    root_real = Path(os.path.realpath(str(project_root)))
    entries: dict[str, tuple[int, int]] = {}
    scanned = 0
    if not root_real.is_dir():
        return {"hash": "", "file_count": 0, "entries": {}}

    for current, dirs, files in os.walk(root_real):
        cur_path = Path(current)
        dirs[:] = [
            d
            for d in dirs
            if d not in NOISY_TREE_DIRS
            and d not in (".git", ".nexus", ".agents")
            and not is_reparse_or_symlink(cur_path / d)
        ]
        for fname in files:
            fpath = cur_path / fname
            if is_reparse_or_symlink(fpath):
                continue
            try:
                st = fpath.stat()
                rel = fpath.relative_to(root_real).as_posix()
                entries[rel] = (int(st.st_mtime_ns), int(st.st_size))
                scanned += 1
                if scanned >= max_files:
                    break
            except OSError:
                continue
        if scanned >= max_files:
            break

    digest = hashlib.sha256(
        "\n".join(f"{k}:{v[0]}:{v[1]}" for k, v in sorted(entries.items())).encode("utf-8")
    ).hexdigest()[:16]
    return {"hash": digest, "file_count": len(entries), "entries": entries}


def compare_snapshots(before: dict[str, Any], after: dict[str, Any]) -> list[str]:
    """Devuelve las rutas que cambiaron entre dos snapshots del árbol de trabajo."""
    e1 = before.get("entries") or {}
    e2 = after.get("entries") or {}
    changed: list[str] = []
    for k in set(e1.keys()) | set(e2.keys()):
        if e1.get(k) != e2.get(k):
            changed.append(k)
    return sorted(changed)


class WorkspaceActivityGuard:
    """Evalúa presencia de Desktop, trabajos de Nexus IA, `.git/index.lock` y cambios recientes."""

    def __init__(self, *, presence_file: Path | None = None) -> None:
        self._presence_file = presence_file
        self._conflict_flags: dict[str, dict[str, Any]] = {}

    @property
    def presence_file(self) -> Path:
        return self._presence_file or default_presence_file()

    def _norm_key(self, path: Path) -> str:
        return os.path.normcase(os.path.realpath(str(path)))

    def mark_detected_conflict(self, project_root: Path, *, reason: str, changed_files: list[str]) -> None:
        self._conflict_flags[self._norm_key(project_root)] = {
            "reason": reason,
            "changed_files": changed_files[:15],
            "detected_at": _utc_now().isoformat(timespec="seconds").replace("+00:00", "Z"),
        }

    def clear_conflict(self, project_root: Path) -> None:
        self._conflict_flags.pop(self._norm_key(project_root), None)

    def _read_presence_entry(self, project_root: Path) -> tuple[dict[str, Any] | None, bool, bool]:
        """Devuelve (entry_or_none, presence_file_readable, is_lease_active)."""
        pfile = self.presence_file
        if not pfile.is_file():
            return None, False, False
        try:
            raw = json.loads(pfile.read_text(encoding="utf-8"))
        except Exception:
            return None, False, False

        workspaces = raw.get("workspaces") if isinstance(raw, dict) else None
        if not isinstance(workspaces, dict):
            return None, True, False

        target_real = Path(os.path.realpath(str(project_root)))
        matched: dict[str, Any] | None = None
        for entry in workspaces.values():
            if not isinstance(entry, dict):
                continue
            epath_str = str(entry.get("workspace_path") or "").strip()
            if not epath_str:
                continue
            try:
                if paths_overlap(Path(epath_str), target_real):
                    matched = entry
                    break
            except Exception:
                continue

        if matched is None:
            return None, True, False

        now = _utc_now()
        exp_dt = _parse_iso(matched.get("expires_at"))
        is_active = (
            matched.get("state") == "active"
            and matched.get("origin") in ("desktop", "ide")
            and exp_dt is not None
            and exp_dt > now
        )
        return matched, True, is_active

    def _find_recent_external_files(
        self,
        project_root: Path,
        *,
        window_seconds: int = RECENT_EXTERNAL_WINDOW_SECONDS,
        ignore_before_epoch: float | None = None,
    ) -> list[str]:
        root_real = Path(os.path.realpath(str(project_root)))
        if not root_real.is_dir():
            return []
        now_ts = _utc_now().timestamp()
        cutoff = now_ts - window_seconds
        if ignore_before_epoch is not None and ignore_before_epoch > cutoff:
            cutoff = ignore_before_epoch

        recent: list[str] = []
        scanned = 0
        for current, dirs, files in os.walk(root_real):
            cur_path = Path(current)
            dirs[:] = [
                d
                for d in dirs
                if d not in NOISY_TREE_DIRS
                and d not in (".git", ".nexus", ".agents")
                and not is_reparse_or_symlink(cur_path / d)
            ]
            for fname in files:
                fpath = cur_path / fname
                if is_reparse_or_symlink(fpath):
                    continue
                scanned += 1
                if scanned > 600:
                    return recent
                try:
                    mtime = fpath.stat().st_mtime
                    if mtime >= cutoff:
                        recent.append(fpath.relative_to(root_real).as_posix())
                        if len(recent) >= 10:
                            return recent
                except OSError:
                    continue
        return recent

    def evaluate(
        self,
        project_root: Path,
        *,
        nexus_active_job_id: str | None = None,
        hook_installed: bool = False,
        last_nexus_write_epoch: float | None = None,
    ) -> dict[str, Any]:
        """Evalúa el estado real de actividad del workspace combinando todas las señales disponibles."""
        signals: list[str] = []
        git_index_lock = (project_root / ".git" / "index.lock").exists()
        if git_index_lock:
            signals.append("Detectado archivo de bloqueo .git/index.lock.")

        presence_entry, presence_readable, desktop_lease_active = self._read_presence_entry(project_root)
        if desktop_lease_active and presence_entry:
            signals.append(
                f"Hook oficial de {presence_entry.get('origin')} activo "
                f"(evento: {presence_entry.get('hook_event')}, expira: {presence_entry.get('expires_at')})."
            )
        elif presence_entry and presence_entry.get("state") == "active":
            signals.append("El lease anterior de Desktop ha caducado (TTL expirado).")

        if nexus_active_job_id:
            signals.append(f"Trabajo activo de Nexus IA en este workspace o ruta solapada ({nexus_active_job_id}).")

        recent_external = self._find_recent_external_files(
            project_root,
            ignore_before_epoch=(last_nexus_write_epoch + 2.0) if last_nexus_write_epoch else None,
        )
        if recent_external:
            signals.append(
                f"Archivos modificados en los últimos {RECENT_EXTERNAL_WINDOW_SECONDS}s: "
                + ", ".join(recent_external[:5])
            )

        conflict_record = self._conflict_flags.get(self._norm_key(project_root))

        state: ActivityState
        detail: str
        blocks_writes: bool

        if conflict_record is not None or (desktop_lease_active and nexus_active_job_id is not None):
            state = "conflict_detected"
            blocks_writes = True
            if conflict_record:
                detail = str(conflict_record.get("reason") or "Se detectó una modificación concurrente en el workspace.")
                signals.append(detail)
            else:
                detail = (
                    "Conflicto simultáneo: Antigravity Desktop y Nexus IA están activos al mismo tiempo "
                    "sobre este proyecto."
                )
        elif desktop_lease_active:
            state = "desktop_confirmed"
            blocks_writes = True
            detail = (
                "Antigravity Desktop tiene actividad confirmada en este proyecto mediante hook oficial. "
                "Se bloquean modificaciones por defecto; puedes consultar archivos en solo lectura."
            )
        elif nexus_active_job_id is not None:
            state = "nexus_confirmed"
            blocks_writes = True
            detail = (
                f"Nexus IA ya está ejecutando el trabajo {nexus_active_job_id} en este proyecto o ruta solapada."
            )
        elif git_index_lock or recent_external:
            state = "possible_external"
            blocks_writes = True
            detail = (
                "Se detectaron señales de actividad externa reciente (bloqueo Git o archivos recién modificados). "
                "Revisa el estado antes de autorizar cambios."
            )
        elif not hook_installed and not presence_readable:
            state = "unknown"
            blocks_writes = False
            detail = (
                "No hay hook oficial de Desktop instalado en este proyecto ni telemetría de presencia disponible. "
                "No se puede confirmar si Antigravity Desktop está abierto."
            )
        else:
            state = "none_detected"
            blocks_writes = False
            detail = (
                "No se ha detectado actividad concurrente reciente. "
                "Recuerda que esto no garantiza al 100% que Desktop no tenga archivos abiertos."
            )

        return {
            "state": state,
            "label": STATE_LABELS_ES[state],
            "detail": detail,
            "blocks_writes": blocks_writes,
            "allows_read_only": True,
            "desktop_guaranteed_inactive": False,
            "hook_installed": hook_installed,
            "git_index_lock": git_index_lock,
            "desktop_lease_active": desktop_lease_active,
            "desktop_last_event": presence_entry.get("hook_event") if presence_entry else None,
            "desktop_last_seen_at": presence_entry.get("updated_at") if presence_entry else None,
            "desktop_expires_at": presence_entry.get("expires_at") if presence_entry else None,
            "nexus_active_job_id": nexus_active_job_id,
            "recent_external_files": recent_external,
            "signals": signals,
            "limitation_notice": MUTUAL_EXCLUSION_LIMITATION_NOTICE,
        }
