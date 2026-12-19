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
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.speech.core.TtsCapabilities
import com.example.speech.settings.SpeechPreferences
import com.example.speech.settings.SpeechStyle
import java.util.Locale

/**
 * Dedicated offline TTS settings screen backed by the isolated `"localmind_speech_settings"`
 * DataStore. Clearly gates pitch and native emotion controls on live engine capabilities.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SpeechSettingsScreen(
    preferences: SpeechPreferences,
    activeModelName: String,
    activeVoiceName: String,
    capabilities: TtsCapabilities,
    isSpeaking: Boolean,
    onBack: () -> Unit = {},
    onOpenModelPicker: () -> Unit = {},
    onOpenVoicePicker: () -> Unit = {},
    onLanguageChange: (String) -> Unit = {},
    onAccentChange: (String) -> Unit = {},
    onSpeedChange: (Float) -> Unit = {},
    onPitchChange: (Float) -> Unit = {},
    onVolumeChange: (Float) -> Unit = {},
    onAutoSpeakChange: (Boolean) -> Unit = {},
    onStreamingChange: (Boolean) -> Unit = {},
    onReadEntireResponseChange: (Boolean) -> Unit = {},
    onSlangPreprocessingChange: (Boolean) -> Unit = {},
    onSpeechStyleChange: (SpeechStyle) -> Unit = {},
    onTestSpeak: () -> Unit = {},
    onStopSpeak: () -> Unit = {},
    onResetDefaults: () -> Unit = {},
    errorMessage: String? = null,
    statusMessage: String? = null,
    onDismissError: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val styleModeBadge = when {
        preferences.speechStyle == SpeechStyle.NORMAL -> "Neutral Baseline"
        capabilities.supportsNativeEmotion -> "Native Engine Emotion"
        else -> "Text / Prosody Fallback (No Native Emotion)"
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .testTag("speech_settings_screen"),
        contentAlignment = Alignment.TopCenter
    ) {
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 720.dp),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            item(key = "speech_settings_header") {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    IconButton(
                        onClick = onBack,
                        modifier = Modifier.testTag("speech_settings_back_btn")
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "Back"
                        )
                    }
                    Text(
                        text = "Speech Settings",
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.weight(1f)
                    )
                    if (isSpeaking) {
                        OutlinedButton(
                            onClick = onStopSpeak,
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.testTag("speech_settings_stop_btn")
                        ) {
                            Icon(Icons.Default.Stop, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Stop")
                        }
                    } else {
                        Button(
                            onClick = onTestSpeak,
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.testTag("speech_settings_test_btn")
                        ) {
                            Icon(Icons.Default.PlayArrow, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Test")
                        }
                    }
                }
            }

            if (!errorMessage.isNullOrBlank()) {
                item(key = "speech_settings_error") {
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                        shape = RoundedCornerShape(14.dp),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("speech_settings_error_banner")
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
                                text = errorMessage,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier.weight(1f)
                            )
                            androidx.compose.material3.TextButton(
                                onClick = onDismissError,
                                modifier = Modifier.testTag("speech_settings_dismiss_error_btn")
                            ) {
                                Text("Dismiss")
                            }
                        }
                    }
                }
            }

            if (!statusMessage.isNullOrBlank()) {
                item(key = "speech_settings_status") {
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                        shape = RoundedCornerShape(12.dp),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("speech_settings_status_banner")
                    ) {
                        Text(
                            text = statusMessage,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
                        )
                    }
                }
            }

            item(key = "speech_settings_engine") {
                SettingsCardSurface(title = "Model & Voice") {
                    PickerRow(
                        label = "Active TTS Model",
                        value = activeModelName,
                        subtitle = "Tap to choose built-in Android or downloaded TTS models",
                        onClick = onOpenModelPicker,
                        tag = "speech_settings_model_row"
                    )
                    HorizontalDivider(thickness = 0.5.dp, color = MaterialTheme.colorScheme.outline)
                    PickerRow(
                        label = "Speaker / Voice",
                        value = activeVoiceName,
                        subtitle = "Tap to choose voice speaker for active model",
                        onClick = onOpenVoicePicker,
                        tag = "speech_settings_voice_row"
                    )
                    HorizontalDivider(thickness = 0.5.dp, color = MaterialTheme.colorScheme.outline)
                    OutlinedTextField(
                        value = preferences.languageTag,
                        onValueChange = onLanguageChange,
                        label = { Text("Language tag (e.g. en-US)") },
                        singleLine = true,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("speech_settings_language_input")
                    )
                    OutlinedTextField(
                        value = preferences.accentTag,
                        onValueChange = onAccentChange,
                        label = { Text("Accent / region (optional)") },
                        singleLine = true,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("speech_settings_accent_input")
                    )
                }
            }

            item(key = "speech_settings_prosody") {
                SettingsCardSurface(title = "Speed, Pitch & Volume") {
                    SliderSettingRow(
                        label = "Speech Speed",
                        valueLabel = String.format(Locale.US, "%.2fx", preferences.speechRate),
                        value = preferences.speechRate,
                        range = SpeechPreferences.MIN_RATE..SpeechPreferences.MAX_RATE,
                        enabled = true,
                        onValueChange = onSpeedChange,
                        tag = "speech_settings_speed_slider"
                    )
                    HorizontalDivider(thickness = 0.5.dp, color = MaterialTheme.colorScheme.outline)
                    SliderSettingRow(
                        label = "Pitch",
                        valueLabel = if (capabilities.supportsPitch) {
                            String.format(Locale.US, "%.2fx", preferences.pitch)
                        } else {
                            "Not supported by engine"
                        },
                        value = preferences.pitch,
                        range = SpeechPreferences.MIN_PITCH..SpeechPreferences.MAX_PITCH,
                        enabled = capabilities.supportsPitch,
                        onValueChange = onPitchChange,
                        tag = "speech_settings_pitch_slider"
                    )
                    HorizontalDivider(thickness = 0.5.dp, color = MaterialTheme.colorScheme.outline)
                    SliderSettingRow(
                        label = "Volume",
                        valueLabel = "${(preferences.volume * 100).toInt()}%",
                        value = preferences.volume,
                        range = 0f..1f,
                        enabled = true,
                        onValueChange = onVolumeChange,
                        tag = "speech_settings_volume_slider"
                    )
                }
            }

            item(key = "speech_settings_style") {
                SettingsCardSurface(title = "Speech Style") {
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                        shape = RoundedCornerShape(50),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                        modifier = Modifier.testTag("speech_settings_style_mode_badge")
                    ) {
                        Text(
                            text = styleModeBadge,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                        )
                    }
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        SpeechStyle.entries.forEach { style ->
                            FilterChip(
                                selected = preferences.speechStyle == style,
                                onClick = { onSpeechStyleChange(style) },
                                label = { Text(style.label) },
                                modifier = Modifier.testTag("speech_style_${style.name.lowercase()}")
                            )
                        }
                    }
                    Text(
                        text = if (capabilities.supportsNativeEmotion) {
                            preferences.speechStyle.shortNote
                        } else {
                            "${preferences.speechStyle.shortNote} Active engine lacks native emotion synthesis, so non-Normal styles adjust rate/pitch/punctuation only."
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            item(key = "speech_settings_behavior") {
                SettingsCardSurface(title = "Playback Behavior") {
                    SwitchSettingRow(
                        title = "Auto Speak",
                        subtitle = "Automatically read newly completed AI replies without modifying displayed text.",
                        checked = preferences.autoSpeak,
                        onCheckedChange = onAutoSpeakChange,
                        tag = "speech_settings_auto_speak_switch"
                    )
                    HorizontalDivider(thickness = 0.5.dp, color = MaterialTheme.colorScheme.outline)
                    SwitchSettingRow(
                        title = "Sentence Streaming",
                        subtitle = "Speak sentences incrementally during voice conversations when supported.",
                        checked = preferences.streamingEnabled,
                        onCheckedChange = onStreamingChange,
                        tag = "speech_settings_streaming_switch"
                    )
                    HorizontalDivider(thickness = 0.5.dp, color = MaterialTheme.colorScheme.outline)
                    SwitchSettingRow(
                        title = "Read Entire Response",
                        subtitle = "When off, reads only the first ~240 characters as a quick summary.",
                        checked = preferences.readEntireResponse,
                        onCheckedChange = onReadEntireResponseChange,
                        tag = "speech_settings_read_full_switch"
                    )
                    HorizontalDivider(thickness = 0.5.dp, color = MaterialTheme.colorScheme.outline)
                    SwitchSettingRow(
                        title = "Slang Preprocessing",
                        subtitle = "Expands chat abbreviations (e.g., tbh, btw, idk) strictly for speech output.",
                        checked = preferences.slangPreprocessingEnabled,
                        onCheckedChange = onSlangPreprocessingChange,
                        tag = "speech_settings_slang_switch"
                    )
                }
            }

            item(key = "speech_settings_reset") {
                OutlinedButton(
                    onClick = onResetDefaults,
                    shape = RoundedCornerShape(12.dp),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("speech_settings_reset_btn")
                ) {
                    Icon(Icons.Default.RestartAlt, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Reset Speech Settings to Defaults")
                }
            }
        }
    }
}

@Composable
private fun SettingsCardSurface(
    title: String,
    content: @Composable () -> Unit
) {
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
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface
            )
            content()
        }
    }
}

@Composable
private fun PickerRow(
    label: String,
    value: String,
    subtitle: String? = null,
    onClick: () -> Unit,
    tag: String
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(vertical = 8.dp)
            .testTag(tag),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = label,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                text = value,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (!subtitle.isNullOrBlank()) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        Icon(
            imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
            contentDescription = "Change $label",
            tint = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun SliderSettingRow(
    label: String,
    valueLabel: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    enabled: Boolean,
    onValueChange: (Float) -> Unit,
    tag: String
) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.bodyMedium,
                color = if (enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                text = valueLabel,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Slider(
            value = value.coerceIn(range.start, range.endInclusive),
            onValueChange = onValueChange,
            valueRange = range,
            enabled = enabled,
            modifier = Modifier.testTag(tag)
        )
    }
}

@Composable
private fun SwitchSettingRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    tag: String
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            modifier = Modifier.testTag(tag)
        )
    }
}
