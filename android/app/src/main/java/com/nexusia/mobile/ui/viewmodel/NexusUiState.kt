package com.nexusia.mobile.ui.viewmodel

import com.nexusia.mobile.data.model.ApprovalDto
import com.nexusia.mobile.data.model.BridgeFailure
import com.nexusia.mobile.data.model.BridgeStatusDto
import com.nexusia.mobile.data.model.CapabilitiesDto
import com.nexusia.mobile.data.model.ContinuityPreviewDto
import com.nexusia.mobile.data.model.ConversationDto
import com.nexusia.mobile.data.model.ExplorerEntryDto
import com.nexusia.mobile.data.model.ExplorerFileDto
import com.nexusia.mobile.data.model.ExplorerTreeDto
import com.nexusia.mobile.data.model.JobDto
import com.nexusia.mobile.data.model.MessageDto
import com.nexusia.mobile.data.model.MessageSearchHitDto
import com.nexusia.mobile.data.model.ProjectContinuitySummaryDto
import com.nexusia.mobile.data.model.ProjectDto
import com.nexusia.mobile.data.model.ProjectGitDiffDto
import com.nexusia.mobile.data.model.ProjectGitDto
import com.nexusia.mobile.data.model.QueueStateDto
import com.nexusia.mobile.data.network.ConnectivityDiagnosis
import com.nexusia.mobile.data.network.ConnectivityDiagnostics
import com.nexusia.mobile.data.network.DeviceNetworkSnapshot
import com.nexusia.mobile.data.network.TsnetStatusSnapshot
import com.nexusia.mobile.data.network.WsConnectionState
import com.nexusia.mobile.data.security.BridgeTransportKind
import com.nexusia.mobile.data.security.BridgeTransportProfile
import com.nexusia.mobile.data.templates.InstructionTemplate
import com.nexusia.mobile.notifications.NexusNotificationItem
import com.nexusia.mobile.notifications.NotificationPreferences
import com.nexusia.mobile.voice.DictionarySuggestion
import com.nexusia.mobile.voice.VoiceDictionaryEntry
import com.nexusia.mobile.voice.VoiceUiState

data class NexusUiState(
    val serverUrl: String = "",
    val hasStoredToken: Boolean = false,
    val isConfigured: Boolean = false,
    val isDeviceOnline: Boolean = true,
    val networkSnapshot: DeviceNetworkSnapshot = DeviceNetworkSnapshot(),
    val wsState: WsConnectionState = WsConnectionState.Disconnected,
    val bridgeStatus: BridgeStatusDto? = null,
    val capabilities: CapabilitiesDto? = null,
    val projects: List<ProjectDto> = emptyList(),
    val selectedProjectId: String? = null,
    val conversations: List<ConversationDto> = emptyList(),
    val activeConversationId: String? = null,
    val includeArchivedConversations: Boolean = false,
    val favoriteConversationsOnly: Boolean = false,
    val conversationSearchQuery: String = "",
    val searchInsideMessages: Boolean = false,
    val messageSearchResults: List<MessageSearchHitDto> = emptyList(),
    val messages: List<MessageDto> = emptyList(),
    val liveStreamingText: String = "",
    val liveActivityLabel: String = "",
    val liveToolUpdates: List<String> = emptyList(),
    val jobs: List<JobDto> = emptyList(),
    val queueState: QueueStateDto = QueueStateDto(),
    val pendingApprovals: List<ApprovalDto> = emptyList(),
    val instructionDraft: String = "",
    val instructionInputSource: String = "text",
    val pendingAttachments: List<PendingChatImage> = emptyList(),
    val pendingClientRequestId: String? = null,
    val selectedModel: String? = null,
    val selectedMode: String = "default",
    val selectedReasoningEffort: String? = null,
    val isSendingInstruction: Boolean = false,
    val isRefreshing: Boolean = false,
    val isTestingConnection: Boolean = false,
    val settingsFeedback: String? = null,
    val lastError: BridgeFailure? = null,
    val infoBanner: String? = null,
    val lastEventSeq: Long = 0L,
    val recentlyCompletedJobId: String? = null,
    val voiceState: VoiceUiState = VoiceUiState(),
    val dictionaryEntries: List<VoiceDictionaryEntry> = emptyList(),
    val pendingDictionarySuggestion: DictionarySuggestion? = null,
    val templates: List<InstructionTemplate> = emptyList(),
    val ambiguousProjectCandidates: List<ProjectDto> = emptyList(),
    val pendingNavigationRoute: String? = null,
    val explorer: ExplorerUiState = ExplorerUiState(),
    val continuity: ContinuityUiState = ContinuityUiState(),
    val activeTransport: BridgeTransportKind = BridgeTransportKind.TAILSCALE,
    val standaloneProfile: BridgeTransportProfile = BridgeTransportProfile(BridgeTransportKind.STANDALONE),
    val cloudflareProfile: BridgeTransportProfile = BridgeTransportProfile(BridgeTransportKind.CLOUDFLARE),
    val tailscaleProfile: BridgeTransportProfile = BridgeTransportProfile(BridgeTransportKind.TAILSCALE),
    val tsnetStatus: TsnetStatusSnapshot = TsnetStatusSnapshot(),
    val lastSuccessfulConnectionAt: String? = null,
    val lastLatencyMs: Long? = null,
    val notifications: List<NexusNotificationItem> = emptyList(),
    val notificationPreferences: NotificationPreferences = NotificationPreferences(),
) {
    val unreadNotificationsCount: Int
        get() = notifications.count { !it.read }
    val selectedProject: ProjectDto?
        get() = projects.firstOrNull { it.id == selectedProjectId }

    val activeConversation: ConversationDto?
        get() = conversations.firstOrNull { it.id == activeConversationId }

    val activeJobs: List<JobDto>
        get() = jobs.filter { it.isActive }

    val runningJobs: List<JobDto>
        get() = jobs.filter { it.isRunningNow }

    val queuedJobs: List<JobDto>
        get() = if (queueState.queuedJobs.isNotEmpty()) queueState.queuedJobs else jobs.filter { it.isQueued }

    val recoveryRequiredJobs: List<JobDto>
        get() = jobs.filter { it.recoveryRequired }

    val activeConversationJob: JobDto?
        get() = jobs.firstOrNull { it.conversationId == activeConversationId && it.isRunningNow }

    val connectivityDiagnosis: ConnectivityDiagnosis
        get() = ConnectivityDiagnostics.diagnose(
            isConfigured = isConfigured,
            network = networkSnapshot,
            wsState = wsState,
            bridgeStatus = bridgeStatus,
            lastError = lastError,
        )
}

data class PendingChatImage(
    val id: String,
    val filename: String,
    val mimeType: String,
    val dataBase64: String,
    val previewBytes: ByteArray,
)

data class ExplorerUiState(
    val projectId: String? = null,
    val isLoading: Boolean = false,
    val tree: ExplorerTreeDto? = null,
    val recentFiles: List<ExplorerEntryDto> = emptyList(),
    val gitInfo: ProjectGitDto? = null,
    val activeFile: ExplorerFileDto? = null,
    val activeFileBytes: ByteArray? = null,
    val activeDiff: ProjectGitDiffDto? = null,
    val isDownloading: Boolean = false,
    val downloadStatusMessage: String? = null,
)

data class ContinuityUiState(
    val projectId: String? = null,
    val isLoading: Boolean = false,
    val isMutating: Boolean = false,
    val summary: ProjectContinuitySummaryDto? = null,
    val activationPreview: ContinuityPreviewDto? = null,
    val showActivationPreviewDialog: Boolean = false,
    val pendingActivityOverrideInstruction: String? = null,
    val pendingActivityOverrideInputSource: String = "text",
)
