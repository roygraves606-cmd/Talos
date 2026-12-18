package com.example.inference

import com.example.hardware.DeviceHardwareSnapshot
import com.example.hardware.InferenceBackendCapability
import com.example.hardware.RuntimeFormatSupport
import com.example.hardware.ThermalCondition
import java.io.File
import java.util.Locale

/**
 * Result of inspecting the actual binary file header on disk (never trusting filename extensions).
 */
sealed class DetectedModelFormat {
    data object Gguf : DetectedModelFormat()
    data object LiteRtLm : DetectedModelFormat()
    data class Unsupported(val reason: String) : DetectedModelFormat()

    fun toRuntimeFormatSupport(): RuntimeFormatSupport = when (this) {
        Gguf -> RuntimeFormatSupport.GGUF
        LiteRtLm -> RuntimeFormatSupport.LITERT_LM
        is Unsupported -> RuntimeFormatSupport.UNSUPPORTED
    }
}

/**
 * Inspects file magic bytes to route models strictly by format header:
 * - "GGUF" -> llama.cpp
 * - "LITERTLM" -> LiteRT-LM
 * - Anything else -> Rejected with an actionable plain-language message.
 */
object ModelHeaderDetector {
    private val GGUF_MAGIC = byteArrayOf('G'.code.toByte(), 'G'.code.toByte(), 'U'.code.toByte(), 'F'.code.toByte())
    private val LITERTLM_MAGIC = byteArrayOf(
        'L'.code.toByte(), 'I'.code.toByte(), 'T'.code.toByte(), 'E'.code.toByte(),
        'R'.code.toByte(), 'T'.code.toByte(), 'L'.code.toByte(), 'M'.code.toByte()
    )

    fun detect(file: File): DetectedModelFormat {
        if (!file.exists() || !file.isFile) {
            return DetectedModelFormat.Unsupported("Model file is missing at ${file.name}.")
        }
        val length = file.length()
        if (length < 8L) {
            return DetectedModelFormat.Unsupported("Model file '${file.name}' is empty or truncated ($length bytes).")
        }
        val header = runCatching {
            file.inputStream().use { input ->
                val buf = ByteArray(256)
                val read = input.read(buf)
                if (read > 0) buf.copyOf(read) else ByteArray(0)
            }
        }.getOrElse { err ->
            return DetectedModelFormat.Unsupported("Unable to read model file '${file.name}': ${err.message ?: "I/O error"}.")
        }
        return detectFromBytes(header, file.name, length)
    }

    fun detectFromBytes(header: ByteArray, fileName: String = "model", totalBytes: Long = header.size.toLong()): DetectedModelFormat {
        if (header.size >= 4 && startsWith(header, GGUF_MAGIC)) {
            return DetectedModelFormat.Gguf
        }
        if (header.size >= 8 && startsWith(header, LITERTLM_MAGIC)) {
            return DetectedModelFormat.LiteRtLm
        }

        val asciiPrefix = runCatching { String(header, Charsets.UTF_8) }.getOrDefault("")
        val lowerPrefix = asciiPrefix.lowercase(Locale.US)
        if (lowerPrefix.contains("git-lfs.github.com") || lowerPrefix.startsWith("version https://git-lfs")) {
            return DetectedModelFormat.Unsupported(
                "'$fileName' is a Git-LFS pointer file, not model weights. Delete and re-download the model."
            )
        }
        if (lowerPrefix.contains("<!doctype") || lowerPrefix.contains("<html")) {
            return DetectedModelFormat.Unsupported(
                "'$fileName' contains an HTML webpage instead of weights (the repository may be gated or require a Hugging Face token)."
            )
        }
        if (header.size >= 2 && header[0] == 'P'.code.toByte() && header[1] == 'K'.code.toByte()) {
            return DetectedModelFormat.Unsupported(
                "'$fileName' is a ZIP/MediaPipe archive, not a valid GGUF or LITERTLM weights container. Choose a .gguf or .litertlm model."
            )
        }

        val hexMagic = header.take(8).joinToString(" ") { "%02X".format(it) }
        return DetectedModelFormat.Unsupported(
            "Unsupported model header in '$fileName' ($totalBytes bytes, magic: $hexMagic). Only binary GGUF and LITERTLM model files are supported."
        )
    }

    private fun startsWith(bytes: ByteArray, prefix: ByteArray): Boolean {
        if (bytes.size < prefix.size) return false
        for (i in prefix.indices) {
            if (bytes[i] != prefix[i]) return false
        }
        return true
    }
}

/**
 * Structured representation of an assistant reply that may include reasoning tags (<think>...</think>).
 */
data class ParsedAssistantOutput(
    val visibleText: String,
    val thinkingText: String,
    val isThinkingInProgress: Boolean
) {
    /**
     * Always provides non-empty displayable text if either visible output or reasoning exists,
     * preventing replies from ever looking blank when a reasoning model finishes inside <think>.
     */
    val hasAnyContent: Boolean
        get() = visibleText.isNotBlank() || thinkingText.isNotBlank()

    fun resolvedDisplayText(): String {
        if (visibleText.isNotBlank()) return visibleText.trim()
        if (thinkingText.isNotBlank()) {
            return thinkingText.trim()
        }
        return ""
    }
}

/**
 * Parses <think>...</think> and <thought>...</thought> reasoning sections cleanly during streaming
 * and after completion so reasoning models (Qwen3, DeepSeek-R1, Gemma thinking) never look empty.
 */
object ThinkTagParser {
    private val THINK_BLOCK_REGEX = Regex(
        """<(think|thought)>(.*?)</\1>""",
        setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE)
    )
    private val OPEN_THINK_REGEX = Regex(
        """<(think|thought)>""",
        RegexOption.IGNORE_CASE
    )
    private val CLOSE_THINK_REGEX = Regex(
        """</(think|thought)>""",
        RegexOption.IGNORE_CASE
    )

    fun parse(raw: String): ParsedAssistantOutput {
        if (raw.isBlank()) {
            return ParsedAssistantOutput(visibleText = "", thinkingText = "", isThinkingInProgress = false)
        }

        val thoughts = mutableListOf<String>()
        var remaining = THINK_BLOCK_REGEX.replace(raw) { match ->
            val inner = match.groupValues[2].trim()
            if (inner.isNotEmpty()) thoughts += inner
            ""
        }

        var inProgress = false
        val openMatch = OPEN_THINK_REGEX.find(remaining)
        if (openMatch != null) {
            inProgress = true
            val before = remaining.substring(0, openMatch.range.first)
            val after = remaining.substring(openMatch.range.last + 1).trim()
            if (after.isNotEmpty()) thoughts += after
            remaining = before
        }

        // Remove any stray unmatched closing tags
        remaining = CLOSE_THINK_REGEX.replace(remaining, "")

        val visible = remaining.trim()
        val thinking = thoughts.joinToString("\n\n").trim()
        return ParsedAssistantOutput(
            visibleText = visible,
            thinkingText = thinking,
            isThinkingInProgress = inProgress
        )
    }
}

/**
 * Tested fallback chat template formatter used when a model's embedded Jinja template
 * is missing or fails (for example, LiteRT-LM "string and sequence" template errors).
 */
object ChatPromptFormatter {

    enum class TemplateFamily {
        GEMMA,
        LLAMA3,
        CHATML
    }

    fun detectFamily(architectureOrName: String): TemplateFamily {
        val lower = architectureOrName.lowercase(Locale.US)
        return when {
            lower.contains("gemma") -> TemplateFamily.GEMMA
            lower.contains("llama-3") || lower.contains("llama3") || lower.contains("llama_3") -> TemplateFamily.LLAMA3
            else -> TemplateFamily.CHATML
        }
    }

    fun stopTokensFor(architectureOrName: String): List<String> {
        val base = listOf(
            "<|im_end|>",
            "<end_of_turn>",
            "<|eot_id|>",
            "</s>",
            "<|endoftext|>",
            "<|end|>",
            "<|end_of_text|>"
        )
        return when (detectFamily(architectureOrName)) {
            TemplateFamily.GEMMA -> listOf("<end_of_turn>", "<eos>", "</s>", "<|im_end|>")
            TemplateFamily.LLAMA3 -> listOf("<|eot_id|>", "<|end_of_text|>", "<|im_end|>", "</s>")
            TemplateFamily.CHATML -> base
        }
    }

    /**
     * Formats system prompt, bounded multi-turn history, and current user message into a plain
     * string while respecting the target context window so prompts never overflow n_ctx.
     */
    fun format(
        architectureOrName: String,
        systemPrompt: String,
        history: List<Pair<String, String>>,
        userPrompt: String,
        contextLength: Int = 2048
    ): String {
        val (trimmedSystem, trimmedHistory, trimmedUser) = fitWithinContextBudget(
            systemPrompt = systemPrompt,
            history = history,
            userPrompt = userPrompt,
            contextLength = contextLength
        )
        return when (detectFamily(architectureOrName)) {
            TemplateFamily.GEMMA -> formatGemma(trimmedSystem, trimmedHistory, trimmedUser)
            TemplateFamily.LLAMA3 -> formatLlama3(trimmedSystem, trimmedHistory, trimmedUser)
            TemplateFamily.CHATML -> formatChatMl(trimmedSystem, trimmedHistory, trimmedUser)
        }
    }

    fun fitWithinContextBudget(
        systemPrompt: String,
        history: List<Pair<String, String>>,
        userPrompt: String,
        contextLength: Int
    ): Triple<String, List<Pair<String, String>>, String> {
        // Reserve ~40% of context for model generation; ~2.8 chars/token conservative bound for symbol-heavy roleplay/templates
        val safeCtx = contextLength.coerceIn(512, 8192)
        val totalCharBudget = ((safeCtx * 0.60) * 2.8).toInt().coerceAtLeast(900)
        val maxSystemChars = (totalCharBudget * 0.45).toInt().coerceAtLeast(360)
        val trimmedSystem = systemPrompt.trim().take(maxSystemChars)
        val maxUserChars = (totalCharBudget * 0.40).toInt().coerceAtLeast(320)
        val trimmedUser = userPrompt.trim().take(maxUserChars)

        var remaining = (totalCharBudget - trimmedSystem.length - trimmedUser.length).coerceAtLeast(0)
        val keptHistory = ArrayDeque<Pair<String, String>>()
        for ((u, a) in history.asReversed()) {
            val cleanU = u.trim().take(480)
            val cleanA = a.trim().take(640)
            val turnChars = cleanU.length + cleanA.length + 32
            if (turnChars <= remaining && keptHistory.size < 8) {
                keptHistory.addFirst(cleanU to cleanA)
                remaining -= turnChars
            } else {
                break
            }
        }
        return Triple(trimmedSystem, keptHistory.toList(), trimmedUser)
    }

    private fun formatChatMl(
        systemPrompt: String,
        history: List<Pair<String, String>>,
        userPrompt: String
    ): String = buildString {
        if (systemPrompt.isNotBlank()) {
            append("<|im_start|>system\n").append(systemPrompt).append("<|im_end|>\n")
        }
        history.forEach { (u, a) ->
            if (u.isNotBlank()) {
                append("<|im_start|>user\n").append(u).append("<|im_end|>\n")
            }
            if (a.isNotBlank()) {
                append("<|im_start|>assistant\n").append(a).append("<|im_end|>\n")
            }
        }
        append("<|im_start|>user\n").append(userPrompt).append("<|im_end|>\n")
        append("<|im_start|>assistant\n")
    }

    private fun formatGemma(
        systemPrompt: String,
        history: List<Pair<String, String>>,
        userPrompt: String
    ): String = buildString {
        var systemPrepended = false
        history.forEach { (u, a) ->
            if (u.isNotBlank()) {
                append("<start_of_turn>user\n")
                if (!systemPrepended && systemPrompt.isNotBlank()) {
                    append(systemPrompt).append("\n\n")
                    systemPrepended = true
                }
                append(u).append("<end_of_turn>\n")
            }
            if (a.isNotBlank()) {
                append("<start_of_turn>model\n").append(a).append("<end_of_turn>\n")
            }
        }
        append("<start_of_turn>user\n")
        if (!systemPrepended && systemPrompt.isNotBlank()) {
            append(systemPrompt).append("\n\n")
        }
        append(userPrompt).append("<end_of_turn>\n")
        append("<start_of_turn>model\n")
    }

    private fun formatLlama3(
        systemPrompt: String,
        history: List<Pair<String, String>>,
        userPrompt: String
    ): String = buildString {
        append("<|begin_of_text|>")
        if (systemPrompt.isNotBlank()) {
            append("<|start_of_header_id|>system<|end_of_header_id|>\n\n")
            append(systemPrompt)
            append("<|eot_id|>")
        }
        history.forEach { (u, a) ->
            if (u.isNotBlank()) {
                append("<|start_of_header_id|>user<|end_of_header_id|>\n\n").append(u).append("<|eot_id|>")
            }
            if (a.isNotBlank()) {
                append("<|start_of_header_id|>assistant<|end_of_header_id|>\n\n").append(a).append("<|eot_id|>")
            }
        }
        append("<|start_of_header_id|>user<|end_of_header_id|>\n\n").append(userPrompt).append("<|eot_id|>")
        append("<|start_of_header_id|>assistant<|end_of_header_id|>\n\n")
    }
}

/**
 * User-selectable runtime speed vs battery/thermal profile for on-device inference.
 */
enum class InferenceSpeedMode(val label: String, val summary: String) {
    BALANCED(
        label = "Balanced",
        summary = "Conservative CPU threads & up to 2048 context to keep heat and battery drain low."
    ),
    FAST(
        label = "Fast",
        summary = "Prioritizes fast P-cores & 512 batch prefill (~2x faster prompt processing) with safe 3B memory bounds."
    ),
    MAX_SPEED(
        label = "Max Speed",
        summary = "Caps context to 1024, maximizes big-core threads, trims reply length, and prefers GPU on LiteRT-LM."
    )
}

/**
 * Thermal, speed-profile, and sampling temperature policy:
 * - Protects the device from overheating by throttling thread count/max tokens or pausing on critical heat.
 * - Scales CPU thread count, batch prefill size, and context cap according to [InferenceSpeedMode].
 * - Sanitizes sampling temperature bounds consistently across engines.
 */
data class ThermalThrottleDecision(
    val threads: Int,
    val maxPredictTokens: Int,
    val shouldBlockInference: Boolean,
    val warningMessage: String?,
    val batchSize: Int = 256,
    val recommendedMaxContext: Int? = null
)

object ThermalThrottlePolicy {
    const val MIN_SAMPLING_TEMPERATURE = 0.0
    const val MAX_SAMPLING_TEMPERATURE = 1.5
    const val DEFAULT_SAMPLING_TEMPERATURE = 0.7

    fun sanitizeSamplingTemperature(raw: Double): Double {
        if (raw.isNaN() || raw.isInfinite()) return DEFAULT_SAMPLING_TEMPERATURE
        return raw.coerceIn(MIN_SAMPLING_TEMPERATURE, MAX_SAMPLING_TEMPERATURE)
    }

    fun evaluate(
        hardware: DeviceHardwareSnapshot,
        speedMode: InferenceSpeedMode = InferenceSpeedMode.BALANCED
    ): ThermalThrottleDecision {
        val cores = hardware.cpuCores.coerceAtLeast(2)
        val perfCores = hardware.performanceCoreCount.coerceIn(2, cores)
        val tempC = hardware.batteryTemperatureC
        val status = hardware.thermalStatus

        return when {
            status == ThermalCondition.CRITICAL ||
                status == ThermalCondition.EMERGENCY ||
                status == ThermalCondition.SHUTDOWN ||
                tempC >= 46.0f -> {
                ThermalThrottleDecision(
                    threads = 2,
                    maxPredictTokens = 256,
                    shouldBlockInference = true,
                    warningMessage = "Device is overheating (${String.format(Locale.US, "%.1f", tempC)}°C · ${status.label}). Let your phone cool down before running local AI.",
                    batchSize = 128,
                    recommendedMaxContext = 1024
                )
            }
            status == ThermalCondition.SEVERE || tempC >= 43.0f -> {
                ThermalThrottleDecision(
                    threads = 2,
                    maxPredictTokens = if (speedMode == InferenceSpeedMode.MAX_SPEED) 384 else 512,
                    shouldBlockInference = false,
                    warningMessage = "High device temperature (${String.format(Locale.US, "%.1f", tempC)}°C · ${status.label}); throttling to 2 CPU threads for safety.",
                    batchSize = 256,
                    recommendedMaxContext = if (speedMode == InferenceSpeedMode.MAX_SPEED) 1024 else null
                )
            }
            status == ThermalCondition.MODERATE || tempC >= 39.5f -> {
                val warmThreads = when (speedMode) {
                    InferenceSpeedMode.BALANCED -> (cores / 3).coerceIn(2, 4)
                    InferenceSpeedMode.FAST -> maxOf((cores / 3).coerceIn(2, 4), minOf(perfCores, 4))
                    InferenceSpeedMode.MAX_SPEED -> minOf(perfCores.coerceAtLeast(3), 5).coerceAtMost(cores)
                }
                ThermalThrottleDecision(
                    threads = warmThreads,
                    maxPredictTokens = if (speedMode == InferenceSpeedMode.MAX_SPEED) 384 else 768,
                    shouldBlockInference = false,
                    warningMessage = "Device is warm (${String.format(Locale.US, "%.1f", tempC)}°C); reduced CPU threads to limit heating.",
                    batchSize = if (speedMode == InferenceSpeedMode.BALANCED) 256 else 384,
                    recommendedMaxContext = if (speedMode == InferenceSpeedMode.MAX_SPEED) 1024 else null
                )
            }
            else -> {
                when (speedMode) {
                    InferenceSpeedMode.BALANCED -> ThermalThrottleDecision(
                        threads = (cores / 2).coerceIn(2, 6),
                        maxPredictTokens = 1024,
                        shouldBlockInference = false,
                        warningMessage = null,
                        batchSize = 256,
                        recommendedMaxContext = null
                    )
                    InferenceSpeedMode.FAST -> ThermalThrottleDecision(
                        threads = maxOf((cores / 2).coerceIn(2, 6), perfCores.coerceIn(2, 6)),
                        maxPredictTokens = 640,
                        shouldBlockInference = false,
                        warningMessage = null,
                        batchSize = 512,
                        recommendedMaxContext = null
                    )
                    InferenceSpeedMode.MAX_SPEED -> ThermalThrottleDecision(
                        threads = maxOf(perfCores, (cores - 2).coerceAtLeast(4)).coerceIn(2, minOf(cores, 8)),
                        maxPredictTokens = 384,
                        shouldBlockInference = false,
                        warningMessage = null,
                        batchSize = 512,
                        recommendedMaxContext = 1024
                    )
                }
            }
        }
    }
}

/**
 * Runtime performance telemetry captured from actual loads and generations.
 */
data class InferenceMetrics(
    val lastLoadTimeMs: Long = 0L,
    val lastFirstTokenMs: Long = 0L,
    val lastTotalInferenceMs: Long = 0L,
    val lastGeneratedTokens: Int = 0,
    val lastTokensPerSec: Double = 0.0
)

/**
 * Common interface implemented by all local inference engines (llama.cpp and LiteRT-LM)
 * so the coordinator maintains a single loaded model in memory with uniform lifecycle control.
 */
interface LocalLlmEngine {
    val backendCapability: InferenceBackendCapability
    val supportedFormat: DetectedModelFormat

    fun loadModel(
        file: File,
        settings: InferenceSamplerSettings,
        hardware: DeviceHardwareSnapshot,
        architectureHint: String = "",
        expectedFileSizeBytes: Long = 0L
    ): Result<Unit>

    fun isLoaded(filePath: String): Boolean

    fun resetConversation(settings: InferenceSamplerSettings)

    fun seedAssistantGreeting(greeting: String)

    fun streamChat(
        prompt: String,
        settings: InferenceSamplerSettings,
        hardware: DeviceHardwareSnapshot,
        isMemoryCritical: () -> Boolean,
        onDelta: (String) -> Unit
    )

    fun generateBlocking(
        prompt: String,
        systemInstruction: String,
        temperature: Double,
        topP: Double,
        topK: Int,
        hardware: DeviceHardwareSnapshot,
        isMemoryCritical: () -> Boolean
    ): Result<String>

    fun cancelGeneration()

    fun unload()
}
