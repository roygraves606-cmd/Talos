package com.example.speech.providers

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import com.example.speech.core.AudioData
import com.example.speech.core.TTSProvider
import com.example.speech.core.TtsCapabilities
import com.example.speech.core.TtsInitConfig
import com.example.speech.core.TtsProviderState
import com.example.speech.core.TtsRuntimeKind
import com.example.speech.core.TtsSynthesisRequest
import com.example.speech.core.TtsVoiceDescriptor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.FloatBuffer
import java.nio.LongBuffer

/**
 * Real CPU-first ONNX Runtime adapter backed by `com.microsoft.onnxruntime:onnxruntime-android`.
 *
 * Strictly truthful behavior:
 * - Actually opens the local `.onnx` file via `OrtSession` on `Dispatchers.IO`.
 * - Inspects real tensor names, sample rate, and speakers from disk config.
 * - Runs real `OrtSession.run()` synthesis when the model exposes a compatible VITS/Piper
 *   input signature (`input`, `input_lengths`, `scales`, optional `sid`) and direct
 *   `phoneme_id_map`.
 * - Never fabricates audio: if a repo requires external `espeak-ng`, BPE G2P, or unsupported
 *   input tensors, reports the exact inspected signature and missing prerequisite clearly.
 */
class OnnxRuntimeTtsProvider(
    override val id: String,
    override val displayName: String,
    private val modelDirectoryPath: String
) : TTSProvider {

    override val runtimeKind: TtsRuntimeKind = TtsRuntimeKind.ONNX_RUNTIME
    override val isHeavyNativeModel: Boolean = true

    private val _state = MutableStateFlow<TtsProviderState>(TtsProviderState.Uninitialized)
    override val state: StateFlow<TtsProviderState> = _state.asStateFlow()

    @Volatile
    private var env: OrtEnvironment? = null

    @Volatile
    private var session: OrtSession? = null

    @Volatile
    private var parsedConfig: ParsedOnnxTtsConfig? = null

    @Volatile
    private var inputNames: Set<String> = emptySet()

    @Volatile
    private var outputNames: Set<String> = emptySet()

    @Volatile
    private var stopRequested: Boolean = false

    @Volatile
    private var dynamicCapabilities: TtsCapabilities = TtsCapabilities(
        supportsOfflineSynthesis = false,
        supportsStreaming = false,
        supportsPitch = false,
        supportsSpeechRate = true,
        supportsMultiSpeaker = false,
        supportsNativeEmotion = false,
        supportsFileSynthesis = false
    )

    override val capabilities: TtsCapabilities
        get() = dynamicCapabilities

    override suspend fun initialize(config: TtsInitConfig): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            releaseInternal()
            _state.value = TtsProviderState.Initializing

            val dirPath = config.modelDirectoryPath ?: modelDirectoryPath
            val dir = File(dirPath)
            if (!dir.isDirectory) {
                error("Model directory does not exist: $dirPath")
            }

            val parsed = OnnxModelConfigParser.parseDirectory(dir)
            val onnxPath = parsed.onnxModelFilePath
                ?: error("No .onnx model weights found inside ${dir.name}.")

            val ortEnv = OrtEnvironment.getEnvironment()
            runCatching { ortEnv.setTelemetry(false) }
            val opts = OrtSession.SessionOptions().apply {
                setIntraOpNumThreads(config.threadCount.coerceIn(1, 6))
                setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
            }
            val ortSession = try {
                ortEnv.createSession(onnxPath, opts)
            } finally {
                opts.close()
            }

            val inputs = ortSession.inputNames
            val outputs = ortSession.outputNames

            env = ortEnv
            session = ortSession
            parsedConfig = parsed
            inputNames = inputs
            outputNames = outputs

            val hasVitsSignature = inputs.contains("input") &&
                inputs.contains("input_lengths") &&
                inputs.contains("scales")
            val canSynthesizeLocally = hasVitsSignature &&
                parsed.supportsDirectCharPhonemes &&
                parsed.sampleRateHz != null

            val supportsMultiSpeaker = inputs.contains("sid") || parsed.speakers.size > 1
            dynamicCapabilities = TtsCapabilities(
                supportsOfflineSynthesis = canSynthesizeLocally,
                supportsStreaming = false,
                supportsPitch = false,
                supportsSpeechRate = hasVitsSignature,
                supportsMultiSpeaker = supportsMultiSpeaker,
                supportsNativeEmotion = false,
                supportsFileSynthesis = false,
                supportedLanguages = listOfNotNull(parsed.languageTag),
                supportedSampleRatesHz = listOfNotNull(parsed.sampleRateHz)
            )

            if (canSynthesizeLocally) {
                _state.value = TtsProviderState.Ready(
                    loadedModelLabel = displayName,
                    offlineReady = true,
                    voiceCount = parsed.speakers.size.coerceAtLeast(1)
                )
            } else {
                val reason = buildUnsupportedReason(inputs, outputs, parsed)
                _state.value = TtsProviderState.Error(reason, recoverable = false)
                error(reason)
            }
        }.onFailure { err ->
            if (err !is CancellationException) {
                val msg = err.message ?: "Failed to load ONNX TTS session."
                if (_state.value !is TtsProviderState.Error) {
                    _state.value = TtsProviderState.Error(msg, recoverable = true)
                }
            }
        }
    }

    override fun generate(request: TtsSynthesisRequest): Flow<AudioData> = flow<AudioData> {
        stopRequested = false
        val ortEnv = env ?: error("ONNX Runtime environment is not initialized.")
        val ortSession = session ?: error("ONNX TTS session is not loaded.")
        val cfg = parsedConfig ?: error("ONNX model config is not loaded.")
        val sampleRate = cfg.sampleRateHz ?: error("Model config does not specify sample_rate.")

        if (!cfg.supportsDirectCharPhonemes) {
            error(buildUnsupportedReason(inputNames, outputNames, cfg))
        }

        val tokenIds = OnnxModelConfigParser.encodeTextToIds(request.text, cfg.phonemeIdMap)
            ?: error("Could not map input text to model phoneme_id_map tokens.")

        _state.value = TtsProviderState.Synthesizing
        val tensorsToClose = mutableListOf<OnnxTensor>()
        try {
            if (stopRequested) return@flow
            val inputMap = mutableMapOf<String, OnnxTensor>()

            val inputTensor = OnnxTensor.createTensor(
                ortEnv,
                LongBuffer.wrap(tokenIds),
                longArrayOf(1L, tokenIds.size.toLong())
            )
            tensorsToClose.add(inputTensor)
            inputMap["input"] = inputTensor

            val lengthTensor = OnnxTensor.createTensor(
                ortEnv,
                LongBuffer.wrap(longArrayOf(tokenIds.size.toLong())),
                longArrayOf(1L)
            )
            tensorsToClose.add(lengthTensor)
            inputMap["input_lengths"] = lengthTensor

            val effectiveLengthScale = cfg.lengthScale / request.speechRate.coerceIn(0.5f, 2.0f)
            val scalesTensor = OnnxTensor.createTensor(
                ortEnv,
                FloatBuffer.wrap(floatArrayOf(cfg.noiseScale, effectiveLengthScale, cfg.noiseW)),
                longArrayOf(3L)
            )
            tensorsToClose.add(scalesTensor)
            inputMap["scales"] = scalesTensor

            if (inputNames.contains("sid")) {
                val sid = request.voiceId?.toLongOrNull() ?: 0L
                val sidTensor = OnnxTensor.createTensor(
                    ortEnv,
                    LongBuffer.wrap(longArrayOf(sid)),
                    longArrayOf(1L)
                )
                tensorsToClose.add(sidTensor)
                inputMap["sid"] = sidTensor
            }

            if (stopRequested) return@flow
            ortSession.run(inputMap).use { results ->
                val rawOutput = results.get(0)?.value
                    ?: error("ONNX session returned no output tensor.")
                val floatSamples = flattenFloatOutput(rawOutput)
                    ?: error("Unsupported ONNX output tensor type: ${rawOutput::class.java.simpleName}")
                if (!stopRequested) {
                    emit(
                        AudioData.fromFloatSamples(
                            samples = floatSamples,
                            sampleRateHz = sampleRate,
                            channelCount = 1,
                            chunkIndex = request.chunkIndex,
                            isFinalChunk = request.isFinalChunk
                        )
                    )
                }
            }
            _state.value = TtsProviderState.Ready(
                loadedModelLabel = displayName,
                offlineReady = true,
                voiceCount = cfg.speakers.size.coerceAtLeast(1)
            )
        } catch (ce: CancellationException) {
            throw ce
        } finally {
            tensorsToClose.forEach { tensor -> runCatching<Unit> { tensor.close() } }
        }
    }.flowOn(Dispatchers.IO)

    override suspend fun getAvailableVoices(): List<TtsVoiceDescriptor> = withContext(Dispatchers.IO) {
        val cfg = parsedConfig ?: OnnxModelConfigParser.parseDirectory(File(modelDirectoryPath))
        if (cfg.speakers.isNotEmpty()) {
            cfg.speakers
        } else if (cfg.onnxModelFilePath != null) {
            listOf(
                TtsVoiceDescriptor(
                    id = "0",
                    displayName = "$displayName (Default)",
                    languageTag = cfg.languageTag ?: "und",
                    requiresNetwork = false,
                    qualityLabel = cfg.sampleRateHz?.let { "${it / 1000} kHz" }
                )
            )
        } else {
            emptyList()
        }
    }

    override fun stop() {
        stopRequested = true
    }

    override fun release() {
        releaseInternal()
        _state.value = TtsProviderState.Released
    }

    private fun releaseInternal() {
        stopRequested = true
        runCatching { session?.close() }
        session = null
        env = null
        parsedConfig = null
        inputNames = emptySet()
        outputNames = emptySet()
    }

    private fun buildUnsupportedReason(
        inputs: Set<String>,
        outputs: Set<String>,
        cfg: ParsedOnnxTtsConfig
    ): String {
        val missing = mutableListOf<String>()
        if (!inputs.contains("input") || !inputs.contains("input_lengths") || !inputs.contains("scales")) {
            missing.add("expected VITS tensors [input, input_lengths, scales]")
        }
        if (cfg.sampleRateHz == null) {
            missing.add("sample_rate missing from config JSON")
        }
        if (!cfg.hasPhonemeIdMap) {
            missing.add("phoneme_id_map missing from config JSON")
        } else if (!cfg.phonemeType.isNullOrBlank() && !cfg.phonemeType.equals("text", ignoreCase = true)) {
            missing.add("phoneme_type='${cfg.phonemeType}' requires an external G2P/espeak-ng phonemizer")
        }
        return "ONNX session loaded (inputs=${inputs.joinToString()}, outputs=${outputs.joinToString()}), " +
            "but offline synthesis cannot run yet: ${missing.joinToString("; ")}."
    }

    private fun flattenFloatOutput(value: Any): FloatArray? {
        return when (value) {
            is FloatArray -> value
            is Array<*> -> {
                val collected = ArrayList<Float>()
                fun walk(node: Any?) {
                    when (node) {
                        is FloatArray -> for (v in node) collected.add(v)
                        is Array<*> -> for (child in node) walk(child)
                    }
                }
                walk(value)
                if (collected.isEmpty()) null else collected.toFloatArray()
            }
            else -> null
        }
    }
}
