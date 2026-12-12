package com.example.ui

import android.app.Application
import android.content.Intent
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.LocalMindApplication
import com.example.agent.AgentUiState
import com.example.data.local.AgentTaskEntity
import com.example.data.local.ChatMessageEntity
import com.example.data.local.ConversationEntity
import com.example.data.local.DownloadHistoryEntity
import com.example.data.local.DownloadedModelEntity
import com.example.data.local.McpServerLogEntity
import com.example.data.local.ThemeMode
import com.example.data.local.WorkstationPreferences
import com.example.documents.DocumentTemplateType
import com.example.documents.WorkspaceFileInfo
import com.example.gmail.GmailAuthState
import com.example.hardware.CompatibilityReport
import com.example.hardware.DeviceHardwareSnapshot
import com.example.hardware.InferenceBackendCapability
import com.example.huggingface.HfDiscoveredModel
import com.example.huggingface.ModelSearchQuery
import com.example.huggingface.ParamSizeFilter
import com.example.inference.InferenceRuntimeState
import com.example.inference.InferenceSamplerSettings
import com.example.mcp.McpServerRuntimeStatus
import com.example.mcp.McpToolCallResult
import com.example.security.KeystoreCryptoManager
import com.example.service.LocalInferenceService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

data class ModelsDiscoveryUiState(
    val query: ModelSearchQuery = ModelSearchQuery(),
    val isSearching: Boolean = false,
    val results: List<HfDiscoveredModel> = emptyList(),
    val selectedModelDetail: HfDiscoveredModel? = null,
    val searchError: String? = null
)

data class ChatUiState(
    val activeConversationId: Long? = null,
    val streamingReply: String = "",
    val systemPrompt: String = InferenceSamplerSettings.DEFAULT_SYSTEM_PROMPT,
    val temperature: Double = 0.7,
    val topP: Double = 0.95,
    val topK: Int = 40,
    val contextLength: Int = 4096,
    val error: String? = null
)

class WorkstationViewModel(application: Application) : AndroidViewModel(application) {

    private val app = application as LocalMindApplication
    private val db = app.database

    val preferences: StateFlow<WorkstationPreferences> = app.preferencesRepository.preferencesFlow
        .stateIn(viewModelScope, SharingStarted.Eagerly, WorkstationPreferences())

    private val _hardware = MutableStateFlow(app.hardwareDetector.collectSnapshot(app.downloadManager.modelsDir))
    val hardware: StateFlow<DeviceHardwareSnapshot> = _hardware.asStateFlow()

    val downloadedModels: StateFlow<List<DownloadedModelEntity>> = app.downloadManager.downloadedModelsFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val downloadHistory: StateFlow<List<DownloadHistoryEntity>> = app.downloadManager.downloadHistoryFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val inferenceState: StateFlow<InferenceRuntimeState> = app.inferenceEngine.state
    val mcpStatuses: StateFlow<List<McpServerRuntimeStatus>> = app.mcpServerManager.statuses
    val mcpLogs: StateFlow<List<McpServerLogEntity>> = app.mcpServerManager.logsFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val agentState: StateFlow<AgentUiState> = app.agentOrchestrator.state
    val recentAgentTasks: StateFlow<List<AgentTaskEntity>> = app.agentOrchestrator.recentTasksFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val gmailAuthState: StateFlow<GmailAuthState> = app.gmailOAuthManager.authState

    private val _modelsUi = MutableStateFlow(ModelsDiscoveryUiState())
    val modelsUi: StateFlow<ModelsDiscoveryUiState> = _modelsUi.asStateFlow()

    private val _chatUi = MutableStateFlow(ChatUiState())
    val chatUi: StateFlow<ChatUiState> = _chatUi.asStateFlow()

    val conversations: StateFlow<List<ConversationEntity>> = db.conversationDao().observeAll()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    val activeMessages: StateFlow<List<ChatMessageEntity>> = _chatUi
        .flatMapLatest { state ->
            val cid = state.activeConversationId
            if (cid == null) flowOf(emptyList()) else db.conversationDao().observeMessages(cid)
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    private val _workspaceFiles = MutableStateFlow<List<WorkspaceFileInfo>>(emptyList())
    val workspaceFiles: StateFlow<List<WorkspaceFileInfo>> = _workspaceFiles.asStateFlow()

    private val _filePreview = MutableStateFlow<Pair<String, String>?>(null)
    val filePreview: StateFlow<Pair<String, String>?> = _filePreview.asStateFlow()

    private val _mcpToolOutput = MutableStateFlow<McpToolCallResult?>(null)
    val mcpToolOutput: StateFlow<McpToolCallResult?> = _mcpToolOutput.asStateFlow()

    private val _snackbarMessage = MutableStateFlow<String?>(null)
    val snackbarMessage: StateFlow<String?> = _snackbarMessage.asStateFlow()

    val hasHfTokenSaved: StateFlow<Boolean> = MutableStateFlow(
        !app.cryptoManager.getSecret(KeystoreCryptoManager.KEY_HF_TOKEN).isNullOrBlank()
    )

    private var chatJob: Job? = null

    init {
        refreshHardware()
        refreshWorkspaceFiles()
        // Periodic telemetry refresh every 4 seconds while ViewModel is active
        viewModelScope.launch {
            while (isActive) {
                delay(4000)
                refreshHardware()
            }
        }
        // Sync chat sampler defaults from preferences
        viewModelScope.launch {
            preferences.collect { p ->
                _chatUi.update {
                    it.copy(
                        temperature = p.defaultTemperature,
                        topP = p.defaultTopP,
                        topK = p.defaultTopK,
                        contextLength = p.defaultContextLength
                    )
                }
            }
        }
        // Ensure at least one conversation exists
        viewModelScope.launch {
            val existing = db.conversationDao().observeAll()
            existing.collect { list ->
                if (list.isEmpty()) {
                    val newId = db.conversationDao().insert(
                        ConversationEntity(
                            title = "Local Session 1",
                            modelRepoId = inferenceState.value.activeModel?.repoId ?: "unloaded",
                            systemPrompt = InferenceSamplerSettings.DEFAULT_SYSTEM_PROMPT
                        )
                    )
                    _chatUi.update { it.copy(activeConversationId = newId) }
                } else if (_chatUi.value.activeConversationId == null) {
                    _chatUi.update {
                        it.copy(
                            activeConversationId = list.first().id,
                            systemPrompt = list.first().systemPrompt
                        )
                    }
                }
            }
        }
    }

    fun consumeSnackbar() {
        _snackbarMessage.value = null
    }

    fun refreshHardware() {
        viewModelScope.launch(Dispatchers.IO) {
            _hardware.value = app.hardwareDetector.collectSnapshot(app.downloadManager.modelsDir)
        }
    }

    fun evaluateDownloadedCompatibility(model: DownloadedModelEntity): CompatibilityReport {
        val spec = com.example.hardware.ModelSpecForCompatibility(
            modelId = model.repoId,
            displayName = model.displayName,
            architecture = model.architecture,
            parameterBillions = model.parameterBillions,
            quantization = model.quantization,
            weightSizeBytes = model.fileSizeBytes,
            contextLength = preferences.value.defaultContextLength,
            runtimeFormat = com.example.hardware.RuntimeFormatSupport.LITERT_LM,
            primaryArtifactName = model.fileName,
            requiresConversion = false,
            supportsGpuBackend = model.supportsGpu
        )
        return app.compatibilityManager.evaluate(spec, _hardware.value, alreadyDownloaded = true)
    }

    // ---- Hugging Face Search & Downloads ----

    fun updateSearchQuery(transform: (ModelSearchQuery) -> ModelSearchQuery) {
        _modelsUi.update { it.copy(query = transform(it.query)) }
    }

    fun searchModels() {
        viewModelScope.launch {
            _modelsUi.update { it.copy(isSearching = true, searchError = null) }
            val res = app.downloadManager.searchHubModels(_modelsUi.value.query, preferences.value.offlineMode)
            res.fold(
                onSuccess = { list ->
                    _modelsUi.update { it.copy(isSearching = false, results = list) }
                },
                onFailure = { err ->
                    _modelsUi.update { it.copy(isSearching = false, searchError = err.message ?: "Search failed") }
                }
            )
        }
    }

    fun inspectModel(model: HfDiscoveredModel) {
        _modelsUi.update { it.copy(selectedModelDetail = model) }
        if (!preferences.value.offlineMode) {
            viewModelScope.launch {
                app.downloadManager.inspectModelDetails(model.repoId, false).onSuccess { enriched ->
                    _modelsUi.update { it.copy(selectedModelDetail = enriched) }
                }
            }
        }
    }

    fun dismissModelDetail() {
        _modelsUi.update { it.copy(selectedModelDetail = null) }
    }

    fun downloadModel(model: HfDiscoveredModel) {
        viewModelScope.launch {
            val res = app.downloadManager.enqueueDownload(model, preferences.value.offlineMode)
            res.fold(
                onSuccess = { _snackbarMessage.value = "Download queued: ${model.displayName}" },
                onFailure = { _snackbarMessage.value = it.message ?: "Download blocked" }
            )
        }
    }

    fun pauseDownload(item: DownloadHistoryEntity) {
        viewModelScope.launch { app.downloadManager.pauseDownload(item) }
    }

    fun resumeDownload(item: DownloadHistoryEntity) {
        viewModelScope.launch {
            app.downloadManager.resumeDownload(item, preferences.value.offlineMode).onFailure {
                _snackbarMessage.value = it.message
            }
        }
    }

    fun cancelDownload(item: DownloadHistoryEntity) {
        viewModelScope.launch { app.downloadManager.cancelDownload(item) }
    }

    fun deleteDownloadedModel(model: DownloadedModelEntity) {
        viewModelScope.launch {
            if (inferenceState.value.activeModel?.repoId == model.repoId) {
                app.inferenceEngine.unloadModel()
            }
            app.downloadManager.deleteModel(model)
            refreshHardware()
            _snackbarMessage.value = "Deleted ${model.displayName}"
        }
    }

    // ---- LiteRT-LM Model Loading & Offline Chat ----

    fun loadModel(model: DownloadedModelEntity, preferredBackend: InferenceBackendCapability? = null) {
        viewModelScope.launch {
            val settings = InferenceSamplerSettings(
                systemPrompt = _chatUi.value.systemPrompt,
                temperature = _chatUi.value.temperature,
                topP = _chatUi.value.topP,
                topK = _chatUi.value.topK,
                contextLength = _chatUi.value.contextLength
            )
            val res = app.inferenceEngine.loadModel(model, settings, preferredBackend)
            res.fold(
                onSuccess = { backend ->
                    db.downloadedModelDao().markLoaded(model.repoId, System.currentTimeMillis())
                    app.preferencesRepository.setActiveModelRepoId(model.repoId)
                    refreshHardware()
                    _snackbarMessage.value = "Loaded ${model.displayName} on ${backend.label}"
                },
                onFailure = { err ->
                    _snackbarMessage.value = err.message ?: "Model load failed"
                }
            )
        }
    }

    fun unloadActiveModel() {
        viewModelScope.launch {
            app.inferenceEngine.unloadModel()
            app.preferencesRepository.setActiveModelRepoId(null)
            refreshHardware()
            _snackbarMessage.value = "Model unloaded and RAM released."
        }
    }

    fun createNewConversation() {
        viewModelScope.launch {
            val count = conversations.value.size + 1
            val id = db.conversationDao().insert(
                ConversationEntity(
                    title = "Local Session $count",
                    modelRepoId = inferenceState.value.activeModel?.repoId ?: "unloaded",
                    systemPrompt = _chatUi.value.systemPrompt
                )
            )
            _chatUi.update { it.copy(activeConversationId = id, streamingReply = "", error = null) }
            app.inferenceEngine.resetConversation(
                InferenceSamplerSettings(
                    systemPrompt = _chatUi.value.systemPrompt,
                    temperature = _chatUi.value.temperature,
                    topP = _chatUi.value.topP,
                    topK = _chatUi.value.topK,
                    contextLength = _chatUi.value.contextLength
                )
            )
        }
    }

    fun selectConversation(conv: ConversationEntity) {
        viewModelScope.launch {
            _chatUi.update {
                it.copy(
                    activeConversationId = conv.id,
                    systemPrompt = conv.systemPrompt,
                    streamingReply = "",
                    error = null
                )
            }
            app.inferenceEngine.resetConversation(
                InferenceSamplerSettings(
                    systemPrompt = conv.systemPrompt,
                    temperature = _chatUi.value.temperature,
                    topP = _chatUi.value.topP,
                    topK = _chatUi.value.topK,
                    contextLength = _chatUi.value.contextLength
                )
            )
        }
    }

    fun updateChatSettings(systemPrompt: String, temperature: Double, topP: Double, topK: Int, contextLength: Int) {
        viewModelScope.launch {
            _chatUi.update {
                it.copy(
                    systemPrompt = systemPrompt,
                    temperature = temperature,
                    topP = topP,
                    topK = topK,
                    contextLength = contextLength
                )
            }
            _chatUi.value.activeConversationId?.let { cid ->
                db.conversationDao().updateSystemPrompt(cid, systemPrompt, System.currentTimeMillis())
            }
            app.preferencesRepository.setSamplerConfig(temperature, topP, topK, contextLength)
            app.inferenceEngine.resetConversation(
                InferenceSamplerSettings(systemPrompt, temperature, topP, topK, contextLength)
            )
            _snackbarMessage.value = "Inference parameters updated."
        }
    }

    fun sendChatMessage(text: String) {
        val trimmed = text.trim()
        val cid = _chatUi.value.activeConversationId ?: return
        if (trimmed.isEmpty() || inferenceState.value.isGenerating) return

        chatJob?.cancel()
        chatJob = viewModelScope.launch {
            val now = System.currentTimeMillis()
            db.conversationDao().insertMessage(
                ChatMessageEntity(conversationId = cid, role = "user", content = trimmed, createdAtMs = now)
            )
            if (activeMessages.value.isEmpty()) {
                db.conversationDao().updateTitleAndTime(cid, trimmed.take(36), now)
            }

            _chatUi.update { it.copy(streamingReply = "", error = null) }
            val startMs = System.currentTimeMillis()
            LocalInferenceService.start(app, "LocalMind AI Chat", "Generating local response...")
            val accumulator = StringBuilder()
            try {
                val settings = InferenceSamplerSettings(
                    systemPrompt = _chatUi.value.systemPrompt,
                    temperature = _chatUi.value.temperature,
                    topP = _chatUi.value.topP,
                    topK = _chatUi.value.topK,
                    contextLength = _chatUi.value.contextLength
                )
                app.inferenceEngine.generateStreaming(trimmed, settings).collect { chunk ->
                    accumulator.append(chunk)
                    _chatUi.update { it.copy(streamingReply = accumulator.toString()) }
                }
                val reply = accumulator.toString().trim()
                if (reply.isNotEmpty()) {
                    db.conversationDao().insertMessage(
                        ChatMessageEntity(
                            conversationId = cid,
                            role = "assistant",
                            content = reply,
                            tokenCount = reply.split(Regex("\\s+")).size,
                            inferenceMs = System.currentTimeMillis() - startMs
                        )
                    )
                }
            } catch (e: Exception) {
                val partial = accumulator.toString().trim()
                if (partial.isNotEmpty()) {
                    db.conversationDao().insertMessage(
                        ChatMessageEntity(
                            conversationId = cid,
                            role = "assistant",
                            content = "$partial\n[Stopped: ${e.message}]",
                            inferenceMs = System.currentTimeMillis() - startMs
                        )
                    )
                }
                _chatUi.update { it.copy(error = e.message) }
            } finally {
                _chatUi.update { it.copy(streamingReply = "") }
                LocalInferenceService.stop(app)
            }
        }
    }

    fun stopChatGeneration() {
        app.inferenceEngine.stopGeneration()
        chatJob?.cancel()
        LocalInferenceService.stop(app)
    }

    fun clearChatError() {
        _chatUi.update { it.copy(error = null) }
    }

    // ---- Agent Mode ----

    fun startAgent(prompt: String) {
        app.agentOrchestrator.startAgentTask(prompt)
    }

    fun approveAgentAction(approved: Boolean) {
        app.agentOrchestrator.resolveApproval(approved)
    }

    fun cancelAgent() {
        app.agentOrchestrator.cancelCurrentTask()
    }

    // ---- MCP Tools ----

    fun toggleMcpServer(serverId: String, enabled: Boolean) {
        viewModelScope.launch { app.mcpServerManager.setServerEnabled(serverId, enabled) }
    }

    fun clearMcpLogs() {
        viewModelScope.launch { app.mcpServerManager.clearLogs() }
    }

    fun executeMcpToolDirect(toolName: String, args: Map<String, String>, confirmed: Boolean = false) {
        viewModelScope.launch {
            val res = app.mcpServerManager.callToolViaLoopbackMcp(toolName, args, confirmed)
            _mcpToolOutput.value = res
            refreshWorkspaceFiles()
        }
    }

    fun dismissMcpToolOutput() {
        _mcpToolOutput.value = null
    }

    // ---- Files & Deterministic Templates ----

    fun refreshWorkspaceFiles() {
        viewModelScope.launch(Dispatchers.IO) {
            _workspaceFiles.value = app.workspaceFileManager.listFiles(recursive = true)
        }
    }

    fun generateTemplateDocument(template: DocumentTemplateType, params: Map<String, String> = emptyMap()) {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val created = app.templateEngine.generateFromTemplate(template, params = params)
                refreshWorkspaceFiles()
                refreshHardware()
                _snackbarMessage.value = "Created ${created.name}"
            } catch (e: Exception) {
                _snackbarMessage.value = "Template error: ${e.message}"
            }
        }
    }

    fun previewWorkspaceFile(fileInfo: WorkspaceFileInfo) {
        viewModelScope.launch(Dispatchers.IO) {
            if (fileInfo.isDirectory) return@launch
            val file = app.workspaceFileManager.resolveSafe(fileInfo.relativePath)
            val content = try {
                when (fileInfo.extension) {
                    "xlsx" -> app.excelEngine.readWorkbook(file).joinToString("\n\n") { s ->
                        "=== ${s.name} ===\n" + s.rows.joinToString("\n") { r -> r.joinToString(" | ") { it.value } }
                    }
                    "docx" -> app.wordEngine.readParagraphs(file).joinToString("\n\n")
                    "pdf" -> app.pdfEngine.extractText(file).ifBlank { "(PDF created — tap Open/Share to view formatted pages)" }
                    "pptx" -> "PowerPoint Deck (${fileInfo.sizeBytes} bytes). Tap Open/Share to inspect slides."
                    else -> app.workspaceFileManager.readText(fileInfo.relativePath)
                }
            } catch (e: Exception) {
                "Preview unavailable: ${e.message}"
            }
            _filePreview.value = fileInfo.relativePath to content
        }
    }

    fun closeFilePreview() {
        _filePreview.value = null
    }

    fun deleteWorkspaceFile(fileInfo: WorkspaceFileInfo) {
        viewModelScope.launch(Dispatchers.IO) {
            app.workspaceFileManager.delete(fileInfo.relativePath)
            refreshWorkspaceFiles()
            _snackbarMessage.value = "Deleted ${fileInfo.name}"
        }
    }

    fun resolveWorkspaceFile(relativePath: String): File = app.workspaceFileManager.resolveSafe(relativePath)

    // ---- Settings & Gmail OAuth ----

    fun setThemeMode(mode: ThemeMode) {
        viewModelScope.launch { app.preferencesRepository.setThemeMode(mode) }
    }

    fun setOfflineMode(enabled: Boolean) {
        viewModelScope.launch {
            app.preferencesRepository.setOfflineMode(enabled)
            _snackbarMessage.value = if (enabled) "Offline Mode enabled (network blocked)." else "Offline Mode disabled."
        }
    }

    fun saveHuggingFaceToken(token: String) {
        app.cryptoManager.putSecret(KeystoreCryptoManager.KEY_HF_TOKEN, token.trim())
        (hasHfTokenSaved as MutableStateFlow).value = token.trim().isNotEmpty()
        _snackbarMessage.value = if (token.isBlank()) "Hugging Face token cleared." else "Hugging Face token encrypted in Android Keystore."
    }

    fun saveGmailClientId(clientId: String) {
        val trimmed = clientId.trim()
        viewModelScope.launch {
            app.preferencesRepository.setGmailOAuthClientId(trimmed)
            app.gmailOAuthManager.updateClientIdAvailability(trimmed)
            _snackbarMessage.value = if (trimmed.isBlank()) {
                "Cleared Gmail OAuth Client ID."
            } else {
                "Saved Gmail OAuth Client ID."
            }
        }
    }

    fun startGmailOAuth(clientIdOverride: String? = null) {
        if (preferences.value.offlineMode) {
            _snackbarMessage.value = "Disable Offline Mode in Settings to connect Gmail."
            return
        }
        val effectiveClientId = (clientIdOverride ?: preferences.value.gmailOAuthClientId).trim()
        if (effectiveClientId.isEmpty()) {
            _snackbarMessage.value = "Enter your Google OAuth Client ID in Settings -> Gmail MCP first."
            return
        }
        viewModelScope.launch {
            app.preferencesRepository.setGmailOAuthClientId(effectiveClientId)
            app.gmailOAuthManager.updateClientIdAvailability(effectiveClientId)
            app.gmailOAuthManager.startOAuthFlow(effectiveClientId).onFailure {
                _snackbarMessage.value = it.message
            }
        }
    }

    fun handleOAuthRedirect(intent: Intent?) {
        viewModelScope.launch {
            val res = app.gmailOAuthManager.handleRedirectIntent(intent, preferences.value.gmailOAuthClientId)
            res.fold(
                onSuccess = { email -> _snackbarMessage.value = "Gmail connected: $email" },
                onFailure = { /* Ignore unrelated launch intents */ }
            )
        }
    }

    fun disconnectGmail() {
        app.gmailOAuthManager.disconnect()
        _snackbarMessage.value = "Disconnected Gmail account."
    }

    fun updateSecurityToggles(requireCodeConfirm: Boolean, requireDeleteConfirm: Boolean) {
        viewModelScope.launch {
            app.preferencesRepository.setSecurityToggles(requireCodeConfirm, requireDeleteConfirm)
        }
    }

    fun updateMaxAgentIterations(iters: Int) {
        viewModelScope.launch {
            app.preferencesRepository.setMaxAgentIterations(iters)
        }
    }
}
