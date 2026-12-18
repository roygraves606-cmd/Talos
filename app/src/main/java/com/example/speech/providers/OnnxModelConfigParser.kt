package com.example.speech.providers

import com.example.speech.core.TtsVoiceDescriptor
import org.json.JSONObject
import java.io.File
import java.util.Locale

/**
 * Verified metadata extracted directly from a downloaded ONNX TTS model directory
 * (`*.onnx.json` / `config.json` / `voices/` / `speakers.json`).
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
    val voiceFiles: List<File>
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
