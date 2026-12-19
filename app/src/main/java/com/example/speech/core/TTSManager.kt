package com.example.speech.core

import com.example.hardware.DeviceHardwareDetector
import com.example.hardware.DeviceHardwareSnapshot
import com.example.hardware.ThermalCondition
import com.example.speech.audio.AudioPlaybackState
import com.example.speech.audio.AudioPlayer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Snapshot of [TTSManager] runtime status exposed to UI screens without coupling to LLM state.
 */
data class TtsManagerState(
    val activeProviderId: String? = null,
    val activeProviderName: String? = null,
    val activeRuntimeKind: TtsRuntimeKind? = null,
    val capabilities: TtsCapabilities = TtsCapabilities(),
    val providerState: TtsProviderState = TtsProviderState.Uninitialized,
    val playbackState: AudioPlaybackState = AudioPlaybackState.IDLE,
    val activeUtteranceId: String? = null,
    val activeMessageId: Long? = null,
    val activeSourceTag: String? = null,
    val activeChunkIndex: Int = 0,
    val totalChunks: Int = 0,
    val pendingQueueCount: Int = 0,
    val volume: Float = 1.0f,
    val lastError: String? = null
) {
    val isSpeaking: Boolean
        get() = playbackState == AudioPlaybackState.PLAYING || providerState is TtsProviderState.Synthesizing

    val isPaused: Boolean
        get() = playbackState == AudioPlaybackState.PAUSED
}

/**
 * Central coordinator for the decoupled offline TTS subsystem.
 *
 * Responsibilities:
 * - Holds at most ONE heavy native TTS provider initialized at a time.
 * - Sizes CPU threads read-only from [DeviceHardwareSnapshot] (never touching LLM runtime).
 * - Dispatches ordered [SpeechQueue] items & sentence chunks on background dispatchers.
 * - Handles interruption/preemption, pause/resume/stop, and OOM errors gracefully.
 */
class TTSManager(
    private val hardwareDetector: DeviceHardwareDetector,
    private val audioPlayer: AudioPlayer,
    private val workerDispatcher: CoroutineDispatcher = Dispatchers.Default
) {
    private val exceptionHandler = CoroutineExceptionHandler { _, throwable ->
        _state.update { it.copy(lastError = throwable.message ?: "TTS background failure.") }
    }
    private val scope = CoroutineScope(SupervisorJob() + workerDispatcher + exceptionHandler)

    val queue: SpeechQueue = SpeechQueue()

    private val providerMutex = Mutex()
    private val dispatchLock = Any()

    @Volatile
    private var activeProvider: TTSProvider? = null

    @Volatile
    private var activeJob: Job? = null

    private val _state = MutableStateFlow(TtsManagerState())
    val state: StateFlow<TtsManagerState> = _state.asStateFlow()

    init {
        scope.launch {
            audioPlayer.playbackState.collect { playState ->
                _state.update { it.copy(playbackState = playState) }
            }
        }
        scope.launch {
            queue.snapshot.collect { snap ->
                _state.update {
                    it.copy(
                        pendingQueueCount = snap.pendingCount,
                        activeChunkIndex = snap.activeChunkIndex,
                        totalChunks = snap.activeItem?.chunks?.size ?: 0
                    )
                }
            }
        }
    }

    /**
     * Activates and initializes [provider]. Releases any previously loaded provider first
     * so at most one heavy TTS runtime stays resident in memory.
     */
    suspend fun setProvider(
        provider: TTSProvider,
        modelDirectoryPath: String? = null,
        preferredVoiceId: String? = null,
        defaultLanguageTag: String? = null,
        requiredRamBytes: Long = 0L
    ): Result<Unit> = providerMutex.withLock {
        stop()

        val hardware = runCatching { hardwareDetector.lightweightInitialSnapshot() }.getOrNull()
        if (provider.isHeavyNativeModel && requiredRamBytes > 0L && hardware != null) {
            val minSafeAvailable = requiredRamBytes + MIN_FREE_RAM_RESERVE_BYTES
            if (hardware.availablePhysicalRamBytes in 1L until minSafeAvailable) {
                val msg = "Insufficient free RAM to load ${provider.displayName} safely while keeping chat responsive."
                _state.update { it.copy(lastError = msg) }
                return@withLock Result.failure(IllegalStateException(msg))
            }
        }

        val previous = activeProvider
        if (previous != null && previous !== provider) {
            runCatching { previous.release() }
        }

        val threads = computeRecommendedCpuThreads(hardware)
        _state.update {
            it.copy(
                activeProviderId = provider.id,
                activeProviderName = provider.displayName,
                activeRuntimeKind = provider.runtimeKind,
                capabilities = provider.capabilities,
                providerState = TtsProviderState.Initializing,
                lastError = null
            )
        }

        return@withLock try {
            val result = provider.initialize(
                TtsInitConfig(
                    modelDirectoryPath = modelDirectoryPath,
                    threadCount = threads,
                    defaultLanguageTag = defaultLanguageTag,
                    preferredVoiceId = preferredVoiceId
                )
            )
            if (result.isSuccess) {
                activeProvider = provider
                _state.update {
                    it.copy(
                        capabilities = provider.capabilities,
                        providerState = provider.state.value,
                        lastError = null
                    )
                }
            } else {
                val errMsg = result.exceptionOrNull()?.message ?: "Failed to initialize ${provider.displayName}."
                _state.update {
                    it.copy(
                        providerState = TtsProviderState.Error(errMsg),
                        lastError = errMsg
                    )
                }
            }
            result
        } catch (oom: OutOfMemoryError) {
            runCatching { provider.release() }
            val msg = "Out of memory while loading ${provider.displayName}. Chat remains unaffected."
            _state.update {
                it.copy(
                    providerState = TtsProviderState.Error(msg, recoverable = true),
                    lastError = msg
                )
            }
            Result.failure(IllegalStateException(msg, oom))
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            val msg = t.message ?: "Unexpected error initializing ${provider.displayName}."
            _state.update {
                it.copy(
                    providerState = TtsProviderState.Error(msg),
                    lastError = msg
                )
            }
            Result.failure(t)
        }
    }

    /**
     * Immediately replaces any queued/active speech and speaks [text] from chunk 0.
     */
    fun speak(
        text: String,
        sourceTag: String = SpeechQueueItem.SOURCE_GENERAL,
        messageId: Long? = null,
        voiceId: String? = null,
        languageTag: String? = null,
        speechRate: Float = 1.0f,
        pitch: Float = 1.0f,
        styleHint: String? = null,
        replaceQueue: Boolean = true
    ): String? {
        val item = SpeechQueueItem(
            text = text,
            sourceTag = sourceTag,
            messageId = messageId,
            voiceId = voiceId,
            languageTag = languageTag,
            speechRate = speechRate.coerceIn(0.4f, 2.5f),
            pitch = pitch.coerceIn(0.5f, 2.0f),
            styleHint = styleHint
        )
        if (item.chunks.isEmpty()) return null

        if (replaceQueue) {
            interruptActiveOnly()
            queue.replaceAll(item)
        } else {
            queue.enqueue(item)
        }
        _state.update { it.copy(lastError = null) }
        ensureDispatchLoopRunning()
        return item.utteranceId
    }

    fun pause() {
        audioPlayer.pause()
    }

    fun resume() {
        audioPlayer.resume()
    }

    fun stop() {
        queue.clear()
        interruptActiveOnly()
        _state.update {
            it.copy(
                activeUtteranceId = null,
                activeMessageId = null,
                activeSourceTag = null,
                activeChunkIndex = 0,
                totalChunks = 0
            )
        }
    }

    fun cancelSource(sourceTag: String) {
        val activeMatched = queue.cancelBySource(sourceTag)
        if (activeMatched) {
            interruptActiveOnly()
            ensureDispatchLoopRunning()
        }
    }

    fun cancelMessage(messageId: Long) {
        val activeMatched = queue.cancelByMessageId(messageId)
        if (activeMatched) {
            interruptActiveOnly()
            ensureDispatchLoopRunning()
        }
    }

    fun setVolume(volume: Float) {
        val clamped = volume.coerceIn(0f, 1f)
        audioPlayer.setVolume(clamped)
        _state.update { it.copy(volume = clamped) }
    }

    fun clearError() {
        _state.update { it.copy(lastError = null) }
    }

    fun getActiveProvider(): TTSProvider? = activeProvider

    suspend fun getAvailableVoices(): List<TtsVoiceDescriptor> {
        return activeProvider?.getAvailableVoices().orEmpty()
    }

    fun release() {
        stop()
        runCatching { audioPlayer.release() }
        runCatching { activeProvider?.release() }
        activeProvider = null
        scope.cancel()
        _state.update {
            it.copy(
                activeProviderId = null,
                activeProviderName = null,
                activeRuntimeKind = null,
                providerState = TtsProviderState.Released,
                playbackState = AudioPlaybackState.IDLE
            )
        }
    }

    private fun interruptActiveOnly() {
        synchronized(dispatchLock) {
            activeJob?.cancel()
            activeJob = null
        }
        runCatching { activeProvider?.stop() }
        runCatching { audioPlayer.stop() }
    }

    private fun ensureDispatchLoopRunning() {
        synchronized(dispatchLock) {
            if (activeJob?.isActive == true) return
            activeJob = scope.launch {
                processQueueLoop()
            }
        }
    }

    private suspend fun processQueueLoop() {
        while (scope.isActive) {
            val item = queue.pollNext() ?: break
            val provider = activeProvider
            if (provider == null) {
                val msg = "No TTS provider is initialized yet."
                _state.update { it.copy(lastError = msg) }
                queue.markActiveComplete(item.utteranceId)
                break
            }

            _state.update {
                it.copy(
                    activeUtteranceId = item.utteranceId,
                    activeMessageId = item.messageId,
                    activeSourceTag = item.sourceTag,
                    activeChunkIndex = 0,
                    totalChunks = item.chunks.size,
                    lastError = null
                )
            }

            try {
                for ((idx, chunkText) in item.chunks.withIndex()) {
                    queue.updateActiveChunk(item.utteranceId, idx)
                    val isLastChunkOfItem = idx == item.chunks.lastIndex
                    val req = TtsSynthesisRequest(
                        utteranceId = "${item.utteranceId}_$idx",
                        text = chunkText,
                        voiceId = item.voiceId,
                        languageTag = item.languageTag,
                        speechRate = item.speechRate,
                        pitch = if (provider.capabilities.supportsPitch) item.pitch else 1.0f,
                        styleHint = if (provider.capabilities.supportsNativeEmotion) item.styleHint else null,
                        chunkIndex = idx,
                        isFinalChunk = isLastChunkOfItem
                    )
                    _state.update { it.copy(providerState = TtsProviderState.Synthesizing) }
                    provider.generate(req).collect { audio ->
                        val effectiveAudio = if (isLastChunkOfItem && audio.isFinalChunk) {
                            audio
                        } else {
                            audio.copy(isFinalChunk = false)
                        }
                        val playRes = audioPlayer.playChunk(effectiveAudio)
                        if (playRes.isFailure) {
                            throw playRes.exceptionOrNull()
                                ?: IllegalStateException("Audio playback failed.")
                        }
                    }
                    _state.update { it.copy(providerState = provider.state.value) }
                }
                audioPlayer.markStreamFinished()
            } catch (ce: CancellationException) {
                throw ce
            } catch (oom: OutOfMemoryError) {
                val msg = "Out of memory during speech synthesis; stopped safely."
                _state.update { it.copy(lastError = msg, providerState = TtsProviderState.Error(msg)) }
            } catch (t: Throwable) {
                val msg = t.message ?: "Speech synthesis failed."
                _state.update { it.copy(lastError = msg, providerState = provider.state.value) }
            } finally {
                queue.markActiveComplete(item.utteranceId)
                _state.update {
                    if (it.activeUtteranceId == item.utteranceId) {
                        it.copy(
                            activeUtteranceId = null,
                            activeMessageId = null,
                            activeSourceTag = null,
                            activeChunkIndex = 0,
                            totalChunks = 0,
                            providerState = activeProvider?.state?.value ?: TtsProviderState.Uninitialized
                        )
                    } else {
                        it
                    }
                }
            }
        }
    }

    companion object {
        // Reserve ~768 MB free RAM above a heavy TTS model so foreground chat remains responsive
        const val MIN_FREE_RAM_RESERVE_BYTES = 768L * 1024L * 1024L

        /**
         * CPU-first thread policy leaving headroom for OS & LLM threads.
         */
        fun computeRecommendedCpuThreads(snapshot: DeviceHardwareSnapshot?): Int {
            if (snapshot == null) return 2
            return when (snapshot.thermalStatus) {
                ThermalCondition.SEVERE,
                ThermalCondition.CRITICAL,
                ThermalCondition.EMERGENCY,
                ThermalCondition.SHUTDOWN -> 1

                ThermalCondition.MODERATE -> 2
                else -> {
                    val pCores = snapshot.performanceCoreCount.coerceAtLeast(2)
                    (pCores / 2).coerceIn(2, 4)
                }
            }
        }
    }
}
