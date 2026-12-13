package com.example.huggingface

import com.example.hardware.DeviceHardwareSnapshot
import com.example.hardware.ModelCompatibilityManager
import com.example.hardware.ModelSpecForCompatibility
import com.example.hardware.RuntimeFormatSupport
import java.util.Locale

/**
 * Inspects Hugging Face repository metadata and files to select directly runnable
 * LiteRT-LM (.litertlm) or llama.cpp fallback (.gguf) weights and evaluate physical RAM fit.
 */
class HuggingFaceCompatibilityFilter(
    private val compatibilityManager: ModelCompatibilityManager
) {

    fun analyzeModel(
        dto: HfModelSummaryDto,
        hardware: DeviceHardwareSnapshot,
        downloadedRepoIds: Set<String> = emptySet(),
        readmeExcerpt: String? = null
    ): HfDiscoveredModel {
        val repoFiles = dto.siblings
            .filter { it.rfilename.isNotBlank() }
            .map { sibling ->
                val name = sibling.rfilename
                val lower = name.lowercase(Locale.US)
                val size = sibling.lfs?.size ?: sibling.size ?: 0L
                val sha = sibling.lfs?.sha256
                val isWebOrNpu = lower.contains("-web") ||
                    lower.contains("tensor_g") ||
                    lower.contains("mediatek") ||
                    lower.contains("qualcomm_npu") ||
                    lower.contains(".qnn.")
                val isLiteRtLm = lower.endsWith(".litertlm") && !isWebOrNpu
                val isRunnableGguf = lower.endsWith(".gguf") &&
                    !lower.contains("mmproj") &&
                    !lower.contains("imatrix")
                val formatLabel = when {
                    lower.endsWith(".litertlm") && isWebOrNpu -> "LiteRT-LM (Web/SoC-Specific)"
                    lower.endsWith(".litertlm") -> "LiteRT-LM Bundle"
                    lower.endsWith(".task") -> "MediaPipe Task"
                    lower.endsWith(".gguf") -> "GGUF (llama.cpp)"
                    lower.endsWith(".safetensors") -> "Safetensors"
                    lower.endsWith(".bin") -> "PyTorch Bin"
                    else -> "Config / Asset"
                }
                HfRepoFile(
                    fileName = name,
                    sizeBytes = size,
                    sha256 = sha,
                    isRunnableLiteRtLm = isLiteRtLm,
                    isWebOrNpuSpecific = isWebOrNpu,
                    formatLabel = formatLabel,
                    isRunnableGguf = isRunnableGguf
                )
            }

        val runnableLiteRtFiles = repoFiles
            .filter { it.isRunnableLiteRtLm }
            .sortedBy { it.sizeBytes.takeIf { s -> s > 0 } ?: Long.MAX_VALUE }

        val runnableGgufFiles = repoFiles
            .filter { it.isRunnableGguf }
            .sortedWith(
                compareBy<HfRepoFile> { ggufMobilePriority(it.fileName) }
                    .thenBy { it.sizeBytes.takeIf { s -> s > 0 } ?: Long.MAX_VALUE }
            )

        val selectedLiteRt = runnableLiteRtFiles.firstOrNull()
        val selectedGguf = runnableGgufFiles.firstOrNull()
        val selectedFile = selectedLiteRt ?: selectedGguf
        val hasTask = repoFiles.any { it.fileName.endsWith(".task", ignoreCase = true) }
        val hasGguf = runnableGgufFiles.isNotEmpty() || repoFiles.any { it.fileName.endsWith(".gguf", ignoreCase = true) }
        val hasSafetensors = repoFiles.any { it.fileName.endsWith(".safetensors", ignoreCase = true) }

        val runtimeFormat = when {
            selectedLiteRt != null -> RuntimeFormatSupport.LITERT_LM
            selectedGguf != null || hasGguf -> RuntimeFormatSupport.GGUF
            hasTask -> RuntimeFormatSupport.MEDIAPIPE_TASK
            hasSafetensors -> RuntimeFormatSupport.SAFETENSORS
            dto.tags.any { it.contains("litert", ignoreCase = true) } && repoFiles.isEmpty() ->
                RuntimeFormatSupport.LITERT_LM
            dto.tags.any { it.contains("gguf", ignoreCase = true) } && repoFiles.isEmpty() ->
                RuntimeFormatSupport.GGUF
            else -> RuntimeFormatSupport.UNSUPPORTED
        }

        val requiresConversion = !runtimeFormat.directlyRunnableOnDevice
        val conversionExplanation = when {
            runtimeFormat == RuntimeFormatSupport.GGUF ->
                "Runs via on-device llama.cpp fallback engine."
            requiresConversion && runtimeFormat == RuntimeFormatSupport.SAFETENSORS ->
                "Raw Safetensors weights cannot execute directly on-device; choose a .litertlm or .gguf repo."
            requiresConversion && runtimeFormat == RuntimeFormatSupport.MEDIAPIPE_TASK ->
                "Legacy .task archive; prefer .litertlm or .gguf for full runtime support."
            requiresConversion ->
                "No compatible .litertlm or .gguf execution asset found in repository files."
            else -> null
        }

        val paramsBillions = inferParameterBillions(dto, selectedFile)
        val quantization = inferQuantization(dto, selectedFile)
        val architecture = inferArchitecture(dto)
        val license = extractLicense(dto)
        val contextLength = dto.config?.maxPositionEmbeddings
            ?: inferContextLengthFromText("${dto.id} ${selectedFile?.fileName.orEmpty()} ${readmeExcerpt.orEmpty()}")
        val isGated = when (dto.gated) {
            is Boolean -> dto.gated
            is String -> dto.gated.isNotBlank() && dto.gated != "false"
            else -> false
        }

        // Use the single selected runtime artifact's size — never sum multiple quant variants in a repo.
        val weightSize = selectedFile?.sizeBytes?.takeIf { it > 0L }
            ?: repoFiles.filter { it.fileName.endsWith(".safetensors", true) }
                .sumOf { it.sizeBytes }
                .takeIf { it > 0L }
            ?: 0L

        val supportsGpu = selectedLiteRt?.let {
            !it.fileName.contains("cpu_only", ignoreCase = true)
        } ?: false

        val evalContext = (contextLength ?: 4096).coerceIn(1024, 4096)

        val spec = ModelSpecForCompatibility(
            modelId = dto.id,
            displayName = dto.id.substringAfterLast('/'),
            architecture = architecture,
            parameterBillions = paramsBillions,
            quantization = quantization,
            weightSizeBytes = weightSize,
            contextLength = evalContext,
            runtimeFormat = runtimeFormat,
            primaryArtifactName = selectedFile?.fileName,
            requiresConversion = requiresConversion,
            supportsGpuBackend = supportsGpu,
            isGated = isGated
        )

        val compat = compatibilityManager.evaluate(
            model = spec,
            hardware = hardware,
            targetContextLength = evalContext,
            alreadyDownloaded = downloadedRepoIds.contains(dto.id)
        )

        return HfDiscoveredModel(
            repoId = dto.id,
            displayName = dto.id.substringAfterLast('/'),
            author = dto.author ?: dto.id.substringBefore('/', "community"),
            architecture = architecture,
            parameterBillions = paramsBillions,
            quantization = quantization,
            task = dto.pipelineTag ?: "text-generation",
            license = license,
            contextLength = contextLength,
            isGated = isGated,
            downloads = dto.downloads,
            likes = dto.likes,
            files = repoFiles,
            selectedRuntimeFile = selectedFile,
            runtimeFormat = runtimeFormat,
            requiresConversion = requiresConversion,
            conversionExplanation = conversionExplanation,
            modelCardExcerpt = readmeExcerpt,
            spec = spec,
            compatibility = compat
        )
    }

    fun matchesFilter(model: HfDiscoveredModel, filter: ModelSearchQuery): Boolean {
        if (filter.liteRtLmOnly && model.runtimeFormat != RuntimeFormatSupport.LITERT_LM) {
            return false
        }
        if (filter.architecture.isNotBlank() &&
            !model.architecture.contains(filter.architecture, ignoreCase = true) &&
            !model.repoId.contains(filter.architecture, ignoreCase = true)
        ) {
            return false
        }
        if (filter.quantizationFilter.isNotBlank() &&
            !model.quantization.contains(filter.quantizationFilter, ignoreCase = true)
        ) {
            return false
        }
        if (filter.taskFilter.isNotBlank() &&
            !model.task.contains(filter.taskFilter, ignoreCase = true)
        ) {
            return false
        }
        if (filter.licenseFilter.isNotBlank() &&
            !model.license.contains(filter.licenseFilter, ignoreCase = true)
        ) {
            return false
        }
        return when (filter.paramSizeFilter) {
            ParamSizeFilter.ALL -> true
            ParamSizeFilter.UP_TO_1B -> model.parameterBillions <= 1.05
            ParamSizeFilter.ONE_TO_4B -> model.parameterBillions > 1.05 && model.parameterBillions <= 4.2
            ParamSizeFilter.FOUR_TO_8B -> model.parameterBillions > 4.2 && model.parameterBillions <= 8.5
            ParamSizeFilter.EIGHT_TO_14B -> model.parameterBillions > 8.5 && model.parameterBillions <= 14.5
            ParamSizeFilter.THIRTY_TWO_B -> model.parameterBillions >= 28.0
        }
    }

    private fun ggufMobilePriority(fileName: String): Int {
        val lower = fileName.lowercase(Locale.US)
        return when {
            lower.contains("q4_k_m") -> 0
            lower.contains("q4_0") -> 1
            lower.contains("iq4_xs") || lower.contains("q4_k_s") -> 2
            lower.contains("q5_k_m") || lower.contains("q5_0") -> 3
            lower.contains("q3_k_m") -> 4
            lower.contains("q8_0") -> 5
            else -> 6
        }
    }

    private fun inferParameterBillions(dto: HfModelSummaryDto, selectedFile: HfRepoFile?): Double {
        val primaryText = "${dto.id} ${selectedFile?.fileName.orEmpty()}"
        val bRegex = Regex("""(\d+(?:\.\d+)?)\s*[bB]\b""")
        bRegex.find(primaryText)?.groupValues?.getOrNull(1)?.toDoubleOrNull()?.let { return it }

        val eRegex = Regex("""[eE](\d+(?:\.\d+)?)[bB]\b""")
        eRegex.find(primaryText)?.groupValues?.getOrNull(1)?.toDoubleOrNull()?.let { return it }

        val mRegex = Regex("""(\d+(?:\.\d+)?)\s*[mM]\b""")
        mRegex.find(primaryText)?.groupValues?.getOrNull(1)?.toDoubleOrNull()?.let { return it / 1000.0 }

        dto.safetensors?.total?.let { total ->
            if (total > 0L) return total / 1_000_000_000.0
        }

        val tagText = dto.tags.joinToString(" ")
        bRegex.find(tagText)?.groupValues?.getOrNull(1)?.toDoubleOrNull()?.let { return it }

        val sizeBytes = selectedFile?.sizeBytes ?: 0L
        return if (sizeBytes > 0L) {
            (sizeBytes / (0.65 * 1_000_000_000.0)).coerceAtLeast(0.25)
        } else 1.0
    }

    private fun inferQuantization(dto: HfModelSummaryDto, selectedFile: HfRepoFile?): String {
        val hay = "${selectedFile?.fileName.orEmpty()} ${dto.id} ${dto.tags.joinToString(" ")}".lowercase(Locale.US)
        return when {
            hay.contains("q4_k_m") -> "Q4_K_M"
            hay.contains("q4_k_s") -> "Q4_K_S"
            hay.contains("q4_0") -> "Q4_0"
            hay.contains("q5_k_m") -> "Q5_K_M"
            hay.contains("q8_0") -> "Q8_0"
            hay.contains("int4") || hay.contains("q4") || hay.contains("wi4") -> "INT4 / Q4"
            hay.contains("int8") || hay.contains("q8") -> "INT8 / Q8"
            hay.contains("fp16") || hay.contains("f16") -> "FP16"
            hay.contains("bf16") -> "BF16"
            hay.contains("litert") -> "INT4 (LiteRT-LM)"
            else -> "Mixed / Auto"
        }
    }

    private fun inferArchitecture(dto: HfModelSummaryDto): String {
        dto.config?.architectures?.firstOrNull()?.let { return it }
        dto.config?.modelType?.let { return it.replaceFirstChar { c -> c.uppercase() } }
        val idLower = dto.id.lowercase(Locale.US)
        return when {
            idLower.contains("gemma") -> "Gemma"
            idLower.contains("qwen") -> "Qwen"
            idLower.contains("llama") -> "Llama"
            idLower.contains("phi") -> "Phi"
            idLower.contains("mistral") -> "Mistral"
            idLower.contains("smollm") -> "SmolLM"
            idLower.contains("deepseek") -> "DeepSeek"
            else -> "Transformer"
        }
    }

    private fun extractLicense(dto: HfModelSummaryDto): String {
        val raw = dto.cardData?.license
        if (raw is String && raw.isNotBlank()) return raw
        if (raw is List<*>) return raw.filterIsInstance<String>().joinToString(", ").ifBlank { "Check Model Card" }
        val tagLicense = dto.tags.firstOrNull { it.startsWith("license:") }?.removePrefix("license:")
        return tagLicense ?: "Check Model Card"
    }

    private fun inferContextLengthFromText(text: String): Int? {
        val match = Regex("""(\d+)\s*[kK]\b""").find(text)
        val k = match?.groupValues?.getOrNull(1)?.toIntOrNull()
        return if (k != null && k in 1..128) k * 1024 else null
    }
}
