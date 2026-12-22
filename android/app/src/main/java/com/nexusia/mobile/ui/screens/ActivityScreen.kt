package com.nexusia.mobile.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ArrowDownward
import androidx.compose.material.icons.outlined.ArrowUpward
import androidx.compose.material.icons.outlined.Refresh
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nexusia.mobile.data.model.JobDto
import com.nexusia.mobile.ui.components.ApprovalCard
import com.nexusia.mobile.ui.components.formatElapsedEs
import com.nexusia.mobile.ui.components.jobStatusLabelEs
import com.nexusia.mobile.ui.theme.NexusColors
import com.nexusia.mobile.ui.viewmodel.NexusUiState

@Composable
fun ActivityScreen(
    state: NexusUiState,
    onRefresh: () -> Unit,
    onAuthorizeOnce: (String) -> Unit,
    onRejectApproval: (String) -> Unit,
    onCancelJob: (String) -> Unit,
    onMoveQueuedJob: (jobId: String, moveUp: Boolean) -> Unit,
    onUpdateConcurrency: (Int) -> Unit,
    onAcknowledgeRecovery: (jobId: String, resumeIfPaused: Boolean) -> Unit,
) {
    val runningJobs = state.runningJobs
    val queuedJobs = state.queuedJobs
    val recoveryJobs = state.recoveryRequiredJobs
    val completedJobs = state.jobs.filter { it.status == "completed" }
    val cancelledJobs = state.jobs.filter { (it.status == "cancelled" || it.status == "interrupted") && !it.recoveryRequired }
    val failedJobs = state.jobs.filter { it.status == "failed" }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("Centro de actividad", style = MaterialTheme.typography.headlineSmall)
                IconButton(onClick = onRefresh) {
                    Icon(Icons.Outlined.Refresh, contentDescription = "Actualizar", tint = NexusColors.ElectricBlue)
                }
            }
        }

        // Resumen de concurrencia multi-proyecto (sin porcentajes ficticios)
        item {
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(16.dp),
                colors = CardDefaults.cardColors(containerColor = NexusColors.SurfaceDark),
                border = BorderStroke(1.dp, NexusColors.BorderSubtle),
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column {
                            Text("Concurrencia entre proyectos independientes", fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                            Text(
                                text = "En ejecución: ${runningJobs.size}/${state.queueState.maxConcurrentJobs} · En cola: ${queuedJobs.size}",
                                style = MaterialTheme.typography.labelMedium,
                            )
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                            OutlinedButton(
                                onClick = { onUpdateConcurrency((state.queueState.maxConcurrentJobs - 1).coerceAtLeast(1)) },
                                enabled = state.isConfigured && state.queueState.maxConcurrentJobs > 1,
                                shape = RoundedCornerShape(8.dp),
                            ) { Text("-") }
                            Text("${state.queueState.maxConcurrentJobs}", fontWeight = FontWeight.Bold)
                            OutlinedButton(
                                onClick = { onUpdateConcurrency((state.queueState.maxConcurrentJobs + 1).coerceAtMost(4)) },
                                enabled = state.isConfigured && state.queueState.maxConcurrentJobs < 4,
                                shape = RoundedCornerShape(8.dp),
                            ) { Text("+") }
                        }
                    }
                    Text(
                        text = "Los proyectos con rutas solapadas se ejecutan siempre de forma secuencial para evitar conflictos de archivos.",
                        fontSize = 11.sp,
                        color = NexusColors.TextMuted,
                    )
                }
            }
        }

        // 0. Trabajos que requieren intervención tras reinicio (jamás se repiten automáticamente)
        if (recoveryJobs.isNotEmpty()) {
            item {
                Text(
                    text = "Requieren revisión tras reinicio (${recoveryJobs.size})",
                    style = MaterialTheme.typography.titleMedium,
                    color = NexusColors.WarningAmber,
                )
            }
            items(recoveryJobs, key = { "rec-${it.id}" }) { job ->
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(14.dp),
                    colors = CardDefaults.cardColors(containerColor = NexusColors.WarningAmber.copy(alpha = 0.10f)),
                    border = BorderStroke(1.5.dp, NexusColors.WarningAmber),
                ) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            text = "${jobStatusLabelEs(job.status)} · ${job.projectName.ifBlank { job.projectId }}",
                            fontWeight = FontWeight.Bold,
                            color = NexusColors.WarningAmber,
                            fontSize = 13.sp,
                        )
                        Text(job.instructionText, fontSize = 14.sp)
                        if (!job.errorMessage.isNullOrBlank()) {
                            Text(job.errorMessage, style = MaterialTheme.typography.labelMedium)
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (job.status == "paused_after_restart") {
                                Button(
                                    onClick = { onAcknowledgeRecovery(job.id, true) },
                                    modifier = Modifier.weight(1f),
                                    colors = ButtonDefaults.buttonColors(containerColor = NexusColors.VioletPrimary),
                                    shape = RoundedCornerShape(10.dp),
                                ) { Text("Reanudar en cola") }
                            }
                            OutlinedButton(
                                onClick = { onAcknowledgeRecovery(job.id, false) },
                                modifier = Modifier.weight(1f),
                                shape = RoundedCornerShape(10.dp),
                            ) { Text("Marcar revisado") }
                        }
                    }
                }
            }
        }

        // 1. Solicitudes de autorización pendientes (manuales, sin autoaprobación global)
        item {
            Text(
                text = "Autorizaciones pendientes (${state.pendingApprovals.size})",
                style = MaterialTheme.typography.titleMedium,
                color = if (state.pendingApprovals.isNotEmpty()) NexusColors.WarningAmber else NexusColors.TextMuted,
            )
        }
        if (state.pendingApprovals.isEmpty()) {
            item {
                Text("No hay solicitudes pendientes de autorización.", style = MaterialTheme.typography.labelMedium)
            }
        } else {
            items(state.pendingApprovals, key = { it.id }) { approval ->
                ApprovalCard(
                    approval = approval,
                    onAuthorizeOnce = { onAuthorizeOnce(approval.id) },
                    onReject = { onRejectApproval(approval.id) },
                )
            }
        }

        // 2. Trabajos en ejecución (multi-proyecto simultáneo)
        item {
            Spacer(modifier = Modifier.height(4.dp))
            Text("Trabajos en ejecución (${runningJobs.size})", style = MaterialTheme.typography.titleMedium)
        }
        if (runningJobs.isEmpty()) {
            item {
                Text("No hay agentes ejecutándose ahora mismo.", style = MaterialTheme.typography.labelMedium)
            }
        } else {
            items(runningJobs, key = { it.id }) { job ->
                JobActivityCard(job = job, onCancel = { onCancelJob(job.id) })
            }
        }

        // 3. Cola persistente de trabajos pendientes (reordenable y cancelable)
        item {
            Spacer(modifier = Modifier.height(4.dp))
            Text("Cola de trabajos (${queuedJobs.size})", style = MaterialTheme.typography.titleMedium)
        }
        if (queuedJobs.isEmpty()) {
            item {
                Text("La cola de instrucciones está vacía.", style = MaterialTheme.typography.labelMedium)
            }
        } else {
            itemsIndexed(queuedJobs, key = { _, j -> "q-${j.id}" }) { index, job ->
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(14.dp),
                    colors = CardDefaults.cardColors(containerColor = NexusColors.SurfaceDark),
                    border = BorderStroke(1.dp, NexusColors.VioletPrimary.copy(alpha = 0.6f)),
                ) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = "#${index + 1} en cola · ${job.projectName.ifBlank { job.projectId }}",
                                fontWeight = FontWeight.SemiBold,
                                color = NexusColors.VioletBright,
                                fontSize = 13.sp,
                            )
                            Row {
                                IconButton(
                                    onClick = { onMoveQueuedJob(job.id, true) },
                                    enabled = index > 0,
                                    modifier = Modifier.size(30.dp),
                                ) {
                                    Icon(Icons.Outlined.ArrowUpward, contentDescription = "Subir en cola", modifier = Modifier.size(18.dp))
                                }
                                IconButton(
                                    onClick = { onMoveQueuedJob(job.id, false) },
                                    enabled = index < queuedJobs.lastIndex,
                                    modifier = Modifier.size(30.dp),
                                ) {
                                    Icon(Icons.Outlined.ArrowDownward, contentDescription = "Bajar en cola", modifier = Modifier.size(18.dp))
                                }
                            }
                        }
                        if (job.conversationTitle.isNotBlank()) {
                            Text("Conversación: ${job.conversationTitle}", fontSize = 12.sp, color = NexusColors.TextMuted)
                        }
                        Text(job.instructionText, fontSize = 14.sp, maxLines = 3)
                        OutlinedButton(
                            onClick = { onCancelJob(job.id) },
                            modifier = Modifier.fillMaxWidth(),
                            border = BorderStroke(1.dp, NexusColors.DangerRed),
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = Color(0xFFFCA5A5)),
                            shape = RoundedCornerShape(10.dp),
                        ) {
                            Text("Cancelar de la cola")
                        }
                    }
                }
            }
        }

        // 4. Errores
        if (failedJobs.isNotEmpty()) {
            item {
                Spacer(modifier = Modifier.height(4.dp))
                Text("Errores (${failedJobs.size})", style = MaterialTheme.typography.titleMedium, color = NexusColors.DangerRed)
            }
            items(failedJobs, key = { it.id }) { job ->
                JobActivityCard(job = job, onCancel = null)
            }
        }

        // 5. Cancelados / interrumpidos
        if (cancelledJobs.isNotEmpty()) {
            item {
                Spacer(modifier = Modifier.height(4.dp))
                Text("Cancelados / interrumpidos (${cancelledJobs.size})", style = MaterialTheme.typography.titleMedium)
            }
            items(cancelledJobs.take(15), key = { it.id }) { job ->
                JobActivityCard(job = job, onCancel = null)
            }
        }

        // 6. Completados
        item {
            Spacer(modifier = Modifier.height(4.dp))
            Text("Completados (${completedJobs.size})", style = MaterialTheme.typography.titleMedium)
        }
        if (completedJobs.isEmpty()) {
            item {
                Text("Aún no hay trabajos completados registrados.", style = MaterialTheme.typography.labelMedium)
            }
        } else {
            items(completedJobs.take(20), key = { it.id }) { job ->
                JobActivityCard(job = job, onCancel = null)
            }
        }
    }
}

@Composable
private fun JobActivityCard(
    job: JobDto,
    onCancel: (() -> Unit)?,
) {
    val badgeColor = when (job.status) {
        "completed" -> NexusColors.SuccessGreen
        "failed" -> NexusColors.DangerRed
        "cancelled", "interrupted" -> NexusColors.TextMuted
        "waiting_approval" -> NexusColors.WarningAmber
        else -> NexusColors.ElectricBlue
    }
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(containerColor = NexusColors.SurfaceDark),
        border = BorderStroke(1.dp, NexusColors.BorderSubtle),
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = badgeColor.copy(alpha = 0.18f),
                ) {
                    Text(
                        text = jobStatusLabelEs(job.status),
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = badgeColor,
                    )
                }
                Text(
                    text = "Duración: ${formatElapsedEs(job.elapsedSeconds)}",
                    style = MaterialTheme.typography.labelMedium,
                    color = NexusColors.ElectricBlue,
                )
            }

            Text(
                text = "${job.projectName.ifBlank { job.projectId }}${if (job.conversationTitle.isNotBlank()) " · ${job.conversationTitle}" else ""}",
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                color = NexusColors.VioletBright,
            )

            Text(
                text = job.instructionText.ifBlank { "Instrucción (${job.id.take(8)})" },
                fontSize = 14.sp,
                maxLines = 3,
            )

            val metaParts = buildList {
                job.model?.takeIf { it.isNotBlank() }?.let { add("Modelo: $it") }
                job.mode?.takeIf { it.isNotBlank() }?.let { add("Modo: $it") }
                job.reasoningEffort?.takeIf { it.isNotBlank() }?.let { add("Razonamiento: $it") }
                add("Origen: ${job.inputSource}")
            }
            Text(metaParts.joinToString(" · "), fontSize = 11.5.sp, color = NexusColors.TextMuted)

            if (job.toolsUsed.isNotEmpty()) {
                Text(
                    text = "Herramientas: ${job.toolsUsed.joinToString(", ")}",
                    fontSize = 11.5.sp,
                    color = NexusColors.ElectricBlue,
                )
            }
            if (job.lastEventSummary.isNotBlank()) {
                Text(
                    text = "Último evento: ${job.lastEventSummary}",
                    fontSize = 11.5.sp,
                    color = NexusColors.TextMuted,
                    maxLines = 2,
                )
            }
            if (!job.errorMessage.isNullOrBlank()) {
                Text(
                    text = "Detalle: ${job.errorMessage}",
                    fontSize = 12.sp,
                    color = Color(0xFFFCA5A5),
                )
            }
            if (onCancel != null) {
                Spacer(modifier = Modifier.height(4.dp))
                OutlinedButton(
                    onClick = onCancel,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(46.dp),
                    border = BorderStroke(1.5.dp, NexusColors.DangerRed),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = Color(0xFFFCA5A5)),
                    shape = RoundedCornerShape(12.dp),
                ) {
                    Text("Cancelar trabajo", fontWeight = FontWeight.Bold)
                }
            }
        }
    }
}
