package com.example.hardware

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
    val parameterBillions: Double,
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
    val policyApplied: String
) {
    val estimatedTotalRuntimeRamGb: Double
        get() = estimatedTotalRuntimeRamBytes / DeviceHardwareSnapshot.BYTES_PER_GB
    val requiredFreeStorageGb: Double
        get() = requiredFreeStorageBytes / DeviceHardwareSnapshot.BYTES_PER_GB
}

/**
 * Evaluates whether a model can be safely downloaded and executed on this device.
 * Downloads are gated by physical RAM and storage fit (excluding virtual/extended RAM),
 * preserving the mandatory >= 40 GB physical RAM rule for 32B models, while allowing
 * both LiteRT-LM (.litertlm) and llama.cpp (.gguf) fallback execution.
 */
class ModelCompatibilityManager {

    fun evaluate(
        model: ModelSpecForCompatibility,
        hardware: DeviceHardwareSnapshot,
        targetContextLength: Int = model.contextLength.coerceIn(1024, 4096),
        alreadyDownloaded: Boolean = false
    ): CompatibilityReport {
        val reasons = mutableListOf<String>()
        val warnings = mutableListOf<String>()

        val effectiveCtx = targetContextLength.coerceIn(1024, 4096)
        val weightBytes = estimateEffectiveWeightBytes(model)
        val kvCacheBytes = estimateKvCacheBytes(model.parameterBillions, effectiveCtx, model.quantization)
        val runtimeOverheadBytes = estimateRuntimeOverheadBytes(model.parameterBillions)
        val totalRuntimeRamBytes = weightBytes + kvCacheBytes + runtimeOverheadBytes

        // Realistic mobile safety margin: 384 MB or 15% of runtime footprint kept free for Android OS
        val safetyMarginBytes = maxOf(384L * MB, (totalRuntimeRamBytes * 0.15).roundToLong())
        val requiredTotalPhysicalRam = totalRuntimeRamBytes + safetyMarginBytes
        val requiredFreeStorage = if (alreadyDownloaded) 0L else (weightBytes * 1.10).roundToLong() + 96L * MB

        val bestBackend = when {
            model.runtimeFormat.directlyRunnableOnLlamaCpp -> InferenceBackendCapability.LLAMA_CPP
            model.supportsGpuBackend && hardware.supportedBackends.contains(InferenceBackendCapability.GPU) ->
                InferenceBackendCapability.GPU
            else -> InferenceBackendCapability.CPU
        }

        // 1. Runtime format advisory (never blocks download if RAM & storage allow it)
        if (!model.runtimeFormat.directlyRunnableOnDevice) {
            warnings += "Format ${model.runtimeFormat.label} cannot run directly on LiteRT-LM or llama.cpp without conversion."
        }

        // 2. Architecture / ABI check
        if (!hardware.cpuArchitecture.contains("64") && weightBytes > 1_200L * MB) {
            reasons += "32-bit ABI (${hardware.cpuArchitecture}) cannot address large model weights safely."
        }

        // 3. Storage check
        if (!alreadyDownloaded && hardware.freeStorageBytes < requiredFreeStorage) {
            reasons += "Insufficient free storage: needs ${formatBytes(requiredFreeStorage)}, available ${formatBytes(hardware.freeStorageBytes)}."
        }

        // 4. Parameter tier policy enforcement
        val params = model.parameterBillions
        val policyLabel = when {
            params <= 1.05 -> {
                "Policy <=1B: Allowed on devices with sufficient physical RAM and storage."
            }
            params <= 4.2 -> {
                "Policy 1B–4B: Allowed when estimated runtime footprint fits physical RAM."
            }
            params <= 8.5 -> {
                if (hardware.cpuCores < 6 && bestBackend != InferenceBackendCapability.GPU) {
                    warnings += "CPU execution on ${hardware.cpuCores} cores may run slowly for 4B–8B models."
                }
                if (hardware.thermalStatus.isThrottlingRisk) {
                    warnings += "Device thermal state is ${hardware.thermalStatus.label}; sustained 4B–8B inference may throttle."
                }
                "Policy 4B–8B: Evaluated by physical RAM, storage, and thermal headroom."
            }
            params <= 14.5 -> {
                if (hardware.totalPhysicalRamBytes < 10L * GB) {
                    reasons += "8B–14B models typically require >=10 GB physical RAM; device has ${formatBytes(hardware.totalPhysicalRamBytes)}."
                }
                "Policy 8B–14B: Requires sufficient physical RAM and storage headroom."
            }
            params < 32.0 -> {
                val minBytes = (params * 0.85 * GB).roundToLong()
                if (hardware.totalPhysicalRamBytes < minBytes) {
                    reasons += "14B–32B model requires >=${formatBytes(minBytes)} physical RAM."
                }
                "Policy 14B–32B: Strict physical RAM validation."
            }
            params <= 34.0 -> {
                // Mandatory 32B rule: >= 40 GB physical RAM
                val fortyGb = 40L * GB
                if (hardware.totalPhysicalRamBytes < fortyGb) {
                    reasons += "32B policy blocked: requires at least 40 GB physical RAM (device has ${formatBytes(hardware.totalPhysicalRamBytes)}; virtual/extended RAM does not qualify)."
                }
                warnings += "Note: 40 GB physical RAM is a minimum policy gate, not a guarantee of real-time 32B speed."
                "Policy 32B: Blocked unless physical RAM >= 40 GB and storage sufficient."
            }
            else -> {
                val minGreaterThan32 = maxOf(44L * GB, (params * 1.35 * GB).roundToLong())
                if (hardware.totalPhysicalRamBytes < minGreaterThan32) {
                    reasons += ">32B policy blocked: requires at least ${formatBytes(minGreaterThan32)} physical RAM (device has ${formatBytes(hardware.totalPhysicalRamBytes)}; virtual RAM excluded)."
                }
                "Policy >32B: Stricter physical RAM (${formatBytes(minGreaterThan32)}+) evaluation."
            }
        }

        // 5. Physical RAM checks (never count virtual/extended RAM)
        if (hardware.totalPhysicalRamBytes < totalRuntimeRamBytes) {
            reasons += "Physical RAM (${formatBytes(hardware.totalPhysicalRamBytes)}) is below estimated runtime footprint (${formatBytes(totalRuntimeRamBytes)})."
        } else if (hardware.availablePhysicalRamBytes < weightBytes + 128L * MB) {
            reasons += "Available physical RAM (${formatBytes(hardware.availablePhysicalRamBytes)}) is below model weight size (${formatBytes(weightBytes)} + 128 MB). Free RAM first."
        } else if (hardware.totalPhysicalRamBytes < requiredTotalPhysicalRam || hardware.availablePhysicalRamBytes < totalRuntimeRamBytes) {
            warnings += "RAM headroom is tight (${formatBytes(hardware.availablePhysicalRamBytes)} free vs ${formatBytes(totalRuntimeRamBytes)} est. runtime); close background apps for best stability."
        }

        // 6. Low battery / thermal advisory
        if (hardware.batteryLevelPercent < 15 && !hardware.isCharging && params > 1.5) {
            warnings += "Battery is low (${hardware.batteryLevelPercent}%); plug in charger for large-model inference."
        }

        val tier = when {
            reasons.isNotEmpty() -> CompatibilityTier.RED
            warnings.isNotEmpty() -> CompatibilityTier.YELLOW
            else -> CompatibilityTier.GREEN
        }

        val canDownload = reasons.isEmpty()
        val canRunOnDevice = tier != CompatibilityTier.RED && model.runtimeFormat.directlyRunnableOnDevice

        return CompatibilityReport(
            tier = tier,
            canDownload = canDownload,
            canRunOnDevice = canRunOnDevice,
            weightSizeBytes = weightBytes,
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
            policyApplied = policyLabel
        )
    }

    private fun estimateEffectiveWeightBytes(model: ModelSpecForCompatibility): Long {
        if (model.weightSizeBytes > 0L) return model.weightSizeBytes
        val bytesPerParam = when {
            model.quantization.contains("4", ignoreCase = true) -> 0.58
            model.quantization.contains("8", ignoreCase = true) -> 1.08
            model.quantization.contains("16", ignoreCase = true) -> 2.05
            else -> 0.72
        }
        return (model.parameterBillions * 1_000_000_000.0 * bytesPerParam).roundToLong()
    }

    private fun estimateKvCacheBytes(
        parameterBillions: Double,
        contextLength: Int,
        quantization: String
    ): Long {
        // Mobile GQA/MHA KV cache estimate per token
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
        val tensorWorkspace = (parameterBillions * 50L * MB).roundToLong()
        return baseEngine + tensorWorkspace.coerceAtMost(1_800L * MB)
    }

    companion object {
        private const val MB = 1024L * 1024L
        private const val GB = 1024L * 1024L * 1024L

        fun formatBytes(bytes: Long): String {
            if (bytes <= 0L) return "0 MB"
            val gb = bytes / (1024.0 * 1024.0 * 1024.0)
            return if (gb >= 1.0) {
                String.format("%.2f GB", gb)
            } else {
                val mb = bytes / (1024.0 * 1024.0)
                String.format("%.0f MB", mb)
            }
        }
    }
}
