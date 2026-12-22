package com.nexusia.mobile.ui.screens

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.pdf.PdfRenderer
import android.os.Build
import android.os.Environment
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.ChatBubbleOutline
import androidx.compose.material.icons.outlined.Code
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material.icons.outlined.PictureAsPdf
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.SubdirectoryArrowLeft
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nexusia.mobile.data.model.ExplorerEntryDto
import com.nexusia.mobile.data.model.ExplorerFileDto
import com.nexusia.mobile.ui.components.CodeBlockMessageContent
import com.nexusia.mobile.ui.components.SyntaxHighlighter
import com.nexusia.mobile.ui.components.formatFileSizeEs
import com.nexusia.mobile.ui.theme.NexusColors
import com.nexusia.mobile.ui.viewmodel.NexusUiState
import java.io.File
import java.io.OutputStream

private enum class ExplorerTab(val labelEs: String) {
    FILES("Archivos"),
    RECENT("Recientes"),
    GIT("Git"),
}

@Composable
fun ExplorerScreen(
    state: NexusUiState,
    onBackToProjects: () -> Unit,
    onRefreshExplorer: () -> Unit,
    onBrowsePath: (String) -> Unit,
    onOpenFile: (String) -> Unit,
    onCloseFile: () -> Unit,
    onOpenGitDiff: (String?) -> Unit,
    onDownloadFile: (path: String, openStream: () -> OutputStream?, destinationLabel: String) -> Unit,
    onOpenChatForProject: () -> Unit,
    onOpenVoiceForProject: () -> Unit,
) {
    val context = LocalContext.current
    val explorer = state.explorer
    val project = state.projects.firstOrNull { it.id == (explorer.projectId ?: state.selectedProjectId) }
    var activeTab by remember { mutableStateOf(ExplorerTab.FILES) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        // Cabecera: volver + nombre proyecto + solo lectura + refrescar
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            IconButton(
                onClick = {
                    if (explorer.activeFile != null || explorer.activeDiff != null) {
                        onCloseFile()
                    } else {
                        onBackToProjects()
                    }
                },
                modifier = Modifier.size(36.dp),
            ) {
                Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "Volver", tint = NexusColors.ElectricBlue)
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = project?.displayName ?: "Explorador",
                    fontWeight = FontWeight.Bold,
                    fontSize = 17.sp,
                    maxLines = 1,
                )
                Text(
                    text = "Explorador solo lectura · Directo desde PC",
                    fontSize = 11.sp,
                    color = NexusColors.TextMuted,
                )
            }
            IconButton(onClick = onRefreshExplorer, modifier = Modifier.size(36.dp)) {
                Icon(Icons.Outlined.Refresh, contentDescription = "Actualizar", tint = NexusColors.ElectricBlue)
            }
        }

        // Acciones rápidas para trabajar sobre este proyecto con Antigravity (chat / voz)
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Button(
                onClick = onOpenChatForProject,
                modifier = Modifier.weight(1f).height(42.dp),
                shape = RoundedCornerShape(10.dp),
                colors = ButtonDefaults.buttonColors(containerColor = NexusColors.VioletPrimary),
            ) {
                Icon(Icons.Outlined.ChatBubbleOutline, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(modifier = Modifier.size(6.dp))
                Text("Abrir chat", fontSize = 13.sp)
            }
            OutlinedButton(
                onClick = onOpenVoiceForProject,
                modifier = Modifier.weight(1f).height(42.dp),
                shape = RoundedCornerShape(10.dp),
                border = BorderStroke(1.dp, NexusColors.ElectricBlue),
            ) {
                Icon(Icons.Outlined.Mic, contentDescription = null, tint = NexusColors.ElectricBlue, modifier = Modifier.size(16.dp))
                Spacer(modifier = Modifier.size(6.dp))
                Text("Dictar / Enviar", color = NexusColors.ElectricBlue, fontSize = 13.sp)
            }
        }

        if (explorer.isLoading) {
            Box(modifier = Modifier.fillMaxWidth().padding(20.dp), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(color = NexusColors.ElectricBlue)
            }
        }

        // Vista de archivo abierto (código, Markdown, imagen, PDF o binario descargable)
        val activeFile = explorer.activeFile
        val activeDiff = explorer.activeDiff
        if (activeFile != null) {
            FileViewerPane(
                file = activeFile,
                rawBytes = explorer.activeFileBytes,
                isDownloading = explorer.isDownloading,
                onDownload = {
                    val safeName = activeFile.name.ifBlank { "archivo" }
                    onDownloadFile(
                        activeFile.path,
                        { openDownloadsOutputStream(context, safeName, activeFile.mimeType) },
                        "Descargas/NexusIA/$safeName",
                    )
                },
            )
            return
        }

        // Vista de Git Diff coloreado
        if (activeDiff != null) {
            Card(
                modifier = Modifier.fillMaxSize(),
                shape = RoundedCornerShape(14.dp),
                colors = CardDefaults.cardColors(containerColor = NexusColors.CodeBg),
                border = BorderStroke(1.dp, NexusColors.BorderSubtle),
            ) {
                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "Diff Git: ${activeDiff.path.ifBlank { "Repositorio completo" }}",
                        fontWeight = FontWeight.Bold,
                        color = NexusColors.ElectricBlue,
                        fontSize = 14.sp,
                    )
                    if (activeDiff.redactedSecretsCount > 0) {
                        Text(
                            text = "Protección activa: ${activeDiff.redactedSecretsCount} secreto(s) redactado(s) en este diff.",
                            fontSize = 11.5.sp,
                            color = NexusColors.WarningAmber,
                        )
                    }
                    val diffText = activeDiff.diff.ifBlank { "Sin diferencias registradas para esta ruta." }
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth()
                            .verticalScroll(rememberScrollState())
                            .horizontalScroll(rememberScrollState())
                    ) {
                        Text(
                            text = SyntaxHighlighter.highlightDiff(diffText),
                            fontFamily = FontFamily.Monospace,
                            fontSize = 12.sp,
                            lineHeight = 17.sp,
                        )
                    }
                }
            }
            return
        }

        // Pestañas del explorador: Archivos / Recientes / Git
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ExplorerTab.entries.forEach { tab ->
                FilterChip(
                    selected = activeTab == tab,
                    onClick = { activeTab = tab },
                    label = { Text(tab.labelEs) },
                )
            }
        }

        when (activeTab) {
            ExplorerTab.FILES -> {
                val tree = explorer.tree
                if (tree != null) {
                    // Breadcrumbs y subir carpeta
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = "/${tree.currentPath}",
                            fontFamily = FontFamily.Monospace,
                            fontSize = 12.sp,
                            color = NexusColors.ElectricBlue,
                            modifier = Modifier.weight(1f),
                        )
                        if (tree.parentPath != null) {
                            OutlinedButton(
                                onClick = { onBrowsePath(tree.parentPath) },
                                shape = RoundedCornerShape(8.dp),
                            ) {
                                Icon(Icons.Outlined.SubdirectoryArrowLeft, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.size(4.dp))
                                Text("Subir", fontSize = 12.sp)
                            }
                        }
                    }
                    if (tree.hiddenSensitiveCount > 0) {
                        Text(
                            text = "${tree.hiddenSensitiveCount} archivo(s)/carpeta(s) sensible(s) oculto(s) por política anti-secretos.",
                            fontSize = 11.sp,
                            color = NexusColors.TextMuted,
                        )
                    }

                    LazyColumn(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        if (tree.entries.isEmpty()) {
                            item {
                                Text("Carpeta vacía.", color = NexusColors.TextMuted, modifier = Modifier.padding(8.dp))
                            }
                        } else {
                            items(tree.entries, key = { it.path }) { entry ->
                                ExplorerEntryCard(
                                    entry = entry,
                                    onClick = {
                                        if (entry.isDir) onBrowsePath(entry.path) else onOpenFile(entry.path)
                                    },
                                )
                            }
                        }
                    }
                }
            }

            ExplorerTab.RECENT -> {
                LazyColumn(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (explorer.recentFiles.isEmpty()) {
                        item { Text("No se encontraron archivos recientes.", color = NexusColors.TextMuted) }
                    } else {
                        items(explorer.recentFiles, key = { "rec-${it.path}" }) { entry ->
                            ExplorerEntryCard(
                                entry = entry,
                                showFullPath = true,
                                onClick = { onOpenFile(entry.path) },
                            )
                        }
                    }
                }
            }

            ExplorerTab.GIT -> {
                val git = explorer.gitInfo
                LazyColumn(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    if (git == null || !git.isGitRepo) {
                        item {
                            Card(
                                modifier = Modifier.fillMaxWidth(),
                                shape = RoundedCornerShape(14.dp),
                                colors = CardDefaults.cardColors(containerColor = NexusColors.SurfaceDark),
                                border = BorderStroke(1.dp, NexusColors.BorderSubtle),
                            ) {
                                Text(
                                    text = git?.summary ?: "Este proyecto todavía no utiliza Git. Puedes explorar sus archivos normalmente en la pestaña Archivos.",
                                    modifier = Modifier.padding(14.dp),
                                    color = NexusColors.TextMuted,
                                )
                            }
                        }
                    } else {
                        item {
                            Card(
                                modifier = Modifier.fillMaxWidth(),
                                shape = RoundedCornerShape(14.dp),
                                colors = CardDefaults.cardColors(containerColor = NexusColors.SurfaceDark),
                                border = BorderStroke(1.dp, NexusColors.ElectricBlue.copy(alpha = 0.5f)),
                            ) {
                                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Text("Rama actual: ${git.branch}", fontWeight = FontWeight.Bold, color = NexusColors.ElectricBlue)
                                    if (git.branches.size > 1) {
                                        Text("Ramas: ${git.branches.joinToString(", ")}", style = MaterialTheme.typography.labelMedium)
                                    }
                                    Text(git.summary, style = MaterialTheme.typography.labelMedium)
                                    if (git.changedFiles.isNotEmpty()) {
                                        OutlinedButton(
                                            onClick = { onOpenGitDiff(null) },
                                            shape = RoundedCornerShape(10.dp),
                                        ) {
                                            Text("Ver diff completo", color = NexusColors.ElectricBlue)
                                        }
                                    }
                                }
                            }
                        }

                        if (git.changedFiles.isNotEmpty()) {
                            item {
                                Text("Archivos modificados (${git.changedFiles.size})", style = MaterialTheme.typography.titleMedium)
                            }
                            items(git.changedFiles, key = { "chg-${it.path}" }) { cf ->
                                Surface(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable { onOpenGitDiff(cf.path) },
                                    shape = RoundedCornerShape(10.dp),
                                    color = NexusColors.SurfaceDark,
                                    border = BorderStroke(1.dp, NexusColors.BorderSubtle),
                                ) {
                                    Row(
                                        modifier = Modifier.padding(12.dp),
                                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Text(
                                            text = cf.status,
                                            fontWeight = FontWeight.Bold,
                                            fontFamily = FontFamily.Monospace,
                                            color = NexusColors.WarningAmber,
                                        )
                                        Text(cf.path, fontSize = 13.sp, modifier = Modifier.weight(1f))
                                        Text("Diff →", fontSize = 11.sp, color = NexusColors.ElectricBlue)
                                    }
                                }
                            }
                        }

                        if (git.recentCommits.isNotEmpty()) {
                            item {
                                Spacer(modifier = Modifier.height(4.dp))
                                Text("Últimos commits (${git.recentCommits.size})", style = MaterialTheme.typography.titleMedium)
                            }
                            items(git.recentCommits, key = { it.hash }) { c ->
                                Card(
                                    modifier = Modifier.fillMaxWidth(),
                                    shape = RoundedCornerShape(12.dp),
                                    colors = CardDefaults.cardColors(containerColor = NexusColors.SurfaceDark),
                                    border = BorderStroke(1.dp, NexusColors.BorderSubtle),
                                ) {
                                    Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                        Text(c.subject, fontWeight = FontWeight.Medium, fontSize = 13.sp)
                                        Text(
                                            text = "${c.shortHash} · ${c.author} · ${c.date}",
                                            style = MaterialTheme.typography.labelMedium,
                                            fontSize = 11.sp,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ExplorerEntryCard(
    entry: ExplorerEntryDto,
    showFullPath: Boolean = false,
    onClick: () -> Unit,
) {
    val icon = when {
        entry.isDir -> Icons.Outlined.Folder
        entry.isImage -> Icons.Outlined.Image
        entry.isPdf -> Icons.Outlined.PictureAsPdf
        entry.language.isNotBlank() && !entry.isMarkdown -> Icons.Outlined.Code
        else -> Icons.Outlined.Description
    }
    val tint = when {
        entry.isDir -> NexusColors.VioletBright
        entry.isImage -> NexusColors.SuccessGreen
        entry.isPdf -> NexusColors.WarningAmber
        else -> NexusColors.ElectricBlue
    }
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(12.dp),
        colors = CardDefaults.cardColors(containerColor = NexusColors.SurfaceDark),
        border = BorderStroke(1.dp, NexusColors.BorderSubtle),
    ) {
        Row(
            modifier = Modifier.padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(22.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = if (showFullPath) entry.path else entry.name,
                    fontWeight = FontWeight.Medium,
                    fontSize = 13.5.sp,
                    maxLines = 2,
                )
                val meta = if (entry.isDir) {
                    "Carpeta · ${entry.modifiedAt}"
                } else {
                    "${formatFileSizeEs(entry.sizeBytes)}${if (entry.language.isNotBlank()) " · ${entry.language}" else ""} · ${entry.modifiedAt}"
                }
                Text(meta, style = MaterialTheme.typography.labelMedium, fontSize = 11.sp)
            }
        }
    }
}

@Composable
private fun FileViewerPane(
    file: ExplorerFileDto,
    rawBytes: ByteArray?,
    isDownloading: Boolean,
    onDownload: () -> Unit,
) {
    val clipboard = LocalClipboardManager.current
    val context = LocalContext.current

    Card(
        modifier = Modifier.fillMaxSize(),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = NexusColors.SurfaceDark),
        border = BorderStroke(1.dp, NexusColors.BorderSubtle),
    ) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(file.name, fontWeight = FontWeight.Bold, fontSize = 15.sp)
                    Text(
                        text = "${file.path} · ${formatFileSizeEs(file.sizeBytes)} · ${file.modifiedAt}",
                        style = MaterialTheme.typography.labelMedium,
                        fontSize = 11.sp,
                    )
                }
                if (!file.content.isNullOrBlank()) {
                    IconButton(onClick = { clipboard.setText(AnnotatedString(file.content)) }) {
                        Icon(Icons.Outlined.ContentCopy, contentDescription = "Copiar", tint = NexusColors.TextMuted)
                    }
                }
                if (file.downloadable) {
                    IconButton(onClick = onDownload, enabled = !isDownloading) {
                        Icon(Icons.Outlined.Download, contentDescription = "Descargar", tint = NexusColors.ElectricBlue)
                    }
                }
            }

            if (file.redactedSecretsCount > 0) {
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = NexusColors.WarningAmber.copy(alpha = 0.16f),
                ) {
                    Text(
                        text = "Defensa anti-secretos: ${file.redactedSecretsCount} valor(es) sensible(s) ocultado(s).",
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                        fontSize = 11.5.sp,
                        color = NexusColors.WarningAmber,
                    )
                }
            }

            when (file.contentKind) {
                "markdown" -> {
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth()
                            .verticalScroll(rememberScrollState()),
                    ) {
                        CodeBlockMessageContent(content = file.content.orEmpty())
                    }
                }

                "text" -> {
                    val highlighted = remember(file.content, file.language) {
                        SyntaxHighlighter.highlightCode(file.content.orEmpty(), file.language)
                    }
                    Surface(
                        modifier = Modifier.weight(1f).fillMaxWidth(),
                        shape = RoundedCornerShape(10.dp),
                        color = NexusColors.CodeBg,
                        border = BorderStroke(1.dp, NexusColors.BorderSubtle),
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .verticalScroll(rememberScrollState())
                                .horizontalScroll(rememberScrollState())
                                .padding(10.dp)
                        ) {
                            Text(
                                text = highlighted,
                                fontFamily = FontFamily.Monospace,
                                fontSize = 12.sp,
                                lineHeight = 17.sp,
                            )
                        }
                    }
                }

                "image" -> {
                    val bitmap = remember(rawBytes) {
                        rawBytes?.let { runCatching { BitmapFactory.decodeByteArray(it, 0, it.size) }.getOrNull() }
                    }
                    Box(
                        modifier = Modifier.weight(1f).fillMaxWidth(),
                        contentAlignment = Alignment.Center,
                    ) {
                        if (bitmap != null) {
                            Image(
                                bitmap = bitmap.asImageBitmap(),
                                contentDescription = file.name,
                                modifier = Modifier.fillMaxWidth().heightIn(max = 460.dp),
                                contentScale = ContentScale.Fit,
                            )
                        } else {
                            Text("Cargando imagen o formato no compatible…", color = NexusColors.TextMuted)
                        }
                    }
                }

                "pdf" -> {
                    PdfInlineViewer(
                        context = context,
                        pdfBytes = rawBytes,
                        modifier = Modifier.weight(1f).fillMaxWidth(),
                    )
                }

                else -> {
                    Column(
                        modifier = Modifier.weight(1f).fillMaxWidth().padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterVertically),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Text(
                            text = if (file.contentKind == "too_large") {
                                "Archivo demasiado grande para vista previa en texto (${formatFileSizeEs(file.sizeBytes)})."
                            } else {
                                "Archivo binario (${file.mimeType} · ${formatFileSizeEs(file.sizeBytes)})."
                            },
                            color = NexusColors.TextMuted,
                        )
                        if (file.downloadable) {
                            Button(
                                onClick = onDownload,
                                enabled = !isDownloading,
                                shape = RoundedCornerShape(12.dp),
                                colors = ButtonDefaults.buttonColors(containerColor = NexusColors.VioletPrimary),
                            ) {
                                Icon(Icons.Outlined.Download, contentDescription = null)
                                Spacer(modifier = Modifier.size(8.dp))
                                Text(if (isDownloading) "Descargando…" else "Descargar a Descargas/NexusIA")
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PdfInlineViewer(
    context: Context,
    pdfBytes: ByteArray?,
    modifier: Modifier = Modifier,
) {
    var pageIndex by remember { mutableIntStateOf(0) }
    var pageCount by remember { mutableIntStateOf(0) }
    var renderedPage by remember { mutableStateOf<Bitmap?>(null) }

    DisposableEffect(pdfBytes, pageIndex) {
        var tempFile: File? = null
        var pfd: ParcelFileDescriptor? = null
        var renderer: PdfRenderer? = null
        if (pdfBytes != null && pdfBytes.isNotEmpty()) {
            runCatching {
                tempFile = File.createTempFile("nexus_preview_", ".pdf", context.cacheDir).apply {
                    writeBytes(pdfBytes)
                }
                pfd = ParcelFileDescriptor.open(tempFile, ParcelFileDescriptor.MODE_READ_ONLY)
                renderer = PdfRenderer(pfd!!)
                pageCount = renderer!!.pageCount
                if (pageCount > 0) {
                    val safeIdx = pageIndex.coerceIn(0, pageCount - 1)
                    renderer!!.openPage(safeIdx).use { page ->
                        val bmp = Bitmap.createBitmap(
                            (page.width * 2).coerceAtMost(1600),
                            (page.height * 2).coerceAtMost(2200),
                            Bitmap.Config.ARGB_8888,
                        )
                        bmp.eraseColor(android.graphics.Color.WHITE)
                        page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                        renderedPage = bmp
                    }
                }
            }
        }
        onDispose {
            runCatching { renderer?.close() }
            runCatching { pfd?.close() }
            runCatching { tempFile?.delete() }
        }
    }

    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (pageCount > 0) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                OutlinedButton(onClick = { if (pageIndex > 0) pageIndex -= 1 }, enabled = pageIndex > 0) {
                    Text("Anterior")
                }
                Text("Página ${pageIndex + 1} / $pageCount", fontSize = 12.sp, color = NexusColors.ElectricBlue)
                OutlinedButton(onClick = { if (pageIndex < pageCount - 1) pageIndex += 1 }, enabled = pageIndex < pageCount - 1) {
                    Text("Siguiente")
                }
            }
        }
        Box(
            modifier = Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()),
            contentAlignment = Alignment.TopCenter,
        ) {
            val bmp = renderedPage
            if (bmp != null) {
                Image(
                    bitmap = bmp.asImageBitmap(),
                    contentDescription = "Página PDF",
                    modifier = Modifier.fillMaxWidth(),
                    contentScale = ContentScale.FillWidth,
                )
            } else {
                Text(
                    text = "Vista previa PDF no disponible para este documento. Puedes descargarlo con el botón superior.",
                    color = NexusColors.TextMuted,
                    modifier = Modifier.padding(12.dp),
                )
            }
        }
    }
}

private fun openDownloadsOutputStream(context: Context, fileName: String, mimeType: String): OutputStream? {
    return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, fileName)
            put(MediaStore.Downloads.MIME_TYPE, mimeType.ifBlank { "application/octet-stream" })
            put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/NexusIA")
        }
        val uri = context.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: return null
        context.contentResolver.openOutputStream(uri)
    } else {
        val dir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "NexusIA")
        dir.mkdirs()
        File(dir, fileName).outputStream()
    }
}
