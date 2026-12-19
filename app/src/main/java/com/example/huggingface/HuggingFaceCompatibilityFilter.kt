package com.example.huggingface

import com.example.hardware.CompatibilityTier
import com.example.hardware.DeviceHardwareSnapshot
import com.example.hardware.ModelCompatibilityManager
import com.example.hardware.ModelSpecForCompatibility
import com.example.hardware.RuntimeFormatSupport
import com.example.inference.GgufMetadataReader
import java.util.Locale

/**
 * Inspects Hugging Face repository metadata and real files (/tree/main) to identify
 * runnable text-generation LiteRT-LM (.litertlm) and llama.cpp (.gguf) artifacts:
 * - Strictly hides non-text-generation models (TTS, image, video, audio, embeddings, diffusion).
 * - Extracts real parameter counts from gguf.total / safetensors.total / base_model / repo name.
 * - Excludes mmproj & imatrix files; detects split-only GGUF repos cleanly.
 * - Synchronizes card weight size, selected file, and quantization label so numbers never disagree.
 * - Ranks supported 1B–5B models first in every search, then other supported models, then
 *   unsupported/oversized text-generation models with an explicit reason.
 */
class HuggingFaceCompatibilityFilter(
    private val compatibilityManager: ModelCompatibilityManager
) {

    fun analyzeModel(
        dto: HfModelSummaryDto,
        hardware: DeviceHardwareSnapshot,
        downloadedRepoIds: Set<String> = emptySet(),
        readmeExcerpt: String? = null,
        preferredFileName: String? = null,
        isCachedResult: Boolean = false
    ): HfDiscoveredModel {
        val splitGgufSiblings = dto.siblings.filter { isSplitGgufFile(it.rfilename) }

        val companionMmprojFiles = dto.siblings
            .filter { it.rfilename.isNotBlank() && isMmprojFile(it.rfilename) }
            .filter { it.rfilename.lowercase(Locale.US).endsWith(".gguf") && !isSplitGgufFile(it.rfilename) }
            .map { sibling ->
                val name = sibling.rfilename
                val size = sibling.lfs?.size ?: sibling.size ?: 0L
                val sha = sibling.lfs?.sha256 ?: sibling.lfs?.oid
                HfRepoFile(
                    fileName = name,
                    sizeBytes = size,
                    sha256 = sha,
                    isRunnableLiteRtLm = false,
                    isWebOrNpuSpecific = false,
                    formatLabel = "Vision Projector (mmproj)",
                    isRunnableGguf = false,
                    quantizationLabel = parseQuantizationFromText(name) ?: "MMPROJ"
                )
            }
            .sortedWith(
                compareBy<HfRepoFile> { mmprojPriority(it.fileName) }
                    .thenBy { it.sizeBytes.takeIf { s -> s > 0L } ?: Long.MAX_VALUE }
            )

        val rawFiles = dto.siblings
            .filter { it.rfilename.isNotBlank() }
            .filterNot { sibling ->
                val lower = sibling.rfilename.lowercase(Locale.US)
                isMmprojFile(lower) || isSplitGgufFile(lower) || lower.contains("imatrix")
            }
            .map { sibling ->
                val name = sibling.rfilename
                val lower = name.lowercase(Locale.US)
                val size = sibling.lfs?.size ?: sibling.size ?: 0L
                val sha = sibling.lfs?.sha256 ?: sibling.lfs?.oid
                val isWebOrNpu = lower.contains("-web") ||
                    lower.contains("tensor_g") ||
                    lower.contains("mediatek") ||
                    lower.contains("qualcomm_npu") ||
                    lower.contains(".qnn.")
                val isLiteRtLm = lower.endsWith(".litertlm") && !isWebOrNpu
                val isRunnableGguf = lower.endsWith(".gguf")
                val quantLabel = when {
                    isRunnableGguf -> parseQuantizationFromText(name) ?: "GGUF"
                    isLiteRtLm -> parseQuantizationFromText(name) ?: "LiteRT-LM"
                    else -> null
                }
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
                    isRunnableGguf = isRunnableGguf,
                    quantizationLabel = quantLabel
                )
            }

        val architecture = inferArchitecture(dto)
        val license = extractLicense(dto)
        val (isGated, gatedStatus) = extractGatedStatus(dto.gated)
        val alreadyDownloaded = downloadedRepoIds.contains(dto.id)

        val allRunnableLiteRt = rawFiles
            .filter { it.isRunnableLiteRtLm }
            .sortedBy { it.sizeBytes.takeIf { s -> s > 0 } ?: Long.MAX_VALUE }

        val allRunnableGguf = rawFiles
            .filter { it.isRunnableGguf }
            .sortedWith(
                compareBy<HfRepoFile> { ggufMobilePriority(it.fileName) }
                    .thenBy { it.sizeBytes.takeIf { s -> s > 0 } ?: Long.MAX_VALUE }
            )

        val hasSplitOnlyFiles = allRunnableGguf.isEmpty() &&
            allRunnableLiteRt.isEmpty() &&
            splitGgufSiblings.isNotEmpty()

        val candidateRunnable = allRunnableLiteRt + allRunnableGguf
        val fittingRunnable = candidateRunnable.filter { file ->
            if (file.sizeBytes <= 0L) return@filter false
            val report = evaluateCandidateFile(
                dto = dto,
                file = file,
                architecture = architecture,
                isGated = isGated,
                readmeExcerpt = readmeExcerpt,
                hardware = hardware,
                alreadyDownloaded = alreadyDownloaded
            )
            report.tier != CompatibilityTier.RED && report.canDownload && report.canRunOnDevice
        }

        val fittingLiteRt = fittingRunnable.filter { it.isRunnableLiteRtLm }
        val fittingGguf = fittingRunnable.filter { it.isRunnableGguf }

        // Only expose fitting runnable files when at least one fits, so every clickable
        // quantization chip on the card is runnable and matches the displayed weight size.
        val exposedFiles = if (fittingRunnable.isNotEmpty()) {
            val fittingNames = fittingRunnable.map { it.fileName }.toSet()
            rawFiles.filter { file ->
                if (file.isRunnableLiteRtLm || file.isRunnableGguf) {
                    fittingNames.contains(file.fileName)
                } else {
                    true
                }
            }
        } else {
            rawFiles
        }

        val preferred = preferredFileName?.let { target ->
            fittingRunnable.firstOrNull { it.fileName == target }
                ?: candidateRunnable.firstOrNull { it.fileName == target }
        }
        val selectedFile = preferred
            ?: fittingLiteRt.firstOrNull()
            ?: fittingGguf.firstOrNull()
            ?: allRunnableLiteRt.firstOrNull()
            ?: allRunnableGguf.firstOrNull()

        val hasTask = rawFiles.any { it.fileName.endsWith(".task", ignoreCase = true) }
        val hasGguf = allRunnableGguf.isNotEmpty()
        val hasSafetensors = rawFiles.any { it.fileName.endsWith(".safetensors", ignoreCase = true) }

        val runtimeFormat = when {
            selectedFile?.isRunnableLiteRtLm == true -> RuntimeFormatSupport.LITERT_LM
            selectedFile?.isRunnableGguf == true -> RuntimeFormatSupport.GGUF
            hasGguf -> RuntimeFormatSupport.GGUF
            hasSplitOnlyFiles -> RuntimeFormatSupport.UNSUPPORTED
            hasTask -> RuntimeFormatSupport.MEDIAPIPE_TASK
            hasSafetensors -> RuntimeFormatSupport.SAFETENSORS
            dto.tags.any { it.contains("litert", ignoreCase = true) } && rawFiles.isEmpty() ->
                RuntimeFormatSupport.LITERT_LM
            dto.tags.any { it.contains("gguf", ignoreCase = true) } && rawFiles.isEmpty() ->
                RuntimeFormatSupport.GGUF
            else -> RuntimeFormatSupport.UNSUPPORTED
        }

        val isNonTextGen = isNonTextGenerationModel(dto)
        val effectiveFormat = if (!isNonTextGen) runtimeFormat else RuntimeFormatSupport.UNSUPPORTED
        val requiresConversion = !effectiveFormat.directlyRunnableOnDevice

        val paramsBillions = inferParameterBillions(dto, selectedFile)
        // Always derive quantization & weightSize strictly from selectedFile so they never diverge
        val quantization = inferQuantization(dto, selectedFile)
        val contextLength = dto.gguf?.contextLength
            ?: dto.config?.maxPositionEmbeddings
            ?: inferContextLengthFromText("${dto.id} ${selectedFile?.fileName.orEmpty()} ${readmeExcerpt.orEmpty()}")

        val weightSize = selectedFile?.sizeBytes?.takeIf { it > 0L } ?: 0L

        val hasDetailedSizes = rawFiles.any {
            (it.isRunnableLiteRtLm || it.isRunnableGguf) && it.sizeBytes > 0L
        } || (rawFiles.isNotEmpty() && rawFiles.any { it.sizeBytes > 0L })

        val supportsGpu = effectiveFormat == RuntimeFormatSupport.LITERT_LM &&
            selectedFile?.isRunnableLiteRtLm == true &&
            !selectedFile.fileName.contains("cpu_only", ignoreCase = true)

        val evalContext = (contextLength ?: 2048).coerceIn(1024, 2048)

        val spec = ModelSpecForCompatibility(
            modelId = dto.id,
            displayName = dto.id.substringAfterLast('/'),
            architecture = architecture,
            parameterBillions = paramsBillions,
            quantization = quantization,
            weightSizeBytes = weightSize,
            contextLength = evalContext,
            runtimeFormat = effectiveFormat,
            primaryArtifactName = selectedFile?.fileName,
            requiresConversion = requiresConversion,
            supportsGpuBackend = supportsGpu,
            isGated = isGated
        )

        val compat = compatibilityManager.evaluate(
            model = spec,
            hardware = hardware,
            targetContextLength = evalContext,
            alreadyDownloaded = alreadyDownloaded
        )

        val selectedMmproj = selectBestCompanionMmproj(companionMmprojFiles, selectedFile, hardware)
        val runtimeArchUnsupportedReason = if (effectiveFormat == RuntimeFormatSupport.GGUF) {
            GgufMetadataReader.checkRuntimeArchitectureSupport(dto.gguf?.architecture, dto.id)
        } else null

        val unsupportedReason: String? = when {
            isNonTextGen ->
                "Non-text-generation model (${dto.pipelineTag ?: architecture}) is not supported for LLM chat."
            hasSplitOnlyFiles ->
                "Split multi-part GGUF files (${splitGgufSiblings.size} parts) are not supported; choose a single-file GGUF repo."
            runtimeArchUnsupportedReason != null ->
                runtimeArchUnsupportedReason
            !effectiveFormat.directlyRunnableOnDevice -> when (effectiveFormat) {
                RuntimeFormatSupport.SAFETENSORS ->
                    "Raw Safetensors weights cannot execute directly; choose a .litertlm or .gguf repo."
                RuntimeFormatSupport.MEDIAPIPE_TASK ->
                    "Legacy .task archive; choose a .litertlm or .gguf model instead."
                else ->
                    "No compatible standalone .litertlm or .gguf file found in this repository."
            }
            selectedFile == null ->
                "No runnable single-file .litertlm or .gguf file found."
            selectedFile.sizeBytes <= 0L ->
                "File size could not be verified from Hugging Face metadata."
            compat.tier == CompatibilityTier.RED || !compat.canDownload || !compat.canRunOnDevice ->
                compat.reasons.firstOrNull() ?: "Does not fit this device's physical RAM or storage."
            else -> null
        }

        val isSupportedForDevice = unsupportedReason == null

        val conversionExplanation = unsupportedReason ?: when (effectiveFormat) {
            RuntimeFormatSupport.GGUF -> if (selectedMmproj != null) {
                "Runs via on-device llama.cpp + Vision (${selectedMmproj.fileName.substringAfterLast('/')})."
            } else {
                "Runs via on-device llama.cpp engine."
            }
            RuntimeFormatSupport.LITERT_LM -> "Runs via on-device LiteRT-LM engine."
            else -> null
        }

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
            gatedStatus = gatedStatus,
            downloads = dto.downloads,
            likes = dto.likes,
            trendingScore = dto.trendingScore,
            lastModified = dto.lastModified,
            tags = dto.tags,
            files = exposedFiles,
            selectedRuntimeFile = selectedFile,
            runtimeFormat = effectiveFormat,
            requiresConversion = requiresConversion,
            conversionExplanation = conversionExplanation,
            modelCardExcerpt = readmeExcerpt,
            hasDetailedFileSizes = hasDetailedSizes,
            isCachedResult = isCachedResult,
            isSupportedForDevice = isSupportedForDevice,
            unsupportedReason = unsupportedReason,
            hasSplitOnlyFiles = hasSplitOnlyFiles,
            spec = spec,
            compatibility = compat,
            companionMmprojFiles = companionMmprojFiles,
            selectedMmprojFile = selectedMmproj
        )
    }

    fun selectRuntimeFile(
        model: HfDiscoveredModel,
        file: HfRepoFile,
        hardware: DeviceHardwareSnapshot,
        downloadedRepoIds: Set<String> = emptySet()
    ): HfDiscoveredModel {
        val quant = file.quantizationLabel ?: parseQuantizationFromText(file.fileName) ?: model.quantization
        val weightSize = file.sizeBytes.takeIf { it > 0L } ?: 0L
        val format = when {
            file.isRunnableLiteRtLm -> RuntimeFormatSupport.LITERT_LM
            file.isRunnableGguf -> RuntimeFormatSupport.GGUF
            else -> model.runtimeFormat
        }
        val supportsGpu = format == RuntimeFormatSupport.LITERT_LM &&
            !file.fileName.contains("cpu_only", ignoreCase = true)
        val updatedSpec = model.spec.copy(
            quantization = quant,
            weightSizeBytes = weightSize,
            runtimeFormat = format,
            primaryArtifactName = file.fileName,
            requiresConversion = !format.directlyRunnableOnDevice,
            supportsGpuBackend = supportsGpu
        )
        val compat = compatibilityManager.evaluate(
            model = updatedSpec,
            hardware = hardware,
            targetContextLength = updatedSpec.contextLength,
            alreadyDownloaded = downloadedRepoIds.contains(model.repoId)
        )
        val unsupportedReason = when {
            !format.directlyRunnableOnDevice -> "Unsupported runtime format (${format.label})."
            weightSize <= 0L -> "File size unavailable."
            compat.tier == CompatibilityTier.RED || !compat.canDownload || !compat.canRunOnDevice ->
                compat.reasons.firstOrNull() ?: "Selected quantization does not fit this device."
            else -> null
        }
        return model.copy(
            quantization = quant,
            selectedRuntimeFile = file,
            runtimeFormat = format,
            requiresConversion = !format.directlyRunnableOnDevice,
            isSupportedForDevice = unsupportedReason == null,
            unsupportedReason = unsupportedReason,
            spec = updatedSpec,
            compatibility = compat
        )
    }

    fun isDiscoverableAndCompatible(model: HfDiscoveredModel): Boolean {
        if (!model.isSupportedForDevice) return false
        if (!model.runtimeFormat.directlyRunnableOnDevice) return false
        val selected = model.selectedRuntimeFile ?: return false
        if (selected.sizeBytes <= 0L) return false
        val compat = model.compatibility ?: return false
        return compat.canDownload && compat.canRunOnDevice && compat.tier != CompatibilityTier.RED
    }

    /**
     * Determines whether a text-generation GGUF / LiteRT-LM repo should appear in search results
     * (either as supported or marked Unsupported with reason). Non-text-gen repos are ALWAYS hidden.
     */
    fun isTextGenGgufOrLiteRtCandidate(dto: HfModelSummaryDto): Boolean {
        if (isNonTextGenerationModel(dto)) return false
        val hasGgufOrLiteRtFile = dto.siblings.any { sibling ->
            val lower = sibling.rfilename.lowercase(Locale.US)
            (lower.endsWith(".gguf") && !isMmprojFile(lower)) || lower.endsWith(".litertlm")
        }
        val hasFormatTag = dto.tags.any { tag ->
            val t = tag.lowercase(Locale.US)
            t == "gguf" || t.contains("litert")
        }
        val nameHints = dto.id.contains("gguf", ignoreCase = true) ||
            dto.id.contains("litert", ignoreCase = true)
        return hasGgufOrLiteRtFile || hasFormatTag || nameHints
    }

    /**
     * Ranks search results so supported 1B–5B models appear first in EVERY search,
     * followed by other supported models (e.g. <1B or >5B on high-RAM devices),
     * followed by unsupported/oversized text-gen models marked "Unsupported" with reason.
     */
    fun searchRankBucket(model: HfDiscoveredModel): Int {
        if (!model.isSupportedForDevice) return 2
        val params = model.parameterBillions
        return if (params != null && params in 0.95..5.25) 0 else 1
    }

    fun matchesFilter(model: HfDiscoveredModel, filter: ModelSearchQuery): Boolean {
        if (filter.uncensoredOnly && !isUncensoredModel(model.repoId, model.tags)) {
            return false
        }
        if (filter.familyFilter != ModelFamilyFilter.ALL) {
            when (filter.familyFilter) {
                ModelFamilyFilter.UNCENSORED_UNDER_7B -> {
                    val isUncensored = isUncensoredModel(model.repoId, model.tags) ||
                        model.repoId.contains("dolphin", ignoreCase = true) ||
                        model.repoId.contains("heretic", ignoreCase = true)
                    val under7b = model.parameterBillions == null || model.parameterBillions < 7.05
                    if (!isUncensored || !under7b) return false
                }
                else -> {
                    val key = filter.familyFilter.apiSearchTerm.orEmpty()
                    val hay = "${model.repoId} ${model.displayName} ${model.architecture}"
                    if (key.isNotBlank() && !hay.contains(key, ignoreCase = true)) {
                        return false
                    }
                }
            }
        }
        if (filter.architecture.isNotBlank() &&
            !model.architecture.contains(filter.architecture, ignoreCase = true) &&
            !model.repoId.contains(filter.architecture, ignoreCase = true)
        ) {
            return false
        }
        if (filter.quantizationFilter.isNotBlank()) {
            val matchesModelQuant = model.quantization.contains(filter.quantizationFilter, ignoreCase = true)
            val matchesAnyFileQuant = model.files.any {
                (it.isRunnableGguf || it.isRunnableLiteRtLm) &&
                    (it.quantizationLabel?.contains(filter.quantizationFilter, ignoreCase = true) == true ||
                        it.fileName.contains(filter.quantizationFilter, ignoreCase = true))
            }
            if (!matchesModelQuant && !matchesAnyFileQuant) {
                return false
            }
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
        val params = model.parameterBillions
        return when (filter.paramSizeFilter) {
            ParamSizeFilter.ALL -> true
            ParamSizeFilter.UP_TO_1B -> params == null || params <= 1.05
            ParamSizeFilter.ONE_TO_4B -> params == null || (params > 1.05 && params <= 4.2)
            ParamSizeFilter.UNDER_7B -> params == null || params < 7.05
            ParamSizeFilter.FOUR_TO_8B -> params == null || (params > 4.2 && params <= 8.5)
            ParamSizeFilter.EIGHT_TO_14B -> params == null || (params > 8.5 && params <= 14.5)
            ParamSizeFilter.THIRTY_TWO_B -> params == null || params >= 28.0
        }
    }

    private fun evaluateCandidateFile(
        dto: HfModelSummaryDto,
        file: HfRepoFile,
        architecture: String,
        isGated: Boolean,
        readmeExcerpt: String?,
        hardware: DeviceHardwareSnapshot,
        alreadyDownloaded: Boolean
    ) = compatibilityManager.evaluate(
        model = ModelSpecForCompatibility(
            modelId = dto.id,
            displayName = dto.id.substringAfterLast('/'),
            architecture = architecture,
            parameterBillions = inferParameterBillions(dto, file),
            quantization = inferQuantization(dto, file),
            weightSizeBytes = file.sizeBytes,
            contextLength = (dto.gguf?.contextLength
                ?: dto.config?.maxPositionEmbeddings
                ?: inferContextLengthFromText("${dto.id} ${file.fileName} ${readmeExcerpt.orEmpty()}")
                ?: 2048).coerceIn(1024, 2048),
            runtimeFormat = if (file.isRunnableLiteRtLm) RuntimeFormatSupport.LITERT_LM else RuntimeFormatSupport.GGUF,
            primaryArtifactName = file.fileName,
            requiresConversion = false,
            supportsGpuBackend = file.isRunnableLiteRtLm && !file.fileName.contains("cpu_only", ignoreCase = true),
            isGated = isGated
        ),
        hardware = hardware,
        targetContextLength = (dto.gguf?.contextLength ?: dto.config?.maxPositionEmbeddings ?: 2048).coerceIn(1024, 2048),
        alreadyDownloaded = alreadyDownloaded
    )

    fun isNonTextGenerationModel(dto: HfModelSummaryDto): Boolean {
        val pipeline = dto.pipelineTag?.trim()?.lowercase(Locale.US)
        if (!pipeline.isNullOrBlank()) {
            if (UNSUPPORTED_PIPELINE_TAGS.contains(pipeline)) return true
            if (pipeline !in SUPPORTED_PIPELINE_TAGS) return true
        }
        val combinedText = buildString {
            append(dto.id.lowercase(Locale.US)).append(' ')
            append(dto.gguf?.architecture?.lowercase(Locale.US).orEmpty()).append(' ')
            append(dto.config?.modelType?.lowercase(Locale.US).orEmpty()).append(' ')
            append(dto.config?.architectures?.joinToString(" ")?.lowercase(Locale.US).orEmpty()).append(' ')
            append(dto.tags.joinToString(" ").lowercase(Locale.US))
        }
        return UNSUPPORTED_MODEL_KEYWORDS.any { kw -> combinedText.contains(kw) }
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

    private fun mmprojPriority(fileName: String): Int {
        val lower = fileName.lowercase(Locale.US)
        return when {
            lower.contains("q8_0") -> 0
            lower.contains("f16") || lower.contains("fp16") -> 1
            lower.contains("bf16") -> 2
            lower.contains("f32") -> 4
            else -> 3
        }
    }

    private fun selectBestCompanionMmproj(
        mmprojs: List<HfRepoFile>,
        selectedFile: HfRepoFile?,
        hardware: DeviceHardwareSnapshot
    ): HfRepoFile? {
        if (mmprojs.isEmpty() || selectedFile?.isRunnableGguf != true) return null
        val availRam = hardware.availablePhysicalRamBytes
        val fitting = mmprojs.filter { mm ->
            mm.sizeBytes <= 0L || selectedFile.sizeBytes <= 0L ||
                availRam <= 0L || (selectedFile.sizeBytes + mm.sizeBytes + 512L * 1024L * 1024L) <= availRam
        }
        return fitting.firstOrNull() ?: mmprojs.firstOrNull()
    }

    private fun inferParameterBillions(dto: HfModelSummaryDto, selectedFile: HfRepoFile?): Double? {
        // 1. Real Hugging Face GGUF metadata (authoritative when present)
        dto.gguf?.total?.takeIf { it > 0L }?.let { total ->
            return total / 1_000_000_000.0
        }

        // 2. Real Safetensors metadata
        dto.safetensors?.total?.takeIf { it > 0L }?.let { total ->
            return total / 1_000_000_000.0
        }

        // 3. Repo ID, selected file name, and base_model metadata
        val baseModelText = when (val bm = dto.cardData?.baseModel) {
            is String -> bm
            is List<*> -> bm.filterIsInstance<String>().joinToString(" ")
            else -> ""
        }
        val primaryText = "${dto.id} ${selectedFile?.fileName.orEmpty()} $baseModelText"
        extractParamFromText(primaryText)?.let { return it }

        // 4. Tags fallback
        val tagText = dto.tags.joinToString(" ")
        extractParamFromText(tagText)?.let { return it }

        return null
    }

    private fun extractParamFromText(text: String): Double? {
        // Match MoE like 8x7B
        val moeRegex = Regex("""(?:^|[-_/\s.])(\d+)\s*[xX]\s*(\d+(?:\.\d+)?)\s*[bB](?=$|[-_.\s/])""")
        moeRegex.find(text)?.let { m ->
            val experts = m.groupValues[1].toDoubleOrNull()
            val each = m.groupValues[2].toDoubleOrNull()
            if (experts != null && each != null && experts > 0 && each > 0) return experts * each
        }

        val bRegex = Regex("""(?:^|[-_/\s.])(\d+(?:\.\d+)?)\s*[bB](?=$|[-_.\s/])""")
        bRegex.find(text)?.groupValues?.getOrNull(1)?.toDoubleOrNull()?.let {
            if (it in 0.05..1000.0) return it
        }

        val eRegex = Regex("""(?:^|[-_/\s.])[eEaA](\d+(?:\.\d+)?)[bB](?=$|[-_.\s/])""")
        eRegex.find(text)?.groupValues?.getOrNull(1)?.toDoubleOrNull()?.let {
            if (it in 0.1..500.0) return it
        }

        val mRegex = Regex("""(?:^|[-_/\s.])(\d+(?:\.\d+)?)\s*[mM](?=$|[-_.\s/])""")
        mRegex.find(text)?.groupValues?.getOrNull(1)?.toDoubleOrNull()?.let {
            if (it in 50.0..999.0) return it / 1000.0
        }
        return null
    }

    private fun parseQuantizationFromText(text: String): String? {
        val hay = text.lowercase(Locale.US)
        val quantRegex = Regex("""(iq[1-4]_(?:xs|xxs|s|m|nl)|q[2-8]_(?:k_(?:s|m|l|xl)|[01]|k)|bf16|fp16|f16|f32|int4|int8|wi4|q4|q8)""")
        val match = quantRegex.find(hay)?.groupValues?.getOrNull(1)
        return match?.uppercase(Locale.US)
    }

    private fun inferQuantization(dto: HfModelSummaryDto, selectedFile: HfRepoFile?): String {
        val fromSelected = selectedFile?.quantizationLabel
        if (!fromSelected.isNullOrBlank()) return fromSelected
        val hay = "${selectedFile?.fileName.orEmpty()} ${dto.id} ${dto.tags.joinToString(" ")}"
        return parseQuantizationFromText(hay) ?: when {
            hay.contains("litert", ignoreCase = true) -> "LiteRT-LM"
            else -> "Unknown"
        }
    }

    private fun inferArchitecture(dto: HfModelSummaryDto): String {
        dto.gguf?.architecture?.takeIf { it.isNotBlank() }?.let { arch ->
            return arch.replaceFirstChar { c -> c.uppercase() }
        }
        dto.config?.architectures?.firstOrNull()?.let { return it }
        dto.config?.modelType?.let { return it.replaceFirstChar { c -> c.uppercase() } }
        val idLower = dto.id.lowercase(Locale.US)
        return when {
            idLower.contains("gemma") -> "Gemma"
            idLower.contains("qwen") -> "Qwen"
            idLower.contains("ministral") -> "Ministral"
            idLower.contains("llama") -> "Llama"
            idLower.contains("phi") -> "Phi"
            idLower.contains("smollm") -> "SmolLM"
            idLower.contains("mistral") -> "Mistral"
            idLower.contains("deepseek") -> "DeepSeek"
            else -> "Transformer"
        }
    }

    private fun extractLicense(dto: HfModelSummaryDto): String {
        val raw = dto.cardData?.license
        if (raw is String && raw.isNotBlank()) return raw
        if (raw is List<*>) return raw.filterIsInstance<String>().joinToString(", ").ifBlank { "Unknown" }
        val tagLicense = dto.tags.firstOrNull { it.startsWith("license:") }?.removePrefix("license:")
        return tagLicense?.takeIf { it.isNotBlank() } ?: "Unknown"
    }

    private fun extractGatedStatus(gated: Any?): Pair<Boolean, String> {
        return when (gated) {
            is Boolean -> if (gated) true to "Gated" else false to "Open"
            is String -> {
                val normalized = gated.trim().lowercase(Locale.US)
                when {
                    normalized.isBlank() || normalized == "false" -> false to "Open"
                    normalized == "auto" -> true to "Gated (Auto)"
                    normalized == "manual" -> true to "Gated (Manual)"
                    else -> true to "Gated"
                }
            }
            else -> false to "Open"
        }
    }

    private fun inferContextLengthFromText(text: String): Int? {
        val match = Regex("""(\d+)\s*[kK]\b""").find(text)
        val k = match?.groupValues?.getOrNull(1)?.toIntOrNull()
        return if (k != null && k in 1..128) k * 1024 else null
    }

    companion object {
        private val SPLIT_GGUF_REGEX = Regex(
            """(?:-\d{4,5}-of-\d{4,5}\.gguf|\.part\d+(?:of\d+)?\.gguf|\.gguf\.part\d+(?:of\d+)?|[_-]part[_-]?\d+[_-]of[_-]?\d+\.gguf|[_-]split[_-]?\d+[_-]of[_-]?\d+\.gguf)$""",
            RegexOption.IGNORE_CASE
        )

        val UNCENSORED_TERMS = listOf("uncensored", "unrestricted", "abliterated")

        fun isUncensoredModel(repoId: String, tags: List<String>): Boolean {
            val idLower = repoId.lowercase(Locale.US)
            if (UNCENSORED_TERMS.any { idLower.contains(it) }) return true
            return tags.any { tag ->
                val t = tag.lowercase(Locale.US)
                UNCENSORED_TERMS.any { t.contains(it) }
            }
        }

        fun isMmprojFile(fileName: String): Boolean {
            return fileName.lowercase(Locale.US).contains("mmproj")
        }

        fun isSplitGgufFile(fileName: String): Boolean {
            return SPLIT_GGUF_REGEX.containsMatchIn(fileName.trim())
        }

        private val SUPPORTED_PIPELINE_TAGS = setOf(
            "text-generation",
            "conversational",
            "image-text-to-text",
            "text2text-generation"
        )

        private val UNSUPPORTED_PIPELINE_TAGS = setOf(
            "text-to-image",
            "image-to-image",
            "unconditional-image-generation",
            "text-to-video",
            "image-to-video",
            "text-to-audio",
            "text-to-speech",
            "automatic-speech-recognition",
            "audio-to-audio",
            "audio-classification",
            "feature-extraction",
            "sentence-similarity",
            "image-classification",
            "object-detection",
            "image-segmentation",
            "depth-estimation",
            "video-classification",
            "zero-shot-image-classification",
            "fill-mask",
            "token-classification",
            "reinforcement-learning",
            "robotics",
            "any-to-any",
            "mask-generation",
            "document-question-answering"
        )

        private val UNSUPPORTED_MODEL_KEYWORDS = listOf(
            "whisper",
            "stable-diffusion",
            "sdxl",
            "flux",
            "kokoro",
            "bark",
            "musicgen",
            "parler-tts",
            "orpheus-tts",
            "cosyvoice",
            "chatterbox",
            "f5-tts",
            "dia-tts",
            "piper-tts",
            "fish-speech",
            "outetts",
            "spark-tts",
            "bge-",
            "nomic-embed",
            "jina-embeddings",
            "embeddinggemma",
            "qwen3-embedding",
            "bge-reranker",
            "reranker",
            "sentence-transformers",
            "clip-vit",
            "siglip",
            "yolo",
            "sam2",
            "wan2.",
            "hunyuanvideo",
            "ltx-video",
            "diffusers"
        )
    }
}
