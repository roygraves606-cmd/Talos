package com.example.agent

import android.content.Context
import com.example.data.local.AgentTaskDao
import com.example.data.local.AgentTaskEntity
import com.example.data.local.PreferencesRepository
import com.example.hardware.CompatibilityTier
import com.example.hardware.DeviceHardwareDetector
import com.example.hardware.ModelCompatibilityManager
import com.example.hardware.ModelSpecForCompatibility
import com.example.hardware.RuntimeFormatSupport
import com.example.inference.LiteRtLmInferenceEngine
import com.example.mcp.LocalMcpServerManager
import com.example.mcp.McpToolDescriptor
import com.example.service.LocalInferenceService
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.json.JSONObject
import java.io.File
import java.util.UUID

enum class AgentRunStatus {
    IDLE,
    PREFLIGHT,
    RUNNING,
    AWAITING_APPROVAL,
    COMPLETED,
    FAILED,
    CANCELLED
}

@Serializable
data class AgentExecutionStep(
    val index: Int,
    val title: String,
    val toolName: String? = null,
    val toolInput: String? = null,
    val toolOutput: String? = null,
    val status: String // "running", "done", "error", "awaiting_approval"
)

data class PendingToolApproval(
    val toolName: String,
    val arguments: Map<String, String>,
    val prompt: String
)

data class AgentUiState(
    val taskId: String? = null,
    val prompt: String = "",
    val status: AgentRunStatus = AgentRunStatus.IDLE,
    val activeTool: String? = null,
    val steps: List<AgentExecutionStep> = emptyList(),
    val logs: List<String> = emptyList(),
    val pendingApproval: PendingToolApproval? = null,
    val finalOutput: String? = null,
    val errorMessage: String? = null
)

class AgentOrchestrator(
    private val context: Context,
    private val hardwareDetector: DeviceHardwareDetector,
    private val compatibilityManager: ModelCompatibilityManager,
    private val inferenceEngine: LiteRtLmInferenceEngine,
    private val mcpManager: LocalMcpServerManager,
    private val prefsRepo: PreferencesRepository,
    private val agentTaskDao: AgentTaskDao,
    private val modelsDir: File
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val json = Json { ignoreUnknownKeys = true }

    private val _state = MutableStateFlow(AgentUiState())
    val state: StateFlow<AgentUiState> = _state.asStateFlow()

    val recentTasksFlow: Flow<List<AgentTaskEntity>> = agentTaskDao.observeRecent()

    private var activeJob: Job? = null
    private var approvalDeferred: CompletableDeferred<Boolean>? = null

    fun startAgentTask(userPrompt: String) {
        val trimmed = userPrompt.trim()
        if (trimmed.isEmpty()) return
        activeJob?.cancel()

        val taskId = UUID.randomUUID().toString()
        _state.value = AgentUiState(
            taskId = taskId,
            prompt = trimmed,
            status = AgentRunStatus.PREFLIGHT,
            logs = listOf("Initialized task $taskId")
        )

        activeJob = scope.launch {
            LocalInferenceService.start(context, "LocalMind Agent", "Running pre-flight checks...")
            try {
                runAgentLoop(taskId, trimmed)
            } finally {
                LocalInferenceService.stop(context)
            }
        }
    }

    fun resolveApproval(approved: Boolean) {
        approvalDeferred?.complete(approved)
    }

    fun cancelCurrentTask() {
        approvalDeferred?.complete(false)
        inferenceEngine.stopGeneration()
        activeJob?.cancel()
        _state.update {
            it.copy(
                status = AgentRunStatus.CANCELLED,
                activeTool = null,
                pendingApproval = null,
                logs = it.logs + "Task cancelled by user."
            )
        }
        persistCurrentTask()
    }

    private suspend fun runAgentLoop(taskId: String, userPrompt: String) {
        // 1-4. Pre-flight: Device hardware, physical RAM, storage, active model compatibility
        addStep(1, "Hardware & Memory Pre-flight", status = "running")
        val hw = hardwareDetector.collectSnapshot(modelsDir)
        addLog("Hardware: ${hw.deviceName} | Free RAM: ${ModelCompatibilityManager.formatBytes(hw.availablePhysicalRamBytes)} | Free Storage: ${ModelCompatibilityManager.formatBytes(hw.freeStorageBytes)}")

        val activeModel = inferenceEngine.state.value.activeModel
        if (activeModel == null || !inferenceEngine.state.value.isReady) {
            val msg = "No local LiteRT-LM model is currently loaded. Go to Models, download and load a compatible .litertlm model, then run Agent Mode."
            updateLastStep("error", output = msg)
            _state.update {
                it.copy(status = AgentRunStatus.FAILED, errorMessage = msg, logs = it.logs + msg)
            }
            persistCurrentTask()
            return
        }

        val prefs = prefsRepo.preferencesFlow.first()
        val compat = compatibilityManager.evaluate(
            model = ModelSpecForCompatibility(
                modelId = activeModel.repoId,
                displayName = activeModel.displayName,
                architecture = activeModel.architecture,
                parameterBillions = activeModel.parameterBillions,
                quantization = activeModel.quantization,
                weightSizeBytes = activeModel.fileSizeBytes,
                contextLength = prefs.defaultContextLength,
                runtimeFormat = RuntimeFormatSupport.LITERT_LM,
                primaryArtifactName = activeModel.fileName,
                requiresConversion = false,
                supportsGpuBackend = activeModel.supportsGpu
            ),
            hardware = hw,
            targetContextLength = prefs.defaultContextLength,
            alreadyDownloaded = true
        )
        if (compat.tier == CompatibilityTier.RED) {
            val msg = "Pre-flight blocked: ${compat.reasons.joinToString(" ")}"
            updateLastStep("error", output = msg)
            _state.update { it.copy(status = AgentRunStatus.FAILED, errorMessage = msg) }
            persistCurrentTask()
            return
        }
        updateLastStep("done", output = "RAM OK (${ModelCompatibilityManager.formatBytes(hw.availablePhysicalRamBytes)}), Model: ${activeModel.displayName}")

        // 5-7. Start ONLY required local MCP servers, verify health, register tools
        val requiredServers = inferRequiredServers(userPrompt, prefs.offlineMode)
        addStep(2, "Start Required Local MCP Servers", status = "running", input = requiredServers.joinToString())
        val serverStartRes = mcpManager.startRequiredServers(requiredServers)
        if (serverStartRes.isFailure) {
            val err = serverStartRes.exceptionOrNull()?.message ?: "Failed to start local MCP servers."
            updateLastStep("error", output = err)
            _state.update { it.copy(status = AgentRunStatus.FAILED, errorMessage = err, logs = it.logs + err) }
            persistCurrentTask()
            return
        }
        val registeredTools = serverStartRes.getOrThrow()
        updateLastStep("done", output = "Healthy on 127.0.0.1: ${requiredServers.joinToString()} (${registeredTools.size} tools)")
        addLog("Registered ${registeredTools.size} local MCP tools.")

        // 8. Autonomous Tool-Calling Loop
        _state.update { it.copy(status = AgentRunStatus.RUNNING) }
        val maxIterations = prefs.maxAgentIterations.coerceIn(2, 20)
        val systemPrompt = buildAgentSystemPrompt(registeredTools)
        val transcript = StringBuilder("User Request: $userPrompt\n")

        var stepNum = 3
        for (iter in 1..maxIterations) {
            LocalInferenceService.start(context, "LocalMind Agent", "Step $iter/$maxIterations reasoning...")
            addStep(stepNum, "Local LLM Planning (Iteration $iter)", status = "running")
            val llmRes = inferenceEngine.generateBlockingForAgent(
                prompt = transcript.toString() + "\nRespond with ONLY one valid JSON object: either {\"tool\":\"<name>\",\"arguments\":{...}} or {\"final\":\"<summary>\"}.",
                systemInstruction = systemPrompt,
                temperature = 0.2,
                topP = prefs.defaultTopP,
                topK = prefs.defaultTopK
            )

            if (llmRes.isFailure) {
                val err = llmRes.exceptionOrNull()?.message ?: "Local inference failed."
                updateLastStep("error", output = err)
                _state.update { it.copy(status = AgentRunStatus.FAILED, errorMessage = err, logs = it.logs + err) }
                persistCurrentTask()
                return
            }

            val rawReply = llmRes.getOrThrow().trim()
            addLog("LLM output (iter $iter): ${rawReply.take(300)}")

            val parsed = parseAgentAction(rawReply)
            if (parsed is AgentDecision.FinalAnswer) {
                updateLastStep("done", output = "Final answer synthesized.")
                _state.update {
                    it.copy(
                        status = AgentRunStatus.COMPLETED,
                        activeTool = null,
                        finalOutput = parsed.text
                    )
                }
                persistCurrentTask()
                return
            }

            if (parsed is AgentDecision.Malformed) {
                // Retry once with explicit schema correction hint
                updateLastStep("error", output = "Malformed tool call; requesting JSON retry.")
                transcript.append("\nSystem: Previous response was not valid tool JSON. Emit ONLY {\"tool\":\"...\",\"arguments\":{...}} or {\"final\":\"...\"}.\n")
                stepNum++
                continue
            }

            val call = parsed as AgentDecision.ToolCall
            updateLastStep("done", toolName = call.tool, input = call.arguments.toString(), output = "Selected ${call.tool}")
            stepNum++

            _state.update { it.copy(activeTool = call.tool) }
            LocalInferenceService.start(context, "LocalMind Agent", "Executing ${call.tool}...")
            addStep(stepNum, "MCP Tool: ${call.tool}", toolName = call.tool, input = call.arguments.toString(), status = "running")

            var result = mcpManager.callToolViaLoopbackMcp(call.tool, call.arguments, confirmed = false)

            // Handle explicit user confirmation (delete, Python run, Gmail send)
            if (result.requiresConfirmationPrompt != null) {
                val deferred = CompletableDeferred<Boolean>()
                approvalDeferred = deferred
                _state.update {
                    it.copy(
                        status = AgentRunStatus.AWAITING_APPROVAL,
                        pendingApproval = PendingToolApproval(
                            toolName = call.tool,
                            arguments = call.arguments,
                            prompt = result.requiresConfirmationPrompt
                        )
                    )
                }
                updateLastStep("awaiting_approval", output = result.requiresConfirmationPrompt)
                val approved = deferred.await()
                approvalDeferred = null
                _state.update { it.copy(status = AgentRunStatus.RUNNING, pendingApproval = null) }

                result = if (approved) {
                    mcpManager.callToolViaLoopbackMcp(call.tool, call.arguments, confirmed = true)
                } else {
                    com.example.mcp.McpToolCallResult(false, "User denied permission for ${call.tool}.", isError = true)
                }
            }

            // Retry once on transient failure
            if (result.isError && result.output.contains("timeout", ignoreCase = true)) {
                addLog("Retrying ${call.tool} after transient error...")
                result = mcpManager.callToolViaLoopbackMcp(call.tool, call.arguments, confirmed = false)
            }

            updateLastStep(if (result.isError) "error" else "done", output = result.output)
            addLog("Tool ${call.tool} -> ${result.output.take(260)}")
            transcript.append("\nTool Called: ${call.tool}(${call.arguments})\nTool Result (success=${result.success}): ${result.output}\n")
            stepNum++
            persistCurrentTask()
        }

        val limitMsg = "Reached maximum iteration limit ($maxIterations). Review intermediate tool outputs in execution log."
        _state.update {
            it.copy(
                status = AgentRunStatus.COMPLETED,
                activeTool = null,
                finalOutput = limitMsg
            )
        }
        persistCurrentTask()
    }

    private fun inferRequiredServers(prompt: String, offlineMode: Boolean): Set<String> {
        val lower = prompt.lowercase()
        val set = mutableSetOf("filesystem_mcp", "device_mcp")
        if (lower.contains("excel") || lower.contains("xlsx") || lower.contains("csv") || lower.contains("emi") || lower.contains("sheet")) {
            set += "excel_mcp"
        }
        if (lower.contains("pdf") || lower.contains("report") || lower.contains("invoice") || lower.contains("merge")) {
            set += "pdf_mcp"
        }
        if (lower.contains("word") || lower.contains("docx") || lower.contains("letter")) {
            set += "word_mcp"
        }
        if (lower.contains("powerpoint") || lower.contains("pptx") || lower.contains("slide") || lower.contains("presentation")) {
            set += "powerpoint_mcp"
        }
        if (lower.contains("python") || lower.contains("code") || lower.contains("script") || lower.contains("calculate")) {
            set += "code_mcp"
        }
        if (lower.contains("search") || lower.contains("find") || lower.contains("model")) {
            set += "search_mcp"
        }
        if (!offlineMode && (lower.contains("email") || lower.contains("gmail") || lower.contains("draft") || lower.contains("mail"))) {
            set += "gmail_mcp"
        }
        return set
    }

    private fun buildAgentSystemPrompt(tools: List<McpToolDescriptor>): String = buildString {
        appendLine("You are an autonomous local Android workstation agent.")
        appendLine("You MUST execute tasks step-by-step using ONLY the registered local MCP tools below.")
        appendLine("Available Tools:")
        tools.forEach { t ->
            val params = t.parameters.joinToString(", ") { "${it.name}:${it.type}" }
            appendLine("- ${t.name}($params): ${t.description}")
        }
        appendLine()
        appendLine("Rules:")
        appendLine("1. Never fabricate numeric calculations or file contents; use excel/pdf/code tools.")
        appendLine("2. For emails, always use gmail_create_draft first; never call gmail_send_email unless explicitly asked to send after preview.")
        appendLine("3. Respond ONLY with a single JSON object:")
        appendLine("   Tool call: {\"tool\":\"tool_name\",\"arguments\":{\"param\":\"value\"}}")
        appendLine("   Finish:    {\"final\":\"concise summary of verified results and created file paths\"}")
    }

    private sealed interface AgentDecision {
        data class ToolCall(val tool: String, val arguments: Map<String, String>) : AgentDecision
        data class FinalAnswer(val text: String) : AgentDecision
        data object Malformed : AgentDecision
    }

    private fun parseAgentAction(raw: String): AgentDecision {
        val jsonStart = raw.indexOf('{')
        val jsonEnd = raw.lastIndexOf('}')
        if (jsonStart < 0 || jsonEnd <= jsonStart) {
            return if (raw.length > 15) AgentDecision.FinalAnswer(raw) else AgentDecision.Malformed
        }
        return try {
            val obj = JSONObject(raw.substring(jsonStart, jsonEnd + 1))
            if (obj.has("final")) {
                return AgentDecision.FinalAnswer(obj.getString("final"))
            }
            if (obj.has("tool")) {
                val tool = obj.getString("tool")
                val argsObj = obj.optJSONObject("arguments") ?: JSONObject()
                val map = mutableMapOf<String, String>()
                for (k in argsObj.keys()) {
                    map[k] = argsObj.get(k).toString()
                }
                return AgentDecision.ToolCall(tool, map)
            }
            AgentDecision.Malformed
        } catch (_: Exception) {
            AgentDecision.Malformed
        }
    }

    private fun addStep(
        index: Int,
        title: String,
        toolName: String? = null,
        input: String? = null,
        status: String
    ) {
        _state.update {
            it.copy(
                steps = it.steps + AgentExecutionStep(
                    index = index,
                    title = title,
                    toolName = toolName,
                    toolInput = input,
                    status = status
                )
            )
        }
    }

    private fun updateLastStep(
        status: String,
        toolName: String? = null,
        input: String? = null,
        output: String? = null
    ) {
        _state.update { st ->
            val list = st.steps.toMutableList()
            if (list.isNotEmpty()) {
                val last = list.last()
                list[list.lastIndex] = last.copy(
                    status = status,
                    toolName = toolName ?: last.toolName,
                    toolInput = input ?: last.toolInput,
                    toolOutput = output ?: last.toolOutput
                )
            }
            st.copy(steps = list)
        }
    }

    private fun addLog(line: String) {
        _state.update { it.copy(logs = it.logs + line) }
    }

    private fun persistCurrentTask() {
        val cur = _state.value
        val id = cur.taskId ?: return
        scope.launch(Dispatchers.IO) {
            agentTaskDao.upsert(
                AgentTaskEntity(
                    id = id,
                    prompt = cur.prompt,
                    status = cur.status.name,
                    activeTool = cur.activeTool,
                    stepsJson = json.encodeToString(cur.steps),
                    logsJson = json.encodeToString(cur.logs),
                    resultSummary = cur.finalOutput ?: cur.errorMessage,
                    updatedAtMs = System.currentTimeMillis()
                )
            )
        }
    }
}
