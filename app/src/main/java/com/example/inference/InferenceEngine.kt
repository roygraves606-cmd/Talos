package com.example.inference

import com.example.hardware.InferenceBackendCapability
import kotlinx.coroutines.flow.Flow
import java.io.File

/**
 * Unified capabilities exposed by an [InferenceEngine] instance.
 * Allows capability detection prior to loading:
 * - llama.cpp: vision is available if a matching mmproj file exists in the family/directory.
 * - LiteRT-LM: vision is built into the model bundle without mmproj.
 */
data class Capabilities(
    val supportsVision: Boolean,
    val maxContext: Int,
    val backend: InferenceBackendCapability,
    val availableMmprojs: List<File> = emptyList(),
    val supportsGpu: Boolean = false
)

/**
 * Configuration payload passed to [InferenceEngine.load].
 */
data class LoadConfig(
    val modelFile: File,
    val mmprojFile: File? = null,
    val visionEnabled: Boolean = false,
    val contextLength: Int = 2048,
    val threads: Int = 4,
    val useGpu: Boolean = false,
    val speedMode: InferenceSpeedMode = InferenceSpeedMode.BALANCED
)

/**
 * Generation request dispatched to [InferenceEngine.generate].
 * Includes optional multimodal image attachment.
 */
data class ChatRequest(
    val prompt: String,
    val imageFile: File? = null,
    val settings: InferenceSamplerSettings = InferenceSamplerSettings(),
    val history: List<Pair<String, String>> = emptyList()
)

/**
 * Streamed events emitted during multimodal/text inference.
 */
sealed class GenEvent {
    /** Emitted as new partial token text arrives */
    data class Token(val text: String) : GenEvent()

    /** Emitted once vision projection / embedding preparation completes */
    data class ImageEncoded(val encodeMs: Long) : GenEvent()

    /** Emitted upon completion with performance telemetry */
    data class Stats(
        val promptTokPerSec: Double,
        val genTokPerSec: Double,
        val ttftMs: Long,
        val totalTokens: Int,
        val decodeMs: Long = 0L,
        val encodeMs: Long = 0L
    ) : GenEvent()

    /** Emitted if generation fails */
    data class Error(val message: String, val cause: Throwable? = null) : GenEvent()

    /** Emitted at the end of generation with accumulated text */
    data class Done(val fullText: String) : GenEvent()
}

/**
 * Core interface abstracting on-device inference engines (LlamaCppEngine and LiteRtLmEngine).
 * UI and ViewModel communicate exclusively through this interface.
 */
interface InferenceEngine {
    val capabilities: Capabilities
    suspend fun load(config: LoadConfig)
    suspend fun unload()
    fun generate(req: ChatRequest): Flow<GenEvent>
    fun cancel()
}
