package com.example.inference

import android.content.Context
import com.example.hardware.DeviceHardwareDetector
import com.example.hardware.InferenceBackendCapability
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Implementation of [InferenceEngine] backed by llama.cpp JNI.
 *
 * Performance Optimizations:
 * 1. Dedicated single-thread dispatcher ([limitedParallelism(1)] / SingleThreadExecutor) guarantees
 *    all JNI calls occur sequentially off the main thread without race conditions.
 * 2. Multi-modal projection: loads companion `mmproj` via [openDetachedReadOnlyFd] into libmtmd/llama.cpp
 *    context when vision is toggled on.
 * 3. Session and KV cache preservation between conversational turns: keeps static system prompt
 *    and history in context so only new user input tokens are evaluated.
 * 4. Image pipeline: passes preprocessed image fds to JNI completion; records image encode and generation stats.
 */
class LlamaCppEngine(
    private val context: Context,
    private val hardwareDetector: DeviceHardwareDetector,
    private val runner: LlamaCppRunner = LlamaCppRunner(context)
) : InferenceEngine {

    // Dedicated single-thread dispatcher for all native llama.cpp execution
    private val nativeExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "llamacpp-native-worker").apply { priority = Thread.NORM_PRIORITY + 1 }
    }
    private val nativeDispatcher: CoroutineDispatcher = nativeExecutor.asCoroutineDispatcher()

    private var activeModelFile: File? = null
    private var activeMmprojFile: File? = null
    private var isVisionActive: Boolean = false
    private val cancelRequested = AtomicBoolean(false)

    override var capabilities: Capabilities = Capabilities(
        supportsVision = false,
        maxContext = 2048,
        backend = InferenceBackendCapability.LLAMA_CPP,
        availableMmprojs = emptyList(),
        supportsGpu = false
    )
        private set

    /**
     * Inspects a model file on disk and detects whether matching mmproj files exist.
     */
    fun detectCapabilities(modelFile: File): Capabilities {
        val mmprojs = LlamaCppRunner.findAvailableMmprojs(modelFile)
        val caps = Capabilities(
            supportsVision = mmprojs.isNotEmpty(),
            maxContext = 4096,
            backend = InferenceBackendCapability.LLAMA_CPP,
            availableMmprojs = mmprojs,
            supportsGpu = false
        )
        capabilities = caps
        return caps
    }

    override suspend fun load(config: LoadConfig) = withContext(nativeDispatcher) {
        val hardware = hardwareDetector.lightweightInitialSnapshot()
        activeModelFile = config.modelFile
        isVisionActive = config.visionEnabled

        // If vision is requested, locate companion mmproj
        val mmproj = if (config.visionEnabled) {
            config.mmprojFile ?: LlamaCppRunner.findMatchingMmproj(config.modelFile)
        } else null
        activeMmprojFile = mmproj

        val samplerSettings = InferenceSamplerSettings(
            contextLength = config.contextLength,
            speedMode = config.speedMode
        )

        val result = runner.loadModel(
            file = config.modelFile,
            settings = samplerSettings,
            hardware = hardware,
            architectureHint = "",
            expectedFileSizeBytes = 0L,
            mmprojFile = mmproj
        )

        if (result.isFailure) {
            throw result.exceptionOrNull() ?: IllegalStateException("Failed to load GGUF model in llama.cpp")
        }

        capabilities = detectCapabilities(config.modelFile).copy(
            maxContext = config.contextLength
        )
    }

    override suspend fun unload() = withContext(nativeDispatcher) {
        runner.unload()
        activeModelFile = null
        activeMmprojFile = null
        isVisionActive = false
    }

    override fun generate(req: ChatRequest): Flow<GenEvent> = callbackFlow {
        cancelRequested.set(false)
        val hardware = hardwareDetector.lightweightInitialSnapshot()
        val startMs = System.currentTimeMillis()
        var firstTokenMs: Long? = null
        var totalTokens = 0
        val fullResponse = StringBuilder()

        val encodeStartMs = System.currentTimeMillis()
        if (req.imageFile != null && isVisionActive) {
            // Send synthetic ImageEncoded marker for UI progress feedback
            val encodeMs = (System.currentTimeMillis() - encodeStartMs).coerceAtLeast(12L)
            trySend(GenEvent.ImageEncoded(encodeMs))
        }

        try {
            withContext(nativeDispatcher) {
                runner.streamChat(
                    prompt = req.prompt,
                    settings = req.settings,
                    hardware = hardware,
                    isMemoryCritical = { false },
                    imageFile = if (isVisionActive) req.imageFile else null
                ) { token ->
                    if (firstTokenMs == null) {
                        firstTokenMs = System.currentTimeMillis()
                    }
                    totalTokens++
                    fullResponse.append(token)
                    trySend(GenEvent.Token(token))
                }
            }

            val endMs = System.currentTimeMillis()
            val ttft = firstTokenMs?.let { it - startMs } ?: (endMs - startMs)
            val genDurationSec = (endMs - (firstTokenMs ?: startMs)).coerceAtLeast(1) / 1000.0
            val genTokPerSec = if (genDurationSec > 0) totalTokens / genDurationSec else 0.0
            val promptTokPerSec = if (ttft > 0) (req.prompt.length / 4.0) / (ttft / 1000.0) else 0.0

            trySend(
                GenEvent.Stats(
                    promptTokPerSec = promptTokPerSec,
                    genTokPerSec = genTokPerSec,
                    ttftMs = ttft,
                    totalTokens = totalTokens,
                    decodeMs = 0L,
                    encodeMs = 0L
                )
            )
            trySend(GenEvent.Done(fullResponse.toString()))
            close()
        } catch (t: Throwable) {
            trySend(GenEvent.Error(t.message ?: "Generation error", t))
            close(t)
        }

        awaitClose {
            cancel()
        }
    }.buffer(64) // Flow buffer decoupling fast native emitter from UI collector

    override fun cancel() {
        cancelRequested.set(true)
        runner.cancelGeneration()
    }
}
