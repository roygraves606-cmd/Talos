package com.example.speech.voices

import com.example.speech.core.TtsVoiceDescriptor

/**
 * Rich voice/speaker metadata displayed inside Model Details and Voice Selector screens.
 * Unknown attributes remain null instead of being guessed.
 */
data class VoiceMetadata(
    val id: String,
    val modelId: String,
    val displayName: String,
    val languageTag: String,
    val accentOrRegion: String? = null,
    val qualityLabel: String? = null,
    val isOfflineReady: Boolean = true,
    val requiresNetwork: Boolean = false
) {
    companion object {
        fun fromDescriptor(modelId: String, descriptor: TtsVoiceDescriptor): VoiceMetadata {
            return VoiceMetadata(
                id = descriptor.id,
                modelId = modelId,
                displayName = descriptor.displayName,
                languageTag = descriptor.languageTag,
                accentOrRegion = descriptor.accentOrRegion ?: deriveRegionLabel(descriptor.languageTag),
                qualityLabel = descriptor.qualityLabel,
                isOfflineReady = !descriptor.requiresNetwork,
                requiresNetwork = descriptor.requiresNetwork
            )
        }

        private fun deriveRegionLabel(languageTag: String): String? {
            val parts = languageTag.replace('_', '-').split('-')
            return if (parts.size >= 2 && parts[1].length in 2..3) {
                parts[1].uppercase(java.util.Locale.US)
            } else null
        }
    }
}
