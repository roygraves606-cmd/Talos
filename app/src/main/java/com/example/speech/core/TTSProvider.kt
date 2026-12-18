package com.example.speech.core

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow

/**
 * Runtime families that can back a [TTSProvider].
 * Strictly independent of LLM engines (llama.cpp / LiteRT-LM).
 */
enum class TtsRuntimeKind(val label: String) {
    ANDROID_SYSTEM_TTS("Android System TTS"),
    SHERPA_ONNX("Sherpa-ONNX"),
    ONNX_RUNTIME("ONNX Runtime"),
    CUSTOM_NATIVE("Native Adapter"),
    UNKNOWN("Unverified Runtime")
}

/**
 * Explicit capability contract reported by each [TTSProvider].
 * UI and [TTSManager] MUST gate features on these flags rather than assuming uniform support.
 */
data class TtsCapabilities(
    val supportsOfflineSynthesis: Boolean = false,
    val supportsStreaming: Boolean = false,
    val supportsPitch: Boolean = false,
    val supportsSpeechRate: Boolean = true,
    val supportsMultiSpeaker: Boolean = false,
    val supportsNativeEmotion: Boolean = false,
    val supportsFileSynthesis: Boolean = false,
    val supportedLanguages: List<String> = emptyList(),
    val supportedSampleRatesHz: List<Int> = emptyList()
)

/**
 * Concrete voice/speaker entry reported by an initialized provider.
 */
data class TtsVoiceDescriptor(
    val id: String,
    val displayName: String,
    val languageTag: String,
    val accentOrRegion: String? = null,
    val requiresNetwork: Boolean = false,
    val qualityLabel: String? = null
)

/**
 * Initialization config supplied to [TTSProvider.initialize].
 * No LLM types or model references are allowed here.
 */
data class TtsInitConfig(
    val modelDirectoryPath: String? = null,
    val threadCount: Int = 2,
    val defaultLanguageTag: String? = null,
    val preferredVoiceId: String? = null
)

/**
 * Plain-text synthesis request passed to [TTSProvider.generate].
 */
data class TtsSynthesisRequest(
    val utteranceId: String,
    val text: String,
    val voiceId: String? = null,
    val languageTag: String? = null,
    val speechRate: Float = 1.0f,
    val pitch: Float = 1.0f,
    val styleHint: String? = null,
    val chunkIndex: Int = 0,
    val isFinalChunk: Boolean = true
)

/**
 * Explicit lifecycle state of a [TTSProvider].
 */
sealed class TtsProviderState {
    data object Uninitialized : TtsProviderState()
    data object Initializing : TtsProviderState()
    data class Ready(
        val loadedModelLabel: String,
        val offlineReady: Boolean,
        val voiceCount: Int
    ) : TtsProviderState()

    data object Synthesizing : TtsProviderState()
    data class Error(val message: String, val recoverable: Boolean = true) : TtsProviderState()
    data object Released : TtsProviderState()
}

/**
 * Shared contract implemented by every offline/local TTS runtime adapter.
 *
 * Implementations must:
 * - Perform all heavy work off the Android Main thread.
 * - Release native handles and temporary files deterministically in [release].
 * - Never report fake readiness or synthesize mock audio when weights/voices are unavailable.
 */
interface TTSProvider {
    val id: String
    val displayName: String
    val runtimeKind: TtsRuntimeKind
    val isHeavyNativeModel: Boolean
    val capabilities: TtsCapabilities
    val state: StateFlow<TtsProviderState>

    suspend fun initialize(config: TtsInitConfig): Result<Unit>

    /**
     * Synthesizes plain text into one or more [AudioData] PCM chunks.
     * Providers without native streaming emit a single final chunk.
     */
    fun generate(request: TtsSynthesisRequest): Flow<AudioData>

    /**
     * Lists real voices currently available offline (or flags network voices accurately).
     */
    suspend fun getAvailableVoices(): List<TtsVoiceDescriptor>

    /**
     * Immediately interrupts active synthesis without necessarily unloading the model.
     */
    fun stop()

    /**
     * Releases all engine/native resources and temp buffers.
     */
    fun release()
}
