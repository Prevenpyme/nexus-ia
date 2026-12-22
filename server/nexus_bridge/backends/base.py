"""Interfaz abstracta AgentBackend independiente del proveedor de IA.

Permite conectar Google Antigravity (vía ACP o Headless) y, en el futuro,
otros proveedores o agentes sin modificar la API REST, WebSockets ni Nexus IA Mobile.
"""

from __future__ import annotations

from abc import ABC, abstractmethod
from dataclasses import dataclass, field
from pathlib import Path
from typing import Any, Awaitable, Callable, Literal


@dataclass(frozen=True)
class BackendCapabilities:
    """Capacidades declaradas por un adaptador de agente IA."""

    streaming: bool = True
    interactive_approvals: bool = False
    cancellation: bool = True
    session_persistence: bool = True
    model_selection: bool = False
    multimodal_input: bool = False
    reasoning_effort: bool = False
    session_list: bool = False
    session_fork: bool = False
    usage_quota: bool = False

    def to_dict(self) -> dict[str, bool]:
        return {
            "streaming": self.streaming,
            "interactive_approvals": self.interactive_approvals,
            "cancellation": self.cancellation,
            "session_persistence": self.session_persistence,
            "model_selection": self.model_selection,
            "multimodal_input": self.multimodal_input,
            "reasoning_effort": self.reasoning_effort,
            "session_list": self.session_list,
            "session_fork": self.session_fork,
            "usage_quota": self.usage_quota,
        }


@dataclass
class BackendSession:
    """Representación neutra de una sesión creada o reanudada por un proveedor."""

    provider: str
    backend_session_id: str
    workspace_path: Path
    mode: str = "default"
    model: str | None = None
    reasoning_effort: str | None = None
    available_models: list[dict[str, str]] = field(default_factory=list)


@dataclass
class StreamEvent:
    """Evento normalizado emitido durante la ejecución de un turno."""

    event_type: str  # text_delta | thought_delta | tool_update | session_info | usage_update | notice
    data: dict[str, Any]
    compact_summary: str = ""


@dataclass
class PermissionRequestData:
    """Solicitud de autorización interactiva normalizada emitida por un agente."""

    tool_call_id: str
    tool_name: str
    tool_kind: str
    title: str
    args: dict[str, Any]


@dataclass
class TurnResult:
    """Resultado consolidado al finalizar un turno."""

    response_text: str
    stop_reason: str  # end_turn | cancelled | error | max_tokens
    usage: dict[str, Any] | None = None
    backend_session_id: str | None = None
    error_message: str | None = None


StreamCallback = Callable[[StreamEvent], Awaitable[None]]
PermissionCallback = Callable[[PermissionRequestData], Awaitable[Literal["allow_once", "reject"]]]


class AgentBackend(ABC):
    """Contrato abstracto para cualquier adaptador de agente IA en Nexus IA Bridge."""

    @property
    @abstractmethod
    def backend_name(self) -> str:
        """Identificador corto del adaptador (p. ej. 'acp', 'headless', 'custom')."""

    @property
    @abstractmethod
    def provider_name(self) -> str:
        """Nombre del proveedor subyacente (p. ej. 'google-antigravity')."""

    @property
    @abstractmethod
    def capabilities(self) -> BackendCapabilities:
        """Capacidades reales soportadas por este adaptador."""

    async def startup(self) -> None:
        """Inicialización opcional al arrancar el servidor."""

    async def shutdown(self) -> None:
        """Limpieza ordenada de procesos y recursos al detener el servidor."""

    @abstractmethod
    async def create_session(
        self,
        workspace_path: Path,
        *,
        mode: str = "default",
        model: str | None = None,
        reasoning_effort: str | None = None,
    ) -> BackendSession:
        """Crea una sesión nueva aislada en el directorio de proyecto autorizado."""

    @abstractmethod
    async def resume_session(
        self,
        backend_session_id: str,
        workspace_path: Path,
        *,
        mode: str = "default",
        model: str | None = None,
        reasoning_effort: str | None = None,
    ) -> BackendSession:
        """Reanuda o garantiza disponibilidad de una sesión previamente persistida."""

    @abstractmethod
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
        """Ejecuta una instrucción y transmite eventos y solicitudes de permiso en tiempo real."""

    async def list_backend_sessions(self, workspace_path: Path) -> list[dict[str, Any]]:
        """Lista sesiones CLI/ACP compatibles en el workspace cuando el backend lo soporta."""
        return []

    async def fork_session(
        self,
        backend_session_id: str,
        workspace_path: Path,
        *,
        mode: str = "default",
        model: str | None = None,
        reasoning_effort: str | None = None,
    ) -> BackendSession:
        """Bifurca una sesión existente si el adaptador lo soporta oficialmente."""
        raise NotImplementedError("Este backend no soporta bifurcación de conversaciones.")

    async def get_dynamic_capabilities(self, sample_workspace: Path | None = None) -> dict[str, Any]:
        """Devuelve modelos, modos seguros, razonamiento y cuotas obtenidos dinámicamente."""
        return {
            "provider": self.provider_name,
            "backend_name": self.backend_name,
            "agent_version": None,
            "tier_name": None,
            "features": self.capabilities.to_dict(),
            "default_model": None,
            "models": [],
            "default_reasoning_effort": None,
            "reasoning_efforts": [],
            "safe_modes": [
                {
                    "value": "default",
                    "name": "Ejecución con autorizaciones",
                    "description": "Solicita confirmación manual antes de editar archivos o ejecutar comandos.",
                },
                {
                    "value": "plan",
                    "name": "Modo planificación",
                    "description": "Planifica antes de realizar cambios.",
                },
            ],
            "quota_supported": False,
            "quotas": [],
            "desktop_conversations_accessible": False,
        }

    @abstractmethod
    async def cancel_turn(self, backend_session_id: str) -> bool:
        """Cancela el turno activo de la sesión indicada sin romper la integridad del servidor."""

    async def close_session(self, backend_session_id: str) -> None:
        """Cierra recursos locales asociados a una sesión sin borrar su historial persistido."""

    async def check_health(self) -> dict[str, Any]:
        """Devuelve el estado de disponibilidad y autenticación del motor de IA subyacente."""
        return {
            "connected": True,
            "provider": self.provider_name,
            "version": None,
            "detail": "Operativo",
        }
