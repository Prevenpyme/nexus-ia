"""Adaptadores de agentes IA para Nexus IA Bridge."""

from .acp_backend import AcpBackend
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
from .headless_backend import HeadlessStreamBackend

__all__ = [
    "AgentBackend",
    "AcpBackend",
    "BackendCapabilities",
    "BackendSession",
    "HeadlessStreamBackend",
    "PermissionCallback",
    "PermissionRequestData",
    "StreamCallback",
    "StreamEvent",
    "TurnResult",
]
