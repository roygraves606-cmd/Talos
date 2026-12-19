package com.example.inference

import android.content.ComponentCallbacks2
import android.content.Context
import android.content.res.Configuration
import com.example.data.local.DownloadedModelEntity
import com.example.hardware.CompatibilityTier
import com.example.hardware.DeviceHardwareDetector
import com.example.hardware.InferenceBackendCapability
import com.example.hardware.ModelCompatibilityManager
import com.example.hardware.ModelSpecForCompatibility
import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.Content
import com.google.ai.edge.litertlm.Contents
import com.google.ai.edge.litertlm.Conversation
import com.google.ai.edge.litertlm.ConversationConfig
import com.google.ai.edge.litertlm.Engine
import com.google.ai.edge.litertlm.EngineConfig
import com.google.ai.edge.litertlm.InputData
import com.google.ai.edge.litertlm.ResponseCallback
import com.google.ai.edge.litertlm.SamplerConfig
import com.google.ai.edge.litertlm.Session
import com.google.ai.edge.litertlm.SessionConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

data class InferenceRuntimeState(
    val activeModel: DownloadedModelEntity? = null,
    val activeBackend: InferenceBackendCapability? = null,
    val isLoading: Boolean = false,
    val loadingStatusText: String? = null,
    val isReady: Boolean = false,
    val isGenerating: Boolean = false,
    val estimatedModelRamBytes: Long = 0L,
    val lastError: String? = null,
    val memoryPressureWarning: String? = null,
    val thermalWarning: String? = null,
    val conversationEpoch: Long = 0L,
    val metrics: InferenceMetrics = InferenceMetrics()
)

data class InferenceSamplerSettings(
    val systemPrompt: String = DEFAULT_SYSTEM_PROMPT,
    val temperature: Double = ThermalThrottlePolicy.DEFAULT_SAMPLING_TEMPERATURE,
    val topP: Double = 0.95,
    val topK: Int = 40,
    val contextLength: Int = LlamaCppRunner.DEFAULT_MOBILE_CTX,
    val speedMode: InferenceSpeedMode = InferenceSpeedMode.BALANCED
) {
    companion object {
        const val DEFAULT_SYSTEM_PROMPT =
            "You are LocalMind AI, a concise, accurate, offline-first workstation assistant running locally on Android."
    }
}

/**
 * Coordinates on-device LLM inference across both [LlamaCppRunner] ("GGUF" header) and
 * LiteRT-LM ("LITERTLM" header) behind a single model-in-memory lifecycle.
 *
 * Key fixes:
 * 1. Binary header detection via [ModelHeaderDetector] ("GGUF" -> llama.cpp, "LITERTLM" -> LiteRT-LM).
 * 2. Automatic fallback to LiteRT-LM [Session.generateContentStream] with [ChatPromptFormatter]
 *    whenever a bundle's embedded Jinja template throws "string and sequence" / "Failed to apply template".
 * 3. Non-deadlocking cancellation: [stopGeneration] calls atomic/volatile cancel hooks directly
 *    without queueing behind the blocked single-thread engine executor.
 * 4. First-token and total generation timeouts, real telemetry (load ms, TTFT, tok/s), thermal guardrails,
 *    and explicit [clearError] support so stale error banners never linger.
 */
class LiteRtLmInferenceEngine(
    private val context: Context,
    private val hardwareDetector: DeviceHardwareDetector,
    private val compatibilityManager: ModelCompatibilityManager,
    private val llamaCppRunner: LlamaCppRunner = LlamaCppRunner(context)
) : ComponentCallbacks2 {

    private val executor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "localmind-inference-engine")
    }
    private val engineDispatcher: CoroutineDispatcher = executor.asCoroutineDispatcher()
    private val scope = CoroutineScope(SupervisorJob() + engineDispatcher)
    private val cancelScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mutex = Mutex()

    private var engine: Engine? = null
    @Volatile
    private var conversation: Conversation? = null
    @Volatile
    private var activeRawSession: Session? = null
    @Volatile
    private var activeSingleTurnConversation: Conversation? = null
    @Volatile
    private var useRawSessionMode: Boolean = false
    @Volatile
    private var activeArchitectureHint: String = ""
    private val rawSessionHistory = mutableListOf<Pair<String, String>>()

    private var currentSettings: InferenceSamplerSettings = InferenceSamplerSettings()
    @Volatile
    private var useLlamaCppRuntime = false
    private val cancelRequested = AtomicBoolean(false)

    private val crashPrefs by lazy {
        context.getSharedPreferences("litert_crash_guard", Context.MODE_PRIVATE)
    }

    private val _state = MutableStateFlow(InferenceRuntimeState())
    val state: StateFlow<InferenceRuntimeState> = _state.asStateFlow()

    init {
        context.registerComponentCallbacks(this)
    }

    private fun logInfo(message: String) {
        runCatching { android.util.Log.i(LOG_TAG, message) }
    }

    private fun logError(message: String, t: Throwable? = null) {
        runCatching {
            if (t != null) android.util.Log.e(LOG_TAG, message, t)
            else android.util.Log.e(LOG_TAG, message)
        }
    }

    fun clearError() {
        _state.update { it.copy(lastError = null, memoryPressureWarning = null, thermalWarning = null) }
    }

    suspend fun loadModel(
        model: DownloadedModelEntity,
        settings: InferenceSamplerSettings = currentSettings,
        preferredBackend: InferenceBackendCapability? = null,
        mmprojFile: File? = null
    ): Result<InferenceBackendCapability> {
        // Cancel any stuck/in-flight generation IMMEDIATELY off the engine thread so load never stalls
        if (_state.value.isGenerating) {
            stopGeneration()
        }

        // Immediate UI feedback BEFORE acquiring engine lock
        _state.update {
            it.copy(
                activeModel = model,
                isLoading = true,
                loadingStatusText = "Inspecting ${model.displayName} header & free RAM…",
                isReady = false,
                lastError = null
            )
        }

        return withContext(engineDispatcher) {
            mutex.withLock {
                val loadStartMs = System.currentTimeMillis()
                val file = File(model.localPath)
                val fileCheckError = validateModelFileOnDisk(file, model.fileSizeBytes)
                if (fileCheckError != null) {
                    _state.update {
                        it.copy(
                            activeModel = null,
                            activeBackend = null,
                            isLoading = false,
                            loadingStatusText = null,
                            isReady = false,
                            lastError = fileCheckError
                        )
                    }
                    return@withContext Result.failure(IllegalStateException(fileCheckError))
                }

                // Detect format STRICTLY from binary header, never filename extension
                val detectedFormat = ModelHeaderDetector.detect(file)
                if (detectedFormat is DetectedModelFormat.Unsupported) {
                    _state.update {
                        it.copy(
                            activeModel = null,
                            activeBackend = null,
                            isLoading = false,
                            loadingStatusText = null,
                            isReady = false,
                            lastError = detectedFormat.reason
                        )
                    }
                    return@withContext Result.failure(IllegalStateException(detectedFormat.reason))
                }

                val isGgufModel = detectedFormat == DetectedModelFormat.Gguf

                // Check thermal guardrails & free RAM before loading
                val snapshot = hardwareDetector.collectSnapshot()
                val thermal = ThermalThrottlePolicy.evaluate(snapshot, settings.speedMode)
                if (thermal.shouldBlockInference) {
                    val err = thermal.warningMessage ?: "Device is overheating; model load paused."
                    _state.update {
                        it.copy(
                            activeModel = null,
                            activeBackend = null,
                            isLoading = false,
                            loadingStatusText = null,
                            isReady = false,
                            thermalWarning = err,
                            lastError = err
                        )
                    }
                    return@withContext Result.failure(IllegalStateException(err))
                }

                val runtimeFormat = detectedFormat.toRuntimeFormatSupport()
                val effectiveCtx = (thermal.recommendedMaxContext?.let { minOf(settings.contextLength, it) }
                    ?: settings.contextLength).coerceIn(512, 4096)
                val spec = ModelSpecForCompatibility(
                    modelId = model.repoId,
                    displayName = model.displayName,
                    architecture = model.architecture,
                    parameterBillions = model.parameterBillions.takeIf { it > 0.0 },
                    quantization = model.quantization,
                    weightSizeBytes = file.length(),
                    contextLength = effectiveCtx,
                    runtimeFormat = runtimeFormat,
                    primaryArtifactName = model.fileName,
                    requiresConversion = false,
                    supportsGpuBackend = !isGgufModel && model.supportsGpu
                )
                val compat = compatibilityManager.evaluate(
                    model = spec,
                    hardware = snapshot,
                    targetContextLength = effectiveCtx,
                    alreadyDownloaded = true
                )
                if (compat.tier == CompatibilityTier.RED || !compat.canRunOnDevice) {
                    val err = "Cannot load ${model.displayName}: ${compat.reasons.joinToString(" ")}"
                    _state.update {
                        it.copy(
                            activeModel = null,
                            activeBackend = null,
                            isLoading = false,
                            loadingStatusText = null,
                            isReady = false,
                            lastError = err
                        )
                    }
                    return@withContext Result.failure(IllegalStateException(err))
                }

                // Always unload any existing model completely before loading another (single-model invariant)
                releaseInternalLocked()

                if (isGgufModel) {
                    _state.update {
                        it.copy(
                            activeModel = model,
                            activeBackend = InferenceBackendCapability.LLAMA_CPP,
                            isLoading = true,
                            loadingStatusText = "Loading GGUF into llama.cpp (${effectiveCtx} ctx)…",
                            isReady = false,
                            lastError = null,
                            memoryPressureWarning = compat.warnings.firstOrNull(),
                            thermalWarning = thermal.warningMessage,
                            estimatedModelRamBytes = compat.estimatedTotalRuntimeRamBytes
                        )
                    }
                    val llamaRes = llamaCppRunner.loadModel(
                        file = file,
                        settings = settings.copy(contextLength = effectiveCtx),
                        hardware = snapshot,
                        architectureHint = "${model.architecture} ${model.displayName}",
                        expectedFileSizeBytes = model.fileSizeBytes,
                        mmprojFile = mmprojFile
                    )
                    return@withContext llamaRes.fold(
                        onSuccess = {
                            useLlamaCppRuntime = true
                            useRawSessionMode = false
                            activeArchitectureHint = "${model.architecture} ${model.displayName}"
                            currentSettings = settings.copy(contextLength = effectiveCtx)
                            val loadElapsed = (System.currentTimeMillis() - loadStartMs).coerceAtLeast(1L)
                            _state.update {
                                it.copy(
                                    activeModel = model,
                                    activeBackend = InferenceBackendCapability.LLAMA_CPP,
                                    isLoading = false,
                                    loadingStatusText = null,
                                    isReady = true,
                                    lastError = null,
                                    thermalWarning = thermal.warningMessage,
                                    estimatedModelRamBytes = compat.estimatedTotalRuntimeRamBytes,
                                    conversationEpoch = it.conversationEpoch + 1L,
                                    metrics = it.metrics.copy(lastLoadTimeMs = loadElapsed)
                                )
                            }
                            Result.success(InferenceBackendCapability.LLAMA_CPP)
                        },
                        onFailure = { err ->
                            useLlamaCppRuntime = false
                            val msg = err.message ?: "llama.cpp failed to load model."
                            _state.update {
                                it.copy(
                                    activeModel = null,
                                    activeBackend = null,
                                    isLoading = false,
                                    loadingStatusText = null,
                                    isReady = false,
                                    lastError = msg
                                )
                            }
                            Result.failure(err)
                        }
                    )
                }

                // LiteRT-LM path (verified LITERTLM binary header)
                val repoKey = sha256Short("${model.repoId}:${file.name}")
                val cacheRoot = File(context.noBackupFilesDir, "litert_cache/$repoKey")
                val legacyCache = File(context.cacheDir, "litert_cache")
                val lockFile = File(context.noBackupFilesDir, "litert_init_$repoKey.lock")

                var recoveryWarning: String? = null
                var disableCacheForThisLoad = crashPrefs.getBoolean("nocache_$repoKey", false)
                var blockGpuForThisLoad = crashPrefs.getBoolean("nogpu_$repoKey", false)

                if (lockFile.exists()) {
                    val prevBackend = runCatching { lockFile.readText().trim() }.getOrDefault("")
                    runCatching { lockFile.delete() }
                    runCatching { cacheRoot.deleteRecursively() }
                    runCatching { legacyCache.deleteRecursively() }
                    if (prevBackend == InferenceBackendCapability.GPU.name) {
                        blockGpuForThisLoad = true
                        crashPrefs.edit().putBoolean("nogpu_$repoKey", true).apply()
                        recoveryWarning = "Previous GPU initialization crashed; cleared cache and switched to CPU."
                    } else {
                        disableCacheForThisLoad = true
                        crashPrefs.edit().putBoolean("nocache_$repoKey", true).apply()
                        recoveryWarning = "Recovered from previous init crash; cleared cache for clean reload."
                    }
                }

                val gpuSupported = !blockGpuForThisLoad &&
                    model.supportsGpu &&
                    snapshot.supportedBackends.contains(InferenceBackendCapability.GPU)
                val autoPreferGpu = preferredBackend == null &&
                    settings.speedMode != InferenceSpeedMode.BALANCED &&
                    gpuSupported
                val wantsGpu = (preferredBackend == InferenceBackendCapability.GPU || autoPreferGpu) && gpuSupported

                _state.update {
                    it.copy(
                        activeModel = model,
                        activeBackend = if (wantsGpu) InferenceBackendCapability.GPU else InferenceBackendCapability.CPU,
                        isLoading = true,
                        loadingStatusText = "Loading LiteRT-LM (${if (wantsGpu) "GPU" else "CPU"})…",
                        isReady = false,
                        lastError = null,
                        memoryPressureWarning = recoveryWarning ?: compat.warnings.firstOrNull(),
                        thermalWarning = thermal.warningMessage,
                        estimatedModelRamBytes = compat.estimatedTotalRuntimeRamBytes
                    )
                }

                val nativeLoadRes = ensureLiteRtNativeLibrariesLoaded(context)
                if (nativeLoadRes.isFailure) {
                    val errMsg = nativeLoadRes.exceptionOrNull()?.message
                        ?: "Failed to load LiteRT-LM native runtime library (liblitertlm_jni.so)."
                    _state.update {
                        it.copy(
                            activeModel = null,
                            activeBackend = null,
                            isLoading = false,
                            loadingStatusText = null,
                            isReady = false,
                            lastError = errMsg
                        )
                    }
                    return@withContext Result.failure(
                        nativeLoadRes.exceptionOrNull() ?: IllegalStateException(errMsg)
                    )
                }

                var loadedBackend: InferenceBackendCapability? = null
                var lastInitError: Throwable? = null

                val candidateBackends = when {
                    wantsGpu -> listOf(
                        InferenceBackendCapability.GPU to Backend.GPU(),
                        InferenceBackendCapability.CPU to Backend.CPU()
                    )
                    gpuSupported -> listOf(
                        InferenceBackendCapability.CPU to Backend.CPU(),
                        InferenceBackendCapability.GPU to Backend.GPU()
                    )
                    else -> listOf(InferenceBackendCapability.CPU to Backend.CPU())
                }

                for ((cap, backendObj) in candidateBackends) {
                    val backendCacheDir = if (disableCacheForThisLoad) {
                        null
                    } else {
                        File(cacheRoot, cap.name.lowercase()).apply { mkdirs() }.absolutePath
                    }

                    runCatching {
                        lockFile.parentFile?.mkdirs()
                        lockFile.writeText(cap.name)
                    }

                    try {
                        val config = EngineConfig(
                            modelPath = file.absolutePath,
                            backend = backendObj,
                            cacheDir = backendCacheDir
                        )
                        val candidateEngine = Engine(config)
                        candidateEngine.initialize()
                        runCatching { lockFile.delete() }
                        engine = candidateEngine
                        loadedBackend = cap
                        break
                    } catch (t: Throwable) {
                        runCatching { lockFile.delete() }
                        runCatching { cacheRoot.deleteRecursively() }
                        lastInitError = t
                        engine = null
                    }
                }

                if (engine == null || loadedBackend == null) {
                    val rawMsg = lastInitError?.message ?: "Failed to initialize LiteRT-LM engine."
                    val errMsg = if (rawMsg.contains("tf_lite_prefill_decode", ignoreCase = true)) {
                        "$rawMsg\n\nThis .litertlm bundle lacks a compatible runtime subgraph for this device. Try another .litertlm bundle or a .gguf model."
                    } else {
                        rawMsg
                    }
                    _state.update {
                        it.copy(
                            activeModel = null,
                            activeBackend = null,
                            isLoading = false,
                            loadingStatusText = null,
                            isReady = false,
                            lastError = errMsg
                        )
                    }
                    return@withContext Result.failure(IllegalStateException(errMsg, lastInitError))
                }

                useLlamaCppRuntime = false
                useRawSessionMode = false
                activeArchitectureHint = "${model.architecture} ${model.displayName}"
                rawSessionHistory.clear()

                return@withContext try {
                    recreateConversationLocked(settings.copy(contextLength = effectiveCtx))
                    val loadElapsed = (System.currentTimeMillis() - loadStartMs).coerceAtLeast(1L)
                    _state.update {
                        it.copy(
                            activeModel = model,
                            activeBackend = loadedBackend,
                            isLoading = false,
                            loadingStatusText = null,
                            isReady = true,
                            lastError = null,
                            thermalWarning = thermal.warningMessage,
                            estimatedModelRamBytes = compat.estimatedTotalRuntimeRamBytes,
                            metrics = it.metrics.copy(lastLoadTimeMs = loadElapsed)
                        )
                    }
                    Result.success(loadedBackend)
                } catch (t: Throwable) {
                    releaseInternalLocked()
                    val errMsg = "Failed to initialize LiteRT-LM conversation: ${t.message}"
                    _state.update {
                        it.copy(
                            isLoading = false,
                            loadingStatusText = null,
                            isReady = false,
                            lastError = errMsg
                        )
                    }
                    Result.failure(IllegalStateException(errMsg, t))
                }
            }
        }
    }

    suspend fun resetConversation(
        settings: InferenceSamplerSettings = currentSettings,
        initialAssistantGreeting: String? = null
    ) = withContext(engineDispatcher) {
        mutex.withLock {
            rawSessionHistory.clear()
            if (!initialAssistantGreeting.isNullOrBlank()) {
                rawSessionHistory.add("" to initialAssistantGreeting.trim())
            }
            if (useLlamaCppRuntime && _state.value.isReady) {
                currentSettings = settings
                llamaCppRunner.resetConversation(settings)
                if (!initialAssistantGreeting.isNullOrBlank()) {
                    llamaCppRunner.seedAssistantGreeting(initialAssistantGreeting)
                }
                _state.update { it.copy(conversationEpoch = it.conversationEpoch + 1L) }
            } else if (engine != null && _state.value.isReady) {
                recreateConversationLocked(settings)
            } else {
                currentSettings = settings
            }
        }
    }

    fun generateStreaming(
        prompt: String,
        settings: InferenceSamplerSettings = currentSettings,
        imageFile: File? = null,
        generationTimeoutMs: Long = DEFAULT_GENERATION_TIMEOUT_MS,
        firstTokenTimeoutMs: Long = DEFAULT_FIRST_TOKEN_TIMEOUT_MS
    ): Flow<String> = channelFlow {
        cancelRequested.set(false)
        val genStartMs = System.currentTimeMillis()
        val firstTokenMs = AtomicLong(0L)
        val emittedChunks = AtomicInteger(0)
        val timedOutFirstToken = AtomicBoolean(false)
        var watchdogJob: kotlinx.coroutines.Job? = null
        var isLlama = false

        fun recordDelta(delta: String) {
            if (delta.isEmpty()) return
            if (firstTokenMs.compareAndSet(0L, (System.currentTimeMillis() - genStartMs).coerceAtLeast(1L))) {
                logInfo("generateStreaming first token | ttftMs=${firstTokenMs.get()} | isLlama=$isLlama")
            }
            emittedChunks.incrementAndGet()
            trySend(delta)
        }

        try {
            isLlama = withContext(engineDispatcher) {
                mutex.withLock {
                    if (!_state.value.isReady || (!useLlamaCppRuntime && engine == null)) {
                        throw IllegalStateException("No local model is loaded. Load a .litertlm or .gguf model first.")
                    }
                    if (_state.value.isGenerating) {
                        throw IllegalStateException("Generation is already in progress. Tap Stop before sending again.")
                    }
                    val snap = hardwareDetector.collectSnapshot()
                    val thermal = ThermalThrottlePolicy.evaluate(snap, settings.speedMode)
                    if (thermal.shouldBlockInference) {
                        val msg = thermal.warningMessage ?: "Device is overheating; generation paused."
                        _state.update { it.copy(thermalWarning = msg, lastError = msg) }
                        throw IllegalStateException(msg)
                    }
                    if (hardwareDetector.isMemoryCritical()) {
                        releaseInternalLocked()
                        val msg = "Critical memory pressure detected before generation; model unloaded safely."
                        _state.update { it.copy(memoryPressureWarning = msg, lastError = msg) }
                        throw IllegalStateException(msg)
                    }
                    if (!useLlamaCppRuntime && !useRawSessionMode && (settings != currentSettings || conversation == null)) {
                        recreateConversationLocked(settings)
                    } else {
                        currentSettings = settings
                    }
                    _state.update {
                        it.copy(
                            isGenerating = true,
                            lastError = null,
                            thermalWarning = thermal.warningMessage
                        )
                    }
                    useLlamaCppRuntime
                }
            }

            logInfo(
                "generateStreaming start | model=${_state.value.activeModel?.displayName} | isLlama=$isLlama | " +
                    "rawSession=$useRawSessionMode | ctx=${settings.contextLength} | promptChars=${prompt.length} | sysChars=${settings.systemPrompt.length}"
            )

            watchdogJob = launch(Dispatchers.Default) {
                delay(firstTokenTimeoutMs)
                if (firstTokenMs.get() == 0L && !cancelRequested.get()) {
                    timedOutFirstToken.set(true)
                    logError(
                        "First-token stall after ${firstTokenTimeoutMs}ms (isLlama=$isLlama, promptChars=${prompt.length}); stopping stalled generation"
                    )
                    stopGeneration()
                }
            }

            withTimeout(generationTimeoutMs) {
                if (isLlama) {
                    val snapshot = hardwareDetector.collectSnapshot()
                    withContext(engineDispatcher) {
                        llamaCppRunner.streamChat(
                            prompt = prompt,
                            settings = settings,
                            hardware = snapshot,
                            isMemoryCritical = { hardwareDetector.isMemoryCritical() },
                            imageFile = imageFile,
                            onDelta = { delta -> recordDelta(delta) }
                        )
                    }
                } else {
                    streamLiteRtWithTemplateFallback(
                        prompt = prompt,
                        settings = settings,
                        imageFile = imageFile,
                        onDelta = { delta -> recordDelta(delta) }
                    )
                }
            }

            if (emittedChunks.get() == 0) {
                val waitSec = (firstTokenTimeoutMs / 1000L).coerceAtLeast(1L)
                val msg = if (timedOutFirstToken.get()) {
                    "Model stalled before first token (${waitSec}s). Try lowering Context Window to 1024, clearing chat history, or switching models."
                } else if (!cancelRequested.get()) {
                    "Model finished without producing any response tokens (promptChars=${prompt.length}). Try resetting the session or switching models."
                } else {
                    null
                }
                if (msg != null) {
                    logError("generateStreaming 0 tokens | $msg")
                    _state.update { it.copy(lastError = msg) }
                    throw IllegalStateException(msg)
                }
            }
            logInfo(
                "generateStreaming complete | chunks=${emittedChunks.get()} | ttftMs=${firstTokenMs.get()} | totalMs=${System.currentTimeMillis() - genStartMs}"
            )
        } catch (tce: TimeoutCancellationException) {
            stopGeneration()
            val friendly = if (timedOutFirstToken.get()) {
                "Model stalled before first token (${firstTokenTimeoutMs / 1000}s). Try lowering Context Window to 1024 or shortening the prompt."
            } else {
                toPlainLanguageInferenceError(tce)
            }
            logError("generateStreaming timeout | isLlama=$isLlama | chunks=${emittedChunks.get()} | $friendly", tce)
            _state.update { it.copy(lastError = friendly) }
            throw IllegalStateException(friendly, tce)
        } catch (ce: CancellationException) {
            stopGeneration()
            if (timedOutFirstToken.get()) {
                val friendly = "Model stalled before first token (${firstTokenTimeoutMs / 1000}s). Try lowering Context Window to 1024, resetting chat, or choosing a smaller model."
                logError("generateStreaming first-token watchdog aborted | isLlama=$isLlama | $friendly", ce)
                _state.update { it.copy(lastError = friendly) }
                throw IllegalStateException(friendly, ce)
            }
            logInfo("generateStreaming cancelled | isLlama=$isLlama | chunks=${emittedChunks.get()} | elapsedMs=${System.currentTimeMillis() - genStartMs}")
            throw ce
        } catch (t: Throwable) {
            val friendly = toPlainLanguageInferenceError(t)
            logError("generateStreaming error | isLlama=$isLlama | chunks=${emittedChunks.get()} | $friendly", t)
            _state.update { it.copy(lastError = friendly) }
            if (hardwareDetector.isMemoryCritical()) {
                withContext(engineDispatcher) {
                    mutex.withLock { releaseInternalLocked() }
                }
            }
            throw IllegalStateException(friendly, t)
        } finally {
            watchdogJob?.cancel()
            val totalMs = (System.currentTimeMillis() - genStartMs).coerceAtLeast(1L)
            val tokens = emittedChunks.get()
            val tokPerSec = if (tokens > 0 && totalMs > 0L) (tokens * 1000.0) / totalMs.toDouble() else 0.0
            _state.update {
                it.copy(
                    isGenerating = false,
                    metrics = it.metrics.copy(
                        lastFirstTokenMs = firstTokenMs.get(),
                        lastTotalInferenceMs = totalMs,
                        lastGeneratedTokens = tokens,
                        lastTokensPerSec = tokPerSec
                    )
                )
            }
        }
    }.buffer(Channel.UNLIMITED)

    /**
     * Streams a turn through LiteRT-LM. If the model's embedded Jinja template throws
     * "Failed to apply template" / "string and sequence" or yields 0 tokens, automatically
     * switches this engine to raw [Session.generateContentStream] with [ChatPromptFormatter] and retries seamlessly.
     */
    private suspend fun streamLiteRtWithTemplateFallback(
        prompt: String,
        settings: InferenceSamplerSettings,
        imageFile: File? = null,
        onDelta: (String) -> Unit
    ) {
        if (useRawSessionMode) {
            streamViaLiteRtRawSession(prompt, settings, imageFile, onDelta)
            return
        }

        val activeConv = withContext(engineDispatcher) { conversation }
        if (activeConv == null) {
            useRawSessionMode = true
            streamViaLiteRtRawSession(prompt, settings, imageFile, onDelta)
            return
        }

        val emittedAny = AtomicBoolean(false)
        val replyBuilder = StringBuilder()
        try {
            withContext(Dispatchers.IO) {
                val flow = if (imageFile != null && imageFile.exists()) {
                    val contents = Contents.of(
                        Content.Text(prompt),
                        Content.ImageFile(imageFile.absolutePath)
                    )
                    activeConv.sendMessageAsync(contents)
                } else {
                    activeConv.sendMessageAsync(prompt)
                }
                flow.collect { chunk ->
                    if (cancelRequested.get()) {
                        runCatching { activeConv.cancelProcess() }
                        throw CancellationException("Generation cancelled")
                    }
                    if (hardwareDetector.isMemoryCritical()) {
                        runCatching { activeConv.cancelProcess() }
                        throw IllegalStateException("Memory pressure reached critical threshold; generation halted safely.")
                    }
                    val text = extractLiteRtMessageText(chunk)
                    if (text.isNotEmpty()) {
                        emittedAny.set(true)
                        replyBuilder.append(text)
                        onDelta(text)
                    }
                }
            }
            if (!emittedAny.get() && !cancelRequested.get()) {
                logError("LiteRT-LM Conversation.sendMessageAsync completed with 0 tokens; switching to raw Session fallback")
                useRawSessionMode = true
                withContext(engineDispatcher) {
                    closeChatConversationLocked()
                }
                streamViaLiteRtRawSession(prompt, settings, imageFile, onDelta)
                return
            }
            val parsed = ThinkTagParser.parse(replyBuilder.toString())
            val savedReply = parsed.visibleText.ifBlank { parsed.thinkingText }
            if (savedReply.isNotEmpty()) {
                rawSessionHistory.add(prompt to savedReply)
                while (rawSessionHistory.size > 8) rawSessionHistory.removeAt(0)
            }
        } catch (t: Throwable) {
            if (t is TimeoutCancellationException) throw t
            if (t is CancellationException) throw t
            if (!emittedAny.get() && isLiteRtTemplateError(t)) {
                logError("LiteRT-LM template error; switching permanently to raw Session fallback: ${t.message}")
                useRawSessionMode = true
                withContext(engineDispatcher) {
                    closeChatConversationLocked()
                }
                streamViaLiteRtRawSession(prompt, settings, imageFile, onDelta)
            } else {
                throw t
            }
        }
    }

    private suspend fun streamViaLiteRtRawSession(
        prompt: String,
        settings: InferenceSamplerSettings,
        imageFile: File? = null,
        onDelta: (String) -> Unit
    ) {
        val eng = withContext(engineDispatcher) { engine }
            ?: throw IllegalStateException("LiteRT-LM engine is not loaded.")

        val formattedPrompt = ChatPromptFormatter.format(
            architectureOrName = activeArchitectureHint,
            systemPrompt = settings.systemPrompt,
            history = rawSessionHistory,
            userPrompt = prompt,
            contextLength = settings.contextLength
        )

        val done = CompletableDeferred<Unit>()
        val replyBuilder = StringBuilder()

        withContext(engineDispatcher) {
            closeChatConversationLocked()
            runCatching { activeRawSession?.close() }
            val session = eng.createSession(
                SessionConfig(samplerConfig = buildLiteRtSamplerConfig(settings.temperature, settings.topP, settings.topK))
            )
            activeRawSession = session

            try {
                val inputList = mutableListOf<InputData>(InputData.Text(formattedPrompt))
                if (imageFile != null && imageFile.exists()) {
                    inputList.add(InputData.Image(imageFile.readBytes()))
                }
                session.generateContentStream(
                    inputList,
                    object : ResponseCallback {
                        override fun onNext(response: String) {
                            if (cancelRequested.get()) {
                                runCatching { session.cancelProcess() }
                                done.completeExceptionally(CancellationException("Generation cancelled"))
                                return
                            }
                            if (hardwareDetector.isMemoryCritical()) {
                                runCatching { session.cancelProcess() }
                                done.completeExceptionally(
                                    IllegalStateException("Memory pressure reached critical threshold; generation halted safely.")
                                )
                                return
                            }
                            if (response.isNotEmpty()) {
                                replyBuilder.append(response)
                                onDelta(response)
                            }
                        }

                        override fun onDone() {
                            done.complete(Unit)
                        }

                        override fun onError(throwable: Throwable) {
                            done.completeExceptionally(throwable)
                        }
                    }
                )
            } catch (t: Throwable) {
                done.completeExceptionally(t)
            }
        }

        try {
            done.await()
            if (replyBuilder.isEmpty() && !cancelRequested.get()) {
                throw IllegalStateException("LiteRT-LM raw session completed with 0 tokens (promptChars=${formattedPrompt.length}).")
            }
            val parsed = ThinkTagParser.parse(replyBuilder.toString())
            val savedReply = parsed.visibleText.ifBlank { parsed.thinkingText }
            if (savedReply.isNotEmpty()) {
                rawSessionHistory.add(prompt to savedReply)
                while (rawSessionHistory.size > 8) rawSessionHistory.removeAt(0)
            }
        } finally {
            withContext(engineDispatcher) {
                runCatching { activeRawSession?.close() }
                activeRawSession = null
            }
        }
    }

    suspend fun generateSingleTurn(
        prompt: String,
        systemInstruction: String,
        temperature: Double = 0.2,
        topP: Double = 0.9,
        topK: Int = 20,
        timeoutMs: Long = DEFAULT_SINGLE_TURN_TIMEOUT_MS
    ): Result<String> = withContext(engineDispatcher) {
        mutex.withLock {
            cancelRequested.set(false)
            if (!_state.value.isReady) {
                return@withContext Result.failure(IllegalStateException("No local model loaded."))
            }
            val snapshot = hardwareDetector.collectSnapshot()
            val thermal = ThermalThrottlePolicy.evaluate(snapshot, currentSettings.speedMode)
            if (thermal.shouldBlockInference) {
                val msg = thermal.warningMessage ?: "Device is overheating; generation paused."
                _state.update { it.copy(thermalWarning = msg, lastError = msg) }
                return@withContext Result.failure(IllegalStateException(msg))
            }
            if (hardwareDetector.isMemoryCritical()) {
                releaseInternalLocked()
                return@withContext Result.failure(IllegalStateException("Critical memory pressure; model unloaded."))
            }

            if (useLlamaCppRuntime) {
                _state.update { it.copy(isGenerating = true, lastError = null, thermalWarning = thermal.warningMessage) }
                return@withContext try {
                    withTimeout(timeoutMs) {
                        llamaCppRunner.generateBlocking(
                            prompt = prompt,
                            systemInstruction = systemInstruction,
                            temperature = temperature,
                            topP = topP,
                            topK = topK,
                            hardware = snapshot,
                            isMemoryCritical = { hardwareDetector.isMemoryCritical() }
                        )
                    }
                } catch (tce: TimeoutCancellationException) {
                    llamaCppRunner.cancelGeneration()
                    val friendly = toPlainLanguageInferenceError(tce)
                    logError("generateSingleTurn (llama.cpp) timed out: $friendly", tce)
                    _state.update { it.copy(lastError = friendly) }
                    Result.failure(IllegalStateException(friendly, tce))
                } catch (ce: CancellationException) {
                    llamaCppRunner.cancelGeneration()
                    throw ce
                } catch (t: Throwable) {
                    val friendly = toPlainLanguageInferenceError(t)
                    logError("generateSingleTurn (llama.cpp) failed: $friendly", t)
                    _state.update { it.copy(lastError = friendly) }
                    Result.failure(IllegalStateException(friendly, t))
                } finally {
                    _state.update { it.copy(isGenerating = false) }
                }
            }

            val eng = engine
                ?: return@withContext Result.failure(IllegalStateException("No local model loaded."))

            closeChatConversationLocked()
            _state.update { it.copy(isGenerating = true, lastError = null, thermalWarning = thermal.warningMessage) }

            return@withContext try {
                val output = withTimeout(timeoutMs) {
                    if (useRawSessionMode) {
                        runLiteRtSingleTurnViaRawSession(eng, prompt, systemInstruction, temperature, topP, topK)
                    } else {
                        try {
                            runLiteRtSingleTurnViaConversation(eng, prompt, systemInstruction, temperature, topP, topK)
                        } catch (t: Throwable) {
                            if (t is TimeoutCancellationException) throw t
                            if (t is CancellationException) throw t
                            if (isLiteRtTemplateError(t)) {
                                useRawSessionMode = true
                                runLiteRtSingleTurnViaRawSession(eng, prompt, systemInstruction, temperature, topP, topK)
                            } else {
                                throw t
                            }
                        }
                    }
                }
                Result.success(output)
            } catch (tce: TimeoutCancellationException) {
                runCatching { activeSingleTurnConversation?.cancelProcess() }
                runCatching { activeRawSession?.cancelProcess() }
                val friendly = toPlainLanguageInferenceError(tce)
                logError("generateSingleTurn (LiteRT) timed out: $friendly", tce)
                _state.update { it.copy(lastError = friendly) }
                Result.failure(IllegalStateException(friendly, tce))
            } catch (ce: CancellationException) {
                runCatching { activeSingleTurnConversation?.cancelProcess() }
                runCatching { activeRawSession?.cancelProcess() }
                throw ce
            } catch (t: Throwable) {
                val friendly = toPlainLanguageInferenceError(t)
                logError("generateSingleTurn (LiteRT) failed: $friendly", t)
                _state.update { it.copy(lastError = friendly) }
                Result.failure(IllegalStateException(friendly, t))
            } finally {
                runCatching { activeSingleTurnConversation?.close() }
                activeSingleTurnConversation = null
                runCatching { activeRawSession?.close() }
                activeRawSession = null
                _state.update { it.copy(isGenerating = false) }
            }
        }
    }

    private suspend fun runLiteRtSingleTurnViaConversation(
        eng: Engine,
        prompt: String,
        systemInstruction: String,
        temperature: Double,
        topP: Double,
        topK: Int
    ): String {
        val singleConv = eng.createConversation(
            ConversationConfig(
                systemInstruction = Contents.of(systemInstruction),
                samplerConfig = buildLiteRtSamplerConfig(temperature, topP, topK)
            )
        )
        activeSingleTurnConversation = singleConv
        try {
            val sb = StringBuilder()
            singleConv.sendMessageAsync(prompt).collect { chunk ->
                if (cancelRequested.get()) {
                    runCatching { singleConv.cancelProcess() }
                    throw CancellationException("Generation cancelled")
                }
                if (hardwareDetector.isMemoryCritical()) {
                    runCatching { singleConv.cancelProcess() }
                    throw IllegalStateException("Memory pressure critical during generation.")
                }
                sb.append(extractLiteRtMessageText(chunk))
            }
            return sb.toString()
        } finally {
            activeSingleTurnConversation = null
            runCatching { singleConv.close() }
        }
    }

    private suspend fun runLiteRtSingleTurnViaRawSession(
        eng: Engine,
        prompt: String,
        systemInstruction: String,
        temperature: Double,
        topP: Double,
        topK: Int
    ): String {
        val formatted = ChatPromptFormatter.format(
            architectureOrName = activeArchitectureHint,
            systemPrompt = systemInstruction,
            history = emptyList(),
            userPrompt = prompt,
            contextLength = currentSettings.contextLength
        )
        val session = eng.createSession(
            SessionConfig(samplerConfig = buildLiteRtSamplerConfig(temperature, topP, topK))
        )
        activeRawSession = session
        val done = CompletableDeferred<String>()
        val sb = StringBuilder()
        try {
            session.generateContentStream(
                listOf(InputData.Text(formatted)),
                object : ResponseCallback {
                    override fun onNext(response: String) {
                        if (cancelRequested.get()) {
                            runCatching { session.cancelProcess() }
                            done.completeExceptionally(CancellationException("Generation cancelled"))
                            return
                        }
                        sb.append(response)
                    }

                    override fun onDone() {
                        done.complete(sb.toString())
                    }

                    override fun onError(throwable: Throwable) {
                        done.completeExceptionally(throwable)
                    }
                }
            )
            return done.await()
        } finally {
            activeRawSession = null
            runCatching { session.close() }
        }
    }

    /**
     * Non-deadlocking stop: NEVER queues behind [engineDispatcher] (which is blocked by native inference).
     * Signals atomic cancel flags and native stop hooks immediately on [cancelScope].
     */
    fun stopGeneration() {
        cancelRequested.set(true)
        if (useLlamaCppRuntime) {
            llamaCppRunner.cancelGeneration()
        }
        val conv = conversation
        val singleConv = activeSingleTurnConversation
        val rawSess = activeRawSession
        cancelScope.launch {
            runCatching { conv?.cancelProcess() }
            runCatching { singleConv?.cancelProcess() }
            runCatching { rawSess?.cancelProcess() }
        }
        _state.update { it.copy(isGenerating = false) }
    }

    suspend fun unloadModel() {
        stopGeneration()
        withContext(engineDispatcher) {
            mutex.withLock {
                releaseInternalLocked()
                _state.update { it.copy(lastError = null, memoryPressureWarning = null) }
            }
        }
    }

    private fun closeChatConversationLocked() {
        if (conversation != null) {
            runCatching { conversation?.cancelProcess() }
            runCatching { conversation?.close() }
            conversation = null
            _state.update { it.copy(conversationEpoch = it.conversationEpoch + 1L) }
        }
    }

    private fun recreateConversationLocked(settings: InferenceSamplerSettings) {
        currentSettings = settings
        if (useLlamaCppRuntime) {
            llamaCppRunner.resetConversation(settings)
            _state.update { it.copy(conversationEpoch = it.conversationEpoch + 1L) }
            return
        }
        runCatching { conversation?.close() }
        conversation = null
        val eng = engine ?: return
        if (useRawSessionMode) {
            _state.update { it.copy(conversationEpoch = it.conversationEpoch + 1L) }
            return
        }
        try {
            val sys = settings.systemPrompt.trim()
            val config = if (sys.isNotEmpty()) {
                ConversationConfig(
                    systemInstruction = Contents.of(sys),
                    samplerConfig = buildLiteRtSamplerConfig(settings.temperature, settings.topP, settings.topK)
                )
            } else {
                ConversationConfig(
                    samplerConfig = buildLiteRtSamplerConfig(settings.temperature, settings.topP, settings.topK)
                )
            }
            conversation = eng.createConversation(config)
        } catch (t: Throwable) {
            if (isLiteRtTemplateError(t)) {
                useRawSessionMode = true
                conversation = null
            } else {
                throw t
            }
        }
        _state.update { it.copy(conversationEpoch = it.conversationEpoch + 1L) }
    }

    private suspend fun releaseInternalLocked() {
        cancelRequested.set(true)
        _state.update { it.copy(isReady = false, isLoading = false, loadingStatusText = null) }
        if (useLlamaCppRuntime) {
            llamaCppRunner.cancelGeneration()
        }
        var attempts = 0
        while (_state.value.isGenerating && attempts < 20) {
            runCatching { conversation?.cancelProcess() }
            runCatching { activeSingleTurnConversation?.cancelProcess() }
            runCatching { activeRawSession?.cancelProcess() }
            if (useLlamaCppRuntime) llamaCppRunner.cancelGeneration()
            delay(50)
            attempts++
        }
        llamaCppRunner.unload()
        ImagePreprocessor.clearCache()
        useLlamaCppRuntime = false
        useRawSessionMode = false
        activeArchitectureHint = ""
        rawSessionHistory.clear()
        runCatching { activeRawSession?.close() }
        activeRawSession = null
        runCatching { activeSingleTurnConversation?.close() }
        activeSingleTurnConversation = null
        runCatching { conversation?.close() }
        conversation = null
        runCatching { engine?.close() }
        engine = null
        _state.update {
            it.copy(
                activeModel = null,
                activeBackend = null,
                isReady = false,
                isGenerating = false,
                estimatedModelRamBytes = 0L,
                conversationEpoch = it.conversationEpoch + 1L
            )
        }
    }

    override fun onTrimMemory(level: Int) {
        @Suppress("DEPRECATION")
        val critical = level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL ||
            level == ComponentCallbacks2.TRIM_MEMORY_COMPLETE
        @Suppress("DEPRECATION")
        val low = level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW
        if (low && !critical) {
            ImagePreprocessor.clearCache()
            if (_state.value.isReady) {
                _state.update {
                    it.copy(
                        memoryPressureWarning = "Low memory (level $level): cleared cached vision buffers."
                    )
                }
            }
        }
        if (critical) {
            ImagePreprocessor.clearCache()
            stopGeneration()
            scope.launch {
                if (_state.value.isLoading) return@launch
                if (_state.value.isGenerating && !hardwareDetector.isMemoryCritical()) return@launch
                mutex.withLock {
                    if (_state.value.isReady || engine != null || useLlamaCppRuntime) {
                        releaseInternalLocked()
                        _state.update {
                            it.copy(
                                memoryPressureWarning = "System reported critical memory pressure (level $level). Model unloaded safely."
                            )
                        }
                    }
                }
            }
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) = Unit

    @Deprecated("Deprecated in Java")
    override fun onLowMemory() {
        onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_COMPLETE)
    }

    fun shutdown() {
        context.unregisterComponentCallbacks(this)
        stopGeneration()
        scope.launch {
            mutex.withLock { releaseInternalLocked() }
            executor.shutdown()
        }
    }

    private fun extractLiteRtMessageText(message: com.google.ai.edge.litertlm.Message): String {
        val contentsText = runCatching {
            val items = message.contents.contents
            if (items.isNotEmpty()) {
                items.joinToString("") { content ->
                    when (content) {
                        is com.google.ai.edge.litertlm.Content.Text -> content.text
                        else -> content.toString()
                    }
                }
            } else {
                ""
            }
        }.getOrDefault("")
        val thoughtText = runCatching { message.channels["thought"].orEmpty() }.getOrDefault("")
        return when {
            contentsText.isNotEmpty() -> contentsText
            thoughtText.isNotEmpty() -> "<think>$thoughtText</think>"
            else -> ""
        }
    }

    companion object {
        private const val LOG_TAG = "LocalMindInference"
        const val DEFAULT_GENERATION_TIMEOUT_MS = 180_000L
        const val DEFAULT_FIRST_TOKEN_TIMEOUT_MS = 45_000L
        const val DEFAULT_SINGLE_TURN_TIMEOUT_MS = 90_000L
        private val liteRtNativeLoaded = AtomicBoolean(false)

        fun ensureLiteRtNativeLibrariesLoaded(
            context: Context,
            supportedAbis: List<String> = android.os.Build.SUPPORTED_ABIS?.toList().orEmpty()
        ): Result<Unit> {
            if (liteRtNativeLoaded.get()) return Result.success(Unit)
            val primaryAbi = supportedAbis.firstOrNull().orEmpty()
            val nativeLibDir = context.applicationInfo?.nativeLibraryDir.orEmpty()
            val packagedLiteRt = runCatching {
                val dir = File(nativeLibDir)
                if (dir.exists() && dir.isDirectory) {
                    dir.listFiles()?.map { it.name }?.filter {
                        it.contains("LiteRt", ignoreCase = true) || it.contains("litert", ignoreCase = true)
                    }?.sorted().orEmpty()
                } else {
                    emptyList()
                }
            }.getOrDefault(emptyList())

            if (primaryAbi.isNotEmpty() && primaryAbi != "arm64-v8a" && primaryAbi != "x86_64") {
                val msg = "LiteRT-LM requires a 64-bit ABI (arm64-v8a or x86_64); device primary ABI is '$primaryAbi'."
                runCatching { android.util.Log.e("LocalMindLiteRt", msg) }
                return Result.failure(UnsatisfiedLinkError(msg))
            }

            return try {
                // Preload native libs BEFORE LiteRtLmJni static init calls NativeLibraryLoader.nativeCheckLoaded()
                runCatching { System.loadLibrary("LiteRt") }
                System.loadLibrary("litertlm_jni")
                liteRtNativeLoaded.set(true)
                runCatching {
                    android.util.Log.i(
                        "LocalMindLiteRt",
                        "Preloaded litertlm_jni | abis=$supportedAbis | dir=$nativeLibDir | libs=$packagedLiteRt"
                    )
                }
                Result.success(Unit)
            } catch (t: Throwable) {
                val msg = "Failed to load LiteRT-LM native library (litertlm_jni): ${t.message ?: t::class.java.simpleName}. " +
                    "ABIs=$supportedAbis, dir=$nativeLibDir, packaged=$packagedLiteRt"
                runCatching { android.util.Log.e("LocalMindLiteRt", msg, t) }
                Result.failure(UnsatisfiedLinkError(msg).initCause(t))
            }
        }

        internal fun resolveEffectiveSamplerParams(
            temperature: Double,
            topP: Double,
            topK: Int
        ): Triple<Int, Double, Double> {
            val sanitizedTemp = ThermalThrottlePolicy.sanitizeSamplingTemperature(temperature)
            // Some LiteRT-LM builds reject exact 0.0 temperature unless topK=1; keep valid positive bound
            val effectiveTemp = if (sanitizedTemp <= 0.0) 0.001 else sanitizedTemp
            val effectiveTopK = if (sanitizedTemp <= 0.0) 1 else topK.coerceIn(1, 100)
            val effectiveTopP = topP.coerceIn(0.05, 1.0)
            return Triple(effectiveTopK, effectiveTopP, effectiveTemp)
        }

        internal fun buildLiteRtSamplerConfig(temperature: Double, topP: Double, topK: Int): SamplerConfig {
            val (effectiveTopK, effectiveTopP, effectiveTemp) = resolveEffectiveSamplerParams(temperature, topP, topK)
            return SamplerConfig(
                topK = effectiveTopK,
                topP = effectiveTopP,
                temperature = effectiveTemp
            )
        }

        internal fun isLiteRtTemplateError(t: Throwable): Boolean {
            val msg = buildString {
                append(t.message.orEmpty())
                append(' ')
                append(t.cause?.message.orEmpty())
            }.lowercase()
            return msg.contains("failed to apply template") ||
                msg.contains("unsupported types string and sequence") ||
                msg.contains("string and sequence") ||
                msg.contains("in template:")
        }

        internal fun toPlainLanguageInferenceError(t: Throwable): String {
            val raw = t.message.orEmpty()
            return when {
                t is kotlinx.coroutines.TimeoutCancellationException ->
                    "Model timed out without completing a reply. Try a smaller quantization or shorter prompt."
                isLiteRtTemplateError(t) ->
                    "Model chat template error ($raw). Retried with fallback template."
                raw.contains("out of memory", ignoreCase = true) || raw.contains("oom", ignoreCase = true) ->
                    "Not enough free RAM for this model. Close background apps or use a smaller quantization."
                raw.isNotBlank() -> raw
                else -> "Local inference error (${t::class.java.simpleName})."
            }
        }

        fun validateModelFileOnDisk(file: File, expectedFileSizeBytes: Long = 0L): String? {
            val rawPath = file.path
            if (rawPath.startsWith("content:", ignoreCase = true) ||
                rawPath.contains("content://", ignoreCase = true) ||
                rawPath.startsWith("http://", ignoreCase = true) ||
                rawPath.startsWith("https://", ignoreCase = true) ||
                !file.isAbsolute
            ) {
                return "Model path must be a real readable file path, not a URI: '$rawPath'."
            }
            if (!file.exists() || !file.isFile || file.length() == 0L) {
                return "Model file missing at ${file.absolutePath}."
            }
            if (!file.canRead()) {
                return "Model file is not readable at ${file.absolutePath}."
            }
            if (expectedFileSizeBytes > 0L && file.length() != expectedFileSizeBytes) {
                return "Model file '${file.name}' size mismatch: on-disk=${file.length()} bytes vs expected=${expectedFileSizeBytes} bytes. Delete and re-download."
            }
            if (file.length() < 1024L * 1024L) {
                return when (val detected = ModelHeaderDetector.detect(file)) {
                    is DetectedModelFormat.Unsupported -> detected.reason
                    else -> "Model file '${file.name}' is incomplete or too small (${file.length()} bytes). Delete and re-download."
                }
            }
            return when (val detected = ModelHeaderDetector.detect(file)) {
                DetectedModelFormat.Gguf, DetectedModelFormat.LiteRtLm -> null
                is DetectedModelFormat.Unsupported -> detected.reason
            }
        }

        private fun sha256Short(text: String): String {
            val digest = MessageDigest.getInstance("SHA-256").digest(text.toByteArray())
            return digest.take(8).joinToString("") { "%02x".format(it) }
        }
    }
}
