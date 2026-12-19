package com.example.huggingface

import com.example.hardware.CompatibilityReport
import com.example.hardware.ModelSpecForCompatibility
import com.example.hardware.RuntimeFormatSupport
import com.squareup.moshi.Json
import com.squareup.moshi.JsonClass

@JsonClass(generateAdapter = true)
data class HfModelSummaryDto(
    val id: String,
    val author: String? = null,
    val downloads: Long = 0,
    val likes: Long = 0,
    val trendingScore: Double? = null,
    val lastModified: String? = null,
    @Json(name = "pipeline_tag") val pipelineTag: String? = null,
    @Json(name = "library_name") val libraryName: String? = null,
    val tags: List<String> = emptyList(),
    val gated: Any? = null,
    val private: Boolean = false,
    val siblings: List<HfSiblingDto> = emptyList(),
    val cardData: HfCardDataDto? = null,
    val config: HfConfigDto? = null,
    val safetensors: HfSafetensorsDto? = null,
    val gguf: HfGgufMetadataDto? = null
)

@JsonClass(generateAdapter = true)
data class HfGgufMetadataDto(
    val total: Long? = null,
    val architecture: String? = null,
    @Json(name = "context_length") val contextLength: Int? = null,
    @Json(name = "file_type") val fileType: Int? = null
)

@JsonClass(generateAdapter = true)
data class HfSiblingDto(
    val rfilename: String,
    val size: Long? = null,
    val lfs: HfLfsDto? = null
)

@JsonClass(generateAdapter = true)
data class HfLfsDto(
    val sha256: String? = null,
    val oid: String? = null,
    val size: Long? = null
)

@JsonClass(generateAdapter = true)
data class HfTreeLfsDto(
    val oid: String? = null,
    val sha256: String? = null,
    val size: Long? = null
)

@JsonClass(generateAdapter = true)
data class HfTreeEntryDto(
    val type: String = "file",
    val oid: String? = null,
    val size: Long? = null,
    val path: String = "",
    val lfs: HfTreeLfsDto? = null
)

@JsonClass(generateAdapter = true)
data class HfCardDataDto(
    val license: Any? = null,
    @Json(name = "base_model") val baseModel: Any? = null
)

@JsonClass(generateAdapter = true)
data class HfConfigDto(
    val architectures: List<String>? = null,
    @Json(name = "model_type") val modelType: String? = null,
    @Json(name = "max_position_embeddings") val maxPositionEmbeddings: Int? = null
)

@JsonClass(generateAdapter = true)
data class HfSafetensorsDto(
    val total: Long? = null
)

@JsonClass(generateAdapter = true)
data class HfCachedSearchEntry(
    val cacheKey: String,
    val cachedAtMs: Long,
    val dtos: List<HfModelSummaryDto>,
    val nextPageUrls: List<String>
)

@JsonClass(generateAdapter = true)
data class HfCachedDetailEntry(
    val repoId: String,
    val cachedAtMs: Long,
    val dto: HfModelSummaryDto,
    val readmeExcerpt: String? = null
)

@JsonClass(generateAdapter = true)
data class HfCachedTreeEntry(
    val repoId: String,
    val cachedAtMs: Long,
    val entries: List<HfTreeEntryDto>
)

data class HfRepoFile(
    val fileName: String,
    val sizeBytes: Long,
    val sha256: String?,
    val isRunnableLiteRtLm: Boolean,
    val isWebOrNpuSpecific: Boolean,
    val formatLabel: String,
    val isRunnableGguf: Boolean = false,
    val quantizationLabel: String? = null
)

data class HfDiscoveredModel(
    val repoId: String,
    val displayName: String,
    val author: String,
    val architecture: String,
    val parameterBillions: Double?,
    val quantization: String,
    val task: String,
    val license: String,
    val contextLength: Int?,
    val isGated: Boolean,
    val gatedStatus: String,
    val downloads: Long,
    val likes: Long,
    val trendingScore: Double? = null,
    val lastModified: String? = null,
    val tags: List<String> = emptyList(),
    val files: List<HfRepoFile>,
    val selectedRuntimeFile: HfRepoFile?,
    val runtimeFormat: RuntimeFormatSupport,
    val requiresConversion: Boolean,
    val conversionExplanation: String?,
    val modelCardExcerpt: String?,
    val hasDetailedFileSizes: Boolean = false,
    val isCachedResult: Boolean = false,
    val isSupportedForDevice: Boolean = true,
    val unsupportedReason: String? = null,
    val hasSplitOnlyFiles: Boolean = false,
    val spec: ModelSpecForCompatibility,
    val compatibility: CompatibilityReport? = null,
    val companionMmprojFiles: List<HfRepoFile> = emptyList(),
    val selectedMmprojFile: HfRepoFile? = null
)

enum class ModelSortOption(val label: String, val apiSortValue: String) {
    DOWNLOADS("Most Downloaded", "downloads"),
    LIKES("Most Liked", "likes"),
    TRENDING("Trending", "trendingScore"),
    RECENT("Recently Updated", "lastModified")
}

enum class ModelFamilyFilter(val label: String, val apiSearchTerm: String?) {
    ALL("All Families", null),
    LLAMA("Llama", "Llama"),
    MINISTRAL("Ministral", "Ministral"),
    QWEN("Qwen", "Qwen"),
    GEMMA("Gemma", "Gemma"),
    PHI("Phi", "Phi"),
    SMOLLM("SmolLM", "SmolLM"),
    UNCENSORED_UNDER_7B("Uncensored <7B", "uncensored")
}

data class ModelSearchQuery(
    val query: String = "",
    val familyFilter: ModelFamilyFilter = ModelFamilyFilter.ALL,
    val uncensoredOnly: Boolean = false,
    val sortOption: ModelSortOption = ModelSortOption.DOWNLOADS,
    val architecture: String = "",
    val paramSizeFilter: ParamSizeFilter = ParamSizeFilter.ALL,
    val quantizationFilter: String = "",
    val taskFilter: String = "",
    val licenseFilter: String = ""
)

enum class ParamSizeFilter(val label: String) {
    ALL("All Sizes"),
    UP_TO_1B("<= 1B"),
    ONE_TO_4B("1B - 4B"),
    UNDER_7B("< 7B"),
    FOUR_TO_8B("4B - 8B"),
    EIGHT_TO_14B("8B - 14B"),
    THIRTY_TWO_B("32B+")
}
