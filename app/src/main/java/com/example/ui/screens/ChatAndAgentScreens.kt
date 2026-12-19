package com.example.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.content.MediaType
import androidx.compose.foundation.content.ReceiveContentListener
import androidx.compose.foundation.content.contentReceiver
import androidx.compose.foundation.content.hasMediaType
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
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.RecordVoiceOver
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Storefront
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.VisibilityOff
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.filled.AttachFile
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Image
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.ui.layout.ContentScale
import coil.compose.AsyncImage
import com.example.character.RoleplayCharacterDraft
import com.example.data.local.ChatMessageEntity
import com.example.data.local.ConversationEntity
import com.example.data.local.DownloadedModelEntity
import com.example.hardware.InferenceBackendCapability
import com.example.hardware.ModelCompatibilityManager
import com.example.inference.InferenceRuntimeState
import com.example.inference.InferenceSpeedMode
import com.example.inference.ThinkTagParser
import com.example.ui.ChatUiState
import com.example.ui.components.RoleplayTextFormatter
import com.example.ui.components.SectionHeader
import com.example.ui.theme.LocalRoleplayActionColor
import com.example.speech.ui.ChatTtsButtonAction
import com.example.speech.ui.ChatTtsPlaybackState
import com.example.speech.ui.resolveChatTtsButtonAction
import com.example.ui.theme.LocalRoleplayDarkTheme
import com.example.ui.theme.RoleplayActionColorPreset
import java.io.File

@OptIn(ExperimentalLayoutApi::class, ExperimentalFoundationApi::class)
@Composable
fun AiChatScreen(
    chatState: ChatUiState,
    conversations: List<ConversationEntity>,
    messages: List<ChatMessageEntity>,
    downloadedModels: List<DownloadedModelEntity>,
    inferenceState: InferenceRuntimeState,
    activeCharacter: RoleplayCharacterDraft? = null,
    activeConversation: ConversationEntity? = null,
    activeHiddenCount: Int = 0,
    totalHiddenMessageCount: Int = 0,
    totalHiddenThreadCount: Int = 0,
    onCycleAlternateFirstMessage: (Int) -> Unit = {},
    onUpdateUserPersonaName: (String) -> Unit = {},
    onNewConversation: () -> Unit,
    onSelectConversation: (ConversationEntity) -> Unit,
    onHideChatMessages: () -> Unit = {},
    onHideConversationThread: () -> Unit = {},
    onClearCurrentChat: (deleteHidden: Boolean) -> Unit = {},
    onClearAllHistory: (deleteHidden: Boolean) -> Unit = {},
    onDeleteAllHiddenHistory: () -> Unit = {},
    onDeleteConversation: (ConversationEntity) -> Unit = {},
    onLoadModel: (DownloadedModelEntity, InferenceBackendCapability?) -> Unit,
    onUpdateSettings: (String, Double, Double, Int, Int) -> Unit,
    onSendMessage: (String) -> Unit,
    onStopGeneration: () -> Unit,
    onDismissError: () -> Unit,
    onGoToModels: () -> Unit,
    roleplayActionColorPreset: RoleplayActionColorPreset = RoleplayActionColorPreset.AMBER,
    onSelectRoleplayActionColor: (RoleplayActionColorPreset) -> Unit = {},
    speedMode: InferenceSpeedMode = InferenceSpeedMode.FAST,
    onSelectSpeedMode: (InferenceSpeedMode) -> Unit = {},
    chatTtsState: ChatTtsPlaybackState = ChatTtsPlaybackState(),
    onSpeakMessage: ((messageId: Long, text: String) -> Unit)? = null,
    onTogglePauseResumeSpeech: () -> Unit = {},
    onStopSpeech: () -> Unit = {},
    onAutoSpeakReplyCompleted: (messageId: Long, text: String) -> Unit = { _, _ -> },
    onTtsConversationChanged: () -> Unit = {},
    activeTtsModelName: String = "Select TTS Model",
    onToggleAutoSpeak: (() -> Unit)? = null,
    onOpenTtsModelPicker: (() -> Unit)? = null,
    onOpenSpeechSettings: (() -> Unit)? = null,
    onOpenVoiceStore: (() -> Unit)? = null,
    onOpenSpeakMode: (() -> Unit)? = null,
    onStageImage: (Uri) -> Unit = {},
    onRemoveStagedImage: () -> Unit = {},
    onStageFile: (Uri) -> Unit = {},
    onRemoveStagedFile: () -> Unit = {},
    onToggleVision: (Boolean) -> Unit = {},
    onSelectMmproj: (String) -> Unit = {}
) {
    val context = LocalContext.current
    val actionColor = LocalRoleplayActionColor.current
    val isDarkTheme = LocalRoleplayDarkTheme.current
    var input by remember { mutableStateOf("") }
    var showSamplerDialog by remember { mutableStateOf(false) }
    var showModelSwitcher by remember { mutableStateOf(false) }
    var showHistoryDialog by remember { mutableStateOf(false) }
    var showVoiceMenu by remember { mutableStateOf(false) }
    var altGreetingIdx by remember(chatState.activeConversationId) { mutableIntStateOf(0) }
    val listState = rememberLazyListState()

    val lastSavedAssistantText = remember(messages) {
        messages.lastOrNull { it.role == "assistant" }?.content?.trim()
    }
    val trimmedStreamingReply = chatState.streamingReply.trim()
    val streamAlreadySaved = trimmedStreamingReply.isNotEmpty() &&
        lastSavedAssistantText != null &&
        lastSavedAssistantText.startsWith(trimmedStreamingReply)
    val showStreamingBubble = inferenceState.isGenerating ||
        (trimmedStreamingReply.isNotEmpty() && !streamAlreadySaved)

    LaunchedEffect(messages.size, showStreamingBubble, chatState.streamingReply.length, chatState.activeConversationId) {
        val total = messages.size + if (showStreamingBubble) 1 else 0
        if (total > 0) {
            if (showStreamingBubble && chatState.streamingReply.isNotEmpty() && listState.layoutInfo.totalItemsCount > 0) {
                listState.scrollToItem(total - 1)
            } else {
                listState.animateScrollToItem(total - 1)
            }
        }
    }

    LaunchedEffect(chatState.activeConversationId) {
        onTtsConversationChanged()
    }

    val lastSavedAssistantMsg = remember(messages) {
        messages.lastOrNull { it.role == "assistant" }
    }
    LaunchedEffect(lastSavedAssistantMsg?.id, inferenceState.isGenerating, chatTtsState.autoSpeakEnabled) {
        val latest = lastSavedAssistantMsg
        if (chatTtsState.autoSpeakEnabled && !inferenceState.isGenerating && latest != null && latest.content.isNotBlank()) {
            onAutoSpeakReplyCompleted(latest.id, latest.content)
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .testTag("ai_chat_screen")
    ) {
        val bgPath = activeCharacter?.backgroundPath
        if (bgPath != null && File(bgPath).exists()) {
            AsyncImage(
                model = File(bgPath),
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(MaterialTheme.colorScheme.background.copy(alpha = 0.84f))
            )
        }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 14.dp, vertical = 10.dp)
    ) {
        // Minimal Model Selector & Session Controls Bar
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            val modelActive = inferenceState.isReady || inferenceState.isLoading
            val modelLabel = when {
                inferenceState.isLoading -> "Loading ${inferenceState.activeModel?.displayName ?: "Model"}…"
                else -> inferenceState.activeModel?.displayName ?: "No Model Loaded"
            }
            Surface(
                onClick = { showModelSwitcher = true },
                color = if (modelActive) MaterialTheme.colorScheme.surfaceContainerHigh else MaterialTheme.colorScheme.surfaceContainer,
                shape = RoundedCornerShape(50),
                border = BorderStroke(
                    1.dp,
                    if (modelActive) MaterialTheme.colorScheme.onSurface.copy(alpha = 0.22f) else MaterialTheme.colorScheme.outline
                ),
                modifier = Modifier
                    .weight(1f, fill = false)
                    .testTag("chat_model_selector_pill")
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(7.dp)
                            .clip(CircleShape)
                            .background(
                                if (modelActive) MaterialTheme.colorScheme.primary
                                else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f)
                            )
                    )
                    Text(
                        text = modelLabel,
                        color = if (modelActive) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
                        style = MaterialTheme.typography.labelMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                    Icon(
                        Icons.Default.SwapHoriz,
                        contentDescription = "Switch Local Model",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(16.dp)
                    )
                }
            }
            Spacer(Modifier.width(8.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(
                    onClick = { showHistoryDialog = true },
                    modifier = Modifier.testTag("chat_history_menu_btn")
                ) {
                    Icon(Icons.Default.History, contentDescription = "History & Clear")
                }
                IconButton(
                    onClick = { showSamplerDialog = true },
                    modifier = Modifier.testTag("chat_settings_btn")
                ) {
                    Icon(Icons.Default.Tune, contentDescription = "Inference Settings")
                }
                IconButton(
                    onClick = onNewConversation,
                    modifier = Modifier.testTag("chat_new_thread_btn")
                ) {
                    Icon(Icons.Default.Add, contentDescription = "New Conversation")
                }
            }
        }

        // Vision & Generation Debug Telemetry Overlay
        AnimatedVisibility(
            visible = chatState.debugOverlay != null,
            enter = fadeIn(tween(200)) + expandVertically(tween(200)),
            exit = fadeOut(tween(160)) + shrinkVertically(tween(160))
        ) {
            chatState.debugOverlay?.let { dbg ->
                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    shape = RoundedCornerShape(12.dp),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 4.dp, bottom = 4.dp)
                        .testTag("vision_debug_overlay")
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Performance Telemetry",
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.primary
                            )
                            Text(
                                text = buildString {
                                    if (dbg.imageDecodeMs > 0) append("Decode: ${dbg.imageDecodeMs}ms  ")
                                    if (dbg.imageEncodeMs > 0) append("Encode: ${dbg.imageEncodeMs}ms  ")
                                    append("TTFT: ${dbg.ttftMs}ms  ")
                                    append("Prompt: ${"%.1f".format(dbg.promptTokPerSec)} tok/s  ")
                                    append("Gen: ${"%.1f".format(dbg.genTokPerSec)} tok/s")
                                },
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }
        }

        // Vision & mmproj Selector Quick Bar when model supports vision
        AnimatedVisibility(
            visible = chatState.supportsVision,
            enter = fadeIn(tween(200)) + expandVertically(tween(200)),
            exit = fadeOut(tween(160)) + shrinkVertically(tween(160))
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                FilterChip(
                    selected = chatState.visionEnabled,
                    onClick = { onToggleVision(!chatState.visionEnabled) },
                    label = { Text(if (chatState.visionEnabled) "Vision: ON" else "Vision: OFF") },
                    leadingIcon = {
                        Icon(
                            Icons.Default.Image,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                    },
                    modifier = Modifier.testTag("vision_toggle_chip")
                )
                if (chatState.availableMmprojs.isNotEmpty()) {
                    val currentMmprojName = chatState.selectedMmprojPath?.let { File(it).name } ?: "Auto mmproj"
                    AssistChip(
                        onClick = {
                            // Cycle through available mmprojs
                            val list = chatState.availableMmprojs
                            val idx = list.indexOf(chatState.selectedMmprojPath).coerceAtLeast(0)
                            val next = list[(idx + 1) % list.size]
                            onSelectMmproj(next)
                        },
                        label = { Text(currentMmprojName, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        modifier = Modifier.testTag("mmproj_selector_chip")
                    )
                }
            }
        }

        val showTtsQuickBar = onOpenSpeakMode != null ||
            onOpenTtsModelPicker != null ||
            onToggleAutoSpeak != null ||
            onOpenSpeechSettings != null ||
            chatTtsState.isChatPlaybackActive
        if (showTtsQuickBar) {
            LazyRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 6.dp)
                    .testTag("tts_chat_quick_bar")
            ) {
                if (onOpenSpeakMode != null) {
                    item(key = "tts_quick_speak_mode") {
                        Surface(
                            onClick = onOpenSpeakMode,
                            color = MaterialTheme.colorScheme.primary.copy(alpha = 0.16f),
                            shape = RoundedCornerShape(50),
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary),
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .testTag("chat_speak_mode_pill")
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                modifier = Modifier.padding(horizontal = 11.dp, vertical = 7.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.GraphicEq,
                                    contentDescription = "Open Live Speak Mode",
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(15.dp)
                                )
                                Text(
                                    text = "Speak Mode",
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    color = MaterialTheme.colorScheme.primary,
                                    maxLines = 1
                                )
                            }
                        }
                    }
                }
                if (onOpenTtsModelPicker != null) {
                    item(key = "tts_quick_model") {
                        Surface(
                            onClick = onOpenTtsModelPicker,
                            color = MaterialTheme.colorScheme.surfaceContainer,
                            shape = RoundedCornerShape(50),
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .testTag("chat_tts_model_pill")
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                modifier = Modifier.padding(horizontal = 11.dp, vertical = 7.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.RecordVoiceOver,
                                    contentDescription = "Select TTS model",
                                    tint = MaterialTheme.colorScheme.onSurface,
                                    modifier = Modifier.size(15.dp)
                                )
                                Text(
                                    text = "TTS: $activeTtsModelName",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                }
                if (onToggleAutoSpeak != null) {
                    item(key = "tts_quick_auto_speak") {
                        val autoOn = chatTtsState.autoSpeakEnabled
                        Surface(
                            onClick = onToggleAutoSpeak,
                            color = if (autoOn) {
                                MaterialTheme.colorScheme.primary.copy(alpha = 0.16f)
                            } else {
                                MaterialTheme.colorScheme.surfaceContainer
                            },
                            shape = RoundedCornerShape(50),
                            border = BorderStroke(
                                width = 1.dp,
                                color = if (autoOn) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline
                            ),
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .testTag("chat_auto_speak_toggle")
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                modifier = Modifier.padding(horizontal = 11.dp, vertical = 7.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Filled.VolumeUp,
                                    contentDescription = "Toggle Auto-Speak",
                                    tint = if (autoOn) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(15.dp)
                                )
                                Text(
                                    text = if (autoOn) "Auto-Speak: On" else "Auto-Speak: Off",
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = if (autoOn) FontWeight.SemiBold else FontWeight.Medium,
                                    color = if (autoOn) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1
                                )
                            }
                        }
                    }
                }
                if (onOpenSpeechSettings != null) {
                    item(key = "tts_quick_settings") {
                        Surface(
                            onClick = onOpenSpeechSettings,
                            color = MaterialTheme.colorScheme.surfaceContainer,
                            shape = RoundedCornerShape(50),
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .testTag("chat_speech_settings_btn")
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                modifier = Modifier.padding(horizontal = 11.dp, vertical = 7.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.GraphicEq,
                                    contentDescription = "AI Speech Settings",
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(15.dp)
                                )
                                Text(
                                    text = "AI Speech",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    maxLines = 1
                                )
                            }
                        }
                    }
                }
                if (chatTtsState.isChatPlaybackActive) {
                    item(key = "tts_quick_pause_resume") {
                        Surface(
                            onClick = onTogglePauseResumeSpeech,
                            color = MaterialTheme.colorScheme.surfaceContainerHigh,
                            shape = RoundedCornerShape(50),
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary),
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .testTag("chat_tts_pause_resume_pill")
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp)
                            ) {
                                Icon(
                                    imageVector = if (chatTtsState.isPaused) Icons.Default.PlayArrow else Icons.Default.Pause,
                                    contentDescription = if (chatTtsState.isPaused) "Resume speech" else "Pause speech",
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(15.dp)
                                )
                                Text(
                                    text = if (chatTtsState.isPaused) "Resume" else "Pause",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.primary
                                )
                            }
                        }
                    }
                    item(key = "tts_quick_stop") {
                        Surface(
                            onClick = onStopSpeech,
                            color = MaterialTheme.colorScheme.surfaceContainer,
                            shape = RoundedCornerShape(50),
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .testTag("chat_tts_stop_pill")
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Stop,
                                    contentDescription = "Stop speech",
                                    tint = MaterialTheme.colorScheme.onSurface,
                                    modifier = Modifier.size(15.dp)
                                )
                                Text(
                                    text = "Stop TTS",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                            }
                        }
                    }
                }
            }
        }

        // Conversation chips
        if (conversations.size > 1) {
            LazyRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.padding(top = 6.dp, bottom = 2.dp)
            ) {
                items(conversations, key = { it.id }) { conv ->
                    FilterChip(
                        selected = conv.id == chatState.activeConversationId,
                        onClick = { onSelectConversation(conv) },
                        label = { Text(conv.title, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                    )
                }
            }
        }

        // Active Roleplay Character Strip
        AnimatedVisibility(
            visible = activeCharacter != null,
            enter = fadeIn(tween(200)) + expandVertically(tween(200)),
            exit = fadeOut(tween(150)) + shrinkVertically(tween(150))
        ) {
            activeCharacter?.let { char ->
                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    shape = RoundedCornerShape(14.dp),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 6.dp)
                        .testTag("active_roleplay_banner")
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        CharacterAvatarThumb(
                            name = char.displayName.ifBlank { char.effectiveCharName },
                            avatarPath = char.avatarPath,
                            modifier = Modifier.size(34.dp)
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = char.displayName.ifBlank { char.effectiveCharName },
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = "Roleplay · Persona: ${activeConversation?.userPersonaName ?: "User"}${if (char.lorebook.isNotEmpty()) " · ${char.lorebook.size} lore" else ""}",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }
        }

        // In-Chat Loading Card when a model is initializing
        AnimatedVisibility(
            visible = inferenceState.isLoading,
            enter = fadeIn(tween(220)) + expandVertically(tween(220)),
            exit = fadeOut(tween(180)) + shrinkVertically(tween(180))
        ) {
            val loadingModel = inferenceState.activeModel
            Surface(
                color = MaterialTheme.colorScheme.surfaceContainer,
                shape = RoundedCornerShape(16.dp),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.5f)),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 8.dp)
                    .testTag("chat_model_loading_card")
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            strokeWidth = 2.dp,
                            color = MaterialTheme.colorScheme.primary
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Loading ${loadingModel?.displayName ?: "Local Model"}…",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            val specLine = buildString {
                                loadingModel?.let {
                                    append("${String.format("%.1f", it.parameterBillions)}B · ${it.quantization}")
                                }
                                inferenceState.activeBackend?.let {
                                    if (isNotEmpty()) append(" · ")
                                    append(it.label)
                                }
                                if (inferenceState.estimatedModelRamBytes > 0L) {
                                    if (isNotEmpty()) append(" · ")
                                    append("Est. ${ModelCompatibilityManager.formatBytes(inferenceState.estimatedModelRamBytes)}")
                                }
                            }
                            Text(
                                text = specLine.ifBlank { "Initializing weights & KV cache…" },
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                    LinearProgressIndicator(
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
        }

        AnimatedVisibility(
            visible = !inferenceState.isReady && !inferenceState.isLoading,
            enter = fadeIn(tween(220)) + expandVertically(tween(220)),
            exit = fadeOut(tween(180)) + shrinkVertically(tween(180))
        ) {
            Surface(
                color = MaterialTheme.colorScheme.surfaceContainer,
                shape = RoundedCornerShape(16.dp),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 8.dp)
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        "Load a downloaded .litertlm or .gguf model to chat offline.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f)
                    )
                    Spacer(Modifier.width(10.dp))
                    OutlinedButton(
                        onClick = if (downloadedModels.isEmpty()) onGoToModels else { { showModelSwitcher = true } },
                        shape = RoundedCornerShape(10.dp),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
                    ) {
                        Text(if (downloadedModels.isEmpty()) "Browse" else "Load")
                    }
                }
            }
        }

        AnimatedVisibility(
            visible = !inferenceState.thermalWarning.isNullOrBlank(),
            enter = fadeIn(tween(200)) + expandVertically(tween(200)),
            exit = fadeOut(tween(160)) + shrinkVertically(tween(160))
        ) {
            inferenceState.thermalWarning?.let { warn ->
                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    shape = RoundedCornerShape(12.dp),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 4.dp)
                ) {
                    Text(
                        text = warn,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
                    )
                }
            }
        }

        // Chat Transcript or Minimal Empty State with smooth fade transition
        AnimatedContent(
            targetState = messages.isEmpty() && !showStreamingBubble,
            transitionSpec = {
                fadeIn(animationSpec = tween(220)) togetherWith fadeOut(animationSpec = tween(160))
            },
            label = "chat_empty_or_transcript",
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
        ) { isEmptyState ->
            if (isEmptyState) {
                Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                        modifier = Modifier
                            .widthIn(max = 360.dp)
                            .padding(horizontal = 16.dp)
                    ) {
                        Text(
                            text = inferenceState.activeModel?.displayName ?: "LocalMind AI",
                            style = MaterialTheme.typography.headlineSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = when {
                                inferenceState.isLoading -> "Preparing local model runtime…"
                                inferenceState.isReady -> "100% offline inference · ${inferenceState.activeBackend?.label ?: "Local"}"
                                else -> "Offline-first on-device LLM workstation"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        AnimatedVisibility(
                            visible = inferenceState.isReady,
                            enter = fadeIn(tween(220)),
                            exit = fadeOut(tween(150))
                        ) {
                            FlowRow(
                                modifier = Modifier.padding(top = 4.dp),
                                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                listOf(
                                    "Summarize key points cleanly",
                                    "Write a Python function to parse CSV",
                                    "Draft a concise project status update"
                                ).forEach { starter ->
                                    Surface(
                                        onClick = { onSendMessage(starter) },
                                        color = MaterialTheme.colorScheme.surfaceContainer,
                                        shape = RoundedCornerShape(50),
                                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
                                    ) {
                                        Text(
                                            text = starter,
                                            style = MaterialTheme.typography.labelMedium,
                                            color = MaterialTheme.colorScheme.onSurface,
                                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            } else {
                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    items(messages, key = { it.id }, contentType = { it.role }) { msg ->
                        val isUser = msg.role == "user"
                        if (isUser) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.End
                            ) {
                                Surface(
                                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                                    shape = RoundedCornerShape(
                                        topStart = 20.dp,
                                        topEnd = 20.dp,
                                        bottomStart = 20.dp,
                                        bottomEnd = 4.dp
                                    ),
                                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                                    modifier = Modifier.widthIn(max = 310.dp)
                                ) {
                                    Column(
                                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                                        verticalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        if (!msg.imagePath.isNullOrBlank() && File(msg.imagePath).exists()) {
                                            Box(
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .height(180.dp)
                                                    .clip(RoundedCornerShape(12.dp))
                                                    .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(12.dp))
                                            ) {
                                                AsyncImage(
                                                    model = File(msg.imagePath),
                                                    contentDescription = "Attached image in message",
                                                    contentScale = ContentScale.Crop,
                                                    modifier = Modifier.fillMaxSize()
                                                )
                                            }
                                        }
                                        if (activeCharacter != null) {
                                            val formattedUser = remember(msg.id, msg.content, actionColor) {
                                                RoleplayTextFormatter.format(
                                                    text = msg.content,
                                                    actionColor = actionColor,
                                                    allowUnclosedStreamingSpan = false
                                                )
                                            }
                                            Text(
                                                text = formattedUser,
                                                style = MaterialTheme.typography.bodyLarge,
                                                color = MaterialTheme.colorScheme.onSurface
                                            )
                                        } else {
                                            Text(
                                                text = msg.content,
                                                style = MaterialTheme.typography.bodyLarge,
                                                color = MaterialTheme.colorScheme.onSurface
                                            )
                                        }
                                    }
                                }
                            }
                        } else {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 4.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        modifier = Modifier.weight(1f)
                                    ) {
                                        if (activeCharacter != null) {
                                            CharacterAvatarThumb(
                                                name = activeCharacter.displayName.ifBlank { activeCharacter.effectiveCharName },
                                                avatarPath = activeCharacter.avatarPath,
                                                modifier = Modifier.size(22.dp)
                                            )
                                        }
                                        Text(
                                            text = activeCharacter?.displayName?.ifBlank { activeCharacter.effectiveCharName }
                                                ?: inferenceState.activeModel?.displayName
                                                ?: "LocalMind",
                                            style = MaterialTheme.typography.labelSmall,
                                            fontWeight = FontWeight.SemiBold,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        if (onSpeakMessage != null) {
                                            val ttsAction = resolveChatTtsButtonAction(chatTtsState, msg.id)
                                            IconButton(
                                                onClick = {
                                                    when (ttsAction) {
                                                        ChatTtsButtonAction.PAUSE,
                                                        ChatTtsButtonAction.RESUME -> onTogglePauseResumeSpeech()
                                                        ChatTtsButtonAction.SPEAK_MESSAGE -> onSpeakMessage(msg.id, msg.content)
                                                    }
                                                },
                                                modifier = Modifier.testTag("tts_msg_play_pause_${msg.id}")
                                            ) {
                                                Icon(
                                                    imageVector = when (ttsAction) {
                                                        ChatTtsButtonAction.PAUSE -> Icons.Default.Pause
                                                        ChatTtsButtonAction.RESUME -> Icons.Default.PlayArrow
                                                        ChatTtsButtonAction.SPEAK_MESSAGE -> Icons.AutoMirrored.Filled.VolumeUp
                                                    },
                                                    contentDescription = when (ttsAction) {
                                                        ChatTtsButtonAction.PAUSE -> "Pause speech"
                                                        ChatTtsButtonAction.RESUME -> "Resume speech"
                                                        ChatTtsButtonAction.SPEAK_MESSAGE -> "Read response aloud"
                                                    },
                                                    tint = if (chatTtsState.isMessageActive(msg.id)) {
                                                        MaterialTheme.colorScheme.primary
                                                    } else {
                                                        MaterialTheme.colorScheme.onSurfaceVariant
                                                    },
                                                    modifier = Modifier.size(18.dp)
                                                )
                                            }
                                            if (chatTtsState.isMessageActive(msg.id)) {
                                                IconButton(
                                                    onClick = onStopSpeech,
                                                    modifier = Modifier.testTag("tts_msg_stop_${msg.id}")
                                                ) {
                                                    Icon(
                                                        imageVector = Icons.Default.Stop,
                                                        contentDescription = "Stop speech",
                                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                                        modifier = Modifier.size(18.dp)
                                                    )
                                                }
                                            }
                                        }
                                        IconButton(
                                            onClick = {
                                                val cb = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                                                cb?.setPrimaryClip(ClipData.newPlainText("Assistant Reply", msg.content))
                                            }
                                        ) {
                                            Icon(
                                                Icons.Default.ContentCopy,
                                                contentDescription = "Copy response",
                                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                                modifier = Modifier.size(16.dp)
                                            )
                                        }
                                    }
                                }
                                val parsedMsg = remember(msg.id, msg.content) {
                                    ThinkTagParser.parse(msg.content)
                                }
                                var showThinking by remember(msg.id) { mutableStateOf(false) }
                                if (!parsedMsg.thinkingText.isNullOrBlank()) {
                                    Surface(
                                        onClick = { showThinking = !showThinking },
                                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                                        shape = RoundedCornerShape(10.dp),
                                        border = BorderStroke(0.5.dp, MaterialTheme.colorScheme.outline),
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Column(
                                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                                            verticalArrangement = Arrangement.spacedBy(4.dp)
                                        ) {
                                            Text(
                                                text = if (showThinking) "Hide reasoning" else "Show reasoning",
                                                style = MaterialTheme.typography.labelSmall,
                                                fontWeight = FontWeight.Medium,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                            if (showThinking) {
                                                Text(
                                                    text = parsedMsg.thinkingText,
                                                    style = MaterialTheme.typography.bodySmall,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                                )
                                            }
                                        }
                                    }
                                }
                                val displayRaw = parsedMsg.visibleText.ifBlank { parsedMsg.thinkingText.orEmpty() }
                                if (activeCharacter != null) {
                                    val formattedReply = remember(msg.id, displayRaw, actionColor) {
                                        RoleplayTextFormatter.format(
                                            text = displayRaw,
                                            actionColor = actionColor,
                                            allowUnclosedStreamingSpan = false
                                        )
                                    }
                                    Text(
                                        text = formattedReply,
                                        style = MaterialTheme.typography.bodyLarge,
                                        color = MaterialTheme.colorScheme.onSurface
                                    )
                                } else {
                                    Text(
                                        text = displayRaw,
                                        style = MaterialTheme.typography.bodyLarge,
                                        color = MaterialTheme.colorScheme.onSurface
                                    )
                                }
                                if (msg.inferenceMs > 0L) {
                                    Text(
                                        text = "${msg.tokenCount} words · ${msg.inferenceMs} ms",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                val altCount = activeCharacter?.alternateFirstMessages?.size ?: 0
                                if (activeCharacter != null && altCount > 0 && messages.size == 1 && msg == messages.first()) {
                                    val totalGreetings = 1 + altCount
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                                        modifier = Modifier.padding(top = 2.dp)
                                    ) {
                                        Surface(
                                            color = MaterialTheme.colorScheme.surfaceContainer,
                                            shape = RoundedCornerShape(50),
                                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
                                        ) {
                                            Row(
                                                verticalAlignment = Alignment.CenterVertically,
                                                modifier = Modifier.padding(horizontal = 4.dp)
                                            ) {
                                                IconButton(
                                                    onClick = {
                                                        val prev = if (altGreetingIdx <= 0) totalGreetings - 1 else altGreetingIdx - 1
                                                        altGreetingIdx = prev
                                                        onCycleAlternateFirstMessage(prev)
                                                    }
                                                ) {
                                                    Icon(
                                                        Icons.AutoMirrored.Filled.KeyboardArrowLeft,
                                                        contentDescription = "Previous greeting",
                                                        modifier = Modifier.size(18.dp)
                                                    )
                                                }
                                                Text(
                                                    text = "Greeting ${altGreetingIdx + 1}/$totalGreetings",
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                                )
                                                IconButton(
                                                    onClick = {
                                                        val next = (altGreetingIdx + 1) % totalGreetings
                                                        altGreetingIdx = next
                                                        onCycleAlternateFirstMessage(next)
                                                    }
                                                ) {
                                                    Icon(
                                                        Icons.AutoMirrored.Filled.KeyboardArrowRight,
                                                        contentDescription = "Next greeting",
                                                        modifier = Modifier.size(18.dp)
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }

                    if (showStreamingBubble) {
                        item(key = "streaming_reply_item", contentType = "streaming") {
                            val parsedStream = ThinkTagParser.parse(chatState.streamingReply)
                            Surface(
                                color = MaterialTheme.colorScheme.surfaceContainer,
                                shape = RoundedCornerShape(16.dp),
                                border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.45f)),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("chat_streaming_bubble")
                            ) {
                                Column(
                                    modifier = Modifier.padding(14.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        if (inferenceState.isGenerating) {
                                            CircularProgressIndicator(
                                                modifier = Modifier.size(14.dp),
                                                strokeWidth = 2.dp,
                                                color = MaterialTheme.colorScheme.primary
                                            )
                                        }
                                        Text(
                                            text = when {
                                                !inferenceState.isGenerating -> "Saving reply…"
                                                chatState.streamingReply.isEmpty() -> "Preparing prompt & generating…"
                                                parsedStream.isThinkingInProgress -> "Thinking locally…"
                                                else -> "Generating locally…"
                                            },
                                            style = MaterialTheme.typography.labelSmall,
                                            fontWeight = FontWeight.SemiBold,
                                            color = MaterialTheme.colorScheme.primary
                                        )
                                    }
                                    if (parsedStream.isThinkingInProgress && !parsedStream.thinkingText.isNullOrBlank()) {
                                        Text(
                                            text = parsedStream.thinkingText.takeLast(240),
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    } else if (parsedStream.visibleText.isNotEmpty()) {
                                        if (activeCharacter != null) {
                                            val formattedStream = remember(parsedStream.visibleText, actionColor) {
                                                RoleplayTextFormatter.format(
                                                    text = parsedStream.visibleText,
                                                    actionColor = actionColor,
                                                    allowUnclosedStreamingSpan = true
                                                )
                                            }
                                            Text(
                                                text = formattedStream,
                                                style = MaterialTheme.typography.bodyLarge,
                                                color = MaterialTheme.colorScheme.onSurface
                                            )
                                        } else {
                                            Text(
                                                text = parsedStream.visibleText,
                                                style = MaterialTheme.typography.bodyLarge,
                                                color = MaterialTheme.colorScheme.onSurface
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

        val visibleChatError = chatState.error ?: inferenceState.lastError
        // Dismissible Error Banner (surfaces both ChatUi errors and Engine runtime errors)
        AnimatedVisibility(
            visible = visibleChatError != null,
            enter = fadeIn(tween(200)) + expandVertically(tween(200)),
            exit = fadeOut(tween(160)) + shrinkVertically(tween(160))
        ) {
            visibleChatError?.let { err ->
                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    shape = RoundedCornerShape(14.dp),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 8.dp)
                        .testTag("chat_error_banner")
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
                            text = err,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 4,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        TextButton(
                            onClick = onDismissError,
                            modifier = Modifier.testTag("dismiss_chat_error_btn")
                        ) {
                            Text("Dismiss")
                        }
                    }
                }
            }
        }

        // Staged Image & File Attachment Previews + Pickers + Paste Handler
        var showAttachMenu by remember { mutableStateOf(false) }
        var clipboardNotice by remember { mutableStateOf<String?>(null) }

        val photoPickerLauncher = rememberLauncherForActivityResult(
            contract = ActivityResultContracts.PickVisualMedia()
        ) { uri ->
            if (uri != null) {
                clipboardNotice = null
                onStageImage(uri)
            }
        }
        val legacyImagePickerLauncher = rememberLauncherForActivityResult(
            contract = ActivityResultContracts.GetContent()
        ) { uri ->
            if (uri != null) {
                clipboardNotice = null
                onStageImage(uri)
            }
        }
        val openDocumentLauncher = rememberLauncherForActivityResult(
            contract = ActivityResultContracts.OpenDocument()
        ) { uri ->
            if (uri != null) {
                clipboardNotice = null
                onStageFile(uri)
            }
        }

        fun launchImagePicker() {
            runCatching {
                photoPickerLauncher.launch(
                    androidx.activity.result.PickVisualMediaRequest(
                        ActivityResultContracts.PickVisualMedia.ImageOnly
                    )
                )
            }.onFailure {
                runCatching { legacyImagePickerLauncher.launch("image/*") }
            }
        }

        fun extractImageUriFromClipData(clipData: ClipData?): Uri? {
            if (clipData == null || clipData.itemCount == 0) return null
            val desc = clipData.description
            val clipLooksLikeImage = (0 until desc.mimeTypeCount).any { idx ->
                desc.getMimeType(idx).startsWith("image/", ignoreCase = true)
            }
            for (i in 0 until clipData.itemCount) {
                val uri = clipData.getItemAt(i)?.uri ?: continue
                val mime = runCatching { context.contentResolver.getType(uri) }.getOrNull().orEmpty()
                if (clipLooksLikeImage || mime.startsWith("image/", ignoreCase = true)) {
                    return uri
                }
            }
            return null
        }

        fun pasteImageFromClipboard() {
            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            val clip = cm?.primaryClip
            val imageUri = extractImageUriFromClipData(clip)
            if (imageUri != null) {
                clipboardNotice = null
                onStageImage(imageUri)
            } else {
                clipboardNotice = "No image found in clipboard. Copy an image first or use Attach Image."
            }
        }

        val receiveContentListener = remember {
            ReceiveContentListener { transferableContent ->
                val clip = transferableContent.clipEntry.clipData
                val imageUri = extractImageUriFromClipData(clip)
                if (imageUri != null || transferableContent.hasMediaType(MediaType.Image)) {
                    val fallbackUri = imageUri ?: (0 until clip.itemCount).firstNotNullOfOrNull { clip.getItemAt(it)?.uri }
                    if (fallbackUri != null) {
                        clipboardNotice = null
                        onStageImage(fallbackUri)
                        return@ReceiveContentListener null
                    }
                }
                transferableContent
            }
        }

        AnimatedVisibility(
            visible = clipboardNotice != null,
            enter = fadeIn(tween(150)) + expandVertically(tween(150)),
            exit = fadeOut(tween(150)) + shrinkVertically(tween(150))
        ) {
            clipboardNotice?.let { notice ->
                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    shape = RoundedCornerShape(10.dp),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 6.dp)
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = notice,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.weight(1f)
                        )
                        IconButton(
                            onClick = { clipboardNotice = null },
                            modifier = Modifier.testTag("dismiss_clipboard_notice_btn")
                        ) {
                            Icon(Icons.Default.Close, contentDescription = "Dismiss clipboard notice", modifier = Modifier.size(16.dp))
                        }
                    }
                }
            }
        }

        AnimatedVisibility(
            visible = chatState.stagedFile != null,
            enter = fadeIn(tween(200)) + expandVertically(tween(200)),
            exit = fadeOut(tween(160)) + shrinkVertically(tween(160))
        ) {
            chatState.stagedFile?.let { stagedFile ->
                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    shape = RoundedCornerShape(12.dp),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 6.dp)
                        .testTag("staged_file_preview")
                ) {
                    Row(
                        modifier = Modifier.padding(start = 12.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Description,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(20.dp)
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = stagedFile.name,
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Text(
                                text = "Attached text (${stagedFile.contentText.length} chars)",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        IconButton(
                            onClick = onRemoveStagedFile,
                            modifier = Modifier.testTag("remove_staged_file_btn")
                        ) {
                            Icon(
                                Icons.Default.Close,
                                contentDescription = "Remove attached file",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }
        }

        AnimatedVisibility(
            visible = chatState.stagedImageUri != null,
            enter = fadeIn(tween(200)) + expandVertically(tween(200)),
            exit = fadeOut(tween(160)) + shrinkVertically(tween(160))
        ) {
            chatState.stagedImageUri?.let { uri ->
                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    shape = RoundedCornerShape(14.dp),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 8.dp)
                        .testTag("staged_image_preview")
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 10.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(56.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(10.dp))
                        ) {
                            AsyncImage(
                                model = uri,
                                contentDescription = "Staged image thumbnail",
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.fillMaxSize()
                            )
                            when (chatState.stagedImageState) {
                                is com.example.inference.StagedImageState.Preparing -> {
                                    Box(
                                        modifier = Modifier
                                            .fillMaxSize()
                                            .background(Color.Black.copy(alpha = 0.45f)),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        CircularProgressIndicator(
                                            modifier = Modifier.size(20.dp),
                                            strokeWidth = 2.dp,
                                            color = MaterialTheme.colorScheme.onPrimary
                                        )
                                    }
                                }
                                else -> Unit
                            }
                        }
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = when (chatState.stagedImageState) {
                                    is com.example.inference.StagedImageState.Preparing -> "Preparing image…"
                                    is com.example.inference.StagedImageState.Ready -> "Image ready (vlm)"
                                    is com.example.inference.StagedImageState.Error -> "Preprocessing failed"
                                    else -> "Attached image"
                                },
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = if (chatState.stagedImageState is com.example.inference.StagedImageState.Error) {
                                    MaterialTheme.colorScheme.error
                                } else {
                                    MaterialTheme.colorScheme.onSurface
                                }
                            )
                            Text(
                                text = "Tap send to query local vision model",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        IconButton(
                            onClick = onRemoveStagedImage,
                            modifier = Modifier.testTag("remove_staged_image_btn")
                        ) {
                            Icon(
                                Icons.Default.Close,
                                contentDescription = "Remove attached image",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }
        }

        // Aligned Two-Row Floating Composer (full-width input + aligned bottom action bar)
        Surface(
            color = MaterialTheme.colorScheme.surfaceContainer,
            shape = RoundedCornerShape(24.dp),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier.fillMaxWidth()
            ) {
                BasicTextField(
                    value = input,
                    onValueChange = { input = it },
                    maxLines = 5,
                    textStyle = MaterialTheme.typography.bodyLarge.copy(
                        color = MaterialTheme.colorScheme.onSurface
                    ),
                    cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                    decorationBox = { innerTextField ->
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 4.dp),
                            contentAlignment = Alignment.CenterStart
                        ) {
                            if (input.isEmpty()) {
                                Text(
                                    text = if (chatState.supportsVision) "Message or paste image…" else "Message local model…",
                                    style = MaterialTheme.typography.bodyLarge,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            innerTextField()
                        }
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .contentReceiver(receiveContentListener)
                        .testTag("chat_input")
                )

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 6.dp, end = 8.dp, bottom = 6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        IconButton(
                            onClick = { launchImagePicker() },
                            modifier = Modifier.testTag("chat_attach_image_btn")
                        ) {
                            Icon(
                                imageVector = Icons.Default.Image,
                                contentDescription = "Attach image for vision chat",
                                tint = if (chatState.stagedImageUri != null) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                },
                                modifier = Modifier.size(20.dp)
                            )
                        }
                        Box {
                            IconButton(
                                onClick = { showAttachMenu = true },
                                modifier = Modifier.testTag("chat_attach_more_btn")
                            ) {
                                Icon(
                                    imageVector = Icons.Default.AttachFile,
                                    contentDescription = "Attach file or paste clipboard image",
                                    tint = if (chatState.stagedFile != null) {
                                        MaterialTheme.colorScheme.primary
                                    } else {
                                        MaterialTheme.colorScheme.onSurfaceVariant
                                    },
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                            DropdownMenu(
                                expanded = showAttachMenu,
                                onDismissRequest = { showAttachMenu = false }
                            ) {
                                DropdownMenuItem(
                                    text = { Text("Attach Image") },
                                    leadingIcon = { Icon(Icons.Default.Image, contentDescription = null) },
                                    onClick = {
                                        showAttachMenu = false
                                        launchImagePicker()
                                    },
                                    modifier = Modifier.testTag("attach_menu_image")
                                )
                                DropdownMenuItem(
                                    text = { Text("Paste Image from Clipboard") },
                                    leadingIcon = { Icon(Icons.Default.ContentPaste, contentDescription = null) },
                                    onClick = {
                                        showAttachMenu = false
                                        pasteImageFromClipboard()
                                    },
                                    modifier = Modifier.testTag("attach_menu_paste_image")
                                )
                                DropdownMenuItem(
                                    text = { Text("Attach File (TXT, JSON, PDF, DOCX)") },
                                    leadingIcon = { Icon(Icons.Default.Description, contentDescription = null) },
                                    onClick = {
                                        showAttachMenu = false
                                        runCatching { openDocumentLauncher.launch(arrayOf("*/*")) }
                                    },
                                    modifier = Modifier.testTag("attach_menu_file")
                                )
                            }
                        }
                        if (onSpeakMessage != null || onOpenTtsModelPicker != null || onToggleAutoSpeak != null || onOpenSpeechSettings != null) {
                            IconButton(
                                onClick = { showVoiceMenu = true },
                                modifier = Modifier.testTag("chat_composer_voice_btn")
                            ) {
                                Icon(
                                    imageVector = Icons.Default.RecordVoiceOver,
                                    contentDescription = "Voice & Speech Controls",
                                    tint = if (chatTtsState.isChatPlaybackActive || chatTtsState.autoSpeakEnabled) {
                                        MaterialTheme.colorScheme.primary
                                    } else {
                                        MaterialTheme.colorScheme.onSurfaceVariant
                                    },
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                        }
                    }

                    Spacer(Modifier.weight(1f))

                    if (inferenceState.isGenerating) {
                        Surface(
                            onClick = onStopGeneration,
                            shape = CircleShape,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier
                                .size(48.dp)
                                .testTag("chat_stop_btn")
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    Icons.Default.Stop,
                                    contentDescription = "Stop Generation",
                                    tint = MaterialTheme.colorScheme.onPrimary,
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                        }
                    } else {
                        val isImagePreparing = chatState.stagedImageState is com.example.inference.StagedImageState.Preparing
                        val hasPayload = input.isNotBlank() || chatState.stagedImagePath != null || chatState.stagedFile != null
                        if (!hasPayload && !isImagePreparing && onOpenSpeakMode != null) {
                            Surface(
                                onClick = onOpenSpeakMode,
                                shape = CircleShape,
                                color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier
                                    .size(48.dp)
                                    .testTag("chat_speak_mode_btn")
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Icon(
                                        Icons.Default.GraphicEq,
                                        contentDescription = "Start Live Speak Mode",
                                        tint = MaterialTheme.colorScheme.onPrimary,
                                        modifier = Modifier.size(21.dp)
                                    )
                                }
                            }
                        } else {
                            val canSend = inferenceState.isReady && !isImagePreparing && hasPayload
                            Surface(
                                onClick = {
                                    val txt = input
                                    input = ""
                                    onSendMessage(txt)
                                },
                                enabled = canSend,
                                shape = CircleShape,
                                color = if (canSend) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceContainerHigh,
                                modifier = Modifier
                                    .size(48.dp)
                                    .testTag("chat_send_btn")
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Icon(
                                        Icons.AutoMirrored.Filled.ArrowForward,
                                        contentDescription = "Send Message",
                                        tint = if (canSend) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.size(20.dp)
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

    if (showSamplerDialog) {
        var sysPrompt by remember(showSamplerDialog, chatState.systemPrompt) { mutableStateOf(chatState.systemPrompt) }
        var userPersona by remember(showSamplerDialog, activeConversation?.userPersonaName) { mutableStateOf(activeConversation?.userPersonaName ?: "User") }
        var temp by remember(showSamplerDialog, chatState.temperature) { mutableDoubleStateOf(chatState.temperature.coerceIn(0.0, 1.5)) }
        var topP by remember(showSamplerDialog, chatState.topP) { mutableDoubleStateOf(chatState.topP.coerceIn(0.1, 1.0)) }
        var topK by remember(showSamplerDialog, chatState.topK) { mutableIntStateOf(chatState.topK.coerceIn(1, 80)) }
        var ctx by remember(showSamplerDialog, chatState.contextLength) { mutableIntStateOf(chatState.contextLength.coerceIn(1024, 4096)) }

        AlertDialog(
            onDismissRequest = { showSamplerDialog = false },
            title = { Text("Inference Controls") },
            text = {
                Column(
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    if (activeCharacter != null) {
                        OutlinedTextField(
                            value = userPersona,
                            onValueChange = { userPersona = it },
                            label = { Text("Your Persona Name ({{user}})") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        Text(
                            text = "Action Highlight Color (*action* / **action**)",
                            style = MaterialTheme.typography.labelMedium
                        )
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            RoleplayActionColorPreset.entries.forEach { preset ->
                                val swatch = preset.colorForTheme(isDarkTheme)
                                FilterChip(
                                    selected = roleplayActionColorPreset == preset,
                                    onClick = { onSelectRoleplayActionColor(preset) },
                                    leadingIcon = {
                                        Box(
                                            modifier = Modifier
                                                .size(12.dp)
                                                .clip(CircleShape)
                                                .background(swatch)
                                        )
                                    },
                                    label = { Text(preset.label) },
                                    modifier = Modifier.testTag("action_color_chip_${preset.name.lowercase()}")
                                )
                            }
                        }
                    }
                    OutlinedTextField(
                        value = sysPrompt,
                        onValueChange = { sysPrompt = it },
                        label = { Text("System Prompt") },
                        maxLines = 4,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Text("Speed Profile (applies P-cores, 512 batch & context cap)", style = MaterialTheme.typography.labelMedium)
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        InferenceSpeedMode.entries.forEach { mode ->
                            FilterChip(
                                selected = speedMode == mode,
                                onClick = { onSelectSpeedMode(mode) },
                                label = { Text(mode.label) },
                                modifier = Modifier.testTag("speed_mode_chip_${mode.name.lowercase()}")
                            )
                        }
                    }
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                        shape = RoundedCornerShape(10.dp),
                        border = BorderStroke(0.5.dp, MaterialTheme.colorScheme.outline),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = "${speedMode.summary} For 3B models in ~4.5 GB RAM, use Fast or Max Speed with 1024 context and Q4_K_M / Q4_0 / Q3_K_M weights.",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(10.dp)
                        )
                    }
                    Text("Temperature: ${String.format("%.2f", temp)}", style = MaterialTheme.typography.labelMedium)
                    Slider(value = temp.toFloat(), onValueChange = { temp = it.toDouble() }, valueRange = 0f..1.5f)
                    Text("Top-P: ${String.format("%.2f", topP)}", style = MaterialTheme.typography.labelMedium)
                    Slider(value = topP.toFloat(), onValueChange = { topP = it.toDouble() }, valueRange = 0.1f..1.0f)
                    Text("Top-K: $topK", style = MaterialTheme.typography.labelMedium)
                    Slider(value = topK.toFloat(), onValueChange = { topK = it.toInt() }, valueRange = 1f..80f)
                    Text("Context Window: $ctx tokens", style = MaterialTheme.typography.labelMedium)
                    Slider(value = ctx.toFloat(), onValueChange = { ctx = (it.toInt() / 512) * 512 }, valueRange = 1024f..4096f)
                }
            },
            confirmButton = {
                Button(onClick = {
                    onUpdateSettings(sysPrompt, temp, topP, topK, ctx)
                    if (activeCharacter != null && userPersona.trim() != (activeConversation?.userPersonaName ?: "User")) {
                        onUpdateUserPersonaName(userPersona)
                    }
                    showSamplerDialog = false
                }) { Text("Apply") }
            },
            dismissButton = {
                TextButton(onClick = { showSamplerDialog = false }) { Text("Cancel") }
            }
        )
    }

    if (showModelSwitcher) {
        AlertDialog(
            onDismissRequest = { showModelSwitcher = false },
            title = { Text("Switch Local Model") },
            text = {
                if (downloadedModels.isEmpty()) {
                    Text("No downloaded .litertlm or .gguf models yet. Browse Hugging Face Hub in Models.")
                } else {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        downloadedModels.forEach { m ->
                            val isCurrent = inferenceState.activeModel?.repoId == m.repoId && inferenceState.isReady
                            Surface(
                                color = if (isCurrent) MaterialTheme.colorScheme.surfaceContainerHigh else MaterialTheme.colorScheme.surfaceContainer,
                                shape = RoundedCornerShape(12.dp),
                                border = BorderStroke(
                                    1.dp,
                                    if (isCurrent) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline
                                ),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        onLoadModel(m, null)
                                        showModelSwitcher = false
                                    }
                            ) {
                                Row(
                                    modifier = Modifier.padding(12.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(m.displayName, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        Text(
                                            "${String.format("%.1f", m.parameterBillions)}B · ${m.quantization}",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                    if (isCurrent) {
                                        Icon(Icons.Default.Check, contentDescription = "Active", modifier = Modifier.size(18.dp))
                                    }
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showModelSwitcher = false }) { Text("Close") }
            }
        )
    }

    if (showHistoryDialog) {
        var alsoDeleteHidden by remember(showHistoryDialog) { mutableStateOf(false) }
        var confirmClearAll by remember(showHistoryDialog) { mutableStateOf(false) }
        val hasHiddenMemory = activeHiddenCount > 0 || totalHiddenMessageCount > 0 || totalHiddenThreadCount > 0

        AlertDialog(
            onDismissRequest = { showHistoryDialog = false },
            title = { Text("Chat History & Memory") },
            text = {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text(
                        text = "Hide History",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = "Hides past messages from the screen while keeping them saved in AI memory for character continuity.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedButton(
                            onClick = {
                                onHideChatMessages()
                                showHistoryDialog = false
                            },
                            enabled = messages.isNotEmpty(),
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier
                                .weight(1f)
                                .testTag("btn_hide_chat_messages")
                        ) {
                            Icon(
                                Icons.Default.VisibilityOff,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(Modifier.width(6.dp))
                            Text("Hide Messages", maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        OutlinedButton(
                            onClick = {
                                onHideConversationThread()
                                showHistoryDialog = false
                            },
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier
                                .weight(1f)
                                .testTag("btn_hide_chat_thread")
                        ) {
                            Icon(
                                Icons.Default.VisibilityOff,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(Modifier.width(6.dp))
                            Text("Hide Thread", maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }

                    HorizontalDivider(thickness = 0.5.dp, color = MaterialTheme.colorScheme.outline)

                    Text(
                        text = "Clear History",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    if (hasHiddenMemory) {
                        Surface(
                            color = MaterialTheme.colorScheme.surfaceContainerLow,
                            shape = RoundedCornerShape(10.dp),
                            border = BorderStroke(0.5.dp, MaterialTheme.colorScheme.outline),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                text = "Hidden memory active: $totalHiddenMessageCount hidden message(s), $totalHiddenThreadCount hidden thread(s)" +
                                    if (activeHiddenCount > 0) " ($activeHiddenCount in this chat)" else "",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(10.dp)
                            )
                        }
                    }

                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { alsoDeleteHidden = !alsoDeleteHidden }
                            .padding(vertical = 4.dp)
                            .testTag("checkbox_delete_hidden_history")
                    ) {
                        Checkbox(
                            checked = alsoDeleteHidden,
                            onCheckedChange = { alsoDeleteHidden = it }
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = "Also delete hidden history",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                    }

                    OutlinedButton(
                        onClick = {
                            onClearCurrentChat(alsoDeleteHidden)
                            showHistoryDialog = false
                        },
                        enabled = messages.isNotEmpty() || (alsoDeleteHidden && activeHiddenCount > 0),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("btn_clear_current_chat")
                    ) {
                        Icon(
                            Icons.Default.DeleteOutline,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(Modifier.width(8.dp))
                        Text("Clear Current Chat")
                    }

                    if (!confirmClearAll) {
                        Button(
                            onClick = { confirmClearAll = true },
                            colors = ButtonDefaults.buttonColors(
                                containerColor = MaterialTheme.colorScheme.error,
                                contentColor = MaterialTheme.colorScheme.onError
                            ),
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("btn_clear_all_chats")
                        ) {
                            Icon(
                                Icons.Default.DeleteSweep,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(Modifier.width(8.dp))
                            Text("Clear All Chats & Threads")
                        }
                    } else {
                        Surface(
                            color = MaterialTheme.colorScheme.errorContainer,
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(
                                modifier = Modifier.padding(10.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Text(
                                    text = if (alsoDeleteHidden) {
                                        "Permanently delete ALL visible and hidden chats & threads?"
                                    } else {
                                        "Delete all visible chats & threads? (Hidden memory will be kept)"
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onErrorContainer
                                )
                                Row(
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    TextButton(
                                        onClick = { confirmClearAll = false },
                                        modifier = Modifier.weight(1f)
                                    ) {
                                        Text("Cancel")
                                    }
                                    Button(
                                        onClick = {
                                            onClearAllHistory(alsoDeleteHidden)
                                            confirmClearAll = false
                                            showHistoryDialog = false
                                        },
                                        colors = ButtonDefaults.buttonColors(
                                            containerColor = MaterialTheme.colorScheme.error,
                                            contentColor = MaterialTheme.colorScheme.onError
                                        ),
                                        modifier = Modifier
                                            .weight(1f)
                                            .testTag("btn_confirm_clear_all_chats")
                                    ) {
                                        Text("Confirm Clear")
                                    }
                                }
                            }
                        }
                    }

                    if (hasHiddenMemory) {
                        OutlinedButton(
                            onClick = {
                                onDeleteAllHiddenHistory()
                                showHistoryDialog = false
                            },
                            shape = RoundedCornerShape(12.dp),
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.6f)),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("btn_delete_hidden_history")
                        ) {
                            Icon(
                                Icons.Default.DeleteOutline,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.error,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(
                                "Delete Hidden History Only",
                                color = MaterialTheme.colorScheme.error
                            )
                        }
                    }

                    if (conversations.size > 1 && activeConversation != null) {
                        HorizontalDivider(thickness = 0.5.dp, color = MaterialTheme.colorScheme.outline)
                        TextButton(
                            onClick = {
                                onDeleteConversation(activeConversation)
                                showHistoryDialog = false
                            },
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("btn_delete_active_thread")
                        ) {
                            Text(
                                "Delete Current Thread (${activeConversation.title})",
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                color = MaterialTheme.colorScheme.error
                            )
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showHistoryDialog = false }) { Text("Close") }
            }
        )
    }

    if (showVoiceMenu) {
        AlertDialog(
            onDismissRequest = { showVoiceMenu = false },
            modifier = Modifier.testTag("chat_voice_menu_dialog"),
            title = {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(Icons.Default.RecordVoiceOver, contentDescription = null, modifier = Modifier.size(20.dp))
                    Text("Voice & AI Speech")
                }
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (onToggleAutoSpeak != null) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "Auto-Speak AI Replies",
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.Medium
                                )
                                Text(
                                    text = "Speak finished replies automatically offline",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Switch(
                                checked = chatTtsState.autoSpeakEnabled,
                                onCheckedChange = { onToggleAutoSpeak() },
                                modifier = Modifier.testTag("voice_menu_auto_speak_switch")
                            )
                        }
                        HorizontalDivider(thickness = 0.5.dp, color = MaterialTheme.colorScheme.outline)
                    }

                    if (onOpenTtsModelPicker != null) {
                        OutlinedButton(
                            onClick = {
                                showVoiceMenu = false
                                onOpenTtsModelPicker()
                            },
                            shape = RoundedCornerShape(12.dp),
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("voice_menu_pick_model_btn")
                        ) {
                            Icon(Icons.Default.SwapHoriz, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text(
                                text = "TTS Model: $activeTtsModelName",
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }

                    if (lastSavedAssistantMsg != null && onSpeakMessage != null) {
                        if (chatTtsState.isChatPlaybackActive) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Button(
                                    onClick = onTogglePauseResumeSpeech,
                                    shape = RoundedCornerShape(12.dp),
                                    modifier = Modifier
                                        .weight(1f)
                                        .testTag("voice_menu_pause_resume_btn")
                                ) {
                                    Icon(
                                        imageVector = if (chatTtsState.isPaused) Icons.Default.PlayArrow else Icons.Default.Pause,
                                        contentDescription = null,
                                        modifier = Modifier.size(16.dp)
                                    )
                                    Spacer(Modifier.width(6.dp))
                                    Text(if (chatTtsState.isPaused) "Resume" else "Pause")
                                }
                                OutlinedButton(
                                    onClick = onStopSpeech,
                                    shape = RoundedCornerShape(12.dp),
                                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                                    modifier = Modifier
                                        .weight(1f)
                                        .testTag("voice_menu_stop_btn")
                                ) {
                                    Icon(Icons.Default.Stop, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text("Stop")
                                }
                            }
                        } else {
                            Button(
                                onClick = {
                                    showVoiceMenu = false
                                    onSpeakMessage(lastSavedAssistantMsg.id, lastSavedAssistantMsg.content)
                                },
                                shape = RoundedCornerShape(12.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("voice_menu_speak_latest_btn")
                            ) {
                                Icon(Icons.AutoMirrored.Filled.VolumeUp, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(8.dp))
                                Text("Read Latest Reply Aloud")
                            }
                        }
                    }

                    if (onOpenSpeechSettings != null) {
                        OutlinedButton(
                            onClick = {
                                showVoiceMenu = false
                                onOpenSpeechSettings()
                            },
                            shape = RoundedCornerShape(12.dp),
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("voice_menu_speech_settings_btn")
                        ) {
                            Icon(Icons.Default.GraphicEq, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text("AI Speech Settings")
                        }
                    }

                    if (onOpenVoiceStore != null) {
                        OutlinedButton(
                            onClick = {
                                showVoiceMenu = false
                                onOpenVoiceStore()
                            },
                            shape = RoundedCornerShape(12.dp),
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("voice_menu_voice_store_btn")
                        ) {
                            Icon(Icons.Default.Storefront, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text("Browse Voices Store")
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showVoiceMenu = false }) { Text("Close") }
            }
        )
    }
}

