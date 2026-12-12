package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.agent.AgentRunStatus
import com.example.agent.AgentUiState
import com.example.data.local.AgentTaskEntity
import com.example.data.local.ChatMessageEntity
import com.example.data.local.ConversationEntity
import com.example.data.local.DownloadedModelEntity
import com.example.hardware.InferenceBackendCapability
import com.example.inference.InferenceRuntimeState
import com.example.ui.ChatUiState
import com.example.ui.components.SectionHeader
import com.example.ui.components.StatusDotPill
import com.example.ui.theme.AmberCaution
import com.example.ui.theme.CrimsonAlert
import com.example.ui.theme.EmeraldMint

@Composable
fun AiChatScreen(
    chatState: ChatUiState,
    conversations: List<ConversationEntity>,
    messages: List<ChatMessageEntity>,
    downloadedModels: List<DownloadedModelEntity>,
    inferenceState: InferenceRuntimeState,
    onNewConversation: () -> Unit,
    onSelectConversation: (ConversationEntity) -> Unit,
    onLoadModel: (DownloadedModelEntity, InferenceBackendCapability?) -> Unit,
    onUpdateSettings: (String, Double, Double, Int, Int) -> Unit,
    onSendMessage: (String) -> Unit,
    onStopGeneration: () -> Unit,
    onGoToModels: () -> Unit
) {
    var input by remember { mutableStateOf("") }
    var showSamplerDialog by remember { mutableStateOf(false) }
    var showModelSwitcher by remember { mutableStateOf(false) }
    val listState = rememberLazyListState()

    LaunchedEffect(messages.size, chatState.streamingReply.length) {
        val total = messages.size + if (chatState.streamingReply.isNotEmpty()) 1 else 0
        if (total > 0) {
            listState.animateScrollToItem(total - 1)
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(12.dp)
            .testTag("ai_chat_screen")
    ) {
        // Top model & conversation bar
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
                StatusDotPill(
                    label = inferenceState.activeModel?.displayName ?: "No Model Loaded",
                    active = inferenceState.isReady
                )
                IconButton(onClick = { showModelSwitcher = true }) {
                    Icon(Icons.Default.SwapHoriz, contentDescription = "Switch Local Model")
                }
            }
            Row {
                IconButton(onClick = { showSamplerDialog = true }) {
                    Icon(Icons.Default.Settings, contentDescription = "Inference Settings")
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
                modifier = Modifier.padding(vertical = 4.dp)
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

        if (!inferenceState.isReady) {
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
                modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp)
            ) {
                Row(
                    modifier = Modifier.padding(12.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        "Load a downloaded .litertlm model to chat 100% offline.",
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.weight(1f)
                    )
                    Spacer(Modifier.width(8.dp))
                    OutlinedButton(onClick = if (downloadedModels.isEmpty()) onGoToModels else { { showModelSwitcher = true } }) {
                        Text(if (downloadedModels.isEmpty()) "Get Model" else "Load")
                    }
                }
            }
        }

        LazyColumn(
            state = listState,
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
            contentPadding = PaddingValues(vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            items(messages, key = { it.id }) { msg ->
                val isUser = msg.role == "user"
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = if (isUser) Arrangement.End else Arrangement.Start
                ) {
                    Surface(
                        color = if (isUser) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainer,
                        shape = MaterialTheme.shapes.medium,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.3f)),
                        modifier = Modifier.fillMaxWidth(0.88f)
                    ) {
                        Column(modifier = Modifier.padding(12.dp)) {
                            Text(
                                text = if (isUser) "You" else (inferenceState.activeModel?.displayName ?: "LocalMind"),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary
                            )
                            Spacer(Modifier.height(4.dp))
                            Text(msg.content, style = MaterialTheme.typography.bodyMedium)
                            if (!isUser && msg.inferenceMs > 0L) {
                                Spacer(Modifier.height(4.dp))
                                Text(
                                    "${msg.tokenCount} words · ${msg.inferenceMs} ms",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }
            }

            if (chatState.streamingReply.isNotEmpty()) {
                item {
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceContainer,
                        shape = MaterialTheme.shapes.medium,
                        border = BorderStroke(1.dp, EmeraldMint.copy(alpha = 0.5f)),
                        modifier = Modifier.fillMaxWidth(0.88f)
                    ) {
                        Column(modifier = Modifier.padding(12.dp)) {
                            Text("Streaming locally...", style = MaterialTheme.typography.labelSmall, color = EmeraldMint)
                            Spacer(Modifier.height(4.dp))
                            Text(chatState.streamingReply, style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                }
            }
        }

        chatState.error?.let { err ->
            Text(err, color = CrimsonAlert, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(vertical = 4.dp))
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            OutlinedTextField(
                value = input,
                onValueChange = { input = it },
                placeholder = { Text("Ask your offline model...") },
                maxLines = 4,
                modifier = Modifier
                    .weight(1f)
                    .testTag("chat_input")
            )
            if (inferenceState.isGenerating) {
                Button(
                    onClick = onStopGeneration,
                    colors = ButtonDefaults.buttonColors(containerColor = CrimsonAlert),
                    modifier = Modifier.testTag("chat_stop_btn")
                ) {
                    Icon(Icons.Default.Stop, contentDescription = "Stop Generation")
                }
            } else {
                Button(
                    onClick = {
                        val txt = input
                        input = ""
                        onSendMessage(txt)
                    },
                    enabled = inferenceState.isReady && input.isNotBlank(),
                    modifier = Modifier.testTag("chat_send_btn")
                ) {
                    Icon(Icons.AutoMirrored.Filled.Send, contentDescription = "Send Message")
                }
            }
        }
    }

    if (showSamplerDialog) {
        var sysPrompt by remember { mutableStateOf(chatState.systemPrompt) }
        var temp by remember { mutableDoubleStateOf(chatState.temperature) }
        var topP by remember { mutableDoubleStateOf(chatState.topP) }
        var topK by remember { mutableIntStateOf(chatState.topK) }
        var ctx by remember { mutableIntStateOf(chatState.contextLength) }

        AlertDialog(
            onDismissRequest = { showSamplerDialog = false },
            title = { Text("LiteRT-LM Inference Controls") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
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
                    Text("Target Context Window: $ctx tokens", style = MaterialTheme.typography.labelMedium)
                    Slider(value = ctx.toFloat(), onValueChange = { ctx = (it.toInt() / 512) * 512 }, valueRange = 1024f..8192f)
                }
            },
            confirmButton = {
                Button(onClick = {
                    onUpdateSettings(sysPrompt, temp, topP, topK, ctx)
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
                    Text("No downloaded .litertlm models yet. Download one in Models.")
                } else {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        downloadedModels.forEach { m ->
                            OutlinedButton(
                                onClick = {
                                    onLoadModel(m, null)
                                    showModelSwitcher = false
                                },
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text("${m.displayName} (${m.parameterBillions}B · ${m.quantization})")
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

@Composable
fun AgentModeScreen(
    agentState: AgentUiState,
    recentTasks: List<AgentTaskEntity>,
    isModelReady: Boolean,
    onStartAgent: (String) -> Unit,
    onApproveAction: (Boolean) -> Unit,
    onCancelAgent: () -> Unit,
    onGoToModels: () -> Unit
) {
    var taskInput by remember { mutableStateOf("") }
    val presets = listOf(
        "Read workspace EMI Excel, calculate monthly totals, create a PDF report, and save a Gmail draft",
        "Inspect device memory, thermal, and storage via Device MCP and generate a PDF summary",
        "Run a Python script to compute compound interest for 500000 at 9.5% and save CSV",
        "Prepare an EMI payment reminder email and save as a Gmail draft for confirmation"
    )

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .testTag("agent_mode_screen"),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column {
                    Text("Autonomous Agent Mode", style = MaterialTheme.typography.headlineSmall)
                    Text(
                        "Local LLM → Localhost MCP Client → Tool Execution → Final Verified Result",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                StatusDotPill(
                    label = agentState.status.name,
                    active = agentState.status == AgentRunStatus.RUNNING || agentState.status == AgentRunStatus.PREFLIGHT
                )
            }
        }

        if (!isModelReady) {
            item {
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
                    border = BorderStroke(1.dp, AmberCaution.copy(alpha = 0.5f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(12.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            "Load a compatible .litertlm model in Models before starting Agent reasoning.",
                            style = MaterialTheme.typography.bodySmall,
                            color = AmberCaution,
                            modifier = Modifier.weight(1f)
                        )
                        Spacer(Modifier.width(8.dp))
                        OutlinedButton(onClick = onGoToModels) { Text("Models") }
                    }
                }
            }
        }

        item {
            OutlinedTextField(
                value = taskInput,
                onValueChange = { taskInput = it },
                label = { Text("Describe multi-step workflow...") },
                minLines = 2,
                maxLines = 4,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("agent_task_input")
            )
            Spacer(Modifier.height(8.dp))
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(presets) { p ->
                    AssistChip(
                        onClick = { taskInput = p },
                        label = { Text(p.take(42) + "...", maxLines = 1) }
                    )
                }
            }
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Button(
                    onClick = { onStartAgent(taskInput) },
                    enabled = taskInput.isNotBlank() &&
                        agentState.status != AgentRunStatus.RUNNING &&
                        agentState.status != AgentRunStatus.PREFLIGHT,
                    modifier = Modifier.testTag("agent_start_btn")
                ) {
                    Icon(Icons.Default.PlayArrow, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Run Agent")
                }
                if (agentState.status == AgentRunStatus.RUNNING ||
                    agentState.status == AgentRunStatus.PREFLIGHT ||
                    agentState.status == AgentRunStatus.AWAITING_APPROVAL
                ) {
                    Button(
                        onClick = onCancelAgent,
                        colors = ButtonDefaults.buttonColors(containerColor = CrimsonAlert),
                        modifier = Modifier.testTag("agent_stop_btn")
                    ) {
                        Icon(Icons.Default.Stop, null, Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Stop")
                    }
                }
            }
        }

        // Explicit Permission Confirmation Card (Email Send, File Delete, Python Execution)
        agentState.pendingApproval?.let { approval ->
            item {
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.tertiaryContainer),
                    border = BorderStroke(1.5.dp, AmberCaution),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("agent_approval_card")
                ) {
                    Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text(
                            "Permission Required · ${approval.toolName}",
                            style = MaterialTheme.typography.titleMedium,
                            color = AmberCaution
                        )
                        Text(approval.prompt, style = MaterialTheme.typography.bodyMedium)
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            Button(
                                onClick = { onApproveAction(true) },
                                modifier = Modifier.testTag("agent_approve_btn")
                            ) {
                                Icon(Icons.Default.Check, null, Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("Approve")
                            }
                            OutlinedButton(
                                onClick = { onApproveAction(false) },
                                modifier = Modifier.testTag("agent_deny_btn")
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

        agentState.activeTool?.let { tool ->
            item {
                StatusDotPill(label = "Active Tool: $tool", active = true)
            }
        }

        agentState.finalOutput?.let { out ->
            item {
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text("Final Result", style = MaterialTheme.typography.titleSmall, color = EmeraldMint)
                        Text(out, style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }
        }

        agentState.errorMessage?.let { err ->
            item {
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(err, style = MaterialTheme.typography.bodySmall, color = CrimsonAlert, modifier = Modifier.padding(14.dp))
                }
            }
        }

        if (agentState.steps.isNotEmpty()) {
            item { SectionHeader("Execution Timeline") }
            items(agentState.steps, key = { it.index }) { step ->
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text("${step.index}. ${step.title}", style = MaterialTheme.typography.titleSmall)
                            Text(
                                step.status.uppercase(),
                                style = MaterialTheme.typography.labelSmall,
                                color = when (step.status) {
                                    "done" -> EmeraldMint
                                    "error" -> CrimsonAlert
                                    "awaiting_approval" -> AmberCaution
                                    else -> MaterialTheme.colorScheme.primary
                                }
                            )
                        }
                        step.toolInput?.let {
                            Text("Args: $it", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        step.toolOutput?.let {
                            Text("Output: $it", style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            }
        }

        if (recentTasks.isNotEmpty()) {
            item { SectionHeader("Task History") }
            items(recentTasks.take(6), key = { it.id }) { t ->
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text("${t.status} · ${t.prompt}", style = MaterialTheme.typography.titleSmall, maxLines = 2)
                        t.resultSummary?.let {
                            Text(it, style = MaterialTheme.typography.bodySmall, maxLines = 3, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
        }
    }
}
