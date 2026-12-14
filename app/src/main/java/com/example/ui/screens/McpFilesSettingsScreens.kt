package com.example.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Mail
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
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
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import com.example.data.local.McpServerLogEntity
import com.example.data.local.ThemeMode
import com.example.data.local.WorkstationPreferences
import com.example.documents.DocumentTemplateType
import com.example.documents.WorkspaceFileInfo
import com.example.gmail.GmailAuthState
import com.example.gmail.GmailOAuthManager
import com.example.hardware.ModelCompatibilityManager
import com.example.mcp.McpServerRuntimeStatus
import com.example.mcp.McpToolCallResult
import com.example.mcp.McpToolDescriptor
import com.example.ui.components.SectionHeader
import com.example.ui.components.StatusDotPill
import java.io.File

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun McpToolsScreen(
    statuses: List<McpServerRuntimeStatus>,
    logs: List<McpServerLogEntity>,
    toolOutput: McpToolCallResult?,
    gmailAuthState: GmailAuthState,
    onToggleServer: (String, Boolean) -> Unit,
    onExecuteTool: (String, Map<String, String>, Boolean) -> Unit,
    onDismissToolOutput: () -> Unit,
    onClearLogs: () -> Unit,
    onOpenSettings: () -> Unit
) {
    var selectedTool by remember { mutableStateOf<McpToolDescriptor?>(null) }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .testTag("mcp_tools_screen"),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        item {
            Text("Local In-Process MCP Servers", style = MaterialTheme.typography.headlineSmall)
            Text(
                "All servers run inside the app process via JSON-RPC 2.0 with per-session token verification and offline isolation.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        items(statuses, key = { it.serverId }) { srv ->
            Surface(
                color = MaterialTheme.colorScheme.surfaceContainer,
                shape = RoundedCornerShape(18.dp),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                modifier = Modifier
                    .fillMaxWidth()
                    .animateItem(
                        fadeInSpec = tween(220),
                        fadeOutSpec = tween(160),
                        placementSpec = spring(stiffness = Spring.StiffnessMediumLow)
                    )
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                            Text(srv.displayName, style = MaterialTheme.typography.titleMedium)
                            Text(srv.endpointUrl, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            StatusDotPill(label = if (srv.isRunning) "Running" else "Stopped", active = srv.isRunning)
                            Switch(
                                checked = srv.enabled,
                                onCheckedChange = { onToggleServer(srv.serverId, it) },
                                modifier = Modifier.testTag("mcp_switch_${srv.serverId}")
                            )
                        }
                    }
                    Text(srv.description, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    if (srv.serverId == "gmail_mcp" && !gmailAuthState.isConnected) {
                        Surface(
                            color = MaterialTheme.colorScheme.surfaceContainerHigh,
                            shape = RoundedCornerShape(12.dp),
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = if (gmailAuthState.hasClientIdConfigured) {
                                        "Client ID saved — authorize Gmail in Settings."
                                    } else {
                                        "Configure Google OAuth Client ID in Settings."
                                    },
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    modifier = Modifier.weight(1f)
                                )
                                Spacer(Modifier.width(8.dp))
                                OutlinedButton(
                                    onClick = onOpenSettings,
                                    shape = RoundedCornerShape(10.dp),
                                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                                    modifier = Modifier.testTag("gmail_configure_settings_btn")
                                ) {
                                    Icon(Icons.Default.Settings, null, Modifier.size(16.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text("Settings")
                                }
                            }
                        }
                    }
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        srv.tools.forEach { tool ->
                            AssistChip(
                                onClick = { selectedTool = tool },
                                label = { Text(tool.name, style = MaterialTheme.typography.labelSmall) },
                                leadingIcon = { Icon(Icons.Default.PlayArrow, null, Modifier.size(14.dp)) }
                            )
                        }
                    }
                }
            }
        }

        item {
            SectionHeader("Local MCP Server Logs", actionLabel = "Clear", onAction = onClearLogs)
        }

        if (logs.isEmpty()) {
            item {
                Text("No MCP logs yet.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        } else {
            items(logs.take(30), key = { it.id }) { log ->
                Text(
                    "[${log.level}] ${log.serverId}: ${log.message}",
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = if (log.level == "ERROR") FontWeight.SemiBold else FontWeight.Normal,
                    color = if (log.level == "ERROR") MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }

    selectedTool?.let { tool ->
        val argValues = remember(tool.name) { mutableStateMapOf<String, String>() }
        AlertDialog(
            onDismissRequest = { selectedTool = null },
            title = { Text("Run ${tool.name}") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(tool.description, style = MaterialTheme.typography.bodySmall)
                    tool.parameters.forEach { p ->
                        OutlinedTextField(
                            value = argValues[p.name] ?: "",
                            onValueChange = { argValues[p.name] = it },
                            label = { Text("${p.name} (${p.type})") },
                            placeholder = { Text(p.description) },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }
            },
            confirmButton = {
                Button(onClick = {
                    val snapshot = argValues.toMap().filterValues { it.isNotBlank() }
                    onExecuteTool(tool.name, snapshot, false)
                    selectedTool = null
                }) { Text("Execute via Local MCP") }
            },
            dismissButton = {
                TextButton(onClick = { selectedTool = null }) { Text("Cancel") }
            }
        )
    }

    toolOutput?.let { out ->
        val mentionsSettings = out.output.contains("Settings", ignoreCase = true)
        AlertDialog(
            onDismissRequest = onDismissToolOutput,
            title = { Text(if (out.requiresConfirmationPrompt != null) "Confirmation Required" else if (out.success) "MCP Tool Result" else "MCP Tool Error") },
            text = {
                Text(out.requiresConfirmationPrompt ?: out.output, style = MaterialTheme.typography.bodySmall)
            },
            confirmButton = {
                if (mentionsSettings) {
                    Button(onClick = {
                        onDismissToolOutput()
                        onOpenSettings()
                    }) { Text("Open Settings") }
                } else {
                    TextButton(onClick = onDismissToolOutput) { Text("Close") }
                }
            },
            dismissButton = if (mentionsSettings) {
                { TextButton(onClick = onDismissToolOutput) { Text("Close") } }
            } else null
        )
    }
}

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
    onDeleteFile: (WorkspaceFileInfo) -> Unit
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
                            Text(
                                if (item.isDirectory) "Folder" else "${item.extension.uppercase()} · ${ModelCompatibilityManager.formatBytes(item.sizeBytes)}",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                    if (!item.isDirectory) {
                        Row {
                            IconButton(onClick = {
                                runCatching {
                                    val file = resolveFile(item.relativePath)
                                    val uri = FileProvider.getUriForFile(
                                        context,
                                        "${context.packageName}.fileprovider",
                                        file
                                    )
                                    val mime = when (item.extension) {
                                        "pdf" -> "application/pdf"
                                        "xlsx" -> "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
                                        "docx" -> "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
                                        "pptx" -> "application/vnd.openxmlformats-officedocument.presentationml.presentation"
                                        else -> "text/plain"
                                    }
                                    val share = Intent(Intent.ACTION_SEND).apply {
                                        type = mime
                                        putExtra(Intent.EXTRA_STREAM, uri)
                                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                    }
                                    context.startActivity(Intent.createChooser(share, "Share ${item.name}"))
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
                TextButton(onClick = onClosePreview) { Text("Close") }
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

@Composable
fun SettingsScreen(
    prefs: WorkstationPreferences,
    hasHfTokenSaved: Boolean,
    gmailAuthState: GmailAuthState,
    onSetTheme: (ThemeMode) -> Unit,
    onSetOfflineMode: (Boolean) -> Unit,
    onSaveHfToken: (String) -> Unit,
    onSaveGmailClientId: (String) -> Unit,
    onStartGmailOAuth: (String) -> Unit,
    onDisconnectGmail: () -> Unit,
    onUpdateSecurityToggles: (Boolean, Boolean) -> Unit,
    onUpdateMaxIterations: (Int) -> Unit
) {
    val context = LocalContext.current
    var hfTokenInput by remember { mutableStateOf("") }
    var gmailClientIdInput by remember(prefs.gmailOAuthClientId) { mutableStateOf(prefs.gmailOAuthClientId) }
    var showGmailGuide by remember { mutableStateOf(!gmailAuthState.isConnected && prefs.gmailOAuthClientId.isBlank()) }
    var copiedRedirectUri by remember { mutableStateOf(false) }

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
                                "Disables Hugging Face discovery, downloads, and Gmail network calls.",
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
                        Text("Execution & Confirmation Guardrails", style = MaterialTheme.typography.titleMedium)
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("Confirm before running Python scripts", style = MaterialTheme.typography.bodyMedium)
                        Switch(
                            checked = prefs.requireCodeRunConfirmation,
                            onCheckedChange = { onUpdateSecurityToggles(it, prefs.requireFileDeleteConfirmation) }
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("Confirm before deleting workspace files", style = MaterialTheme.typography.bodyMedium)
                        Switch(
                            checked = prefs.requireFileDeleteConfirmation,
                            onCheckedChange = { onUpdateSecurityToggles(prefs.requireCodeRunConfirmation, it) }
                        )
                    }
                    HorizontalDivider(thickness = 0.5.dp, color = MaterialTheme.colorScheme.outline)
                    Text("Max Agent Loop Iterations: ${prefs.maxAgentIterations}", style = MaterialTheme.typography.labelMedium)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf(4, 8, 12, 16).forEach { count ->
                            FilterChip(
                                selected = prefs.maxAgentIterations == count,
                                onClick = { onUpdateMaxIterations(count) },
                                label = { Text("$count") }
                            )
                        }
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

        // Gmail OAuth 2.0 PKCE (User-Configurable in Settings)
        item {
            val statusLabel = when {
                gmailAuthState.isConnected -> "Connected"
                gmailClientIdInput.isNotBlank() || gmailAuthState.hasClientIdConfigured -> "Client ID Ready"
                else -> "Setup Required"
            }
            Surface(
                color = MaterialTheme.colorScheme.surfaceContainer,
                shape = RoundedCornerShape(18.dp),
                border = BorderStroke(
                    width = if (gmailAuthState.isConnected) 1.5.dp else 1.dp,
                    color = if (gmailAuthState.isConnected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline
                ),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                            Icon(Icons.Default.Mail, null, tint = MaterialTheme.colorScheme.onSurface, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text("Gmail MCP · Google OAuth 2.0", style = MaterialTheme.typography.titleMedium)
                        }
                        StatusDotPill(
                            label = statusLabel,
                            active = gmailAuthState.isConnected
                        )
                    }
                    Text(
                        "Configure your own Google OAuth 2.0 Client ID directly here. Uses PKCE (zero client secrets in APK) and encrypts tokens in Android Keystore.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                            Text("OAuth Redirect URI", style = MaterialTheme.typography.labelMedium)
                            Text(
                                GmailOAuthManager.REDIRECT_URI,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        OutlinedButton(
                            onClick = {
                                val cb = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                                cb?.setPrimaryClip(ClipData.newPlainText("Gmail Redirect URI", GmailOAuthManager.REDIRECT_URI))
                                copiedRedirectUri = true
                            },
                            shape = RoundedCornerShape(10.dp),
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
                        ) {
                            Icon(Icons.Default.ContentCopy, null, Modifier.size(15.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(if (copiedRedirectUri) "Copied" else "Copy URI")
                        }
                    }

                    TextButton(
                        onClick = { showGmailGuide = !showGmailGuide },
                        contentPadding = PaddingValues(0.dp)
                    ) {
                        Icon(
                            imageVector = if (showGmailGuide) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(Modifier.width(4.dp))
                        Text("How to set up your Gmail OAuth Client ID")
                    }

                    AnimatedVisibility(
                        visible = showGmailGuide,
                        enter = fadeIn(tween(220)) + expandVertically(tween(220)),
                        exit = fadeOut(tween(160)) + shrinkVertically(tween(160))
                    ) {
                        Surface(
                            color = MaterialTheme.colorScheme.surfaceContainerHigh,
                            shape = RoundedCornerShape(14.dp),
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text(
                                    "1. Open Google Cloud Console -> APIs & Services -> Library and enable Gmail API.",
                                    style = MaterialTheme.typography.bodySmall
                                )
                                Text(
                                    "2. Configure OAuth consent screen (External, add your Gmail as a Test User, scopes: gmail.readonly, gmail.compose, gmail.send).",
                                    style = MaterialTheme.typography.bodySmall
                                )
                                Text(
                                    "3. Create OAuth 2.0 Client ID (Android app with package '${GmailOAuthManager.REDIRECT_SCHEME}' and Custom URI Scheme enabled, or Installed/iOS-style custom scheme) using redirect '${GmailOAuthManager.REDIRECT_URI}'.",
                                    style = MaterialTheme.typography.bodySmall
                                )
                                Text(
                                    "4. Paste your Client ID below, tap Save Client ID, and tap Authorize Gmail.",
                                    style = MaterialTheme.typography.bodySmall
                                )
                            }
                        }
                    }

                    OutlinedTextField(
                        value = gmailClientIdInput,
                        onValueChange = { gmailClientIdInput = it },
                        label = { Text("Google OAuth Client ID") },
                        placeholder = { Text("1234567890-abc....apps.googleusercontent.com") },
                        singleLine = true,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("gmail_client_id_input")
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(
                            onClick = { onSaveGmailClientId(gmailClientIdInput) },
                            shape = RoundedCornerShape(12.dp),
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                            modifier = Modifier.testTag("save_gmail_client_id_btn")
                        ) {
                            Text("Save Client ID")
                        }
                        if (gmailAuthState.isConnected) {
                            Button(
                                onClick = onDisconnectGmail,
                                shape = RoundedCornerShape(12.dp)
                            ) { Text("Disconnect") }
                        } else {
                            Button(
                                onClick = { onStartGmailOAuth(gmailClientIdInput) },
                                enabled = !prefs.offlineMode && gmailClientIdInput.isNotBlank(),
                                shape = RoundedCornerShape(12.dp),
                                modifier = Modifier.testTag("authorize_gmail_btn")
                            ) { Text("Authorize Gmail") }
                        }
                    }
                    Text(
                        gmailAuthState.statusMessage,
                        style = MaterialTheme.typography.labelSmall,
                        color = if (gmailAuthState.isConnected) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}
