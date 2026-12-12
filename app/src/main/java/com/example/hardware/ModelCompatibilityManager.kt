package com.example.hardware

import kotlin.math.roundToLong

enum class CompatibilityTier(val label: String) {
    GREEN("Compatible"),
    YELLOW("Caution (Slow / Tight)"),
    RED("Incompatible")
}

enum class RuntimeFormatSupport(val label: String, val directlyRunnableOnLiteRtLm: Boolean) {
    LITERT_LM("LiteRT-LM (.litertlm)", true),
    MEDIAPIPE_TASK("MediaPipe Task (.task)", false),
    GGUF("GGUF (Requires Workstation Conversion)", false),
    SAFETENSORS("Safetensors (Requires Workstation Conversion)", false),
    UNSUPPORTED("Unsupported Format", false)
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
 * Enforces strict physical RAM checks (excluding virtual/extended RAM) and conservative
 * memory safety margins, including the mandatory >= 40 GB physical RAM rule for 32B models.
 */
class ModelCompatibilityManager {

    fun evaluate(
        model: ModelSpecForCompatibility,
        hardware: DeviceHardwareSnapshot,
        targetContextLength: Int = model.contextLength.coerceIn(1024, 8192),
        alreadyDownloaded: Boolean = false
    ): CompatibilityReport {
        val reasons = mutableListOf<String>()
        val warnings = mutableListOf<String>()

        val weightBytes = estimateEffectiveWeightBytes(model)
        val kvCacheBytes = estimateKvCacheBytes(model.parameterBillions, targetContextLength, model.quantization)
        val runtimeOverheadBytes = estimateRuntimeOverheadBytes(model.parameterBillions)
        val totalRuntimeRamBytes = weightBytes + kvCacheBytes + runtimeOverheadBytes

        // Conservative safety margin: at least 600 MB or 20% of runtime footprint kept free for Android OS
        val safetyMarginBytes = maxOf(600L * MB, (totalRuntimeRamBytes * 0.20).roundToLong())
        val requiredTotalPhysicalRam = totalRuntimeRamBytes + safetyMarginBytes
        val requiredFreeStorage = if (alreadyDownloaded) 0L else (weightBytes * 1.15).roundToLong() + 150L * MB

        val bestBackend = if (model.supportsGpuBackend && hardware.supportedBackends.contains(InferenceBackendCapability.GPU)) {
            InferenceBackendCapability.GPU
        } else {
            InferenceBackendCapability.CPU
        }

        // 1. Format & LiteRT-LM runtime execution path check
        if (!model.runtimeFormat.directlyRunnableOnLiteRtLm || model.requiresConversion) {
            reasons += "No compatible .litertlm artifact in repository (${model.runtimeFormat.label}). " +
                "LiteRT-LM cannot execute raw safetensors or GGUF directly; convert on a workstation using litert-torch, ai-edge-quantizer, and litert_lm_builder."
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
            params <= 1.0 -> {
                "Policy <=1B: Allowed on compatible low-memory devices after resource check."
            }
            params <= 4.0 -> {
                "Policy 1B–4B: Allowed when estimated memory + safety margin fit physical RAM."
            }
            params <= 8.0 -> {
                if (hardware.cpuCores < 6 && bestBackend == InferenceBackendCapability.CPU) {
                    warnings += "CPU-only execution on ${hardware.cpuCores} cores may run slowly for 4B–8B models."
                }
                if (hardware.thermalStatus.isThrottlingRisk) {
                    warnings += "Device thermal state is ${hardware.thermalStatus.label}; sustained 4B–8B inference may throttle."
                }
                "Policy 4B–8B: Requires memory fit plus CPU/GPU performance & thermal checks."
            }
            params <= 14.0 -> {
                if (hardware.totalPhysicalRamBytes < 12L * GB) {
                    reasons += "8B–14B models typically require >=12 GB physical RAM; device has ${formatBytes(hardware.totalPhysicalRamBytes)}."
                }
                "Policy 8B–14B: Requires sufficient physical RAM, storage, and performance headroom."
            }
            params < 32.0 -> {
                val minBytes = (params * 0.90 * GB).roundToLong()
                if (hardware.totalPhysicalRamBytes < minBytes) {
                    reasons += "14B–32B model requires >=${formatBytes(minBytes)} physical RAM."
                }
                "Policy 14B–32B: Strict physical RAM and runtime validation."
            }
            params <= 34.0 -> {
                // Mandatory 32B rule: >= 40 GB physical RAM, sufficient storage, runtime support
                val fortyGb = 40L * GB
                if (hardware.totalPhysicalRamBytes < fortyGb) {
                    reasons += "32B policy blocked: requires at least 40 GB physical RAM (device has ${formatBytes(hardware.totalPhysicalRamBytes)}; virtual/extended RAM does not qualify)."
                }
                warnings += "Note: 40 GB physical RAM is a minimum policy gate, not a guarantee of real-time 32B speed."
                "Policy 32B: Blocked unless physical RAM >= 40 GB, storage sufficient, and runtime supported."
            }
            else -> {
                val minGreaterThan32 = maxOf(44L * GB, (params * 1.35 * GB).roundToLong())
                if (hardware.totalPhysicalRamBytes < minGreaterThan32) {
                    reasons += ">32B policy blocked: requires at least ${formatBytes(minGreaterThan32)} physical RAM (device has ${formatBytes(hardware.totalPhysicalRamBytes)}; virtual RAM excluded)."
                }
                "Policy >32B: Stricter physical RAM (${formatBytes(minGreaterThan32)}+) and storage evaluation."
            }
        }

        // 5. Physical RAM runtime checks (never count virtual/extended RAM)
        if (hardware.totalPhysicalRamBytes < requiredTotalPhysicalRam) {
            reasons += "Physical RAM (${formatBytes(hardware.totalPhysicalRamBytes)}) is below estimated footprint + safety margin (${formatBytes(requiredTotalPhysicalRam)})."
        } else if (hardware.availablePhysicalRamBytes < totalRuntimeRamBytes + 256L * MB) {
            if (hardware.availablePhysicalRamBytes < totalRuntimeRamBytes) {
                reasons += "Currently available physical RAM (${formatBytes(hardware.availablePhysicalRamBytes)}) cannot fit runtime memory (${formatBytes(totalRuntimeRamBytes)}). Close background apps first."
            } else {
                warnings += "Available RAM (${formatBytes(hardware.availablePhysicalRamBytes)}) is tight relative to estimated runtime (${formatBytes(totalRuntimeRamBytes)}). Background apps may cause eviction."
            }
        }

        // 6. Low battery / thermal advisory
        if (hardware.batteryLevelPercent < 15 && !hardware.isCharging && params > 1.5) {
            warnings += "Battery is low (${hardware.batteryLevelPercent}%); plug in charger for large-model inference."
        }

        val tier = when {
            reasons.isNotEmpty() -> CompatibilityTier.RED
            warnings.isNotEmpty() || hardware.availablePhysicalRamBytes < requiredTotalPhysicalRam -> CompatibilityTier.YELLOW
            else -> CompatibilityTier.GREEN
        }

        val canDownload = tier != CompatibilityTier.RED
        val canRunOnDevice = tier != CompatibilityTier.RED && model.runtimeFormat.directlyRunnableOnLiteRtLm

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
            else -> 0.75
        }
        return (model.parameterBillions * 1_000_000_000.0 * bytesPerParam).roundToLong()
    }

    private fun estimateKvCacheBytes(
        parameterBillions: Double,
        contextLength: Int,
        quantization: String
    ): Long {
        // Conservative GQA/MHA KV cache estimate: scales with parameter tier & context tokens
        val bytesPerToken = when {
            parameterBillions <= 0.7 -> 28_000L
            parameterBillions <= 2.0 -> 64_000L
            parameterBillions <= 4.5 -> 128_000L
            parameterBillions <= 9.0 -> 210_000L
            parameterBillions <= 15.0 -> 320_000L
            else -> 520_000L
        }
        val quantFactor = if (quantization.contains("fp16", true)) 1.25 else 1.0
        return (bytesPerToken * contextLength.toLong() * quantFactor).roundToLong()
    }

    private fun estimateRuntimeOverheadBytes(parameterBillions: Double): Long {
        val baseEngine = 240L * MB
        val tensorWorkspace = (parameterBillions * 85L * MB).roundToLong()
        return baseEngine + tensorWorkspace.coerceAtMost(2_400L * MB)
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
