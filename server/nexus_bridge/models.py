"""Modelos Pydantic de Nexus IA Bridge (REST, WebSockets y contratos semánticos)."""

from __future__ import annotations

from typing import Any, Literal

from pydantic import BaseModel, Field

ALLOWED_REASONING_EFFORTS = Literal["low", "medium", "high", "xhigh"]


class HealthResponse(BaseModel):
    status: Literal["ok"] = "ok"
    service: str = "Nexus IA Bridge"
    version: str


class StatusResponse(BaseModel):
    service: str = "Nexus IA Bridge"
    version: str
    uptime_seconds: float
    backend_name: str
    provider_name: str
    antigravity_connected: bool = True
    antigravity_detail: str = "Operativo"
    antigravity_version: str | None = None
    bind_host: str = "127.0.0.1"
    remote_access_restricted: bool = False
    capabilities: dict[str, bool]
    authorized_projects_count: int
    active_jobs_count: int
    queued_jobs_count: int = 0
    max_concurrent_jobs: int = 2
    pending_approvals_count: int
    connected_clients_count: int
    latest_event_seq: int
    approval_policy: Literal["manual", "read_and_edit", "auto_all"] = "manual"
    auto_all_disabled: bool = False
    cloudflare_enabled: bool = False
    transport_detected: str = "local"


class ProjectOut(BaseModel):
    id: str
    name: str
    alias: str = ""
    path: str
    description: str = ""
    favorite: bool = False
    busy: bool = False
    activity_status: str = "idle"
    active_job_id: str | None = None
    conversations_count: int = 0
    active_jobs_count: int = 0
    queued_jobs_count: int = 0
    pending_approvals_count: int = 0
    last_activity_at: str | None = None
    last_accessed_at: str | None = None
    last_modified_at: str | None = None
    source_kind: str = "configured"
    has_git: bool = False
    git_branch: str = ""
    git_changed_count: int = 0
    continuity_enabled: bool = False
    activity_guard_state: str = "unknown"


class ProjectPreferencesUpdateRequest(BaseModel):
    alias: str | None = Field(default=None, max_length=80)
    favorite: bool | None = None
    mark_accessed: bool = False


class CreateConversationRequest(BaseModel):
    project_id: str = Field(..., min_length=1, max_length=128)
    title: str | None = Field(default=None, max_length=200)
    model: str | None = Field(default=None, max_length=128)
    mode: Literal["default", "plan"] | None = None
    reasoning_effort: ALLOWED_REASONING_EFFORTS | None = None


class ConversationUpdateRequest(BaseModel):
    title: str | None = Field(default=None, min_length=1, max_length=200)
    favorite: bool | None = None
    archived: bool | None = None
    model: str | None = Field(default=None, max_length=128)
    mode: Literal["default", "plan"] | None = None
    reasoning_effort: ALLOWED_REASONING_EFFORTS | None = None


class ConversationOut(BaseModel):
    id: str
    provider: str
    backend_session_id: str
    project_id: str
    project_path: str
    title: str
    model: str | None = None
    mode: str
    reasoning_effort: str | None = None
    status: str
    favorite: bool = False
    archived: bool = False
    source_origin: str = "nexus_ia"
    conversation_kind: str = "new_no_context"
    parent_conversation_id: str | None = None
    created_at: str
    updated_at: str


class DeleteConversationResponse(BaseModel):
    deleted: bool = True
    conversation_id: str
    scope_notice: str


class DiscoveredAcpSessionOut(BaseModel):
    session_id: str
    title: str
    updated_at: str | None = None
    already_imported: bool = False
    conversation_id: str | None = None


class DiscoverAcpConversationsResponse(BaseModel):
    project_id: str
    supported: bool
    imported_count: int = 0
    sessions: list[DiscoveredAcpSessionOut] = Field(default_factory=list)
    desktop_notice: str


class ImageAttachmentIn(BaseModel):
    filename: str = Field(..., min_length=1, max_length=180)
    mime_type: Literal["image/png", "image/jpeg", "image/webp"] = "image/jpeg"
    data_base64: str = Field(..., min_length=16, max_length=8_500_000)


class SendInstructionRequest(BaseModel):
    text: str = Field(..., min_length=1, max_length=32000)
    client_request_id: str | None = Field(default=None, min_length=1, max_length=128)
    input_source: Literal["text", "voice", "watch"] = "text"
    model: str | None = Field(default=None, max_length=128)
    mode: Literal["default", "plan"] | None = None
    reasoning_effort: ALLOWED_REASONING_EFFORTS | None = None
    enqueue_if_busy: bool = False
    allow_despite_activity_warning: bool = False
    attachments: list[ImageAttachmentIn] = Field(default_factory=list, max_length=3)


class JobOut(BaseModel):
    id: str
    conversation_id: str
    project_id: str
    project_name: str = ""
    conversation_title: str = ""
    client_request_id: str | None = None
    instruction_text: str
    input_source: str
    status: str
    response_text: str = ""
    error_message: str | None = None
    stop_reason: str | None = None
    model: str | None = None
    mode: str | None = None
    reasoning_effort: str | None = None
    tools_used: list[str] = Field(default_factory=list)
    last_event_summary: str = ""
    queue_position: int | None = None
    recovery_required: bool = False
    elapsed_seconds: float | None = None
    usage: dict[str, Any] | None = None
    created_at: str
    started_at: str | None = None
    finished_at: str | None = None


class InstructionAcceptedResponse(BaseModel):
    job: JobOut
    deduplicated: bool = False
    queued: bool = False


class QueueReorderRequest(BaseModel):
    job_ids: list[str] = Field(..., min_length=1, max_length=200)


class ConcurrencyUpdateRequest(BaseModel):
    max_concurrent_jobs: int = Field(..., ge=1, le=4)


class ApprovalPolicyUpdateRequest(BaseModel):
    approval_policy: str = Field(..., min_length=1, max_length=32)


class ApprovalPolicyResponse(BaseModel):
    approval_policy: Literal["manual", "read_and_edit", "auto_all"]
    auto_all_disabled: bool = False


class DeviceOut(BaseModel):
    id: str
    name: str
    transport: str = "dual"
    created_at: str
    last_seen_at: str | None = None
    revoked_at: str | None = None
    active: bool = True


class CreateProvisioningCodeRequest(BaseModel):
    device_name: str = Field(..., min_length=1, max_length=80)
    allowed_transport: Literal["cloudflare", "tailscale", "dual"] = "dual"
    ttl_seconds: int = Field(default=300, ge=60, le=900)


class ProvisioningCodeResponse(BaseModel):
    provisioning_code: str
    device_name: str
    allowed_transport: str
    expires_at: str
    qr_payload: str


class RedeemProvisioningCodeRequest(BaseModel):
    provisioning_code: str = Field(..., min_length=16, max_length=256)
    device_name: str | None = Field(default=None, max_length=80)


class RedeemProvisioningCodeResponse(BaseModel):
    device: DeviceOut
    device_token: str


class QueueStateResponse(BaseModel):
    max_concurrent_jobs: int
    active_jobs_count: int
    queued_jobs: list[JobOut]


class MessageOut(BaseModel):
    id: int
    conversation_id: str
    job_id: str | None = None
    role: str
    content: str
    input_source: str
    created_at: str


class MessageSearchHitOut(BaseModel):
    message_id: int
    conversation_id: str
    conversation_title: str
    project_id: str
    role: str
    snippet: str
    created_at: str


class EventOut(BaseModel):
    seq: int
    event_type: str
    conversation_id: str | None = None
    job_id: str | None = None
    payload: dict[str, Any]
    compact_summary: str = ""
    requires_action: bool = False
    created_at: str


class ApprovalOut(BaseModel):
    id: str
    job_id: str
    conversation_id: str
    tool_name: str
    tool_kind: str
    title: str
    compact_summary: str
    args: dict[str, Any]
    status: str
    decision: str | None = None
    decision_reason: str | None = None
    expires_at: str
    created_at: str
    resolved_at: str | None = None


class ApprovalDecisionRequest(BaseModel):
    """Solo permite decisiones explícitas puntuales; prohíbe autoaprobación global."""

    decision: Literal["allow_once", "reject"]
    reason: str | None = Field(default=None, max_length=500)


class ConversationHistoryResponse(BaseModel):
    conversation: ConversationOut
    messages: list[MessageOut]
    jobs: list[JobOut]
    pending_approvals: list[ApprovalOut]
    latest_event_seq: int


class AuditEntryOut(BaseModel):
    id: int
    event_type: str
    actor: str
    resource_type: str | None = None
    resource_id: str | None = None
    outcome: str
    details: dict[str, Any]
    created_at: str


class QuotaBucketOut(BaseModel):
    group: str
    window: str
    remaining_percent: str
    resets_at: str


class CapabilityOptionOut(BaseModel):
    value: str
    name: str
    description: str = ""


class CapabilitiesResponse(BaseModel):
    provider: str
    backend_name: str
    agent_version: str | None = None
    tier_name: str | None = None
    features: dict[str, bool] = Field(default_factory=dict)
    default_model: str | None = None
    models: list[CapabilityOptionOut] = Field(default_factory=list)
    default_reasoning_effort: str | None = None
    reasoning_efforts: list[CapabilityOptionOut] = Field(default_factory=list)
    safe_modes: list[CapabilityOptionOut] = Field(default_factory=list)
    quota_supported: bool = False
    quotas: list[QuotaBucketOut] = Field(default_factory=list)
    desktop_conversations_accessible: bool = False
    desktop_notice: str = (
        "Las conversaciones de Nexus IA y Antigravity CLI/ACP son compatibles entre sí; "
        "las conversaciones privadas de Antigravity Desktop no están expuestas por ACP."
    )


# --- Explorador de proyectos de SOLO LECTURA (Fase 7B) ---


class ExplorerEntryOut(BaseModel):
    name: str
    path: str
    is_dir: bool
    size_bytes: int = 0
    modified_at: str = ""
    language: str = ""
    is_image: bool = False
    is_pdf: bool = False
    is_markdown: bool = False


class ExplorerTreeResponse(BaseModel):
    project_id: str
    current_path: str = ""
    parent_path: str | None = None
    entries: list[ExplorerEntryOut] = Field(default_factory=list)
    hidden_sensitive_count: int = 0


class ExplorerFileResponse(BaseModel):
    project_id: str
    path: str
    name: str
    size_bytes: int
    modified_at: str
    mime_type: str
    language: str = ""
    content_kind: Literal["text", "markdown", "image", "pdf", "binary", "too_large"]
    content: str | None = None
    redacted_secrets_count: int = 0
    downloadable: bool = True


class GitChangedFileOut(BaseModel):
    status: str
    path: str


class GitCommitOut(BaseModel):
    hash: str
    short_hash: str
    author: str
    date: str
    subject: str


class ProjectGitResponse(BaseModel):
    project_id: str
    is_git_repo: bool
    branch: str = ""
    branches: list[str] = Field(default_factory=list)
    changed_files: list[GitChangedFileOut] = Field(default_factory=list)
    recent_commits: list[GitCommitOut] = Field(default_factory=list)
    summary: str = ""


class ProjectGitDiffResponse(BaseModel):
    project_id: str
    path: str = ""
    diff: str = ""
    truncated: bool = False
    redacted_secrets_count: int = 0


# --- Continuidad bidireccional Desktop <-> Nexus IA y WorkspaceActivityGuard (Fase 8) ---


class WorkspaceActivityGuardOut(BaseModel):
    state: Literal[
        "desktop_confirmed",
        "nexus_confirmed",
        "possible_external",
        "none_detected",
        "unknown",
        "conflict_detected",
    ]
    label: str
    detail: str
    blocks_writes: bool
    allows_read_only: bool = True
    desktop_guaranteed_inactive: bool = False
    hook_installed: bool = False
    git_index_lock: bool = False
    desktop_lease_active: bool = False
    desktop_last_event: str | None = None
    desktop_last_seen_at: str | None = None
    desktop_expires_at: str | None = None
    nexus_active_job_id: str | None = None
    recent_external_files: list[str] = Field(default_factory=list)
    signals: list[str] = Field(default_factory=list)
    limitation_notice: str = ""


class ContinuityHistoryEntryOut(BaseModel):
    revision: int = 0
    updated_at: str = ""
    origin: str = ""
    event: str = ""
    summary: str = ""


class ContinuityRecentJobOut(BaseModel):
    id: str
    status: str
    instruction_text: str = ""
    created_at: str = ""
    finished_at: str | None = None


class ProjectContinuitySummaryResponse(BaseModel):
    project_id: str
    project_name: str
    continuity_enabled: bool = False
    hook_installed: bool = False
    context_status: Literal["fresh", "stale", "incomplete", "missing", "suspicious"] = "missing"
    revision: int = 0
    updated_at: str | None = None
    updated_by: str = "desconocido"
    last_activity_at: str | None = None
    general_objective: str = ""
    current_objective: str = ""
    work_status: str = ""
    completed_tasks: list[str] = Field(default_factory=list)
    pending_tasks: list[str] = Field(default_factory=list)
    technical_decisions: list[str] = Field(default_factory=list)
    architecture_stack: list[str] = Field(default_factory=list)
    relevant_files: list[str] = Field(default_factory=list)
    recent_changes: list[str] = Field(default_factory=list)
    known_errors: list[str] = Field(default_factory=list)
    test_status: str = ""
    next_step: str = ""
    warnings: list[str] = Field(default_factory=list)
    manipulation_signals: list[str] = Field(default_factory=list)
    redactions_count: int = 0
    git_is_repo: bool = False
    git_branch: str = ""
    git_changed_count: int = 0
    git_changed_files: list[str] = Field(default_factory=list)
    git_recent_commits: list[str] = Field(default_factory=list)
    activity_guard: WorkspaceActivityGuardOut
    recent_jobs: list[ContinuityRecentJobOut] = Field(default_factory=list)
    history: list[ContinuityHistoryEntryOut] = Field(default_factory=list)


class ContinuityPlannedFileOut(BaseModel):
    path: str
    action: Literal["create", "merge_non_destructive", "preserve_existing"]
    description: str


class ContinuityPreviewResponse(BaseModel):
    project_id: str
    project_name: str
    already_enabled: bool = False
    hook_installed: bool = False
    files: list[ContinuityPlannedFileOut] = Field(default_factory=list)
    warnings: list[str] = Field(default_factory=list)


class ContinuityActivateRequest(BaseModel):
    install_workspace_hook: bool = True


class ContinuityActivateResponse(BaseModel):
    project_id: str
    enabled: bool = True
    hook_installed: bool = False
    created_files: list[str] = Field(default_factory=list)
    modified_files: list[str] = Field(default_factory=list)
    preserved_files: list[str] = Field(default_factory=list)
    revision: int = 1
    updated_at: str


class ContinuityDeactivateRequest(BaseModel):
    restore_backup: bool = True
    remove_context_files: bool = False


class ContinuityDeactivateResponse(BaseModel):
    project_id: str
    enabled: bool = False
    removed_files: list[str] = Field(default_factory=list)
    restored_files: list[str] = Field(default_factory=list)


class ContinuityUpdateRequest(BaseModel):
    origin: Literal["nexus_ia", "desktop", "handoff"] = "nexus_ia"
    expected_revision: int | None = None
    current_objective: str | None = Field(default=None, max_length=1500)
    work_status: str | None = Field(default=None, max_length=1500)
    completed_tasks: list[str] | None = None
    pending_tasks: list[str] | None = None
    technical_decisions: list[str] | None = None
    known_errors: list[str] | None = None
    test_status: str | None = Field(default=None, max_length=1000)
    next_step: str | None = Field(default=None, max_length=1000)
    recent_change_note: str | None = Field(default=None, max_length=500)


class ContinuityUpdateResponse(BaseModel):
    project_id: str
    revision: int
    updated_at: str
    updated_by: str
    redactions_applied: int = 0
    checksum: str


class ContinueWithContextRequest(BaseModel):
    instruction: str = Field(
        default="Continúa con la tarea pendiente prioritaria registrada en el contexto del proyecto.",
        min_length=1,
        max_length=16000,
    )
    input_source: Literal["text", "voice", "watch"] = "text"
    client_request_id: str | None = Field(default=None, min_length=1, max_length=128)
    model: str | None = Field(default=None, max_length=128)
    mode: Literal["default", "plan"] | None = None
    reasoning_effort: ALLOWED_REASONING_EFFORTS | None = None
    allow_despite_activity_warning: bool = False


class ContinueWithContextResponse(BaseModel):
    conversation: ConversationOut
    job: JobOut
    deduplicated: bool = False
    queued: bool = False
    context_status: str
    package_chars: int = 0
    truncated: bool = False
