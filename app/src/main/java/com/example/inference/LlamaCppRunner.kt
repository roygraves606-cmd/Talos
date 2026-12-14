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
 * - Safe ParcelFileDescriptor lifecycle (native initContextWithFd dups the fd, so Java pfd is closed cleanly)
 * - Context starting at 2048 with tuned mobile batch size (256), mmap, and thermal-aware thread count
 * - Native chat template with tested fallback ([ChatPromptFormatter]) and context-budget trimming
 * - Atomic non-blocking cancellation so stop/switch never deadlocks
 */
class LlamaCppRunner internal constructor(
    private val context: Context,
    private val sessionFactory: LlamaSessionFactory,
    private val nativeLogCapture: () -> List<String>
) : LocalLlmEngine {

    constructor(context: Context) : this(
        context = context,
        sessionFactory = DefaultLlamaSessionFactory(context),
        nativeLogCapture = { captureOwnProcessNativeLogs() }
    )

    override val backendCapability: InferenceBackendCapability = InferenceBackendCapability.LLAMA_CPP
    override val supportedFormat: DetectedModelFormat = DetectedModelFormat.Gguf

    internal data class GgufLoadAttempt(
        val nCtx: Int,
        val useMmap: Boolean,
        val nBatch: Int,
        val nThreads: Int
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
        private val context: Context
    ) : LlamaSessionFactory {
        override fun openSession(
            file: File,
            fileUri: String,
            attempt: GgufLoadAttempt,
            tokenCallback: (String) -> Unit
        ): LlamaSession {
            val primaryAbi = Build.SUPPORTED_ABIS.firstOrNull().orEmpty()
            if (primaryAbi.isNotEmpty() && primaryAbi != "arm64-v8a" && primaryAbi != "x86_64") {
                throw IllegalStateException(
                    "Unsupported primary ABI '$primaryAbi' for llama.cpp (requires arm64-v8a or x86_64)."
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

            // Open read-only FD and close it right after LlamaContext constructor returns
            // because native initContextWithFd calls dup(model_fd) and owns its duplicate.
            val nativeCtx = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
                val statSize = runCatching { pfd.statSize }.getOrDefault(-1L)
                if (pfd.fd < 0 || statSize == 0L) {
                    throw IllegalStateException(
                        "Invalid file descriptor for ${file.name} (fd=${pfd.fd}, size=$statSize)."
                    )
                }
                val ctxId = abs(Random.nextInt()).coerceAtLeast(1)
                val params: Map<String, Any> = mapOf(
                    "model" to fileUri,
                    "model_fd" to pfd.fd,
                    "use_mmap" to attempt.useMmap,
                    "use_mlock" to false,
                    "n_ctx" to attempt.nCtx,
                    "embedding" to false,
                    "n_batch" to attempt.nBatch,
                    "n_threads" to attempt.nThreads,
                    "n_gpu_layers" to 0,
                    "vocab_only" to false,
                    "lora" to "",
                    "lora_scaled" to 1.0,
                    "rope_freq_base" to 0.0,
                    "rope_freq_scale" to 0.0,
                    "mmproj_fd" to -1,
                    "image_fds" to emptyList<Int>()
                )
                LlamaContext(ctxId, params)
            }

            if (nativeCtx.context == 0L) {
                runCatching { nativeCtx.release() }
                throw IllegalStateException("llama.cpp initContextWithFd returned null context pointer (0L).")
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

    override fun loadModel(
        file: File,
        settings: InferenceSamplerSettings,
        hardware: DeviceHardwareSnapshot,
        architectureHint: String
    ): Result<Unit> {
        return try {
            if (!file.exists() || !file.isFile) {
                return Result.failure(
                    IllegalStateException("GGUF file does not exist at ${file.absolutePath}.")
                )
            }
            if (!file.canRead()) {
                return Result.failure(
                    IllegalStateException("GGUF file is not readable at ${file.absolutePath}.")
                )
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

            val preLoadLogs = runCatching { nativeLogCapture() }.getOrDefault(emptyList())
            val attemptErrors = mutableListOf<String>()
            var loadedSession: LlamaSession? = null
            var succeededAttempt: GgufLoadAttempt? = null

            for (attempt in attempts) {
                try {
                    val session = sessionFactory.openSession(
                        file = file,
                        fileUri = fileUri,
                        attempt = attempt
                    ) { token ->
                        tokenSink.get()?.invoke(token)
                    }
                    if (session.contextPtr == 0L) {
                        runCatching { session.release() }
                        throw IllegalStateException("llama.cpp returned null native context pointer.")
                    }
                    loadedSession = session
                    succeededAttempt = attempt
                    break
                } catch (t: Throwable) {
                    val reason = formatAttemptError(t)
                    attemptErrors += "n_ctx=${attempt.nCtx}, mmap=${attempt.useMmap}: $reason"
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
                return Result.failure(IllegalStateException(fullMessage))
            }

            activeSession = loadedSession
            activeContextId = loadedSession.contextPtr.hashCode()
            loadedFilePath = file.absolutePath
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
            Result.failure(
                IllegalStateException("llama.cpp load failed: ${t.message ?: t::class.java.simpleName}", t)
            )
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
                return Result.failure(IllegalStateException("Memory pressure critical during agent step."))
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
        const val DEFAULT_MOBILE_CTX = 2048
        const val DEFAULT_MOBILE_BATCH = 256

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
                    nThreads = requestedThreads
                )
                if (allowNoMmap) {
                    candidates += GgufLoadAttempt(
                        nCtx = targetCtx,
                        useMmap = false,
                        nBatch = batch,
                        nThreads = requestedThreads
                    )
                }
            }

            addCtxPair(ctx)
            if (ctx > 2048) addCtxPair(2048)
            if (ctx > 1024) addCtxPair(1024)
            return candidates.distinct()
        }

        internal fun formatAttemptError(t: Throwable): String {
            val primary = t.message?.takeIf { it.isNotBlank() } ?: t::class.java.simpleName
            val causeMsg = t.cause?.message?.takeIf { it.isNotBlank() && it != primary }
            return if (causeMsg != null) "$primary ($causeMsg)" else primary
        }

        internal fun isNonRetryableError(t: Throwable): Boolean {
            val msg = t.message.orEmpty().lowercase()
            return msg.contains("unsupported primary abi") ||
                msg.contains("only 64-bit architectures") ||
                msg.contains("not in gguf format") ||
                msg.contains("not a valid gguf") ||
                msg.contains("unsupported model header") ||
                msg.contains("litertlm header") ||
                msg.contains("unknown model architecture") ||
                msg.contains("invalid model_fd") ||
                msg.contains("missing required parameter")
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
                .takeLast(2)
            return if (chosen.isEmpty()) null else chosen.joinToString(" | ").take(260)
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
                    "80",
                    "--pid=$pid",
                    "RNLlama:V",
                    "RNLLAMA_ANDROID_JNI:V",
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
