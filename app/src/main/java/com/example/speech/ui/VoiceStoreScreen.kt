package com.example.speech.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.CloudQueue
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.RecordVoiceOver
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.SpatialAudio
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material.icons.outlined.Block
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.HelpOutline
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.speech.core.TtsManagerState
import com.example.speech.core.TtsProviderState
import com.example.speech.models.TTSModelCatalog
import com.example.speech.models.TTSModelMetadata
import com.example.speech.models.TtsCompatibilityStatus
import com.example.speech.models.TtsDownloadTaskEntity
import com.example.speech.models.TtsInspectedRepo
import com.example.speech.models.TtsMetadataFormatter
import com.example.speech.models.TtsMetadataVerificationStatus
import com.example.speech.models.TtsModelCategory
import com.example.speech.models.TtsModelInstallState
import com.example.ui.components.SectionHeader
import com.example.ui.components.StatusDotPill

private enum class VoiceStoreFilter(val label: String) {
    ALL("All"),
    READY("Ready"),
    DISCOVERY("Discovery")
}

/**
 * Decoupled Voices Store UI following LocalMind's monochrome rounded-card theme.
 *
 * Displays only live-verified or explicitly marked unverified metadata — never fabricating
 * model byte sizes, voice counts, RAM requirements, or licenses.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun VoiceStoreScreen(
    models: List<TTSModelMetadata>,
    ttsState: TtsManagerState,
    isCheckingSystemTts: Boolean = false,
    onCheckAndActivateAndroidTts: () -> Unit = {},
    onPreviewAndroidTts: () -> Unit = {},
    onStopPlayback: () -> Unit = {},
    onDismissError: () -> Unit = {},
    onModelClick: (TTSModelMetadata) -> Unit = {},
    onOpenDetails: ((TTSModelMetadata) -> Unit)? = null,
    onOpenSpeechSettings: (() -> Unit)? = null,
    onSelectModel: ((TTSModelMetadata) -> Unit)? = null,
    onOpenModelPicker: (() -> Unit)? = null,
    discoveryState: TtsDiscoveryUiState? = null,
    downloadTasks: List<TtsDownloadTaskEntity> = emptyList(),
    onSearchQueryChange: (String) -> Unit = {},
    onSearchHuggingFace: () -> Unit = {},
    onSearchCategory: (TtsModelCategory) -> Unit = {},
    onLoadMoreResults: () -> Unit = {},
    onInspectRepo: (String) -> Unit = {},
    onDismissInspectedRepo: () -> Unit = {},
    onConfirmDownload: (TtsInspectedRepo) -> Unit = {},
    onPauseDownload: (String) -> Unit = {},
    onResumeDownload: (String) -> Unit = {},
    onCancelDownload: (String) -> Unit = {},
    onReverifyModel: (String) -> Unit = {},
    onUninstallModel: (String) -> Unit = {},
    modifier: Modifier = Modifier
) {
    var activeFilter by remember { mutableStateOf(VoiceStoreFilter.ALL) }
    var inspectedPlaceholder by remember { mutableStateOf<TTSModelMetadata?>(null) }

    val filteredModels = remember(models, activeFilter) {
        when (activeFilter) {
            VoiceStoreFilter.ALL -> models
            VoiceStoreFilter.READY -> models.filter { it.isInstalledOrReady }
            VoiceStoreFilter.DISCOVERY -> models.filter {
                it.verificationStatus == TtsMetadataVerificationStatus.UNVERIFIED_DISCOVERY
            }
        }
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .testTag("voice_store_screen"),
        contentAlignment = Alignment.TopCenter
    ) {
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 720.dp),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            item(key = "voice_store_header") {
                VoiceStoreHeaderCard(
                    ttsState = ttsState,
                    isCheckingSystemTts = isCheckingSystemTts,
                    installedCount = models.count { it.isInstalledOrReady },
                    discoveryCount = models.count {
                        it.verificationStatus == TtsMetadataVerificationStatus.UNVERIFIED_DISCOVERY
                    },
                    onOpenSpeechSettings = onOpenSpeechSettings,
                    onOpenModelPicker = onOpenModelPicker
                )
            }

            if (!ttsState.lastError.isNullOrBlank()) {
                item(key = "voice_store_error") {
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                        shape = RoundedCornerShape(14.dp),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("voice_store_error_banner")
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Icon(
                                Icons.Outlined.ErrorOutline,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier.size(18.dp)
                            )
                            Text(
                                text = ttsState.lastError,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier.weight(1f)
                            )
                            TextButton(
                                onClick = onDismissError,
                                modifier = Modifier.testTag("voice_store_dismiss_error_btn")
                            ) {
                                Text("Dismiss")
                            }
                        }
                    }
                }
            }

            if (discoveryState != null) {
                item(key = "voice_store_hf_search") {
                    TtsHuggingFaceSearchCard(
                        state = discoveryState,
                        onQueryChange = onSearchQueryChange,
                        onSearch = onSearchHuggingFace,
                        onInspectManualRepo = onInspectRepo,
                        onLoadMore = onLoadMoreResults,
                        onInspectRepo = onInspectRepo
                    )
                }
            }

            item(key = "voice_store_filters") {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    SectionHeader(title = "Voice Engines & Discovery")
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        VoiceStoreFilter.entries.forEach { filter ->
                            FilterChip(
                                selected = activeFilter == filter,
                                onClick = { activeFilter = filter },
                                label = { Text(filter.label) },
                                modifier = Modifier.testTag("voice_store_filter_${filter.name.lowercase()}")
                            )
                        }
                    }
                }
            }

            if (filteredModels.isEmpty()) {
                item(key = "voice_store_empty") {
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceContainer,
                        shape = RoundedCornerShape(16.dp),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.padding(20.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            Text(
                                text = "No voice engines match this filter",
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Text(
                                text = "Check Android Voices to verify installed offline speech packs on this device.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            } else {
                items(filteredModels, key = { it.id }) { model ->
                    val matchingTask = downloadTasks.firstOrNull { it.modelId == model.id }
                    VoiceStoreModelCard(
                        model = model,
                        isCheckingSystem = isCheckingSystemTts && model.id == TTSModelCatalog.ID_ANDROID_SYSTEM,
                        isSpeaking = ttsState.isSpeaking && ttsState.activeProviderId == model.id,
                        activeTask = matchingTask,
                        onCardClick = {
                            if (onOpenDetails != null) {
                                onOpenDetails(model)
                            } else if (model.verificationStatus == TtsMetadataVerificationStatus.UNVERIFIED_DISCOVERY) {
                                inspectedPlaceholder = model
                            }
                            onModelClick(model)
                        },
                        onCheckSystemTts = onCheckAndActivateAndroidTts,
                        onPreviewSystemTts = onPreviewAndroidTts,
                        onStopPlayback = onStopPlayback,
                        onSelectModel = onSelectModel,
                        onPauseDownload = onPauseDownload,
                        onResumeDownload = onResumeDownload,
                        onCancelDownload = onCancelDownload,
                        onReverifyModel = onReverifyModel,
                        onUninstallModel = onUninstallModel
                    )
                }
            }

            item(key = "voice_store_footer_note") {
                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    shape = RoundedCornerShape(14.dp),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(14.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.Top
                    ) {
                        Icon(
                            Icons.Outlined.Info,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier
                                .padding(top = 2.dp)
                                .size(16.dp)
                        )
                        Text(
                            text = "Offline TTS runs independently from your LLM engine. Sizes, voice counts, RAM estimates, and licenses stay marked Unverified until inspected from a live repository. No models download automatically.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }
    }

    inspectedPlaceholder?.let { pending ->
        AlertDialog(
            onDismissRequest = { inspectedPlaceholder = null },
            title = { Text(pending.displayName) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = pending.description,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    HorizontalDivider(thickness = 0.5.dp, color = MaterialTheme.colorScheme.outline)
                    MetadataKeyValueRow("Runtime", pending.runtimeKind.label)
                    MetadataKeyValueRow("Verification", pending.verificationStatus.label)
                    MetadataKeyValueRow("Size", TtsMetadataFormatter.formatSizeOrUnknown(pending.verifiedSizeBytes, pending.isBuiltIn))
                    MetadataKeyValueRow("Voices", TtsMetadataFormatter.formatVoiceCountOrUnknown(pending.voiceCount))
                    MetadataKeyValueRow("Est. RAM", TtsMetadataFormatter.formatRamOrUnknown(pending.estimatedRamBytes))
                    MetadataKeyValueRow("License", TtsMetadataFormatter.formatLicenseOrUnknown(pending.license))
                    Text(
                        text = "Tap Search HF below to search live Hugging Face repositories for this category with file inspection, SHA-256 verification, and offline installation.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            },
            confirmButton = {
                if (discoveryState != null) {
                    Button(
                        onClick = {
                            val category = pending.category
                            inspectedPlaceholder = null
                            onSearchCategory(category)
                        },
                        modifier = Modifier.testTag("tts_search_category_btn")
                    ) {
                        Text("Search HF")
                    }
                } else {
                    TextButton(onClick = { inspectedPlaceholder = null }) {
                        Text("Close")
                    }
                }
            },
            dismissButton = if (discoveryState != null) {
                {
                    TextButton(onClick = { inspectedPlaceholder = null }) {
                        Text("Close")
                    }
                }
            } else null
        )
    }

    discoveryState?.inspectedRepo?.let { inspected ->
        TtsRepoInspectionDialog(
            repo = inspected,
            onDismiss = onDismissInspectedRepo,
            onConfirmDownload = onConfirmDownload
        )
    }
}

@Composable
private fun VoiceStoreHeaderCard(
    ttsState: TtsManagerState,
    isCheckingSystemTts: Boolean,
    installedCount: Int,
    discoveryCount: Int,
    onOpenSpeechSettings: (() -> Unit)? = null,
    onOpenModelPicker: (() -> Unit)? = null
) {
    val activeReady = ttsState.providerState is TtsProviderState.Ready || ttsState.isSpeaking
    val statusLabel = when {
        isCheckingSystemTts || ttsState.providerState is TtsProviderState.Initializing -> "Checking…"
        ttsState.isSpeaking -> "Speaking"
        activeReady -> ttsState.activeProviderName ?: "Ready"
        else -> "Standby"
    }

    Surface(
        color = MaterialTheme.colorScheme.surfaceContainer,
        shape = RoundedCornerShape(18.dp),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                StatusDotPill(
                    label = statusLabel,
                    active = activeReady
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Text(
                        text = "$installedCount ready · $discoveryCount discovery",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    if (onOpenSpeechSettings != null) {
                        IconButton(
                            onClick = onOpenSpeechSettings,
                            modifier = Modifier.testTag("voice_store_open_settings_btn")
                        ) {
                            Icon(
                                imageVector = Icons.Default.Tune,
                                contentDescription = "AI Speech settings",
                                tint = MaterialTheme.colorScheme.onSurface
                            )
                        }
                    }
                }
            }
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = "Voices Store",
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = "Independent offline speech engines and voice packs. Switching LLMs never unloads your active voice.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            if (onOpenModelPicker != null || onOpenSpeechSettings != null) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    if (onOpenModelPicker != null) {
                        OutlinedButton(
                            onClick = onOpenModelPicker,
                            shape = RoundedCornerShape(12.dp),
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                            modifier = Modifier
                                .weight(1f)
                                .testTag("voice_store_pick_model_btn")
                        ) {
                            Icon(Icons.Default.RecordVoiceOver, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Pick TTS Model", maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                    if (onOpenSpeechSettings != null) {
                        OutlinedButton(
                            onClick = onOpenSpeechSettings,
                            shape = RoundedCornerShape(12.dp),
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                            modifier = Modifier
                                .weight(1f)
                                .testTag("voice_store_speech_settings_pill")
                        ) {
                            Icon(Icons.Default.Tune, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("AI Speech", maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun VoiceStoreModelCard(
    model: TTSModelMetadata,
    isCheckingSystem: Boolean,
    isSpeaking: Boolean,
    activeTask: TtsDownloadTaskEntity?,
    onCardClick: () -> Unit,
    onCheckSystemTts: () -> Unit,
    onPreviewSystemTts: () -> Unit,
    onStopPlayback: () -> Unit,
    onSelectModel: ((TTSModelMetadata) -> Unit)? = null,
    onPauseDownload: (String) -> Unit,
    onResumeDownload: (String) -> Unit,
    onCancelDownload: (String) -> Unit,
    onReverifyModel: (String) -> Unit,
    onUninstallModel: (String) -> Unit
) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainer,
        shape = RoundedCornerShape(18.dp),
        border = BorderStroke(
            width = if (model.installState == TtsModelInstallState.ACTIVE) 1.5.dp else 1.dp,
            color = if (model.installState == TtsModelInstallState.ACTIVE) {
                MaterialTheme.colorScheme.primary
            } else {
                MaterialTheme.colorScheme.outline
            }
        ),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("tts_model_card_${model.id}")
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(onClick = onCardClick),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
            // Header row: icon, title + runtime, chevron
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(44.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(MaterialTheme.colorScheme.surfaceContainerHigh),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = iconForCategory(model.category),
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.size(22.dp)
                    )
                }

                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = model.displayName,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = model.runtimeKind.label,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                Icon(
                    imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                    contentDescription = "Open ${model.displayName}",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(20.dp)
                )
            }

            // Status / Compatibility / Verified / Optional Quality & Perf badges
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                InstallStateBadge(model.installState)
                CompatibilityIndicatorBadge(model.compatibilityStatus)
                if (model.sha256Verified) {
                    SmallMetaBadge(
                        text = "SHA-256",
                        icon = Icons.Default.VerifiedUser
                    )
                }
                model.qualityBadge?.takeIf { it.isNotBlank() }?.let { badge ->
                    SmallMetaBadge(text = badge)
                }
                model.performanceBadge?.takeIf { it.isNotBlank() }?.let { badge ->
                    SmallMetaBadge(text = badge)
                }
            }

            Text(
                text = model.description,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            // Download progress bar only when actually downloading / verifying
            val showProgress = model.installState == TtsModelInstallState.DOWNLOADING ||
                model.installState == TtsModelInstallState.VERIFYING ||
                model.downloadProgress != null
            if (showProgress) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    val progress = model.downloadProgress
                    if (progress != null && progress >= 0f) {
                        LinearProgressIndicator(
                            progress = { progress.coerceIn(0f, 1f) },
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(4.dp)
                                .clip(RoundedCornerShape(2.dp)),
                            color = MaterialTheme.colorScheme.primary,
                            trackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                            strokeCap = StrokeCap.Round
                        )
                    } else {
                        LinearProgressIndicator(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(4.dp)
                                .clip(RoundedCornerShape(2.dp)),
                            color = MaterialTheme.colorScheme.primary,
                            trackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                            strokeCap = StrokeCap.Round
                        )
                    }
                    val pctText = progress?.let { "${(it * 100).toInt()}%" } ?: "In progress…"
                    Text(
                        text = "${model.installState.label} · $pctText",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            // Real metadata grid (never fabricated)
            HorizontalDivider(thickness = 0.5.dp, color = MaterialTheme.colorScheme.outline)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                MetadataStatColumn(
                    label = "Voices",
                    value = TtsMetadataFormatter.formatVoiceCountOrUnknown(model.voiceCount),
                    modifier = Modifier.weight(1f)
                )
                MetadataStatColumn(
                    label = "Size",
                    value = TtsMetadataFormatter.formatSizeOrUnknown(model.verifiedSizeBytes, model.isBuiltIn),
                    modifier = Modifier.weight(1f)
                )
                MetadataStatColumn(
                    label = "Est. RAM",
                    value = TtsMetadataFormatter.formatRamOrUnknown(model.estimatedRamBytes),
                    modifier = Modifier.weight(1f)
                )
            }

            if (model.languages.isNotEmpty()) {
                Text(
                    text = "Languages: ${model.languages.take(5).joinToString(", ")}" +
                        if (model.languages.size > 5) " +${model.languages.size - 5}" else "",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            if (!model.errorMessage.isNullOrBlank()) {
                Text(
                    text = model.errorMessage,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurface
                )
            }
            } // end clickable body

            // Real working actions for built-in Android Voices only (no fake download buttons)
            if (model.id == TTSModelCatalog.ID_ANDROID_SYSTEM) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(
                        onClick = onCheckSystemTts,
                        enabled = !isCheckingSystem,
                        shape = RoundedCornerShape(12.dp),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                        modifier = Modifier
                            .weight(1f)
                            .testTag("tts_check_android_btn")
                    ) {
                        if (isCheckingSystem) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(16.dp),
                                strokeWidth = 2.dp
                            )
                        } else {
                            Icon(
                                Icons.Default.Refresh,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp)
                            )
                        }
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = if (model.isInstalledOrReady) "Refresh" else "Check Voices",
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }

                    if (isSpeaking) {
                        Button(
                            onClick = onStopPlayback,
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier
                                .weight(1f)
                                .testTag("tts_stop_test_btn")
                        ) {
                            Icon(
                                Icons.Default.Stop,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(Modifier.width(6.dp))
                            Text("Stop", maxLines = 1)
                        }
                    } else if (onSelectModel != null && model.installState == TtsModelInstallState.BUILT_IN_READY) {
                        Button(
                            onClick = { onSelectModel(model) },
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier
                                .weight(1f)
                                .testTag("tts_activate_btn_${model.id}")
                        ) {
                            Text("Use Android Voices", maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    } else if (model.isInstalledOrReady) {
                        Button(
                            onClick = onPreviewSystemTts,
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier
                                .weight(1f)
                                .testTag("tts_test_android_btn")
                        ) {
                            Icon(
                                Icons.Default.PlayArrow,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(Modifier.width(6.dp))
                            Text("Test Voice", maxLines = 1)
                        }
                    }
                }
            } else if (activeTask != null && (
                    model.installState == TtsModelInstallState.DOWNLOADING ||
                        model.installState == TtsModelInstallState.PAUSED ||
                        model.installState == TtsModelInstallState.FAILED
                    )
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    if (model.installState == TtsModelInstallState.DOWNLOADING) {
                        OutlinedButton(
                            onClick = { onPauseDownload(activeTask.taskId) },
                            shape = RoundedCornerShape(12.dp),
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                            modifier = Modifier.weight(1f).testTag("tts_pause_btn_${model.id}")
                        ) {
                            Text("Pause", maxLines = 1)
                        }
                    } else {
                        Button(
                            onClick = { onResumeDownload(activeTask.taskId) },
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.weight(1f).testTag("tts_resume_btn_${model.id}")
                        ) {
                            Text(if (model.installState == TtsModelInstallState.FAILED) "Retry" else "Resume", maxLines = 1)
                        }
                    }
                    OutlinedButton(
                        onClick = { onCancelDownload(activeTask.taskId) },
                        shape = RoundedCornerShape(12.dp),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                        modifier = Modifier.weight(1f).testTag("tts_cancel_btn_${model.id}")
                    ) {
                        Text("Cancel", maxLines = 1)
                    }
                }
            } else if (model.repoId != null && (
                    model.installState == TtsModelInstallState.INSTALLED_READY ||
                        model.installState == TtsModelInstallState.INSTALLED_UNVERIFIED ||
                        model.installState == TtsModelInstallState.ACTIVE
                    )
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (onSelectModel != null) {
                        Button(
                            onClick = { onSelectModel(model) },
                            enabled = model.installState != TtsModelInstallState.ACTIVE,
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("tts_activate_btn_${model.id}")
                        ) {
                            Text(
                                text = if (model.installState == TtsModelInstallState.ACTIVE) {
                                    "Active TTS Model"
                                } else {
                                    "Use This TTS Model"
                                },
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedButton(
                            onClick = { onReverifyModel(model.id) },
                            shape = RoundedCornerShape(12.dp),
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                            modifier = Modifier.weight(1f).testTag("tts_verify_btn_${model.id}")
                        ) {
                            Text("Verify SHA-256", maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        OutlinedButton(
                            onClick = { onUninstallModel(model.id) },
                            shape = RoundedCornerShape(12.dp),
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                            modifier = Modifier.weight(1f).testTag("tts_uninstall_btn_${model.id}")
                        ) {
                            Text("Remove", maxLines = 1)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun InstallStateBadge(state: TtsModelInstallState) {
    val isHighlighted = state == TtsModelInstallState.ACTIVE ||
        state == TtsModelInstallState.BUILT_IN_READY ||
        state == TtsModelInstallState.INSTALLED_READY
    Surface(
        color = if (isHighlighted) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceContainerHigh,
        shape = RoundedCornerShape(50),
        border = if (isHighlighted) null else BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp)
        ) {
            if (isHighlighted) {
                Icon(
                    Icons.Default.CheckCircle,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onPrimary,
                    modifier = Modifier.size(12.dp)
                )
                Spacer(Modifier.width(4.dp))
            }
            Text(
                text = state.label,
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.SemiBold,
                color = if (isHighlighted) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface,
                maxLines = 1
            )
        }
    }
}

@Composable
private fun CompatibilityIndicatorBadge(status: TtsCompatibilityStatus) {
    val icon = when (status) {
        TtsCompatibilityStatus.COMPATIBLE -> Icons.Default.CheckCircle
        TtsCompatibilityStatus.CAUTION -> Icons.Outlined.WarningAmber
        TtsCompatibilityStatus.INCOMPATIBLE -> Icons.Outlined.Block
        TtsCompatibilityStatus.UNKNOWN -> Icons.Outlined.HelpOutline
    }
    SmallMetaBadge(text = status.label, icon = icon)
}

@Composable
private fun SmallMetaBadge(text: String, icon: ImageVector? = null) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        shape = RoundedCornerShape(50),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
        ) {
            if (icon != null) {
                Icon(
                    icon,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(12.dp)
                )
                Spacer(Modifier.width(4.dp))
            }
            Text(
                text = text,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1
            )
        }
    }
}

@Composable
private fun MetadataStatColumn(label: String, value: String, modifier: Modifier = Modifier) {
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodySmall,
            fontWeight = FontWeight.Medium,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun MetadataKeyValueRow(label: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodySmall,
            fontWeight = FontWeight.Medium,
            color = MaterialTheme.colorScheme.onSurface
        )
    }
}

private fun iconForCategory(category: TtsModelCategory): ImageVector = when (category) {
    TtsModelCategory.SYSTEM_VOICES -> Icons.Default.RecordVoiceOver
    TtsModelCategory.PHONON -> Icons.Default.GraphicEq
    TtsModelCategory.KITTEN_TTS -> Icons.Default.SpatialAudio
    TtsModelCategory.KOKORO -> Icons.Default.RecordVoiceOver
    TtsModelCategory.SUPERTONIC -> Icons.Default.GraphicEq
    TtsModelCategory.CUSTOM_HF -> Icons.Default.CloudQueue
}
