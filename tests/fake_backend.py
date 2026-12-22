"""Backend determinista simulado para pruebas rápidas y exhaustivas de Nexus IA Bridge."""

from __future__ import annotations

import asyncio
import uuid
from pathlib import Path

from nexus_bridge.backends.base import (
    AgentBackend,
    BackendCapabilities,
    BackendSession,
    PermissionCallback,
    PermissionRequestData,
    StreamCallback,
    StreamEvent,
    TurnResult,
)


class FakeAgentBackend(AgentBackend):
    """Implementa AgentBackend sin invocar modelos externos para pruebas reproducibles."""

    def __init__(self) -> None:
        self.prompt_calls: list[dict[str, str]] = []
        self._cancel_events: dict[str, asyncio.Event] = {}
        self.sessions: dict[str, Path] = {}

    @property
    def backend_name(self) -> str:
        return "fake"

    @property
    def provider_name(self) -> str:
        return "test-provider"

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

    async def create_session(
        self,
        workspace_path: Path,
        *,
        mode: str = "default",
        model: str | None = None,
        reasoning_effort: str | None = None,
    ) -> BackendSession:
        sid = f"fake-sess-{uuid.uuid4().hex[:12]}"
        self.sessions[sid] = workspace_path
        return BackendSession(
            provider=self.provider_name,
            backend_session_id=sid,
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
        self.sessions[backend_session_id] = workspace_path
        return BackendSession(
            provider=self.provider_name,
            backend_session_id=backend_session_id,
            workspace_path=workspace_path,
            mode=mode,
            model=model,
            reasoning_effort=reasoning_effort,
        )

    async def list_backend_sessions(self, workspace_path: Path) -> list[dict[str, str]]:
        return [
            {
                "session_id": sid,
                "title": f"Sesión CLI {sid[-6:]}",
                "updated_at": "2026-12-20T12:00:00Z",
                "cwd": str(path),
            }
            for sid, path in self.sessions.items()
            if path == workspace_path
        ]

    async def fork_session(
        self,
        backend_session_id: str,
        workspace_path: Path,
        *,
        mode: str = "default",
        model: str | None = None,
        reasoning_effort: str | None = None,
    ) -> BackendSession:
        sid = f"fake-fork-{uuid.uuid4().hex[:10]}"
        self.sessions[sid] = workspace_path
        return BackendSession(
            provider=self.provider_name,
            backend_session_id=sid,
            workspace_path=workspace_path,
            mode=mode,
            model=model,
            reasoning_effort=reasoning_effort,
        )

    async def get_dynamic_capabilities(self, sample_workspace: Path | None = None) -> dict:
        return {
            "provider": self.provider_name,
            "backend_name": self.backend_name,
            "agent_version": "1.6.1-test",
            "tier_name": "Test Tier",
            "features": self.capabilities.to_dict(),
            "default_model": "gemini-4-neon",
            "models": [
                {"value": "gemini-4-neon", "name": "Gemini Neon", "description": ""},
                {"value": "gemini-4-carbon", "name": "Gemini Carbon", "description": ""},
            ],
            "default_reasoning_effort": "high",
            "reasoning_efforts": [
                {"value": "low", "name": "Low", "description": ""},
                {"value": "medium", "name": "Medium", "description": ""},
                {"value": "high", "name": "High", "description": ""},
            ],
            "safe_modes": [
                {"value": "default", "name": "Ejecución con autorizaciones", "description": ""},
                {"value": "plan", "name": "Modo planificación", "description": ""},
            ],
            "quota_supported": True,
            "quotas": [
                {
                    "group": "Gemini Models",
                    "window": "Five Hour Limit Remaining",
                    "remaining_percent": "80%",
                    "resets_at": "2026-12-20T18:00:00Z",
                }
            ],
            "desktop_conversations_accessible": False,
        }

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
        self.prompt_calls.append({"session_id": backend_session_id, "text": text})
        cancel_ev = asyncio.Event()
        self._cancel_events[backend_session_id] = cancel_ev

        try:
            if on_event:
                await on_event(
                    StreamEvent(
                        event_type="thought_delta",
                        data={"text": "Analizando solicitud..."},
                        compact_summary="Razonando…",
                    )
                )

            if "[ASK_PERMISSION]" in text:
                req = PermissionRequestData(
                    tool_call_id="tc_fake_1",
                    tool_name="run_command",
                    tool_kind="execute",
                    title="echo PRUEBA_AUTORIZACION",
                    args={"CommandLine": "echo PRUEBA_AUTORIZACION", "api_token": "secret-should-redact"},
                )
                decision = "reject"
                if on_permission is not None:
                    decision = await on_permission(req)
                if decision == "allow_once":
                    reply = "Comando ejecutado tras autorización: PRUEBA_AUTORIZACION"
                else:
                    reply = "Operación denegada de forma segura."
                if on_event:
                    await on_event(
                        StreamEvent(
                            event_type="text_delta",
                            data={"text": reply},
                            compact_summary=reply,
                        )
                    )
                return TurnResult(
                    response_text=reply,
                    stop_reason="end_turn",
                    usage={"inputTokens": 10, "outputTokens": 12, "totalTokens": 22},
                    backend_session_id=backend_session_id,
                )

            if "[SLOW]" in text:
                chunks = ["Parte 1. ", "Parte 2. ", "Parte 3."]
                collected: list[str] = []
                for idx, chunk in enumerate(chunks):
                    if cancel_ev.is_set():
                        return TurnResult(
                            response_text="".join(collected),
                            stop_reason="cancelled",
                            backend_session_id=backend_session_id,
                        )
                    if on_event:
                        await on_event(
                            StreamEvent(
                                event_type="text_delta",
                                data={"text": chunk},
                                compact_summary=chunk,
                            )
                        )
                    collected.append(chunk)
                    try:
                        await asyncio.wait_for(cancel_ev.wait(), timeout=0.25 if idx < 2 else 0.05)
                        return TurnResult(
                            response_text="".join(collected),
                            stop_reason="cancelled",
                            backend_session_id=backend_session_id,
                        )
                    except asyncio.TimeoutError:
                        pass
                return TurnResult(
                    response_text="".join(collected),
                    stop_reason="end_turn",
                    usage={"inputTokens": 20, "outputTokens": 15, "totalTokens": 35},
                    backend_session_id=backend_session_id,
                )

            reply = f"Respuesta simulada a: {text}"
            if on_event:
                for piece in (reply[:12], reply[12:]):
                    await on_event(
                        StreamEvent(
                            event_type="text_delta",
                            data={"text": piece},
                            compact_summary=piece,
                        )
                    )
                    await asyncio.sleep(0.01)
            return TurnResult(
                response_text=reply,
                stop_reason="end_turn",
                usage={"inputTokens": 15, "outputTokens": 10, "totalTokens": 25},
                backend_session_id=backend_session_id,
            )
        finally:
            self._cancel_events.pop(backend_session_id, None)

    async def cancel_turn(self, backend_session_id: str) -> bool:
        ev = self._cancel_events.get(backend_session_id)
        if ev is None:
            return False
        ev.set()
        return True
