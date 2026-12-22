package com.nexusia.mobile.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.ChatBubbleOutline
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.CompareArrows
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Security
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nexusia.mobile.data.model.WorkspaceActivityGuardDto
import com.nexusia.mobile.ui.theme.NexusColors
import com.nexusia.mobile.ui.viewmodel.NexusUiState

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ProjectSummaryScreen(
    state: NexusUiState,
    onBack: () -> Unit,
    onRefresh: () -> Unit,
    onContinueDevelopment: (projectId: String) -> Unit,
    onContinueByVoice: (projectId: String) -> Unit,
    onUpdateContext: (projectId: String) -> Unit,
    onOpenFiles: (projectId: String) -> Unit,
    onOpenConversations: (projectId: String) -> Unit,
    onOpenGitChanges: (projectId: String) -> Unit,
    onRequestActivatePreview: (projectId: String) -> Unit,
    onConfirmActivate: (projectId: String) -> Unit,
    onDismissActivatePreview: () -> Unit,
    onDeactivateContinuity: (projectId: String) -> Unit,
    onConfirmContinueDespiteActivity: (projectId: String, instruction: String, inputSource: String) -> Unit,
    onDismissActivityOverride: () -> Unit,
) {
    val cont = state.continuity
    val summary = cont.summary
    val projectId = cont.projectId ?: state.selectedProjectId ?: ""

    // Diálogo obligatorio de vista previa de archivos antes de activar continuidad
    if (cont.showActivationPreviewDialog && cont.activationPreview != null) {
        val pv = cont.activationPreview
        AlertDialog(
            onDismissRequest = onDismissActivatePreview,
            containerColor = NexusColors.SurfaceDark,
            title = { Text("Activar continuidad en ${pv.projectName}") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "Se crearán o integrarán estos archivos sin sobrescribir configuraciones existentes:",
                        style = MaterialTheme.typography.bodySmall,
                        color = NexusColors.TextMuted,
                    )
                    pv.files.forEach { f ->
                        val actionLabel = when (f.action) {
                            "create" -> "CREAR"
                            "merge_non_destructive" -> "FUSIONAR (con backup)"
                            else -> "CONSERVAR"
                        }
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = NexusColors.SurfaceElevated,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Column(modifier = Modifier.padding(8.dp)) {
                                Text(
                                    "$actionLabel · ${f.path}",
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = NexusColors.ElectricBlue,
                                )
                                Text(f.description, fontSize = 11.sp, color = NexusColors.TextMuted)
                            }
                        }
                    }
                    pv.warnings.forEach { w ->
                        Text("Aviso: $w", fontSize = 11.sp, color = NexusColors.WarningAmber)
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { onConfirmActivate(pv.projectId) }) {
                    Text("Autorizar y activar", color = NexusColors.ElectricBlue, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = onDismissActivatePreview) { Text("Cancelar") }
            },
        )
    }

    // Diálogo de confirmación explícita ante bloqueo preventivo de WorkspaceActivityGuard
    val pendingOverride = cont.pendingActivityOverrideInstruction
    if (pendingOverride != null && projectId.isNotBlank()) {
        AlertDialog(
            onDismissRequest = onDismissActivityOverride,
            containerColor = NexusColors.SurfaceDark,
            title = { Text("Actividad concurrente detectada") },
            text = {
                Text(
                    "WorkspaceActivityGuard ha bloqueado preventivamente las escrituras porque existe actividad " +
                        "de Antigravity Desktop o modificaciones recientes en el proyecto. " +
                        "Puedes consultar archivos en solo lectura o confirmar explícitamente si deseas continuar.",
                    style = MaterialTheme.typography.bodySmall,
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    onConfirmContinueDespiteActivity(
                        projectId,
                        pendingOverride,
                        cont.pendingActivityOverrideInputSource,
                    )
                }) {
                    Text("Continuar bajo mi responsabilidad", color = NexusColors.WarningAmber, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = onDismissActivityOverride) { Text("Cancelar") }
            },
        )
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // Cabecera
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "Volver")
                    }
                    Column {
                        Text(
                            text = summary?.projectName ?: state.selectedProject?.displayName ?: "Resumen del proyecto",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                        )
                        Text(
                            text = "Continuidad Desktop ↔ Nexus IA",
                            style = MaterialTheme.typography.labelSmall,
                            color = NexusColors.ElectricBlue,
                        )
                    }
                }
                IconButton(onClick = onRefresh) {
                    Icon(Icons.Outlined.Refresh, contentDescription = "Actualizar resumen")
                }
            }
        }

        if (cont.isLoading && summary == null) {
            item {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(24.dp),
                    horizontalArrangement = Arrangement.Center,
                ) {
                    CircularProgressIndicator(color = NexusColors.ElectricBlue)
                }
            }
            return@LazyColumn
        }

        if (summary == null) {
            item {
                Text("Selecciona un proyecto para ver su resumen de desarrollo.", color = NexusColors.TextMuted)
            }
            return@LazyColumn
        }

        // Tarjeta de estado de contexto + WorkspaceActivityGuard
        item {
            Card(
                colors = CardDefaults.cardColors(containerColor = NexusColors.SurfaceDark),
                border = BorderStroke(1.dp, NexusColors.BorderSubtle),
                shape = RoundedCornerShape(16.dp),
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        ContextHealthChip(summary.contextStatus)
                        ActivityGuardBadge(summary.activityGuard)
                    }

                    val originLabel = when (summary.updatedBy) {
                        "desktop" -> "Antigravity Desktop"
                        "ide" -> "Antigravity IDE"
                        "nexus_ia" -> "Nexus IA Mobile"
                        "handoff" -> "Manual (/handoff)"
                        else -> summary.updatedBy
                    }
                    Text(
                        text = "Última actualización: ${summary.updatedAt ?: "Sin registrar"} · Origen: $originLabel (rev. #${summary.revision})",
                        style = MaterialTheme.typography.labelSmall,
                        color = NexusColors.TextMuted,
                    )
                    Text(
                        text = "Última actividad en disco: ${summary.lastActivityAt ?: "Desconocida"}",
                        style = MaterialTheme.typography.labelSmall,
                        color = NexusColors.TextMuted,
                    )

                    if (summary.gitIsRepo) {
                        Text(
                            text = "Git: rama ${summary.gitBranch} · ${summary.gitChangedCount} cambios pendientes",
                            style = MaterialTheme.typography.labelSmall,
                            color = NexusColors.ElectricBlue,
                        )
                    }

                    // Advertencias de contexto desactualizado / incompleto / sospechoso
                    summary.warnings.forEach { warn ->
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = NexusColors.WarningAmber.copy(alpha = 0.14f),
                            border = BorderStroke(1.dp, NexusColors.WarningAmber.copy(alpha = 0.45f)),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Row(
                                modifier = Modifier.padding(8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Icon(Icons.Outlined.WarningAmber, contentDescription = null, tint = NexusColors.WarningAmber, modifier = Modifier.size(16.dp))
                                Text(warn, fontSize = 11.sp, color = Color(0xFFFDE68A))
                            }
                        }
                    }

                    // Aviso honesto de WorkspaceActivityGuard
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = NexusColors.SurfaceElevated,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(modifier = Modifier.padding(8.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                Icon(Icons.Outlined.Security, contentDescription = null, tint = NexusColors.ElectricBlue, modifier = Modifier.size(15.dp))
                                Text(summary.activityGuard.label, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                            }
                            Text(summary.activityGuard.detail, fontSize = 11.sp, color = NexusColors.TextMuted)
                            Text(summary.activityGuard.limitationNotice, fontSize = 10.sp, color = NexusColors.TextMuted)
                        }
                    }
                }
            }
        }

        // Acciones principales
        item {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Button(
                        onClick = { onContinueDevelopment(summary.projectId) },
                        enabled = !cont.isMutating,
                        modifier = Modifier.weight(1f),
                        colors = ButtonDefaults.buttonColors(containerColor = NexusColors.VioletPrimary),
                        shape = RoundedCornerShape(12.dp),
                    ) {
                        Icon(Icons.Outlined.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Continuar desarrollo", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                    }
                    Button(
                        onClick = { onContinueByVoice(summary.projectId) },
                        enabled = !cont.isMutating,
                        modifier = Modifier.weight(1f),
                        colors = ButtonDefaults.buttonColors(containerColor = NexusColors.ElectricBlue),
                        shape = RoundedCornerShape(12.dp),
                    ) {
                        Icon(Icons.Outlined.Mic, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Continuar por voz", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = NexusColors.DeepSpace)
                    }
                }

                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    if (summary.continuityEnabled) {
                        OutlinedButton(
                            onClick = { onUpdateContext(summary.projectId) },
                            enabled = !cont.isMutating,
                            shape = RoundedCornerShape(10.dp),
                        ) {
                            Icon(Icons.Outlined.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Actualizar contexto", fontSize = 12.sp)
                        }
                    }
                    OutlinedButton(
                        onClick = { onOpenFiles(summary.projectId) },
                        shape = RoundedCornerShape(10.dp),
                    ) {
                        Icon(Icons.Outlined.FolderOpen, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Archivos", fontSize = 12.sp)
                    }
                    OutlinedButton(
                        onClick = { onOpenConversations(summary.projectId) },
                        shape = RoundedCornerShape(10.dp),
                    ) {
                        Icon(Icons.Outlined.ChatBubbleOutline, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Conversaciones", fontSize = 12.sp)
                    }
                    if (summary.gitIsRepo) {
                        OutlinedButton(
                            onClick = { onOpenGitChanges(summary.projectId) },
                            shape = RoundedCornerShape(10.dp),
                        ) {
                            Icon(Icons.Outlined.CompareArrows, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Cambios Git", fontSize = 12.sp)
                        }
                    }
                    if (!summary.continuityEnabled) {
                        OutlinedButton(
                            onClick = { onRequestActivatePreview(summary.projectId) },
                            enabled = !cont.isMutating,
                            border = BorderStroke(1.dp, NexusColors.ElectricBlue),
                            shape = RoundedCornerShape(10.dp),
                        ) {
                            Text("Activar continuidad del proyecto", fontSize = 12.sp, color = NexusColors.ElectricBlue)
                        }
                    } else {
                        OutlinedButton(
                            onClick = { onDeactivateContinuity(summary.projectId) },
                            enabled = !cont.isMutating,
                            border = BorderStroke(1.dp, NexusColors.DangerRed.copy(alpha = 0.6f)),
                            shape = RoundedCornerShape(10.dp),
                        ) {
                            Text("Desactivar continuidad", fontSize = 12.sp, color = Color(0xFFFCA5A5))
                        }
                    }
                }
            }
        }

        // Objetivo actual y estado real
        item {
            SectionCard(title = "Objetivo actual y estado del desarrollo") {
                Text(
                    text = summary.currentObjective.ifBlank { "Sin objetivo actual registrado todavía." },
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                )
                if (summary.workStatus.isNotBlank()) {
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = "Estado: ${summary.workStatus}",
                        style = MaterialTheme.typography.bodySmall,
                        color = NexusColors.TextMuted,
                    )
                }
                if (summary.nextStep.isNotBlank()) {
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = "Siguiente paso recomendado: ${summary.nextStep}",
                        style = MaterialTheme.typography.bodySmall,
                        color = NexusColors.ElectricBlue,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }
        }

        // Tareas pendientes
        item {
            SectionCard(title = "Tareas pendientes (${summary.pendingTasks.size})") {
                if (summary.pendingTasks.isEmpty()) {
                    Text("No hay tareas pendientes registradas.", style = MaterialTheme.typography.bodySmall, color = NexusColors.TextMuted)
                } else {
                    summary.pendingTasks.forEach { task ->
                        Text("• $task", style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }

        // Tareas completadas
        item {
            SectionCard(title = "Tareas completadas (${summary.completedTasks.size})") {
                if (summary.completedTasks.isEmpty()) {
                    Text("Sin tareas completadas registradas todavía.", style = MaterialTheme.typography.bodySmall, color = NexusColors.TextMuted)
                } else {
                    summary.completedTasks.forEach { task ->
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Icon(Icons.Outlined.CheckCircle, contentDescription = null, tint = NexusColors.SuccessGreen, modifier = Modifier.size(14.dp))
                            Text(task, style = MaterialTheme.typography.bodySmall, color = NexusColors.TextMuted)
                        }
                    }
                }
            }
        }

        // Trabajos recientes de Nexus IA
        if (summary.recentJobs.isNotEmpty()) {
            item {
                SectionCard(title = "Trabajos recientes de Nexus IA") {
                    summary.recentJobs.forEach { job ->
                        Text(
                            text = "[${job.status}] ${job.instructionText}",
                            style = MaterialTheme.typography.bodySmall,
                            color = NexusColors.TextMuted,
                            maxLines = 2,
                        )
                    }
                }
            }
        }

        item { Spacer(Modifier.height(16.dp)) }
    }
}

@Composable
private fun SectionCard(
    title: String,
    content: @Composable () -> Unit,
) {
    Card(
        colors = CardDefaults.cardColors(containerColor = NexusColors.SurfaceDark),
        border = BorderStroke(1.dp, NexusColors.BorderSubtle),
        shape = RoundedCornerShape(14.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, color = NexusColors.VioletBright)
            content()
        }
    }
}

@Composable
private fun ContextHealthChip(status: String) {
    val (label, color) = when (status) {
        "fresh" -> "Contexto actualizado" to NexusColors.SuccessGreen
        "stale" -> "Contexto desactualizado" to NexusColors.WarningAmber
        "incomplete" -> "Contexto incompleto" to NexusColors.WarningAmber
        "suspicious" -> "Contexto sospechoso" to NexusColors.DangerRed
        else -> "Sin continuidad" to NexusColors.TextMuted
    }
    Surface(
        shape = RoundedCornerShape(999.dp),
        color = color.copy(alpha = 0.16f),
        border = BorderStroke(1.dp, color.copy(alpha = 0.5f)),
    ) {
        Text(
            text = label,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold,
            color = color,
        )
    }
}

@Composable
private fun ActivityGuardBadge(guard: WorkspaceActivityGuardDto) {
    val color = when (guard.state) {
        "conflict_detected" -> NexusColors.DangerRed
        "desktop_confirmed" -> NexusColors.WarningAmber
        "possible_external" -> NexusColors.WarningAmber
        "nexus_confirmed" -> NexusColors.ElectricBlue
        "none_detected" -> NexusColors.SuccessGreen
        else -> NexusColors.TextMuted
    }
    Surface(
        shape = RoundedCornerShape(999.dp),
        color = color.copy(alpha = 0.14f),
        border = BorderStroke(1.dp, color.copy(alpha = 0.5f)),
    ) {
        Text(
            text = guard.label,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
            fontSize = 10.sp,
            fontWeight = FontWeight.Medium,
            color = color,
        )
    }
}
