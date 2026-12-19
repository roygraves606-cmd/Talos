package com.example.speech.providers

import ai.onnxruntime.OnnxJavaType
import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import ai.onnxruntime.TensorInfo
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
import java.nio.IntBuffer
import java.nio.LongBuffer
import java.util.Random

/**
 * Real CPU-first ONNX Runtime adapter backed by `com.microsoft.onnxruntime:onnxruntime-android`.
 *
 * Supports two verified offline ONNX TTS architectures:
 * 1. Piper / VITS single-graph ONNX (`input`, `input_lengths`, `scales`, optional `sid` + `phoneme_id_map`).
 * 2. Supertonic flow-matching 4-stage ONNX (`duration_predictor.onnx`, `text_encoder.onnx`,
 *    `vector_estimator.onnx`, `vocoder.onnx` + `tts.json` + `unicode_indexer.json` + `voice_styles/<voice>.json`).
 *
 * Never fabricates audio: if required weights, config JSON, or tokenizers are missing, fails loudly
 * with the exact inspected ONNX tensor signature and missing file reason.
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

    // Single-graph VITS/Piper session
    @Volatile
    private var session: OrtSession? = null

    // Supertonic 4-stage sessions & metadata
    @Volatile
    private var dpSession: OrtSession? = null

    @Volatile
    private var textEncSession: OrtSession? = null

    @Volatile
    private var vecEstSession: OrtSession? = null

    @Volatile
    private var vocoderSession: OrtSession? = null

    @Volatile
    private var supertonicIndexer: Map<Int, Long> = emptyMap()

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
            if (parsed.isIncompleteSupertonicPack) {
                val missing = buildList {
                    if (parsed.configFilePath == null) add("tts.json")
                    if (parsed.voiceFiles.isEmpty()) add("voice_styles/*.json")
                    add("unicode_indexer.json")
                }.distinct().joinToString(", ")
                val reason = "Supertonic ONNX pack is missing required JSON metadata ($missing). Tap Load / Activate online once to download missing metadata files."
                _state.value = TtsProviderState.Error(reason, recoverable = true)
                error(reason)
            }

            val supCfg = parsed.supertonic
            if (supCfg != null) {
                initializeSupertonic(dir, parsed, supCfg, config.threadCount)
                return@runCatching
            }

            val onnxPath = parsed.onnxModelFilePath
                ?: error("No .onnx model weights found inside ${dir.name}.")

            val ortEnv = OrtEnvironment.getEnvironment()
            runCatching { ortEnv.setTelemetry(false) }
            val ortSession = createOrtSession(ortEnv, onnxPath, config.threadCount)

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

    private fun initializeSupertonic(
        dir: File,
        parsed: ParsedOnnxTtsConfig,
        supCfg: ParsedSupertonicConfig,
        threadCount: Int
    ) {
        val indexer = OnnxModelConfigParser.loadSupertonicUnicodeIndexer(File(supCfg.unicodeIndexerPath))
        if (indexer.isEmpty()) {
            error("unicode_indexer.json in ${dir.name} is empty or invalid.")
        }
        val ortEnv = OrtEnvironment.getEnvironment()
        runCatching { ortEnv.setTelemetry(false) }

        val threads = threadCount.coerceIn(1, 6)
        val dp = createOrtSession(ortEnv, supCfg.durationPredictorPath, threads)
        val textEnc = try {
            createOrtSession(ortEnv, supCfg.textEncoderPath, threads)
        } catch (t: Throwable) {
            runCatching { dp.close() }
            throw t
        }
        val vecEst = try {
            createOrtSession(ortEnv, supCfg.vectorEstimatorPath, threads)
        } catch (t: Throwable) {
            runCatching { dp.close() }
            runCatching { textEnc.close() }
            throw t
        }
        val vocoder = try {
            createOrtSession(ortEnv, supCfg.vocoderPath, threads)
        } catch (t: Throwable) {
            runCatching { dp.close() }
            runCatching { textEnc.close() }
            runCatching { vecEst.close() }
            throw t
        }

        env = ortEnv
        dpSession = dp
        textEncSession = textEnc
        vecEstSession = vecEst
        vocoderSession = vocoder
        supertonicIndexer = indexer
        parsedConfig = parsed
        inputNames = vecEst.inputNames
        outputNames = vocoder.outputNames

        dynamicCapabilities = TtsCapabilities(
            supportsOfflineSynthesis = true,
            supportsStreaming = false,
            supportsPitch = false,
            supportsSpeechRate = true,
            supportsMultiSpeaker = supCfg.voiceStyleFiles.size > 1,
            supportsNativeEmotion = false,
            supportsFileSynthesis = false,
            supportedLanguages = listOf("en", "ko", "es", "pt", "fr"),
            supportedSampleRatesHz = listOf(supCfg.sampleRateHz)
        )

        _state.value = TtsProviderState.Ready(
            loadedModelLabel = displayName,
            offlineReady = true,
            voiceCount = parsed.speakers.size.coerceAtLeast(1)
        )
    }

    private fun createOrtSession(ortEnv: OrtEnvironment, modelPath: String, threadCount: Int): OrtSession {
        val opts = OrtSession.SessionOptions().apply {
            setIntraOpNumThreads(threadCount.coerceIn(1, 6))
            setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
        }
        return try {
            ortEnv.createSession(modelPath, opts)
        } finally {
            opts.close()
        }
    }

    override fun generate(request: TtsSynthesisRequest): Flow<AudioData> = flow<AudioData> {
        stopRequested = false
        val ortEnv = env ?: error("ONNX Runtime environment is not initialized.")
        val cfg = parsedConfig ?: error("ONNX model config is not loaded.")
        val supCfg = cfg.supertonic
        if (supCfg != null) {
            val audio = generateSupertonic(ortEnv, cfg, supCfg, request)
            if (audio != null && !stopRequested) {
                emit(audio)
            }
            return@flow
        }

        val ortSession = session ?: error("ONNX TTS session is not loaded.")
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

    private fun generateSupertonic(
        ortEnv: OrtEnvironment,
        cfg: ParsedOnnxTtsConfig,
        supCfg: ParsedSupertonicConfig,
        request: TtsSynthesisRequest
    ): AudioData? {
        val dp = dpSession ?: error("Supertonic duration_predictor session is not loaded.")
        val textEnc = textEncSession ?: error("Supertonic text_encoder session is not loaded.")
        val vecEst = vecEstSession ?: error("Supertonic vector_estimator session is not loaded.")
        val vocoder = vocoderSession ?: error("Supertonic vocoder session is not loaded.")
        val indexer = supertonicIndexer
        if (indexer.isEmpty()) error("Supertonic unicode_indexer is empty.")

        val voiceFile = supCfg.voiceStyleFiles.firstOrNull {
            !request.voiceId.isNullOrBlank() &&
                it.nameWithoutExtension.equals(request.voiceId, ignoreCase = true)
        } ?: supCfg.voiceStyleFiles.firstOrNull()
            ?: error("No Supertonic voice style JSON files found.")

        val (styleTtl, styleDp) = OnnxModelConfigParser.loadSupertonicVoiceStyle(voiceFile)
        val textIds = OnnxModelConfigParser.encodeSupertonicText(
            text = request.text,
            indexer = indexer,
            languageTag = request.languageTag ?: "en"
        )
        val textLen = textIds.size
        val textMask = FloatArray(textLen) { 1.0f }

        _state.value = TtsProviderState.Synthesizing
        val persistentTensors = mutableListOf<OnnxTensor>()
        try {
            if (stopRequested) return null

            val textIdsTensor = createTypedLongTensor(
                ortEnv = ortEnv,
                tensorInfo = dp.inputInfo["text_ids"]?.info as? TensorInfo,
                data = textIds,
                shape = longArrayOf(1L, textLen.toLong())
            ).also { persistentTensors.add(it) }

            val textMaskTensor = createTypedMaskTensor(
                ortEnv = ortEnv,
                tensorInfo = dp.inputInfo["text_mask"]?.info as? TensorInfo,
                mask = textMask,
                shape = longArrayOf(1L, 1L, textLen.toLong())
            ).also { persistentTensors.add(it) }

            val styleDpTensor = OnnxTensor.createTensor(
                ortEnv,
                FloatBuffer.wrap(styleDp.data),
                styleDp.dims
            ).also { persistentTensors.add(it) }

            val styleTtlTensor = OnnxTensor.createTensor(
                ortEnv,
                FloatBuffer.wrap(styleTtl.data),
                styleTtl.dims
            ).also { persistentTensors.add(it) }

            // Stage 1: Duration prediction
            val rawDurationSec = dp.run(
                mapOf(
                    "text_ids" to textIdsTensor,
                    "style_dp" to styleDpTensor,
                    "text_mask" to textMaskTensor
                )
            ).use { res ->
                val flat = res.get(0)?.value?.let { flattenFloatOutput(it) }
                (flat?.firstOrNull() ?: 1.0f).coerceIn(0.15f, 30.0f)
            }
            if (stopRequested) return null

            val speed = request.speechRate.coerceIn(0.6f, 1.8f)
            val adjustedDuration = (rawDurationSec / speed).coerceIn(0.15f, 30.0f)
            val chunkSize = supCfg.chunkSize.coerceAtLeast(1)
            val wavLen = (adjustedDuration * supCfg.sampleRateHz).toInt().coerceAtLeast(chunkSize)
            val latentLen = ((wavLen + chunkSize - 1) / chunkSize).coerceAtLeast(1)

            // Stage 2: Text encoding -> text_emb
            val (textEmbData, textEmbShape) = textEnc.run(
                mapOf(
                    "text_ids" to textIdsTensor,
                    "style_ttl" to styleTtlTensor,
                    "text_mask" to textMaskTensor
                )
            ).use { res ->
                val outVal = res.get(0)
                if (outVal is OnnxTensor) {
                    val buf = outVal.floatBuffer
                    val arr = FloatArray(buf.remaining())
                    buf.get(arr)
                    arr to outVal.info.shape
                } else {
                    val raw = outVal?.value ?: error("Supertonic text_encoder produced null output.")
                    val flat = flattenFloatOutput(raw) ?: error("Unsupported text_encoder output.")
                    val shape = inferShape(raw)
                    flat to shape
                }
            }
            if (stopRequested) return null

            val textEmbTensor = OnnxTensor.createTensor(
                ortEnv,
                FloatBuffer.wrap(textEmbData),
                textEmbShape
            ).also { persistentTensors.add(it) }

            val latentMask = FloatArray(latentLen) { 1.0f }
            val latentMaskTensor = createTypedMaskTensor(
                ortEnv = ortEnv,
                tensorInfo = vecEst.inputInfo["latent_mask"]?.info as? TensorInfo,
                mask = latentMask,
                shape = longArrayOf(1L, 1L, latentLen.toLong())
            ).also { persistentTensors.add(it) }

            // Stage 3: Iterative flow-matching denoising via vector_estimator
            val vecLatentInfo = vecEst.inputInfo["noisy_latent"]?.info as? TensorInfo
            val latentChannels = vecLatentInfo?.shape?.getOrNull(1)?.toInt()?.takeIf { it > 0 }
                ?: (supCfg.latentDim * supCfg.chunkCompressFactor)
            val latentShape = longArrayOf(1L, latentChannels.toLong(), latentLen.toLong())

            val rng = Random(42L)
            var currentLatent = FloatArray(latentChannels * latentLen) {
                rng.nextGaussian().toFloat()
            }

            val totalSteps = DEFAULT_SUPERTONIC_STEPS
            val totalStepTensor = createTypedScalarStepTensor(
                ortEnv = ortEnv,
                tensorInfo = vecEst.inputInfo["total_step"]?.info as? TensorInfo,
                stepValue = totalSteps
            ).also { persistentTensors.add(it) }

            val vecTextMaskTensor = if (tensorsCompatible(dp.inputInfo["text_mask"]?.info as? TensorInfo, vecEst.inputInfo["text_mask"]?.info as? TensorInfo)) {
                textMaskTensor
            } else {
                createTypedMaskTensor(
                    ortEnv = ortEnv,
                    tensorInfo = vecEst.inputInfo["text_mask"]?.info as? TensorInfo,
                    mask = textMask,
                    shape = longArrayOf(1L, 1L, textLen.toLong())
                ).also { persistentTensors.add(it) }
            }

            for (step in 0 until totalSteps) {
                if (stopRequested) return null
                val stepTensors = mutableListOf<OnnxTensor>()
                try {
                    val noisyTensor = OnnxTensor.createTensor(
                        ortEnv,
                        FloatBuffer.wrap(currentLatent),
                        latentShape
                    ).also { stepTensors.add(it) }

                    val currentStepTensor = createTypedScalarStepTensor(
                        ortEnv = ortEnv,
                        tensorInfo = vecEst.inputInfo["current_step"]?.info as? TensorInfo,
                        stepValue = step
                    ).also { stepTensors.add(it) }

                    val vecInputs = mapOf(
                        "noisy_latent" to noisyTensor,
                        "text_emb" to textEmbTensor,
                        "style_ttl" to styleTtlTensor,
                        "latent_mask" to latentMaskTensor,
                        "text_mask" to vecTextMaskTensor,
                        "current_step" to currentStepTensor,
                        "total_step" to totalStepTensor
                    )
                    vecEst.run(vecInputs).use { stepRes ->
                        val nextOut = stepRes.get(0)
                        val nextFlat = if (nextOut is OnnxTensor) {
                            val buf = nextOut.floatBuffer
                            FloatArray(buf.remaining()).also { buf.get(it) }
                        } else {
                            nextOut?.value?.let { flattenFloatOutput(it) }
                        } ?: error("Supertonic vector_estimator returned empty denoised_latent.")
                        currentLatent = nextFlat
                    }
                } finally {
                    stepTensors.forEach { t -> runCatching<Unit> { t.close() } }
                }
            }

            if (stopRequested) return null

            // Stage 4: Vocoder synthesis
            val vocoderInputName = vocoder.inputNames.firstOrNull() ?: "latent"
            val finalLatentTensor = OnnxTensor.createTensor(
                ortEnv,
                FloatBuffer.wrap(currentLatent),
                latentShape
            ).also { persistentTensors.add(it) }

            val pcmSamples = vocoder.run(mapOf(vocoderInputName to finalLatentTensor)).use { vocRes ->
                val rawOut = vocRes.get(0)?.value ?: error("Supertonic vocoder returned null output.")
                flattenFloatOutput(rawOut) ?: error("Unsupported Supertonic vocoder output tensor.")
            }

            val trimmedCount = wavLen.coerceIn(1, pcmSamples.size)
            val clippedSamples = FloatArray(trimmedCount) { idx ->
                pcmSamples[idx].coerceIn(-1.0f, 1.0f)
            }

            _state.value = TtsProviderState.Ready(
                loadedModelLabel = displayName,
                offlineReady = true,
                voiceCount = cfg.speakers.size.coerceAtLeast(1)
            )
            return AudioData.fromFloatSamples(
                samples = clippedSamples,
                sampleRateHz = supCfg.sampleRateHz,
                channelCount = 1,
                chunkIndex = request.chunkIndex,
                isFinalChunk = request.isFinalChunk
            )
        } catch (ce: CancellationException) {
            throw ce
        } finally {
            persistentTensors.forEach { tensor -> runCatching<Unit> { tensor.close() } }
        }
    }

    private fun createTypedLongTensor(
        ortEnv: OrtEnvironment,
        tensorInfo: TensorInfo?,
        data: LongArray,
        shape: LongArray
    ): OnnxTensor {
        return if (tensorInfo?.type == OnnxJavaType.INT32) {
            val ints = IntArray(data.size) { data[it].toInt() }
            OnnxTensor.createTensor(ortEnv, IntBuffer.wrap(ints), shape)
        } else {
            OnnxTensor.createTensor(ortEnv, LongBuffer.wrap(data), shape)
        }
    }

    private fun createTypedMaskTensor(
        ortEnv: OrtEnvironment,
        tensorInfo: TensorInfo?,
        mask: FloatArray,
        shape: LongArray
    ): OnnxTensor {
        return when (tensorInfo?.type) {
            OnnxJavaType.INT64 -> OnnxTensor.createTensor(
                ortEnv,
                LongBuffer.wrap(LongArray(mask.size) { mask[it].toLong() }),
                shape
            )
            OnnxJavaType.INT32 -> OnnxTensor.createTensor(
                ortEnv,
                IntBuffer.wrap(IntArray(mask.size) { mask[it].toInt() }),
                shape
            )
            else -> OnnxTensor.createTensor(ortEnv, FloatBuffer.wrap(mask), shape)
        }
    }

    private fun createTypedScalarStepTensor(
        ortEnv: OrtEnvironment,
        tensorInfo: TensorInfo?,
        stepValue: Int
    ): OnnxTensor {
        val rawShape = tensorInfo?.shape
        val shape = when {
            rawShape == null -> longArrayOf(1L)
            rawShape.isEmpty() -> longArrayOf()
            else -> LongArray(rawShape.size) { idx -> rawShape[idx].takeIf { it > 0L } ?: 1L }
        }
        return when (tensorInfo?.type) {
            OnnxJavaType.INT64 -> OnnxTensor.createTensor(ortEnv, LongBuffer.wrap(longArrayOf(stepValue.toLong())), shape)
            OnnxJavaType.INT32 -> OnnxTensor.createTensor(ortEnv, IntBuffer.wrap(intArrayOf(stepValue)), shape)
            else -> OnnxTensor.createTensor(ortEnv, FloatBuffer.wrap(floatArrayOf(stepValue.toFloat())), shape)
        }
    }

    private fun tensorsCompatible(a: TensorInfo?, b: TensorInfo?): Boolean {
        return (a?.type ?: OnnxJavaType.FLOAT) == (b?.type ?: OnnxJavaType.FLOAT)
    }

    private fun inferShape(value: Any): LongArray {
        val dims = mutableListOf<Long>()
        var curr: Any? = value
        while (curr is Array<*>) {
            dims.add(curr.size.toLong())
            curr = curr.firstOrNull()
        }
        if (curr is FloatArray) {
            dims.add(curr.size.toLong())
        }
        return dims.toLongArray()
    }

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
        runCatching { dpSession?.close() }
        runCatching { textEncSession?.close() }
        runCatching { vecEstSession?.close() }
        runCatching { vocoderSession?.close() }
        session = null
        dpSession = null
        textEncSession = null
        vecEstSession = null
        vocoderSession = null
        supertonicIndexer = emptyMap()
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

    companion object {
        private const val DEFAULT_SUPERTONIC_STEPS = 5
    }
}
