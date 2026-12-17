package com.example.hardware

import java.util.Locale
import kotlin.math.roundToLong

enum class CompatibilityTier(val label: String) {
    GREEN("Compatible"),
    YELLOW("Caution (Slow / Tight)"),
    RED("Incompatible")
}

enum class RuntimeFormatSupport(
    val label: String,
    val directlyRunnableOnLiteRtLm: Boolean,
    val directlyRunnableOnLlamaCpp: Boolean = false
) {
    LITERT_LM("LiteRT-LM (.litertlm)", directlyRunnableOnLiteRtLm = true, directlyRunnableOnLlamaCpp = false),
    GGUF("GGUF (llama.cpp)", directlyRunnableOnLiteRtLm = false, directlyRunnableOnLlamaCpp = true),
    MEDIAPIPE_TASK("MediaPipe Task (.task)", directlyRunnableOnLiteRtLm = false, directlyRunnableOnLlamaCpp = false),
    SAFETENSORS("Safetensors (Convert to GGUF / LiteRT-LM)", directlyRunnableOnLiteRtLm = false, directlyRunnableOnLlamaCpp = false),
    UNSUPPORTED("Unsupported Format", directlyRunnableOnLiteRtLm = false, directlyRunnableOnLlamaCpp = false);

    val directlyRunnableOnDevice: Boolean
        get() = directlyRunnableOnLiteRtLm || directlyRunnableOnLlamaCpp
}

data class ModelSpecForCompatibility(
    val modelId: String,
    val displayName: String,
    val architecture: String,
    val parameterBillions: Double?,
    val quantization: String,
    val weightSizeBytes: Long,
    val contextLength: Int,
    val runtimeFormat: RuntimeFormatSupport,
    val primaryArtifactName: String?,
    val requiresConversion: Boolean,
    val supportsGpuBackend: Boolean,
    val isGated: Boolean = false
)

data class CompatibilityReport(
    val tier: CompatibilityTier,
    val canDownload: Boolean,
    val canRunOnDevice: Boolean,
    val weightSizeBytes: Long,
    val estimatedKvCacheBytes: Long,
    val estimatedRuntimeOverheadBytes: Long,
    val estimatedTotalRuntimeRamBytes: Long,
    val recommendedSafetyMarginBytes: Long,
    val requiredFreeStorageBytes: Long,
    val availablePhysicalRamBytes: Long,
    val totalPhysicalRamBytes: Long,
    val freeStorageBytes: Long,
    val recommendedBackend: InferenceBackendCapability,
    val reasons: List<String>,
    val warnings: List<String>,
    val policyApplied: String,
    val effectiveRamBudgetBytes: Long = availablePhysicalRamBytes
) {
    val estimatedTotalRuntimeRamGb: Double
        get() = estimatedTotalRuntimeRamBytes / DeviceHardwareSnapshot.BYTES_PER_GB
    val requiredFreeStorageGb: Double
        get() = requiredFreeStorageBytes / DeviceHardwareSnapshot.BYTES_PER_GB
}

data class DeviceModelCapacity(
    val nominalPhysicalRamGb: Int,
    val safeModelRamBudgetBytes: Long,
    val maxEstimatedWeightBytes: Long,
    val maxParameterTierLabel: String,
    val recommendedParameterRange: String,
    val bottleneckNote: String? = null
)

/**
 * Evaluates whether a model can be safely downloaded and executed on this device.
 * Accounts for Android reclaimable page-cache + mmap on GGUF models so fitting 1B–5B
 * models are not falsely labeled "Tight Fit", while strictly blocking models that exceed
 * physical RAM (excluding virtual/extended RAM) or lack free storage.
 */
class ModelCompatibilityManager {

    fun evaluate(
        model: ModelSpecForCompatibility,
        hardware: DeviceHardwareSnapshot,
        targetContextLength: Int = model.contextLength.coerceIn(1024, 2048),
        alreadyDownloaded: Boolean = false
    ): CompatibilityReport {
        val reasons = mutableListOf<String>()
        val warnings = mutableListOf<String>()
        var hasRealCaution = false

        val effectiveCtx = targetContextLength.coerceIn(1024, 4096)
        val knownParams = model.parameterBillions?.takeIf { it > 0.0 }
        val knownWeightBytes = model.weightSizeBytes.takeIf { it > 0L } ?: 0L

        val kvCacheBytes = if (knownParams != null) {
            estimateKvCacheBytes(knownParams, effectiveCtx, model.quantization)
        } else if (knownWeightBytes > 0L) {
            // Conservative KV estimate when params are unknown: ~6% of weight size capped at 256 MB
            (knownWeightBytes * 0.06).roundToLong().coerceIn(48L * MB, 256L * MB)
        } else 0L

        val runtimeOverheadBytes = when {
            knownWeightBytes <= 0L -> 0L
            knownParams != null -> estimateRuntimeOverheadBytes(knownParams)
            else -> 220L * MB
        }
        val totalRuntimeRamBytes = if (knownWeightBytes > 0L) {
            knownWeightBytes + kvCacheBytes + runtimeOverheadBytes
        } else 0L

        // Realistic mobile safety margin: 384 MB or 12% of runtime footprint kept free for Android OS
        val safetyMarginBytes = if (totalRuntimeRamBytes > 0L) {
            maxOf(384L * MB, (totalRuntimeRamBytes * 0.12).roundToLong())
        } else 0L
        val requiredTotalPhysicalRam = totalRuntimeRamBytes + safetyMarginBytes
        val requiredFreeStorage = if (alreadyDownloaded || knownWeightBytes <= 0L) {
            0L
        } else {
            (knownWeightBytes * 1.10).roundToLong() + 96L * MB
        }

        val bestBackend = when {
            model.runtimeFormat.directlyRunnableOnLlamaCpp -> InferenceBackendCapability.LLAMA_CPP
            model.supportsGpuBackend && hardware.supportedBackends.contains(InferenceBackendCapability.GPU) ->
                InferenceBackendCapability.GPU
            else -> InferenceBackendCapability.CPU
        }

        // 1. Runtime format advisory
        if (!model.runtimeFormat.directlyRunnableOnDevice) {
            warnings += "Format ${model.runtimeFormat.label} cannot run directly on LiteRT-LM or llama.cpp without conversion."
            hasRealCaution = true
        }

        // 2. Architecture / ABI check
        if (!hardware.cpuArchitecture.contains("64") && knownWeightBytes > 1_200L * MB) {
            reasons += "32-bit ABI (${hardware.cpuArchitecture}) cannot address large model weights safely."
        }

        // 3. Storage check (only when file size is known; never guess unknown size)
        if (!alreadyDownloaded && knownWeightBytes > 0L && hardware.freeStorageBytes < requiredFreeStorage) {
            reasons += "Insufficient free storage: needs ${formatBytes(requiredFreeStorage)}, available ${formatBytes(hardware.freeStorageBytes)}."
        } else if (!alreadyDownloaded && knownWeightBytes <= 0L) {
            warnings += "Download size is unknown; open Model Card to fetch file sizes."
        }

        val effectiveBudgetBytes = computeEffectiveRamBudgetBytes(hardware, model.runtimeFormat)
        val nominalRamGb = estimateNominalPhysicalRamGb(hardware.totalPhysicalRamBytes)

        // 4. Parameter tier policy enforcement
        val policyLabel = when {
            knownParams == null -> {
                "Policy Verified by File Size: Parameter count unavailable; checked via actual file size and physical RAM."
            }
            knownParams <= 1.05 -> {
                "Policy <=1B: Fast and lightweight on most Android devices."
            }
            knownParams <= 5.2 -> {
                "Policy 1B–5B: Recommended mobile range when runtime footprint fits physical RAM."
            }
            knownParams <= 8.5 -> {
                if (hardware.totalPhysicalRamBytes > 0L && hardware.totalPhysicalRamBytes < 5_200_000_000L) {
                    reasons += "5B–8B policy blocked: requires at least 6 GB physical RAM (device has ${formatBytes(hardware.totalPhysicalRamBytes)})."
                } else if (hardware.totalPhysicalRamBytes in 1L until 7_200_000_000L) {
                    warnings += "5B–8B inference on ~6 GB physical RAM has tight OS headroom; use Q3/Q4 quantization."
                    hasRealCaution = true
                }
                if (hardware.cpuCores < 6 && bestBackend != InferenceBackendCapability.GPU) {
                    warnings += "CPU execution on ${hardware.cpuCores} cores may run slowly for 5B–8B models."
                    hasRealCaution = true
                }
                if (hardware.thermalStatus.isThrottlingRisk) {
                    warnings += "Device thermal state is ${hardware.thermalStatus.label}; sustained 5B–8B inference may throttle."
                    hasRealCaution = true
                }
                "Policy 5B–8B: Evaluated by physical RAM (>=6 GB), storage, and thermal headroom."
            }
            knownParams <= 14.5 -> {
                if (nominalRamGb < 10 && hardware.totalPhysicalRamBytes < 9_600_000_000L) {
                    reasons += "8B–14B models typically require >=10 GB physical RAM; device has ${formatBytes(hardware.totalPhysicalRamBytes)}."
                }
                "Policy 8B–14B: Requires >=10 GB physical RAM and storage headroom."
            }
            knownParams < 32.0 -> {
                val minBytes = (knownParams * 0.85 * GB).roundToLong()
                if (hardware.totalPhysicalRamBytes < minBytes) {
                    reasons += "14B–32B model requires >=${formatBytes(minBytes)} physical RAM."
                }
                "Policy 14B–32B: Strict physical RAM validation."
            }
            knownParams <= 34.0 -> {
                val fortyGb = 40L * GB
                if (hardware.totalPhysicalRamBytes < fortyGb) {
                    reasons += "32B policy blocked: requires at least 40 GB physical RAM (device has ${formatBytes(hardware.totalPhysicalRamBytes)}; virtual/extended RAM does not qualify)."
                }
                warnings += "Note: 40 GB physical RAM is a minimum policy gate, not a guarantee of real-time 32B speed."
                "Policy 32B: Blocked unless physical RAM >= 40 GB and storage sufficient."
            }
            else -> {
                val minGreaterThan32 = maxOf(44L * GB, (knownParams * 1.35 * GB).roundToLong())
                if (hardware.totalPhysicalRamBytes < minGreaterThan32) {
                    reasons += ">32B policy blocked: requires at least ${formatBytes(minGreaterThan32)} physical RAM (device has ${formatBytes(hardware.totalPhysicalRamBytes)}; virtual RAM excluded)."
                }
                "Policy >32B: Stricter physical RAM (${formatBytes(minGreaterThan32)}+) evaluation."
            }
        }

        // 5. Physical RAM checks accounting for bounded reclaimable Android page cache + mmap
        if (knownWeightBytes > 0L) {
            val tightRamThreshold = (hardware.totalPhysicalRamBytes * 0.72).roundToLong()

            if (hardware.totalPhysicalRamBytes < totalRuntimeRamBytes) {
                reasons += "Physical RAM (${formatBytes(hardware.totalPhysicalRamBytes)}) is below estimated runtime footprint (${formatBytes(totalRuntimeRamBytes)})."
            } else if (effectiveBudgetBytes < totalRuntimeRamBytes) {
                reasons += "Available physical RAM (${formatBytes(hardware.availablePhysicalRamBytes)} free, ${formatBytes(effectiveBudgetBytes)} safe budget) is below ${formatBytes(totalRuntimeRamBytes)} runtime footprint."
            } else if (
                hardware.totalPhysicalRamBytes < requiredTotalPhysicalRam ||
                totalRuntimeRamBytes + safetyMarginBytes > effectiveBudgetBytes ||
                totalRuntimeRamBytes > tightRamThreshold
            ) {
                warnings += "RAM headroom is tight (${formatBytes(totalRuntimeRamBytes)} est. runtime vs ${formatBytes(effectiveBudgetBytes)} safe budget); close background apps if needed."
                hasRealCaution = true
            }
        }

        // 6. Thermal & low battery advisories
        if (hardware.thermalStatus.isThrottlingRisk && (knownParams == null || knownParams > 1.5)) {
            val msg = "Device is warm (${hardware.thermalStatus.label}); inference threads may be throttled."
            if (msg !in warnings) warnings += msg
            hasRealCaution = true
        }
        if (hardware.batteryLevelPercent < 15 && !hardware.isCharging && (knownParams ?: 0.0) > 1.5) {
            warnings += "Battery is low (${hardware.batteryLevelPercent}%); plug in charger for sustained inference."
            hasRealCaution = true
        }

        val tier = when {
            reasons.isNotEmpty() -> CompatibilityTier.RED
            hasRealCaution -> CompatibilityTier.YELLOW
            else -> CompatibilityTier.GREEN
        }

        val canDownload = reasons.isEmpty()
        val canRunOnDevice = tier != CompatibilityTier.RED && model.runtimeFormat.directlyRunnableOnDevice

        return CompatibilityReport(
            tier = tier,
            canDownload = canDownload,
            canRunOnDevice = canRunOnDevice,
            weightSizeBytes = knownWeightBytes,
            estimatedKvCacheBytes = kvCacheBytes,
            estimatedRuntimeOverheadBytes = runtimeOverheadBytes,
            estimatedTotalRuntimeRamBytes = totalRuntimeRamBytes,
            recommendedSafetyMarginBytes = safetyMarginBytes,
            requiredFreeStorageBytes = requiredFreeStorage,
            availablePhysicalRamBytes = hardware.availablePhysicalRamBytes,
            totalPhysicalRamBytes = hardware.totalPhysicalRamBytes,
            freeStorageBytes = hardware.freeStorageBytes,
            recommendedBackend = bestBackend,
            reasons = reasons,
            warnings = warnings,
            policyApplied = policyLabel,
            effectiveRamBudgetBytes = effectiveBudgetBytes
        )
    }

    fun calculateDeviceCapacity(hardware: DeviceHardwareSnapshot): DeviceModelCapacity {
        val nominalGb = estimateNominalPhysicalRamGb(hardware.totalPhysicalRamBytes)
        val safeBudget = computeEffectiveRamBudgetBytes(hardware, RuntimeFormatSupport.GGUF)
        val ramMaxWeight = when {
            safeBudget <= 0L -> 0L
            safeBudget < 1_024L * MB -> (safeBudget * 0.70).roundToLong()
            else -> (safeBudget * 0.80).roundToLong()
        }

        val storageMaxWeight = if (hardware.freeStorageBytes > 0L) {
            ((hardware.freeStorageBytes - 96L * MB).coerceAtLeast(0L) / 1.10).roundToLong()
        } else {
            Long.MAX_VALUE
        }
        val effectiveMaxWeight = minOf(ramMaxWeight, storageMaxWeight).coerceAtLeast(0L)

        val tierLabel = when {
            nominalGb >= 40 -> "32B+ Eligible"
            nominalGb >= 24 -> "14B–27B Eligible"
            nominalGb >= 12 -> "8B–14B Eligible"
            nominalGb >= 8 -> "Up to 7B–8B"
            nominalGb >= 6 -> "Up to 4B–5B"
            nominalGb >= 4 -> "Up to 1B–3B"
            else -> "<= 1B Only"
        }

        val paramRange = when {
            nominalGb >= 40 -> "Up to 32B+"
            nominalGb >= 24 -> "8B – 27B (Q4_K_M / LiteRT)"
            nominalGb >= 12 -> "4B – 12B (Q4_K_M / LiteRT)"
            nominalGb >= 8 -> "1B – 7B (Q4_K_M / LiteRT)"
            nominalGb >= 6 -> "1B – 4B (Q4_K_M / LiteRT)"
            nominalGb >= 4 -> "0.5B – 2B (Q4_K_M / LiteRT)"
            else -> "<= 1B (Q4 / LiteRT)"
        }

        val bottleneck = when {
            hardware.isLowMemorySystemFlag ->
                "System low-memory flag is active; close background apps before loading large weights."
            !hardware.cpuArchitecture.contains("64") && hardware.cpuArchitecture.isNotBlank() ->
                "32-bit ABI (${hardware.cpuArchitecture}) caps usable weights to ~1.2 GB."
            hardware.freeStorageBytes > 0L && storageMaxWeight < ramMaxWeight ->
                "Free storage (${formatBytes(hardware.freeStorageBytes)}) caps largest downloadable weight to ${formatBytes(storageMaxWeight)}."
            hardware.thermalStatus.isThrottlingRisk ->
                "Thermal state (${hardware.thermalStatus.label}) may reduce sustained tok/s."
            else -> null
        }

        return DeviceModelCapacity(
            nominalPhysicalRamGb = nominalGb,
            safeModelRamBudgetBytes = safeBudget,
            maxEstimatedWeightBytes = effectiveMaxWeight,
            maxParameterTierLabel = tierLabel,
            recommendedParameterRange = paramRange,
            bottleneckNote = bottleneck
        )
    }

    fun computeEffectiveRamBudgetBytes(
        hardware: DeviceHardwareSnapshot,
        runtimeFormat: RuntimeFormatSupport
    ): Long {
        val total = hardware.totalPhysicalRamBytes.coerceAtLeast(0L)
        if (total <= 0L) return 0L
        val avail = hardware.availablePhysicalRamBytes.coerceIn(0L, total)
        if (hardware.isLowMemorySystemFlag) return avail
        val reclaimableShare = if (runtimeFormat == RuntimeFormatSupport.GGUF) 0.24 else 0.18
        val maxShareCeiling = if (runtimeFormat == RuntimeFormatSupport.GGUF) 0.62 else 0.56
        val reclaimableCache = (total * reclaimableShare).roundToLong()
        val ceiling = (total * maxShareCeiling).roundToLong()
        return minOf(ceiling, avail + reclaimableCache).coerceAtLeast(avail)
    }

    fun estimateNominalPhysicalRamGb(totalPhysicalRamBytes: Long): Int {
        if (totalPhysicalRamBytes <= 0L) return 0
        val gb = totalPhysicalRamBytes / DeviceHardwareSnapshot.BYTES_PER_GB
        return when {
            gb >= 36.0 -> maxOf(40, kotlin.math.ceil(gb).toInt())
            gb >= 28.0 -> 32
            gb >= 21.0 -> 24
            gb >= 14.0 -> 16
            gb >= 10.3 -> 12
            gb >= 8.8 -> 10
            gb >= 6.8 -> 8
            gb >= 5.0 -> 6
            gb >= 3.3 -> 4
            gb >= 2.4 -> 3
            gb >= 1.6 -> 2
            else -> 1
        }
    }

    private fun estimateKvCacheBytes(
        parameterBillions: Double,
        contextLength: Int,
        quantization: String
    ): Long {
        val bytesPerToken = when {
            parameterBillions <= 0.7 -> 24_000L
            parameterBillions <= 1.6 -> 44_000L
            parameterBillions <= 2.5 -> 64_000L
            parameterBillions <= 4.5 -> 96_000L
            parameterBillions <= 9.0 -> 160_000L
            parameterBillions <= 15.0 -> 240_000L
            else -> 420_000L
        }
        val quantFactor = if (quantization.contains("fp16", true)) 1.25 else 1.0
        return (bytesPerToken * contextLength.toLong() * quantFactor).roundToLong()
    }

    private fun estimateRuntimeOverheadBytes(parameterBillions: Double): Long {
        val baseEngine = 140L * MB
        val tensorWorkspace = (parameterBillions * 45L * MB).roundToLong()
        return baseEngine + tensorWorkspace.coerceAtMost(1_600L * MB)
    }

    companion object {
        private const val MB = 1024L * 1024L
        private const val GB = 1024L * 1024L * 1024L

        fun formatBytes(bytes: Long): String {
            if (bytes <= 0L) return "0 B"
            if (bytes < 1024L) return "$bytes B"
            if (bytes < MB) {
                val kb = bytes / 1024.0
                return String.format(Locale.US, "%.0f KB", kb.coerceAtLeast(1.0))
            }
            val gb = bytes / (1024.0 * 1024.0 * 1024.0)
            return if (gb >= 1.0) {
                String.format(Locale.US, "%.2f GB", gb)
            } else {
                val mb = (bytes / (1024.0 * 1024.0)).coerceAtLeast(1.0)
                String.format(Locale.US, "%.0f MB", mb)
            }
        }

        fun formatModelSizeOrUnknown(bytes: Long?): String {
            if (bytes == null || bytes <= 0L) return "Unknown"
            if (bytes < 1024L) return "$bytes B"
            if (bytes < MB) {
                val kb = bytes / 1024.0
                return String.format(Locale.US, "%.0f KB", kb.coerceAtLeast(1.0))
            }
            val gb = bytes / (1024.0 * 1024.0 * 1024.0)
            return if (gb >= 1.0) {
                String.format(Locale.US, "%.2f GB", gb)
            } else {
                val mb = bytes / (1024.0 * 1024.0)
                if (mb >= 10.0) {
                    String.format(Locale.US, "%.0f MB", mb)
                } else {
                    String.format(Locale.US, "%.2f MB", mb)
                }
            }
        }

        fun formatParamsOrUnknown(parameterBillions: Double?): String {
            val params = parameterBillions?.takeIf { it > 0.0 } ?: return "Unknown"
            return if (params < 1.0) {
                val millions = (params * 1000.0).roundToLong()
                "${millions}M"
            } else {
                val rounded = if (params % 1.0 == 0.0) {
                    String.format(Locale.US, "%.0fB", params)
                } else {
                    String.format(Locale.US, "%.1fB", params)
                }
                rounded
            }
        }
    }
}
