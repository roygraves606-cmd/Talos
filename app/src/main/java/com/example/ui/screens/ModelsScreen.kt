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
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Cancel
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.outlined.Memory
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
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
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.data.local.DownloadHistoryEntity
import com.example.data.local.DownloadedModelEntity
import com.example.hardware.CompatibilityReport
import com.example.hardware.InferenceBackendCapability
import com.example.hardware.ModelCompatibilityManager
import com.example.huggingface.HfDiscoveredModel
import com.example.huggingface.HfRepoFile
import com.example.huggingface.ModelDownloadWorker
import com.example.huggingface.ModelFamilyFilter
import com.example.huggingface.ModelSearchQuery
import com.example.huggingface.ModelSortOption
import com.example.huggingface.OllamaModelPreview
import com.example.huggingface.ParamSizeFilter
import com.example.inference.InferenceRuntimeState
import com.example.ui.ModelDiscoverySource
import com.example.ui.ModelsDiscoveryUiState
import com.example.ui.components.CompatibilityTierBadge
import com.example.ui.components.SectionHeader
import com.example.ui.components.StatusDotPill
import java.util.Locale

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ModelsScreen(
    discoveryState: ModelsDiscoveryUiState,
    downloadedModels: List<DownloadedModelEntity>,
    downloadHistory: List<DownloadHistoryEntity>,
    inferenceState: InferenceRuntimeState,
    offlineMode: Boolean,
    evaluateLocalCompatibility: (DownloadedModelEntity) -> CompatibilityReport,
    onSelectSource: (ModelDiscoverySource) -> Unit = {},
    onUpdateQuery: ((ModelSearchQuery) -> ModelSearchQuery) -> Unit,
    onSearch: (Boolean) -> Unit,
    onLoadMore: () -> Unit,
    onInspectModel: (HfDiscoveredModel) -> Unit,
    onSelectRuntimeFile: (HfDiscoveredModel, HfRepoFile) -> Unit,
    onDismissDetail: () -> Unit,
    onDownloadModel: (HfDiscoveredModel) -> Unit,
    onUpdateOllamaInput: (String) -> Unit = {},
    onLookupOllama: (Boolean) -> Unit = {},
    onDownloadOllama: (OllamaModelPreview) -> Unit = {},
    onPauseDownload: (DownloadHistoryEntity) -> Unit,
    onResumeDownload: (DownloadHistoryEntity) -> Unit,
    onCancelDownload: (DownloadHistoryEntity) -> Unit,
    onDeleteDownloadHistory: (DownloadHistoryEntity) -> Unit = {},
    onClearDownloadHistory: () -> Unit = {},
    onLoadModel: (DownloadedModelEntity, InferenceBackendCapability?) -> Unit,
    onUnloadModel: () -> Unit,
    onDeleteModel: (DownloadedModelEntity) -> Unit,
    onDownloadMissingMmproj: (DownloadedModelEntity) -> Unit = {},
    availableRamBytes: Long = 0L,
    totalRamBytes: Long = 0L,
    onDismissRuntimeError: () -> Unit = {},
    onDismissSearchError: () -> Unit = {},
    onDismissOllamaError: () -> Unit = {}
) {
    var showFilters by remember { mutableStateOf(false) }
    var pendingDeleteModel by remember { mutableStateOf<DownloadedModelEntity?>(null) }

    LaunchedEffect(Unit) {
        if (discoveryState.results.isEmpty() && !discoveryState.isSearching) {
            onSearch(false)
        }
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .testTag("models_screen"),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // Dismissible runtime load error / thermal / memory-pressure notice
        val runtimeNotice = inferenceState.lastError
            ?: inferenceState.thermalWarning
            ?: inferenceState.memoryPressureWarning
        if (!runtimeNotice.isNullOrBlank()) {
            item(key = "runtime_notice_banner") {
                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    shape = RoundedCornerShape(16.dp),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("runtime_error_banner")
                ) {
                    Row(
                        modifier = Modifier.padding(start = 14.dp, top = 10.dp, bottom = 10.dp, end = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = runtimeNotice,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.weight(1f)
                        )
                        TextButton(
                            onClick = onDismissRuntimeError,
                            modifier = Modifier.testTag("dismiss_runtime_error_btn")
                        ) {
                            Text("Dismiss")
                        }
                    }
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
            val compat = remember(model.repoId, model.fileSizeBytes, availableRamBytes, totalRamBytes) {
                evaluateLocalCompatibility(model)
            }
            val budgetBytes = compat.effectiveRamBudgetBytes.takeIf { it > 0L } ?: compat.availablePhysicalRamBytes
            val ramRatio = if (budgetBytes > 0L && compat.estimatedTotalRuntimeRamBytes > 0L) {
                (compat.estimatedTotalRuntimeRamBytes.toFloat() / budgetBytes.toFloat()).coerceIn(0f, 1f)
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

                    val isGgufFile = model.fileName.endsWith(".gguf", ignoreCase = true)
                    val availableMmprojs = remember(model.localPath, downloadHistory.size) {
                        if (isGgufFile) {
                            com.example.inference.LlamaCppRunner.findAvailableMmprojs(java.io.File(model.localPath))
                        } else emptyList()
                    }
                    val looksLikeVisionModel = remember(model.repoId, model.fileName, model.displayName) {
                        val lower = "${model.repoId} ${model.fileName} ${model.displayName}".lowercase(Locale.US)
                        lower.contains("-vl") || lower.contains("vl-") || lower.contains("_vl") ||
                            lower.contains("vision") || lower.contains("llava") ||
                            lower.contains("minicpm-v") || lower.contains("internvl") ||
                            lower.contains("smolvlm") || lower.contains("pixtral")
                    }

                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        ModelSpecTag(model.architecture)
                        ModelSpecTag(ModelCompatibilityManager.formatParamsOrUnknown(model.parameterBillions))
                        ModelSpecTag(model.quantization)
                        ModelSpecTag(ModelCompatibilityManager.formatModelSizeOrUnknown(model.fileSizeBytes))
                        if (isGgufFile && availableMmprojs.isNotEmpty()) {
                            ModelSpecTag("Vision mmproj Ready")
                        } else if (isGgufFile && looksLikeVisionModel && compat.canRunOnDevice) {
                            ModelSpecTag("Vision mmproj Missing")
                        }
                        if (isLoaded) {
                            StatusDotPill(
                                label = "Active · ${inferenceState.activeBackend?.name ?: "CPU"}",
                                active = true
                            )
                        } else if (model.sha256Verified) {
                            ModelSpecTag("Verified")
                        }
                    }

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
                                    text = if (compat.estimatedTotalRuntimeRamBytes > 0L) {
                                        "Est. RAM ${ModelCompatibilityManager.formatBytes(compat.estimatedTotalRuntimeRamBytes)}"
                                    } else {
                                        "Est. RAM Unknown"
                                    },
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

                    if (!compat.canRunOnDevice && compat.reasons.isNotEmpty()) {
                        Text(
                            text = compat.reasons.first(),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }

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
                                Text(
                                    text = if (isLoadingThis) (inferenceState.loadingStatusText ?: "Loading…") else "Load",
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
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
                            if (isGgufFile && looksLikeVisionModel && availableMmprojs.isEmpty() && compat.canRunOnDevice && !offlineMode) {
                                OutlinedButton(
                                    onClick = { onDownloadMissingMmproj(model) },
                                    shape = RoundedCornerShape(12.dp),
                                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                                    modifier = Modifier.testTag("get_mmproj_btn_${model.repoId}")
                                ) {
                                    Text("Get mmproj")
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
            val hasClearableDownloadHistory = downloadHistory.any {
                it.status != ModelDownloadWorker.STATUS_DOWNLOADING &&
                    it.status != ModelDownloadWorker.STATUS_QUEUED &&
                    it.status != ModelDownloadWorker.STATUS_VERIFYING
            }
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    SectionHeader("Downloads")
                    if (hasClearableDownloadHistory) {
                        TextButton(
                            onClick = onClearDownloadHistory,
                            modifier = Modifier.testTag("clear_download_history_btn")
                        ) {
                            Text("Clear History")
                        }
                    }
                }
            }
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
                            val totalLabel = if (item.totalBytes > 0L) {
                                ModelCompatibilityManager.formatModelSizeOrUnknown(item.totalBytes)
                            } else {
                                "Unknown"
                            }
                            Text(
                                "${ModelCompatibilityManager.formatBytes(item.downloadedBytes)} / $totalLabel",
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
                                IconButton(
                                    onClick = { onDeleteDownloadHistory(item) },
                                    modifier = Modifier.testTag("delete_download_history_${item.id}")
                                ) {
                                    Icon(
                                        Icons.Default.DeleteOutline,
                                        contentDescription = "Delete Download History",
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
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

        // Model Discovery Header + Source Switcher (Hugging Face / Ollama Library)
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                SectionHeader(
                    if (discoveryState.activeSource == ModelDiscoverySource.OLLAMA) {
                        "Ollama Library"
                    } else {
                        "Hugging Face Discovery"
                    }
                )
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (discoveryState.activeSource == ModelDiscoverySource.HUGGING_FACE && discoveryState.fromCache) {
                        ModelSpecTag("Cached")
                    }
                    IconButton(
                        onClick = {
                            if (discoveryState.activeSource == ModelDiscoverySource.OLLAMA) {
                                onLookupOllama(true)
                            } else {
                                onSearch(true)
                            }
                        },
                        enabled = if (discoveryState.activeSource == ModelDiscoverySource.OLLAMA) {
                            !discoveryState.isLoadingOllama && !offlineMode && discoveryState.ollamaInput.isNotBlank()
                        } else {
                            !discoveryState.isSearching && !offlineMode
                        },
                        modifier = Modifier.testTag("hf_refresh_button")
                    ) {
                        Icon(
                            Icons.Default.Refresh,
                            contentDescription = "Refresh Models",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 10.dp)
            ) {
                ModelDiscoverySource.entries.forEach { source ->
                    FilterChip(
                        selected = discoveryState.activeSource == source,
                        onClick = { onSelectSource(source) },
                        label = { Text(source.label) },
                        modifier = Modifier.testTag("source_chip_${source.name.lowercase(Locale.US)}")
                    )
                }
            }

            if (discoveryState.activeSource == ModelDiscoverySource.OLLAMA) {
                OllamaSourcePanel(
                    discoveryState = discoveryState,
                    offlineMode = offlineMode,
                    onUpdateOllamaInput = onUpdateOllamaInput,
                    onLookupOllama = onLookupOllama,
                    onDownloadOllama = onDownloadOllama,
                    onDismissOllamaError = onDismissOllamaError
                )
            }
        }

        if (discoveryState.activeSource == ModelDiscoverySource.HUGGING_FACE) {
        // Hugging Face Search Bar, Family Chips & Sort Bar
        item {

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
                                "Search Llama, Qwen, Gemma, Ministral, GGUF...",
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                        keyboardActions = KeyboardActions(onSearch = { onSearch(false) }),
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
                        onClick = { onSearch(false) },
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

            // Model Family Chips
            LazyRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.testTag("hf_family_chips")
            ) {
                items(ModelFamilyFilter.entries) { family ->
                    FilterChip(
                        selected = discoveryState.query.familyFilter == family,
                        onClick = {
                            onUpdateQuery { it.copy(familyFilter = family) }
                            onSearch(false)
                        },
                        label = { Text(family.label) },
                        modifier = Modifier.testTag("family_chip_${family.name.lowercase(Locale.US)}")
                    )
                }
            }

            Spacer(modifier = Modifier.height(6.dp))

            // Sort Chips + Separate Uncensored Toggle + More Filters Toggle
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                LazyRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier
                        .weight(1f)
                        .testTag("hf_sort_chips")
                ) {
                    item(key = "uncensored_toggle_chip") {
                        FilterChip(
                            selected = discoveryState.query.uncensoredOnly,
                            onClick = {
                                onUpdateQuery { it.copy(uncensoredOnly = !it.uncensoredOnly) }
                                onSearch(false)
                            },
                            label = { Text("Uncensored") },
                            modifier = Modifier.testTag("hf_uncensored_chip")
                        )
                    }
                    items(ModelSortOption.entries) { sort ->
                        FilterChip(
                            selected = discoveryState.query.sortOption == sort,
                            onClick = {
                                onUpdateQuery { it.copy(sortOption = sort) }
                                onSearch(false)
                            },
                            label = { Text(sort.label) },
                            modifier = Modifier.testTag("sort_chip_${sort.name.lowercase(Locale.US)}")
                        )
                    }
                }
                TextButton(
                    onClick = { showFilters = !showFilters },
                    modifier = Modifier.testTag("hf_toggle_filters_btn")
                ) {
                    Icon(Icons.Default.Tune, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(if (showFilters) "Hide" else "Filters")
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
                                        onSearch(false)
                                    },
                                    label = { Text(size.label) }
                                )
                            }
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedTextField(
                                value = discoveryState.query.architecture,
                                onValueChange = { arch -> onUpdateQuery { it.copy(architecture = arch) } },
                                label = { Text("Arch (Llama, Ministral)") },
                                singleLine = true,
                                modifier = Modifier.weight(1f)
                            )
                            OutlinedTextField(
                                value = discoveryState.query.quantizationFilter,
                                onValueChange = { q -> onUpdateQuery { it.copy(quantizationFilter = q) } },
                                label = { Text("Quant (Q4_K_M, INT4)") },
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
                        "Offline Mode is active. Live searches and downloads are paused; cached discovery results remain viewable.",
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
            item(key = "hf_search_error_banner") {
                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    shape = RoundedCornerShape(14.dp),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(start = 14.dp, top = 10.dp, bottom = 10.dp, end = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            "Search error: $err",
                            color = MaterialTheme.colorScheme.onSurface,
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.weight(1f)
                        )
                        TextButton(onClick = onDismissSearchError) {
                            Text("Dismiss")
                        }
                    }
                }
            }
        }

        if (!discoveryState.isSearching && discoveryState.results.isEmpty() && discoveryState.searchError == null) {
            item {
                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    shape = RoundedCornerShape(16.dp),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = "No matching .litertlm or GGUF models found. Try adjusting search terms or filters.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(16.dp)
                    )
                }
            }
        }

        // Discovery Model Cards
        items(discoveryState.results.distinctBy { it.repoId }, key = { "hub_${it.repoId}" }) { model ->
            val compat = model.compatibility
            val org = model.repoId.substringBefore("/", missingDelimiterValue = "community")
            val shortName = model.repoId.substringAfter("/", missingDelimiterValue = model.displayName)
            val budgetBytes = compat?.let { it.effectiveRamBudgetBytes.takeIf { b -> b > 0L } ?: it.availablePhysicalRamBytes } ?: 0L
            val ramRatio = if (compat != null && budgetBytes > 0L && compat.estimatedTotalRuntimeRamBytes > 0L) {
                (compat.estimatedTotalRuntimeRamBytes.toFloat() / budgetBytes.toFloat()).coerceIn(0f, 1f)
            } else 0f
            val ggufCount = model.files.count { it.isRunnableGguf }
            val sizeLabel = ModelCompatibilityManager.formatModelSizeOrUnknown(model.selectedRuntimeFile?.sizeBytes)
            val paramsLabel = ModelCompatibilityManager.formatParamsOrUnknown(model.parameterBillions)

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
                    .testTag("hf_model_card_${model.repoId}")
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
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
                        if (!model.isSupportedForDevice) {
                            Surface(
                                color = MaterialTheme.colorScheme.surfaceContainerHighest,
                                shape = RoundedCornerShape(50),
                                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                                modifier = Modifier.testTag("unsupported_badge_${model.repoId}")
                            ) {
                                Text(
                                    text = "Unsupported",
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.SemiBold,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                                )
                            }
                        } else if (compat != null) {
                            CompatibilityTierBadge(compat.tier)
                        }
                    }

                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        ModelSpecTag(model.architecture)
                        ModelSpecTag("Params: $paramsLabel")
                        ModelSpecTag(
                            if (ggufCount > 1) "${model.quantization} · $ggufCount quants" else model.quantization
                        )
                        ModelSpecTag("Size: $sizeLabel")
                        model.contextLength?.let { ctx ->
                            ModelSpecTag("Ctx $ctx")
                        }
                        ModelSpecTag(model.runtimeFormat.label)
                        ModelSpecTag(model.gatedStatus)
                    }

                    if (compat != null) {
                        Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = if (compat.estimatedTotalRuntimeRamBytes > 0L) {
                                        "Est. Runtime RAM: ${ModelCompatibilityManager.formatBytes(compat.estimatedTotalRuntimeRamBytes)}"
                                    } else {
                                        "Est. Runtime RAM: Unknown"
                                    },
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Text(
                                    text = "License: ${model.license}",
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

                    val selectableCardFiles = remember(model.repoId, model.files) {
                        model.files.filter { it.isRunnableGguf || it.isRunnableLiteRtLm }
                    }
                    if (selectableCardFiles.size > 1) {
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(
                                text = "Choose Quantization (${selectableCardFiles.size} fit this phone)",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                items(selectableCardFiles, key = { "card_q_${model.repoId}_${it.fileName}" }) { quantFile ->
                                    val isChosen = model.selectedRuntimeFile?.fileName == quantFile.fileName
                                    val qName = quantFile.quantizationLabel ?: quantFile.formatLabel
                                    val qSize = ModelCompatibilityManager.formatModelSizeOrUnknown(quantFile.sizeBytes)
                                    FilterChip(
                                        selected = isChosen,
                                        onClick = { onSelectRuntimeFile(model, quantFile) },
                                        label = { Text("$qName · $qSize") },
                                        modifier = Modifier.testTag("card_quant_chip_${model.repoId}_${quantFile.fileName}")
                                    )
                                }
                            }
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Downloads ${formatMetricCount(model.downloads)} · Likes ${formatMetricCount(model.likes)}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }

                    val noteText = model.unsupportedReason ?: model.conversionExplanation ?: compat?.reasons?.firstOrNull()
                    if (!noteText.isNullOrBlank()) {
                        Text(
                            text = if (!model.isSupportedForDevice) "Unsupported: $noteText" else noteText,
                            style = MaterialTheme.typography.bodySmall,
                            color = if (!model.isSupportedForDevice) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }

                    HorizontalDivider(thickness = 0.5.dp, color = MaterialTheme.colorScheme.outline)

                    val showDownloadButton = !offlineMode &&
                        model.isSupportedForDevice &&
                        compat?.canDownload == true &&
                        compat.canRunOnDevice &&
                        model.selectedRuntimeFile != null
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        OutlinedButton(
                            onClick = { onInspectModel(model) },
                            shape = RoundedCornerShape(12.dp),
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                            modifier = Modifier.weight(if (showDownloadButton) 0.9f else 1f)
                        ) {
                            Text("Model Card")
                        }
                        if (showDownloadButton) {
                            Button(
                                onClick = { onDownloadModel(model) },
                                shape = RoundedCornerShape(12.dp),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = MaterialTheme.colorScheme.primary,
                                    contentColor = MaterialTheme.colorScheme.onPrimary
                                ),
                                modifier = Modifier
                                    .weight(1.3f)
                                    .testTag("hf_download_btn_${model.repoId}")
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

        // Load More Pagination Footer
        if (discoveryState.canLoadMore && !offlineMode) {
            item {
                OutlinedButton(
                    onClick = onLoadMore,
                    enabled = !discoveryState.isLoadingMore && !discoveryState.isSearching,
                    shape = RoundedCornerShape(14.dp),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 4.dp)
                        .testTag("hf_load_more_btn")
                ) {
                    if (discoveryState.isLoadingMore) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp
                        )
                        Spacer(Modifier.width(8.dp))
                        Text("Loading More…")
                    } else {
                        Text("Load More Models")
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
                    "Delete '${target.displayName}' (${ModelCompatibilityManager.formatModelSizeOrUnknown(target.fileSizeBytes)}) from device storage?",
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

    // Model Card & Quantization / Repository Files Detail Dialog
    discoveryState.selectedModelDetail?.let { detail ->
        val runnableGgufFiles = remember(detail.repoId, detail.files) {
            detail.files.filter { it.isRunnableGguf }
        }
        val runnableLiteRtFiles = remember(detail.repoId, detail.files) {
            detail.files.filter { it.isRunnableLiteRtLm }
        }
        val selectableArtifacts = runnableGgufFiles.ifEmpty { runnableLiteRtFiles }

        AlertDialog(
            onDismissRequest = onDismissDetail,
            title = {
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(detail.repoId, style = MaterialTheme.typography.titleMedium)
                    Text(
                        text = "${detail.author} · Downloads ${formatMetricCount(detail.downloads)} · Likes ${formatMetricCount(detail.likes)}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            },
            text = {
                LazyColumn(
                    modifier = Modifier
                        .heightIn(max = 460.dp)
                        .testTag("model_card_dialog_list"),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    item {
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            ModelSpecTag("Params: ${ModelCompatibilityManager.formatParamsOrUnknown(detail.parameterBillions)}")
                            ModelSpecTag("Size: ${ModelCompatibilityManager.formatModelSizeOrUnknown(detail.selectedRuntimeFile?.sizeBytes)}")
                            ModelSpecTag("License: ${detail.license}")
                            ModelSpecTag(detail.gatedStatus)
                            ModelSpecTag("Arch: ${detail.architecture}")
                            detail.selectedMmprojFile?.let { mm ->
                                ModelSpecTag("Vision mmproj: ${ModelCompatibilityManager.formatModelSizeOrUnknown(mm.sizeBytes)}")
                            }
                        }
                        detail.selectedMmprojFile?.let { mm ->
                            Spacer(Modifier.height(6.dp))
                            Text(
                                text = "Includes companion vision projector (${java.io.File(mm.fileName).name}); downloads automatically with GGUF.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                        if (discoveryState.isInspectingDetail) {
                            Spacer(Modifier.height(8.dp))
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp)
                                Text(
                                    "Fetching file sizes and model card…",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                        if (detail.isGated) {
                            Spacer(Modifier.height(6.dp))
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Icon(
                                    Icons.Default.Lock,
                                    contentDescription = null,
                                    modifier = Modifier.size(14.dp),
                                    tint = MaterialTheme.colorScheme.primary
                                )
                                Text(
                                    "Gated repository (${detail.gatedStatus}): accept license on Hugging Face and set your token in Settings to download.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }

                    item {
                        detail.compatibility?.let { c ->
                            CompatibilityTierBadge(c.tier)
                            Spacer(Modifier.height(6.dp))
                            Text(c.policyApplied, style = MaterialTheme.typography.bodySmall)
                            Spacer(Modifier.height(4.dp))
                            if (c.weightSizeBytes > 0L) {
                                Text(
                                    "Weights: ${ModelCompatibilityManager.formatModelSizeOrUnknown(c.weightSizeBytes)} · KV Cache: ${ModelCompatibilityManager.formatBytes(c.estimatedKvCacheBytes)} · Overhead: ${ModelCompatibilityManager.formatBytes(c.estimatedRuntimeOverheadBytes)}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Text(
                                    "Total Est. RAM: ${ModelCompatibilityManager.formatBytes(c.estimatedTotalRuntimeRamBytes)} (Margin: ${ModelCompatibilityManager.formatBytes(c.recommendedSafetyMarginBytes)})",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                            } else {
                                Text(
                                    "Download Size: Unknown · Est. RAM: Unknown",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            c.reasons.forEach { r ->
                                Text("Blocked: $r", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurface)
                            }
                            c.warnings.forEach { w ->
                                Text("Note: $w", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }

                    if (selectableArtifacts.isNotEmpty()) {
                        item {
                            HorizontalDivider(thickness = 0.5.dp, color = MaterialTheme.colorScheme.outline)
                            Spacer(Modifier.height(6.dp))
                            Text(
                                text = if (runnableGgufFiles.isNotEmpty()) {
                                    "GGUF Quantizations (${runnableGgufFiles.size})"
                                } else {
                                    "LiteRT-LM Bundles (${runnableLiteRtFiles.size})"
                                },
                                style = MaterialTheme.typography.titleSmall
                            )
                        }
                        items(selectableArtifacts.distinctBy { it.fileName }, key = { "quant_${it.fileName}" }) { artifact ->
                            val isSelected = detail.selectedRuntimeFile?.fileName == artifact.fileName
                            val quantName = artifact.quantizationLabel ?: artifact.formatLabel
                            val artifactSize = ModelCompatibilityManager.formatModelSizeOrUnknown(artifact.sizeBytes)
                            Surface(
                                color = if (isSelected) MaterialTheme.colorScheme.surfaceContainerHigh else MaterialTheme.colorScheme.surfaceContainerLow,
                                shape = RoundedCornerShape(12.dp),
                                border = BorderStroke(
                                    width = if (isSelected) 1.5.dp else 0.75.dp,
                                    color = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline
                                ),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { onSelectRuntimeFile(detail, artifact) }
                                    .testTag("quant_row_${artifact.fileName}")
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(
                                        modifier = Modifier.weight(1f).padding(end = 8.dp),
                                        verticalArrangement = Arrangement.spacedBy(2.dp)
                                    ) {
                                        Text(
                                            text = quantName,
                                            style = MaterialTheme.typography.labelMedium,
                                            fontWeight = FontWeight.SemiBold,
                                            color = MaterialTheme.colorScheme.onSurface
                                        )
                                        Text(
                                            text = artifact.fileName,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        Text(
                                            text = artifactSize,
                                            style = MaterialTheme.typography.labelMedium,
                                            fontWeight = FontWeight.Medium,
                                            color = MaterialTheme.colorScheme.onSurface
                                        )
                                        if (isSelected) {
                                            Icon(
                                                Icons.Default.CheckCircle,
                                                contentDescription = "Selected quantization",
                                                tint = MaterialTheme.colorScheme.primary,
                                                modifier = Modifier.size(16.dp)
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }

                    if (!detail.modelCardExcerpt.isNullOrBlank()) {
                        item {
                            HorizontalDivider(thickness = 0.5.dp, color = MaterialTheme.colorScheme.outline)
                            Spacer(Modifier.height(6.dp))
                            Text("Model Card", style = MaterialTheme.typography.titleSmall)
                            Spacer(Modifier.height(4.dp))
                            Text(
                                detail.modelCardExcerpt,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }

                    item {
                        HorizontalDivider(thickness = 0.5.dp, color = MaterialTheme.colorScheme.outline)
                        Spacer(Modifier.height(6.dp))
                        Text("Repository Files (${detail.files.size})", style = MaterialTheme.typography.titleSmall)
                        if (detail.files.isEmpty()) {
                            Spacer(Modifier.height(4.dp))
                            Text(
                                "No files reported in repository.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                    items(detail.files.distinctBy { it.fileName }.take(40), key = { it.fileName }) { f ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                f.fileName,
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = if (f.isRunnableLiteRtLm || f.isRunnableGguf) FontWeight.SemiBold else FontWeight.Normal,
                                color = if (f.isRunnableLiteRtLm || f.isRunnableGguf) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.weight(1f).padding(end = 8.dp),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                "${f.formatLabel} · ${ModelCompatibilityManager.formatModelSizeOrUnknown(f.sizeBytes)}",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            },
            confirmButton = {
                val canShowDialogDownload = !offlineMode &&
                    detail.compatibility?.canDownload == true &&
                    detail.compatibility.canRunOnDevice &&
                    detail.selectedRuntimeFile != null
                if (canShowDialogDownload) {
                    Button(
                        onClick = {
                            onDownloadModel(detail)
                            onDismissDetail()
                        },
                        modifier = Modifier.testTag("model_card_download_btn")
                    ) {
                        Text("Download")
                    }
                }
            },
            dismissButton = {
                TextButton(onClick = onDismissDetail) { Text("Close") }
            }
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun OllamaSourcePanel(
    discoveryState: ModelsDiscoveryUiState,
    offlineMode: Boolean,
    onUpdateOllamaInput: (String) -> Unit,
    onLookupOllama: (Boolean) -> Unit,
    onDownloadOllama: (OllamaModelPreview) -> Unit,
    onDismissOllamaError: () -> Unit = {}
) {
    var showFullLicense by remember(discoveryState.ollamaPreview?.reference) { mutableStateOf(false) }

    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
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
                    value = discoveryState.ollamaInput,
                    onValueChange = onUpdateOllamaInput,
                    placeholder = {
                        Text(
                            "Exact name:tag (e.g. llama3.2:1b, qwen2.5:3b)",
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { onLookupOllama(false) }),
                    colors = TextFieldDefaults.colors(
                        focusedContainerColor = Color.Transparent,
                        unfocusedContainerColor = Color.Transparent,
                        disabledContainerColor = Color.Transparent,
                        focusedIndicatorColor = Color.Transparent,
                        unfocusedIndicatorColor = Color.Transparent
                    ),
                    modifier = Modifier
                        .weight(1f)
                        .testTag("ollama_name_tag_input")
                )
                Surface(
                    onClick = { onLookupOllama(false) },
                    enabled = !discoveryState.isLoadingOllama && !offlineMode && discoveryState.ollamaInput.isNotBlank(),
                    shape = CircleShape,
                    color = if (!offlineMode && discoveryState.ollamaInput.isNotBlank()) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.surfaceContainerHigh
                    },
                    modifier = Modifier
                        .size(42.dp)
                        .testTag("ollama_lookup_btn")
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            Icons.Default.Search,
                            contentDescription = "Inspect Ollama Model",
                            tint = if (!offlineMode && discoveryState.ollamaInput.isNotBlank()) {
                                MaterialTheme.colorScheme.onPrimary
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
            }
        }

        Text(
            text = "Fetches manifest from registry.ollama.ai/v2/library, shows layer size & licence first, then downloads the GGUF model layer with resume and SHA-256 verification.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        if (offlineMode) {
            Surface(
                color = MaterialTheme.colorScheme.surfaceContainer,
                shape = RoundedCornerShape(14.dp),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    "Offline Mode is active. Connect online to inspect or pull models from registry.ollama.ai.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(14.dp)
                )
            }
        }

        if (discoveryState.isLoadingOllama) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(20.dp),
                horizontalArrangement = Arrangement.Center
            ) {
                CircularProgressIndicator(
                    modifier = Modifier.size(26.dp),
                    strokeWidth = 2.dp,
                    color = MaterialTheme.colorScheme.primary
                )
            }
        }

        discoveryState.ollamaError?.let { err ->
            Surface(
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                shape = RoundedCornerShape(14.dp),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier.padding(start = 14.dp, top = 10.dp, bottom = 10.dp, end = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = err,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.weight(1f)
                    )
                    TextButton(onClick = onDismissOllamaError) {
                        Text("Dismiss")
                    }
                }
            }
        }

        discoveryState.ollamaPreview?.let { preview ->
            val compat = preview.compatibility
            val budgetBytes = compat.effectiveRamBudgetBytes.takeIf { it > 0L } ?: compat.availablePhysicalRamBytes
            val ramRatio = if (budgetBytes > 0L && compat.estimatedTotalRuntimeRamBytes > 0L) {
                (compat.estimatedTotalRuntimeRamBytes.toFloat() / budgetBytes.toFloat()).coerceIn(0f, 1f)
            } else 0f

            Surface(
                color = MaterialTheme.colorScheme.surfaceContainer,
                shape = RoundedCornerShape(18.dp),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("ollama_preview_card")
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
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
                                text = "registry.ollama.ai/v2/library",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Text(
                                text = preview.reference,
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                        }
                        CompatibilityTierBadge(compat.tier)
                    }

                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        ModelSpecTag("Size: ${ModelCompatibilityManager.formatModelSizeOrUnknown(preview.sizeBytes)}")
                        ModelSpecTag("License: ${preview.licenseSummary}")
                        ModelSpecTag(preview.architecture)
                        ModelSpecTag("Params: ${ModelCompatibilityManager.formatParamsOrUnknown(preview.parameterBillions)}")
                        ModelSpecTag(preview.quantization)
                        ModelSpecTag("SHA-256: ${preview.sha256Hex.take(12)}…")
                    }

                    Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = if (compat.estimatedTotalRuntimeRamBytes > 0L) {
                                    "Est. Runtime RAM: ${ModelCompatibilityManager.formatBytes(compat.estimatedTotalRuntimeRamBytes)}"
                                } else {
                                    "Est. Runtime RAM: Unknown"
                                },
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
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

                    if (!preview.licenseText.isNullOrBlank()) {
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = "Licence (${preview.licenseSummary})",
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.Medium,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                                TextButton(onClick = { showFullLicense = !showFullLicense }) {
                                    Text(if (showFullLicense) "Hide Licence" else "Read Licence")
                                }
                            }
                            if (showFullLicense) {
                                Surface(
                                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                                    shape = RoundedCornerShape(10.dp),
                                    border = BorderStroke(0.5.dp, MaterialTheme.colorScheme.outline),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Text(
                                        text = preview.licenseText.take(2500),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.padding(10.dp)
                                    )
                                }
                            }
                        }
                    }

                    if (!compat.canDownload || !compat.canRunOnDevice) {
                        compat.reasons.forEach { reason ->
                            Text(
                                text = "Does not fit this phone: $reason",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                        }
                    } else if (!offlineMode) {
                        HorizontalDivider(thickness = 0.5.dp, color = MaterialTheme.colorScheme.outline)
                        Button(
                            onClick = { onDownloadOllama(preview) },
                            shape = RoundedCornerShape(12.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = MaterialTheme.colorScheme.primary,
                                contentColor = MaterialTheme.colorScheme.onPrimary
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("ollama_download_btn")
                        ) {
                            Icon(Icons.Default.Download, null, Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Download (${ModelCompatibilityManager.formatModelSizeOrUnknown(preview.sizeBytes)})")
                        }
                    }
                }
            }
        }
    }
}

private fun formatMetricCount(value: Long): String {
    return when {
        value >= 1_000_000L -> String.format(Locale.US, "%.1fM", value / 1_000_000.0)
        value >= 1_000L -> String.format(Locale.US, "%.1fK", value / 1_000.0)
        else -> value.toString()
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
