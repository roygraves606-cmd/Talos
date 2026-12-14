package com.example.agent

import android.content.Context
import com.example.data.local.AgentTaskDao
import com.example.data.local.AgentTaskEntity
import com.example.data.local.DownloadedModelDao
import com.example.data.local.PreferencesRepository
import com.example.hardware.CompatibilityTier
import com.example.hardware.DeviceHardwareDetector
import com.example.hardware.ModelCompatibilityManager
import com.example.hardware.ModelSpecForCompatibility
import com.example.hardware.RuntimeFormatSupport
import com.example.inference.DetectedModelFormat
import com.example.inference.InferenceSamplerSettings
import com.example.inference.LiteRtLmInferenceEngine
import com.example.inference.ModelHeaderDetector
import com.example.inference.ThinkTagParser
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
import org.json.JSONArray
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
    val createdFiles: List<String> = emptyList(),
    val finalOutput: String? = null,
    val errorMessage: String? = null
)

internal sealed interface AgentDecision {
    data class ToolCall(val tool: String, val arguments: Map<String, String>) : AgentDecision
    data class FinalAnswer(val text: String) : AgentDecision
    data object Malformed : AgentDecision
}

internal object AgentActionParser {

    fun inferRequiredServers(prompt: String, offlineMode: Boolean): Set<String> {
        val lower = prompt.lowercase()
        val set = mutableSetOf("filesystem_mcp", "device_mcp")
        if (containsAny(lower, "excel", "xlsx", "csv", "emi", "sheet", "spreadsheet", "table", "budget", "loan", "schedule")) {
            set += "excel_mcp"
        }
        if (containsAny(lower, "pdf", "report", "invoice", "merge", "summary")) {
            set += "pdf_mcp"
        }
        if (containsAny(lower, "word", "docx", "letter", "document", "memo", "notes", "write")) {
            set += "word_mcp"
        }
        if (containsAny(lower, "powerpoint", "pptx", "slide", "presentation", "deck")) {
            set += "powerpoint_mcp"
        }
        if (containsAny(lower, "python", "code", "script", "calculate", "compute", "compound", "interest", "math", "formula", "analyze")) {
            set += "code_mcp"
        }
        if (containsAny(lower, "search", "find", "model", "workspace", "lookup", "list")) {
            set += "search_mcp"
        }
        if (!offlineMode && containsAny(lower, "email", "gmail", "draft", "mail", "send", "inbox", "reply")) {
            set += "gmail_mcp"
        }
        return set
    }

    private fun containsAny(text: String, vararg terms: String): Boolean =
        terms.any { text.contains(it) }

    fun buildAgentSystemPrompt(tools: List<McpToolDescriptor>): String = buildString {
        appendLine("You are LocalMind AI, an offline autonomous Android workstation agent.")
        appendLine("Complete the user request using the registered local MCP tools below.")
        appendLine()
        appendLine("Registered Tools:")
        tools.forEach { t ->
            val params = t.parameters.joinToString(", ") { "${it.name}:${it.type}" }
            val shortDesc = t.description.replace('\n', ' ').trim().take(90)
            appendLine("- ${t.name}($params) - $shortDesc")
        }
        appendLine()
        appendLine("Output Rules:")
        appendLine("1. Reply with ONE raw JSON object only. Never use markdown code fences or extra text.")
        appendLine("2. Call a tool: {\"tool\":\"tool_name\",\"arguments\":{\"param\":\"value\"}}")
        appendLine("   Example:     {\"tool\":\"device_memory\",\"arguments\":{}}")
        appendLine("3. Finish task: {\"final\":\"concise summary of verified results and created file paths\"}")
        appendLine("4. Never repeat the same tool and arguments twice in a row. Never invent tool outputs.")
        appendLine("5. Use gmail_create_draft before gmail_send_email unless explicitly asked to send immediately.")
    }

    fun parseAgentAction(raw: String, allowPlainTextFinal: Boolean = false): AgentDecision {
        val withoutThink = ThinkTagParser.stripThinkingForToolParsing(raw)
        val cleaned = stripMarkdownFences(withoutThink)
        val candidates = extractBalancedJsonObjects(cleaned)

        for (candidate in candidates) {
            val obj = runCatching { JSONObject(candidate) }.getOrNull() ?: continue

            val finalText = extractFinalString(obj)
            if (finalText != null) {
                return AgentDecision.FinalAnswer(finalText)
            }

            val rawTool = (obj.optString("tool").takeIf { it.isNotBlank() }
                ?: obj.optString("tool_name").takeIf { it.isNotBlank() }
                ?: obj.optString("name").takeIf { it.isNotBlank() }
                ?: obj.optString("action").takeIf { it.isNotBlank() })
                ?.trim()

            if (!rawTool.isNullOrBlank()) {
                if (rawTool.equals("final", ignoreCase = true) || rawTool.equals("finish", ignoreCase = true)) {
                    val nestedArgs = obj.optJSONObject("arguments") ?: obj.optJSONObject("args")
                    val text = nestedArgs?.let(::extractFinalString)
                        ?: obj.optString("text").takeIf { it.isNotBlank() }
                        ?: obj.optString("summary").takeIf { it.isNotBlank() }
                        ?: cleaned
                    return AgentDecision.FinalAnswer(text)
                }

                val argsObj = obj.optJSONObject("arguments")
                    ?: obj.optJSONObject("args")
                    ?: obj.optJSONObject("parameters")
                    ?: obj.optJSONObject("input")
                val argsMap = mutableMapOf<String, String>()
                if (argsObj != null) {
                    for (k in argsObj.keys()) {
                        val v = argsObj.opt(k)
                        if (v != null && v != JSONObject.NULL) {
                            argsMap[k] = valueToString(v)
                        }
                    }
                } else {
                    val reserved = setOf("tool", "tool_name", "name", "action", "thought", "reasoning")
                    for (k in obj.keys()) {
                        if (k.lowercase() !in reserved) {
                            val v = obj.opt(k)
                            if (v != null && v != JSONObject.NULL) {
                                argsMap[k] = valueToString(v)
                            }
                        }
                    }
                }
                return AgentDecision.ToolCall(rawTool, argsMap)
            }
        }

        if (allowPlainTextFinal && cleaned.length >= 20 && !cleaned.startsWith("{")) {
            return AgentDecision.FinalAnswer(cleaned)
        }
        return AgentDecision.Malformed
    }

    private fun extractFinalString(obj: JSONObject): String? {
        val keys = listOf("final", "final_answer", "answer", "response", "summary")
        for (k in keys) {
            if (obj.has(k) && !obj.isNull(k)) {
                val value = obj.opt(k)?.let(::valueToString)?.trim().orEmpty()
                if (value.isNotEmpty()) return value
            }
        }
        return null
    }

    private fun valueToString(v: Any): String {
        return when (v) {
            is String -> v
            is JSONObject -> v.toString()
            is JSONArray -> v.toString()
            else -> v.toString()
        }
    }

    private fun stripMarkdownFences(raw: String): String {
        val trimmed = raw.trim()
        if (!trimmed.contains("```")) return trimmed
        return trimmed
            .replace(Regex("^```(?:json)?\\s*", RegexOption.IGNORE_CASE), "")
            .replace(Regex("\\s*```$"), "")
            .trim()
    }

    internal fun extractBalancedJsonObjects(text: String): List<String> {
        val results = mutableListOf<String>()
        var depth = 0
        var start = -1
        var inString = false
        var escaped = false

        for (i in text.indices) {
            val ch = text[i]
            if (escaped) {
                escaped = false
                continue
            }
            if (ch == '\\' && inString) {
                escaped = true
                continue
            }
            if (ch == '"') {
                inString = !inString
                continue
            }
            if (!inString) {
                if (ch == '{') {
                    if (depth == 0) start = i
                    depth++
                } else if (ch == '}' && depth > 0) {
                    depth--
                    if (depth == 0 && start >= 0) {
                        results.add(text.substring(start, i + 1))
                        start = -1
                    }
                }
            }
        }
        return results
    }
}

class AgentOrchestrator(
    private val context: Context,
    private val hardwareDetector: DeviceHardwareDetector,
    private val compatibilityManager: ModelCompatibilityManager,
    private val inferenceEngine: LiteRtLmInferenceEngine,
    private val mcpManager: LocalMcpServerManager,
    private val prefsRepo: PreferencesRepository,
    private val agentTaskDao: AgentTaskDao,
    private val downloadedModelDao: DownloadedModelDao,
    private val modelsDir: File,
    private val workspaceDir: File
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
            var serviceStarted = false
            try {
                serviceStarted = runAgentLoop(taskId, trimmed)
            } finally {
                if (serviceStarted) {
                    LocalInferenceService.stop(context)
                }
            }
        }
    }

    fun clearTaskResult() {
        val status = _state.value.status
        if (status == AgentRunStatus.RUNNING || status == AgentRunStatus.PREFLIGHT || status == AgentRunStatus.AWAITING_APPROVAL) {
            cancelCurrentTask()
        }
        _state.value = AgentUiState()
    }

    fun resolveApproval(approved: Boolean) {
        approvalDeferred?.complete(approved)
    }

    fun cancelCurrentTask() {
        approvalDeferred?.complete(false)
        inferenceEngine.stopGeneration()
        activeJob?.cancel()
        LocalInferenceService.stop(context)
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

    /**
     * Returns true if [LocalInferenceService.start] was invoked so caller cleans it up safely.
     */
    private suspend fun runAgentLoop(taskId: String, userPrompt: String): Boolean {
        val filesBefore = snapshotWorkspaceFiles()

        // 1. Hardware, physical RAM & auto-load model if none is loaded
        addStep(1, "Hardware & Model Pre-flight", status = "running")
        val hw = hardwareDetector.collectSnapshot(modelsDir)
        val prefs = prefsRepo.preferencesFlow.first()
        addLog("Hardware: ${hw.deviceName} | Free RAM: ${ModelCompatibilityManager.formatBytes(hw.availablePhysicalRamBytes)}")

        var activeModel = inferenceEngine.state.value.activeModel
        if (activeModel == null || !inferenceEngine.state.value.isReady) {
            val downloaded = downloadedModelDao.getAllOnce()
            val preferred = prefs.activeModelRepoId?.let { id -> downloaded.firstOrNull { it.repoId == id } }
            val candidate = preferred
                ?: downloaded.firstOrNull { m ->
                    val detectedFmt = detectRuntimeFormatForDownloaded(m.localPath, m.fileName)
                    val r = compatibilityManager.evaluate(
                        ModelSpecForCompatibility(
                            modelId = m.repoId,
                            displayName = m.displayName,
                            architecture = m.architecture,
                            parameterBillions = m.parameterBillions,
                            quantization = m.quantization,
                            weightSizeBytes = m.fileSizeBytes,
                            contextLength = prefs.defaultContextLength,
                            runtimeFormat = detectedFmt,
                            primaryArtifactName = m.fileName,
                            requiresConversion = false,
                            supportsGpuBackend = m.supportsGpu
                        ),
                        hw,
                        targetContextLength = prefs.defaultContextLength,
                        alreadyDownloaded = true
                    )
                    r.tier != CompatibilityTier.RED
                }
                ?: downloaded.firstOrNull()

            if (candidate == null) {
                val msg = "No local .litertlm or .gguf model downloaded yet. Download a model in Models first."
                updateLastStep("error", output = msg)
                _state.update {
                    it.copy(status = AgentRunStatus.FAILED, errorMessage = msg, logs = it.logs + msg)
                }
                persistCurrentTask()
                return false
            }

            addLog("Auto-loading local model ${candidate.displayName}...")
            updateLastStep("running", output = "Loading ${candidate.displayName}...")
            val loadRes = inferenceEngine.loadModel(
                model = candidate,
                settings = InferenceSamplerSettings(
                    temperature = prefs.defaultTemperature,
                    topP = prefs.defaultTopP,
                    topK = prefs.defaultTopK,
                    contextLength = prefs.defaultContextLength
                ),
                preferredBackend = null
            )
            if (loadRes.isFailure) {
                val err = loadRes.exceptionOrNull()?.message ?: "Failed to load ${candidate.displayName}."
                updateLastStep("error", output = err)
                _state.update { it.copy(status = AgentRunStatus.FAILED, errorMessage = err, logs = it.logs + err) }
                persistCurrentTask()
                return false
            }
            downloadedModelDao.markLoaded(candidate.repoId, System.currentTimeMillis())
            prefsRepo.setActiveModelRepoId(candidate.repoId)
            activeModel = candidate
        }

        val activeFormat = detectRuntimeFormatForDownloaded(activeModel.localPath, activeModel.fileName)
        val compat = compatibilityManager.evaluate(
            model = ModelSpecForCompatibility(
                modelId = activeModel.repoId,
                displayName = activeModel.displayName,
                architecture = activeModel.architecture,
                parameterBillions = activeModel.parameterBillions,
                quantization = activeModel.quantization,
                weightSizeBytes = activeModel.fileSizeBytes,
                contextLength = prefs.defaultContextLength,
                runtimeFormat = activeFormat,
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
            return false
        }
        updateLastStep("done", output = "RAM OK (${ModelCompatibilityManager.formatBytes(hw.availablePhysicalRamBytes)}) · ${activeModel.displayName}")

        // Start foreground service ONLY after model & hardware pre-flight succeed
        LocalInferenceService.start(context, "LocalMind Agent", "Starting local MCP tools...")

        // 2. Start required local MCP servers (isolated so one disabled/failed server never blocks others)
        val requiredServers = AgentActionParser.inferRequiredServers(userPrompt, prefs.offlineMode)
        addStep(2, "Start Local MCP Tools", status = "running", input = requiredServers.joinToString())
        val serverStartRes = mcpManager.startRequiredServersWithReport(requiredServers)
        if (serverStartRes.isFailure) {
            val err = serverStartRes.exceptionOrNull()?.message ?: "Failed to start local MCP servers."
            updateLastStep("error", output = err)
            _state.update { it.copy(status = AgentRunStatus.FAILED, errorMessage = err, logs = it.logs + err) }
            persistCurrentTask()
            return true
        }
        val report = serverStartRes.getOrThrow()
        val registeredTools = report.readyTools
        report.warnings.forEach { warn -> addLog("MCP warning: $warn") }
        val stepSummary = buildString {
            append("Ready: ${report.readyServerIds.size}/${requiredServers.size} MCP servers (${registeredTools.size} tools, in-process)")
            if (report.warnings.isNotEmpty()) {
                append(" · ${report.warnings.size} skipped")
            }
        }
        updateLastStep("done", output = stepSummary)
        addLog("Registered ${registeredTools.size} in-process MCP tools from ${report.readyServerIds.joinToString()}.")

        // 3. Autonomous Tool-Calling Loop with bounded history & loop detection
        _state.update { it.copy(status = AgentRunStatus.RUNNING) }
        val maxIterations = prefs.maxAgentIterations.coerceIn(2, 20)
        val systemPrompt = AgentActionParser.buildAgentSystemPrompt(registeredTools)
        val recentTurns = mutableListOf<String>()
        val successfulToolResults = mutableListOf<String>()
        var lastCallSignature: String? = null
        var repeatCount = 0
        var malformedCount = 0

        var stepNum = 3
        for (iter in 1..maxIterations) {
            LocalInferenceService.updateProgress(context, "LocalMind Agent", "Step $iter/$maxIterations reasoning...")
            addStep(stepNum, "Planning Step $iter", status = "running")

            val promptText = buildString {
                appendLine("User Request: $userPrompt")
                if (recentTurns.isNotEmpty()) {
                    appendLine()
                    appendLine("Recent Execution History:")
                    recentTurns.takeLast(5).forEach { appendLine(it) }
                }
                appendLine()
                append("Respond with ONE raw JSON object: {\"tool\":\"<name>\",\"arguments\":{...}} or {\"final\":\"<summary>\"}.")
            }

            val llmRes = inferenceEngine.generateBlockingForAgent(
                prompt = promptText,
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
                return true
            }

            val rawReply = llmRes.getOrThrow().trim()
            addLog("LLM output (iter $iter): ${rawReply.take(300)}")

            val parsed = AgentActionParser.parseAgentAction(
                raw = rawReply,
                allowPlainTextFinal = successfulToolResults.isNotEmpty()
            )
            if (parsed is AgentDecision.FinalAnswer) {
                updateLastStep("done", output = "Completed.")
                val created = diffCreatedFiles(filesBefore)
                _state.update {
                    it.copy(
                        status = AgentRunStatus.COMPLETED,
                        activeTool = null,
                        createdFiles = created,
                        finalOutput = parsed.text
                    )
                }
                persistCurrentTask()
                return true
            }

            if (parsed is AgentDecision.Malformed) {
                malformedCount++
                updateLastStep("error", output = "Model did not emit valid tool JSON (attempt $malformedCount).")
                recentTurns += "System: Invalid format. Output ONLY raw JSON like {\"tool\":\"device_memory\",\"arguments\":{}} or {\"final\":\"...\"}."
                stepNum++
                if (malformedCount >= 3) {
                    if (successfulToolResults.isNotEmpty()) {
                        val created = diffCreatedFiles(filesBefore)
                        val fallback = successfulToolResults.takeLast(4).joinToString("\n\n")
                        _state.update {
                            it.copy(
                                status = AgentRunStatus.COMPLETED,
                                activeTool = null,
                                createdFiles = created,
                                finalOutput = fallback
                            )
                        }
                    } else {
                        val err = "Local model could not format a valid MCP tool call. Try rephrasing or switching to an instruction-tuned model."
                        _state.update { it.copy(status = AgentRunStatus.FAILED, activeTool = null, errorMessage = err) }
                    }
                    persistCurrentTask()
                    return true
                }
                continue
            }

            malformedCount = 0
            val call = parsed as AgentDecision.ToolCall
            val signature = "${call.tool}::${call.arguments.entries.sortedBy { it.key }.joinToString(",") { "${it.key}=${it.value}" }}"
            if (signature == lastCallSignature) {
                repeatCount++
                if (repeatCount >= 2 && successfulToolResults.isNotEmpty()) {
                    updateLastStep("done", output = "Stopped repeated call loop; returning verified results.")
                    val created = diffCreatedFiles(filesBefore)
                    _state.update {
                        it.copy(
                            status = AgentRunStatus.COMPLETED,
                            activeTool = null,
                            createdFiles = created,
                            finalOutput = successfulToolResults.takeLast(4).joinToString("\n\n")
                        )
                    }
                    persistCurrentTask()
                    return true
                }
                updateLastStep("error", toolName = call.tool, output = "Skipped duplicate call ${call.tool}.")
                recentTurns += "System: You already executed ${call.tool} with those exact arguments. Choose a DIFFERENT tool or finish with {\"final\":\"...\"}."
                stepNum++
                continue
            }
            lastCallSignature = signature
            repeatCount = 0

            updateLastStep("done", toolName = call.tool, input = call.arguments.toString(), output = "Selected ${call.tool}")
            stepNum++

            _state.update { it.copy(activeTool = call.tool) }
            LocalInferenceService.updateProgress(context, "LocalMind Agent", "Executing ${call.tool}...")
            addStep(stepNum, "MCP Tool: ${call.tool}", toolName = call.tool, input = call.arguments.toString(), status = "running")

            var result = mcpManager.callToolViaLoopbackMcp(call.tool, call.arguments, confirmed = false)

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

            if (result.isError && result.output.contains("timeout", ignoreCase = true)) {
                addLog("Retrying ${call.tool} after transient error...")
                result = mcpManager.callToolViaLoopbackMcp(call.tool, call.arguments, confirmed = false)
            }

            val clippedOutput = result.output.take(1000)
            updateLastStep(if (result.isError) "error" else "done", output = result.output)
            addLog("Tool ${call.tool} -> ${result.output.take(260)}")
            if (result.success && result.output.isNotBlank()) {
                successfulToolResults += "${call.tool}: $clippedOutput"
            }
            recentTurns += "Tool ${call.tool}(${call.arguments}) -> success=${result.success}: $clippedOutput"
            stepNum++
            persistCurrentTask()
        }

        val created = diffCreatedFiles(filesBefore)
        val summary = if (successfulToolResults.isNotEmpty()) {
            "Completed within $maxIterations steps:\n\n" + successfulToolResults.takeLast(4).joinToString("\n\n")
        } else {
            "Reached maximum iteration limit ($maxIterations). Review execution steps for details."
        }
        _state.update {
            it.copy(
                status = AgentRunStatus.COMPLETED,
                activeTool = null,
                createdFiles = created,
                finalOutput = summary
            )
        }
        persistCurrentTask()
        return true
    }

    private fun detectRuntimeFormatForDownloaded(localPath: String, fileName: String): RuntimeFormatSupport {
        val file = File(localPath)
        if (file.exists() && file.isFile) {
            return when (ModelHeaderDetector.detect(file)) {
                DetectedModelFormat.Gguf -> RuntimeFormatSupport.GGUF
                DetectedModelFormat.LiteRtLm -> RuntimeFormatSupport.LITERT_LM
                is DetectedModelFormat.Unsupported -> RuntimeFormatSupport.UNSUPPORTED
            }
        }
        return when {
            fileName.endsWith(".gguf", ignoreCase = true) -> RuntimeFormatSupport.GGUF
            fileName.endsWith(".litertlm", ignoreCase = true) -> RuntimeFormatSupport.LITERT_LM
            else -> RuntimeFormatSupport.UNSUPPORTED
        }
    }

    private fun snapshotWorkspaceFiles(): Map<String, Long> {
        if (!workspaceDir.exists()) return emptyMap()
        return workspaceDir.walkTopDown()
            .filter { it.isFile }
            .associate {
                val rel = it.relativeTo(workspaceDir).path
                rel to it.lastModified()
            }
    }

    private fun diffCreatedFiles(before: Map<String, Long>): List<String> {
        if (!workspaceDir.exists()) return emptyList()
        return workspaceDir.walkTopDown()
            .filter { it.isFile }
            .mapNotNull { f ->
                val rel = f.relativeTo(workspaceDir).path
                val prev = before[rel]
                if (prev == null || f.lastModified() > prev) rel else null
            }
            .sorted()
            .toList()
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
