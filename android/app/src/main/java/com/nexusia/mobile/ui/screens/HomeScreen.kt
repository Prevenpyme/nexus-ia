package com.nexusia.mobile.ui.screens

import android.content.Intent
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.graphicsLayer
import kotlinx.coroutines.delay
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Send
import androidx.compose.material.icons.automirrored.outlined.VolumeOff
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.ChatBubbleOutline
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Queue
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Replay
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Stop
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nexusia.mobile.data.network.ConnectivityIssueKind
import com.nexusia.mobile.data.security.BridgeTransportKind
import com.nexusia.mobile.data.templates.InstructionTemplate
import com.nexusia.mobile.ui.components.ApprovalCard
import com.nexusia.mobile.ui.components.ConnectionIndicatorsRow
import com.nexusia.mobile.ui.components.StatusPill
import com.nexusia.mobile.ui.theme.NexusColors
import com.nexusia.mobile.ui.viewmodel.NexusUiState
import com.nexusia.mobile.voice.VoiceInteractionPhase
import com.nexusia.mobile.voice.VoiceSendMode

@Composable
fun HomeScreen(
    state: NexusUiState,
    onRefresh: () -> Unit,
    onInstructionChange: (String) -> Unit,
    onSendInstruction: (enqueueIfBusy: Boolean) -> Unit,
    onMicPrimaryTapped: () -> Unit,
    onCancelListening: () -> Unit,
    onRepeatLastVoice: () -> Unit,
    onDiscardVoiceDraft: () -> Unit,
    onStopSpeaking: () -> Unit,
    onSelectProject: (String) -> Unit,
    onDismissAmbiguousProjects: () -> Unit,
    onApplyDictionarySuggestion: () -> Unit,
    onDismissDictionarySuggestion: () -> Unit,
    onApplyTemplate: (InstructionTemplate) -> Unit,
    onOpenProjects: () -> Unit,
    onOpenConversation: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenNotifications: () -> Unit = {},
    onOpenActivity: () -> Unit = {},
    onScanPairingQr: () -> Unit = {},
    onQuickContinueProject: (String) -> Unit = {},
    onAuthorizeOnce: (String) -> Unit,
    onRejectApproval: (String) -> Unit,
) {
    val context = LocalContext.current
    val vState = state.voiceState
    val diagnosis = state.connectivityDiagnosis
    val pulseTransition = rememberInfiniteTransition(label = "voicePulse")
    val pulseScale by pulseTransition.animateFloat(
        initialValue = 1.0f,
        targetValue = if (vState.isListening) 1.18f else 1.0f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 750, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "pulseScale",
    )

    val phaseDotColor = when (vState.phase) {
        VoiceInteractionPhase.READY -> NexusColors.TextMuted
        VoiceInteractionPhase.LISTENING -> NexusColors.ElectricBlue
        VoiceInteractionPhase.PROCESSING_SPEECH -> NexusColors.VioletBright
        VoiceInteractionPhase.RECOGNIZED -> NexusColors.ElectricBlue
        VoiceInteractionPhase.SENDING -> NexusColors.VioletPrimary
        VoiceInteractionPhase.AGENT_WORKING -> NexusColors.ElectricBlue
        VoiceInteractionPhase.WAITING_APPROVAL -> NexusColors.WarningAmber
        VoiceInteractionPhase.COMPLETED -> NexusColors.SuccessGreen
        VoiceInteractionPhase.SPEAKING -> NexusColors.VioletBright
        VoiceInteractionPhase.ERROR -> NexusColors.DangerRed
    }

    // Animación de rotación horaria en el icono de recargar (al menos 1 vuelta suave por pulsación)
    var minSpinActive by remember { mutableStateOf(false) }
    val refreshRotation = remember { Animatable(0f) }
    LaunchedEffect(state.isRefreshing, minSpinActive) {
        if (state.isRefreshing || minSpinActive) {
            while (state.isRefreshing || minSpinActive) {
                refreshRotation.animateTo(
                    targetValue = refreshRotation.value + 360f,
                    animationSpec = tween(durationMillis = 650, easing = LinearEasing),
                )
                if (!state.isRefreshing) {
                    minSpinActive = false
                }
            }
            refreshRotation.snapTo(refreshRotation.value % 360f)
        }
    }

    // Balanceo pendular periódico de la campana solo cuando hay notificaciones sin leer
    val bellRotation = remember { Animatable(0f) }
    val hasUnreadNotifs = state.unreadNotificationsCount > 0
    LaunchedEffect(hasUnreadNotifs) {
        if (!hasUnreadNotifs) {
            bellRotation.snapTo(0f)
            return@LaunchedEffect
        }
        while (true) {
            for (angle in listOf(-15f, 15f, -11f, 11f, -6f, 0f)) {
                bellRotation.animateTo(angle, animationSpec = tween(durationMillis = 85))
            }
            delay(4_200L)
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        // 1. Cabecera minimalista: título + estado único compacto + campana animada + recarga giratoria
        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(20.dp),
            colors = CardDefaults.cardColors(containerColor = NexusColors.SurfaceDark),
            border = BorderStroke(1.dp, NexusColors.BorderSubtle),
        ) {
            Column(modifier = Modifier.padding(16.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Nexus IA",
                            style = MaterialTheme.typography.headlineSmall,
                            color = NexusColors.TextPrimary,
                        )
                        val (compactLabel, compactColor) = when {
                            !state.isConfigured -> "Sin configurar" to NexusColors.TextMuted
                            state.activeTransport == BridgeTransportKind.STANDALONE && state.tsnetStatus.connected && state.bridgeStatus != null ->
                                "Conectado" to NexusColors.SuccessGreen
                            state.bridgeStatus != null -> "Conectado" to NexusColors.SuccessGreen
                            state.activeTransport == BridgeTransportKind.STANDALONE && state.tsnetStatus.authUrl.isNotBlank() ->
                                "Requiere autenticación en Ajustes" to NexusColors.WarningAmber
                            !state.isDeviceOnline -> "Sin conexión a Internet" to NexusColors.DangerRed
                            else -> "Conectando…" to NexusColors.WarningAmber
                        }
                        Spacer(modifier = Modifier.height(4.dp))
                        StatusPill(label = compactLabel, dotColor = compactColor)
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        IconButton(onClick = onOpenNotifications) {
                            BadgedBox(
                                badge = {
                                    if (state.unreadNotificationsCount > 0) {
                                        Badge(containerColor = NexusColors.WarningAmber) {
                                            Text(state.unreadNotificationsCount.toString(), fontSize = 10.sp)
                                        }
                                    }
                                }
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.Notifications,
                                    contentDescription = "Notificaciones (${state.unreadNotificationsCount} pendientes)",
                                    tint = if (hasUnreadNotifs) NexusColors.WarningAmber else NexusColors.TextMuted,
                                    modifier = Modifier.graphicsLayer { rotationZ = bellRotation.value },
                                )
                            }
                        }
                        IconButton(
                            onClick = {
                                minSpinActive = true
                                onRefresh()
                            }
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Refresh,
                                contentDescription = "Actualizar estado",
                                tint = NexusColors.ElectricBlue,
                                modifier = Modifier.graphicsLayer { rotationZ = refreshRotation.value },
                            )
                        }
                    }
                }
                if (!state.isConfigured) {
                    Spacer(modifier = Modifier.height(10.dp))
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(14.dp),
                        color = NexusColors.SurfaceElevated,
                        border = BorderStroke(1.2.dp, NexusColors.VioletPrimary),
                    ) {
                        Column(
                            modifier = Modifier.padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(
                                "Primeros pasos · Conecta tu PC Windows 11",
                                style = MaterialTheme.typography.titleSmall,
                                color = NexusColors.ElectricBlue,
                                fontWeight = FontWeight.Bold,
                            )
                            Text(
                                "1. Instala Nexus IA gratis en tu PC Windows 11 (con Google Antigravity).\n" +
                                    "2. Abre Nexus IA en Windows y sigue el asistente hasta ver el código QR.\n" +
                                    "3. Pulsa «Escanear QR del PC» aquí abajo para vincular todo automáticamente.",
                                style = MaterialTheme.typography.labelMedium,
                                color = NexusColors.TextPrimary,
                            )
                            OutlinedButton(
                                onClick = {
                                    val shareIntent = Intent(Intent.ACTION_SEND).apply {
                                        type = "text/plain"
                                        putExtra(
                                            Intent.EXTRA_SUBJECT,
                                            "Descargar Nexus IA para Windows 11",
                                        )
                                        putExtra(
                                            Intent.EXTRA_TEXT,
                                            "Descarga e instala Nexus IA para Windows 11 (gratis) desde:\nhttps://github.com/Prevenpyme/nexus-ia/releases/latest",
                                        )
                                    }
                                    context.startActivity(
                                        Intent.createChooser(shareIntent, "Enviar enlace de Windows a tu PC"),
                                    )
                                },
                                modifier = Modifier.fillMaxWidth(),
                                border = BorderStroke(1.dp, NexusColors.ElectricBlue),
                                shape = RoundedCornerShape(12.dp),
                            ) {
                                Text(
                                    "Enviar enlace de Windows a mi PC",
                                    color = NexusColors.ElectricBlue,
                                    fontWeight = FontWeight.SemiBold,
                                )
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Button(
                                    onClick = onScanPairingQr,
                                    modifier = Modifier.weight(1f),
                                    colors = ButtonDefaults.buttonColors(containerColor = NexusColors.VioletPrimary),
                                    shape = RoundedCornerShape(12.dp),
                                ) {
                                    Text("Escanear QR del PC", fontWeight = FontWeight.Bold)
                                }
                                OutlinedButton(
                                    onClick = onOpenSettings,
                                    shape = RoundedCornerShape(12.dp),
                                ) {
                                    Text("Manual", color = NexusColors.ElectricBlue)
                                }
                            }
                        }
                    }
                }

                // Acceso contextual a Actividad / Cola solo cuando hay trabajos activos o autorizaciones pendientes
                val pendingActivityCount = state.activeJobs.size + state.pendingApprovals.size + state.recoveryRequiredJobs.size
                if (pendingActivityCount > 0) {
                    Spacer(modifier = Modifier.height(10.dp))
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onOpenActivity() },
                        shape = RoundedCornerShape(12.dp),
                        color = NexusColors.VioletPrimary.copy(alpha = 0.16f),
                        border = BorderStroke(1.dp, NexusColors.VioletPrimary),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = "Actividad activa: ${state.activeJobs.size} en curso · ${state.pendingApprovals.size} autorizaciones",
                                fontSize = 12.sp,
                                color = NexusColors.TextPrimary,
                                fontWeight = FontWeight.Medium,
                            )
                            Text("Ver →", fontSize = 12.sp, color = NexusColors.ElectricBlue, fontWeight = FontWeight.Bold)
                        }
                    }
                }

                // Favoritos rápidos (sin duplicar información técnica)
                val favorites = state.projects.filter { it.favorite }
                if (favorites.isNotEmpty()) {
                    Spacer(modifier = Modifier.height(8.dp))
                    Row(
                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        favorites.take(5).forEach { fav ->
                            FilterChip(
                                selected = fav.id == state.selectedProjectId,
                                onClick = { onSelectProject(fav.id) },
                                label = { Text("★ ${fav.displayName}", fontSize = 11.sp) },
                            )
                        }
                    }
                }

                if (diagnosis.kind != ConnectivityIssueKind.HEALTHY && diagnosis.kind != ConnectivityIssueKind.NOT_CONFIGURED) {
                    Spacer(modifier = Modifier.height(10.dp))
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = NexusColors.WarningAmber.copy(alpha = 0.14f),
                        border = BorderStroke(1.dp, NexusColors.WarningAmber.copy(alpha = 0.6f)),
                    ) {
                        Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(
                                text = "Diagnóstico: ${diagnosis.kind.labelEs}",
                                fontWeight = FontWeight.SemiBold,
                                color = NexusColors.WarningAmber,
                                fontSize = 13.sp,
                            )
                            Text(
                                text = diagnosis.detailEs,
                                style = MaterialTheme.typography.labelMedium,
                                color = NexusColors.TextPrimary,
                            )
                        }
                    }
                }

                if (!state.isConfigured) {
                    Spacer(modifier = Modifier.height(12.dp))
                    Button(
                        onClick = onOpenSettings,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(48.dp),
                        shape = RoundedCornerShape(12.dp),
                    ) {
                        Icon(Icons.Outlined.Settings, contentDescription = null)
                        Spacer(modifier = Modifier.size(8.dp))
                        Text("Configurar servidor HTTPS")
                    }
                }
            }
        }

        // 2. Aprobaciones pendientes inmediatas (jamás autoaprobadas por voz)
        if (state.pendingApprovals.isNotEmpty()) {
            state.pendingApprovals.forEach { approval ->
                ApprovalCard(
                    approval = approval,
                    onAuthorizeOnce = { onAuthorizeOnce(approval.id) },
                    onReject = { onRejectApproval(approval.id) },
                )
            }
        }

        // 3. Desambiguación de proyecto seleccionado por voz ("Nexus, selecciona proyecto...")
        if (state.ambiguousProjectCandidates.isNotEmpty()) {
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(16.dp),
                colors = CardDefaults.cardColors(containerColor = NexusColors.SurfaceElevated),
                border = BorderStroke(1.5.dp, NexusColors.ElectricBlue),
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("Confirmar proyecto por voz", fontWeight = FontWeight.Bold, color = NexusColors.ElectricBlue)
                        IconButton(onClick = onDismissAmbiguousProjects, modifier = Modifier.size(28.dp)) {
                            Icon(Icons.Outlined.Close, contentDescription = "Cerrar", tint = NexusColors.TextMuted)
                        }
                    }
                    state.ambiguousProjectCandidates.forEach { candidate ->
                        OutlinedButton(
                            onClick = { onSelectProject(candidate.id) },
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(10.dp),
                            border = BorderStroke(1.dp, NexusColors.VioletBright),
                        ) {
                            Text("${candidate.displayName} (${candidate.id})", color = NexusColors.TextPrimary)
                        }
                    }
                }
            }
        }

        // 4. Control central de voz (comandos "Nexus, ..." + dictado para Antigravity)
        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(24.dp),
            colors = CardDefaults.cardColors(containerColor = NexusColors.SurfaceDark),
            border = BorderStroke(
                width = if (vState.isListening) 1.8.dp else 1.dp,
                color = if (vState.isListening) NexusColors.ElectricBlue else NexusColors.BorderSubtle,
            ),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 18.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                StatusPill(label = vState.phase.labelEs, dotColor = phaseDotColor)

                Box(
                    modifier = Modifier.size(120.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    if (vState.isListening) {
                        val rmsBoost = (vState.rmsDb.coerceAtLeast(0f) / 40f)
                        Box(
                            modifier = Modifier
                                .size(112.dp)
                                .scale((pulseScale + rmsBoost).coerceAtMost(1.32f))
                                .clip(CircleShape)
                                .background(NexusColors.ElectricBlue.copy(alpha = 0.22f))
                        )
                    }
                    Box(
                        modifier = Modifier
                            .size(92.dp)
                            .clip(CircleShape)
                            .background(
                                Brush.linearGradient(
                                    colors = if (vState.isListening) {
                                        listOf(NexusColors.ElectricBlue, NexusColors.VioletPrimary)
                                    } else {
                                        listOf(NexusColors.VioletBright, NexusColors.ElectricBlueDeep)
                                    }
                                )
                            )
                            .clickable(onClick = onMicPrimaryTapped),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = if (vState.isListening) Icons.Outlined.Stop else Icons.Outlined.Mic,
                            contentDescription = if (vState.isListening) "Finalizar dictado" else "Iniciar dictado por voz",
                            tint = Color.White,
                            modifier = Modifier.size(42.dp),
                        )
                    }
                }

                Text(
                    text = when {
                        vState.isListening -> "Habla ahora… Pulsa de nuevo para terminar"
                        vState.settings.sendMode == VoiceSendMode.DIRECT_SEND ->
                            "Pulsa el micrófono · Envío directo activo"
                        else -> "Pulsa para dictar o usa «Nexus, …» para controlar la app"
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = NexusColors.TextPrimary,
                    textAlign = TextAlign.Center,
                )

                if (vState.isListening && vState.partialTranscript.isNotBlank()) {
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(12.dp),
                        color = NexusColors.SurfaceElevated,
                        border = BorderStroke(1.dp, NexusColors.ElectricBlue.copy(alpha = 0.6f)),
                    ) {
                        Text(
                            text = "“${vState.partialTranscript}”",
                            modifier = Modifier.padding(12.dp),
                            color = NexusColors.ElectricBlue,
                            fontSize = 14.sp,
                        )
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                ) {
                    if (vState.isListening) {
                        OutlinedButton(
                            onClick = onCancelListening,
                            border = BorderStroke(1.dp, NexusColors.DangerRed),
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = Color(0xFFFCA5A5)),
                            shape = RoundedCornerShape(12.dp),
                        ) {
                            Icon(Icons.Outlined.Close, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.size(6.dp))
                            Text("Cancelar")
                        }
                    }
                    if (vState.isSpeaking) {
                        OutlinedButton(
                            onClick = onStopSpeaking,
                            border = BorderStroke(1.dp, NexusColors.VioletBright),
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = Color(0xFFDDD6FE)),
                            shape = RoundedCornerShape(12.dp),
                        ) {
                            Icon(Icons.AutoMirrored.Outlined.VolumeOff, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.size(6.dp))
                            Text("Detener voz")
                        }
                    }
                    if (!vState.isListening && vState.lastRecognizedTranscript.isNotBlank()) {
                        OutlinedButton(
                            onClick = onRepeatLastVoice,
                            border = BorderStroke(1.dp, NexusColors.BorderSubtle),
                            shape = RoundedCornerShape(12.dp),
                        ) {
                            Icon(Icons.Outlined.Replay, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.size(6.dp))
                            Text("Repetir última", color = NexusColors.TextPrimary)
                        }
                    }
                }

                Text(
                    text = if (vState.usesExternalProvider) {
                        "Motor de voz del sistema (puede usar servicios externos). El audio nunca se envía a Nexus IA Bridge."
                    } else {
                        "${vState.offlineStatus.labelEs}. Sin escucha permanente."
                    },
                    style = MaterialTheme.typography.labelMedium,
                    color = NexusColors.TextMuted,
                    textAlign = TextAlign.Center,
                )
            }
        }

        // 5. Acceso rápido a proyecto, conversación y configuración ACP activa
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Card(
                modifier = Modifier
                    .weight(1f)
                    .clickable(onClick = onOpenProjects),
                shape = RoundedCornerShape(16.dp),
                colors = CardDefaults.cardColors(containerColor = NexusColors.SurfaceDark),
                border = BorderStroke(1.dp, NexusColors.BorderSubtle),
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Icon(Icons.Outlined.FolderOpen, contentDescription = null, tint = NexusColors.VioletBright, modifier = Modifier.size(18.dp))
                        Text("Proyecto", style = MaterialTheme.typography.labelMedium)
                    }
                    Text(
                        text = state.selectedProject?.displayName ?: "Sin seleccionar",
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 2,
                        fontSize = 14.sp,
                    )
                    state.selectedProject?.let { p ->
                        Text(
                            text = "${p.conversationsCount} chats · ${p.activeJobsCount} activos",
                            fontSize = 11.sp,
                            color = NexusColors.TextMuted,
                        )
                    }
                }
            }

            Card(
                modifier = Modifier
                    .weight(1f)
                    .clickable(onClick = onOpenConversation),
                shape = RoundedCornerShape(16.dp),
                colors = CardDefaults.cardColors(containerColor = NexusColors.SurfaceDark),
                border = BorderStroke(1.dp, NexusColors.BorderSubtle),
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Icon(Icons.Outlined.ChatBubbleOutline, contentDescription = null, tint = NexusColors.ElectricBlue, modifier = Modifier.size(18.dp))
                        Text("Conversación", style = MaterialTheme.typography.labelMedium)
                    }
                    Text(
                        text = state.activeConversation?.title ?: "Nueva al enviar",
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 2,
                        fontSize = 14.sp,
                    )
                    Text(
                        text = "${state.selectedMode.uppercase()} · ${state.selectedModel ?: "modelo por defecto"}",
                        fontSize = 11.sp,
                        color = NexusColors.TextMuted,
                        maxLines = 1,
                    )
                }
            }
        }

        // Acceso rápido al último proyecto usado si hay varios proyectos
        val recentOtherProject = state.projects
            .filter { it.id != state.selectedProjectId }
            .sortedByDescending { it.lastAccessedAt ?: it.lastActivityAt ?: "" }
            .firstOrNull()
        if (recentOtherProject != null) {
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { onSelectProject(recentOtherProject.id) },
                shape = RoundedCornerShape(12.dp),
                color = NexusColors.SurfaceElevated,
                border = BorderStroke(1.dp, NexusColors.BorderSubtle),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "Cambiar rápido a: ${recentOtherProject.displayName}",
                        fontSize = 13.sp,
                        color = NexusColors.ElectricBlue,
                    )
                    Text(
                        text = if (recentOtherProject.busy) "Ocupado" else "Libre",
                        fontSize = 11.sp,
                        color = if (recentOtherProject.busy) NexusColors.WarningAmber else NexusColors.SuccessGreen,
                    )
                }
            }
        }

        // 6. Biblioteca rápida de plantillas locales (siempre se cargan en el editor antes de enviar)
        if (state.templates.isNotEmpty()) {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Icon(Icons.Outlined.AutoAwesome, contentDescription = null, tint = NexusColors.VioletBright, modifier = Modifier.size(16.dp))
                    Text("Plantillas rápidas (editables antes de enviar)", style = MaterialTheme.typography.labelMedium)
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    state.templates.sortedByDescending { it.favorite }.take(7).forEach { tpl ->
                        FilterChip(
                            selected = false,
                            onClick = { onApplyTemplate(tpl) },
                            label = { Text(if (tpl.favorite) "★ ${tpl.title}" else tpl.title, fontSize = 12.sp) },
                        )
                    }
                }
            }
        }

        // 7. Sugerencia transparente del diccionario personal (nunca reescribe en silencio)
        state.pendingDictionarySuggestion?.let { sug ->
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(14.dp),
                colors = CardDefaults.cardColors(containerColor = NexusColors.SurfaceElevated),
                border = BorderStroke(1.dp, NexusColors.VioletBright),
            ) {
                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = if (sug.containsSensitiveTokens) {
                            "Sugerencia del diccionario (comando técnico — confirma manualmente)"
                        } else {
                            "Sugerencia del diccionario personal"
                        },
                        fontWeight = FontWeight.SemiBold,
                        color = NexusColors.VioletBright,
                        fontSize = 13.sp,
                    )
                    Text(text = "“${sug.suggestedText}”", color = NexusColors.TextPrimary, fontSize = 13.sp)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = onApplyDictionarySuggestion,
                            shape = RoundedCornerShape(10.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = NexusColors.VioletPrimary),
                        ) {
                            Text("Aplicar corrección")
                        }
                        TextButton(onClick = onDismissDictionarySuggestion) {
                            Text("Mantener original")
                        }
                    }
                }
            }
        }

        // 8. Campo de instrucción editable + Enviar / Añadir a la cola
        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(18.dp),
            colors = CardDefaults.cardColors(containerColor = NexusColors.SurfaceDark),
            border = BorderStroke(
                width = if (vState.phase == VoiceInteractionPhase.RECOGNIZED) 1.5.dp else 1.dp,
                color = if (vState.phase == VoiceInteractionPhase.RECOGNIZED) NexusColors.ElectricBlue else NexusColors.BorderSubtle,
            ),
        ) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = if (state.instructionInputSource == "voice" && state.instructionDraft.isNotBlank()) {
                            "Instrucción reconocida por voz (editable)"
                        } else {
                            "Instrucción"
                        },
                        style = MaterialTheme.typography.titleMedium,
                    )
                    if (state.instructionDraft.isNotBlank()) {
                        IconButton(onClick = onDiscardVoiceDraft, modifier = Modifier.size(28.dp)) {
                            Icon(Icons.Outlined.Close, contentDescription = "Limpiar", tint = NexusColors.TextMuted)
                        }
                    }
                }
                OutlinedTextField(
                    value = state.instructionDraft,
                    onValueChange = onInstructionChange,
                    modifier = Modifier.fillMaxWidth(),
                    minLines = 2,
                    maxLines = 5,
                    placeholder = { Text("Dicta con el micrófono, elige una plantilla o escribe aquí…", color = NexusColors.TextMuted) },
                    shape = RoundedCornerShape(14.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = NexusColors.ElectricBlue,
                        unfocusedBorderColor = NexusColors.BorderSubtle,
                        focusedContainerColor = NexusColors.SurfaceElevated,
                        unfocusedContainerColor = NexusColors.SurfaceElevated,
                    ),
                )
                val projectBusy = state.selectedProject?.busy == true || state.activeConversationJob != null
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Button(
                        onClick = { onSendInstruction(projectBusy) },
                        enabled = state.isConfigured && state.instructionDraft.isNotBlank() && !state.isSendingInstruction,
                        modifier = Modifier
                            .weight(1f)
                            .height(52.dp),
                        shape = RoundedCornerShape(14.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = if (projectBusy) NexusColors.ElectricBlueDeep else NexusColors.VioletPrimary
                        ),
                    ) {
                        Icon(
                            imageVector = if (projectBusy) Icons.Outlined.Queue else Icons.AutoMirrored.Outlined.Send,
                            contentDescription = null,
                        )
                        Spacer(modifier = Modifier.size(8.dp))
                        Text(
                            text = when {
                                state.isSendingInstruction -> "Enviando…"
                                projectBusy -> "Añadir a la cola"
                                else -> "Enviar"
                            },
                            fontWeight = FontWeight.Bold,
                            fontSize = 15.sp,
                        )
                    }
                }
                if (state.pendingClientRequestId != null) {
                    Text(
                        text = "Reintento protegido contra duplicados activo (ID ${state.pendingClientRequestId.take(8)}).",
                        style = MaterialTheme.typography.labelMedium,
                        color = NexusColors.WarningAmber,
                    )
                }
            }
        }
    }
}
