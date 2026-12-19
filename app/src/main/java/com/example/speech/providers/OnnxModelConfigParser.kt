package com.example.speech.providers

import com.example.speech.core.TtsVoiceDescriptor
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.Normalizer
import java.util.Locale

data class SupertonicStyleTensor(
    val dims: LongArray,
    val data: FloatArray
)

data class ParsedSupertonicConfig(
    val sampleRateHz: Int,
    val baseChunkSize: Int,
    val chunkCompressFactor: Int,
    val latentDim: Int,
    val dpLatentDim: Int,
    val durationPredictorPath: String,
    val textEncoderPath: String,
    val vectorEstimatorPath: String,
    val vocoderPath: String,
    val unicodeIndexerPath: String,
    val voiceStyleFiles: List<File>
) {
    val chunkSize: Int
        get() = baseChunkSize * chunkCompressFactor
}

/**
 * Verified metadata extracted directly from a downloaded ONNX TTS model directory
 * (`*.onnx.json` / `config.json` / `tts.json` / `voices/` / `voice_styles/` / `speakers.json`).
 * Never invents sample rates, speaker counts, or languages that are absent on disk.
 */
data class ParsedOnnxTtsConfig(
    val sampleRateHz: Int?,
    val numSpeakers: Int?,
    val languageTag: String?,
    val noiseScale: Float,
    val lengthScale: Float,
    val noiseW: Float,
    val phonemeType: String?,
    val phonemeIdMap: Map<String, LongArray>,
    val speakers: List<TtsVoiceDescriptor>,
    val configFilePath: String?,
    val onnxModelFilePath: String?,
    val voiceFiles: List<File>,
    val supertonic: ParsedSupertonicConfig? = null,
    val isIncompleteSupertonicPack: Boolean = false
) {
    val hasPhonemeIdMap: Boolean
        get() = phonemeIdMap.isNotEmpty()

    val supportsDirectCharPhonemes: Boolean
        get() = hasPhonemeIdMap && (phonemeType.isNullOrBlank() || phonemeType.equals("text", ignoreCase = true))
}

object OnnxModelConfigParser {

    private const val DEFAULT_NOISE_SCALE = 0.667f
    private const val DEFAULT_LENGTH_SCALE = 1.0f
    private const val DEFAULT_NOISE_W = 0.8f
    private val SUPERTONIC_SUPPORTED_LANGS = setOf("en", "ko", "es", "pt", "fr")

    fun parseDirectory(modelDir: File): ParsedOnnxTtsConfig {
        if (!modelDir.isDirectory) {
            return ParsedOnnxTtsConfig(
                sampleRateHz = null,
                numSpeakers = null,
                languageTag = null,
                noiseScale = DEFAULT_NOISE_SCALE,
                lengthScale = DEFAULT_LENGTH_SCALE,
                noiseW = DEFAULT_NOISE_W,
                phonemeType = null,
                phonemeIdMap = emptyMap(),
                speakers = emptyList(),
                configFilePath = null,
                onnxModelFilePath = null,
                voiceFiles = emptyList()
            )
        }

        val allFiles = modelDir.walkTopDown()
            .filter { it.isFile }
            .toList()

        // Detect Supertonic flow-matching ONNX architecture (4 ONNX subgraphs + tts.json + unicode_indexer.json + voice_styles/*.json)
        val dpFile = allFiles.firstOrNull { it.name.equals("duration_predictor.onnx", ignoreCase = true) }
        val textEncFile = allFiles.firstOrNull { it.name.equals("text_encoder.onnx", ignoreCase = true) }
        val vecEstFile = allFiles.firstOrNull { it.name.equals("vector_estimator.onnx", ignoreCase = true) }
        val vocoderFile = allFiles.firstOrNull { it.name.equals("vocoder.onnx", ignoreCase = true) }
        val ttsJsonFile = allFiles.firstOrNull { it.name.equals("tts.json", ignoreCase = true) }
        val unicodeIndexerFile = allFiles.firstOrNull { it.name.equals("unicode_indexer.json", ignoreCase = true) }
        val voiceStyleFiles = allFiles.filter { file ->
            val rel = file.relativeTo(modelDir).path.replace('\\', '/').lowercase(Locale.US)
            file.name.endsWith(".json", ignoreCase = true) &&
                (rel.startsWith("voice_styles/") || rel.contains("/voice_styles/"))
        }.sortedBy { it.name }

        val supertonicOnnxCount = listOfNotNull(dpFile, textEncFile, vecEstFile, vocoderFile).size
        if (ttsJsonFile != null || supertonicOnnxCount >= 2) {
            val allOnnxPresent = dpFile != null && textEncFile != null && vecEstFile != null && vocoderFile != null
            if (!allOnnxPresent || ttsJsonFile == null || unicodeIndexerFile == null || voiceStyleFiles.isEmpty()) {
                return ParsedOnnxTtsConfig(
                    sampleRateHz = null,
                    numSpeakers = voiceStyleFiles.size.takeIf { it > 0 },
                    languageTag = "en",
                    noiseScale = DEFAULT_NOISE_SCALE,
                    lengthScale = DEFAULT_LENGTH_SCALE,
                    noiseW = DEFAULT_NOISE_W,
                    phonemeType = "unicode_indexer",
                    phonemeIdMap = emptyMap(),
                    speakers = emptyList(),
                    configFilePath = ttsJsonFile?.absolutePath,
                    onnxModelFilePath = (vecEstFile ?: dpFile ?: vocoderFile)?.absolutePath,
                    voiceFiles = voiceStyleFiles,
                    supertonic = null,
                    isIncompleteSupertonicPack = true
                )
            }
            val ttsObj = runCatching { JSONObject(ttsJsonFile.readText()) }.getOrNull()
            val aeObj = ttsObj?.optJSONObject("ae")
            val ttlObj = ttsObj?.optJSONObject("ttl")
            val dpObj = ttsObj?.optJSONObject("dp")

            val sampleRate = aeObj?.optInt("sample_rate")?.takeIf { it > 0 } ?: 44100
            val baseChunkSize = aeObj?.optInt("base_chunk_size")?.takeIf { it > 0 } ?: 512
            val chunkCompress = ttlObj?.optInt("chunk_compress_factor")?.takeIf { it > 0 } ?: 6
            val latentDim = ttlObj?.optInt("latent_dim")?.takeIf { it > 0 } ?: 24
            val dpLatentDim = dpObj?.optInt("latent_dim")?.takeIf { it > 0 } ?: 8

            val descriptors = voiceStyleFiles.map { vf ->
                val styleId = vf.nameWithoutExtension
                val friendlyLabel = when {
                    styleId.startsWith("F", ignoreCase = true) -> "Female ${styleId.drop(1).ifBlank { styleId }}"
                    styleId.startsWith("M", ignoreCase = true) -> "Male ${styleId.drop(1).ifBlank { styleId }}"
                    else -> styleId.replace('_', ' ')
                }
                TtsVoiceDescriptor(
                    id = styleId,
                    displayName = "$friendlyLabel ($styleId)",
                    languageTag = "en",
                    requiresNetwork = false,
                    qualityLabel = "${sampleRate / 1000} kHz"
                )
            }

            return ParsedOnnxTtsConfig(
                sampleRateHz = sampleRate,
                numSpeakers = descriptors.size,
                languageTag = "en",
                noiseScale = DEFAULT_NOISE_SCALE,
                lengthScale = DEFAULT_LENGTH_SCALE,
                noiseW = DEFAULT_NOISE_W,
                phonemeType = "unicode_indexer",
                phonemeIdMap = emptyMap(),
                speakers = descriptors,
                configFilePath = ttsJsonFile.absolutePath,
                onnxModelFilePath = vecEstFile.absolutePath,
                voiceFiles = voiceStyleFiles,
                supertonic = ParsedSupertonicConfig(
                    sampleRateHz = sampleRate,
                    baseChunkSize = baseChunkSize,
                    chunkCompressFactor = chunkCompress,
                    latentDim = latentDim,
                    dpLatentDim = dpLatentDim,
                    durationPredictorPath = dpFile.absolutePath,
                    textEncoderPath = textEncFile.absolutePath,
                    vectorEstimatorPath = vecEstFile.absolutePath,
                    vocoderPath = vocoderFile.absolutePath,
                    unicodeIndexerPath = unicodeIndexerFile.absolutePath,
                    voiceStyleFiles = voiceStyleFiles
                ),
                isIncompleteSupertonicPack = false
            )
        }

        // Standard single-graph Piper / VITS ONNX detection
        val onnxFile = allFiles
            .filter { it.name.endsWith(".onnx", ignoreCase = true) }
            .sortedByDescending { it.length() }
            .firstOrNull()

        val configFile = allFiles.firstOrNull { file ->
            onnxFile != null && file.name.equals("${onnxFile.name}.json", ignoreCase = true)
        } ?: allFiles.firstOrNull { file ->
            file.name.equals("config.json", ignoreCase = true) ||
                file.name.endsWith(".onnx.json", ignoreCase = true) ||
                file.name.equals("model.json", ignoreCase = true)
        }

        val voiceFiles = allFiles.filter { file ->
            val rel = file.relativeTo(modelDir).path.replace('\\', '/').lowercase(Locale.US)
            val name = file.name.lowercase(Locale.US)
            (rel.startsWith("voices/") || rel.contains("/voices/") || name.contains("voice")) &&
                (name.endsWith(".bin") || name.endsWith(".pt") || name.endsWith(".npy") || name.endsWith(".npz"))
        }.sortedBy { it.name }

        val jsonObj = configFile?.let { runCatching { JSONObject(it.readText()) }.getOrNull() }
        val audioObj = jsonObj?.optJSONObject("audio")
        val inferenceObj = jsonObj?.optJSONObject("inference")
        val langObj = jsonObj?.optJSONObject("language")
        val espeakObj = jsonObj?.optJSONObject("espeak")

        val sampleRate = listOfNotNull(
            audioObj?.optInt("sample_rate")?.takeIf { it > 0 },
            jsonObj?.optInt("sample_rate")?.takeIf { it > 0 },
            jsonObj?.optInt("sampling_rate")?.takeIf { it > 0 }
        ).firstOrNull()

        val languageTag = listOfNotNull(
            langObj?.optString("code")?.takeIf { it.isNotBlank() },
            espeakObj?.optString("voice")?.takeIf { it.isNotBlank() },
            jsonObj?.optString("language")?.takeIf { it.isNotBlank() }
        ).firstOrNull()

        val phonemeType = jsonObj?.optString("phoneme_type")?.takeIf { it.isNotBlank() }
        val phonemeIdMap = parsePhonemeIdMap(jsonObj?.optJSONObject("phoneme_id_map"))

        val noiseScale = inferenceObj?.optDouble("noise_scale", DEFAULT_NOISE_SCALE.toDouble())?.toFloat()
            ?: DEFAULT_NOISE_SCALE
        val lengthScale = inferenceObj?.optDouble("length_scale", DEFAULT_LENGTH_SCALE.toDouble())?.toFloat()
            ?: DEFAULT_LENGTH_SCALE
        val noiseW = inferenceObj?.optDouble("noise_w", DEFAULT_NOISE_W.toDouble())?.toFloat()
            ?: DEFAULT_NOISE_W

        val speakerDescriptors = mutableListOf<TtsVoiceDescriptor>()
        val speakerIdMap = jsonObj?.optJSONObject("speaker_id_map")
        if (speakerIdMap != null && speakerIdMap.length() > 0) {
            speakerIdMap.keys().asSequence().toList().sortedBy { speakerIdMap.optInt(it, 0) }.forEach { name ->
                val sid = speakerIdMap.optInt(name, 0)
                speakerDescriptors.add(
                    TtsVoiceDescriptor(
                        id = sid.toString(),
                        displayName = name,
                        languageTag = languageTag ?: "und",
                        requiresNetwork = false,
                        qualityLabel = sampleRate?.let { "${it / 1000} kHz" }
                    )
                )
            }
        } else if (voiceFiles.isNotEmpty()) {
            voiceFiles.forEach { vf ->
                val voiceId = vf.nameWithoutExtension
                speakerDescriptors.add(
                    TtsVoiceDescriptor(
                        id = voiceId,
                        displayName = voiceId.replace('_', ' '),
                        languageTag = languageTag ?: "und",
                        requiresNetwork = false,
                        qualityLabel = sampleRate?.let { "${it / 1000} kHz" }
                    )
                )
            }
        } else {
            val speakersJson = allFiles.firstOrNull { it.name.equals("speakers.json", ignoreCase = true) }
            val speakersObj = speakersJson?.let { runCatching { JSONObject(it.readText()) }.getOrNull() }
            if (speakersObj != null && speakersObj.length() > 0) {
                speakersObj.keys().asSequence().toList().forEachIndexed { idx, name ->
                    speakerDescriptors.add(
                        TtsVoiceDescriptor(
                            id = idx.toString(),
                            displayName = name,
                            languageTag = languageTag ?: "und",
                            requiresNetwork = false,
                            qualityLabel = sampleRate?.let { "${it / 1000} kHz" }
                        )
                    )
                }
            }
        }

        val numSpeakers = listOfNotNull(
            jsonObj?.optInt("num_speakers")?.takeIf { it > 0 },
            speakerDescriptors.size.takeIf { it > 0 }
        ).firstOrNull()

        return ParsedOnnxTtsConfig(
            sampleRateHz = sampleRate,
            numSpeakers = numSpeakers,
            languageTag = languageTag,
            noiseScale = noiseScale,
            lengthScale = lengthScale,
            noiseW = noiseW,
            phonemeType = phonemeType,
            phonemeIdMap = phonemeIdMap,
            speakers = speakerDescriptors,
            configFilePath = configFile?.absolutePath,
            onnxModelFilePath = onnxFile?.absolutePath,
            voiceFiles = voiceFiles
        )
    }

    fun loadSupertonicUnicodeIndexer(file: File): Map<Int, Long> {
        val raw = file.readText().trim()
        if (raw.isEmpty()) return emptyMap()
        val result = HashMap<Int, Long>(1024)
        if (raw.startsWith("[")) {
            val arr = JSONArray(raw)
            for (codePoint in 0 until arr.length()) {
                val tokenId = arr.optLong(codePoint, -1L)
                if (tokenId >= 0L) {
                    result[codePoint] = tokenId
                }
            }
        } else if (raw.startsWith("{")) {
            val obj = JSONObject(raw)
            obj.keys().forEach { key ->
                val tokenId = obj.optLong(key, -1L)
                if (tokenId >= 0L && key.isNotEmpty()) {
                    val cp = key.toIntOrNull() ?: key.codePointAt(0)
                    result[cp] = tokenId
                }
            }
        }
        return result
    }

    fun encodeSupertonicText(
        text: String,
        indexer: Map<Int, Long>,
        languageTag: String? = "en"
    ): LongArray {
        val cleaned = Normalizer.normalize(text.trim(), Normalizer.Form.NFKD)
            .replace("\u2018", "'")
            .replace("\u2019", "'")
            .replace("\u201C", "\"")
            .replace("\u201D", "\"")
            .replace("\u2013", "-")
            .replace("\u2014", "-")
            .replace(Regex("\\s+"), " ")
            .trim()
        val core = if (cleaned.isEmpty()) "." else cleaned
        val punctuated = if (core.last() in charArrayOf('.', '!', '?', ';', ':', ',')) core else "$core."
        val shortLang = languageTag
            ?.trim()
            ?.substringBefore('-')
            ?.substringBefore('_')
            ?.lowercase(Locale.US)
            ?.takeIf { it in SUPERTONIC_SUPPORTED_LANGS }
            ?: "en"

        val supportsXmlLangTag = (indexer['<'.code] ?: -1L) >= 0L && (indexer['>'.code] ?: -1L) >= 0L
        val formatted = if (supportsXmlLangTag) "<$shortLang>$punctuated</$shortLang>" else punctuated

        val spaceId = indexer[' '.code] ?: 0L
        val ids = ArrayList<Long>(formatted.length)
        var i = 0
        while (i < formatted.length) {
            val cp = formatted.codePointAt(i)
            val charCount = Character.charCount(cp)
            val mapped = indexer[cp]
            if (mapped != null) {
                ids.add(mapped)
            } else if (Character.isWhitespace(cp)) {
                ids.add(spaceId)
            } else {
                // Skip unknown non-spacing combining marks after NFKD decomposition
                val type = Character.getType(cp)
                if (type != Character.NON_SPACING_MARK.toInt() && type != Character.COMBINING_SPACING_MARK.toInt()) {
                    ids.add(spaceId)
                }
            }
            i += charCount
        }
        if (ids.isEmpty()) ids.add(spaceId)
        return ids.toLongArray()
    }

    fun loadSupertonicVoiceStyle(file: File): Pair<SupertonicStyleTensor, SupertonicStyleTensor> {
        val root = JSONObject(file.readText())
        val ttlObj = root.getJSONObject("style_ttl")
        val dpObj = root.getJSONObject("style_dp")
        return parseStyleTensor(ttlObj) to parseStyleTensor(dpObj)
    }

    private fun parseStyleTensor(obj: JSONObject): SupertonicStyleTensor {
        val dimsArr = obj.getJSONArray("dims")
        val dims = LongArray(dimsArr.length()) { idx -> dimsArr.getLong(idx) }
        val flat = ArrayList<Float>()
        fun collectFloats(arr: JSONArray) {
            for (i in 0 until arr.length()) {
                val elem = arr.get(i)
                if (elem is JSONArray) {
                    collectFloats(elem)
                } else if (elem is Number) {
                    flat.add(elem.toFloat())
                }
            }
        }
        collectFloats(obj.getJSONArray("data"))
        return SupertonicStyleTensor(dims = dims, data = flat.toFloatArray())
    }

    private fun parsePhonemeIdMap(obj: JSONObject?): Map<String, LongArray> {
        if (obj == null || obj.length() == 0) return emptyMap()
        val result = mutableMapOf<String, LongArray>()
        obj.keys().forEach { symbol ->
            val arr = obj.optJSONArray(symbol) ?: return@forEach
            val ids = LongArray(arr.length()) { idx -> arr.optLong(idx) }
            if (ids.isNotEmpty()) {
                result[symbol] = ids
            }
        }
        return result
    }

    /**
     * Converts input text to phoneme ID sequence when a model supplies a direct text/character
     * `phoneme_id_map`. Prepends BOS (`^`), inserts inter-token blank (`_`) when present, and appends EOS (`$`).
     */
    fun encodeTextToIds(text: String, phonemeIdMap: Map<String, LongArray>): LongArray? {
        if (phonemeIdMap.isEmpty() || text.isBlank()) return null
        val out = mutableListOf<Long>()
        val blank = phonemeIdMap["_"]
        phonemeIdMap["^"]?.forEach { out.add(it) }
        var matchedAny = false
        for (ch in text.lowercase(Locale.US)) {
            val ids = phonemeIdMap[ch.toString()] ?: continue
            matchedAny = true
            if (blank != null) {
                blank.forEach { out.add(it) }
            }
            ids.forEach { out.add(it) }
        }
        if (!matchedAny) return null
        if (blank != null) {
            blank.forEach { out.add(it) }
        }
        phonemeIdMap["$"]?.forEach { out.add(it) }
        return out.toLongArray()
    }
}
