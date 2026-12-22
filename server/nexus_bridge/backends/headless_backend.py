"""Adaptador alternativo HeadlessStreamBackend basado en `agy --output-format stream-json`.

Respeta estrictamente las reglas de seguridad: NUNCA utiliza `--dangerously-skip-permissions`
ni degrada automáticamente los modos de permisos. Las herramientas que requieran autorización
interactiva serán denegadas de forma segura por el propio modo headless de la CLI.
"""

from __future__ import annotations

import asyncio
import json
import subprocess
import uuid
from pathlib import Path
from typing import Any

from ..security import redact_sensitive, truncate_compact
from .base import (
    AgentBackend,
    BackendCapabilities,
    BackendSession,
    PermissionCallback,
    StreamCallback,
    StreamEvent,
    TurnResult,
)

SAFE_HEADLESS_MODES = ("default", "plan")
_SUBPROCESS_KWARGS: dict[str, Any] = (
    {"creationflags": subprocess.CREATE_NO_WINDOW} if hasattr(subprocess, "CREATE_NO_WINDOW") else {}
)


class HeadlessStreamBackend(AgentBackend):
    """Alternativa oficial sobre `agy -p --output-format stream-json` sin debilitar seguridad."""

    def __init__(self, agy_executable: str = "agy", *, use_sandbox: bool = False) -> None:
        self._agy_executable = agy_executable
        self._use_sandbox = use_sandbox
        self._active_procs: dict[str, asyncio.subprocess.Process] = {}
        self._session_map: dict[str, str] = {}  # logical_id -> real agy conversation_id
        self._lock = asyncio.Lock()

    @property
    def backend_name(self) -> str:
        return "headless"

    @property
    def provider_name(self) -> str:
        return "google-antigravity"

    @property
    def capabilities(self) -> BackendCapabilities:
        return BackendCapabilities(
            streaming=True,
            interactive_approvals=False,
            cancellation=True,
            session_persistence=True,
            model_selection=True,
            multimodal_input=False,
        )

    def build_command(
        self,
        prompt: str,
        *,
        real_conversation_id: str | None = None,
        mode: str | None = None,
        model: str | None = None,
    ) -> list[str]:
        """Construye los argumentos CLI garantizando que nunca se relajen permisos."""
        cmd = [self._agy_executable, "-p", prompt, "--output-format", "stream-json"]
        if real_conversation_id:
            cmd.extend(["--conversation", real_conversation_id])
        if mode:
            if mode not in SAFE_HEADLESS_MODES:
                raise ValueError(f"Modo no permitido en HeadlessStreamBackend: {mode!r}")
            if mode == "plan":
                cmd.extend(["--mode", "plan"])
        if model:
            cmd.extend(["--model", model])
        if self._use_sandbox:
            cmd.append("--sandbox")
        # Garantía explícita: jamás incluir --dangerously-skip-permissions ni --mode auto
        return cmd

    async def shutdown(self) -> None:
        async with self._lock:
            procs = list(self._active_procs.values())
            self._active_procs.clear()
        for proc in procs:
            if proc.returncode is None:
                proc.terminate()
                try:
                    await asyncio.wait_for(proc.wait(), timeout=3.0)
                except asyncio.TimeoutError:
                    proc.kill()

    async def create_session(
        self,
        workspace_path: Path,
        *,
        mode: str = "default",
        model: str | None = None,
        reasoning_effort: str | None = None,
    ) -> BackendSession:
        if mode not in SAFE_HEADLESS_MODES:
            raise ValueError(f"Modo no permitido en HeadlessStreamBackend: {mode!r}")
        logical_id = f"headless-{uuid.uuid4()}"
        return BackendSession(
            provider=self.provider_name,
            backend_session_id=logical_id,
            workspace_path=workspace_path,
            mode=mode,
            model=model,
            reasoning_effort=reasoning_effort,
        )

    async def resume_session(
        self,
        backend_session_id: str,
        workspace_path: Path,
        *,
        mode: str = "default",
        model: str | None = None,
        reasoning_effort: str | None = None,
    ) -> BackendSession:
        if mode not in SAFE_HEADLESS_MODES:
            raise ValueError(f"Modo no permitido en HeadlessStreamBackend: {mode!r}")
        return BackendSession(
            provider=self.provider_name,
            backend_session_id=backend_session_id,
            workspace_path=workspace_path,
            mode=mode,
            model=model,
            reasoning_effort=reasoning_effort,
        )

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
        # Si ya existe un UUID real de Antigravity (no empieza por 'headless-'), se reanuda.
        real_conv_id = self._session_map.get(backend_session_id)
        if real_conv_id is None and not backend_session_id.startswith("headless-"):
            real_conv_id = backend_session_id

        cmd = self.build_command(text, real_conversation_id=real_conv_id, mode=mode, model=model)
        proc = await asyncio.create_subprocess_exec(
            *cmd,
            cwd=str(workspace_path),
            stdout=asyncio.subprocess.PIPE,
            stderr=asyncio.subprocess.PIPE,
            limit=16 * 1024 * 1024,
            **_SUBPROCESS_KWARGS,
        )
        async with self._lock:
            self._active_procs[backend_session_id] = proc

        response_chunks: list[str] = []
        final_result: dict[str, Any] | None = None
        observed_conv_id = real_conv_id

        try:
            assert proc.stdout and proc.stderr
            while True:
                line = await proc.stdout.readline()
                if not line:
                    break
                raw = line.decode("utf-8", errors="replace").strip()
                if not raw:
                    continue
                try:
                    ev = json.loads(raw)
                except json.JSONDecodeError:
                    continue

                etype = ev.get("event")
                if etype == "init" and ev.get("conversation_id"):
                    observed_conv_id = str(ev["conversation_id"])
                elif etype == "step_update":
                    su = ev.get("step_update") or {}
                    if su.get("conversation_id"):
                        observed_conv_id = str(su["conversation_id"])
                    step_type = su.get("step_type")
                    if step_type == "agent_response" and su.get("text_delta"):
                        delta = str(su["text_delta"])
                        response_chunks.append(delta)
                        if on_event:
                            await on_event(
                                StreamEvent(
                                    event_type="text_delta",
                                    data={"text": delta},
                                    compact_summary=truncate_compact(delta, 64),
                                )
                            )
                    elif step_type == "tool":
                        tool_name = str(su.get("tool_name") or "tool")
                        state = str(su.get("state") or "ACTIVE")
                        if on_event:
                            await on_event(
                                StreamEvent(
                                    event_type="tool_update",
                                    data=redact_sensitive({"tool_name": tool_name, "status": state}),
                                    compact_summary=truncate_compact(f"{tool_name} ({state})", 80),
                                )
                            )
                elif etype == "result":
                    final_result = ev.get("result") or {}
                    if final_result.get("conversation_id"):
                        observed_conv_id = str(final_result["conversation_id"])

            stderr_bytes = await proc.stderr.read()
            stderr_text = stderr_bytes.decode("utf-8", errors="replace").strip()
            rc = await proc.wait()

            if observed_conv_id:
                self._session_map[backend_session_id] = observed_conv_id

            if rc != 0 and final_result is None:
                return TurnResult(
                    response_text="".join(response_chunks),
                    stop_reason="cancelled" if rc < 0 else "error",
                    backend_session_id=observed_conv_id or backend_session_id,
                    error_message=stderr_text or f"Proceso headless terminó con código {rc}",
                )

            if final_result:
                status = str(final_result.get("status", "SUCCESS")).upper()
                stop_map = {
                    "SUCCESS": "end_turn",
                    "CANCELED": "cancelled",
                    "INTERRUPTED": "cancelled",
                }
                stop_reason = stop_map.get(status, "error")
                response_text = str(final_result.get("response") or "".join(response_chunks))
                err_msg = final_result.get("error")
                if not response_text and stderr_text and "auto-denied" in stderr_text:
                    err_msg = (
                        "Una operación requirió permiso interactivo y fue denegada de forma segura "
                        "en modo headless (usa AcpBackend para autorizaciones interactivas)."
                    )
                return TurnResult(
                    response_text=response_text,
                    stop_reason=stop_reason,
                    usage=final_result.get("usage"),
                    backend_session_id=observed_conv_id or backend_session_id,
                    error_message=err_msg,
                )

            return TurnResult(
                response_text="".join(response_chunks),
                stop_reason="end_turn",
                backend_session_id=observed_conv_id or backend_session_id,
            )
        finally:
            async with self._lock:
                self._active_procs.pop(backend_session_id, None)

    async def cancel_turn(self, backend_session_id: str) -> bool:
        async with self._lock:
            proc = self._active_procs.get(backend_session_id)
        if proc is None or proc.returncode is not None:
            return False
        proc.terminate()
        return True
