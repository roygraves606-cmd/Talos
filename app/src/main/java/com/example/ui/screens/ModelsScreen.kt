package com.example.ui.screens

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
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Cancel
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Verified
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.data.local.DownloadHistoryEntity
import com.example.data.local.DownloadedModelEntity
import com.example.hardware.CompatibilityReport
import com.example.hardware.CompatibilityTier
import com.example.hardware.InferenceBackendCapability
import com.example.hardware.ModelCompatibilityManager
import com.example.huggingface.HfDiscoveredModel
import com.example.huggingface.ModelDownloadWorker
import com.example.huggingface.ModelSearchQuery
import com.example.huggingface.ParamSizeFilter
import com.example.inference.InferenceRuntimeState
import com.example.ui.ModelsDiscoveryUiState
import com.example.ui.components.CompatibilityTierBadge
import com.example.ui.components.SectionHeader
import com.example.ui.components.StatusDotPill
import com.example.ui.theme.AmberCaution
import com.example.ui.theme.CrimsonAlert
import com.example.ui.theme.EmeraldMint

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ModelsScreen(
    discoveryState: ModelsDiscoveryUiState,
    downloadedModels: List<DownloadedModelEntity>,
    downloadHistory: List<DownloadHistoryEntity>,
    inferenceState: InferenceRuntimeState,
    offlineMode: Boolean,
    evaluateLocalCompatibility: (DownloadedModelEntity) -> CompatibilityReport,
    onUpdateQuery: ((ModelSearchQuery) -> ModelSearchQuery) -> Unit,
    onSearch: () -> Unit,
    onInspectModel: (HfDiscoveredModel) -> Unit,
    onDismissDetail: () -> Unit,
    onDownloadModel: (HfDiscoveredModel) -> Unit,
    onPauseDownload: (DownloadHistoryEntity) -> Unit,
    onResumeDownload: (DownloadHistoryEntity) -> Unit,
    onCancelDownload: (DownloadHistoryEntity) -> Unit,
    onLoadModel: (DownloadedModelEntity, InferenceBackendCapability?) -> Unit,
    onUnloadModel: () -> Unit,
    onDeleteModel: (DownloadedModelEntity) -> Unit
) {
    var showFilters by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        if (discoveryState.results.isEmpty() && !discoveryState.isSearching && !offlineMode) {
            onSearch()
        }
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .testTag("models_screen"),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // Installed / Downloaded Models
        item {
            SectionHeader("On-Device Models (${downloadedModels.size})")
            if (downloadedModels.isEmpty()) {
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(14.dp)) {
                        Text("No .litertlm models downloaded yet.", style = MaterialTheme.typography.titleSmall)
                        Text(
                            "Search Hugging Face Hub below for compatible LiteRT-LM models (e.g. litert-community/Qwen3-0.6B or Gemma 4 E2B).",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }

        items(downloadedModels, key = { it.repoId }) { model ->
            val isLoaded = inferenceState.activeModel?.repoId == model.repoId && inferenceState.isReady
            val isLoadingThis = inferenceState.isLoading && inferenceState.activeModel?.repoId == model.repoId
            val compat = remember(model.repoId, model.fileSizeBytes) { evaluateLocalCompatibility(model) }

            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
                border = BorderStroke(
                    1.dp,
                    if (isLoaded) EmeraldMint.copy(alpha = 0.7f) else MaterialTheme.colorScheme.outline.copy(alpha = 0.4f)
                ),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(model.displayName, style = MaterialTheme.typography.titleMedium)
                            Text(
                                "${model.architecture} · ${model.parameterBillions}B · ${model.quantization} · ${ModelCompatibilityManager.formatBytes(model.fileSizeBytes)}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        CompatibilityTierBadge(compat.tier)
                    }
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        if (model.sha256Verified) {
                            StatusDotPill("SHA-256 Verified", active = true)
                        }
                        Text(
                            "Est. RAM: ${ModelCompatibilityManager.formatBytes(compat.estimatedTotalRuntimeRamBytes)}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (isLoaded) {
                            OutlinedButton(onClick = onUnloadModel, modifier = Modifier.testTag("unload_model_btn")) {
                                Text("Unload (${inferenceState.activeBackend?.name ?: "CPU"})")
                            }
                        } else {
                            Button(
                                onClick = { onLoadModel(model, null) },
                                enabled = !inferenceState.isLoading && compat.canRunOnDevice,
                                modifier = Modifier.testTag("load_model_btn")
                            ) {
                                if (isLoadingThis) {
                                    CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                                    Spacer(Modifier.width(6.dp))
                                }
                                Text("Load Auto")
                            }
                            OutlinedButton(
                                onClick = { onLoadModel(model, InferenceBackendCapability.CPU) },
                                enabled = !inferenceState.isLoading && compat.canRunOnDevice
                            ) {
                                Text("CPU")
                            }
                        }
                        IconButton(onClick = { onDeleteModel(model) }) {
                            Icon(Icons.Default.Delete, contentDescription = "Delete Model", tint = CrimsonAlert)
                        }
                    }
                }
            }
        }

        // Active / Recent Downloads
        if (downloadHistory.isNotEmpty()) {
            item { SectionHeader("Download Manager & History") }
            items(downloadHistory.take(6), key = { it.id }) { item ->
                val pct = if (item.totalBytes > 0L) (item.downloadedBytes.toFloat() / item.totalBytes.toFloat()).coerceIn(0f, 1f) else 0f
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(item.fileName, style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(item.status, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                        }
                        if (item.status == ModelDownloadWorker.STATUS_DOWNLOADING || item.status == ModelDownloadWorker.STATUS_PAUSED || item.status == ModelDownloadWorker.STATUS_QUEUED) {
                            LinearProgressIndicator(progress = { pct }, modifier = Modifier.fillMaxWidth())
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                "${ModelCompatibilityManager.formatBytes(item.downloadedBytes)} / ${ModelCompatibilityManager.formatBytes(item.totalBytes)}",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Row {
                                if (item.status == ModelDownloadWorker.STATUS_DOWNLOADING || item.status == ModelDownloadWorker.STATUS_QUEUED) {
                                    IconButton(onClick = { onPauseDownload(item) }) {
                                        Icon(Icons.Default.Pause, contentDescription = "Pause Download")
                                    }
                                }
                                if (item.status == ModelDownloadWorker.STATUS_PAUSED || item.status == ModelDownloadWorker.STATUS_FAILED) {
                                    IconButton(onClick = { onResumeDownload(item) }) {
                                        Icon(Icons.Default.PlayArrow, contentDescription = "Resume Download")
                                    }
                                }
                                if (item.status != ModelDownloadWorker.STATUS_COMPLETED && item.status != ModelDownloadWorker.STATUS_CANCELLED) {
                                    IconButton(onClick = { onCancelDownload(item) }) {
                                        Icon(Icons.Default.Cancel, contentDescription = "Cancel Download", tint = CrimsonAlert)
                                    }
                                }
                            }
                        }
                        item.errorMessage?.let { err ->
                            Text(err, style = MaterialTheme.typography.bodySmall, color = CrimsonAlert)
                        }
                    }
                }
            }
        }

        // Hugging Face Hub Discovery
        item {
            SectionHeader("Hugging Face Hub Discovery")
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedTextField(
                    value = discoveryState.query.query,
                    onValueChange = { txt -> onUpdateQuery { it.copy(query = txt) } },
                    label = { Text("Search models (e.g. gemma, qwen, litert)") },
                    singleLine = true,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("hf_search_input")
                )
                Button(
                    onClick = onSearch,
                    enabled = !discoveryState.isSearching && !offlineMode,
                    modifier = Modifier.testTag("hf_search_button")
                ) {
                    Icon(Icons.Default.Search, contentDescription = "Search Hub")
                }
            }
            Spacer(modifier = Modifier.height(8.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Switch(
                        checked = discoveryState.query.liteRtLmOnly,
                        onCheckedChange = { checked ->
                            onUpdateQuery { it.copy(liteRtLmOnly = checked) }
                            if (!offlineMode) onSearch()
                        }
                    )
                    Spacer(Modifier.width(8.dp))
                    Text("Runnable .litertlm only", style = MaterialTheme.typography.bodySmall)
                }
                TextButton(onClick = { showFilters = !showFilters }) {
                    Text(if (showFilters) "Hide Filters" else "More Filters")
                }
            }

            if (showFilters) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        items(ParamSizeFilter.entries) { size ->
                            FilterChip(
                                selected = discoveryState.query.paramSizeFilter == size,
                                onClick = {
                                    onUpdateQuery { it.copy(paramSizeFilter = size) }
                                    if (!offlineMode) onSearch()
                                },
                                label = { Text(size.label) }
                            )
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(
                            value = discoveryState.query.architecture,
                            onValueChange = { arch -> onUpdateQuery { it.copy(architecture = arch) } },
                            label = { Text("Arch (Gemma, Qwen)") },
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                        OutlinedTextField(
                            value = discoveryState.query.quantizationFilter,
                            onValueChange = { q -> onUpdateQuery { it.copy(quantizationFilter = q) } },
                            label = { Text("Quant (INT4, Q4)") },
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(
                            value = discoveryState.query.taskFilter,
                            onValueChange = { t -> onUpdateQuery { it.copy(taskFilter = t) } },
                            label = { Text("Task (text-generation)") },
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                        OutlinedTextField(
                            value = discoveryState.query.licenseFilter,
                            onValueChange = { l -> onUpdateQuery { it.copy(licenseFilter = l) } },
                            label = { Text("License (apache-2.0)") },
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
            }
        }

        if (offlineMode) {
            item {
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        "Offline Mode is active. Hub discovery and downloads are disabled; already-downloaded models run 100% offline.",
                        style = MaterialTheme.typography.bodySmall,
                        color = AmberCaution,
                        modifier = Modifier.padding(14.dp)
                    )
                }
            }
        }

        if (discoveryState.isSearching) {
            item {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(16.dp),
                    horizontalArrangement = Arrangement.Center
                ) {
                    CircularProgressIndicator()
                }
            }
        }

        discoveryState.searchError?.let { err ->
            item {
                Text("Search error: $err", color = CrimsonAlert, style = MaterialTheme.typography.bodySmall)
            }
        }

        items(discoveryState.results, key = { it.repoId }) { model ->
            val compat = model.compatibility
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.4f)),
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { onInspectModel(model) }
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(model.repoId, style = MaterialTheme.typography.titleSmall)
                            Text(
                                "${model.architecture} · ${String.format("%.1f", model.parameterBillions)}B · ${model.quantization} · License: ${model.license}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        if (compat != null) {
                            CompatibilityTierBadge(compat.tier)
                        }
                    }

                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        StatusDotPill(
                            label = model.runtimeFormat.label,
                            active = model.runtimeFormat.directlyRunnableOnLiteRtLm
                        )
                        model.selectedRuntimeFile?.let { f ->
                            StatusDotPill("Size: ${ModelCompatibilityManager.formatBytes(f.sizeBytes)}", active = true)
                        }
                        model.contextLength?.let { ctx ->
                            StatusDotPill("Ctx: $ctx", active = true)
                        }
                        if (model.isGated) {
                            StatusDotPill("Gated (Token)", active = false, inactiveColor = AmberCaution)
                        }
                    }

                    model.conversionExplanation?.let { exp ->
                        Text(exp, style = MaterialTheme.typography.bodySmall, color = AmberCaution)
                    }

                    compat?.reasons?.firstOrNull()?.let { reason ->
                        Text(reason, style = MaterialTheme.typography.bodySmall, color = CrimsonAlert)
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            "Est. RAM: ${compat?.let { ModelCompatibilityManager.formatBytes(it.estimatedTotalRuntimeRamBytes) } ?: "N/A"}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(onClick = { onInspectModel(model) }) {
                                Text("Details")
                            }
                            Button(
                                onClick = { onDownloadModel(model) },
                                enabled = !offlineMode && !model.requiresConversion && compat?.canDownload == true && model.selectedRuntimeFile != null
                            ) {
                                Icon(Icons.Default.Download, null, Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("Download")
                            }
                        }
                    }
                }
            }
        }
    }

    // Model Card & Repository Files Detail Dialog
    discoveryState.selectedModelDetail?.let { detail ->
        AlertDialog(
            onDismissRequest = onDismissDetail,
            title = { Text(detail.repoId, style = MaterialTheme.typography.titleMedium) },
            text = {
                LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    item {
                        detail.compatibility?.let { c ->
                            CompatibilityTierBadge(c.tier)
                            Spacer(Modifier.height(6.dp))
                            Text(c.policyApplied, style = MaterialTheme.typography.bodySmall)
                            Text(
                                "Weights: ${ModelCompatibilityManager.formatBytes(c.weightSizeBytes)} · KV Cache: ${ModelCompatibilityManager.formatBytes(c.estimatedKvCacheBytes)} · Overhead: ${ModelCompatibilityManager.formatBytes(c.estimatedRuntimeOverheadBytes)}",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Text(
                                "Total Est. RAM: ${ModelCompatibilityManager.formatBytes(c.estimatedTotalRuntimeRamBytes)} (Safety Margin: ${ModelCompatibilityManager.formatBytes(c.recommendedSafetyMarginBytes)})",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary
                            )
                            c.reasons.forEach { r ->
                                Text("Blocked: $r", style = MaterialTheme.typography.bodySmall, color = CrimsonAlert)
                            }
                            c.warnings.forEach { w ->
                                Text("Warning: $w", style = MaterialTheme.typography.bodySmall, color = AmberCaution)
                            }
                        }
                    }
                    if (!detail.modelCardExcerpt.isNullOrBlank()) {
                        item {
                            Text("Model Card Excerpt", style = MaterialTheme.typography.titleSmall)
                            Text(detail.modelCardExcerpt, style = MaterialTheme.typography.bodySmall)
                        }
                    }
                    item {
                        Text("Repository Files (${detail.files.size})", style = MaterialTheme.typography.titleSmall)
                    }
                    items(detail.files.take(25)) { f ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                f.fileName,
                                style = MaterialTheme.typography.labelSmall,
                                color = if (f.isRunnableLiteRtLm) EmeraldMint else MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.weight(1f),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                "${f.formatLabel} · ${ModelCompatibilityManager.formatBytes(f.sizeBytes)}",
                                style = MaterialTheme.typography.labelSmall
                            )
                        }
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        onDownloadModel(detail)
                        onDismissDetail()
                    },
                    enabled = !offlineMode && !detail.requiresConversion && detail.compatibility?.canDownload == true && detail.selectedRuntimeFile != null
                ) {
                    Text("Download Compatible Asset")
                }
            },
            dismissButton = {
                TextButton(onClick = onDismissDetail) { Text("Close") }
            }
        )
    }
}
