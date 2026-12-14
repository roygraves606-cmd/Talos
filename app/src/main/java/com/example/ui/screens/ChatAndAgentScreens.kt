package com.example.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.togetherWith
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
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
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
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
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
import com.example.agent.AgentRunStatus
import com.example.agent.AgentUiState
import com.example.character.RoleplayCharacterDraft
import com.example.data.local.AgentTaskEntity
import com.example.data.local.ChatMessageEntity
import com.example.data.local.ConversationEntity
import com.example.data.local.DownloadedModelEntity
import com.example.hardware.InferenceBackendCapability
import com.example.hardware.ModelCompatibilityManager
import com.example.inference.InferenceRuntimeState
import com.example.inference.ThinkTagParser
import com.example.ui.ChatUiState
import com.example.ui.components.SectionHeader
import com.example.ui.components.StatusDotPill
import java.io.File

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AiChatScreen(
    chatState: ChatUiState,
    conversations: List<ConversationEntity>,
    messages: List<ChatMessageEntity>,
    downloadedModels: List<DownloadedModelEntity>,
    inferenceState: InferenceRuntimeState,
    activeCharacter: RoleplayCharacterDraft? = null,
    activeConversation: ConversationEntity? = null,
    onCycleAlternateFirstMessage: (Int) -> Unit = {},
    onUpdateUserPersonaName: (String) -> Unit = {},
    onNewConversation: () -> Unit,
    onSelectConversation: (ConversationEntity) -> Unit,
    onLoadModel: (DownloadedModelEntity, InferenceBackendCapability?) -> Unit,
    onUpdateSettings: (String, Double, Double, Int, Int) -> Unit,
    onSendMessage: (String) -> Unit,
    onStopGeneration: () -> Unit,
    onDismissError: () -> Unit,
    onGoToModels: () -> Unit
) {
    val context = LocalContext.current
    var input by remember { mutableStateOf("") }
    var showSamplerDialog by remember { mutableStateOf(false) }
    var showModelSwitcher by remember { mutableStateOf(false) }
    var altGreetingIdx by remember(chatState.activeConversationId) { mutableIntStateOf(0) }
    val listState = rememberLazyListState()

    LaunchedEffect(messages.size, chatState.streamingReply.length, inferenceState.isGenerating, chatState.activeConversationId) {
        val showStreamingItem = inferenceState.isGenerating || chatState.streamingReply.isNotEmpty()
        val total = messages.size + if (showStreamingItem) 1 else 0
        if (total > 0) {
            listState.animateScrollToItem(total - 1)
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
            Surface(
                onClick = { showModelSwitcher = true },
                color = MaterialTheme.colorScheme.surfaceContainer,
                shape = RoundedCornerShape(50),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                modifier = Modifier.weight(1f, fill = false)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp)
                ) {
                    StatusDotPill(
                        label = when {
                            inferenceState.isLoading -> "Loading ${inferenceState.activeModel?.displayName ?: "Model"}…"
                            else -> inferenceState.activeModel?.displayName ?: "No Model Loaded"
                        },
                        active = inferenceState.isReady || inferenceState.isLoading
                    )
                    Icon(
                        Icons.Default.SwapHoriz,
                        contentDescription = "Switch Local Model",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(16.dp)
                    )
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = { showSamplerDialog = true }) {
                    Icon(Icons.Default.Tune, contentDescription = "Inference Settings")
                }
                IconButton(onClick = onNewConversation) {
                    Icon(Icons.Default.Add, contentDescription = "New Conversation")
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
            targetState = messages.isEmpty() && chatState.streamingReply.isEmpty() && !inferenceState.isGenerating,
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
                    items(messages, key = { it.id }) { msg ->
                        val isUser = msg.role == "user"
                        if (isUser) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .animateItem(
                                        fadeInSpec = tween(200),
                                        fadeOutSpec = tween(150),
                                        placementSpec = spring(stiffness = Spring.StiffnessMediumLow)
                                    ),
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
                                    Text(
                                        text = msg.content,
                                        style = MaterialTheme.typography.bodyLarge,
                                        color = MaterialTheme.colorScheme.onSurface,
                                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 11.dp)
                                    )
                                }
                            }
                        } else {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 4.dp)
                                    .animateItem(
                                        fadeInSpec = tween(220),
                                        fadeOutSpec = tween(150),
                                        placementSpec = spring(stiffness = Spring.StiffnessMediumLow)
                                    ),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp)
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
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                    IconButton(
                                        onClick = {
                                            val cb = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                                            cb?.setPrimaryClip(ClipData.newPlainText("Assistant Reply", msg.content))
                                        },
                                        modifier = Modifier.size(32.dp)
                                    ) {
                                        Icon(
                                            Icons.Default.ContentCopy,
                                            contentDescription = "Copy response",
                                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                            modifier = Modifier.size(14.dp)
                                        )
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
                                Text(
                                    text = parsedMsg.visibleText.ifBlank { parsedMsg.thinkingText.orEmpty() },
                                    style = MaterialTheme.typography.bodyLarge,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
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
                                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                            ) {
                                                IconButton(
                                                    onClick = {
                                                        val prev = if (altGreetingIdx <= 0) totalGreetings - 1 else altGreetingIdx - 1
                                                        altGreetingIdx = prev
                                                        onCycleAlternateFirstMessage(prev)
                                                    },
                                                    modifier = Modifier.size(28.dp)
                                                ) {
                                                    Icon(
                                                        Icons.AutoMirrored.Filled.KeyboardArrowLeft,
                                                        contentDescription = "Previous greeting",
                                                        modifier = Modifier.size(16.dp)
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
                                                    },
                                                    modifier = Modifier.size(28.dp)
                                                ) {
                                                    Icon(
                                                        Icons.AutoMirrored.Filled.KeyboardArrowRight,
                                                        contentDescription = "Next greeting",
                                                        modifier = Modifier.size(16.dp)
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }

                    if (inferenceState.isGenerating || chatState.streamingReply.isNotEmpty()) {
                        item(key = "streaming_reply_item") {
                            val parsedStream = ThinkTagParser.parse(chatState.streamingReply)
                            Surface(
                                color = MaterialTheme.colorScheme.surfaceContainer,
                                shape = RoundedCornerShape(16.dp),
                                border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.45f)),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .animateItem(fadeInSpec = tween(200), fadeOutSpec = tween(150))
                                    .animateContentSize(animationSpec = spring(stiffness = Spring.StiffnessMediumLow))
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
                                        CircularProgressIndicator(
                                            modifier = Modifier.size(14.dp),
                                            strokeWidth = 2.dp,
                                            color = MaterialTheme.colorScheme.primary
                                        )
                                        Text(
                                            text = when {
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

        // Dismissible Monochrome Error Banner
        AnimatedVisibility(
            visible = chatState.error != null,
            enter = fadeIn(tween(200)) + expandVertically(tween(200)),
            exit = fadeOut(tween(160)) + shrinkVertically(tween(160))
        ) {
            chatState.error?.let { err ->
                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    shape = RoundedCornerShape(14.dp),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 8.dp)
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
                            maxLines = 3,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        TextButton(onClick = onDismissError) {
                            Text("Dismiss")
                        }
                    }
                }
            }
        }

        // Floating Pill Composer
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
                verticalAlignment = Alignment.Bottom
            ) {
                TextField(
                    value = input,
                    onValueChange = { input = it },
                    placeholder = {
                        Text(
                            "Message local model…",
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    },
                    maxLines = 4,
                    colors = TextFieldDefaults.colors(
                        focusedContainerColor = Color.Transparent,
                        unfocusedContainerColor = Color.Transparent,
                        disabledContainerColor = Color.Transparent,
                        focusedIndicatorColor = Color.Transparent,
                        unfocusedIndicatorColor = Color.Transparent
                    ),
                    modifier = Modifier
                        .weight(1f)
                        .testTag("chat_input")
                )
                Spacer(Modifier.width(4.dp))
                if (inferenceState.isGenerating) {
                    Surface(
                        onClick = onStopGeneration,
                        shape = CircleShape,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier
                            .padding(bottom = 4.dp)
                            .size(44.dp)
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
                    val canSend = inferenceState.isReady && input.isNotBlank()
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
                            .padding(bottom = 4.dp)
                            .size(44.dp)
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
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (activeCharacter != null) {
                        OutlinedTextField(
                            value = userPersona,
                            onValueChange = { userPersona = it },
                            label = { Text("Your Persona Name ({{user}})") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                    OutlinedTextField(
                        value = sysPrompt,
                        onValueChange = { sysPrompt = it },
                        label = { Text("System Prompt") },
                        maxLines = 4,
                        modifier = Modifier.fillMaxWidth()
                    )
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
}

private data class AgentWorkflowPreset(
    val tag: String,
    val title: String,
    val subtitle: String,
    val prompt: String
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AgentModeScreen(
    agentState: AgentUiState,
    recentTasks: List<AgentTaskEntity>,
    downloadedModels: List<DownloadedModelEntity>,
    inferenceState: InferenceRuntimeState,
    onLoadModel: (DownloadedModelEntity, InferenceBackendCapability?) -> Unit,
    onStartAgent: (String) -> Unit,
    onApproveAction: (Boolean) -> Unit,
    onCancelAgent: () -> Unit,
    onClearAgent: () -> Unit,
    onOpenFiles: () -> Unit,
    onGoToModels: () -> Unit
) {
    val context = LocalContext.current
    var taskInput by remember { mutableStateOf("") }
    var showModelPicker by remember { mutableStateOf(false) }

    val presets = remember {
        listOf(
            AgentWorkflowPreset(
                tag = "PDF",
                title = "Device Health Report",
                subtitle = "Inspect RAM, thermal & storage and save a PDF",
                prompt = "Inspect device memory, thermal, and storage via Device MCP and generate a PDF summary"
            ),
            AgentWorkflowPreset(
                tag = "XLSX",
                title = "EMI Loan Workbook",
                subtitle = "Compute monthly totals & export Excel + PDF",
                prompt = "Read workspace EMI Excel, calculate monthly totals, create a PDF report, and save a Gmail draft"
            ),
            AgentWorkflowPreset(
                tag = "PYTHON",
                title = "Compound Interest Calc",
                subtitle = "Run offline Python math & export CSV",
                prompt = "Run a Python script to compute compound interest for 500000 at 9.5% and save CSV"
            ),
            AgentWorkflowPreset(
                tag = "GMAIL",
                title = "Payment Reminder Draft",
                subtitle = "Compose a structured Gmail draft with approval",
                prompt = "Prepare an EMI payment reminder email and save as a Gmail draft for confirmation"
            )
        )
    }

    val isBusy = agentState.status == AgentRunStatus.RUNNING ||
        agentState.status == AgentRunStatus.PREFLIGHT ||
        agentState.status == AgentRunStatus.AWAITING_APPROVAL

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .testTag("agent_mode_screen"),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // Header + Status Pill
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                    Text("Autonomous Agent", style = MaterialTheme.typography.headlineSmall)
                    Text(
                        "Local LLM → Localhost MCP → Verified Result",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                StatusDotPill(
                    label = agentState.status.name.replace('_', ' '),
                    active = isBusy
                )
            }
        }

        // Inline Model Readiness & 1-Tap Load/Switch Card
        item {
            Surface(
                color = MaterialTheme.colorScheme.surfaceContainer,
                shape = RoundedCornerShape(16.dp),
                border = BorderStroke(
                    width = if (inferenceState.isReady) 1.dp else 1.dp,
                    color = if (inferenceState.isReady) MaterialTheme.colorScheme.primary.copy(alpha = 0.5f) else MaterialTheme.colorScheme.outline
                ),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f).padding(end = 10.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            text = when {
                                inferenceState.isLoading -> "Loading ${inferenceState.activeModel?.displayName ?: "Model"}…"
                                inferenceState.isReady -> "Ready · ${inferenceState.activeModel?.displayName ?: "Local Model"}"
                                downloadedModels.isNotEmpty() -> "Auto-load ready (${downloadedModels.first().displayName})"
                                else -> "No local .litertlm model downloaded"
                            },
                            style = MaterialTheme.typography.titleSmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = when {
                                inferenceState.isReady -> inferenceState.activeBackend?.label ?: "Local Runtime"
                                downloadedModels.isNotEmpty() -> "Tap Run Agent to auto-load, or pick a model."
                                else -> "Download a compatible model to run Agent workflows."
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    when {
                        downloadedModels.isEmpty() -> {
                            OutlinedButton(
                                onClick = onGoToModels,
                                shape = RoundedCornerShape(10.dp),
                                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
                            ) { Text("Models") }
                        }
                        inferenceState.isLoading -> {
                            CircularProgressIndicator(
                                modifier = Modifier.size(20.dp),
                                strokeWidth = 2.dp,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                        else -> {
                            OutlinedButton(
                                onClick = { showModelPicker = true },
                                enabled = !isBusy,
                                shape = RoundedCornerShape(10.dp),
                                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
                            ) {
                                Icon(Icons.Default.SwapHoriz, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(6.dp))
                                Text(if (inferenceState.isReady) "Switch" else "Load")
                            }
                        }
                    }
                }
            }
        }

        // Quick Workflow Preset Cards
        item {
            SectionHeader("Quick Workflows")
            LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                items(presets, key = { it.title }) { preset ->
                    Surface(
                        onClick = { taskInput = preset.prompt },
                        color = MaterialTheme.colorScheme.surfaceContainer,
                        shape = RoundedCornerShape(16.dp),
                        border = BorderStroke(
                            1.dp,
                            if (taskInput == preset.prompt) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline
                        ),
                        modifier = Modifier.width(210.dp)
                    ) {
                        Column(
                            modifier = Modifier.padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Surface(
                                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                                shape = RoundedCornerShape(6.dp),
                                border = BorderStroke(0.5.dp, MaterialTheme.colorScheme.outline)
                            ) {
                                Text(
                                    text = preset.tag,
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.SemiBold,
                                    modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp)
                                )
                            }
                            Text(
                                text = preset.title,
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = preset.subtitle,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }
        }

        // Task Input & Action Row
        item {
            Surface(
                color = MaterialTheme.colorScheme.surfaceContainer,
                shape = RoundedCornerShape(18.dp),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(
                        value = taskInput,
                        onValueChange = { taskInput = it },
                        label = { Text("What should the agent do?") },
                        placeholder = { Text("e.g. Summarize workspace files into a PDF report…") },
                        minLines = 2,
                        maxLines = 5,
                        trailingIcon = if (taskInput.isNotEmpty() && !isBusy) {
                            {
                                IconButton(onClick = { taskInput = "" }) {
                                    Icon(Icons.Default.Close, contentDescription = "Clear prompt")
                                }
                            }
                        } else null,
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("agent_task_input")
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Button(
                            onClick = { onStartAgent(taskInput) },
                            enabled = taskInput.isNotBlank() && !isBusy && (inferenceState.isReady || downloadedModels.isNotEmpty()),
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier
                                .weight(1f)
                                .testTag("agent_start_btn")
                        ) {
                            Icon(Icons.Default.PlayArrow, null, Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(if (isBusy) "Running…" else "Run Agent")
                        }
                        if (isBusy) {
                            OutlinedButton(
                                onClick = onCancelAgent,
                                shape = RoundedCornerShape(12.dp),
                                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                                modifier = Modifier.testTag("agent_stop_btn")
                            ) {
                                Icon(Icons.Default.Stop, null, Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("Stop")
                            }
                        } else if (agentState.status != AgentRunStatus.IDLE) {
                            OutlinedButton(
                                onClick = onClearAgent,
                                shape = RoundedCornerShape(12.dp),
                                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
                            ) {
                                Text("Clear")
                            }
                        }
                    }

                    AnimatedVisibility(visible = isBusy) {
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            LinearProgressIndicator(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(2.dp)
                                    .clip(RoundedCornerShape(1.dp)),
                                color = MaterialTheme.colorScheme.primary,
                                trackColor = MaterialTheme.colorScheme.surfaceContainerHighest
                            )
                            Text(
                                text = agentState.activeTool?.let { "Executing MCP tool: $it" }
                                    ?: agentState.steps.lastOrNull()?.title
                                    ?: "Preparing workstation agent…",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }
        }

        // Explicit Permission Confirmation Card (Email Send, File Delete, Python Execution)
        agentState.pendingApproval?.let { approval ->
            item {
                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    shape = RoundedCornerShape(18.dp),
                    border = BorderStroke(1.5.dp, MaterialTheme.colorScheme.primary),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("agent_approval_card")
                ) {
                    Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text(
                            "Approval Required · ${approval.toolName}",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(approval.prompt, style = MaterialTheme.typography.bodyMedium)
                        if (approval.arguments.isNotEmpty()) {
                            Surface(
                                color = MaterialTheme.colorScheme.surfaceContainer,
                                shape = RoundedCornerShape(10.dp),
                                border = BorderStroke(0.5.dp, MaterialTheme.colorScheme.outline),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    approval.arguments.entries.take(5).forEach { (k, v) ->
                                        Text(
                                            text = "$k: ${v.take(160)}",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                }
                            }
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            Button(
                                onClick = { onApproveAction(true) },
                                shape = RoundedCornerShape(12.dp),
                                modifier = Modifier.weight(1f).testTag("agent_approve_btn")
                            ) {
                                Icon(Icons.Default.Check, null, Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("Approve")
                            }
                            OutlinedButton(
                                onClick = { onApproveAction(false) },
                                shape = RoundedCornerShape(12.dp),
                                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                                modifier = Modifier.weight(1f).testTag("agent_deny_btn")
                            ) {
                                Icon(Icons.Default.Close, null, Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("Deny")
                            }
                        }
                    }
                }
            }
        }

        // Final Result Card + Created Files Shortcuts
        agentState.finalOutput?.let { out ->
            item {
                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    shape = RoundedCornerShape(16.dp),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.55f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                "Final Result",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.primary
                            )
                            IconButton(
                                onClick = {
                                    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                    cm.setPrimaryClip(ClipData.newPlainText("Agent Result", out))
                                },
                                modifier = Modifier.size(32.dp)
                            ) {
                                Icon(
                                    Icons.Default.ContentCopy,
                                    contentDescription = "Copy Final Result",
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(16.dp)
                                )
                            }
                        }
                        Text(out, style = MaterialTheme.typography.bodyMedium)
                        if (agentState.createdFiles.isNotEmpty()) {
                            HorizontalDivider(thickness = 0.5.dp, color = MaterialTheme.colorScheme.outline)
                            Text(
                                "Created / Updated Workspace Files",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                agentState.createdFiles.forEach { filePath ->
                                    AssistChip(
                                        onClick = onOpenFiles,
                                        label = { Text(filePath, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                                    )
                                }
                            }
                            OutlinedButton(
                                onClick = onOpenFiles,
                                shape = RoundedCornerShape(10.dp),
                                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
                            ) {
                                Text("Open Files Tab")
                            }
                        }
                    }
                }
            }
        }

        agentState.errorMessage?.let { err ->
            item {
                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    shape = RoundedCornerShape(16.dp),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        err,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.padding(14.dp)
                    )
                }
            }
        }

        if (agentState.steps.isNotEmpty()) {
            item { SectionHeader("Execution Timeline") }
            items(agentState.steps, key = { it.index }) { step ->
                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    shape = RoundedCornerShape(14.dp),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                    modifier = Modifier
                        .fillMaxWidth()
                        .animateItem(fadeInSpec = tween(200), fadeOutSpec = tween(150))
                ) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                "${step.index}. ${step.title}",
                                style = MaterialTheme.typography.titleSmall,
                                modifier = Modifier.weight(1f)
                            )
                            StatusDotPill(
                                label = step.status.uppercase(),
                                active = step.status == "done" || step.status == "running"
                            )
                        }
                        step.toolInput?.let {
                            Text("Args: $it", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        step.toolOutput?.let {
                            HorizontalDivider(thickness = 0.5.dp, color = MaterialTheme.colorScheme.outline)
                            Text("Output: $it", style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            }
        }

        if (recentTasks.isNotEmpty()) {
            item { SectionHeader("Recent Workflows (Tap to Reuse)") }
            items(recentTasks.take(6), key = { it.id }) { t ->
                Surface(
                    onClick = { if (!isBusy) taskInput = t.prompt },
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    shape = RoundedCornerShape(14.dp),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                    modifier = Modifier
                        .fillMaxWidth()
                        .animateItem(fadeInSpec = tween(200), fadeOutSpec = tween(150))
                ) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                t.prompt,
                                style = MaterialTheme.typography.titleSmall,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f).padding(end = 8.dp)
                            )
                            StatusDotPill(label = t.status, active = t.status == "COMPLETED")
                        }
                        t.resultSummary?.let {
                            Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 3, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
        }
    }

    if (showModelPicker) {
        AlertDialog(
            onDismissRequest = { showModelPicker = false },
            title = { Text("Select Agent Model") },
            text = {
                if (downloadedModels.isEmpty()) {
                    Text("No downloaded .litertlm models yet.")
                } else {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        downloadedModels.forEach { m ->
                            val isCurrent = inferenceState.activeModel?.repoId == m.repoId && inferenceState.isReady
                            Surface(
                                onClick = {
                                    onLoadModel(m, InferenceBackendCapability.CPU)
                                    showModelPicker = false
                                },
                                color = if (isCurrent) MaterialTheme.colorScheme.surfaceContainerHigh else MaterialTheme.colorScheme.surfaceContainer,
                                shape = RoundedCornerShape(12.dp),
                                border = BorderStroke(1.dp, if (isCurrent) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline),
                                modifier = Modifier.fillMaxWidth()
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
                TextButton(onClick = { showModelPicker = false }) { Text("Close") }
            }
        )
    }
}
