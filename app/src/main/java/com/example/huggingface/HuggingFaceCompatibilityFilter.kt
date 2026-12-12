package com.example.huggingface

import com.example.hardware.DeviceHardwareSnapshot
import com.example.hardware.ModelCompatibilityManager
import com.example.hardware.ModelSpecForCompatibility
import com.example.hardware.RuntimeFormatSupport
import java.util.Locale

/**
 * Inspects Hugging Face repository metadata and files to strictly distinguish
 * directly runnable LiteRT-LM (.litertlm) models from raw safetensors/GGUF repos
 * that require workstation conversion before running on-device.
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
        val repoFiles = dto.siblings.map { sibling ->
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
            val formatLabel = when {
                lower.endsWith(".litertlm") && isWebOrNpu -> "LiteRT-LM (Web/SoC-Specific)"
                lower.endsWith(".litertlm") -> "LiteRT-LM Bundle"
                lower.endsWith(".task") -> "MediaPipe Task"
                lower.endsWith(".gguf") -> "GGUF"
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
                formatLabel = formatLabel
            )
        }

        val runnableLiteRtFiles = repoFiles
            .filter { it.isRunnableLiteRtLm }
            .sortedBy { it.sizeBytes.takeIf { s -> s > 0 } ?: Long.MAX_VALUE }

        val selectedFile = runnableLiteRtFiles.firstOrNull()
        val hasTask = repoFiles.any { it.fileName.endsWith(".task", ignoreCase = true) }
        val hasGguf = repoFiles.any { it.fileName.endsWith(".gguf", ignoreCase = true) }
        val hasSafetensors = repoFiles.any { it.fileName.endsWith(".safetensors", ignoreCase = true) }

        val runtimeFormat = when {
            selectedFile != null -> RuntimeFormatSupport.LITERT_LM
            hasTask -> RuntimeFormatSupport.MEDIAPIPE_TASK
            hasGguf -> RuntimeFormatSupport.GGUF
            hasSafetensors -> RuntimeFormatSupport.SAFETENSORS
            dto.tags.any { it.contains("litert", ignoreCase = true) } && repoFiles.isEmpty() ->
                RuntimeFormatSupport.LITERT_LM
            else -> RuntimeFormatSupport.UNSUPPORTED
        }

        val requiresConversion = !runtimeFormat.directlyRunnableOnLiteRtLm
        val conversionExplanation = if (requiresConversion) {
            when (runtimeFormat) {
                RuntimeFormatSupport.GGUF ->
                    "This repository contains GGUF weights. LiteRT-LM executes .litertlm bundles only; GGUF cannot be converted on-phone. Export from original PyTorch/Safetensors on a workstation with litert-torch + ai-edge-quantizer + litert_lm_builder."
                RuntimeFormatSupport.SAFETENSORS ->
                    "This repository contains raw Safetensors weights without a .litertlm bundle. Convert on a workstation using litert-torch, ai-edge-quantizer, and litert_lm_builder."
                RuntimeFormatSupport.MEDIAPIPE_TASK ->
                    "Contains a legacy .task bundle rather than a .litertlm archive. Provide or convert to a .litertlm file for LiteRT-LM."
                else ->
                    "No compatible .litertlm execution asset found in repository files."
            }
        } else null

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

        val weightSize = selectedFile?.sizeBytes?.takeIf { it > 0L }
            ?: repoFiles.filter {
                it.fileName.endsWith(".litertlm", true) ||
                    it.fileName.endsWith(".gguf", true) ||
                    it.fileName.endsWith(".safetensors", true)
            }.sumOf { it.sizeBytes }

        val supportsGpu = selectedFile?.let {
            !it.fileName.contains("cpu_only", ignoreCase = true)
        } ?: false

        val spec = ModelSpecForCompatibility(
            modelId = dto.id,
            displayName = dto.id.substringAfterLast('/'),
            architecture = architecture,
            parameterBillions = paramsBillions,
            quantization = quantization,
            weightSizeBytes = weightSize,
            contextLength = contextLength ?: 4096,
            runtimeFormat = runtimeFormat,
            primaryArtifactName = selectedFile?.fileName,
            requiresConversion = requiresConversion,
            supportsGpuBackend = supportsGpu,
            isGated = isGated
        )

        val compat = compatibilityManager.evaluate(
            model = spec,
            hardware = hardware,
            targetContextLength = (contextLength ?: 4096).coerceIn(1024, 8192),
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

    private fun inferParameterBillions(dto: HfModelSummaryDto, selectedFile: HfRepoFile?): Double {
        dto.safetensors?.total?.let { total ->
            if (total > 0L) return total / 1_000_000_000.0
        }
        val text = "${dto.id} ${selectedFile?.fileName.orEmpty()} ${dto.tags.joinToString(" ")}"
        val bRegex = Regex("""(\d+(?:\.\d+)?)\s*[bB]\b""")
        bRegex.find(text)?.groupValues?.getOrNull(1)?.toDoubleOrNull()?.let { return it }

        val eRegex = Regex("""[eE](\d+(?:\.\d+)?)[bB]\b""")
        eRegex.find(text)?.groupValues?.getOrNull(1)?.toDoubleOrNull()?.let { return it }

        val mRegex = Regex("""(\d+(?:\.\d+)?)\s*[mM]\b""")
        mRegex.find(text)?.groupValues?.getOrNull(1)?.toDoubleOrNull()?.let { return it / 1000.0 }

        val sizeBytes = selectedFile?.sizeBytes ?: 0L
        return if (sizeBytes > 0L) {
            (sizeBytes / (0.65 * 1_000_000_000.0)).coerceAtLeast(0.25)
        } else 1.0
    }

    private fun inferQuantization(dto: HfModelSummaryDto, selectedFile: HfRepoFile?): String {
        val hay = "${selectedFile?.fileName.orEmpty()} ${dto.id} ${dto.tags.joinToString(" ")}".lowercase(Locale.US)
        return when {
            hay.contains("q4_k_m") -> "Q4_K_M"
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
