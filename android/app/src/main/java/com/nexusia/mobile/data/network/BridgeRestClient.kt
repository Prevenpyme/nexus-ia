package com.nexusia.mobile.data.network

import com.nexusia.mobile.data.model.ApprovalDecisionRequestDto
import com.nexusia.mobile.data.model.ApprovalDto
import com.nexusia.mobile.data.model.ApprovalPolicyResponseDto
import com.nexusia.mobile.data.model.ApprovalPolicyUpdateRequestDto
import com.nexusia.mobile.data.model.BridgeEventDto
import com.nexusia.mobile.data.model.BridgeFailure
import com.nexusia.mobile.data.model.BridgeStatusDto
import com.nexusia.mobile.data.model.CapabilitiesDto
import com.nexusia.mobile.data.model.ConcurrencyUpdateRequestDto
import com.nexusia.mobile.data.model.ContinueWithContextRequestDto
import com.nexusia.mobile.data.model.ContinueWithContextResponseDto
import com.nexusia.mobile.data.model.ContinuityActivateRequestDto
import com.nexusia.mobile.data.model.ContinuityActivateResponseDto
import com.nexusia.mobile.data.model.ContinuityDeactivateRequestDto
import com.nexusia.mobile.data.model.ContinuityDeactivateResponseDto
import com.nexusia.mobile.data.model.ContinuityPreviewDto
import com.nexusia.mobile.data.model.ContinuityUpdateRequestDto
import com.nexusia.mobile.data.model.ContinuityUpdateResponseDto
import com.nexusia.mobile.data.model.ConversationDto
import com.nexusia.mobile.data.model.ConversationHistoryDto
import com.nexusia.mobile.data.model.ConversationUpdateRequestDto
import com.nexusia.mobile.data.model.CreateConversationRequestDto
import com.nexusia.mobile.data.model.DeleteConversationResponseDto
import com.nexusia.mobile.data.model.DiscoverAcpConversationsDto
import com.nexusia.mobile.data.model.ErrorDetailDto
import com.nexusia.mobile.data.model.ExplorerEntryDto
import com.nexusia.mobile.data.model.ExplorerFileDto
import com.nexusia.mobile.data.model.ExplorerTreeDto
import com.nexusia.mobile.data.model.InstructionAcceptedDto
import com.nexusia.mobile.data.model.JobDto
import com.nexusia.mobile.data.model.MessageSearchHitDto
import com.nexusia.mobile.data.model.NetworkFailureKind
import com.nexusia.mobile.data.model.ProjectContinuitySummaryDto
import com.nexusia.mobile.data.model.ProjectDto
import com.nexusia.mobile.data.model.ProjectGitDiffDto
import com.nexusia.mobile.data.model.ProjectGitDto
import com.nexusia.mobile.data.model.ProjectPreferencesUpdateDto
import com.nexusia.mobile.data.model.QueueReorderRequestDto
import com.nexusia.mobile.data.model.QueueStateDto
import com.nexusia.mobile.data.model.RedeemProvisioningRequestDto
import com.nexusia.mobile.data.model.RedeemProvisioningResponseDto
import com.nexusia.mobile.data.model.ImageAttachmentDto
import com.nexusia.mobile.data.model.SendInstructionRequestDto
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.net.URLEncoder
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLException

/**
 * Cliente REST para Nexus IA Bridge desacoplado sobre BridgeTransportClient
 * (soporta TsnetTransportClient embebido y OkHttpTransportClient de respaldo con TLS estricto).
 * Nunca registra tokens ni cabeceras de autorización.
 */
class BridgeRestClient(
    private val transport: BridgeTransportClient = OkHttpTransportClient(defaultOkHttpClient()),
) {
    constructor(httpClient: OkHttpClient) : this(OkHttpTransportClient(httpClient))

    @Volatile
    private var transportHeadersProvider: () -> Map<String, String> = { emptyMap() }

    fun setTransportHeadersProvider(provider: () -> Map<String, String>) {
        transportHeadersProvider = provider
    }

    val json: Json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        coerceInputValues = true
    }

    suspend fun redeemProvisioningCode(
        baseUrl: String,
        provisioningCode: String,
        deviceName: String? = null,
        extraHeaders: Map<String, String> = emptyMap(),
    ): RedeemProvisioningResponseDto = withContext(Dispatchers.IO) {
        val payload = json.encodeToString(
            RedeemProvisioningRequestDto(
                provisioningCode = provisioningCode.trim(),
                deviceName = deviceName?.trim()?.ifBlank { null },
            )
        )
        val headers = buildMap {
            put("Accept", "application/json")
            put("Content-Type", "application/json; charset=utf-8")
            extraHeaders.forEach { (k, v) -> if (k.isNotBlank() && v.isNotBlank()) put(k, v) }
        }
        executeTransportRequest(
            method = "POST",
            url = "${baseUrl.trimEnd('/')}/api/v1/devices/provision/redeem",
            headers = headers,
            bodyJson = payload,
        )
    }

    suspend fun getStatus(baseUrl: String, token: String): BridgeStatusDto =
        executeGet("$baseUrl/api/v1/status", token)

    suspend fun getCapabilities(baseUrl: String, token: String): CapabilitiesDto =
        executeGet("$baseUrl/api/v1/capabilities", token)

    suspend fun getProjects(baseUrl: String, token: String, refresh: Boolean = false): List<ProjectDto> {
        val qs = if (refresh) "?refresh=true" else ""
        return executeGet("$baseUrl/api/v1/projects$qs", token)
    }

    // --- Explorador de proyectos de SOLO LECTURA (Fase 7B) ---

    suspend fun getProjectTree(
        baseUrl: String,
        token: String,
        projectId: String,
        path: String = "",
    ): ExplorerTreeDto {
        val qs = if (path.isNotBlank()) "?path=${encode(path)}" else ""
        return executeGet("$baseUrl/api/v1/projects/${encode(projectId)}/tree$qs", token)
    }

    suspend fun getProjectFile(
        baseUrl: String,
        token: String,
        projectId: String,
        path: String,
    ): ExplorerFileDto =
        executeGet("$baseUrl/api/v1/projects/${encode(projectId)}/file?path=${encode(path)}", token)

    suspend fun getProjectRecentFiles(
        baseUrl: String,
        token: String,
        projectId: String,
        limit: Int = 25,
    ): List<ExplorerEntryDto> =
        executeGet("$baseUrl/api/v1/projects/${encode(projectId)}/recent-files?limit=$limit", token)

    suspend fun getProjectGit(
        baseUrl: String,
        token: String,
        projectId: String,
    ): ProjectGitDto =
        executeGet("$baseUrl/api/v1/projects/${encode(projectId)}/git", token)

    suspend fun getProjectGitDiff(
        baseUrl: String,
        token: String,
        projectId: String,
        path: String? = null,
    ): ProjectGitDiffDto {
        val qs = if (!path.isNullOrBlank()) "?path=${encode(path)}" else ""
        return executeGet("$baseUrl/api/v1/projects/${encode(projectId)}/git/diff$qs", token)
    }

    suspend fun downloadProjectFileBytes(
        baseUrl: String,
        token: String,
        projectId: String,
        path: String,
        maxBytes: Long = 15L * 1024L * 1024L,
    ): ByteArray = withContext(Dispatchers.IO) {
        val headers = buildAuthHeaders(token)
        transport.downloadBytes(
            url = "$baseUrl/api/v1/projects/${encode(projectId)}/download?path=${encode(path)}",
            headers = headers,
            maxBytes = maxBytes,
        )
    }

    suspend fun downloadProjectFileToStream(
        baseUrl: String,
        token: String,
        projectId: String,
        path: String,
        output: java.io.OutputStream,
    ): Long = withContext(Dispatchers.IO) {
        val headers = buildAuthHeaders(token)
        transport.downloadToStream(
            url = "$baseUrl/api/v1/projects/${encode(projectId)}/download?path=${encode(path)}",
            headers = headers,
            output = output,
        )
    }

    suspend fun updateProjectPreferences(
        baseUrl: String,
        token: String,
        projectId: String,
        alias: String? = null,
        favorite: Boolean? = null,
        markAccessed: Boolean = false,
    ): ProjectDto {
        val payload = json.encodeToString(
            ProjectPreferencesUpdateDto(alias = alias, favorite = favorite, markAccessed = markAccessed)
        )
        return executePatch("$baseUrl/api/v1/projects/${encode(projectId)}/preferences", token, payload)
    }

    suspend fun discoverAcpConversations(
        baseUrl: String,
        token: String,
        projectId: String,
        importMissing: Boolean = true,
    ): DiscoverAcpConversationsDto =
        executePost(
            "$baseUrl/api/v1/projects/${encode(projectId)}/discover-acp-conversations?import_missing=$importMissing",
            token,
            "{}",
        )

    suspend fun getConversations(
        baseUrl: String,
        token: String,
        projectId: String? = null,
        includeArchived: Boolean = false,
        favoriteOnly: Boolean = false,
        query: String? = null,
        searchMessages: Boolean = false,
    ): List<ConversationDto> {
        val params = mutableListOf<String>()
        if (!projectId.isNullOrBlank()) params.add("project_id=${encode(projectId)}")
        if (includeArchived) params.add("include_archived=true")
        if (favoriteOnly) params.add("favorite_only=true")
        if (!query.isNullOrBlank()) params.add("query=${encode(query)}")
        if (searchMessages) params.add("search_messages=true")
        val qs = if (params.isNotEmpty()) "?${params.joinToString("&")}" else ""
        return executeGet("$baseUrl/api/v1/conversations$qs", token)
    }

    suspend fun createConversation(
        baseUrl: String,
        token: String,
        projectId: String,
        title: String? = null,
        model: String? = null,
        mode: String? = null,
        reasoningEffort: String? = null,
    ): ConversationDto {
        val payload = json.encodeToString(
            CreateConversationRequestDto(
                projectId = projectId,
                title = title,
                model = model,
                mode = mode,
                reasoningEffort = reasoningEffort,
            )
        )
        return executePost("$baseUrl/api/v1/conversations", token, payload)
    }

    suspend fun updateConversation(
        baseUrl: String,
        token: String,
        conversationId: String,
        title: String? = null,
        favorite: Boolean? = null,
        archived: Boolean? = null,
        model: String? = null,
        mode: String? = null,
        reasoningEffort: String? = null,
    ): ConversationDto {
        val payload = json.encodeToString(
            ConversationUpdateRequestDto(
                title = title,
                favorite = favorite,
                archived = archived,
                model = model,
                mode = mode,
                reasoningEffort = reasoningEffort,
            )
        )
        return executePatch("$baseUrl/api/v1/conversations/${encode(conversationId)}", token, payload)
    }

    suspend fun forkConversation(
        baseUrl: String,
        token: String,
        conversationId: String,
        title: String? = null,
    ): ConversationDto {
        val qs = if (!title.isNullOrBlank()) "?title=${encode(title)}" else ""
        return executePost("$baseUrl/api/v1/conversations/${encode(conversationId)}/fork$qs", token, "{}")
    }

    suspend fun deleteConversation(
        baseUrl: String,
        token: String,
        conversationId: String,
    ): DeleteConversationResponseDto =
        executeDelete("$baseUrl/api/v1/conversations/${encode(conversationId)}?confirm=true", token)

    suspend fun getConversationHistory(
        baseUrl: String,
        token: String,
        conversationId: String,
    ): ConversationHistoryDto =
        executeGet("$baseUrl/api/v1/conversations/${encode(conversationId)}/history", token)

    suspend fun searchMessages(
        baseUrl: String,
        token: String,
        query: String,
        projectId: String? = null,
        conversationId: String? = null,
    ): List<MessageSearchHitDto> {
        val params = mutableListOf("q=${encode(query)}")
        if (!projectId.isNullOrBlank()) params.add("project_id=${encode(projectId)}")
        if (!conversationId.isNullOrBlank()) params.add("conversation_id=${encode(conversationId)}")
        return executeGet("$baseUrl/api/v1/messages/search?${params.joinToString("&")}", token)
    }

    suspend fun sendInstruction(
        baseUrl: String,
        token: String,
        conversationId: String,
        text: String,
        clientRequestId: String,
        inputSource: String = "text",
        model: String? = null,
        mode: String? = null,
        reasoningEffort: String? = null,
        enqueueIfBusy: Boolean = false,
        allowDespiteActivityWarning: Boolean = false,
        attachments: List<ImageAttachmentDto> = emptyList(),
    ): InstructionAcceptedDto {
        val payload = json.encodeToString(
            SendInstructionRequestDto(
                text = text,
                clientRequestId = clientRequestId,
                inputSource = inputSource,
                model = model,
                mode = mode,
                reasoningEffort = reasoningEffort,
                enqueueIfBusy = enqueueIfBusy,
                allowDespiteActivityWarning = allowDespiteActivityWarning,
                attachments = attachments,
            )
        )
        return executePost(
            "$baseUrl/api/v1/conversations/${encode(conversationId)}/instructions",
            token,
            payload,
        )
    }

    suspend fun getJobs(baseUrl: String, token: String, limit: Int = 50): List<JobDto> =
        executeGet("$baseUrl/api/v1/jobs?limit=$limit", token)

    suspend fun cancelJob(baseUrl: String, token: String, jobId: String): JobDto =
        executePost("$baseUrl/api/v1/jobs/${encode(jobId)}/cancel", token, "{}")

    suspend fun acknowledgeJobRecovery(
        baseUrl: String,
        token: String,
        jobId: String,
        resumeIfPaused: Boolean = false,
    ): JobDto =
        executePost(
            "$baseUrl/api/v1/jobs/${encode(jobId)}/acknowledge-recovery?resume_if_paused=$resumeIfPaused",
            token,
            "{}",
        )

    suspend fun getQueue(baseUrl: String, token: String): QueueStateDto =
        executeGet("$baseUrl/api/v1/queue", token)

    suspend fun reorderQueue(baseUrl: String, token: String, jobIds: List<String>): QueueStateDto {
        val payload = json.encodeToString(QueueReorderRequestDto(jobIds = jobIds))
        return executePost("$baseUrl/api/v1/queue/reorder", token, payload)
    }

    suspend fun updateConcurrency(baseUrl: String, token: String, maxConcurrentJobs: Int): QueueStateDto {
        val payload = json.encodeToString(ConcurrencyUpdateRequestDto(maxConcurrentJobs = maxConcurrentJobs))
        return executePatch("$baseUrl/api/v1/settings/concurrency", token, payload)
    }

    suspend fun updateApprovalPolicy(baseUrl: String, token: String, policy: String): ApprovalPolicyResponseDto {
        val payload = json.encodeToString(ApprovalPolicyUpdateRequestDto(approvalPolicy = policy))
        return executePatch("$baseUrl/api/v1/settings/approval-policy", token, payload)
    }

    suspend fun getApprovals(
        baseUrl: String,
        token: String,
        pendingOnly: Boolean = true,
    ): List<ApprovalDto> =
        executeGet("$baseUrl/api/v1/approvals?pending_only=$pendingOnly", token)

    suspend fun decideApproval(
        baseUrl: String,
        token: String,
        approvalId: String,
        allowOnce: Boolean,
    ): ApprovalDto {
        val decision = if (allowOnce) "allow_once" else "reject"
        val reason = if (allowOnce) {
            "Autorizado una vez desde Nexus IA Mobile"
        } else {
            "Rechazado desde Nexus IA Mobile"
        }
        val payload = json.encodeToString(ApprovalDecisionRequestDto(decision = decision, reason = reason))
        return executePost("$baseUrl/api/v1/approvals/${encode(approvalId)}/decision", token, payload)
    }

    suspend fun getEventsSince(
        baseUrl: String,
        token: String,
        sinceSeq: Long,
        conversationId: String? = null,
    ): List<BridgeEventDto> {
        val convParam = if (!conversationId.isNullOrBlank()) "&conversation_id=${encode(conversationId)}" else ""
        return executeGet("$baseUrl/api/v1/events?since_seq=$sinceSeq$convParam", token)
    }

    // --- Continuidad bidireccional Desktop <-> Nexus IA (Fase 8) ---

    suspend fun getProjectContinuity(
        baseUrl: String,
        token: String,
        projectId: String,
    ): ProjectContinuitySummaryDto =
        executeGet("$baseUrl/api/v1/projects/${encode(projectId)}/continuity", token)

    suspend fun previewProjectContinuity(
        baseUrl: String,
        token: String,
        projectId: String,
        installWorkspaceHook: Boolean = true,
    ): ContinuityPreviewDto =
        executeGet(
            "$baseUrl/api/v1/projects/${encode(projectId)}/continuity/preview?install_workspace_hook=$installWorkspaceHook",
            token,
        )

    suspend fun activateProjectContinuity(
        baseUrl: String,
        token: String,
        projectId: String,
        installWorkspaceHook: Boolean = true,
    ): ContinuityActivateResponseDto {
        val payload = json.encodeToString(ContinuityActivateRequestDto(installWorkspaceHook = installWorkspaceHook))
        return executePost("$baseUrl/api/v1/projects/${encode(projectId)}/continuity/activate", token, payload)
    }

    suspend fun deactivateProjectContinuity(
        baseUrl: String,
        token: String,
        projectId: String,
        restoreBackup: Boolean = true,
        removeContextFiles: Boolean = false,
    ): ContinuityDeactivateResponseDto {
        val payload = json.encodeToString(
            ContinuityDeactivateRequestDto(
                restoreBackup = restoreBackup,
                removeContextFiles = removeContextFiles,
            )
        )
        return executePost("$baseUrl/api/v1/projects/${encode(projectId)}/continuity/deactivate", token, payload)
    }

    suspend fun updateProjectContinuity(
        baseUrl: String,
        token: String,
        projectId: String,
        request: ContinuityUpdateRequestDto,
    ): ContinuityUpdateResponseDto {
        val payload = json.encodeToString(request)
        return executePost("$baseUrl/api/v1/projects/${encode(projectId)}/continuity/update", token, payload)
    }

    suspend fun continueProjectWithContext(
        baseUrl: String,
        token: String,
        projectId: String,
        request: ContinueWithContextRequestDto,
    ): ContinueWithContextResponseDto {
        val payload = json.encodeToString(request)
        return executePost("$baseUrl/api/v1/projects/${encode(projectId)}/continuity/continue", token, payload)
    }

    private fun buildAuthHeaders(token: String, includeJsonContentType: Boolean = false): Map<String, String> {
        return buildMap {
            put("Authorization", "Bearer $token")
            put("Accept", "application/json")
            if (includeJsonContentType) {
                put("Content-Type", "application/json; charset=utf-8")
            }
            transportHeadersProvider().forEach { (k, v) ->
                if (k.isNotBlank() && v.isNotBlank()) put(k, v)
            }
        }
    }

    private suspend inline fun <reified T> executeGet(url: String, token: String): T =
        withContext(Dispatchers.IO) {
            executeTransportRequest("GET", url, buildAuthHeaders(token), null)
        }

    private suspend inline fun <reified T> executePost(url: String, token: String, bodyJson: String): T =
        withContext(Dispatchers.IO) {
            executeTransportRequest("POST", url, buildAuthHeaders(token, includeJsonContentType = true), bodyJson)
        }

    private suspend inline fun <reified T> executePatch(url: String, token: String, bodyJson: String): T =
        withContext(Dispatchers.IO) {
            executeTransportRequest("PATCH", url, buildAuthHeaders(token, includeJsonContentType = true), bodyJson)
        }

    private suspend inline fun <reified T> executeDelete(url: String, token: String): T =
        withContext(Dispatchers.IO) {
            executeTransportRequest("DELETE", url, buildAuthHeaders(token), null)
        }

    private inline fun <reified T> executeTransportRequest(
        method: String,
        url: String,
        headers: Map<String, String>,
        bodyJson: String?,
    ): T {
        val resp = transport.executeHttp(method, url, headers, bodyJson)
        if (resp.statusCode !in 200..299) {
            throw mapHttpStatusFailure(resp.statusCode, resp.body)
        }
        return try {
            json.decodeFromString<T>(resp.body)
        } catch (_: Exception) {
            throw BridgeFailure.ExecutionError("Respuesta inesperada del servidor.")
        }
    }

    private fun encode(value: String): String = URLEncoder.encode(value, "UTF-8")

    companion object {
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()

        fun defaultOkHttpClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .writeTimeout(20, TimeUnit.SECONDS)
            .pingInterval(20, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .build()
    }
}
