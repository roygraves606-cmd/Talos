package com.example.ui

import android.app.Application
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.LocalMindApplication
import com.example.character.CharacterMediaSlot
import com.example.character.CharacterRating
import com.example.character.LorebookImporter
import com.example.character.RoleplayCharacterDraft
import com.example.character.RoleplayPromptEngine
import com.example.character.StagedCharacterCardImport
import com.example.character.toDraft
import com.example.data.local.ChatMessageEntity
import com.example.data.local.ConversationEntity
import com.example.data.local.DownloadHistoryEntity
import com.example.data.local.DownloadedModelEntity
import com.example.data.local.RoleplayCharacterEntity
import com.example.data.local.ThemeMode
import com.example.data.local.WorkstationPreferences
import com.example.documents.DocumentTemplateType
import com.example.documents.DownloadedExportResult
import com.example.documents.WorkspaceDownloadHelper
import com.example.documents.WorkspaceFileInfo
import com.example.hardware.CompatibilityReport
import com.example.hardware.CompatibilityTier
import com.example.hardware.DeviceHardwareSnapshot
import com.example.hardware.InferenceBackendCapability
import com.example.huggingface.HfDiscoveredModel
import com.example.huggingface.HfRepoFile
import com.example.huggingface.ModelSearchQuery
import com.example.huggingface.OllamaModelPreview
import com.example.huggingface.ParamSizeFilter
import com.example.inference.DetectedModelFormat
import com.example.inference.InferenceRuntimeState
import com.example.inference.InferenceSamplerSettings
import com.example.inference.InferenceSpeedMode
import com.example.inference.ModelHeaderDetector
import com.example.security.KeystoreCryptoManager
import com.example.service.LocalInferenceService
import com.example.ui.theme.RoleplayActionColorPreset
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

enum class ModelDiscoverySource(val label: String) {
    HUGGING_FACE("Hugging Face"),
    OLLAMA("Ollama Library")
}

data class ModelsDiscoveryUiState(
    val activeSource: ModelDiscoverySource = ModelDiscoverySource.HUGGING_FACE,
    val query: ModelSearchQuery = ModelSearchQuery(),
    val isSearching: Boolean = false,
    val isLoadingMore: Boolean = false,
    val isInspectingDetail: Boolean = false,
    val fromCache: Boolean = false,
    val nextPageUrls: List<String> = emptyList(),
    val results: List<HfDiscoveredModel> = emptyList(),
    val selectedModelDetail: HfDiscoveredModel? = null,
    val searchError: String? = null,
    val ollamaInput: String = "",
    val isLoadingOllama: Boolean = false,
    val ollamaPreview: OllamaModelPreview? = null,
    val ollamaError: String? = null
) {
    val canLoadMore: Boolean
        get() = nextPageUrls.isNotEmpty()
}

data class VisionDebugOverlay(
    val imageDecodeMs: Long = 0L,
    val imageEncodeMs: Long = 0L,
    val promptTokPerSec: Double = 0.0,
    val genTokPerSec: Double = 0.0,
    val ttftMs: Long = 0L,
    val totalTokens: Int = 0
)

data class StagedFileAttachment(
    val name: String,
    val contentText: String,
    val sizeBytes: Long
)

data class ChatUiState(
    val activeConversationId: Long? = null,
    val streamingReply: String = "",
    val systemPrompt: String = InferenceSamplerSettings.DEFAULT_SYSTEM_PROMPT,
    val temperature: Double = 0.7,
    val topP: Double = 0.95,
    val topK: Int = 40,
    val contextLength: Int = 2048,
    val speedMode: InferenceSpeedMode = InferenceSpeedMode.FAST,
    val error: String? = null,
    val visionEnabled: Boolean = false,
    val supportsVision: Boolean = false,
    val availableMmprojs: List<String> = emptyList(),
    val selectedMmprojPath: String? = null,
    val stagedImageUri: Uri? = null,
    val stagedImagePath: String? = null,
    val stagedImageState: com.example.inference.StagedImageState = com.example.inference.StagedImageState.Idle,
    val stagedFile: StagedFileAttachment? = null,
    val debugOverlay: VisionDebugOverlay? = null
)

data class CharacterStudioUiState(
    val isEditing: Boolean = false,
    val draft: RoleplayCharacterDraft = RoleplayCharacterDraft(),
    val currentStep: Int = 0,
    val showGenerateModal: Boolean = false,
    val isGeneratingAi: Boolean = false,
    val aiGenerateError: String? = null,
    val isParsingCardPng: Boolean = false,
    val stagedCardImport: StagedCharacterCardImport? = null,
    val cardImportError: String? = null
)

data class OpenFileCommand(
    val id: String = UUID.randomUUID().toString(),
    val relativePath: String,
    val uri: Uri,
    val mimeType: String,
    val fileName: String,
    val fallbackFile: File?
)

class WorkstationViewModel(application: Application) : AndroidViewModel(application) {

    private val app = application as LocalMindApplication
    private val db = app.database

    val preferences: StateFlow<WorkstationPreferences> = app.preferencesRepository.preferencesFlow
        .catch { emit(WorkstationPreferences()) }
        .stateIn(viewModelScope, SharingStarted.Eagerly, WorkstationPreferences())

    private val vmExceptionHandler = CoroutineExceptionHandler { _, throwable ->
        runCatching { Log.e("LocalMindVM", "Uncaught coroutine failure in WorkstationViewModel", throwable) }
    }

    private val _hardware = MutableStateFlow(app.hardwareDetector.lightweightInitialSnapshot())
    val hardware: StateFlow<DeviceHardwareSnapshot> = _hardware.asStateFlow()

    val downloadedModels: StateFlow<List<DownloadedModelEntity>> = app.downloadManager.downloadedModelsFlow
        .catch { emit(emptyList()) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val downloadHistory: StateFlow<List<DownloadHistoryEntity>> = app.downloadManager.downloadHistoryFlow
        .catch { emit(emptyList()) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val inferenceState: StateFlow<InferenceRuntimeState> = app.inferenceEngine.state

    private val _modelsUi = MutableStateFlow(ModelsDiscoveryUiState())
    val modelsUi: StateFlow<ModelsDiscoveryUiState> = _modelsUi.asStateFlow()

    private val _chatUi = MutableStateFlow(ChatUiState())
    val chatUi: StateFlow<ChatUiState> = _chatUi.asStateFlow()

    val conversations: StateFlow<List<ConversationEntity>> = db.conversationDao().observeVisible()
        .catch { emit(emptyList()) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val characters: StateFlow<List<RoleplayCharacterEntity>> = db.characterDao().observeAll()
        .catch { emit(emptyList()) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    private val _characterStudio = MutableStateFlow(CharacterStudioUiState())
    val characterStudio: StateFlow<CharacterStudioUiState> = _characterStudio.asStateFlow()

    val activeConversation: StateFlow<ConversationEntity?> = combine(conversations, _chatUi) { list, chat ->
        list.firstOrNull { it.id == chat.activeConversationId }
    }
        .catch { emit(null) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)

    val activeChatCharacter: StateFlow<RoleplayCharacterDraft?> = combine(activeConversation, characters) { conv, chars ->
        val cid = conv?.characterId ?: return@combine null
        chars.firstOrNull { it.id == cid }?.toDraft()
    }
        .catch { emit(null) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    val activeMessages: StateFlow<List<ChatMessageEntity>> = _chatUi
        .flatMapLatest { state ->
            val cid = state.activeConversationId
            if (cid == null) flowOf(emptyList())
            else db.conversationDao().observeVisibleMessages(cid).catch { emit(emptyList()) }
        }
        .catch { emit(emptyList()) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    val activeHiddenMessageCount: StateFlow<Int> = _chatUi
        .flatMapLatest { state ->
            val cid = state.activeConversationId
            if (cid == null) flowOf(0)
            else db.conversationDao().observeHiddenMessageCount(cid).catch { emit(0) }
        }
        .catch { emit(0) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), 0)

    val totalHiddenMessageCount: StateFlow<Int> = db.conversationDao().observeTotalHiddenMessageCount()
        .catch { emit(0) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), 0)

    val totalHiddenThreadCount: StateFlow<Int> = db.conversationDao().observeTotalHiddenThreadCount()
        .catch { emit(0) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), 0)

    private val _workspaceFiles = MutableStateFlow<List<WorkspaceFileInfo>>(emptyList())
    val workspaceFiles: StateFlow<List<WorkspaceFileInfo>> = _workspaceFiles.asStateFlow()

    private val _filePreview = MutableStateFlow<Pair<String, String>?>(null)
    val filePreview: StateFlow<Pair<String, String>?> = _filePreview.asStateFlow()

    private val _exportedDownloads = MutableStateFlow<Map<String, DownloadedExportResult>>(emptyMap())
    val exportedDownloads: StateFlow<Map<String, DownloadedExportResult>> = _exportedDownloads.asStateFlow()

    private val _pendingOpenFile = MutableStateFlow<OpenFileCommand?>(null)
    val pendingOpenFile: StateFlow<OpenFileCommand?> = _pendingOpenFile.asStateFlow()

    private val _snackbarMessage = MutableStateFlow<String?>(null)
    val snackbarMessage: StateFlow<String?> = _snackbarMessage.asStateFlow()

    private val _hasHfTokenSaved = MutableStateFlow(false)
    val hasHfTokenSaved: StateFlow<Boolean> = _hasHfTokenSaved.asStateFlow()

    private var chatJob: Job? = null
    private var loadModelJob: Job? = null
    private var lastLiveChatConvId: Long? = null
    private var lastLiveChatEpoch: Long = -1L

    init {
        refreshHardware()
        refreshWorkspaceFiles()
        viewModelScope.launch(Dispatchers.IO + vmExceptionHandler) {
            _hasHfTokenSaved.value = runCatching {
                !app.cryptoManager.getSecret(KeystoreCryptoManager.KEY_HF_TOKEN).isNullOrBlank()
            }.getOrDefault(false)
        }
        // Periodic telemetry refresh every 4 seconds while ViewModel is active
        viewModelScope.launch(vmExceptionHandler) {
            try {
                while (isActive) {
                    delay(4000)
                    refreshHardware()
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
            }
        }
        // Sync chat sampler defaults from preferences
        viewModelScope.launch(vmExceptionHandler) {
            try {
                preferences.collect { p ->
                    _chatUi.update {
                        it.copy(
                            temperature = p.defaultTemperature,
                            topP = p.defaultTopP,
                            topK = p.defaultTopK,
                            contextLength = p.defaultContextLength,
                            speedMode = p.speedMode
                        )
                    }
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
            }
        }
        // Ensure at least one visible conversation exists and activeConversationId stays valid
        viewModelScope.launch(vmExceptionHandler) {
            try {
                val existing = db.conversationDao().observeVisible()
                existing.collect { list ->
                    if (list.isEmpty()) {
                        val newId = db.conversationDao().insert(
                            ConversationEntity(
                                title = "Local Session 1",
                                modelRepoId = inferenceState.value.activeModel?.repoId ?: "unloaded",
                                systemPrompt = InferenceSamplerSettings.DEFAULT_SYSTEM_PROMPT
                            )
                        )
                        _chatUi.update {
                            it.copy(
                                activeConversationId = newId,
                                systemPrompt = InferenceSamplerSettings.DEFAULT_SYSTEM_PROMPT
                            )
                        }
                    } else {
                        val currentId = _chatUi.value.activeConversationId
                        if (currentId == null || list.none { it.id == currentId }) {
                            _chatUi.update {
                                it.copy(
                                    activeConversationId = list.first().id,
                                    systemPrompt = list.first().systemPrompt
                                )
                            }
                        }
                    }
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
            }
        }
    }

    fun consumeSnackbar() {
        _snackbarMessage.value = null
    }

    fun refreshHardware() {
        viewModelScope.launch(Dispatchers.IO + vmExceptionHandler) {
            runCatching {
                _hardware.value = app.hardwareDetector.collectSnapshot(app.downloadManager.modelsDir)
            }
        }
    }

    fun clearInferenceError() {
        app.inferenceEngine.clearError()
    }

    fun clearSearchError() {
        _modelsUi.update { it.copy(searchError = null) }
    }

    fun clearOllamaError() {
        _modelsUi.update { it.copy(ollamaError = null) }
    }

    fun evaluateDownloadedCompatibility(model: DownloadedModelEntity): CompatibilityReport {
        val localFile = File(model.localPath)
        val runtimeFormat = if (localFile.exists() && localFile.isFile) {
            when (ModelHeaderDetector.detect(localFile)) {
                DetectedModelFormat.Gguf -> com.example.hardware.RuntimeFormatSupport.GGUF
                DetectedModelFormat.LiteRtLm -> com.example.hardware.RuntimeFormatSupport.LITERT_LM
                is DetectedModelFormat.Unsupported -> com.example.hardware.RuntimeFormatSupport.UNSUPPORTED
            }
        } else {
            when {
                model.fileName.endsWith(".gguf", ignoreCase = true) -> com.example.hardware.RuntimeFormatSupport.GGUF
                model.fileName.endsWith(".litertlm", ignoreCase = true) -> com.example.hardware.RuntimeFormatSupport.LITERT_LM
                else -> com.example.hardware.RuntimeFormatSupport.UNSUPPORTED
            }
        }
        val ggufHeader = if (runtimeFormat == com.example.hardware.RuntimeFormatSupport.GGUF && localFile.exists()) {
            com.example.inference.GgufMetadataReader.read(localFile)
        } else null
        val unsupportedGgufReason = if (runtimeFormat == com.example.hardware.RuntimeFormatSupport.GGUF) {
            com.example.inference.GgufMetadataReader.checkRuntimeArchitectureSupport(
                architecture = ggufHeader?.architecture,
                modelNameOrId = "${model.repoId} ${model.fileName}"
            )
        } else null

        val spec = com.example.hardware.ModelSpecForCompatibility(
            modelId = model.repoId,
            displayName = model.displayName,
            architecture = ggufHeader?.architecture ?: model.architecture,
            parameterBillions = model.parameterBillions.takeIf { it > 0.0 },
            quantization = model.quantization,
            weightSizeBytes = model.fileSizeBytes,
            contextLength = preferences.value.defaultContextLength,
            runtimeFormat = runtimeFormat,
            primaryArtifactName = model.fileName,
            requiresConversion = !runtimeFormat.directlyRunnableOnDevice,
            supportsGpuBackend = if (runtimeFormat == com.example.hardware.RuntimeFormatSupport.GGUF) false else model.supportsGpu
        )
        val baseReport = app.compatibilityManager.evaluate(spec, _hardware.value, alreadyDownloaded = true)
        return if (unsupportedGgufReason != null) {
            baseReport.copy(
                tier = CompatibilityTier.RED,
                canRunOnDevice = false,
                reasons = (listOf(unsupportedGgufReason) + baseReport.reasons).distinct()
            )
        } else {
            baseReport
        }
    }

    // ---- Hugging Face Search & Downloads ----

    private var searchModelsJob: Job? = null

    fun updateSearchQuery(transform: (ModelSearchQuery) -> ModelSearchQuery) {
        _modelsUi.update { it.copy(query = transform(it.query)) }
    }

    fun searchModels(forceRefresh: Boolean = false) {
        searchModelsJob?.cancel()
        searchModelsJob = viewModelScope.launch {
            _modelsUi.update { it.copy(isSearching = true, isLoadingMore = false, searchError = null) }
            try {
                val res = app.downloadManager.searchHubModels(
                    query = _modelsUi.value.query,
                    offlineMode = preferences.value.offlineMode,
                    forceRefresh = forceRefresh
                )
                res.fold(
                    onSuccess = { page ->
                        _modelsUi.update {
                            it.copy(
                                isSearching = false,
                                fromCache = page.fromCache,
                                nextPageUrls = page.nextPageUrls,
                                results = page.models.distinctBy { m -> m.repoId }
                            )
                        }
                    },
                    onFailure = { err ->
                        _modelsUi.update {
                            it.copy(
                                isSearching = false,
                                nextPageUrls = emptyList(),
                                searchError = err.message ?: "Search failed"
                            )
                        }
                    }
                )
            } catch (ce: kotlinx.coroutines.CancellationException) {
                throw ce
            } catch (t: Throwable) {
                _modelsUi.update {
                    it.copy(isSearching = false, searchError = t.message ?: "Search interrupted")
                }
            }
        }
    }

    fun loadMoreModels() {
        val current = _modelsUi.value
        if (current.isSearching || current.isLoadingMore || current.nextPageUrls.isEmpty()) return
        viewModelScope.launch {
            _modelsUi.update { it.copy(isLoadingMore = true, searchError = null) }
            try {
                val res = app.downloadManager.loadMoreHubModels(
                    query = _modelsUi.value.query,
                    nextPageUrls = _modelsUi.value.nextPageUrls,
                    existingModels = _modelsUi.value.results,
                    offlineMode = preferences.value.offlineMode
                )
                res.fold(
                    onSuccess = { page ->
                        _modelsUi.update {
                            it.copy(
                                isLoadingMore = false,
                                nextPageUrls = page.nextPageUrls,
                                results = page.models.distinctBy { m -> m.repoId }
                            )
                        }
                    },
                    onFailure = { err ->
                        _modelsUi.update { it.copy(isLoadingMore = false) }
                        _snackbarMessage.value = err.message ?: "Failed to load more models"
                    }
                )
            } catch (ce: kotlinx.coroutines.CancellationException) {
                throw ce
            } catch (t: Throwable) {
                _modelsUi.update { it.copy(isLoadingMore = false) }
                _snackbarMessage.value = t.message ?: "Failed to load more models"
            }
        }
    }

    fun inspectModel(model: HfDiscoveredModel) {
        val needsDetailFetch = !model.hasDetailedFileSizes || model.modelCardExcerpt == null
        _modelsUi.update {
            it.copy(
                selectedModelDetail = model,
                isInspectingDetail = needsDetailFetch && !preferences.value.offlineMode
            )
        }
        viewModelScope.launch {
            val res = app.downloadManager.inspectModelDetails(
                repoId = model.repoId,
                offlineMode = preferences.value.offlineMode,
                preferredFileName = model.selectedRuntimeFile?.fileName
            )
            res.fold(
                onSuccess = { enriched ->
                    _modelsUi.update { state ->
                        val updatedList = state.results.map { item ->
                            if (item.repoId == enriched.repoId) enriched else item
                        }
                        val updatedDetail = if (state.selectedModelDetail?.repoId == enriched.repoId) {
                            enriched
                        } else {
                            state.selectedModelDetail
                        }
                        state.copy(
                            isInspectingDetail = false,
                            results = updatedList,
                            selectedModelDetail = updatedDetail
                        )
                    }
                },
                onFailure = {
                    _modelsUi.update { it.copy(isInspectingDetail = false) }
                }
            )
        }
    }

    fun selectModelRuntimeFile(model: HfDiscoveredModel, file: HfRepoFile) {
        viewModelScope.launch {
            val updated = app.downloadManager.selectRuntimeFile(model, file)
            _modelsUi.update { state ->
                val updatedList = state.results.map { item ->
                    if (item.repoId == updated.repoId) updated else item
                }
                val updatedDetail = if (state.selectedModelDetail?.repoId == updated.repoId) {
                    updated
                } else {
                    state.selectedModelDetail
                }
                state.copy(results = updatedList, selectedModelDetail = updatedDetail)
            }
        }
    }

    fun dismissModelDetail() {
        _modelsUi.update { it.copy(selectedModelDetail = null, isInspectingDetail = false) }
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

    fun setDiscoverySource(source: ModelDiscoverySource) {
        _modelsUi.update { it.copy(activeSource = source) }
    }

    fun updateOllamaInput(input: String) {
        _modelsUi.update { it.copy(ollamaInput = input, ollamaError = null) }
    }

    fun lookupOllamaModel(forceRefresh: Boolean = false) {
        val raw = _modelsUi.value.ollamaInput
        viewModelScope.launch {
            _modelsUi.update { it.copy(isLoadingOllama = true, ollamaError = null) }
            val res = app.downloadManager.inspectOllamaModel(
                rawNameTag = raw,
                offlineMode = preferences.value.offlineMode,
                forceRefresh = forceRefresh
            )
            res.fold(
                onSuccess = { preview ->
                    _modelsUi.update {
                        it.copy(
                            isLoadingOllama = false,
                            ollamaPreview = preview,
                            ollamaError = null
                        )
                    }
                },
                onFailure = { err ->
                    _modelsUi.update {
                        it.copy(
                            isLoadingOllama = false,
                            ollamaPreview = null,
                            ollamaError = err.message ?: "Failed to inspect Ollama model."
                        )
                    }
                }
            )
        }
    }

    fun downloadOllamaModel(preview: OllamaModelPreview) {
        viewModelScope.launch {
            val res = app.downloadManager.enqueueOllamaDownload(preview, preferences.value.offlineMode)
            res.fold(
                onSuccess = { _snackbarMessage.value = "Download queued: ${preview.reference}" },
                onFailure = { _snackbarMessage.value = it.message ?: "Ollama download blocked" }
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

    fun deleteDownloadHistory(item: DownloadHistoryEntity) {
        viewModelScope.launch {
            app.downloadManager.deleteDownloadHistoryEntry(item)
            _snackbarMessage.value = "Removed ${item.fileName} from download history."
        }
    }

    fun clearDownloadHistory() {
        viewModelScope.launch {
            val removed = app.downloadManager.clearDownloadHistory()
            _snackbarMessage.value = if (removed > 0) {
                "Cleared $removed download history entry(s)."
            } else {
                "Only active downloads remain in queue."
            }
        }
    }

    fun downloadMissingMmproj(model: DownloadedModelEntity) {
        viewModelScope.launch {
            val res = app.downloadManager.enqueueMissingMmprojForDownloaded(
                model = model,
                offlineMode = preferences.value.offlineMode
            )
            res.fold(
                onSuccess = { msg -> _snackbarMessage.value = msg },
                onFailure = { err -> _snackbarMessage.value = err.message ?: "Failed to fetch vision projector (mmproj)." }
            )
        }
    }

    fun deleteDownloadedModel(model: DownloadedModelEntity) {
        viewModelScope.launch {
            if (inferenceState.value.activeModel?.repoId == model.repoId) {
                app.inferenceEngine.unloadModel()
                resetVisionUiState()
            }
            app.downloadManager.deleteModel(model)
            refreshHardware()
            _snackbarMessage.value = "Deleted ${model.displayName}"
        }
    }

    // ---- LiteRT-LM Model Loading & Offline Chat ----

    fun loadModel(
        model: DownloadedModelEntity,
        preferredBackend: InferenceBackendCapability? = null,
        forceVisionEnabled: Boolean? = null
    ) {
        loadModelJob?.cancel()
        app.inferenceEngine.clearError()
        _chatUi.update { it.copy(error = null) }
        loadModelJob = viewModelScope.launch {
            val settings = InferenceSamplerSettings(
                systemPrompt = _chatUi.value.systemPrompt,
                temperature = _chatUi.value.temperature,
                topP = _chatUi.value.topP,
                topK = _chatUi.value.topK,
                contextLength = _chatUi.value.contextLength,
                speedMode = _chatUi.value.speedMode
            )
            val modelFile = File(model.localPath)
            val format = ModelHeaderDetector.detect(modelFile)
            val availableMmprojs = if (format == DetectedModelFormat.Gguf) {
                com.example.inference.LlamaCppRunner.findAvailableMmprojs(modelFile).map { it.absolutePath }
            } else emptyList()

            val hasVisionCapability = when (format) {
                DetectedModelFormat.Gguf -> availableMmprojs.isNotEmpty()
                DetectedModelFormat.LiteRtLm -> runCatching {
                    com.google.ai.edge.litertlm.ModelInfo.from(modelFile.absolutePath).use { it.inputModalities().vision }
                }.getOrDefault(false)
                else -> false
            }

            val isSameModel = inferenceState.value.activeModel?.localPath == model.localPath
            val resolvedVisionEnabled = when {
                !hasVisionCapability -> false
                forceVisionEnabled != null -> forceVisionEnabled
                isSameModel -> _chatUi.value.visionEnabled
                else -> true
            }

            val currentSelectedValid = _chatUi.value.selectedMmprojPath
                ?.takeIf { availableMmprojs.contains(it) }
            val defaultMmprojPath = currentSelectedValid
                ?: com.example.inference.LlamaCppRunner.findMatchingMmproj(modelFile)?.absolutePath
                ?: availableMmprojs.firstOrNull()

            val chosenMmproj = if (format == DetectedModelFormat.Gguf && resolvedVisionEnabled) {
                defaultMmprojPath?.let { File(it) }
            } else null

            _chatUi.update {
                it.copy(
                    supportsVision = hasVisionCapability,
                    visionEnabled = resolvedVisionEnabled,
                    availableMmprojs = availableMmprojs,
                    selectedMmprojPath = defaultMmprojPath
                )
            }

            val res = app.inferenceEngine.loadModel(model, settings, preferredBackend, chosenMmproj)
            res.fold(
                onSuccess = { backend ->
                    db.downloadedModelDao().markLoaded(model.repoId, System.currentTimeMillis())
                    app.preferencesRepository.setActiveModelRepoId(model.repoId)
                    refreshHardware()
                    _chatUi.update { it.copy(error = null) }
                    val loadMs = inferenceState.value.metrics.lastLoadTimeMs
                    val timeHint = if (loadMs > 0L) " (${"%.1f".format(loadMs / 1000.0)}s)" else ""
                    val visionHint = if (resolvedVisionEnabled) " · Vision ON" else ""
                    _snackbarMessage.value = "Loaded ${model.displayName} on ${backend.label}$visionHint$timeHint"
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
            resetVisionUiState()
            refreshHardware()
            _snackbarMessage.value = "Model unloaded and RAM released."
        }
    }

    private fun resetVisionUiState() {
        _chatUi.update {
            it.copy(
                supportsVision = false,
                visionEnabled = false,
                availableMmprojs = emptyList(),
                selectedMmprojPath = null,
                stagedImageUri = null,
                stagedImagePath = null,
                stagedImageState = com.example.inference.StagedImageState.Idle,
                stagedFile = null,
                debugOverlay = null
            )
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
                    contextLength = _chatUi.value.contextLength,
                    speedMode = _chatUi.value.speedMode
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
                    contextLength = _chatUi.value.contextLength,
                    speedMode = _chatUi.value.speedMode
                )
            )
        }
    }

    fun updateChatSettings(systemPrompt: String, temperature: Double, topP: Double, topK: Int, contextLength: Int) {
        viewModelScope.launch {
            val prevCtx = _chatUi.value.contextLength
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
            val activeModel = inferenceState.value.activeModel
            if (prevCtx != contextLength && activeModel != null && inferenceState.value.isReady && !inferenceState.value.isGenerating) {
                loadModel(activeModel, null)
                _snackbarMessage.value = "Context updated ($contextLength tokens); reloading model…"
            } else {
                app.inferenceEngine.resetConversation(
                    InferenceSamplerSettings(
                        systemPrompt = systemPrompt,
                        temperature = temperature,
                        topP = topP,
                        topK = topK,
                        contextLength = contextLength,
                        speedMode = _chatUi.value.speedMode
                    )
                )
                _snackbarMessage.value = "Inference parameters updated."
            }
        }
    }

    fun hideCurrentChatMessages() {
        val cid = _chatUi.value.activeConversationId ?: return
        viewModelScope.launch {
            val visibleCount = withContext(Dispatchers.IO) {
                val count = db.conversationDao().getMessagesOnce(cid).count { !it.isHidden }
                db.conversationDao().hideMessagesInConversation(cid)
                count
            }
            _chatUi.update { it.copy(streamingReply = "", error = null) }
            _snackbarMessage.value = if (visibleCount > 0) {
                "Hidden $visibleCount message(s) from UI; kept in AI memory."
            } else {
                "No visible messages to hide."
            }
        }
    }

    fun hideCurrentConversationThread() {
        val cid = _chatUi.value.activeConversationId ?: return
        viewModelScope.launch {
            if (inferenceState.value.isGenerating) {
                stopChatGeneration()
            }
            val now = System.currentTimeMillis()
            val nextVisible = withContext(Dispatchers.IO) {
                db.conversationDao().hideMessagesInConversation(cid)
                db.conversationDao().hideConversation(cid, now)
                conversations.value.firstOrNull { it.id != cid && !it.isHidden }
            }
            lastLiveChatConvId = null
            _chatUi.update {
                it.copy(
                    activeConversationId = nextVisible?.id,
                    systemPrompt = nextVisible?.systemPrompt ?: InferenceSamplerSettings.DEFAULT_SYSTEM_PROMPT,
                    streamingReply = "",
                    error = null
                )
            }
            app.inferenceEngine.resetConversation(
                InferenceSamplerSettings(
                    systemPrompt = nextVisible?.systemPrompt ?: InferenceSamplerSettings.DEFAULT_SYSTEM_PROMPT,
                    temperature = _chatUi.value.temperature,
                    topP = _chatUi.value.topP,
                    topK = _chatUi.value.topK,
                    contextLength = _chatUi.value.contextLength
                )
            )
            _snackbarMessage.value = "Thread hidden from UI; character memory preserved."
        }
    }

    fun clearCurrentChatHistory(deleteHidden: Boolean) {
        val cid = _chatUi.value.activeConversationId ?: return
        viewModelScope.launch {
            if (inferenceState.value.isGenerating) {
                stopChatGeneration()
            }
            withContext(Dispatchers.IO) {
                if (deleteHidden) {
                    db.conversationDao().clearMessages(cid)
                } else {
                    db.conversationDao().clearVisibleMessages(cid)
                }
            }
            lastLiveChatConvId = null
            _chatUi.update { it.copy(streamingReply = "", error = null) }
            app.inferenceEngine.resetConversation(
                InferenceSamplerSettings(
                    systemPrompt = _chatUi.value.systemPrompt,
                    temperature = _chatUi.value.temperature,
                    topP = _chatUi.value.topP,
                    topK = _chatUi.value.topK,
                    contextLength = _chatUi.value.contextLength
                )
            )
            _snackbarMessage.value = if (deleteHidden) {
                "Cleared current chat and hidden history."
            } else {
                "Cleared visible messages; hidden history kept in AI memory."
            }
        }
    }

    fun clearAllChatsAndThreads(deleteHidden: Boolean) {
        viewModelScope.launch {
            if (inferenceState.value.isGenerating) {
                stopChatGeneration()
            }
            val newId = withContext(Dispatchers.IO) {
                val now = System.currentTimeMillis()
                if (deleteHidden) {
                    db.conversationDao().deleteAllMessages()
                    db.conversationDao().deleteAllConversations()
                } else {
                    db.conversationDao().deleteAllVisibleMessages()
                    db.conversationDao().markConversationsWithHiddenMessagesAsHidden(now)
                    db.conversationDao().deleteAllVisibleConversations()
                }
                db.conversationDao().insert(
                    ConversationEntity(
                        title = "Local Session 1",
                        modelRepoId = inferenceState.value.activeModel?.repoId ?: "unloaded",
                        systemPrompt = InferenceSamplerSettings.DEFAULT_SYSTEM_PROMPT,
                        createdAtMs = now,
                        updatedAtMs = now
                    )
                )
            }
            lastLiveChatConvId = null
            _chatUi.update {
                it.copy(
                    activeConversationId = newId,
                    systemPrompt = InferenceSamplerSettings.DEFAULT_SYSTEM_PROMPT,
                    streamingReply = "",
                    error = null
                )
            }
            app.inferenceEngine.resetConversation(
                InferenceSamplerSettings(
                    systemPrompt = InferenceSamplerSettings.DEFAULT_SYSTEM_PROMPT,
                    temperature = _chatUi.value.temperature,
                    topP = _chatUi.value.topP,
                    topK = _chatUi.value.topK,
                    contextLength = _chatUi.value.contextLength
                )
            )
            _snackbarMessage.value = if (deleteHidden) {
                "Cleared all chats, threads, and hidden history."
            } else {
                "Cleared all visible chats and threads; hidden history preserved."
            }
        }
    }

    fun deleteAllHiddenHistory() {
        viewModelScope.launch {
            if (inferenceState.value.isGenerating) {
                stopChatGeneration()
            }
            val cid = _chatUi.value.activeConversationId
            withContext(Dispatchers.IO) {
                db.conversationDao().deleteAllHiddenMessages()
                db.conversationDao().deleteAllHiddenConversations()
            }
            lastLiveChatConvId = null
            val visibleMsgs = if (cid != null) {
                withContext(Dispatchers.IO) {
                    db.conversationDao().getMessagesOnce(cid).filter { !it.isHidden }
                }
            } else {
                emptyList()
            }
            val greeting = visibleMsgs.singleOrNull { it.role == "assistant" }?.content
            app.inferenceEngine.resetConversation(
                settings = InferenceSamplerSettings(
                    systemPrompt = _chatUi.value.systemPrompt,
                    temperature = _chatUi.value.temperature,
                    topP = _chatUi.value.topP,
                    topK = _chatUi.value.topK,
                    contextLength = _chatUi.value.contextLength
                ),
                initialAssistantGreeting = greeting
            )
            _snackbarMessage.value = "Deleted all hidden history from storage and memory."
        }
    }

    fun deleteConversationThread(conv: ConversationEntity) {
        viewModelScope.launch {
            if (inferenceState.value.isGenerating && _chatUi.value.activeConversationId == conv.id) {
                stopChatGeneration()
            }
            withContext(Dispatchers.IO) {
                db.conversationDao().deleteById(conv.id)
            }
            if (_chatUi.value.activeConversationId == conv.id) {
                lastLiveChatConvId = null
                _chatUi.update { it.copy(activeConversationId = null, streamingReply = "", error = null) }
                app.inferenceEngine.resetConversation(
                    InferenceSamplerSettings(
                        systemPrompt = InferenceSamplerSettings.DEFAULT_SYSTEM_PROMPT,
                        temperature = _chatUi.value.temperature,
                        topP = _chatUi.value.topP,
                        topK = _chatUi.value.topK,
                        contextLength = _chatUi.value.contextLength
                    )
                )
            }
            _snackbarMessage.value = "Deleted thread \"${conv.title}\"."
        }
    }

    fun stageImageForChat(uri: Uri) {
        _chatUi.update {
            it.copy(
                stagedImageUri = uri,
                stagedImagePath = null,
                stagedImageState = com.example.inference.StagedImageState.Preparing("Preparing image…"),
                error = null
            )
        }
        viewModelScope.launch(Dispatchers.IO + vmExceptionHandler) {
            try {
                val preprocessed = com.example.inference.ImagePreprocessor.preprocess(app, uri)
                val durableFile = com.example.inference.ImagePreprocessor.persistChatImage(app, preprocessed)
                _chatUi.update {
                    it.copy(
                        stagedImagePath = durableFile.absolutePath,
                        stagedImageState = com.example.inference.StagedImageState.Ready(preprocessed),
                        debugOverlay = VisionDebugOverlay(imageDecodeMs = preprocessed.decodeMs)
                    )
                }
            } catch (t: Throwable) {
                _chatUi.update {
                    it.copy(
                        stagedImagePath = null,
                        stagedImageState = com.example.inference.StagedImageState.Error(t.message ?: "Failed to prepare image"),
                        error = "Failed to attach image: ${t.message ?: t::class.java.simpleName}"
                    )
                }
            }
        }
    }

    fun removeStagedImage() {
        _chatUi.update {
            it.copy(
                stagedImageUri = null,
                stagedImagePath = null,
                stagedImageState = com.example.inference.StagedImageState.Idle
            )
        }
    }

    fun stageFileForChat(uri: Uri) {
        viewModelScope.launch(Dispatchers.IO + vmExceptionHandler) {
            val mime = runCatching { app.contentResolver.getType(uri) }.getOrNull().orEmpty().lowercase()
            val meta = queryUriMetadata(uri)
            val displayName = meta.first
            val sizeBytes = meta.second
            val lowerName = displayName.lowercase()

            if (mime.startsWith("image/") ||
                lowerName.endsWith(".jpg") || lowerName.endsWith(".jpeg") ||
                lowerName.endsWith(".png") || lowerName.endsWith(".webp") ||
                lowerName.endsWith(".bmp") || lowerName.endsWith(".gif")
            ) {
                stageImageForChat(uri)
                return@launch
            }

            try {
                val extracted = extractFileAttachmentText(uri, displayName, mime)
                if (extracted.isBlank()) {
                    _chatUi.update { it.copy(error = "Selected file '$displayName' contains no readable text.") }
                    return@launch
                }
                val clipped = if (extracted.length > MAX_ATTACHED_FILE_CHARS) {
                    extracted.take(MAX_ATTACHED_FILE_CHARS) + "\n...[truncated]"
                } else {
                    extracted
                }
                _chatUi.update {
                    it.copy(
                        stagedFile = StagedFileAttachment(
                            name = displayName,
                            contentText = clipped,
                            sizeBytes = sizeBytes
                        ),
                        error = null
                    )
                }
            } catch (t: Throwable) {
                _chatUi.update {
                    it.copy(error = "Could not read '$displayName': ${t.message ?: t::class.java.simpleName}")
                }
            }
        }
    }

    fun removeStagedFile() {
        _chatUi.update { it.copy(stagedFile = null) }
    }

    private fun queryUriMetadata(uri: Uri): Pair<String, Long> {
        var name = uri.lastPathSegment?.substringAfterLast('/') ?: "attachment"
        var size = 0L
        runCatching {
            app.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    val nameIdx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    val sizeIdx = c.getColumnIndex(OpenableColumns.SIZE)
                    if (nameIdx >= 0 && !c.isNull(nameIdx)) name = c.getString(nameIdx)
                    if (sizeIdx >= 0 && !c.isNull(sizeIdx)) size = c.getLong(sizeIdx)
                }
            }
        }
        return name to size
    }

    private fun extractFileAttachmentText(uri: Uri, name: String, mime: String): String {
        val ext = name.substringAfterLast('.', "").lowercase()
        val tempFile = File(app.cacheDir, "chat_attach_${System.currentTimeMillis()}.$ext")
        try {
            app.contentResolver.openInputStream(uri)?.use { input ->
                tempFile.outputStream().use { out -> input.copyTo(out) }
            } ?: error("Cannot open selected file.")

            return when {
                ext == "pdf" || mime == "application/pdf" ->
                    app.pdfEngine.extractText(tempFile)
                ext == "docx" || mime.contains("wordprocessingml") ->
                    app.wordEngine.readParagraphs(tempFile).joinToString("\n\n")
                ext == "xlsx" || mime.contains("spreadsheetml") ->
                    app.excelEngine.readWorkbook(tempFile).joinToString("\n\n") { sheet ->
                        "Sheet: ${sheet.name}\n" + sheet.rows.joinToString("\n") { r ->
                            r.joinToString(" | ") { it.value }
                        }
                    }
                else -> {
                    val bytes = tempFile.readBytes().take(64 * 1024).toByteArray()
                    val binaryBytes = bytes.count { it == 0.toByte() }
                    if (binaryBytes > 8) {
                        error("Binary file format '.$ext' is not readable as text or image.")
                    }
                    bytes.toString(Charsets.UTF_8)
                }
            }
        } finally {
            runCatching { tempFile.delete() }
        }
    }

    fun toggleVisionEnabled(enabled: Boolean) {
        val activeModel = inferenceState.value.activeModel
        if (enabled && activeModel != null) {
            val modelFile = File(activeModel.localPath)
            val mmproj = _chatUi.value.selectedMmprojPath?.let { File(it) }
            val safety = com.example.inference.VisionMemoryManager.evaluateLoadSafety(
                context = app,
                modelFile = modelFile,
                mmprojFile = mmproj,
                contextLength = _chatUi.value.contextLength,
                isVisionEnabled = true
            )
            if (!safety.fitsSafely && safety.warningMessage != null) {
                _chatUi.update { it.copy(error = safety.warningMessage) }
            }
        }
        val prev = _chatUi.value.visionEnabled
        _chatUi.update { it.copy(visionEnabled = enabled) }
        if (prev != enabled && activeModel != null && inferenceState.value.isReady && !inferenceState.value.isGenerating &&
            ModelHeaderDetector.detect(File(activeModel.localPath)) == DetectedModelFormat.Gguf
        ) {
            loadModel(activeModel, null, forceVisionEnabled = enabled)
        }
    }

    fun selectMmproj(path: String) {
        val prev = _chatUi.value.selectedMmprojPath
        _chatUi.update { it.copy(selectedMmprojPath = path) }
        val activeModel = inferenceState.value.activeModel
        if (prev != path && _chatUi.value.visionEnabled && activeModel != null &&
            inferenceState.value.isReady && !inferenceState.value.isGenerating
        ) {
            loadModel(activeModel, null, forceVisionEnabled = true)
        }
    }

    fun sendChatMessage(text: String) {
        val trimmed = text.trim()
        val uiSnapshot = _chatUi.value
        val attachedImagePath = uiSnapshot.stagedImagePath
        val attachedFile = uiSnapshot.stagedFile
        val decodeDurationMs = (uiSnapshot.stagedImageState as? com.example.inference.StagedImageState.Ready)?.preprocessed?.decodeMs ?: 0L

        if (uiSnapshot.stagedImageState is com.example.inference.StagedImageState.Preparing) {
            _chatUi.update { it.copy(error = "Image is still preparing — wait a second and tap Send again.") }
            return
        }
        if (trimmed.isEmpty() && attachedImagePath == null && attachedFile == null) return
        if (inferenceState.value.isGenerating) {
            runCatching { Log.w("LocalMindChat", "sendChatMessage rejected: previous generation still active") }
            _chatUi.update {
                it.copy(error = "Still generating previous reply — tap Stop before sending another message.")
            }
            return
        }
        if (!inferenceState.value.isReady) {
            val notReadyMsg = inferenceState.value.lastError ?: if (inferenceState.value.isLoading) {
                "Model is still loading — wait until loading finishes."
            } else {
                "No local model loaded yet. Tap the model pill above to load one."
            }
            runCatching { Log.w("LocalMindChat", "sendChatMessage blocked: $notReadyMsg") }
            _chatUi.update { it.copy(error = notReadyMsg) }
            return
        }

        // Clear staged attachments immediately on send so composer returns to clean input
        _chatUi.update {
            it.copy(
                stagedImageUri = null,
                stagedImagePath = null,
                stagedImageState = com.example.inference.StagedImageState.Idle,
                stagedFile = null
            )
        }

        app.inferenceEngine.clearError()
        chatJob?.cancel()
        val startMs = System.currentTimeMillis()
        val accumulator = StringBuilder()
        val userDisplayText = buildString {
            if (attachedFile != null) {
                append("[Attached File: ${attachedFile.name}]")
                if (trimmed.isNotEmpty()) append('\n')
            }
            if (trimmed.isNotEmpty()) {
                append(trimmed)
            } else if (attachedImagePath != null && attachedFile == null) {
                append("Describe this image.")
            }
        }
        val effectiveText = buildString {
            if (attachedFile != null) {
                append("[Attached File: ${attachedFile.name}]\n")
                append(attachedFile.contentText)
                append("\n\n")
            }
            append(trimmed.ifEmpty {
                when {
                    attachedImagePath != null -> "Describe this image."
                    attachedFile != null -> "Summarize or analyze the attached file above."
                    else -> ""
                }
            })
        }

        chatJob = viewModelScope.launch(vmExceptionHandler) {
            var activeCid = _chatUi.value.activeConversationId
            try {
                val now = System.currentTimeMillis()
                val resolvedCid = activeCid ?: conversations.value.firstOrNull()?.id ?: withContext(Dispatchers.IO) {
                    db.conversationDao().insert(
                        ConversationEntity(
                            title = effectiveText.take(36),
                            modelRepoId = inferenceState.value.activeModel?.repoId ?: "unloaded",
                            systemPrompt = _chatUi.value.systemPrompt,
                            createdAtMs = now,
                            updatedAtMs = now
                        )
                    )
                }.also { createdId ->
                    _chatUi.update { it.copy(activeConversationId = createdId) }
                }
                activeCid = resolvedCid

                val priorMessages = withContext(Dispatchers.IO) {
                    db.conversationDao().getMessagesOnce(resolvedCid)
                }
                val conv = withContext(Dispatchers.IO) {
                    db.conversationDao().getById(resolvedCid)
                }
                val characterDraft = conv?.characterId?.let { charId ->
                    withContext(Dispatchers.IO) { db.characterDao().getById(charId)?.toDraft() }
                }
                val hiddenCharacterMessages = conv?.characterId?.let { charId ->
                    withContext(Dispatchers.IO) {
                        db.conversationDao().getHiddenCharacterMessages(charId)
                            .filter { it.conversationId != resolvedCid }
                    }
                }.orEmpty()
                val userName = conv?.userPersonaName?.takeIf { it.isNotBlank() } ?: "User"
                val currentEpoch = inferenceState.value.conversationEpoch
                val needsHistoryReplay = priorMessages.isNotEmpty() &&
                    (lastLiveChatConvId != resolvedCid || lastLiveChatEpoch != currentEpoch)

                withContext(Dispatchers.IO) {
                    db.conversationDao().insertMessage(
                        ChatMessageEntity(
                            conversationId = resolvedCid,
                            role = "user",
                            content = userDisplayText,
                            imagePath = attachedImagePath,
                            createdAtMs = now
                        )
                    )
                    if (priorMessages.none { !it.isHidden } && conv?.characterId == null) {
                        db.conversationDao().updateTitleAndTime(resolvedCid, userDisplayText.take(36), now)
                    }
                }

                val promptForModel = buildModelPromptWithHistory(
                    userText = effectiveText,
                    characterDraft = characterDraft,
                    userName = userName,
                    priorMessages = priorMessages,
                    hiddenCharacterMessages = hiddenCharacterMessages,
                    needsHistoryReplay = needsHistoryReplay
                )
                val effectiveSysPrompt = conv?.systemPrompt?.takeIf { it.isNotBlank() } ?: _chatUi.value.systemPrompt

                runCatching {
                    Log.i(
                        "LocalMindChat",
                        "sendChatMessage start | cid=$resolvedCid | char=${characterDraft?.displayName ?: "chat"} | " +
                            "model=${inferenceState.value.activeModel?.displayName} | backend=${inferenceState.value.activeBackend} | " +
                            "hasImage=${attachedImagePath != null} | promptChars=${promptForModel.length}"
                    )
                }

                _chatUi.update { it.copy(streamingReply = "", error = null) }
                runCatching {
                    LocalInferenceService.start(app, "LocalMind AI Chat", "Generating local response...")
                }.onFailure { svcErr ->
                    runCatching { Log.w("LocalMindChat", "LocalInferenceService.start skipped: ${svcErr.message}") }
                }

                val settings = InferenceSamplerSettings(
                    systemPrompt = effectiveSysPrompt,
                    temperature = _chatUi.value.temperature,
                    topP = _chatUi.value.topP,
                    topK = _chatUi.value.topK,
                    contextLength = _chatUi.value.contextLength,
                    speedMode = _chatUi.value.speedMode
                )
                var loggedFirstChunk = false
                var lastFlushMs = 0L
                var tokenCount = 0
                val batchIntervalMs = 40L // Batch token updates every 40 ms to throttle UI recomposition
                var firstTokenTimestamp: Long? = null

                val attachedImageFile = attachedImagePath?.let { File(it) }?.takeIf { it.exists() }
                app.inferenceEngine.generateStreaming(promptForModel, settings, attachedImageFile).collect { chunk ->
                    if (!loggedFirstChunk && chunk.isNotEmpty()) {
                        loggedFirstChunk = true
                        firstTokenTimestamp = System.currentTimeMillis()
                        runCatching {
                            Log.i(
                                "LocalMindChat",
                                "sendChatMessage first chunk | cid=$resolvedCid | ttftMs=${firstTokenTimestamp!! - startMs}"
                            )
                        }
                    }
                    accumulator.append(chunk)
                    tokenCount++
                    val nowMs = System.currentTimeMillis()
                    if (nowMs - lastFlushMs >= batchIntervalMs) {
                        lastFlushMs = nowMs
                        _chatUi.update { it.copy(streamingReply = accumulator.toString()) }
                    }
                }
                // Flush final text
                _chatUi.update { it.copy(streamingReply = accumulator.toString()) }

                lastLiveChatConvId = resolvedCid
                lastLiveChatEpoch = inferenceState.value.conversationEpoch

                val totalDuration = (System.currentTimeMillis() - startMs).coerceAtLeast(1L)
                val ttftMs = firstTokenTimestamp?.let { it - startMs } ?: totalDuration
                val genDurationSec = (totalDuration - ttftMs).coerceAtLeast(1L) / 1000.0
                val genTokPerSec = if (genDurationSec > 0) tokenCount / genDurationSec else 0.0
                val promptTokPerSec = if (ttftMs > 0) (promptForModel.length / 4.0) / (ttftMs / 1000.0) else 0.0

                _chatUi.update {
                    it.copy(
                        debugOverlay = VisionDebugOverlay(
                            imageDecodeMs = decodeDurationMs,
                            imageEncodeMs = if (attachedImageFile != null) 16L else 0L,
                            promptTokPerSec = promptTokPerSec,
                            genTokPerSec = genTokPerSec,
                            ttftMs = ttftMs,
                            totalTokens = tokenCount
                        )
                    )
                }

                val reply = accumulator.toString().trim()
                if (reply.isNotEmpty()) {
                    withContext(Dispatchers.IO) {
                        db.conversationDao().insertMessage(
                            ChatMessageEntity(
                                conversationId = resolvedCid,
                                role = "assistant",
                                content = reply,
                                tokenCount = reply.split(Regex("\\s+")).size,
                                inferenceMs = System.currentTimeMillis() - startMs
                            )
                        )
                    }
                    _chatUi.update { it.copy(streamingReply = "") }
                    runCatching {
                        Log.i(
                            "LocalMindChat",
                            "sendChatMessage saved reply | cid=$resolvedCid | chars=${reply.length} | elapsedMs=${System.currentTimeMillis() - startMs}"
                        )
                    }
                } else {
                    val emptyMsg = inferenceState.value.lastError
                        ?: "Model returned an empty response. Try sending again, lowering context length to 1024, or switching models."
                    runCatching { Log.w("LocalMindChat", "sendChatMessage empty reply | cid=$resolvedCid | $emptyMsg") }
                    _chatUi.update { it.copy(error = emptyMsg) }
                }
            } catch (tce: TimeoutCancellationException) {
                val msg = tce.message ?: "Model timed out without responding. Try lowering Context Window to 1024 or shortening the prompt."
                runCatching { Log.e("LocalMindChat", "sendChatMessage timeout | cid=$activeCid | $msg", tce) }
                val partial = accumulator.toString().trim()
                if (partial.isNotEmpty() && activeCid != null) {
                    withContext(Dispatchers.IO) {
                        db.conversationDao().insertMessage(
                            ChatMessageEntity(
                                conversationId = activeCid,
                                role = "assistant",
                                content = "$partial\n[Timed out]",
                                inferenceMs = System.currentTimeMillis() - startMs
                            )
                        )
                    }
                }
                _chatUi.update { it.copy(error = msg) }
            } catch (ce: CancellationException) {
                runCatching {
                    Log.i(
                        "LocalMindChat",
                        "sendChatMessage cancelled | cid=$activeCid | partialChars=${accumulator.length}"
                    )
                }
                val partial = accumulator.toString().trim()
                if (partial.isNotEmpty() && activeCid != null) {
                    withContext(Dispatchers.IO) {
                        db.conversationDao().insertMessage(
                            ChatMessageEntity(
                                conversationId = activeCid,
                                role = "assistant",
                                content = "$partial\n[Stopped]",
                                inferenceMs = System.currentTimeMillis() - startMs
                            )
                        )
                    }
                }
                throw ce
            } catch (t: Throwable) {
                val errMsg = t.message?.takeIf { it.isNotBlank() }
                    ?: "Generation failed (${t::class.java.simpleName})."
                runCatching { Log.e("LocalMindChat", "sendChatMessage failed | cid=$activeCid | $errMsg", t) }
                val partial = accumulator.toString().trim()
                if (partial.isNotEmpty() && activeCid != null) {
                    withContext(Dispatchers.IO) {
                        db.conversationDao().insertMessage(
                            ChatMessageEntity(
                                conversationId = activeCid,
                                role = "assistant",
                                content = "$partial\n[Stopped: $errMsg]",
                                inferenceMs = System.currentTimeMillis() - startMs
                            )
                        )
                    }
                }
                _chatUi.update { it.copy(error = errMsg) }
            } finally {
                _chatUi.update { it.copy(streamingReply = "") }
                runCatching { LocalInferenceService.stop(app) }
            }
        }
    }

    fun stopChatGeneration() {
        app.inferenceEngine.stopGeneration()
        chatJob?.cancel()
        runCatching { LocalInferenceService.stop(app) }
    }

    fun clearChatError() {
        _chatUi.update { it.copy(error = null) }
        app.inferenceEngine.clearError()
    }

    /**
     * Prepares the shared chat/roleplay backend for a voice-to-voice Speak Mode session
     * or Character Call (`characterId != null`). Auto-loads the preferred local model if needed.
     */
    suspend fun prepareVoiceCallSession(characterId: Long?): RoleplayCharacterDraft? {
        app.inferenceEngine.clearError()
        val now = System.currentTimeMillis()
        val convId: Long
        val draft: RoleplayCharacterDraft?

        if (characterId != null) {
            val entity = withContext(Dispatchers.IO) { db.characterDao().getById(characterId) }
            draft = entity?.toDraft()
            if (entity != null && draft != null) {
                val existingConv = withContext(Dispatchers.IO) {
                    conversations.value.firstOrNull { it.characterId == entity.id && !it.isHidden }
                }
                val baseSystemPrompt = RoleplayPromptEngine.buildEffectiveSystemPrompt(
                    character = draft,
                    userName = existingConv?.userPersonaName?.takeIf { it.isNotBlank() } ?: "User",
                    recentMessagesAndPrompt = emptyList()
                )
                convId = existingConv?.id ?: withContext(Dispatchers.IO) {
                    db.conversationDao().insert(
                        ConversationEntity(
                            title = "Call · ${draft.displayName.ifBlank { draft.effectiveCharName }}".take(36),
                            modelRepoId = inferenceState.value.activeModel?.repoId ?: "unloaded",
                            systemPrompt = baseSystemPrompt,
                            characterId = entity.id,
                            userPersonaName = "User",
                            createdAtMs = now,
                            updatedAtMs = now
                        )
                    )
                }
                val opening = RoleplayPromptEngine.replaceMacros(
                    draft.firstMessage,
                    draft.effectiveCharName,
                    existingConv?.userPersonaName?.takeIf { it.isNotBlank() } ?: "User"
                ).trim()
                if (existingConv == null && opening.isNotEmpty()) {
                    withContext(Dispatchers.IO) {
                        db.conversationDao().insertMessage(
                            ChatMessageEntity(
                                conversationId = convId,
                                role = "assistant",
                                content = opening,
                                createdAtMs = now
                            )
                        )
                    }
                }
                _chatUi.update {
                    it.copy(
                        activeConversationId = convId,
                        systemPrompt = baseSystemPrompt,
                        streamingReply = "",
                        error = null
                    )
                }
                val samplerSettings = InferenceSamplerSettings(
                    systemPrompt = baseSystemPrompt,
                    temperature = _chatUi.value.temperature,
                    topP = _chatUi.value.topP,
                    topK = _chatUi.value.topK,
                    contextLength = _chatUi.value.contextLength,
                    speedMode = _chatUi.value.speedMode
                )
                app.inferenceEngine.resetConversation(
                    settings = samplerSettings,
                    initialAssistantGreeting = opening.takeIf { it.isNotEmpty() }
                )
                lastLiveChatConvId = convId
                lastLiveChatEpoch = inferenceState.value.conversationEpoch
            }
        } else {
            draft = null
            val currentConv = activeConversation.value
            val generalConv = if (currentConv != null && currentConv.characterId == null) {
                currentConv
            } else {
                conversations.value.firstOrNull { it.characterId == null && !it.isHidden }
            }
            val sysPrompt = generalConv?.systemPrompt?.takeIf { it.isNotBlank() }
                ?: InferenceSamplerSettings.DEFAULT_SYSTEM_PROMPT
            convId = generalConv?.id ?: withContext(Dispatchers.IO) {
                db.conversationDao().insert(
                    ConversationEntity(
                        title = "Live Voice Session",
                        modelRepoId = inferenceState.value.activeModel?.repoId ?: "unloaded",
                        systemPrompt = sysPrompt,
                        createdAtMs = now,
                        updatedAtMs = now
                    )
                )
            }
            _chatUi.update {
                it.copy(
                    activeConversationId = convId,
                    systemPrompt = sysPrompt,
                    streamingReply = "",
                    error = null
                )
            }
            val needsReset = generalConv?.id != currentConv?.id
            if (needsReset) {
                app.inferenceEngine.resetConversation(
                    InferenceSamplerSettings(
                        systemPrompt = sysPrompt,
                        temperature = _chatUi.value.temperature,
                        topP = _chatUi.value.topP,
                        topK = _chatUi.value.topK,
                        contextLength = _chatUi.value.contextLength,
                        speedMode = _chatUi.value.speedMode
                    )
                )
                lastLiveChatConvId = convId
                lastLiveChatEpoch = inferenceState.value.conversationEpoch
            }
        }

        if (!inferenceState.value.isReady && !inferenceState.value.isLoading) {
            val downloaded = withContext(Dispatchers.IO) { db.downloadedModelDao().getAllOnce() }
            val preferredId = preferences.value.activeModelRepoId
            val candidate = preferredId?.let { id -> downloaded.firstOrNull { it.repoId == id } }
                ?: downloaded.firstOrNull { evaluateDownloadedCompatibility(it).tier != CompatibilityTier.RED }
                ?: downloaded.firstOrNull()
            if (candidate != null) {
                loadModel(candidate, null)
            }
        }
        return draft
    }

    /**
     * Executes a single hands-free voice turn against the shared local LLM backend, streaming
     * cumulative partial replies directly to [onStreamProgress] for low-latency sentence-chunked TTS.
     */
    fun sendVoiceTurnMessage(
        spokenText: String,
        onStreamProgress: (cumulativeText: String) -> Unit,
        onStreamComplete: (finalText: String) -> Unit,
        onTurnError: (String) -> Unit
    ) {
        val trimmed = spokenText.trim()
        if (trimmed.isEmpty()) {
            onTurnError("No speech detected.")
            return
        }
        if (!inferenceState.value.isReady) {
            val msg = inferenceState.value.lastError ?: if (inferenceState.value.isLoading) {
                "Local model is still loading."
            } else {
                "No local model loaded yet."
            }
            onTurnError(msg)
            return
        }

        chatJob?.cancel()
        app.inferenceEngine.clearError()
        val startMs = System.currentTimeMillis()
        val accumulator = StringBuilder()

        chatJob = viewModelScope.launch(vmExceptionHandler) {
            var activeCid = _chatUi.value.activeConversationId
            try {
                val now = System.currentTimeMillis()
                val resolvedCid = activeCid ?: conversations.value.firstOrNull()?.id ?: withContext(Dispatchers.IO) {
                    db.conversationDao().insert(
                        ConversationEntity(
                            title = trimmed.take(36),
                            modelRepoId = inferenceState.value.activeModel?.repoId ?: "unloaded",
                            systemPrompt = _chatUi.value.systemPrompt,
                            createdAtMs = now,
                            updatedAtMs = now
                        )
                    )
                }.also { createdId ->
                    _chatUi.update { it.copy(activeConversationId = createdId) }
                }
                activeCid = resolvedCid

                val priorMessages = withContext(Dispatchers.IO) {
                    db.conversationDao().getMessagesOnce(resolvedCid)
                }
                val conv = withContext(Dispatchers.IO) {
                    db.conversationDao().getById(resolvedCid)
                }
                val characterDraft = conv?.characterId?.let { charId ->
                    withContext(Dispatchers.IO) { db.characterDao().getById(charId)?.toDraft() }
                }
                val hiddenCharacterMessages = conv?.characterId?.let { charId ->
                    withContext(Dispatchers.IO) {
                        db.conversationDao().getHiddenCharacterMessages(charId)
                            .filter { it.conversationId != resolvedCid }
                    }
                }.orEmpty()
                val userName = conv?.userPersonaName?.takeIf { it.isNotBlank() } ?: "User"
                val currentEpoch = inferenceState.value.conversationEpoch
                val needsHistoryReplay = priorMessages.isNotEmpty() &&
                    (lastLiveChatConvId != resolvedCid || lastLiveChatEpoch != currentEpoch)

                withContext(Dispatchers.IO) {
                    db.conversationDao().insertMessage(
                        ChatMessageEntity(
                            conversationId = resolvedCid,
                            role = "user",
                            content = trimmed,
                            createdAtMs = now
                        )
                    )
                }

                val voiceStyleTurnText = if (characterDraft == null) {
                    "$trimmed\n\n[Respond naturally in concise spoken sentences suitable for voice conversation.]"
                } else {
                    trimmed
                }
                val promptForModel = buildModelPromptWithHistory(
                    userText = voiceStyleTurnText,
                    characterDraft = characterDraft,
                    userName = userName,
                    priorMessages = priorMessages,
                    hiddenCharacterMessages = hiddenCharacterMessages,
                    needsHistoryReplay = needsHistoryReplay
                )
                val effectiveSysPrompt = conv?.systemPrompt?.takeIf { it.isNotBlank() } ?: _chatUi.value.systemPrompt
                val settings = InferenceSamplerSettings(
                    systemPrompt = effectiveSysPrompt,
                    temperature = _chatUi.value.temperature,
                    topP = _chatUi.value.topP,
                    topK = _chatUi.value.topK,
                    contextLength = _chatUi.value.contextLength,
                    speedMode = _chatUi.value.speedMode
                )

                runCatching {
                    LocalInferenceService.start(app, "LocalMind Live Voice", "Generating spoken reply...")
                }

                app.inferenceEngine.generateStreaming(promptForModel, settings, null).collect { chunk ->
                    if (chunk.isNotEmpty()) {
                        accumulator.append(chunk)
                        onStreamProgress(accumulator.toString())
                    }
                }

                lastLiveChatConvId = resolvedCid
                lastLiveChatEpoch = inferenceState.value.conversationEpoch

                val reply = accumulator.toString().trim()
                if (reply.isNotEmpty()) {
                    withContext(Dispatchers.IO) {
                        db.conversationDao().insertMessage(
                            ChatMessageEntity(
                                conversationId = resolvedCid,
                                role = "assistant",
                                content = reply,
                                tokenCount = reply.split(Regex("\\s+")).size,
                                inferenceMs = System.currentTimeMillis() - startMs
                            )
                        )
                    }
                    onStreamComplete(reply)
                } else {
                    val emptyMsg = inferenceState.value.lastError ?: "Model returned an empty response."
                    onTurnError(emptyMsg)
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                val errMsg = t.message?.takeIf { it.isNotBlank() }
                    ?: "Voice reply failed (${t::class.java.simpleName})."
                onTurnError(errMsg)
            } finally {
                runCatching { LocalInferenceService.stop(app) }
            }
        }
    }

    // ---- Roleplay Characters & Studio ----

    fun openNewCharacterStudio() {
        _characterStudio.value = CharacterStudioUiState(
            isEditing = true,
            draft = RoleplayCharacterDraft(),
            currentStep = 0
        )
    }

    fun editCharacter(entity: RoleplayCharacterEntity) {
        _characterStudio.value = CharacterStudioUiState(
            isEditing = true,
            draft = entity.toDraft(),
            currentStep = 0
        )
    }

    fun closeCharacterStudio() {
        _characterStudio.update {
            it.copy(isEditing = false, showGenerateModal = false, aiGenerateError = null)
        }
    }

    fun setCharacterStep(step: Int) {
        _characterStudio.update { it.copy(currentStep = step.coerceIn(0, 2)) }
    }

    fun updateCharacterDraft(transform: (RoleplayCharacterDraft) -> RoleplayCharacterDraft) {
        _characterStudio.update { it.copy(draft = transform(it.draft)) }
    }

    fun clearCharacterDraft() {
        _characterStudio.update {
            it.copy(
                draft = RoleplayCharacterDraft(id = it.draft.id),
                aiGenerateError = null
            )
        }
        _snackbarMessage.value = "Character fields cleared."
    }

    fun saveCharacter() {
        val draft = _characterStudio.value.draft
        val hasName = draft.displayName.isNotBlank() || draft.realName.isNotBlank()
        when {
            !hasName -> {
                _characterStudio.update { it.copy(currentStep = 1) }
                _snackbarMessage.value = "Enter a character Name in Step 2."
                return
            }
            draft.introduction.isBlank() && draft.description.isBlank() && draft.personality.isBlank() -> {
                _characterStudio.update { it.copy(currentStep = 0) }
                _snackbarMessage.value = "Add a brief Introduction in Step 1."
                return
            }
            draft.personality.isBlank() && draft.description.isBlank() -> {
                _characterStudio.update { it.copy(currentStep = 1) }
                _snackbarMessage.value = "Describe the character's Description or Personality in Step 2."
                return
            }
            draft.scenario.isBlank() && draft.description.isBlank() -> {
                _characterStudio.update { it.copy(currentStep = 1) }
                _snackbarMessage.value = "Describe the Scenario in Step 2."
                return
            }
            draft.firstMessage.isBlank() -> {
                _characterStudio.update { it.copy(currentStep = 1) }
                _snackbarMessage.value = "Add a First Message in Step 2."
                return
            }
            draft.systemPrompt.isBlank() -> {
                _characterStudio.update { it.copy(currentStep = 2) }
                _snackbarMessage.value = "System Prompt cannot be empty in Step 3."
                return
            }
        }

        val normalizedDraft = if (draft.introduction.isBlank()) {
            val fallbackIntro = draft.description.ifBlank { draft.personality }
                .replace(Regex("\\s+"), " ")
                .trim()
                .take(RoleplayCharacterDraft.MAX_INTRO_CHARS)
            draft.copy(introduction = fallbackIntro)
        } else {
            draft
        }

        viewModelScope.launch {
            val entity = normalizedDraft.toEntity()
            db.characterDao().upsert(entity)
            _characterStudio.update { it.copy(isEditing = false, showGenerateModal = false, aiGenerateError = null) }
            _snackbarMessage.value = "Saved character: ${entity.displayName}"
        }
    }

    fun importCharacterCardPng(uri: Uri) {
        if (_characterStudio.value.isParsingCardPng) return
        viewModelScope.launch {
            val previousStaged = _characterStudio.value.stagedCardImport
            app.pngCardImporter.discardStagedImport(previousStaged)
            _characterStudio.update {
                it.copy(
                    isParsingCardPng = true,
                    stagedCardImport = null,
                    cardImportError = null
                )
            }
            val res = app.pngCardImporter.stageAndParsePngCard(uri)
            res.fold(
                onSuccess = { staged ->
                    _characterStudio.update {
                        it.copy(
                            isParsingCardPng = false,
                            stagedCardImport = staged,
                            cardImportError = null
                        )
                    }
                },
                onFailure = { err ->
                    _characterStudio.update {
                        it.copy(
                            isParsingCardPng = false,
                            stagedCardImport = null,
                            cardImportError = err.message ?: "Unable to read PNG character card."
                        )
                    }
                }
            )
        }
    }

    fun confirmImportCharacterCard(customDisplayName: String) {
        val staged = _characterStudio.value.stagedCardImport ?: return
        viewModelScope.launch {
            val res = app.pngCardImporter.confirmAndSaveImport(staged, customDisplayName)
            res.fold(
                onSuccess = { saved ->
                    _characterStudio.update {
                        it.copy(
                            stagedCardImport = null,
                            cardImportError = null
                        )
                    }
                    _snackbarMessage.value = "Imported character: ${saved.displayName}"
                },
                onFailure = { err ->
                    _characterStudio.update {
                        it.copy(
                            stagedCardImport = null,
                            cardImportError = err.message ?: "Failed to save imported character."
                        )
                    }
                }
            )
        }
    }

    fun dismissCharacterCardImport() {
        val staged = _characterStudio.value.stagedCardImport
        _characterStudio.update {
            it.copy(
                isParsingCardPng = false,
                stagedCardImport = null,
                cardImportError = null
            )
        }
        if (staged != null) {
            viewModelScope.launch {
                app.pngCardImporter.discardStagedImport(staged)
            }
        }
    }

    fun deleteCharacter(entity: RoleplayCharacterEntity) {
        viewModelScope.launch(Dispatchers.IO) {
            val draft = entity.toDraft()
            app.characterMediaManager.deleteMediaFileIfLocal(draft.avatarPath)
            app.characterMediaManager.deleteMediaFileIfLocal(draft.backgroundPath)
            draft.galleryPaths.forEach { app.characterMediaManager.deleteMediaFileIfLocal(it) }
            db.characterDao().deleteById(entity.id)
            _snackbarMessage.value = "Deleted ${entity.displayName}"
        }
    }

    fun pickCharacterMedia(uri: Uri, slot: CharacterMediaSlot) {
        viewModelScope.launch {
            val res = app.characterMediaManager.importPickedMedia(uri, slot)
            res.fold(
                onSuccess = { path ->
                    _characterStudio.update { state ->
                        val updated = when (slot) {
                            CharacterMediaSlot.AVATAR -> state.draft.copy(avatarPath = path)
                            CharacterMediaSlot.BACKGROUND -> state.draft.copy(backgroundPath = path)
                            CharacterMediaSlot.GALLERY -> {
                                val next = (state.draft.galleryPaths + path).take(RoleplayCharacterDraft.MAX_GALLERY_IMAGES)
                                state.draft.copy(galleryPaths = next)
                            }
                        }
                        state.copy(draft = updated)
                    }
                },
                onFailure = { err ->
                    _snackbarMessage.value = err.message ?: "Unable to attach media."
                }
            )
        }
    }

    fun pickCharacterGalleryMedia(uris: List<Uri>) {
        if (uris.isEmpty()) return
        viewModelScope.launch {
            val currentCount = _characterStudio.value.draft.galleryPaths.size
            val remaining = (RoleplayCharacterDraft.MAX_GALLERY_IMAGES - currentCount).coerceAtLeast(0)
            if (remaining == 0) {
                _snackbarMessage.value = "Gallery limit of ${RoleplayCharacterDraft.MAX_GALLERY_IMAGES} images reached."
                return@launch
            }
            val imported = mutableListOf<String>()
            var lastError: String? = null
            for (uri in uris.take(remaining)) {
                app.characterMediaManager.importPickedMedia(uri, CharacterMediaSlot.GALLERY).fold(
                    onSuccess = { imported.add(it) },
                    onFailure = { lastError = it.message }
                )
            }
            if (imported.isNotEmpty()) {
                _characterStudio.update { state ->
                    val combined = (state.draft.galleryPaths + imported).take(RoleplayCharacterDraft.MAX_GALLERY_IMAGES)
                    state.copy(draft = state.draft.copy(galleryPaths = combined))
                }
                _snackbarMessage.value = "Added ${imported.size} gallery image(s)."
            } else if (lastError != null) {
                _snackbarMessage.value = lastError
            }
        }
    }

    fun removeCharacterGalleryImage(path: String) {
        _characterStudio.update { state ->
            state.copy(draft = state.draft.copy(galleryPaths = state.draft.galleryPaths - path))
        }
    }

    fun importCharacterLorebook(uri: Uri) {
        viewModelScope.launch {
            val res = withContext(Dispatchers.IO) {
                runCatching {
                    val raw = app.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
                        ?: error("Unable to open selected lorebook file.")
                    LorebookImporter.parseSillyTavernJson(raw).getOrThrow()
                }
            }
            res.fold(
                onSuccess = { entries ->
                    _characterStudio.update { state ->
                        val merged = (state.draft.lorebook + entries)
                            .distinctBy { it.key.lowercase().trim() to it.value.trim() }
                        state.copy(draft = state.draft.copy(lorebook = merged))
                    }
                    _snackbarMessage.value = "Imported ${entries.size} lorebook entries."
                },
                onFailure = { err ->
                    _snackbarMessage.value = err.message ?: "Invalid lorebook JSON."
                }
            )
        }
    }

    fun openAiGenerateModal() {
        _characterStudio.update { it.copy(showGenerateModal = true, aiGenerateError = null) }
    }

    fun dismissAiGenerateModal() {
        if (!_characterStudio.value.isGeneratingAi) {
            _characterStudio.update { it.copy(showGenerateModal = false, aiGenerateError = null) }
        }
    }

    fun autoGenerateCharacterWithAi(
        seedName: String,
        description: String,
        gender: String,
        rating: CharacterRating
    ) {
        if (_characterStudio.value.isGeneratingAi) return
        viewModelScope.launch {
            _characterStudio.update { it.copy(isGeneratingAi = true, aiGenerateError = null) }

            if (!inferenceState.value.isReady) {
                val downloaded = withContext(Dispatchers.IO) { db.downloadedModelDao().getAllOnce() }
                val candidate = downloaded.firstOrNull { evaluateDownloadedCompatibility(it).tier != CompatibilityTier.RED }
                    ?: downloaded.firstOrNull()
                if (candidate == null) {
                    _characterStudio.update {
                        it.copy(
                            isGeneratingAi = false,
                            aiGenerateError = "No downloaded local .litertlm or .gguf model found. Download a model in Models first."
                        )
                    }
                    return@launch
                }
                val settings = InferenceSamplerSettings(
                    systemPrompt = _chatUi.value.systemPrompt,
                    temperature = _chatUi.value.temperature,
                    topP = _chatUi.value.topP,
                    topK = _chatUi.value.topK,
                    contextLength = _chatUi.value.contextLength,
                    speedMode = _chatUi.value.speedMode
                )
                val loadRes = app.inferenceEngine.loadModel(candidate, settings, null)
                if (loadRes.isFailure) {
                    _characterStudio.update {
                        it.copy(
                            isGeneratingAi = false,
                            aiGenerateError = loadRes.exceptionOrNull()?.message ?: "Failed to load local model."
                        )
                    }
                    return@launch
                }
                db.downloadedModelDao().markLoaded(candidate.repoId, System.currentTimeMillis())
                app.preferencesRepository.setActiveModelRepoId(candidate.repoId)
                refreshHardware()
            }

            val genRes = app.characterGeneratorService.autoGenerateFromDetails(
                seedName = seedName,
                description = description,
                gender = gender,
                rating = rating,
                existingDraft = _characterStudio.value.draft
            )
            genRes.fold(
                onSuccess = { generatedDraft ->
                    _characterStudio.update {
                        it.copy(
                            isEditing = true,
                            draft = generatedDraft,
                            currentStep = 0,
                            showGenerateModal = false,
                            isGeneratingAi = false,
                            aiGenerateError = null
                        )
                    }
                    _snackbarMessage.value = "Character generated with local AI. Review & Save!"
                },
                onFailure = { err ->
                    _characterStudio.update {
                        it.copy(
                            isGeneratingAi = false,
                            aiGenerateError = err.message ?: "Local AI generation failed."
                        )
                    }
                }
            )
        }
    }

    fun startRoleplayChat(entity: RoleplayCharacterEntity, onReadyToOpenChat: () -> Unit) {
        viewModelScope.launch {
            val draft = entity.toDraft()
            val userName = "User"
            val baseSystemPrompt = RoleplayPromptEngine.buildEffectiveSystemPrompt(
                character = draft,
                userName = userName,
                recentMessagesAndPrompt = emptyList()
            )
            val now = System.currentTimeMillis()
            val convId = db.conversationDao().insert(
                ConversationEntity(
                    title = draft.displayName.ifBlank { draft.effectiveCharName }.take(36),
                    modelRepoId = inferenceState.value.activeModel?.repoId ?: "unloaded",
                    systemPrompt = baseSystemPrompt,
                    characterId = entity.id,
                    userPersonaName = userName,
                    createdAtMs = now,
                    updatedAtMs = now
                )
            )
            val opening = RoleplayPromptEngine.replaceMacros(
                draft.firstMessage,
                draft.effectiveCharName,
                userName
            ).trim()
            if (opening.isNotEmpty()) {
                db.conversationDao().insertMessage(
                    ChatMessageEntity(
                        conversationId = convId,
                        role = "assistant",
                        content = opening,
                        createdAtMs = now
                    )
                )
            }
            _chatUi.update {
                it.copy(
                    activeConversationId = convId,
                    systemPrompt = baseSystemPrompt,
                    streamingReply = "",
                    error = null
                )
            }
            val samplerSettings = InferenceSamplerSettings(
                systemPrompt = baseSystemPrompt,
                temperature = _chatUi.value.temperature,
                topP = _chatUi.value.topP,
                topK = _chatUi.value.topK,
                contextLength = _chatUi.value.contextLength,
                speedMode = _chatUi.value.speedMode
            )
            app.inferenceEngine.resetConversation(
                settings = samplerSettings,
                initialAssistantGreeting = opening.takeIf { it.isNotEmpty() }
            )
            lastLiveChatConvId = convId
            lastLiveChatEpoch = inferenceState.value.conversationEpoch
            onReadyToOpenChat()

            // If no model is loaded yet, auto-load the preferred/compatible downloaded model
            // so the user can chat with the character immediately instead of hitting a dead send button.
            if (!inferenceState.value.isReady && !inferenceState.value.isLoading) {
                val downloaded = withContext(Dispatchers.IO) { db.downloadedModelDao().getAllOnce() }
                val preferredId = preferences.value.activeModelRepoId
                val candidate = preferredId?.let { id -> downloaded.firstOrNull { it.repoId == id } }
                    ?: downloaded.firstOrNull { evaluateDownloadedCompatibility(it).tier != CompatibilityTier.RED }
                    ?: downloaded.firstOrNull()
                if (candidate != null) {
                    loadModel(candidate, null)
                }
            }
        }
    }

    fun cycleAlternateFirstMessage(index: Int) {
        val conv = activeConversation.value ?: return
        val draft = activeChatCharacter.value ?: return
        val allGreetings = listOf(draft.firstMessage) + draft.alternateFirstMessages
        if (allGreetings.isEmpty()) return
        val chosenRaw = allGreetings[index.coerceIn(0, allGreetings.lastIndex)]
        val resolved = RoleplayPromptEngine.replaceMacros(
            chosenRaw,
            draft.effectiveCharName,
            conv.userPersonaName
        ).trim()
        viewModelScope.launch {
            val msgs = db.conversationDao().getMessagesOnce(conv.id).filter { !it.isHidden }
            if (msgs.size == 1 && msgs.first().role == "assistant" && resolved.isNotEmpty()) {
                db.conversationDao().updateMessageContent(msgs.first().id, resolved)
            }
        }
    }

    fun updateActiveUserPersonaName(userName: String) {
        val clean = userName.trim().ifBlank { "User" }
        val conv = activeConversation.value ?: return
        val draft = activeChatCharacter.value
        viewModelScope.launch {
            val now = System.currentTimeMillis()
            db.conversationDao().updateUserPersonaName(conv.id, clean, now)
            if (draft != null) {
                val rebuilt = RoleplayPromptEngine.buildEffectiveSystemPrompt(draft, clean, emptyList())
                db.conversationDao().updateSystemPrompt(conv.id, rebuilt, now)
                _chatUi.update { it.copy(systemPrompt = rebuilt) }
                app.inferenceEngine.resetConversation(
                    InferenceSamplerSettings(
                        systemPrompt = rebuilt,
                        temperature = _chatUi.value.temperature,
                        topP = _chatUi.value.topP,
                        topK = _chatUi.value.topK,
                        contextLength = _chatUi.value.contextLength
                    )
                )
            }
            _snackbarMessage.value = "Updated persona name to $clean"
        }
    }

    // ---- Workspace File Export & Open ----

    fun downloadWorkspaceFile(relativePath: String, openAfter: Boolean = false) {
        viewModelScope.launch(Dispatchers.IO) {
            val file = runCatching { app.workspaceFileManager.resolveSafe(relativePath) }.getOrNull()
            if (file == null || !file.exists() || !file.isFile) {
                _snackbarMessage.value = "File not found: $relativePath"
                return@launch
            }
            val res = WorkspaceDownloadHelper.downloadToDeviceDownloads(app, file, relativePath)
            res.fold(
                onSuccess = { exported ->
                    _exportedDownloads.update { it + (relativePath to exported) }
                    if (openAfter) {
                        _pendingOpenFile.value = OpenFileCommand(
                            relativePath = relativePath,
                            uri = exported.uri,
                            mimeType = exported.mimeType,
                            fileName = exported.fileName,
                            fallbackFile = file
                        )
                    }
                    _snackbarMessage.value = "Downloaded ${exported.fileName} to ${exported.displayLocation}"
                },
                onFailure = { err ->
                    _snackbarMessage.value = err.message ?: "Failed to download ${file.name}"
                }
            )
        }
    }

    fun openWorkspaceFile(relativePath: String) {
        viewModelScope.launch(Dispatchers.IO) {
            val file = runCatching { app.workspaceFileManager.resolveSafe(relativePath) }.getOrNull()
            if (file == null || !file.exists() || !file.isFile) {
                _snackbarMessage.value = "File not found: $relativePath"
                return@launch
            }
            val existing = _exportedDownloads.value[relativePath]
            val normalizedName = existing?.fileName
                ?: WorkspaceDownloadHelper.normalizeDownloadFileName(file.name, file)
            val uri = existing?.uri
                ?: WorkspaceDownloadHelper.resolveFileProviderUri(app, file)
                ?: Uri.fromFile(file)
            val mime = existing?.mimeType ?: WorkspaceDownloadHelper.mimeTypeForFileName(normalizedName)
            _pendingOpenFile.value = OpenFileCommand(
                relativePath = relativePath,
                uri = uri,
                mimeType = mime,
                fileName = normalizedName,
                fallbackFile = file
            )
        }
    }

    fun consumePendingOpenFile() {
        _pendingOpenFile.value = null
    }

    fun notifyOpenFileMessage(message: String) {
        _snackbarMessage.value = message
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

    // ---- Settings ----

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
        val trimmed = token.trim()
        _hasHfTokenSaved.value = trimmed.isNotEmpty()
        viewModelScope.launch(Dispatchers.IO + vmExceptionHandler) {
            runCatching {
                app.cryptoManager.putSecret(KeystoreCryptoManager.KEY_HF_TOKEN, trimmed)
            }
        }
        _snackbarMessage.value = if (trimmed.isEmpty()) "Hugging Face token cleared." else "Hugging Face token encrypted in Android Keystore."
    }

    fun updateFileDeleteConfirmation(requireDeleteConfirm: Boolean) {
        viewModelScope.launch {
            app.preferencesRepository.setRequireFileDeleteConfirmation(requireDeleteConfirm)
        }
    }

    fun setRoleplayActionColor(preset: RoleplayActionColorPreset) {
        viewModelScope.launch {
            app.preferencesRepository.setRoleplayActionColor(preset)
        }
    }

    fun setSpeedMode(mode: InferenceSpeedMode) {
        viewModelScope.launch {
            val prev = _chatUi.value.speedMode
            _chatUi.update { it.copy(speedMode = mode) }
            app.preferencesRepository.setSpeedMode(mode)
            val activeModel = inferenceState.value.activeModel
            if (prev != mode && activeModel != null && inferenceState.value.isReady && !inferenceState.value.isGenerating) {
                loadModel(activeModel, null)
                _snackbarMessage.value = "Speed mode set to ${mode.label}; reloading model to apply tuning…"
            } else if (prev != mode && inferenceState.value.isGenerating) {
                _snackbarMessage.value = "Speed mode set to ${mode.label} (reload model after reply finishes to apply thread/batch changes)."
            } else {
                _snackbarMessage.value = "Speed mode: ${mode.label}"
            }
        }
    }

    companion object {
        private const val MAX_ATTACHED_FILE_CHARS = 6000

        /**
         * Builds the effective prompt sent to the offline LLM, preserving both:
         * - Lorebook entries triggered by recent visible or hidden character messages
         * - Hidden past character conversation memory (hidden from UI, fed to AI context)
         */
        fun buildModelPromptWithHistory(
            userText: String,
            characterDraft: RoleplayCharacterDraft?,
            userName: String,
            priorMessages: List<ChatMessageEntity>,
            hiddenCharacterMessages: List<ChatMessageEntity>,
            needsHistoryReplay: Boolean
        ): String {
            return buildString {
                if (characterDraft != null) {
                    val recentTexts = (hiddenCharacterMessages.takeLast(4) + priorMessages.takeLast(6))
                        .map { it.content } + userText
                    val matchedLore = RoleplayPromptEngine.matchLorebookEntries(
                        lorebook = characterDraft.lorebook,
                        recentMessagesAndPrompt = recentTexts
                    )
                    if (matchedLore.isNotEmpty()) {
                        append("[World Context:\n")
                        matchedLore.take(3).forEach { lore ->
                            append("- ")
                                .append(lore.key.trim())
                                .append(": ")
                                .append(
                                    RoleplayPromptEngine.replaceMacros(
                                        lore.value.trim(),
                                        characterDraft.effectiveCharName,
                                        userName
                                    ).take(220)
                                )
                                .append("\n")
                        }
                        append("]\n\n")
                    }
                }

                // Feed hidden past conversations with this character when starting a fresh session
                // or replaying context after model/session reload.
                val shouldInjectCrossThreadHidden = hiddenCharacterMessages.isNotEmpty() &&
                    (needsHistoryReplay || priorMessages.none { it.role == "user" })
                if (shouldInjectCrossThreadHidden) {
                    append("[Past Character Memory (hidden from UI):\n")
                    hiddenCharacterMessages.takeLast(8).forEach { m ->
                        val speaker = if (m.role == "user") userName else (characterDraft?.effectiveCharName ?: "Assistant")
                        append(speaker).append(": ").append(m.content.take(280)).append("\n")
                    }
                    append("]\n\n")
                }

                // Replay prior messages in the active conversation (including UI-hidden ones) when session was reset/reloaded.
                if (needsHistoryReplay && priorMessages.any { it.role == "user" || it.isHidden }) {
                    append("[Recent Conversation:\n")
                    priorMessages.takeLast(8).forEach { m ->
                        val speaker = if (m.role == "user") userName else (characterDraft?.effectiveCharName ?: "Assistant")
                        append(speaker).append(": ").append(m.content.take(300)).append("\n")
                    }
                    append("]\n\n")
                }

                if (characterDraft != null && characterDraft.postHistoryInstructions.isNotBlank()) {
                    append("[Instruction: ")
                    append(
                        RoleplayPromptEngine.replaceMacros(
                            characterDraft.postHistoryInstructions,
                            characterDraft.effectiveCharName,
                            userName
                        ).take(280)
                    )
                    append("]\n\n")
                }
                append(userText)
            }
        }
    }
}
