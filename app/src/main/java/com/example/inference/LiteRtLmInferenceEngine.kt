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
import java.security.MessageDigest
import java.util.concurrent.Executors

data class InferenceRuntimeState(
    val activeModel: DownloadedModelEntity? = null,
    val activeBackend: InferenceBackendCapability? = null,
    val isLoading: Boolean = false,
    val isReady: Boolean = false,
    val isGenerating: Boolean = false,
    val estimatedModelRamBytes: Long = 0L,
    val lastError: String? = null,
    val memoryPressureWarning: String? = null,
    val conversationEpoch: Long = 0L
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
 * as required by com.google.ai.edge.litertlm. Enforces single live Conversation,
 * fast/safe CPU-first loading with opt-in GPU, native-crash sentinel cache recovery,
 * pre-load file & RAM verification, streaming generation, and low-memory recovery.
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
    @Volatile
    private var activeAgentConversation: Conversation? = null
    private var currentSettings: InferenceSamplerSettings = InferenceSamplerSettings()

    private val crashPrefs by lazy {
        context.getSharedPreferences("litert_crash_guard", Context.MODE_PRIVATE)
    }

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
            val fileCheckError = validateModelFileOnDisk(file)
            if (fileCheckError != null) {
                _state.update { it.copy(lastError = fileCheckError, isLoading = false, isReady = false) }
                return@withContext Result.failure(IllegalStateException(fileCheckError))
            }

            // If same model and ready (and backend matches if explicitly specified), keep active engine
            val curState = _state.value
            val backendMatches = preferredBackend == null || curState.activeBackend == preferredBackend
            if (curState.isReady && curState.activeModel?.repoId == model.repoId && engine != null && backendMatches) {
                if (settings != currentSettings || conversation == null) {
                    recreateConversationLocked(settings)
                }
                return@withContext Result.success(curState.activeBackend ?: InferenceBackendCapability.CPU)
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

            // Crash-recovery guard: detect if a previous native C++ crash killed the process mid-init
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
                    recoveryWarning = "Previous GPU initialization crashed; cleared cache and switched to fast CPU mode."
                } else {
                    disableCacheForThisLoad = true
                    crashPrefs.edit().putBoolean("nocache_$repoKey", true).apply()
                    recoveryWarning = "Recovered from previous model init crash; cleared cache for safe reload."
                }
            }

            // Default auto backend is CPU (XNNPACK): loads in ~1-4s and avoids OpenCL shader hangs/aborts.
            // GPU is opt-in via explicit preferredBackend == GPU (and falls back cleanly to CPU on Kotlin errors).
            val wantsGpu = preferredBackend == InferenceBackendCapability.GPU &&
                !blockGpuForThisLoad &&
                model.supportsGpu &&
                snapshot.supportedBackends.contains(InferenceBackendCapability.GPU)

            _state.update {
                it.copy(
                    activeModel = model,
                    activeBackend = if (wantsGpu) InferenceBackendCapability.GPU else InferenceBackendCapability.CPU,
                    isLoading = true,
                    isReady = false,
                    lastError = null,
                    memoryPressureWarning = recoveryWarning ?: compat.warnings.firstOrNull(),
                    estimatedModelRamBytes = compat.estimatedTotalRuntimeRamBytes
                )
            }

            var loadedBackend: InferenceBackendCapability? = null
            var lastInitError: Throwable? = null

            val candidateBackends = if (wantsGpu) {
                listOf(InferenceBackendCapability.GPU to Backend.GPU(), InferenceBackendCapability.CPU to Backend.CPU())
            } else {
                listOf(InferenceBackendCapability.CPU to Backend.CPU())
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
                    val msg = "Critical memory pressure detected before generation; model unloaded safely."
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

            // CRITICAL: LiteRT-LM Engine only safely owns ONE active Conversation at a time.
            // Closing the interactive chat conversation before creating an isolated agent/generator
            // conversation prevents native C++ session conflicts and back-to-back crashes.
            closeChatConversationLocked()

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
                activeAgentConversation = agentConv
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
                activeAgentConversation = null
                runCatching { agentConv?.close() }
                _state.update { it.copy(isGenerating = false) }
            }
        }
    }

    fun stopGeneration() {
        scope.launch {
            runCatching { conversation?.cancelProcess() }
            runCatching { activeAgentConversation?.cancelProcess() }
            _state.update { it.copy(isGenerating = false) }
        }
    }

    suspend fun unloadModel() = withContext(engineDispatcher) {
        mutex.withLock {
            releaseInternalLocked()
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
        _state.update { it.copy(conversationEpoch = it.conversationEpoch + 1L) }
    }

    private suspend fun releaseInternalLocked() {
        _state.update { it.copy(isReady = false, isLoading = false) }
        var attempts = 0
        while (_state.value.isGenerating && attempts < 20) {
            runCatching { conversation?.cancelProcess() }
            runCatching { activeAgentConversation?.cancelProcess() }
            delay(100)
            attempts++
        }
        runCatching { activeAgentConversation?.close() }
        activeAgentConversation = null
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
        if (critical) {
            scope.launch {
                if (_state.value.isLoading) return@launch
                if (_state.value.isGenerating && !hardwareDetector.isMemoryCritical()) return@launch
                runCatching { conversation?.cancelProcess() }
                runCatching { activeAgentConversation?.cancelProcess() }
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

    companion object {
        fun validateModelFileOnDisk(file: File): String? {
            if (!file.exists() || !file.isFile || file.length() == 0L) {
                return "Model file missing at ${file.absolutePath}."
            }
            if (file.length() < 1024L * 1024L) {
                val head = runCatching {
                    file.inputStream().use { input ->
                        val buf = ByteArray(256)
                        val r = input.read(buf)
                        if (r > 0) String(buf, 0, r, Charsets.UTF_8) else ""
                    }
                }.getOrDefault("")
                if (head.contains("git-lfs.github.com", ignoreCase = true)) {
                    return "Model file is an unresolved Git-LFS pointer. Delete and re-download the model."
                }
                if (head.contains("<!doctype", ignoreCase = true) || head.contains("<html", ignoreCase = true)) {
                    return "Model file is an HTML webpage instead of weights (repo may be gated). Delete and re-download with HF token."
                }
                return "Model file is incomplete or corrupt (${file.length()} bytes). Delete and re-download."
            }
            return null
        }

        private fun sha256Short(text: String): String {
            val digest = MessageDigest.getInstance("SHA-256").digest(text.toByteArray())
            return digest.take(8).joinToString("") { "%02x".format(it) }
        }
    }
}
