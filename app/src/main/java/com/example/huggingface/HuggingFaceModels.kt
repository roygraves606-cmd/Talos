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
    @Json(name = "pipeline_tag") val pipelineTag: String? = null,
    @Json(name = "library_name") val libraryName: String? = null,
    val tags: List<String> = emptyList(),
    val gated: Any? = null,
    val private: Boolean = false,
    val siblings: List<HfSiblingDto> = emptyList(),
    val cardData: HfCardDataDto? = null,
    val config: HfConfigDto? = null,
    val safetensors: HfSafetensorsDto? = null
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
    val size: Long? = null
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

data class HfRepoFile(
    val fileName: String,
    val sizeBytes: Long,
    val sha256: String?,
    val isRunnableLiteRtLm: Boolean,
    val isWebOrNpuSpecific: Boolean,
    val formatLabel: String,
    val isRunnableGguf: Boolean = false
)

data class HfDiscoveredModel(
    val repoId: String,
    val displayName: String,
    val author: String,
    val architecture: String,
    val parameterBillions: Double,
    val quantization: String,
    val task: String,
    val license: String,
    val contextLength: Int?,
    val isGated: Boolean,
    val downloads: Long,
    val likes: Long,
    val files: List<HfRepoFile>,
    val selectedRuntimeFile: HfRepoFile?,
    val runtimeFormat: RuntimeFormatSupport,
    val requiresConversion: Boolean,
    val conversionExplanation: String?,
    val modelCardExcerpt: String?,
    val spec: ModelSpecForCompatibility,
    val compatibility: CompatibilityReport? = null
)

data class ModelSearchQuery(
    val query: String = "",
    val architecture: String = "",
    val paramSizeFilter: ParamSizeFilter = ParamSizeFilter.ALL,
    val quantizationFilter: String = "",
    val taskFilter: String = "",
    val licenseFilter: String = "",
    val liteRtLmOnly: Boolean = false
)

enum class ParamSizeFilter(val label: String) {
    ALL("All Sizes"),
    UP_TO_1B("<= 1B"),
    ONE_TO_4B("1B - 4B"),
    FOUR_TO_8B("4B - 8B"),
    EIGHT_TO_14B("8B - 14B"),
    THIRTY_TWO_B("32B+")
}
