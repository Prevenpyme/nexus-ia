"""Adaptador principal AcpBackend basado en `agy acp` (Agent Client Protocol JSON-RPC 2.0)."""

from __future__ import annotations

import asyncio
import json
import logging
import shutil
import subprocess
import time
from pathlib import Path
from typing import Any

from .. import __version__
from ..security import redact_sensitive, truncate_compact
from .base import (
    AgentBackend,
    BackendCapabilities,
    BackendSession,
    PermissionCallback,
    PermissionRequestData,
    StreamCallback,
    StreamEvent,
    TurnResult,
)

logger = logging.getLogger(__name__)

SAFE_ACP_MODES = ("default", "plan")
_SUBPROCESS_KWARGS: dict[str, Any] = (
    {"creationflags": subprocess.CREATE_NO_WINDOW} if hasattr(subprocess, "CREATE_NO_WINDOW") else {}
)


class _AcpWorker:
    """Gestiona un subproceso aislado `agy acp --process-per-session` para una sesión."""

    def __init__(
        self,
        agy_executable: str,
        workspace_path: Path,
        *,
        use_sandbox: bool = False,
    ) -> None:
        self.agy_executable = agy_executable
        self.workspace_path = workspace_path
        self.use_sandbox = use_sandbox

        self.proc: asyncio.subprocess.Process | None = None
        self._next_id = 1
        self._pending_rpc: dict[int, asyncio.Future[dict[str, Any]]] = {}
        self._reader_task: asyncio.Task[None] | None = None
        self._stderr_task: asyncio.Task[None] | None = None
        self._permission_tasks: set[asyncio.Task[None]] = set()
        self._write_lock = asyncio.Lock()

        self.session_id: str | None = None
        self.stderr_tail: list[str] = []

        # Callbacks activos durante un turno
        self._active_on_event: StreamCallback | None = None
        self._active_on_permission: PermissionCallback | None = None
        self._active_text_chunks: list[str] = []

    @property
    def is_alive(self) -> bool:
        return self.proc is not None and self.proc.returncode is None

    async def start(self) -> dict[str, Any]:
        """Lanza el subproceso `agy acp` sin flags inseguros y realiza el handshake initialize."""
        cmd = [self.agy_executable, "acp", "--process-per-session"]
        if self.use_sandbox:
            cmd.append("--sandbox")
        # NUNCA se añade --dangerously-skip-permissions

        self.proc = await asyncio.create_subprocess_exec(
            *cmd,
            cwd=str(self.workspace_path),
            stdin=asyncio.subprocess.PIPE,
            stdout=asyncio.subprocess.PIPE,
            stderr=asyncio.subprocess.PIPE,
            limit=16 * 1024 * 1024,
            **_SUBPROCESS_KWARGS,
        )
        self._reader_task = asyncio.create_task(self._read_stdout(), name="acp-stdout")
        self._stderr_task = asyncio.create_task(self._read_stderr(), name="acp-stderr")

        resp = await self.request(
            "initialize",
            {
                "protocolVersion": 1,
                "clientCapabilities": {},
                "clientInfo": {"name": "Nexus IA Bridge", "version": __version__},
            },
            timeout=30.0,
        )
        if "error" in resp:
            raise RuntimeError(f"Error en handshake ACP initialize: {resp['error']}")
        return resp["result"]

    async def stop(self) -> None:
        for task in list(self._permission_tasks):
            if not task.done():
                task.cancel()
        self._permission_tasks.clear()

        if self.proc is not None:
            if self.proc.stdin and not self.proc.stdin.is_closing():
                try:
                    self.proc.stdin.close()
                except Exception:
                    pass
            try:
                await asyncio.wait_for(self.proc.wait(), timeout=5.0)
            except asyncio.TimeoutError:
                self.proc.terminate()
                try:
                    await asyncio.wait_for(self.proc.wait(), timeout=3.0)
                except asyncio.TimeoutError:
                    self.proc.kill()
            self.proc = None

        for task in (self._reader_task, self._stderr_task):
            if task and not task.done():
                task.cancel()
                try:
                    await task
                except asyncio.CancelledError:
                    pass
        self._reader_task = None
        self._stderr_task = None

    async def _send_json(self, payload: dict[str, Any]) -> None:
        if not self.proc or not self.proc.stdin or self.proc.stdin.is_closing():
            raise RuntimeError("El subproceso ACP no está disponible.")
        encoded = (json.dumps(payload, ensure_ascii=False) + "\n").encode("utf-8")
        async with self._write_lock:
            self.proc.stdin.write(encoded)
            await self.proc.stdin.drain()

    async def request(
        self, method: str, params: dict[str, Any] | None = None, *, timeout: float | None = 120.0
    ) -> dict[str, Any]:
        req_id = self._next_id
        self._next_id += 1
        fut: asyncio.Future[dict[str, Any]] = asyncio.get_running_loop().create_future()
        self._pending_rpc[req_id] = fut

        msg: dict[str, Any] = {"jsonrpc": "2.0", "id": req_id, "method": method}
        if params is not None:
            msg["params"] = params
        await self._send_json(msg)

        try:
            if timeout is None:
                return await fut
            return await asyncio.wait_for(fut, timeout=timeout)
        finally:
            self._pending_rpc.pop(req_id, None)

    async def notify(self, method: str, params: dict[str, Any] | None = None) -> None:
        msg: dict[str, Any] = {"jsonrpc": "2.0", "method": method}
        if params is not None:
            msg["params"] = params
        await self._send_json(msg)

    async def _read_stderr(self) -> None:
        assert self.proc and self.proc.stderr
        try:
            while True:
                line = await self.proc.stderr.readline()
                if not line:
                    break
                decoded = line.decode("utf-8", errors="replace").rstrip()
                if decoded:
                    self.stderr_tail.append(decoded)
                    if len(self.stderr_tail) > 50:
                        self.stderr_tail.pop(0)
        except asyncio.CancelledError:
            return

    async def _read_stdout(self) -> None:
        assert self.proc and self.proc.stdout
        try:
            while True:
                line = await self.proc.stdout.readline()
                if not line:
                    err = EOFError("El proceso agy acp cerró stdout inesperadamente.")
                    for fut in list(self._pending_rpc.values()):
                        if not fut.done():
                            fut.set_exception(err)
                    break

                text = line.decode("utf-8", errors="replace").strip()
                if not text:
                    continue
                try:
                    msg = json.loads(text)
                except json.JSONDecodeError:
                    logger.warning("Línea no JSON ignorada en stdout ACP: %s", text[:160])
                    continue

                if "id" in msg and ("result" in msg or "error" in msg) and "method" not in msg:
                    fut = self._pending_rpc.get(msg["id"])
                    if fut and not fut.done():
                        fut.set_result(msg)
                elif "id" in msg and "method" in msg:
                    # Petición inversa Agente -> Cliente (p. ej. session/request_permission).
                    # Se despacha en tarea separada para no bloquear la lectura de stdout.
                    task = asyncio.create_task(self._handle_agent_request(msg))
                    self._permission_tasks.add(task)
                    task.add_done_callback(self._permission_tasks.discard)
                elif "method" in msg:
                    await self._handle_notification(msg)
        except asyncio.CancelledError:
            return

    async def _handle_notification(self, msg: dict[str, Any]) -> None:
        method = msg.get("method")
        if method != "session/update":
            return
        params = msg.get("params") or {}
        update = params.get("update") or {}
        kind = update.get("sessionUpdate", "")

        ev: StreamEvent | None = None
        if kind == "agent_message_chunk":
            chunk_text = (update.get("content") or {}).get("text", "")
            if chunk_text:
                self._active_text_chunks.append(chunk_text)
                ev = StreamEvent(
                    event_type="text_delta",
                    data={"text": chunk_text},
                    compact_summary=truncate_compact(chunk_text, 64),
                )
        elif kind == "agent_thought_chunk":
            thought_text = (update.get("content") or {}).get("text", "")
            if thought_text:
                ev = StreamEvent(
                    event_type="thought_delta",
                    data={"text": thought_text},
                    compact_summary="Razonando…",
                )
        elif kind in ("tool_call", "tool_call_update"):
            tool_name = update.get("name") or update.get("title") or "tool"
            status = update.get("status") or "running"
            title = update.get("title") or tool_name
            ev = StreamEvent(
                event_type="tool_update",
                data=redact_sensitive(
                    {
                        "tool_call_id": update.get("toolCallId", ""),
                        "tool_name": tool_name,
                        "tool_kind": update.get("kind", ""),
                        "title": title,
                        "status": status,
                    }
                ),
                compact_summary=truncate_compact(f"{tool_name}: {title} ({status})", 80),
            )
        elif kind == "session_info_update":
            title = update.get("title")
            if title:
                ev = StreamEvent(
                    event_type="session_info",
                    data={"title": str(title)},
                    compact_summary=truncate_compact(str(title), 64),
                )
        elif kind == "usage_update":
            ev = StreamEvent(
                event_type="usage_update",
                data=redact_sensitive(update),
                compact_summary="",
            )

        if ev is not None and self._active_on_event is not None:
            try:
                await self._active_on_event(ev)
            except Exception:
                logger.exception("Error en callback on_event durante streaming ACP")

    async def _handle_agent_request(self, msg: dict[str, Any]) -> None:
        req_id = msg["id"]
        method = msg.get("method", "")
        params = msg.get("params") or {}

        if method != "session/request_permission":
            await self._send_json(
                {
                    "jsonrpc": "2.0",
                    "id": req_id,
                    "error": {"code": -32601, "message": f"Método cliente no soportado: {method}"},
                }
            )
            return

        tool_call = params.get("toolCall") or {}
        options = params.get("options") or []
        req_data = PermissionRequestData(
            tool_call_id=str(tool_call.get("toolCallId", "")),
            tool_name=str(tool_call.get("name") or tool_call.get("title") or "unknown_tool"),
            tool_kind=str(tool_call.get("kind") or "other"),
            title=str(tool_call.get("title") or tool_call.get("name") or "Operación pendiente"),
            args=redact_sensitive(tool_call.get("args") or tool_call.get("rawInput") or {}),
        )

        # Por defecto: denegación segura (fail-closed)
        decision: str = "reject"
        if self._active_on_permission is not None:
            try:
                res = await self._active_on_permission(req_data)
                if res == "allow_once":
                    decision = "allow_once"
                else:
                    decision = "reject"
            except Exception:
                logger.exception("Error resolviendo autorización interactiva; se aplica denegación segura.")
                decision = "reject"

        chosen_option_id = self._select_option_id(options, decision)
        if chosen_option_id is not None:
            outcome = {"outcome": "selected", "optionId": chosen_option_id}
        else:
            outcome = {"outcome": "cancelled"}

        await self._send_json(
            {
                "jsonrpc": "2.0",
                "id": req_id,
                "result": {"outcome": outcome},
            }
        )

    @staticmethod
    def _select_option_id(options: list[dict[str, Any]], decision: str) -> str | None:
        if decision == "allow_once":
            # Solo selecciona opciones puntuales (NUNCA allow_always)
            for opt in options:
                if opt.get("kind") == "allow_once" or opt.get("optionId") == "allow":
                    return str(opt.get("optionId"))
            return None

        # Rechazo seguro
        for opt in options:
            if opt.get("kind") in ("reject_once", "reject") or opt.get("optionId") == "deny":
                return str(opt.get("optionId"))
        return None


class AcpBackend(AgentBackend):
    """Adaptador oficial de Google Antigravity usando `agy acp --process-per-session`."""

    def __init__(self, agy_executable: str = "agy", *, use_sandbox: bool = False) -> None:
        self._agy_executable = agy_executable
        self._use_sandbox = use_sandbox
        self._workers: dict[str, _AcpWorker] = {}
        self._lock = asyncio.Lock()
        self._health_cache: tuple[float, dict[str, Any]] | None = None
        self._capabilities_cache: tuple[float, dict[str, Any]] | None = None
        self._last_session_config_options: list[dict[str, Any]] = []
        self._last_tier_name: str | None = None
        self._last_agent_version: str | None = None

    @property
    def backend_name(self) -> str:
        return "acp"

    @property
    def provider_name(self) -> str:
        return "google-antigravity"

    @property
    def capabilities(self) -> BackendCapabilities:
        return BackendCapabilities(
            streaming=True,
            interactive_approvals=True,
            cancellation=True,
            session_persistence=True,
            model_selection=True,
            multimodal_input=True,
            reasoning_effort=True,
            session_list=True,
            session_fork=True,
            usage_quota=True,
        )

    async def shutdown(self) -> None:
        async with self._lock:
            workers = list(self._workers.values())
            self._workers.clear()
        for worker in workers:
            await worker.stop()

    def _capture_session_metadata(self, result: dict[str, Any]) -> None:
        cfg_opts = result.get("configOptions")
        if isinstance(cfg_opts, list) and cfg_opts:
            self._last_session_config_options = cfg_opts
        meta_ag = (result.get("_meta") or {}).get("antigravity") or {}
        tier = meta_ag.get("tier")
        if isinstance(tier, dict) and tier.get("name"):
            self._last_tier_name = str(tier["name"])

    async def _ensure_mode_and_model(
        self,
        worker: _AcpWorker,
        session_id: str,
        *,
        mode: str | None,
        model: str | None,
        reasoning_effort: str | None = None,
    ) -> None:
        if mode is not None:
            if mode not in SAFE_ACP_MODES:
                raise ValueError(f"Modo no permitido por seguridad: {mode!r}")
            resp = await worker.request(
                "session/set_config_option",
                {"sessionId": session_id, "configId": "mode", "value": mode},
                timeout=30.0,
            )
            if "error" in resp:
                resp = await worker.request("session/set_mode", {"sessionId": session_id, "modeId": mode}, timeout=30.0)
            if "error" in resp:
                logger.warning("No se pudo ajustar el modo ACP a %s: %s", mode, resp["error"])
            elif isinstance(resp.get("result"), dict):
                self._capture_session_metadata(resp["result"])
        if model:
            resp = await worker.request(
                "session/set_config_option",
                {"sessionId": session_id, "configId": "model", "value": model},
                timeout=30.0,
            )
            if "error" in resp:
                resp = await worker.request(
                    "session/set_model", {"sessionId": session_id, "modelId": model}, timeout=30.0
                )
            if "error" in resp:
                logger.warning("No se pudo ajustar el modelo ACP a %s: %s", model, resp["error"])
            elif isinstance(resp.get("result"), dict):
                self._capture_session_metadata(resp["result"])
        if reasoning_effort:
            resp = await worker.request(
                "session/set_config_option",
                {"sessionId": session_id, "configId": "thought_level", "value": reasoning_effort},
                timeout=30.0,
            )
            if "error" in resp:
                logger.warning("No se pudo ajustar thought_level ACP a %s: %s", reasoning_effort, resp["error"])
            elif isinstance(resp.get("result"), dict):
                self._capture_session_metadata(resp["result"])

    async def create_session(
        self,
        workspace_path: Path,
        *,
        mode: str = "default",
        model: str | None = None,
        reasoning_effort: str | None = None,
    ) -> BackendSession:
        if mode not in SAFE_ACP_MODES:
            raise ValueError(f"Modo ACP no permitido por seguridad: {mode!r}")

        worker = _AcpWorker(self._agy_executable, workspace_path, use_sandbox=self._use_sandbox)
        try:
            init_result = await worker.start()
            ver = (init_result.get("agentInfo") or {}).get("version")
            if ver:
                self._last_agent_version = str(ver)
            resp = await worker.request(
                "session/new",
                {"cwd": str(workspace_path), "mcpServers": []},
                timeout=45.0,
            )
            if "error" in resp:
                raise RuntimeError(f"Error en session/new: {resp['error']}")
            result = resp["result"]
            self._capture_session_metadata(result)
            session_id = str(result["sessionId"])
            worker.session_id = session_id

            current_mode = (result.get("modes") or {}).get("currentModeId", "default")
            await self._ensure_mode_and_model(
                worker,
                session_id,
                mode=mode if current_mode != mode else None,
                model=model,
                reasoning_effort=reasoning_effort,
            )

            available_models = (result.get("models") or {}).get("availableModels") or []
            async with self._lock:
                self._workers[session_id] = worker

            return BackendSession(
                provider=self.provider_name,
                backend_session_id=session_id,
                workspace_path=workspace_path,
                mode=mode,
                model=model,
                reasoning_effort=reasoning_effort,
                available_models=available_models,
            )
        except Exception:
            await worker.stop()
            raise

    async def resume_session(
        self,
        backend_session_id: str,
        workspace_path: Path,
        *,
        mode: str = "default",
        model: str | None = None,
        reasoning_effort: str | None = None,
    ) -> BackendSession:
        if mode not in SAFE_ACP_MODES:
            raise ValueError(f"Modo ACP no permitido por seguridad: {mode!r}")

        async with self._lock:
            existing = self._workers.get(backend_session_id)
            if existing and existing.is_alive:
                return BackendSession(
                    provider=self.provider_name,
                    backend_session_id=backend_session_id,
                    workspace_path=workspace_path,
                    mode=mode,
                    model=model,
                    reasoning_effort=reasoning_effort,
                )

        worker = _AcpWorker(self._agy_executable, workspace_path, use_sandbox=self._use_sandbox)
        try:
            await worker.start()
            resp = await worker.request(
                "session/resume",
                {"sessionId": backend_session_id, "cwd": str(workspace_path), "mcpServers": []},
                timeout=45.0,
            )
            if "error" in resp:
                resp = await worker.request(
                    "session/load",
                    {"sessionId": backend_session_id, "cwd": str(workspace_path), "mcpServers": []},
                    timeout=45.0,
                )
            if "error" in resp:
                raise RuntimeError(f"No se pudo reanudar la sesión ACP {backend_session_id}: {resp['error']}")
            if isinstance(resp.get("result"), dict):
                self._capture_session_metadata(resp["result"])

            worker.session_id = backend_session_id
            await self._ensure_mode_and_model(
                worker,
                backend_session_id,
                mode=mode,
                model=model,
                reasoning_effort=reasoning_effort,
            )

            async with self._lock:
                self._workers[backend_session_id] = worker

            return BackendSession(
                provider=self.provider_name,
                backend_session_id=backend_session_id,
                workspace_path=workspace_path,
                mode=mode,
                model=model,
                reasoning_effort=reasoning_effort,
            )
        except Exception:
            await worker.stop()
            raise

    async def list_backend_sessions(self, workspace_path: Path) -> list[dict[str, Any]]:
        """Consulta sesiones CLI/ACP reales asociadas a `workspace_path` mediante `session/list`."""
        worker = _AcpWorker(self._agy_executable, workspace_path, use_sandbox=self._use_sandbox)
        try:
            await worker.start()
            resp = await worker.request("session/list", {"cwd": str(workspace_path)}, timeout=30.0)
            if "error" in resp:
                logger.warning("session/list devolvió error: %s", resp["error"])
                return []
            sessions = (resp.get("result") or {}).get("sessions") or []
            out: list[dict[str, Any]] = []
            for s in sessions:
                sid = str(s.get("sessionId") or "").strip()
                if not sid:
                    continue
                out.append(
                    {
                        "session_id": sid,
                        "title": str(s.get("title") or "Sesión Antigravity CLI/ACP").strip(),
                        "updated_at": s.get("updatedAt"),
                        "cwd": str(s.get("cwd") or workspace_path),
                    }
                )
            return out
        finally:
            await worker.stop()

    async def fork_session(
        self,
        backend_session_id: str,
        workspace_path: Path,
        *,
        mode: str = "default",
        model: str | None = None,
        reasoning_effort: str | None = None,
    ) -> BackendSession:
        """Bifurca una sesión ACP existente usando el método oficial `session/fork`."""
        if mode not in SAFE_ACP_MODES:
            raise ValueError(f"Modo ACP no permitido por seguridad: {mode!r}")

        worker = _AcpWorker(self._agy_executable, workspace_path, use_sandbox=self._use_sandbox)
        try:
            await worker.start()
            resp = await worker.request(
                "session/fork",
                {"sessionId": backend_session_id, "cwd": str(workspace_path)},
                timeout=45.0,
            )
            if "error" in resp:
                raise RuntimeError(f"Error en session/fork: {resp['error']}")
            result = resp["result"]
            self._capture_session_metadata(result)
            new_sid = str(result["sessionId"])
            worker.session_id = new_sid
            await self._ensure_mode_and_model(
                worker,
                new_sid,
                mode=mode,
                model=model,
                reasoning_effort=reasoning_effort,
            )
            async with self._lock:
                self._workers[new_sid] = worker
            return BackendSession(
                provider=self.provider_name,
                backend_session_id=new_sid,
                workspace_path=workspace_path,
                mode=mode,
                model=model,
                reasoning_effort=reasoning_effort,
            )
        except Exception:
            await worker.stop()
            raise

    async def _fetch_quota_usage(self) -> tuple[bool, list[dict[str, Any]]]:
        """Consulta oficial `agy usage` sin inventar cifras."""
        try:
            proc = await asyncio.create_subprocess_exec(
                self._agy_executable,
                "usage",
                stdout=asyncio.subprocess.PIPE,
                stderr=asyncio.subprocess.PIPE,
                **_SUBPROCESS_KWARGS,
            )
            out, _ = await asyncio.wait_for(proc.communicate(), timeout=10.0)
            if proc.returncode != 0:
                return False, []
            quotas: list[dict[str, Any]] = []
            for line in out.decode("utf-8", errors="replace").splitlines():
                parts = [p.strip() for p in line.split("\t") if p.strip()]
                if len(parts) >= 4:
                    quotas.append(
                        {
                            "group": parts[0],
                            "window": parts[1],
                            "remaining_percent": parts[2],
                            "resets_at": parts[3],
                        }
                    )
            return bool(quotas), quotas
        except Exception as exc:
            logger.debug("No se pudo leer agy usage: %s", exc)
            return False, []

    async def get_dynamic_capabilities(self, sample_workspace: Path | None = None) -> dict[str, Any]:
        """Obtiene modelos, niveles de razonamiento, modos seguros y cuotas dinámicamente desde agy."""
        now = time.monotonic()
        if self._capabilities_cache is not None and (now - self._capabilities_cache[0]) < 60.0:
            return self._capabilities_cache[1]

        if not self._last_session_config_options and sample_workspace is not None and sample_workspace.is_dir():
            worker = _AcpWorker(self._agy_executable, sample_workspace, use_sandbox=self._use_sandbox)
            try:
                init_res = await worker.start()
                ver = (init_res.get("agentInfo") or {}).get("version")
                if ver:
                    self._last_agent_version = str(ver)
                resp = await worker.request(
                    "session/new",
                    {"cwd": str(sample_workspace), "mcpServers": []},
                    timeout=35.0,
                )
                if isinstance(resp.get("result"), dict):
                    self._capture_session_metadata(resp["result"])
            except Exception as exc:
                logger.warning("No se pudo sondear configOptions de ACP: %s", exc)
            finally:
                await worker.stop()

        models: list[dict[str, str]] = []
        default_model: str | None = None
        reasoning_efforts: list[dict[str, str]] = []
        default_reasoning: str | None = None
        safe_modes: list[dict[str, str]] = []

        for opt in self._last_session_config_options:
            cid = str(opt.get("id") or "")
            if cid == "model":
                default_model = opt.get("currentValue")
                for o in opt.get("options") or []:
                    models.append(
                        {
                            "value": str(o.get("value", "")),
                            "name": str(o.get("name", o.get("value", ""))),
                            "description": str(o.get("description", "")),
                        }
                    )
            elif cid == "thought_level":
                default_reasoning = opt.get("currentValue")
                for o in opt.get("options") or []:
                    reasoning_efforts.append(
                        {
                            "value": str(o.get("value", "")),
                            "name": str(o.get("name", o.get("value", ""))),
                            "description": str(o.get("description", "")),
                        }
                    )
            elif cid == "mode":
                # Filtrado estricto: jamás exponer modos que eliminen autorizaciones (accept-edits/auto)
                for o in opt.get("options") or []:
                    val = str(o.get("value", ""))
                    if val in SAFE_ACP_MODES:
                        label = "Ejecución con autorizaciones" if val == "default" else "Modo planificación"
                        desc = (
                            "Solicita confirmación manual antes de editar archivos o ejecutar comandos."
                            if val == "default"
                            else "Planifica cuidadosamente antes de ejecutar cambios."
                        )
                        safe_modes.append({"value": val, "name": label, "description": desc})

        if not safe_modes:
            safe_modes = [
                {
                    "value": "default",
                    "name": "Ejecución con autorizaciones",
                    "description": "Solicita confirmación manual antes de editar archivos o ejecutar comandos.",
                },
                {
                    "value": "plan",
                    "name": "Modo planificación",
                    "description": "Planifica cuidadosamente antes de ejecutar cambios.",
                },
            ]

        quota_ok, quotas = await self._fetch_quota_usage()
        health = await self.check_health()

        payload = {
            "provider": self.provider_name,
            "backend_name": self.backend_name,
            "agent_version": self._last_agent_version or health.get("version"),
            "tier_name": self._last_tier_name,
            "features": self.capabilities.to_dict(),
            "default_model": default_model,
            "models": models,
            "default_reasoning_effort": default_reasoning,
            "reasoning_efforts": reasoning_efforts,
            "safe_modes": safe_modes,
            "quota_supported": quota_ok,
            "quotas": quotas,
            "desktop_conversations_accessible": False,
        }
        self._capabilities_cache = (now, payload)
        return payload

    async def send_prompt(
        self,
        backend_session_id: str,
        workspace_path: Path,
        text: str,
        *,
        mode: str | None = None,
        model: str | None = None,
        reasoning_effort: str | None = None,
        on_event: StreamCallback | None = None,
        on_permission: PermissionCallback | None = None,
    ) -> TurnResult:
        async with self._lock:
            worker = self._workers.get(backend_session_id)

        if worker is None or not worker.is_alive:
            await self.resume_session(
                backend_session_id,
                workspace_path,
                mode=mode or "default",
                model=model,
                reasoning_effort=reasoning_effort,
            )
            async with self._lock:
                worker = self._workers[backend_session_id]
        elif mode is not None or model is not None or reasoning_effort is not None:
            await self._ensure_mode_and_model(
                worker,
                backend_session_id,
                mode=mode,
                model=model,
                reasoning_effort=reasoning_effort,
            )

        worker._active_on_event = on_event
        worker._active_on_permission = on_permission
        worker._active_text_chunks = []

        try:
            # Sin timeout corto de turno para permitir tareas largas y pausas de autorización interactiva
            resp = await worker.request(
                "session/prompt",
                {
                    "sessionId": backend_session_id,
                    "prompt": [{"type": "text", "text": text}],
                },
                timeout=None,
            )
            if "error" in resp:
                err_msg = str(resp["error"].get("message", resp["error"]))
                return TurnResult(
                    response_text="".join(worker._active_text_chunks),
                    stop_reason="error",
                    backend_session_id=backend_session_id,
                    error_message=err_msg,
                )

            result = resp.get("result") or {}
            stop_reason = str(result.get("stopReason", "end_turn"))
            usage = result.get("usage")
            return TurnResult(
                response_text="".join(worker._active_text_chunks),
                stop_reason=stop_reason,
                usage=usage,
                backend_session_id=backend_session_id,
            )
        except Exception as exc:
            return TurnResult(
                response_text="".join(worker._active_text_chunks),
                stop_reason="error",
                backend_session_id=backend_session_id,
                error_message=str(exc),
            )
        finally:
            worker._active_on_event = None
            worker._active_on_permission = None

    async def cancel_turn(self, backend_session_id: str) -> bool:
        async with self._lock:
            worker = self._workers.get(backend_session_id)
        if worker is None or not worker.is_alive:
            return False
        await worker.notify("session/cancel", {"sessionId": backend_session_id})
        return True

    async def close_session(self, backend_session_id: str) -> None:
        async with self._lock:
            worker = self._workers.pop(backend_session_id, None)
        if worker is not None:
            await worker.stop()

    async def check_health(self) -> dict[str, Any]:
        """Verifica disponibilidad de `agy` y estado de autenticación Google OAuth (con caché 20s)."""
        now = time.monotonic()
        if self._health_cache is not None and (now - self._health_cache[0]) < 20.0:
            return self._health_cache[1]

        if shutil.which(self._agy_executable) is None and not Path(self._agy_executable).is_file():
            result = {
                "connected": False,
                "provider": self.provider_name,
                "version": None,
                "detail": f"Ejecutable '{self._agy_executable}' no encontrado en el sistema.",
            }
            self._health_cache = (now, result)
            return result

        try:
            ver_proc = await asyncio.create_subprocess_exec(
                self._agy_executable,
                "--version",
                stdout=asyncio.subprocess.PIPE,
                stderr=asyncio.subprocess.PIPE,
                **_SUBPROCESS_KWARGS,
            )
            ver_out, _ = await asyncio.wait_for(ver_proc.communicate(), timeout=5.0)
            version = ver_out.decode("utf-8", errors="replace").strip() or None

            auth_proc = await asyncio.create_subprocess_exec(
                self._agy_executable,
                "login",
                "--status",
                stdout=asyncio.subprocess.PIPE,
                stderr=asyncio.subprocess.PIPE,
                **_SUBPROCESS_KWARGS,
            )
            auth_out, auth_err = await asyncio.wait_for(auth_proc.communicate(), timeout=8.0)
            auth_msg = (auth_out or auth_err).decode("utf-8", errors="replace").strip()
            ok = auth_proc.returncode == 0
            result = {
                "connected": ok,
                "provider": self.provider_name,
                "version": version,
                "detail": auth_msg or ("Autenticado" if ok else "Autenticación requerida en agy"),
            }
        except Exception as exc:
            result = {
                "connected": False,
                "provider": self.provider_name,
                "version": None,
                "detail": f"Error comprobando Antigravity: {exc}",
            }

        self._health_cache = (now, result)
        return result
