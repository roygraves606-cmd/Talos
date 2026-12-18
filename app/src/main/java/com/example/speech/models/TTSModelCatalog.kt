package com.example.speech.models

import com.example.speech.core.TtsCapabilities
import com.example.speech.core.TtsProviderState
import com.example.speech.core.TtsRuntimeKind
import com.example.speech.providers.AndroidTextToSpeechProvider

/**
 * Initial Voices Store catalog containing:
 * - Live-verified **Android System Voices** (populated strictly from device inspection).
 * - Unverified discovery category entries (**Phonon**, **Kitten TTS**, **Kokoro**, **Supertonic**)
 *   with ALL sizes, voice counts, RAM estimates, and licenses intentionally left `null`
 *   until real Hugging Face repository inspection (Phase 4) runs.
 */
object TTSModelCatalog {

    const val ID_ANDROID_SYSTEM = AndroidTextToSpeechProvider.PROVIDER_ID
    const val ID_PHONON = "discovery_phonon"
    const val ID_KITTEN_TTS = "discovery_kitten_tts"
    const val ID_KOKORO = "discovery_kokoro"
    const val ID_SUPERTONIC = "discovery_supertonic"

    /**
     * Builds the initial Voices Store entries combining live device state for Android System TTS
     * with honest unverified discovery entries for downloadable TTS families.
     */
    fun initialEntries(
        androidProviderState: TtsProviderState = TtsProviderState.Uninitialized,
        androidCapabilities: TtsCapabilities = TtsCapabilities(
            supportsOfflineSynthesis = false,
            supportsStreaming = false,
            supportsPitch = true,
            supportsSpeechRate = true,
            supportsNativeEmotion = false,
            supportsFileSynthesis = true
        ),
        activeProviderId: String? = null
    ): List<TTSModelMetadata> {
        val systemEntry = buildAndroidSystemEntry(
            providerState = androidProviderState,
            capabilities = androidCapabilities,
            isActive = activeProviderId == ID_ANDROID_SYSTEM
        )

        val discoveryEntries = listOf(
            TTSModelMetadata(
                id = ID_PHONON,
                repoId = null,
                displayName = "Phonon",
                category = TtsModelCategory.PHONON,
                runtimeKind = TtsRuntimeKind.ONNX_RUNTIME,
                description = "Lightweight neural TTS discovery category. Search & inspect public repositories before downloading.",
                verificationStatus = TtsMetadataVerificationStatus.UNVERIFIED_DISCOVERY,
                installState = TtsModelInstallState.NOT_INSTALLED,
                compatibilityStatus = TtsCompatibilityStatus.UNKNOWN,
                compatibilityReason = "Requires live Hugging Face file inspection & runtime adapter check."
            ),
            TTSModelMetadata(
                id = ID_KITTEN_TTS,
                repoId = null,
                displayName = "Kitten TTS",
                category = TtsModelCategory.KITTEN_TTS,
                runtimeKind = TtsRuntimeKind.ONNX_RUNTIME,
                description = "Compact English-focused TTS discovery category. File size, voices, and license verified upon repo check.",
                verificationStatus = TtsMetadataVerificationStatus.UNVERIFIED_DISCOVERY,
                installState = TtsModelInstallState.NOT_INSTALLED,
                compatibilityStatus = TtsCompatibilityStatus.UNKNOWN,
                compatibilityReason = "Requires live Hugging Face file inspection & runtime adapter check."
            ),
            TTSModelMetadata(
                id = ID_KOKORO,
                repoId = null,
                displayName = "Kokoro",
                category = TtsModelCategory.KOKORO,
                runtimeKind = TtsRuntimeKind.SHERPA_ONNX,
                description = "Multi-speaker neural TTS discovery category. Verify ONNX weights, voices, and tokenizer files before install.",
                verificationStatus = TtsMetadataVerificationStatus.UNVERIFIED_DISCOVERY,
                installState = TtsModelInstallState.NOT_INSTALLED,
                compatibilityStatus = TtsCompatibilityStatus.UNKNOWN,
                compatibilityReason = "Requires live Hugging Face file inspection & Sherpa-ONNX / ONNX runtime verification."
            ),
            TTSModelMetadata(
                id = ID_SUPERTONIC,
                repoId = null,
                displayName = "Supertonic",
                category = TtsModelCategory.SUPERTONIC,
                runtimeKind = TtsRuntimeKind.ONNX_RUNTIME,
                description = "On-device TTS discovery category. Verify artifact format, license, and RAM footprint prior to download.",
                verificationStatus = TtsMetadataVerificationStatus.UNVERIFIED_DISCOVERY,
                installState = TtsModelInstallState.NOT_INSTALLED,
                compatibilityStatus = TtsCompatibilityStatus.UNKNOWN,
                compatibilityReason = "Requires live Hugging Face file inspection & runtime adapter check."
            )
        )

        return listOf(systemEntry) + discoveryEntries
    }

    private fun buildAndroidSystemEntry(
        providerState: TtsProviderState,
        capabilities: TtsCapabilities,
        isActive: Boolean
    ): TTSModelMetadata {
        return when (providerState) {
            is TtsProviderState.Ready -> {
                val hasOffline = providerState.offlineReady
                val install = when {
                    isActive && hasOffline -> TtsModelInstallState.ACTIVE
                    hasOffline -> TtsModelInstallState.BUILT_IN_READY
                    else -> TtsModelInstallState.BUILT_IN_NO_OFFLINE_VOICES
                }
                TTSModelMetadata(
                    id = ID_ANDROID_SYSTEM,
                    repoId = null,
                    displayName = "Android Voices",
                    category = TtsModelCategory.SYSTEM_VOICES,
                    runtimeKind = TtsRuntimeKind.ANDROID_SYSTEM_TTS,
                    description = if (hasOffline) {
                        "Uses offline voices installed on this device. Zero download required."
                    } else {
                        "No offline system voice pack detected. Download an offline language in Android TTS settings."
                    },
                    verificationStatus = TtsMetadataVerificationStatus.SYSTEM_LIVE,
                    installState = install,
                    compatibilityStatus = if (hasOffline) TtsCompatibilityStatus.COMPATIBLE else TtsCompatibilityStatus.CAUTION,
                    compatibilityReason = if (hasOffline) {
                        "Verified live on device via Android TextToSpeech."
                    } else {
                        "System TTS initialized, but no offline voice data reported."
                    },
                    verifiedSizeBytes = 0L,
                    estimatedRamBytes = null,
                    voiceCount = providerState.voiceCount,
                    languages = capabilities.supportedLanguages,
                    license = "Android System",
                    capabilities = capabilities
                )
            }

            is TtsProviderState.Error -> TTSModelMetadata(
                id = ID_ANDROID_SYSTEM,
                repoId = null,
                displayName = "Android Voices",
                category = TtsModelCategory.SYSTEM_VOICES,
                runtimeKind = TtsRuntimeKind.ANDROID_SYSTEM_TTS,
                description = "Platform TextToSpeech engine reported an error on this device.",
                verificationStatus = TtsMetadataVerificationStatus.SYSTEM_LIVE,
                installState = TtsModelInstallState.FAILED,
                compatibilityStatus = TtsCompatibilityStatus.INCOMPATIBLE,
                compatibilityReason = providerState.message,
                verifiedSizeBytes = 0L,
                errorMessage = providerState.message,
                license = "Android System",
                capabilities = capabilities
            )

            else -> TTSModelMetadata(
                id = ID_ANDROID_SYSTEM,
                repoId = null,
                displayName = "Android Voices",
                category = TtsModelCategory.SYSTEM_VOICES,
                runtimeKind = TtsRuntimeKind.ANDROID_SYSTEM_TTS,
                description = "Built-in Android TextToSpeech fallback. Tap Check to inspect real offline voices installed on this phone.",
                verificationStatus = TtsMetadataVerificationStatus.SYSTEM_LIVE,
                installState = TtsModelInstallState.BUILT_IN_UNCHECKED,
                compatibilityStatus = TtsCompatibilityStatus.UNKNOWN,
                compatibilityReason = "Tap Check Device Voices to query installed offline voices.",
                verifiedSizeBytes = 0L,
                license = "Android System",
                capabilities = capabilities
            )
        }
    }
}
