package com.example.speech.models

import com.example.speech.core.TtsCapabilities
import com.example.speech.core.TtsRuntimeKind

/**
 * Honest provenance status for any TTS catalog/discovery entry.
 * Unverified entries must never display fabricated byte sizes, voice counts, RAM, or licenses.
 */
enum class TtsMetadataVerificationStatus(val label: String) {
    SYSTEM_LIVE("Live Device Check"),
    HF_VERIFIED("Repo Verified"),
    UNVERIFIED_DISCOVERY("Unverified")
}

/**
 * Android install & runtime readiness state for a TTS model entry.
 */
enum class TtsModelInstallState(val label: String) {
    BUILT_IN_UNCHECKED("System — Check"),
    BUILT_IN_READY("Built-in Ready"),
    BUILT_IN_NO_OFFLINE_VOICES("No Offline Voices"),
    NOT_INSTALLED("Not Installed"),
    DOWNLOADING("Downloading"),
    PAUSED("Paused"),
    VERIFYING("Verifying"),
    INSTALLED_UNVERIFIED("Installed (Unverified)"),
    INSTALLED_READY("Installed"),
    ACTIVE("Active"),
    FAILED("Failed")
}

/**
 * Compatibility indicator computed from verified file inspection and device telemetry.
 */
enum class TtsCompatibilityStatus(val label: String) {
    COMPATIBLE("Compatible"),
    CAUTION("Caution"),
    INCOMPATIBLE("Incompatible"),
    UNKNOWN("Needs Inspection")
}

/**
 * High-level discovery families shown in the Voices Store.
 */
enum class TtsModelCategory(val label: String) {
    SYSTEM_VOICES("Android Voices"),
    PHONON("Phonon"),
    KITTEN_TTS("Kitten TTS"),
    KOKORO("Kokoro"),
    SUPERTONIC("Supertonic"),
    CUSTOM_HF("Hugging Face")
}

/**
 * Immutable metadata contract backing Voices Store cards, Model Details, and Voice Selector.
 * Every unknown remote attribute is intentionally nullable so UI renders honest placeholders
 * rather than invented sizes, voice counts, RAM estimates, or licenses.
 */
data class TTSModelMetadata(
    val id: String,
    val repoId: String? = null,
    val displayName: String,
    val category: TtsModelCategory,
    val runtimeKind: TtsRuntimeKind,
    val description: String,
    val verificationStatus: TtsMetadataVerificationStatus = TtsMetadataVerificationStatus.UNVERIFIED_DISCOVERY,
    val installState: TtsModelInstallState = TtsModelInstallState.NOT_INSTALLED,
    val compatibilityStatus: TtsCompatibilityStatus = TtsCompatibilityStatus.UNKNOWN,
    val compatibilityReason: String? = null,
    val verifiedSizeBytes: Long? = null,
    val estimatedRamBytes: Long? = null,
    val voiceCount: Int? = null,
    val languages: List<String> = emptyList(),
    val accents: List<String> = emptyList(),
    val license: String? = null,
    val qualityBadge: String? = null,
    val performanceBadge: String? = null,
    val sha256Verified: Boolean = false,
    val downloadProgress: Float? = null,
    val downloadedBytes: Long = 0L,
    val errorMessage: String? = null,
    val capabilities: TtsCapabilities = TtsCapabilities()
) {
    val isBuiltIn: Boolean
        get() = runtimeKind == TtsRuntimeKind.ANDROID_SYSTEM_TTS && repoId == null

    val isInstalledOrReady: Boolean
        get() = installState == TtsModelInstallState.BUILT_IN_READY ||
            installState == TtsModelInstallState.INSTALLED_READY ||
            installState == TtsModelInstallState.ACTIVE

    val hasVerifiedSize: Boolean
        get() = verifiedSizeBytes != null && verifiedSizeBytes >= 0L
}

/**
 * Honest UI formatting helpers for nullable TTS metadata.
 */
object TtsMetadataFormatter {
    fun formatSizeOrUnknown(bytes: Long?, isBuiltIn: Boolean = false): String {
        if (isBuiltIn && (bytes == null || bytes == 0L)) return "Built-in (0 B)"
        if (bytes == null || bytes <= 0L) return "Not inspected"
        return formatBytes(bytes)
    }

    fun formatRamOrUnknown(bytes: Long?): String {
        if (bytes == null || bytes <= 0L) return "TBD"
        return "~${formatBytes(bytes)}"
    }

    fun formatVoiceCountOrUnknown(count: Int?): String {
        if (count == null) return "Unverified"
        return if (count == 1) "1 voice" else "$count voices"
    }

    fun formatLicenseOrUnknown(license: String?): String {
        val trimmed = license?.trim().orEmpty()
        return trimmed.ifEmpty { "Unverified" }
    }

    fun formatBytes(bytes: Long): String {
        val b = bytes.coerceAtLeast(0L)
        return when {
            b < 1024L -> "$b B"
            b < 1024L * 1024L -> String.format(java.util.Locale.US, "%.1f KB", b / 1024.0)
            b < 1024L * 1024L * 1024L -> String.format(java.util.Locale.US, "%.1f MB", b / (1024.0 * 1024.0))
            else -> String.format(java.util.Locale.US, "%.2f GB", b / (1024.0 * 1024.0 * 1024.0))
        }
    }
}
