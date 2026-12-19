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
import com.example.speech.providers.OnnxModelConfigParser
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
        viewModelScope.launch {
            val savedPrefs = runCatching { speechPrefsRepo.preferencesFlow.first() }.getOrNull()
            val savedModelId = savedPrefs?.selectedModelId
                ?: runCatching {
                    ttsModelManager.installedEntities.first().firstOrNull { it.isActive }?.id
                }.getOrNull()
            if (!savedModelId.isNullOrBlank() && ttsManager.getActiveProvider() == null) {
                selectAndActivateModelSuspend(savedModelId)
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
        selectAndActivateModel(TTSModelCatalog.ID_ANDROID_SYSTEM)
    }

    fun activateModel(model: TTSModelMetadata) {
        selectAndActivateModel(model.id)
    }

    fun selectAndActivateModel(modelId: String) {
        if (_isActivatingModel.value) return
        viewModelScope.launch {
            selectAndActivateModelSuspend(modelId)
        }
    }

    private suspend fun selectAndActivateModelSuspend(modelId: String): Result<Unit> {
        val isAndroid = modelId == TTSModelCatalog.ID_ANDROID_SYSTEM
        if (isAndroid) _isCheckingSystemTts.value = true
        _isActivatingModel.value = true
        return try {
            if (isAndroid) {
                val res = ttsManager.setProvider(androidTtsProvider)
                if (res.isSuccess) {
                    ttsModelManager.selectActiveModel(null)
                    speechPrefsRepo.updateSelectedModel(TTSModelCatalog.ID_ANDROID_SYSTEM)
                    val voices = voiceManager.listVoicesForModel(
                        modelId = TTSModelCatalog.ID_ANDROID_SYSTEM,
                        activeProvider = androidTtsProvider
                    )
                    _voicesByModel.value = _voicesByModel.value + (TTSModelCatalog.ID_ANDROID_SYSTEM to voices)
                    reconcileSelectedVoice(TTSModelCatalog.ID_ANDROID_SYSTEM, voices)
                    _discoveryState.value = _discoveryState.value.copy(
                        statusMessage = "Android System Voices ready offline.",
                        errorMessage = null
                    )
                } else {
                    _discoveryState.value = _discoveryState.value.copy(
                        errorMessage = res.exceptionOrNull()?.message ?: "Offline Android voices unavailable."
                    )
                }
                res
            } else {
                val initialInstalled = findInstalledEntity(modelId)
                if (initialInstalled == null) {
                    val msg = "Model files are not installed locally."
                    _discoveryState.value = _discoveryState.value.copy(errorMessage = msg)
                    return Result.failure(IllegalStateException(msg))
                }
                val runtimeKind = runCatching { TtsRuntimeKind.valueOf(initialInstalled.runtimeKindName) }
                    .getOrDefault(TtsRuntimeKind.ONNX_RUNTIME)
                val installed = if (runtimeKind == TtsRuntimeKind.ONNX_RUNTIME) {
                    repairIncompleteTtsPackIfNeeded(initialInstalled)
                } else {
                    initialInstalled
                }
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
                val existingVoice = voiceManager.getSelectedVoiceId(installed.id)
                    ?: speechPreferences.value.selectedVoiceId
                val estimatedRam = catalogModels.value.firstOrNull { it.id == installed.id }?.estimatedRamBytes
                    ?: (installed.totalSizeBytes * 2L).takeIf { it > 0L }
                    ?: 0L
                val res = ttsManager.setProvider(
                    provider = provider,
                    modelDirectoryPath = installed.installDirPath,
                    preferredVoiceId = existingVoice,
                    requiredRamBytes = estimatedRam
                )
                if (res.isSuccess) {
                    ttsModelManager.selectActiveModel(installed.id)
                    speechPrefsRepo.updateSelectedModel(installed.id)
                    val voices = voiceManager.listVoicesForModel(
                        modelId = installed.id,
                        installedEntity = installed,
                        activeProvider = provider
                    )
                    _voicesByModel.value = _voicesByModel.value + (installed.id to voices)
                    reconcileSelectedVoice(installed.id, voices)
                    _discoveryState.value = _discoveryState.value.copy(
                        statusMessage = "${installed.displayName} loaded offline.",
                        errorMessage = null
                    )
                } else {
                    _discoveryState.value = _discoveryState.value.copy(
                        errorMessage = res.exceptionOrNull()?.message ?: "Failed to load TTS runtime."
                    )
                }
                res
            }
        } finally {
            if (isAndroid) _isCheckingSystemTts.value = false
            _isActivatingModel.value = false
        }
    }

    private suspend fun reconcileSelectedVoice(modelId: String, voices: List<VoiceMetadata>) {
        val currentPrefVoice = speechPreferences.value.selectedVoiceId
        val validIds = voices.map { it.id }.toSet()
        val chosen = when {
            currentPrefVoice != null && currentPrefVoice in validIds -> currentPrefVoice
            voiceManager.getSelectedVoiceId(modelId)?.let { it in validIds } == true ->
                voiceManager.getSelectedVoiceId(modelId)
            else -> voices.firstOrNull()?.id
        }
        if (chosen != null) {
            voiceManager.selectVoice(modelId, chosen)
            if (chosen != currentPrefVoice) {
                speechPrefsRepo.updateSelectedVoice(chosen)
            }
        } else if (currentPrefVoice != null) {
            speechPrefsRepo.updateSelectedVoice(null)
        }
    }

    private suspend fun ensureActiveProviderReady(preferredModelId: String? = null): Result<Unit> {
        val currentProvider = ttsManager.getActiveProvider()
        val currentState = ttsManager.state.value.providerState
        if (currentProvider != null && currentState is com.example.speech.core.TtsProviderState.Ready &&
            (preferredModelId == null || currentProvider.id == preferredModelId)
        ) {
            return Result.success(Unit)
        }
        val targetModelId = preferredModelId
            ?: speechPreferences.value.selectedModelId
            ?: runCatching { ttsModelManager.installedEntities.first().firstOrNull { it.isActive }?.id }.getOrNull()
            ?: TTSModelCatalog.ID_ANDROID_SYSTEM
        return selectAndActivateModelSuspend(targetModelId)
    }

    fun refreshVoicesForModel(modelId: String) {
        viewModelScope.launch {
            if (modelId == TTSModelCatalog.ID_ANDROID_SYSTEM &&
                androidTtsProvider.state.value !is com.example.speech.core.TtsProviderState.Ready
            ) {
                ttsManager.setProvider(androidTtsProvider)
            }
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
        viewModelScope.launch {
            val ready = ensureActiveProviderReady(voice.modelId)
            if (ready.isFailure) return@launch
            voiceManager.selectVoice(voice.modelId, voice.id)
            speechPrefsRepo.updateSelectedModel(voice.modelId)
            speechPrefsRepo.updateSelectedVoice(voice.id)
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
    }

    fun previewAndroidTts() {
        viewModelScope.launch {
            val ready = ensureActiveProviderReady()
            if (ready.isFailure) return@launch
            val prefs = speechPreferences.value
            val activeId = ttsManager.state.value.activeProviderId ?: TTSModelCatalog.ID_ANDROID_SYSTEM
            val selectedVoiceId = prefs.selectedVoiceId ?: voiceManager.getSelectedVoiceId(activeId)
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
     * Lazily initializes the user's selected/active TTS model (falling back to Android Voices).
     */
    fun speakChatMessage(messageId: Long, text: String) {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return
        viewModelScope.launch {
            val initRes = ensureActiveProviderReady()
            if (initRes.isFailure) return@launch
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

    suspend fun prepareAndStartVoiceSession(): Result<String> {
        val ready = ensureActiveProviderReady()
        if (ready.isFailure) {
            val err = ready.exceptionOrNull() ?: IllegalStateException("TTS voice engine failed to initialize.")
            return Result.failure(err)
        }
        val prefs = speechPreferences.value
        val activeId = ttsManager.state.value.activeProviderId
        val voiceId = prefs.selectedVoiceId ?: activeId?.let { voiceManager.getSelectedVoiceId(it) }
        val processed = SpeechStyleProcessor.process(
            rawText = "ok",
            preferences = prefs,
            capabilities = ttsManager.state.value.capabilities
        )
        val sid = voiceConversationController.startNewSession(
            voiceId = voiceId,
            languageTag = prefs.languageTag.ifBlank { null },
            speechRate = processed.effectiveRate,
            pitch = processed.effectivePitch,
            styleHint = processed.nativeStyleHint
        )
        return Result.success(sid)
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
        val sid = voiceConversationController.startNewSession(
            voiceId = voiceId,
            languageTag = prefs.languageTag.ifBlank { null },
            speechRate = processed.effectiveRate,
            pitch = processed.effectivePitch,
            styleHint = processed.nativeStyleHint
        )
        viewModelScope.launch {
            if (ensureActiveProviderReady().isSuccess) {
                val refreshedPrefs = speechPreferences.value
                val refreshedActiveId = ttsManager.state.value.activeProviderId
                val refreshedVoiceId = refreshedPrefs.selectedVoiceId
                    ?: refreshedActiveId?.let { voiceManager.getSelectedVoiceId(it) }
                val refreshedProcessed = SpeechStyleProcessor.process(
                    rawText = "ok",
                    preferences = refreshedPrefs,
                    capabilities = ttsManager.state.value.capabilities
                )
                voiceConversationController.updateSpeechParams(
                    voiceId = refreshedVoiceId,
                    languageTag = refreshedPrefs.languageTag.ifBlank { null },
                    speechRate = refreshedProcessed.effectiveRate,
                    pitch = refreshedProcessed.effectivePitch,
                    styleHint = refreshedProcessed.nativeStyleHint
                )
            }
        }
        return sid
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
            if (speechPreferences.value.selectedModelId == modelId) {
                speechPrefsRepo.updateSelectedModel(null)
                speechPrefsRepo.updateSelectedVoice(null)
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

    /**
     * Repairs already-downloaded ONNX TTS directories (such as `supertonic-3` downloaded before
     * `tts.json`, `unicode_indexer.json`, and `voice_styles/<voice>.json` classification was added)
     * by fetching missing companion metadata/voice files directly into [InstalledTtsModelEntity.installDirPath].
     */
    private suspend fun repairIncompleteTtsPackIfNeeded(
        installed: InstalledTtsModelEntity
    ): InstalledTtsModelEntity {
        val installDir = java.io.File(installed.installDirPath)
        if (!installDir.isDirectory) return installed
        val parsed = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            OnnxModelConfigParser.parseDirectory(installDir)
        }
        val needsCompanionRepair = parsed.isIncompleteSupertonicPack || parsed.configFilePath == null
        if (!needsCompanionRepair) return installed

        val inspected = hfTtsRepository.inspectRepository(installed.repoId).getOrNull() ?: return installed
        val missingEntries = inspected.downloadFiles.filter { entry ->
            val target = runCatching {
                com.example.speech.models.TTSModelVerifier.resolveSafeFile(installDir, entry.path)
            }.getOrNull() ?: return@filter false
            !target.isFile || target.length() <= 0L ||
                (entry.sizeBytes != null && entry.sizeBytes > 0L && target.length() != entry.sizeBytes)
        }
        if (missingEntries.isEmpty()) return installed

        _discoveryState.value = _discoveryState.value.copy(
            statusMessage = "Downloading ${missingEntries.size} missing metadata/voice file(s) for ${installed.displayName}…",
            errorMessage = null
        )

        val repaired = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            val hfToken = runCatching {
                com.example.security.KeystoreCryptoManager(app).getSecret(com.example.security.KeystoreCryptoManager.KEY_HF_TOKEN)
            }.getOrNull()
            val client = okhttp3.OkHttpClient.Builder()
                .connectTimeout(20, java.util.concurrent.TimeUnit.SECONDS)
                .readTimeout(45, java.util.concurrent.TimeUnit.SECONDS)
                .followRedirects(true)
                .build()

            var anyDownloaded = false
            for (entry in missingEntries) {
                val dest = runCatching {
                    com.example.speech.models.TTSModelVerifier.resolveSafeFile(installDir, entry.path)
                }.getOrNull() ?: continue
                dest.parentFile?.mkdirs()
                val reqBuilder = okhttp3.Request.Builder()
                    .url(TtsModelDownloadWorker.buildResolveUrl(installed.repoId, entry.path))
                if (!hfToken.isNullOrBlank()) {
                    reqBuilder.addHeader("Authorization", "Bearer $hfToken")
                }
                val tmp = java.io.File("${dest.absolutePath}.part")
                runCatching {
                    client.newCall(reqBuilder.build()).execute().use { resp ->
                        if (resp.isSuccessful) {
                            resp.body?.byteStream()?.use { input ->
                                tmp.outputStream().use { out -> input.copyTo(out) }
                            }
                            if (tmp.length() > 0L) {
                                if (!tmp.renameTo(dest)) {
                                    tmp.copyTo(dest, overwrite = true)
                                    tmp.delete()
                                }
                                anyDownloaded = true
                            }
                        }
                    }
                }
                if (tmp.exists()) tmp.delete()
            }
            anyDownloaded
        }

        if (!repaired) return installed

        val newManifestJson = inspected.manifestToJson()
        val verification = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            com.example.speech.models.TTSModelVerifier.verifyInstalledModel(
                installDir,
                com.example.speech.models.TTSModelVerifier.parseManifestJson(newManifestJson)
            )
        }
        val repairedConfig = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            OnnxModelConfigParser.parseDirectory(installDir)
        }
        val updated = installed.copy(
            totalSizeBytes = if (verification.verifiedTotalBytes > 0L) verification.verifiedTotalBytes else installed.totalSizeBytes,
            voiceCount = repairedConfig.speakers.size.takeIf { it > 0 } ?: installed.voiceCount,
            sha256AllVerified = verification.allChecksumsVerified,
            sha256PartialVerified = verification.anyChecksumVerified,
            manifestJson = newManifestJson,
            offlineReady = verification.offlineReady
        )
        ttsModelManager.updateInstalledEntity(updated)
        return updated
    }
}
