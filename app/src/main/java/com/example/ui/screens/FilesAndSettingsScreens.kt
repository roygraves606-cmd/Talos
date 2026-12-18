package com.example.ui.screens

import android.content.Intent
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import com.example.data.local.ThemeMode
import com.example.data.local.WorkstationPreferences
import com.example.documents.DocumentTemplateType
import com.example.documents.DownloadedExportResult
import com.example.documents.WorkspaceDownloadHelper
import com.example.documents.WorkspaceFileInfo
import com.example.hardware.ModelCompatibilityManager
import com.example.inference.InferenceSpeedMode
import com.example.ui.components.SectionHeader
import com.example.ui.components.StatusDotPill
import java.io.File

@Composable
fun FilesScreen(
    files: List<WorkspaceFileInfo>,
    filePreview: Pair<String, String>?,
    requireDeleteConfirmation: Boolean,
    resolveFile: (String) -> File,
    onRefresh: () -> Unit,
    onGenerateTemplate: (DocumentTemplateType) -> Unit,
    onPreviewFile: (WorkspaceFileInfo) -> Unit,
    onClosePreview: () -> Unit,
    onDeleteFile: (WorkspaceFileInfo) -> Unit,
    exportedDownloads: Map<String, DownloadedExportResult> = emptyMap(),
    onDownloadFile: (WorkspaceFileInfo) -> Unit = {},
    onOpenFile: (WorkspaceFileInfo) -> Unit = {}
) {
    val context = LocalContext.current
    var pendingDelete by remember { mutableStateOf<WorkspaceFileInfo?>(null) }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .testTag("files_screen"),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Workstation Files", style = MaterialTheme.typography.headlineSmall)
                    Text(
                        "Private app-scoped workspace (${files.size} entries)",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                OutlinedButton(
                    onClick = onRefresh,
                    shape = RoundedCornerShape(10.dp),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
                ) { Text("Refresh") }
            }
        }

        item {
            SectionHeader("Deterministic Document Templates")
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(DocumentTemplateType.entries) { tpl ->
                    FilterChip(
                        selected = false,
                        onClick = { onGenerateTemplate(tpl) },
                        label = { Text("${tpl.label} (.${tpl.defaultExtension})") },
                        leadingIcon = { Icon(Icons.Default.Add, null, Modifier.size(16.dp)) }
                    )
                }
            }
        }

        items(files, key = { it.relativePath }) { item ->
            Surface(
                color = MaterialTheme.colorScheme.surfaceContainer,
                shape = RoundedCornerShape(16.dp),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                modifier = Modifier
                    .fillMaxWidth()
                    .animateItem(
                        fadeInSpec = tween(220),
                        fadeOutSpec = tween(160),
                        placementSpec = spring(stiffness = Spring.StiffnessMediumLow)
                    )
                    .clickable(enabled = !item.isDirectory) { onPreviewFile(item) }
            ) {
                Row(
                    modifier = Modifier.padding(14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(
                            imageVector = if (item.isDirectory) Icons.Default.Folder else Icons.Default.Description,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurface
                        )
                        Spacer(Modifier.width(12.dp))
                        Column {
                            Text(item.relativePath, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            val savedHint = if (exportedDownloads.containsKey(item.relativePath)) " · Saved to Downloads" else ""
                            Text(
                                if (item.isDirectory) "Folder" else "${item.extension.uppercase()} · ${ModelCompatibilityManager.formatBytes(item.sizeBytes)}$savedHint",
                                style = MaterialTheme.typography.labelSmall,
                                color = if (exportedDownloads.containsKey(item.relativePath)) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                    if (!item.isDirectory) {
                        Row {
                            IconButton(
                                onClick = { onDownloadFile(item) },
                                modifier = Modifier.testTag("file_download_btn_${item.name}")
                            ) {
                                Icon(Icons.Default.Download, contentDescription = "Download File")
                            }
                            IconButton(
                                onClick = { onOpenFile(item) },
                                modifier = Modifier.testTag("file_open_btn_${item.name}")
                            ) {
                                Icon(Icons.AutoMirrored.Filled.OpenInNew, contentDescription = "Open File")
                            }
                            IconButton(onClick = {
                                runCatching {
                                    val file = resolveFile(item.relativePath)
                                    val uri = FileProvider.getUriForFile(
                                        context,
                                        "${context.packageName}.fileprovider",
                                        file
                                    )
                                    val shareName = WorkspaceDownloadHelper.normalizeDownloadFileName(item.name, file)
                                    val mime = WorkspaceDownloadHelper.mimeTypeForFileName(shareName)
                                    val share = Intent(Intent.ACTION_SEND).apply {
                                        type = mime
                                        putExtra(Intent.EXTRA_STREAM, uri)
                                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                    }
                                    context.startActivity(Intent.createChooser(share, "Share $shareName"))
                                }
                            }) {
                                Icon(Icons.Default.Share, contentDescription = "Share File")
                            }
                            IconButton(onClick = {
                                if (requireDeleteConfirmation) pendingDelete = item else onDeleteFile(item)
                            }) {
                                Icon(
                                    Icons.Default.DeleteOutline,
                                    contentDescription = "Delete File",
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    filePreview?.let { (path, content) ->
        val matchedItem = files.firstOrNull { it.relativePath == path }
        AlertDialog(
            onDismissRequest = onClosePreview,
            title = { Text(path, style = MaterialTheme.typography.titleMedium) },
            text = {
                LazyColumn {
                    item {
                        Text(content, style = MaterialTheme.typography.labelSmall)
                    }
                }
            },
            confirmButton = {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (matchedItem != null) {
                        TextButton(onClick = { onDownloadFile(matchedItem) }) { Text("Download") }
                        Button(onClick = { onOpenFile(matchedItem) }) { Text("Open") }
                    }
                    TextButton(onClick = onClosePreview) { Text("Close") }
                }
            }
        )
    }

    pendingDelete?.let { target ->
        AlertDialog(
            onDismissRequest = { pendingDelete = null },
            title = { Text("Delete File?") },
            text = { Text("Delete '${target.relativePath}' from your local workspace?") },
            confirmButton = {
                Button(onClick = {
                    onDeleteFile(target)
                    pendingDelete = null
                }) { Text("Delete") }
            },
            dismissButton = {
                TextButton(onClick = { pendingDelete = null }) { Text("Cancel") }
            }
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen(
    prefs: WorkstationPreferences,
    hasHfTokenSaved: Boolean,
    onSetTheme: (ThemeMode) -> Unit,
    onSetOfflineMode: (Boolean) -> Unit,
    onSaveHfToken: (String) -> Unit,
    onUpdateFileDeleteConfirmation: (Boolean) -> Unit,
    onSetSpeedMode: (InferenceSpeedMode) -> Unit = {}
) {
    var hfTokenInput by remember { mutableStateOf("") }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .testTag("settings_screen"),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        item {
            Text("Settings & Security", style = MaterialTheme.typography.headlineSmall)
        }

        // Performance & Speed Tuning
        item {
            Surface(
                color = MaterialTheme.colorScheme.surfaceContainer,
                shape = RoundedCornerShape(18.dp),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Inference Speed & 3B Tuning", style = MaterialTheme.typography.titleMedium)
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        InferenceSpeedMode.entries.forEach { mode ->
                            FilterChip(
                                selected = prefs.speedMode == mode,
                                onClick = { onSetSpeedMode(mode) },
                                label = { Text(mode.label) },
                                modifier = Modifier.testTag("settings_speed_chip_${mode.name.lowercase()}")
                            )
                        }
                    }
                    Text(
                        text = prefs.speedMode.summary,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        text = "Tip for 3B models in ~4.5 GB free RAM: pick Q4_K_M (~1.9 GB), Q4_0 (~1.7 GB), or Q3_K_M (~1.5 GB) GGUF, or a GPU-capable .litertlm bundle, and use Fast or Max Speed (1024 context).",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }

        // Theme & Privacy Mode
        item {
            Surface(
                color = MaterialTheme.colorScheme.surfaceContainer,
                shape = RoundedCornerShape(18.dp),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("Appearance & Offline Privacy", style = MaterialTheme.typography.titleMedium)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        ThemeMode.entries.forEach { mode ->
                            FilterChip(
                                selected = prefs.themeMode == mode,
                                onClick = { onSetTheme(mode) },
                                label = { Text(mode.label) }
                            )
                        }
                    }
                    HorizontalDivider(thickness = 0.5.dp, color = MaterialTheme.colorScheme.outline)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f).padding(end = 10.dp)) {
                            Text("Strict Offline Mode", style = MaterialTheme.typography.titleSmall)
                            Text(
                                "Disables Hugging Face discovery and model downloads.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Switch(
                            checked = prefs.offlineMode,
                            onCheckedChange = onSetOfflineMode,
                            modifier = Modifier.testTag("offline_mode_switch")
                        )
                    }
                }
            }
        }

        // Security Confirmation Controls
        item {
            Surface(
                color = MaterialTheme.colorScheme.surfaceContainer,
                shape = RoundedCornerShape(18.dp),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Default.Lock, null, tint = MaterialTheme.colorScheme.onSurface, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Workspace Privacy & Safety", style = MaterialTheme.typography.titleMedium)
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("Confirm before deleting workspace files", style = MaterialTheme.typography.bodyMedium)
                        Switch(
                            checked = prefs.requireFileDeleteConfirmation,
                            onCheckedChange = onUpdateFileDeleteConfirmation
                        )
                    }
                }
            }
        }

        // Optional Hugging Face Access Token (Android Keystore)
        item {
            Surface(
                color = MaterialTheme.colorScheme.surfaceContainer,
                shape = RoundedCornerShape(18.dp),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("Hugging Face Token (Optional)", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                        Spacer(Modifier.width(8.dp))
                        StatusDotPill(
                            label = if (hasHfTokenSaved) "Encrypted" else "Public Only",
                            active = hasHfTokenSaved
                        )
                    }
                    Text(
                        "Public models need no token. Add a read token only for gated models; encrypted in Android Keystore.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    OutlinedTextField(
                        value = hfTokenInput,
                        onValueChange = { hfTokenInput = it },
                        label = { Text("hf_...") },
                        visualTransformation = PasswordVisualTransformation(),
                        singleLine = true,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth()
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = {
                                onSaveHfToken(hfTokenInput)
                                hfTokenInput = ""
                            },
                            enabled = hfTokenInput.isNotBlank(),
                            shape = RoundedCornerShape(12.dp)
                        ) {
                            Text("Save Token")
                        }
                        if (hasHfTokenSaved) {
                            OutlinedButton(
                                onClick = { onSaveHfToken("") },
                                shape = RoundedCornerShape(12.dp),
                                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
                            ) {
                                Text("Clear Token")
                            }
                        }
                    }
                }
            }
        }
    }
}
