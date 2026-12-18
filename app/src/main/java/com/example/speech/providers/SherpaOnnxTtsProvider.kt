package com.example.speech.providers

import com.example.speech.core.AudioData
import com.example.speech.core.TTSProvider
import com.example.speech.core.TtsCapabilities
import com.example.speech.core.TtsInitConfig
import com.example.speech.core.TtsProviderState
import com.example.speech.core.TtsRuntimeKind
import com.example.speech.core.TtsSynthesisRequest
import com.example.speech.core.TtsVoiceDescriptor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Honest Sherpa-ONNX adapter that inspects runtime availability and required local pack files
 * (`*.onnx` + `tokens.txt` + optional `voices.bin`).
 *
 * Note: `sherpa-onnx` is distributed via GitHub release AAR / JitPack rather than Maven Central,
 * so this adapter never fabricates readiness or audio when the native `com.k2fsa.sherpa.onnx.OfflineTts`
 * AAR is not bundled in the build.
 */
class SherpaOnnxTtsProvider(
    override val id: String,
    override val displayName: String,
    private val modelDirectoryPath: String,
    private val nativeClassChecker: () -> Boolean = { isSherpaOnnxLinked() }
) : TTSProvider {

    override val runtimeKind: TtsRuntimeKind = TtsRuntimeKind.SHERPA_ONNX
    override val isHeavyNativeModel: Boolean = true

    private val _state = MutableStateFlow<TtsProviderState>(TtsProviderState.Uninitialized)
    override val state: StateFlow<TtsProviderState> = _state.asStateFlow()

    override val capabilities: TtsCapabilities = TtsCapabilities(
        supportsOfflineSynthesis = false,
        supportsStreaming = false,
        supportsPitch = false,
        supportsSpeechRate = true,
        supportsMultiSpeaker = false,
        supportsNativeEmotion = false,
        supportsFileSynthesis = false
    )

    override suspend fun initialize(config: TtsInitConfig): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            _state.value = TtsProviderState.Initializing
            val dir = File(config.modelDirectoryPath ?: modelDirectoryPath)
            val missingFiles = inspectRequiredFiles(dir)
            val isLinked = nativeClassChecker()

            if (!isLinked) {
                val msg = buildString {
                    append("Sherpa-ONNX native AAR (com.k2fsa.sherpa.onnx.OfflineTts) is not bundled in this build (not published on Maven Central).")
                    if (missingFiles.isNotEmpty()) {
                        append(" Also missing required pack file(s): ${missingFiles.joinToString()}.")
                    }
                }
                _state.value = TtsProviderState.Error(msg, recoverable = false)
                error(msg)
            }
            if (missingFiles.isNotEmpty()) {
                val msg = "Missing required Sherpa-ONNX file(s): ${missingFiles.joinToString()}."
                _state.value = TtsProviderState.Error(msg, recoverable = true)
                error(msg)
            }

            val msg = "Sherpa-ONNX AAR detected, but native model bridge binding is pending verification."
            _state.value = TtsProviderState.Error(msg, recoverable = false)
            error(msg)
        }
    }

    override fun generate(request: TtsSynthesisRequest): Flow<AudioData> = flow {
        error("Sherpa-ONNX runtime AAR is not bundled in this build. Use Android Voices or a compatible ONNX Runtime model.")
    }

    override suspend fun getAvailableVoices(): List<TtsVoiceDescriptor> = withContext(Dispatchers.IO) {
        OnnxModelConfigParser.parseDirectory(File(modelDirectoryPath)).speakers
    }

    override fun stop() {
        // No active native Sherpa-ONNX handle held
    }

    override fun release() {
        _state.value = TtsProviderState.Released
    }

    companion object {
        fun isSherpaOnnxLinked(): Boolean = runCatching {
            Class.forName("com.k2fsa.sherpa.onnx.OfflineTts")
            true
        }.getOrDefault(false)

        fun inspectRequiredFiles(modelDir: File): List<String> {
            if (!modelDir.isDirectory) return listOf("model directory")
            val files = modelDir.walkTopDown().filter { it.isFile }.toList()
            val missing = mutableListOf<String>()
            if (files.none { it.name.endsWith(".onnx", ignoreCase = true) }) {
                missing.add("*.onnx weights")
            }
            if (files.none { it.name.equals("tokens.txt", ignoreCase = true) }) {
                missing.add("tokens.txt")
            }
            return missing
        }
    }
}
