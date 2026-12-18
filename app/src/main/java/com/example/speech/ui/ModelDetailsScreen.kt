package com.example.speech.ui

import androidx.compose.foundation.BorderStroke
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.RecordVoiceOver
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.speech.core.TtsManagerState
import com.example.speech.models.TTSModelCatalog
import com.example.speech.models.TTSModelMetadata
import com.example.speech.models.TtsMetadataFormatter
import com.example.speech.models.TtsMetadataVerificationStatus
import com.example.speech.models.TtsModelCategory
import com.example.speech.models.TtsModelInstallState
import com.example.speech.voices.VoiceMetadata

/**
 * Full metadata, capability inspection, offline voice preview, and install/remove screen
 * for a single TTS model or discovery category. Zero fabricated attributes.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ModelDetailsScreen(
    model: TTSModelMetadata?,
    voices: List<VoiceMetadata>,
    selectedVoiceId: String?,
    ttsState: TtsManagerState,
    isBusy: Boolean = false,
    statusMessage: String? = null,
    errorMessage: String? = null,
    onBack: () -> Unit = {},
    onActivateModel: (TTSModelMetadata) -> Unit = {},
    onOpenVoiceSelector: (String) -> Unit = {},
    onPreviewVoice: (VoiceMetadata) -> Unit = {},
    onStopPlayback: () -> Unit = {},
    onVerifySha256: (String) -> Unit = {},
    onUninstallModel: (String) -> Unit = {},
    onSearchCategoryOnHf: (TtsModelCategory) -> Unit = {},
    modifier: Modifier = Modifier
) {
    var confirmRemove by remember { mutableStateOf(false) }

    Box(
        modifier = modifier
            .fillMaxSize()
            .testTag("tts_model_details_screen"),
        contentAlignment = Alignment.TopCenter
    ) {
        if (model == null) {
            Column(
                modifier = Modifier
                    .padding(24.dp)
                    .widthIn(max = 560.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text("TTS model not found", style = MaterialTheme.typography.titleMedium)
                OutlinedButton(onClick = onBack, shape = RoundedCornerShape(12.dp)) {
                    Text("Back to Voices Store")
                }
            }
            return@Box
        }

        val isActive = ttsState.activeProviderId == model.id
        val isSpeaking = ttsState.isSpeaking && isActive
        val canActivate = model.id == TTSModelCatalog.ID_ANDROID_SYSTEM ||
            (model.repoId != null && (
                model.installState == TtsModelInstallState.INSTALLED_READY ||
                    model.installState == TtsModelInstallState.INSTALLED_UNVERIFIED ||
                    model.installState == TtsModelInstallState.ACTIVE
                ))
        val isInstalledDownloaded = model.repoId != null && (
            model.installState == TtsModelInstallState.INSTALLED_READY ||
                model.installState == TtsModelInstallState.INSTALLED_UNVERIFIED ||
                model.installState == TtsModelInstallState.ACTIVE
            )

        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 720.dp),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            item(key = "details_nav") {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    IconButton(
                        onClick = onBack,
                        modifier = Modifier.testTag("tts_details_back_btn")
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "Back to Voices Store"
                        )
                    }
                    Text(
                        text = model.displayName,
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                }
            }

            item(key = "details_summary") {
                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    shape = RoundedCornerShape(18.dp),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            DetailsPill(model.installState.label, highlighted = isActive)
                            DetailsPill(model.compatibilityStatus.label)
                            DetailsPill(model.runtimeKind.label)
                            if (model.sha256Verified) DetailsPill("SHA-256 Verified")
                        }
                        Text(
                            text = model.description,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        if (!model.compatibilityReason.isNullOrBlank()) {
                            Text(
                                text = model.compatibilityReason,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        if (!statusMessage.isNullOrBlank()) {
                            Text(
                                text = statusMessage,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.testTag("tts_details_status_text")
                            )
                        }
                        if (!errorMessage.isNullOrBlank()) {
                            Text(
                                text = errorMessage,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier.testTag("tts_details_error_text")
                            )
                        }
                    }
                }
            }

            item(key = "details_actions") {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        if (canActivate) {
                            Button(
                                onClick = { onActivateModel(model) },
                                enabled = !isBusy,
                                shape = RoundedCornerShape(12.dp),
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("tts_details_activate_btn")
                            ) {
                                if (isBusy) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(16.dp),
                                        strokeWidth = 2.dp,
                                        color = MaterialTheme.colorScheme.onPrimary
                                    )
                                    Spacer(Modifier.width(6.dp))
                                }
                                Text(if (isActive) "Reload Runtime" else "Load / Activate", maxLines = 1)
                            }
                        } else if (model.verificationStatus == TtsMetadataVerificationStatus.UNVERIFIED_DISCOVERY) {
                            Button(
                                onClick = { onSearchCategoryOnHf(model.category) },
                                shape = RoundedCornerShape(12.dp),
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("tts_details_search_hf_btn")
                            ) {
                                Text("Search on Hugging Face", maxLines = 1)
                            }
                        }

                        if (isInstalledDownloaded) {
                            OutlinedButton(
                                onClick = { onVerifySha256(model.id) },
                                shape = RoundedCornerShape(12.dp),
                                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("tts_details_verify_btn")
                            ) {
                                Icon(Icons.Default.VerifiedUser, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("Verify", maxLines = 1)
                            }
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedButton(
                            onClick = { onOpenVoiceSelector(model.id) },
                            shape = RoundedCornerShape(12.dp),
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                            modifier = Modifier
                                .weight(1f)
                                .testTag("tts_details_voices_btn")
                        ) {
                            Icon(Icons.Default.RecordVoiceOver, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(
                                text = "Voices (${if (voices.isNotEmpty()) voices.size else model.voiceCount ?: 0})",
                                maxLines = 1
                            )
                        }

                        if (isInstalledDownloaded) {
                            OutlinedButton(
                                onClick = { confirmRemove = true },
                                shape = RoundedCornerShape(12.dp),
                                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("tts_details_remove_btn")
                            ) {
                                Icon(Icons.Default.Delete, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("Remove", maxLines = 1)
                            }
                        }
                    }
                }
            }

            item(key = "details_metadata") {
                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    shape = RoundedCornerShape(18.dp),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = "Verified Metadata",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold
                        )
                        HorizontalDivider(thickness = 0.5.dp, color = MaterialTheme.colorScheme.outline)
                        DetailsKvRow("Verification", model.verificationStatus.label)
                        DetailsKvRow("Repo ID", model.repoId ?: "Built-in / Discovery")
                        DetailsKvRow("License", TtsMetadataFormatter.formatLicenseOrUnknown(model.license))
                        DetailsKvRow("Verified Size", TtsMetadataFormatter.formatSizeOrUnknown(model.verifiedSizeBytes, model.isBuiltIn))
                        DetailsKvRow("Est. RAM", TtsMetadataFormatter.formatRamOrUnknown(model.estimatedRamBytes))
                        DetailsKvRow("Voices", TtsMetadataFormatter.formatVoiceCountOrUnknown(voices.size.takeIf { it > 0 } ?: model.voiceCount))
                        DetailsKvRow(
                            "Languages",
                            model.languages.takeIf { it.isNotEmpty() }?.joinToString(", ") ?: "Unverified"
                        )
                        DetailsKvRow(
                            "Accents",
                            model.accents.takeIf { it.isNotEmpty() }?.joinToString(", ") ?: "Unverified"
                        )
                    }
                }
            }

            item(key = "details_capabilities") {
                val caps = if (isActive) ttsState.capabilities else model.capabilities
                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    shape = RoundedCornerShape(18.dp),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = "Runtime Capabilities",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold
                        )
                        HorizontalDivider(thickness = 0.5.dp, color = MaterialTheme.colorScheme.outline)
                        CapabilityRow("Offline Synthesis", caps.supportsOfflineSynthesis)
                        CapabilityRow("Sentence Streaming", caps.supportsStreaming)
                        CapabilityRow("Multi-Speaker IDs", caps.supportsMultiSpeaker)
                        CapabilityRow("Speech Rate Control", caps.supportsSpeechRate)
                        CapabilityRow("Native Pitch Control", caps.supportsPitch)
                        CapabilityRow("Native Emotion Control", caps.supportsNativeEmotion)
                    }
                }
            }

            if (voices.isNotEmpty()) {
                item(key = "details_voice_previews") {
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceContainer,
                        shape = RoundedCornerShape(18.dp),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                text = "Offline Voice Previews",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold
                            )
                            HorizontalDivider(thickness = 0.5.dp, color = MaterialTheme.colorScheme.outline)
                            voices.take(5).forEach { voice ->
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = voice.displayName + if (voice.id == selectedVoiceId) " (Selected)" else "",
                                            style = MaterialTheme.typography.bodySmall,
                                            fontWeight = FontWeight.Medium,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Text(
                                            text = listOfNotNull(voice.languageTag, voice.accentOrRegion, voice.qualityLabel).joinToString(" · "),
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 1
                                        )
                                    }
                                    if (isSpeaking) {
                                        IconButton(onClick = onStopPlayback) {
                                            Icon(Icons.Default.Stop, contentDescription = "Stop preview")
                                        }
                                    } else {
                                        IconButton(
                                            onClick = { onPreviewVoice(voice) },
                                            enabled = isActive && ttsState.capabilities.supportsOfflineSynthesis
                                        ) {
                                            Icon(Icons.Default.PlayArrow, contentDescription = "Preview ${voice.displayName}")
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

    if (confirmRemove && model != null) {
        AlertDialog(
            onDismissRequest = { confirmRemove = false },
            title = { Text("Remove ${model.displayName}?") },
            text = { Text("This deletes the downloaded voice pack files from private app storage.") },
            confirmButton = {
                Button(
                    onClick = {
                        confirmRemove = false
                        onUninstallModel(model.id)
                    },
                    modifier = Modifier.testTag("tts_confirm_remove_btn")
                ) {
                    Text("Remove")
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmRemove = false }) {
                    Text("Cancel")
                }
            }
        )
    }
}

@Composable
private fun DetailsPill(text: String, highlighted: Boolean = false) {
    Surface(
        color = if (highlighted) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceContainerHigh,
        shape = RoundedCornerShape(50),
        border = if (highlighted) null else BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            color = if (highlighted) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
            maxLines = 1
        )
    }
}

@Composable
private fun DetailsKvRow(label: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(Modifier.width(12.dp))
        Text(
            text = value,
            style = MaterialTheme.typography.bodySmall,
            fontWeight = FontWeight.Medium,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun CapabilityRow(label: String, supported: Boolean) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurface
        )
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Icon(
                imageVector = if (supported) Icons.Default.CheckCircle else Icons.Outlined.Close,
                contentDescription = null,
                tint = if (supported) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(16.dp)
            )
            Text(
                text = if (supported) "Supported" else "Not supported",
                style = MaterialTheme.typography.labelSmall,
                color = if (supported) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}
