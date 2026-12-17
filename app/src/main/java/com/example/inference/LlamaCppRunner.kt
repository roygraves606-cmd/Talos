package com.example.inference

import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.Process
import com.example.hardware.DeviceHardwareSnapshot
import com.example.hardware.InferenceBackendCapability
import kotlinx.coroutines.CancellationException
import org.nehuatl.llamacpp.LlamaContext
import java.io.File
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.abs
import kotlin.random.Random

/**
 * On-device GGUF inference engine backed by llama.cpp (via org.nehuatl.llamacpp.LlamaContext).
 * Implements [LocalLlmEngine] with:
 * - Binary GGUF header verification via [ModelHeaderDetector]
 * - Safe ParcelFileDescriptor lifecycle via detachFd() (transfers fd ownership cleanly to native initContextWithFd without triggering fdsan)
 * - Context starting at 2048 with tuned mobile batch size (256), mmap, and thermal-aware thread count
 * - Native chat template with tested fallback ([ChatPromptFormatter]) and context-budget trimming
 * - Atomic non-blocking cancellation so stop/switch never deadlocks
 */
class LlamaCppRunner internal constructor(
    private val context: Context,
    private val sessionFactory: LlamaSessionFactory,
    private val nativeLogCapture: () -> List<String>
) : LocalLlmEngine {

    private var factoryWithDiag: LlamaSessionFactory? = null

    constructor(context: Context) : this(
        context = context,
        sessionFactory = DefaultLlamaSessionFactory(context) { _, _ -> },
        nativeLogCapture = { captureOwnProcessNativeLogs() }
    ) {
        factoryWithDiag = DefaultLlamaSessionFactory(context) { line, isErr ->
            recordDiagnostic(line, isErr)
        }
    }

    override val backendCapability: InferenceBackendCapability = InferenceBackendCapability.LLAMA_CPP
    override val supportedFormat: DetectedModelFormat = DetectedModelFormat.Gguf

    internal data class GgufLoadAttempt(
        val nCtx: Int,
        val useMmap: Boolean,
        val nBatch: Int,
        val nThreads: Int,
        val nGpuLayers: Int = 0
    )

    data class NativeLibCheckResult(
        val loaded: Boolean,
        val supportedAbis: List<String>,
        val nativeLibDir: String,
        val packagedLibraries: List<String>,
        val detail: String,
        val errorTrace: String? = null
    )

    internal interface LlamaSession {
        val contextPtr: Long
        val modelDetails: Map<String, Any>
        fun setTokenCallback(callback: (String) -> Unit)
        fun getFormattedChat(messages: List<Map<String, Any>>, chatTemplate: String): String
        fun completion(params: Map<String, Any>): Map<String, Any>
        fun stopCompletion()
        fun release()
    }

    internal interface LlamaSessionFactory {
        fun openSession(
            file: File,
            fileUri: String,
            attempt: GgufLoadAttempt,
            tokenCallback: (String) -> Unit
        ): LlamaSession
    }

    private class DefaultLlamaSessionFactory(
        private val context: Context,
        private val diagLogger: (String, Boolean) -> Unit
    ) : LlamaSessionFactory {
        override fun openSession(
            file: File,
            fileUri: String,
            attempt: GgufLoadAttempt,
            tokenCallback: (String) -> Unit
        ): LlamaSession {
            val libCheck = verifyNativeLibraryLoaded(context)
            diagLogger(
                "NativeLibCheck | loaded=${libCheck.loaded} | abis=${libCheck.supportedAbis} | dir=${libCheck.nativeLibDir} | libs=${libCheck.packagedLibraries} | ${libCheck.detail}",
                !libCheck.loaded
            )
            if (!libCheck.loaded) {
                throw UnsatisfiedLinkError(
                    "llama.cpp native library failed to load (${libCheck.detail}). " +
                        "ABIs=${libCheck.supportedAbis}, dir=${libCheck.nativeLibDir}, packaged=${libCheck.packagedLibraries}"
                )
            }

            // Verify binary GGUF header before opening native context
            when (val detected = ModelHeaderDetector.detect(file)) {
                DetectedModelFormat.Gguf -> Unit
                is DetectedModelFormat.Unsupported -> throw IllegalArgumentException(detected.reason)
                DetectedModelFormat.LiteRtLm -> throw IllegalArgumentException(
                    "File '${file.name}' has a LITERTLM header and must run on LiteRT-LM, not llama.cpp."
                )
            }

            val ctxId = abs(Random.nextInt()).coerceAtLeast(1)
            val (detachedFd, statSize) = openDetachedReadOnlyFd(file)
            val params: Map<String, Any> = mapOf(
                "model" to fileUri,
                "model_fd" to detachedFd,
                "use_mmap" to attempt.useMmap,
                "use_mlock" to false,
                "n_ctx" to attempt.nCtx,
                "embedding" to false,
                "n_batch" to attempt.nBatch,
                "n_threads" to attempt.nThreads,
                "n_gpu_layers" to attempt.nGpuLayers,
                "vocab_only" to false,
                "lora" to "",
                "lora_scaled" to 1.0,
                "rope_freq_base" to 0.0,
                "rope_freq_scale" to 0.0,
                "mmproj_fd" to -1,
                "image_fds" to emptyList<Int>()
            )
            diagLogger(
                "LlamaContext init call | ctxId=$ctxId | path=${file.absolutePath} | size=${file.length()} | statSize=$statSize | detachedFd=$detachedFd | n_ctx=${attempt.nCtx} | n_gpu_layers=${attempt.nGpuLayers} | use_mmap=${attempt.useMmap} | n_batch=${attempt.nBatch} | n_threads=${attempt.nThreads}",
                false
            )
            val preNativeLogs = captureOwnProcessNativeLogs()
            val nativeCtx = try {
                LlamaContext(ctxId, params)
            } catch (t: Throwable) {
                val postNativeLogs = captureOwnProcessNativeLogs()
                val nativeErr = extractNativeErrorSummary(preNativeLogs, postNativeLogs)
                diagLogger(
                    "LlamaContext init threw | ctxId=$ctxId | error=${t::class.java.name}: ${t.message} | nativeError=${nativeErr ?: "none captured"}",
                    true
                )
                if (!nativeErr.isNullOrBlank()) {
                    throw IllegalStateException("${t.message ?: "LlamaContext failed"} | native: $nativeErr", t)
                }
                throw t
            }
            diagLogger(
                "LlamaContext raw result | ctxId=$ctxId | contextPtr=0x${java.lang.Long.toHexString(nativeCtx.context)} (${nativeCtx.context}) | modelDetails=${nativeCtx.modelDetails}",
                nativeCtx.context == 0L
            )

            if (nativeCtx.context == 0L) {
                runCatching { nativeCtx.release() }
                throw IllegalStateException("llama.cpp initContextWithFd returned raw contextPtr=0L.")
            }
            nativeCtx.setTokenCallback(tokenCallback)

            return object : LlamaSession {
                override val contextPtr: Long get() = nativeCtx.context
                override val modelDetails: Map<String, Any> get() = nativeCtx.modelDetails
                override fun setTokenCallback(callback: (String) -> Unit) = nativeCtx.setTokenCallback(callback)
                override fun getFormattedChat(messages: List<Map<String, Any>>, chatTemplate: String): String =
                    nativeCtx.getFormattedChat(messages, chatTemplate)
                override fun completion(params: Map<String, Any>): Map<String, Any> =
                    nativeCtx.completion(params)
                override fun stopCompletion() = nativeCtx.stopCompletion()
                override fun release() = nativeCtx.release()
            }
        }
    }

    @Volatile
    private var activeSession: LlamaSession? = null
    @Volatile
    private var activeContextId: Int? = null
    @Volatile
    private var loadedFilePath: String? = null
    private var loadedArchitectureHint: String = ""
    private var effectiveContextLength: Int = DEFAULT_MOBILE_CTX
    private var currentSettings: InferenceSamplerSettings = InferenceSamplerSettings()
    private val chatHistory = mutableListOf<Pair<String, String>>()
    private val activeGenerating = AtomicBoolean(false)
    private val cancelRequested = AtomicBoolean(false)
    private val tokenSink = AtomicReference<((String) -> Unit)?>(null)
    private var lastThreads: Int = 4
    private val diagnosticLogs = java.util.Collections.synchronizedList(mutableListOf<String>())

    private fun recordDiagnostic(message: String, isError: Boolean = false) {
        if (isError) {
            runCatching { android.util.Log.e(LOG_TAG, message) }
        } else {
            runCatching { android.util.Log.i(LOG_TAG, message) }
        }
        synchronized(diagnosticLogs) {
            diagnosticLogs.add(message)
            while (diagnosticLogs.size > 120) {
                diagnosticLogs.removeAt(0)
            }
        }
    }

    fun getDiagnosticLogs(): List<String> = synchronized(diagnosticLogs) { diagnosticLogs.toList() }

    override fun loadModel(
        file: File,
        settings: InferenceSamplerSettings,
        hardware: DeviceHardwareSnapshot,
        architectureHint: String,
        expectedFileSizeBytes: Long
    ): Result<Unit> {
        return try {
            val rawPath = file.path
            val absPath = file.absolutePath
            val isUriScheme = rawPath.startsWith("content:", ignoreCase = true) ||
                rawPath.contains("content://", ignoreCase = true) ||
                rawPath.startsWith("http://", ignoreCase = true) ||
                rawPath.startsWith("https://", ignoreCase = true) ||
                rawPath.startsWith("file://", ignoreCase = true) ||
                absPath.contains("content:/", ignoreCase = true)
            if (isUriScheme || !file.isAbsolute) {
                val msg = "GGUF path must be a real filesystem path, not a URI: '$rawPath'."
                recordDiagnostic(msg, true)
                return Result.failure(IllegalArgumentException(msg))
            }
            if (!file.exists() || !file.isFile) {
                val msg = "GGUF file does not exist at $absPath."
                recordDiagnostic(msg, true)
                return Result.failure(IllegalStateException(msg))
            }
            if (!file.canRead()) {
                val msg = "GGUF file is not readable at $absPath."
                recordDiagnostic(msg, true)
                return Result.failure(IllegalStateException(msg))
            }
            if (file.length() <= 0L) {
                val msg = "GGUF file is empty (0 bytes) at $absPath."
                recordDiagnostic(msg, true)
                return Result.failure(IllegalStateException(msg))
            }
            if (expectedFileSizeBytes > 0L && file.length() != expectedFileSizeBytes) {
                val msg = "GGUF file size mismatch for ${file.name}: on-disk=${file.length()} bytes, expected Hugging Face size=$expectedFileSizeBytes bytes. Delete and re-download."
                recordDiagnostic(msg, true)
                return Result.failure(IllegalStateException(msg))
            }

            when (val detected = ModelHeaderDetector.detect(file)) {
                DetectedModelFormat.Gguf -> Unit
                DetectedModelFormat.LiteRtLm -> return Result.failure(
                    IllegalStateException("File ${file.name} is a LITERTLM container, not GGUF.")
                )
                is DetectedModelFormat.Unsupported -> return Result.failure(
                    IllegalStateException(detected.reason)
                )
            }

            val thermal = ThermalThrottlePolicy.evaluate(hardware)
            if (thermal.shouldBlockInference) {
                return Result.failure(
                    IllegalStateException(thermal.warningMessage ?: "Device is overheating; model load paused.")
                )
            }

            unload()
            val threads = thermal.threads
            lastThreads = threads
            val requestedCtx = settings.contextLength.coerceIn(512, 4096)
            val fileUri = Uri.fromFile(file).toString()

            val attempts = buildLoadAttempts(
                requestedCtx = requestedCtx,
                requestedThreads = threads,
                fileSizeBytes = file.length(),
                hardware = hardware
            )

            val activeFactory = factoryWithDiag ?: sessionFactory
            val preLoadLogs = runCatching { nativeLogCapture() }.getOrDefault(emptyList())
            val attemptErrors = mutableListOf<String>()
            var loadedSession: LlamaSession? = null
            var succeededAttempt: GgufLoadAttempt? = null

            for (attempt in attempts) {
                recordDiagnostic(
                    "Attempting GGUF load | file=${file.name} | size=${file.length()} bytes | expected=$expectedFileSizeBytes | n_ctx=${attempt.nCtx} | n_gpu_layers=${attempt.nGpuLayers} | mmap=${attempt.useMmap} | batch=${attempt.nBatch} | threads=${attempt.nThreads}"
                )
                try {
                    val session = activeFactory.openSession(
                        file = file,
                        fileUri = fileUri,
                        attempt = attempt
                    ) { token ->
                        tokenSink.get()?.invoke(token)
                    }
                    recordDiagnostic(
                        "Session opened | contextPtr=0x${java.lang.Long.toHexString(session.contextPtr)} | modelDetails=${session.modelDetails}"
                    )
                    if (session.contextPtr == 0L) {
                        runCatching { session.release() }
                        throw IllegalStateException("llama.cpp returned null native context pointer (0L).")
                    }
                    loadedSession = session
                    succeededAttempt = attempt
                    break
                } catch (t: Throwable) {
                    val reason = formatAttemptError(t)
                    recordDiagnostic(
                        "Attempt failed | n_ctx=${attempt.nCtx} | n_gpu_layers=${attempt.nGpuLayers} | mmap=${attempt.useMmap} | error=$reason",
                        true
                    )
                    attemptErrors += "n_ctx=${attempt.nCtx}, gpu=${attempt.nGpuLayers}, mmap=${attempt.useMmap}: $reason"
                    if (isNonRetryableError(t)) {
                        break
                    }
                }
            }

            if (loadedSession == null || succeededAttempt == null) {
                val postLoadLogs = runCatching { nativeLogCapture() }.getOrDefault(emptyList())
                val nativeError = extractNativeErrorSummary(preLoadLogs, postLoadLogs)
                val lastAttemptMsg = attemptErrors.lastOrNull() ?: "Unknown llama.cpp initialization error."
                val sizeMb = file.length() / (1024L * 1024L)
                val fullMessage = buildString {
                    append("llama.cpp failed to load ${file.name} (${sizeMb} MB)")
                    if (!nativeError.isNullOrBlank()) {
                        append(": ").append(nativeError)
                    } else {
                        append(": ").append(lastAttemptMsg)
                    }
                    if (!nativeError.isNullOrBlank() && lastAttemptMsg.isNotBlank() &&
                        !nativeError.contains(lastAttemptMsg, ignoreCase = true)
                    ) {
                        append(" [").append(lastAttemptMsg).append("]")
                    }
                }
                recordDiagnostic(fullMessage, true)
                return Result.failure(IllegalStateException(fullMessage))
            }

            activeSession = loadedSession
            activeContextId = loadedSession.contextPtr.hashCode()
            loadedFilePath = absPath
            loadedArchitectureHint = buildString {
                append(architectureHint).append(' ')
                append(file.name).append(' ')
                append(loadedSession.modelDetails["desc"]?.toString().orEmpty())
            }.trim()
            effectiveContextLength = succeededAttempt.nCtx
            currentSettings = settings
            chatHistory.clear()
            Result.success(Unit)
        } catch (t: Throwable) {
            unload()
            val msg = "llama.cpp load failed: ${t.message ?: t::class.java.simpleName}"
            recordDiagnostic(msg, true)
            Result.failure(IllegalStateException(msg, t))
        }
    }

    override fun isLoaded(filePath: String): Boolean =
        loadedFilePath == filePath && activeSession != null && activeContextId != null

    override fun resetConversation(settings: InferenceSamplerSettings) {
        currentSettings = settings
        chatHistory.clear()
    }

    override fun seedAssistantGreeting(greeting: String) {
        val clean = greeting.trim()
        if (clean.isNotEmpty() && chatHistory.isEmpty()) {
            chatHistory.add("" to clean)
        }
    }

    fun applySamplerSettings(settings: InferenceSamplerSettings, hardware: DeviceHardwareSnapshot) {
        currentSettings = settings
        lastThreads = ThermalThrottlePolicy.evaluate(hardware).threads
    }

    override fun streamChat(
        prompt: String,
        settings: InferenceSamplerSettings,
        hardware: DeviceHardwareSnapshot,
        isMemoryCritical: () -> Boolean,
        onDelta: (String) -> Unit
    ) {
        val session = activeSession
        if (session == null || activeContextId == null || loadedFilePath == null) {
            throw IllegalStateException("No llama.cpp GGUF model is loaded.")
        }
        val thermal = ThermalThrottlePolicy.evaluate(hardware)
        if (thermal.shouldBlockInference) {
            throw IllegalStateException(thermal.warningMessage ?: "Device is overheating; generation paused.")
        }
        applySamplerSettings(settings, hardware)

        val formattedPrompt = formatPrompt(session, settings.systemPrompt, chatHistory, prompt)
        val responseBuilder = StringBuilder()
        val memoryAborted = AtomicBoolean(false)
        cancelRequested.set(false)
        activeGenerating.set(true)

        val callback: (String) -> Unit = { token ->
            if (cancelRequested.get()) {
                runCatching { session.stopCompletion() }
            } else if (isMemoryCritical()) {
                memoryAborted.set(true)
                cancelGeneration()
            } else if (token.isNotEmpty()) {
                responseBuilder.append(token)
                onDelta(token)
            }
        }
        tokenSink.set(callback)
        session.setTokenCallback(callback)

        val safeTemp = ThermalThrottlePolicy.sanitizeSamplingTemperature(settings.temperature)
        val stopTokens = ChatPromptFormatter.stopTokensFor(loadedArchitectureHint)

        try {
            val result = session.completion(
                mapOf(
                    "prompt" to formattedPrompt,
                    "temperature" to safeTemp,
                    "top_p" to settings.topP.coerceIn(0.05, 1.0),
                    "top_k" to settings.topK.coerceIn(1, 100),
                    "n_predict" to thermal.maxPredictTokens.coerceAtMost(maxPredictForContext(effectiveContextLength)),
                    "n_threads" to lastThreads,
                    "penalty_repeat" to 1.1,
                    "emit_partial_completion" to true,
                    "stop" to stopTokens
                )
            )
            if (memoryAborted.get()) {
                throw IllegalStateException("Memory pressure reached critical threshold; generation halted safely.")
            }
            val resultErr = result["error"] as? String
            if (!resultErr.isNullOrBlank()) {
                throw IllegalStateException(resultErr)
            }
            if (responseBuilder.isEmpty()) {
                val fallbackText = extractCompletionText(result)
                if (fallbackText.isNotEmpty()) {
                    responseBuilder.append(fallbackText)
                    onDelta(fallbackText)
                }
            }
            val parsed = ThinkTagParser.parse(responseBuilder.toString())
            val historyReply = parsed.visibleText.ifBlank { parsed.thinkingText }
            if (historyReply.isNotEmpty()) {
                chatHistory.add(prompt to historyReply)
                while (chatHistory.size > 8) {
                    chatHistory.removeAt(0)
                }
            }
        } catch (ce: CancellationException) {
            cancelGeneration()
            throw ce
        } finally {
            tokenSink.set(null)
            activeGenerating.set(false)
        }
    }

    override fun generateBlocking(
        prompt: String,
        systemInstruction: String,
        temperature: Double,
        topP: Double,
        topK: Int,
        hardware: DeviceHardwareSnapshot,
        isMemoryCritical: () -> Boolean
    ): Result<String> {
        val session = activeSession
        if (session == null || activeContextId == null || loadedFilePath == null) {
            return Result.failure(IllegalStateException("No llama.cpp model loaded."))
        }
        val thermal = ThermalThrottlePolicy.evaluate(hardware)
        if (thermal.shouldBlockInference) {
            return Result.failure(
                IllegalStateException(thermal.warningMessage ?: "Device is overheating; generation paused.")
            )
        }
        lastThreads = thermal.threads
        val formattedPrompt = formatPrompt(session, systemInstruction, emptyList(), prompt)
        val sb = StringBuilder()
        val memoryAborted = AtomicBoolean(false)
        cancelRequested.set(false)
        activeGenerating.set(true)

        val callback: (String) -> Unit = { token ->
            if (cancelRequested.get()) {
                runCatching { session.stopCompletion() }
            } else if (isMemoryCritical()) {
                memoryAborted.set(true)
                cancelGeneration()
            } else if (token.isNotEmpty()) {
                sb.append(token)
            }
        }
        tokenSink.set(callback)
        session.setTokenCallback(callback)

        val safeTemp = ThermalThrottlePolicy.sanitizeSamplingTemperature(temperature)
        val stopTokens = ChatPromptFormatter.stopTokensFor(loadedArchitectureHint)

        return try {
            val result = session.completion(
                mapOf(
                    "prompt" to formattedPrompt,
                    "temperature" to safeTemp,
                    "top_p" to topP.coerceIn(0.05, 1.0),
                    "top_k" to topK.coerceIn(1, 100),
                    "n_predict" to thermal.maxPredictTokens.coerceAtMost(maxPredictForContext(effectiveContextLength)),
                    "n_threads" to lastThreads,
                    "penalty_repeat" to 1.1,
                    "emit_partial_completion" to true,
                    "stop" to stopTokens
                )
            )
            if (memoryAborted.get()) {
                return Result.failure(IllegalStateException("Memory pressure critical during generation."))
            }
            val resultErr = result["error"] as? String
            if (!resultErr.isNullOrBlank()) {
                return Result.failure(IllegalStateException(resultErr))
            }
            val finalOutput = if (sb.isNotEmpty()) sb.toString() else extractCompletionText(result)
            Result.success(finalOutput)
        } catch (ce: CancellationException) {
            cancelGeneration()
            throw ce
        } catch (t: Throwable) {
            Result.failure(t)
        } finally {
            tokenSink.set(null)
            activeGenerating.set(false)
        }
    }

    override fun cancelGeneration() {
        cancelRequested.set(true)
        val session = activeSession ?: return
        runCatching { session.stopCompletion() }
    }

    override fun unload() {
        cancelRequested.set(true)
        activeGenerating.set(false)
        tokenSink.set(null)
        val session = activeSession
        activeSession = null
        activeContextId = null
        loadedFilePath = null
        loadedArchitectureHint = ""
        chatHistory.clear()
        if (session != null) {
            runCatching { session.stopCompletion() }
            runCatching { session.release() }
        }
    }

    internal fun formatPrompt(
        session: LlamaSession,
        systemPrompt: String,
        history: List<Pair<String, String>>,
        userPrompt: String
    ): String {
        val (trimmedSystem, trimmedHistory, trimmedUser) = ChatPromptFormatter.fitWithinContextBudget(
            systemPrompt = systemPrompt,
            history = history,
            userPrompt = userPrompt,
            contextLength = effectiveContextLength
        )

        val messages = buildList<Map<String, Any>> {
            if (trimmedSystem.isNotBlank()) {
                add(mapOf("role" to "system", "content" to trimmedSystem))
            }
            trimmedHistory.forEach { (u, a) ->
                if (u.isNotBlank()) add(mapOf("role" to "user", "content" to u))
                if (a.isNotBlank()) add(mapOf("role" to "assistant", "content" to a))
            }
            add(mapOf("role" to "user", "content" to trimmedUser))
        }

        val templated = runCatching {
            session.getFormattedChat(messages, "")
        }.getOrNull()

        // Only trust model's embedded template if it produced a valid non-empty prompt containing the user text
        if (!templated.isNullOrBlank() && templated.contains(trimmedUser.take(40))) {
            return templated
        }

        return ChatPromptFormatter.format(
            architectureOrName = loadedArchitectureHint,
            systemPrompt = trimmedSystem,
            history = trimmedHistory,
            userPrompt = trimmedUser,
            contextLength = effectiveContextLength
        )
    }

    private fun extractCompletionText(result: Map<String, Any>): String {
        val text = (result["text"] as? String).orEmpty()
        if (text.isNotEmpty()) return text
        return (result["content"] as? String).orEmpty()
    }

    private fun maxPredictForContext(nCtx: Int): Int {
        return (nCtx / 2).coerceIn(256, 1024)
    }

    companion object {
        const val LOG_TAG = "LocalMindGGUF"
        const val DEFAULT_MOBILE_CTX = 2048
        const val DEFAULT_MOBILE_BATCH = 256
        private const val LARGE_GGUF_SAFE_CTX_THRESHOLD_BYTES = 1_800_000_000L

        internal fun openDetachedReadOnlyFd(file: File): Pair<Int, Long> {
            val pfd = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
            val statSize = runCatching { pfd.statSize }.getOrDefault(-1L)
            if (pfd.fd < 0 || statSize == 0L) {
                val badFd = pfd.fd
                runCatching { pfd.close() }
                throw IllegalStateException(
                    "Invalid file descriptor for ${file.name} (fd=$badFd, size=$statSize)."
                )
            }
            // Transfer FD ownership to native llama.cpp via detachFd() BEFORE initContextWithFd runs.
            // Native initContextWithFd closes/fdopens model_fd directly; keeping ParcelFileDescriptor ownership
            // causes Android fdsan SIGABRT ("attempted to close file descriptor ..., actually owned by ParcelFileDescriptor").
            val detachedFd = try {
                pfd.detachFd()
            } catch (t: Throwable) {
                runCatching { pfd.close() }
                throw t
            }
            return detachedFd to statSize
        }

        fun verifyNativeLibraryLoaded(context: Context): NativeLibCheckResult {
            val abis = Build.SUPPORTED_ABIS?.toList().orEmpty()
            val primaryAbi = abis.firstOrNull().orEmpty()
            val nativeLibDir = context.applicationInfo?.nativeLibraryDir.orEmpty()
            val packagedLibs = runCatching {
                val dir = File(nativeLibDir)
                if (dir.exists() && dir.isDirectory) {
                    dir.listFiles()?.map { it.name }?.filter { it.contains("rnllama") }?.sorted().orEmpty()
                } else {
                    emptyList()
                }
            }.getOrDefault(emptyList())

            if (primaryAbi.isNotEmpty() && primaryAbi != "arm64-v8a" && primaryAbi != "x86_64") {
                return NativeLibCheckResult(
                    loaded = false,
                    supportedAbis = abis,
                    nativeLibDir = nativeLibDir,
                    packagedLibraries = packagedLibs,
                    detail = "Unsupported primary ABI '$primaryAbi' (requires arm64-v8a or x86_64)."
                )
            }

            return try {
                Class.forName("org.nehuatl.llamacpp.LlamaContext")
                NativeLibCheckResult(
                    loaded = true,
                    supportedAbis = abis,
                    nativeLibDir = nativeLibDir,
                    packagedLibraries = packagedLibs,
                    detail = "LlamaContext static initializer & librnllama load succeeded"
                )
            } catch (t: Throwable) {
                val cause = (t as? ExceptionInInitializerError)?.exception ?: t
                NativeLibCheckResult(
                    loaded = false,
                    supportedAbis = abis,
                    nativeLibDir = nativeLibDir,
                    packagedLibraries = packagedLibs,
                    detail = "${cause::class.java.simpleName}: ${cause.message ?: "Failed to load librnllama"}",
                    errorTrace = cause.stackTraceToString()
                )
            }
        }

        internal fun buildLoadAttempts(
            requestedCtx: Int,
            requestedThreads: Int,
            fileSizeBytes: Long,
            hardware: DeviceHardwareSnapshot
        ): List<GgufLoadAttempt> {
            val ctx = requestedCtx.coerceIn(512, 4096)
            val allowNoMmap = hardware.totalPhysicalRamBytes <= 0L ||
                fileSizeBytes <= 0L ||
                fileSizeBytes + 256L * 1024L * 1024L <= hardware.totalPhysicalRamBytes

            val candidates = mutableListOf<GgufLoadAttempt>()
            fun addCtxPair(targetCtx: Int) {
                val batch = minOf(DEFAULT_MOBILE_BATCH, targetCtx)
                candidates += GgufLoadAttempt(
                    nCtx = targetCtx,
                    useMmap = true,
                    nBatch = batch,
                    nThreads = requestedThreads,
                    nGpuLayers = 0
                )
                if (allowNoMmap) {
                    candidates += GgufLoadAttempt(
                        nCtx = targetCtx,
                        useMmap = false,
                        nBatch = batch,
                        nThreads = requestedThreads,
                        nGpuLayers = 0
                    )
                }
            }

            if (fileSizeBytes >= LARGE_GGUF_SAFE_CTX_THRESHOLD_BYTES || ctx <= 1024) {
                // Large GGUFs (e.g. 2.6 GB wilfred-4b-Q4_K_M) start strictly with n_ctx=1024, n_gpu_layers=0
                addCtxPair(minOf(ctx, 1024))
                if (ctx > 512) addCtxPair(512)
            } else {
                addCtxPair(ctx)
                if (ctx > 2048) addCtxPair(2048)
                if (ctx > 1024) addCtxPair(1024)
            }
            return candidates.distinct()
        }

        internal fun formatAttemptError(t: Throwable): String {
            val primary = t.message?.takeIf { it.isNotBlank() } ?: t::class.java.simpleName
            val causeMsg = t.cause?.message?.takeIf { it.isNotBlank() && it != primary }
            return if (causeMsg != null) "$primary ($causeMsg)" else primary
        }

        internal fun isNonRetryableError(t: Throwable): Boolean {
            if (t is UnsatisfiedLinkError) return true
            val msg = t.message.orEmpty().lowercase()
            return msg.contains("unsupported primary abi") ||
                msg.contains("native library failed to load") ||
                msg.contains("only 64-bit architectures") ||
                msg.contains("not in gguf format") ||
                msg.contains("not a valid gguf") ||
                msg.contains("unsupported model header") ||
                msg.contains("litertlm header") ||
                msg.contains("unknown model architecture") ||
                msg.contains("error loading model architecture") ||
                msg.contains("invalid model_fd") ||
                msg.contains("missing required parameter") ||
                msg.contains("file size mismatch") ||
                msg.contains("not a uri")
        }

        internal fun extractNativeErrorSummary(
            beforeLogs: List<String>,
            afterLogs: List<String>
        ): String? {
            if (afterLogs.isEmpty()) return null
            val newLines = if (beforeLogs.isNotEmpty()) {
                val lastSeen = beforeLogs.last()
                val idx = afterLogs.lastIndexOf(lastSeen)
                if (idx >= 0 && idx + 1 < afterLogs.size) afterLogs.subList(idx + 1, afterLogs.size) else afterLogs
            } else {
                afterLogs
            }
            val prioritized = newLines.filter { line ->
                val lower = line.lowercase()
                lower.contains("unable to load model") ||
                    lower.contains("error loading model") ||
                    lower.contains("failed to") ||
                    lower.contains("error") ||
                    lower.contains("invalid") ||
                    lower.contains("unknown model architecture") ||
                    lower.contains("dup(model_fd") ||
                    lower.contains("mmap failed") ||
                    lower.contains("assert")
            }
            val chosen = (if (prioritized.isNotEmpty()) prioritized else newLines)
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .distinct()
                .takeLast(3)
            return if (chosen.isEmpty()) null else chosen.joinToString(" | ").take(320)
        }

        private fun captureOwnProcessNativeLogs(): List<String> {
            return runCatching {
                val pid = Process.myPid()
                val process = ProcessBuilder(
                    "logcat",
                    "-d",
                    "-v",
                    "tag",
                    "-t",
                    "100",
                    "--pid=$pid",
                    "RNLlama:V",
                    "RNLlamaContext:V",
                    "RNLLAMA_ANDROID_JNI:V",
                    "llama:V",
                    "ggml:V",
                    "*:S"
                ).redirectErrorStream(true).start()
                val lines = process.inputStream.bufferedReader().use { it.readLines() }
                process.waitFor(400, TimeUnit.MILLISECONDS)
                process.destroy()
                lines.filter { it.isNotBlank() && !it.startsWith("--------- beginning of") }
            }.getOrDefault(emptyList())
        }

        fun isGgufCandidate(file: File): Boolean {
            return ModelHeaderDetector.detect(file) == DetectedModelFormat.Gguf
        }

        fun hasGgufMagicHeader(file: File): Boolean {
            return ModelHeaderDetector.detect(file) == DetectedModelFormat.Gguf
        }

        fun findFallbackGgufFile(primaryFile: File): File? {
            if (hasGgufMagicHeader(primaryFile)) return primaryFile
            val parent = primaryFile.parentFile ?: return null
            return parent.listFiles()
                ?.firstOrNull { candidate ->
                    candidate.isFile &&
                        candidate.length() >= 1024L * 1024L &&
                        hasGgufMagicHeader(candidate)
                }
        }
    }
}
