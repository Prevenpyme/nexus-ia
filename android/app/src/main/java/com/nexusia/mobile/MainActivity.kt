package com.nexusia.mobile

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import java.io.ByteArrayOutputStream
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Bolt
import androidx.compose.material.icons.outlined.ChatBubbleOutline
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import kotlinx.coroutines.launch
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.codescanner.GmsBarcodeScannerOptions
import com.google.mlkit.vision.codescanner.GmsBarcodeScanning
import com.nexusia.mobile.data.model.BridgeFailure
import com.nexusia.mobile.data.network.AppUpdateInfo
import com.nexusia.mobile.data.network.BridgeRestClient
import com.nexusia.mobile.data.network.BridgeWebSocketManager
import com.nexusia.mobile.data.network.GithubReleaseUpdateChecker
import com.nexusia.mobile.data.network.NetworkMonitor
import com.nexusia.mobile.data.network.OkHttpTransportClient
import com.nexusia.mobile.data.network.RoutingBridgeTransportClient
import com.nexusia.mobile.data.network.TsnetEngineManager
import com.nexusia.mobile.data.security.AndroidKeystoreCredentialStore
import com.nexusia.mobile.data.security.BridgeTransportKind
import com.nexusia.mobile.data.security.QrPairingParser
import com.nexusia.mobile.data.templates.SharedPreferencesInstructionTemplateStore
import com.nexusia.mobile.notifications.AndroidSystemNotificationPoster
import com.nexusia.mobile.notifications.BatteryMonitoringMode
import com.nexusia.mobile.notifications.BridgeEventSyncWorker
import com.nexusia.mobile.notifications.BridgeMonitorService
import com.nexusia.mobile.notifications.NotificationDeepLink
import com.nexusia.mobile.notifications.SharedPreferencesNotificationStore
import com.nexusia.mobile.ui.components.ErrorBanner
import com.nexusia.mobile.ui.components.InfoBanner
import com.nexusia.mobile.ui.screens.ActivityScreen
import com.nexusia.mobile.ui.screens.ConversationScreen
import com.nexusia.mobile.ui.screens.ExplorerScreen
import com.nexusia.mobile.ui.screens.HomeScreen
import com.nexusia.mobile.ui.screens.NotificationsScreen
import com.nexusia.mobile.ui.screens.ProjectSummaryScreen
import com.nexusia.mobile.ui.screens.ProjectsScreen
import com.nexusia.mobile.ui.screens.SettingsScreen
import com.nexusia.mobile.ui.theme.NexusColors
import com.nexusia.mobile.ui.theme.NexusIATheme
import com.nexusia.mobile.ui.viewmodel.NexusViewModel
import java.io.File
import com.nexusia.mobile.voice.AndroidSpeechRecognitionManager
import com.nexusia.mobile.voice.AndroidTextToSpeechManager
import com.nexusia.mobile.voice.AndroidVoiceFeedbackPerformer
import com.nexusia.mobile.voice.SharedPreferencesVoiceDictionaryStore
import com.nexusia.mobile.voice.SharedPreferencesVoiceSettingsStore

private enum class NexusRoute(val route: String, val label: String, val icon: ImageVector) {
    HOME("home", "Inicio", Icons.Outlined.Home),
    PROJECTS("projects", "Proyectos", Icons.Outlined.FolderOpen),
    CONVERSATION("conversation", "Chat", Icons.Outlined.ChatBubbleOutline),
    SETTINGS("settings", "Ajustes", Icons.Outlined.Settings),
}

class MainActivity : ComponentActivity() {
    private lateinit var networkMonitor: NetworkMonitor
    private val pendingDeepLinkState = mutableStateOf<NotificationDeepLink?>(null)

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        pendingDeepLinkState.value = AndroidSystemNotificationPoster.extractDeepLink(intent)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        pendingDeepLinkState.value = AndroidSystemNotificationPoster.extractDeepLink(intent)

        networkMonitor = NetworkMonitor(applicationContext).also { it.start() }
        val credentialStore = AndroidKeystoreCredentialStore(applicationContext)
        val tsnetManager = TsnetEngineManager.getInstance(applicationContext)
        val okHttpTransport = OkHttpTransportClient()
        val routingTransport = RoutingBridgeTransportClient {
            if (credentialStore.loadState().activeTransport == BridgeTransportKind.STANDALONE) {
                tsnetManager.transportClient
            } else {
                okHttpTransport
            }
        }
        val bridgeRestClient = BridgeRestClient(routingTransport)
        val speechEngine = AndroidSpeechRecognitionManager(applicationContext)
        val ttsEngine = AndroidTextToSpeechManager(applicationContext)
        val voiceSettingsStore = SharedPreferencesVoiceSettingsStore(applicationContext)
        val voiceFeedback = AndroidVoiceFeedbackPerformer(applicationContext)
        val dictionaryStore = SharedPreferencesVoiceDictionaryStore(applicationContext)
        val templateStore = SharedPreferencesInstructionTemplateStore(applicationContext)
        val notificationStore = SharedPreferencesNotificationStore(applicationContext)
        val notificationPoster = AndroidSystemNotificationPoster(applicationContext)
        notificationPoster.ensureChannels()
        BridgeEventSyncWorker.schedule(applicationContext)
        if (notificationStore.preferences.value.backgroundMonitorEnabled && credentialStore.loadState().hasToken) {
            BridgeMonitorService.start(applicationContext)
        }

        val initiallyGranted = ContextCompat.checkSelfPermission(
            applicationContext,
            Manifest.permission.RECORD_AUDIO,
        ) == PackageManager.PERMISSION_GRANTED

        setContent {
            NexusIATheme {
                val vm: NexusViewModel = viewModel(
                    factory = NexusViewModel.Factory(
                        credentialStore = credentialStore,
                        onlineFlow = networkMonitor.isOnline,
                        networkSnapshotFlow = networkMonitor.snapshot,
                        speechEngine = speechEngine,
                        ttsEngine = ttsEngine,
                        voiceSettingsStore = voiceSettingsStore,
                        voiceFeedback = voiceFeedback,
                        dictionaryStore = dictionaryStore,
                        templateStore = templateStore,
                        notificationStore = notificationStore,
                        notificationPoster = notificationPoster,
                        restClient = bridgeRestClient,
                        wsManagerFactory = { scope -> BridgeWebSocketManager(scope, routingTransport) },
                        tsnetGateway = tsnetManager,
                    )
                )
                vm.updateMicPermission(initiallyGranted)
                NexusMobileApp(
                    viewModel = vm,
                    pendingDeepLink = pendingDeepLinkState.value,
                    onConsumeDeepLink = { pendingDeepLinkState.value = null },
                )
            }
        }
    }

    override fun onDestroy() {
        if (::networkMonitor.isInitialized) {
            networkMonitor.stop()
        }
        super.onDestroy()
    }
}

@Composable
private fun NexusMobileApp(
    viewModel: NexusViewModel,
    pendingDeepLink: NotificationDeepLink? = null,
    onConsumeDeepLink: () -> Unit = {},
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val navController = rememberNavController()
    val navBackStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = navBackStackEntry?.destination?.route ?: NexusRoute.HOME.route

    val notifPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { _ -> }

    val scope = rememberCoroutineScope()
    var availableUpdate by remember { mutableStateOf<AppUpdateInfo?>(null) }
    var isDownloadingUpdate by remember { mutableStateOf(false) }
    var updateProgressPct by remember { mutableStateOf(0) }
    var pendingInstallApk by remember { mutableStateOf<File?>(null) }

    val unknownSourcesLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) { _ ->
        val apk = pendingInstallApk?.takeIf { it.exists() } ?: return@rememberLauncherForActivityResult
        if (GithubReleaseUpdateChecker.canInstallPackages(context)) {
            pendingInstallApk = null
            GithubReleaseUpdateChecker.launchNativeApkInstaller(context, apk)
                .onFailure { err ->
                    android.widget.Toast.makeText(
                        context,
                        err.message ?: "No se pudo abrir el instalador de Android.",
                        android.widget.Toast.LENGTH_LONG,
                    ).show()
                }
        } else {
            android.widget.Toast.makeText(
                context,
                "Activa «Instalar apps desconocidas» para Nexus IA y pulsa Actualizar de nuevo.",
                android.widget.Toast.LENGTH_LONG,
            ).show()
        }
    }

    fun launchOrRequestApkInstall(apkFile: File) {
        val validation = GithubReleaseUpdateChecker.validateDownloadedApk(context, apkFile)
        if (validation.isFailure) {
            android.widget.Toast.makeText(
                context,
                validation.exceptionOrNull()?.message ?: "El APK descargado no es válido.",
                android.widget.Toast.LENGTH_LONG,
            ).show()
            return
        }
        if (!GithubReleaseUpdateChecker.canInstallPackages(context)) {
            pendingInstallApk = apkFile
            android.widget.Toast.makeText(
                context,
                "Activa «Permitir desde esta fuente» para Nexus IA y vuelve atrás para completar la instalación.",
                android.widget.Toast.LENGTH_LONG,
            ).show()
            runCatching {
                unknownSourcesLauncher.launch(
                    GithubReleaseUpdateChecker.createUnknownSourcesSettingsIntent(context)
                )
            }.onFailure {
                android.widget.Toast.makeText(
                    context,
                    "Abre Ajustes → Aplicaciones → Nexus IA → Instalar apps desconocidas.",
                    android.widget.Toast.LENGTH_LONG,
                ).show()
            }
            return
        }
        GithubReleaseUpdateChecker.launchNativeApkInstaller(context, apkFile)
            .onFailure { err ->
                android.widget.Toast.makeText(
                    context,
                    err.message ?: "No se pudo lanzar el instalador nativo de Android.",
                    android.widget.Toast.LENGTH_LONG,
                ).show()
            }
    }

    LaunchedEffect(Unit) {
        availableUpdate = GithubReleaseUpdateChecker.checkForUpdate(BuildConfig.VERSION_NAME)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS,
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) {
                notifPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }

    LaunchedEffect(pendingDeepLink) {
        val link = pendingDeepLink ?: return@LaunchedEffect
        viewModel.handleNotificationDeepLink(link)
        onConsumeDeepLink()
    }

    var pendingMicTestAfterGrant by remember { mutableStateOf(false) }

    val micPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            viewModel.updateMicPermission(true)
            viewModel.startVoiceInput(isMicTest = pendingMicTestAfterGrant)
        } else {
            viewModel.updateMicPermission(
                granted = false,
                deniedMessage = "Permiso de micrófono denegado. Puedes seguir usando texto o concederlo en Ajustes de Android.",
            )
        }
    }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) {
                viewModel.onAppBackgrounded()
            } else if (event == Lifecycle.Event.ON_RESUME) {
                val hasPerm = ContextCompat.checkSelfPermission(
                    context,
                    Manifest.permission.RECORD_AUDIO,
                ) == PackageManager.PERMISSION_GRANTED
                viewModel.updateMicPermission(hasPerm)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    fun triggerMicAction(isMicTest: Boolean) {
        if (state.voiceState.isListening) {
            viewModel.stopVoiceListening()
            return
        }
        val hasPerm = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.RECORD_AUDIO,
        ) == PackageManager.PERMISSION_GRANTED
        if (hasPerm) {
            viewModel.updateMicPermission(true)
            viewModel.startVoiceInput(isMicTest = isMicTest)
        } else {
            pendingMicTestAfterGrant = isMicTest
            micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    fun launchQrPairingScanner() {
        val options = GmsBarcodeScannerOptions.Builder()
            .setBarcodeFormats(Barcode.FORMAT_QR_CODE)
            .enableAutoZoom()
            .build()
        val scanner = GmsBarcodeScanning.getClient(context, options)
        scanner.startScan()
            .addOnSuccessListener { barcode ->
                val raw = barcode.rawValue.orEmpty()
                val parsed = QrPairingParser.parse(raw)
                if (parsed.isSuccess) {
                    val payload = parsed.getOrThrow()
                    viewModel.startStandaloneEngine()
                    viewModel.provisionDeviceWithCode(
                        kind = BridgeTransportKind.STANDALONE,
                        rawUrl = payload.url,
                        provisioningCode = payload.code,
                        deviceName = Build.MODEL ?: "Android",
                    )
                } else {
                    android.widget.Toast.makeText(
                        context,
                        parsed.exceptionOrNull()?.message ?: "QR no válido para Nexus IA.",
                        android.widget.Toast.LENGTH_LONG,
                    ).show()
                }
            }
            .addOnFailureListener {
                android.widget.Toast.makeText(
                    context,
                    "No se pudo abrir el lector QR en este dispositivo. Usa el modo manual en Ajustes.",
                    android.widget.Toast.LENGTH_LONG,
                ).show()
            }
    }

    fun navigateTo(route: NexusRoute) {
        navController.navigate(route.route) {
            popUpTo(navController.graph.startDestinationId) { saveState = true }
            launchSingleTop = true
            restoreState = true
        }
    }

    // Navegación disparada por comandos de voz internos o deep-links de notificaciones
    LaunchedEffect(state.pendingNavigationRoute) {
        val target = state.pendingNavigationRoute ?: return@LaunchedEffect
        val tab = NexusRoute.entries.firstOrNull { it.route == target }
        if (tab != null) {
            navigateTo(tab)
        } else if (target in setOf("notifications", "project_summary", "explorer", "activity")) {
            navController.navigate(target) { launchSingleTop = true }
        }
        viewModel.consumePendingNavigation()
    }

    Scaffold(
        modifier = Modifier.fillMaxSize(),
        containerColor = NexusColors.DeepSpace,
        bottomBar = {
            NavigationBar(
                containerColor = NexusColors.SurfaceDark,
                tonalElevation = 0.dp,
            ) {
                NexusRoute.entries.forEach { tab ->
                    val selected = currentRoute == tab.route
                    NavigationBarItem(
                        selected = selected,
                        onClick = { navigateTo(tab) },
                        icon = { Icon(tab.icon, contentDescription = tab.label) },
                        label = { Text(tab.label) },
                        colors = NavigationBarItemDefaults.colors(
                            selectedIconColor = NexusColors.ElectricBlue,
                            selectedTextColor = NexusColors.ElectricBlue,
                            unselectedIconColor = NexusColors.TextMuted,
                            unselectedTextColor = NexusColors.TextMuted,
                            indicatorColor = NexusColors.VioletPrimary.copy(alpha = 0.22f),
                        ),
                    )
                }
            }
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .consumeWindowInsets(innerPadding)
                .imePadding(),
        ) {
            availableUpdate?.let { upd ->
                Box(modifier = Modifier.padding(horizontal = 14.dp, vertical = 4.dp)) {
                    androidx.compose.material3.Surface(
                        color = NexusColors.ElectricBlue.copy(alpha = 0.16f),
                        shape = androidx.compose.foundation.shape.RoundedCornerShape(12.dp),
                        border = androidx.compose.foundation.BorderStroke(1.dp, NexusColors.ElectricBlue),
                    ) {
                        Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
                            androidx.compose.foundation.layout.Row(
                                verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
                                horizontalArrangement = androidx.compose.foundation.layout.Arrangement.SpaceBetween,
                            ) {
                                Text(
                                    text = if (isDownloadingUpdate) {
                                        "Descargando Nexus IA v${upd.latestVersion} ($updateProgressPct%)…"
                                    } else {
                                        "Nueva versión v${upd.latestVersion} disponible"
                                    },
                                    color = NexusColors.TextPrimary,
                                    modifier = Modifier.weight(1f),
                                )
                                if (!isDownloadingUpdate) {
                                    androidx.compose.material3.TextButton(
                                        onClick = {
                                            isDownloadingUpdate = true
                                            updateProgressPct = 0
                                            scope.launch {
                                                val res = GithubReleaseUpdateChecker.downloadApkToCache(
                                                    context = context,
                                                    downloadUrl = upd.downloadUrl,
                                                    version = upd.latestVersion,
                                                    onProgress = { pct ->
                                                        scope.launch { updateProgressPct = pct }
                                                    },
                                                )
                                                isDownloadingUpdate = false
                                                res.onSuccess { apkFile ->
                                                    launchOrRequestApkInstall(apkFile)
                                                }.onFailure { err ->
                                                    android.widget.Toast.makeText(
                                                        context,
                                                        err.message ?: "No se pudo descargar la actualización.",
                                                        android.widget.Toast.LENGTH_LONG,
                                                    ).show()
                                                }
                                            }
                                        }
                                    ) {
                                        Text("Actualizar", color = NexusColors.ElectricBlue)
                                    }
                                    androidx.compose.material3.TextButton(onClick = { availableUpdate = null }) {
                                        Text("✕", color = NexusColors.TextMuted)
                                    }
                                }
                            }
                            if (isDownloadingUpdate) {
                                androidx.compose.material3.LinearProgressIndicator(
                                    progress = { (updateProgressPct / 100f).coerceIn(0f, 1f) },
                                    modifier = Modifier.padding(top = 6.dp),
                                    color = NexusColors.ElectricBlue,
                                )
                            }
                        }
                    }
                }
            }
            state.lastError?.let { err ->
                Box(modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp)) {
                    ErrorBanner(failure = err, onDismiss = viewModel::dismissError)
                }
            }
            state.voiceState.voiceError?.let { vErr ->
                Box(modifier = Modifier.padding(horizontal = 14.dp, vertical = 4.dp)) {
                    ErrorBanner(
                        failure = BridgeFailure.ExecutionError(vErr),
                        onDismiss = viewModel::dismissVoiceError,
                    )
                }
            }
            state.infoBanner?.let { msg ->
                Box(modifier = Modifier.padding(horizontal = 14.dp, vertical = 4.dp)) {
                    InfoBanner(message = msg, onDismiss = viewModel::dismissInfoBanner)
                }
            }

            NavHost(
                navController = navController,
                startDestination = NexusRoute.HOME.route,
                modifier = Modifier.weight(1f),
            ) {
                composable(NexusRoute.HOME.route) {
                    HomeScreen(
                        state = state,
                        onRefresh = viewModel::refreshAll,
                        onInstructionChange = viewModel::onInstructionDraftChanged,
                        onSendInstruction = { enqueueIfBusy ->
                            viewModel.sendInstruction(
                                enqueueIfBusy = enqueueIfBusy,
                                onSent = { if (!enqueueIfBusy) navigateTo(NexusRoute.CONVERSATION) },
                            )
                        },
                        onMicPrimaryTapped = { triggerMicAction(isMicTest = false) },
                        onCancelListening = viewModel::cancelVoiceListening,
                        onRepeatLastVoice = viewModel::repeatLastVoiceInstruction,
                        onDiscardVoiceDraft = viewModel::discardRecognizedVoice,
                        onStopSpeaking = viewModel::stopSpeaking,
                        onSelectProject = viewModel::selectProject,
                        onDismissAmbiguousProjects = viewModel::dismissAmbiguousProjects,
                        onApplyDictionarySuggestion = viewModel::applyDictionarySuggestion,
                        onDismissDictionarySuggestion = viewModel::dismissDictionarySuggestion,
                        onApplyTemplate = viewModel::applyTemplateToDraft,
                        onOpenProjects = { navigateTo(NexusRoute.PROJECTS) },
                        onOpenConversation = { navigateTo(NexusRoute.CONVERSATION) },
                        onOpenSettings = { navigateTo(NexusRoute.SETTINGS) },
                        onOpenNotifications = { navController.navigate("notifications") { launchSingleTop = true } },
                        onOpenActivity = { navController.navigate("activity") { launchSingleTop = true } },
                        onScanPairingQr = { launchQrPairingScanner() },
                        onQuickContinueProject = { pid ->
                            viewModel.openProjectSummary(pid)
                            navController.navigate("project_summary") { launchSingleTop = true }
                        },
                        onAuthorizeOnce = { viewModel.decideApproval(it, allowOnce = true) },
                        onRejectApproval = { viewModel.decideApproval(it, allowOnce = false) },
                    )
                }

                composable(NexusRoute.PROJECTS.route) {
                    ProjectsScreen(
                        state = state,
                        onRefresh = { viewModel.refreshAll(forceProjectRescan = true) },
                        onSelectProject = viewModel::selectProject,
                        onOpenProjectChat = { projectId ->
                            viewModel.selectProject(projectId)
                            navigateTo(NexusRoute.CONVERSATION)
                        },
                        onOpenProjectSummary = { projectId ->
                            viewModel.openProjectSummary(projectId)
                            navController.navigate("project_summary") { launchSingleTop = true }
                        },
                        onExploreProject = { projectId ->
                            viewModel.openProjectExplorer(projectId)
                            navController.navigate("explorer") { launchSingleTop = true }
                        },
                        onUpdateProjectPrefs = viewModel::updateProjectPreferences,
                        onDiscoverAcpConversations = viewModel::discoverAcpConversations,
                        onSelectConversation = { convId ->
                            viewModel.selectConversation(convId)
                            navigateTo(NexusRoute.CONVERSATION)
                        },
                        onCreateConversation = { title, mode ->
                            viewModel.createConversation(
                                title = title,
                                mode = mode,
                                onCreated = { navigateTo(NexusRoute.CONVERSATION) },
                            )
                        },
                        onUpdateConversation = { id, title, fav, arch ->
                            viewModel.updateConversation(id, title = title, favorite = fav, archived = arch)
                        },
                        onForkConversation = { id ->
                            viewModel.forkConversation(id, onForked = { navigateTo(NexusRoute.CONVERSATION) })
                        },
                        onDeleteConversation = viewModel::deleteConversationConfirmed,
                        onUpdateConversationFilters = viewModel::updateConversationFilters,
                    )
                }

                composable("project_summary") {
                    ProjectSummaryScreen(
                        state = state,
                        onBack = { navController.popBackStack() },
                        onRefresh = { viewModel.loadProjectContinuity() },
                        onContinueDevelopment = { pid ->
                            viewModel.continueProjectWithContext(
                                projectId = pid,
                                onStarted = { navigateTo(NexusRoute.CONVERSATION) },
                            )
                        },
                        onContinueByVoice = { pid ->
                            viewModel.selectProject(pid)
                            navigateTo(NexusRoute.HOME)
                        },
                        onUpdateContext = { pid -> viewModel.refreshContinuityContextSnapshot(pid) },
                        onOpenFiles = { pid ->
                            viewModel.openProjectExplorer(pid)
                            navController.navigate("explorer") { launchSingleTop = true }
                        },
                        onOpenConversations = { pid ->
                            viewModel.selectProject(pid)
                            navController.popBackStack()
                        },
                        onOpenGitChanges = { pid ->
                            viewModel.openProjectExplorer(pid)
                            navController.navigate("explorer") { launchSingleTop = true }
                        },
                        onRequestActivatePreview = { pid -> viewModel.requestContinuityActivationPreview(pid) },
                        onConfirmActivate = { pid -> viewModel.confirmActivateContinuity(pid) },
                        onDismissActivatePreview = viewModel::dismissActivationPreview,
                        onDeactivateContinuity = { pid -> viewModel.deactivateProjectContinuity(pid) },
                        onConfirmContinueDespiteActivity = { pid, instr, src ->
                            viewModel.continueProjectWithContext(
                                projectId = pid,
                                instruction = instr,
                                inputSource = src,
                                allowDespiteActivityWarning = true,
                                onStarted = { navigateTo(NexusRoute.CONVERSATION) },
                            )
                        },
                        onDismissActivityOverride = viewModel::dismissActivityOverridePrompt,
                    )
                }

                composable("notifications") {
                    NotificationsScreen(
                        state = state,
                        onBack = { navController.popBackStack() },
                        onOpenNotification = viewModel::openNotificationItem,
                        onMarkRead = viewModel::markNotificationRead,
                        onMarkAllRead = viewModel::markAllNotificationsRead,
                        onDeleteNotification = viewModel::deleteNotification,
                        onUpdatePreferences = viewModel::updateNotificationPreferences,
                        onToggleBackgroundMonitor = { enabled ->
                            viewModel.updateNotificationPreferences { it.copy(backgroundMonitorEnabled = enabled) }
                            if (enabled) {
                                BridgeMonitorService.start(context)
                            } else {
                                BridgeMonitorService.stop(context)
                            }
                        },
                    )
                }

                composable("explorer") {
                    ExplorerScreen(
                        state = state,
                        onBackToProjects = { navController.popBackStack() },
                        onRefreshExplorer = {
                            val pid = state.explorer.projectId ?: state.selectedProjectId
                            if (pid != null) viewModel.openProjectExplorer(pid)
                        },
                        onBrowsePath = viewModel::browseExplorerPath,
                        onOpenFile = viewModel::openExplorerFile,
                        onCloseFile = viewModel::closeExplorerFile,
                        onOpenGitDiff = viewModel::openGitDiff,
                        onDownloadFile = viewModel::downloadExplorerFile,
                        onOpenChatForProject = { navigateTo(NexusRoute.CONVERSATION) },
                        onOpenVoiceForProject = { navigateTo(NexusRoute.HOME) },
                    )
                }

                composable(NexusRoute.CONVERSATION.route) {
                    val attachmentScope = rememberCoroutineScope()
                    val photoPickerLauncher = rememberLauncherForActivityResult(
                        contract = ActivityResultContracts.PickVisualMedia(),
                    ) { uri ->
                        if (uri != null) {
                            attachmentScope.launch(kotlinx.coroutines.Dispatchers.IO) {
                                runCatching {
                                    val rawStream = context.contentResolver.openInputStream(uri) ?: return@runCatching
                                    val decoded = rawStream.use { BitmapFactory.decodeStream(it) } ?: return@runCatching
                                    val maxSide = 1600
                                    val w = decoded.width
                                    val h = decoded.height
                                    val scaled = if (w > maxSide || h > maxSide) {
                                        val ratio = minOf(maxSide.toFloat() / w, maxSide.toFloat() / h)
                                        Bitmap.createScaledBitmap(
                                            decoded,
                                            (w * ratio).toInt().coerceAtLeast(1),
                                            (h * ratio).toInt().coerceAtLeast(1),
                                            true,
                                        )
                                    } else {
                                        decoded
                                    }
                                    val baos = ByteArrayOutputStream()
                                    scaled.compress(Bitmap.CompressFormat.JPEG, 88, baos)
                                    val bytes = baos.toByteArray()
                                    if (scaled !== decoded) scaled.recycle()
                                    decoded.recycle()
                                    val name = "captura_${System.currentTimeMillis() % 100000}.jpg"
                                    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                                        viewModel.addChatImageAttachment(name, "image/jpeg", bytes)
                                    }
                                }
                            }
                        }
                    }

                    ConversationScreen(
                        state = state,
                        onInstructionChange = viewModel::onInstructionDraftChanged,
                        onSendInstruction = {
                            viewModel.sendInstruction(enqueueIfBusy = state.selectedProject?.busy == true)
                        },
                        onMicTapped = { triggerMicAction(isMicTest = false) },
                        onCancelJob = viewModel::cancelJob,
                        onAuthorizeOnce = { viewModel.decideApproval(it, allowOnce = true) },
                        onRejectApproval = { viewModel.decideApproval(it, allowOnce = false) },
                        onSpeakMessage = viewModel::speakMessage,
                        onStopSpeaking = viewModel::stopSpeaking,
                        onAttachImageTapped = {
                            photoPickerLauncher.launch(
                                PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                            )
                        },
                        onRemoveAttachment = viewModel::removeChatImageAttachment,
                    )
                }

                composable("activity") {
                    ActivityScreen(
                        state = state,
                        onRefresh = viewModel::refreshAll,
                        onAuthorizeOnce = { viewModel.decideApproval(it, allowOnce = true) },
                        onRejectApproval = { viewModel.decideApproval(it, allowOnce = false) },
                        onCancelJob = viewModel::cancelJob,
                        onMoveQueuedJob = viewModel::moveQueuedJob,
                        onUpdateConcurrency = viewModel::updateMaxConcurrentJobs,
                        onAcknowledgeRecovery = viewModel::acknowledgeJobRecovery,
                    )
                }

                composable(NexusRoute.SETTINGS.route) {
                    SettingsScreen(
                        state = state,
                        onSaveAndTest = viewModel::saveAndTestSettings,
                        onTestExisting = viewModel::testExistingConnection,
                        onClearCredentials = viewModel::clearCredentials,
                        onSelectAgentConfig = viewModel::selectAgentConfig,
                        onUpdateApprovalPolicy = viewModel::updateApprovalPolicy,
                        onSwitchTransport = viewModel::switchTransport,
                        onSaveTransportProfile = viewModel::saveTransportProfile,
                        onProvisionDevice = viewModel::provisionDeviceWithCode,
                        onStartStandalone = viewModel::startStandaloneEngine,
                        onReconnectStandalone = viewModel::reconnectStandaloneEngine,
                        onStopStandalone = viewModel::stopStandaloneEngine,
                        onResetStandaloneIdentity = viewModel::resetStandaloneIdentity,
                        onScanPairingQr = { launchQrPairingScanner() },
                        onUpdateMonitoringMode = { mode ->
                            val enableFg = mode != BatteryMonitoringMode.POWER_SAVER
                            viewModel.updateNotificationPreferences {
                                it.copy(monitoringMode = mode, backgroundMonitorEnabled = enableFg)
                            }
                            if (enableFg) {
                                BridgeMonitorService.start(context)
                            } else {
                                BridgeMonitorService.stop(context)
                            }
                        },
                        onUpdateVoiceSettings = viewModel::updateVoiceSettings,
                        onStartMicTest = { triggerMicAction(isMicTest = true) },
                        onCancelMicTest = viewModel::cancelVoiceListening,
                        onTestTts = viewModel::testTts,
                        onStopTts = viewModel::stopSpeaking,
                        onAddDictionaryEntry = viewModel::addDictionaryEntry,
                        onDeleteDictionaryEntry = viewModel::deleteDictionaryEntry,
                        onAddTemplate = viewModel::addTemplate,
                        onDeleteTemplate = viewModel::deleteTemplate,
                        onToggleTemplateFavorite = viewModel::toggleTemplateFavorite,
                    )
                }
            }
        }
    }
}
