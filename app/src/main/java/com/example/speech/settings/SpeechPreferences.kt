package com.example.speech.settings

/**
 * Available speech styles.
 * Never claims native emotion synthesis unless the active [com.example.speech.core.TTSProvider]
 * reports `capabilities.supportsNativeEmotion == true`.
 */
enum class SpeechStyle(val label: String, val shortNote: String) {
    NORMAL("Normal", "Neutral baseline prosody."),
    CASUAL("Casual", "Slightly relaxed pace and phrasing."),
    PROFESSIONAL("Professional", "Measured, crisp cadence."),
    FRIENDLY("Friendly", "Warm slightly brighter prosody."),
    EXCITED("Excited", "Faster, higher-energy cadence."),
    SERIOUS("Serious", "Slower, lower-energy delivery.")
}

/**
 * Immutable persisted TTS preferences stored strictly in the separate
 * `"localmind_speech_settings"` DataStore.
 */
data class SpeechPreferences(
    val selectedModelId: String? = null,
    val selectedVoiceId: String? = null,
    val languageTag: String = "en-US",
    val accentTag: String = "",
    val speechRate: Float = 1.0f,
    val pitch: Float = 1.0f,
    val volume: Float = 1.0f,
    val autoSpeak: Boolean = false,
    val streamingEnabled: Boolean = true,
    val readEntireResponse: Boolean = true,
    val slangPreprocessingEnabled: Boolean = false,
    val speechStyle: SpeechStyle = SpeechStyle.NORMAL
) {
    companion object {
        const val MIN_RATE = 0.5f
        const val MAX_RATE = 2.0f
        const val MIN_PITCH = 0.5f
        const val MAX_PITCH = 2.0f
        const val MAX_PREVIEW_SENTENCE_CHARS = 240
    }
}
