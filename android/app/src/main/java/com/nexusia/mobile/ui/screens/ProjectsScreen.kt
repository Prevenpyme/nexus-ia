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
import androidx.compose.material.icons.outlined.AccountTree
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Archive
import androidx.compose.material.icons.outlined.ChatBubbleOutline
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.CloudDownload
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Star
import androidx.compose.material.icons.outlined.StarBorder
import androidx.compose.material.icons.outlined.Unarchive
import androidx.compose.material3.AlertDialog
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nexusia.mobile.data.model.ConversationDto
import com.nexusia.mobile.data.model.ProjectDto
import com.nexusia.mobile.ui.theme.NexusColors
import com.nexusia.mobile.ui.viewmodel.NexusUiState

private enum class ProjectFilterMode(val labelEs: String) {
    ALL("Todos"),
    FAVORITES("Favoritos"),
    ACTIVE("Activos"),
    RECENT("Recientes"),
}

private enum class ProjectsTopTab(val labelEs: String) {
    PROJECTS("Proyectos"),
    CONVERSATIONS("Conversaciones"),
}

@Composable
fun ProjectsScreen(
    state: NexusUiState,
    onRefresh: () -> Unit,
    onSelectProject: (String) -> Unit,
    onOpenProjectChat: (String) -> Unit = {},
    onOpenProjectSummary: (String) -> Unit,
    onExploreProject: (String) -> Unit,
    onUpdateProjectPrefs: (projectId: String, alias: String?, favorite: Boolean?) -> Unit,
    onDiscoverAcpConversations: (String) -> Unit,
    onSelectConversation: (String) -> Unit,
    onCreateConversation: (title: String?, mode: String) -> Unit,
    onUpdateConversation: (convId: String, title: String?, favorite: Boolean?, archived: Boolean?) -> Unit,
    onForkConversation: (String) -> Unit,
    onDeleteConversation: (String) -> Unit,
    onUpdateConversationFilters: (includeArchived: Boolean, favoriteOnly: Boolean, query: String, searchInMessages: Boolean) -> Unit,
) {
    var activeTopTab by remember { mutableStateOf(ProjectsTopTab.PROJECTS) }
    var projectQuery by remember { mutableStateOf("") }
    var projectFilter by remember { mutableStateOf(ProjectFilterMode.ALL) }
    var editingAliasProject by remember { mutableStateOf<ProjectDto?>(null) }
    var aliasInput by remember { mutableStateOf("") }

    var showCreateConvDialog by remember { mutableStateOf(false) }
    var newConvTitle by remember { mutableStateOf("") }
    var newConvMode by remember { mutableStateOf(state.selectedMode) }

    var renamingConv by remember { mutableStateOf<ConversationDto?>(null) }
    var renameInput by remember { mutableStateOf("") }

    var deletingConv by remember { mutableStateOf<ConversationDto?>(null) }

    val filteredProjects = remember(state.projects, projectQuery, projectFilter) {
        val q = projectQuery.trim().lowercase()
        state.projects
            .filter { p ->
                val matchesQ = q.isEmpty() ||
                    p.name.lowercase().contains(q) ||
                    p.alias.lowercase().contains(q) ||
                    p.description.lowercase().contains(q) ||
                    p.id.lowercase().contains(q)
                val matchesFilter = when (projectFilter) {
                    ProjectFilterMode.ALL -> true
                    ProjectFilterMode.FAVORITES -> p.favorite
                    ProjectFilterMode.ACTIVE -> p.busy || p.activeJobsCount > 0 || p.queuedJobsCount > 0 || p.pendingApprovalsCount > 0
                    ProjectFilterMode.RECENT -> true
                }
                matchesQ && matchesFilter
            }
            .let { list ->
                when (projectFilter) {
                    ProjectFilterMode.RECENT -> list.sortedByDescending { it.lastAccessedAt ?: it.lastActivityAt ?: "" }
                    else -> list.sortedWith(
                        compareByDescending<ProjectDto> { it.favorite }
                            .thenByDescending { it.pendingApprovalsCount > 0 }
                            .thenByDescending { it.activeJobsCount }
                            .thenByDescending { it.lastActivityAt ?: "" }
                    )
                }
            }
    }

    // Diálogo editar alias del proyecto
    editingAliasProject?.let { proj ->
        AlertDialog(
            onDismissRequest = { editingAliasProject = null },
            containerColor = NexusColors.SurfaceDark,
            title = { Text("Alias personalizado") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Proyecto autorizado: ${proj.name}", style = MaterialTheme.typography.labelMedium)
                    OutlinedTextField(
                        value = aliasInput,
                        onValueChange = { aliasInput = it },
                        singleLine = true,
                        label = { Text("Alias (también usable por voz)") },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    onUpdateProjectPrefs(proj.id, aliasInput.trim(), null)
                    editingAliasProject = null
                }) { Text("Guardar", color = NexusColors.ElectricBlue) }
            },
            dismissButton = {
                TextButton(onClick = { editingAliasProject = null }) { Text("Cancelar") }
            },
        )
    }

    // Diálogo crear conversación con modo seguro (default / plan)
    if (showCreateConvDialog) {
        AlertDialog(
            onDismissRequest = { showCreateConvDialog = false },
            containerColor = NexusColors.SurfaceDark,
            title = { Text("Nueva conversación ACP") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(
                        value = newConvTitle,
                        onValueChange = { newConvTitle = it },
                        singleLine = true,
                        label = { Text("Título (opcional)") },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Text("Modo seguro de ejecución", style = MaterialTheme.typography.labelMedium)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(
                            selected = newConvMode == "default",
                            onClick = { newConvMode = "default" },
                            label = { Text("Con autorizaciones") },
                        )
                        FilterChip(
                            selected = newConvMode == "plan",
                            onClick = { newConvMode = "plan" },
                            label = { Text("Planificación") },
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    onCreateConversation(newConvTitle.trim().ifBlank { null }, newConvMode)
                    newConvTitle = ""
                    showCreateConvDialog = false
                }) { Text("Crear", color = NexusColors.ElectricBlue, fontWeight = FontWeight.Bold) }
            },
            dismissButton = {
                TextButton(onClick = { showCreateConvDialog = false }) { Text("Cancelar") }
            },
        )
    }

    // Diálogo renombrar conversación
    renamingConv?.let { conv ->
        AlertDialog(
            onDismissRequest = { renamingConv = null },
            containerColor = NexusColors.SurfaceDark,
            title = { Text("Renombrar conversación") },
            text = {
                OutlinedTextField(
                    value = renameInput,
                    onValueChange = { renameInput = it },
                    singleLine = true,
                    label = { Text("Nuevo título") },
                    modifier = Modifier.fillMaxWidth(),
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    if (renameInput.isNotBlank()) {
                        onUpdateConversation(conv.id, renameInput.trim(), null, null)
                    }
                    renamingConv = null
                }) { Text("Guardar", color = NexusColors.ElectricBlue) }
            },
            dismissButton = {
                TextButton(onClick = { renamingConv = null }) { Text("Cancelar") }
            },
        )
    }

    // Diálogo confirmación explícita de eliminación con alcance claro
    deletingConv?.let { conv ->
        AlertDialog(
            onDismissRequest = { deletingConv = null },
            containerColor = NexusColors.SurfaceDark,
            title = { Text("Eliminar conversación") },
            text = {
                Text(
                    "¿Eliminar «${conv.title}»?\n\nAlcance: se borrará únicamente del historial de Nexus IA Bridge. " +
                        "No se eliminan archivos de tu proyecto ni conversaciones de Antigravity Desktop."
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    onDeleteConversation(conv.id)
                    deletingConv = null
                }) { Text("Eliminar", color = NexusColors.DangerRed, fontWeight = FontWeight.Bold) }
            },
            dismissButton = {
                TextButton(onClick = { deletingConv = null }) { Text("Cancelar") }
            },
        )
    }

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
                Text("Proyectos y chats", style = MaterialTheme.typography.headlineSmall)
                IconButton(onClick = onRefresh) {
                    Icon(Icons.Outlined.Refresh, contentDescription = "Actualizar", tint = NexusColors.ElectricBlue)
                }
            }
        }

        // Selector superior Proyectos / Conversaciones (Sección 9: evita desplazarse por los 18 proyectos)
        item {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    ProjectsTopTab.entries.forEach { tab ->
                        val isSelected = activeTopTab == tab
                        val count = if (tab == ProjectsTopTab.PROJECTS) state.projects.size else state.conversations.size
                        Surface(
                            modifier = Modifier
                                .weight(1f)
                                .clickable { activeTopTab = tab },
                            shape = RoundedCornerShape(12.dp),
                            color = if (isSelected) NexusColors.VioletPrimary.copy(alpha = 0.28f) else NexusColors.SurfaceDark,
                            border = BorderStroke(
                                width = if (isSelected) 1.5.dp else 1.dp,
                                color = if (isSelected) NexusColors.ElectricBlue else NexusColors.BorderSubtle,
                            ),
                        ) {
                            Text(
                                text = "${tab.labelEs} ($count)",
                                modifier = Modifier.padding(vertical = 10.dp, horizontal = 12.dp),
                                fontSize = 13.sp,
                                fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                                color = if (isSelected) NexusColors.ElectricBlue else NexusColors.TextMuted,
                            )
                        }
                    }
                }
                state.selectedProject?.let { sel ->
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onOpenProjectSummary(sel.id) },
                        shape = RoundedCornerShape(10.dp),
                        color = NexusColors.SurfaceElevated,
                        border = BorderStroke(1.dp, NexusColors.BorderSubtle),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = "Activo: ${sel.displayName}",
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = NexusColors.TextPrimary,
                                modifier = Modifier.weight(1f),
                            )
                            Text(
                                text = "Ver resumen →",
                                fontSize = 12.sp,
                                color = NexusColors.ElectricBlue,
                                fontWeight = FontWeight.Medium,
                            )
                        }
                    }
                }
            }
        }

        if (activeTopTab == ProjectsTopTab.PROJECTS) {
        // Buscador y filtros de proyectos
        item {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = projectQuery,
                    onValueChange = { projectQuery = it },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    leadingIcon = { Icon(Icons.Outlined.Search, contentDescription = null) },
                    placeholder = { Text("Buscar por nombre, alias o descripción…", color = NexusColors.TextMuted) },
                    shape = RoundedCornerShape(12.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = NexusColors.ElectricBlue,
                        unfocusedBorderColor = NexusColors.BorderSubtle,
                        focusedContainerColor = NexusColors.SurfaceElevated,
                        unfocusedContainerColor = NexusColors.SurfaceElevated,
                    ),
                )
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    ProjectFilterMode.entries.forEach { mode ->
                        FilterChip(
                            selected = projectFilter == mode,
                            onClick = { projectFilter = mode },
                            label = { Text(mode.labelEs) },
                        )
                    }
                }
            }
        }

        if (filteredProjects.isEmpty()) {
            item {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = NexusColors.SurfaceDark),
                    border = BorderStroke(1.dp, NexusColors.BorderSubtle),
                    shape = RoundedCornerShape(16.dp),
                ) {
                    Text(
                        text = if (state.isConfigured) {
                            "Ningún proyecto autorizado coincide con el filtro."
                        } else {
                            "Configura el servidor HTTPS y el token en Ajustes para cargar tus proyectos."
                        },
                        modifier = Modifier.padding(16.dp),
                        color = NexusColors.TextMuted,
                    )
                }
            }
        } else {
            items(filteredProjects, key = { it.id }) { project ->
                val selected = project.id == state.selectedProjectId
                val statusColor = when (project.activityStatus) {
                    "waiting_approval" -> NexusColors.WarningAmber
                    "running" -> NexusColors.ElectricBlue
                    "queued" -> NexusColors.VioletBright
                    else -> NexusColors.SuccessGreen
                }
                val statusLabel = when (project.activityStatus) {
                    "waiting_approval" -> "Esperando autorización"
                    "running" -> "En ejecución"
                    "queued" -> "En cola"
                    else -> "Disponible"
                }

                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onSelectProject(project.id) },
                    shape = RoundedCornerShape(16.dp),
                    colors = CardDefaults.cardColors(
                        containerColor = if (selected) NexusColors.SurfaceElevated else NexusColors.SurfaceDark
                    ),
                    border = BorderStroke(
                        width = if (selected) 1.5.dp else 1.dp,
                        color = if (selected) NexusColors.VioletPrimary else NexusColors.BorderSubtle,
                    ),
                ) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Icon(
                                imageVector = if (selected) Icons.Outlined.CheckCircle else Icons.Outlined.Folder,
                                contentDescription = null,
                                tint = if (selected) NexusColors.ElectricBlue else NexusColors.TextMuted,
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(project.displayName, fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
                                if (project.alias.isNotBlank()) {
                                    Text("Nombre real: ${project.name}", fontSize = 11.sp, color = NexusColors.TextMuted)
                                }
                            }
                            IconButton(
                                onClick = {
                                    aliasInput = project.alias
                                    editingAliasProject = project
                                },
                                modifier = Modifier.size(32.dp),
                            ) {
                                Icon(Icons.Outlined.Edit, contentDescription = "Editar alias", tint = NexusColors.TextMuted, modifier = Modifier.size(18.dp))
                            }
                            IconButton(
                                onClick = { onUpdateProjectPrefs(project.id, null, !project.favorite) },
                                modifier = Modifier.size(32.dp),
                            ) {
                                Icon(
                                    imageVector = if (project.favorite) Icons.Outlined.Star else Icons.Outlined.StarBorder,
                                    contentDescription = "Favorito",
                                    tint = if (project.favorite) NexusColors.WarningAmber else NexusColors.TextMuted,
                                    modifier = Modifier.size(20.dp),
                                )
                            }
                        }

                        if (project.description.isNotBlank()) {
                            Text(project.description, style = MaterialTheme.typography.labelMedium)
                        }

                        Row(
                            modifier = Modifier.horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Surface(
                                shape = RoundedCornerShape(6.dp),
                                color = statusColor.copy(alpha = 0.18f),
                            ) {
                                Text(
                                    text = statusLabel,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                                    fontSize = 11.sp,
                                    color = statusColor,
                                    fontWeight = FontWeight.SemiBold,
                                )
                            }
                            Text(
                                text = "${project.conversationsCount} chats · ${project.activeJobsCount} activos · ${project.queuedJobsCount} cola · ${project.pendingApprovalsCount} aut.",
                                fontSize = 11.sp,
                                color = NexusColors.TextMuted,
                            )
                            Surface(
                                shape = RoundedCornerShape(6.dp),
                                color = if (project.hasGit) NexusColors.ElectricBlue.copy(alpha = 0.16f) else NexusColors.SurfaceElevated,
                            ) {
                                Text(
                                    text = if (project.hasGit) {
                                        "Git: ${project.gitBranch.ifBlank { "repo" }}${if (project.gitChangedCount > 0) " (${project.gitChangedCount})" else ""}"
                                    } else {
                                        "Sin Git"
                                    },
                                    modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
                                    fontSize = 11.sp,
                                    color = if (project.hasGit) NexusColors.ElectricBlue else NexusColors.TextMuted,
                                )
                            }
                            if (project.continuityEnabled) {
                                Surface(
                                    shape = RoundedCornerShape(6.dp),
                                    color = NexusColors.VioletPrimary.copy(alpha = 0.22f),
                                ) {
                                    Text(
                                        text = "Continuidad",
                                        modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
                                        fontSize = 11.sp,
                                        color = NexusColors.VioletBright,
                                        fontWeight = FontWeight.SemiBold,
                                    )
                                }
                            }
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = "Actividad: ${project.lastActivityAt ?: project.lastModifiedAt ?: "—"}",
                                fontSize = 11.sp,
                                color = NexusColors.TextMuted,
                                modifier = Modifier.weight(1f),
                            )
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Button(
                                    onClick = { onOpenProjectChat(project.id) },
                                    modifier = Modifier.weight(1f),
                                    shape = RoundedCornerShape(10.dp),
                                    colors = ButtonDefaults.buttonColors(containerColor = NexusColors.VioletPrimary),
                                    contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 8.dp, vertical = 6.dp),
                                ) {
                                    Icon(Icons.Outlined.ChatBubbleOutline, contentDescription = null, modifier = Modifier.size(15.dp))
                                    Spacer(modifier = Modifier.size(4.dp))
                                    Text("Chat", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                                }
                                OutlinedButton(
                                    onClick = { onExploreProject(project.id) },
                                    modifier = Modifier.weight(1f),
                                    shape = RoundedCornerShape(10.dp),
                                    border = BorderStroke(1.dp, NexusColors.ElectricBlue),
                                    contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 8.dp, vertical = 6.dp),
                                ) {
                                    Icon(Icons.Outlined.FolderOpen, contentDescription = null, tint = NexusColors.ElectricBlue, modifier = Modifier.size(15.dp))
                                    Spacer(modifier = Modifier.size(4.dp))
                                    Text("Explorar", color = NexusColors.ElectricBlue, fontSize = 12.sp)
                                }
                                OutlinedButton(
                                    onClick = { onOpenProjectSummary(project.id) },
                                    shape = RoundedCornerShape(10.dp),
                                    border = BorderStroke(1.dp, NexusColors.VioletBright),
                                    contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                                ) {
                                    Text("Resumen", color = NexusColors.VioletBright, fontSize = 12.sp)
                                }
                            }
                        }
                    }
                }
            }
        }
        } else {
        // Sección de conversaciones del proyecto seleccionado
        item {
            Spacer(modifier = Modifier.height(6.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("Conversaciones", style = MaterialTheme.typography.titleMedium)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    state.selectedProjectId?.let { pid ->
                        OutlinedButton(
                            onClick = { onDiscoverAcpConversations(pid) },
                            enabled = state.isConfigured && !state.isRefreshing,
                            shape = RoundedCornerShape(10.dp),
                            border = BorderStroke(1.dp, NexusColors.BorderSubtle),
                        ) {
                            Icon(Icons.Outlined.CloudDownload, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.size(4.dp))
                            Text("ACP", fontSize = 12.sp)
                        }
                    }
                    Button(
                        onClick = {
                            newConvMode = state.selectedMode
                            showCreateConvDialog = true
                        },
                        enabled = state.isConfigured && state.selectedProjectId != null && !state.isRefreshing,
                        shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = NexusColors.VioletPrimary),
                    ) {
                        Icon(Icons.Outlined.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.size(4.dp))
                        Text("Nueva")
                    }
                }
            }
        }

        // Aviso honesto Nexus IA / ACP vs Antigravity Desktop
        item {
            Text(
                text = state.capabilities?.desktopNotice?.ifBlank { null }
                    ?: "Compatibilidad: las conversaciones de Nexus IA y Antigravity CLI/ACP son compatibles entre sí; las de Antigravity Desktop no están expuestas por ACP.",
                fontSize = 11.5.sp,
                color = NexusColors.TextMuted,
            )
        }

        // Buscador y filtros de conversaciones y mensajes
        item {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = state.conversationSearchQuery,
                    onValueChange = { q ->
                        onUpdateConversationFilters(
                            state.includeArchivedConversations,
                            state.favoriteConversationsOnly,
                            q,
                            state.searchInsideMessages,
                        )
                    },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    leadingIcon = { Icon(Icons.Outlined.Search, contentDescription = null) },
                    placeholder = {
                        Text(
                            if (state.searchInsideMessages) "Buscar dentro de mensajes y títulos…"
                            else "Buscar conversaciones por título…",
                            color = NexusColors.TextMuted,
                        )
                    },
                    shape = RoundedCornerShape(12.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = NexusColors.ElectricBlue,
                        unfocusedBorderColor = NexusColors.BorderSubtle,
                        focusedContainerColor = NexusColors.SurfaceElevated,
                        unfocusedContainerColor = NexusColors.SurfaceElevated,
                    ),
                )
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    FilterChip(
                        selected = state.favoriteConversationsOnly,
                        onClick = {
                            onUpdateConversationFilters(
                                state.includeArchivedConversations,
                                !state.favoriteConversationsOnly,
                                state.conversationSearchQuery,
                                state.searchInsideMessages,
                            )
                        },
                        label = { Text("Favoritas") },
                    )
                    FilterChip(
                        selected = state.includeArchivedConversations,
                        onClick = {
                            onUpdateConversationFilters(
                                !state.includeArchivedConversations,
                                state.favoriteConversationsOnly,
                                state.conversationSearchQuery,
                                state.searchInsideMessages,
                            )
                        },
                        label = { Text("Incluir archivadas") },
                    )
                    FilterChip(
                        selected = state.searchInsideMessages,
                        onClick = {
                            onUpdateConversationFilters(
                                state.includeArchivedConversations,
                                state.favoriteConversationsOnly,
                                state.conversationSearchQuery,
                                !state.searchInsideMessages,
                            )
                        },
                        label = { Text("Buscar en mensajes") },
                    )
                }
            }
        }

        // Coincidencias directas en mensajes
        if (state.searchInsideMessages && state.messageSearchResults.isNotEmpty()) {
            item {
                Text("Coincidencias en mensajes (${state.messageSearchResults.size})", style = MaterialTheme.typography.labelMedium, color = NexusColors.ElectricBlue)
            }
            items(state.messageSearchResults.take(8), key = { "hit-${it.messageId}" }) { hit ->
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onSelectConversation(hit.conversationId) },
                    shape = RoundedCornerShape(10.dp),
                    color = NexusColors.SurfaceElevated,
                    border = BorderStroke(1.dp, NexusColors.BorderSubtle),
                ) {
                    Column(modifier = Modifier.padding(10.dp)) {
                        Text("${hit.conversationTitle} (${hit.role})", fontWeight = FontWeight.SemiBold, fontSize = 12.sp, color = NexusColors.ElectricBlue)
                        Text(hit.snippet, fontSize = 12.sp, maxLines = 2, color = NexusColors.TextPrimary)
                    }
                }
            }
        }

        if (state.conversations.isEmpty()) {
            item {
                Text(
                    text = "No hay conversaciones con estos filtros. Pulsa Nueva o importa sesiones CLI/ACP.",
                    style = MaterialTheme.typography.labelMedium,
                    modifier = Modifier.padding(vertical = 8.dp),
                )
            }
        } else {
            items(state.conversations, key = { it.id }) { conv ->
                val active = conv.id == state.activeConversationId
                val originTag = when (conv.conversationKind) {
                    "original_cli_acp" -> "Original CLI/ACP"
                    "desktop_context_continuity" -> "Continuidad Desktop"
                    else -> if (conv.sourceOrigin == "acp_cli") "Original CLI/ACP" else "Nueva sin contexto"
                }
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onSelectConversation(conv.id) },
                    shape = RoundedCornerShape(14.dp),
                    colors = CardDefaults.cardColors(
                        containerColor = if (active) NexusColors.SurfaceElevated else NexusColors.SurfaceDark
                    ),
                    border = BorderStroke(
                        width = if (active) 1.5.dp else 1.dp,
                        color = if (active) NexusColors.ElectricBlue else NexusColors.BorderSubtle,
                    ),
                ) {
                    Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.ChatBubbleOutline,
                                contentDescription = null,
                                tint = if (active) NexusColors.ElectricBlue else NexusColors.TextMuted,
                                modifier = Modifier.size(18.dp),
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(conv.title, fontWeight = FontWeight.Medium, fontSize = 14.sp)
                                Text(
                                    text = "$originTag · Modo ${conv.mode}${conv.model?.let { " · $it" } ?: ""} · ${if (conv.archived) "Archivada · " else ""}${conv.updatedAt}",
                                    style = MaterialTheme.typography.labelMedium,
                                    fontSize = 11.sp,
                                )
                            }
                            IconButton(
                                onClick = { onUpdateConversation(conv.id, null, !conv.favorite, null) },
                                modifier = Modifier.size(30.dp),
                            ) {
                                Icon(
                                    imageVector = if (conv.favorite) Icons.Outlined.Star else Icons.Outlined.StarBorder,
                                    contentDescription = "Favorita",
                                    tint = if (conv.favorite) NexusColors.WarningAmber else NexusColors.TextMuted,
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                        }

                        // Acciones rápidas: Renombrar, Bifurcar (ACP), Archivar, Eliminar con confirmación
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.End,
                        ) {
                            IconButton(
                                onClick = {
                                    renameInput = conv.title
                                    renamingConv = conv
                                },
                                modifier = Modifier.size(32.dp),
                            ) {
                                Icon(Icons.Outlined.Edit, contentDescription = "Renombrar", tint = NexusColors.TextMuted, modifier = Modifier.size(17.dp))
                            }
                            if (state.capabilities?.features?.get("session_fork") != false) {
                                IconButton(
                                    onClick = { onForkConversation(conv.id) },
                                    modifier = Modifier.size(32.dp),
                                ) {
                                    Icon(Icons.Outlined.AccountTree, contentDescription = "Bifurcar ACP", tint = NexusColors.ElectricBlue, modifier = Modifier.size(17.dp))
                                }
                            }
                            IconButton(
                                onClick = { onUpdateConversation(conv.id, null, null, !conv.archived) },
                                modifier = Modifier.size(32.dp),
                            ) {
                                Icon(
                                    imageVector = if (conv.archived) Icons.Outlined.Unarchive else Icons.Outlined.Archive,
                                    contentDescription = if (conv.archived) "Desarchivar" else "Archivar",
                                    tint = NexusColors.TextMuted,
                                    modifier = Modifier.size(17.dp),
                                )
                            }
                            IconButton(
                                onClick = { deletingConv = conv },
                                modifier = Modifier.size(32.dp),
                            ) {
                                Icon(Icons.Outlined.DeleteOutline, contentDescription = "Eliminar", tint = Color(0xFFFCA5A5), modifier = Modifier.size(17.dp))
                            }
                        }
                    }
                }
            }
        }
        }
    }
}
