package com.example.speech.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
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
import com.example.speech.voices.VoiceMetadata

/**
 * Speaker selection and per-voice offline preview screen matching LocalMind's dark theme.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun VoiceSelectorScreen(
    modelName: String,
    voices: List<VoiceMetadata>,
    selectedVoiceId: String?,
    canPreviewOffline: Boolean,
    isSpeaking: Boolean,
    onBack: () -> Unit = {},
    onSelectVoice: (VoiceMetadata) -> Unit = {},
    onPreviewVoice: (VoiceMetadata) -> Unit = {},
    onStopPlayback: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    var search by remember { mutableStateOf("") }
    var selectedLang by remember { mutableStateOf<String?>(null) }

    val availableLanguages = remember(voices) {
        voices.map { it.languageTag }.filter { it.isNotBlank() && it != "und" }.distinct().sorted()
    }

    val filteredVoices = remember(voices, search, selectedLang) {
        val q = search.trim().lowercase()
        voices.filter { voice ->
            val matchesLang = selectedLang == null || voice.languageTag == selectedLang
            val matchesQuery = q.isEmpty() ||
                voice.displayName.lowercase().contains(q) ||
                voice.languageTag.lowercase().contains(q) ||
                voice.accentOrRegion?.lowercase()?.contains(q) == true
            matchesLang && matchesQuery
        }
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .testTag("tts_voice_selector_screen"),
        contentAlignment = Alignment.TopCenter
    ) {
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 720.dp),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item(key = "voice_selector_header") {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    IconButton(
                        onClick = onBack,
                        modifier = Modifier.testTag("tts_voice_selector_back_btn")
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "Back"
                        )
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Select Voice",
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1
                        )
                        Text(
                            text = modelName,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }

            if (voices.isNotEmpty()) {
                item(key = "voice_selector_search") {
                    OutlinedTextField(
                        value = search,
                        onValueChange = { search = it },
                        placeholder = { Text("Filter speakers or languages") },
                        singleLine = true,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("tts_voice_search_input")
                    )
                }
            }

            if (availableLanguages.size > 1) {
                item(key = "voice_selector_langs") {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        FilterChip(
                            selected = selectedLang == null,
                            onClick = { selectedLang = null },
                            label = { Text("All") },
                            modifier = Modifier.testTag("tts_voice_lang_all")
                        )
                        availableLanguages.take(8).forEach { lang ->
                            FilterChip(
                                selected = selectedLang == lang,
                                onClick = { selectedLang = lang },
                                label = { Text(lang) },
                                modifier = Modifier.testTag("tts_voice_lang_$lang")
                            )
                        }
                    }
                }
            }

            if (filteredVoices.isEmpty()) {
                item(key = "voice_selector_empty") {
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
                                text = "No offline voices available",
                                style = MaterialTheme.typography.titleSmall
                            )
                            Text(
                                text = "Load a compatible offline TTS model or install offline language data in Android TTS settings.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            } else {
                items(filteredVoices, key = { it.id }) { voice ->
                    val isSelected = voice.id == selectedVoiceId
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceContainer,
                        shape = RoundedCornerShape(16.dp),
                        border = BorderStroke(
                            width = if (isSelected) 1.5.dp else 1.dp,
                            color = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("tts_voice_row_${voice.id}")
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Column(
                                modifier = Modifier
                                    .weight(1f)
                                    .clickable { onSelectVoice(voice) }
                                    .padding(vertical = 4.dp),
                                verticalArrangement = Arrangement.spacedBy(2.dp)
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Text(
                                        text = voice.displayName,
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    if (isSelected) {
                                        Icon(
                                            imageVector = Icons.Default.CheckCircle,
                                            contentDescription = "Selected",
                                            tint = MaterialTheme.colorScheme.primary,
                                            modifier = Modifier.size(16.dp)
                                        )
                                    }
                                }
                                val tags = listOfNotNull(
                                    voice.languageTag,
                                    voice.accentOrRegion,
                                    voice.qualityLabel,
                                    if (voice.requiresNetwork) "Network" else "Offline"
                                ).joinToString(" · ")
                                Text(
                                    text = tags,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }

                            if (isSpeaking && isSelected) {
                                IconButton(
                                    onClick = onStopPlayback,
                                    modifier = Modifier.testTag("tts_voice_stop_${voice.id}")
                                ) {
                                    Icon(Icons.Default.Stop, contentDescription = "Stop preview")
                                }
                            } else {
                                IconButton(
                                    onClick = { onPreviewVoice(voice) },
                                    enabled = canPreviewOffline && !voice.requiresNetwork,
                                    modifier = Modifier.testTag("tts_voice_preview_${voice.id}")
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
