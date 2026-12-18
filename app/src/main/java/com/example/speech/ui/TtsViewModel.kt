package com.example.speech.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.LocalMindApplication
import com.example.speech.core.SpeechQueueItem
import com.example.speech.core.TtsManagerState
import com.example.speech.core.TtsRuntimeKind
import com.example.speech.core.VoiceConversationTtsState
import com.example.speech.models.InstalledTtsModelEntity
import com.example.speech.models.TTSModelCatalog
import com.example.speech.models.TTSModelMetadata
import com.example.speech.models.TtsDownloadTaskEntity
import com.example.speech.models.TtsInspectedRepo
import com.example.speech.models.TtsMetadataVerificationStatus
import com.example.speech.models.TtsModelCategory
import com.example.speech.models.TtsModelDownloadWorker
import com.example.speech.models.TtsModelInstallState
import com.example.speech.providers.OnnxRuntimeTtsProvider
import com.example.speech.providers.SherpaOnnxTtsProvider
import com.example.speech.settings.SpeechPreferences
import com.example.speech.settings.SpeechStyle
import com.example.speech.voices.SpeechStyleProcessor
import com.example.speech.voices.VoiceMetadata
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/**
 * Decoupled UI state for live Hugging Face TTS discovery & downloads inside the Voices Store.
 */
data class TtsDiscoveryUiState(
    val query: String = "",
    val selectedCategory: TtsModelCategory? = null,
    val isSearching: Boolean = false,
    val isInspecting: Boolean = false,
    val searchResults: List<TtsInspectedRepo> = emptyList(),
    val nextPageUrl: String? = null,
    val inspectedRepo: TtsInspectedRepo? = null,
    val statusMessage: String? = null,
    val errorMessage: String? = null
)

/**
 * Decoupled ViewModel backing Voices Store, Model Details, Voice Selector, and future TTS screens.
 * Never holds references to LLM engines, chat messages, or LLM download managers.
 */
class TtsViewModel(application: Application) : AndroidViewModel(application) {

    private val app = application as LocalMindApplication
    private val ttsManager = app.ttsManager
    private val androidTtsProvider = app.androidTtsProvider
    private val hfTtsRepository = app.ttsHfRepository
    private val ttsDownloader = app.ttsModelDownloader
    private val ttsModelManager = app.ttsModelManager
    private val voiceManager = app.voiceManager
    private val voiceConversationController = app.voiceConversationController
    private val speechPrefsRepo = app.speechPreferencesRepository

    val ttsState: StateFlow<TtsManagerState> = ttsManager.state
    val voiceConversationState: StateFlow<VoiceConversationTtsState> = voiceConversationController.state
    val selectedVoicesByModel: StateFlow<Map<String, String>> = voiceManager.selectedVoicesByModel

    val speechPreferences: StateFlow<SpeechPreferences> = speechPrefsRepo.preferencesFlow
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.Eagerly,
            initialValue = SpeechPreferences()
        )

    @Volatile
    private var lastAutoSpokenMessageId: Long? = null

    val chatTtsState: StateFlow<ChatTtsPlaybackState> = combine(
        ttsManager.state,
        speechPreferences
    ) { managerState, prefs ->
        ChatTtsPlaybackState.fromManagerState(managerState, prefs.autoSpeak)
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000),
        initialValue = ChatTtsPlaybackState()
    )

    init {
        viewModelScope.launch {
            speechPreferences.collect { prefs ->
                ttsManager.setVolume(prefs.volume)
                voiceConversationController.updateSpeechParams(
                    voiceId = prefs.selectedVoiceId,
                    languageTag = prefs.languageTag.ifBlank { null },
                    speechRate = prefs.speechRate,
                    pitch = prefs.pitch,
                    styleHint = prefs.speechStyle.name.lowercase().takeIf { prefs.speechStyle != SpeechStyle.NORMAL }
                )
            }
        }
    }

    private val _isCheckingSystemTts = MutableStateFlow(false)
    val isCheckingSystemTts: StateFlow<Boolean> = _isCheckingSystemTts.asStateFlow()

    private val _isActivatingModel = MutableStateFlow(false)
    val isActivatingModel: StateFlow<Boolean> = _isActivatingModel.asStateFlow()

    private val _voicesByModel = MutableStateFlow<Map<String, List<VoiceMetadata>>>(emptyMap())
    val voicesByModel: StateFlow<Map<String, List<VoiceMetadata>>> = _voicesByModel.asStateFlow()

    private val _discoveryState = MutableStateFlow(TtsDiscoveryUiState())
    val discoveryState: StateFlow<TtsDiscoveryUiState> = _discoveryState.asStateFlow()

    val downloadTasks: StateFlow<List<TtsDownloadTaskEntity>> = ttsModelManager.downloadTasks
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000),
            initialValue = emptyList()
        )

    val catalogModels: StateFlow<List<TTSModelMetadata>> = combine(
        androidTtsProvider.state,
        ttsManager.state,
        ttsModelManager.installedMetadata,
        ttsModelManager.downloadTasks
    ) { androidState, managerState, installedList, tasks ->
        val baseCatalog = TTSModelCatalog.initialEntries(
            androidProviderState = androidState,
            androidCapabilities = androidTtsProvider.capabilities,
            activeProviderId = managerState.activeProviderId
        )
        val installedById = installedList.associateBy { it.id }
        val activeTasksByModelId = tasks
            .filter {
                it.status != TtsModelDownloadWorker.STATUS_COMPLETED &&
                    it.status != TtsModelDownloadWorker.STATUS_CANCELLED
            }
            .associateBy { it.modelId }

        val taskOnlyCards = activeTasksByModelId.values
            .filter { it.modelId !in installedById }
            .map { task ->
                val progress = if (task.totalBytes > 0L) {
                    (task.downloadedBytes.toFloat() / task.totalBytes.toFloat()).coerceIn(0f, 1f)
                } else null
                val installState = when (task.status) {
                    TtsModelDownloadWorker.STATUS_DOWNLOADING, TtsModelDownloadWorker.STATUS_QUEUED ->
                        TtsModelInstallState.DOWNLOADING
                    TtsModelDownloadWorker.STATUS_PAUSED -> TtsModelInstallState.PAUSED
                    TtsModelDownloadWorker.STATUS_VERIFYING -> TtsModelInstallState.VERIFYING
                    TtsModelDownloadWorker.STATUS_FAILED -> TtsModelInstallState.FAILED
                    else -> TtsModelInstallState.NOT_INSTALLED
                }
                TTSModelMetadata(
                    id = task.modelId,
                    repoId = task.repoId,
                    displayName = task.displayName,
                    category = runCatching { TtsModelCategory.valueOf(task.categoryName) }
                        .getOrDefault(TtsModelCategory.CUSTOM_HF),
                    runtimeKind = runCatching { TtsRuntimeKind.valueOf(task.runtimeKindName) }
                        .getOrDefault(TtsRuntimeKind.UNKNOWN),
                    description = task.currentFileName?.let { "Downloading $it (${task.completedFilesCount}/${task.totalFilesCount} files)" }
                        ?: "TTS voice pack download task (${task.completedFilesCount}/${task.totalFilesCount} files).",
                    verificationStatus = TtsMetadataVerificationStatus.HF_VERIFIED,
                    installState = installState,
                    compatibilityStatus = com.example.speech.models.TtsCompatibilityStatus.CAUTION,
                    verifiedSizeBytes = task.totalBytes.takeIf { it > 0L },
                    license = task.license,
                    downloadProgress = progress,
                    downloadedBytes = task.downloadedBytes,
                    errorMessage = task.errorMessage
                )
            }

        baseCatalog + installedList + taskOnlyCards
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000),
        initialValue = TTSModelCatalog.initialEntries()
    )

    fun checkAndActivateAndroidTts() {
        if (_isCheckingSystemTts.value) return
        viewModelScope.launch {
            _isCheckingSystemTts.value = true
            try {
                ttsManager.setProvider(androidTtsProvider)
                refreshVoicesForModel(TTSModelCatalog.ID_ANDROID_SYSTEM)
            } finally {
                _isCheckingSystemTts.value = false
            }
        }
    }

    fun activateModel(model: TTSModelMetadata) {
        if (model.id == TTSModelCatalog.ID_ANDROID_SYSTEM) {
            checkAndActivateAndroidTts()
            return
        }
        if (_isActivatingModel.value) return
        viewModelScope.launch {
            _isActivatingModel.value = true
            try {
                val installed = findInstalledEntity(model.id)
                if (installed == null) {
                    _discoveryState.value = _discoveryState.value.copy(
                        errorMessage = "Model files are not installed locally."
                    )
                    return@launch
                }
                val runtimeKind = runCatching { TtsRuntimeKind.valueOf(installed.runtimeKindName) }
                    .getOrDefault(TtsRuntimeKind.ONNX_RUNTIME)
                val provider = when (runtimeKind) {
                    TtsRuntimeKind.SHERPA_ONNX -> SherpaOnnxTtsProvider(
                        id = installed.id,
                        displayName = installed.displayName,
                        modelDirectoryPath = installed.installDirPath
                    )
                    else -> OnnxRuntimeTtsProvider(
                        id = installed.id,
                        displayName = installed.displayName,
                        modelDirectoryPath = installed.installDirPath
                    )
                }
                val selectedVoice = voiceManager.getSelectedVoiceId(installed.id)
                val res = ttsManager.setProvider(
                    provider = provider,
                    modelDirectoryPath = installed.installDirPath,
                    preferredVoiceId = selectedVoice,
                    requiredRamBytes = model.estimatedRamBytes ?: 0L
                )
                if (res.isSuccess) {
                    ttsModelManager.selectActiveModel(installed.id)
                    _discoveryState.value = _discoveryState.value.copy(
                        statusMessage = "${installed.displayName} loaded offline.",
                        errorMessage = null
                    )
                } else {
                    _discoveryState.value = _discoveryState.value.copy(
                        errorMessage = res.exceptionOrNull()?.message ?: "Failed to load TTS runtime."
                    )
                }
                refreshVoicesForModel(installed.id)
            } finally {
                _isActivatingModel.value = false
            }
        }
    }

    fun refreshVoicesForModel(modelId: String) {
        viewModelScope.launch {
            val installed = if (modelId == TTSModelCatalog.ID_ANDROID_SYSTEM) null else findInstalledEntity(modelId)
            val voices = voiceManager.listVoicesForModel(
                modelId = modelId,
                installedEntity = installed,
                activeProvider = ttsManager.getActiveProvider()
            )
            _voicesByModel.value = _voicesByModel.value + (modelId to voices)
            if (voices.isNotEmpty() && voiceManager.getSelectedVoiceId(modelId) == null) {
                voiceManager.selectVoice(modelId, voices.first().id)
            }
        }
    }

    fun selectVoice(modelId: String, voice: VoiceMetadata) {
        voiceManager.selectVoice(modelId, voice.id)
        viewModelScope.launch {
            speechPrefsRepo.updateSelectedModel(modelId)
            speechPrefsRepo.updateSelectedVoice(voice.id)
        }
    }

    fun previewVoice(voice: VoiceMetadata) {
        voiceManager.selectVoice(voice.modelId, voice.id)
        val processed = SpeechStyleProcessor.process(
            rawText = com.example.speech.voices.VoiceManager.DEFAULT_PREVIEW_TEXT,
            preferences = speechPreferences.value,
            capabilities = ttsManager.state.value.capabilities
        )
        ttsManager.speak(
            text = processed.textForSpeech,
            sourceTag = SpeechQueueItem.SOURCE_PREVIEW,
            voiceId = voice.id,
            languageTag = voice.languageTag.takeUnless { it == "und" },
            speechRate = processed.effectiveRate,
            pitch = processed.effectivePitch,
            styleHint = processed.nativeStyleHint
        )
    }

    fun previewAndroidTts() {
        val prefs = speechPreferences.value
        val selectedVoiceId = prefs.selectedVoiceId ?: voiceManager.getSelectedVoiceId(TTSModelCatalog.ID_ANDROID_SYSTEM)
        val processed = SpeechStyleProcessor.process(
            rawText = "Offline voices are ready on your device.",
            preferences = prefs,
            capabilities = ttsManager.state.value.capabilities
        )
        ttsManager.speak(
            text = processed.textForSpeech,
            sourceTag = SpeechQueueItem.SOURCE_PREVIEW,
            voiceId = selectedVoiceId,
            languageTag = prefs.languageTag.ifBlank { null },
            speechRate = processed.effectiveRate,
            pitch = processed.effectivePitch,
            styleHint = processed.nativeStyleHint
        )
    }

    fun stopPlayback() {
        ttsManager.stop()
    }

    fun setAutoSpeakEnabled(enabled: Boolean) {
        if (!enabled) lastAutoSpokenMessageId = null
        viewModelScope.launch { speechPrefsRepo.updateAutoSpeak(enabled) }
    }

    fun updateSpeechLanguage(tag: String) {
        viewModelScope.launch { speechPrefsRepo.updateLanguage(tag) }
    }

    fun updateSpeechAccent(tag: String) {
        viewModelScope.launch { speechPrefsRepo.updateAccent(tag) }
    }

    fun updateSpeechSpeed(rate: Float) {
        viewModelScope.launch { speechPrefsRepo.updateSpeechRate(rate) }
    }

    fun updateSpeechPitch(pitch: Float) {
        viewModelScope.launch { speechPrefsRepo.updatePitch(pitch) }
    }

    fun updateSpeechVolume(volume: Float) {
        ttsManager.setVolume(volume)
        viewModelScope.launch { speechPrefsRepo.updateVolume(volume) }
    }

    fun updateStreamingEnabled(enabled: Boolean) {
        viewModelScope.launch { speechPrefsRepo.updateStreamingEnabled(enabled) }
    }

    fun updateReadEntireResponse(enabled: Boolean) {
        viewModelScope.launch { speechPrefsRepo.updateReadEntireResponse(enabled) }
    }

    fun updateSlangPreprocessing(enabled: Boolean) {
        viewModelScope.launch { speechPrefsRepo.updateSlangPreprocessing(enabled) }
    }

    fun updateSpeechStyle(style: SpeechStyle) {
        viewModelScope.launch { speechPrefsRepo.updateSpeechStyle(style) }
    }

    fun resetSpeechSettings() {
        lastAutoSpokenMessageId = null
        viewModelScope.launch { speechPrefsRepo.resetToDefaults() }
    }

    /**
     * Speaks a single AI chat message without mutating displayed text.
     * Preempts any previous message playback cleanly via `replaceQueue = true`.
     * Lazily initializes built-in Android Voices if no TTS provider is active yet.
     */
    fun speakChatMessage(messageId: Long, text: String) {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return
        viewModelScope.launch {
            if (ttsManager.getActiveProvider() == null) {
                val initRes = ttsManager.setProvider(androidTtsProvider)
                if (initRes.isFailure) return@launch
            }
            val prefs = speechPreferences.value
            val activeId = ttsManager.state.value.activeProviderId
            val voiceId = prefs.selectedVoiceId ?: activeId?.let { voiceManager.getSelectedVoiceId(it) }
            val processed = SpeechStyleProcessor.process(
                rawText = trimmed,
                preferences = prefs,
                capabilities = ttsManager.state.value.capabilities
            )
            if (processed.textForSpeech.isEmpty()) return@launch
            ttsManager.speak(
                text = processed.textForSpeech,
                sourceTag = SpeechQueueItem.SOURCE_CHAT,
                messageId = messageId,
                voiceId = voiceId,
                languageTag = prefs.languageTag.ifBlank { null },
                speechRate = processed.effectiveRate,
                pitch = processed.effectivePitch,
                styleHint = processed.nativeStyleHint,
                replaceQueue = true
            )
        }
    }

    fun togglePauseResume() {
        val current = ttsManager.state.value
        if (current.isPaused) {
            ttsManager.resume()
        } else if (current.isSpeaking) {
            ttsManager.pause()
        }
    }

    fun stopChatSpeech() {
        ttsManager.cancelSource(SpeechQueueItem.SOURCE_CHAT)
    }

    fun onChatConversationChanged() {
        lastAutoSpokenMessageId = null
        ttsManager.cancelSource(SpeechQueueItem.SOURCE_CHAT)
    }

    fun onAssistantReplyCompleted(messageId: Long, text: String) {
        if (!speechPreferences.value.autoSpeak) return
        if (messageId <= 0L || messageId == lastAutoSpokenMessageId) return
        lastAutoSpokenMessageId = messageId
        speakChatMessage(messageId, text)
    }

    fun startVoiceConversationSession(): String {
        val prefs = speechPreferences.value
        val activeId = ttsManager.state.value.activeProviderId
        val voiceId = prefs.selectedVoiceId ?: activeId?.let { voiceManager.getSelectedVoiceId(it) }
        val processed = SpeechStyleProcessor.process(
            rawText = "ok",
            preferences = prefs,
            capabilities = ttsManager.state.value.capabilities
        )
        return voiceConversationController.startNewSession(
            voiceId = voiceId,
            languageTag = prefs.languageTag.ifBlank { null },
            speechRate = processed.effectiveRate,
            pitch = processed.effectivePitch,
            styleHint = processed.nativeStyleHint
        )
    }

    fun endVoiceConversationSession() {
        voiceConversationController.endSession()
    }

    fun onVoiceConversationStreamProgress(cumulativeText: String, sessionId: String? = null) {
        voiceConversationController.onAssistantResponseProgress(cumulativeText, sessionId)
    }

    fun onVoiceConversationStreamCompleted(sessionId: String? = null) {
        voiceConversationController.onAssistantStreamCompleted(sessionId)
    }

    fun onVoiceConversationBargeIn() {
        voiceConversationController.onUserBargeIn()
    }

    fun dismissError() {
        ttsManager.clearError()
        _discoveryState.value = _discoveryState.value.copy(errorMessage = null, statusMessage = null)
    }

    fun updateSearchQuery(query: String) {
        _discoveryState.value = _discoveryState.value.copy(query = query, errorMessage = null)
    }

    fun searchHuggingFace(queryOverride: String? = null, category: TtsModelCategory? = null) {
        val current = _discoveryState.value
        val nextQuery = queryOverride ?: current.query
        if (current.isSearching) return
        viewModelScope.launch {
            _discoveryState.value = current.copy(
                query = nextQuery,
                selectedCategory = category,
                isSearching = true,
                errorMessage = null,
                statusMessage = null
            )
            hfTtsRepository.searchTtsModels(query = nextQuery, category = category)
                .onSuccess { page ->
                    _discoveryState.value = _discoveryState.value.copy(
                        isSearching = false,
                        searchResults = page.repos,
                        nextPageUrl = page.nextPageUrl,
                        statusMessage = if (page.repos.isEmpty()) "No public TTS repositories matched." else null
                    )
                }
                .onFailure { err ->
                    _discoveryState.value = _discoveryState.value.copy(
                        isSearching = false,
                        errorMessage = err.message ?: "Failed to search Hugging Face."
                    )
                }
        }
    }

    fun loadNextSearchPage() {
        val current = _discoveryState.value
        val nextUrl = current.nextPageUrl ?: return
        if (current.isSearching) return
        viewModelScope.launch {
            _discoveryState.value = current.copy(isSearching = true, errorMessage = null)
            hfTtsRepository.searchTtsModels(nextPageUrl = nextUrl)
                .onSuccess { page ->
                    val merged = (current.searchResults + page.repos).distinctBy { it.repoId }
                    _discoveryState.value = _discoveryState.value.copy(
                        isSearching = false,
                        searchResults = merged,
                        nextPageUrl = page.nextPageUrl
                    )
                }
                .onFailure { err ->
                    _discoveryState.value = _discoveryState.value.copy(
                        isSearching = false,
                        errorMessage = err.message ?: "Failed to load more results."
                    )
                }
        }
    }

    fun inspectRepository(rawRepoId: String) {
        if (_discoveryState.value.isInspecting) return
        viewModelScope.launch {
            _discoveryState.value = _discoveryState.value.copy(
                isInspecting = true,
                errorMessage = null,
                statusMessage = null
            )
            hfTtsRepository.inspectRepository(rawRepoId)
                .onSuccess { inspected ->
                    _discoveryState.value = _discoveryState.value.copy(
                        isInspecting = false,
                        inspectedRepo = inspected
                    )
                }
                .onFailure { err ->
                    _discoveryState.value = _discoveryState.value.copy(
                        isInspecting = false,
                        errorMessage = err.message ?: "Failed to inspect repository."
                    )
                }
        }
    }

    fun dismissInspectedRepo() {
        _discoveryState.value = _discoveryState.value.copy(inspectedRepo = null)
    }

    fun startVerifiedDownload(repo: TtsInspectedRepo) {
        viewModelScope.launch {
            ttsDownloader.enqueueDownload(repo)
                .onSuccess {
                    _discoveryState.value = _discoveryState.value.copy(
                        inspectedRepo = null,
                        statusMessage = "Queued download for ${repo.displayName} into private storage.",
                        errorMessage = null
                    )
                }
                .onFailure { err ->
                    _discoveryState.value = _discoveryState.value.copy(
                        errorMessage = err.message ?: "Could not start download."
                    )
                }
        }
    }

    fun pauseDownload(taskId: String) {
        viewModelScope.launch { ttsDownloader.pauseDownload(taskId) }
    }

    fun resumeDownload(taskId: String) {
        viewModelScope.launch {
            ttsDownloader.resumeOrRetryDownload(taskId).onFailure { err ->
                _discoveryState.value = _discoveryState.value.copy(
                    errorMessage = err.message ?: "Failed to resume download."
                )
            }
        }
    }

    fun cancelDownload(taskId: String) {
        viewModelScope.launch { ttsDownloader.cancelDownload(taskId, removePartialFiles = true) }
    }

    fun reverifyInstalledModel(modelId: String) {
        viewModelScope.launch {
            ttsModelManager.verifyInstalled(modelId)
                .onSuccess { res ->
                    _discoveryState.value = _discoveryState.value.copy(
                        statusMessage = res.summary,
                        errorMessage = null
                    )
                }
                .onFailure { err ->
                    _discoveryState.value = _discoveryState.value.copy(
                        errorMessage = err.message ?: "Verification failed."
                    )
                }
        }
    }

    fun uninstallInstalledModel(modelId: String) {
        viewModelScope.launch {
            if (ttsState.value.activeProviderId == modelId) {
                ttsManager.stop()
            }
            ttsModelManager.uninstallModel(modelId)
                .onSuccess {
                    _voicesByModel.value = _voicesByModel.value - modelId
                    _discoveryState.value = _discoveryState.value.copy(
                        statusMessage = "TTS voice pack removed from private storage.",
                        errorMessage = null
                    )
                }
                .onFailure { err ->
                    _discoveryState.value = _discoveryState.value.copy(
                        errorMessage = err.message ?: "Could not uninstall model."
                    )
                }
        }
    }

    private suspend fun findInstalledEntity(modelId: String): InstalledTtsModelEntity? {
        return ttsModelManager.installedEntities.first().firstOrNull { it.id == modelId }
    }
}
