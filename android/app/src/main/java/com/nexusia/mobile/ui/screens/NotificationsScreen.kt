package com.nexusia.mobile.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.DoneAll
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nexusia.mobile.notifications.NexusNotificationItem
import com.nexusia.mobile.notifications.NexusNotificationType
import com.nexusia.mobile.notifications.NotificationPreferences
import com.nexusia.mobile.ui.theme.NexusColors
import com.nexusia.mobile.ui.viewmodel.NexusUiState

@Composable
fun NotificationsScreen(
    state: NexusUiState,
    onBack: () -> Unit,
    onOpenNotification: (NexusNotificationItem) -> Unit,
    onMarkRead: (String) -> Unit,
    onMarkAllRead: () -> Unit,
    onDeleteNotification: (String) -> Unit,
    onUpdatePreferences: ((NotificationPreferences) -> NotificationPreferences) -> Unit,
    onToggleBackgroundMonitor: (Boolean) -> Unit,
) {
    var showPreferences by remember { mutableStateOf(false) }
    var onlyUnread by remember { mutableStateOf(false) }
    var selectedType by remember { mutableStateOf<NexusNotificationType?>(null) }
    var selectedProjectFilter by remember { mutableStateOf<String?>(null) }

    val availableProjects = remember(state.notifications) {
        state.notifications.mapNotNull { it.projectName.takeIf { n -> n.isNotBlank() } }.distinct().sorted()
    }

    val filtered = remember(state.notifications, onlyUnread, selectedType, selectedProjectFilter) {
        state.notifications.filter { item ->
            (!onlyUnread || !item.read) &&
                (selectedType == null || item.type == selectedType) &&
                (selectedProjectFilter == null || item.projectName == selectedProjectFilter)
        }
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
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
                        Text("Centro de notificaciones", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                        Text(
                            text = "${state.unreadNotificationsCount} sin leer · ${state.notifications.size} registradas",
                            style = MaterialTheme.typography.labelSmall,
                            color = NexusColors.ElectricBlue,
                        )
                    }
                }
                Row {
                    IconButton(onClick = onMarkAllRead) {
                        Icon(Icons.Outlined.DoneAll, contentDescription = "Marcar todas como leídas", tint = NexusColors.ElectricBlue)
                    }
                    IconButton(onClick = { showPreferences = !showPreferences }) {
                        Icon(
                            Icons.Outlined.Tune,
                            contentDescription = "Preferencias de notificaciones",
                            tint = if (showPreferences) NexusColors.VioletBright else NexusColors.TextMuted,
                        )
                    }
                }
            }
        }

        if (showPreferences) {
            item {
                val prefs = state.notificationPreferences
                Card(
                    colors = CardDefaults.cardColors(containerColor = NexusColors.SurfaceDark),
                    border = BorderStroke(1.dp, NexusColors.BorderSubtle),
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Preferencias y segundo plano", fontWeight = FontWeight.SemiBold, color = NexusColors.VioletBright)
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text("Monitorización en segundo plano", fontSize = 13.sp, fontWeight = FontWeight.Medium)
                                Text(
                                    "Servicio oficial Android (sin micrófono) para recibir avisos con pantalla apagada.",
                                    fontSize = 11.sp,
                                    color = NexusColors.TextMuted,
                                )
                            }
                            Switch(
                                checked = prefs.backgroundMonitorEnabled,
                                onCheckedChange = onToggleBackgroundMonitor,
                            )
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text("Ocultar detalles en pantalla bloqueada", fontSize = 13.sp, fontWeight = FontWeight.Medium)
                                Text(
                                    "Protege contenido sensible y evita aprobaciones accidentales con el teléfono bloqueado.",
                                    fontSize = 11.sp,
                                    color = NexusColors.TextMuted,
                                )
                            }
                            Switch(
                                checked = prefs.hideSensitiveOnLockScreen,
                                onCheckedChange = { v -> onUpdatePreferences { it.copy(hideSensitiveOnLockScreen = v) } },
                            )
                        }
                        Spacer(Modifier.height(4.dp))
                        Text("Tipos de evento activos", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = NexusColors.ElectricBlue)
                        NexusNotificationType.entries.forEach { t ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(t.labelEs, fontSize = 12.sp)
                                Switch(
                                    checked = prefs.isTypeEnabled(t),
                                    onCheckedChange = { enabled ->
                                        onUpdatePreferences { cur ->
                                            val next = cur.enabledTypes.toMutableMap()
                                            next[t.name] = enabled
                                            cur.copy(enabledTypes = next)
                                        }
                                    },
                                )
                            }
                        }
                    }
                }
            }
        }

        // Filtros rápidos
        item {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    FilterChip(
                        selected = onlyUnread,
                        onClick = { onlyUnread = !onlyUnread },
                        label = { Text("Solo pendientes") },
                    )
                    FilterChip(
                        selected = selectedType == null,
                        onClick = { selectedType = null },
                        label = { Text("Todos los tipos") },
                    )
                    listOf(
                        NexusNotificationType.APPROVAL_PENDING,
                        NexusNotificationType.JOB_COMPLETED,
                        NexusNotificationType.JOB_FAILED,
                        NexusNotificationType.ACTIVITY_CONFLICT,
                        NexusNotificationType.CONTEXT_UPDATED,
                        NexusNotificationType.CONNECTION_LOST,
                    ).forEach { t ->
                        FilterChip(
                            selected = selectedType == t,
                            onClick = { selectedType = if (selectedType == t) null else t },
                            label = { Text(t.labelEs) },
                        )
                    }
                }
                if (availableProjects.size > 1) {
                    Row(
                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        FilterChip(
                            selected = selectedProjectFilter == null,
                            onClick = { selectedProjectFilter = null },
                            label = { Text("Todos los proyectos") },
                        )
                        availableProjects.forEach { proj ->
                            FilterChip(
                                selected = selectedProjectFilter == proj,
                                onClick = { selectedProjectFilter = if (selectedProjectFilter == proj) null else proj },
                                label = { Text(proj) },
                            )
                        }
                    }
                }
            }
        }

        if (filtered.isEmpty()) {
            item {
                Card(
                    colors = CardDefaults.cardColors(containerColor = NexusColors.SurfaceDark),
                    border = BorderStroke(1.dp, NexusColors.BorderSubtle),
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        modifier = Modifier.padding(20.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Icon(Icons.Outlined.Notifications, contentDescription = null, tint = NexusColors.TextMuted, modifier = Modifier.size(28.dp))
                        Text("No hay notificaciones con este filtro.", color = NexusColors.TextMuted, fontSize = 13.sp)
                    }
                }
            }
        } else {
            items(filtered, key = { it.id }) { item ->
                val accent = when (item.type) {
                    NexusNotificationType.APPROVAL_PENDING, NexusNotificationType.ACTIVITY_CONFLICT -> NexusColors.WarningAmber
                    NexusNotificationType.JOB_FAILED, NexusNotificationType.CONNECTION_LOST -> NexusColors.DangerRed
                    NexusNotificationType.JOB_COMPLETED, NexusNotificationType.CONNECTION_RESTORED -> NexusColors.SuccessGreen
                    else -> NexusColors.ElectricBlue
                }
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onOpenNotification(item) },
                    shape = RoundedCornerShape(14.dp),
                    colors = CardDefaults.cardColors(
                        containerColor = if (item.read) NexusColors.SurfaceDark else NexusColors.SurfaceElevated
                    ),
                    border = BorderStroke(
                        width = if (item.read) 1.dp else 1.5.dp,
                        color = if (item.read) NexusColors.BorderSubtle else accent.copy(alpha = 0.7f),
                    ),
                ) {
                    Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Surface(
                                shape = RoundedCornerShape(6.dp),
                                color = accent.copy(alpha = 0.16f),
                            ) {
                                Text(
                                    text = item.type.labelEs,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = accent,
                                )
                            }
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                if (!item.read) {
                                    TextButton(onClick = { onMarkRead(item.id) }) {
                                        Text("Leída", fontSize = 11.sp, color = NexusColors.ElectricBlue)
                                    }
                                }
                                IconButton(
                                    onClick = { onDeleteNotification(item.id) },
                                    modifier = Modifier.size(30.dp),
                                ) {
                                    Icon(Icons.Outlined.DeleteOutline, contentDescription = "Eliminar notificación", tint = NexusColors.TextMuted, modifier = Modifier.size(16.dp))
                                }
                            }
                        }
                        Text(item.title, fontWeight = FontWeight.SemiBold, fontSize = 13.5.sp)
                        Text(item.body, fontSize = 12.sp, color = NexusColors.TextMuted)
                        Text(item.createdAt, fontSize = 10.sp, color = NexusColors.TextMuted)
                    }
                }
            }
        }
    }
}
