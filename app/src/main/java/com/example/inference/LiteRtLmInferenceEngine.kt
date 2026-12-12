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
import com.example.hardware.RuntimeFormatSupport
import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.Contents
import com.google.ai.edge.litertlm.Conversation
import com.google.ai.edge.litertlm.ConversationConfig
import com.google.ai.edge.litertlm.Engine
import com.google.ai.edge.litertlm.EngineConfig
import com.google.ai.edge.litertlm.SamplerConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.Executors

data class InferenceRuntimeState(
    val activeModel: DownloadedModelEntity? = null,
    val activeBackend: InferenceBackendCapability? = null,
    val isLoading: Boolean = false,
    val isReady: Boolean = false,
    val isGenerating: Boolean = false,
    val estimatedModelRamBytes: Long = 0L,
    val lastError: String? = null,
    val memoryPressureWarning: String? = null
)

data class InferenceSamplerSettings(
    val systemPrompt: String = DEFAULT_SYSTEM_PROMPT,
    val temperature: Double = 0.7,
    val topP: Double = 0.95,
    val topK: Int = 40,
    val contextLength: Int = 4096
) {
    companion object {
        const val DEFAULT_SYSTEM_PROMPT =
            "You are LocalMind AI, a concise, accurate, offline-first workstation assistant running locally on Android."
    }
}

/**
 * Owns the LiteRT-LM Engine and Conversation on a dedicated single-thread executor
 * as required by com.google.ai.edge.litertlm. Handles GPU->CPU fallback, pre-load
 * RAM re-verification, streaming generation, safe cancellation, and low-memory recovery.
 */
class LiteRtLmInferenceEngine(
    private val context: Context,
    private val hardwareDetector: DeviceHardwareDetector,
    private val compatibilityManager: ModelCompatibilityManager
) : ComponentCallbacks2 {

    private val executor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "litert-lm-engine-thread")
    }
    private val engineDispatcher: CoroutineDispatcher = executor.asCoroutineDispatcher()
    private val scope = CoroutineScope(SupervisorJob() + engineDispatcher)
    private val mutex = Mutex()

    private var engine: Engine? = null
    private var conversation: Conversation? = null
    private var currentSettings: InferenceSamplerSettings = InferenceSamplerSettings()

    private val _state = MutableStateFlow(InferenceRuntimeState())
    val state: StateFlow<InferenceRuntimeState> = _state.asStateFlow()

    init {
        context.registerComponentCallbacks(this)
    }

    suspend fun loadModel(
        model: DownloadedModelEntity,
        settings: InferenceSamplerSettings = currentSettings,
        preferredBackend: InferenceBackendCapability? = null
    ): Result<InferenceBackendCapability> = withContext(engineDispatcher) {
        mutex.withLock {
            val file = File(model.localPath)
            if (!file.exists() || !file.isFile || file.length() == 0L) {
                val msg = "Model file missing at ${model.localPath}."
                _state.update { it.copy(lastError = msg, isLoading = false, isReady = false) }
                return@withContext Result.failure(IllegalStateException(msg))
            }

            // If same model and ready, just update conversation if system prompt/sampler changed
            if (_state.value.isReady && _state.value.activeModel?.repoId == model.repoId && engine != null) {
                if (settings != currentSettings) {
                    recreateConversationLocked(settings)
                }
                return@withContext Result.success(_state.value.activeBackend ?: InferenceBackendCapability.CPU)
            }

            // Immediate pre-load RAM recheck
            val snapshot = hardwareDetector.collectSnapshot()
            val spec = ModelSpecForCompatibility(
                modelId = model.repoId,
                displayName = model.displayName,
                architecture = model.architecture,
                parameterBillions = model.parameterBillions,
                quantization = model.quantization,
                weightSizeBytes = model.fileSizeBytes,
                contextLength = settings.contextLength,
                runtimeFormat = RuntimeFormatSupport.LITERT_LM,
                primaryArtifactName = model.fileName,
                requiresConversion = false,
                supportsGpuBackend = model.supportsGpu
            )
            val compat = compatibilityManager.evaluate(
                model = spec,
                hardware = snapshot,
                targetContextLength = settings.contextLength,
                alreadyDownloaded = true
            )
            if (compat.tier == CompatibilityTier.RED || !compat.canRunOnDevice) {
                val err = "Pre-load RAM check failed: ${compat.reasons.joinToString(" ")}"
                _state.update {
                    it.copy(
                        isLoading = false,
                        isReady = false,
                        lastError = err
                    )
                }
                return@withContext Result.failure(IllegalStateException(err))
            }

            releaseInternalLocked()
            val wantsGpu = when (preferredBackend) {
                InferenceBackendCapability.GPU -> true
                InferenceBackendCapability.CPU -> false
                else -> model.supportsGpu && snapshot.supportedBackends.contains(InferenceBackendCapability.GPU)
            }
            _state.update {
                it.copy(
                    activeModel = model,
                    activeBackend = if (wantsGpu) InferenceBackendCapability.GPU else InferenceBackendCapability.CPU,
                    isLoading = true,
                    isReady = false,
                    lastError = null,
                    memoryPressureWarning = compat.warnings.firstOrNull(),
                    estimatedModelRamBytes = compat.estimatedTotalRuntimeRamBytes
                )
            }

            val cachePath = File(context.cacheDir, "litert_cache").apply { mkdirs() }.absolutePath

            // Try GPU first when eligible, then fall back cleanly to CPU
            var loadedBackend: InferenceBackendCapability? = null
            var lastInitError: Throwable? = null

            val candidateBackends = if (wantsGpu) {
                listOf(InferenceBackendCapability.GPU to Backend.GPU(), InferenceBackendCapability.CPU to Backend.CPU())
            } else {
                listOf(InferenceBackendCapability.CPU to Backend.CPU())
            }

            for ((cap, backendObj) in candidateBackends) {
                var candidateEngine: Engine? = null
                try {
                    val config = EngineConfig(
                        modelPath = file.absolutePath,
                        backend = backendObj,
                        cacheDir = cachePath
                    )
                    candidateEngine = Engine(config)
                    candidateEngine.initialize()
                    engine = candidateEngine
                    loadedBackend = cap
                    break
                } catch (t: Throwable) {
                    lastInitError = t
                    // Do NOT call close() on an engine whose initialize() threw
                    engine = null
                }
            }

            if (engine == null || loadedBackend == null) {
                val errMsg = lastInitError?.message ?: "Failed to initialize LiteRT-LM engine."
                _state.update {
                    it.copy(
                        activeModel = null,
                        activeBackend = null,
                        isLoading = false,
                        isReady = false,
                        lastError = errMsg
                    )
                }
                return@withContext Result.failure(IllegalStateException(errMsg, lastInitError))
            }

            return@withContext try {
                recreateConversationLocked(settings)
                _state.update {
                    it.copy(
                        activeModel = model,
                        activeBackend = loadedBackend,
                        isLoading = false,
                        isReady = true,
                        lastError = null,
                        estimatedModelRamBytes = compat.estimatedTotalRuntimeRamBytes
                    )
                }
                Result.success(loadedBackend)
            } catch (t: Throwable) {
                releaseInternalLocked()
                val errMsg = "Failed to create conversation: ${t.message}"
                _state.update { it.copy(isLoading = false, isReady = false, lastError = errMsg) }
                Result.failure(IllegalStateException(errMsg, t))
            }
        }
    }

    suspend fun resetConversation(settings: InferenceSamplerSettings = currentSettings) =
        withContext(engineDispatcher) {
            mutex.withLock {
                if (engine != null && _state.value.isReady) {
                    recreateConversationLocked(settings)
                } else {
                    currentSettings = settings
                }
            }
        }

    fun generateStreaming(
        prompt: String,
        settings: InferenceSamplerSettings = currentSettings
    ): Flow<String> = channelFlow {
        val activeConv = withContext(engineDispatcher) {
            mutex.withLock {
                if (!_state.value.isReady || engine == null) {
                    throw IllegalStateException("No local model is loaded. Download and load a .litertlm model first.")
                }
                if (_state.value.isGenerating) {
                    throw IllegalStateException("Generation is already in progress.")
                }
                if (hardwareDetector.isMemoryCritical()) {
                    releaseInternalLocked()
                    val msg = "Critical memory pressure detected before generation; model unloaded safely to protect app stability."
                    _state.update { it.copy(memoryPressureWarning = msg, lastError = msg) }
                    throw IllegalStateException(msg)
                }
                if (settings != currentSettings || conversation == null) {
                    recreateConversationLocked(settings)
                }
                _state.update { it.copy(isGenerating = true, lastError = null) }
                conversation
            }
        } ?: throw IllegalStateException("Conversation could not be initialized.")

        try {
            withContext(engineDispatcher) {
                activeConv.sendMessageAsync(prompt).collect { chunk ->
                    if (hardwareDetector.isMemoryCritical()) {
                        activeConv.cancelProcess()
                        throw IllegalStateException("Memory pressure reached critical threshold; generation halted safely.")
                    }
                    send(chunk.toString())
                }
            }
        } catch (ce: CancellationException) {
            withContext(engineDispatcher) {
                runCatching { activeConv.cancelProcess() }
            }
            throw ce
        } catch (t: Throwable) {
            _state.update { it.copy(lastError = t.message ?: "Inference error") }
            if (hardwareDetector.isMemoryCritical()) {
                withContext(engineDispatcher) {
                    mutex.withLock { releaseInternalLocked() }
                }
            }
            throw t
        } finally {
            _state.update { it.copy(isGenerating = false) }
        }
    }

    suspend fun generateBlockingForAgent(
        prompt: String,
        systemInstruction: String,
        temperature: Double = 0.2,
        topP: Double = 0.9,
        topK: Int = 20
    ): Result<String> = withContext(engineDispatcher) {
        mutex.withLock {
            val eng = engine
                ?: return@withContext Result.failure(IllegalStateException("No local model loaded."))
            if (hardwareDetector.isMemoryCritical()) {
                releaseInternalLocked()
                return@withContext Result.failure(IllegalStateException("Critical memory pressure; model unloaded."))
            }
            _state.update { it.copy(isGenerating = true, lastError = null) }
            var agentConv: Conversation? = null
            return@withContext try {
                agentConv = eng.createConversation(
                    ConversationConfig(
                        systemInstruction = Contents.of(systemInstruction),
                        samplerConfig = SamplerConfig(
                            topK = topK.coerceIn(1, 100),
                            topP = topP.coerceIn(0.05, 1.0),
                            temperature = temperature.coerceIn(0.0, 1.5)
                        )
                    )
                )
                val sb = StringBuilder()
                agentConv.sendMessageAsync(prompt).collect { chunk ->
                    if (hardwareDetector.isMemoryCritical()) {
                        agentConv.cancelProcess()
                        throw IllegalStateException("Memory pressure critical during agent step.")
                    }
                    sb.append(chunk.toString())
                }
                Result.success(sb.toString())
            } catch (ce: CancellationException) {
                runCatching { agentConv?.cancelProcess() }
                throw ce
            } catch (t: Throwable) {
                _state.update { it.copy(lastError = t.message) }
                Result.failure(t)
            } finally {
                runCatching { agentConv?.close() }
                _state.update { it.copy(isGenerating = false) }
            }
        }
    }

    fun stopGeneration() {
        scope.launch {
            runCatching { conversation?.cancelProcess() }
            _state.update { it.copy(isGenerating = false) }
        }
    }

    suspend fun unloadModel() = withContext(engineDispatcher) {
        mutex.withLock {
            releaseInternalLocked()
        }
    }

    private suspend fun recreateConversationLocked(settings: InferenceSamplerSettings) {
        runCatching { conversation?.close() }
        conversation = null
        currentSettings = settings
        val eng = engine ?: return
        conversation = eng.createConversation(
            ConversationConfig(
                systemInstruction = Contents.of(settings.systemPrompt),
                samplerConfig = SamplerConfig(
                    topK = settings.topK.coerceIn(1, 100),
                    topP = settings.topP.coerceIn(0.05, 1.0),
                    temperature = settings.temperature.coerceIn(0.0, 2.0)
                )
            )
        )
    }

    private suspend fun releaseInternalLocked() {
        _state.update { it.copy(isReady = false, isLoading = false) }
        var attempts = 0
        while (_state.value.isGenerating && attempts < 20) {
            runCatching { conversation?.cancelProcess() }
            delay(100)
            attempts++
        }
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
                estimatedModelRamBytes = 0L
            )
        }
    }

    override fun onTrimMemory(level: Int) {
        @Suppress("DEPRECATION")
        val critical = level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL ||
            level == ComponentCallbacks2.TRIM_MEMORY_COMPLETE
        if (critical) {
            scope.launch {
                runCatching { conversation?.cancelProcess() }
                mutex.withLock {
                    if (_state.value.isReady || engine != null) {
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
        scope.launch {
            mutex.withLock { releaseInternalLocked() }
            executor.shutdown()
        }
    }
}
