package com.nexusia.mobile.data.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject

@Serializable
data class BridgeStatusDto(
    val service: String = "Nexus IA Bridge",
    val version: String = "",
    @SerialName("uptime_seconds") val uptimeSeconds: Double = 0.0,
    @SerialName("backend_name") val backendName: String = "",
    @SerialName("provider_name") val providerName: String = "",
    @SerialName("antigravity_connected") val antigravityConnected: Boolean = false,
    @SerialName("antigravity_detail") val antigravityDetail: String = "",
    @SerialName("antigravity_version") val antigravityVersion: String? = null,
    @SerialName("bind_host") val bindHost: String = "",
    @SerialName("remote_access_restricted") val remoteAccessRestricted: Boolean = false,
    val capabilities: Map<String, Boolean> = emptyMap(),
    @SerialName("authorized_projects_count") val authorizedProjectsCount: Int = 0,
    @SerialName("active_jobs_count") val activeJobsCount: Int = 0,
    @SerialName("queued_jobs_count") val queuedJobsCount: Int = 0,
    @SerialName("max_concurrent_jobs") val maxConcurrentJobs: Int = 2,
    @SerialName("pending_approvals_count") val pendingApprovalsCount: Int = 0,
    @SerialName("connected_clients_count") val connectedClientsCount: Int = 0,
    @SerialName("latest_event_seq") val latestEventSeq: Long = 0L,
    @SerialName("approval_policy") val approvalPolicy: String = "manual",
    @SerialName("auto_all_disabled") val autoAllDisabled: Boolean = true,
    @SerialName("cloudflare_enabled") val cloudflareEnabled: Boolean = false,
    @SerialName("transport_detected") val transportDetected: String = "local",
)

@Serializable
data class ProjectDto(
    val id: String,
    val name: String,
    val alias: String = "",
    val path: String = "",
    val description: String = "",
    val favorite: Boolean = false,
    val busy: Boolean = false,
    @SerialName("activity_status") val activityStatus: String = "idle",
    @SerialName("active_job_id") val activeJobId: String? = null,
    @SerialName("conversations_count") val conversationsCount: Int = 0,
    @SerialName("active_jobs_count") val activeJobsCount: Int = 0,
    @SerialName("queued_jobs_count") val queuedJobsCount: Int = 0,
    @SerialName("pending_approvals_count") val pendingApprovalsCount: Int = 0,
    @SerialName("last_activity_at") val lastActivityAt: String? = null,
    @SerialName("last_accessed_at") val lastAccessedAt: String? = null,
    @SerialName("last_modified_at") val lastModifiedAt: String? = null,
    @SerialName("source_kind") val sourceKind: String = "configured",
    @SerialName("has_git") val hasGit: Boolean = false,
    @SerialName("git_branch") val gitBranch: String = "",
    @SerialName("git_changed_count") val gitChangedCount: Int = 0,
    @SerialName("continuity_enabled") val continuityEnabled: Boolean = false,
    @SerialName("activity_guard_state") val activityGuardState: String = "unknown",
) {
    val displayName: String
        get() = alias.ifBlank { name }
}

@Serializable
data class ProjectPreferencesUpdateDto(
    val alias: String? = null,
    val favorite: Boolean? = null,
    @SerialName("mark_accessed") val markAccessed: Boolean = false,
)

@Serializable
data class CreateConversationRequestDto(
    @SerialName("project_id") val projectId: String,
    val title: String? = null,
    val model: String? = null,
    val mode: String? = null,
    @SerialName("reasoning_effort") val reasoningEffort: String? = null,
)

@Serializable
data class ConversationUpdateRequestDto(
    val title: String? = null,
    val favorite: Boolean? = null,
    val archived: Boolean? = null,
    val model: String? = null,
    val mode: String? = null,
    @SerialName("reasoning_effort") val reasoningEffort: String? = null,
)

@Serializable
data class ConversationDto(
    val id: String,
    val provider: String = "",
    @SerialName("backend_session_id") val backendSessionId: String = "",
    @SerialName("project_id") val projectId: String,
    @SerialName("project_path") val projectPath: String = "",
    val title: String,
    val model: String? = null,
    val mode: String = "default",
    @SerialName("reasoning_effort") val reasoningEffort: String? = null,
    val status: String = "active",
    val favorite: Boolean = false,
    val archived: Boolean = false,
    @SerialName("source_origin") val sourceOrigin: String = "nexus_ia",
    @SerialName("conversation_kind") val conversationKind: String = "new_no_context",
    @SerialName("parent_conversation_id") val parentConversationId: String? = null,
    @SerialName("created_at") val createdAt: String = "",
    @SerialName("updated_at") val updatedAt: String = "",
)

@Serializable
data class DeleteConversationResponseDto(
    val deleted: Boolean = true,
    @SerialName("conversation_id") val conversationId: String,
    @SerialName("scope_notice") val scopeNotice: String = "",
)

@Serializable
data class DiscoveredAcpSessionDto(
    @SerialName("session_id") val sessionId: String,
    val title: String,
    @SerialName("updated_at") val updatedAt: String? = null,
    @SerialName("already_imported") val alreadyImported: Boolean = false,
    @SerialName("conversation_id") val conversationId: String? = null,
)

@Serializable
data class DiscoverAcpConversationsDto(
    @SerialName("project_id") val projectId: String,
    val supported: Boolean = false,
    @SerialName("imported_count") val importedCount: Int = 0,
    val sessions: List<DiscoveredAcpSessionDto> = emptyList(),
    @SerialName("desktop_notice") val desktopNotice: String = "",
)

@Serializable
data class ImageAttachmentDto(
    val filename: String,
    @SerialName("mime_type") val mimeType: String = "image/jpeg",
    @SerialName("data_base64") val dataBase64: String,
)

@Serializable
data class SendInstructionRequestDto(
    val text: String,
    @SerialName("client_request_id") val clientRequestId: String,
    @SerialName("input_source") val inputSource: String = "text",
    val model: String? = null,
    val mode: String? = null,
    @SerialName("reasoning_effort") val reasoningEffort: String? = null,
    @SerialName("enqueue_if_busy") val enqueueIfBusy: Boolean = false,
    @SerialName("allow_despite_activity_warning") val allowDespiteActivityWarning: Boolean = false,
    val attachments: List<ImageAttachmentDto> = emptyList(),
)

@Serializable
data class JobDto(
    val id: String,
    @SerialName("conversation_id") val conversationId: String,
    @SerialName("project_id") val projectId: String,
    @SerialName("project_name") val projectName: String = "",
    @SerialName("conversation_title") val conversationTitle: String = "",
    @SerialName("client_request_id") val clientRequestId: String? = null,
    @SerialName("instruction_text") val instructionText: String = "",
    @SerialName("input_source") val inputSource: String = "text",
    val status: String,
    @SerialName("response_text") val responseText: String = "",
    @SerialName("error_message") val errorMessage: String? = null,
    @SerialName("stop_reason") val stopReason: String? = null,
    val model: String? = null,
    val mode: String? = null,
    @SerialName("reasoning_effort") val reasoningEffort: String? = null,
    @SerialName("tools_used") val toolsUsed: List<String> = emptyList(),
    @SerialName("last_event_summary") val lastEventSummary: String = "",
    @SerialName("queue_position") val queuePosition: Int? = null,
    @SerialName("recovery_required") val recoveryRequired: Boolean = false,
    @SerialName("elapsed_seconds") val elapsedSeconds: Double? = null,
    @SerialName("created_at") val createdAt: String = "",
    @SerialName("started_at") val startedAt: String? = null,
    @SerialName("finished_at") val finishedAt: String? = null,
) {
    val isActive: Boolean
        get() = status in ACTIVE_JOB_STATUSES

    val isQueued: Boolean
        get() = status == "queued"

    val isRunningNow: Boolean
        get() = status in setOf("running", "waiting_approval", "cancelling")

    companion object {
        val ACTIVE_JOB_STATUSES = setOf("queued", "running", "waiting_approval", "cancelling")
    }
}

@Serializable
data class InstructionAcceptedDto(
    val job: JobDto,
    val deduplicated: Boolean = false,
    val queued: Boolean = false,
)

@Serializable
data class QueueStateDto(
    @SerialName("max_concurrent_jobs") val maxConcurrentJobs: Int = 2,
    @SerialName("active_jobs_count") val activeJobsCount: Int = 0,
    @SerialName("queued_jobs") val queuedJobs: List<JobDto> = emptyList(),
)

@Serializable
data class QueueReorderRequestDto(
    @SerialName("job_ids") val jobIds: List<String>,
)

@Serializable
data class ConcurrencyUpdateRequestDto(
    @SerialName("max_concurrent_jobs") val maxConcurrentJobs: Int,
)

@Serializable
data class ApprovalPolicyUpdateRequestDto(
    @SerialName("approval_policy") val approvalPolicy: String,
)

@Serializable
data class ApprovalPolicyResponseDto(
    @SerialName("approval_policy") val approvalPolicy: String = "manual",
    @SerialName("auto_all_disabled") val autoAllDisabled: Boolean = true,
)

@Serializable
data class DeviceOutDto(
    val id: String,
    val name: String,
    val transport: String = "dual",
    @SerialName("created_at") val createdAt: String = "",
    @SerialName("last_seen_at") val lastSeenAt: String? = null,
    @SerialName("revoked_at") val revokedAt: String? = null,
    val active: Boolean = true,
)

@Serializable
data class RedeemProvisioningRequestDto(
    @SerialName("provisioning_code") val provisioningCode: String,
    @SerialName("device_name") val deviceName: String? = null,
)

@Serializable
data class RedeemProvisioningResponseDto(
    val device: DeviceOutDto,
    @SerialName("device_token") val deviceToken: String,
)

@Serializable
data class MessageDto(
    val id: Long,
    @SerialName("conversation_id") val conversationId: String,
    @SerialName("job_id") val jobId: String? = null,
    val role: String,
    val content: String,
    @SerialName("input_source") val inputSource: String = "text",
    @SerialName("created_at") val createdAt: String = "",
)

@Serializable
data class MessageSearchHitDto(
    @SerialName("message_id") val messageId: Long,
    @SerialName("conversation_id") val conversationId: String,
    @SerialName("conversation_title") val conversationTitle: String = "",
    @SerialName("project_id") val projectId: String = "",
    val role: String = "",
    val snippet: String = "",
    @SerialName("created_at") val createdAt: String = "",
)

@Serializable
data class ApprovalDto(
    val id: String,
    @SerialName("job_id") val jobId: String,
    @SerialName("conversation_id") val conversationId: String,
    @SerialName("tool_name") val toolName: String,
    @SerialName("tool_kind") val toolKind: String = "",
    val title: String,
    @SerialName("compact_summary") val compactSummary: String = "",
    val args: JsonObject = JsonObject(emptyMap()),
    val status: String,
    val decision: String? = null,
    @SerialName("decision_reason") val decisionReason: String? = null,
    @SerialName("expires_at") val expiresAt: String = "",
    @SerialName("created_at") val createdAt: String = "",
    @SerialName("resolved_at") val resolvedAt: String? = null,
)

@Serializable
data class ApprovalDecisionRequestDto(
    val decision: String, // Exclusivamente "allow_once" o "reject"
    val reason: String? = null,
)

@Serializable
data class ConversationHistoryDto(
    val conversation: ConversationDto,
    val messages: List<MessageDto> = emptyList(),
    val jobs: List<JobDto> = emptyList(),
    @SerialName("pending_approvals") val pendingApprovals: List<ApprovalDto> = emptyList(),
    @SerialName("latest_event_seq") val latestEventSeq: Long = 0L,
)

@Serializable
data class BridgeEventDto(
    val seq: Long,
    @SerialName("event_type") val eventType: String,
    @SerialName("conversation_id") val conversationId: String? = null,
    @SerialName("job_id") val jobId: String? = null,
    val payload: JsonObject = JsonObject(emptyMap()),
    @SerialName("compact_summary") val compactSummary: String = "",
    @SerialName("requires_action") val requiresAction: Boolean = false,
    @SerialName("created_at") val createdAt: String = "",
)

@Serializable
data class WsFrameDto(
    val type: String,
    @SerialName("latest_event_seq") val latestEventSeq: Long? = null,
    @SerialName("active_jobs") val activeJobs: List<JobDto> = emptyList(),
    @SerialName("pending_approvals") val pendingApprovals: List<ApprovalDto> = emptyList(),
    val event: BridgeEventDto? = null,
)

@Serializable
data class QuotaBucketDto(
    val group: String,
    val window: String,
    @SerialName("remaining_percent") val remainingPercent: String,
    @SerialName("resets_at") val resetsAt: String,
)

@Serializable
data class CapabilityOptionDto(
    val value: String,
    val name: String,
    val description: String = "",
)

@Serializable
data class CapabilitiesDto(
    val provider: String = "",
    @SerialName("backend_name") val backendName: String = "",
    @SerialName("agent_version") val agentVersion: String? = null,
    @SerialName("tier_name") val tierName: String? = null,
    val features: Map<String, Boolean> = emptyMap(),
    @SerialName("default_model") val defaultModel: String? = null,
    val models: List<CapabilityOptionDto> = emptyList(),
    @SerialName("default_reasoning_effort") val defaultReasoningEffort: String? = null,
    @SerialName("reasoning_efforts") val reasoningEfforts: List<CapabilityOptionDto> = emptyList(),
    @SerialName("safe_modes") val safeModes: List<CapabilityOptionDto> = emptyList(),
    @SerialName("quota_supported") val quotaSupported: Boolean = false,
    val quotas: List<QuotaBucketDto> = emptyList(),
    @SerialName("desktop_conversations_accessible") val desktopConversationsAccessible: Boolean = false,
    @SerialName("desktop_notice") val desktopNotice: String = "",
)

@Serializable
data class ErrorDetailDto(
    val detail: String? = null,
)

/** Errores tipados para diferenciar claramente red, Tailscale, Windows, Bridge, auth y ejecución. */
sealed class BridgeFailure(val userTitle: String, val userMessage: String) : Exception(userMessage) {
    class NetworkError(
        detail: String,
        val kind: NetworkFailureKind = NetworkFailureKind.GENERIC,
    ) : BridgeFailure(
        userTitle = "Error de red",
        userMessage = detail,
    )

    class BridgeStoppedError(detail: String) : BridgeFailure(
        userTitle = "Nexus IA Bridge detenido",
        userMessage = detail,
    )

    class AuthError(detail: String) : BridgeFailure(
        userTitle = "Credenciales incorrectas",
        userMessage = detail,
    )

    class AuthorizationError(detail: String) : BridgeFailure(
        userTitle = "Dispositivo o proyecto no autorizado",
        userMessage = detail,
    )

    class ConflictError(detail: String) : BridgeFailure(
        userTitle = "Workspace ocupado",
        userMessage = detail,
    )

    class ExecutionError(detail: String) : BridgeFailure(
        userTitle = "Error de ejecución",
        userMessage = detail,
    )

    class ConfigurationError(detail: String) : BridgeFailure(
        userTitle = "Configuración incompleta o inválida",
        userMessage = detail,
    )
}

enum class NetworkFailureKind {
    DNS_UNRESOLVED,
    TIMEOUT_OR_UNREACHABLE,
    TLS_ERROR,
    GENERIC,
}

// --- Explorador de proyectos de SOLO LECTURA (Fase 7B) ---

@Serializable
data class ExplorerEntryDto(
    val name: String,
    val path: String,
    @SerialName("is_dir") val isDir: Boolean = false,
    @SerialName("size_bytes") val sizeBytes: Long = 0L,
    @SerialName("modified_at") val modifiedAt: String = "",
    val language: String = "",
    @SerialName("is_image") val isImage: Boolean = false,
    @SerialName("is_pdf") val isPdf: Boolean = false,
    @SerialName("is_markdown") val isMarkdown: Boolean = false,
)

@Serializable
data class ExplorerTreeDto(
    @SerialName("project_id") val projectId: String,
    @SerialName("current_path") val currentPath: String = "",
    @SerialName("parent_path") val parentPath: String? = null,
    val entries: List<ExplorerEntryDto> = emptyList(),
    @SerialName("hidden_sensitive_count") val hiddenSensitiveCount: Int = 0,
)

@Serializable
data class ExplorerFileDto(
    @SerialName("project_id") val projectId: String,
    val path: String,
    val name: String,
    @SerialName("size_bytes") val sizeBytes: Long = 0L,
    @SerialName("modified_at") val modifiedAt: String = "",
    @SerialName("mime_type") val mimeType: String = "",
    val language: String = "",
    @SerialName("content_kind") val contentKind: String = "text",
    val content: String? = null,
    @SerialName("redacted_secrets_count") val redactedSecretsCount: Int = 0,
    val downloadable: Boolean = true,
)

@Serializable
data class GitChangedFileDto(
    val status: String,
    val path: String,
)

@Serializable
data class GitCommitDto(
    val hash: String,
    @SerialName("short_hash") val shortHash: String,
    val author: String = "",
    val date: String = "",
    val subject: String = "",
)

@Serializable
data class ProjectGitDto(
    @SerialName("project_id") val projectId: String,
    @SerialName("is_git_repo") val isGitRepo: Boolean = false,
    val branch: String = "",
    val branches: List<String> = emptyList(),
    @SerialName("changed_files") val changedFiles: List<GitChangedFileDto> = emptyList(),
    @SerialName("recent_commits") val recentCommits: List<GitCommitDto> = emptyList(),
    val summary: String = "",
)

@Serializable
data class ProjectGitDiffDto(
    @SerialName("project_id") val projectId: String,
    val path: String = "",
    val diff: String = "",
    val truncated: Boolean = false,
    @SerialName("redacted_secrets_count") val redactedSecretsCount: Int = 0,
)

// --- Continuidad bidireccional Desktop <-> Nexus IA y WorkspaceActivityGuard (Fase 8) ---

@Serializable
data class WorkspaceActivityGuardDto(
    val state: String = "unknown",
    val label: String = "Estado desconocido",
    val detail: String = "",
    @SerialName("blocks_writes") val blocksWrites: Boolean = false,
    @SerialName("allows_read_only") val allowsReadOnly: Boolean = true,
    @SerialName("desktop_guaranteed_inactive") val desktopGuaranteedInactive: Boolean = false,
    @SerialName("hook_installed") val hookInstalled: Boolean = false,
    @SerialName("git_index_lock") val gitIndexLock: Boolean = false,
    @SerialName("desktop_lease_active") val desktopLeaseActive: Boolean = false,
    @SerialName("desktop_last_event") val desktopLastEvent: String? = null,
    @SerialName("desktop_last_seen_at") val desktopLastSeenAt: String? = null,
    @SerialName("desktop_expires_at") val desktopExpiresAt: String? = null,
    @SerialName("nexus_active_job_id") val nexusActiveJobId: String? = null,
    @SerialName("recent_external_files") val recentExternalFiles: List<String> = emptyList(),
    val signals: List<String> = emptyList(),
    @SerialName("limitation_notice") val limitationNotice: String = "",
)

@Serializable
data class ContinuityHistoryEntryDto(
    val revision: Int = 0,
    @SerialName("updated_at") val updatedAt: String = "",
    val origin: String = "",
    val event: String = "",
    val summary: String = "",
)

@Serializable
data class ContinuityRecentJobDto(
    val id: String,
    val status: String,
    @SerialName("instruction_text") val instructionText: String = "",
    @SerialName("created_at") val createdAt: String = "",
    @SerialName("finished_at") val finishedAt: String? = null,
)

@Serializable
data class ProjectContinuitySummaryDto(
    @SerialName("project_id") val projectId: String,
    @SerialName("project_name") val projectName: String = "",
    @SerialName("continuity_enabled") val continuityEnabled: Boolean = false,
    @SerialName("hook_installed") val hookInstalled: Boolean = false,
    @SerialName("context_status") val contextStatus: String = "missing",
    val revision: Int = 0,
    @SerialName("updated_at") val updatedAt: String? = null,
    @SerialName("updated_by") val updatedBy: String = "desconocido",
    @SerialName("last_activity_at") val lastActivityAt: String? = null,
    @SerialName("general_objective") val generalObjective: String = "",
    @SerialName("current_objective") val currentObjective: String = "",
    @SerialName("work_status") val workStatus: String = "",
    @SerialName("completed_tasks") val completedTasks: List<String> = emptyList(),
    @SerialName("pending_tasks") val pendingTasks: List<String> = emptyList(),
    @SerialName("technical_decisions") val technicalDecisions: List<String> = emptyList(),
    @SerialName("architecture_stack") val architectureStack: List<String> = emptyList(),
    @SerialName("relevant_files") val relevantFiles: List<String> = emptyList(),
    @SerialName("recent_changes") val recentChanges: List<String> = emptyList(),
    @SerialName("known_errors") val knownErrors: List<String> = emptyList(),
    @SerialName("test_status") val testStatus: String = "",
    @SerialName("next_step") val nextStep: String = "",
    val warnings: List<String> = emptyList(),
    @SerialName("manipulation_signals") val manipulationSignals: List<String> = emptyList(),
    @SerialName("redactions_count") val redactionsCount: Int = 0,
    @SerialName("git_is_repo") val gitIsRepo: Boolean = false,
    @SerialName("git_branch") val gitBranch: String = "",
    @SerialName("git_changed_count") val gitChangedCount: Int = 0,
    @SerialName("git_changed_files") val gitChangedFiles: List<String> = emptyList(),
    @SerialName("git_recent_commits") val gitRecentCommits: List<String> = emptyList(),
    @SerialName("activity_guard") val activityGuard: WorkspaceActivityGuardDto = WorkspaceActivityGuardDto(),
    @SerialName("recent_jobs") val recentJobs: List<ContinuityRecentJobDto> = emptyList(),
    val history: List<ContinuityHistoryEntryDto> = emptyList(),
)

@Serializable
data class ContinuityPlannedFileDto(
    val path: String,
    val action: String,
    val description: String = "",
)

@Serializable
data class ContinuityPreviewDto(
    @SerialName("project_id") val projectId: String,
    @SerialName("project_name") val projectName: String = "",
    @SerialName("already_enabled") val alreadyEnabled: Boolean = false,
    @SerialName("hook_installed") val hookInstalled: Boolean = false,
    val files: List<ContinuityPlannedFileDto> = emptyList(),
    val warnings: List<String> = emptyList(),
)

@Serializable
data class ContinuityActivateRequestDto(
    @SerialName("install_workspace_hook") val installWorkspaceHook: Boolean = true,
)

@Serializable
data class ContinuityActivateResponseDto(
    @SerialName("project_id") val projectId: String,
    val enabled: Boolean = true,
    @SerialName("hook_installed") val hookInstalled: Boolean = false,
    @SerialName("created_files") val createdFiles: List<String> = emptyList(),
    @SerialName("modified_files") val modifiedFiles: List<String> = emptyList(),
    @SerialName("preserved_files") val preservedFiles: List<String> = emptyList(),
    val revision: Int = 1,
    @SerialName("updated_at") val updatedAt: String = "",
)

@Serializable
data class ContinuityDeactivateRequestDto(
    @SerialName("restore_backup") val restoreBackup: Boolean = true,
    @SerialName("remove_context_files") val removeContextFiles: Boolean = false,
)

@Serializable
data class ContinuityDeactivateResponseDto(
    @SerialName("project_id") val projectId: String,
    val enabled: Boolean = false,
    @SerialName("removed_files") val removedFiles: List<String> = emptyList(),
    @SerialName("restored_files") val restoredFiles: List<String> = emptyList(),
)

@Serializable
data class ContinuityUpdateRequestDto(
    val origin: String = "nexus_ia",
    @SerialName("expected_revision") val expectedRevision: Int? = null,
    @SerialName("current_objective") val currentObjective: String? = null,
    @SerialName("work_status") val workStatus: String? = null,
    @SerialName("pending_tasks") val pendingTasks: List<String>? = null,
    @SerialName("next_step") val nextStep: String? = null,
    @SerialName("recent_change_note") val recentChangeNote: String? = null,
)

@Serializable
data class ContinuityUpdateResponseDto(
    @SerialName("project_id") val projectId: String,
    val revision: Int = 1,
    @SerialName("updated_at") val updatedAt: String = "",
    @SerialName("updated_by") val updatedBy: String = "",
    @SerialName("redactions_applied") val redactionsApplied: Int = 0,
    val checksum: String = "",
)

@Serializable
data class ContinueWithContextRequestDto(
    val instruction: String,
    @SerialName("input_source") val inputSource: String = "text",
    @SerialName("client_request_id") val clientRequestId: String? = null,
    val model: String? = null,
    val mode: String? = null,
    @SerialName("reasoning_effort") val reasoningEffort: String? = null,
    @SerialName("allow_despite_activity_warning") val allowDespiteActivityWarning: Boolean = false,
)

@Serializable
data class ContinueWithContextResponseDto(
    val conversation: ConversationDto,
    val job: JobDto,
    val deduplicated: Boolean = false,
    val queued: Boolean = false,
    @SerialName("context_status") val contextStatus: String = "fresh",
    @SerialName("package_chars") val packageChars: Int = 0,
    val truncated: Boolean = false,
)
