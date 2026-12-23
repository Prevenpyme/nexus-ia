package com.nexusia.mobile.ui.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import android.util.Base64
import com.nexusia.mobile.data.model.ImageAttachmentDto
import com.nexusia.mobile.data.model.ApprovalDto
import com.nexusia.mobile.data.model.BridgeEventDto
import com.nexusia.mobile.data.model.BridgeFailure
import com.nexusia.mobile.data.model.ContinueWithContextRequestDto
import com.nexusia.mobile.data.model.ContinuityUpdateRequestDto
import com.nexusia.mobile.data.model.ProjectDto
import com.nexusia.mobile.data.network.BridgeRestClient
import com.nexusia.mobile.data.network.BridgeWebSocketManager
import com.nexusia.mobile.data.network.DeviceNetworkSnapshot
import com.nexusia.mobile.data.network.TsnetEngineGateway
import com.nexusia.mobile.data.network.WsConnectionState
import com.nexusia.mobile.data.network.WsSignal
import com.nexusia.mobile.data.security.BridgeTransportKind
import com.nexusia.mobile.data.security.CredentialStore
import com.nexusia.mobile.data.security.ServerUrlValidator
import com.nexusia.mobile.data.templates.InMemoryInstructionTemplateStore
import com.nexusia.mobile.data.templates.InstructionTemplate
import com.nexusia.mobile.data.templates.InstructionTemplateStore
import com.nexusia.mobile.notifications.InMemoryNotificationStore
import com.nexusia.mobile.notifications.NexusNotificationItem
import com.nexusia.mobile.notifications.NexusNotificationType
import com.nexusia.mobile.notifications.NoOpSystemNotificationPoster
import com.nexusia.mobile.notifications.NotificationDeepLink
import com.nexusia.mobile.notifications.NotificationEventMapper
import com.nexusia.mobile.notifications.NotificationPreferences
import com.nexusia.mobile.notifications.NotificationStore
import com.nexusia.mobile.notifications.SystemNotificationPoster
import com.nexusia.mobile.voice.AppVoiceCommand
import com.nexusia.mobile.voice.InMemoryVoiceDictionaryStore
import com.nexusia.mobile.voice.NoOpVoiceFeedbackPerformer
import com.nexusia.mobile.voice.OfflineRecognitionStatus
import com.nexusia.mobile.voice.SpeechRecognitionCallbacks
import com.nexusia.mobile.voice.SpeechRecognitionEngine
import com.nexusia.mobile.voice.TextToSpeechEngine
import com.nexusia.mobile.voice.TtsCallbacks
import com.nexusia.mobile.voice.VoiceCommandParser
import com.nexusia.mobile.voice.VoiceDictionaryEngine
import com.nexusia.mobile.voice.VoiceDictionaryEntry
import com.nexusia.mobile.voice.VoiceDictionaryStore
import com.nexusia.mobile.voice.VoiceFeedbackPerformer
import com.nexusia.mobile.voice.VoiceInputController
import com.nexusia.mobile.voice.VoiceSettings
import com.nexusia.mobile.voice.VoiceSettingsStore
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.util.UUID

class NexusViewModel(
    private val credentialStore: CredentialStore,
    private val restClient: BridgeRestClient = BridgeRestClient(),
    private val wsManagerFactory: (kotlinx.coroutines.CoroutineScope) -> BridgeWebSocketManager = {
        BridgeWebSocketManager(it)
    },
    private val onlineFlow: StateFlow<Boolean>? = null,
    private val networkSnapshotFlow: StateFlow<DeviceNetworkSnapshot>? = null,
    speechEngine: SpeechRecognitionEngine = NoOpSpeechRecognitionEngine(),
    ttsEngine: TextToSpeechEngine = NoOpTextToSpeechEngine(),
    voiceSettingsStore: VoiceSettingsStore = InMemoryVoiceSettingsStore(),
    voiceFeedback: VoiceFeedbackPerformer = NoOpVoiceFeedbackPerformer(),
    private val dictionaryStore: VoiceDictionaryStore = InMemoryVoiceDictionaryStore(),
    private val templateStore: InstructionTemplateStore = InMemoryInstructionTemplateStore(),
    private val notificationStore: NotificationStore = InMemoryNotificationStore(),
    private val notificationPoster: SystemNotificationPoster = NoOpSystemNotificationPoster,
    private val tsnetGateway: TsnetEngineGateway? = null,
) : ViewModel() {

    private val json = Json { ignoreUnknownKeys = true; isLenient = true; coerceInputValues = true }
    private val wsManager: BridgeWebSocketManager = wsManagerFactory(viewModelScope)

    private val _uiState = MutableStateFlow(NexusUiState())
    val uiState: StateFlow<NexusUiState> = _uiState.asStateFlow()

    val voiceController: VoiceInputController = VoiceInputController(
        speechEngine = speechEngine,
        ttsEngine = ttsEngine,
        settingsStore = voiceSettingsStore,
        feedback = voiceFeedback,
        onRecognizedForConfirmation = { recognizedText ->
            val suggestion = VoiceDictionaryEngine.buildSuggestion(
                transcript = recognizedText,
                entries = _uiState.value.dictionaryEntries,
            )
            _uiState.update {
                it.copy(
                    instructionDraft = recognizedText,
                    instructionInputSource = "voice",
                    pendingClientRequestId = null,
                    pendingDictionarySuggestion = suggestion,
                    ambiguousProjectCandidates = emptyList(),
                    lastError = null,
                )
            }
            credentialStore.clearPendingInstruction()
        },
        onDirectSendRequested = { recognizedText ->
            val suggestion = VoiceDictionaryEngine.buildSuggestion(
                transcript = recognizedText,
                entries = _uiState.value.dictionaryEntries,
            )
            // Si contiene términos sensibles con sugerencia, nunca reescribir silenciosamente: enviar tal cual o confirmar
            _uiState.update {
                it.copy(
                    instructionDraft = recognizedText,
                    instructionInputSource = "voice",
                    pendingClientRequestId = null,
                    pendingDictionarySuggestion = suggestion,
                    ambiguousProjectCandidates = emptyList(),
                    lastError = null,
                )
            }
            credentialStore.clearPendingInstruction()
            sendInstruction(inputSourceOverride = "voice", enqueueIfBusy = true)
        },
        onAppCommandDetected = { cmd -> handleAppVoiceCommand(cmd) },
        biasingStringsProvider = {
            val dictTerms = _uiState.value.dictionaryEntries.flatMap { listOf(it.canonicalTerm, it.spokenTerm) }
            val projTerms = _uiState.value.projects.flatMap { listOf(it.name, it.alias).filter { s -> s.isNotBlank() } }
            (listOf("Nexus", "Antigravity", "Tailscale", "run_command") + dictTerms + projTerms).distinct()
        },
    )

    private var safetyPollJob: Job? = null
    private var lastAutoSpokenJobId: String? = null

    init {
        restClient.setTransportHeadersProvider { currentTransportExtraHeaders() }
        notificationPoster.ensureChannels()
        restorePersistedState()
        observeTsnetStatus()
        observeVoiceState()
        observeNotifications()
        observeWebSocket()
        observeNetworkRecovery()
        if (_uiState.value.activeTransport == BridgeTransportKind.STANDALONE) {
            tsnetGateway?.start()
        }
        if (_uiState.value.isConfigured) {
            connectAndSync()
        }
    }

    private fun observeTsnetStatus() {
        val gw = tsnetGateway ?: return
        viewModelScope.launch {
            var wasConnected = false
            gw.status.collect { snap ->
                _uiState.update { it.copy(tsnetStatus = snap) }
                if (snap.connected && !wasConnected && _uiState.value.activeTransport == BridgeTransportKind.STANDALONE && _uiState.value.isConfigured) {
                    connectAndSync()
                }
                wasConnected = snap.connected
            }
        }
    }

    private fun observeNotifications() {
        viewModelScope.launch {
            notificationStore.items.collect { list ->
                _uiState.update { it.copy(notifications = list) }
            }
        }
        viewModelScope.launch {
            notificationStore.preferences.collect { prefs ->
                _uiState.update { it.copy(notificationPreferences = prefs) }
            }
        }
    }

    private fun postNotificationIfNew(item: NexusNotificationItem) {
        val isNew = notificationStore.addIfNotDuplicate(item)
        val prefs = notificationStore.preferences.value
        if (isNew && prefs.isTypeEnabled(item.type)) {
            notificationPoster.post(item, prefs.hideSensitiveOnLockScreen)
        }
    }

    private fun currentTransportExtraHeaders(): Map<String, String> {
        val kind = _uiState.value.activeTransport
        val cfPair = credentialStore.readCfAccessHeadersFor(kind) ?: return emptyMap()
        return mapOf(
            "CF-Access-Client-Id" to cfPair.first,
            "CF-Access-Client-Secret" to cfPair.second,
        )
    }

    private fun observeVoiceState() {
        viewModelScope.launch {
            voiceController.state.collect { vState ->
                _uiState.update { it.copy(voiceState = vState) }
            }
        }
    }

    private fun syncVoiceWorkPhase() {
        val s = _uiState.value
        voiceController.syncBridgeWorkPhase(
            isSending = s.isSendingInstruction,
            activeJobStatus = s.activeConversationJob?.status,
            hasPendingApprovals = s.pendingApprovals.isNotEmpty(),
            recentlyCompleted = s.recentlyCompletedJobId != null,
            hasError = s.lastError != null,
        )
    }

    private fun restorePersistedState() {
        val saved = credentialStore.loadState()
        val hasToken = saved.hasToken && !credentialStore.readToken().isNullOrBlank()
        val configured = saved.serverUrl.isNotBlank() && hasToken
        val dict = dictionaryStore.load()
        val tpls = templateStore.load()
        _uiState.update {
            it.copy(
                serverUrl = saved.serverUrl,
                hasStoredToken = hasToken,
                isConfigured = configured,
                selectedProjectId = saved.selectedProjectId,
                activeConversationId = saved.activeConversationId,
                lastEventSeq = saved.lastEventSeq,
                instructionDraft = saved.pendingInstructionText,
                pendingClientRequestId = saved.pendingClientRequestId,
                voiceState = voiceController.state.value,
                dictionaryEntries = dict,
                templates = tpls,
                activeTransport = saved.activeTransport,
                standaloneProfile = saved.standaloneProfile,
                cloudflareProfile = saved.cloudflareProfile,
                tailscaleProfile = saved.tailscaleProfile,
            )
        }
    }

    private fun observeWebSocket() {
        viewModelScope.launch {
            wsManager.connectionState.collect { wsState ->
                _uiState.update { current ->
                    val err = when (wsState) {
                        WsConnectionState.AuthFailed -> BridgeFailure.AuthError(
                            "WebSocket rechazado: token inválido. Revísalo en Ajustes."
                        )
                        WsConnectionState.DeviceDenied -> BridgeFailure.AuthorizationError(
                            "WebSocket rechazado: este dispositivo no está autorizado en el servidor."
                        )
                        else -> current.lastError
                    }
                    current.copy(wsState = wsState, lastError = err)
                }
            }
        }

        viewModelScope.launch {
            wsManager.signals.collect { signal ->
                when (signal) {
                    is WsSignal.Ready -> {
                        _uiState.update {
                            it.copy(
                                pendingApprovals = signal.pendingApprovals,
                                lastError = null,
                            )
                        }
                        refreshAll()
                    }
                    is WsSignal.Event -> handleIncomingEvent(signal.event)
                }
            }
        }
    }

    private fun observeNetworkRecovery() {
        networkSnapshotFlow?.let { snapFlow ->
            viewModelScope.launch {
                var prevOnline = snapFlow.value.hasInternet
                snapFlow.collect { snap ->
                    _uiState.update { it.copy(isDeviceOnline = snap.hasInternet, networkSnapshot = snap) }
                    if (snap.hasInternet && !prevOnline && _uiState.value.isConfigured) {
                        _uiState.update { it.copy(infoBanner = "Cobertura recuperada. Sincronizando con Nexus IA Bridge…") }
                        if (_uiState.value.activeTransport == BridgeTransportKind.STANDALONE) {
                            tsnetGateway?.reconnect()
                        }
                        wsManager.onNetworkRestored()
                        refreshAll()
                    }
                    prevOnline = snap.hasInternet
                }
            }
            return
        }
        val flow = onlineFlow ?: return
        viewModelScope.launch {
            var previouslyOnline = flow.value
            flow.collect { online ->
                _uiState.update {
                    it.copy(
                        isDeviceOnline = online,
                        networkSnapshot = it.networkSnapshot.copy(hasInternet = online, hasValidatedInternet = online),
                    )
                }
                if (online && !previouslyOnline && _uiState.value.isConfigured) {
                    _uiState.update { it.copy(infoBanner = "Cobertura recuperada. Sincronizando con Nexus IA Bridge…") }
                    wsManager.onNetworkRestored()
                    refreshAll()
                }
                previouslyOnline = online
            }
        }
    }

    fun connectAndSync() {
        val url = _uiState.value.serverUrl
        val token = credentialStore.readToken()
        if (url.isBlank() || token.isNullOrBlank()) {
            _uiState.update {
                it.copy(
                    isConfigured = false,
                    lastError = BridgeFailure.ConfigurationError(
                        "Configura la dirección HTTPS de Nexus IA Bridge y tu token en Ajustes."
                    ),
                )
            }
            return
        }
        wsManager.connect(
            baseUrl = url,
            token = token,
            lastSeqProvider = { _uiState.value.lastEventSeq },
            activeConvProvider = { _uiState.value.activeConversationId },
            extraHeaders = currentTransportExtraHeaders(),
        )
        startSafetyPolling()
        refreshAll()
    }

    private fun startSafetyPolling() {
        safetyPollJob?.cancel()
        safetyPollJob = viewModelScope.launch {
            while (isActive) {
                val intervalMs = if (_uiState.value.activeJobs.isNotEmpty() || _uiState.value.pendingApprovals.isNotEmpty()) {
                    4000L
                } else {
                    15000L
                }
                delay(intervalMs)
                if (_uiState.value.isConfigured) {
                    syncStatusAndApprovalsSilently()
                }
            }
        }
    }

    private suspend fun syncStatusAndApprovalsSilently() {
        val (url, token) = currentCredentials() ?: return
        try {
            val status = restClient.getStatus(url, token)
            val approvals = if (status.pendingApprovalsCount > 0 || _uiState.value.pendingApprovals.isNotEmpty()) {
                restClient.getApprovals(url, token, pendingOnly = true)
            } else {
                emptyList()
            }
            val jobs = restClient.getJobs(url, token, limit = 50)
            val queue = runCatching { restClient.getQueue(url, token) }.getOrDefault(_uiState.value.queueState)
            val convId = _uiState.value.activeConversationId
            val hadActive = _uiState.value.activeConversationJob != null
            val hasActiveForConv = !convId.isNullOrBlank() && jobs.any {
                it.conversationId == convId && (it.isRunningNow || it.isQueued)
            }
            val latestTerminalJobForConv = if (!convId.isNullOrBlank()) {
                jobs.firstOrNull { it.conversationId == convId && !it.isActive }
            } else {
                null
            }
            val missingAssistantReply = latestTerminalJobForConv != null &&
                latestTerminalJobForConv.status == "completed" &&
                _uiState.value.messages.none { it.role == "assistant" && it.jobId == latestTerminalJobForConv.id }
            val staleBusyLabel = !hasActiveForConv && _uiState.value.liveActivityLabel.isNotBlank()

            _uiState.update {
                it.copy(
                    bridgeStatus = status,
                    pendingApprovals = approvals,
                    jobs = jobs,
                    queueState = queue,
                    liveActivityLabel = if (staleBusyLabel) "" else it.liveActivityLabel,
                    liveStreamingText = if (staleBusyLabel) "" else it.liveStreamingText,
                )
            }
            if (!convId.isNullOrBlank() && ((hadActive && !hasActiveForConv) || missingAssistantReply || staleBusyLabel)) {
                loadConversationHistory(convId)
            }
            syncVoiceWorkPhase()
        } catch (_: Exception) {
        }
    }

    fun refreshAll(forceProjectRescan: Boolean = true) {
        viewModelScope.launch {
            val (url, token) = currentCredentials() ?: return@launch
            _uiState.update { it.copy(isRefreshing = true) }
            try {
                val t0 = System.currentTimeMillis()
                val status = restClient.getStatus(url, token)
                val latency = (System.currentTimeMillis() - t0).coerceAtLeast(1L)
                val nowStamp = java.time.Instant.now().toString()
                val projects = restClient.getProjects(url, token, refresh = forceProjectRescan)
                val jobs = restClient.getJobs(url, token, limit = 50)
                val approvals = restClient.getApprovals(url, token, pendingOnly = true)
                val queue = runCatching { restClient.getQueue(url, token) }.getOrDefault(_uiState.value.queueState)
                val caps = runCatching { restClient.getCapabilities(url, token) }.getOrNull() ?: _uiState.value.capabilities

                val selectedProj = _uiState.value.selectedProjectId
                    ?.takeIf { id -> projects.any { it.id == id } }
                    ?: projects.firstOrNull { it.favorite }?.id
                    ?: projects.firstOrNull()?.id

                val convs = if (selectedProj != null) {
                    restClient.getConversations(
                        baseUrl = url,
                        token = token,
                        projectId = selectedProj,
                        includeArchived = _uiState.value.includeArchivedConversations,
                        favoriteOnly = _uiState.value.favoriteConversationsOnly,
                        query = _uiState.value.conversationSearchQuery.ifBlank { null },
                        searchMessages = _uiState.value.searchInsideMessages,
                    )
                } else {
                    emptyList()
                }

                val activeConv = _uiState.value.activeConversationId
                    ?.takeIf { id -> convs.any { it.id == id } }
                    ?: convs.firstOrNull()?.id

                credentialStore.saveSelection(selectedProj, activeConv)

                _uiState.update { current ->
                    val nextModel = current.selectedModel ?: caps?.defaultModel
                    val nextEffort = current.selectedReasoningEffort ?: caps?.defaultReasoningEffort
                    current.copy(
                        lastSuccessfulConnectionAt = nowStamp,
                        lastLatencyMs = latency,
                        bridgeStatus = status,
                        capabilities = caps,
                        selectedModel = nextModel,
                        selectedReasoningEffort = nextEffort,
                        projects = projects,
                        selectedProjectId = selectedProj,
                        conversations = convs,
                        activeConversationId = activeConv,
                        jobs = jobs,
                        queueState = queue,
                        pendingApprovals = approvals,
                        isRefreshing = false,
                        lastError = null,
                    )
                }
                if (activeConv != null) {
                    loadConversationHistory(activeConv)
                } else {
                    _uiState.update { it.copy(messages = emptyList(), liveStreamingText = "") }
                }
                syncVoiceWorkPhase()
            } catch (err: BridgeFailure) {
                _uiState.update { it.copy(isRefreshing = false, lastError = err) }
                syncVoiceWorkPhase()
            } catch (exc: Exception) {
                _uiState.update {
                    it.copy(
                        isRefreshing = false,
                        lastError = BridgeFailure.ExecutionError(exc.message ?: "Error sincronizando estado."),
                    )
                }
            }
        }
    }

    // --- Gestión avanzada de proyectos (Fase 7) ---

    fun selectProject(projectId: String) {
        viewModelScope.launch {
            val (url, token) = currentCredentials() ?: return@launch
            _uiState.update {
                it.copy(
                    selectedProjectId = projectId,
                    ambiguousProjectCandidates = emptyList(),
                    isRefreshing = true,
                    lastError = null,
                )
            }
            try {
                runCatching { restClient.updateProjectPreferences(url, token, projectId, markAccessed = true) }
                val convs = restClient.getConversations(
                    baseUrl = url,
                    token = token,
                    projectId = projectId,
                    includeArchived = _uiState.value.includeArchivedConversations,
                    favoriteOnly = _uiState.value.favoriteConversationsOnly,
                    query = _uiState.value.conversationSearchQuery.ifBlank { null },
                    searchMessages = _uiState.value.searchInsideMessages,
                )
                val nextConv = convs.firstOrNull()?.id
                credentialStore.saveSelection(projectId, nextConv)
                val refreshedProjects = runCatching { restClient.getProjects(url, token) }.getOrDefault(_uiState.value.projects)
                _uiState.update {
                    it.copy(
                        projects = refreshedProjects,
                        conversations = convs,
                        activeConversationId = nextConv,
                        messages = emptyList(),
                        liveStreamingText = "",
                        liveToolUpdates = emptyList(),
                        isRefreshing = false,
                    )
                }
                if (nextConv != null) {
                    loadConversationHistory(nextConv)
                    wsManager.updateSubscription(_uiState.value.lastEventSeq, nextConv)
                }
            } catch (err: BridgeFailure) {
                _uiState.update { it.copy(isRefreshing = false, lastError = err) }
            }
        }
    }

    fun updateProjectPreferences(projectId: String, alias: String? = null, favorite: Boolean? = null) {
        viewModelScope.launch {
            val (url, token) = currentCredentials() ?: return@launch
            try {
                val updated = restClient.updateProjectPreferences(url, token, projectId, alias = alias, favorite = favorite)
                _uiState.update { s ->
                    s.copy(
                        projects = s.projects.map { if (it.id == projectId) updated else it },
                        infoBanner = "Preferencias de proyecto actualizadas.",
                    )
                }
            } catch (err: BridgeFailure) {
                _uiState.update { it.copy(lastError = err) }
            }
        }
    }

    fun discoverAcpConversations(projectId: String) {
        viewModelScope.launch {
            val (url, token) = currentCredentials() ?: return@launch
            _uiState.update { it.copy(isRefreshing = true, lastError = null) }
            try {
                val res = restClient.discoverAcpConversations(url, token, projectId, importMissing = true)
                val convs = restClient.getConversations(
                    url,
                    token,
                    projectId = projectId,
                    includeArchived = _uiState.value.includeArchivedConversations,
                )
                _uiState.update {
                    it.copy(
                        conversations = convs,
                        isRefreshing = false,
                        infoBanner = if (res.supported) {
                            "Sesiones CLI/ACP detectadas: ${res.sessions.size} (importadas nuevas: ${res.importedCount})."
                        } else {
                            "Este backend no soporta descubrimiento automático de sesiones ACP."
                        },
                    )
                }
            } catch (err: BridgeFailure) {
                _uiState.update { it.copy(isRefreshing = false, lastError = err) }
            }
        }
    }

    // --- Explorador de proyectos de SOLO LECTURA y Git (Fase 7B) ---

    fun openProjectExplorer(projectId: String) {
        selectProject(projectId)
        viewModelScope.launch {
            val (url, token) = currentCredentials() ?: return@launch
            _uiState.update {
                it.copy(
                    explorer = ExplorerUiState(projectId = projectId, isLoading = true),
                    lastError = null,
                )
            }
            try {
                val tree = restClient.getProjectTree(url, token, projectId, path = "")
                val recent = runCatching { restClient.getProjectRecentFiles(url, token, projectId) }.getOrDefault(emptyList())
                val git = runCatching { restClient.getProjectGit(url, token, projectId) }.getOrNull()
                _uiState.update {
                    it.copy(
                        explorer = it.explorer.copy(
                            projectId = projectId,
                            isLoading = false,
                            tree = tree,
                            recentFiles = recent,
                            gitInfo = git,
                        )
                    )
                }
            } catch (err: BridgeFailure) {
                _uiState.update {
                    it.copy(
                        explorer = it.explorer.copy(isLoading = false),
                        lastError = err,
                    )
                }
            }
        }
    }

    fun browseExplorerPath(path: String) {
        val projectId = _uiState.value.explorer.projectId ?: _uiState.value.selectedProjectId ?: return
        viewModelScope.launch {
            val (url, token) = currentCredentials() ?: return@launch
            _uiState.update { it.copy(explorer = it.explorer.copy(isLoading = true, activeFile = null, activeFileBytes = null, activeDiff = null)) }
            try {
                val tree = restClient.getProjectTree(url, token, projectId, path = path)
                _uiState.update { it.copy(explorer = it.explorer.copy(isLoading = false, tree = tree)) }
            } catch (err: BridgeFailure) {
                _uiState.update { it.copy(explorer = it.explorer.copy(isLoading = false), lastError = err) }
            }
        }
    }

    fun openExplorerFile(path: String) {
        val projectId = _uiState.value.explorer.projectId ?: _uiState.value.selectedProjectId ?: return
        viewModelScope.launch {
            val (url, token) = currentCredentials() ?: return@launch
            _uiState.update {
                it.copy(
                    explorer = it.explorer.copy(
                        isLoading = true,
                        activeFile = null,
                        activeFileBytes = null,
                        activeDiff = null,
                        downloadStatusMessage = null,
                    )
                )
            }
            try {
                val file = restClient.getProjectFile(url, token, projectId, path)
                val rawBytes = if (file.contentKind == "image" || file.contentKind == "pdf") {
                    runCatching { restClient.downloadProjectFileBytes(url, token, projectId, path) }.getOrNull()
                } else {
                    null
                }
                _uiState.update {
                    it.copy(
                        explorer = it.explorer.copy(
                            isLoading = false,
                            activeFile = file,
                            activeFileBytes = rawBytes,
                        )
                    )
                }
            } catch (err: BridgeFailure) {
                _uiState.update { it.copy(explorer = it.explorer.copy(isLoading = false), lastError = err) }
            }
        }
    }

    fun closeExplorerFile() {
        _uiState.update {
            it.copy(
                explorer = it.explorer.copy(
                    activeFile = null,
                    activeFileBytes = null,
                    activeDiff = null,
                    downloadStatusMessage = null,
                )
            )
        }
    }

    fun openGitDiff(path: String?) {
        val projectId = _uiState.value.explorer.projectId ?: _uiState.value.selectedProjectId ?: return
        viewModelScope.launch {
            val (url, token) = currentCredentials() ?: return@launch
            _uiState.update { it.copy(explorer = it.explorer.copy(isLoading = true, activeFile = null, activeDiff = null)) }
            try {
                val diff = restClient.getProjectGitDiff(url, token, projectId, path = path)
                _uiState.update { it.copy(explorer = it.explorer.copy(isLoading = false, activeDiff = diff)) }
            } catch (err: BridgeFailure) {
                _uiState.update { it.copy(explorer = it.explorer.copy(isLoading = false), lastError = err) }
            }
        }
    }

    fun downloadExplorerFile(
        path: String,
        openOutputStream: () -> java.io.OutputStream?,
        destinationLabel: String,
    ) {
        val projectId = _uiState.value.explorer.projectId ?: _uiState.value.selectedProjectId ?: return
        viewModelScope.launch {
            val (url, token) = currentCredentials() ?: return@launch
            _uiState.update { it.copy(explorer = it.explorer.copy(isDownloading = true, downloadStatusMessage = null)) }
            try {
                val out = openOutputStream()
                    ?: throw BridgeFailure.ExecutionError("No se pudo crear el archivo local en Descargas.")
                val written = out.use { stream ->
                    restClient.downloadProjectFileToStream(url, token, projectId, path, stream)
                }
                val kb = (written / 1024L).coerceAtLeast(1L)
                val msg = "Descargado en $destinationLabel ($kb KB)."
                _uiState.update {
                    it.copy(
                        explorer = it.explorer.copy(isDownloading = false, downloadStatusMessage = msg),
                        infoBanner = msg,
                    )
                }
            } catch (err: BridgeFailure) {
                _uiState.update { it.copy(explorer = it.explorer.copy(isDownloading = false), lastError = err) }
            } catch (exc: Exception) {
                _uiState.update {
                    it.copy(
                        explorer = it.explorer.copy(isDownloading = false),
                        lastError = BridgeFailure.ExecutionError(exc.message ?: "Error al descargar archivo."),
                    )
                }
            }
        }
    }

    // --- Gestión avanzada de conversaciones (Fase 7) ---

    fun selectConversation(conversationId: String) {
        viewModelScope.launch {
            val projId = _uiState.value.selectedProjectId
            credentialStore.saveSelection(projId, conversationId)
            val conv = _uiState.value.conversations.firstOrNull { it.id == conversationId }
            _uiState.update {
                it.copy(
                    activeConversationId = conversationId,
                    selectedModel = conv?.model ?: it.selectedModel,
                    selectedMode = conv?.mode ?: it.selectedMode,
                    selectedReasoningEffort = conv?.reasoningEffort ?: it.selectedReasoningEffort,
                    liveStreamingText = "",
                    liveToolUpdates = emptyList(),
                    lastError = null,
                )
            }
            loadConversationHistory(conversationId)
            wsManager.updateSubscription(_uiState.value.lastEventSeq, conversationId)
        }
    }

    fun updateConversationFilters(
        includeArchived: Boolean = _uiState.value.includeArchivedConversations,
        favoriteOnly: Boolean = _uiState.value.favoriteConversationsOnly,
        query: String = _uiState.value.conversationSearchQuery,
        searchInMessages: Boolean = _uiState.value.searchInsideMessages,
    ) {
        _uiState.update {
            it.copy(
                includeArchivedConversations = includeArchived,
                favoriteConversationsOnly = favoriteOnly,
                conversationSearchQuery = query,
                searchInsideMessages = searchInMessages,
            )
        }
        viewModelScope.launch {
            val (url, token) = currentCredentials() ?: return@launch
            val projId = _uiState.value.selectedProjectId
            try {
                val convs = restClient.getConversations(
                    baseUrl = url,
                    token = token,
                    projectId = projId,
                    includeArchived = includeArchived,
                    favoriteOnly = favoriteOnly,
                    query = query.ifBlank { null },
                    searchMessages = searchInMessages,
                )
                val hits = if (searchInMessages && query.trim().length >= 2) {
                    runCatching { restClient.searchMessages(url, token, query.trim(), projectId = projId) }.getOrDefault(emptyList())
                } else {
                    emptyList()
                }
                _uiState.update { it.copy(conversations = convs, messageSearchResults = hits) }
            } catch (err: BridgeFailure) {
                _uiState.update { it.copy(lastError = err) }
            }
        }
    }

    fun createConversation(
        title: String? = null,
        model: String? = _uiState.value.selectedModel,
        mode: String? = _uiState.value.selectedMode,
        reasoningEffort: String? = _uiState.value.selectedReasoningEffort,
        onCreated: (() -> Unit)? = null,
    ) {
        viewModelScope.launch {
            val (url, token) = currentCredentials() ?: return@launch
            val projectId = _uiState.value.selectedProjectId
            if (projectId.isNullOrBlank()) {
                _uiState.update {
                    it.copy(lastError = BridgeFailure.ConfigurationError("Selecciona primero un proyecto autorizado."))
                }
                return@launch
            }
            _uiState.update { it.copy(isRefreshing = true, lastError = null) }
            try {
                val safeMode = if (mode == "plan") "plan" else "default"
                val created = restClient.createConversation(
                    baseUrl = url,
                    token = token,
                    projectId = projectId,
                    title = title?.trim()?.ifBlank { null },
                    model = model,
                    mode = safeMode,
                    reasoningEffort = reasoningEffort,
                )
                val convs = restClient.getConversations(
                    url,
                    token,
                    projectId = projectId,
                    includeArchived = _uiState.value.includeArchivedConversations,
                )
                credentialStore.saveSelection(projectId, created.id)
                _uiState.update {
                    it.copy(
                        conversations = convs,
                        activeConversationId = created.id,
                        messages = emptyList(),
                        liveStreamingText = "",
                        liveToolUpdates = emptyList(),
                        isRefreshing = false,
                        infoBanner = "Conversación creada en ${it.selectedProject?.displayName ?: projectId}.",
                    )
                }
                wsManager.updateSubscription(_uiState.value.lastEventSeq, created.id)
                onCreated?.invoke()
            } catch (err: BridgeFailure) {
                _uiState.update { it.copy(isRefreshing = false, lastError = err) }
            }
        }
    }

    fun updateConversation(
        conversationId: String,
        title: String? = null,
        favorite: Boolean? = null,
        archived: Boolean? = null,
        model: String? = null,
        mode: String? = null,
        reasoningEffort: String? = null,
    ) {
        viewModelScope.launch {
            val (url, token) = currentCredentials() ?: return@launch
            try {
                val updated = restClient.updateConversation(
                    baseUrl = url,
                    token = token,
                    conversationId = conversationId,
                    title = title,
                    favorite = favorite,
                    archived = archived,
                    model = model,
                    mode = mode,
                    reasoningEffort = reasoningEffort,
                )
                val projId = _uiState.value.selectedProjectId
                val convs = restClient.getConversations(
                    url,
                    token,
                    projectId = projId,
                    includeArchived = _uiState.value.includeArchivedConversations,
                    favoriteOnly = _uiState.value.favoriteConversationsOnly,
                )
                _uiState.update { s ->
                    s.copy(
                        conversations = convs,
                        activeConversationId = if (archived == true && s.activeConversationId == conversationId) {
                            convs.firstOrNull()?.id
                        } else {
                            s.activeConversationId
                        },
                        infoBanner = "Conversación actualizada (${updated.title}).",
                    )
                }
            } catch (err: BridgeFailure) {
                _uiState.update { it.copy(lastError = err) }
            }
        }
    }

    fun forkConversation(conversationId: String, title: String? = null, onForked: (() -> Unit)? = null) {
        viewModelScope.launch {
            val (url, token) = currentCredentials() ?: return@launch
            _uiState.update { it.copy(isRefreshing = true, lastError = null) }
            try {
                val forked = restClient.forkConversation(url, token, conversationId, title = title)
                val convs = restClient.getConversations(url, token, projectId = forked.projectId)
                credentialStore.saveSelection(forked.projectId, forked.id)
                _uiState.update {
                    it.copy(
                        conversations = convs,
                        activeConversationId = forked.id,
                        isRefreshing = false,
                        infoBanner = "Conversación bifurcada vía ACP: ${forked.title}",
                    )
                }
                loadConversationHistory(forked.id)
                wsManager.updateSubscription(_uiState.value.lastEventSeq, forked.id)
                onForked?.invoke()
            } catch (err: BridgeFailure) {
                _uiState.update { it.copy(isRefreshing = false, lastError = err) }
            }
        }
    }

    fun deleteConversationConfirmed(conversationId: String) {
        viewModelScope.launch {
            val (url, token) = currentCredentials() ?: return@launch
            try {
                val res = restClient.deleteConversation(url, token, conversationId)
                val projId = _uiState.value.selectedProjectId
                val convs = restClient.getConversations(
                    url,
                    token,
                    projectId = projId,
                    includeArchived = _uiState.value.includeArchivedConversations,
                )
                val nextActive = if (_uiState.value.activeConversationId == conversationId) {
                    convs.firstOrNull()?.id
                } else {
                    _uiState.value.activeConversationId
                }
                credentialStore.saveSelection(projId, nextActive)
                _uiState.update {
                    it.copy(
                        conversations = convs,
                        activeConversationId = nextActive,
                        messages = if (nextActive == null) emptyList() else it.messages,
                        infoBanner = res.scopeNotice.ifBlank { "Conversación eliminada de Nexus IA Bridge." },
                    )
                }
                if (nextActive != null && nextActive != conversationId) {
                    loadConversationHistory(nextActive)
                }
            } catch (err: BridgeFailure) {
                _uiState.update { it.copy(lastError = err) }
            }
        }
    }

    fun selectAgentConfig(model: String? = _uiState.value.selectedModel, mode: String = _uiState.value.selectedMode, reasoningEffort: String? = _uiState.value.selectedReasoningEffort) {
        val safeMode = if (mode == "plan") "plan" else "default"
        _uiState.update {
            it.copy(
                selectedModel = model,
                selectedMode = safeMode,
                selectedReasoningEffort = reasoningEffort,
            )
        }
        val activeId = _uiState.value.activeConversationId
        if (!activeId.isNullOrBlank() && _uiState.value.isConfigured) {
            updateConversation(activeId, model = model, mode = safeMode, reasoningEffort = reasoningEffort)
        }
    }

    private suspend fun loadConversationHistory(conversationId: String) {
        val (url, token) = currentCredentials() ?: return
        try {
            val hist = restClient.getConversationHistory(url, token, conversationId)
            if (_uiState.value.lastEventSeq == 0L && hist.latestEventSeq > 0L) {
                advanceEventSeq(hist.latestEventSeq)
            }
            _uiState.update { current ->
                val mergedApprovals = LinkedHashMap<String, ApprovalDto>()
                current.pendingApprovals.filter { it.status == "pending" }.forEach { mergedApprovals[it.id] = it }
                hist.pendingApprovals.filter { it.status == "pending" }.forEach { mergedApprovals[it.id] = it }
                current.copy(
                    messages = hist.messages,
                    pendingApprovals = mergedApprovals.values.toList(),
                )
            }
        } catch (err: BridgeFailure) {
            _uiState.update { it.copy(lastError = err) }
        }
    }

    fun onInstructionDraftChanged(newText: String) {
        _uiState.update { current ->
            val resetReqId = if (current.pendingClientRequestId != null && newText != current.instructionDraft) {
                null
            } else {
                current.pendingClientRequestId
            }
            if (resetReqId == null) {
                credentialStore.clearPendingInstruction()
            }
            val nextSource = if (newText.isBlank()) "text" else current.instructionInputSource
            current.copy(
                instructionDraft = newText,
                instructionInputSource = nextSource,
                pendingClientRequestId = resetReqId,
                pendingDictionarySuggestion = if (newText.isBlank()) null else current.pendingDictionarySuggestion,
            )
        }
    }

    fun addChatImageAttachment(filename: String, mimeType: String, rawBytes: ByteArray) {
        if (rawBytes.isEmpty()) return
        if (rawBytes.size > 6 * 1024 * 1024) {
            _uiState.update {
                it.copy(infoBanner = "La imagen supera el límite máximo de 6 MB.")
            }
            return
        }
        val current = _uiState.value.pendingAttachments
        if (current.size >= 3) {
            _uiState.update {
                it.copy(infoBanner = "Puedes adjuntar hasta 3 imágenes por mensaje.")
            }
            return
        }
        val b64 = Base64.encodeToString(rawBytes, Base64.NO_WRAP)
        val item = PendingChatImage(
            id = UUID.randomUUID().toString(),
            filename = filename.ifBlank { "captura.jpg" },
            mimeType = mimeType,
            dataBase64 = b64,
            previewBytes = rawBytes,
        )
        _uiState.update { it.copy(pendingAttachments = it.pendingAttachments + item) }
    }

    fun removeChatImageAttachment(attachmentId: String) {
        _uiState.update {
            it.copy(pendingAttachments = it.pendingAttachments.filterNot { att -> att.id == attachmentId })
        }
    }

    fun sendInstruction(
        inputSourceOverride: String? = null,
        enqueueIfBusy: Boolean = false,
        onSent: (() -> Unit)? = null,
    ) {
        viewModelScope.launch {
            val (url, token) = currentCredentials() ?: return@launch
            val pendingAtts = _uiState.value.pendingAttachments
            val rawText = _uiState.value.instructionDraft.trim()
            val text = when {
                rawText.isNotBlank() -> rawText
                pendingAtts.isNotEmpty() -> "Analiza la imagen adjunta."
                else -> return@launch
            }
            val effectiveSource = inputSourceOverride ?: _uiState.value.instructionInputSource

            var convId = _uiState.value.activeConversationId
            if (convId.isNullOrBlank()) {
                val projectId = _uiState.value.selectedProjectId
                if (projectId.isNullOrBlank()) {
                    _uiState.update {
                        it.copy(lastError = BridgeFailure.ConfigurationError("Selecciona un proyecto antes de enviar."))
                    }
                    syncVoiceWorkPhase()
                    return@launch
                }
                try {
                    val created = restClient.createConversation(
                        url,
                        token,
                        projectId,
                        model = _uiState.value.selectedModel,
                        mode = _uiState.value.selectedMode,
                        reasoningEffort = _uiState.value.selectedReasoningEffort,
                    )
                    convId = created.id
                    val convs = restClient.getConversations(url, token, projectId)
                    credentialStore.saveSelection(projectId, created.id)
                    _uiState.update { it.copy(conversations = convs, activeConversationId = created.id) }
                    wsManager.updateSubscription(_uiState.value.lastEventSeq, created.id)
                } catch (err: BridgeFailure) {
                    _uiState.update { it.copy(lastError = err) }
                    syncVoiceWorkPhase()
                    return@launch
                }
            }

            val requestId = _uiState.value.pendingClientRequestId ?: UUID.randomUUID().toString()
            credentialStore.savePendingInstruction(text, requestId)

            _uiState.update {
                it.copy(
                    isSendingInstruction = true,
                    pendingClientRequestId = requestId,
                    recentlyCompletedJobId = null,
                    lastError = null,
                )
            }
            syncVoiceWorkPhase()

            try {
                val accepted = restClient.sendInstruction(
                    baseUrl = url,
                    token = token,
                    conversationId = convId,
                    text = text,
                    clientRequestId = requestId,
                    inputSource = effectiveSource,
                    model = _uiState.value.selectedModel,
                    mode = _uiState.value.selectedMode,
                    reasoningEffort = _uiState.value.selectedReasoningEffort,
                    enqueueIfBusy = enqueueIfBusy,
                    attachments = pendingAtts.map {
                        ImageAttachmentDto(
                            filename = it.filename,
                            mimeType = it.mimeType,
                            dataBase64 = it.dataBase64,
                        )
                    },
                )
                credentialStore.clearPendingInstruction()
                voiceController.clearRecognizedState()
                val jobs = restClient.getJobs(url, token, limit = 50)
                val queue = runCatching { restClient.getQueue(url, token) }.getOrDefault(_uiState.value.queueState)
                _uiState.update {
                    it.copy(
                        isSendingInstruction = false,
                        instructionDraft = "",
                        instructionInputSource = "text",
                        pendingAttachments = emptyList(),
                        pendingClientRequestId = null,
                        pendingDictionarySuggestion = null,
                        liveStreamingText = if (accepted.queued) it.liveStreamingText else "",
                        liveToolUpdates = if (accepted.queued) it.liveToolUpdates else emptyList(),
                        liveActivityLabel = when {
                            accepted.deduplicated -> "Solicitud ya registrada (sin duplicar)"
                            accepted.queued -> "Añadido a la cola (#${accepted.job.queuePosition ?: queue.queuedJobs.size})"
                            else -> "En cola…"
                        },
                        jobs = jobs,
                        queueState = queue,
                        infoBanner = when {
                            accepted.deduplicated -> "Instrucción ya enviada anteriormente: recuperado trabajo existente sin duplicar."
                            accepted.queued -> "Trabajo añadido a la cola persistente (posición #${accepted.job.queuePosition ?: queue.queuedJobs.size})."
                            else -> null
                        },
                    )
                }
                syncVoiceWorkPhase()
                loadConversationHistory(convId)
                onSent?.invoke()
            } catch (err: BridgeFailure) {
                _uiState.update { it.copy(isSendingInstruction = false, lastError = err) }
                syncVoiceWorkPhase()
            }
        }
    }

    // --- Cola, concurrencia y recuperación segura (Fase 7) ---

    fun moveQueuedJob(jobId: String, moveUp: Boolean) {
        viewModelScope.launch {
            val (url, token) = currentCredentials() ?: return@launch
            val current = _uiState.value.queuedJobs.map { it.id }.toMutableList()
            val idx = current.indexOf(jobId)
            if (idx < 0) return@launch
            val targetIdx = if (moveUp) idx - 1 else idx + 1
            if (targetIdx !in current.indices) return@launch
            val tmp = current[targetIdx]
            current[targetIdx] = current[idx]
            current[idx] = tmp
            try {
                val updated = restClient.reorderQueue(url, token, current)
                val jobs = restClient.getJobs(url, token, limit = 50)
                _uiState.update { it.copy(queueState = updated, jobs = jobs, infoBanner = "Orden de cola actualizado.") }
            } catch (err: BridgeFailure) {
                _uiState.update { it.copy(lastError = err) }
            }
        }
    }

    fun updateMaxConcurrentJobs(limit: Int) {
        viewModelScope.launch {
            val (url, token) = currentCredentials() ?: return@launch
            try {
                val updated = restClient.updateConcurrency(url, token, limit.coerceIn(1, 4))
                _uiState.update {
                    it.copy(
                        queueState = updated,
                        infoBanner = "Concurrencia máxima ajustada a ${updated.maxConcurrentJobs} proyectos independientes.",
                    )
                }
            } catch (err: BridgeFailure) {
                _uiState.update { it.copy(lastError = err) }
            }
        }
    }

    fun acknowledgeJobRecovery(jobId: String, resumeIfPaused: Boolean = false) {
        viewModelScope.launch {
            val (url, token) = currentCredentials() ?: return@launch
            try {
                restClient.acknowledgeJobRecovery(url, token, jobId, resumeIfPaused = resumeIfPaused)
                val jobs = restClient.getJobs(url, token, limit = 50)
                val queue = runCatching { restClient.getQueue(url, token) }.getOrDefault(_uiState.value.queueState)
                _uiState.update {
                    it.copy(
                        jobs = jobs,
                        queueState = queue,
                        infoBanner = if (resumeIfPaused) "Trabajo reanudado en la cola." else "Incidencia marcada como revisada.",
                    )
                }
            } catch (err: BridgeFailure) {
                _uiState.update { it.copy(lastError = err) }
            }
        }
    }

    fun decideApproval(approvalId: String, allowOnce: Boolean) {
        viewModelScope.launch {
            val (url, token) = currentCredentials() ?: return@launch
            try {
                restClient.decideApproval(url, token, approvalId, allowOnce = allowOnce)
                _uiState.update { current ->
                    current.copy(
                        pendingApprovals = current.pendingApprovals.filterNot { it.id == approvalId },
                        infoBanner = if (allowOnce) "Operación autorizada (1 vez)." else "Operación rechazada.",
                        lastError = null,
                    )
                }
                syncVoiceWorkPhase()
            } catch (err: BridgeFailure) {
                _uiState.update { it.copy(lastError = err) }
                syncVoiceWorkPhase()
            }
        }
    }

    fun cancelJob(jobId: String) {
        viewModelScope.launch {
            val (url, token) = currentCredentials() ?: return@launch
            try {
                restClient.cancelJob(url, token, jobId)
                val jobs = restClient.getJobs(url, token, limit = 50)
                val queue = runCatching { restClient.getQueue(url, token) }.getOrDefault(_uiState.value.queueState)
                _uiState.update {
                    it.copy(
                        liveActivityLabel = "Solicitando cancelación…",
                        infoBanner = "Cancelación solicitada.",
                        jobs = jobs,
                        queueState = queue,
                        lastError = null,
                    )
                }
                syncVoiceWorkPhase()
            } catch (err: BridgeFailure) {
                _uiState.update { it.copy(lastError = err) }
                syncVoiceWorkPhase()
            }
        }
    }

    // --- Comandos de voz internos ("Nexus, ...") (Fase 7) ---

    fun handleAppVoiceCommand(command: AppVoiceCommand) {
        when (command) {
            is AppVoiceCommand.SelectProject -> {
                val queryNorm = VoiceCommandParser.normalize(command.query)
                val dictMatches = _uiState.value.dictionaryEntries.filter {
                    VoiceCommandParser.normalize(it.spokenTerm) == queryNorm && !it.projectId.isNullOrBlank()
                }
                val candidates = _uiState.value.projects.filter { p ->
                    val idMatch = VoiceCommandParser.normalize(p.id).contains(queryNorm)
                    val nameMatch = VoiceCommandParser.normalize(p.name).contains(queryNorm)
                    val aliasMatch = p.alias.isNotBlank() && VoiceCommandParser.normalize(p.alias).contains(queryNorm)
                    val dictProjectMatch = dictMatches.any { it.projectId == p.id }
                    idMatch || nameMatch || aliasMatch || dictProjectMatch
                }
                when (candidates.size) {
                    0 -> {
                        val msg = "No encontré ningún proyecto autorizado que coincida con «${command.query}»."
                        _uiState.update { it.copy(infoBanner = msg, ambiguousProjectCandidates = emptyList()) }
                    }
                    1 -> {
                        val target = candidates.first()
                        selectProject(target.id)
                        _uiState.update {
                            it.copy(
                                infoBanner = "Proyecto seleccionado por voz: ${target.displayName}.",
                                ambiguousProjectCandidates = emptyList(),
                            )
                        }
                    }
                    else -> {
                        _uiState.update {
                            it.copy(
                                ambiguousProjectCandidates = candidates,
                                infoBanner = "Hay ${candidates.size} proyectos parecidos a «${command.query}». Confirma cuál deseas abrir.",
                            )
                        }
                    }
                }
            }
            AppVoiceCommand.OpenLastConversation -> {
                val latest = _uiState.value.conversations.firstOrNull()
                if (latest != null) {
                    selectConversation(latest.id)
                    _uiState.update {
                        it.copy(
                            pendingNavigationRoute = "conversation",
                            infoBanner = "Abriendo última conversación: ${latest.title}.",
                        )
                    }
                } else {
                    _uiState.update { it.copy(infoBanner = "No hay conversaciones recientes en este proyecto.") }
                }
            }
            is AppVoiceCommand.CreateNewConversation -> {
                createConversation(title = command.title, onCreated = {
                    _uiState.update { it.copy(pendingNavigationRoute = "conversation") }
                })
            }
            AppVoiceCommand.ListActiveJobs -> {
                val running = _uiState.value.runningJobs.size
                val queued = _uiState.value.queuedJobs.size
                val approvals = _uiState.value.pendingApprovals.size
                val summary = "Trabajos activos: $running en ejecución, $queued en cola y $approvals autorizaciones pendientes."
                _uiState.update {
                    it.copy(
                        infoBanner = summary,
                        pendingNavigationRoute = "activity",
                    )
                }
                voiceController.speakResponseIfAutoEnabled(summary, messageId = -2L)
            }
            AppVoiceCommand.ReadLastResponse -> {
                val last = _uiState.value.messages.lastOrNull { it.role == "assistant" }
                if (last != null) {
                    voiceController.speakMessage(last.content, last.id)
                } else {
                    _uiState.update { it.copy(infoBanner = "Aún no hay ninguna respuesta del asistente para leer.") }
                }
            }
            AppVoiceCommand.ShowPendingApprovals -> {
                _uiState.update {
                    it.copy(
                        pendingNavigationRoute = "activity",
                        infoBanner = "Autorizaciones pendientes: ${it.pendingApprovals.size}. Confirma manualmente en pantalla.",
                    )
                }
            }
            AppVoiceCommand.OpenNotifications -> {
                _uiState.update { it.copy(pendingNavigationRoute = "notifications") }
            }
            AppVoiceCommand.ReadNotifications -> {
                val unread = _uiState.value.notifications.filter { !it.read }
                val summary = if (unread.isEmpty()) {
                    "No tienes notificaciones pendientes."
                } else {
                    "Tienes ${unread.size} notificaciones sin leer. La más reciente: ${unread.first().title}. ${unread.first().body}"
                }
                _uiState.update { it.copy(infoBanner = summary) }
                voiceController.speakMessage(summary)
            }
            AppVoiceCommand.OpenSettings -> {
                _uiState.update {
                    it.copy(
                        pendingNavigationRoute = "settings",
                        infoBanner = "Abriendo Configuración.",
                    )
                }
            }
            is AppVoiceCommand.RequiresManualConfirmation -> {
                _uiState.update {
                    it.copy(
                        pendingNavigationRoute = "activity",
                        infoBanner = command.actionSummaryEs,
                    )
                }
            }
        }
    }

    fun consumePendingNavigation() {
        _uiState.update { it.copy(pendingNavigationRoute = null) }
    }

    fun dismissAmbiguousProjects() {
        _uiState.update { it.copy(ambiguousProjectCandidates = emptyList()) }
    }

    // --- Diccionario personal de voz (Fase 7) ---

    fun applyDictionarySuggestion() {
        val suggestion = _uiState.value.pendingDictionarySuggestion ?: return
        _uiState.update {
            it.copy(
                instructionDraft = suggestion.suggestedText,
                pendingDictionarySuggestion = null,
                infoBanner = "Sugerencia del diccionario aplicada. Revisa antes de enviar.",
            )
        }
    }

    fun dismissDictionarySuggestion() {
        _uiState.update { it.copy(pendingDictionarySuggestion = null) }
    }

    fun addDictionaryEntry(spoken: String, canonical: String, projectId: String? = null) {
        val s = spoken.trim()
        val c = canonical.trim()
        if (s.isEmpty() || c.isEmpty()) return
        val updated = _uiState.value.dictionaryEntries + VoiceDictionaryEntry(
            spokenTerm = s,
            canonicalTerm = c,
            projectId = projectId?.ifBlank { null },
        )
        dictionaryStore.save(updated)
        _uiState.update { it.copy(dictionaryEntries = updated) }
    }

    fun updateDictionaryEntry(entry: VoiceDictionaryEntry) {
        val updated = _uiState.value.dictionaryEntries.map { if (it.id == entry.id) entry else it }
        dictionaryStore.save(updated)
        _uiState.update { it.copy(dictionaryEntries = updated) }
    }

    fun deleteDictionaryEntry(id: String) {
        val updated = _uiState.value.dictionaryEntries.filterNot { it.id == id }
        dictionaryStore.save(updated)
        _uiState.update { it.copy(dictionaryEntries = updated) }
    }

    // --- Biblioteca local de plantillas de instrucciones (Fase 7) ---

    fun applyTemplateToDraft(template: InstructionTemplate) {
        // Siempre se muestra en el borrador editable antes de enviar, nunca auto-ejecuta
        _uiState.update {
            it.copy(
                instructionDraft = template.prompt,
                instructionInputSource = "text",
                pendingClientRequestId = null,
                infoBanner = "Plantilla «${template.title}» cargada. Revísala antes de enviar.",
            )
        }
        credentialStore.clearPendingInstruction()
    }

    fun addTemplate(title: String, prompt: String, favorite: Boolean = false) {
        val t = title.trim()
        val p = prompt.trim()
        if (t.isEmpty() || p.isEmpty()) return
        val updated = _uiState.value.templates + InstructionTemplate(title = t, prompt = p, favorite = favorite)
        templateStore.save(updated)
        _uiState.update { it.copy(templates = updated) }
    }

    fun updateTemplate(template: InstructionTemplate) {
        val updated = _uiState.value.templates.map { if (it.id == template.id) template else it }
        templateStore.save(updated)
        _uiState.update { it.copy(templates = updated) }
    }

    fun deleteTemplate(id: String) {
        val updated = _uiState.value.templates.filterNot { it.id == id }
        templateStore.save(updated)
        _uiState.update { it.copy(templates = updated) }
    }

    fun toggleTemplateFavorite(id: String) {
        val updated = _uiState.value.templates.map {
            if (it.id == id) it.copy(favorite = !it.favorite) else it
        }
        templateStore.save(updated)
        _uiState.update { it.copy(templates = updated) }
    }

    // --- Ajustes, credenciales y voz ---

    fun saveAndTestSettings(rawUrl: String, rawToken: String) {
        viewModelScope.launch {
            val normalizedResult = ServerUrlValidator.normalizeHttpsUrl(rawUrl)
            val normalizedUrl = normalizedResult.getOrElse { exc ->
                val err = BridgeFailure.ConfigurationError(exc.message ?: "URL HTTPS inválida.")
                _uiState.update { it.copy(lastError = err, settingsFeedback = err.userMessage) }
                return@launch
            }

            val tokenToUse = rawToken.trim().ifBlank { credentialStore.readToken().orEmpty() }
            if (tokenToUse.length < 24) {
                val err = BridgeFailure.ConfigurationError(
                    "Introduce un token válido de Nexus IA Bridge (mínimo 24 caracteres)."
                )
                _uiState.update { it.copy(lastError = err, settingsFeedback = err.userMessage) }
                return@launch
            }

            _uiState.update { it.copy(isTestingConnection = true, lastError = null, settingsFeedback = null) }
            try {
                val status = restClient.getStatus(normalizedUrl, tokenToUse)
                credentialStore.saveServerAndToken(normalizedUrl, rawToken.trim().ifBlank { null })
                _uiState.update {
                    it.copy(
                        serverUrl = normalizedUrl,
                        hasStoredToken = true,
                        isConfigured = true,
                        bridgeStatus = status,
                        isTestingConnection = false,
                        settingsFeedback = "Conexión HTTPS verificada (${status.service} v${status.version}).",
                        lastError = null,
                    )
                }
                connectAndSync()
            } catch (err: BridgeFailure) {
                _uiState.update {
                    it.copy(
                        isTestingConnection = false,
                        lastError = err,
                        settingsFeedback = "${err.userTitle}: ${err.userMessage}",
                    )
                }
            }
        }
    }

    fun testExistingConnection() {
        val url = _uiState.value.serverUrl
        val token = credentialStore.readToken().orEmpty()
        saveAndTestSettings(url, token)
    }

    fun clearCredentials() {
        safetyPollJob?.cancel()
        wsManager.disconnect()
        voiceController.cancelListening()
        voiceController.stopSpeaking()
        credentialStore.clearAllCredentials()
        _uiState.value = NexusUiState(
            isDeviceOnline = _uiState.value.isDeviceOnline,
            networkSnapshot = _uiState.value.networkSnapshot,
            voiceState = voiceController.state.value,
            dictionaryEntries = _uiState.value.dictionaryEntries,
            templates = _uiState.value.templates,
            settingsFeedback = "Credenciales y clave de Android Keystore eliminadas.",
        )
    }

    fun dismissInfoBanner() {
        _uiState.update { it.copy(infoBanner = null) }
    }

    fun dismissError() {
        _uiState.update { it.copy(lastError = null) }
        syncVoiceWorkPhase()
    }

    fun updateMicPermission(granted: Boolean, deniedMessage: String? = null) {
        voiceController.updateMicPermission(granted, deniedMessage)
    }

    fun startVoiceInput(isMicTest: Boolean = false) {
        voiceController.startVoiceInput(isMicTest = isMicTest)
    }

    fun stopVoiceListening() {
        voiceController.stopListening()
    }

    fun cancelVoiceListening() {
        voiceController.cancelListening()
    }

    fun repeatLastVoiceInstruction() {
        val repeated = voiceController.repeatLastInstruction()
        if (repeated == null) {
            _uiState.update { it.copy(infoBanner = "Aún no hay ninguna instrucción de voz previa para repetir.") }
        }
    }

    fun discardRecognizedVoice() {
        voiceController.clearRecognizedState()
        _uiState.update {
            it.copy(
                instructionDraft = "",
                instructionInputSource = "text",
                pendingClientRequestId = null,
                pendingDictionarySuggestion = null,
            )
        }
        credentialStore.clearPendingInstruction()
        syncVoiceWorkPhase()
    }

    fun speakMessage(text: String, messageId: Long? = null) {
        voiceController.speakMessage(text, messageId)
    }

    fun stopSpeaking() {
        voiceController.stopSpeaking()
    }

    fun testTts() {
        voiceController.testTextToSpeech()
    }

    fun updateVoiceSettings(transform: (VoiceSettings) -> VoiceSettings) {
        voiceController.updateSettings(transform)
    }

    fun dismissVoiceError() {
        voiceController.dismissVoiceError()
    }

    fun onAppBackgrounded() {
        voiceController.onAppBackgrounded()
    }

    private fun handleIncomingEvent(ev: BridgeEventDto) {
        advanceEventSeq(ev.seq)
        NotificationEventMapper.fromBridgeEvent(
            ev = ev,
            projectNameLookup = { pid ->
                _uiState.value.projects.firstOrNull { it.id == pid }?.displayName ?: (pid ?: "")
            },
        )?.let { postNotificationIfNew(it) }

        when (ev.eventType) {
            "approval_requested" -> {
                val approvalEl = ev.payload["approval"]
                if (approvalEl != null) {
                    val approval = runCatching { json.decodeFromJsonElement<ApprovalDto>(approvalEl) }.getOrNull()
                    if (approval != null) {
                        _uiState.update { current ->
                            val updated = current.pendingApprovals.filterNot { it.id == approval.id } + approval
                            current.copy(
                                pendingApprovals = updated,
                                liveActivityLabel = "Esperando autorización: ${approval.toolName}",
                            )
                        }
                    }
                }
            }
            "approval_resolved" -> {
                val approvalEl = ev.payload["approval"]
                val id = approvalEl?.jsonObject?.get("id")?.jsonPrimitive?.contentOrNull
                if (id != null) {
                    _uiState.update { current ->
                        current.copy(pendingApprovals = current.pendingApprovals.filterNot { it.id == id })
                    }
                }
            }
            "job_queued", "job_started" -> {
                if (ev.eventType == "job_started" && ev.conversationId == _uiState.value.activeConversationId) {
                    _uiState.update {
                        it.copy(
                            liveStreamingText = "",
                            liveToolUpdates = emptyList(),
                            liveActivityLabel = "Ejecutando en Antigravity…",
                        )
                    }
                }
                viewModelScope.launch { syncStatusAndApprovalsSilently() }
            }
            "text_delta" -> {
                if (ev.conversationId == _uiState.value.activeConversationId) {
                    val delta = ev.payload["text"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    if (delta.isNotEmpty()) {
                        _uiState.update {
                            it.copy(
                                liveStreamingText = it.liveStreamingText + delta,
                                liveActivityLabel = "Recibiendo respuesta…",
                            )
                        }
                    }
                }
            }
            "thought_delta" -> {
                if (ev.conversationId == _uiState.value.activeConversationId) {
                    _uiState.update { it.copy(liveActivityLabel = "Antigravity está razonando…") }
                }
            }
            "tool_update" -> {
                if (ev.conversationId == _uiState.value.activeConversationId) {
                    val name = ev.payload["tool_name"]?.jsonPrimitive?.contentOrNull ?: "herramienta"
                    val title = ev.payload["title"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    val status = ev.payload["status"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    val line = "$name: $title [$status]".trim()
                    _uiState.update {
                        it.copy(
                            liveActivityLabel = "Ejecutando $name…",
                            liveToolUpdates = (it.liveToolUpdates + line).takeLast(12),
                        )
                    }
                }
            }
            "job_cancelling" -> {
                if (ev.conversationId == _uiState.value.activeConversationId) {
                    _uiState.update { it.copy(liveActivityLabel = "Cancelando trabajo…") }
                }
            }
            "job_completed", "job_cancelled", "job_failed" -> {
                val convId = _uiState.value.activeConversationId
                val completedId = if (ev.eventType == "job_completed") ev.jobId else null
                _uiState.update {
                    it.copy(
                        liveStreamingText = "",
                        liveActivityLabel = "",
                        recentlyCompletedJobId = completedId,
                    )
                }
                viewModelScope.launch {
                    syncStatusAndApprovalsSilently()
                    if (!convId.isNullOrBlank()) {
                        loadConversationHistory(convId)
                    }
                    syncVoiceWorkPhase()
                    if (completedId != null && completedId != lastAutoSpokenJobId &&
                        ev.conversationId == _uiState.value.activeConversationId
                    ) {
                        val lastAssistant = _uiState.value.messages
                            .lastOrNull { it.role == "assistant" && (it.jobId == completedId || it.jobId == null) }
                        if (lastAssistant != null && lastAssistant.content.isNotBlank()) {
                            lastAutoSpokenJobId = completedId
                            voiceController.speakResponseIfAutoEnabled(lastAssistant.content, lastAssistant.id)
                        }
                    }
                }
            }
        }
        syncVoiceWorkPhase()
    }

    private fun advanceEventSeq(seq: Long) {
        if (seq > _uiState.value.lastEventSeq) {
            credentialStore.saveLastEventSeq(seq)
            _uiState.update { it.copy(lastEventSeq = seq) }
        }
    }

    private fun currentCredentials(): Pair<String, String>? {
        val url = _uiState.value.serverUrl
        val token = credentialStore.readToken()
        if (url.isBlank() || token.isNullOrBlank()) {
            _uiState.update {
                it.copy(
                    isConfigured = false,
                    lastError = BridgeFailure.ConfigurationError("Configura el servidor HTTPS y el token primero."),
                )
            }
            return null
        }
        return url to token
    }

    // --- Continuidad bidireccional Desktop <-> Nexus IA (Fase 8) ---

    fun openProjectSummary(projectId: String) {
        selectProject(projectId)
        _uiState.update {
            it.copy(
                continuity = it.continuity.copy(
                    projectId = projectId,
                    isLoading = true,
                    showActivationPreviewDialog = false,
                    pendingActivityOverrideInstruction = null,
                )
            )
        }
        loadProjectContinuity(projectId)
    }

    fun loadProjectContinuity(projectId: String? = null) {
        val pid = projectId ?: _uiState.value.continuity.projectId ?: _uiState.value.selectedProjectId ?: return
        viewModelScope.launch {
            val (url, token) = currentCredentials() ?: return@launch
            _uiState.update { it.copy(continuity = it.continuity.copy(projectId = pid, isLoading = true)) }
            try {
                val summary = restClient.getProjectContinuity(url, token, pid)
                _uiState.update {
                    it.copy(
                        continuity = it.continuity.copy(
                            projectId = pid,
                            isLoading = false,
                            summary = summary,
                        ),
                        lastError = null,
                    )
                }
            } catch (err: BridgeFailure) {
                _uiState.update {
                    it.copy(
                        continuity = it.continuity.copy(isLoading = false),
                        lastError = err,
                    )
                }
            }
        }
    }

    fun requestContinuityActivationPreview(projectId: String, installWorkspaceHook: Boolean = true) {
        viewModelScope.launch {
            val (url, token) = currentCredentials() ?: return@launch
            _uiState.update { it.copy(continuity = it.continuity.copy(isMutating = true)) }
            try {
                val preview = restClient.previewProjectContinuity(url, token, projectId, installWorkspaceHook)
                _uiState.update {
                    it.copy(
                        continuity = it.continuity.copy(
                            isMutating = false,
                            activationPreview = preview,
                            showActivationPreviewDialog = true,
                        ),
                    )
                }
            } catch (err: BridgeFailure) {
                _uiState.update {
                    it.copy(continuity = it.continuity.copy(isMutating = false), lastError = err)
                }
            }
        }
    }

    fun dismissActivationPreview() {
        _uiState.update {
            it.copy(continuity = it.continuity.copy(showActivationPreviewDialog = false))
        }
    }

    fun confirmActivateContinuity(projectId: String, installWorkspaceHook: Boolean = true) {
        viewModelScope.launch {
            val (url, token) = currentCredentials() ?: return@launch
            _uiState.update {
                it.copy(
                    continuity = it.continuity.copy(
                        isMutating = true,
                        showActivationPreviewDialog = false,
                    )
                )
            }
            try {
                val res = restClient.activateProjectContinuity(url, token, projectId, installWorkspaceHook)
                val summary = restClient.getProjectContinuity(url, token, projectId)
                _uiState.update {
                    it.copy(
                        continuity = it.continuity.copy(
                            isMutating = false,
                            summary = summary,
                            activationPreview = null,
                        ),
                        infoBanner = "Continuidad activada (creados: ${res.createdFiles.size}, preservados: ${res.preservedFiles.size}).",
                        lastError = null,
                    )
                }
                refreshAll()
            } catch (err: BridgeFailure) {
                _uiState.update {
                    it.copy(continuity = it.continuity.copy(isMutating = false), lastError = err)
                }
            }
        }
    }

    fun deactivateProjectContinuity(projectId: String, restoreBackup: Boolean = true) {
        viewModelScope.launch {
            val (url, token) = currentCredentials() ?: return@launch
            _uiState.update { it.copy(continuity = it.continuity.copy(isMutating = true)) }
            try {
                restClient.deactivateProjectContinuity(url, token, projectId, restoreBackup = restoreBackup)
                val summary = restClient.getProjectContinuity(url, token, projectId)
                _uiState.update {
                    it.copy(
                        continuity = it.continuity.copy(isMutating = false, summary = summary),
                        infoBanner = "Continuidad desactivada y configuración previa restaurada.",
                        lastError = null,
                    )
                }
                refreshAll()
            } catch (err: BridgeFailure) {
                _uiState.update {
                    it.copy(continuity = it.continuity.copy(isMutating = false), lastError = err)
                }
            }
        }
    }

    fun refreshContinuityContextSnapshot(projectId: String, note: String? = null) {
        viewModelScope.launch {
            val (url, token) = currentCredentials() ?: return@launch
            _uiState.update { it.copy(continuity = it.continuity.copy(isMutating = true)) }
            try {
                val currentRev = _uiState.value.continuity.summary?.revision?.takeIf { it > 0 }
                val upd = restClient.updateProjectContinuity(
                    url,
                    token,
                    projectId,
                    ContinuityUpdateRequestDto(
                        origin = "nexus_ia",
                        expectedRevision = currentRev,
                        recentChangeNote = note ?: "Actualización manual de contexto desde Nexus IA Mobile",
                    ),
                )
                val summary = restClient.getProjectContinuity(url, token, projectId)
                _uiState.update {
                    it.copy(
                        continuity = it.continuity.copy(isMutating = false, summary = summary),
                        infoBanner = "Contexto actualizado (revisión #${upd.revision}).",
                        lastError = null,
                    )
                }
            } catch (err: BridgeFailure) {
                _uiState.update {
                    it.copy(continuity = it.continuity.copy(isMutating = false), lastError = err)
                }
            }
        }
    }

    fun continueProjectWithContext(
        projectId: String,
        instruction: String = "Continúa con la tarea pendiente prioritaria que estaba realizando en el ordenador.",
        inputSource: String = "text",
        allowDespiteActivityWarning: Boolean = false,
        onStarted: (() -> Unit)? = null,
    ) {
        viewModelScope.launch {
            val (url, token) = currentCredentials() ?: return@launch
            _uiState.update {
                it.copy(
                    continuity = it.continuity.copy(
                        isMutating = true,
                        pendingActivityOverrideInstruction = null,
                    ),
                    isSendingInstruction = true,
                    lastError = null,
                )
            }
            try {
                val resp = restClient.continueProjectWithContext(
                    url,
                    token,
                    projectId,
                    ContinueWithContextRequestDto(
                        instruction = instruction,
                        inputSource = inputSource,
                        clientRequestId = UUID.randomUUID().toString(),
                        model = _uiState.value.selectedModel,
                        mode = _uiState.value.selectedMode,
                        reasoningEffort = _uiState.value.selectedReasoningEffort,
                        allowDespiteActivityWarning = allowDespiteActivityWarning,
                    ),
                )
                val convs = restClient.getConversations(url, token, projectId = projectId)
                val jobs = restClient.getJobs(url, token, limit = 50)
                credentialStore.saveSelection(projectId, resp.conversation.id)
                _uiState.update {
                    it.copy(
                        continuity = it.continuity.copy(isMutating = false),
                        isSendingInstruction = false,
                        selectedProjectId = projectId,
                        conversations = convs,
                        activeConversationId = resp.conversation.id,
                        jobs = jobs,
                        liveStreamingText = "",
                        liveActivityLabel = "Continuando con contexto de Desktop (${resp.contextStatus})…",
                        infoBanner = "Continuidad iniciada con paquete de contexto (${resp.packageChars} caracteres).",
                    )
                }
                loadConversationHistory(resp.conversation.id)
                onStarted?.invoke()
            } catch (err: BridgeFailure.ConflictError) {
                _uiState.update {
                    it.copy(
                        continuity = it.continuity.copy(
                            isMutating = false,
                            pendingActivityOverrideInstruction = instruction,
                            pendingActivityOverrideInputSource = inputSource,
                        ),
                        isSendingInstruction = false,
                        lastError = err,
                    )
                }
            } catch (err: BridgeFailure) {
                _uiState.update {
                    it.copy(
                        continuity = it.continuity.copy(isMutating = false),
                        isSendingInstruction = false,
                        lastError = err,
                    )
                }
            }
        }
    }

    fun dismissActivityOverridePrompt() {
        _uiState.update {
            it.copy(continuity = it.continuity.copy(pendingActivityOverrideInstruction = null))
        }
    }

    fun updateApprovalPolicy(policy: String) {
        viewModelScope.launch {
            val (url, token) = currentCredentials() ?: return@launch
            try {
                val res = restClient.updateApprovalPolicy(url, token, policy)
                val label = when (res.approvalPolicy) {
                    "read_and_edit" -> "Lectura y edición automática (comandos manuales)"
                    "auto_all" -> "Automática total (sin preguntas)"
                    else -> "Manual (máxima seguridad)"
                }
                _uiState.update {
                    it.copy(
                        bridgeStatus = it.bridgeStatus?.copy(approvalPolicy = res.approvalPolicy),
                        infoBanner = "Política de aprobaciones actualizada: $label.",
                        lastError = null,
                    )
                }
            } catch (err: BridgeFailure) {
                _uiState.update { it.copy(lastError = err) }
            }
        }
    }

    fun startStandaloneEngine() {
        tsnetGateway?.start()
        _uiState.update {
            it.copy(
                infoBanner = "Iniciando motor Standalone embebido (tsnet en userspace)…",
                lastError = null,
            )
        }
    }

    fun reconnectStandaloneEngine() {
        tsnetGateway?.reconnect()
        _uiState.update {
            it.copy(
                infoBanner = "Reconectando motor Standalone conservando identidad local…",
                lastError = null,
            )
        }
    }

    fun stopStandaloneEngine() {
        wsManager.disconnect()
        tsnetGateway?.stop()
        _uiState.update {
            it.copy(
                infoBanner = "Motor Standalone detenido.",
                lastError = null,
            )
        }
    }

    fun resetStandaloneIdentity() {
        wsManager.disconnect()
        tsnetGateway?.resetIdentity()
        _uiState.update {
            it.copy(
                infoBanner = "Identidad local de Standalone eliminada del dispositivo y Keystore.",
                lastError = null,
            )
        }
    }

    fun switchTransport(kind: BridgeTransportKind) {
        val targetProfile = when (kind) {
            BridgeTransportKind.STANDALONE -> _uiState.value.standaloneProfile
            BridgeTransportKind.CLOUDFLARE -> _uiState.value.cloudflareProfile
            BridgeTransportKind.TAILSCALE -> _uiState.value.tailscaleProfile
        }
        credentialStore.setActiveTransport(kind)
        if (kind == BridgeTransportKind.STANDALONE) {
            tsnetGateway?.start()
        }
        val hasTok = targetProfile.hasToken && !credentialStore.readTokenFor(kind).isNullOrBlank()
        val configured = targetProfile.serverUrl.isNotBlank() && hasTok
        wsManager.disconnect()
        _uiState.update {
            it.copy(
                activeTransport = kind,
                serverUrl = targetProfile.serverUrl,
                hasStoredToken = hasTok,
                isConfigured = configured,
                lastError = null,
                infoBanner = if (configured) {
                    "Transporte cambiado a ${kind.labelEs}. Reconectando sin duplicar trabajos…"
                } else {
                    "Perfil ${kind.labelEs} seleccionado. Configura su URL y credenciales en Ajustes."
                },
            )
        }
        if (configured) {
            connectAndSync()
        }
    }

    fun saveTransportProfile(
        kind: BridgeTransportKind,
        rawUrl: String,
        rawToken: String,
        cfClientId: String = "",
        cfClientSecret: String = "",
    ) {
        val norm = ServerUrlValidator.normalizeHttpsUrl(rawUrl)
        if (norm.isFailure) {
            _uiState.update {
                it.copy(
                    lastError = BridgeFailure.ConfigurationError(
                        norm.exceptionOrNull()?.message ?: "URL HTTPS inválida."
                    )
                )
            }
            return
        }
        val httpsUrl = norm.getOrThrow()
        val tokenToUse = rawToken.trim().ifBlank { credentialStore.readTokenFor(kind).orEmpty() }
        if (tokenToUse.isBlank()) {
            _uiState.update {
                it.copy(lastError = BridgeFailure.ConfigurationError("Introduce el token del dispositivo para ${kind.labelEs}."))
            }
            return
        }
        credentialStore.saveTransportProfile(
            kind = kind,
            httpsUrl = httpsUrl,
            rawToken = tokenToUse,
            cfClientId = if (kind == BridgeTransportKind.CLOUDFLARE) cfClientId.trim() else null,
            cfClientSecret = if (kind == BridgeTransportKind.CLOUDFLARE) cfClientSecret.trim().ifBlank { null } else null,
        )
        restorePersistedState()
        _uiState.update {
            it.copy(
                infoBanner = "Perfil ${kind.labelEs} guardado en Android Keystore.",
                lastError = null,
            )
        }
        connectAndSync()
    }

    fun provisionDeviceWithCode(
        kind: BridgeTransportKind,
        rawUrl: String,
        provisioningCode: String,
        cfClientId: String = "",
        cfClientSecret: String = "",
        deviceName: String = "Poco F6",
    ) {
        viewModelScope.launch {
            val norm = ServerUrlValidator.normalizeHttpsUrl(rawUrl)
            if (norm.isFailure) {
                _uiState.update {
                    it.copy(lastError = BridgeFailure.ConfigurationError(norm.exceptionOrNull()?.message ?: "URL HTTPS inválida."))
                }
                return@launch
            }
            val httpsUrl = norm.getOrThrow()
            val extra = if (kind == BridgeTransportKind.CLOUDFLARE && cfClientId.isNotBlank() && cfClientSecret.isNotBlank()) {
                mapOf("CF-Access-Client-Id" to cfClientId.trim(), "CF-Access-Client-Secret" to cfClientSecret.trim())
            } else {
                emptyMap()
            }
            _uiState.update { it.copy(isTestingConnection = true, lastError = null) }
            try {
                val res = restClient.redeemProvisioningCode(
                    baseUrl = httpsUrl,
                    provisioningCode = provisioningCode,
                    deviceName = deviceName,
                    extraHeaders = extra,
                )
                credentialStore.saveTransportProfile(
                    kind = kind,
                    httpsUrl = httpsUrl,
                    rawToken = res.deviceToken,
                    cfClientId = if (kind == BridgeTransportKind.CLOUDFLARE) cfClientId.trim() else null,
                    cfClientSecret = if (kind == BridgeTransportKind.CLOUDFLARE) cfClientSecret.trim() else null,
                )
                restorePersistedState()
                _uiState.update {
                    it.copy(
                        isTestingConnection = false,
                        infoBanner = "Dispositivo «${res.device.name}» aprovisionado con token individual revocable.",
                        lastError = null,
                    )
                }
                connectAndSync()
            } catch (err: BridgeFailure) {
                _uiState.update { it.copy(isTestingConnection = false, lastError = err) }
            }
        }
    }

    // --- Centro de notificaciones y deep-links (Fase 10) ---

    fun markNotificationRead(id: String) {
        notificationStore.markRead(id)
    }

    fun markAllNotificationsRead() {
        notificationStore.markAllRead()
    }

    fun deleteNotification(id: String) {
        notificationStore.delete(id)
    }

    fun updateNotificationPreferences(transform: (NotificationPreferences) -> NotificationPreferences) {
        notificationStore.updatePreferences(transform)
    }

    fun openNotificationItem(item: NexusNotificationItem) {
        notificationStore.markRead(item.id)
        handleNotificationDeepLink(
            NotificationDeepLink(
                route = item.targetRoute,
                projectId = item.projectId,
                conversationId = item.conversationId,
                approvalId = item.approvalId,
            )
        )
    }

    fun handleNotificationDeepLink(link: NotificationDeepLink) {
        if (!link.projectId.isNullOrBlank()) {
            selectProject(link.projectId)
            if (link.route == "project_summary") {
                openProjectSummary(link.projectId)
            }
        }
        if (!link.conversationId.isNullOrBlank()) {
            selectConversation(link.conversationId)
        }
        _uiState.update { it.copy(pendingNavigationRoute = link.route) }
    }

    override fun onCleared() {
        safetyPollJob?.cancel()
        wsManager.disconnect()
        voiceController.destroy()
        super.onCleared()
    }

    class Factory(
        private val credentialStore: CredentialStore,
        private val onlineFlow: StateFlow<Boolean>?,
        private val networkSnapshotFlow: StateFlow<DeviceNetworkSnapshot>?,
        private val speechEngine: SpeechRecognitionEngine,
        private val ttsEngine: TextToSpeechEngine,
        private val voiceSettingsStore: VoiceSettingsStore,
        private val voiceFeedback: VoiceFeedbackPerformer,
        private val dictionaryStore: VoiceDictionaryStore,
        private val templateStore: InstructionTemplateStore,
        private val notificationStore: NotificationStore = InMemoryNotificationStore(),
        private val notificationPoster: SystemNotificationPoster = NoOpSystemNotificationPoster,
        private val restClient: BridgeRestClient = BridgeRestClient(),
        private val wsManagerFactory: (kotlinx.coroutines.CoroutineScope) -> BridgeWebSocketManager = {
            BridgeWebSocketManager(it)
        },
        private val tsnetGateway: TsnetEngineGateway? = null,
    ) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            return NexusViewModel(
                credentialStore = credentialStore,
                restClient = restClient,
                wsManagerFactory = wsManagerFactory,
                onlineFlow = onlineFlow,
                networkSnapshotFlow = networkSnapshotFlow,
                speechEngine = speechEngine,
                ttsEngine = ttsEngine,
                voiceSettingsStore = voiceSettingsStore,
                voiceFeedback = voiceFeedback,
                dictionaryStore = dictionaryStore,
                templateStore = templateStore,
                notificationStore = notificationStore,
                notificationPoster = notificationPoster,
                tsnetGateway = tsnetGateway,
            ) as T
        }
    }
}

private class NoOpSpeechRecognitionEngine : SpeechRecognitionEngine {
    override fun checkOfflineAvailability(): OfflineRecognitionStatus = OfflineRecognitionStatus.UNAVAILABLE
    override fun startListening(
        languageTag: String,
        preferOffline: Boolean,
        callbacks: SpeechRecognitionCallbacks,
        biasingStrings: List<String>,
    ) = Unit
    override fun stopListening() = Unit
    override fun cancel() = Unit
    override fun destroy() = Unit
}

private class NoOpTextToSpeechEngine : TextToSpeechEngine {
    override fun initialize(callbacks: TtsCallbacks) = callbacks.onInitialized(false, emptyList())
    override fun applySettings(settings: VoiceSettings) = Unit
    override fun speak(text: String, settings: VoiceSettings, messageId: Long?) = Unit
    override fun stop() = Unit
    override fun shutdown() = Unit
}

private class InMemoryVoiceSettingsStore : VoiceSettingsStore {
    private var settings = VoiceSettings()
    override fun load(): VoiceSettings = settings
    override fun save(settings: VoiceSettings) {
        this.settings = settings
    }
}
