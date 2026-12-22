package com.nexusia.mobile.ui.screens

import androidx.compose.foundation.BorderStroke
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Send
import androidx.compose.material.icons.automirrored.outlined.VolumeUp
import androidx.compose.material.icons.outlined.Cancel
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material.icons.outlined.Stop
import androidx.compose.material.icons.outlined.VolumeOff
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nexusia.mobile.ui.components.ApprovalCard
import com.nexusia.mobile.ui.components.CodeBlockMessageContent
import com.nexusia.mobile.ui.components.jobStatusLabelEs
import com.nexusia.mobile.ui.theme.NexusColors
import com.nexusia.mobile.ui.viewmodel.NexusUiState

@Composable
fun ConversationScreen(
    state: NexusUiState,
    onInstructionChange: (String) -> Unit,
    onSendInstruction: () -> Unit,
    onMicTapped: () -> Unit,
    onCancelJob: (String) -> Unit,
    onAuthorizeOnce: (String) -> Unit,
    onRejectApproval: (String) -> Unit,
    onSpeakMessage: (String, Long) -> Unit,
    onStopSpeaking: () -> Unit,
) {
    val listState = rememberLazyListState()
    val totalItems = state.messages.size + if (state.liveStreamingText.isNotEmpty()) 1 else 0
    val vState = state.voiceState

    LaunchedEffect(totalItems, state.liveStreamingText.length) {
        if (totalItems > 0) {
            listState.animateScrollToItem(totalItems - 1)
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        // Cabecera de la conversación activa + controles reales (Cancelar / Detener voz)
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(14.dp),
            color = NexusColors.SurfaceDark,
            border = BorderStroke(1.dp, NexusColors.BorderSubtle),
        ) {
            Row(
                modifier = Modifier.padding(12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = state.activeConversation?.title ?: "Sin conversación activa",
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                    )
                    state.activeConversation?.let { activeConv ->
                        val (kindLabel, kindColor) = when (activeConv.conversationKind) {
                            "original_cli_acp" -> "Conversación original CLI/ACP" to NexusColors.ElectricBlue
                            "desktop_context_continuity" -> "Continuidad · Contexto de Antigravity Desktop" to NexusColors.VioletBright
                            else -> "Conversación nueva sin contexto previo" to NexusColors.TextMuted
                        }
                        Text(
                            text = kindLabel,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Medium,
                            color = kindColor,
                            maxLines = 1,
                        )
                    }
                    val activeJob = state.activeConversationJob
                    val subtitle = when {
                        vState.isListening -> "Escuchando voz…"
                        vState.isSpeaking -> "Reproduciendo respuesta…"
                        state.liveActivityLabel.isNotBlank() -> state.liveActivityLabel
                        activeJob != null -> "Estado: ${jobStatusLabelEs(activeJob.status)}"
                        else -> state.selectedProject?.name ?: "Selecciona un proyecto"
                    }
                    Text(text = subtitle, style = MaterialTheme.typography.labelMedium, color = NexusColors.ElectricBlue)
                }

                val activeJob = state.activeConversationJob
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (vState.isSpeaking) {
                        IconButton(onClick = onStopSpeaking) {
                            Icon(Icons.Outlined.VolumeOff, contentDescription = "Detener lectura", tint = NexusColors.VioletBright)
                        }
                    }
                    if (activeJob != null) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            strokeWidth = 2.dp,
                            color = NexusColors.ElectricBlue,
                        )
                        OutlinedButton(
                            onClick = { onCancelJob(activeJob.id) },
                            border = BorderStroke(1.dp, NexusColors.DangerRed),
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = Color(0xFFFCA5A5)),
                            shape = RoundedCornerShape(10.dp),
                        ) {
                            Icon(Icons.Outlined.Cancel, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("Cancelar", fontSize = 12.sp)
                        }
                    }
                }
            }
        }

        // Aprobación pendiente en esta conversación
        val convApprovals = state.pendingApprovals.filter {
            it.conversationId == state.activeConversationId || state.activeConversationId == null
        }
        convApprovals.forEach { approval ->
            ApprovalCard(
                approval = approval,
                onAuthorizeOnce = { onAuthorizeOnce(approval.id) },
                onReject = { onRejectApproval(approval.id) },
            )
        }

        // Actividad reciente de herramientas
        if (state.liveToolUpdates.isNotEmpty()) {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(10.dp),
                color = NexusColors.CodeBg,
                border = BorderStroke(1.dp, NexusColors.BorderSubtle),
            ) {
                Column(modifier = Modifier.padding(8.dp)) {
                    state.liveToolUpdates.takeLast(3).forEach { line ->
                        Text("• $line", style = MaterialTheme.typography.labelMedium, color = NexusColors.TextMuted)
                    }
                }
            }
        }

        // Lista de mensajes y respuesta en tiempo real
        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
            if (state.messages.isEmpty() && state.liveStreamingText.isEmpty()) {
                Text(
                    text = "Aún no hay mensajes en esta conversación.\nDicta por voz o escribe una instrucción abajo para continuar la sesión ACP.",
                    style = MaterialTheme.typography.labelMedium,
                    modifier = Modifier.align(Alignment.Center).padding(20.dp),
                )
            } else {
                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxSize(),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    items(state.messages, key = { it.id }) { msg ->
                        val isUser = msg.role == "user"
                        val isThisSpeaking = vState.isSpeaking && vState.speakingMessageId == msg.id
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = if (isUser) Arrangement.End else Arrangement.Start,
                        ) {
                            Card(
                                modifier = Modifier.fillMaxWidth(if (isUser) 0.88f else 0.96f),
                                shape = RoundedCornerShape(16.dp),
                                colors = CardDefaults.cardColors(
                                    containerColor = if (isUser) Color(0xFF23194B) else NexusColors.SurfaceDark
                                ),
                                border = BorderStroke(
                                    1.dp,
                                    if (isUser) NexusColors.VioletPrimary.copy(alpha = 0.7f) else NexusColors.BorderSubtle,
                                ),
                            ) {
                                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        val sourceTag = if (isUser && msg.inputSource == "voice") " · voz" else ""
                                        Text(
                                            text = (if (isUser) "Tú$sourceTag" else "Antigravity") + " · ${msg.createdAt}",
                                            style = MaterialTheme.typography.labelMedium,
                                            color = if (isUser) Color(0xFFC4B5FD) else NexusColors.ElectricBlue,
                                        )
                                        if (!isUser && msg.content.isNotBlank()) {
                                            TextButton(
                                                onClick = {
                                                    if (isThisSpeaking) onStopSpeaking()
                                                    else onSpeakMessage(msg.content, msg.id)
                                                },
                                            ) {
                                                Icon(
                                                    imageVector = if (isThisSpeaking) Icons.Outlined.VolumeOff else Icons.AutoMirrored.Outlined.VolumeUp,
                                                    contentDescription = null,
                                                    tint = if (isThisSpeaking) NexusColors.WarningAmber else NexusColors.ElectricBlue,
                                                    modifier = Modifier.size(16.dp),
                                                )
                                                Spacer(modifier = Modifier.width(4.dp))
                                                Text(
                                                    text = if (isThisSpeaking) "Detener" else "Escuchar",
                                                    fontSize = 12.sp,
                                                    color = if (isThisSpeaking) NexusColors.WarningAmber else NexusColors.ElectricBlue,
                                                )
                                            }
                                        }
                                    }
                                    CodeBlockMessageContent(msg.content)
                                }
                            }
                        }
                    }

                    if (state.liveStreamingText.isNotEmpty()) {
                        item(key = "live-streaming") {
                            Card(
                                modifier = Modifier.fillMaxWidth(0.96f),
                                shape = RoundedCornerShape(16.dp),
                                colors = CardDefaults.cardColors(containerColor = NexusColors.SurfaceElevated),
                                border = BorderStroke(1.5.dp, NexusColors.ElectricBlue),
                            ) {
                                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Text(
                                        text = "Antigravity · En tiempo real…",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = NexusColors.ElectricBlue,
                                    )
                                    CodeBlockMessageContent(state.liveStreamingText)
                                }
                            }
                        }
                    }
                }
            }
        }

        // Compositor inferior con acceso directo a micrófono + enviar
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.Bottom,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OutlinedButton(
                onClick = onMicTapped,
                modifier = Modifier.height(54.dp),
                shape = RoundedCornerShape(14.dp),
                border = BorderStroke(
                    1.dp,
                    if (vState.isListening) NexusColors.ElectricBlue else NexusColors.BorderSubtle,
                ),
                colors = ButtonDefaults.outlinedButtonColors(
                    containerColor = if (vState.isListening) NexusColors.ElectricBlue.copy(alpha = 0.2f) else NexusColors.SurfaceElevated
                ),
            ) {
                Icon(
                    imageVector = if (vState.isListening) Icons.Outlined.Stop else Icons.Outlined.Mic,
                    contentDescription = if (vState.isListening) "Detener voz" else "Dictar por voz",
                    tint = if (vState.isListening) NexusColors.ElectricBlue else NexusColors.VioletBright,
                )
            }

            OutlinedTextField(
                value = state.instructionDraft,
                onValueChange = onInstructionChange,
                modifier = Modifier.weight(1f),
                maxLines = 4,
                placeholder = {
                    Text(
                        if (vState.isListening && vState.partialTranscript.isNotBlank()) vState.partialTranscript
                        else "Escribe o dicta una instrucción…",
                        color = NexusColors.TextMuted,
                    )
                },
                shape = RoundedCornerShape(14.dp),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = NexusColors.ElectricBlue,
                    unfocusedBorderColor = NexusColors.BorderSubtle,
                    focusedContainerColor = NexusColors.SurfaceElevated,
                    unfocusedContainerColor = NexusColors.SurfaceElevated,
                ),
            )
            val busy = state.isSendingInstruction || state.activeConversationJob != null
            Button(
                onClick = onSendInstruction,
                enabled = state.isConfigured && state.instructionDraft.isNotBlank() && !busy,
                modifier = Modifier.height(54.dp),
                shape = RoundedCornerShape(14.dp),
                colors = ButtonDefaults.buttonColors(containerColor = NexusColors.VioletPrimary),
            ) {
                Icon(Icons.AutoMirrored.Outlined.Send, contentDescription = "Enviar")
            }
        }
    }
}
