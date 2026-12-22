"""Hook oficial de Nexus IA para Antigravity Desktop / CLI (Fase 8).

Cumple el contrato oficial de Antigravity Hooks (`https://antigravity.google/docs/hooks.md`):
- Lee el payload JSON desde `stdin`.
- Nunca accede a bases de datos internas ni credenciales privadas.
- Distingue Desktop (`/.gemini/antigravity/`) de CLI/ACP (`/.gemini/antigravity-cli/`) usando `transcriptPath`.
- Registra presencia temporal (lease con TTL de 180s) en `%LOCALAPPDATA%/NexusIA/desktop_presence.json`
  con escritura atómica (archivo temporal + os.replace).
- En `Stop` (cuando `fullyIdle=true` y el proyecto tiene continuidad activada en `.nexus/CONTEXTO.md`),
  actualiza de forma determinista y sin llamadas adicionales de IA el bloque de hechos verificados y
  `.nexus/contexto.meta.json`, redactando cualquier posible secreto antes de escribir.
- Siempre sale con código 0 y `{}` por `stdout` para no interferir jamás con aprobaciones ni bucles.
"""

from __future__ import annotations

import hashlib
import json
import os
import re
import subprocess
import sys
import time
import uuid
from datetime import datetime, timedelta, timezone
from pathlib import Path
from typing import Any

PRESENCE_TTL_SECONDS = 180
MAX_HISTORY_ITEMS = 10

_SECRET_PATTERNS: list[tuple[re.Pattern[str], str]] = [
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
            r"(?im)(\b(?:api[_-]?key|api[_-]?token|secret[_-]?key|client[_-]?secret|access[_-]?token|refresh[_-]?token|private[_-]?key|password|passwd|auth[_-]?token|bearer[_-]?token)\s*[:=]\s*['\"]?)([^'\"\s#]{10,})(['\"]?)"
        ),
        r"\1[REDACTED_SECRET]\3",
    ),
]


def _utc_now() -> datetime:
    return datetime.now(timezone.utc)


def _iso(dt: datetime) -> str:
    return dt.isoformat(timespec="seconds").replace("+00:00", "Z")


def _redact(text: str) -> str:
    if not text:
        return ""
    out = text
    for pat, repl in _SECRET_PATTERNS:
        out = pat.sub(repl, out)
    return out


def _presence_file_path() -> Path:
    override = os.environ.get("NEXUS_IA_PRESENCE_FILE", "").strip()
    if override:
        return Path(override)
    base = Path(os.environ.get("LOCALAPPDATA") or (Path.home() / ".local" / "share"))
    return base / "NexusIA" / "desktop_presence.json"


def _detect_origin(transcript_path: str) -> str:
    norm = (transcript_path or "").replace("\\", "/").lower()
    if "/.gemini/antigravity-cli/" in norm:
        return "cli_acp"
    if "/.gemini/antigravity-ide/" in norm:
        return "ide"
    if "/.gemini/antigravity/" in norm:
        return "desktop"
    return "unknown"


def _atomic_write_text(path: Path, content: str) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    tmp = path.parent / f".{path.name}.tmp.{uuid.uuid4().hex[:8]}"
    tmp.write_text(content, encoding="utf-8")
    for attempt in range(4):
        try:
            os.replace(tmp, path)
            return
        except OSError:
            if attempt == 3:
                try:
                    tmp.unlink(missing_ok=True)
                except OSError:
                    pass
                return
            time.sleep(0.05)


def _norm_key(workspace_path: str) -> str:
    return os.path.normcase(os.path.realpath(workspace_path))


def _update_presence(
    *,
    workspace_path: str,
    origin: str,
    hook_event: str,
    state: str,
    conversation_id: str,
    model_name: str,
    last_tool: str = "",
    termination_reason: str = "",
) -> None:
    pfile = _presence_file_path()
    data: dict[str, Any] = {"workspaces": {}}
    if pfile.is_file():
        try:
            loaded = json.loads(pfile.read_text(encoding="utf-8"))
            if isinstance(loaded, dict) and isinstance(loaded.get("workspaces"), dict):
                data = loaded
        except Exception:
            data = {"workspaces": {}}

    now = _utc_now()
    expires = now + timedelta(seconds=PRESENCE_TTL_SECONDS)
    key = _norm_key(workspace_path)
    prev = data["workspaces"].get(key) if isinstance(data["workspaces"].get(key), dict) else {}

    entry: dict[str, Any] = {
        "workspace_path": str(Path(workspace_path).resolve()),
        "origin": origin,
        "state": state,  # "active" | "idle"
        "hook_event": hook_event,
        "conversation_id": conversation_id[:64],
        "model_name": model_name[:120],
        "last_tool": last_tool[:120] if last_tool else str(prev.get("last_tool", ""))[:120],
        "termination_reason": termination_reason[:80],
        "updated_at": _iso(now),
        "expires_at": _iso(expires) if state == "active" else _iso(now),
        "last_injected_revision": int(prev.get("last_injected_revision") or 0),
    }
    data["workspaces"][key] = entry
    data["updated_at"] = _iso(now)
    _atomic_write_text(pfile, json.dumps(data, indent=2, ensure_ascii=False))


def _maybe_build_mobile_sync_injection(workspace: Path) -> dict[str, Any] | None:
    """Si Nexus IA Mobile actualizó el proyecto, inyecta un único aviso en Antigravity Desktop."""
    meta_file = workspace / ".nexus" / "contexto.meta.json"
    ctx_file = workspace / ".nexus" / "CONTEXTO.md"
    if not meta_file.is_file() or not ctx_file.is_file():
        return None
    try:
        meta = json.loads(meta_file.read_text(encoding="utf-8"))
        if not isinstance(meta, dict):
            return None
        if meta.get("updated_by") != "nexus_ia":
            return None
        rev = int(meta.get("revision") or 0)
        if rev <= 0:
            return None
    except Exception:
        return None

    pfile = _presence_file_path()
    key = _norm_key(str(workspace))
    data: dict[str, Any] = {"workspaces": {}}
    if pfile.is_file():
        try:
            loaded = json.loads(pfile.read_text(encoding="utf-8"))
            if isinstance(loaded, dict) and isinstance(loaded.get("workspaces"), dict):
                data = loaded
        except Exception:
            pass

    prev = data["workspaces"].get(key) if isinstance(data["workspaces"].get(key), dict) else {}
    last_injected = int(prev.get("last_injected_revision") or 0)
    if rev <= last_injected:
        return None

    # Marcar como ya notificado a Desktop para no repetir en cada turno
    prev["last_injected_revision"] = rev
    data["workspaces"][key] = prev
    _atomic_write_text(pfile, json.dumps(data, indent=2, ensure_ascii=False))

    updated_at = str(meta.get("updated_at") or "")
    hist = meta.get("history") if isinstance(meta.get("history"), list) else []
    last_summary = ""
    if hist and isinstance(hist[-1], dict):
        last_summary = _redact(str(hist[-1].get("summary") or ""))[:180]

    msg = (
        f"AVISO AUTOMÁTICO DE CONTINUIDAD NEXUS IA: Mientras no estabas en el PC, se realizaron cambios en este proyecto "
        f"desde Nexus IA Mobile (revisión #{rev}, {updated_at}). "
        + (f"Último resumen registrado: {last_summary}. " if last_summary else "")
        + "ANTES de modificar archivos o continuar, lee `.nexus/CONTEXTO.md` y comienza tu respuesta recordando brevemente "
        "al usuario qué cambios se hicieron desde el móvil para que no pierda el hilo ni sobrescriba su propio trabajo."
    )
    return {
        "injectSteps": [
            {
                "systemMessage": {
                    "systemMessage": msg,
                    "metadata": {"source": "nexus_ia_continuity", "revision": rev},
                }
            }
        ]
    }


def _quick_git_summary(workspace: Path) -> tuple[str, list[str]]:
    if not (workspace / ".git").exists():
        return "", []
    kwargs: dict[str, Any] = (
        {"creationflags": subprocess.CREATE_NO_WINDOW} if hasattr(subprocess, "CREATE_NO_WINDOW") else {}
    )
    branch = ""
    changed: list[str] = []
    try:
        br = subprocess.run(
            ["git", "rev-parse", "--abbrev-ref", "HEAD"],
            cwd=str(workspace),
            capture_output=True,
            text=True,
            timeout=3,
            **kwargs,
        )
        if br.returncode == 0:
            branch = br.stdout.strip()
        st = subprocess.run(
            ["git", "status", "--porcelain"],
            cwd=str(workspace),
            capture_output=True,
            text=True,
            timeout=3,
            **kwargs,
        )
        if st.returncode == 0:
            for line in st.stdout.splitlines()[:15]:
                if len(line) >= 4:
                    changed.append(line[3:].strip())
    except Exception:
        pass
    return branch, changed


def _update_context_on_stop(workspace: Path, origin: str, payload: dict[str, Any]) -> None:
    nexus_dir = workspace / ".nexus"
    ctx_file = nexus_dir / "CONTEXTO.md"
    meta_file = nexus_dir / "contexto.meta.json"
    if not ctx_file.is_file():
        # Proyecto no opt-in: jamás crear archivos en proyectos no activados
        return

    now_iso = _iso(_utc_now())
    raw_prompt = str(payload.get("lastUserInput") or "").strip()
    safe_prompt = _redact(raw_prompt).replace("\r", " ").replace("\n", " ")[:240]
    branch, changed = _quick_git_summary(workspace)
    model_name = str(payload.get("modelName") or "").strip()[:100]

    # Actualizar bloque de metadatos verificados dentro de CONTEXTO.md (sin destruir notas del agente)
    try:
        content = ctx_file.read_text(encoding="utf-8")
    except Exception:
        return

    marker_start = "<!-- NEXUS_AUTO_FACTS_START -->"
    marker_end = "<!-- NEXUS_AUTO_FACTS_END -->"
    origin_label = "Antigravity Desktop" if origin == "desktop" else ("Antigravity IDE" if origin == "ide" else origin)

    fact_lines = [
        marker_start,
        f"- **Última actualización automática:** `{now_iso}`",
        f"- **Origen de la actualización:** `{origin}` ({origin_label})",
    ]
    if model_name:
        fact_lines.append(f"- **Modelo observado:** `{model_name}`")
    if branch:
        fact_lines.append(f"- **Rama Git comprobada:** `{branch}` ({len(changed)} cambios pendientes)")
    if changed:
        fact_lines.append(f"- **Archivos modificados comprobados:** {', '.join(f'`{c}`' for c in changed[:8])}")
    if safe_prompt:
        fact_lines.append(f"- **Última instrucción registrada (extracto redactado):** {safe_prompt}")
    fact_lines.append(marker_end)
    block = "\n".join(fact_lines)

    if marker_start in content and marker_end in content:
        new_content = re.sub(
            re.escape(marker_start) + r".*?" + re.escape(marker_end),
            block,
            content,
            flags=re.DOTALL,
        )
    else:
        new_content = content.rstrip() + "\n\n## Hechos comprobados automáticamente\n\n" + block + "\n"

    _atomic_write_text(ctx_file, new_content)

    # Actualizar contexto.meta.json con control de revisión e historial limitado
    meta: dict[str, Any] = {
        "schema_version": 1,
        "enabled": True,
        "revision": 0,
        "history": [],
    }
    if meta_file.is_file():
        try:
            loaded = json.loads(meta_file.read_text(encoding="utf-8"))
            if isinstance(loaded, dict):
                meta.update(loaded)
        except Exception:
            pass

    revision = int(meta.get("revision") or 0) + 1
    checksum = hashlib.sha256(new_content.encode("utf-8")).hexdigest()[:16]
    history = list(meta.get("history") or [])
    history.append(
        {
            "revision": revision,
            "updated_at": now_iso,
            "origin": origin,
            "event": "desktop_hook_stop",
            "summary": safe_prompt[:120] or f"Turno finalizado en {origin_label}",
        }
    )
    meta.update(
        {
            "schema_version": 1,
            "enabled": True,
            "revision": revision,
            "updated_at": now_iso,
            "updated_by": origin,
            "checksum": checksum,
            "last_hook_event": "Stop",
            "history": history[-MAX_HISTORY_ITEMS:],
        }
    )
    _atomic_write_text(meta_file, json.dumps(meta, indent=2, ensure_ascii=False))


def main() -> int:
    try:
        raw = sys.stdin.read()
        if not raw.strip():
            print("{}")
            return 0
        payload = json.loads(raw)
        if not isinstance(payload, dict):
            print("{}")
            return 0

        hook_event = str(payload.get("hookEventName") or "").strip()
        transcript_path = str(payload.get("transcriptPath") or "")
        origin = _detect_origin(transcript_path)
        cwd = str(payload.get("cwd") or "").strip()
        if not cwd:
            ws = payload.get("workspacePaths") or []
            if isinstance(ws, list) and ws:
                cwd = str(ws[0])
        if not cwd:
            print("{}")
            return 0

        workspace = Path(cwd)
        if not workspace.is_dir():
            print("{}")
            return 0

        conv_id = str(payload.get("conversationId") or "")
        model_name = str(payload.get("modelName") or "")

        if origin in ("desktop", "ide"):
            if hook_event in ("SessionStart", "PreInvocation", "PostToolUse"):
                tool_name = ""
                if hook_event == "PostToolUse" and isinstance(payload.get("toolCall"), dict):
                    tool_name = str(payload["toolCall"].get("name") or "")
                _update_presence(
                    workspace_path=str(workspace),
                    origin=origin,
                    hook_event=hook_event,
                    state="active",
                    conversation_id=conv_id,
                    model_name=model_name,
                    last_tool=tool_name,
                )
                if hook_event in ("SessionStart", "PreInvocation"):
                    injected = _maybe_build_mobile_sync_injection(workspace)
                    if injected is not None:
                        print(json.dumps(injected, ensure_ascii=False))
                        return 0
            elif hook_event == "Stop":
                fully_idle = bool(payload.get("fullyIdle", True))
                _update_presence(
                    workspace_path=str(workspace),
                    origin=origin,
                    hook_event=hook_event,
                    state="idle" if fully_idle else "active",
                    conversation_id=conv_id,
                    model_name=model_name,
                    termination_reason=str(payload.get("terminationReason") or ""),
                )
                if fully_idle:
                    _update_context_on_stop(workspace, origin, payload)
    except Exception:
        # Nunca bloquear a Antigravity ante un fallo interno del hook
        pass

    print("{}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
