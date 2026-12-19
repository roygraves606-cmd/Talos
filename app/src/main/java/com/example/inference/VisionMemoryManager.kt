package com.example.inference

import android.app.ActivityManager
import android.content.Context
import java.io.File

/**
 * Result of memory safety evaluation before loading a vision-language model.
 */
data class MemorySafetyEvaluation(
    val fitsSafely: Boolean,
    val availableRamBytes: Long,
    val requiredEstimatedRamBytes: Long,
    val warningMessage: String? = null,
    val suggestedContext: Int? = null,
    val suggestDisableVision: Boolean = false
)

/**
 * Memory management and pre-load safety checks for Vision-Language models.
 *
 * Rules:
 * 1. Before load: estimates model weights + mmproj weights + KV cache + ~500 MB overhead,
 *    and compares to [ActivityManager.MemoryInfo.availMem].
 * 2. If it won't fit, generates actionable suggestions (smaller quantization, smaller context 1024/512, or Vision OFF).
 * 3. Never throws or crashes; returns safety assessment for UI warning banners.
 */
object VisionMemoryManager {

    private const val RUNTIME_OVERHEAD_BYTES = 500L * 1024L * 1024L // ~500 MB runtime overhead

    /**
     * Estimates RAM requirement in bytes.
     */
    fun estimateRequirement(
        modelSizeBytes: Long,
        mmprojSizeBytes: Long = 0L,
        contextLength: Int = 2048,
        isVisionEnabled: Boolean = false
    ): Long {
        // Approximate KV cache footprint based on context window (~250 KB per token in q8_0 KV)
        val kvCacheBytes = (contextLength.toLong() * 256L * 1024L).coerceIn(128L * 1024 * 1024, 1024L * 1024 * 1024)
        val visionBytes = if (isVisionEnabled) mmprojSizeBytes.coerceAtLeast(300L * 1024L * 1024L) else 0L
        return modelSizeBytes + visionBytes + kvCacheBytes + RUNTIME_OVERHEAD_BYTES
    }

    /**
     * Evaluates whether a proposed model and mmproj configuration will safely fit into available RAM.
     */
    fun evaluateLoadSafety(
        context: Context,
        modelFile: File,
        mmprojFile: File? = null,
        contextLength: Int = 2048,
        isVisionEnabled: Boolean = false
    ): MemorySafetyEvaluation {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        val memInfo = ActivityManager.MemoryInfo()
        if (am != null) {
            am.getMemoryInfo(memInfo)
        } else {
            memInfo.availMem = 4L * 1024L * 1024L * 1024L // 4 GB fallback
        }

        val modelSize = if (modelFile.exists()) modelFile.length() else 2L * 1024 * 1024 * 1024
        val mmprojSize = if (isVisionEnabled && mmprojFile != null && mmprojFile.exists()) {
            mmprojFile.length()
        } else if (isVisionEnabled) {
            400L * 1024L * 1024L // standard projector estimate
        } else {
            0L
        }

        val totalRequired = estimateRequirement(
            modelSizeBytes = modelSize,
            mmprojSizeBytes = mmprojSize,
            contextLength = contextLength,
            isVisionEnabled = isVisionEnabled
        )

        val avail = memInfo.availMem
        // Safety margin: leave at least 350 MB free for OS services
        val safetyThreshold = avail - (350L * 1024L * 1024L)

        if (totalRequired <= safetyThreshold) {
            return MemorySafetyEvaluation(
                fitsSafely = true,
                availableRamBytes = avail,
                requiredEstimatedRamBytes = totalRequired
            )
        }

        // It won't fit comfortably: diagnose actionable suggestions
        val withoutVision = estimateRequirement(modelSize, 0L, contextLength, false)
        val canFitWithoutVision = withoutVision <= safetyThreshold

        val reducedCtxRequired = estimateRequirement(
            modelSizeBytes = modelSize,
            mmprojSizeBytes = mmprojSize,
            contextLength = 1024,
            isVisionEnabled = isVisionEnabled
        )
        val canFitReducedCtx = reducedCtxRequired <= safetyThreshold

        val warning = when {
            isVisionEnabled && canFitWithoutVision -> {
                "Available RAM is tight (~${avail / (1024 * 1024)} MB free). Loading Vision projector may trigger low-memory pauses. Consider turning Vision off or lowering context."
            }
            canFitReducedCtx -> {
                "Model memory requirement (~${totalRequired / (1024 * 1024)} MB) is close to available RAM (~${avail / (1024 * 1024)} MB). Lowering context window to 1024 is recommended."
            }
            else -> {
                "Model requires ~${totalRequired / (1024 * 1024)} MB RAM, but only ~${avail / (1024 * 1024)} MB is available. Consider selecting a smaller 2B model or Q4 quantization."
            }
        }

        return MemorySafetyEvaluation(
            fitsSafely = false,
            availableRamBytes = avail,
            requiredEstimatedRamBytes = totalRequired,
            warningMessage = warning,
            suggestedContext = if (canFitReducedCtx) 1024 else 512,
            suggestDisableVision = isVisionEnabled && canFitWithoutVision
        )
    }

    /**
     * Clears cached image bitmaps and projections when the OS signals memory pressure.
     */
    fun onTrimMemory(level: Int) {
        if (level >= android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW) {
            ImagePreprocessor.clearCache()
        }
    }
}
