package com.example.inference

import java.io.BufferedInputStream
import java.io.EOFException
import java.io.File
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale

data class GgufHeaderInfo(
    val version: Int,
    val tensorCount: Long,
    val kvCount: Long,
    val architecture: String?,
    val modelName: String?,
    val contextLength: Int?,
    val clipProjectorType: String?,
    val hasVisionEncoder: Boolean
)

/**
 * Lightweight, zero-native-allocation GGUF v2/v3 binary header parser.
 * Reads `general.architecture`, `general.name`, context length, and vision projector keys
 * in <2 ms before attempting native `llama.cpp` context initialization.
 */
object GgufMetadataReader {

    private const val GGUF_MAGIC_INT = 0x46554747 // "GGUF" little-endian
    private const val MAX_KV_PAIRS_TO_SCAN = 256
    private const val MAX_KEY_BYTES = 512
    private const val MAX_STRING_BYTES = 4096

    // GGUF metadata value types
    private const val GGUF_TYPE_UINT8 = 0
    private const val GGUF_TYPE_INT8 = 1
    private const val GGUF_TYPE_UINT16 = 2
    private const val GGUF_TYPE_INT16 = 3
    private const val GGUF_TYPE_UINT32 = 4
    private const val GGUF_TYPE_INT32 = 5
    private const val GGUF_TYPE_FLOAT32 = 6
    private const val GGUF_TYPE_BOOL = 7
    private const val GGUF_TYPE_STRING = 8
    private const val GGUF_TYPE_ARRAY = 9
    private const val GGUF_TYPE_UINT64 = 10
    private const val GGUF_TYPE_INT64 = 11
    private const val GGUF_TYPE_FLOAT64 = 12

    /**
     * Architectures confirmed compiled inside `llamacpp-kotlin:0.4.0` (`librnllama`).
     * Newer families added upstream after 0.4.0 (such as `lfm3`) fail in `llama_model_load`.
     */
    val SUPPORTED_LLAMACPP_ARCHITECTURES: Set<String> = setOf(
        "llama", "llama4", "llama-iswa", "deci", "falcon", "grok", "gpt2", "gptneox",
        "mpt", "baichuan", "starcoder", "starcoder2", "refact", "bert", "modern-bert",
        "neo-bert", "eurobert", "bloom", "stablelm", "qwen", "qwen2", "qwen2moe",
        "qwen2vl", "qwen3", "qwen3moe", "qwen3next", "qwen3vl", "qwen3vlmoe", "qwen3vl-moe",
        "qwen35", "qwen35moe", "phi2", "phi3", "plamo", "plamo2", "codeshell", "orion",
        "internlm2", "minicpm3", "gemma", "gemma2", "gemma3", "gemma3n", "gemma3n-iswa",
        "gemma4", "gemma4-iswa", "command-r", "cohere2", "cohere2-iswa", "dbrx", "olmo",
        "olmo2", "olmoe", "openelm", "arctic", "deepseek", "deepseek2", "chatglm", "glm4",
        "glm4moe", "glm4-moe", "bitnet", "t5", "t5-enc", "t5-dec", "jais", "jais2",
        "nemotron", "nemotron-h", "exaone", "exaone4", "exaone-moe", "rwkv6", "rwkv6qwen2",
        "rwkv7", "arwkv7", "granite", "granite-hybrid", "chameleon", "wavtokenizer-dec",
        "lfm2", "lfm2moe", "smollm3", "mistral", "mistral3", "ernie4-5", "ernie4-5-moe",
        "hunyuan-dense", "hunyuan-moe", "dots1", "arcee", "afmoe", "smallthinker",
        "seed-oss", "dream", "llada", "llada-moe", "mamba", "mamba-base", "xverse",
        "apertus", "pangu-embedded", "paddleocr", "cogvlm", "clip", "rnd1", "maincoder",
        "bailingmoe2", "megrez", "f2llmv2", "grovemoe", "minimax-m2", "kimi-linear"
    )

    private val KNOWN_UNSUPPORTED_ARCHITECTURES: Set<String> = setOf(
        "lfm3", "lfm3moe", "lfm3vl", "lfm4"
    )

    fun read(file: File): GgufHeaderInfo? {
        if (!file.exists() || !file.isFile || file.length() < 24L) return null
        return runCatching {
            BufferedInputStream(file.inputStream(), 16 * 1024).use { input ->
                read(input)
            }
        }.getOrNull()
    }

    fun read(input: InputStream): GgufHeaderInfo? {
        return runCatching {
            val magic = readIntLE(input)
            if (magic != GGUF_MAGIC_INT) return null
            val version = readIntLE(input)
            if (version < 2 || version > 4) return null
            val tensorCount = readLongLE(input)
            val kvCount = readLongLE(input)
            if (kvCount < 0L) return null

            var architecture: String? = null
            var modelName: String? = null
            var contextLength: Int? = null
            var clipProjectorType: String? = null
            var hasVisionEncoder = false

            val limit = minOf(kvCount, MAX_KV_PAIRS_TO_SCAN.toLong()).toInt()
            for (i in 0 until limit) {
                val key = readGgufString(input, MAX_KEY_BYTES) ?: break
                val valueType = readIntLE(input)
                when (valueType) {
                    GGUF_TYPE_STRING -> {
                        val v = readGgufString(input, MAX_STRING_BYTES)
                        when (key) {
                            "general.architecture" -> architecture = v
                            "general.name" -> modelName = v
                            "clip.projector_type" -> clipProjectorType = v
                        }
                    }
                    GGUF_TYPE_UINT32, GGUF_TYPE_INT32 -> {
                        val v = readIntLE(input)
                        if (key.endsWith(".context_length") && v > 0) {
                            contextLength = v
                        }
                    }
                    GGUF_TYPE_UINT64, GGUF_TYPE_INT64 -> {
                        val v = readLongLE(input)
                        if (key.endsWith(".context_length") && v in 1L..1_048_576L) {
                            contextLength = v.toInt()
                        }
                    }
                    GGUF_TYPE_BOOL -> {
                        val b = input.read()
                        if (b < 0) throw EOFException()
                        if (key == "clip.has_vision_encoder" && b != 0) {
                            hasVisionEncoder = true
                        }
                    }
                    GGUF_TYPE_UINT8, GGUF_TYPE_INT8 -> skipFully(input, 1L)
                    GGUF_TYPE_UINT16, GGUF_TYPE_INT16 -> skipFully(input, 2L)
                    GGUF_TYPE_FLOAT32 -> skipFully(input, 4L)
                    GGUF_TYPE_FLOAT64 -> skipFully(input, 8L)
                    GGUF_TYPE_ARRAY -> {
                        if (!skipArray(input)) break
                    }
                    else -> break
                }
                if (architecture != null && modelName != null && contextLength != null &&
                    (architecture != "clip" || clipProjectorType != null)
                ) {
                    // We have all key header metadata; stop scanning large tokenizer arrays
                    break
                }
            }

            GgufHeaderInfo(
                version = version,
                tensorCount = tensorCount,
                kvCount = kvCount,
                architecture = architecture,
                modelName = modelName,
                contextLength = contextLength,
                clipProjectorType = clipProjectorType,
                hasVisionEncoder = hasVisionEncoder || architecture == "clip"
            )
        }.getOrNull()
    }

    /**
     * Returns an actionable error string when a GGUF architecture is known unsupported by
     * the bundled `llamacpp-kotlin` (v0.4.0) native library, or `null` if supported/unknown.
     */
    fun checkRuntimeArchitectureSupport(architecture: String?, modelNameOrId: String = ""): String? {
        val normArch = architecture?.trim()?.lowercase(Locale.US)?.takeIf { it.isNotBlank() }
        val lowerName = modelNameOrId.lowercase(Locale.US)
        val isLfm3 = normArch in KNOWN_UNSUPPORTED_ARCHITECTURES ||
            (normArch == null && (lowerName.contains("lfm3") || lowerName.contains("lfm-3")))
        if (isLfm3) {
            val label = normArch ?: "lfm3"
            return "GGUF architecture '$label' is not yet supported by the bundled llama.cpp (v0.4.0) engine. " +
                "Supported vision families include LFM2-VL, Qwen2.5-VL, Qwen3-VL, Gemma-3, SmolVLM, or .litertlm bundles."
        }
        if (normArch != null && normArch !in SUPPORTED_LLAMACPP_ARCHITECTURES && !normArch.startsWith("clip")) {
            return "GGUF architecture '$normArch' is not supported by the bundled llama.cpp (v0.4.0) engine. " +
                "Try a supported family such as LFM2, Qwen2.5/Qwen3, Llama-3, Gemma-3, or .litertlm."
        }
        return null
    }

    private fun readGgufString(input: InputStream, maxBytes: Int): String? {
        val lenLong = readLongLE(input)
        if (lenLong < 0L || lenLong > 64L * 1024L * 1024L) return null
        val len = lenLong.toInt()
        if (len > maxBytes) {
            skipFully(input, lenLong)
            return null
        }
        val bytes = readExact(input, len)
        return String(bytes, Charsets.UTF_8)
    }

    private fun skipArray(input: InputStream): Boolean {
        val elemType = readIntLE(input)
        val count = readLongLE(input)
        if (count < 0L || count > 2_000_000L) return false
        val fixedWidth = fixedTypeSize(elemType)
        if (fixedWidth > 0L) {
            skipFully(input, fixedWidth * count)
            return true
        }
        if (elemType == GGUF_TYPE_STRING) {
            // Skip up to a reasonable bound; tokenizer vocab arrays can have ~150k strings
            for (i in 0L until count) {
                val strLen = readLongLE(input)
                if (strLen < 0L || strLen > 16L * 1024L * 1024L) return false
                skipFully(input, strLen)
            }
            return true
        }
        return false
    }

    private fun fixedTypeSize(type: Int): Long = when (type) {
        GGUF_TYPE_UINT8, GGUF_TYPE_INT8, GGUF_TYPE_BOOL -> 1L
        GGUF_TYPE_UINT16, GGUF_TYPE_INT16 -> 2L
        GGUF_TYPE_UINT32, GGUF_TYPE_INT32, GGUF_TYPE_FLOAT32 -> 4L
        GGUF_TYPE_UINT64, GGUF_TYPE_INT64, GGUF_TYPE_FLOAT64 -> 8L
        else -> -1L
    }

    private fun readIntLE(input: InputStream): Int {
        val b = readExact(input, 4)
        return ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN).int
    }

    private fun readLongLE(input: InputStream): Long {
        val b = readExact(input, 8)
        return ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN).long
    }

    private fun readExact(input: InputStream, count: Int): ByteArray {
        val buf = ByteArray(count)
        var offset = 0
        while (offset < count) {
            val read = input.read(buf, offset, count - offset)
            if (read == -1) throw EOFException()
            offset += read
        }
        return buf
    }

    private fun skipFully(input: InputStream, count: Long) {
        var remaining = count
        val scratch = ByteArray(2048)
        while (remaining > 0L) {
            val skipped = input.skip(remaining)
            if (skipped > 0L) {
                remaining -= skipped
            } else {
                val toRead = minOf(remaining, scratch.size.toLong()).toInt()
                val read = input.read(scratch, 0, toRead)
                if (read == -1) throw EOFException()
                remaining -= read
            }
        }
    }
}
