package com.example.ui.screens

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
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Cancel
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.outlined.Memory
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.data.local.DownloadHistoryEntity
import com.example.data.local.DownloadedModelEntity
import com.example.hardware.CompatibilityReport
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
    var pendingDeleteModel by remember { mutableStateOf<DownloadedModelEntity?>(null) }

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
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // Runtime load error / crash-recovery notice
        if (!inferenceState.lastError.isNullOrBlank() || !inferenceState.memoryPressureWarning.isNullOrBlank()) {
            item {
                val msg = inferenceState.lastError ?: inferenceState.memoryPressureWarning.orEmpty()
                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    shape = RoundedCornerShape(16.dp),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = msg,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.padding(14.dp)
                    )
                }
            }
        }

        // Installed / Downloaded Models
        item {
            SectionHeader("On-Device Models (${downloadedModels.size})")
            if (downloadedModels.isEmpty()) {
                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    shape = RoundedCornerShape(18.dp),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(18.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Text(
                            "No local models installed",
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            "Download a .litertlm or .gguf model from Hugging Face Hub below to chat 100% offline.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }

        items(downloadedModels.distinctBy { it.repoId }, key = { "local_${it.repoId}" }) { model ->
            val isLoaded = inferenceState.activeModel?.repoId == model.repoId && inferenceState.isReady
            val isLoadingThis = inferenceState.isLoading && inferenceState.activeModel?.repoId == model.repoId
            val compat = remember(model.repoId, model.fileSizeBytes) { evaluateLocalCompatibility(model) }
            val ramRatio = if (compat.availablePhysicalRamBytes > 0L) {
                (compat.estimatedTotalRuntimeRamBytes.toFloat() / compat.availablePhysicalRamBytes.toFloat()).coerceIn(0f, 1f)
            } else 0f

            Surface(
                color = MaterialTheme.colorScheme.surfaceContainer,
                shape = RoundedCornerShape(18.dp),
                border = BorderStroke(
                    width = if (isLoaded) 1.5.dp else 1.dp,
                    color = if (isLoaded) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .animateItem(
                        fadeInSpec = tween(220),
                        fadeOutSpec = tween(160),
                        placementSpec = spring(stiffness = Spring.StiffnessMediumLow)
                    )
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    // Header row: Name + Compatibility Badge
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.Top
                    ) {
                        Column(
                            modifier = Modifier.weight(1f).padding(end = 10.dp),
                            verticalArrangement = Arrangement.spacedBy(2.dp)
                        ) {
                            Text(
                                text = model.displayName,
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = model.repoId,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        CompatibilityTierBadge(compat.tier)
                    }

                    // Spec Chips
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        ModelSpecTag(model.architecture)
                        ModelSpecTag("${String.format("%.1f", model.parameterBillions)}B")
                        ModelSpecTag(model.quantization)
                        ModelSpecTag(ModelCompatibilityManager.formatBytes(model.fileSizeBytes))
                        if (isLoaded) {
                            StatusDotPill(
                                label = "Active · ${inferenceState.activeBackend?.name ?: "CPU"}",
                                active = true
                            )
                        } else if (model.sha256Verified) {
                            ModelSpecTag("Verified")
                        }
                    }

                    // Memory Fit Bar
                    Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Icon(
                                    Icons.Outlined.Memory,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(14.dp)
                                )
                                Text(
                                    text = "Est. RAM ${ModelCompatibilityManager.formatBytes(compat.estimatedTotalRuntimeRamBytes)}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Text(
                                text = "${ModelCompatibilityManager.formatBytes(compat.availablePhysicalRamBytes)} free",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        LinearProgressIndicator(
                            progress = { ramRatio },
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(2.dp)
                                .clip(RoundedCornerShape(1.dp)),
                            color = MaterialTheme.colorScheme.primary,
                            trackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                            strokeCap = StrokeCap.Round
                        )
                    }

                    // Actions
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        if (isLoaded) {
                            OutlinedButton(
                                onClick = onUnloadModel,
                                shape = RoundedCornerShape(12.dp),
                                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("unload_model_btn")
                            ) {
                                Text("Unload (${inferenceState.activeBackend?.name ?: "CPU"})")
                            }
                        } else {
                            Button(
                                onClick = { onLoadModel(model, InferenceBackendCapability.CPU) },
                                enabled = !inferenceState.isLoading && compat.canRunOnDevice,
                                shape = RoundedCornerShape(12.dp),
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("load_model_btn")
                            ) {
                                if (isLoadingThis) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(15.dp),
                                        strokeWidth = 2.dp,
                                        color = MaterialTheme.colorScheme.onPrimary
                                    )
                                    Spacer(Modifier.width(8.dp))
                                }
                                Text(if (isLoadingThis) "Loading…" else "Load")
                            }
                            if (model.supportsGpu) {
                                OutlinedButton(
                                    onClick = { onLoadModel(model, InferenceBackendCapability.GPU) },
                                    enabled = !inferenceState.isLoading && compat.canRunOnDevice,
                                    shape = RoundedCornerShape(12.dp),
                                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
                                ) {
                                    Text("GPU")
                                }
                            }
                        }
                        IconButton(onClick = { pendingDeleteModel = model }) {
                            Icon(
                                Icons.Default.DeleteOutline,
                                contentDescription = "Delete Model",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }
        }

        // Active / Recent Downloads
        if (downloadHistory.isNotEmpty()) {
            item { SectionHeader("Downloads") }
            items(downloadHistory.distinctBy { it.id }.take(6), key = { "hist_${it.id}" }) { item ->
                val pct = if (item.totalBytes > 0L) (item.downloadedBytes.toFloat() / item.totalBytes.toFloat()).coerceIn(0f, 1f) else 0f
                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    shape = RoundedCornerShape(16.dp),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = item.fileName,
                                style = MaterialTheme.typography.titleSmall,
                                modifier = Modifier.weight(1f),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Spacer(Modifier.width(8.dp))
                            StatusDotPill(
                                label = item.status,
                                active = item.status == ModelDownloadWorker.STATUS_DOWNLOADING ||
                                    item.status == ModelDownloadWorker.STATUS_COMPLETED
                            )
                        }
                        if (item.status == ModelDownloadWorker.STATUS_DOWNLOADING ||
                            item.status == ModelDownloadWorker.STATUS_PAUSED ||
                            item.status == ModelDownloadWorker.STATUS_QUEUED
                        ) {
                            LinearProgressIndicator(
                                progress = { pct },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(2.dp)
                                    .clip(RoundedCornerShape(1.dp)),
                                color = MaterialTheme.colorScheme.primary,
                                trackColor = MaterialTheme.colorScheme.surfaceContainerHighest
                            )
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
                                        Icon(Icons.Default.Cancel, contentDescription = "Cancel Download")
                                    }
                                }
                            }
                        }
                        item.errorMessage?.let { err ->
                            Text(err, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
        }

        // Hugging Face Hub Discovery Header & Pill Search Bar
        item {
            SectionHeader("Hugging Face Discovery")
            Surface(
                color = MaterialTheme.colorScheme.surfaceContainer,
                shape = RoundedCornerShape(28.dp),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 8.dp, end = 6.dp, top = 4.dp, bottom = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    TextField(
                        value = discoveryState.query.query,
                        onValueChange = { txt -> onUpdateQuery { it.copy(query = txt) } },
                        placeholder = {
                            Text(
                                "Search gemma, qwen, litert...",
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        },
                        singleLine = true,
                        colors = TextFieldDefaults.colors(
                            focusedContainerColor = Color.Transparent,
                            unfocusedContainerColor = Color.Transparent,
                            disabledContainerColor = Color.Transparent,
                            focusedIndicatorColor = Color.Transparent,
                            unfocusedIndicatorColor = Color.Transparent
                        ),
                        modifier = Modifier
                            .weight(1f)
                            .testTag("hf_search_input")
                    )
                    Surface(
                        onClick = onSearch,
                        enabled = !discoveryState.isSearching && !offlineMode,
                        shape = CircleShape,
                        color = if (!offlineMode) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceContainerHigh,
                        modifier = Modifier
                            .size(42.dp)
                            .testTag("hf_search_button")
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                Icons.Default.Search,
                                contentDescription = "Search Hub",
                                tint = if (!offlineMode) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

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
                    Text(
                        "LiteRT-LM (.litertlm) only",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                TextButton(onClick = { showFilters = !showFilters }) {
                    Icon(Icons.Default.Tune, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(if (showFilters) "Hide Filters" else "Filters")
                }
            }

            AnimatedVisibility(
                visible = showFilters,
                enter = fadeIn(tween(220)) + expandVertically(tween(220)),
                exit = fadeOut(tween(160)) + shrinkVertically(tween(160))
            ) {
                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    shape = RoundedCornerShape(16.dp),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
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
        }

        if (offlineMode) {
            item {
                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    shape = RoundedCornerShape(14.dp),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        "Offline Mode is active. Hub discovery and downloads are paused; installed models run 100% locally.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(14.dp)
                    )
                }
            }
        }

        if (discoveryState.isSearching) {
            item {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(24.dp),
                    horizontalArrangement = Arrangement.Center
                ) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(26.dp),
                        strokeWidth = 2.dp,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
            }
        }

        discoveryState.searchError?.let { err ->
            item {
                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    shape = RoundedCornerShape(14.dp),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        "Search error: $err",
                        color = MaterialTheme.colorScheme.onSurface,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(14.dp)
                    )
                }
            }
        }

        // Editorial Discovery Model Cards
        items(discoveryState.results.distinctBy { it.repoId }, key = { "hub_${it.repoId}" }) { model ->
            val compat = model.compatibility
            val org = model.repoId.substringBefore("/", missingDelimiterValue = "community")
            val shortName = model.repoId.substringAfter("/", missingDelimiterValue = model.displayName)
            val ramRatio = if (compat != null && compat.availablePhysicalRamBytes > 0L) {
                (compat.estimatedTotalRuntimeRamBytes.toFloat() / compat.availablePhysicalRamBytes.toFloat()).coerceIn(0f, 1f)
            } else 0f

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
                    .clickable { onInspectModel(model) }
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    // Header: Org + Title + Tier Badge
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.Top
                    ) {
                        Column(
                            modifier = Modifier.weight(1f).padding(end = 10.dp),
                            verticalArrangement = Arrangement.spacedBy(2.dp)
                        ) {
                            Text(
                                text = org,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = shortName,
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        if (compat != null) {
                            CompatibilityTierBadge(compat.tier)
                        }
                    }

                    // Spec Tag Strip
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        ModelSpecTag(model.architecture)
                        ModelSpecTag("${String.format("%.1f", model.parameterBillions)}B")
                        ModelSpecTag(model.quantization)
                        model.selectedRuntimeFile?.let { f ->
                            ModelSpecTag(ModelCompatibilityManager.formatBytes(f.sizeBytes))
                        }
                        model.contextLength?.let { ctx ->
                            ModelSpecTag("Ctx $ctx")
                        }
                        ModelSpecTag(model.runtimeFormat.label)
                        if (model.isGated) {
                            ModelSpecTag("Gated")
                        }
                    }

                    // Memory Fit Bar & Summary
                    if (compat != null) {
                        Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = "Est. Runtime RAM: ${ModelCompatibilityManager.formatBytes(compat.estimatedTotalRuntimeRamBytes)}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Text(
                                    text = model.license,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            LinearProgressIndicator(
                                progress = { ramRatio },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(2.dp)
                                    .clip(RoundedCornerShape(1.dp)),
                                color = MaterialTheme.colorScheme.primary,
                                trackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                                strokeCap = StrokeCap.Round
                            )
                        }
                    }

                    val noteText = model.conversionExplanation ?: compat?.reasons?.firstOrNull()
                    if (!noteText.isNullOrBlank()) {
                        Text(
                            text = noteText,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }

                    HorizontalDivider(thickness = 0.5.dp, color = MaterialTheme.colorScheme.outline)

                    // Action Row
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        OutlinedButton(
                            onClick = { onInspectModel(model) },
                            shape = RoundedCornerShape(12.dp),
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                            modifier = Modifier.weight(0.9f)
                        ) {
                            Text("Details")
                        }
                        Button(
                            onClick = { onDownloadModel(model) },
                            enabled = !offlineMode && compat?.canDownload == true && model.selectedRuntimeFile != null,
                            shape = RoundedCornerShape(12.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = MaterialTheme.colorScheme.primary,
                                contentColor = MaterialTheme.colorScheme.onPrimary
                            ),
                            modifier = Modifier.weight(1.3f)
                        ) {
                            Icon(Icons.Default.Download, null, Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Download")
                        }
                    }
                }
            }
        }
    }

    // Delete Confirmation Dialog
    pendingDeleteModel?.let { target ->
        AlertDialog(
            onDismissRequest = { pendingDeleteModel = null },
            title = { Text("Remove Model?") },
            text = {
                Text(
                    "Delete '${target.displayName}' (${ModelCompatibilityManager.formatBytes(target.fileSizeBytes)}) from device storage?",
                    style = MaterialTheme.typography.bodySmall
                )
            },
            confirmButton = {
                Button(onClick = {
                    onDeleteModel(target)
                    pendingDeleteModel = null
                }) { Text("Delete") }
            },
            dismissButton = {
                TextButton(onClick = { pendingDeleteModel = null }) { Text("Cancel") }
            }
        )
    }

    // Model Card & Repository Files Detail Dialog
    discoveryState.selectedModelDetail?.let { detail ->
        AlertDialog(
            onDismissRequest = onDismissDetail,
            title = { Text(detail.repoId, style = MaterialTheme.typography.titleMedium) },
            text = {
                LazyColumn(
                    modifier = Modifier.heightIn(max = 420.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    item {
                        detail.compatibility?.let { c ->
                            CompatibilityTierBadge(c.tier)
                            Spacer(Modifier.height(8.dp))
                            Text(c.policyApplied, style = MaterialTheme.typography.bodySmall)
                            Spacer(Modifier.height(4.dp))
                            Text(
                                "Weights: ${ModelCompatibilityManager.formatBytes(c.weightSizeBytes)} · KV Cache: ${ModelCompatibilityManager.formatBytes(c.estimatedKvCacheBytes)} · Overhead: ${ModelCompatibilityManager.formatBytes(c.estimatedRuntimeOverheadBytes)}",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Text(
                                "Total Est. RAM: ${ModelCompatibilityManager.formatBytes(c.estimatedTotalRuntimeRamBytes)} (Margin: ${ModelCompatibilityManager.formatBytes(c.recommendedSafetyMarginBytes)})",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            c.reasons.forEach { r ->
                                Text("Blocked: $r", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurface)
                            }
                            c.warnings.forEach { w ->
                                Text("Note: $w", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                    if (!detail.modelCardExcerpt.isNullOrBlank()) {
                        item {
                            HorizontalDivider(thickness = 0.5.dp, color = MaterialTheme.colorScheme.outline)
                            Spacer(Modifier.height(6.dp))
                            Text("Model Card", style = MaterialTheme.typography.titleSmall)
                            Spacer(Modifier.height(4.dp))
                            Text(detail.modelCardExcerpt, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                    item {
                        HorizontalDivider(thickness = 0.5.dp, color = MaterialTheme.colorScheme.outline)
                        Spacer(Modifier.height(6.dp))
                        Text("Repository Files (${detail.files.size})", style = MaterialTheme.typography.titleSmall)
                    }
                    items(detail.files.distinctBy { it.fileName }.take(25), key = { it.fileName }) { f ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                f.fileName,
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = if (f.isRunnableLiteRtLm || f.isRunnableGguf) FontWeight.SemiBold else FontWeight.Normal,
                                color = if (f.isRunnableLiteRtLm || f.isRunnableGguf) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.weight(1f),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                "${f.formatLabel} · ${ModelCompatibilityManager.formatBytes(f.sizeBytes)}",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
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
                    enabled = !offlineMode && detail.compatibility?.canDownload == true && detail.selectedRuntimeFile != null
                ) {
                    Text("Download")
                }
            },
            dismissButton = {
                TextButton(onClick = onDismissDetail) { Text("Close") }
            }
        )
    }
}

@Composable
private fun ModelSpecTag(label: String) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        shape = RoundedCornerShape(8.dp),
        border = BorderStroke(0.5.dp, MaterialTheme.colorScheme.outline)
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
        )
    }
}
