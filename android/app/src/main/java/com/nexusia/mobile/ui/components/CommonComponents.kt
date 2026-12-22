package com.nexusia.mobile.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nexusia.mobile.data.model.ApprovalDto
import com.nexusia.mobile.data.model.BridgeFailure
import com.nexusia.mobile.data.model.BridgeStatusDto
import com.nexusia.mobile.data.network.WsConnectionState
import com.nexusia.mobile.data.parser.CodeBlockParser
import com.nexusia.mobile.data.parser.MessageBlock
import com.nexusia.mobile.ui.theme.NexusColors

@Composable
fun StatusPill(
    label: String,
    dotColor: Color,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(999.dp),
        color = NexusColors.SurfaceElevated,
        border = BorderStroke(1.dp, NexusColors.BorderSubtle),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(9.dp)
                    .clip(CircleShape)
                    .background(dotColor)
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                color = NexusColors.TextPrimary,
            )
        }
    }
}

@Composable
fun ConnectionIndicatorsRow(
    isConfigured: Boolean,
    isOnline: Boolean,
    wsState: WsConnectionState,
    status: BridgeStatusDto?,
) {
    val (bridgeColor, bridgeText) = when {
        !isConfigured -> NexusColors.TextMuted to "Bridge: Sin configurar"
        !isOnline -> NexusColors.DangerRed to "Bridge: Sin cobertura"
        wsState is WsConnectionState.Connected -> NexusColors.SuccessGreen to "Bridge: Conectado"
        wsState is WsConnectionState.Connecting -> NexusColors.WarningAmber to "Bridge: Conectando…"
        wsState is WsConnectionState.Reconnecting ->
            NexusColors.WarningAmber to "Bridge: Reconectando (${wsState.delaySeconds}s)"
        wsState is WsConnectionState.AuthFailed -> NexusColors.DangerRed to "Bridge: Error de token"
        wsState is WsConnectionState.DeviceDenied -> NexusColors.DangerRed to "Bridge: Dispositivo denegado"
        else -> NexusColors.DangerRed to "Bridge: Desconectado"
    }

    val (agColor, agText) = when {
        !isConfigured || status == null -> NexusColors.TextMuted to "Antigravity: Sin verificar"
        status.antigravityConnected -> {
            val ver = status.antigravityVersion?.let { " ($it)" } ?: ""
            NexusColors.SuccessGreen to "Antigravity: Activo$ver"
        }
        else -> NexusColors.DangerRed to "Antigravity: Desconectado"
    }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        StatusPill(label = bridgeText, dotColor = bridgeColor)
        StatusPill(label = agText, dotColor = agColor)
    }
}

@Composable
fun ErrorBanner(
    failure: BridgeFailure,
    onDismiss: () -> Unit,
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = NexusColors.DangerRed.copy(alpha = 0.14f)),
        border = BorderStroke(1.dp, NexusColors.DangerRed),
        shape = RoundedCornerShape(14.dp),
    ) {
        Row(
            modifier = Modifier.padding(12.dp),
            verticalAlignment = Alignment.Top,
        ) {
            Icon(
                imageVector = Icons.Outlined.WarningAmber,
                contentDescription = null,
                tint = NexusColors.DangerRed,
                modifier = Modifier.padding(top = 2.dp),
            )
            Spacer(modifier = Modifier.width(10.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = failure.userTitle,
                    fontWeight = FontWeight.Bold,
                    color = Color(0xFFFECACA),
                    fontSize = 14.sp,
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = failure.userMessage,
                    color = NexusColors.TextPrimary,
                    fontSize = 13.sp,
                )
            }
            IconButton(onClick = onDismiss, modifier = Modifier.size(32.dp)) {
                Icon(Icons.Outlined.Close, contentDescription = "Cerrar", tint = NexusColors.TextMuted)
            }
        }
    }
}

@Composable
fun InfoBanner(
    message: String,
    onDismiss: () -> Unit,
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = NexusColors.ElectricBlueDeep.copy(alpha = 0.22f)),
        border = BorderStroke(1.dp, NexusColors.ElectricBlue),
        shape = RoundedCornerShape(14.dp),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = message,
                modifier = Modifier.weight(1f),
                color = NexusColors.TextPrimary,
                fontSize = 13.sp,
            )
            IconButton(onClick = onDismiss, modifier = Modifier.size(30.dp)) {
                Icon(Icons.Outlined.Close, contentDescription = "Cerrar", tint = NexusColors.TextMuted)
            }
        }
    }
}

@Composable
fun ApprovalCard(
    approval: ApprovalDto,
    onAuthorizeOnce: () -> Unit,
    onReject: () -> Unit,
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = NexusColors.WarningAmber.copy(alpha = 0.12f)),
        border = BorderStroke(1.5.dp, NexusColors.WarningAmber),
        shape = RoundedCornerShape(16.dp),
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                text = "Autorización requerida · ${approval.toolName}",
                fontWeight = FontWeight.Bold,
                color = Color(0xFFFDE68A),
                fontSize = 15.sp,
            )
            Text(
                text = approval.title,
                color = NexusColors.TextPrimary,
                fontSize = 14.sp,
            )
            if (approval.expiresAt.isNotBlank()) {
                Text(
                    text = "Expira (denegación segura automática): ${approval.expiresAt}",
                    style = MaterialTheme.typography.labelMedium,
                )
            }
            if (approval.args.isNotEmpty()) {
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = NexusColors.CodeBg,
                    border = BorderStroke(1.dp, NexusColors.BorderSubtle),
                ) {
                    Text(
                        text = approval.args.toString(),
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState())
                            .padding(10.dp),
                        fontFamily = FontFamily.Monospace,
                        fontSize = 12.sp,
                        color = NexusColors.ElectricBlue,
                    )
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Button(
                    onClick = onAuthorizeOnce,
                    modifier = Modifier
                        .weight(1f)
                        .height(50.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = NexusColors.SuccessGreen),
                    shape = RoundedCornerShape(12.dp),
                ) {
                    Text("Autorizar una vez", fontWeight = FontWeight.Bold)
                }
                OutlinedButton(
                    onClick = onReject,
                    modifier = Modifier
                        .weight(1f)
                        .height(50.dp),
                    border = BorderStroke(1.5.dp, NexusColors.DangerRed),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = Color(0xFFFCA5A5)),
                    shape = RoundedCornerShape(12.dp),
                ) {
                    Text("Rechazar", fontWeight = FontWeight.Bold)
                }
            }
        }
    }
}

@Composable
fun CodeBlockMessageContent(content: String) {
    val clipboard = LocalClipboardManager.current
    val blocks = CodeBlockParser.parse(content)
    if (blocks.isEmpty()) {
        val formatted = androidx.compose.runtime.remember(content) { MarkdownFormatter.format(content) }
        Text(text = formatted, style = MaterialTheme.typography.bodyMedium)
        return
    }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        blocks.forEach { block ->
            when (block) {
                is MessageBlock.PlainText -> {
                    val formatted = androidx.compose.runtime.remember(block.text) { MarkdownFormatter.format(block.text) }
                    Text(text = formatted, style = MaterialTheme.typography.bodyMedium)
                }
                is MessageBlock.CodeBlock -> {
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = NexusColors.CodeBg,
                        border = BorderStroke(1.dp, NexusColors.BorderSubtle),
                    ) {
                        Column(modifier = Modifier.fillMaxWidth()) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .background(NexusColors.SurfaceElevated)
                                    .padding(horizontal = 10.dp, vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Text(
                                    text = block.language.ifBlank { "código" },
                                    style = MaterialTheme.typography.labelMedium,
                                    color = NexusColors.ElectricBlue,
                                )
                                IconButton(
                                    onClick = { clipboard.setText(AnnotatedString(block.code)) },
                                    modifier = Modifier.size(28.dp),
                                ) {
                                    Icon(
                                        imageVector = Icons.Outlined.ContentCopy,
                                        contentDescription = "Copiar código",
                                        tint = NexusColors.TextMuted,
                                        modifier = Modifier.size(16.dp),
                                    )
                                }
                            }
                            Text(
                                text = block.code,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .horizontalScroll(rememberScrollState())
                                    .padding(10.dp),
                                fontFamily = FontFamily.Monospace,
                                fontSize = 12.5.sp,
                                lineHeight = 18.sp,
                                color = Color(0xFFE2E8F0),
                            )
                        }
                    }
                }
            }
        }
    }
}

fun jobStatusLabelEs(status: String): String = when (status) {
    "queued" -> "En cola"
    "running" -> "En ejecución"
    "waiting_approval" -> "Esperando autorización"
    "cancelling" -> "Cancelando…"
    "completed" -> "Completado"
    "cancelled" -> "Cancelado"
    "failed" -> "Error"
    "interrupted" -> "Interrumpido (revisar)"
    "paused_after_restart" -> "Pausado tras reinicio"
    else -> status
}

fun formatElapsedEs(seconds: Double?): String {
    if (seconds == null || seconds < 0.0) return "—"
    val total = seconds.toLong()
    val mins = total / 60
    val secs = total % 60
    return if (mins > 0) "${mins}m ${secs}s" else "${secs}s"
}
