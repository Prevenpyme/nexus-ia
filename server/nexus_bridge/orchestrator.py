"""Orquestador central de Nexus IA Bridge (Fase 7: cola persistente, concurrencia multi-proyecto y ACP avanzado).

Coordina:
- Ciclo de vida de conversaciones y trabajos desacoplados de la conexión WebSocket.
- Bloqueo por workspace (incluyendo rutas solapadas padre/hijo) para evitar ediciones simultáneas conflictivas.
- Cola persistente FIFO/reordenable con ejecución secuencial por proyecto y paralela entre proyectos independientes.
- Idempotencia por client_request_id para evitar instrucciones duplicadas tras reconexiones.
- Flujo de autorizaciones interactivas con denegación segura por timeout.
- Recuperación segura tras reinicio: jamás repite automáticamente trabajos inciertos.
- Difusión y replay secuencial de eventos para clientes móviles (y futuro reloj BLE).
"""

from __future__ import annotations

import asyncio
import logging
import time
import uuid
from dataclasses import dataclass
from datetime import datetime, timedelta, timezone
from pathlib import Path
from typing import Any, Literal

from . import __version__
from .activity_guard import WorkspaceActivityGuard, capture_workspace_snapshot, compare_snapshots
from .backends.base import AgentBackend, PermissionRequestData, StreamEvent
from .config import AuthorizedProject, BridgeConfig
from .continuity import ContinuityConflictError, ContinuityManager
from .database import BridgeDatabase
from .explorer import (
    ExplorerError,
    get_git_diff,
    get_git_info,
    is_sensitive_rel_parts,
    list_directory_tree,
    list_recent_files,
    read_file_preview,
    resolve_confined_path,
    verify_download_allowed,
)
from .project_discovery import ProjectDiscoveryService, ResolvedProject, is_reparse_or_symlink
from .security import paths_overlap, redact_sensitive, truncate_compact
from .windows_notifier import WindowsToastNotifier

logger = logging.getLogger(__name__)

DESKTOP_CONVERSATIONS_NOTICE = (
    "Las conversaciones de Nexus IA y Antigravity CLI/ACP son compatibles entre sí; "
    "las conversaciones privadas de Antigravity Desktop no están expuestas por ACP."
)


class BridgeError(Exception):
    status_code: int = 400


class ProjectUnauthorizedError(BridgeError):
    status_code = 403


class ResourceNotFoundError(BridgeError):
    status_code = 404


class WorkspaceConflictError(BridgeError):
    status_code = 409


class ApprovalConflictError(BridgeError):
    status_code = 409


class UnsupportedCapabilityError(BridgeError):
    status_code = 501


@dataclass
class _PendingApprovalHandle:
    approval_id: str
    job_id: str
    conversation_id: str
    future: asyncio.Future[Literal["allow_once", "reject"]]


@dataclass
class _ActiveJobHandle:
    job_id: str
    conversation_id: str
    backend_session_id: str
    project_id: str
    workspace_path: Path
    task: asyncio.Task[None] | None = None
    cancelled_requested: bool = False


def _parse_iso(ts: str | None) -> datetime | None:
    if not ts:
        return None
    try:
        return datetime.fromisoformat(ts.replace("Z", "+00:00"))
    except Exception:
        return None


class BridgeOrchestrator:
    """Coordina backend de agente, SQLite, cola persistente, concurrencia, autorizaciones y WS."""

    def __init__(self, config: BridgeConfig, db: BridgeDatabase, backend: AgentBackend) -> None:
        self.config = config
        self.db = db
        self.backend = backend
        self.started_at = time.monotonic()
        self.max_concurrent_jobs: int = config.max_concurrent_jobs

        self._coord_lock = asyncio.Lock()
        self._active_jobs: dict[str, _ActiveJobHandle] = {}  # job_id -> handle
        self._pending_approvals: dict[str, _PendingApprovalHandle] = {}  # approval_id -> handle
        self._subscribers: set[asyncio.Queue[dict[str, Any]]] = set()
        self._discovery = ProjectDiscoveryService(
            explicit_projects=config.allowed_projects,
            authorized_roots=config.authorized_roots,
            excluded_projects=config.excluded_projects,
        )
        self._projects_cache: tuple[float, dict[str, ResolvedProject]] | None = None
        self._continuity = ContinuityManager(server_token=config.api_token)
        self._activity_guard = WorkspaceActivityGuard()
        self._last_nexus_write_epoch: dict[str, float] = {}
        self.approval_policy: Literal["manual", "read_and_edit", "auto_all"] = "manual"
        self._win_notifier = WindowsToastNotifier(enabled=True)

    def _fire_windows_toast(self, *, title: str, body: str, project_name: str = "") -> None:
        if not self._win_notifier.is_active():
            return
        asyncio.create_task(
            self._win_notifier.notify(title=title, body=body, project_name=project_name),
            name="nexus-win-toast",
        )

    @staticmethod
    def _conversation_kind_for(source_origin: str | None) -> str:
        origin = (source_origin or "nexus_ia").strip().lower()
        if origin == "acp_cli":
            return "original_cli_acp"
        if origin == "desktop_context_continuity":
            return "desktop_context_continuity"
        return "new_no_context"

    def _enrich_conversation(self, conv: dict[str, Any]) -> dict[str, Any]:
        out = dict(conv)
        out["conversation_kind"] = self._conversation_kind_for(out.get("source_origin"))
        return out

    def _get_resolved_projects(self, *, force_refresh: bool = False) -> dict[str, ResolvedProject]:
        now = time.monotonic()
        if not force_refresh and self._projects_cache is not None and (now - self._projects_cache[0]) < 15.0:
            return self._projects_cache[1]
        discovered = self._discovery.discover_all()
        self._projects_cache = (now, discovered)
        return discovered

    async def startup(self) -> None:
        await self.db.initialize()
        saved_policy = await self.db.get_setting("approval_policy", "manual")
        if saved_policy in ("manual", "read_and_edit", "auto_all"):
            self.approval_policy = saved_policy  # type: ignore[assignment]
        orphaned = await self.db.mark_orphaned_records_on_startup()
        await self.backend.startup()
        await self.db.record_audit(
            "server_startup",
            "ok",
            actor="system",
            details={
                "version": __version__,
                "backend": self.backend.backend_name,
                "provider": self.backend.provider_name,
                "max_concurrent_jobs": self.max_concurrent_jobs,
                "authorized_projects": list(self._get_resolved_projects(force_refresh=True).keys()),
                "authorized_roots": [str(r) for r in self.config.authorized_roots],
                "orphaned_records_marked": orphaned,
            },
        )

    async def shutdown(self) -> None:
        for handle in list(self._pending_approvals.values()):
            if not handle.future.done():
                handle.future.set_result("reject")
            await self.db.resolve_approval(
                handle.approval_id,
                status="cancelled_denied",
                decision="reject",
                reason="Servidor detenido: denegación segura automática",
            )
        self._pending_approvals.clear()

        for job_handle in list(self._active_jobs.values()):
            try:
                await self.backend.cancel_turn(job_handle.backend_session_id)
            except Exception:
                pass
            if job_handle.task and not job_handle.task.done():
                job_handle.task.cancel()
        tasks = [h.task for h in self._active_jobs.values() if h.task is not None]
        if tasks:
            await asyncio.gather(*tasks, return_exceptions=True)
        self._active_jobs.clear()

        await self.backend.shutdown()
        await self.db.record_audit("server_shutdown", "ok", actor="system")
        await self.db.close()

    # --- Suscripción de clientes WebSocket ---

    def subscribe(self) -> asyncio.Queue[dict[str, Any]]:
        queue: asyncio.Queue[dict[str, Any]] = asyncio.Queue(maxsize=500)
        self._subscribers.add(queue)
        return queue

    def unsubscribe(self, queue: asyncio.Queue[dict[str, Any]]) -> None:
        self._subscribers.discard(queue)

    @property
    def connected_clients_count(self) -> int:
        return len(self._subscribers)

    async def _publish_event(
        self,
        event_type: str,
        payload: dict[str, Any],
        *,
        conversation_id: str | None = None,
        job_id: str | None = None,
        compact_summary: str = "",
        requires_action: bool = False,
    ) -> dict[str, Any]:
        event = await self.db.append_event(
            event_type,
            payload,
            conversation_id=conversation_id,
            job_id=job_id,
            compact_summary=compact_summary,
            requires_action=requires_action,
        )
        for q in list(self._subscribers):
            try:
                q.put_nowait(event)
            except asyncio.QueueFull:
                logger.warning("Cola WebSocket llena; el cliente podrá sincronizar desde seq=%s", event["seq"])
        return event

    # --- Estado, capacidades dinámicas y proyectos ---

    async def get_status(self) -> dict[str, Any]:
        latest_seq = await self.db.get_latest_event_seq()
        health = await self.backend.check_health()
        queued = await self.db.list_queued_jobs()
        return {
            "service": "Nexus IA Bridge",
            "version": __version__,
            "uptime_seconds": round(time.monotonic() - self.started_at, 2),
            "backend_name": self.backend.backend_name,
            "provider_name": self.backend.provider_name,
            "antigravity_connected": bool(health.get("connected", False)),
            "antigravity_detail": str(health.get("detail", "")),
            "antigravity_version": health.get("version"),
            "bind_host": self.config.host,
            "remote_access_restricted": bool(self.config.allowed_client_ips),
            "capabilities": self.backend.capabilities.to_dict(),
            "authorized_projects_count": len(self._get_resolved_projects()),
            "active_jobs_count": len(self._active_jobs),
            "queued_jobs_count": len(queued),
            "max_concurrent_jobs": self.max_concurrent_jobs,
            "pending_approvals_count": len(self._pending_approvals),
            "connected_clients_count": self.connected_clients_count,
            "latest_event_seq": latest_seq,
            "approval_policy": self.approval_policy,
            "auto_all_disabled": False,
            "cloudflare_enabled": self.config.cloudflare_enabled,
        }

    async def update_approval_policy(
        self,
        policy: str,
        *,
        actor: str = "client",
    ) -> dict[str, Any]:
        if policy not in ("manual", "read_and_edit", "auto_all"):
            raise BridgeError(f"Política de aprobación no válida: {policy}")
        self.approval_policy = policy  # type: ignore[assignment]
        await self.db.set_setting("approval_policy", policy)
        await self.db.record_audit(
            "approval_policy_updated",
            "ok",
            actor=actor,
            resource_type="settings",
            resource_id="approval_policy",
            details={"approval_policy": policy},
        )
        return {"approval_policy": self.approval_policy, "auto_all_disabled": False}

    async def get_capabilities(self) -> dict[str, Any]:
        resolved = self._get_resolved_projects()
        sample_workspace = next((rp.project.path for rp in resolved.values()), None)
        data = await self.backend.get_dynamic_capabilities(sample_workspace=sample_workspace)
        data.setdefault("desktop_notice", DESKTOP_CONVERSATIONS_NOTICE)
        return data

    async def list_projects(self, *, force_refresh: bool = False) -> list[dict[str, Any]]:
        resolved_map = await asyncio.to_thread(self._get_resolved_projects, force_refresh=force_refresh)
        meta_map = await self.db.get_all_project_metadata()
        stats_map = await self.db.get_project_stats()
        result: list[dict[str, Any]] = []
        for rp in resolved_map.values():
            proj = rp.project
            conflict = self._find_workspace_conflict(proj.path)
            meta = meta_map.get(proj.id, {})
            stats = stats_map.get(proj.id, {})
            pending_apps = int(stats.get("pending_approvals_count", 0))
            active_cnt = int(stats.get("active_jobs_count", 0))
            queued_cnt = int(stats.get("queued_jobs_count", 0))
            if pending_apps > 0:
                activity_status = "waiting_approval"
            elif conflict is not None or active_cnt > 0:
                activity_status = "running"
            elif queued_cnt > 0:
                activity_status = "queued"
            else:
                activity_status = "idle"

            last_act = stats.get("last_activity_at")
            if rp.last_modified_at and (last_act is None or rp.last_modified_at > last_act):
                last_act = rp.last_modified_at

            git_branch = ""
            git_changed = 0
            if rp.has_git:
                ginfo = await get_git_info(proj.path, server_token=self.config.api_token)
                git_branch = str(ginfo.get("branch", ""))
                git_changed = len(ginfo.get("changed_files") or [])

            item = proj.to_public_dict()
            item["alias"] = meta.get("alias", "")
            item["favorite"] = bool(meta.get("favorite", False))
            item["busy"] = conflict is not None
            item["activity_status"] = activity_status
            item["active_job_id"] = conflict.job_id if conflict else None
            item["conversations_count"] = int(stats.get("conversations_count", 0))
            item["active_jobs_count"] = max(active_cnt, 1 if conflict and conflict.project_id == proj.id else 0)
            item["queued_jobs_count"] = queued_cnt
            item["pending_approvals_count"] = pending_apps
            item["last_activity_at"] = last_act
            item["last_accessed_at"] = meta.get("last_accessed_at")
            item["last_modified_at"] = rp.last_modified_at
            item["source_kind"] = rp.source_kind
            item["has_git"] = rp.has_git
            item["git_branch"] = git_branch
            item["git_changed_count"] = git_changed
            continuity_on = self._continuity.is_enabled(proj.path)
            hook_on = self._continuity.is_hook_installed(proj.path)
            guard = self._activity_guard.evaluate(
                proj.path,
                nexus_active_job_id=conflict.job_id if conflict else None,
                hook_installed=hook_on,
                last_nexus_write_epoch=self._last_nexus_write_epoch.get(proj.id),
            )
            item["continuity_enabled"] = continuity_on
            item["activity_guard_state"] = guard["state"]
            result.append(item)
        return result

    async def update_project_preferences(
        self,
        project_id: str,
        *,
        alias: str | None = None,
        favorite: bool | None = None,
        mark_accessed: bool = False,
        actor: str = "client",
    ) -> dict[str, Any]:
        self._resolve_authorized_project(project_id)
        await self.db.upsert_project_metadata(
            project_id,
            alias=alias,
            favorite=favorite,
            mark_accessed=mark_accessed,
        )
        await self.db.record_audit(
            "project_preferences_updated",
            "ok",
            actor=actor,
            resource_type="project",
            resource_id=project_id,
            details={"alias_set": alias is not None, "favorite": favorite, "mark_accessed": mark_accessed},
        )
        projects = await self.list_projects()
        return next(p for p in projects if p["id"] == project_id)

    def _resolve_authorized_project(self, project_id: str) -> AuthorizedProject:
        resolved = self._get_resolved_projects()
        rp = resolved.get(project_id)
        if rp is None:
            # Reintento refrescando el disco por si se creó un proyecto nuevo recientemente
            resolved = self._get_resolved_projects(force_refresh=True)
            rp = resolved.get(project_id)
        if rp is None:
            raise ProjectUnauthorizedError(f"Proyecto no autorizado: {project_id!r}")
        return rp.project

    # --- Explorador de proyectos de SOLO LECTURA (Fase 7B) ---

    async def get_project_tree(
        self,
        project_id: str,
        *,
        rel_path: str = "",
        include_hidden: bool = False,
        actor: str = "client",
    ) -> dict[str, Any]:
        project = self._resolve_authorized_project(project_id)
        try:
            data = await asyncio.to_thread(
                list_directory_tree, project.path, rel_path, include_hidden=include_hidden
            )
            await self.db.record_audit(
                "explorer_tree",
                "ok",
                actor=actor,
                resource_type="project",
                resource_id=project_id,
                details={"path": data["current_path"], "entries": len(data["entries"])},
            )
            data["project_id"] = project_id
            return data
        except ExplorerError as exc:
            await self.db.record_audit(
                "explorer_access_denied",
                "denied",
                actor=actor,
                resource_type="project",
                resource_id=project_id,
                details={"op": "tree", "status_code": exc.status_code},
            )
            raise

    async def read_project_file(
        self,
        project_id: str,
        *,
        rel_path: str,
        actor: str = "client",
    ) -> dict[str, Any]:
        project = self._resolve_authorized_project(project_id)
        try:
            data = await asyncio.to_thread(
                read_file_preview, project.path, rel_path, server_token=self.config.api_token
            )
            await self.db.record_audit(
                "explorer_file_read",
                "ok",
                actor=actor,
                resource_type="project",
                resource_id=project_id,
                details={
                    "path": data["path"],
                    "kind": data["content_kind"],
                    "size_bytes": data["size_bytes"],
                    "redacted_secrets_count": data["redacted_secrets_count"],
                },
            )
            data["project_id"] = project_id
            return data
        except ExplorerError as exc:
            await self.db.record_audit(
                "explorer_access_denied",
                "denied",
                actor=actor,
                resource_type="project",
                resource_id=project_id,
                details={"op": "file", "status_code": exc.status_code},
            )
            raise

    async def prepare_project_download(
        self,
        project_id: str,
        *,
        rel_path: str,
        actor: str = "client",
    ) -> tuple[Path, str, str]:
        project = self._resolve_authorized_project(project_id)
        try:
            def _check() -> tuple[Path, str, int, str]:
                target, norm_rel = resolve_confined_path(project.path, rel_path)
                size, mime = verify_download_allowed(target, server_token=self.config.api_token)
                return target, norm_rel, size, mime

            target, norm_rel, size, mime = await asyncio.to_thread(_check)
            await self.db.record_audit(
                "explorer_download",
                "ok",
                actor=actor,
                resource_type="project",
                resource_id=project_id,
                details={"path": norm_rel, "size_bytes": size},
            )
            return target, target.name, mime
        except ExplorerError as exc:
            await self.db.record_audit(
                "explorer_access_denied",
                "denied",
                actor=actor,
                resource_type="project",
                resource_id=project_id,
                details={"op": "download", "status_code": exc.status_code},
            )
            raise

    async def get_project_recent_files(
        self,
        project_id: str,
        *,
        limit: int = 25,
    ) -> list[dict[str, Any]]:
        project = self._resolve_authorized_project(project_id)
        return await asyncio.to_thread(list_recent_files, project.path, limit=limit)

    async def get_project_git(self, project_id: str, *, actor: str = "client") -> dict[str, Any]:
        project = self._resolve_authorized_project(project_id)
        data = await get_git_info(project.path, server_token=self.config.api_token)
        data["project_id"] = project_id
        await self.db.record_audit(
            "explorer_git_read",
            "ok",
            actor=actor,
            resource_type="project",
            resource_id=project_id,
            details={"is_git_repo": data["is_git_repo"], "changed_files": len(data["changed_files"])},
        )
        return data

    async def get_project_git_diff(
        self,
        project_id: str,
        *,
        rel_path: str | None = None,
        actor: str = "client",
    ) -> dict[str, Any]:
        project = self._resolve_authorized_project(project_id)
        try:
            data = await get_git_diff(project.path, rel_path=rel_path, server_token=self.config.api_token)
            data["project_id"] = project_id
            await self.db.record_audit(
                "explorer_git_diff",
                "ok",
                actor=actor,
                resource_type="project",
                resource_id=project_id,
                details={"path": data["path"], "redacted_secrets_count": data["redacted_secrets_count"]},
            )
            return data
        except ExplorerError as exc:
            await self.db.record_audit(
                "explorer_access_denied",
                "denied",
                actor=actor,
                resource_type="project",
                resource_id=project_id,
                details={"op": "git_diff", "status_code": exc.status_code},
            )
            raise

    def _find_workspace_conflict(self, target_path: Path) -> _ActiveJobHandle | None:
        for handle in self._active_jobs.values():
            if paths_overlap(handle.workspace_path, target_path):
                return handle
        return None

    # --- Continuidad bidireccional Desktop <-> Nexus IA y WorkspaceActivityGuard (Fase 8) ---

    def _evaluate_activity_guard(self, project: AuthorizedProject) -> dict[str, Any]:
        conflict = self._find_workspace_conflict(project.path)
        hook_on = self._continuity.is_hook_installed(project.path)
        return self._activity_guard.evaluate(
            project.path,
            nexus_active_job_id=conflict.job_id if conflict else None,
            hook_installed=hook_on,
            last_nexus_write_epoch=self._last_nexus_write_epoch.get(project.id),
        )

    async def get_project_continuity_summary(self, project_id: str) -> dict[str, Any]:
        project = self._resolve_authorized_project(project_id)
        recent_jobs = await self.db.list_jobs(project_id=project.id, limit=8)
        guard = await asyncio.to_thread(self._evaluate_activity_guard, project)
        return await self._continuity.build_context_summary(
            project.path,
            project_id=project.id,
            project_name=project.name,
            recent_jobs=recent_jobs,
            activity_guard_info=guard,
        )

    async def preview_project_continuity(
        self,
        project_id: str,
        *,
        install_workspace_hook: bool = True,
    ) -> dict[str, Any]:
        project = self._resolve_authorized_project(project_id)
        data = await asyncio.to_thread(
            self._continuity.preview_activation,
            project.path,
            install_workspace_hook=install_workspace_hook,
        )
        data["project_id"] = project.id
        data["project_name"] = project.name
        return data

    async def activate_project_continuity(
        self,
        project_id: str,
        *,
        install_workspace_hook: bool = True,
        actor: str = "client",
    ) -> dict[str, Any]:
        project = self._resolve_authorized_project(project_id)
        res = await self._continuity.activate(
            project.path,
            project_name=project.name,
            project_description=project.description,
            install_workspace_hook=install_workspace_hook,
        )
        self._last_nexus_write_epoch[project.id] = time.time()
        res["project_id"] = project.id
        await self.db.record_audit(
            "continuity_activated",
            "ok",
            actor=actor,
            resource_type="project",
            resource_id=project.id,
            details={
                "created_files": res["created_files"],
                "modified_files": res["modified_files"],
                "hook_installed": res["hook_installed"],
            },
        )
        return res

    async def deactivate_project_continuity(
        self,
        project_id: str,
        *,
        restore_backup: bool = True,
        remove_context_files: bool = False,
        actor: str = "client",
    ) -> dict[str, Any]:
        project = self._resolve_authorized_project(project_id)
        res = await self._continuity.deactivate(
            project.path,
            restore_backup=restore_backup,
            remove_context_files=remove_context_files,
        )
        self._last_nexus_write_epoch[project.id] = time.time()
        res["project_id"] = project.id
        await self.db.record_audit(
            "continuity_deactivated",
            "ok",
            actor=actor,
            resource_type="project",
            resource_id=project.id,
            details={
                "removed_files": res["removed_files"],
                "restored_files": res["restored_files"],
            },
        )
        return res

    async def update_project_continuity(
        self,
        project_id: str,
        *,
        origin: str = "nexus_ia",
        expected_revision: int | None = None,
        current_objective: str | None = None,
        work_status: str | None = None,
        completed_tasks: list[str] | None = None,
        pending_tasks: list[str] | None = None,
        technical_decisions: list[str] | None = None,
        known_errors: list[str] | None = None,
        test_status: str | None = None,
        next_step: str | None = None,
        recent_change_note: str | None = None,
        actor: str = "client",
    ) -> dict[str, Any]:
        project = self._resolve_authorized_project(project_id)
        try:
            res = await self._continuity.update_context(
                project.path,
                project_name=project.name,
                project_description=project.description,
                origin=origin,
                summary_event="manual_update",
                expected_revision=expected_revision,
                current_objective=current_objective,
                work_status=work_status,
                completed_tasks=completed_tasks,
                pending_tasks=pending_tasks,
                technical_decisions=technical_decisions,
                known_errors=known_errors,
                test_status=test_status,
                next_step=next_step,
                recent_change_note=recent_change_note,
            )
        except FileNotFoundError as exc:
            raise ResourceNotFoundError(str(exc)) from exc
        except ContinuityConflictError as exc:
            raise WorkspaceConflictError(str(exc)) from exc

        self._last_nexus_write_epoch[project.id] = time.time()
        res["project_id"] = project.id
        await self.db.record_audit(
            "continuity_updated",
            "ok",
            actor=actor,
            resource_type="project",
            resource_id=project.id,
            details={
                "revision": res["revision"],
                "origin": res["updated_by"],
                "redactions_applied": res["redactions_applied"],
            },
        )
        await self._publish_event(
            "context_updated",
            {"project_id": project.id, "project_name": project.name, "revision": res["revision"], "origin": res["updated_by"]},
            compact_summary=f"Contexto actualizado en {project.name} (rev. #{res['revision']})",
        )
        self._fire_windows_toast(
            title="Contexto actualizado",
            body=f"Revisión #{res['revision']} guardada desde {res['updated_by']}.",
            project_name=project.name,
        )
        return res

    async def continue_project_with_context(
        self,
        project_id: str,
        *,
        instruction: str,
        input_source: str = "text",
        client_request_id: str | None = None,
        model: str | None = None,
        mode: str | None = None,
        reasoning_effort: str | None = None,
        allow_despite_activity_warning: bool = False,
        actor: str = "client",
    ) -> dict[str, Any]:
        """Crea una nueva conversación etiquetada como continuidad de contexto Desktop e inyecta el paquete acotado."""
        project = self._resolve_authorized_project(project_id)
        recent_jobs = await self.db.list_jobs(project_id=project.id, limit=6)
        guard = await asyncio.to_thread(self._evaluate_activity_guard, project)

        effective_mode = mode or self.config.default_agent_mode
        if effective_mode != "plan" and not allow_despite_activity_warning:
            if guard["state"] in ("desktop_confirmed", "conflict_detected") or (
                guard["state"] == "possible_external"
                and (guard["git_index_lock"] or self._continuity.is_enabled(project.path))
            ):
                await self.db.record_audit(
                    "desktop_activity_blocked",
                    "denied",
                    actor=actor,
                    resource_type="project",
                    resource_id=project.id,
                    details={"guard_state": guard["state"], "detail": guard["detail"]},
                )
                raise WorkspaceConflictError(
                    f"Bloqueo preventivo ({guard['label']}): {guard['detail']} "
                    "Puedes consultar archivos en solo lectura o confirmar explícitamente para continuar bajo tu responsabilidad."
                )

        pkg = await self._continuity.build_prompt_package(
            project.path,
            project_id=project.id,
            project_name=project.name,
            user_instruction=instruction,
            recent_jobs=recent_jobs,
            activity_guard_info=guard,
        )

        conv = await self.create_conversation(
            project.id,
            title=f"Continuidad · {project.name}",
            model=model,
            mode=effective_mode,
            reasoning_effort=reasoning_effort,
            source_origin="desktop_context_continuity",
            actor=actor,
        )
        job, deduplicated, queued = await self.submit_instruction(
            conv["id"],
            pkg["composed_prompt"],
            client_request_id=client_request_id,
            input_source=input_source,
            model=model,
            mode=effective_mode,
            reasoning_effort=reasoning_effort,
            enqueue_if_busy=False,
            allow_despite_activity_warning=allow_despite_activity_warning,
            actor=actor,
            display_text=instruction,
        )
        return {
            "conversation": conv,
            "job": job,
            "deduplicated": deduplicated,
            "queued": queued,
            "context_status": pkg["summary"]["context_status"],
            "package_chars": pkg["package_chars"],
            "truncated": pkg["truncated"],
        }

    # --- Conversaciones ---

    async def create_conversation(
        self,
        project_id: str,
        *,
        title: str | None = None,
        model: str | None = None,
        mode: str | None = None,
        reasoning_effort: str | None = None,
        source_origin: str = "nexus_ia",
        actor: str = "client",
    ) -> dict[str, Any]:
        try:
            project = self._resolve_authorized_project(project_id)
        except ProjectUnauthorizedError:
            await self.db.record_audit(
                "project_access_denied",
                "denied",
                actor=actor,
                resource_type="project",
                resource_id=project_id,
            )
            raise

        effective_mode = mode or self.config.default_agent_mode
        session = await self.backend.create_session(
            project.path,
            mode=effective_mode,
            model=model,
            reasoning_effort=reasoning_effort,
        )
        conv_id = str(uuid.uuid4())
        conv_title = title.strip() if title and title.strip() else f"Conversación en {project.name}"

        conv = await self.db.create_conversation(
            conv_id=conv_id,
            provider=session.provider,
            backend_session_id=session.backend_session_id,
            project_id=project.id,
            project_path=str(project.path),
            title=conv_title,
            model=model,
            mode=effective_mode,
            reasoning_effort=reasoning_effort,
            source_origin=source_origin,
        )
        conv = self._enrich_conversation(conv)
        await self.db.upsert_project_metadata(project.id, mark_accessed=True)
        await self.db.record_audit(
            "conversation_created",
            "ok",
            actor=actor,
            resource_type="conversation",
            resource_id=conv_id,
            details={
                "project_id": project.id,
                "mode": effective_mode,
                "model": model,
                "reasoning_effort": reasoning_effort,
                "provider": session.provider,
            },
        )
        await self._publish_event(
            "conversation_created",
            {"conversation": conv},
            conversation_id=conv_id,
            compact_summary=truncate_compact(f"Nueva conversación: {conv_title}", 80),
        )
        return conv

    async def get_conversation(self, conversation_id: str) -> dict[str, Any]:
        conv = await self.db.get_conversation(conversation_id)
        if conv is None:
            raise ResourceNotFoundError(f"Conversación no encontrada: {conversation_id}")
        return self._enrich_conversation(conv)

    async def list_conversations(
        self,
        project_id: str | None = None,
        *,
        include_archived: bool = False,
        favorite_only: bool = False,
        query: str | None = None,
        search_messages: bool = False,
        limit: int = 50,
    ) -> list[dict[str, Any]]:
        if project_id is not None:
            self._resolve_authorized_project(project_id)
        rows = await self.db.list_conversations(
            project_id=project_id,
            include_archived=include_archived,
            favorite_only=favorite_only,
            query=query,
            search_messages=search_messages,
            limit=limit,
        )
        return [self._enrich_conversation(r) for r in rows]

    async def update_conversation(
        self,
        conversation_id: str,
        *,
        title: str | None = None,
        favorite: bool | None = None,
        archived: bool | None = None,
        model: str | None = None,
        mode: str | None = None,
        reasoning_effort: str | None = None,
        actor: str = "client",
    ) -> dict[str, Any]:
        conv = await self.get_conversation(conversation_id)
        self._resolve_authorized_project(conv["project_id"])
        updated = await self.db.update_conversation_metadata(
            conversation_id,
            title=title,
            favorite=favorite,
            archived=archived,
            model=model,
            mode=mode,
            reasoning_effort=reasoning_effort,
        )
        assert updated is not None
        await self.db.record_audit(
            "conversation_updated",
            "ok",
            actor=actor,
            resource_type="conversation",
            resource_id=conversation_id,
            details={
                "renamed": title is not None,
                "favorite": favorite,
                "archived": archived,
                "model": model,
                "mode": mode,
                "reasoning_effort": reasoning_effort,
            },
        )
        return updated

    async def fork_conversation(
        self,
        conversation_id: str,
        *,
        title: str | None = None,
        actor: str = "client",
    ) -> dict[str, Any]:
        conv = await self.get_conversation(conversation_id)
        project = self._resolve_authorized_project(conv["project_id"])
        if not self.backend.capabilities.session_fork:
            raise UnsupportedCapabilityError("El backend actual no soporta bifurcación (fork) de sesiones.")

        try:
            forked_session = await self.backend.fork_session(
                conv["backend_session_id"],
                project.path,
                mode=conv["mode"] or self.config.default_agent_mode,
                model=conv.get("model"),
                reasoning_effort=conv.get("reasoning_effort"),
            )
        except NotImplementedError as exc:
            raise UnsupportedCapabilityError(str(exc)) from exc

        new_id = str(uuid.uuid4())
        new_title = title.strip() if title and title.strip() else f"{conv['title']} (rama)"
        forked_conv = await self.db.create_conversation(
            conv_id=new_id,
            provider=forked_session.provider,
            backend_session_id=forked_session.backend_session_id,
            project_id=project.id,
            project_path=str(project.path),
            title=new_title,
            model=conv.get("model"),
            mode=conv["mode"] or self.config.default_agent_mode,
            reasoning_effort=conv.get("reasoning_effort"),
            source_origin=conv.get("source_origin") or "nexus_ia",
            parent_conversation_id=conv["id"],
        )
        # Copiar el historial de mensajes visible en Nexus IA Bridge para continuidad inmediata en UI
        prev_messages = await self.db.list_messages(conversation_id, limit=200)
        for m in prev_messages:
            await self.db.add_message(
                conversation_id=new_id,
                role=m["role"],
                content=m["content"],
                input_source=m["input_source"],
            )
        await self.db.record_audit(
            "conversation_forked",
            "ok",
            actor=actor,
            resource_type="conversation",
            resource_id=new_id,
            details={"parent_conversation_id": conversation_id, "project_id": project.id},
        )
        return forked_conv

    async def delete_conversation(
        self,
        conversation_id: str,
        *,
        confirm: bool,
        actor: str = "client",
    ) -> dict[str, Any]:
        if not confirm:
            raise BridgeError("La eliminación requiere confirmación explícita (confirm=true).")
        conv = await self.get_conversation(conversation_id)
        for h in self._active_jobs.values():
            if h.conversation_id == conversation_id:
                raise WorkspaceConflictError(
                    "No se puede eliminar una conversación mientras tiene un trabajo en ejecución. Cancélalo primero."
                )
        await self.backend.close_session(conv["backend_session_id"])
        await self.db.delete_conversation(conversation_id)
        await self.db.record_audit(
            "conversation_deleted",
            "ok",
            actor=actor,
            resource_type="conversation",
            resource_id=conversation_id,
            details={"project_id": conv["project_id"], "scope": "nexus_bridge_sqlite_only"},
        )
        return {
            "deleted": True,
            "conversation_id": conversation_id,
            "scope_notice": (
                "Conversación eliminada del historial local de Nexus IA Bridge. "
                "Los archivos del proyecto y las conversaciones de Antigravity Desktop no han sido modificados."
            ),
        }

    async def discover_acp_conversations(
        self,
        project_id: str,
        *,
        import_missing: bool = True,
        actor: str = "client",
    ) -> dict[str, Any]:
        project = self._resolve_authorized_project(project_id)
        if not self.backend.capabilities.session_list:
            return {
                "project_id": project.id,
                "supported": False,
                "imported_count": 0,
                "sessions": [],
                "desktop_notice": DESKTOP_CONVERSATIONS_NOTICE,
            }

        raw_sessions = await self.backend.list_backend_sessions(project.path)
        out_sessions: list[dict[str, Any]] = []
        imported = 0

        for item in raw_sessions:
            sid = str(item.get("session_id") or "").strip()
            if not sid:
                continue
            existing = await self.db.find_conversation_by_backend_session(sid)
            if existing is not None:
                out_sessions.append(
                    {
                        "session_id": sid,
                        "title": existing["title"],
                        "updated_at": item.get("updated_at") or existing["updated_at"],
                        "already_imported": True,
                        "conversation_id": existing["id"],
                    }
                )
            elif import_missing:
                new_id = str(uuid.uuid4())
                title = str(item.get("title") or f"CLI/ACP · {sid[:8]}")
                created = await self.db.create_conversation(
                    conv_id=new_id,
                    provider=self.backend.provider_name,
                    backend_session_id=sid,
                    project_id=project.id,
                    project_path=str(project.path),
                    title=title,
                    model=None,
                    mode=self.config.default_agent_mode,
                    source_origin="acp_cli",
                )
                imported += 1
                out_sessions.append(
                    {
                        "session_id": sid,
                        "title": created["title"],
                        "updated_at": item.get("updated_at") or created["updated_at"],
                        "already_imported": False,
                        "conversation_id": created["id"],
                    }
                )
            else:
                out_sessions.append(
                    {
                        "session_id": sid,
                        "title": str(item.get("title") or f"CLI/ACP · {sid[:8]}"),
                        "updated_at": item.get("updated_at"),
                        "already_imported": False,
                        "conversation_id": None,
                    }
                )

        await self.db.record_audit(
            "acp_conversations_discovered",
            "ok",
            actor=actor,
            resource_type="project",
            resource_id=project.id,
            details={"found": len(out_sessions), "imported": imported},
        )
        return {
            "project_id": project.id,
            "supported": True,
            "imported_count": imported,
            "sessions": out_sessions,
            "desktop_notice": DESKTOP_CONVERSATIONS_NOTICE,
        }

    async def search_messages(
        self,
        query: str,
        *,
        project_id: str | None = None,
        conversation_id: str | None = None,
        limit: int = 30,
    ) -> list[dict[str, Any]]:
        if project_id is not None:
            self._resolve_authorized_project(project_id)
        return await self.db.search_messages(
            query,
            project_id=project_id,
            conversation_id=conversation_id,
            limit=limit,
        )

    async def get_conversation_history(self, conversation_id: str) -> dict[str, Any]:
        conv = await self.get_conversation(conversation_id)
        messages = await self.db.list_messages(conversation_id)
        jobs = [await self._enrich_job(j, conv_title=conv["title"]) for j in await self.db.list_jobs(conversation_id=conversation_id)]
        pending_approvals = await self.db.list_approvals(pending_only=True, conversation_id=conversation_id)
        latest_seq = await self.db.get_latest_event_seq()
        return {
            "conversation": conv,
            "messages": messages,
            "jobs": jobs,
            "pending_approvals": pending_approvals,
            "latest_event_seq": latest_seq,
        }

    # --- Instrucciones, Cola Persistente y Trabajos ---

    async def _enrich_job(self, job: dict[str, Any], *, conv_title: str | None = None) -> dict[str, Any]:
        out = dict(job)
        rp = self._get_resolved_projects().get(job["project_id"])
        out["project_name"] = rp.project.name if rp else job["project_id"]
        if conv_title is not None:
            out["conversation_title"] = conv_title
        else:
            conv = await self.db.get_conversation(job["conversation_id"])
            out["conversation_title"] = conv["title"] if conv else ""

        started_dt = _parse_iso(job.get("started_at"))
        finished_dt = _parse_iso(job.get("finished_at"))
        if started_dt is not None:
            end_dt = finished_dt or datetime.now(timezone.utc)
            out["elapsed_seconds"] = round(max(0.0, (end_dt - started_dt).total_seconds()), 1)
        else:
            out["elapsed_seconds"] = None
        return out

    async def _launch_job_locked(
        self,
        *,
        job: dict[str, Any],
        conv: dict[str, Any],
        project: AuthorizedProject,
    ) -> None:
        """Lanza un trabajo ya persistido (debe invocarse con `_coord_lock` adquirido)."""
        job_id = job["id"]
        await self.db.update_job(
            job_id,
            status="running",
            clear_queue_position=True,
            last_event_summary="Iniciando en Antigravity…",
            started=True,
        )
        handle = _ActiveJobHandle(
            job_id=job_id,
            conversation_id=conv["id"],
            backend_session_id=conv["backend_session_id"],
            project_id=project.id,
            workspace_path=project.path,
        )
        self._active_jobs[job_id] = handle

        effective_mode = job.get("mode") or conv["mode"] or self.config.default_agent_mode
        effective_model = job.get("model") or conv.get("model")
        effective_effort = job.get("reasoning_effort") or conv.get("reasoning_effort")

        handle.task = asyncio.create_task(
            self._execute_job(
                handle=handle,
                instruction_text=job["instruction_text"],
                mode=effective_mode,
                model=effective_model,
                reasoning_effort=effective_effort,
            ),
            name=f"nexus-job-{job_id[:8]}",
        )

    async def _dispatch_queue_locked(self) -> int:
        """Despacha trabajos en cola compatibles con concurrencia y sin solapamiento de rutas."""
        if len(self._active_jobs) >= self.max_concurrent_jobs:
            return 0

        queued_jobs = await self.db.list_queued_jobs()
        dispatched = 0
        for job in queued_jobs:
            if len(self._active_jobs) >= self.max_concurrent_jobs:
                break
            try:
                project = self._resolve_authorized_project(job["project_id"])
            except ProjectUnauthorizedError:
                await self.db.update_job(
                    job["id"],
                    status="failed",
                    error_message="Proyecto dejó de estar autorizado.",
                    clear_queue_position=True,
                    finished=True,
                )
                continue
            if self._find_workspace_conflict(project.path) is not None:
                # Este proyecto (o ruta solapada) sigue ocupado; el siguiente de otro proyecto SÍ puede correr
                continue
            conv = await self.db.get_conversation(job["conversation_id"])
            if conv is None:
                await self.db.update_job(
                    job["id"],
                    status="cancelled",
                    error_message="Conversación eliminada antes de ejecutar.",
                    clear_queue_position=True,
                    finished=True,
                )
                continue
            await self._launch_job_locked(job=job, conv=conv, project=project)
            dispatched += 1
        return dispatched

    async def submit_instruction(
        self,
        conversation_id: str,
        text: str,
        *,
        client_request_id: str | None = None,
        input_source: str = "text",
        model: str | None = None,
        mode: str | None = None,
        reasoning_effort: str | None = None,
        enqueue_if_busy: bool = False,
        allow_despite_activity_warning: bool = False,
        actor: str = "client",
        display_text: str | None = None,
    ) -> tuple[dict[str, Any], bool, bool]:
        """Registra y lanza (o encola de forma segura) una instrucción idempotente.
        Devuelve (job_enriched, deduplicated, queued).
        """
        conv = await self.get_conversation(conversation_id)
        try:
            project = self._resolve_authorized_project(conv["project_id"])
        except ProjectUnauthorizedError:
            await self.db.record_audit(
                "project_access_denied",
                "denied",
                actor=actor,
                resource_type="project",
                resource_id=conv["project_id"],
            )
            raise

        effective_mode = mode or conv["mode"] or self.config.default_agent_mode
        effective_model = model or conv.get("model")
        effective_effort = reasoning_effort or conv.get("reasoning_effort")

        async with self._coord_lock:
            # 1. Idempotencia estricta
            if client_request_id:
                existing = await self.db.find_job_by_client_request(conversation_id, client_request_id)
                if existing is not None:
                    await self.db.record_audit(
                        "instruction_deduplicated",
                        "ok",
                        actor=actor,
                        resource_type="job",
                        resource_id=existing["id"],
                        details={"client_request_id": client_request_id},
                    )
                    return await self._enrich_job(existing, conv_title=conv["title"]), True, existing["status"] == "queued"

            # 2. Comprobar conflicto de workspace, WorkspaceActivityGuard o límite de concurrencia
            conflict = self._find_workspace_conflict(project.path)
            if conflict is None and effective_mode != "plan" and not allow_despite_activity_warning:
                guard = await asyncio.to_thread(self._evaluate_activity_guard, project)
                if guard["state"] in ("desktop_confirmed", "conflict_detected") or (
                    guard["state"] == "possible_external"
                    and (guard["git_index_lock"] or self._continuity.is_enabled(project.path))
                ):
                    await self.db.record_audit(
                        "desktop_activity_blocked",
                        "denied",
                        actor=actor,
                        resource_type="project",
                        resource_id=project.id,
                        details={"guard_state": guard["state"], "conversation_id": conversation_id},
                    )
                    raise WorkspaceConflictError(
                        f"Bloqueo preventivo ({guard['label']}): {guard['detail']} "
                        "Usa modo solo lectura/plan o confirma explícitamente antes de modificar archivos."
                    )

            at_capacity = len(self._active_jobs) >= self.max_concurrent_jobs
            must_queue = (conflict is not None) or at_capacity

            if must_queue and not enqueue_if_busy:
                if conflict is not None:
                    await self.db.record_audit(
                        "workspace_conflict_blocked",
                        "denied",
                        actor=actor,
                        resource_type="project",
                        resource_id=project.id,
                        details={"blocking_job_id": conflict.job_id, "conversation_id": conversation_id},
                    )
                    raise WorkspaceConflictError(
                        f"Ya existe un trabajo activo ({conflict.job_id}) operando sobre el workspace "
                        f"del proyecto '{project.name}' o una carpeta solapada. Puedes añadirlo a la cola o esperar."
                    )
                raise WorkspaceConflictError(
                    f"Se alcanzó el límite de concurrencia ({self.max_concurrent_jobs} trabajos simultáneos). "
                    "Añade esta instrucción a la cola para ejecutarla automáticamente al liberarse un hueco."
                )

            # 3. Persistir trabajo y mensaje de usuario
            job_id = str(uuid.uuid4())
            job, deduplicated = await self.db.create_job(
                job_id=job_id,
                conversation_id=conversation_id,
                project_id=project.id,
                instruction_text=text,
                input_source=input_source,
                client_request_id=client_request_id,
                model=effective_model,
                mode=effective_mode,
                reasoning_effort=effective_effort,
            )
            if deduplicated:
                return await self._enrich_job(job, conv_title=conv["title"]), True, job["status"] == "queued"

            await self.db.upsert_project_metadata(project.id, mark_accessed=True)
            await self.db.add_message(
                conversation_id=conversation_id,
                role="user",
                content=display_text if display_text is not None else text,
                job_id=job_id,
                input_source=input_source,
            )

            queued_now = False
            if must_queue:
                queued_now = True
                await self._publish_event(
                    "job_queued",
                    {"job": job, "project_id": project.id, "queue_position": job.get("queue_position")},
                    conversation_id=conversation_id,
                    job_id=job_id,
                    compact_summary=truncate_compact(f"En cola (#{job.get('queue_position')}): {text}", 80),
                )
            else:
                await self._launch_job_locked(job=job, conv=conv, project=project)

        await self.db.record_audit(
            "instruction_queued" if queued_now else "instruction_submitted",
            "ok",
            actor=actor,
            resource_type="job",
            resource_id=job_id,
            details={
                "conversation_id": conversation_id,
                "project_id": project.id,
                "input_source": input_source,
                "client_request_id": client_request_id,
                "queued": queued_now,
                "model": effective_model,
                "mode": effective_mode,
                "reasoning_effort": effective_effort,
            },
        )
        fresh = await self.db.get_job(job_id)
        return await self._enrich_job(fresh or job, conv_title=conv["title"]), False, queued_now

    async def _execute_job(
        self,
        *,
        handle: _ActiveJobHandle,
        instruction_text: str,
        mode: str,
        model: str | None,
        reasoning_effort: str | None,
    ) -> None:
        job_id = handle.job_id
        conv_id = handle.conversation_id
        try:
            await self.db.update_job(
                job_id,
                status="running",
                started=True,
                last_event_summary="Ejecutando en Antigravity…",
            )
            await self._publish_event(
                "job_started",
                {"job_id": job_id, "conversation_id": conv_id, "project_id": handle.project_id},
                conversation_id=conv_id,
                job_id=job_id,
                compact_summary=truncate_compact(f"Ejecutando: {instruction_text}", 80),
            )

            async def on_event(ev: StreamEvent) -> None:
                if ev.event_type == "session_info" and ev.data.get("title"):
                    await self.db.update_conversation_metadata(conv_id, title=str(ev.data["title"]))
                if ev.event_type == "tool_update":
                    tname = str(ev.data.get("tool_name") or "").strip()
                    if tname:
                        await self.db.update_job(
                            job_id,
                            add_tool=tname,
                            last_event_summary=ev.compact_summary or f"Herramienta: {tname}",
                        )
                elif ev.compact_summary and ev.event_type in ("thought_delta", "text_delta", "notice"):
                    await self.db.update_job(job_id, last_event_summary=ev.compact_summary)

                await self._publish_event(
                    ev.event_type,
                    ev.data,
                    conversation_id=conv_id,
                    job_id=job_id,
                    compact_summary=ev.compact_summary,
                )

            async def on_permission(req: PermissionRequestData) -> Literal["allow_once", "reject"]:
                return await self._handle_permission_request(handle, req)

            before_snapshot = await asyncio.to_thread(capture_workspace_snapshot, handle.workspace_path)
            result = await self.backend.send_prompt(
                handle.backend_session_id,
                handle.workspace_path,
                instruction_text,
                mode=mode,
                model=model,
                reasoning_effort=reasoning_effort,
                on_event=on_event,
                on_permission=on_permission,
            )
            after_snapshot = await asyncio.to_thread(capture_workspace_snapshot, handle.workspace_path)
            self._last_nexus_write_epoch[handle.project_id] = time.time()

            # Detectar si Desktop se activó concurrentemente o modificó archivos durante un turno de solo lectura
            mid_guard = await asyncio.to_thread(
                self._activity_guard.evaluate,
                handle.workspace_path,
                nexus_active_job_id=None,
                hook_installed=self._continuity.is_hook_installed(handle.workspace_path),
                last_nexus_write_epoch=self._last_nexus_write_epoch.get(handle.project_id),
            )
            snap_diff = compare_snapshots(before_snapshot, after_snapshot)
            if mid_guard.get("desktop_lease_active") or (mode == "plan" and snap_diff):
                self._activity_guard.mark_detected_conflict(
                    handle.workspace_path,
                    reason="Se detectó actividad concurrente de Desktop o cambios externos durante la ejecución de Nexus IA.",
                    changed_files=snap_diff,
                )
                rp_conf = self._get_resolved_projects().get(handle.project_id)
                pname_conf = rp_conf.project.name if rp_conf else handle.project_id
                await self._publish_event(
                    "activity_conflict",
                    {"project_id": handle.project_id, "project_name": pname_conf, "changed_files": snap_diff[:8]},
                    conversation_id=conv_id,
                    job_id=job_id,
                    compact_summary=f"Conflicto de actividad detectado en {pname_conf}",
                    requires_action=True,
                )
                self._fire_windows_toast(
                    title="Conflicto de actividad detectado",
                    body="Actividad concurrente entre Antigravity Desktop y Nexus IA Mobile. Revisa los cambios.",
                    project_name=pname_conf,
                )

            if result.backend_session_id and result.backend_session_id != handle.backend_session_id:
                handle.backend_session_id = result.backend_session_id
                await self.db.update_conversation_metadata(conv_id, backend_session_id=result.backend_session_id)

            if handle.cancelled_requested or result.stop_reason == "cancelled":
                final_status = "cancelled"
            elif result.stop_reason == "error" or result.error_message:
                final_status = "failed"
            else:
                final_status = "completed"

            summary_map = {
                "completed": truncate_compact(result.response_text or "Trabajo completado", 90),
                "cancelled": "Trabajo cancelado por el usuario",
                "failed": truncate_compact(f"Error: {result.error_message or 'fallo de ejecución'}", 90),
            }

            updated_job = await self.db.update_job(
                job_id,
                status=final_status,
                response_text=result.response_text,
                error_message=result.error_message,
                stop_reason=result.stop_reason,
                usage=result.usage,
                last_event_summary=summary_map[final_status],
                finished=True,
            )

            if result.response_text:
                await self.db.add_message(
                    conversation_id=conv_id,
                    role="assistant",
                    content=result.response_text,
                    job_id=job_id,
                    input_source="agent",
                )

            # Actualización automática bidireccional (Nexus IA -> Antigravity Desktop) en proyectos opt-in
            if final_status == "completed" and self._continuity.is_enabled(handle.workspace_path):
                try:
                    rp = self._get_resolved_projects().get(handle.project_id)
                    proj_name = rp.project.name if rp else handle.project_id
                    proj_desc = rp.project.description if rp else ""
                    excerpt = instruction_text
                    if "Instrucción actual del usuario:\n" in excerpt:
                        excerpt = excerpt.split("Instrucción actual del usuario:\n", 1)[1]
                    await self._continuity.update_context(
                        handle.workspace_path,
                        project_name=proj_name,
                        project_description=proj_desc,
                        origin="nexus_ia",
                        summary_event="nexus_job_completed",
                        recent_change_note=truncate_compact(result.response_text or "Trabajo completado en Nexus IA", 180),
                        last_instruction_excerpt=excerpt[:240],
                    )
                    self._last_nexus_write_epoch[handle.project_id] = time.time()
                except Exception as ctx_exc:
                    logger.warning("No se pudo actualizar automáticamente .nexus/CONTEXTO.md: %s", ctx_exc)

            await self._publish_event(
                f"job_{final_status}",
                {"job": updated_job},
                conversation_id=conv_id,
                job_id=job_id,
                compact_summary=summary_map[final_status],
                requires_action=False,
            )
            rp_done = self._get_resolved_projects().get(handle.project_id)
            pname_done = rp_done.project.name if rp_done else handle.project_id
            if final_status == "completed":
                files_note = f" ({len(snap_diff)} archivos modificados)" if snap_diff else ""
                self._fire_windows_toast(
                    title="Trabajo completado desde móvil",
                    body=f"Finalizado correctamente{files_note}. Abre Nexus IA o .nexus/CONTEXTO.md para ver el detalle.",
                    project_name=pname_done,
                )
            elif final_status == "failed":
                self._fire_windows_toast(
                    title="Error en trabajo remoto",
                    body="Un trabajo iniciado desde Nexus IA Mobile terminó con error. Revisa la actividad.",
                    project_name=pname_done,
                )
            await self.db.record_audit(
                f"job_{final_status}",
                "ok" if final_status in ("completed", "cancelled") else "error",
                actor="system",
                resource_type="job",
                resource_id=job_id,
                details={"stop_reason": result.stop_reason, "error": result.error_message},
            )
        except asyncio.CancelledError:
            await self.db.update_job(
                job_id,
                status="cancelled",
                stop_reason="cancelled",
                last_event_summary="Trabajo cancelado",
                finished=True,
            )
            raise
        except Exception as exc:
            logger.exception("Fallo inesperado ejecutando trabajo %s", job_id)
            err_msg = str(redact_sensitive(str(exc)))
            updated_job = await self.db.update_job(
                job_id,
                status="failed",
                error_message=err_msg,
                stop_reason="error",
                last_event_summary=truncate_compact(f"Error: {err_msg}", 90),
                finished=True,
            )
            await self._publish_event(
                "job_failed",
                {"job": updated_job, "error": err_msg},
                conversation_id=conv_id,
                job_id=job_id,
                compact_summary=truncate_compact(f"Error: {err_msg}", 90),
            )
            await self.db.record_audit(
                "job_failed",
                "error",
                actor="system",
                resource_type="job",
                resource_id=job_id,
                details={"error": err_msg},
            )
        finally:
            async with self._coord_lock:
                self._active_jobs.pop(job_id, None)
                await self._dispatch_queue_locked()

    def _is_safe_read_or_edit_request(self, workspace_path: Path, req: PermissionRequestData) -> bool:
        """Verifica en servidor que una solicitud en modo `read_and_edit` es estrictamente segura."""
        tname = (req.tool_name or "").strip().lower()
        tkind = (req.tool_kind or "").strip().lower()
        allowed_tools = {"read_file", "list_dir", "find_by_name", "grep_search", "write_file", "edit_file"}
        if tname not in allowed_tools:
            return False
        if tkind in ("execute", "delete", "shell", "command") or any(
            bad in tname for bad in ("command", "shell", "bash", "exec", "delete", "remove")
        ):
            return False

        # Comprobar todas las rutas en los argumentos: deben quedar estrictamente confinadas al workspace y no ser sensibles
        args = req.args if isinstance(req.args, dict) else {}
        path_keys = ("Path", "path", "DirectoryPath", "SearchPath", "TargetFile", "file_path", "AbsolutePath")
        extracted = [str(args[k]).strip() for k in path_keys if k in args and str(args[k]).strip()]
        if not extracted:
            return False

        import os

        root_real = Path(os.path.realpath(str(workspace_path)))
        for raw_p in extracted:
            if "\x00" in raw_p:
                return False
            cand = Path(raw_p)
            if not cand.is_absolute():
                cand = root_real / cand
            # Comprobar reparse points y escape del workspace
            real_cand = Path(os.path.realpath(str(cand)))
            try:
                rel = real_cand.relative_to(root_real)
            except ValueError:
                return False
            if cand.exists() and is_reparse_or_symlink(cand):
                return False
            parts = tuple(rel.parts)
            if parts:
                if is_sensitive_rel_parts(parts):
                    return False
                rel_posix = rel.as_posix().lower()
                if rel_posix.startswith(".agents/hooks") or rel_posix.startswith(".nexus/backup"):
                    return False
        return True

    async def _handle_permission_request(
        self, handle: _ActiveJobHandle, req: PermissionRequestData
    ) -> Literal["allow_once", "reject"]:
        # Política de aprobación elegible por el usuario (manual por defecto; read_and_edit endurecida; auto_all bajo autorización explícita)
        if self.approval_policy == "auto_all" or (
            self.approval_policy == "read_and_edit" and self._is_safe_read_or_edit_request(handle.workspace_path, req)
        ):
            await self.db.record_audit(
                "approval_auto_granted",
                "ok",
                actor=f"policy:{self.approval_policy}",
                resource_type="job",
                resource_id=handle.job_id,
                details={
                    "tool_name": req.tool_name,
                    "tool_kind": req.tool_kind,
                    "title": req.title,
                    "policy": self.approval_policy,
                },
            )
            await self.db.update_job(
                handle.job_id,
                add_tool=req.tool_name,
                last_event_summary=truncate_compact(f"Autoaprobado ({self.approval_policy}): {req.tool_name}", 90),
            )
            return "allow_once"

        approval_id = str(uuid.uuid4())
        timeout_s = self.config.approval_timeout_seconds
        expires_at = (
            (datetime.now(timezone.utc) + timedelta(seconds=timeout_s))
            .isoformat(timespec="seconds")
            .replace("+00:00", "Z")
        )
        compact = truncate_compact(f"Autorizar {req.tool_name}: {req.title}", 90)
        fut: asyncio.Future[Literal["allow_once", "reject"]] = asyncio.get_running_loop().create_future()

        approval_handle = _PendingApprovalHandle(
            approval_id=approval_id,
            job_id=handle.job_id,
            conversation_id=handle.conversation_id,
            future=fut,
        )
        self._pending_approvals[approval_id] = approval_handle

        approval_row = await self.db.create_approval(
            approval_id=approval_id,
            job_id=handle.job_id,
            conversation_id=handle.conversation_id,
            tool_name=req.tool_name,
            tool_kind=req.tool_kind,
            title=req.title,
            compact_summary=compact,
            args=req.args,
            expires_at=expires_at,
        )
        await self.db.update_job(
            handle.job_id,
            status="waiting_approval",
            add_tool=req.tool_name,
            last_event_summary=compact,
        )
        await self.db.record_audit(
            "approval_requested",
            "pending",
            actor="agent",
            resource_type="approval",
            resource_id=approval_id,
            details={"job_id": handle.job_id, "tool_name": req.tool_name, "title": req.title},
        )
        await self._publish_event(
            "approval_requested",
            {"approval": approval_row},
            conversation_id=handle.conversation_id,
            job_id=handle.job_id,
            compact_summary=compact,
            requires_action=True,
        )

        try:
            decision = await asyncio.wait_for(fut, timeout=timeout_s)
            return decision
        except asyncio.TimeoutError:
            resolved = await self.db.resolve_approval(
                approval_id,
                status="expired_denied",
                decision="reject",
                reason=f"Tiempo límite de autorización expirado ({timeout_s}s): denegado automáticamente.",
            )
            await self.db.record_audit(
                "approval_timeout_denied",
                "denied",
                actor="system",
                resource_type="approval",
                resource_id=approval_id,
                details={"job_id": handle.job_id, "timeout_seconds": timeout_s},
            )
            await self._publish_event(
                "approval_resolved",
                {"approval": resolved},
                conversation_id=handle.conversation_id,
                job_id=handle.job_id,
                compact_summary=f"Denegado por timeout: {req.tool_name}",
                requires_action=False,
            )
            return "reject"
        finally:
            self._pending_approvals.pop(approval_id, None)
            if not handle.cancelled_requested:
                await self.db.update_job(handle.job_id, status="running", last_event_summary="Continuando ejecución…")

    async def decide_approval(
        self,
        approval_id: str,
        decision: Literal["allow_once", "reject"],
        *,
        reason: str | None = None,
        actor: str = "client",
    ) -> dict[str, Any]:
        handle = self._pending_approvals.get(approval_id)
        if handle is None or handle.future.done():
            all_rows = await self.db.list_approvals(pending_only=False, limit=500)
            match = next((a for a in all_rows if a["id"] == approval_id), None)
            if match is None:
                raise ResourceNotFoundError(f"Solicitud de autorización no encontrada: {approval_id}")
            raise ApprovalConflictError(
                f"La solicitud de autorización {approval_id} ya fue resuelta con estado '{match['status']}'."
            )

        db_status = "approved" if decision == "allow_once" else "rejected"
        resolved = await self.db.resolve_approval(
            approval_id,
            status=db_status,
            decision=decision,
            reason=reason,
        )
        if not handle.future.done():
            handle.future.set_result(decision)

        await self.db.record_audit(
            "approval_decision",
            db_status,
            actor=actor,
            resource_type="approval",
            resource_id=approval_id,
            details={"job_id": handle.job_id, "decision": decision, "reason": reason},
        )
        await self._publish_event(
            "approval_resolved",
            {"approval": resolved},
            conversation_id=handle.conversation_id,
            job_id=handle.job_id,
            compact_summary=f"Operación {'aprobada' if decision == 'allow_once' else 'rechazada'}",
            requires_action=False,
        )
        assert resolved is not None
        return resolved

    async def cancel_job(self, job_id: str, *, actor: str = "client") -> dict[str, Any]:
        job = await self.db.get_job(job_id)
        if job is None:
            raise ResourceNotFoundError(f"Trabajo no encontrado: {job_id}")

        # Cancelación directa de trabajos pendientes en cola o pausados tras reinicio
        if job["status"] in ("queued", "paused_after_restart"):
            async with self._coord_lock:
                updated = await self.db.update_job(
                    job_id,
                    status="cancelled",
                    stop_reason="cancelled",
                    clear_queue_position=True,
                    recovery_required=False,
                    last_event_summary="Cancelado antes de ejecutarse",
                    finished=True,
                )
                await self.db.record_audit(
                    "queued_job_cancelled",
                    "ok",
                    actor=actor,
                    resource_type="job",
                    resource_id=job_id,
                    details={"previous_status": job["status"]},
                )
                await self._publish_event(
                    "job_cancelled",
                    {"job": updated},
                    conversation_id=job["conversation_id"],
                    job_id=job_id,
                    compact_summary="Trabajo en cola cancelado",
                )
                await self._dispatch_queue_locked()
            assert updated is not None
            return await self._enrich_job(updated)

        handle = self._active_jobs.get(job_id)
        if handle is None:
            return await self._enrich_job(job)

        handle.cancelled_requested = True
        await self.db.update_job(job_id, status="cancelling", last_event_summary="Cancelando trabajo…")

        for app_handle in list(self._pending_approvals.values()):
            if app_handle.job_id == job_id and not app_handle.future.done():
                await self.db.resolve_approval(
                    app_handle.approval_id,
                    status="cancelled_denied",
                    decision="reject",
                    reason="Trabajo cancelado por el usuario",
                )
                app_handle.future.set_result("reject")

        await self.backend.cancel_turn(handle.backend_session_id)
        await self.db.record_audit(
            "job_cancel_requested",
            "ok",
            actor=actor,
            resource_type="job",
            resource_id=job_id,
            details={"conversation_id": handle.conversation_id},
        )
        await self._publish_event(
            "job_cancelling",
            {"job_id": job_id, "conversation_id": handle.conversation_id},
            conversation_id=handle.conversation_id,
            job_id=job_id,
            compact_summary="Cancelando trabajo…",
        )
        updated = await self.db.get_job(job_id)
        assert updated is not None
        return await self._enrich_job(updated)

    async def get_queue_state(self) -> dict[str, Any]:
        queued = await self.db.list_queued_jobs()
        enriched = [await self._enrich_job(j) for j in queued]
        return {
            "max_concurrent_jobs": self.max_concurrent_jobs,
            "active_jobs_count": len(self._active_jobs),
            "queued_jobs": enriched,
        }

    async def reorder_queue(self, job_ids: list[str], *, actor: str = "client") -> dict[str, Any]:
        async with self._coord_lock:
            reordered = await self.db.reorder_queued_jobs(job_ids)
        await self.db.record_audit(
            "queue_reordered",
            "ok",
            actor=actor,
            resource_type="queue",
            details={"count": len(reordered)},
        )
        enriched = [await self._enrich_job(j) for j in reordered]
        return {
            "max_concurrent_jobs": self.max_concurrent_jobs,
            "active_jobs_count": len(self._active_jobs),
            "queued_jobs": enriched,
        }

    async def update_max_concurrent_jobs(self, limit: int, *, actor: str = "client") -> dict[str, Any]:
        if not (1 <= limit <= 4):
            raise BridgeError("El límite de concurrencia debe estar entre 1 y 4.")
        async with self._coord_lock:
            self.max_concurrent_jobs = limit
            await self._dispatch_queue_locked()
        await self.db.record_audit(
            "concurrency_updated",
            "ok",
            actor=actor,
            resource_type="queue",
            details={"max_concurrent_jobs": limit},
        )
        return await self.get_queue_state()

    async def acknowledge_job_recovery(
        self,
        job_id: str,
        *,
        resume_if_paused: bool = False,
        actor: str = "client",
    ) -> dict[str, Any]:
        """Confirma manualmente la revisión de un trabajo interrumpido o pausado tras reinicio.
        Nunca re-ejecuta un trabajo `interrupted` de estado incierto; solo permite reanudar
        un trabajo `paused_after_restart` que nunca llegó a iniciarse.
        """
        job = await self.db.get_job(job_id)
        if job is None:
            raise ResourceNotFoundError(f"Trabajo no encontrado: {job_id}")

        async with self._coord_lock:
            if job["status"] == "paused_after_restart" and resume_if_paused:
                updated = await self.db.update_job(
                    job_id,
                    status="queued",
                    error_message="",
                    recovery_required=False,
                    last_event_summary="Reanudado en cola por confirmación manual",
                )
                await self._dispatch_queue_locked()
                action = "resumed_queued_after_restart"
            else:
                updated = await self.db.update_job(
                    job_id,
                    recovery_required=False,
                    last_event_summary="Incidencia revisada por el usuario",
                )
                action = "acknowledged_uncertain_job"

        await self.db.record_audit(
            action,
            "ok",
            actor=actor,
            resource_type="job",
            resource_id=job_id,
            details={"previous_status": job["status"], "resume_if_paused": resume_if_paused},
        )
        fresh = await self.db.get_job(job_id)
        return await self._enrich_job(fresh or updated or job)

    async def get_job(self, job_id: str) -> dict[str, Any]:
        job = await self.db.get_job(job_id)
        if job is None:
            raise ResourceNotFoundError(f"Trabajo no encontrado: {job_id}")
        return await self._enrich_job(job)

    async def list_jobs(
        self,
        *,
        conversation_id: str | None = None,
        project_id: str | None = None,
        active_only: bool = False,
        limit: int = 50,
    ) -> list[dict[str, Any]]:
        if project_id is not None:
            self._resolve_authorized_project(project_id)
        rows = await self.db.list_jobs(
            conversation_id=conversation_id,
            project_id=project_id,
            active_only=active_only,
            limit=limit,
        )
        return [await self._enrich_job(r) for r in rows]

    async def list_approvals(
        self, *, pending_only: bool = True, conversation_id: str | None = None
    ) -> list[dict[str, Any]]:
        return await self.db.list_approvals(pending_only=pending_only, conversation_id=conversation_id)

    async def list_events_since(
        self, since_seq: int, *, conversation_id: str | None = None, limit: int = 500
    ) -> list[dict[str, Any]]:
        return await self.db.list_events_since(since_seq, conversation_id=conversation_id, limit=limit)

    async def list_audit(self, limit: int = 100) -> list[dict[str, Any]]:
        return await self.db.list_audit(limit=limit)
